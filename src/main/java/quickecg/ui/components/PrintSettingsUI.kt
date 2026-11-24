package quickecg.ui.components

import android.content.Context
import android.print.PrintAttributes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import quickecg.data.PrintSettings
import quickecg.data.milsToPts

/**
 * Page format option for the dropdown menu.
 */
data class PageOption(
    val label: String,
    val settings: PrintSettings,
    val isCustom: Boolean = false,
)

val PRINT_MEDIA_SIZES = listOf(
    PrintAttributes.MediaSize.ISO_A3,
    PrintAttributes.MediaSize.ISO_A4,
    PrintAttributes.MediaSize.ISO_A5,
    PrintAttributes.MediaSize.NA_LETTER,
    PrintAttributes.MediaSize.NA_LEGAL,
)


/*
Complete combobox solution for page format selection:
- Populates the list with available page formats
- Adds Custom (WxH), if the current size cannot be matched
- Adds Custom... which pops up a bottom modal drawer to configure custom size
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageFormatCombobox(
    context: Context,
    printSettings: PrintSettings,
    onPrintSettingsChange: (PrintSettings) -> Unit,
    modifier: Modifier = Modifier,
) {

    // ── Custom dimension bottom-sheet state ──────────────────────────
    var showCustomPageSheet by remember { mutableStateOf(false) }
    var customWidth by remember { mutableStateOf("%.0f".format(printSettings.pageWidthPts)) }
    var customHeight by remember { mutableStateOf("%.0f".format(printSettings.pageHeightPts)) }

    // Keep bottom-sheet text fields in sync with external printSettings changes
    LaunchedEffect(printSettings.pageWidthPts, printSettings.pageHeightPts) {
        customWidth = "%.0f".format(printSettings.pageWidthPts)
        customHeight = "%.0f".format(printSettings.pageHeightPts)
    }

    // ── Page format selector ─────────────────────
    PageFormatSelector(
        context = context,
        selected = printSettings,
        onSelectedChange = { selected ->
            customWidth = "%.0f".format(selected.pageWidthPts)
            customHeight = "%.0f".format(selected.pageHeightPts)
            val newPrintSettings = printSettings.copy(
                pageWidthPts = selected.pageWidthPts,
                pageHeightPts = selected.pageHeightPts,
            )
            onPrintSettingsChange(newPrintSettings)
        },
        onCustomTriggered = {
            // Open custom dimension sheet
            showCustomPageSheet = true
        },
        modifier = Modifier.fillMaxWidth()
    )


    // ── Custom dimension bottom sheet ────────────────────────
    if (showCustomPageSheet) {
        val sheetState = rememberModalBottomSheetState()
        ModalBottomSheet(
            onDismissRequest = { showCustomPageSheet = false },
            sheetState = sheetState,
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp)) {
                Text("Custom page size", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = customWidth,
                    onValueChange = {
                        customWidth = it
                    },
                    label = { Text("Width (pts)") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = customHeight,
                    onValueChange = {
                        customHeight = it
                    },
                    label = { Text("Height (pts)") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    TextButton(
                        onClick = { showCustomPageSheet = false },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel")
                    }
                    OutlinedButton(
                        onClick = {
                            val w = customWidth.toFloatOrNull()
                            val h = customHeight.toFloatOrNull()
                            if (w != null && h != null && w > 0f && h > 0f) {
                                val newPrintSettings = printSettings.copy(
                                    pageWidthPts = w,
                                    pageHeightPts = h,
                                )
                                onPrintSettingsChange(newPrintSettings)
                                showCustomPageSheet = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("OK")
                    }
                }
            }
        }
    }
}

/**
 * Build the list of popular page format options with both orientations.
 */
fun buildPageOptions(context: Context): List<PageOption> {
    return PRINT_MEDIA_SIZES.flatMap { size ->
        listOf(
            PageOption(
                label = "${size.getLabel(context.packageManager)}, Landscape",
                settings = PrintSettings(
                    pageWidthPts = milsToPts(size.widthMils.toFloat()),
                    pageHeightPts = milsToPts(size.heightMils.toFloat()),
                ),
            ),
            PageOption(
                label = "${size.getLabel(context.packageManager)}, Portrait",
                settings = PrintSettings(
                    pageWidthPts = milsToPts(size.heightMils.toFloat()),
                    pageHeightPts = milsToPts(size.widthMils.toFloat()),
                ),
            ),
        )
    }
}

