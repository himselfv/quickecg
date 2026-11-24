package quickecg.ui.color

import androidx.compose.ui.graphics.Color

/**
 * A color scheme assigns a distinct [Color] to each ECG lead (I, II, III, aVR, aVL, aVF).
 *
 * Colors are bound to lead names, not to display positions — the same lead always gets the same
 * color regardless of which display mode is active or the order in which leads appear on screen.
 */
sealed interface LeadColorScheme {
    val id: String
    val displayName: String

    /** Return the color assigned to the lead identified by [leadName] ("I", "II", "III", "aVR", "aVL", "aVF"). */
    fun colorForLead(leadName: String): Color
}

/**
 * Map [displayMode] and the list of lead names in that order to the corresponding colors from the scheme.
 *
 * @return A list of colors, one per displayed lead position.
 */
fun LeadColorScheme.colorsForDisplay(
    displayMode: quickecg.data.SixLeadDisplayMode,
): List<Color> {
    val leadNames = when (displayMode) {
        quickecg.data.SixLeadDisplayMode.TWO_LEAD -> listOf("I", "II")
        quickecg.data.SixLeadDisplayMode.SIX_STANDARD -> listOf("I", "II", "III", "aVR", "aVL", "aVF")
        quickecg.data.SixLeadDisplayMode.SIX_ANATOMICAL -> listOf("aVL", "I", "II", "aVF", "III", "aVR")
    }
    return leadNames.map { colorForLead(it) }
}

/**
 * Apply a color scheme to a list of leads that are already ordered by display mode.
 * Returns a new list with [LeadData.color] populated from the scheme.
 */
fun LeadColorScheme.applyToLeads(
    leads: List<quickecg.ui.components.LeadData>,
    displayMode: quickecg.data.SixLeadDisplayMode,
): List<quickecg.ui.components.LeadData> {
    val colors = colorsForDisplay(displayMode)
    return leads.mapIndexed { idx, lead ->
        if (idx < colors.size && lead.color == null) {
            lead.copy(color = colors[idx])
        } else {
            lead
        }
    }
}

// ── Predefined schemes ──────────────────────────────────────────────────────

/** Default (vibrant) scheme — colours evenly spaced on the hue wheel. */
private object DefaultScheme : LeadColorScheme {
    override val id: String = "default"
    override val displayName: String = "Vibrant (default)"

    private val palette = mapOf(
        "I"   to Color(0xFFE53935),  // red
        "II"  to Color(0xFF1E88E5),  // blue
        "III" to Color(0xFF43A047),  // green
        "aVR" to Color(0xFF8E24AA),  // purple
        "aVL" to Color(0xFFFFB300),  // amber
        "aVF" to Color(0xFF00ACC1),  // teal
    )

    override fun colorForLead(leadName: String): Color = palette[leadName] ?: Color.Unspecified
}

/** All leads drawn in black. */
object AllBlackScheme : LeadColorScheme {
    override val id: String = "all_black"
    override val displayName: String = "All black"
    override fun colorForLead(leadName: String): Color = Color.Black
}

/** Match standard electrode colors as much as you can. */
private object ElectrodeColorsScheme : LeadColorScheme {
    override val id: String = "electrode"
    override val displayName: String = "Electrode colors"

    private val palette = mapOf(
        "I"   to Color.Black, // standard black for I
        "II"  to Color.Red, // standard red for II
        "III" to Color(0xFF43A047),  // standard green for RL where III points
        "aVR" to Color(0xFFAAAAAA),  // aVR points to RA; electrode is white, approximate
        "aVL" to Color(0xFF00ACC1),  // avL points above I; arbitrary distinct color
        "aVF" to Color(0xFFFFB300),  // orange, between II and III
    )

    override fun colorForLead(leadName: String): Color = palette[leadName] ?: Color.Unspecified
}

/** Shades of blue, from dark to light (I → aVF). */
object BlueShadesScheme : LeadColorScheme {
    override val id: String = "blue_shades"
    override val displayName: String = "Blue shades"

    private val palette = mapOf(
        "I"   to Color(0xFF0D47A1),  // darkest
        "II"  to Color(0xFF1565C0),
        "III" to Color(0xFF1976D2),
        "aVR" to Color(0xFF1E88E5),
        "aVL" to Color(0xFF42A5F5),
        "aVF" to Color(0xFF64B5F6),  // lightest
    )

    override fun colorForLead(leadName: String): Color = palette[leadName] ?: Color.Unspecified
}

/** Shades of red, from dark to light (I → aVF). */
object RedShadesScheme : LeadColorScheme {
    override val id: String = "red_shades"
    override val displayName: String = "Red shades"

    private val palette = mapOf(
        "I"   to Color(0xFFB71C1C),  // darkest
        "II"  to Color(0xFFC62828),
        "III" to Color(0xFFD32F2F),
        "aVR" to Color(0xFFE53935),
        "aVL" to Color(0xFFEF5350),
        "aVF" to Color(0xFFFF5252),  // lightest
    )

    override fun colorForLead(leadName: String): Color = palette[leadName] ?: Color.Unspecified
}

/** Shades of gray, from dark to light (I → aVF). */
object GrayShadesScheme : LeadColorScheme {
    override val id: String = "gray_shades"
    override val displayName: String = "Gray shades"

    private val palette = mapOf(
        "I"   to Color(0xFF212121),  // darkest
        "II"  to Color(0xFF424242),
        "III" to Color(0xFF616161),
        "aVR" to Color(0xFF757575),
        "aVL" to Color(0xFF9E9E9E),
        "aVF" to Color(0xFFBDBDBD),  // lightest
    )

    override fun colorForLead(leadName: String): Color = palette[leadName] ?: Color.Unspecified
}

/** All available colour schemes, in display order. */
val allSchemes: List<LeadColorScheme> = listOf(
    DefaultScheme,
    AllBlackScheme,
    ElectrodeColorsScheme,
    BlueShadesScheme,
    RedShadesScheme,
    GrayShadesScheme,
)

/** Look up a scheme by [id]. */
fun findById(id: String): LeadColorScheme =
    allSchemes.find { it.id == id } ?: DefaultScheme

/**
 * Auto-generate a distinct color for the given lead index.
 * Uses evenly-spaced hues for a vibrant, distinguishable palette.
 */
fun autoLeadColor(index: Int, count: Int): Color {
    val hue = (index * 360f / count) % 360f
    return Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.85f, 0.95f)))
}
