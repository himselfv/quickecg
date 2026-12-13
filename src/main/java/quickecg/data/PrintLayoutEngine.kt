package quickecg.data

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import quickecg.BuildCfg
import quickecg.data.model.Recording
import quickecg.data.model.RecordingMeta
import quickecg.processing.Utils
import quickecg.processing.Utils.getSampleCount
import quickecg.processing.Utils.maxAbsRaw
import quickecg.processing.extrapolateLeads
import quickecg.ui.color.applyToLeads
import quickecg.ui.color.findById
import quickecg.ui.components.LaneLayout
import quickecg.ui.components.LaneRange
import quickecg.ui.components.LeadData
import quickecg.ui.components.PdfWaveformCanvas
import quickecg.ui.components.VerticalLayoutParams
import quickecg.ui.components.WaveformPainter
import quickecg.ui.components.computeVerticalLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.graphics.Color as AndroidColor

/**
 * Process raw channel samples into a list of [LeadData] ready for printing.
 *
 * Handles:
 * - Detrending (baseline wander removal) and denoising via filterSettings
 * - Six-lead extrapolation (for SIX_STANDARD and SIX_ANATOMICAL modes)
 * - Colour scheme application
 */
private fun processLeadsForPrint(
    samplesA: List<Short>,
    samplesB: List<Short>?,
    displaySettings: DisplaySettings,
    filterSettings: quickecg.processing.FilterSettings,
    sampleRate: Int,
): List<LeadData> {
    // Apply the full denoising pipeline to each raw channel.
    // cleanShort returns FloatArray — detrend + denoise in one pass.
    @Suppress("UNCHECKED_CAST")
    val rawI: ShortArray = samplesA.toShortArray()
    val rawII: ShortArray = (samplesB ?: samplesA).toShortArray()

    val cleanI = Utils.cleanShort(
        raw = rawI,
        sampleRate = sampleRate,
        dwtConfig = filterSettings.dwtConfig,
        bandPassConfig = filterSettings.bandPassConfig,
        medianFilterEnabled = filterSettings.medianFilterEnabled,
        denoiseType = filterSettings.denoiseType,
    )
    val cleanII = Utils.cleanShort(
        raw = rawII,
        sampleRate = sampleRate,
        dwtConfig = filterSettings.dwtConfig,
        bandPassConfig = filterSettings.bandPassConfig,
        medianFilterEnabled = filterSettings.medianFilterEnabled,
        denoiseType = filterSettings.denoiseType,
    )

    // Build initial lead list from denoised channels
    val initialLeads = buildList {
        add(LeadData(samples = cleanI))
        if (samplesB != null && samplesB.isNotEmpty()) {
            add(LeadData(samples = cleanII))
        }
    }

    // Apply colour scheme to initial leads
    val colourScheme = findById(displaySettings.selectedLeadColorSchemeId)
    val colouredLeads = colourScheme.applyToLeads(
        initialLeads,
        displaySettings.sixLeadDisplayMode,
    )

    // Six-lead extrapolation: only valid when two actual channels exist.
    // For 1-lead recordings (samplesB null/empty), rawII is a copy of rawI,
    // so extrapolation would produce garbage (III=0, aVR=-I, etc.).
    val hasTwoChannels = samplesB != null && samplesB.isNotEmpty()
    val finalLeads = when {
        displaySettings.sixLeadDisplayMode == SixLeadDisplayMode.TWO_LEAD -> colouredLeads
        hasTwoChannels -> {
            val extrapolated = extrapolateLeads(cleanI, cleanII, displaySettings.sixLeadDisplayMode)
            colourScheme.applyToLeads(extrapolated, displaySettings.sixLeadDisplayMode)
        }
        else -> colouredLeads  // 1-lead recording: show only what we have
    }

    return finalLeads
}

/**
 * Result of a single print-layout page calculation.
 */
