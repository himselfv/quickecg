package quickecg.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.le.ScanResult
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import quickecg.ble.BleManager.Companion.findChar
import quickecg.ble.BleManager.Companion.readAsString
import quickecg.data.model.Recording
import quickecg.processing.Utils
import java.util.UUID

/**
 * Kardia 6L device handler implementation.
 *
 * Encapsulates all Kardia-specific logic:
 * - Device identification (service UUID, name matching)
 * - Connection info reading (device info, battery)
 * - Trigger command building and sending
 * - CCCD configuration (ECG notifications, status indications)
 * - Packet decoding (20-byte → per-channel ShortArrays)
 * - Electrode detection (via KardiaElectrodeDetector, extends ElectrodeDetector)
 *
 * Uses KardiaProtocol for UUIDs, trigger generation, and constants.
 * Exposes a generic DeviceHandler interface for BleManager.
 */
class KardiaDevice : DeviceHandler {

    companion object {
        private const val TAG = "KardiaDevice"

        /** All Kardia-supported capture modes, generated from the protocol enum. */
        fun supportedModes(): List<CaptureMode> = KardiaProtocol.CaptureMode.values().map(::fromProtocolMode)

        /** Convert a KardiaProtocol.CaptureMode enum to the generic CaptureMode. */
        fun fromProtocolMode(mode: KardiaProtocol.CaptureMode): CaptureMode {
            return CaptureMode(
                channelCount = mode.channelCount,
                sampleRate = mode.sampleRate,
                label = mode.label,
            )
        }

        /** Convert the generic CaptureMode back to a KardiaProtocol.CaptureMode enum. */
        internal fun toProtocolMode(mode: CaptureMode): KardiaProtocol.CaptureMode {
            return when (mode.channelCount) {
                1 -> when (mode.sampleRate) {
                    600 -> KardiaProtocol.CaptureMode.SINGLE_LEAD_600HZ
                    else -> KardiaProtocol.CaptureMode.SINGLE_LEAD_300HZ
                }
                else -> when (mode.sampleRate) {
                    600 -> KardiaProtocol.CaptureMode.DUAL_LEAD_600HZ
                    else -> KardiaProtocol.CaptureMode.DUAL_LEAD_300HZ
                }
            }
        }

        /** Check if a scanned device matches Kardia characteristics. */
        fun matches(result: ScanResult): Boolean {
            val name = result.device.name ?: return false
            val hasUuid = result.scanRecord?.serviceUuids?.any {
                it.uuid == KardiaProtocol.KARDIA_SERVICE_UUID
            } == true
            val matchesName = name.contains("Kardia", ignoreCase = true) ||
                name.contains("K6LMax", ignoreCase = true)
            return hasUuid || matchesName
        }
    }

    // ── State ──

    private val _state = MutableStateFlow<HandlerState>(HandlerState.Disconnected)
    override val state: StateFlow<HandlerState> = _state.asStateFlow()

    // ── GATT Reference ──

    private var _gatt: BluetoothGatt? = null

    // ── Session ──

    private var _deviceInfo: DeviceInfo? = null
    private var deviceName: String = "Unknown"
    /** Mode the device was opened in / last triggered with. */
    private var currentMode: CaptureMode? = null

    override fun canHandle(result: ScanResult): Boolean = matches(result)

    override val supportedModes: List<CaptureMode> = supportedModes()


    // ── Connection sequence ──

    override fun connect(gatt: BluetoothGatt): DeviceInfo {
        _gatt = gatt
        deviceName = gatt.device.name ?: "Unknown"
        Log.d(TAG, "connect: device=$deviceName addr=${gatt.device.address}")

        // Read standard device info characteristics
        val diService = gatt.services.find { it.uuid == BleProtocol.DEVICE_INFO_UUID }
        val batteryService = gatt.services.find { it.uuid == BleProtocol.BATTERY_UUID }

        val serial = diService?.findChar(BleProtocol.SERIAL_UUID)?.readAsString()
        val firmware = diService?.findChar(BleProtocol.FIRMWARE_UUID)?.readAsString()
        val hardware = diService?.findChar(BleProtocol.HARDWARE_UUID)?.readAsString()
        val battery = batteryService?.findChar(BleProtocol.BATTERY_LEVEL_UUID)?.let { char ->
            char.value?.let { it[0].toInt() and 0xFF }
        }

        _deviceInfo = DeviceInfo(
            name = gatt.device.name ?: "Unknown",
            address = gatt.device.address,
            serial = serial,
            firmwareRevision = firmware,
            hardwareRevision = hardware,
            batteryLevel = battery,
        )

        _state.value = HandlerState.Connected
        return _deviceInfo!!
    }

