package quickecg.ui.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DisplaySettings
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.outlined.PermDataSetting
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import quickecg.data.AppSettings
import quickecg.data.DisplaySettings
import quickecg.data.FilterContext
import quickecg.data.GraphSettings
import quickecg.data.SettingsRepository
import quickecg.processing.FilterSettings
import kotlinx.coroutines.launch


/**
 * Wrapper around [EcgWaveformView] that adds filter/denoise and graph settings controls below the waveform.
 *
 * Each [filterContext] gets its own independent set of filter/denoise, graph scale/layout,
 * and display settings (grid, rulers, lead names, stats, colour scheme).
 *
 * Layout:
 *   [EcgWaveformView]
 *   [Six-lead mode] [Display settings] [Scale settings]
 *   [ ] Detrend   Denoise: [None]   [Details ▼]
 *   ┌─ Details expanded block ───────────────────────────────────────┐
 *   │ BandPassSettingsBlock or DWTSettingsBlock                      │
 *   └────────────────────────────────────────────────────────────────┘
 */
@Composable
fun EcgWaveformViewControls(
    modifier: Modifier = Modifier,
    leads: List<quickecg.ui.components.LeadData>,
    sampleRate: Int,
    isLiveRecording: Boolean = true,
    settingsRepository: SettingsRepository,
    filterContext: FilterContext = FilterContext.CAPTURE,
) {
    val appSettings by settingsRepository.settings.collectAsState(initial = AppSettings())
    val scope = rememberCoroutineScope()

    // ── Filter settings: loaded once per context from DataStore, then locally mutable ──
    var filterSettings by remember(filterContext) {
        mutableStateOf<FilterSettings>(FilterSettings.DefaultCapture)
    }

    // Load context-specific filter settings when the composable mounts or context changes.
    LaunchedEffect(filterContext) {
        filterSettings = settingsRepository.loadFilterSettings(filterContext)
    }

    // ── Graph settings: loaded once per context from DataStore, then locally mutable ──
    var graphSettings by remember(filterContext) {
        mutableStateOf<GraphSettings>(GraphSettings.Default)
    }

    // Load context-specific graph settings when the composable mounts or context changes.
    LaunchedEffect(filterContext) {
        graphSettings = settingsRepository.loadGraphSettings(filterContext)
    }

    // ── Display settings: loaded once per context from DataStore, then locally mutable ──
    var displaySettings by remember(filterContext) {
        mutableStateOf<DisplaySettings>(DisplaySettings.Default)
    }

    // Load context-specific display settings when the composable mounts or context changes.
    LaunchedEffect(filterContext) {
        displaySettings = settingsRepository.loadDisplaySettings(filterContext)
    }

    val colors = EcgWaveformColors(
        gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
        textColor = MaterialTheme.colorScheme.onSurface
    )

    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {

    Column(modifier = Modifier.fillMaxSize()) {
        // Waveform view — fills remaining space, leaving room for controls below
        EcgWaveformView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            leads = leads,
            sampleRate = sampleRate,
            mmPerSecond = graphSettings.mmPerSecond,
            mmPerMv = graphSettings.mmPerMv,
            isLiveRecording = isLiveRecording,
            layoutSettings = graphSettings,
            displaySettings = displaySettings,
            colors = colors,
            filterSettings = filterSettings,
        )

        Spacer(modifier = Modifier.height(4.dp))

        // Controls card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
            )
        ) {
            Column(
//                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
//                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                var showScaleSettings by remember { mutableStateOf(false) }
                var showGraphDisplaySettings by remember { mutableStateOf(false) }
                var showGraphLayoutSettings by remember { mutableStateOf(false) }

                // Six-lead display mode row + two settings buttons
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (leads.size > 1) {
                        SixLeadDisplayModeDropdown(
                            modifier = Modifier.weight(1f),
                            selected = displaySettings.sixLeadDisplayMode,
                            onSelectedChange = {
                                displaySettings = displaySettings.copy(sixLeadDisplayMode = it)
                                scope.launch { settingsRepository.saveDisplaySettings(filterContext, displaySettings) }
                            },
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    FilledTonalIconButton(shape = RoundedCornerShape(8.dp), onClick = { showScaleSettings = true }) {
                        Icon(Icons.Default.Straighten, contentDescription = "Scale")
                    }

                    FilledTonalIconButton(shape = RoundedCornerShape(8.dp), onClick = { showGraphDisplaySettings = true }) {
                        Icon(Icons.Default.DisplaySettings, contentDescription = "Display")
                    }

                    FilledTonalIconButton(shape = RoundedCornerShape(8.dp), onClick = { showGraphLayoutSettings = true }) {
                        Icon(Icons.Outlined.PermDataSetting, contentDescription = "Layout")
                    }

                    val onGraphSettingsChange = { newSettings: GraphSettings ->
                        graphSettings = newSettings
                        scope.launch {
                            settingsRepository.saveGraphSettings(filterContext, newSettings)
                        }
                        Unit
                    }
                    if (showScaleSettings) {
                        PopupBottomSheet(
                            onDismiss = { showScaleSettings = false },
                        ) {
                            //Prevent focusing on the edit box, making it pop up keyboard immediately
                            Box(
                                modifier = Modifier
                                    .size(1.dp)
                                    .focusable()
                            )
                            GraphScaleEditor(
                                mmPerMv = graphSettings.mmPerMv,
                                mmPerSecond = graphSettings.mmPerSecond,
                                onMmPerMvChange = { onGraphSettingsChange(graphSettings.copy(mmPerMv = it)) },
                                onMmPerSecondChange = { onGraphSettingsChange(graphSettings.copy(mmPerSecond = it)) },
                            )
                        }
                    }

                    if (showGraphDisplaySettings) {
                        GraphDisplayBottomSheet(
                            settings = displaySettings,
                            onSettingsChange = { newSettings ->
                                displaySettings = newSettings
                                scope.launch { settingsRepository.saveDisplaySettings(filterContext, newSettings) }
                            },
                            onDismiss = { showGraphDisplaySettings = false },
                        )
                    }

                    if (showGraphLayoutSettings) {
                        GraphLayoutBottomSheet(
                            settings = graphSettings,
                            onSettingsChange = { newSettings -> onGraphSettingsChange(newSettings) },
                            onDismiss = { showGraphLayoutSettings = false },
                        )
                    }
                }

                FilterSettingsBlock(
                    filterSettings = filterSettings,
                    onSettingsChange = { newSettings ->
                        filterSettings = newSettings
                        scope.launch { settingsRepository.saveFilterSettings(filterContext, newSettings) }
                    },
                )
            }
        }
    }
    }
}
