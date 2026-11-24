package quickecg.ui.components
/*
Canvas-independent paint functions for ECG graphs.
WaveformCanvas implementations abstract away differences in low-level painting,
and WaveformPainter itself handles drawing higher-level primitives over it.

Layout is handled by the caller.
Data processing/caching is handled by the caller.
 */

import android.graphics.Canvas
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import quickecg.data.SixLeadDisplayMode
import quickecg.data.getLeadName
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.Rect as AndroidRect
import android.graphics.RectF as AndroidRectF
import kotlin.math.max

/**
 * Abstraction over Compose [DrawScope] and Android [AndroidCanvas] for shared ECG waveform rendering.
 *
 * Both backends share the same drawing primitives (stroke-based paths, lines, text), so we can
 * write the waveform, grid, and time-ruler logic once and plug in whichever canvas we need.
 *
 * Coordinate space: canvas-relative — (0, 0) is the top-left corner of the canvas.
 * The caller is responsible for applying any graph-area offsets before calling.
 */
interface WaveformCanvas {

    /** Stroke the given path with the specified color and line width. */
    fun drawPath(path: AndroidPath, color: Int, strokeWidth: Float)

    /** Fill a rectangle with the specified color. */
    fun drawRect(left: Float, top: Float, right: Float, bottom: Float, color: Int)

    /** Draw a single line segment. */
    fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, strokeWidth: Float)

    /**
     * Draw text at (x, y) using the supplied paint.
     * The caller configures textSize, color, textAlign, anti-alias, etc.
     */
    fun drawText(text: String, x: Float, y: Float, paint: AndroidPaint)

    /** Clip to a rectangle and execute [block]. */
    fun clipRect(left: Float, top: Float, right: Float, bottom: Float, block: () -> Unit)
}

/**
 * Wraps a Compose [DrawScope] as a [WaveformCanvas].
 */
class ComposeWaveformCanvas(
    private val scope: DrawScope,
) : WaveformCanvas {

    override fun drawPath(path: AndroidPath, color: Int, strokeW: Float) {
        // Draw Android Path directly on native canvas for simplicity
        val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.style = AndroidPaint.Style.STROKE
            this.strokeWidth = strokeW
        }
        scope.drawContext.canvas.nativeCanvas.drawPath(path, paint)
    }

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        val bounds = AndroidRectF(left, top, right, bottom)
        val path = AndroidPath().apply {
            addRect(bounds, AndroidPath.Direction.CW)
        }
        val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.style = AndroidPaint.Style.FILL
        }
        scope.drawContext.canvas.nativeCanvas.drawPath(path, paint)
    }

    override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, strokeWidth: Float) {
        scope.drawLine(
            start = Offset(x1, y1),
            end = Offset(x2, y2),
            color = Color(color),
            strokeWidth = strokeWidth
        )
    }

    override fun drawText(text: String, x: Float, y: Float, paint: AndroidPaint) {
        scope.drawContext.canvas.nativeCanvas.drawText(text, x, y, paint)
    }

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, block: () -> Unit) {
        // Use native canvas clipping for reliability (avoids DrawScope.() -> Unit type mismatch)
        val nc = scope.drawContext.canvas
        nc.save()
        nc.clipRect(left, top, right, bottom)
        block()
        nc.restore()
    }
}

/**
 * Wraps an Android PDF [AndroidCanvas] as a [WaveformCanvas].
 */
class PdfWaveformCanvas(
    private val canvas: Canvas,
) : WaveformCanvas {

    // Reusable paint — configured per-call via the setter properties
    private val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)

    override fun drawPath(path: AndroidPath, color: Int, strokeW: Float) {
        paint.color = color
        paint.style = AndroidPaint.Style.STROKE
        paint.strokeWidth = strokeW
        canvas.drawPath(path, paint)
    }

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        paint.color = color
        paint.style = AndroidPaint.Style.FILL
        val bounds = AndroidRectF(left, top, right, bottom)
        val path = AndroidPath().apply {
            addRect(bounds, AndroidPath.Direction.CW)
        }
        canvas.drawPath(path, paint)
        paint.style = AndroidPaint.Style.STROKE
    }

    override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, strokeWidth: Float) {
        paint.color = color
        paint.style = AndroidPaint.Style.STROKE
        paint.strokeWidth = strokeWidth
        canvas.drawLine(x1, y1, x2, y2, paint)
    }

    override fun drawText(text: String, x: Float, y: Float, paint: AndroidPaint) {
        canvas.drawText(text, x, y, paint)
    }

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, block: () -> Unit) {
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        block()
        canvas.restore()
    }
}


