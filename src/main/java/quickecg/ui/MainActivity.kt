package quickecg.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import quickecg.MainApplication
import quickecg.ble.BleManager
import quickecg.data.RawExport
import quickecg.data.SettingsRepository
import quickecg.data.model.RecordingMeta
import quickecg.ui.screen.MetadataEditMode
import quickecg.ui.screen.MetadataEditScreen
import quickecg.ui.screen.RecordScreen
import quickecg.ui.screen.RecordingViewScreen
import quickecg.ui.screen.RecordsScreen
import quickecg.ui.screen.SettingsScreen
import quickecg.ui.screen.YearMonth
import quickecg.ui.theme.DefaultTheme
import quickecg.ui.viewModel.RecordViewModel
import kotlinx.coroutines.launch
import quickecg.BuildCfg

class MainActivity : ComponentActivity() {

    companion object {
        const val TAG = BuildCfg.TAG
    }

    private val viewModel: RecordViewModel by lazy {
        val factory = viewModelFactory {
            initializer {
                RecordViewModel(application)
            }
        }
        ViewModelProvider(this, factory)[RecordViewModel::class]
    }

    private val settingsRepository: SettingsRepository
        get() = (application as MainApplication).settingsRepository

    private val ble get() = (application as MainApplication).bleManager

    // Tracking state
    private var permissionsRequested = false
    private var prerequisitesChecked = false
    private var prerequisitesMet by mutableStateOf(false)
    private var currentScreen by mutableStateOf("capture")
    private var selectedRecording by mutableStateOf<RecordingMeta?>(null)
    private var selectedRecordingForEdit by mutableStateOf<RecordingMeta?>(null)
    private var importMeta by mutableStateOf<RecordingMeta?>(null)
    private var importRawUri by mutableStateOf<android.net.Uri?>(null)
    private var importRawBytes by mutableStateOf<ByteArray?>(null)
    private var pendingSaveMeta by mutableStateOf<RecordingMeta?>(null)
    private var selectedYearMonth by mutableStateOf(run {
        val cal = java.util.Calendar.getInstance()
        YearMonth(cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1)
    })