data class PrintLayoutPage(
    val laneCount: Int,
    val lanes: List<LaneLayout>,
    val effectivePxPerMv: Float,
    val laneSizeMv: Float,
    val totalHeightPts: Float,
    /** Whether lanes are clipped to their boundaries. */
    val clippingEnabled: Boolean,
    /** Processed leads with denoised samples and colors (from [processLeadsForPrint]). */
    val leads: List<LeadData>,
)

/**
 * Complete pagination result for a print job.
 */
data class PrintLayoutResult(
    /** Computed layout for one complete "layout page" (repeated across pages). */
    val layoutPage: PrintLayoutPage,
    /** Width available for drawing (graph area width in pts). */
    val canvasWidthPts: Float,
    /** Samples per layout page (horizontal span). */
    val samplesPerPage: Int,
    /** Total number of layout pages needed for all samples. */
    val totalPageCount: Int,
    /** Lead name label offset from baseline (pts). */
    val leadNameOffset: Float,
)

/**
 * Engine for calculating ECG print layouts and rendering them to PDF pages.
 *
 * Reuses [computeVerticalLayout] from [EcgVerticalLayout] for the vertical lane positioning.
 * Handles six-lead extrapolation, pagination, and all display settings.
 *
 * Layout model:
 *   [Print header (date, mode, etc.)] — only on first print page
 *   ┌─────────────────────────────────┐
 *   │  Layout page 1:                 │  ← layoutPageHeight pts
 *   │  [lead 1] ... [lead N]          │
 *   ├─────────────────────────────────┤  ← zero gap (repeat layout)
 *   │  Layout page 2:                 │
 *   │  [lead 1] ... [lead N]          │
 *   ├─────────────────────────────────┤  ← zero gap (repeat layout)
 *   │  ...                            │
 *   ├─────────────────────────────────┤
 *   │  [time ruler] (on every layout page)│
 *   └─────────────────────────────────┘
 *
 * A single print page hosts as many complete layout pages as fit.
 * If a complete layout page doesn't fit on the remaining space, it starts on the next print page.
 */
object PrintLayoutEngine {

    // pts -> mm: 1 pt = 1/72 inch, 1 inch = 25.4 mm, so 1 pt = 25.4/72 mm
    const val ptsPerMm = 72f / 25.4f

