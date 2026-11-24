package quickecg.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import quickecg.ble.BleManager
import quickecg.ble.DeviceInfo
import quickecg.data.SettingsRepository
import quickecg.data.model.RecordingStatus
import quickecg.recording.Recorder
import quickecg.ui.components.EcgWaveformViewControls
import quickecg.ui.components.LeadData
import quickecg.ui.components.LeadStateIndicator
import quickecg.ui.components.SlidingSwitch
import quickecg.ui.viewModel.RecordViewModel


@Composable
fun RecordScreen(
    viewModel: RecordViewModel,
    settingsRepository: SettingsRepository,
    prerequisitesMet: Boolean,
    onRetryScan: () -> Unit = {},
    onOpenBluetoothSettings: () -> Unit = {},
    onOpenLocationSettings: () -> Unit = {},
    onOpenDrawer: () -> Unit = {},
    onAccept: () -> Unit = {}
) {
    val bleState by viewModel.bleState.collectAsState()
    val deviceInfo by viewModel.deviceInfo.collectAsState()
    val recState by viewModel.recState.collectAsState()
    val electrodeStatus by viewModel.electrodeStatus.collectAsState()
    val elapsed by viewModel.elapsedMs.collectAsState()
    val wfA by viewModel.waveformA.collectAsState()
    val wfB by viewModel.waveformB.collectAsState()
    val settings by settingsRepository.settings.collectAsState(initial = quickecg.data.AppSettings())

    val selectedMode by viewModel.selectedMode.collectAsState()
    val isSixLead = selectedMode.channelCount == 2
    val sampleRate600 = selectedMode.sampleRate == 600

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                androidx.compose.material3.IconButton(onClick = onOpenDrawer) {
                    Icon(Icons.Default.Menu, contentDescription = "Menu")
                }
                Text("Capture", style = MaterialTheme.typography.headlineSmall)
                Spacer(modifier = Modifier.size(48.dp))
            }

            Spacer(modifier = Modifier.height(8.dp))
            if (!prerequisitesMet) {
                PrerequisitesFailureCard(
                    onRetryScan = onRetryScan,
                    onOpenBluetoothSettings = onOpenBluetoothSettings,
                    onOpenLocationSettings = onOpenLocationSettings
                )
            }

            if (prerequisitesMet) {
                // Mode selector: 1-lead / 6-lead slider + 600Hz toggle.
                // Lead mode can be changed anytime (see RecordViewModel.toggleLeadMode).
                // 600Hz only before the device is open: not while capturing or reviewing.
                val sampleRate600Enabled = recState is Recorder.State.IDLE && bleState in setOf(
                    BleManager.BleState.IDLE,
                    BleManager.BleState.SCANNING,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Sliding lead mode toggle — 3/4 width
                    SlidingSwitch(
                        options = Pair("1-lead", "6-lead"),
                        isRightSelected = isSixLead,
                        onSelectionChanged = { viewModel.toggleLeadMode() },
                        enabled = true,
                        modifier = Modifier.weight(3f).height(50.dp),
                        leftContent = {
                            LeadStateIndicator(
                                modeLabel = "1-lead",
                                electrodeStatus = electrodeStatus,
                                channelCount = 1,
                                isSelected = !isSixLead,
                            )
                        },
                        rightContent = {
                            LeadStateIndicator(
                                modeLabel = "6-lead",
                                electrodeStatus = electrodeStatus,
                                channelCount = 2,
                                isSelected = isSixLead,
                            )
                        },
                    )
                    // 600Hz toggle button — 1/4 width
                    ModeToggleButton(
                        label = "600Hz",
                        enabled = sampleRate600,
                        isEnabled = sampleRate600Enabled,
                        onClick = { viewModel.toggleSampleRate600() },
                        modifier = Modifier.weight(1f).height(48.dp),
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))

                // Device info card — shown after mode selector for easier scanning
                DeviceInfoHeader(
                    deviceInfo,
                    bleState,
                    recState,
                    isReview = recState is Recorder.State.REVIEW
                )
                Spacer(modifier = Modifier.height(8.dp))

                // Build per-lead list from the two waveform buffers
                // Show both channels in 6-lead mode, only Lead I in 1-lead mode.
                val wfBVal = wfB
                val chA = electrodeStatus?.channels?.getOrNull(0)
                val chB = electrodeStatus?.channels?.getOrNull(1)
                val leads = if (isSixLead && wfBVal != null && wfBVal.isNotEmpty()) {
                    listOf(
                        LeadData(samples = wfA, color = null, signalStatus = chA),
                        LeadData(samples = wfBVal, color = null, signalStatus = chB)
                    )
                } else {
                    listOf(
                        LeadData(samples = wfA, color = null, signalStatus = chA)
                    )
                }

                EcgWaveformViewControls(
                    modifier = Modifier.fillMaxWidth().weight(1f), //.padding(horizontal = 12.dp, vertical = 4.dp),
                    leads = leads,
                    sampleRate = selectedMode.sampleRate,
                    isLiveRecording = recState !is Recorder.State.REVIEW,
                    settingsRepository = settingsRepository,
                    filterContext = quickecg.data.FilterContext.CAPTURE,
                )

                Spacer(modifier = Modifier.height(16.dp))

                val infoRowNonEmpty = RecordingInfoRow(recState, elapsed, settings.recordingDurationSeconds)

                if (infoRowNonEmpty)
                    Spacer(modifier = Modifier.height(16.dp))

                ControlButtons(
                    bleState = bleState,
                    recState = recState,
                    onStop = { viewModel.stop() },
                    onAccept = onAccept,
                    onRetake = { viewModel.retake() },
                    onDisconnect = { viewModel.disconnect() }
                )
            }
        }
    }
}

