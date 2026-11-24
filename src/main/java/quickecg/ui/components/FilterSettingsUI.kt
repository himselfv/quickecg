package quickecg.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import quickecg.processing.BandPassConfig
import quickecg.processing.DenoiseType
import quickecg.processing.DwtConfig
import quickecg.processing.FilterSettings
import kotlin.math.round


/**
 * Complete standard expandable filters settings block.
 */
@Composable
fun FilterSettingsBlock(
    filterSettings: FilterSettings,
    onSettingsChange: (FilterSettings) -> Unit,
) {
    var detailsExpanded by remember { mutableStateOf(false) }

    // Row 1: Detrend + Denoise type + Details toggle
    FilterControlsRow(
        settings = filterSettings,
        onSettingsChange = onSettingsChange,
        detailsExpanded = detailsExpanded,
        onDetailsToggle = { detailsExpanded = it },
    )

    // Details expandable section
    FilterDetailsSection(
        expanded = detailsExpanded,
        settings = filterSettings,
        onSettingsChange = onSettingsChange,
    )
}

/**
 * Controls row: [Checkbox+Detrend] [Denoise dropdown] [Details toggle].
 *
 * @param settings Current filter settings (read-only; use [onSettingsChange] to modify).
 * @param onSettingsChange Called with a copy of [settings] when detrend or denoise type changes.
 */
@Composable
fun FilterControlsRow(
    settings: FilterSettings,
    onSettingsChange: (FilterSettings) -> Unit,
    detailsExpanded: Boolean,
    onDetailsToggle: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        // Detrend: checkbox + label, whole area clickable with padding
        Box(
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .clickable {
                    onSettingsChange(settings.copy(medianFilterEnabled = !settings.medianFilterEnabled))
                }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Checkbox(
                    checked = settings.medianFilterEnabled,
                    onCheckedChange = null // null = delegate to parent click
                )
                Text("Detrend", style = MaterialTheme.typography.bodyMedium)
            }
        }

        DenoiseTypeDropdown(
            selected = settings.denoiseType,
            onTypeChange = { type ->
                onSettingsChange(settings.copy(denoiseType = type))
            },
        )

        DetailsToggle(expanded = detailsExpanded, onToggle = onDetailsToggle)
    }
}

/** Details expand/collapse toggle button. */
@Composable
private fun DetailsToggle(
    expanded: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    TextButton(onClick = { onToggle(!expanded) }) {
        Text("Details", style = MaterialTheme.typography.bodySmall)
        Text(if (expanded) " ▲" else " ▼", style = MaterialTheme.typography.bodySmall)
    }
}

/** Denoise type dropdown with options: None, DWT, RC, Butterworth, Chebyshev. */
@Composable
private fun DenoiseTypeDropdown(
    selected: DenoiseType,
    onTypeChange: (DenoiseType) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val options = listOf(
        DenoiseType.NONE to "None",
        DenoiseType.RC to "RC",
        DenoiseType.BUTTERWORTH to "Butterworth",
        DenoiseType.CHEBYSHEV to "Chebyshev",
        DenoiseType.DWT to "DWT",
    )

    Box {
        TextButton(onClick = { expanded = true }) {
            Text("Denoise: ${options.find { it.first == selected }?.second ?: "None"}")
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { (type, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        onTypeChange(type)
                        expanded = false
                    }
                )
            }
        }
    }
}

/**
 * Expandable "Details" section.
 * When collapsed: invisible.
 * When expanded: shows BandPassSettingsBlock or DWTSettingsBlock depending on denoise type.
 *
 * All callbacks produce a full [FilterSettings] copy via [onSettingsChange].
 */
@Composable
fun FilterDetailsSection(
    expanded: Boolean,
    settings: FilterSettings,
    onSettingsChange: (FilterSettings) -> Unit,
) {
    Column {
        if (expanded) {
            when (settings.denoiseType) {
                DenoiseType.RC,
                DenoiseType.BUTTERWORTH,
                DenoiseType.CHEBYSHEV -> BandPassSettingsBlock(
                    denoiseType = settings.denoiseType,
                    config = settings.bandPassConfig,
                    onConfigChange = { newConfig ->
                        onSettingsChange(settings.copy(bandPassConfig = newConfig))
                    },
                )
                DenoiseType.DWT -> {
                    settings.dwtConfig?.let { cfg ->
                        DWTSettingsBlock(
                            config = cfg,
                            onConfigChange = { newConfig ->
                                onSettingsChange(settings.copy(dwtConfig = newConfig))
                            }
                        )
                    }
                }
                DenoiseType.NONE -> {
                    // Nothing to show for None
                }
            }
        }
    }
}

// ── Reusable filter/DWT settings blocks ─────────────────────────────────────────