    /**
     * Compute the full print layout result.
     *
     * This function:
     * 1. Processes raw samples into leads (extrapolation, coloring)
     * 2. Computes the vertical layout using [computeVerticalLayout]
     * 3. Calculates how many samples fit per page horizontally
     * 4. Determines total page count
     *
     * The layout is computed ONCE and reused for all pages (widths, heights, lane positions
     * are identical — only the sample range shifts).
     */
    fun computeLayout(
        meta: RecordingMeta,
        samplesA: List<Short>,
        samplesB: List<Short>?,
        displaySettings: DisplaySettings,
        layoutSettings: GraphSettings,
        filterSettings: quickecg.processing.FilterSettings,
        pageWidth: Float, // Available drawing width (graph area width in pts).
        pageHeight: Float, // Available drawing height (graph area height in pts).
        pageMinHeight: Float = 0.0f, // Minimal layout page height, if requested
    ): PrintLayoutResult {
        // ── 1. Process leads (denoise, extrapolate, color) ─────────────
        val leads = processLeadsForPrint(
            samplesA = samplesA,
            samplesB = samplesB,
            displaySettings = displaySettings,
            filterSettings = filterSettings,
            sampleRate = meta.sampleRate,
        )

        if (leads.isEmpty()) {
            return PrintLayoutResult(
                layoutPage = PrintLayoutPage(0, emptyList(), 1f, 0f, 0f, true, emptyList()),
                canvasWidthPts = pageWidth,
                samplesPerPage = 0,
                totalPageCount = 0,
                leadNameOffset = LEAD_NAME_OFFSET,
            )
        }

        // ── 2. Compute vertical layout ────────────────────────────────
        // pxPerMv = mmPerMv * (72/25.4) since the PDF canvas uses pts as its unit
        val basePtsPerMv = layoutSettings.mmPerMv * ptsPerMm

        // Lane ranges for auto-scaling (review mode). Print = non-live.
        val laneRanges = leads.map { lead ->
            val maxAbsMv = maxAbsRaw(lead.samples) / Recording.SAMPLES_PER_MV
            LaneRange(maxAbsMv)
        }

        // Six-lead group sizes for gap injection
        val groupSizes = when (displaySettings.sixLeadDisplayMode) {
            SixLeadDisplayMode.SIX_STANDARD -> listOf(3, 3)
            else -> emptyList()
        }

        val layout = computeVerticalLayout(
            VerticalLayoutParams(
                laneCount = leads.size,
                laneRanges = laneRanges,
                containerHeightPx = pageHeight,
                basePxPerMv = basePtsPerMv,
                isLive = false,
                verticalScrollPx = 0f,
                minContentHeightPx = pageMinHeight,
                maxContentHeightPx = pageHeight, // ceiling: trigger overflow when content exceeds page
                groupSizes = groupSizes,
            ),
            layoutSettings = layoutSettings
        )

        // ── 3. Calculate horizontal samples-per-page ────────────────────
        // At mm/s paper speed: seconds per page = graphWidthMm / mmPerSecond
        // samples per page = secondsPerPage * sampleRate
        val graphWidthMm = pageWidth / ptsPerMm
        val secondsPerPage = graphWidthMm / layoutSettings.mmPerSecond
        val samplesPerLayoutPage = (secondsPerPage * meta.sampleRate).toInt().coerceAtLeast(1)

        // ── 4. Calculate total pages ───────────────────────────────────
        val totalSamples = getSampleCount(leads[0].samples)
        val totalPageCount = if (samplesPerLayoutPage > 0) {
            (totalSamples + samplesPerLayoutPage - 1) / samplesPerLayoutPage
        } else {
            1
        }

        return PrintLayoutResult(
            layoutPage = PrintLayoutPage(
                laneCount = leads.size,
                lanes = layout.lanes,
                effectivePxPerMv = layout.effectivePxPerMv,
                laneSizeMv = layout.laneSizeMv,
                totalHeightPts = layout.totalContentHeightPx,
                clippingEnabled = layout.clippingEnabled,
                leads = leads,
            ),
            canvasWidthPts = pageWidth,
            samplesPerPage = samplesPerLayoutPage,
            totalPageCount = totalPageCount,
            leadNameOffset = LEAD_NAME_OFFSET,
        )
    }

