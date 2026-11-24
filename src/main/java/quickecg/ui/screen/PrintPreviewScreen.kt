package quickecg.ui.screen

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import quickecg.data.DisplaySettings
import quickecg.data.FilterContext
import quickecg.data.GraphSettings
import quickecg.data.PdfExport
import quickecg.data.PrintContext
import quickecg.data.PrintSettings
import quickecg.data.RawExport
import quickecg.data.SettingsRepository
import quickecg.data.model.RecordingData
import quickecg.data.model.RecordingMeta
import quickecg.processing.FilterSettings
import quickecg.recording.RawFileFormat
import quickecg.ui.components.CollapsibleGroup
import quickecg.ui.components.FilterSettingsBlock
import quickecg.ui.components.GraphDisplaySettings
import quickecg.ui.components.GraphLayoutSettings
import quickecg.ui.components.GraphScaleEditor
import quickecg.ui.components.PageFormatCombobox
import quickecg.ui.components.SixLeadDisplayModeDropdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen dialog for preparing and exporting a PDF recording.
 *
 * Layout:
 *   [TopAppBar — sticky at top: back arrow + title]
 *   [Scrollable content: presentation info, page format selector, display settings,
 *    scale settings, filter settings]
 *   [Action buttons — sticky at bottom: Open PDF, Save PDF]
 *
 * Locked to the screen: BackHandler + no outside-dismiss.
 * User must explicitly complete or back out.
 *
 * @param meta Recording metadata.
 * @param settingsRepository Repository for loading/saving context-specific settings.
 * @param onDismiss Called when the dialog is dismissed (without saving).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrintPreviewDialog(
    meta: RecordingMeta,
    settingsRepository: SettingsRepository,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    BackHandler { onDismiss() }

    // ── Load recording data ──────────────────────────────────────────
    var loadState by remember(meta) { mutableStateOf<PrintLoadState>(PrintLoadState.Loading) }

    LaunchedEffect(meta) {
        val data = withContext(Dispatchers.IO) {
            RawFileFormat.read(meta.rawFile, meta)
        }
        loadState = if (data != null) PrintLoadState.Loaded(data) else PrintLoadState.Error
    }

    // ── Load per-context settings (PRINT context) ────────────────────
    var displaySettings by remember(meta) {
        mutableStateOf<DisplaySettings>(DisplaySettings.Default)
    }
    var graphSettings by remember(meta) {
        mutableStateOf<GraphSettings>(GraphSettings.Default)
    }
    var filterSettings by remember(meta) {
        mutableStateOf<FilterSettings>(FilterSettings.DefaultPrint)
    }

    // ── Global print (page format) settings ──────────────────────────
    var printSettings by remember(meta) {
        mutableStateOf<PrintSettings>(PrintSettings.Default)
    }

    LaunchedEffect(meta) {
        displaySettings = settingsRepository.loadDisplaySettings(FilterContext.PRINT)
        graphSettings = settingsRepository.loadGraphSettings(FilterContext.PRINT)
        filterSettings = settingsRepository.loadFilterSettings(FilterContext.PRINT)
        printSettings = settingsRepository.loadPrintSettings()
    }

    // ── Pending save state ───────────────────────────────────────────
    var pendingSave by remember { mutableStateOf<PrintContext?>(null) }

    // ── PDF save launcher ────────────────────────────────────────────
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null && pendingSave != null) {
            val printCtx = pendingSave
            pendingSave = null
            scope.launch(Dispatchers.IO) {
                PdfExport.writePdfToUri(context, printCtx!!, uri)
            }
            scope.launch {
                val intent = withContext(Dispatchers.IO) {
                    PdfExport.viewPdfIntent(context, printCtx!!)
                }
                context.startActivity(intent)
            }
            onDismiss()
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background // Explicit opaque color
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Toolbar
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text("Export PDF", style = MaterialTheme.typography.titleLarge)
                Spacer(modifier = Modifier.size(48.dp))
            }

            // Scrollable content
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .fillMaxWidth()
                    .padding(start=16.dp, end=16.dp)
            ) {
                when (val state = loadState) {
                    is PrintLoadState.Loading -> {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    is PrintLoadState.Error -> {
                        Text(
                            "Could not load recording data",
                            color = Color.Gray,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                    is PrintLoadState.Loaded -> {
                        val data = state.data

                        // ── Presentation info ────────────────────────
                        PresentationInfo(
                            meta = meta,
                            modeLabel = quickecg.data.model.Recording.textLabelForMode(meta.channelCount, meta.sampleRate),
                            samplesB = data.samplesB,
                            displaySettings = displaySettings,
                            graphSettings = graphSettings,
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        val isSixLead = data.samplesB != null && data.samplesB.isNotEmpty()
                        if (isSixLead) {
                            // Lead mode selector
                            SixLeadDisplayModeDropdown(
                                selected = displaySettings.sixLeadDisplayMode,
                                onSelectedChange = {
                                    displaySettings = displaySettings.copy(sixLeadDisplayMode = it)
                                    scope.launch {
                                        settingsRepository.saveDisplaySettings(
                                            FilterContext.PRINT,
                                            displaySettings
                                        )
                                    }
                                },
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }

                        PageFormatCombobox(
                            context = context,
                            printSettings = printSettings,
                            onPrintSettingsChange = { newPrintSettings: PrintSettings ->
                                printSettings = newPrintSettings
                                scope.launch {
                                    settingsRepository.savePrintSettings(printSettings)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // Scale controls
                        val onGraphSettingsChange = { newSettings: GraphSettings ->
                            graphSettings = newSettings
                            scope.launch {
                                settingsRepository.saveGraphSettings(FilterContext.PRINT, newSettings)
                            }
                            Unit
                        }
                        GraphScaleEditor(
                            mmPerMv = graphSettings.mmPerMv,
                            mmPerSecond = graphSettings.mmPerSecond,
                            onMmPerMvChange = { onGraphSettingsChange(graphSettings.copy(mmPerMv = it)) },
                            onMmPerSecondChange = { onGraphSettingsChange(graphSettings.copy(mmPerSecond = it)) },
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // ── Filter settings ────────────────────────
                        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                            Column() {
                                FilterSettingsBlock(
                                    filterSettings = filterSettings,
                                    onSettingsChange = { newSettings ->
                                        filterSettings = newSettings
                                        scope.launch { settingsRepository.saveFilterSettings(FilterContext.PRINT, newSettings) }
                                    },
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // ── Graph display settings ─────────────────
                        GraphDisplaySection(
                            settings = displaySettings,
                            onSettingsChange = { newSettings ->
                                displaySettings = newSettings
                                scope.launch {
                                    settingsRepository.saveDisplaySettings(FilterContext.PRINT, newSettings)
                                }
                            },
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // ── Scale & layout settings ────────────────
                        LayoutSettingsSection(
                            settings = graphSettings,
                            onSettingsChange = onGraphSettingsChange,
                        )

                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }

            // ── Action buttons (bottom) ────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        // Open PDF — uses PrintContext-aware rendering (same as Save)
                        when (val state = loadState) {
                            is PrintLoadState.Loaded -> {
                                val printCtx = PrintContext.fromRecording(
                                    state.data,
                                    displaySettings,
                                    graphSettings,
                                    filterSettings,
                                    printSettings,
                                )
                                scope.launch {
                                    val intent = withContext(Dispatchers.IO) {
                                        PdfExport.viewPdfIntent(context, printCtx)
                                    }
                                    context.startActivity(intent)
                                }
                            }
                            else -> onDismiss()
                        }
                    },
                    enabled = loadState is PrintLoadState.Loaded
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                    Text("Open")
                }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        // Save PDF — captures current settings into a PrintContext snapshot,
                        // then launches the file picker.
                        when (val state = loadState) {
                            is PrintLoadState.Loaded -> {
                                pendingSave = PrintContext.fromRecording(
                                    state.data,
                                    displaySettings,
                                    graphSettings,
                                    filterSettings,
                                    printSettings,
                                )
                                saveLauncher.launch("${RawExport.exportFileName(meta)}.pdf")
                            }
                            else -> { /* no-op */ }
                        }
                    },
                    enabled = loadState is PrintLoadState.Loaded
                ) {
                    Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                    Text("Save PDF")
                }
            }
        }
    }
}

// ── Load state ──────────────────────────────────────────────

private sealed class PrintLoadState {
    object Loading : PrintLoadState()
    data class Loaded(val data: RecordingData) : PrintLoadState()
    object Error : PrintLoadState()
}

/**
 * Shows recording metadata: date, time, mode, duration, device SN, and a description
 * of what's being exported.
 */
@Composable
private fun PresentationInfo(
    meta: RecordingMeta,
    modeLabel: String,
    samplesB: List<Short>?,
    displaySettings: DisplaySettings,
    graphSettings: GraphSettings,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            val dateText = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
                .format(Date(meta.timestamp))
            val dur = "${meta.durationMs / 1000}s"

            Text("Date: $dateText", style = MaterialTheme.typography.bodyMedium)
            Text("Mode: $modeLabel", style = MaterialTheme.typography.bodyMedium)
            Text("Duration: $dur", style = MaterialTheme.typography.bodyMedium)
            meta.deviceSerial?.let {
                Text("Device SN: $it", style = MaterialTheme.typography.bodyMedium)
            }
            meta.bpm?.let {
                Text("Heart rate (rough estimate): ${"%.0f".format(it)} BPM", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun GraphDisplaySection(
    settings: DisplaySettings,
    onSettingsChange: (DisplaySettings) -> Unit,
) {
    CollapsibleGroup(title="Display settings:") {
        // Show the rest of the display settings (grid, rulers, lead names, colors)
        GraphDisplaySettings(
            settings = settings,
            onSettingsChange = onSettingsChange,
        )
    }
}

@Composable
private fun LayoutSettingsSection(
    settings: GraphSettings,
    onSettingsChange: (GraphSettings) -> Unit,
) {
    CollapsibleGroup(title="Layout settings") {
        // Show the rest of the display settings (grid, rulers, lead names, colors)
        GraphLayoutSettings(
            settings = settings,
            onSettingsChange = onSettingsChange,
        )
    }
}