/**
 * UI block for band-pass filter settings.
 * Used when the selected denoise type is RC, Butterworth, or Chebyshev.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BandPassSettingsBlock(
    denoiseType: DenoiseType,
    config: BandPassConfig,
    onConfigChange: (BandPassConfig) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Low frequency
        Text("Low freq: ${String.format("%.1f", config.lowCutoffHz)} Hz", style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = config.lowCutoffHz,
            onValueChange = { onConfigChange(config.copy(lowCutoffHz = round(it * 10f) / 10f)) },
            valueRange = 0.1f..5f,
            modifier = Modifier.fillMaxWidth()
        )

        // High frequency
        Text("High freq: ${String.format("%.0f", config.highCutoffHz)} Hz", style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = config.highCutoffHz,
            onValueChange = { onConfigChange(config.copy(highCutoffHz = round(it))) },
            valueRange = 20f..100f,
            modifier = Modifier.fillMaxWidth()
        )

        // Bidirectional checkbox
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = config.bidirectional,
                onCheckedChange = { onConfigChange(config.copy(bidirectional = it)) }
            )
            Text("Bidirectional", style = MaterialTheme.typography.bodyMedium)
        }

        // Order dropdown (hidden for RC)
        if (denoiseType != DenoiseType.RC) {
            var expanded by remember { mutableStateOf(false) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Order:", style = MaterialTheme.typography.bodyMedium)
                Box {
                    TextButton(onClick = { expanded = true }) {
                        Text(config.order.toString())
                    }
                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        listOf(2, 4, 6, 8).forEach { opt ->
                            DropdownMenuItem(
                                text = { Text(opt.toString()) },
                                onClick = {
                                    onConfigChange(config.copy(order = opt))
                                    expanded = false
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * UI block for a single DWT band configuration (D1-D2, D3-D4, or D5).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DWTBandSettingsBlock(
    bandLabel: String,
    aggression: Float,
    blockSize: Int,
    neighborWeight: Float,
    onAggressionChange: (Float) -> Unit,
    onBlockSizeChange: (Int) -> Unit,
    onNeighborWeightChange: (Float) -> Unit,
) {
    var expandedBlockSize by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(bandLabel, style = MaterialTheme.typography.labelLarge)

        // Aggression slider. 1.0 puts the threshold at the noise floor a block of
        // this size reaches by chance; 0 disables thresholding for the band.
        Text("Aggression: ${String.format("%.2f", aggression)}", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = aggression,
            onValueChange = onAggressionChange,
            valueRange = 0f..5f,
            modifier = Modifier.fillMaxWidth()
        )

        // Block size dropdown
        Text("Block size: $blockSize", style = MaterialTheme.typography.bodySmall)
        Box {
            TextButton(onClick = { expandedBlockSize = true }) {
                Text(blockSize.toString())
            }
            DropdownMenu(
                expanded = expandedBlockSize,
                onDismissRequest = { expandedBlockSize = false }
            ) {
                for (size in listOf(4, 8, 16)) {
                    DropdownMenuItem(
                        text = { Text(size.toString()) },
                        onClick = {
                            onBlockSizeChange(size)
                            expandedBlockSize = false
                        }
                    )
                }
            }
        }

        // Neighbour weight: 0 = pure BlockJS (each block judged alone),
        // higher = NeighBlock, averaging in surrounding blocks for a steadier estimate.
        Text(
            "Neighbour weight: ${if (neighborWeight <= 0f) "0 (BlockJS)" else String.format("%.2f", neighborWeight)}",
            style = MaterialTheme.typography.bodySmall,
        )
        Slider(
            value = neighborWeight,
            onValueChange = onNeighborWeightChange,
            valueRange = 0f..3f,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * UI block for DWT settings with a tabbed interface.
 * Tabs: D1–D2, D3–D4, D5. Each tab shows [DWTBandSettingsBlock].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DWTSettingsBlock(
    config: DwtConfig,
    onConfigChange: (DwtConfig) -> Unit,
) {
    var activeTab by remember { mutableIntStateOf(0) }

    val tabs = listOf("D1–D2", "D3–D4", "D5")

    Column(modifier = Modifier.fillMaxWidth()) {
        TabRow(
            selectedTabIndex = activeTab,
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.primary
        ) {
            tabs.forEachIndexed { index, label ->
                Tab(
                    selected = activeTab == index,
                    onClick = { activeTab = index },
                    text = {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                )
            }
        }

        // Tab content
        when (activeTab) {
            0 -> DWTBandSettingsBlock(
                bandLabel = "D1–D2",
                aggression = config.d1D2.aggression,
                blockSize = config.d1D2.blockSize,
                neighborWeight = config.d1D2.neighborWeight,
                onAggressionChange = { onConfigChange(config.copy(d1D2 = config.d1D2.copy(aggression = round(it * 100f) / 100f))) },
                onBlockSizeChange = { onConfigChange(config.copy(d1D2 = config.d1D2.copy(blockSize = it))) },
                onNeighborWeightChange = { onConfigChange(config.copy(d1D2 = config.d1D2.copy(neighborWeight = round(it * 100f) / 100f))) },
            )
            1 -> DWTBandSettingsBlock(
                bandLabel = "D3–D4",
                aggression = config.d3D4.aggression,
                blockSize = config.d3D4.blockSize,
                neighborWeight = config.d3D4.neighborWeight,
                onAggressionChange = { onConfigChange(config.copy(d3D4 = config.d3D4.copy(aggression = round(it * 100f) / 100f))) },
                onBlockSizeChange = { onConfigChange(config.copy(d3D4 = config.d3D4.copy(blockSize = it))) },
                onNeighborWeightChange = { onConfigChange(config.copy(d3D4 = config.d3D4.copy(neighborWeight = round(it * 100f) / 100f))) },
            )
            2 -> DWTBandSettingsBlock(
                bandLabel = "D5",
                aggression = config.d5.aggression,
                blockSize = config.d5.blockSize,
                neighborWeight = config.d5.neighborWeight,
                onAggressionChange = { onConfigChange(config.copy(d5 = config.d5.copy(aggression = round(it * 100f) / 100f))) },
                onBlockSizeChange = { onConfigChange(config.copy(d5 = config.d5.copy(blockSize = it))) },
                onNeighborWeightChange = { onConfigChange(config.copy(d5 = config.d5.copy(neighborWeight = round(it * 100f) / 100f))) },
            )
        }
    }
}