/**
 * Shared ECG waveform painter that draws on any [WaveformCanvas].
 *
 * All coordinates are **canvas-relative**: (0, 0) is the top-left corner of the canvas.
 * The caller is responsible for applying any graph-area offsets before passing coordinates in.
 */
object WaveformPainter {

    const val ptsPerMm = 72f / 25.4f

    // Text sizes in points (pt) — canvas-independent.
    const val RULER_TEXT_SIZE_PT = 3.5f
    const val LEAD_NAME_TEXT_SIZE_PT = 4.65f

    // Shift lead names to the right this distance when the amplitude ruler is visible
    const val LEAD_NAMES_RIGHT_SHIFT_MM = 1.5f
    const val LEAD_NAMES_SKIP_RIGHT_SHIFT = true

    // Draw lead names with an opaque background so they paint over anything behind them
    const val LEAD_NAMES_OPAQUE_BACKGROUND = true

    /**
     * Draw a single lead's waveform on the canvas.
     *
     * @param samples Denoised samples (FloatArray).
     * @param startSample First sample index to draw.
     * @param endSample Last sample index (exclusive).
     * @param pxPerSample Horizontal pixel distance between consecutive samples.
     * @param leftX Left side of the paintbox (canvas-relative).
     * @param baselineY Y position of the 0 mV baseline (canvas-relative).
     * @param scaleY Amplitude scale: pixels per raw sample unit (baselineY ± samples[i]*scale).
     * @param color Stroke color as Android Color Int.
     * @param strokeWidth Pixel width of the waveform line.
     */
    internal fun drawLead(
        canvas: WaveformCanvas,
        samples: FloatArray,
        startSample: Int,
        endSample: Int,
        pxPerSample: Float,
        leftX: Float,
        baselineY: Float,
        scaleY: Float,
        color: Int,
        strokeWidth: Float,
    ) {
        val path = AndroidPath()
        var firstPoint = true

        for (i in startSample until endSample) {
            if (i >= samples.size) break
            val x = leftX + (i - startSample) * pxPerSample
            val y = baselineY - samples[i] * scaleY
            if (firstPoint) {
                path.moveTo(x, y)
                firstPoint = false
            } else {
                path.lineTo(x, y)
            }
        }
        canvas.drawPath(path, color, strokeWidth)
    }

