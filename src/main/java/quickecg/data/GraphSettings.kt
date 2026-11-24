package quickecg.data

/**
 * Unified scale and layout settings.
 *
 * Bundles waveform scale, lead vertical layout, and overflow behavior into a single
 * data class so they can be swapped as one unit when switching contexts (capture,
 * review, print, …).
 *
 * @param mmPerSecond Paper speed for waveform display (mm/s: 25 or 50)
 * @param mmPerMv Sensitivity for waveform display (mV: 10 is standard)
 * @param minLeadSizeMv Minimum lead amplitude scaling in mV
 * @param maxLeadSizeMv Maximum lead amplitude scaling in mV
 * @param graphOverlapPercent Overlap between adjacent lead lanes as a fraction (0–50%)
 * @param leadGroupGapMv Vertical gap between lead groups (e.g. primary vs augmented)
 * @param topBottomMarginMv Fixed vertical margin (top and bottom) in mV
 * @param collapseEdgeLanes When true and margin is 0, edge lanes may shrink asymmetrically
 * @param verticalOverflowBehavior How to behave when leads don't fit the available height
 */
data class GraphSettings(
    val mmPerSecond: Float = 25f,
    val mmPerMv: Float = 10f,
    val minLeadSizeMv: Float = 2f,
    val maxLeadSizeMv: Float = 5f,
    val graphOverlapPercent: Float = 10f,
    val leadGroupGapMv: Float = 0.1f,
    val topBottomMarginMv: Float = 0f,
    val collapseEdgeLanes: Boolean = false,
    val verticalOverflowBehavior: VerticalOverflowBehavior = VerticalOverflowBehavior.SCALE,
) {
    companion object {
        val Default = GraphSettings()
    }
}

/**
 * Graph display visibility toggles and related settings.
 *
 * Like [FilterSettings] and [GraphSettings], these settings are managed per-context
 * (capture, review, print) via [SettingsRepository.getDisplaySettings] /
 * [SettingsRepository.saveDisplaySettings] so each usage scenario can have its own
 * set of visibility and color preferences.
 *
 * @param showEcgGrid Whether to draw the standard ECG grid
 * @param showTimeRuler Whether to draw the time ruler at the bottom
 * @param showAmplitudeRuler Whether to draw the amplitude ruler
 * @param showLeadNames Whether to display lead name labels on the left side
 * @param showSignalStats Whether to show signal quality statistics
 * @param selectedLeadColorSchemeId ID of the currently selected lead color scheme
 * @param sixLeadDisplayMode How to display 6-lead data (Two Lead, Six Standard, Six Anatomical)
 */
data class DisplaySettings(
    val showEcgGrid: Boolean = true,
    val showTimeRuler: Boolean = true,
    val showAmplitudeRuler: Boolean = true,
    val showLeadNames: Boolean = true,
    val showSignalStats: Boolean = false,
    val selectedLeadColorSchemeId: String = "default",
    val sixLeadDisplayMode: SixLeadDisplayMode = SixLeadDisplayMode.TWO_LEAD,
) {
    companion object {
        val Default = DisplaySettings()
    }
}
