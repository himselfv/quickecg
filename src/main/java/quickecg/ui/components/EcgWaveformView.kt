package quickecg.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import quickecg.data.DisplaySettings
import quickecg.data.GraphSettings
import quickecg.data.SixLeadDisplayMode
import quickecg.data.VerticalOverflowBehavior
import quickecg.data.model.Recording
import quickecg.processing.FilterSettings
import quickecg.processing.Utils
import quickecg.processing.Utils.getSampleCount
import quickecg.processing.Utils.maxAbsRaw
import quickecg.processing.Utils.toShortArray
import quickecg.processing.extrapolateLeads
import quickecg.ui.color.applyToLeads
import quickecg.ui.color.autoLeadColor
import quickecg.ui.color.findById
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Per-lead waveform data: samples, display color (null = auto-select), and optional signal status.
 */
data class LeadData(
    val samples: Any, // List<Short> (raw) or FloatArray (denoised)
    val color: Color? = null,
    val signalStatus: Utils.ChannelAnalysis? = null
)

/**
 * Shared (non-lead-specific) display colors.
 */
data class EcgWaveformColors(
    val gridColor: Color = Color(0xFFB0BEC5),
    val textColor: Color = Color(0xFF424242)
)

/**
 * Holds processed lead samples: the original (raw or denoised) and, for six-lead display modes,
 * the extrapolated additional leads (III, aVR, aVL, aVF).
 */
private data class ProcessedLeads(
    val leads: List<LeadData>,
    val groupSizes: List<Int> = emptyList(),
)

/**
 * Scrollable ECG waveform canvas.
 * X-axis = time (scrolling + pinch-zoom), Y-axis = amplitude.
 * Leads share a single global vertical scale (see [EcgVerticalLayout]) instead of each
 * auto-scaling to its own visible window.
 * In live mode always shows the newest data at the right edge.
 * In review mode: drag to scroll, pinch to zoom horizontally.
 * Whenever leads don't fit the available height, a vertical drag scrolls (if the configured
 * overflow behavior is [VerticalOverflowBehavior.SCROLL]) — active in both live and review mode.
 */