    /**
     * Draw the standard ECG grid.
     *
     * Grid cells are always 1mm physical (small) / 5mm physical (large) at zoom scale 1.0,
     * independent of paper speed (mmPerSecond) and gain (mmPerMv) settings.
     *
     * The grid is anchored to [gridOriginXPx] / [gridOriginYPx] and cell size is
     * [pxPerMmX]/[zoomX] horizontally and [pxPerMmY]/[zoomY] vertically, making the
     * zoom dependence explicit — paper scale does not affect grid cell size.
     *
     * @param boundsX1 Left X of the grid region.
     * @param boundsY1 Top Y of the grid region.
     * @param boundsX2 Right X of the grid region.
     * @param boundsY2 Bottom Y of the grid region.
     * @param pxPerMmX Pixels per physical millimetre on the X axis (paper density).
     * @param pxPerMmY Pixels per physical millimetre on the Y axis (paper density).
     * @param gridOriginXPx X position of the grid reference point (canvas-relative).
     * @param gridOriginYPx Y position of the grid reference point (0 mV baseline, canvas-relative).
     * @param zoomX Horizontal zoom factor (1.0 = grid scale / paper scale).
     * @param zoomY Vertical zoom factor (1.0 = grid scale / paper scale).
     * @param color Grid line colour.
     * @param strokeWidth Base stroke width.
     */
    internal fun drawEcgGrid(
        canvas: WaveformCanvas,
        boundsX1: Float,
        boundsY1: Float,
        boundsX2: Float,
        boundsY2: Float,
        pxPerMmX: Float,
        pxPerMmY: Float,
        gridOriginXPx: Float,
        gridOriginYPx: Float,
        zoomX: Float,
        zoomY: Float,
        color: Int = 0xFFCCCCCC.toInt(),
        strokeWidth: Float = 0.5f,
    ) {
        // Cell sizes at zoom scale — paper scale (mm/s, mm/mV) does not affect the grid.
        val cellPxX = pxPerMmX / max(0.001f, zoomX)
        val cellPxY = pxPerMmY / max(0.001f, zoomY)
        if (cellPxY <= 0f) return

        // Horizontal grid lines (amplitude axis, phase-locked to the 0 mV baseline)
        val firstRow = kotlin.math.floor((boundsY1 - gridOriginYPx) / cellPxY).toInt()
        val lastRow = kotlin.math.ceil((boundsY2 - gridOriginYPx) / cellPxY).toInt()
        for (row in firstRow..lastRow) {
            val y = gridOriginYPx + row * cellPxY
            if (y < boundsY1 - 1f || y > boundsY2 + 1f) continue
            val isLarge = row % 5 == 0
            canvas.drawLine(boundsX1, y, boundsX2, y,
                color = if (isLarge)
                    ((color and 0x00FFFFFF) or (0xAA shl 24)) // alpha == 0.6
                else
                    ((color and 0x00FFFFFF) or (0x55 shl 24)), // alpha == 0.3
                strokeWidth = if (isLarge) strokeWidth else 0.5f * strokeWidth)
        }

        // Vertical grid lines (time axis, phase-locked to grid origin)
        if (cellPxX <= 0f) return
        val firstCol = kotlin.math.floor((boundsX1 - gridOriginXPx) / cellPxX).toInt()
        val lastCol = kotlin.math.ceil((boundsX2 - gridOriginXPx) / cellPxX).toInt()
        for (col in firstCol..lastCol) {
            val x = gridOriginXPx + col * cellPxX
            if (x < boundsX1 - 1f || x > boundsX2 + 1f) continue
            val isLarge = col % 5 == 0
            canvas.drawLine(x, boundsY1, x, boundsY2,
                color = if (isLarge)
                    ((color and 0x00FFFFFF) or (0xAA shl 24)) // alpha == 0.6
                else
                    ((color and 0x00FFFFFF) or (0x55 shl 24)), // alpha == 0.3
                strokeWidth = if (isLarge) strokeWidth else 0.5f * strokeWidth)
        }
    }