@Composable
fun PrerequisitesFailureCard(
    onRetryScan: () -> Unit = {},
    onOpenBluetoothSettings: () -> Unit = {},
    onOpenLocationSettings: () -> Unit = {}
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        shape = MaterialTheme.shapes.medium
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Warning, contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(24.dp))
                Spacer(modifier = Modifier.size(8.dp))
                Text("Prerequisites not met", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text("Bluetooth, Location, or permissions are missing. Tap Retry to re-check.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onOpenBluetoothSettings, modifier = Modifier.weight(1f)) {
                    Text("Bluetooth")
                }
                OutlinedButton(onClick = onOpenLocationSettings, modifier = Modifier.weight(1f)) {
                    Text("Location")
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Button(onClick = onRetryScan, modifier = Modifier.fillMaxWidth()) { Text("Retry") }
        }
    }
}

@Composable
fun DeviceInfoHeader(
    info: DeviceInfo?,
    bleState: BleManager.BleState,
    recState: Recorder.State,
    isReview: Boolean = false
) {
    // Status text shown when device info is not yet available or during review
    val statusText = when {
        info == null && !isReview -> when (bleState) {
            BleManager.BleState.IDLE -> "Touch the electrodes to start"
            BleManager.BleState.SCANNING -> "Touch the electrodes to start"
            BleManager.BleState.CONNECTING, BleManager.BleState.OPENING -> "Connecting..."
            else -> null
        }
        isReview -> when ((recState as Recorder.State.REVIEW).status) {
            RecordingStatus.COMPLETE -> "Recording Complete"
            RecordingStatus.ABORTED -> "Recording Aborted"
            RecordingStatus.REJECTED -> "Recording Rejected"
        }
        else -> null
    }

    val cardColor = when {
        isReview -> Color.Transparent
        info != null -> MaterialTheme.colorScheme.surfaceVariant
        else -> Color.Transparent
    }
    val fontColor = when {
        isReview -> Color.Black
        info != null -> MaterialTheme.colorScheme.primary
        else -> Color.Gray
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = cardColor)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            if (info != null) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(info.name, style = MaterialTheme.typography.titleMedium,
                        color = fontColor)
                    info.batteryLevel?.let {
                        Text("Batt ${it}%", style = MaterialTheme.typography.labelMedium,
                            color = if (it > 20) Color.Green else Color.Red)
                    }
                }
                info.serial?.let { Text("SN: $it", style = MaterialTheme.typography.bodySmall) }
                info.firmwareRevision?.let { Text("FW: $it", style = MaterialTheme.typography.bodySmall) }

            } else if (statusText != null) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(statusText, style = MaterialTheme.typography.titleMedium,
                        color = fontColor)
                }
            }
        }
    }
}

@Composable
fun RecordingInfoRow(state: Recorder.State, elapsedMs: Long, durationSeconds: Int): Boolean {
    var blockIsEmpty = false
    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
        Spacer(modifier = Modifier.weight(1f))
        when (state) {
            Recorder.State.RECORDING -> {
                val durationMs = durationSeconds * 1000L
                val remaining = (durationMs - elapsedMs) / 1000
                Text("Recording: ${elapsedMs / 1000}s / ${durationSeconds}s",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error)
                if (remaining in 1..9) {
                    Text("${remaining}s remaining",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error)
                }
            }
            Recorder.State.WAITING_ELECTRODES -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Waiting for electrodes...", style = MaterialTheme.typography.labelMedium, color = Color.Gray)
                }
            }
            is Recorder.State.REVIEW -> {
                val status = (state as Recorder.State.REVIEW).status.name
                Text("Recording $status", style = MaterialTheme.typography.labelMedium)
            }
            else -> {
                blockIsEmpty = true
            }
        }
    }
    return !blockIsEmpty
}

@Composable
fun ControlButtons(
    bleState: BleManager.BleState,
    recState: Recorder.State,
    onStop: () -> Unit,
    onAccept: () -> Unit,
    onRetake: () -> Unit,
    onDisconnect: () -> Unit
): Boolean {
    var blockIsEmpty = false
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        when (recState) {
            is Recorder.State.REVIEW -> {
                OutlinedButton(onClick = onRetake, modifier = Modifier.weight(1f)) { Text("Discard") }
                Button(onClick = onAccept, modifier = Modifier.weight(1f)) { Text("Save") }
            }
            Recorder.State.RECORDING -> {
                Button(onClick = onStop, modifier = Modifier.weight(1f)) {
                    Text("STOP RECORDING", style = MaterialTheme.typography.titleMedium)
                }
            }
            else -> {
                val haveDisconnect = (bleState == BleManager.BleState.OPEN && recState !is Recorder.State.REVIEW)
                if (haveDisconnect)
                    OutlinedButton(onClick = onDisconnect, modifier = Modifier.weight(1f)) {
                        Text("Disconnect")
                    }
                // IDLE / WAITING_ELECTRODES — nothing needed in buttons
                blockIsEmpty = !haveDisconnect
            }
        }
    }
    return !blockIsEmpty
}

/**
 * A simple toggle button with filled/outlined styling.
 * Used for the 600Hz sample rate toggle.
 */
@Composable
fun ModeToggleButton(
    label: String,
    enabled: Boolean,
    isEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (enabled) {
        Button(
            onClick = onClick,
            modifier = modifier,
            enabled = isEnabled,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier,
            enabled = isEnabled,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
