package quickecg.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import quickecg.data.DisplaySettings
import quickecg.data.GraphSettings
import quickecg.data.SixLeadDisplayMode
import quickecg.data.VerticalOverflowBehavior
import quickecg.data.fullLabel
import quickecg.data.sixLeadDisplayModeFullLabels
import quickecg.ui.color.LeadColorScheme
import quickecg.ui.color.allSchemes
import quickecg.ui.color.colorsForDisplay
import quickecg.ui.color.findById
import kotlinx.coroutines.CoroutineScope


// ── Lead mode selector ──────────────────────────────────────────────

/** Dropdown for the six-lead display mode: Two Lead, Six Standard, Six Anatomical. */
@Composable
fun SixLeadDisplayModeDropdown(
    selected: SixLeadDisplayMode,
    onSelectedChange: (SixLeadDisplayMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val options = sixLeadDisplayModeFullLabels()

    Box(modifier = modifier) {
        TextButton(onClick = { expanded = true }) {
            Text("Display: ${options.find { it.first == selected }?.second ?: SixLeadDisplayMode.TWO_LEAD.fullLabel}")
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { (mode, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        onSelectedChange(mode)
                        expanded = false
                    }
                )
            }
        }
    }
}


// ── Graph display options ───────────────────────────────────────────

/**
 * Graph display settings: visibility toggles (grid, rulers, lead names, stats)
 * plus the colour-scheme selector.
 *
 * Used both inline in [SettingsScreen] and inside the bottom-modal sheet
 * opened from [EcgWaveformViewControls].
 *
 * @param settings Current display settings (read-only; use [onSettingsChange] to modify).
 * @param onSettingsChange Called with a copy of [settings] when any value changes.
 * @param scope CoroutineScope used for launching display-settings updates when the
 *   colour scheme selector is used inside this composable (the SettingsScreen caller
 *   manages its own scope for the inline use-case).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GraphDisplaySettings(
    settings: DisplaySettings,
    onSettingsChange: (DisplaySettings) -> Unit,
    modifier: Modifier = Modifier,
    scope: CoroutineScope = rememberCoroutineScope(),
) {
    Column(modifier = modifier) {
        Text("Show:", style = MaterialTheme.typography.titleMedium)

        // ── Toggle chips ──────────────────────────────────────────────
        // Note: no extra Column wrapper here — LazyVerticalGrid is placed
        // directly inside the outer Column to avoid nested-scrollable constraint
        // violations when this composable lives inside a verticalScroll() context.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilterChip(
                selected = settings.showEcgGrid,
                onClick = { onSettingsChange(settings.copy(showEcgGrid = !settings.showEcgGrid)) },
                label = { Text("Grid") },
                leadingIcon = if (settings.showEcgGrid) {
                    {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize)
                        )
                    }
                } else null,
            )
            FilterChip(
                selected = settings.showTimeRuler,
                onClick = { onSettingsChange(settings.copy(showTimeRuler = !settings.showTimeRuler)) },
                label = { Text("Time ruler") },
                leadingIcon = if (settings.showTimeRuler) {
                    {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize)
                        )
                    }
                } else null,
            )
            FilterChip(
                selected = settings.showAmplitudeRuler,
                onClick = { onSettingsChange(settings.copy(showAmplitudeRuler = !settings.showAmplitudeRuler)) },
                label = { Text("Amplitude ruler") },
                leadingIcon = if (settings.showAmplitudeRuler) {
                    {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize)
                        )
                    }
                } else null,
            )
            FilterChip(
                selected = settings.showLeadNames,
                onClick = { onSettingsChange(settings.copy(showLeadNames = !settings.showLeadNames)) },
                label = { Text("Lead names") },
                leadingIcon = if (settings.showLeadNames) {
                    {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize)
                        )
                    }
                } else null,
            )
            FilterChip(
                selected = settings.showSignalStats,
                onClick = { onSettingsChange(settings.copy(showSignalStats = !settings.showSignalStats)) },
                label = { Text("Stats") },
                leadingIcon = if (settings.showSignalStats) {
                    {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize)
                        )
                    }
                } else null,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ── Colour scheme selector ────────────────────────────────────
        ColorSchemeSelector(
            selectedSchemeId = settings.selectedLeadColorSchemeId,
            onSchemeSelected = { schemeId ->
                onSettingsChange(settings.copy(selectedLeadColorSchemeId = schemeId))
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GraphDisplayBottomSheet(
    settings: DisplaySettings,
    onSettingsChange: (DisplaySettings) -> Unit,
    onDismiss: () -> Unit,
) {
    PopupBottomSheet(onDismiss = onDismiss) {
        GraphDisplaySettings(
            settings = settings,
            onSettingsChange = onSettingsChange,
        )
    }
}


// ── Color scheme selector ───────────────────────────────────────────

/**
 * Full-width button showing the current colour scheme as a row of 6 coloured boxes.
 * Tapping opens a [ModalBottomSheet] listing all available schemes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColorSchemeSelector(
    selectedSchemeId: String,
    onSchemeSelected: (String) -> Unit,
) {
    var sheetExpanded by remember { mutableStateOf(false) }

    val selectedScheme = findById(selectedSchemeId)
    val schemeColors = selectedScheme.colorsForDisplay(SixLeadDisplayMode.SIX_STANDARD)

    //val controlTitle = selectedScheme.displayName
    //Alternatively: Just say "Colors:". Let's us save one line on this caption, and the scheme names only matter in the dropdown.
    val controlTitle = "Colors:"

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { sheetExpanded = true }
                .padding(vertical = 8.dp)
        ) {
            //Text(selectedScheme.displayName, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
            Text(controlTitle, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)

            // 6 coloured boxes
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                schemeColors.forEach { c ->
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .background(c, RoundedCornerShape(4.dp))
                    )
                }
            }
        }
    }

    // Bottom sheet for picking a colour scheme
    if (sheetExpanded) {
        val sheetState = rememberModalBottomSheetState()
        ModalBottomSheet(
            onDismissRequest = { sheetExpanded = false },
            sheetState = sheetState,
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp)) {
                Text("Choose colour scheme", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(16.dp))
                allSchemes.forEach { scheme ->
                    SchemeOption(
                        scheme = scheme,
                        isSelected = scheme.id == selectedSchemeId,
                        onClick = {
                            onSchemeSelected(scheme.id)
                            sheetExpanded = false
                        }
                    )
                }
            }
        }
    }
}

/** A single row in the bottom-sheet scheme picker. */
@Composable
private fun SchemeOption(
    scheme: LeadColorScheme,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val schemeColors = scheme.colorsForDisplay(SixLeadDisplayMode.SIX_STANDARD)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
    ) {
        Text(scheme.displayName, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            schemeColors.forEach { c ->
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .background(c, RoundedCornerShape(3.dp))
                )
            }
        }
    }
}


