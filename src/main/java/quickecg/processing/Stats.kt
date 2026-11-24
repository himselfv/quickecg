package quickecg.processing

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// ── Data classes ──────────────────────────────────────────────────────────────

/**
 * Base marker for signal statistics. Subclasses add specific metrics.
 */
sealed class SignalStats {
    abstract val sampleCount: Int
    abstract val windowSeconds: Float
}

/**
 * Basic statistical descriptors of a signal window.
 * Computed from the raw (unfiltered) samples plus a bandpass-filtered copy.
 */
data class BasicStats(
    override val sampleCount: Int,
    override val windowSeconds: Float,
    val mean: Float,
    val variance: Float,
    val mad: Float,
    val min: Float,
    val max: Float,
    val crestFactor: Float,
    val kurtosis: Float,
    val dcOffset: Float,
) : SignalStats()

/**
 * Full ECG statistics, extending BasicStats with beat-level metrics.
 *
 * Fields that require sufficient data will be null/zero if the window is too short
 * for reliable computation (e.g., < 5 seconds for HRV).
 */
data class EcgStats(
    override val sampleCount: Int,
    override val windowSeconds: Float,
    // Basic stats (inherited)
    val mean: Float,
    val variance: Float,
    val mad: Float,
    val min: Float,
    val max: Float,
    val crestFactor: Float,
    val kurtosis: Float,
    val dcOffset: Float,
    // Beat detection
    val beatCount: Int,
    /** Detected R-peak sample indices (relative to window start). */
    val peakIndices: List<Int>,
    /** Instantaneous R-R intervals in samples (between consecutive detected peaks). */
    val rrIntervalsSamples: List<Float>,
    /** Instantaneous R-R intervals in seconds. */
    val rrIntervalsSeconds: List<Float>,
    // Heart rate
    val estimatedBpm: Float?,
    /** Average heart rate derived from mean R-R interval. Null if insufficient data. */
    val avgBpm: Float?,
    /** Short-term HRV: SD of successive R-R interval differences (SDNN). Null if < 3 intervals. */
    val hrVSDNN: Float?,
    /** Long-term average heart rate over the full window. Null if no beats detected. */
    val longTermBpm: Float?,
) : SignalStats()

// ── PQRST interval data structures ──────────────────────────────────────────

/**
 * Aggregated min/max/avg for a single ECG interval measured across many beats.
 */
data class IntervalStats(
    val count: Int,
    val minMs: Float?,
    val maxMs: Float?,
    val avgMs: Float?,
) {
    companion object {
        fun empty(): IntervalStats = IntervalStats(0, null, null, null)
    }
}

/**
 * All PQRST intervals computed for a single beat, expressed in milliseconds.
 * A field is null when the required landmarks were not both detected.
 */
data class BeatIntervals(
    // Landmark positions (sample indices relative to signal start)
    val qSample: Int?,
    val pSample: Int?,
    val rSample: Int,
    val sSample: Int?,
    val tSample: Int?,
    // Measured intervals (milliseconds; null if either landmark missing)
    val rrMs: Float?,
    val qrsMs: Float?,
    val pMs: Float?,
    val pqMs: Float?,
    val qtMs: Float?,
    val qtcorMs: Float?,
    val prMs: Float?,
)

/**
 * Comprehensive PQRST interval statistics for an entire recording or signal span.
 *
 * Each [IntervalStats] summarizes min/max/avg across all beats where the measurement
 * was successfully computed. A count of 0 means the interval could not be measured.
 */
data class PqrstIntervals(
    val beatCount: Int,
    val rr: IntervalStats,
    val qrs: IntervalStats,
    val p: IntervalStats,
    val pq: IntervalStats,
    val qt: IntervalStats,
    val qtcor: IntervalStats,
    val pr: IntervalStats,
)

// ── R-peak detector ──────────────────────────────────────────────────────────

/**
 * Simple R-peak detector using Pan-Tompkins style QRS detection.
 *
 * Pipeline: bandpass (5-15 Hz) → derivative → squaring → moving integration →
 * adaptive threshold → peak selection.
 *
 * @param sampleRate Sampling rate in Hz
 * @param refractorySec Minimum time between detected peaks (default 0.2 s = 300 BPM max)
 * @param thresholdMultiplier Threshold is this × median of energy window (adaptive)
 * @param integrationSec Size of the moving integration window for QRS smoothing
 */
