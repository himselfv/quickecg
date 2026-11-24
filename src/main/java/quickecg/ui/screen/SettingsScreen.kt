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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import quickecg.data.FilterContext
import quickecg.data.GraphSettings
import quickecg.data.SettingsRepository
import quickecg.BuildCfg
import quickecg.ui.DisclaimerContent
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    settingsRepository: SettingsRepository,
    onOpenDrawer: () -> Unit = {}
) {
    val settings by settingsRepository.settings.collectAsState(initial = quickecg.data.AppSettings())
    val scope = rememberCoroutineScope()

    // Graph settings for the settings screen (CAPTURE context as the default/global editor).
    // In the future this can be made context-aware with a context selector.
    var graphSettings by remember {
        mutableStateOf(GraphSettings.Default)
    }
    LaunchedEffect(Unit) {
        scope.launch {
            graphSettings = settingsRepository.loadGraphSettings(FilterContext.CAPTURE)
        }
    }

    // Display settings for the settings screen (CAPTURE context as the default/global editor).
    var displaySettings by remember {
        mutableStateOf(quickecg.data.DisplaySettings.Default)
    }
    LaunchedEffect(Unit) {
        scope.launch {
            displaySettings = settingsRepository.loadDisplaySettings(FilterContext.CAPTURE)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                androidx.compose.material3.IconButton(onClick = onOpenDrawer) {
                    Icon(Icons.Default.Menu, contentDescription = "Menu")
                }
                Text("Settings", style = MaterialTheme.typography.headlineSmall)
                Spacer(modifier = Modifier.size(48.dp))
            }

            // ── Recording ──────────────────────────────────────────────────
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Recording", style = MaterialTheme.typography.titleMedium)

                    Spacer(modifier = Modifier.height(4.dp))

                    Text("Duration: ${settings.recordingDurationSeconds} sec",
                        style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = settings.recordingDurationSeconds.toFloat(),
                        onValueChange = { scope.launch { settingsRepository.updateRecordingDurationSeconds(it.toInt()) } },
                        valueRange = 10f..120f,
                        steps = 21,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = settings.waitForElectrodes,
                            onCheckedChange = { scope.launch { settingsRepository.updateWaitForElectrodes(it) } }
                        )
                        Text("Wait for electrodes", style = MaterialTheme.typography.bodyMedium)
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = settings.abortOnElectrodeRemoval,
                            onCheckedChange = { scope.launch { settingsRepository.updateAbortOnElectrodeRemoval(it) } }
                        )
                        Text("Abort on electrode removal", style = MaterialTheme.typography.bodyMedium)
                    }

                    Text("Grace period: ${settings.gracePeriodSeconds} sec",
                        style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = settings.gracePeriodSeconds.toFloat(),
                        onValueChange = { scope.launch { settingsRepository.updateGracePeriodSeconds(it.toInt()) } },
                        valueRange = 0f..15f,
                        steps = 14,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // ── About ──────────────────────────────────────────────────────
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("About", style = MaterialTheme.typography.titleMedium)
                    Text("${BuildCfg.USER_TITLE} ${BuildCfg.VERSION}", style = MaterialTheme.typography.bodyMedium)
                    DisclaimerContent()
                    Text("Released under the MIT License. Provided \"as is\", without warranty of any kind.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }

        }
    }
}

