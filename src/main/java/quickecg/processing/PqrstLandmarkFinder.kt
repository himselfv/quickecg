package quickecg.processing

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Detects P, Q, R, S, T wave landmarks in a single-lead ECG signal.
 *
 * Pipeline:
 *   1. R-peaks via [RPeakDetector] (QRS energy operator)
 *   2. Q trough — local minimum before R in QRS-enhanced signal
 *   3. S trough — local minimum after R in QRS-enhanced signal
 *   4. P peak   — local maximum before QRS in low-frequency bandpass (0.5–8 Hz)
 *   5. T peak   — local maximum after QRS in low-frequency bandpass (0.5–8 Hz)
 *
 * All sample indices are relative to the start of the input signal.
 * Missing landmarks are reported as null (e.g. noisy P-wave, flat T-wave).
 *
 * @param sampleRate Sampling rate in Hz
 * @param rPeakDetector R-peak detector; a default one is created if null
 */
class PqrstLandmarkFinder(
    private val sampleRate: Int,
    rPeakDetector: RPeakDetector?,
) {
    private val rDetector = rPeakDetector ?: RPeakDetector(sampleRate)

    /**
     * Detect all PQRST landmarks for every R-peak in the signal.
     *
     * @param rawSignal Raw ECG samples (ShortArray)
     * @return List of [DetectedBeat], one per detected R-peak
     */
    fun findAll(rawSignal: ShortArray): List<DetectedBeat> {
        if (rawSignal.isEmpty()) return emptyList()

        // Convert to float for processing
        val signal = FloatArray(rawSignal.size) { rawSignal[it].toFloat() }

        // Precompute filtered versions
        val qrsEnhanced = bandPass(signal, sampleRate, 5f, 20f)   // QRS detail
        val lowFreq     = bandPass(signal, sampleRate, 0.5f, 8f)  // P & T waves
        val baseline    = bandPass(signal, sampleRate, 0.1f, 1f)   // baseline wander

        // Remove baseline wander from the raw signal for landmark searches
        val cleaned = FloatArray(signal.size) { i -> signal[i] - baseline[i] }

        // Detect R-peaks on the QRS-enhanced signal
        val rPeaks = rDetector.detectPeaks(qrsEnhanced, signalStart = 0)
        if (rPeaks.isEmpty()) return emptyList()

        // Also get R-peaks on the cleaned signal for more robust detection
        val rPeaksCleaned = rDetector.detectPeaks(cleaned, signalStart = 0)

        // Use whichever has more peaks (usually they're similar)
        val rIndices = if (rPeaksCleaned.size > rPeaks.size) rPeaksCleaned else rPeaks

        // Merge nearby peaks (within 150 ms) — keep the stronger one
        val mergedR = mergeRPeaks(rPeaks, rPeaksCleaned, sampleRate)

        if (mergedR.isEmpty()) return emptyList()

        return mergedR.map { rIdx ->
            detectLandmarks(signal, qrsEnhanced, lowFreq, cleaned, rIdx, mergedR, sampleRate)
        }
    }

    /**
     * Merge R-peak lists from two detectors, keeping the stronger peak when they're close.
     */
    private fun mergeRPeaks(
        peaksA: List<Int>,
        peaksB: List<Int>,
        sampleRate: Int,
    ): List<Int> {
        val result = mutableListOf<Int>()
        val usedB = BooleanArray(peaksB.size)
        val mergeWindow = (sampleRate * 0.15f).toInt() // 150 ms

        for (ra in peaksA) {
            var bestB = -1
            var bestDist = Int.MAX_VALUE
            for (j in peaksB.indices) {
                if (usedB[j]) continue
                val dist = abs(ra - peaksB[j])
                if (dist < mergeWindow && dist < bestDist) {
                    bestB = j
                    bestDist = dist
                }
            }
            if (bestB >= 0 && bestDist < mergeWindow / 2) {
                result.add(peaksB[bestB]) // prefer the enhanced signal's peak
                usedB[bestB] = true
            } else {
                result.add(ra)
            }
        }
        // Add remaining unmerged peaks from B
        for (j in peaksB.indices) {
            if (!usedB[j]) result.add(peaksB[j])
        }
        result.sort()
        return result
    }

    /**
     * Detect Q, P, S, T landmarks around a given R-peak.
     */
    private fun detectLandmarks(
        signal: FloatArray,
        qrsEnhanced: FloatArray,
        lowFreq: FloatArray,
        cleaned: FloatArray,
        rIdx: Int,
        allRPeaks: List<Int>,
        sampleRate: Int,
    ): DetectedBeat {
        val rrInterval = if (rIdx > 0) {
            (allRPeaks.indexOf(rIdx).let { i ->
                if (i > 0) (rIdx - allRPeaks[i - 1]).toFloat() else null
            })
        } else null
        val rrMs = rrInterval?.let { it * 1000f / sampleRate }

        // ── Q: local minimum before R, in the QRS-enhanced signal ──
        val qWindowStart = max(0, rIdx - (sampleRate * 0.05f).toInt()) // max 50 ms before
        val qWindowEnd = max(qWindowStart, rIdx - (sampleRate * 0.01f).toInt()) // at least 10 ms before R
        val qIdx = if (qWindowEnd < rIdx) findLocalMin(cleaned, qWindowStart, qWindowEnd) else null

        // ── S: local minimum after R ──
        val nextR = allRPeaks.indexOf(rIdx).let { i ->
            if (i + 1 < allRPeaks.size) allRPeaks[i + 1] else signal.size
        }
        val sWindowStart = rIdx + (sampleRate * 0.01f).toInt()
        val sWindowEnd = min(nextR - (sampleRate * 0.01f).toInt(), rIdx + (sampleRate * 0.05f).toInt())
        val sIdx = if (sWindowStart < sWindowEnd) findLocalMaxInverted(cleaned, sWindowStart, sWindowEnd) else null

        // ── P: local maximum before QRS onset, in the low-frequency signal ──
        // Search window: from 200 ms before Q (or R if no Q) to just before Q
        val pSearchStart = max(0, (qIdx ?: rIdx) - (sampleRate * 0.2f).toInt())
        val pSearchEnd = max(pSearchStart, (qIdx ?: rIdx) - (sampleRate * 0.02f).toInt())
        val pIdx = if (pSearchEnd > pSearchStart) findLocalMax(lowFreq, pSearchStart, pSearchEnd) else null

        // ── T: local maximum after QRS, in the low-frequency signal ──
        // Search window: from end of S (or R if no S) to 80 ms before next R
        val tSearchStart = rIdx + (sampleRate * 0.05f).toInt() // 50 ms after R
        val tSearchEnd = min(nextR - (sampleRate * 0.08f).toInt(), rIdx + (sampleRate * 0.35f).toInt())
        val tIdx = if (tSearchStart < tSearchEnd) findLocalMax(lowFreq, tSearchStart, tSearchEnd) else null

        // ── Compute intervals ──
        fun sampleToMs(a: Int?, b: Int?): Float? = when {
            a == null || b == null -> null
            else -> abs(b - a) * 1000f / sampleRate
        }

        val qrsMs = sampleToMs(qIdx, sIdx)
        val pMs = null // P duration requires P-onset and P-offset — not supported in this simple model
        val pqMs = sampleToMs(pIdx, rIdx)
        val qtMs = sampleToMs(qIdx ?: rIdx, tIdx)
        val prMs = sampleToMs(pIdx, rIdx)

        // QTc via Bazett's formula
        val qtcorMs = when {
            qtMs != null && rrMs != null && rrMs > 0f -> {
                val rrSec = rrMs / 1000f
                qtMs / sqrt(rrSec)
            }
            else -> null
        }

        return DetectedBeat(
            qSample = qIdx,
            pSample = pIdx,
            rSample = rIdx,
            sSample = sIdx,
            tSample = tIdx,
            rrMs = rrInterval?.let { it * 1000f / sampleRate },
            qrsMs = qrsMs,
            pMs = pMs,
            pqMs = pqMs,
            qtMs = qtMs,
            qtcorMs = qtcorMs,
            prMs = prMs,
        )
    }

    /**
     * Find the index of the local minimum in signal[lo..hi].
     * Returns lo if no clear minimum is found.
     */
    private fun findLocalMin(signal: FloatArray, lo: Int, hi: Int): Int {
        if (lo >= hi) return lo
        var minIdx = lo
        var minVal = signal[lo]
        for (i in (lo + 1)..hi) {
            if (signal[i] < minVal) {
                minVal = signal[i]
                minIdx = i
            }
        }
        return minIdx
    }

    /**
     * Find the index of the local maximum in signal[lo..hi] (equivalent to min of inverted signal).
     * Returns lo if no clear maximum is found.
     */
    private fun findLocalMaxInverted(signal: FloatArray, lo: Int, hi: Int): Int {
        if (lo >= hi) return lo
        var maxIdx = lo
        var maxVal = signal[lo]
        for (i in (lo + 1)..hi) {
            if (signal[i] > maxVal) {
                maxVal = signal[i]
                maxIdx = i
            }
        }
        return maxIdx
    }

    /**
     * Find the index of the local maximum in signal[lo..hi].
     * Returns lo if no clear maximum is found.
     */
    private fun findLocalMax(signal: FloatArray, lo: Int, hi: Int): Int {
        if (lo >= hi) return lo
        var maxIdx = lo
        var maxVal = signal[lo]
        for (i in (lo + 1)..hi) {
            if (signal[i] > maxVal) {
                maxVal = signal[i]
                maxIdx = i
            }
        }
        return maxIdx
    }
}

/**
 * All detected landmarks and computed intervals for a single heartbeat.
 *
 * Landmark sample indices are relative to the start of the analyzed signal.
 * Interval fields are in milliseconds; null when the required landmarks
 * were not both detected.
 */
data class DetectedBeat(
    val qSample: Int?,
    val pSample: Int?,
    val rSample: Int,
    val sSample: Int?,
    val tSample: Int?,
    val rrMs: Float?,
    val qrsMs: Float?,
    val pMs: Float?,
    val pqMs: Float?,
    val qtMs: Float?,
    val qtcorMs: Float?,
    val prMs: Float?,
) {
    /** Number of interval types successfully measured for this beat. */
    val measuredCount: Int
        get() = listOf(rrMs, qrsMs, pqMs, qtMs, qtcorMs, prMs).count { it != null }
}
