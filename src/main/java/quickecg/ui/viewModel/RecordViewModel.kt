package quickecg.ui.viewModel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import quickecg.BuildCfg
import quickecg.MainApplication
import quickecg.ble.BleManager
import quickecg.ble.CaptureMode
import quickecg.ble.DeviceInfo
import quickecg.ble.KardiaDevice
import quickecg.ble.KardiaProtocol
import quickecg.data.SettingsRepository
import quickecg.data.model.RecordingMeta
import quickecg.processing.Utils
import quickecg.recording.Recorder

/**
 * Thin ViewModel. Combines BleManager (connection axis) + Recorder (capture axis).
 * The screen reads one or both flows and renders accordingly.
 */
class RecordViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MainApplication
    val bleManager: BleManager = app.bleManager
    val recorder = Recorder(application, bleManager, viewModelScope)
    private val settingsRepository = SettingsRepository(application)

    val bleState: StateFlow<BleManager.BleState> = bleManager.state
    val deviceInfo: StateFlow<DeviceInfo?> = bleManager.device
    val recState: StateFlow<Recorder.State> = recorder.state
    val electrodeStatus: StateFlow<Utils.ElectrodeAnalysis?> = recorder.electrodeStatus
    val elapsedMs: StateFlow<Long> = recorder.elapsedMs
    val waveformA: StateFlow<List<Short>> = recorder.waveformA
    val waveformB: StateFlow<List<Short>?> = recorder.waveformB

    /** User's mode choice: lead count + sample rate. Always starts as 6-lead 300Hz (no persistency).
     *  This is what the device will be opened in; once it's open, the lead count part only
     *  decides what's shown/saved unless a 1-lead stream has to be upgraded (see toggleLeadMode). */
    private val _selectedMode = MutableStateFlow(CaptureMode(channelCount = 2, sampleRate = 300, label = "6-lead 300Hz"))
    val selectedMode: StateFlow<CaptureMode> = _selectedMode.asStateFlow()

    companion object { private const val TAG = BuildCfg.TAG+"VM" }

    init {
        settingsRepository.settings.onEach { recorder.settings = it }.launchIn(viewModelScope)

        bleManager.state.onEach { state ->
            Log.d(TAG, "bleState -> $state")
            when (state) {
                BleManager.BleState.OPEN -> recorder.start(bleManager.openMode ?: _selectedMode.value)
                BleManager.BleState.IDLE -> {
                    recorder.reset()
                    // Device was lost — restart scan if not in REVIEW (user decides)
                    if (recorder.state.value !is Recorder.State.REVIEW) {
                        bleManager.startScan()
                    }
                }
                else -> {}
            }
        }.launchIn(viewModelScope)

        bleManager.discoveredDevices.onEach { devices ->
            if (bleManager.state.value == BleManager.BleState.SCANNING && devices.isNotEmpty()) {
                Log.d(TAG, "auto-connecting to ${devices.first().device.name}")
                bleManager.openDevice(devices.first(), _selectedMode.value)
            }
        }.launchIn(viewModelScope)

        recorder.state.onEach { state ->
            if (state is Recorder.State.REVIEW) {
                bleManager.closeDevice()
            }
        }.launchIn(viewModelScope)
    }

    private fun setSelectedMode(mode: CaptureMode) {
        _selectedMode.value = mode
        recorder.sixLead = mode.channelCount == 2
        bleManager.updateTriggerMode(mode)   // no-op unless CONNECTING/OPENING
    }

    private fun modeOf(sixLead: Boolean, is600: Boolean): CaptureMode {
        val (ch, sr) = when {
            sixLead && is600 -> Pair(2, 600)
            sixLead -> Pair(2, 300)
            is600 -> Pair(1, 600)
            else -> Pair(1, 300)
        }
        val label = when (ch) {
            1 -> if (sr == 600) "1-lead 600Hz" else "1-lead 300Hz"
            2 -> if (sr == 600) "6-lead 600Hz" else "6-lead 300Hz"
            else -> "$ch-ch $sr Hz"
        }
        return CaptureMode(channelCount = ch, sampleRate = sr, label = label)
    }

    /** Toggle between 1-lead and 6-lead mode.
     *
     *  Before the device is open: just changes the mode it will be opened in.
     *  Device streaming 6-lead (or reviewing a 6-lead capture): only shows/hides stream B
     *    (handled by Recorder.sixLead; a hidden B is dropped on save).
     *  Device streaming 1-lead and 6-lead requested while capturing: re-trigger the open device
     *    in 6-lead mode and restart the capture (it can't be continued in a different format).
     */
    fun toggleLeadMode() {
        val cur = _selectedMode.value
        val newMode = modeOf(sixLead = cur.channelCount == 1, is600 = cur.sampleRate == 600)
        setSelectedMode(newMode)

        val streaming = bleManager.openMode
        val capturing = recorder.state.value.let {
            it is Recorder.State.WAITING_ELECTRODES || it is Recorder.State.RECORDING
        }
        if (bleManager.state.value == BleManager.BleState.OPEN && capturing
            && streaming != null && streaming.channelCount < newMode.channelCount) {
            Log.d(TAG, "toggleLeadMode: re-triggering device in ${newMode.label}")
            if (bleManager.sendTrigger(newMode)) recorder.start(newMode)
        }
    }

    /** Toggle 600Hz sample rate. Only enabled in the UI before the device is open. */
    fun toggleSampleRate600() {
        val cur = _selectedMode.value
        setSelectedMode(modeOf(sixLead = cur.channelCount == 2, is600 = cur.sampleRate != 600))
    }

    fun setModeFromIntent(extraMode: String) {
        KardiaProtocol.CaptureMode.fromTriggerCode(extraMode)?.let {
            setSelectedMode(KardiaDevice.fromProtocolMode(it))
        }
    }

    fun stop() = recorder.stop()
    // REVIEW closes the device; scanning resumes once the user has decided.
    fun accept(): RecordingMeta? = recorder.accept().also { bleManager.startScan() }
    fun retake() { recorder.retake(); bleManager.startScan() }
    fun disconnect() = bleManager.closeDevice()

    fun wantsBackButton(): Boolean {
        return when (recorder.state.value) {
            is Recorder.State.REVIEW -> true
            Recorder.State.RECORDING -> true
            else -> false
        }
    }

    /**
     * Called by the back button while the record screen is active and wantsBackButton() is true.
     */
    fun handleBackButton() {
        when (recorder.state.value) {
            is Recorder.State.REVIEW -> { retake() }
            Recorder.State.RECORDING -> { stop() }
            else -> {}
        }
    }

    override fun onCleared() {
        super.onCleared()
        recorder.reset()
    }
}