    override fun open(mode: CaptureMode): Boolean {
        Log.d(TAG, "open: mode=$mode")
        _state.value = HandlerState.Opening

        if (_gatt == null) {
            Log.w(TAG, "open: no GATT connection")
            return false
        }
        configureMode(mode)

        // Enable notifications/indications — trigger will be sent in onDescriptorWrite
        // after both CCCDs are written (Android allows only one GATT op at a time)
        _ecgCccdWritten = false
        _statusCccdWritten = false
        val ecgOk = enableEcgNotifications()
        Log.d(TAG, "enableEcgNotifications=$ecgOk")
        return ecgOk
    }

    /** Set the streaming mode and (re)create the electrode detector to match it. */
    private fun configureMode(mode: CaptureMode) {
        currentMode = mode
        detector = KardiaElectrodeDetector(mode.sampleRate, mode.channelCount).also {
            it.setForConnect(true)
            it.resetKardiaState()
        }
        lastElectrodeStates.fill(null)
        _electrodeStatus.value = null
    }


    // ── Attribute subscription ──

    private var _ecgCccdWritten = false
    private var _statusCccdWritten = false

    override fun isReady(): Boolean {
        return _ecgCccdWritten && _statusCccdWritten
    }

    private fun findCharacteristic(uuid: UUID): BluetoothGattCharacteristic? {
        val gatt = _gatt ?: return null
        for (service in gatt.services) {
            for (char in service.characteristics) {
                if (char.uuid == uuid) return char
            }
        }
        return null
    }

    private fun statusChar() = findCharacteristic(KardiaProtocol.KARDIA_CMD_UUID)
    private fun ecgChar()    = findCharacteristic(KardiaProtocol.KARDIA_ECG_UUID)

    fun enableEcgNotifications(): Boolean {
        val gatt = _gatt ?: return false
        val char = ecgChar() ?: run { Log.w(TAG, "enableEcgNotifications: ecgChar not found"); return false }
        val descriptor = char.getDescriptor(BleManager.CCCD_UUID) ?: return false
        descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        gatt.setCharacteristicNotification(char, true)
        return gatt.writeDescriptor(descriptor)
    }

