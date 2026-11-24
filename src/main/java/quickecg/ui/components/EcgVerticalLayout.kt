package quickecg.ui.components

import quickecg.data.GraphSettings
import quickecg.data.VerticalOverflowBehavior

/**
 * Vertical layout algorithm for stacking N waveform lanes with a single shared vertical scale.
 * Px here means caller's units of choice, not just pixels.
 *
 * Layout model (top to bottom):
 *   [top margin: topBottomMarginMv]
 *   [lane 0 baseline at: margin + half_band, where half_band = laneSizeMv * (0.5 + overlapFraction)]
 *   [lane 1 baseline at: lane 0 baseline + laneSizeMv]
 *   ... (adjacent lanes overlap by 2*overlapFraction*laneSizeMv)
 *   [lane N-1 baseline, then bottom half-band extends to: margin + contentMv]
 *   [bottom margin: topBottomMarginMv]
 *
 * Height constraint model (for reuse across screen and print contexts):
 *   - minContentHeightPx: target height to scale up to when content is smaller (0f = no scaling up)
 *   - maxContentHeightPx: ceiling height; when content exceeds this, overflowBehavior applies
 *     (0f = no ceiling, never trigger overflow)
 *   - containerHeightPx: hard drawing boundary; content is always scaled to fit within this.
 *     For screen: equals minContentHeightPx == maxContentHeightPx (fixed-height).
 *     For print: maxContentHeightPx = available page height (overflow may scale down).
 *
 * In review mode, topBottomMarginMv collapses to 0 only when collapseEdgeLanes is enabled;
 * otherwise the configured margin is preserved.  When collapseEdgeLanes is enabled the outer
 * lanes may shrink their outer half-band below the nominal value if the signal doesn't fill it,
 * producing an asymmetric lane that keeps its inner edge at the nominal position.
 *
 * @param laneCount Number of lanes
 * @param laneRanges Per-lane analyzed extent (null in live mode)
 * @param containerHeightPx Available pixel height (hard drawing boundary)
 * @param basePxPerMv Target scale (mmPerMv * physical px-per-mm), before any overflow-behavior adjustment
 * @param minLaneSizeMv Minimum lane half-band in mV
 * @param maxLaneSizeMv Maximum lane half-band in mV
 * @param overlapFraction Allowed overlap between adjacent lanes, as a fraction of a lane's size (0..1)
 * @param isLive Whether this is a live (scrolling) view
 * @param overflowBehavior What to do when lanes exceed maxContentHeightPx
 * @param verticalScrollPx Requested vertical scroll in px
 * @param minContentHeightPx Target height to scale up to when content is smaller (0f = no scaling up)
 * @param maxContentHeightPx Ceiling height; when content exceeds this, overflowBehavior applies (0f = no ceiling)
 * @param groupSizes Sizes of lead groups for gap injection (empty = no gaps).
 *   A gap (in mV units) is inserted between groups, converted to pixels via effectivePxPerMv.
 * @param groupGapMv Vertical gap in mV between groups
 * @param topBottomMarginMv Fixed margin above the first lane and below the last lane, in mV.
 *   Applied in capture mode; in review mode, preserved unless collapseEdgeLanes is enabled.
 * @param collapseEdgeLanes When true and margin is 0 (collapsed) and an edge lane's signal
 *   amplitude is less than the lane's half-band, the outer half-band shrinks asymmetrically
 *   (the inner half-band stays at the nominal size).  This produces tighter packing at the
 *   container edge while leaving the inner edge of the outermost lanes unchanged.
 */

/** Analyzed extent for one lane, from a full-data scan (review mode only). Null in live mode. */
data class LaneRange(val maxAbsMv: Float)