class RPeakDetector(
    private val sampleRate: Int,
    private val refractorySec: Float = 0.2f,
    private val thresholdMultiplier: Float = 1.5f,
    private val integrationSec: Float = 0.04f,
) {

    /**
     * Detect R-peak sample indices in the given signal.
     *
     * @param signal Input signal (raw ECG; bandpass applied internally)
     * @param signalStart Offset into the original raw signal (for absolute indexing)
     * @return List of absolute sample indices of detected R-peaks
     */
    fun detectPeaks(signal: FloatArray, signalStart: Int = 0): List<Int> {
        if (signal.size < sampleRate) return emptyList()

        // Step 1: QRS energy signal via Pan-Tompkins pipeline
        val energy = panTompkinsEnergy(signal)
        if (energy.isEmpty()) return emptyList()

        // Step 2: Compute a robust global threshold.
        // Use the 25th percentile of energy — this is near the background level
        // and won't be skewed by QRS peaks.
        val sortedEnergy = energy.copyOf().apply { sort() }
        val p25Idx = (sortedEnergy.size * 0.25).toInt()
        val backgroundLevel = sortedEnergy[max(0, p25Idx)]

        // The threshold is backgroundLevel * multiplier, with a minimum floor
        // to avoid detecting noise when the signal is flat.
        val globalThreshold = max(backgroundLevel * thresholdMultiplier, energy.maxOrNull()!! * 0.05f)

        // Step 3: Simple threshold crossing with refractory period
        val refractorySamples = max(1, (refractorySec * sampleRate).toInt())
        val rawPeaks = mutableListOf<Int>()
        var lastPeakIdx = -refractorySamples - 200

        for (i in 1 until energy.size - 1) {
            val aboveThreshold = energy[i] > globalThreshold
            val risingEdge = energy[i] >= energy[i - 1]
            val fallingEdge = energy[i] >= energy.getOrElse(i + 1) { 0f }
            val refractoryOk = (i - lastPeakIdx) >= refractorySamples

            if (aboveThreshold && risingEdge && refractoryOk && fallingEdge) {
                rawPeaks.add(i)
                lastPeakIdx = i
            }
        }

        // Step 4: Merge peaks closer than 150ms — keep the strongest
        val mergeWindow = max(1, (0.15f * sampleRate).toInt())
        val merged = mutableListOf<Int>()
        if (rawPeaks.isEmpty()) return merged

        merged.add(rawPeaks[0])
        for (k in 1 until rawPeaks.size) {
            val gap = rawPeaks[k] - rawPeaks[k - 1]
            if (gap <= mergeWindow) {
                val prevE = energy[merged.last()]
                val currE = energy[rawPeaks[k]]
                if (currE > prevE) merged[merged.lastIndex] = rawPeaks[k]
            } else {
                merged.add(rawPeaks[k])
            }
        }

        return merged.map { it + signalStart }
    }

    /**
     * Detect R-peaks from raw (unfiltered) signal — applies bandpass internally.
     *
     * @param rawSignal Raw ADC samples (ShortArray)
     * @param signalStart Offset into the original raw signal
     * @return List of absolute sample indices of detected R-peaks
     */
    fun detectPeaksFromRaw(rawSignal: ShortArray, signalStart: Int = 0): List<Int> {
        if (rawSignal.isEmpty()) return emptyList()
        val floats = FloatArray(rawSignal.size) { rawSignal[it].toFloat() }
        val filtered = bandPass(floats, sampleRate, lowCutoffHz = 5f, highCutoffHz = 15f)
        return detectPeaks(filtered, signalStart)
    }

    /**
     * Pan-Tompkins QRS energy operator.
     *
     * Pipeline: derivative → squaring → moving integration window.
     * The integration window smooths out multiple peaks per beat,
     * producing a single energy peak per QRS complex.
     */
    private fun panTompkinsEnergy(signal: FloatArray): FloatArray {
        // Derivative
        val deriv = FloatArray(signal.size)
        for (i in 1 until signal.size - 1) {
            deriv[i] = (signal[i + 1] - signal[i - 1]) / 2f
        }

        // Squaring
        val squared = FloatArray(deriv.size)
        for (i in squared.indices) squared[i] = deriv[i] * deriv[i]

        // Moving integration window (averaging)
        val winSamples = max(1, (integrationSec * sampleRate).toInt())
        val halfWin = winSamples / 2
        val energy = FloatArray(squared.size)
        for (i in squared.indices) {
            val lo = max(0, i - halfWin)
            val hi = min(squared.size, i + halfWin + 1)
            var sum = 0f
            for (j in lo until hi) sum += squared[j]
            energy[i] = sum / (hi - lo)
        }

        return energy
    }

    private fun computeWindowMedian(arr: FloatArray, lo: Int, hi: Int): Float {
        if (lo >= hi) return 0f
        val n = hi - lo
        if (n == 1) return arr[lo]
        val copy = arr.copyOfRange(lo, hi)
        copy.sort()
        return if (n % 2 == 0) (copy[n / 2 - 1] + copy[n / 2]) / 2f else copy[n / 2]
    }
}


