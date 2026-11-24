# Vertical Layout Specification

- Layout and drawing are performed on one or more layout blocks/canvases. The control has exactly one canvas. When printing to multiple pages, there may be multiple canvases.
- Vertical and horizontal scales are always shared across all canvases.
- The grid and time ruler are shared across the entire canvas and repeat on each canvas.

The canvas has, among other things, a minimum and maximum height.
A control with fixed height: min == max. A control with flexible height: min == 0, max == +inf (or a very large value).

The control has a **recording mode** and a **viewing mode**. In recording mode:
- Height auto-scaling to data range is disabled.
- Horizontal scaling and pinch-to-zoom are disabled. Only the newest data segment is shown.
- Vertical scrolling works as needed depending on the scaling mode.
  Perhaps instead of "recording mode" we just need three settings: "[x] horizontal scroll", "[x] horizontal zoom", "[x] auto-fit to data".

## I. Overall scheme

1. Leads are laid out top-to-bottom according to their set and layout scheme (example schemes: 2-lead, 6-lead standard, 6-lead anatomical). Each is drawn from its own baseline.
2. Electrodes may be laid out sequentially or split into groups using an additional gap.

## II. Lead sizing

By default, all sizes are specified in "minimum lead size". Half of this value is allocated on each side of the baseline. In recording mode, these values do not change.

In viewing/printing mode, when data is loaded, the control analyses the value range in each lead and selects a lead size such that the maximum and minimum values fit within ±(½ + allowable_overlap%) of that size, but not exceeding "maximum lead size".

Then, the largest of these sizes — capped at "lead size in mV, maximum" — is used in the layout instead of the initial "lead size". In other words, if one lead has data exceeding [±1 mV + 10%] from the baseline, all leads are expanded to the necessary size, within [±2.5 mV + 10%].

## III. Allowable overlap

1. When drawing a lead, it gets an additional ±allowable_overlap% of its own size on regions where other controls' graphs may intersect. Thus, each lead's graph must be clipped vertically to ±(½ + allowable_overlap%) × lead_size around the baseline.

## IV. Lead placement

1. The baseline of the next lead is offset from the previous one by half the previous lead's size plus half its own size.
2. When split into groups, the first lead of a group is additionally offset by the inter-group gap (if the new group is not the first).
3. The top lead is offset from the top by a specified margin. Below the bottom lead, space is allocated for a specified distance to the bottom of the control.
4. In recording mode, top and bottom margins are always applied. In viewing mode, these margins are automatically reduced if not needed to display the top (respectively, bottom) lead's data.
5. If `collapseEdgeLanes` is enabled and data allows, the top half of the top lead and/or the bottom half of the bottom lead are additionally reduced.

## V. Canvas height adjustment

1. A minimum and maximum height are set for the control / individual canvas.
   - If the control size is fixed externally, min == max.
   - If the control can shrink and grow, its shrink and grow limits are passed via these parameters.
2. After all leads are laid out:
   - If the resulting height is less than the minimum, the control increases the computed "lead size" to divide all available space among the leads.
   - If the height is between min and max, it is kept as-is. The control adjusts its own size to match the resulting height.
3. If the height exceeds the maximum, the configured "overflow behaviour" is applied:
   3.1. **Scrolling**: The control allows vertical scrolling, preserving computed lead sizes. During printing, "scrolling" simply means increasing the occupied space to what is needed.
   3.2. **Scaling**: The control selects a vertical scale so all leads fit within the maximum height.
   3.3. **Overlapping**: The control does not change the vertical scale, but reduces an internal temporary "lead size" parameter so all leads fit on screen (shifting them). It also lifts the clip constraint for the allowable_overlap% overlap.

## VI. PDF printing

When printing to PDF, data output is done block by block, then page by page. All blocks have a fixed horizontal scale set externally. Each block occupies the full page width and displays a data segment that fits within that width given the scale. Blocks display sequential data segments one after another.

The vertical grid in each block has a height of min = ½ page height (configurable), max = 1.0 page height. The vertical grid algorithm runs once for all available data, and the resulting grid repeats from block to block. Thus, the actual height of each block is known immediately. A printed page fits as many blocks as can be placed entirely.
