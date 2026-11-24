package quickecg.processing

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * ECG signal processing utilities.
 *
 * Implements the recommended cleanup pipeline:
 *   Raw -> Median baseline wander removal -> Optional denoising (DWT or BandPass)
 *
 * DWT denoising uses the JWave library (de.sciss:jwave:1.0.3) with Symlet 4 wavelet,
 * 5-level decomposition, and block-based soft thresholding on detail coefficients.
 *
 * Band-pass filtering supports RC (first-order), Butterworth (maximally-flat),
 * and Chebyshev Type I (steep rolloff with ripple) algorithms.
 *
 * All functions are pure (no mutable state) and safe for both real-time and batch processing.
 */
object Utils {

    // ── ECG Cleanup Pipeline ───────────────────────────────────────────────

    /**
     * Full recommended cleanup pipeline.
     *
     * Stage 1: Cascaded median filter removes baseline wander and DC offset.
     * Stage 2 (optional): Based on [denoiseType]:
     *   - NONE: no additional processing
     *   - DWT: wavelet denoising preserves QRS while suppressing HF noise
     *   - RC/Butterworth/Chebyshev: configurable band-pass filter
     *
     * @param raw Raw signal samples
     * @param sampleRate Sampling rate in Hz
     * @param dwtConfig DWT configuration; used when denoiseType == DWT
     * @param bandPassConfig Band-pass configuration; used for RC/Butterworth/Chebyshev types
     * @param medianFilterEnabled If true, apply baseline wander removal (default true)
     * @param denoiseType Which denoising stage to apply (default NONE)
     */
    fun clean(
        raw: FloatArray,
        sampleRate: Int,
        dwtConfig: DwtConfig? = null,
        bandPassConfig: BandPassConfig = BandPassConfig(),
        medianFilterEnabled: Boolean = true,
        denoiseType: DenoiseType = DenoiseType.NONE,
    ): FloatArray {
        val noBaseline = if (medianFilterEnabled) {
            medianBaselineWander(raw, sampleRate)
        } else {
            raw.clone()
        }

        return when (denoiseType) {
            DenoiseType.NONE -> noBaseline
            DenoiseType.DWT -> dwtDenoise(noBaseline, sampleRate, dwtConfig)
            DenoiseType.RC -> {
                bandPass(noBaseline, sampleRate, BandAlgorithm.RC, bandPassConfig)
            }
            DenoiseType.BUTTERWORTH -> {
                bandPass(noBaseline, sampleRate, BandAlgorithm.Butterworth, bandPassConfig)
            }
            DenoiseType.CHEBYSHEV -> {
                bandPass(noBaseline, sampleRate, BandAlgorithm.Chebyshev, bandPassConfig)
            }
        }
    }

    /**
     * Clean a ShortArray (raw ADC samples) - converts to float, runs pipeline, returns float.
     */
    fun cleanShort(
        raw: ShortArray,
        sampleRate: Int,
        dwtConfig: DwtConfig? = null,
        bandPassConfig: BandPassConfig = BandPassConfig(),
        medianFilterEnabled: Boolean = true,
        denoiseType: DenoiseType = DenoiseType.NONE,
    ): FloatArray {
        val floats = FloatArray(raw.size) { raw[it].toFloat() }
        return clean(floats, sampleRate, dwtConfig, bandPassConfig, medianFilterEnabled, denoiseType)
    }

    /**
     * Stage 1 - Baseline wander removal via cascaded median filters.
     *
     * Pass 1 (200 ms): removes P-waves and QRS complexes from the median estimate.
     * Pass 2 (600 ms): isolates the baseline wander.
     * Returns raw signal minus the estimated baseline.
     */
    fun medianBaselineWander(signal: FloatArray, sampleRate: Int): FloatArray {
        val win200 = (0.2f * sampleRate).toInt().let { if (it % 2 == 0) it + 1 else it }
        val win600 = (0.6f * sampleRate).toInt().let { if (it % 2 == 0) it + 1 else it }

        // Pass 1: 200 ms median filter
        val filtered200 = medianFilter(signal, win200)
        // Pass 2: 600 ms median filter on result isolates the baseline
        val baseline = medianFilter(filtered200, win600)

        val result = FloatArray(signal.size)
        for (i in signal.indices) result[i] = signal[i] - baseline[i]
        return result
    }