    fun enableStatusIndications(): Boolean {
        val gatt = _gatt ?: return false
        val char = statusChar() ?: run { Log.w(TAG, "enableStatusIndications: statusChar not found"); return false }
        val descriptor = char.getDescriptor(BleManager.CCCD_UUID) ?: return false
        descriptor.setValue(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
        gatt.setCharacteristicNotification(char, true)
        return gatt.writeDescriptor(descriptor)
    }

    override fun onDescriptorWrite(characteristicUuid: UUID): Boolean {
        Log.d(TAG, "onDescriptorWrite: char=${characteristicUuid.toString()}")
        when (characteristicUuid) {
            KardiaProtocol.KARDIA_ECG_UUID -> {
                _ecgCccdWritten = true
                // ECG CCCD done — now enable status indications
                val ok = enableStatusIndications()
                Log.d(TAG, "enableStatusIndications=$ok")
                if (!ok) return false
            }
            KardiaProtocol.KARDIA_CMD_UUID -> {
                _statusCccdWritten = true
            }
        }
        if (_ecgCccdWritten && _statusCccdWritten && _state.value == HandlerState.Opening) {
            // Both CCCDs written — send the trigger now
            val mode = currentMode ?: return false
            val ok = sendTrigger(mode)
            Log.d(TAG, "sendTrigger=$ok")
            if (!ok) return false
        }

        return true
    }


    // ── Trigger sending ──

    override fun sendTrigger(mode: CaptureMode): Boolean {
        val protocolMode = toProtocolMode(mode)
        val payload = KardiaProtocol.buildTrigger(protocolMode, deviceName)
        val statusChar = statusChar() ?: run {
            Log.w(TAG, "sendTrigger: status char not found")
            return false
        }

        statusChar.setValue(payload)
        val gatt = _gatt ?: return false
        val success = gatt.writeCharacteristic(statusChar)
        Log.d(TAG, "sendTrigger: mode=$mode trigger=${payload.decodeToString()} result=$success")
        if (success) {
            // A mode switch changes channel count / sample rate: start detection over.
            if (mode != currentMode) configureMode(mode)
            _state.value = HandlerState.Streaming
        }
        return success
    }

    override fun close() {
        Log.d(TAG, "close()")
        detector = null
        _electrodeStatus.value = null
        lastElectrodeStates.fill(null)
        _deviceInfo = null
        _gatt = null
        _ecgCccdWritten = false
        _statusCccdWritten = false
        currentMode = null
        // Publish Closed last: subscribers tear down when they see it.
        _state.value = HandlerState.Closed
    }


    // ── Data processing ──

    private val _dataStream = MutableSharedFlow<DecodedPacket>(extraBufferCapacity = 64)
    override val dataStream: SharedFlow<DecodedPacket> = _dataStream.asSharedFlow()

    override fun onRawPacket(characteristicUuid: UUID, payload: ByteArray) {
        // The status characteristic carries indications, not ECG; ignore everything but ECG.
        if (characteristicUuid != KardiaProtocol.KARDIA_ECG_UUID) return
        val detector = detector ?: return
        val mode = currentMode ?: return

        val decoded = KardiaProtocol.decodePacket(payload, toProtocolMode(mode))

        // Convert device-native samples → internal format (scale to targetSamplesPerMv)
        val ratio = Recording.SAMPLES_PER_MV / KardiaProtocol.SAMPLES_PER_MV
        val scaled = if (ratio == 1f) decoded
            else decoded.map { raw -> raw.map { (it.toFloat() * ratio).toInt().toShort() }.toShortArray() }

        detector.addSamples(scaled)
        val now = System.currentTimeMillis()

        // Always publish state changes; also publish periodically so the UI stats keep fresh.
        val analysis = detector.electrodeStatus
        val states = analysis?.channels?.map { it.state }
        val needsStatePublish = states != null && states != lastElectrodeStates.take(states.size)
        val needsPeriodicPublish = now - lastStatsPublishMs >= statsPublishIntervalMs
            && detector.hasData

        if (needsStatePublish) {
            states.forEachIndexed { idx, state -> lastElectrodeStates[idx] = state }
            _electrodeStatus.value = analysis
            lastStatsPublishMs = now
        } else if (needsPeriodicPublish) {
            // Refresh the analysis (recomputes MAD, crest, kurtosis, BPM from current buffer)
            detector.refreshAnalysis()?.let { _electrodeStatus.value = it }
            lastStatsPublishMs = now
        }

        _dataStream.tryEmit(scaled)
    }


    // ── Electrode detection ──

    /** Last channel states emitted, so the analysis is published only on actual state changes. */
    private val lastElectrodeStates = arrayOfNulls<Utils.ElectrodeState>(2)

    private var detector: ElectrodeDetector? = null

    private val _electrodeStatus = MutableStateFlow<Utils.ElectrodeAnalysis?>(null)
    override val electrodeStatus: StateFlow<Utils.ElectrodeAnalysis?> = _electrodeStatus.asStateFlow()

    /** Periodically publish refreshed analysis so the UI stats display keeps updating. */
    private var lastStatsPublishMs = 0L
    private val statsPublishIntervalMs = 500L

    /**
     * Notify the detector that recording has started (or stopped).
     * Switches detection mode: connect-mode (MAD threshold) vs disconnect-mode (clipping detection).
     * Called by Recorder.beginRecording() / silentCancel().
     */
    override fun setRecordingMode(recording: Boolean) {
        detector?.setForConnect(!recording)
    }

}