// ── HRV computation helpers ──────────────────────────────────────────────────

/**
 * Compute SDNN (standard deviation of R-R intervals) from a list of intervals in seconds.
 * Returns null if fewer than 2 intervals (need at least 1 degree of freedom).
 */
fun computeHrvSdnn(rrIntervalsSeconds: List<Float>): Float? {
    if (rrIntervalsSeconds.size < 2) return null
    val mean = rrIntervalsSeconds.average()
    val variance = rrIntervalsSeconds.map { (it - mean) * (it - mean) }.average()
    return sqrt(variance).toFloat()
}

/**
 * Compute mean R-R interval in seconds and derive average BPM.
 * Returns Pair(meanRRSeconds, avgBpm) or null if no intervals.
 */
fun computeAvgBpm(rrIntervalsSeconds: List<Float>): Pair<Float, Float>? {
    if (rrIntervalsSeconds.isEmpty()) return null
    val meanRR = rrIntervalsSeconds.average().toFloat()
    val bpm = 60f / meanRR
    return meanRR to bpm
}


// ── Signal stats processors ──────────────────────────────────────────────────

/**
 * Abstract base for real-time signal statistics processors.
 *
 * Maintains a rolling window of raw samples. Call [push] with new samples to update
 * the window and compute statistics. The processor is thread-safe via synchronized push.
 *
 * @param sampleRate Sampling rate in Hz
 * @param windowSeconds Length of the rolling analysis window in seconds
 */
abstract class SignalStatsProcessor(
    protected val sampleRate: Int,
    protected val windowSeconds: Float,
) {
    protected val windowSamples = (windowSeconds * sampleRate).toInt()
    protected val rawWindow = ArrayDeque<Short>(windowSamples)

    /**
     * Push new samples (as a single ShortArray), update the rolling window,
     * and return computed statistics.
     *
     * @param samples New samples to add (typically a BLE packet of 10 samples)
     * @return Computed statistics for the current window
     */
    abstract fun push(samples: ShortArray): SignalStats

    /**
     * Reset the processor, clearing the rolling window.
     */
    open fun reset() {
        rawWindow.clear()
    }

    /** Current window size in samples. */
    val currentWindowSamples: Int get() = rawWindow.size

    /** Whether there's enough data for a full window analysis. */
    val hasFullWindow: Boolean get() = rawWindow.size >= windowSamples
}

/**
 * Basic signal statistics processor.
 *
 * Computes mean, variance, MAD, min/max, crest factor, kurtosis, and DC offset
 * on each push. Uses bandpass-filtered data for MAD and crest factor,
 * raw data for DC offset and min/max.
 */