    /**
     * Draw a single print layout page onto the canvas.
     *
     * Uses the pre-processed leads (denoised, extrapolated, colored) from [inputData].
     *
     * @param canvas The PDF canvas for the current print page.
     * @param meta Recording metadata for header text.
     * @param inputData The computed print layout (contains processed leads).
     * @param displaySettings Visibility toggles and display mode.
     * @param graphSettings Graph settings (for mmPerSecond, etc.).
     * @param printPageIdx Zero-based index of the print layout page to draw.
     * @param pageTop Y position of this layout page's top edge on the canvas.
     * @param pageLeft X position of the layout page's area left.
     * @param pageRight X position of the layout page's area right.
     * @param headerPaint Paint for the header text (already configured).
     * @param isFirstPrintPage Whether this is the first print page (for header drawing).
     */
    fun drawLayoutPage(
        canvas: Canvas,
        meta: RecordingMeta,
        inputData: PrintLayoutResult,
        displaySettings: DisplaySettings,
        graphSettings: GraphSettings,
        printPageIdx: Int,
        pageTop: Float,
        pageLeft: Float,
        pageRight: Float,
    ) {
        val layoutPage = inputData.layoutPage
        val effectivePtsPerMv = layoutPage.effectivePxPerMv
        val scaleY = effectivePtsPerMv / Recording.SAMPLES_PER_MV
        val leads = layoutPage.leads
        val totalSamples = leads.firstOrNull()?.let { getSampleCount(it.samples) } ?: 0
        val startSample = (printPageIdx * inputData.samplesPerPage).coerceAtMost(totalSamples)
        val endSample = minOf((printPageIdx + 1) * inputData.samplesPerPage, totalSamples)
        val visibleSamples = endSample - startSample
        if (visibleSamples <= 0) return
        // Use fixed samples-per-page for consistent horizontal scale;
        // the final page (with fewer samples) stops partway through the canvas.
        val pxPerSample = inputData.canvasWidthPts / inputData.samplesPerPage.toFloat()
        val pc = PdfWaveformCanvas(canvas)

        // Y position at the bottom of this layout page's graph area (for ruler/grid)
        val layoutPageBottomY = pageTop + layoutPage.totalHeightPts

        // Horizontal span for this layout page (always spans the full canvas width)
        // The final page may have fewer actual samples; extend the nominal end for consistent scale.
        val nominalEndSample = startSample + inputData.samplesPerPage

        if (displaySettings.showEcgGrid) {
            // Print layout: no zoom (paper scale = grid scale), origins at page start
            val gridOriginXPx = pageLeft
            val gridOriginYPx = layoutPage.lanes.firstOrNull()?.baselineYPx ?: 0f

            WaveformPainter.drawEcgGrid(
                canvas = pc,
                boundsX1 = pageLeft, boundsY1 = pageTop,
                boundsX2 = pageRight, boundsY2 = layoutPageBottomY,
                pxPerMmX = WaveformPainter.ptsPerMm,
                pxPerMmY = WaveformPainter.ptsPerMm,
                gridOriginXPx = gridOriginXPx,
                gridOriginYPx = gridOriginYPx,
                zoomX = 1f,
                zoomY = 1f,
                color = 0xFFCCCCCC.toInt(),
            )
        }

        if (displaySettings.showAmplitudeRuler) {
            val zoom = if (graphSettings.mmPerMv > 0f) effectivePtsPerMv / (graphSettings.mmPerMv * ptsPerMm) else 1f
            WaveformPainter.drawAmplitudeRuler(
                canvas = pc,
                boundsY1 = pageTop,
                boundsY2 = layoutPageBottomY,
                gridOriginYPx = layoutPage.lanes.firstOrNull()?.baselineYPx ?: 0f,
                pxPerMmY = ptsPerMm,
                zoomY = zoom,
                textColor = Color.DKGRAY.hashCode(),
                labelX = pageLeft,
            )
        }

        // ── Draw lanes from processed leads (denoised + extrapolated) ─
        val startY = pageTop

        layoutPage.lanes.forEachIndexed { leadIdx, lane ->
            if (leadIdx >= leads.size) return@forEachIndexed
            val lead = leads[leadIdx]
            val leadComposeColor = lead.color
            val n = getSampleCount(lead.samples)
            if (n == 0) return@forEachIndexed

            val colorHex = try {
                if (leadComposeColor != null && leadComposeColor.alpha > 0f) {
                    android.graphics.Color.argb(
                        leadComposeColor.alpha,
                        leadComposeColor.red,
                        leadComposeColor.green,
                        leadComposeColor.blue
                    )
                } else {
                    AndroidColor.parseColor("#1565C0")
                }
            } catch (_: Exception) {
                AndroidColor.parseColor("#1565C0")
            }

            @Suppress("UNCHECKED_CAST")
            val samples = lead.samples as? FloatArray ?: return@forEachIndexed

            fun drawLeadImpl() {
                WaveformPainter.drawLead(
                    canvas = pc,
                    samples = samples,
                    startSample = startSample,
                    endSample = endSample,
                    leftX = pageLeft,
                    pxPerSample = pxPerSample,
                    baselineY = startY + lane.baselineYPx,
                    scaleY = scaleY,
                    color = colorHex,
                    strokeWidth = 0.8f,
                )
            }

            if (layoutPage.clippingEnabled) {
                val laneTop = startY + lane.clipTopYPx
                val laneBottom = startY + lane.clipBottomYPx
                pc.clipRect(pageLeft, laneTop, pageRight, laneBottom) { drawLeadImpl() }
            } else {
                drawLeadImpl()
            }
        }

        if (displaySettings.showTimeRuler) {
            WaveformPainter.drawTimeRuler(
                canvas = pc,
                rulerLeft = pageLeft,
                rulerRight = pageRight,
                rulerBottom = layoutPageBottomY, // bottom of this layout page, not the print page
                mmPerSecond = graphSettings.mmPerSecond,
                zoomX = 1f,
                timeOriginPx = pageLeft,
                pxPerMmX = ptsPerMm,
            )
        }

        if (displaySettings.showLeadNames) {
            WaveformPainter.drawLeadNames(
                canvas = pc,
                leads = leads,
                displayMode = displaySettings.sixLeadDisplayMode,
                lanes = layoutPage.lanes,
                graphLeft = pageLeft,
                graphTop = pageTop, // offset to this layout page, not the print page
                textColor = Color.DKGRAY.hashCode(),
                pxPerMm = ptsPerMm,
                showAmplitudeRuler = false,
                backgroundColor = AndroidColor.WHITE.hashCode(),
            )
        }
    }

