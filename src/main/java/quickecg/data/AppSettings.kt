package quickecg.data

/**
 * Context for which set of denoise/layout/display settings is active.
 *
 * Different contexts may need different filter settings:
 * - capture: real-time preview while recording (may prefer faster/less aggressive processing)
 * - review: post-capture analysis (may prefer more aggressive denoising for detailed inspection)
 * - print: PDF / hard-copy export (may prefer clinical-standard settings)
 */
enum class FilterContext {
    CAPTURE,
    REVIEW,
    PRINT,
}

enum class VerticalOverflowBehavior { SCROLL, SCALE, OVERLAP }


/**
 * How to display 6-lead (I, II, III, aVR, aVL, aVF) data derived from the two raw channels (I, II).
 * - TWO_LEAD: show only leads I and II (legacy, default).
 * - SIX_STANDARD: standard ECG order with a gap between the primary and augmented groups.
 *   Layout: I, II, III, (gap), aVR, aVL, aVF.
 * - SIX_ANATOMICAL: anatomical order (top-to-bottom electrical flow).
 *   Layout: aVL, I, II, aVF, III, aVR.
 */
enum class SixLeadDisplayMode { TWO_LEAD, SIX_STANDARD, SIX_ANATOMICAL }

val SixLeadDisplayMode.shortLabel: String
    get() = when (this) {
        SixLeadDisplayMode.TWO_LEAD -> "Two native (I and II)"
        SixLeadDisplayMode.SIX_STANDARD -> "Six Standard"
        SixLeadDisplayMode.SIX_ANATOMICAL -> "Six Anatomical"
    }

val SixLeadDisplayMode.fullLabel: String
    get() = when (this) {
        SixLeadDisplayMode.TWO_LEAD -> "Two native (I and II)"
        SixLeadDisplayMode.SIX_STANDARD -> "Six Standard (I, II, III, aVR, aVL, aVF)"
        SixLeadDisplayMode.SIX_ANATOMICAL -> "Six Anatomical (aVL, I, II, aVF, III, aVR)"
    }

fun sixLeadDisplayModeShortLabels(): List<Pair<SixLeadDisplayMode, String>> {
    return SixLeadDisplayMode.entries.map { it to it.shortLabel }
}

fun sixLeadDisplayModeFullLabels(): List<Pair<SixLeadDisplayMode, String>> {
    return SixLeadDisplayMode.entries.map { it to it.fullLabel }
}

/** Lead name for the given index in the given display mode.
 *  Could be moved to rendering, potentially, but has to remain shared for all rendering types */
fun getLeadName(leadIdx: Int, displayMode: SixLeadDisplayMode): String {
    return when (displayMode) {
        SixLeadDisplayMode.TWO_LEAD -> when (leadIdx) {
            0 -> "I"
            1 -> "II"
            else -> ""
        }
        SixLeadDisplayMode.SIX_STANDARD -> when (leadIdx) {
            0 -> "I"
            1 -> "II"
            2 -> "III"
            3 -> "aVR"
            4 -> "aVL"
            5 -> "aVF"
            else -> ""
        }
        SixLeadDisplayMode.SIX_ANATOMICAL -> when (leadIdx) {
            0 -> "aVL"
            1 -> "I"
            2 -> "II"
            3 -> "aVF"
            4 -> "III"
            5 -> "aVR"
            else -> ""
        }
    }
}

/**
 * Application-wide display and configuration defaults.
 *
 * Filter/denoise, graph scale/layout, and display settings are managed per-context
 * (capture, review, print) via [SettingsRepository] and are NOT stored here directly.
 * This class holds only the fallback default values and non-contextual config.
 *
 * @param displayDefaults Default display settings used as the baseline for every context.
 *   When a context has no saved settings yet, the context-aware getter falls back here.
 * @param filterDefaults Default filter settings used as the baseline for every context.
 *   When a context has no saved settings yet, the context-aware getter falls back here.
 */
data class AppSettings(
    // ── Capture / recording config ────────────────────────────────────
    val recordingDurationSeconds: Int = 20,
    val captureMode: String = "DUAL_LEAD_300HZ",
    val waitForElectrodes: Boolean = true,
    val abortOnElectrodeRemoval: Boolean = true,
    val gracePeriodSeconds: Int = 6,
) {}
