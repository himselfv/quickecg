package quickecg.recording

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import quickecg.ble.BleManager
import quickecg.ble.CaptureMode
import quickecg.data.AppSettings
import quickecg.data.RecordingIndex
import quickecg.data.model.RecordingMeta
import quickecg.data.model.RecordingStatus
import quickecg.processing.Utils

/**
 * Owns the full capture pipeline:
 *   bleManager.ecgPackets → raw file + waveform
 *   bleManager.electrodeStatus → electrode gating.
 *
 * All electrode detection is performed by the active DeviceHandler; Recorder subscribes to
 * the manager's mirrored analysis (stable across sessions) and makes the state machine
 * decisions based on it.
 *
 * State: IDLE → WAITING_ELECTRODES → RECORDING → REVIEW
 */
class Recorder(
    private val context: Context,
    private val bleManager: BleManager,
    private val scope: CoroutineScope
) {

    sealed class State {
        object IDLE : State()
        object WAITING_ELECTRODES : State()
        object RECORDING : State()
        data class REVIEW(val status: RecordingStatus, val durationMs: Long) : State()
    }

    private companion object {
        /**
         * Minimum interval between live waveform StateFlow updates. Each update triggers a
         * Compose recomposition that reruns detrend/denoise over the full visible buffer, so
         * emitting on every ~16-33ms BLE packet would redo that work far more often than the
         * screen can actually show. Lower for smoother live scrolling at the cost of more CPU.
         */
        const val WAVEFORM_UPDATE_INTERVAL_MS = 100L
    }

    private val _state = MutableStateFlow<State>(State.IDLE)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Aggregated electrode status, derived from BleManager.electrodeStatus. */
    private val _electrodeStatus = MutableStateFlow<Utils.ElectrodeAnalysis?>(null)
    val electrodeStatus: StateFlow<Utils.ElectrodeAnalysis?> = _electrodeStatus.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    private val _waveformA = MutableStateFlow<List<Short>>(emptyList())
    val waveformA: StateFlow<List<Short>> = _waveformA.asStateFlow()

    private val _waveformB = MutableStateFlow<List<Short>?>(null)
    val waveformB: StateFlow<List<Short>?> = _waveformB.asStateFlow()

    /** Mode the device is streaming in (decoding + raw file format). */
    private var mode: CaptureMode = CaptureMode(2, 300, "2-lead 300Hz")

    /** Capture settings (duration, electrode gating). Kept up to date by the ViewModel. */
    var settings = AppSettings()

    /** User's lead choice. When false, stream B (if streamed) is hidden: it doesn't gate
     *  electrode detection and is dropped on save. It is still collected so it can be shown again. */
    var sixLead: Boolean = true
        set(value) {
            field = value
            // Re-evaluate the current analysis against the new required channel count.
            applyElectrodeAnalysis(bleManager.electrodeStatus.value)
        }

    // Recording state
    private var rawWriter: RawFileFormat.Handle? = null
    /** Captured at start(): the device is already closed by the time the user saves. */
    private var deviceSerial: String? = null

    private var startTimeMs: Long = 0L
    private var samplesRecorded: Int = 0

    private var packetJob: Job? = null
    private val index = RecordingIndex(context)

    // Samples accumulated since the last waveform StateFlow flush (see WAVEFORM_UPDATE_INTERVAL_MS).
    private val pendingA = mutableListOf<Short>()
    private val pendingB = mutableListOf<Short>()
    private var lastWaveformFlushMs: Long = 0L

    init {
        packetJob = bleManager.ecgPackets.onEach { decoded ->
            if (_state.value is State.WAITING_ELECTRODES || _state.value is State.RECORDING) {
                onPacket(decoded)
            }
        }.launchIn(scope)

        // Electrode analysis is mirrored by BleManager, so this single stable subscription
        // covers every device handler and every session.
        bleManager.electrodeStatus.onEach { applyElectrodeAnalysis(it) }.launchIn(scope)
    }

    // ── Public API ──────────────────────────────────────────────────────────

    /**
     * Begin a fresh capture of a device streaming in [captureMode]. Call when BleManager
     * reaches OPEN, or after re-triggering the open device in another mode — any capture
     * in progress is discarded. Ignored in REVIEW (the user decides first).
     */
    fun start(captureMode: CaptureMode) {
        if (_state.value is State.REVIEW) return
        rawWriter?.delete()
        cleanUp()
        mode = captureMode
        deviceSerial = bleManager.device.value?.serial

        lastWaveformFlushMs = System.currentTimeMillis()
        if (settings.waitForElectrodes) _state.value = State.WAITING_ELECTRODES else beginRecording()
        // cleanUp() wiped the mirror, and the handler only re-publishes on electrode state changes.
        // Re-apply the current analysis so the gate sees it; ignore a stale one from another mode.
        applyElectrodeAnalysis(bleManager.electrodeStatus.value?.takeIf { it.channels.size == captureMode.channelCount })
    }

    /** User or auto: stop a running recording and move to REVIEW. */
    fun stop() {
        if (_state.value !is State.RECORDING) return
        finalizeFile(RecordingStatus.COMPLETE)
    }

    /**
     * Call when BleManager drops to IDLE (device lost).
     * Ignored if we are already in REVIEW — user decides what to do with the recording.
     */
    fun reset() {
        if (_state.value is State.REVIEW) return
        abortCapture()
    }

    /** User accepts the recording — persist it, return the saved meta. */
    fun accept(): RecordingMeta? {
        val s = _state.value as? State.REVIEW ?: return null
        val meta = persistRecording(s.durationMs, s.status)
        cleanUp()
        _state.value = State.IDLE
        return meta
    }

    /** User discards the recording. */
    fun retake() {
        if (_state.value !is State.REVIEW) return
        rawWriter?.delete()
        cleanUp()
        _state.value = State.IDLE
    }

    // ── Electrode processing ────────────────────────────────────────────────

    private fun applyElectrodeAnalysis(analysis: Utils.ElectrodeAnalysis?) {
        if (analysis == null) {
            _electrodeStatus.value = null
            return
        }
        // Only the leads the user chose to capture must be connected.
        val required = if (sixLead) mode.channelCount else 1
        val gated = if (analysis.requiredChannelCount == required) analysis
            else Utils.ElectrodeAnalysis(analysis.channels, required)
        _electrodeStatus.value = gated

        when (_state.value) {
            is State.WAITING_ELECTRODES -> {
                if (!settings.waitForElectrodes || gated.allConnected) {
                    beginRecording()
                }
            }
            is State.RECORDING -> {
                if (settings.abortOnElectrodeRemoval && gated.anyDisconnected) {
                    val elapsed = System.currentTimeMillis() - startTimeMs
                    if (elapsed < settings.gracePeriodSeconds * 1000L) {
                        silentCancel()
                    } else {
                        abortCapture()
                    }
                }
            }
            else -> {}
        }
    }

    // ── Packet processing ───────────────────────────────────────────────────

    private fun onPacket(decoded: List<ShortArray>) {
        if (decoded.isEmpty()) return
        rawWriter?.writeSamples(decoded)
        samplesRecorded += decoded[0].size
        _elapsedMs.value = System.currentTimeMillis() - startTimeMs

        updateWaveform(decoded)

        val targetSamples = mode.sampleRate * settings.recordingDurationSeconds
        if (samplesRecorded >= targetSamples) finalizeFile(RecordingStatus.COMPLETE)
    }

    // ── Waveform ─────────────────────────────────────────────────────────────

    // Buffers incoming samples and only pushes to the StateFlow (i.e. triggers a UI
    // recomposition) every WAVEFORM_UPDATE_INTERVAL_MS, instead of on every BLE packet.
    private fun updateWaveform(decoded: List<ShortArray>) {
        pendingA.addAll(decoded[0].asList())
        if (decoded.size > 1) {
            pendingB.addAll(decoded[1].asList())
        }

        val now = System.currentTimeMillis()
        if (now - lastWaveformFlushMs >= WAVEFORM_UPDATE_INTERVAL_MS) {
            flushWaveform()
            lastWaveformFlushMs = now
        }
    }

    /** Push any buffered samples to the waveform StateFlow immediately. */
    private fun flushWaveform() {
        if (pendingA.isEmpty() && pendingB.isEmpty()) return
        if (pendingA.isNotEmpty()) {
            _waveformA.value = _waveformA.value + pendingA
            pendingA.clear()
        }
        if (pendingB.isNotEmpty()) {
            _waveformB.value = (_waveformB.value ?: emptyList()) + pendingB
            pendingB.clear()
        }
    }

    // ── Recording lifecycle ──────────────────────────────────────────────────

    private fun beginRecording() {
        rawWriter = RawFileFormat.open(context, mode.sampleRate, mode.channelCount)
        startTimeMs = System.currentTimeMillis()
        samplesRecorded = 0
        _elapsedMs.value = 0L
        // Tell the device handler to switch detection to disconnect mode.
        bleManager.deviceHandler?.setRecordingMode(true)
        _state.value = State.RECORDING
    }

    private fun finalizeFile(status: RecordingStatus) {
        flushWaveform()
        rawWriter?.close()
        val elapsed = System.currentTimeMillis() - startTimeMs
        _elapsedMs.value = elapsed
        _state.value = State.REVIEW(status, elapsed)
    }

    private fun abortCapture() {
        flushWaveform()
        if (_state.value is State.RECORDING) {
            val elapsed = System.currentTimeMillis() - startTimeMs
            rawWriter?.close()
            _state.value = State.REVIEW(RecordingStatus.ABORTED, elapsed)
        } else {
            rawWriter?.delete()
            rawWriter = null
            _state.value = State.IDLE
        }
    }

    // Electrode lost within grace period — silently cancel, keep device open, resume waiting
    private fun silentCancel() {
        rawWriter?.delete()
        rawWriter = null
        samplesRecorded = 0
        _elapsedMs.value = 0L
        // Switch back to connect-mode detection.
        bleManager.deviceHandler?.setRecordingMode(false)
        pendingA.clear()
        pendingB.clear()
        _state.value = State.WAITING_ELECTRODES
    }

    private fun persistRecording(durationMs: Long, status: RecordingStatus): RecordingMeta {
        val writer = rawWriter ?: throw IllegalStateException("No raw writer for persist")
        // 6-lead stream with 1-lead chosen at save time: rewrite the file without stream B.
        val dropB = !sixLead && mode.channelCount == 2
        if (dropB) RawFileFormat.dropChannelB(writer.path)

        val meta = RecordingMeta(
            id = writer.id,
            timestamp = writer.id,
            durationMs = durationMs,
            sampleRate = mode.sampleRate,
            channelCount = if (dropB) 1 else mode.channelCount,
            sampleCount = samplesRecorded,
            rawFile = writer.path,
            status = status,
            deviceSerial = deviceSerial,
            bpm = null
        )
        index.add(meta)
        return meta
    }

    private fun cleanUp() {
        rawWriter = null
        samplesRecorded = 0
        _elapsedMs.value = 0L
        _electrodeStatus.value = null
        _waveformA.value = emptyList()
        _waveformB.value = null
        pendingA.clear()
        pendingB.clear()
    }
}
