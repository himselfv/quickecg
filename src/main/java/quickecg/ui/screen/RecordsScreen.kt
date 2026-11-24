package quickecg.ui.screen

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import quickecg.data.RecordingIndex
import quickecg.data.model.RecordingMeta
import quickecg.data.model.RecordingStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// Year + month (1-based) as a simple pair
data class YearMonth(val year: Int, val month: Int) {
    fun prev() = if (month == 1) YearMonth(year - 1, 12) else YearMonth(year, month - 1)
    fun next() = if (month == 12) YearMonth(year + 1, 1) else YearMonth(year, month + 1)
    fun label(): String = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
        .format(Calendar.getInstance().also { it.set(year, month - 1, 1) }.time)
        .replaceFirstChar { it.uppercaseChar() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecordsScreen(
    selectedYearMonth: YearMonth,
    onYearMonthChange: (YearMonth) -> Unit,
    onOpenDrawer: () -> Unit,
    onViewRecording: (RecordingMeta) -> Unit,
    onImportRaw: (android.net.Uri) -> Unit,
) {
    val context = LocalContext.current
    var allRecordings by remember { mutableStateOf<List<RecordingMeta>>(emptyList()) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var longPressedItem by remember { mutableStateOf<RecordingMeta?>(null) }
    var confirmDeleteItem by remember { mutableStateOf<RecordingMeta?>(null) }
    var showMonthPicker by remember { mutableStateOf(false) }

    // Import launcher
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) onImportRaw(uri) }

    LaunchedEffect(refreshKey) {
        allRecordings = withContext(Dispatchers.IO) { RecordingIndex(context).getAll() }
    }

    // Months that have at least one recording
    val monthsWithData = remember(allRecordings) {
        allRecordings.map { meta ->
            Calendar.getInstance().also { it.timeInMillis = meta.timestamp }
                .let { YearMonth(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1) }
        }.toSet()
    }

    val filtered = remember(allRecordings, selectedYearMonth) {
        allRecordings.filter { meta ->
            val cal = Calendar.getInstance().also { it.timeInMillis = meta.timestamp }
            cal.get(Calendar.YEAR) == selectedYearMonth.year &&
                    cal.get(Calendar.MONTH) + 1 == selectedYearMonth.month
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Toolbar
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(Icons.Default.Menu, contentDescription = "Menu")
                }
                Text("History", style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = { importLauncher.launch("application/zip") }) {
                    Icon(Icons.Default.Add, contentDescription = "Import ZIP")
                }
            }

            // Month selector
            MonthSelector(
                selected = selectedYearMonth,
                onPrev = { onYearMonthChange(selectedYearMonth.prev()) },
                onNext = { onYearMonthChange(selectedYearMonth.next()) },
                onPickerOpen = { showMonthPicker = true }
            )

            HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp))

            // List (scrolls independently)
            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text("No recordings this month", color = Color.Gray, style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                    items(filtered, key = { it.id }) { meta ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp)
                                .combinedClickable(
                                    onClick = { onViewRecording(meta) },
                                    onLongClick = { longPressedItem = meta }
                                ),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                        ) {
                            RecordingListItem(meta)
                        }
                    }
                }
            }
        }
    }

    if (showMonthPicker) {
        MonthPickerDialog(
            selected = selectedYearMonth,
            monthsWithData = monthsWithData,
            onSelect = { ym -> showMonthPicker = false; onYearMonthChange(ym) },
            onDismiss = { showMonthPicker = false }
        )
    }

    longPressedItem?.let { item ->
        AlertDialog(
            onDismissRequest = { longPressedItem = null },
            title = {
                RecordingItemTitle(meta = item)
            },
            text = { Text("${quickecg.data.model.Recording.textLabelForMode(item.channelCount, item.sampleRate)}  •  ${item.durationMs / 1000}s") },
            confirmButton = {
                TextButton(onClick = { longPressedItem = null; onViewRecording(item) }) {
                    Text("View")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    longPressedItem = null
                    confirmDeleteItem = item
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            }
        )
    }

    confirmDeleteItem?.let { item ->
        AlertDialog(
            onDismissRequest = { confirmDeleteItem = null },
            title = { Text("Delete recording") },
            text = { Text("Are you sure you want to delete this recording? This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteItem = null
                    RecordingIndex(context).delete(item.id)
                    refreshKey++
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteItem = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun MonthSelector(
    selected: YearMonth,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onPickerOpen: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onPrev, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month",
                modifier = Modifier.size(32.dp))
        }
        Text(
            text = selected.label(),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onPickerOpen)
                .padding(vertical = 8.dp),
            textAlign = TextAlign.Center
        )
        IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month",
                modifier = Modifier.size(32.dp))
        }
    }
}