data class VerticalLayoutParams(
    val laneCount: Int,
    val laneRanges: List<LaneRange?>,
    val containerHeightPx: Float,
    /** mmPerMv setting * physical px-per-mm, before any overflow-behavior adjustment. */
    val basePxPerMv: Float,
    val isLive: Boolean,
    /** Requested vertical scroll in px; clamped internally to the valid range. */
    val verticalScrollPx: Float = 0f,
    /** Target height to scale up to when content is smaller (0f = no scaling up). */
    val minContentHeightPx: Float = 0f,
    /** Ceiling height; when content exceeds this, overflowBehavior is applied (0f = no ceiling). */
    val maxContentHeightPx: Float = 0f,
    /** Sizes of lead groups for gap injection (empty = no gaps). */
    val groupSizes: List<Int> = emptyList(),
    /** Min lane half-band in mV (test convenience; production uses GraphSettings.minLeadSizeMv). */
    val minLaneSizeMv: Float = 0.25f,
    /** Max lane half-band in mV (test convenience; production uses GraphSettings.maxLeadSizeMv). */
    val maxLaneSizeMv: Float = 2.0f,
    /** Overlap fraction 0..1 (test convenience; production computes from GraphSettings.graphOverlapPercent). */
    val overlapFraction: Float = 0.2f,
    /** Fixed top/bottom margin in mV (test convenience; production uses GraphSettings.topBottomMarginMv). */
    val topBottomMarginMv: Float = 0f,
    /** Collapse edge lanes when margin is 0 (test convenience; production uses GraphSettings.collapseEdgeLanes). */
    val collapseEdgeLanes: Boolean = false,
    /** Overflow behavior override (test convenience; production uses GraphSettings.verticalOverflowBehavior). */
    val overflowBehavior: VerticalOverflowBehavior? = null,
    /** Group gap in mV (test convenience; production uses GraphSettings.leadGroupGapMv). */
    val groupGapMv: Float = 0f,
)

data class LaneLayout(
    val baselineYPx: Float,
    val clipTopYPx: Float,
    val clipBottomYPx: Float,
    /**
     * Effective top/bottom half-bands in mV (after asymmetric collapse).
     * outerTop = distance from baseline to clipTop (toward container top).
     * outerBottom = distance from baseline to clipBottom (toward container bottom).
     * For non-edge lanes these are always equal to the nominal half-band.
     */
    val halfBandMv: Float,
    val outerHalfBandMv: Float,
)

data class VerticalLayoutResult(
    val lanes: List<LaneLayout>,
    val effectivePxPerMv: Float,
    val laneSizeMv: Float,
    val totalContentHeightPx: Float,
    val maxVerticalScrollPx: Float,
    val appliedVerticalScrollPx: Float,
    /** False when overflowBehavior == OVERLAP: lanes may draw into each other without being clipped. */
    val clippingEnabled: Boolean,
    /** Absolute Y position leads/grid vertical phase is locked to (baseline of lane 0). */
    val gridOriginYPx: Float,
)

