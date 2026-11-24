package quickecg.data

/**
 * Page layout settings for PDF export.
 *
 * @param pageWidthPts Page width in PDF points (1 pt = 1/72 inch). Default: 842f (A4 landscape).
 * @param pageHeightPts Page height in PDF points. Default: 595f (A4 landscape).
 * @param marginPts Graph area margin around the page edges, in points. Used internally by
 *   [quickecg.data.PrintLayoutEngine] but not exposed in the UI. Default: 20f.
 * @param headerHeightPts Height reserved for the print header text, in points. Default: 12f.
 */
data class PrintSettings(
    val pageWidthPts: Float = 842f,
    val pageHeightPts: Float = 595f,
    val marginPts: Float = 20f,
    val headerHeightPts: Float = 12f,
) {
    companion object {
        val Default = PrintSettings()
    }
}

fun milsToPts(mils: Float): Float {
    return mils / (1000.0f / 72.0f)
}