/**
 * Match the current print settings to a predefined page option.
 * Uses a small tolerance to handle floating-point comparisons.
 * Returns the index of the matching option, or -1 if no match.
 */
fun matchPageToOption(settings: PrintSettings, options: List<PageOption>): Int {
    val tolerance = 1f // 1 pt tolerance for floating-point matching
    return options.indexOfFirst { opt ->
        kotlin.math.abs(opt.settings.pageWidthPts - settings.pageWidthPts) <= tolerance
                && kotlin.math.abs(opt.settings.pageHeightPts - settings.pageHeightPts) <= tolerance
    }
}


/**
 * Page format selector using an ExposedDropdownMenu.
 *
 * Lists popular print media sizes (A4, Letter, Legal) in both orientations,
 * followed by a dynamic "Custom (W, H)" entry and a static "Custom" entry.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageFormatSelector(
    context: Context,
    selected: PrintSettings,
    onSelectedChange: (PrintSettings) -> Unit,
    onCustomTriggered: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pageOptions = buildPageOptions(context)
    var selectedIndex by remember {
        mutableStateOf(matchPageToOption(selected, pageOptions))
    }

    // Sync selectedIndex whenever the selected settings or page options change.
    // When settings match a preset, set its index.
    // When settings are custom (no match), set the sentinel (pageOptions.size) so the UI
    // knows to render "Custom (WxH)" and "Custom..." entries.
    // If already in custom mode, leave the sentinel alone (prevents flicker).
    LaunchedEffect(selected, pageOptions) {
        val match = matchPageToOption(selected, pageOptions)
        if (match >= 0) {
            selectedIndex = match
        } else if (selectedIndex < pageOptions.size) {
            // Transitioned to custom → set sentinel
            selectedIndex = pageOptions.size
        }
        // else: already in custom mode, leave sentinel as-is
    }

    var showDropdown by remember { mutableStateOf(false) }

    val customOptionText = "Custom (${"%.0f".format(selected.pageWidthPts)}, ${"%.0f".format(selected.pageHeightPts)})"

    Column(modifier = modifier) {
        Text("Page format:", style = MaterialTheme.typography.titleSmall)
        Spacer(modifier = Modifier.height(4.dp))

        ExposedDropdownMenuBox(
            expanded = showDropdown,
            onExpandedChange = { expanded ->
                if (!expanded) {
                    // On close without selection, reset to last known
                } else {
                    showDropdown = true
                }
            },
        ) {
            OutlinedTextField(
                value = when {
                    (selectedIndex >= 0) && (selectedIndex < pageOptions.size) -> pageOptions[selectedIndex].label
                    else -> customOptionText
                },
                onValueChange = {},
                readOnly = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(),
                trailingIcon = {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = showDropdown)
                },
                colors = ExposedDropdownMenuDefaults.textFieldColors(),
            )

            ExposedDropdownMenu(
                expanded = showDropdown,
                onDismissRequest = { showDropdown = false },
            ) {
                pageOptions.forEachIndexed { index, option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = {
                            selectedIndex = index
                            onSelectedChange(option.settings)
                            showDropdown = false
                        },
                        contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                    )
                }
                if (selectedIndex >= pageOptions.size) {
                    DropdownMenuItem(
                        text = { Text(customOptionText) },
                        onClick = {
                            onSelectedChange(selected) //Nothing really changes, this just reflects the current custom state
                            showDropdown = false
                        },
                        contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                    )
                }
                DropdownMenuItem(
                    text = { Text("Custom...") },
                    onClick = {
                        selectedIndex = pageOptions.size // show current dims as "Custom (WxH)"
                        onCustomTriggered()
                        showDropdown = false
                    },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
        }
    }
}
