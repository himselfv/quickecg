package quickecg.processing

import kotlin.math.min

/**
 * Batch analyzer for PQRST interval statistics across arbitrary signal spans.
 *
 * Designed for post-recording analysis (RecordingStatsScreen). Processes a complete
 * signal in one pass, detects all heartbeats, measures intervals, and aggregates
 * min/max/avg statistics.
 *
 * Usage:
 * ```kotlin
 * val analyzer = EcgIntervalAnalyzer(sampleRate = 300)
 * val intervals = analyzer.analyze(signalA, signalB = null)
 * // or for 6-lead (dual-lead):
 * val intervals = analyzer.analyze(signalA, signalB)
 * ```
 *
 * @param sampleRate Sampling rate in Hz (300 or 600 typical for Kardia)
 * @param minBeatCount Minimum beats required for reliable statistics (default 5)
 * @param rPeakDetector Optional pre-configured R-peak detector
 */
class EcgIntervalAnalyzer(
    private val sampleRate: Int,
    private val minBeatCount: Int = 5,
    rPeakDetector: RPeakDetector? = null,
) {
    private val landmarkFinder = PqrstLandmarkFinder(sampleRate, rPeakDetector)

    /**
     * Analyze the given signal span and return aggregated PQRST interval statistics.
     *
     * @param signalA Primary lead signal (required)
     * @param signalB Secondary lead signal (nullable; used for R-peak detection
     *                enhancement when available, but statistics are computed on signal A)
     * @return [PqrstIntervals] with aggregated min/max/avg for all measured intervals
     */
    fun analyze(signalA: ShortArray, signalB: ShortArray? = null): PqrstIntervals {
        if (signalA.isEmpty()) {
            return emptyStats(0)
        }

        // If we have a second lead, concatenate for R-peak detection (improves robustness)
        val combinedSignal = if (signalB != null && signalB.isNotEmpty()) {
            combineLeads(signalA, signalB)
        } else {
            signalA
        }

        // Detect all beats
        val beats = landmarkFinder.findAll(combinedSignal)
        if (beats.isEmpty()) {
            return emptyStats(0)
        }

        // Compute statistics across all beats
        val rrValues = mutableListOf<Float>()
        val qrsValues = mutableListOf<Float>()
        val pqValues = mutableListOf<Float>()
        val qtValues = mutableListOf<Float>()
        val qtcorValues = mutableListOf<Float>()
        val prValues = mutableListOf<Float>()

        for (beat in beats) {
            beat.rrMs?.let(rrValues::add)
            beat.qrsMs?.let(qrsValues::add)
            beat.pqMs?.let(pqValues::add)
            beat.qtMs?.let(qtValues::add)
            beat.qtcorMs?.let(qtcorValues::add)
            beat.prMs?.let(prValues::add)
        }

        return PqrstIntervals(
            beatCount = beats.size,
            rr = toStats(rrValues),
            qrs = toStats(qrsValues),
            p = IntervalStats.empty(), // P duration (onset to offset) not supported in simple model
            pq = toStats(pqValues),
            qt = toStats(qtValues),
            qtcor = toStats(qtcorValues),
            pr = toStats(prValues),
        )
    }

    /**
     * Analyze a float signal directly (useful when signal has already been filtered).
     */
    fun analyzeFloat(signal: FloatArray, sampleRate: Int = this.sampleRate): PqrstIntervals {
        if (signal.isEmpty()) return emptyStats(0)
        val shorts = ShortArray(signal.size) {
            signal[it].toInt().toShort()
        }
        return analyze(shorts)
    }

    private fun combineLeads(a: ShortArray, b: ShortArray): ShortArray {
        // Average the two leads sample-by-sample for better R-peak detection
        val len = min(a.size, b.size)
        return ShortArray(len) { i ->
            ((a[i].toFloat() + b[i].toFloat()) / 2f).toInt().toShort()
        }
    }

    private fun toStats(values: List<Float>): IntervalStats {
        if (values.isEmpty()) return IntervalStats.empty()
        return IntervalStats(
            count = values.size,
            minMs = values.minOrNull(),
            maxMs = values.maxOrNull(),
            avgMs = values.average().toFloat(),
        )
    }

    private fun emptyStats(beatCount: Int): PqrstIntervals {
        return PqrstIntervals(
            beatCount = beatCount,
            rr = IntervalStats.empty(),
            qrs = IntervalStats.empty(),
            p = IntervalStats.empty(),
            pq = IntervalStats.empty(),
            qt = IntervalStats.empty(),
            qtcor = IntervalStats.empty(),
            pr = IntervalStats.empty(),
        )
    }

    /**
     * Check if the analysis results are statistically reliable.
     *
     * @return true if enough beats were detected for meaningful statistics
     */
    fun isReliable(intervals: PqrstIntervals): Boolean {
        return intervals.beatCount >= minBeatCount
    }
}