// ── Graph scale settings ──────────────────────────

/**
 * Standard gain (sensitivity) steps for ECG display.
 */
private val GainOptions = listOf(
    StandardOption(5f, "5"),
    StandardOption(10f, "10"),
    StandardOption(20f, "20"),
)

/**
 * Standard speed (paper speed) steps for ECG display.
 */
private val SpeedOptions = listOf(
    StandardOption(12.5f, "12.5"),
    StandardOption(25f, "25"),
    StandardOption(50f, "50"),
)

/** A single standard (non-custom) option in a segmented-button row. */
private data class StandardOption(
    val value: Float,
    val label: String,
)

/**
 * Editor for waveform scale (gain + speed).
 *
 * Each parameter is a single row: preset chips followed by a text field.
 * The editor always shows the current value. If it is within 0.01 of a
 * preset that chip is selected; otherwise none are selected.
 * Tapping a preset writes its value into the editor.
 *
 * @param mmPerMv Current gain in mm/mV.
 * @param onMmPerMvChange Called with the new gain value.
 * @param mmPerSecond Current speed in mm/s.
 * @param onMmPerSecondChange Called with the new speed value.
 */
private const val ScaleMargin = 0.01f

@Composable
fun GraphScaleEditor(
    mmPerMv: Float,
    onMmPerMvChange: (Float) -> Unit,
    mmPerSecond: Float,
    onMmPerSecondChange: (Float) -> Unit,
) {
    Column {
        ScaleParameterRow(
            title = "Gain",
            options = GainOptions,
            currentValue = mmPerMv,
            onValueChange = onMmPerMvChange,
            unit = "mm/mV",
        )

        Spacer(modifier = Modifier.height(12.dp))

        ScaleParameterRow(
            title = "Speed",
            options = SpeedOptions,
            currentValue = mmPerSecond,
            onValueChange = onMmPerSecondChange,
            unit = "mm/s",
        )
    }
}

/**
 * Single row for one scale parameter: preset chips + text editor.
 */