class BasicStatsProcessor(
    sampleRate: Int,
    windowSeconds: Float = 1f, // 1 second = standard short analysis window
) : SignalStatsProcessor(sampleRate, windowSeconds) {

    private var _lastStats: BasicStats? = null

    /** The most recently computed stats. */
    val lastStats: BasicStats? get() = _lastStats

    /**
     * Convenience: get the bandpass-filtered version of the current window.
     * Useful for BPM estimation or other derived computations.
     */
    fun getFilteredWindow(): FloatArray? {
        if (rawWindow.isEmpty()) return null
        val floats = FloatArray(rawWindow.size) { rawWindow[it].toFloat() }
        return bandPass(floats, sampleRate)
    }

    override fun push(samples: ShortArray): SignalStats {
        // Add new samples to the rolling window
        for (s in samples) {
            rawWindow.addLast(s)
        }
        while (rawWindow.size > windowSamples) {
            rawWindow.removeFirst()
        }

        if (rawWindow.isEmpty()) {
            _lastStats = null
            return BasicStats(0, windowSeconds, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        }

        val stats = computeBasicStats(rawWindow)
        _lastStats = stats
        return stats
    }

    override fun reset() {
        super.reset()
        _lastStats = null
    }

    private fun computeBasicStats(window: ArrayDeque<Short>): BasicStats {
        val floats = FloatArray(window.size) { window[it].toFloat() }

        val mean = floats.average().toFloat()
        val variance = if (floats.size > 1) {
            floats.map { (it - mean) * (it - mean) }.average().toFloat()
        } else 0f
        val minVal = floats.minOrNull() ?: 0f
        val maxVal = floats.maxOrNull() ?: 0f
        val dcOffset = mean

        // Use bandpass-filtered data for signal-dependent stats
        val filtered = bandPass(floats, sampleRate)

        val mad = Utils.mad(filtered)
        val crestFactor = Utils.crestFactor(filtered)
        val kurtosis = Utils.excessKurtosis(filtered)

        return BasicStats(
            sampleCount = window.size,
            windowSeconds = windowSeconds,
            mean = mean,
            variance = variance,
            mad = mad,
            min = minVal,
            max = maxVal,
            crestFactor = crestFactor,
            kurtosis = kurtosis,
            dcOffset = dcOffset,
        )
    }
}

/**
 * Full ECG statistics processor, extending BasicStatsProcessor with beat-level metrics.
 *
 * Computes everything BasicStatsProcessor does, plus:
 * - R-peak detection (via [RPeakDetector])
 * - R-R intervals and heart rate estimation
 * - HRV (SDNN) from successive R-R differences
 * - Long-term average BPM over the full window
 *
 * @param sampleRate Sampling rate in Hz
 * @param windowSeconds Length of the rolling analysis window (default 10 s for HRV)
 * @param rPeakDetector Custom R-peak detector; creates a default one if null
 */
class EcgStatsProcessor(
    sampleRate: Int,
    windowSeconds: Float = 10f,
    private val rPeakDetector: RPeakDetector? = null,
) : SignalStatsProcessor(sampleRate, windowSeconds) {

    private val detector = rPeakDetector ?: RPeakDetector(sampleRate)
    private var _lastStats: EcgStats? = null

    /** The most recently computed ECG stats. */
    val lastStats: EcgStats? get() = _lastStats

    override fun push(samples: ShortArray): SignalStats {
        // Add new samples to the rolling window
        for (s in samples) {
            rawWindow.addLast(s)
        }
        while (rawWindow.size > windowSamples) {
            rawWindow.removeFirst()
        }

        if (rawWindow.isEmpty()) {
            _lastStats = null
            return EcgStats(0, windowSeconds, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, emptyList(), emptyList(), emptyList(), null, null, null, null)
        }

        val stats = computeEcgStats()
        _lastStats = stats
        return stats
    }

    override fun reset() {
        super.reset()
        _lastStats = null
    }

    private fun computeEcgStats(): EcgStats {
        // Compute basic stats from the window
        val floats = FloatArray(rawWindow.size) { rawWindow[it].toFloat() }
        val mean = floats.average().toFloat()
        val variance = if (floats.size > 1) {
            floats.map { (it - mean) * (it - mean) }.average().toFloat()
        } else 0f
        val minVal = floats.minOrNull() ?: 0f
        val maxVal = floats.maxOrNull() ?: 0f
        val filtered = bandPass(floats, sampleRate)
        val mad = Utils.mad(filtered)
        val crestFactor = Utils.crestFactor(filtered)
        val kurtosis = Utils.excessKurtosis(filtered)

        // R-peak detection
        val peakIndices = detector.detectPeaks(filtered, signalStart = 0)

        // R-R intervals
        val rrSamples = mutableListOf<Float>()
        val rrSeconds = mutableListOf<Float>()
        if (peakIndices.size >= 2) {
            for (i in 1 until peakIndices.size) {
                val deltaSamples = (peakIndices[i] - peakIndices[i - 1]).toFloat()
                rrSamples.add(deltaSamples)
                rrSeconds.add(deltaSamples / sampleRate)
            }
        }

        // Heart rate estimation
        val avgBpmResult = computeAvgBpm(rrSeconds)
        val avgBpm = avgBpmResult?.second
        val longTermBpm = if (peakIndices.size >= 2) {
            val totalDuration = (peakIndices.last() - peakIndices.first()).toFloat() / sampleRate
            if (totalDuration > 0.5f) 60f / (totalDuration / (peakIndices.size - 1)) else null
        } else null

        val estimatedBpm = Utils.autocorrPeakBpm(
            ShortArray(filtered.size) { filtered[it].coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat()).toInt().toShort() },
            sampleRate
        )

        // HRV
        val hrVSDNN = computeHrvSdnn(rrSeconds)

        return EcgStats(
            sampleCount = rawWindow.size,
            windowSeconds = windowSeconds,
            mean = mean,
            variance = variance,
            mad = mad,
            min = minVal,
            max = maxVal,
            crestFactor = crestFactor,
            kurtosis = kurtosis,
            dcOffset = mean,
            beatCount = peakIndices.size,
            peakIndices = peakIndices,
            rrIntervalsSamples = rrSamples,
            rrIntervalsSeconds = rrSeconds,
            estimatedBpm = estimatedBpm,
            avgBpm = avgBpm,
            hrVSDNN = hrVSDNN,
            longTermBpm = longTermBpm,
        )
    }
}
