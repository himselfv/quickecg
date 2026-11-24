package quickecg.ble

import android.Manifest
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import quickecg.BuildCfg
import quickecg.processing.Utils
import java.util.UUID


/**
 * Manages the full BLE lifecycle: scan -> connect -> GATT discover -> disconnect.
 */
class BleManager(
    private val context: Context,
) {

    companion object {
        private const val TAG = BuildCfg.TAG+"Ble"
        private const val REQUEST_BLUETOOTH_PERMISSIONS = 1001
        private const val REQUEST_LOCATION_PERMISSIONS = 1002

        private const val SCAN_RETRY_BASE_MS = 250L
        private const val SCAN_RETRY_MAX_MS = 2000L

        fun BluetoothGattService.findChar(uuid: UUID): BluetoothGattCharacteristic? {
            return characteristics.find { it.uuid == uuid }
        }

        fun BluetoothGattCharacteristic.readAsString(): String? {
            return value?.decodeToString()
        }

        val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    // ── State ──
    enum class BleState {
        IDLE,
        SCANNING,
        PREREQUISITES_NOT_MET,
        CONNECTING,
        OPENING,
        OPEN
    }

    private val _hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(BleState.IDLE)
    val state: StateFlow<BleState> = _state.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<ScanResult>>(emptyList())
    val discoveredDevices: StateFlow<List<ScanResult>> = _discoveredDevices.asStateFlow()

    // All supported device handlers, to check whether any supports each device
    // Populated on creation
    private var _deviceHandlers: MutableList<DeviceHandler> = arrayListOf<DeviceHandler>()

    // Device info (filled after connection, updated during session)
    private val _device = MutableStateFlow<DeviceInfo?>(null)
    val device: StateFlow<DeviceInfo?> = _device.asStateFlow()

    // ── Android objects ──
    private val bluetoothManager: BluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private var gatt: BluetoothGatt? = null
    private var scanResultRef: ScanResult? = null

    /**
     * Single callback for the manager's lifetime. Creating a fresh ScanCallback per attempt leaves
     * scan clients behind in the Bluetooth process when start/stop cycles quickly, which is what
     * makes registration fail with errorCode=2 after a disconnect.
     */
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            scanFailures = 0
            val name = result.device.name ?: return
            Log.d(TAG, "onScanResult: name=$name addr=${result.device.address}")

            val match = _deviceHandlers.find{ it.canHandle(result) }
            if (match != null) {
                // Add the scan result, we'll rediscover which handler is needed to handle it later in connect().
                // Could have saved the handler but it's simpler to just keep the results.

                // Update discovered list (dedup by address)
                val current = _discoveredDevices.value.toMutableList()
                val idx = current.indexOfFirst { it.device.address == result.device.address }
                if (idx >= 0) current[idx] = result else current.add(result)
                _discoveredDevices.value = current
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "onScanFailed: errorCode=$errorCode")
            // A late failure report for a scan we already stopped must not disturb a live session.
            if (_state.value != BleState.SCANNING) return
            _error.value = "Scan failed: $errorCode"
            scheduleScanRetry()
        }
    }

    private var scanRetryJob: Job? = null
    private var scanFailures = 0

    /**
     * The scanner refused registration (errorCode=2 right after a disconnect is typical — the
     * stack is still releasing the previous scan/GATT clients). Stay in SCANNING and retry with
     * backoff; falling back to IDLE here would make the client's rescan loop hammer registration.
     */
    private fun scheduleScanRetry() {
        scanRetryJob?.cancel()
        val delayMs = (SCAN_RETRY_BASE_MS shl scanFailures.coerceAtMost(3)).coerceAtMost(SCAN_RETRY_MAX_MS)
        scanFailures++
        Log.d(TAG, "scheduleScanRetry: in ${delayMs}ms (failures=$scanFailures)")
        scanRetryJob = _hostScope.launch {
            delay(delayMs)
            scanRetryJob = null
            if (_state.value == BleState.SCANNING) doStartScan()
        }
    }
    /** Generic mode the device is being opened in / was last triggered with. */
    var openMode: CaptureMode? = null
        private set

    init {
        _deviceHandlers.add(KardiaDevice())
    }

    // ── Scan control ──
    fun startScan(): Boolean {
        return when (val s = _state.value) {
            BleState.SCANNING -> { Log.d(TAG, "startScan: already scanning"); true }
            BleState.CONNECTING, BleState.OPENING, BleState.OPEN -> { Log.d(TAG, "startScan: ignored, state=$s"); false }
            else -> {
                registerForPrerequisiteStatusChanges()
                val met = checkPrerequisites(null)
                Log.d(TAG, "startScan: met=$met bt=${isBluetoothEnabled()} loc=${isLocationServicesEnabled()} perm=${checkBlePermissions(context)}")
                if (met) {
                    startBleScan()
                    true
                } else {
                    _state.value = BleState.PREREQUISITES_NOT_MET
                    false
                }
            }
        }
    }

    fun stopScan() {
        if (_state.value != BleState.SCANNING) return
        unregisterForPrerequisiteStatusChanges()
        stopBleScan()
        _state.value = BleState.IDLE
    }




    // ── Permissions ──

    fun isBluetoothEnabled(): Boolean {
        return try {
            val adapter = bluetoothManager.adapter
            adapter?.isEnabled == true
        } catch (e: Exception) {
            false
        }
    }

    fun isLocationServicesEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            return true; //Doesn't matter on Android 12+
        return try {
            val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            return LocationManagerCompat.isLocationEnabled(locationManager)
        } catch (e: Exception) {
            false
        }
    }

    fun openBluetoothSettings() {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun openLocationSettings() {
        val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }


    private fun checkPermission(@androidx.annotation.Nullable context: Context?, permission: String): Boolean {
        if (context == null) return false
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkBlePermissions(context: Context?): Boolean {
        val ctx = context ?: this.context
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return checkPermission(ctx, Manifest.permission.BLUETOOTH_SCAN)
                && checkPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT)
                && checkPermission(ctx, Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        return checkPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
            && checkPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun hasScanPermission(): Boolean = checkBlePermissions(context)

    private fun hasConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
            return granted == PackageManager.PERMISSION_GRANTED
        }
        return true // granted at install time on older APIs
    }

    // ── Prerequisite tracking ──
    private var bluetoothReceiver: BroadcastReceiver? = null
    private var locationReceiver: BroadcastReceiver? = null

    fun checkPrerequisites(activityContext: Context? = null): Boolean {
        // If no context, do silent checks only (no dialogs, no permission requests)
        if (!isBluetoothEnabled()) {
            if (activityContext != null) {
                val activity = activityContext as? android.app.Activity
                if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                    AlertDialog.Builder(activityContext)
                        .setTitle("Bluetooth required")
                        .setMessage("Bluetooth must be enabled to use this feature.")
                        .setPositiveButton("Open Settings") { dialog, _ ->
                            dialog.dismiss()
                            openBluetoothSettings()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            return false
        }

        if (!isLocationServicesEnabled()) {
            if (activityContext != null) {
                val activity = activityContext as? android.app.Activity
                if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                    AlertDialog.Builder(activityContext)
                        .setTitle("Location required")
                        .setMessage("Location services must be enabled for BLE scanning on this Android version.")
                        .setPositiveButton("Open Settings") { dialog, _ ->
                            dialog.dismiss()
                            openLocationSettings()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            return false
        }

        if (!checkBlePermissions(activityContext)) {
            // Request missing permissions from the activity context if available
            if (activityContext != null) {
                val activity = activityContext as? android.app.Activity
                if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                    requestMissingPermissions(activity)
                }
            }
            return false
        }

        return true
    }

    private fun requestMissingPermissions(activity: android.app.Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            activity.requestPermissions(
                arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                ),
                REQUEST_BLUETOOTH_PERMISSIONS
            )
        } else {
            activity.requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                REQUEST_LOCATION_PERMISSIONS
            )
        }
    }

    fun registerForPrerequisiteStatusChanges() {
        if (bluetoothReceiver != null || locationReceiver != null) return

        bluetoothReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                    recheckPrerequisites()
                }
            }
        }
        val btFilter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        ContextCompat.registerReceiver(context, bluetoothReceiver!!, btFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED)

        locationReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
                    recheckPrerequisites()
                }
            }
        }
        val locFilter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION)
        ContextCompat.registerReceiver(context, locationReceiver!!, locFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun unregisterForPrerequisiteStatusChanges() {
        bluetoothReceiver?.let {
            try { context.unregisterReceiver(it) } catch (_: Exception) { }
            bluetoothReceiver = null
        }
        locationReceiver?.let {
            try { context.unregisterReceiver(it) } catch (_: Exception) { }
            locationReceiver = null
        }
    }

    fun recheckPrerequisites() {
        val met = checkPrerequisites(null)
        Log.d(TAG, "recheckPrerequisites: met=$met state=${_state.value} bt=${isBluetoothEnabled()} loc=${isLocationServicesEnabled()} perm=${checkBlePermissions(context)}")
        when (_state.value) {
            BleState.PREREQUISITES_NOT_MET -> {
                if (met) _state.value = BleState.IDLE
            }
            BleState.SCANNING -> {
                if (!met) {
                    stopBleScan()
                    _state.value = BleState.PREREQUISITES_NOT_MET
                    _error.value = "Bluetooth or location required"
                }
            }
            BleState.IDLE -> {
                if (!met) {
                    _state.value = BleState.PREREQUISITES_NOT_MET
                    _error.value = "Bluetooth or location required"
                }
            }
            BleState.OPEN -> {
                // Device session active but prereqs lost
                if (!met) {
                    // Device will disconnect on its own, but stop scan if any
                    stopBleScan()
                    _error.value = "Bluetooth or location required"
                }
            }
            else -> {}
        }
    }



    // ── Scan ──
    private fun startBleScan() {
        if (!hasScanPermission()) {
            Log.d(TAG, "startBleScan: no scan permission, aborting")
            return
        }
        Log.d(TAG, "startBleScan: starting LE scan")
        _state.update { BleState.SCANNING }
        _discoveredDevices.value = emptyList()
        scanFailures = 0
        doStartScan()
    }

    private fun doStartScan() {
        scanRetryJob?.cancel()
        scanRetryJob = null

        val scanner = bluetoothManager.adapter.bluetoothLeScanner ?: run {
            Log.w(TAG, "doStartScan: no LE scanner")
            return
        }
        // Always stop before start and reuse the same callback instance: a second start while a
        // scan is still registered fails with SCAN_FAILED_APPLICATION_REGISTRATION_FAILED.
        try { scanner.stopScan(scanCallback) } catch (_: Exception) { }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        scanner.startScan(null, settings, scanCallback)
        scanResultRef = null // clear previous
    }

    private fun stopBleScan() {
        scanRetryJob?.cancel()
        scanRetryJob = null
        try {
            bluetoothManager.adapter.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) { }
    }


    // ── Device Handler ──

    /** Active device handler (set when a device is connected). */
    private var _deviceHandler: DeviceHandler? = null
    val deviceHandler: DeviceHandler? get() = _deviceHandler

    /** Decoded packets forwarded from the active device handler. */
    private val _ecgPackets = MutableSharedFlow<List<ShortArray>>(extraBufferCapacity = 64)
    val ecgPackets: Flow<List<ShortArray>> = _ecgPackets.asSharedFlow()

    /** Electrode analysis mirrored from the active handler; null when idle. Stable across sessions. */
    private val _electrodeStatus = MutableStateFlow<Utils.ElectrodeAnalysis?>(null)
    val electrodeStatus: StateFlow<Utils.ElectrodeAnalysis?> = _electrodeStatus.asStateFlow()

    private var _handlerStateSubscription: Job? = null
    private var _dataSubscription: Job? = null
    private var _electrodeSubscription: Job? = null

    /** What to do once the GATT link is down. */
    private enum class EndAction { NONE, IDLE, SCAN }

    /**
     * Set when we tear the link down ourselves, so the disconnect callback doesn't mistake
     * it for device loss (device loss from OPEN must surface as IDLE to the clients).
     */
    private var endAction = EndAction.NONE

    // ── Open device (connect + GATT + trigger) ──
    fun openDevice(scanResult: ScanResult, mode: CaptureMode) {
        Log.d(TAG, "openDevice: state=${_state.value} device=${scanResult.device.name} mode=$mode")
        if (_state.value != BleState.SCANNING) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasConnectPermission()) {
            _error.value = "Bluetooth connect permission not granted"
            return
        }

        // Keep the scan reference so we can resume if connect fails
        scanResultRef = scanResult

        // Find the device handler that can handle this result
        val match = _deviceHandlers.find{ it.canHandle(scanResult) }
        if (match == null) {
            Log.w(TAG, "openDevice: cannot find a device handler")
            return
        }

        // Create the device handler
        _deviceHandler = match
        endAction = EndAction.NONE // new session; the latch guards a single teardown

        // Wire the handler to the manager: packets are buffered in _ecgPackets (so no data is
        // lost between emissions even before the clients are subscribed), electrode analysis
        // is mirrored into a stable flow that survives handler/session changes.
        _dataSubscription = match.dataStream
            .onEach { _ecgPackets.emit(it) }
            .launchIn(_hostScope)
        _electrodeSubscription = match.electrodeStatus
            .onEach { _electrodeStatus.value = it }
            .launchIn(_hostScope)
        _handlerStateSubscription = match.state
            .drop(1) // ignore the replayed current state (e.g. Closed from a previous session)
            .onEach { newState: HandlerState ->
                when (newState) {
                    HandlerState.Disconnected, HandlerState.Closed -> endSession(EndAction.SCAN)
                    HandlerState.Ready, HandlerState.Streaming -> _state.value = BleState.OPEN
                    else -> Unit
                }
            }.launchIn(_hostScope)

        openMode = mode

        _state.value = BleState.CONNECTING
        stopBleScan()
        gatt = scanResult.device.connectGatt(context, false, gattCallback)
    }

    /** Update the trigger mode for a device that is currently connecting/opening.
     *  Useful when the user changes the mode preference while GATT callbacks are pending.
     *  No-op otherwise: once OPEN, openMode reflects what the device is actually streaming. */
    fun updateTriggerMode(mode: CaptureMode) {
        Log.d(TAG, "updateTriggerMode: $mode openMode=$openMode state=${_state.value}")
        if (_state.value == BleState.CONNECTING || _state.value == BleState.OPENING) {
            openMode = mode
        }
    }

    /** Write a trigger to the connected device. On an open device this switches its streaming mode
     *  without reconnecting. Returns true if the write was initiated. */
    fun sendTrigger(mode: CaptureMode): Boolean {
        val ok = _deviceHandler?.sendTrigger(mode) ?: false
        Log.d(TAG, "sendTrigger: mode=$mode result=$ok")
        if (ok) openMode = mode
        return ok
    }

    /** Opening failed midway: drop the GATT and go back to scanning (not just claim SCANNING). */
    private fun abortOpen(error: String) {
        Log.w(TAG, "abortOpen: $error")
        _error.value = error
        endSession(EndAction.SCAN)
    }

    /**
     * Tear down the current session exactly once and move to [action]:
     * IDLE (stay disconnected, client decides) or SCAN (resume scanning).
     * Idempotent — safe to call from the handler subscription, GATT callbacks and closeDevice().
     */
    private fun endSession(action: EndAction) {
        if (endAction != EndAction.NONE) return // teardown already in progress
        endAction = action

        _handlerStateSubscription?.cancel(); _handlerStateSubscription = null
        _dataSubscription?.cancel(); _dataSubscription = null
        _electrodeSubscription?.cancel(); _electrodeSubscription = null
        _electrodeStatus.value = null
        _device.value = null
        _deviceHandler?.close()
        _deviceHandler = null
        openMode = null

        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _discoveredDevices.value = emptyList()

        when (action) {
            EndAction.IDLE -> _state.value = BleState.IDLE
            EndAction.SCAN -> startBleScan()
            EndAction.NONE -> Unit
        }
    }

    // ── Close session ──
    fun closeDevice() {
        Log.d(TAG, "closeDevice: state=${_state.value}")
        endSession(EndAction.IDLE)
    }

     // ── GATT Callback ──
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            Log.d(TAG, "onConnectionStateChange: status=$status newState=$newState state=${_state.value}")
            when (newState) {
                BluetoothGatt.STATE_CONNECTED -> {
                    _state.value = BleState.OPENING
                    gatt.discoverServices()
                }
                BluetoothGatt.STATE_DISCONNECTED -> {
                    gatt.close()
                    if (this@BleManager.gatt === gatt) this@BleManager.gatt = null
                    if (endAction != EndAction.NONE) {
                        // We initiated this disconnect (closeDevice/abortOpen/endSession) —
                        // endSession already picked where to go next.
                        Log.d(TAG, "onConnectionStateChange: expected disconnect, action=$endAction")
                        return
                    }
                    if (_state.value == BleState.OPEN) {
                        // Normal device loss — back to IDLE, client decides whether to rescan
                        endSession(EndAction.IDLE)
                    } else {
                        // Failed during CONNECTING/OPENING — resume scan as if nothing happened
                        endSession(EndAction.SCAN)
                    }
                }
                else -> {}
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            Log.d(TAG, "onServicesDiscovered: status=$status services=${gatt.services.map { svc ->
                "${svc.uuid} chars=${svc.characteristics.map { it.uuid }}"
            }}")
            if (status != BluetoothGatt.GATT_SUCCESS) return abortOpen("GATT discovery failed: $status")

            // Populate device info via handler
            _device.value = _deviceHandler?.connect(gatt)

            // Configure the device (enables CCCDs, sends trigger)
            val mode = openMode ?: return abortOpen("Mode lost")
            val openOk = _deviceHandler?.open(mode)
            if (openOk != true) return abortOpen("open() failed")
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            val charUuid = descriptor.characteristic.uuid
            Log.d(TAG, "onDescriptorWrite: char=$charUuid status=$status")

            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "descriptor write failed for $charUuid")
                return abortOpen("Failed to configure notifications")
            }

            // Tell the handler a CCCD write completed; it sends the trigger once both are done.
            if (_deviceHandler?.onDescriptorWrite(charUuid) == false) abortOpen("Device didn't accept CCCD $charUuid")
        }

        @Suppress("DEPRECATION") // called on API < 33; newer APIs use the ByteArray overload
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            characteristic.value?.let { onPacket(characteristic.uuid, it) }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            onPacket(characteristic.uuid, value)
        }
    }

    private fun onPacket(uuid: UUID, payload: ByteArray) {
        _deviceHandler?.onRawPacket(uuid, payload)
    }

}