@Composable
private fun ScaleParameterRow(
    title: String = "",
    options: List<StandardOption>,
    unit: String,
    currentValue: Float,
    onValueChange: (Float) -> Unit,
) {
    var textFieldText by remember { mutableStateOf("%.1f".format(currentValue)) }

    // Keep text field in sync when the parent passes a new value
    LaunchedEffect(currentValue) {
        textFieldText = "%.1f".format(currentValue)
    }

    if (title.isNotEmpty()) {
        Text(title, style = MaterialTheme.typography.titleSmall)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        // Preset chips
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.weight(1f),
        ) {
            options.forEachIndexed { index, option ->
                SegmentedButton(
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    selected = kotlin.math.abs(option.value - currentValue) < ScaleMargin,
                    onClick = {
                        textFieldText = "%.1f".format(option.value)
                        onValueChange(option.value)
                    },
                ) {
                    Row() {
                        Text(option.label, maxLines = 1, modifier = Modifier.alignByBaseline())
                        Text(" "+unit, style = MaterialTheme.typography.bodySmall, modifier = Modifier.alignByBaseline())
                        }
                }
            }
        }

        // Text editor
        OutlinedTextField(
            value = textFieldText,
            onValueChange = { raw ->
                textFieldText = raw
                val parsed = raw.toFloatOrNull()
                if (parsed != null) {
                    onValueChange(parsed)
                }
            },
            label = { Text(unit) },
            singleLine = true,
            modifier = Modifier.width(96.dp),
        )
    }
}


// ── Graph vertical layout settings ──────────────────────────────────

/**
 * A full-width tappable row that shows a setting name and its current value.
 * Tapping opens a centered modal dialog for editing the value with a numeric
 * text field.  Units are appended to the display value and to the dialog title.
 *
 * @param title Setting name shown in the row (bold) and in the dialog.
 * @param unit Unit string, e.g. "mV" or "%".
 * @param value Current numeric value.
 * @param valueMin / valueMax Valid input range (clamped on write).
 * @param currentValue Display text for the value (e.g. formatted with decimals).
 * @param onValueChange Called with a new value clamped to [valueMin]..[valueMax].
 */


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsRow(
    title: String,
    unit: String,
    value: Float,
    valueMin: Float,
    valueMax: Float,
    currentValue: String = "",
    onValueChange: (Float) -> Unit,
    padding: Int = 1,
) {
    var showDialog by remember { mutableStateOf(false) }

    // Tappable full-width row
    SettingsRow(
        title = title,
        unit = unit,
        currentValue = currentValue,
        padding = padding,
        onClick = { showDialog = true },
        trailing = {}
    )

    // Centered modal dialog for numeric editing
    if (showDialog) {
        var text by remember { mutableStateOf(value.toString()) }

        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("${title}, ${unit}") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(unit) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val parsed = text.toFloatOrNull()
                        if (parsed != null) {
                            val clamped = parsed.coerceIn(valueMin, valueMax)
                            onValueChange(clamped)
                        }
                        showDialog = false
                    }
                ) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) { Text("Cancel") }
            },
        )
    }
}

