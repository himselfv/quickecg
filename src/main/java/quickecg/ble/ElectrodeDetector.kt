package quickecg.ble

import quickecg.processing.BasicStatsProcessor
import quickecg.processing.Utils
import kotlin.math.abs

/**
 * Generic electrode connection detector with rolling-window signal analysis.
 *
 * - Rolling buffer per channel (up to 2 channels)
 * - Short-window (1 s) MAD-based connect detection
 * - Long-window (5 s) clipping-based disconnect detection
 * - BPM estimation via autocorrelation (every 500 ms)
 * - Channel metrics: DC offset, MAD, min/max, crest factor, kurtosis
 *
 * A [BasicStatsProcessor] handles all statistical computation; the detector
 * focuses on electrode state logic and BPM estimation.
 *
 * Subclass to implement device-specific detection logic.
 *
 * Instantiated per capture session (owns rolling buffers).
 * Call addSamples() on every packet; read electrodeStatus for the current result.
 *
 * Two window lengths are maintained in a single buffer:
 *   SHORT_WINDOW_SECONDS - used for connect/disconnect detection (1 s)
 *   LONG_WINDOW_SECONDS  - used for autocorrelation / BPM estimation (5 s)
 */
open class ElectrodeDetector(
    protected val sampleRate: Int,
    private val channelCount: Int,
) {

    companion object {
        const val SHORT_WINDOW_SECONDS = 1f
        const val LONG_WINDOW_SECONDS = 5f

        // Connect: filtered MAD above this = signal present
        private const val CONNECT_MAD_MIN = 30f

        // Disconnect: sample at floor/ceiling of ADC range
        private const val DISCONNECT_CLIP_THRESHOLD = 0.75f * Short.MAX_VALUE
        private const val DISCONNECT_CLIP_FRACTION = 0.80f
        private const val DISCONNECT_WINDOW_MS = 200
    }

    // ── Stats processor ────────────────────────────────────────────────────────

    /** Processor for basic channel statistics. Created internally if not provided. */
    private val processorA: BasicStatsProcessor = BasicStatsProcessor(sampleRate, SHORT_WINDOW_SECONDS)
    private val processorB: BasicStatsProcessor = BasicStatsProcessor(sampleRate, SHORT_WINDOW_SECONDS)

    // ── Rolling buffer ─────────────────────────────────────────────────────────

    /** Single buffer per channel - long enough for LONG_WINDOW_SECONDS. */
    protected val bufA = ArrayDeque<Short>()
    protected val bufB = ArrayDeque<Short>()

    /** How many channels must be connected for allConnected to return true. */
    private var requiredChannels: Int = channelCount
    private var _status: Utils.ElectrodeAnalysis? = null

    /** Global sample counter (incremented per packet push). Subclasses may use this. */
    protected var sampleCounter: Int = 0

    /** BPM estimation state for channel A. */
    private var lastBpmCalcTimeA = 0L
    private var lastBpmCalcTimeB = 0L
    private var cachedBpmA: Float? = null
    private var cachedBpmB: Float? = null
    private val bpmCalcIntervalMs = 500L

    val electrodeStatus: Utils.ElectrodeAnalysis? get() = _status

    // ── Public API ─────────────────────────────────────────────────────────────

    /** Switch detection mode (hysteresis). */
    private var forConnect: Boolean = true

    open fun setForConnect(value: Boolean) { forConnect = value }

    /** Set how many channels must be connected for allConnected to return true. */
    open fun setRequiredChannels(count: Int) { requiredChannels = count }

    /** Push new samples into the rolling buffers and recompute electrode status. */
    open fun addSamples(decoded: List<ShortArray>) {
        val longSamples = (LONG_WINDOW_SECONDS * sampleRate).toInt()

        fun push(buf: ArrayDeque<Short>, samples: ShortArray) {
            for (s in samples) buf.addLast(s)
            while (buf.size > longSamples) buf.removeFirst()
        }

        push(bufA, decoded[0])
        if (decoded.size > 1) push(bufB, decoded[1])

        _status = computeStatus()
    }

    open fun reset() {
        bufA.clear()
        bufB.clear()
        _status = null
        lastBpmCalcTimeA = 0L
        lastBpmCalcTimeB = 0L
        cachedBpmA = null
        cachedBpmB = null
        sampleCounter = 0
        processorA.reset()
        processorB.reset()
    }

    // ── Internal ───────────────────────────────────────────────────────────────

    /** Whether there's any buffered data ready for analysis. */
    val hasData: Boolean get() = bufA.isNotEmpty() || bufB.isNotEmpty()

    /** Recompute the rolling-window analysis without advancing the buffer. */
    fun refreshAnalysis(): Utils.ElectrodeAnalysis? {
        if (!hasData) return null
        return computeStatus()
    }

    private fun computeStatus(): Utils.ElectrodeAnalysis {
        val channels = mutableListOf(analyzeChannel(bufA, 0))
        if (channelCount > 1 && bufB.isNotEmpty()) channels.add(analyzeChannel(bufB, 1))
        return Utils.ElectrodeAnalysis(channels, requiredChannels)
    }

    private fun analyzeChannel(buf: ArrayDeque<Short>, idx: Int): Utils.ChannelAnalysis {
        // Push the buffer tail into the stats processor to get fresh basic stats
        val shortWindowSamples = (SHORT_WINDOW_SECONDS * sampleRate).toInt()
        val tail = buf.takeLast(shortWindowSamples.coerceAtMost(buf.size)).toShortArray()
        val processor = when (idx) {
            0 -> processorA
            1 -> processorB
        else -> null
        }
        processor?.push(tail)
        val stats = processor?.lastStats

        val window = buf.takeLast(shortWindowSamples.coerceAtMost(buf.size)).toShortArray()

        // DC offset from raw window (unfiltered)
        val dcOffset = window.map { it.toFloat() }.average().toFloat()
        val minVal = (window.minOrNull()?.toFloat() ?: Short.MIN_VALUE.toFloat())
        val maxVal = (window.maxOrNull()?.toFloat() ?: Short.MAX_VALUE.toFloat())

        val state = detectStateForChannel(window, stats?.mad ?: 0f, idx, sampleCounter)

        val autocorrBpm = computeBpm(buf, idx)

        return Utils.ChannelAnalysis(
            index = idx,
            state = state,
            dcOffset = dcOffset,
            mad = stats?.mad ?: 0f,
            min = minVal,
            max = maxVal,
            crestFactor = stats?.crestFactor ?: 0f,
            kurtosis = stats?.kurtosis ?: 0f,
            estimatedBpm = autocorrBpm,
        )
    }

    /** Compute BPM via autocorrelation, with time-based caching. */
    private fun computeBpm(buf: ArrayDeque<Short>, idx: Int): Float? {
        val longWindowSamples = (LONG_WINDOW_SECONDS * sampleRate).toInt()
        val now = System.currentTimeMillis()

        if (buf.size < longWindowSamples) return null

        return if (idx == 0) {
            if (now - lastBpmCalcTimeA >= bpmCalcIntervalMs) {
                lastBpmCalcTimeA = now
                cachedBpmA = estimateBpm(buf)
            }
            cachedBpmA
        } else {
            if (now - lastBpmCalcTimeB >= bpmCalcIntervalMs) {
                lastBpmCalcTimeB = now
                cachedBpmB = estimateBpm(buf)
            }
            cachedBpmB
        }
    }

    private fun estimateBpm(buf: ArrayDeque<Short>): Float? {
        // Bandpass-filter the buffer to remove DC drift / LF artifacts that
        // dominate raw autocorrelation and produce spurious "BPM" peaks.
        val filtered = quickecg.processing.bandPass(
            buf.map { it.toFloat() }.toFloatArray(),
            sampleRate
        )
        return Utils.autocorrPeakBpm(
            ShortArray(filtered.size) { filtered[it].coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat()).toInt().toShort() },
            sampleRate
        )
    }

    /**
     * Override to customize per-channel electrode state determination.
     * Default implementation uses the generic MAD/clipping detector.
     *
     * @param window short-window samples (1 second worth) for analysis
     * @param madVal median absolute deviation of the bandpass-filtered window
     * @param idx channel index (0 or 1)
     * @param totalSampleCount total samples received across all channels so far
     * @return detected electrode state
     */
    protected open fun detectStateForChannel(
        window: ShortArray,
        madVal: Float,
        idx: Int,
        totalSampleCount: Int,
    ): Utils.ElectrodeState {
        return if (forConnect) {
            if (madVal >= CONNECT_MAD_MIN) Utils.ElectrodeState.CONNECTED else Utils.ElectrodeState.DISCONNECTED
        } else {
            val subWindowSamples = (DISCONNECT_WINDOW_MS * sampleRate / 1000).coerceAtLeast(1)
            val tail = if (window.size >= subWindowSamples)
                window.copyOfRange(window.size - subWindowSamples, window.size) else window
            val clipped = tail.count { abs(it.toInt().toDouble()) >= DISCONNECT_CLIP_THRESHOLD }
            if (clipped.toFloat() / tail.size >= DISCONNECT_CLIP_FRACTION)
                Utils.ElectrodeState.DISCONNECTED
            else
                Utils.ElectrodeState.CONNECTED
        }
    }
}
