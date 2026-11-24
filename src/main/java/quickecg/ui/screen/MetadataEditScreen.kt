package quickecg.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import quickecg.data.RecordingIndex
import quickecg.data.model.RecordingMeta
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Modes for MetadataEditScreen. */
sealed class MetadataEditMode {
    /** Edit existing recording's metadata. */
    data class Edit(val meta: RecordingMeta) : MetadataEditMode()
    /** Import a new recording — back confirms discarding. */
    data class Import(val meta: RecordingMeta) : MetadataEditMode()
    /** Post-save: recording just saved, auto-opened for metadata. Back goes to capture screen. */
    data class PostSave(val meta: RecordingMeta) : MetadataEditMode()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MetadataEditScreen(
    mode: MetadataEditMode,
    onSave: (RecordingMeta) -> Unit,
    onCancel: () -> Unit,
    onPostSaveBack: (() -> Unit)? = null,
) {
    val existingMeta = when (mode) {
        is MetadataEditMode.Edit -> mode.meta
        is MetadataEditMode.Import -> mode.meta
        is MetadataEditMode.PostSave -> mode.meta
    }
    var title by remember { mutableStateOf(existingMeta.title) }
    var comments by remember { mutableStateOf(existingMeta.comments) }

    // Datetime state
    var datetimeMillis by remember {
        mutableLongStateOf(existingMeta.timestamp)
    }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val index = remember { RecordingIndex(context) }

    // Discard/exit confirmation for import mode (shared by back handler and top bar button)
    var showDiscardConfirm by remember { mutableStateOf(false) }
    val onDiscard = {
        when (mode) {
            is MetadataEditMode.Import -> showDiscardConfirm = true
            is MetadataEditMode.PostSave -> onPostSaveBack!!()
            is MetadataEditMode.Edit -> onCancel()
        }
    }
    BackHandler { onDiscard() }

    if (mode is MetadataEditMode.Import && showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text("Discard import?") },
            text = { Text("The imported recording will be discarded.") },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardConfirm = false
                    onCancel()
                }) {
                    Text("Discard", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (mode is MetadataEditMode.PostSave && showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text("Leave metadata edit?") },
            text = { Text("Return to the capture screen without editing.") },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardConfirm = false
                    onPostSaveBack!!()
                }) {
                    Text("Back")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDiscard) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text(
                    if (mode is MetadataEditMode.Import) "Import recording" else "Edit metadata",
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(onClick = {
                    // For import: generate a new ID
                    val id = existingMeta.id
                    val updated = existingMeta.copy(
                        id = id,
                        timestamp = datetimeMillis,
                        title = title,
                        comments = comments,
                    )
                    if (mode is MetadataEditMode.Edit || mode is MetadataEditMode.PostSave) {
                        index.upsert(updated)
                    }
                    onSave(updated)
                }) {
                    Icon(Icons.Default.Save, contentDescription = null)
                    Text("Save")
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Mode info header
                    Column {
                        Text(quickecg.data.model.Recording.textLabelForMode(existingMeta.channelCount, existingMeta.sampleRate), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    }

                    // Title field
                    Text("Title", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    BasicTextField(
                        value = title,
                        onValueChange = { title = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        decorationBox = { inner ->
                            if (title.isEmpty()) {
                                Text("Optional title", style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
                            }
                            inner()
                        }
                    )

                    // Comments field
                    Text("Comments", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    BasicTextField(
                        value = comments,
                        onValueChange = { comments = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        decorationBox = { inner ->
                            if (comments.isEmpty()) {
                                Text("Optional comments", style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
                            }
                            inner()
                        }
                    )

                    // Datetime field
                    Text("Date and time", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            formatDate(datetimeMillis),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { showDatePicker = true }) {
                            Text("Edit")
                        }
                    }
                }
            }
        }
    }

    // Date picker dialog
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = datetimeMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        // Keep the existing time part, replace the date
                        val cal = Calendar.getInstance().apply { timeInMillis = datetimeMillis }
                        cal.timeInMillis = millis
                        datetimeMillis = cal.timeInMillis
                        showDatePicker = false
                        showTimePicker = true
                    } ?: run {
                        showDatePicker = false
                    }
                }) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    // Time picker dialog (shown after date selection)
    if (showTimePicker) {
        val cal = Calendar.getInstance().apply { timeInMillis = datetimeMillis }
        val timePickerState = rememberTimePickerState(
            initialHour = cal.get(Calendar.HOUR_OF_DAY),
            initialMinute = cal.get(Calendar.MINUTE),
            is24Hour = false
        )
        var timeSelectionConfirmed by remember { mutableStateOf(false) }

        DatePickerDialog(
            onDismissRequest = {
                showTimePicker = false
                timeSelectionConfirmed = false
            },
            confirmButton = {
                TextButton(onClick = {
                    val newCal = Calendar.getInstance().apply {
                        timeInMillis = datetimeMillis
                        set(Calendar.HOUR_OF_DAY, timePickerState.hour)
                        set(Calendar.MINUTE, timePickerState.minute)
                    }
                    datetimeMillis = newCal.timeInMillis
                    showTimePicker = false
                    timeSelectionConfirmed = false
                }) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showTimePicker = false
                    timeSelectionConfirmed = false
                }) {
                    Text("Cancel")
                }
            }
        ) {
            TimePicker(state = timePickerState)
        }
    }
}

private fun formatDate(timestamp: Long): String =
    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(timestamp))