    /** Draw the text header with date, mode, duration, etc. */
    fun drawHeader(canvas: Canvas, meta: RecordingMeta, paint: Paint, pageLeft: Float, pageTop: Float) {
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(meta.timestamp))
        val dur = "${meta.durationMs / 1000}s"
        val bpmStr = meta.bpm?.let { "  HR (est.): ${"%.0f".format(it)} bpm" } ?: ""
        canvas.drawText("$ts    ${Recording.textLabelForMode(meta.channelCount, meta.sampleRate)}    $dur$bpmStr", pageLeft, pageTop+10f, paint)
        meta.deviceSerial?.let { canvas.drawText("SN: $it", pageLeft, pageTop+30f, paint) }
    }

    private val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        textSize = 6f
    }

    /** Draw the info footer on every page.
     *  Top line (left-aligned): date | title | scale | detrend/denoise
     *  Bottom line (centred): disclaimer
     */
    fun drawFooter(canvas: Canvas, meta: RecordingMeta, filter: quickecg.processing.FilterSettings, graph: GraphSettings, printSettings: PrintSettings) {
        val yDisclaimer = printSettings.pageHeightPts - printSettings.marginPts / 2f + footerPaint.textSize / 3f
        // Disclaimer centred in bottom margin
        val xDisclaimer = (printSettings.pageWidthPts - footerPaint.measureText(BuildCfg.DISCLAIMER_FOOTER_TEXT)) / 2f
        canvas.drawText(BuildCfg.DISCLAIMER_FOOTER_TEXT, xDisclaimer.coerceAtLeast(0f), yDisclaimer, footerPaint)

        // Info line above the disclaimer
        val yInfo = yDisclaimer - footerPaint.textSize - 1f
        canvas.drawText(buildFooterInfoLine(meta, filter, graph), 0f, yInfo, footerPaint)
    }

    private fun buildFooterInfoLine(meta: RecordingMeta, filter: quickecg.processing.FilterSettings, graph: GraphSettings): String {
        val ts = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(meta.timestamp))
        val title = if (meta.title.isNotEmpty()) meta.title else "-"
        val scale = "${graph.mmPerMv} mm/mV  ${graph.mmPerSecond} mm/s"
        val detrend = if (filter.medianFilterEnabled) "detrend" else "—"
        val denoise = if (filter.denoiseType != quickecg.processing.DenoiseType.NONE) filter.denoiseType.toString().lowercase() else "—"
        // "Date | Title | scale | detrend/denoise"
        return "$ts   $title   $scale   $detrend/$denoise"
    }

    /**
     * Estimate how many complete layout pages fit on a single print page.
     *
     * @param layoutPageHeight Height of one layout page in points.
     * @param printSettings Page size and layout settings.
     */
    fun pagesPerLayout(layoutPageHeight: Float, printSettings: PrintSettings): Int {
        val availableH = printSettings.pageHeightPts - printSettings.headerHeightPts
        if (availableH <= 0f || layoutPageHeight <= 0f) return 0
        return (availableH / layoutPageHeight).toInt().coerceAtLeast(1)
    }
}

/** Estimated height for lead name labels (points above baseline). */
private const val LEAD_NAME_OFFSET = 14f

