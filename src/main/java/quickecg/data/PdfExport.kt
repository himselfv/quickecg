package quickecg.data

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.core.content.FileProvider
import quickecg.data.RawExport.exportFileName
import quickecg.data.RawExport.stageFile
import quickecg.data.model.RecordingData
import quickecg.data.model.RecordingMeta
import quickecg.processing.FilterSettings
import java.io.File
import java.io.FileOutputStream


/**
 * Complete set of settings for a single PDF export.
 *
 * Bundles the recording metadata, display settings, graph settings, and filter settings
 * into one context object so that [PdfExport] can use all of them consistently.
 *
 * @param meta Recording metadata (timestamp, mode, etc.)
 * @param samplesA Primary channel samples (always present).
 * @param samplesB Secondary channel samples (present in 6-lead mode).
 * @param displaySettings Graph display toggles (grid, rulers, lead names, colour scheme, six-lead mode).
 * @param graphSettings Waveform scale and vertical layout (speed, gain, overlap, margins, etc.).
 * @param filterSettings Signal processing settings (detrend, denoise, band-pass/DWT config).
 */
data class PrintContext(
    val meta: RecordingMeta,
    val samplesA: List<Short>,
    val samplesB: List<Short>?,
    val displaySettings: DisplaySettings,
    val graphSettings: GraphSettings,
    val filterSettings: FilterSettings,
    val printSettings: PrintSettings = PrintSettings.Default,
) {
    companion object {
        /** Build a PrintContext from a RecordingData and context-specific settings. */
        fun fromRecording(
            data: RecordingData,
            display: DisplaySettings,
            graph: GraphSettings,
            filter: FilterSettings,
            print: PrintSettings = PrintSettings.Default,
        ): PrintContext {
            return PrintContext(
                meta = data.meta,
                samplesA = data.samplesA,
                samplesB = data.samplesB,
                displaySettings = display,
                graphSettings = graph,
                filterSettings = filter,
                printSettings = print,
            )
        }
    }
}


object PdfExport {

    private const val AUTHORITY_SUFFIX = ".fileprovider"

    // ── PrintContext-aware PDF export (multi-page, full settings) ────────

    /**
     * Write a PDF to the given URI using the full PrintContext settings.
     * Uses [PrintLayoutEngine] for multi-page rendering that respects
     * all display, graph, and filter settings for the PRINT context.
     */
    fun writePdfToUri(context: Context, ctx: PrintContext, uri: Uri) {
        val tmp = stageFile(context, "${exportFileName(ctx.meta)}.pdf")
        writePdf(tmp, ctx.meta, RecordingData(ctx.meta, ctx.samplesA, ctx.samplesB), ctx)
        context.contentResolver.openOutputStream(uri)?.use { out ->
            tmp.inputStream().use { it.copyTo(out) }
        }
    }

    /**
     * Create an ACTION_VIEW intent to open a PDF generated from PrintContext settings.
     */
    fun viewPdfIntent(context: Context, ctx: PrintContext): Intent {
        val dst = stageFile(context, "${exportFileName(ctx.meta)}.pdf")
        writePdf(dst, ctx.meta, RecordingData(ctx.meta, ctx.samplesA, ctx.samplesB), ctx)
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, dst)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Write a PDF using the full PrintContext settings via [PrintLayoutEngine].
     *
     * Layout algorithm:
     * 1. Compute one print layout page (vertical lane positions, scale, height)
     *    using the same [computeVerticalLayout] as the on-screen display.
     * 2. Calculate how many samples fit horizontally per layout page.
     * 3. Determine total number of layout pages needed.
     * 4. For each print page, calculate how many complete layout pages fit
     *    and draw them stacked with zero gap.
     * 5. If a complete layout page doesn't fit on the remaining print page space,
     *    it starts on the next print page.
     * 6. Header drawn once (first print page), time rulers drawn on every layout page.
     */
    private fun writePdf(
        dst: File,
        meta: RecordingMeta,
        data: RecordingData,
        printCtx: PrintContext,
    ) {
        val ps = printCtx.printSettings

        // Graph area dimensions
        val graphWidth = ps.pageWidthPts - 2 * ps.marginPts
        val graphHeight = (ps.pageHeightPts - ps.marginPts) - (ps.marginPts + ps.headerHeightPts)
        val pageMinHeight = graphHeight * 0.1f

        // Compute the print layout ONCE — layout repeats for all pages
        val result = PrintLayoutEngine.computeLayout(
            meta = meta,
            samplesA = data.samplesA,
            samplesB = data.samplesB,
            displaySettings = printCtx.displaySettings,
            layoutSettings = printCtx.graphSettings,
            filterSettings = printCtx.filterSettings,
            pageWidth = graphWidth,
            pageHeight = graphHeight,
            pageMinHeight = pageMinHeight
        )

        if (result.totalPageCount <= 0) return

        // Calculate how many layout pages fit per print page
        val pagesPerPrintPage = PrintLayoutEngine.pagesPerLayout(
            layoutPageHeight = result.layoutPage.totalHeightPts,
            printSettings = ps,
        ).coerceAtLeast(1)

        // Total print pages needed
        val totalPrintPages = (result.totalPageCount + pagesPerPrintPage - 1) / pagesPerPrintPage

        // Prepare paints
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 14f
        }

        // Create PDF document
        val doc = android.graphics.pdf.PdfDocument()

        for (printPageIdx in 0 until totalPrintPages) {
            val pageInfo = android.graphics.pdf.PdfDocument.PageInfo.Builder(
                ps.pageWidthPts.toInt(),
                ps.pageHeightPts.toInt(),
                printPageIdx + 1,
            ).create()
            val page = doc.startPage(pageInfo)
            val canvas = page.canvas

            // Background
            canvas.drawColor(Color.WHITE)

            // Determine which layout pages this print page hosts
            val firstLayoutPage = printPageIdx * pagesPerPrintPage
            val lastLayoutPage = minOf(firstLayoutPage + pagesPerPrintPage - 1, result.totalPageCount - 1)

            // Draw shared print page header
            PrintLayoutEngine.drawHeader(canvas, meta, headerPaint, ps.marginPts, ps.marginPts)
            // Footer (disclaimer + metadata) on every page
            PrintLayoutEngine.drawFooter(canvas, meta, printCtx.filterSettings, printCtx.graphSettings, ps)

            // Draw each layout page on this print page
            var layoutPageCounter = 0
            for (lp in firstLayoutPage..lastLayoutPage) {
                val layoutPageOffsetY = ps.marginPts + ps.headerHeightPts + layoutPageCounter * result.layoutPage.totalHeightPts

                PrintLayoutEngine.drawLayoutPage(
                    canvas = canvas,
                    meta = meta,
                    inputData = result,
                    displaySettings = printCtx.displaySettings,
                    graphSettings = printCtx.graphSettings,
                    printPageIdx = lp,
                    pageTop = layoutPageOffsetY,
                    pageLeft = ps.marginPts,
                    pageRight = ps.marginPts + graphWidth,
                )
                layoutPageCounter++
            }

            doc.finishPage(page)
        }

        FileOutputStream(dst).use { doc.writeTo(it) }
        doc.close()
    }
}