    // Permission result handlers
    private val singlePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        Log.d(TAG, "singlePermission result: granted=$granted")
        ble.checkPrerequisites(this)
        Log.d(TAG, "after permission: bleState=${ble.state.value}")
        if (granted) maybeStartScan()
    }

    private val blePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.values.all { it }
        Log.d(TAG, "blePermissions result: $permissions allGranted=$allGranted")
        ble.checkPrerequisites(this)
        Log.d(TAG, "after permissions: bleState=${ble.state.value}")
        if (allGranted) {
            maybeStartScan()
        } else {
            val denied = permissions.filterValues { !it }.keys.joinToString(", ")
            Toast.makeText(this, "Permissions denied: $denied", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Handle ACTION_START_CAPTURE intent before UI setup
        handleStartCaptureIntent(intent)

        // Check prerequisites will be done in onResume which always follows onCreate

        setContent {
            val bleState by viewModel.bleManager.state.collectAsState()
            val settings by settingsRepository.settings.collectAsState(initial = quickecg.data.AppSettings())
            // initial = true: don't flash the dialog before the stored value loads
            val disclaimerAccepted by settingsRepository.disclaimerAccepted.collectAsState(initial = true)
            val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
            val scope = rememberCoroutineScope()

            // Mirror BleManager state into prerequisitesMet so the UI reacts to runtime changes
            // (e.g. Bluetooth turned off while the app is open)
            prerequisitesMet = bleState != BleManager.BleState.PREREQUISITES_NOT_MET

            DefaultTheme {
                if (!disclaimerAccepted) {
                    DisclaimerDialog(
                        onAccept = { scope.launch { settingsRepository.acceptDisclaimer() } },
                        onExit = { finish() }
                    )
                }

                // Auto-navigate to metadata edit when a recording is just saved
                LaunchedEffect(pendingSaveMeta, currentScreen) {
                    if (pendingSaveMeta != null && currentScreen == "capture") {
                        selectedRecordingForEdit = pendingSaveMeta
                        currentScreen = "metadata_edit_postsave"
                        pendingSaveMeta = null
                    }
                }

                // Unified back handler: drawer first, then screen navigation
                BackHandler(enabled = drawerState.isOpen || !(currentScreen == "capture" && !viewModel.wantsBackButton())) {
                    if (drawerState.isOpen) {
                        scope.launch { drawerState.close() }
                    } else when (currentScreen) {
                        "metadata_edit" -> currentScreen = "recording_view"
                        "metadata_edit_postsave" -> currentScreen = "capture"
                        "settings", "records" -> currentScreen = "capture"
                        "recording_view" -> currentScreen = "records"
                        "capture" -> viewModel.handleBackButton()
                    }
                }

                ModalNavigationDrawer(
                    drawerState = drawerState,
                    drawerContent = {
                        NavigationDrawer(
                            currentScreen = currentScreen,
                            onNavigate = { screen ->
                                currentScreen = screen
                                scope.launch { drawerState.close() }
                            },
                            onExit = { finish() }
                        )
                    }
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        when (currentScreen) {
                            "capture" -> RecordScreen(
                                viewModel = viewModel,
                                settingsRepository = settingsRepository,
                                prerequisitesMet = prerequisitesMet,
                                onRetryScan = ::reattemptScan,
                                onOpenBluetoothSettings = ble::openBluetoothSettings,
                                onOpenLocationSettings = ble::openLocationSettings,
                                onOpenDrawer = { scope.launch { drawerState.open() } },
                                onAccept = {
                                    val meta = viewModel.accept()
                                    if (meta != null) {
                                        pendingSaveMeta = meta
                                    }
                                }
                            )
                            "settings" -> SettingsScreen(
                                settingsRepository = settingsRepository,
                                onOpenDrawer = { scope.launch { drawerState.open() } }
                            )
                            "records" -> RecordsScreen(
                                selectedYearMonth = selectedYearMonth,
                                onYearMonthChange = { selectedYearMonth = it },
                                onOpenDrawer = { scope.launch { drawerState.open() } },
                                onViewRecording = { meta ->
                                    selectedRecording = meta
                                    currentScreen = "recording_view"
                                },
                                onImportRaw = { uri ->
                                    val (rawBytes, companionJson) = RawExport.readImportedRawFile(applicationContext, uri)
                                    if (rawBytes.isEmpty()) {
                                        Toast.makeText(this, "Failed to read imported file", Toast.LENGTH_SHORT).show()
                                        return@RecordsScreen
                                    }
                                    val meta = RawExport.buildImportMeta(rawBytes, companionJson)
                                    if (meta != null) {
                                        importRawUri = uri
                                        importRawBytes = rawBytes
                                        importMeta = meta
                                        currentScreen = "metadata_edit_import"
                                    } else {
                                        Toast.makeText(this, "Invalid recording format", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                            "recording_view" -> {
                                val rec = selectedRecording
                                if (rec != null) {
                                    RecordingViewScreen(
                                        meta = rec,
                                        settingsRepository = settingsRepository,
                                        onBack = { currentScreen = "records" },
                                        onEditMetadata = { meta ->
                                            selectedRecordingForEdit = meta
                                            currentScreen = "metadata_edit"
                                        }
                                    )
                                }
                            }
                            "metadata_edit" -> {
                                val rec = selectedRecordingForEdit
                                if (rec != null) {
                                    MetadataEditScreen(
                                        mode = MetadataEditMode.Edit(rec),
                                        onSave = { updated ->
                                            selectedRecording = updated
                                            selectedRecordingForEdit = updated
                                            currentScreen = "recording_view"
                                        },
                                        onCancel = { currentScreen = "recording_view" }
                                    )
                                }
                            }
                            "metadata_edit_postsave" -> {
                                val rec = selectedRecordingForEdit
                                if (rec != null) {
                                    MetadataEditScreen(
                                        mode = MetadataEditMode.PostSave(rec),
                                        onSave = { updated ->
                                            selectedRecording = updated
                                            selectedRecordingForEdit = updated
                                            currentScreen = "capture"
                                        },
                                        onCancel = { currentScreen = "capture" },
                                        onPostSaveBack = { currentScreen = "capture" }
                                    )
                                }
                            }
                            "metadata_edit_import" -> {
                                val meta = importMeta
                                val rawBytes = importRawBytes
                                if (meta != null && rawBytes != null) {
                                    MetadataEditScreen(
                                        mode = MetadataEditMode.Import(meta),
                                        onSave = { updated ->
                                            val finalMeta = RawExport.importRawBytesWithMeta(application, rawBytes, updated)
                                            // Clean up
                                            importMeta = null
                                            importRawUri = null
                                            importRawBytes = null
                                            selectedRecording = finalMeta
                                            currentScreen = "records"
                                        },
                                        onCancel = {
                                            importMeta = null
                                            importRawUri = null
                                            importRawBytes = null
                                            currentScreen = "records"
                                        }
                                    )
                                } else {
                                    currentScreen = "records"
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleStartCaptureIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        ble.registerForPrerequisiteStatusChanges()

        // checkPrerequisites() updates BleManager state; Compose mirrors it via bleState
        val met = ble.checkPrerequisites()
        Log.d(TAG, "onResume: met=$met bleState=${ble.state.value}")

        if (met && ble.state.value == BleManager.BleState.IDLE) {
            if (!permissionsRequested) {
                permissionsRequested = true
                Log.d(TAG, "onResume: launching permission flow")
                launchPermissionFlow()
            } else {
                startScan()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        ble.unregisterForPrerequisiteStatusChanges()
    }

    // ── Permission flow ───────────────────────────────────────────────

    /**
     * Launch the correct permission request based on Android version.
     */
    private fun launchPermissionFlow() {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                requestBlePermissions()
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                // Android 11 (API 30): BLE permissions are normal, no runtime request needed
                startScan()
            }
            else -> {
                // Android 8-10: Location needed, request if missing
                requestLocationPermission()
            }
        }
    }

    private fun requestBlePermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            startScan()
            return
        }

        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }

        when {
            needed.isEmpty() -> startScan()
            needed.size == 1 -> singlePermissionLauncher.launch(needed[0])
            else -> blePermissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun requestLocationPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            singlePermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            singlePermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        } else {
            startScan()
        }
    }

    // ── Scan ──────────────────────────────────────────────────────────

    private fun maybeStartScan() {
        if (ble.state.value == BleManager.BleState.IDLE) {
            startScan()
        }
    }

    private fun startScan() {
        if (ble.state.value !in listOf(BleManager.BleState.IDLE, BleManager.BleState.PREREQUISITES_NOT_MET)) {
            Log.d(TAG, "startScan: skipped, state=${ble.state.value}")
            return
        }
        Log.d(TAG, "startScan: calling ble.startScan()")
        ble.startScan()
    }

    /**
     * Called by the UI to re-attempt scan (BleManager shows dialogs/requests permissions).
     */
    fun reattemptScan() {
        val met = ble.checkPrerequisites(this)
        if (met) startScan()
    }

    // ── Intent handling ───────────────────────────────────────────────

    private fun handleStartCaptureIntent(intent: Intent?) {
        if (intent?.action == MainActivityIntents.ACTION_START_CAPTURE) {
            Log.d(TAG, "ACTION_START_CAPTURE received")

            val extraMode = intent.getStringExtra(MainActivityIntents.EXTRA_MODE)
            if (extraMode != null) {
                Log.d(TAG, "Mode extra: $extraMode")
                viewModel.setModeFromIntent(extraMode)
            }

            lifecycleScope.launch {
                prerequisitesMet = ble.checkPrerequisites(this@MainActivity)
                if (prerequisitesMet) {
                    startScan()
                }
            }
        }
    }
  }

object MainActivityIntents {
    const val ACTION_START_CAPTURE = BuildCfg.INTENT_BASE+".ACTION_START_CAPTURE"
    const val EXTRA_MODE = BuildCfg.INTENT_BASE+".EXTRA_MODE"
    const val EXTRA_IMMEDIATE = BuildCfg.INTENT_BASE+".EXTRA_IMMEDIATE"
}