@Composable
fun EcgWaveformView(
    modifier: Modifier = Modifier,
    leads: List<LeadData>,
    sampleRate: Int = 300,
    mmPerSecond: Float = 25f,
    mmPerMv: Float = 10f,
    isLiveRecording: Boolean = true,
    strokeWidthDp: Float = 2f,
    colors: EcgWaveformColors = EcgWaveformColors(),
    layoutSettings: GraphSettings,
    displaySettings: DisplaySettings,
    filterSettings: FilterSettings = FilterSettings.DefaultReview,
    backgroundColor: Color? = null,
) {
    val resolvedBackgroundColor = backgroundColor ?: MaterialTheme.colorScheme.background
    // Denoise samples per lead (applies to all leads uniformly).
    // cleanShort always converts ShortArray -> FloatArray and runs the full pipeline
    // (detrending + denoising). Returns FloatArray; null only if input is empty.
    // Each element is memoized on sample-buffer identity plus filter settings.
    // The list itself is computed at the top level so Compose tracks it correctly.
    val denoisedPerLead = leads.map { lead ->
        val identityKey = System.identityHashCode(lead.samples)
        val denoised = remember(identityKey, filterSettings, sampleRate) {
            val shortsArr = toShortArray(lead.samples)
            if (shortsArr.isNotEmpty()) {
                Utils.cleanShort(
                    shortsArr,
                    sampleRate,
                    dwtConfig = filterSettings.dwtConfig,
                    bandPassConfig = filterSettings.bandPassConfig,
                    medianFilterEnabled = filterSettings.medianFilterEnabled,
                    denoiseType = filterSettings.denoiseType
                )
            } else {
                null
            }
        }
        denoised ?: lead.samples
    }

    // Build final lead list with extrapolation for six-lead display modes.
    // Uses denoised data from the cached denoisedPerLead entries above.
    // Fallback to TWO_LEAD if we don't have enough leads for the requested six-lead mode
    // (e.g. 1-lead recordings opened with SIX_STANDARD display).
    val effectiveDisplayMode = if (leads.size < 2) SixLeadDisplayMode.TWO_LEAD else displaySettings.sixLeadDisplayMode

    val processed = when (effectiveDisplayMode) {
        SixLeadDisplayMode.TWO_LEAD -> {
            val finalLeads = leads.mapIndexed { idx, raw ->
                raw.copy(samples = denoisedPerLead[idx])
            }
            ProcessedLeads(finalLeads)
        }
        else -> {
            // Six-lead modes: extrapolate from denoised I and II
            @Suppress("UNCHECKED_CAST")
            val denoisedI = denoisedPerLead[0] as FloatArray
            val denoisedII = denoisedPerLead[1] as FloatArray
            val allLeads = extrapolateLeads(denoisedI, denoisedII, effectiveDisplayMode)
            val groupSizes = when (effectiveDisplayMode) {
                SixLeadDisplayMode.SIX_STANDARD -> listOf(3, 3)
                SixLeadDisplayMode.SIX_ANATOMICAL -> emptyList()
                else -> emptyList()
            }
            ProcessedLeads(allLeads, groupSizes)
        }
    }

    val processedLeads = processed.leads

    // Apply colour scheme after extrapolation so all derived leads (III, aVR, aVL, aVF)
    // also receive the correct colors. In two-lead mode this colours I and II; in six-lead
    // modes it colours all six. Null scheme = no-op (falls back to auto-lead-color).
    val colourScheme = findById(displaySettings.selectedLeadColorSchemeId)
    val colouredLeads = colourScheme?.applyToLeads(processedLeads, effectiveDisplayMode)
        ?: processedLeads

    // Review mode only: full-data-range scan per lead (not per visible window), used to pick a
    // single lead size that fits every lead's extremes. Skipped (and not computed) in live mode.
    val laneRanges: List<LaneRange?> = processedLeads.map { lead ->
        val identityKey = System.identityHashCode(lead.samples)
        remember(identityKey, isLiveRecording) {
            if (isLiveRecording) null else LaneRange(maxAbsRaw(lead.samples) / Recording.SAMPLES_PER_MV)
        }
    }

    // Use the first lead's sample count for global calculations
    val totalSamples = processedLeads.firstOrNull()?.let { getSampleCount(it.samples) } ?: 0

    // Physical mm -> px conversion. xdpi/ydpi are OEM-reported and occasionally wrong — this is
    // best-effort, per the "where possible" requirement; only guarded against being <= 0.
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val metrics = context.resources.displayMetrics
    val pxPerMmX = (if (metrics.xdpi > 0f) metrics.xdpi else density * 160f) / 25.4f
    val pxPerMmY = (if (metrics.ydpi > 0f) metrics.ydpi else density * 160f) / 25.4f
    val basePxPerMv = mmPerMv * pxPerMmY

    var canvasWidthPx by remember { mutableFloatStateOf(1f) }
    var canvasHeightPx by remember { mutableFloatStateOf(1f) }

    // Zoom: visibleSamples — how many samples fit in the view.
    // Default: The number of samples that span the canvas at 1mm-per-sample (zoom 1.0).
    // This is directly proportional to mmPerSecond so that the grid cell width
    // stays fixed at 1mm physical on screen regardless of the timebase setting.
    // When mmPerSecond changes, both the time per grid cell and the number of visible
    // samples scale together, keeping the physical grid cell size constant.
    val defaultVisibleSamples = remember(canvasWidthPx, pxPerMmX, mmPerSecond, sampleRate) {
        val visibleMm = if (canvasWidthPx > 1f) (canvasWidthPx / pxPerMmX) else 125f
        val samplesPerMm = sampleRate.toFloat() / mmPerSecond
        max(1, (visibleMm * samplesPerMm).roundToInt())
    }

    val minVisible = max(1, (0.5f * sampleRate).roundToInt())
    val maxVisible = remember(defaultVisibleSamples, totalSamples) {
        max(defaultVisibleSamples, totalSamples)
    }

    //Adjustable with pinch-zoom
    var userHorizontalZoomMultiplier by remember { mutableFloatStateOf(1.0f) }

    LaunchedEffect(mmPerSecond, mmPerMv) {
        userHorizontalZoomMultiplier = 1.0f
    }

    //Adjusted zoom
    //If we rotate and the width changes, the defaultVisibleSamples also changes but our adjustments adapt.
    val visibleSamples by rememberUpdatedState(
            if (isLiveRecording) {
                // Live recording active: Ignore custom zoom, lock strictly to the default width boundaries
                defaultVisibleSamples.coerceIn(minVisible, maxVisible)
            } else {
                // Reviewing history: Apply the user's custom zoom multiplier smoothly
                val zoomedSamples = (defaultVisibleSamples * userHorizontalZoomMultiplier).roundToInt()
                zoomedSamples.coerceIn(minVisible, maxVisible)
            })

    // Scroll offset in samples (used in review mode)
    var userScrollOffset by remember { mutableFloatStateOf(0f) }
    val maxScrollOffset = max(0f, (totalSamples - visibleSamples).toFloat())

    LaunchedEffect(isLiveRecording) {
        if (!isLiveRecording) {
            userScrollOffset = maxScrollOffset
        }
    }

    val effectiveScrollOffset = if (isLiveRecording) {
        maxScrollOffset
    } else {
        userScrollOffset.coerceIn(0f, maxScrollOffset)
    }

    // Vertical scroll offset in px (used when overflow behavior is SCROLL)
    var verticalScrollOffsetPx by remember { mutableFloatStateOf(0f) }
    var maxVerticalScrollPx by remember { mutableFloatStateOf(0f) }

    val layout = computeVerticalLayout(
        VerticalLayoutParams(
            laneCount = processedLeads.size,
            laneRanges = laneRanges,
            containerHeightPx = canvasHeightPx,
            basePxPerMv = basePxPerMv,
            isLive = isLiveRecording,
            verticalScrollPx = verticalScrollOffsetPx,
            minContentHeightPx = canvasHeightPx,   // scale up to fill available space
            maxContentHeightPx = canvasHeightPx,   // same hard ceiling
            groupSizes = processed.groupSizes,
        ),
        layoutSettings = layoutSettings
    )
    maxVerticalScrollPx = layout.maxVerticalScrollPx

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged {
                canvasWidthPx = it.width.toFloat()
                canvasHeightPx = it.height.toFloat()
            }
            .pointerInput(isLiveRecording, canvasWidthPx) {
                if (!isLiveRecording) {
                    detectHorizontalDragGestures { _, dragAmount ->
                        val pixelsPerSample = canvasWidthPx / max(1, visibleSamples)
                        userScrollOffset = (userScrollOffset - dragAmount / pixelsPerSample)
                            .coerceIn(0f, maxScrollOffset)
                    }
                }
            }
            .pointerInput(isLiveRecording, canvasWidthPx) {
                if (!isLiveRecording) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        // Pinch-zoom: zoom > 1 = zoom in (fewer samples visible)
                        val newZoomMultiplier = (
                            ((userHorizontalZoomMultiplier * defaultVisibleSamples / zoom).roundToInt())
                            .coerceIn(minVisible, maxVisible)
                            ).toFloat() / defaultVisibleSamples

                        // Keep the center of the view stable during zoom
                        val centerSample = userScrollOffset + visibleSamples / 2f

                        // Alternative: We can try to anchor to the centroid between the fingers but then we need to calculate its offset
                        val pixelsPerSample = canvasWidthPx / max(1, visibleSamples)
                        val anchorPixel = centroid.x
                        val anchorSample = userScrollOffset + anchorPixel / pixelsPerSample

                        userHorizontalZoomMultiplier = newZoomMultiplier

                        //New visibleSamples value - the formula should match visibleSamples formula
                        val newZoomedSamples = (defaultVisibleSamples * userHorizontalZoomMultiplier).roundToInt()
                        newZoomedSamples.coerceIn(minVisible, maxVisible)

                        userScrollOffset = (centerSample - newZoomedSamples / 2f)
                            .coerceIn(0f, max(0f, (totalSamples - newZoomedSamples).toFloat()))

                        val newPixelsPerSample = canvasWidthPx / max(1, newZoomedSamples)
                        userScrollOffset = (anchorSample - anchorPixel / newPixelsPerSample)
                            .coerceIn(0f, max(0f, (totalSamples - newZoomedSamples).toFloat()))

                        // Handle panning separately (only when there's actual horizontal drag,
                        // not the incidental pan that accompanies pinch-zoom)
                        if (pan.x != 0f && zoom == 1f) {
                            val pixelsPerSample = canvasWidthPx / max(1, visibleSamples)
                            userScrollOffset = (userScrollOffset - pan.x / pixelsPerSample)
                                .coerceIn(0f, max(0f, (totalSamples - visibleSamples).toFloat()))
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                // Always active (live + review) — no-ops when content fits (maxVerticalScrollPx == 0)
                detectVerticalDragGestures { _, dragAmount ->
                    verticalScrollOffsetPx = (verticalScrollOffsetPx - dragAmount).coerceIn(0f, maxVerticalScrollPx)
                }
            }
    ) {
        if (totalSamples == 0) return@Canvas
        if (canvasWidthPx <= 1 || canvasHeightPx <= 1) return@Canvas

        val startSample = effectiveScrollOffset.toInt().coerceIn(0, max(0, totalSamples - 1))
        val visibleEnd = min(startSample + visibleSamples, totalSamples)
        val strokeWidthPx = strokeWidthDp.dp.toPx()

        val canvas = ComposeWaveformCanvas(this)

        val zoomY = if (basePxPerMv > 0f) layout.effectivePxPerMv / basePxPerMv else 1f

        // Grid physical params — shared by grid, time ruler, and amplitude ruler
        val zoomX = userHorizontalZoomMultiplier
        // Grid origin X: pixel position of the first visible sample
        val gridOriginXPx = -(effectiveScrollOffset * (size.width / max(1f, visibleSamples.toFloat())))
        val gridOriginYPx = layout.gridOriginYPx

        if (displaySettings.showEcgGrid) {
            WaveformPainter.drawEcgGrid(
                canvas = canvas,
                boundsX1 = 0f, boundsY1 = 0f,
                boundsX2 = size.width, boundsY2 = size.height,
                pxPerMmX = pxPerMmX,
                pxPerMmY = pxPerMmY,
                gridOriginXPx = gridOriginXPx,
                gridOriginYPx = gridOriginYPx,
                zoomX = zoomX,
                zoomY = zoomY,
                color = colors.gridColor.toArgb()
            )
        }

        val n = processedLeads.size
        val scaleY = layout.effectivePxPerMv / Recording.SAMPLES_PER_MV

        colouredLeads.forEachIndexed { leadIdx, lead ->
            if (leadIdx >= layout.lanes.size) return@forEachIndexed
            val lane = layout.lanes[leadIdx]
            val color = lead.color?.takeIf { it.alpha > 0f } ?: autoLeadColor(leadIdx, n)

            @Suppress("UNCHECKED_CAST")
            val samples = lead.samples as? FloatArray ?: return@forEachIndexed

            fun drawLeadImpl() {
                WaveformPainter.drawLead(
                    canvas = canvas,
                    samples = samples,
                    startSample = startSample,
                    endSample = visibleEnd,
                    leftX = 0f,
                    pxPerSample = size.width / max(1f, visibleSamples.toFloat()),
                    baselineY = lane.baselineYPx,
                    scaleY = scaleY,
                    color = color.hashCode(),
                    strokeWidth = strokeWidthPx,
                )
            }

            if (layout.clippingEnabled) {
                clipRect(0f, lane.clipTopYPx, size.width, lane.clipBottomYPx) { drawLeadImpl() }
            } else {
                drawLeadImpl()
            }
        }

        if (displaySettings.showTimeRuler) {
            WaveformPainter.drawTimeRuler(
                canvas = canvas,
                rulerLeft = 0f,
                rulerRight = size.width,
                rulerBottom = size.height,
                mmPerSecond = mmPerSecond,
                zoomX = zoomX,
                timeOriginPx = gridOriginXPx,
                pxPerMmX = pxPerMmX,
            )
        }

        if (displaySettings.showAmplitudeRuler) {
            WaveformPainter.drawAmplitudeRuler(
                canvas = canvas,
                boundsY1 = 0f,
                boundsY2 = size.height,
                gridOriginYPx = layout.gridOriginYPx,
                pxPerMmY = pxPerMmY,
                zoomY = zoomY,
                textColor = colors.textColor.hashCode(),
                labelX = 0f,
            )
        }

        if (displaySettings.showLeadNames) {
            WaveformPainter.drawLeadNames(
                canvas = canvas,
                leads = colouredLeads,
                displayMode = effectiveDisplayMode,
                lanes = layout.lanes,
                graphLeft = 0f,
                graphTop = 0f,
                textColor = colors.textColor.hashCode(),
                pxPerMm = pxPerMmY,
                showAmplitudeRuler = displaySettings.showAmplitudeRuler,
                backgroundColor = resolvedBackgroundColor.toArgb(),
            )
        }

        // Signal stats: positioned to the left, one block per lead with status
        if (displaySettings.showSignalStats) {
            val leadsWithStatus = processedLeads.filter { it.signalStatus != null }
            if (leadsWithStatus.size == leads.size && leadsWithStatus.isNotEmpty()) {
                drawSignalStats(leadsWithStatus.mapNotNull { it.signalStatus }, size)
            }
        }
    }
}