fun computeVerticalLayout(
    p: VerticalLayoutParams,
    layoutSettings: GraphSettings
): VerticalLayoutResult {
    // Merge convenience fields from VerticalLayoutParams with GraphSettings.
    // When GraphSettings is the default and p has non-default convenience fields,
    // use p's fields directly (test-friendly). Otherwise use layoutSettings.
    val effectiveMin = if (layoutSettings == GraphSettings.Default && p.minLaneSizeMv != 0.25f ||
        (p.minLaneSizeMv != 0.25f)) p.minLaneSizeMv else layoutSettings.minLeadSizeMv
    val effectiveMax = if (layoutSettings == GraphSettings.Default && p.maxLaneSizeMv != 2.0f ||
        (p.maxLaneSizeMv != 2.0f)) p.maxLaneSizeMv else layoutSettings.maxLeadSizeMv
    val effectiveOverlap = if (p.overlapFraction != 0.2f) p.overlapFraction
        else layoutSettings.graphOverlapPercent / 100f
    val effectiveMargin = if (p.topBottomMarginMv != 0f) p.topBottomMarginMv
        else layoutSettings.topBottomMarginMv
    val effectiveCollapse = if (p.collapseEdgeLanes) p.collapseEdgeLanes
        else layoutSettings.collapseEdgeLanes
    val effectiveOverflow = p.overflowBehavior ?: layoutSettings.verticalOverflowBehavior
    val effectiveGroupGap = if (p.groupGapMv != 0f) p.groupGapMv
        else layoutSettings.leadGroupGapMv

    val clippingEnabled = effectiveOverflow != VerticalOverflowBehavior.OVERLAP

    // Defensive: ensure min < max regardless of input (handles corrupted/stale settings).
    // If they're equal, widen the range by reducing max slightly so coerceIn behaves predictably.
    val clampedMin = effectiveMin.coerceAtMost(effectiveMax)
    val clampedMax = effectiveMax.coerceAtLeast(effectiveMin + 0.1f)

    if (p.laneCount <= 0 || p.containerHeightPx <= 1.0f) {
        return VerticalLayoutResult(
            lanes = emptyList(),
            effectivePxPerMv = p.basePxPerMv,
            laneSizeMv = clampedMin,
            totalContentHeightPx = 0f,
            maxVerticalScrollPx = 0f,
            appliedVerticalScrollPx = 0f,
            clippingEnabled = clippingEnabled,
            gridOriginYPx = p.containerHeightPx / 2f,
        )
    }

    // Nominal half-band: base 0.5 mV + overlap contribution.
    // This defines the "default" half-band for each lane when no auto-scaling is applied.
    val overlapFraction = effectiveOverlap
    val halfBandMv = 0.5f + overlapFraction

    // Determine base lane size (the "full" half-band / scale unit).
    // In live (capture) mode: always use the configured minimum.
    // In review (auto-adjust) mode: scan all lanes, find max absolute amplitude,
    //   then compute required half-band = maxAbs / halfBandMv (coerced to [min, max]).
    val baseLaneSizeMv = if (p.isLive) {
        clampedMin
    } else {
        val required = (0 until p.laneCount).maxOf { i ->
            (p.laneRanges.getOrNull(i)?.maxAbsMv ?: 0f) / halfBandMv
        }
        required.coerceIn(clampedMin, clampedMax)
    }

    // ── Effective margin ──────────────────────────────────────────────
    // In capture mode: applied as-is (topBottomMarginMv from params).
    // In review mode: collapses to 0 only when collapseEdgeLanes is enabled;
    //   otherwise the configured margin is respected.
    val effectiveMarginMv = if (p.isLive || !effectiveCollapse) effectiveMargin else 0f

    // ── Content height (mV units, excluding margin) ───────────────────
    // Each lane occupies baseLaneSizeMv (its center-to-center unit).
    // Adjacent lanes share the overlap region, so N lanes span:
    //   laneCount + 2*overlapFraction  (in lane-size units)
    // Plus inter-group gaps between groups.
    val numGaps = if (p.groupSizes.isNotEmpty()) (p.groupSizes.size - 1) else 0
    val totalGapMv = numGaps * effectiveGroupGap

    // Total visual extent = 2*margin + 2*visualHalfBand + (n-1)*laneSize, where
    // visualHalfBand = laneSize * (0.5 + overlapFraction); contentMv already embeds
    // that term (baseLaneSizeMv * 2*overlapFraction), so only the margin is added here.
    val naturalContentMv = baseLaneSizeMv * (p.laneCount + 2 * overlapFraction) + totalGapMv
    val naturalTotalHeightMv = naturalContentMv + 2 * effectiveMarginMv
    val naturalTotalHeightPx = naturalTotalHeightMv * p.basePxPerMv


    // ── Scale / lane-size selection ───────────────────────────────────
    var laneSizeMv = baseLaneSizeMv
    var effectivePxPerMv = p.basePxPerMv
    var maxScrollPx = 0f

    // ── Height-constraint-driven layout decision ──────────────────────
    // 1. Content is smaller than minContentHeightPx → scale up (FIT)
    // 2. Content exceeds maxContentHeightPx → overflowBehavior (SCROLL/SCALE/OVERLAP)
    // 3. Content within [min, max] → use base scale unchanged
    // Additionally: content is always scaled to fit within containerHeightPx (hard boundary).

    if (p.maxContentHeightPx > 0f && naturalTotalHeightPx > p.maxContentHeightPx) {
        // ── OVERFLOW: content exceeds max ceiling ─────────────────────
        // Apply the configured overflow behavior.
        // The overflow always targets containerHeightPx as the hard drawing boundary.
        when (layoutSettings.verticalOverflowBehavior) {
            VerticalOverflowBehavior.SCROLL ->
                maxScrollPx = naturalTotalHeightPx - p.containerHeightPx
            VerticalOverflowBehavior.SCALE -> {
                // Zoom out to fit content within the container.
                // overflowRatio = content height / container height (> 1 when overflow).
                // zoomY = 1 / overflowRatio shrinks the effective scale so the content fits.
                // This is a true zoom-out: grid cells, data, clip regions, and ruler all
                // scale together proportionally.
                val overflowRatio = naturalTotalHeightPx / p.containerHeightPx
                val zoomY = if (overflowRatio > 0f) 1f / overflowRatio else 1f
                effectivePxPerMv = p.basePxPerMv * zoomY
            }
            VerticalOverflowBehavior.OVERLAP ->
                laneSizeMv = baseLaneSizeMv * (p.containerHeightPx / (naturalTotalHeightMv * p.basePxPerMv))
        }
    } else if (p.minContentHeightPx > 0f && naturalTotalHeightPx < p.minContentHeightPx) {
        // ── FIT: content is smaller than min target → scale up ────────
        // Uniformly scale lane size so the total visual extent (including margin
        // and half-band padding) fills the container.  The target is the space
        // available between the fixed margins: containerHeightPx - 2*marginPx.
        val fixedMarginPx = effectiveMarginMv * p.basePxPerMv
        val containerContentPx = p.minContentHeightPx - 2 * fixedMarginPx
        val naturalContentPx = naturalTotalHeightPx - 2 * fixedMarginPx
        val scaleUp = if (containerContentPx > 0f && naturalContentPx > 0f) {
            minOf(
                containerContentPx / naturalContentPx,  // reach min target
                (p.containerHeightPx - 2 * fixedMarginPx) / naturalContentPx,  // stay within container
            )
        } else {
            1f
        }
        laneSizeMv = baseLaneSizeMv * scaleUp
    }
    // else: content within [min, max] → keep base scale (no adjustment)

    //Now that we have effective laneSizes and scales
    val contentMv = laneSizeMv * (p.laneCount + 2 * overlapFraction) + totalGapMv
    val totalHeightMv = contentMv + 2 * effectiveMarginMv

    val appliedScroll = p.verticalScrollPx.coerceIn(0f, maxScrollPx)
    val effectiveLaneSizePx = laneSizeMv * effectivePxPerMv
    val marginPx = effectiveMarginMv * effectivePxPerMv

    // ── Build lane baselines ────────────────────────────────────────
    // First lane baseline = margin + half_band from container top.
    // The half-band extends above the baseline to reach the margin edge,
    // and below it toward the next lane (with overlap).
    val laneBaselines = mutableListOf<Float>()
    val halfBandPx = laneSizeMv * (0.5f + overlapFraction) * effectivePxPerMv
    var currentYPx = marginPx + halfBandPx
    laneBaselines.add(currentYPx)

    var groupEndIndex = (if (p.groupSizes.isNotEmpty()) p.groupSizes[0] else p.laneCount) - 1
    var groupBoundaryIndex = 0

    for (i in 1 until p.laneCount) {
        currentYPx += effectiveLaneSizePx

        // Check if we just finished a group and need to inject a gap
        if (i == groupEndIndex + 1 && groupBoundaryIndex < numGaps) {
            currentYPx += layoutSettings.leadGroupGapMv * effectivePxPerMv
            groupBoundaryIndex++
            groupEndIndex += (if (groupBoundaryIndex < p.groupSizes.size) p.groupSizes[groupBoundaryIndex] else 0)
        }

        laneBaselines.add(currentYPx)
    }

    // ── Apply asymmetric edge-lane collapse ─────────────────────────
    // When collapseEdgeLanes is enabled and the margin is 0 (collapsed),
    // if an edge lane's signal doesn't fill its half-band, shrink the
    // outer half-band so it hugs the signal peak.  The inner half-band
    // stays at the nominal position.
    val nominalHalfBand = laneSizeMv * (0.5f + overlapFraction)

    val lanes = laneBaselines.mapIndexed { idx, baselinePx ->
        val scrolled = baselinePx - appliedScroll

        // Default: symmetric half-band (same top and bottom from baseline).
        var halfBandTopMv = nominalHalfBand
        var halfBandBottomMv = nominalHalfBand

        if (layoutSettings.collapseEdgeLanes && effectiveMarginMv <= 0f) {
            val maxAbs = p.laneRanges.getOrNull(idx)?.maxAbsMv ?: 0f
            // Only collapse if we have data and signal is smaller than half-band.
            if (maxAbs > 0f && maxAbs < nominalHalfBand) {
                if (idx == 0) {
                    // First lane: shrink top (outer) half-band.
                    // Outer half-band = signal max (the top of the data).
                    // Inner half-band stays at outerHalf.
                    halfBandTopMv = maxAbs
                } else if (idx == p.laneCount - 1) {
                    // Last lane: shrink bottom (outer) half-band.
                    halfBandBottomMv = maxAbs
                }
            }
        }

        LaneLayout(
            baselineYPx = scrolled,
            clipTopYPx = scrolled - halfBandTopMv * effectivePxPerMv,
            clipBottomYPx = scrolled + halfBandBottomMv * effectivePxPerMv,
            halfBandMv = nominalHalfBand,
            outerHalfBandMv = if (idx == 0) halfBandTopMv else halfBandBottomMv,
        )
    }

    return VerticalLayoutResult(
        lanes = lanes,
        effectivePxPerMv = effectivePxPerMv,
        laneSizeMv = laneSizeMv,
        totalContentHeightPx = totalHeightMv * effectivePxPerMv,
        maxVerticalScrollPx = maxScrollPx,
        appliedVerticalScrollPx = appliedScroll,
        clippingEnabled = clippingEnabled,
        gridOriginYPx = laneBaselines[0] - appliedScroll,
    )
}