    // ── Electrode Detection ────────────────────────────────────────────────

    private const val CONNECT_MAD_MIN = 30f

    enum class ElectrodeState { CONNECTED, DISCONNECTED, UNSTABLE }

    data class ChannelAnalysis(
        val index: Int,
        val state: ElectrodeState,
        val dcOffset: Float,
        val mad: Float,
        val min: Float,
        val max: Float,
        val crestFactor: Float,
        val kurtosis: Float,
        val estimatedBpm: Float?,
    )

    data class ElectrodeAnalysis(
        val channels: List<ChannelAnalysis>,
        val requiredChannelCount: Int = channels.size,
    ) {
        val allConnected: Boolean get() = channels.take(requiredChannelCount).all { it.state == ElectrodeState.CONNECTED }
        val anyDisconnected: Boolean get() = channels.take(requiredChannelCount).any { it.state == ElectrodeState.DISCONNECTED }
    }

    /**
     * Analyze a decoded packet window for electrode state.
     *
     * @param channels sample arrays (one per channel/stream)
     * @param sampleRate sampling frequency in Hz
     * @param forConnect true -> CONNECTED if MAD above threshold; false -> DISCONNECTED if clipped
     */
    fun analyze(
        channels: List<ShortArray>,
        sampleRate: Int,
        forConnect: Boolean = true,
    ): ElectrodeAnalysis {
        val shortWinSamples = (1f * sampleRate).toInt().coerceAtLeast(2)

        val channelAnalyses = channels.mapIndexed { idx, samples ->
            val window = if (samples.size > shortWinSamples)
                samples.copyOfRange(samples.size - shortWinSamples, samples.size)
            else
                samples
            analyzeSingleChannel(window, idx, sampleRate, forConnect)
        }

        return ElectrodeAnalysis(channelAnalyses)
    }

    /** Analyze a single channel buffer. */
    private fun analyzeSingleChannel(
        samples: ShortArray,
        index: Int,
        sampleRate: Int,
        forConnect: Boolean,
    ): ChannelAnalysis {
        val floats = FloatArray(samples.size) { samples[it].toFloat() }
        val filtered = bandPass(floats, sampleRate)
        val madVal = mad(filtered)
        val dcOffset = filtered.average().toFloat()
        val minVal = filtered.minOrNull() ?: 0f
        val maxVal = filtered.maxOrNull() ?: 0f

        val state = if (forConnect) {
            if (madVal >= CONNECT_MAD_MIN) ElectrodeState.CONNECTED else ElectrodeState.DISCONNECTED
        } else {
            val clipThreshold = 0.75f * Short.MAX_VALUE.toFloat()
            val subSize = min((0.2f * sampleRate).toInt(), samples.size).coerceAtLeast(1)
            val tail = if (samples.size >= subSize)
                samples.copyOfRange(samples.size - subSize, samples.size) else samples
            val clipped = tail.count { abs(it.toInt().toFloat()) >= clipThreshold }
            if (clipped.toFloat() / tail.size >= 0.80f) ElectrodeState.DISCONNECTED else ElectrodeState.CONNECTED
        }

        val crestFactorVal = crestFactor(filtered)
        val kurtosisVal = excessKurtosis(filtered)

        // BPM estimation via autocorrelation (only if enough data)
        val longWinSamples = (5f * sampleRate).toInt()
        val estimatedBpm = if (samples.size >= longWinSamples)
            autocorrPeakBpm(samples, sampleRate)
        else
            null

        return ChannelAnalysis(index, state, dcOffset, madVal, minVal, maxVal, crestFactorVal, kurtosisVal, estimatedBpm)
    }


    // ── Helper functions for sample processing ───────────────────────────────

    /** Get sample count for Any-typed samples (List<Short> or FloatArray). */
    fun getSampleCount(samples: Any): Int = when (samples) {
        is List<*> -> samples.count { it is Short }
        is FloatArray -> samples.size
        else -> 0
    }