@Composable
private fun MonthPickerDialog(
    selected: YearMonth,
    monthsWithData: Set<YearMonth>,
    onSelect: (YearMonth) -> Unit,
    onDismiss: () -> Unit
) {
    val monthNames = (1..12).map { m ->
        SimpleDateFormat("MMM", Locale.getDefault())
            .format(Calendar.getInstance().also { it.set(2000, m - 1, 1) }.time)
            .replaceFirstChar { it.uppercaseChar() }
    }

    // Year range: from earliest recording year to current year, or at least current±2
    val currentYear = Calendar.getInstance().get(Calendar.YEAR)
    val minYear = (monthsWithData.minOfOrNull { it.year } ?: currentYear).coerceAtMost(currentYear - 1)
    val maxYear = currentYear
    val years = (maxYear downTo minYear).toList()

    var pickerYear by remember { mutableIntStateOf(selected.year.coerceIn(minYear, maxYear)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = null,
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Year row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { if (pickerYear > minYear) pickerYear-- },
                        enabled = pickerYear > minYear
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Prev year")
                    }
                    Text(
                        "$pickerYear",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.width(80.dp),
                        textAlign = TextAlign.Center
                    )
                    IconButton(
                        onClick = { if (pickerYear < maxYear) pickerYear++ },
                        enabled = pickerYear < maxYear
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next year")
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Month grid (3 columns × 4 rows)
                for (row in 0 until 4) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        for (col in 0 until 3) {
                            val month = row * 3 + col + 1
                            val ym = YearMonth(pickerYear, month)
                            val hasData = ym in monthsWithData
                            val isSelected = ym == selected

                            val bg = when {
                                isSelected -> MaterialTheme.colorScheme.primary
                                hasData -> MaterialTheme.colorScheme.primaryContainer
                                else -> Color.Transparent
                            }
                            val textColor = when {
                                isSelected -> MaterialTheme.colorScheme.onPrimary
                                hasData -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> MaterialTheme.colorScheme.onSurface
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(4.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(bg)
                                    .then(
                                        if (hasData && !isSelected)
                                            Modifier.border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                                        else Modifier
                                    )
                                    .clickable { onSelect(ym) }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    monthNames[month - 1],
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (hasData || isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = textColor,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun RecordingListItem(meta: RecordingMeta) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Title + status in a compact row — no SpaceBetween to avoid
        // unexpected height expansion; title uses weight to push status right.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = if (meta.title.isNotEmpty()) "${formatDate(meta.timestamp)} — ${meta.title}"
                else formatDate(meta.timestamp),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            val (label, color) = when (meta.status) {
                RecordingStatus.COMPLETE -> "Complete" to Color(0xFF4CAF50)
                RecordingStatus.ABORTED -> "Aborted" to Color(0xFFFFC107)
                RecordingStatus.REJECTED -> "Rejected" to Color.Gray
            }
            Text(label, style = MaterialTheme.typography.labelMedium, color = color)
        }
        Text(
            "${quickecg.data.model.Recording.textLabelForMode(meta.channelCount, meta.sampleRate)}  •  ${meta.durationMs / 1000}s  •  ${meta.sampleRate} Hz",
            style = MaterialTheme.typography.bodySmall,
            color = Color.Gray
        )
        meta.deviceSerial?.let {
            Text("SN: $it", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
    }
}

private fun formatDate(timestamp: Long): String =
    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(timestamp))