/** A non-numeric setting row (e.g. toggle or dropdown) for visual alignment. */
@Composable
private fun SettingsRow(
    title: String,
    unit: String,
    currentValue: String = "",
    padding: Int = 1,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp * padding, vertical = 12.dp)
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.weight(1f),
        )
        trailing()
        if (currentValue.isNotEmpty()) {
            Text(
                "${currentValue} ${unit.trim()}",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/**
 * Graph vertical layout settings.
 *
 * Renders the tappable rows with modal dialogs for numerical settings,
 * and inline controls for toggles / overflow behavior.
 *
 * @param settings Current graph settings (read-only; use [onSettingsChange] to modify).
 * @param onSettingsChange Called with a copy of [settings] when any value changes.
 */
@Composable
fun GraphLayoutSettings(
    settings: GraphSettings,
    onSettingsChange: (GraphSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {

        var whenLeadsDontFitExpanded by remember { mutableStateOf(false) }
        SettingsRow(
            title = "Autofit leads",
            unit = "",
            padding = 0,
            onClick = { whenLeadsDontFitExpanded = true },
            trailing = {
                VerticalOverflowBehaviorDropdown(
                    selected = settings.verticalOverflowBehavior,
                    onSelectedChange = { onSettingsChange(settings.copy(verticalOverflowBehavior = it)) },
                    expanded = whenLeadsDontFitExpanded,
                    onExpandedChange = { whenLeadsDontFitExpanded = it },
                )
            },
        )

        // ── Lead sizing ───────────────────────────────────────────────
        Text("Lead sizing", style = MaterialTheme.typography.titleSmall)

        SettingsRow(
            title = "Min lead size",
            unit = "mV",
            value = settings.minLeadSizeMv,
            valueMin = 0.5f,
            valueMax = 10f,
            currentValue = String.format("%.1f", settings.minLeadSizeMv),
            onValueChange = { onSettingsChange(settings.copy(minLeadSizeMv = it)) },
        )

        SettingsRow(
            title = "Max lead size",
            unit = "mV",
            value = settings.maxLeadSizeMv,
            valueMin = 0.5f,
            valueMax = 20f,
            currentValue = String.format("%.1f", settings.maxLeadSizeMv),
            onValueChange = { onSettingsChange(settings.copy(maxLeadSizeMv = it)) },
        )

        // ── Layout ────────────────────────────────────────────────────
        Text("Layout", style = MaterialTheme.typography.titleSmall)

        SettingsRow(
            title = "Lead overlap",
            unit = "%",
            value = settings.graphOverlapPercent,
            valueMin = 0f,
            valueMax = 50f,
            currentValue = settings.graphOverlapPercent.toInt().toString(),
            onValueChange = { onSettingsChange(settings.copy(graphOverlapPercent = it)) },
        )

        SettingsRow(
            title = "Group gap",
            unit = "mV",
            value = settings.leadGroupGapMv,
            valueMin = 0f,
            valueMax = 2f,
            currentValue = String.format("%.1f", settings.leadGroupGapMv),
            onValueChange = { onSettingsChange(settings.copy(leadGroupGapMv = it)) },
        )

        SettingsRow(
            title = "Top/Bottom margin",
            unit = "mV",
            value = settings.topBottomMarginMv,
            valueMin = 0f,
            valueMax = 5f,
            currentValue = String.format("%.1f", settings.topBottomMarginMv),
            onValueChange = { onSettingsChange(settings.copy(topBottomMarginMv = it)) },
        )

        SettingsRow(
            title = "Collapse edge lanes",
            unit = "",
            onClick = { onSettingsChange(settings.copy(collapseEdgeLanes = !settings.collapseEdgeLanes)) },
            trailing = {
                Switch(
                    checked = settings.collapseEdgeLanes,
                    onCheckedChange = { onSettingsChange(settings.copy(collapseEdgeLanes = it)) },
                )
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GraphLayoutBottomSheet(
    settings: GraphSettings,
    onSettingsChange: (GraphSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    PopupBottomSheet(
        title = "Graph layout",
        onDismiss = onDismiss,
    ) {
        GraphLayoutSettings(
            settings = settings,
            onSettingsChange = onSettingsChange,
        )
    }
}

/** Dropdown for the vertical overflow behavior: Scroll, Scale, Overlap. */
@Composable
private fun VerticalOverflowBehaviorDropdown(
    selected: VerticalOverflowBehavior,
    onSelectedChange: (VerticalOverflowBehavior) -> Unit,
    expanded: Boolean = false,
    onExpandedChange: (Boolean) -> Unit = {},
) {
    val options = listOf(
        VerticalOverflowBehavior.SCROLL to "Scroll",
        VerticalOverflowBehavior.SCALE to "Scale",
        VerticalOverflowBehavior.OVERLAP to "Overlap",
    )

    Box {
        TextButton(onClick = { onExpandedChange(true) }) {
            Text(options.find { it.first == selected }?.second ?: "Scale")
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
        ) {
            options.forEach { (behavior, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        onSelectedChange(behavior)
                        onExpandedChange(false)
                    }
                )
            }
        }
    }
}




// Misc

/**
 * Bottom-modal sheet showing given settings block.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PopupBottomSheet(
    title: String = "",
    onDismiss: () -> Unit,
    onContents: @Composable () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
            if (title.isNotEmpty()) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
            }
            onContents()
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

// Collapsible group showing a group of settings.
@Composable
fun CollapsibleGroup(
    title: String,
    onContents: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(if (expanded) " ▲" else " ▼", style = MaterialTheme.typography.titleMedium)
                }
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(8.dp))
                onContents()
            }
        }
    }
}


// 1. Define a custom scope interface for your menu items
interface DropdownMenuManagedScope {
    @Composable
    fun MenuItem(text: String, onClick: () -> Unit)
}

@Composable
fun DropdownMenuManaged(
    anchor: @Composable (openMenu: () -> Unit) -> Unit,
    onContents: @Composable DropdownMenuManagedScope.() -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        // Render the anchor (e.g., a button) and pass the toggle function
        anchor { expanded = true }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            // Create the scope implementation that intercepts the click
            val scope = remember(expanded) {
                object : DropdownMenuManagedScope {
                    @Composable
                    override fun MenuItem(text: String, onClick: () -> Unit) {
                        DropdownMenuItem(
                            text = { Text(text) },
                            onClick = {
                                expanded = false // Intercept and close the menu
                                onClick()        // Execute the caller's action
                            }
                        )
                    }
                }
            }

            // Execute the caller's content inside our custom scope
            scope.onContents()
        }
    }
}

@Composable
fun IconButtonWithDropdownMenu(
    onIcon: @Composable () -> Unit,
    onContents: @Composable DropdownMenuManagedScope.() -> Unit
) {
    DropdownMenuManaged(
        anchor = { openMenu ->
            IconButton(onClick = { openMenu() }) {
                onIcon()
            }
        }
    ) { onContents() }
}
