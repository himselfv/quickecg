package quickecg.ui.screen

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import quickecg.data.FilterContext
import quickecg.data.RawExport
import quickecg.data.SettingsRepository
import quickecg.data.model.RecordingData
import quickecg.data.model.RecordingMeta
import quickecg.recording.RawFileFormat
import quickecg.ui.components.EcgWaveformViewControls
import quickecg.ui.components.IconButtonWithDropdownMenu
import quickecg.ui.components.LeadData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RecordingViewScreen(
    meta: RecordingMeta,
    settingsRepository: SettingsRepository,
    onBack: () -> Unit,
    onEditMetadata: (RecordingMeta) -> Unit,
) {
    var loadState by remember(meta) { mutableStateOf<LoadState>(LoadState.Loading) }
    val scope = rememberCoroutineScope()

    // "Export PDF" dialog state
    var showExportPdf by remember { mutableStateOf(false) }

    BackHandler { onBack() }

    LaunchedEffect(meta) {
        val data = withContext(Dispatchers.IO) { RawFileFormat.read(meta.rawFile, meta) }
        loadState = if (data != null) LoadState.Loaded(data) else LoadState.Error
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f)
                ) {
                    RecordingItemTitle(meta = meta)
                    Text(
                        "${quickecg.data.model.Recording.textLabelForMode(meta.channelCount, meta.sampleRate)}  •  ${meta.durationMs / 1000}s",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                        textAlign = TextAlign.Center
                    )
                }
                // Actions menu — only active when data is loaded; sibling at outer Row so it stays visible
                val loadedData = (loadState as? LoadState.Loaded)?.data
                ActionsMenuButton(meta = meta, scope = scope, onEditMetadata = onEditMetadata,
                    onExportPdf = {
                        showExportPdf = true
                    })
            }

            when (val state = loadState) {
                is LoadState.Loading -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                is LoadState.Error -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Could not load recording", color = Color.Gray)
                }
                is LoadState.Loaded -> {
                    val data = state.data

                    // Build per-lead list from stored recording data
                    val leads = if (data.samplesB != null && data.samplesB.isNotEmpty()) {
                        listOf(
                            LeadData(samples = data.samplesA, color = null),
                            LeadData(samples = data.samplesB, color = null)
                        )
                    } else {
                        listOf(LeadData(samples = data.samplesA, color = null))
                    }

                    EcgWaveformViewControls(
                        modifier = Modifier.fillMaxSize(),
                        leads = leads,
                        sampleRate = meta.sampleRate,
                        isLiveRecording = false,
                        settingsRepository = settingsRepository,
                        filterContext = FilterContext.REVIEW,
                    )
                }
            }
        }

        // Export PDF preview dialog
        if (showExportPdf) {
            PrintPreviewDialog(
                meta = meta,
                settingsRepository = settingsRepository,
                onDismiss = { showExportPdf = false },
            )
        }
    }
}

@Composable
private fun ActionsMenuButton(
    meta: RecordingMeta,
    scope: kotlinx.coroutines.CoroutineScope,
    onEditMetadata: (RecordingMeta) -> Unit,
    onExportPdf: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current

    // "Save Raw" launcher — picks a ZIP filename, writes raw + companion JSON inside
    val saveZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            RawExport.exportToZip(context, meta, uri)
        }
    }

    IconButtonWithDropdownMenu(
        onIcon = { Icon(Icons.Default.FileDownload, contentDescription = "Actions") }
    ) {
        MenuItem(
            text = "Edit metadata",
            onClick = { onEditMetadata(meta) }
        )
        androidx.compose.material3.HorizontalDivider()
        MenuItem(
            text = "Save Raw",
            onClick = { saveZipLauncher.launch("${RawExport.exportFileName(meta)}.zip") }
        )
        MenuItem(
            text = "Export PDF",
            onClick = { onExportPdf() }
        )
    }
}

private sealed class LoadState {
    object Loading : LoadState()
    data class Loaded(val data: RecordingData) : LoadState()
    object Error : LoadState()
}

private fun formatDate(timestamp: Long): String =
    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(timestamp))

@Composable
fun RecordingItemTitle(
    meta: RecordingMeta,
    maxLines: Int = Int.MAX_VALUE,
) {
    val dateText = formatDate(meta.timestamp)
    val titleText = meta.title.orEmpty()
    val combinedText = if (titleText.isNotEmpty()) {
        "$dateText — $titleText"
    } else {
        dateText
    }
    Text(
        text = combinedText,
        style = MaterialTheme.typography.titleMedium,
        maxLines = maxLines,
        overflow = if (maxLines < Int.MAX_VALUE) TextOverflow.Ellipsis else TextOverflow.Clip
    )
}
