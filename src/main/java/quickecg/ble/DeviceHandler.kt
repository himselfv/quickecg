package quickecg.ble

import android.bluetooth.BluetoothGatt
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import quickecg.processing.Utils.ElectrodeAnalysis
import java.util.UUID

/**
 * Generic BLE device handler interface.
 *
 * Implementations encapsulate all device-specific logic: identification, connection
 * preparation, trigger/command handling, data decoding, and electrode detection.
 * BleManager owns the GATT lifecycle and delegates device-specific operations here.
 *
 * Typical flow:
 *   1. BleManager scans → canHandle(scanResult) → identifies handler
 *   2. GATT connects → connect(gatt) → reads device info
 *   3. Services discovered → open(mode) → enables CCCDs, sends trigger
 *   4. Data flows via dataStream, electrode states via electrodeStatus
 *   5. close() → cleanup
 */
interface DeviceHandler {

    /**
     * Returns true if this handler can manage the given scanned device.
     * Should be fast: check service UUIDs, device name, or manufacturer data.
     */
    fun canHandle(result: android.bluetooth.le.ScanResult): Boolean

    /**
     * Called after GATT connects but before services are discovered.
     * Handlers may read device information characteristics here.
     *
     * @return device info populated from GATT characteristics
     */
    fun connect(gatt: BluetoothGatt): DeviceInfo

    /**
     * Called after services are discovered. Handles all device-specific
     * initialization: enabling CCCDs, sending triggers, starting streams.
     */
    fun open(mode: CaptureMode): Boolean

    /**
     * Notify the handler whether recording has started or stopped.
     * Used to switch detection mode (connect-mode vs disconnect-mode).
     */
    fun setRecordingMode(recording: Boolean)

    /**
     * Send a mode-change trigger to an already-open device.
     * Returns true if the write was initiated.
     */
    fun sendTrigger(mode: CaptureMode): Boolean

    /**
     * Close/cleanup the device session.
     */
    fun close()

    /**
     * Process a raw notification payload from the device.
     * Called by BleManager for every characteristic change; the handler decides which
     * characteristics carry ECG data and ignores the rest (status indications etc.).
     * The handler decodes and emits to dataStream internally.
     *
     * @param characteristicUuid characteristic the notification arrived on
     * @param payload raw notification payload bytes
     */
    fun onRawPacket(characteristicUuid: UUID, payload: ByteArray)

    // ── State & Data ──

    /** Current connection and capture state. */
    val state: StateFlow<HandlerState>

    /**
     * Decoded data stream. Each emission is one logical packet (e.g., one frame of samples).
     * The format is device-neutral: one ShortArray per channel.
     */
    val dataStream: SharedFlow<DecodedPacket>

    /**
     * Current electrode analysis, or null before the first packet / after close().
     * This flow instance is stable for the life of the handler, so clients can subscribe
     * once. Individual handlers may include device-specific channels/statistics beyond
     * what the generic EEG pipeline needs.
     */
    val electrodeStatus: StateFlow<ElectrodeAnalysis?>

    /**
     * Whether the handler's open() sequence has fully completed
     * (CCCDs written, trigger sent, device ready to stream).
     * Checked by BleManager in onDescriptorWrite to decide when to transition to OPEN.
     */
    fun isReady(): Boolean

    /** List of capture modes this device supports. */
    val supportedModes: List<CaptureMode>

    /**
     * Called by BleManager when a descriptor write completes.
     */
    fun onDescriptorWrite(characteristicUuid: java.util.UUID): Boolean
}

/**
 * Generic capture mode: number of channels (leads) and sample rate.
 * Device-specific implementations map this to their native mode encoding.
 */
data class CaptureMode(
    val channelCount: Int,
    val sampleRate: Int,
    // The # of leads produced from these channels can be larger so the devices/clients are encouraged
    // to generate more sophisticated labels.
    val label: String = "${channelCount}-channel ${sampleRate}Hz",
)

/**
 * Generic device information. Populated by DeviceHandler during connect().
 * Handlers include whatever they can discover from the device.
 */
data class DeviceInfo(
    val name: String,
    val address: String,
    val serial: String? = null,
    val firmwareRevision: String? = null,
    val hardwareRevision: String? = null,
    val batteryLevel: Int? = null,
)

/** Decoded packet: list of per-channel sample arrays (ShortArray, raw ADC units). */
typealias DecodedPacket = List<ShortArray>

/** Handler connection and capture state. */
sealed class HandlerState {
    object Disconnected : HandlerState()
    object Connected : HandlerState()
    object Opening : HandlerState()
    object Ready : HandlerState()
    object Streaming : HandlerState()
    object Closed : HandlerState()
}