// Colors for each stat line: MAD, crest factor, kurtosis, BPM
private val STAT_COLORS = listOf(
    android.graphics.Color.rgb(100, 200, 255),   // MAD — light blue
    android.graphics.Color.rgb(255, 180,  80),   // crest factor — amber
    android.graphics.Color.rgb(180, 130, 255),   // kurtosis — violet
    android.graphics.Color.rgb(100, 230, 130),   // BPM — green
)

private fun DrawScope.drawSignalStats(
    channels: List<Utils.ChannelAnalysis>,
    size: Size
) {
    val paint = android.graphics.Paint().apply {
        textSize = 9.sp.toPx()
        isAntiAlias = true
        typeface = android.graphics.Typeface.MONOSPACE
    }

    val lineHeight = paint.textSize * 1.4f
    val padX = 8f
    val padY = 8f

    channels.forEachIndexed { chIdx, ch ->
        // Position: channel A → top-left, channel B → bottom-left (or top-left if single)
        val baseY = if (channels.size > 1 && chIdx == 1) size.height * 0.5f + padY else padY

        val lines = listOf(
            Pair(String.format("MAD   %6.1f", ch.mad),        STAT_COLORS[0]),
            Pair(String.format("Crest %6.2f", ch.crestFactor), STAT_COLORS[1]),
            Pair(String.format("Kurt  %+6.2f", ch.kurtosis),   STAT_COLORS[2]),
            Pair(if (ch.estimatedBpm != null)
                    String.format("BPM  %6.1f", ch.estimatedBpm)
                 else "BPM  ------",                            STAT_COLORS[3]),
        )

        lines.forEachIndexed { lineIdx, (text, color) ->
            paint.color = color
            val y = baseY + lineHeight * (lineIdx + 1)
            drawContext.canvas.nativeCanvas.drawText(text, padX, y, paint)
        }
    }
}