    /**
     * Draw the time ruler with ticks and labels at the given Y position.
     *
     * The ruler is phase-locked to absolute time via [timeOriginPx], so its ticks stay aligned
     * with the horizontal grid lines. The visible time range is derived from the ruler width
     * and the zoom level — zooming in shows proportionally more time.
     *
     * @param rulerLeft X position of the left edge.
     * @param rulerRight X position of the right edge.
     * @param rulerBottom Y position of the bottom edge (tick marks extend upward from here).
     * @param mmPerSecond Paper speed (mm/s) — defines the time represented by 1mm of signal.
     * @param zoomX Horizontal zoom factor (> 1.0 == more data packed into physical 1mm).
     * @param timeOriginPx X position of absolute time zero (canvas-relative; same as grid origin X).
     * @param pxPerMmX Pixels per physical millimetre on the X axis.
     */
    internal fun drawTimeRuler(
        canvas: WaveformCanvas,
        rulerLeft: Float,
        rulerRight: Float,
        rulerBottom: Float,
        mmPerSecond: Float,
        zoomX: Float,
        timeOriginPx: Float,
        pxPerMmX: Float,
    ) {
        // Effective pixels per second, accounting for zoom stretch
        val pxPerSec = pxPerMmX * mmPerSecond / zoomX

        // Time range covered by the ruler
        val startTimeSec = (-timeOriginPx+rulerLeft) / pxPerSec
        val endTimeSec = (-timeOriginPx+rulerRight) / pxPerSec
        val visibleSeconds = (rulerRight - rulerLeft) / pxPerSec

        val tickIntervalSec = when {
            visibleSeconds <= 1f -> 0.1f
            visibleSeconds <= 5f -> 0.5f
            else -> 1f
        }

/*        // Tick interval derived from the grid cell time (0.04s at 25mm/s) — always stays
        // phase-locked to the horizontal grid lines.
        val cellTimeSec = 0.04f * mmPerSecond / 25f // cell time scaled by paper speed
        val tickIntervalSec = 5f * cellTimeSec        // one major tick per large grid cell*/
        val minorIntervalSec = tickIntervalSec / 5f

        // Convert point-based text size to canvas pixels
        val textSizePx = RULER_TEXT_SIZE_PT * pxPerMmX / ptsPerMm
        val minorTickHeight = 8f  // minor tick ≈ ⅔ text height
        val majorTickHeight = 14f  // major tick ≈ full text height

        val textPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.DKGRAY
            textSize = textSizePx
            textAlign = AndroidPaint.Align.CENTER
        }

        // Minor ticks — positions derived from absolute time
        val firstMinorTick = kotlin.math.ceil(startTimeSec / minorIntervalSec).toInt()
        val lastMinorTick = kotlin.math.floor(endTimeSec / minorIntervalSec).toInt()

        for (t in firstMinorTick..lastMinorTick) {
            val timeSec = t * minorIntervalSec
            if (kotlin.math.abs(timeSec % tickIntervalSec) < minorIntervalSec * 0.01f) continue
            val x = timeSec * pxPerSec + timeOriginPx
            if (x in rulerLeft..rulerRight) {
                canvas.drawLine(x, rulerBottom - minorTickHeight, x, rulerBottom, AndroidColor.DKGRAY.hashCode(), 0.8f)
            }
        }

        // Major ticks with labels — positions derived from absolute time
        val firstMajorTick = kotlin.math.ceil(startTimeSec / tickIntervalSec).toInt()
        val lastMajorTick = kotlin.math.floor(endTimeSec / tickIntervalSec).toInt()