    /** Convert samples to ShortArray for SignalProcessing calls. */
    fun toShortArray(samples: Any): ShortArray = when (samples) {
        is List<*> -> samples.filterIsInstance<Short>().toShortArray()
        else -> ShortArray(0)
    }

    /** Max absolute value across samples, in raw ADC units. */
    fun maxAbsRaw(samples: Any): Float {
        var maxAbs = 0f
        when (samples) {
            is FloatArray -> for (v in samples) { val a = abs(v); if (a > maxAbs) maxAbs = a }
            is List<*> -> for (v in samples) {
                if (v is Short) { val a = abs(v.toFloat()); if (a > maxAbs) maxAbs = a }
            }
        }
        return maxAbs
    }

    // ── Statistics and Math Helpers ──────────────────────────────────────────

    // Use a local constant for PI to avoid Double/Float type issues
    val PI = Math.PI.toFloat()

    /** Next power of 2 >= n. */
    fun nextPow2(n: Int): Int {
        var p = 1
        while (p < n) p *= 2
        return p
    }

    /** Median Absolute Deviation of the signal. */
    fun mad(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        val med = median(samples)
        val deviations = FloatArray(samples.size) { abs(samples[it] - med) }
        deviations.sort()
        return deviations[deviations.size / 2]
    }

    /** Simple median (sorts a copy). */
    fun median(samples: FloatArray): Float {
        val sorted = samples.clone()
        sorted.sort()
        val n = sorted.size
        return if (n % 2 == 0) (sorted[n / 2 - 1] + sorted[n / 2]) / 2f else sorted[n / 2]
    }

    /** Robust noise estimate from MAD of the signal (assumes zero-mean). */
    private fun robustMadEstimate(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        val sorted = samples.clone()
        sorted.sort()
        val med = sorted[samples.size / 2]
        val deviations = FloatArray(samples.size) { abs(samples[it] - med) }
        deviations.sort()
        return deviations[deviations.size / 2] / 0.6745f
    }

    /** Peak / RMS ratio (crest factor). */
    fun crestFactor(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var rmsSq = 0f
        var peak = 0f
        for (s in samples) {
            rmsSq += s * s
            peak = max(peak, abs(s))
        }
        val rms = sqrt(rmsSq / samples.size.toFloat())
        return if (rms == 0f) 0f else peak / rms
    }

    /** Excess kurtosis (0 for Gaussian noise, >0 for heavy-tailed/impulsive). */
    fun excessKurtosis(samples: FloatArray): Float {
        val n = samples.size.toFloat()
        if (n < 4f) return 0f
        val mean = samples.average().toFloat()
        var m2 = 0f
        var m4 = 0f
        for (s in samples) {
            val d = (s - mean)
            m2 += d * d
            m4 += d * d * d * d
        }
        m2 /= n
        m4 /= n
        return if (m2 == 0f) 0f else (m4 / (m2 * m2)) - 3f
    }

    // ── Autocorrelation BPM Estimation ──────────────────────────────────────

    /**
     * Autocorrelation peak BPM estimation over a ShortArray.
     * Searches for the highest autocorrelation peak in the physiologically valid BPM range.
     * Returns null if no periodicity is found or data is insufficient.
     */
    fun autocorrPeakBpm(samples: ShortArray, sr: Int): Float? {
        val lagMin = max((sr * 60f / 250f).toInt(), 1)
        val lagMax = min((sr * 60f / 30f).toInt(), samples.size - 1)
        if (lagMin >= lagMax) return null

        // Remove DC mean before correlating
        val meanD = samples.map { it.toDouble() }.average()
        val x = DoubleArray(samples.size) { samples[it] - meanD }

        // Zero-lag energy
        val r0 = x.sumOf { it * it }
        if (r0 == 0.0) return null

        var bestLag = lagMin
        var bestVal = Double.NEGATIVE_INFINITY

        for (lag in lagMin..lagMax) {
            var sum = 0.0
            val n = samples.size - lag
            for (i in 0 until n) sum += x[i] * x[i + lag]
            val r = sum / r0
            if (r > bestVal) { bestVal = r; bestLag = lag }
        }

        // Require at least weak periodicity
        return if (bestVal >= 0.1) (sr * 60f / bestLag.toFloat()) else null
    }

}