        for (t in firstMajorTick..lastMajorTick) {
            val timeSec = t * tickIntervalSec
            val x = timeSec * pxPerSec + timeOriginPx
            if (x in rulerLeft..rulerRight) {
                canvas.drawLine(x, rulerBottom - majorTickHeight, x, rulerBottom, AndroidColor.DKGRAY.hashCode(), 1.5f)
                val label = if (tickIntervalSec >= 1f) "${timeSec.toInt()}s" else String.format("%.1fs", timeSec)
                canvas.drawText(label, x, rulerBottom - 16f, textPaint)
            }
        }
    }


    /**
     * Draw lead name labels on the left side of the graph area.
     *
     * @param leads List of leads (for color + index-based name).
     * @param displayMode Six-lead display mode (determines lead names).
     * @param lanes Lane layouts (for baseline Y positions).
     * @param graphLeft X position of the graph area left edge.
     * @param graphTop Y position of the graph area top edge.
     * @param textColor Label text color.
     * @param pxPerMm Pixels per millimetre (for mm → px conversion).
     * @param showAmplitudeRuler Whether the amplitude ruler is shown.
     */
    internal fun drawLeadNames(
        canvas: WaveformCanvas,
        leads: List<LeadData>,
        displayMode: SixLeadDisplayMode,
        lanes: List<LaneLayout>,
        graphLeft: Float,
        graphTop: Float,
        textColor: Int,
        pxPerMm: Float,
        showAmplitudeRuler: Boolean,
        backgroundColor: Int = 0,
    ) {
        // Convert point-based text size to canvas pixels
        val textSizePx = LEAD_NAME_TEXT_SIZE_PT * pxPerMm / ptsPerMm
        val namePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            textSize = textSizePx
            textAlign = AndroidPaint.Align.LEFT
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val aboveBaselinePx = 0.21f * pxPerMm
        val defaultXOffset = 0.33f * pxPerMm
        val rightShiftPx = if (showAmplitudeRuler && !LEAD_NAMES_SKIP_RIGHT_SHIFT) LEAD_NAMES_RIGHT_SHIFT_MM * pxPerMm else 0f

        leads.forEachIndexed { leadIdx, lead ->
            if (leadIdx >= lanes.size) return@forEachIndexed
            val lane = lanes[leadIdx]
            val name = getLeadName(leadIdx, displayMode)
            if (name.isEmpty()) return@forEachIndexed

            val x = graphLeft + defaultXOffset + rightShiftPx
            val y = graphTop + lane.baselineYPx - aboveBaselinePx

            // Draw opaque background behind the lead name if enabled
            if (backgroundColor != 0 && LEAD_NAMES_OPAQUE_BACKGROUND) {
                val padding = 0.33f * pxPerMm
                val textBounds = AndroidRect()
                namePaint.getTextBounds(name, 0, name.length, textBounds)
                val textHeight = textBounds.bottom - textBounds.top
                val textWidth = textBounds.right - textBounds.left
                canvas.drawRect(
                    x - padding,
                    y - textHeight - padding,
                    x + textWidth + padding,
                    y + padding,
                    backgroundColor
                )
            }

            canvas.drawText(name, x, y, namePaint)
        }
    }

    /**
     * Labels appear at every large-grid interval (0.5 mV). The ruler stays fixed to the left
     * edge so it is unaffected by horizontal scrolling; it scales with vertical zoom.
     *
     * Row spacing = 5mm physical at zoom 1.0 = 5 * pxPerMmY * zoom.
     * Aligns with the ECG grid which also uses 1mm cells at zoom scale.
     *
     * @param boundsY1 Top Y of the grid region.
     * @param boundsY2 Bottom Y of the grid region.
     * @param gridOriginYPx Y position of the 0 mV baseline (grid origin, canvas-relative).
     * @param pxPerMmY Physical pixels per millimetre.
     * @param zoomY Zoom scale factor (1.0 = grid scale, >1.0 = vertically zoomed).
     * @param textColor Label text color.
     * @param labelX X position for the right edge of the labels (right-aligned).
     */
    internal fun drawAmplitudeRuler(
        canvas: WaveformCanvas,
        boundsY1: Float,
        boundsY2: Float,
        gridOriginYPx: Float,
        pxPerMmY: Float,
        zoomY: Float = 1f,
        textColor: Int,
        labelX: Float,
    ) {
        val cellPx = pxPerMmY * zoomY
        if (cellPx <= 0f) return
        val mvPerRow = 0.5f  // 0.5 mV per large grid line = 5 small cells
        val rowPx = mvPerRow * 5f * cellPx

        // Determine which 0.5 mV rows fall within the visible area
        val firstRow = kotlin.math.floor((boundsY1 - gridOriginYPx) / rowPx).toInt()
        val lastRow = kotlin.math.ceil((boundsY2 - gridOriginYPx) / rowPx).toInt()

        // Convert point-based text size to canvas pixels
        val textSizePx = RULER_TEXT_SIZE_PT * pxPerMmY / ptsPerMm
        val textPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            textSize = textSizePx
            textAlign = AndroidPaint.Align.LEFT
        }

        for (row in firstRow..lastRow) {
            val y = gridOriginYPx + row * rowPx
            if (y < boundsY1 - 1f || y > boundsY2 + 1f) continue

            val mv = row * mvPerRow
            val label = if (mv == 0f) "0" else String.format("%.1f", kotlin.math.abs(mv))
            canvas.drawText(label, labelX, y, textPaint)
        }
    }
}
