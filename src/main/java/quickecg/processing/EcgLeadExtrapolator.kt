package quickecg.processing

import quickecg.data.SixLeadDisplayMode
import quickecg.ui.components.LeadData

/**
 * Holds the four derived ECG leads computed from I and II.
 *
 * @param leadIII Lead III = II - I
 * @param aVR aVR = -(I + II) / 2
 * @param aVL aVL = I - II / 2
 * @param aVF aVF = II - I / 2
 */
private data class DerivedLeads(
    val leadIII: Any,
    val aVR: Any,
    val aVL: Any,
    val aVF: Any,
)

/**
 * Computes the remaining ECG leads (III, aVR, aVL, aVF) from leads I and II.
 *
 * Einthoven's law: Lead III = Lead II - Lead I
 * Goldberger's augmented leads:
 *   aVR = -(I + II) / 2
 *   aVL = I - II / 2
 *   aVF = II - I / 2
 *
 * The output sample type matches the input type: FloatArray in → FloatArray out,
 * List<Short> in → List<Short> out. This keeps downstream caching consistent.
 *
 * @param leadI Denoised samples for lead I (FloatArray or List<Short>)
 * @param leadII Denoised samples for lead II (FloatArray or List<Short>)
 * @param displayMode Which display mode determines the ordering and set of leads
 * @return List of LeadData entries in display order
 */
fun extrapolateLeads(
    leadI: Any,
    leadII: Any,
    displayMode: SixLeadDisplayMode,
): List<LeadData> {
    val (iSamples: Any, iiSamples: Any, derived: DerivedLeads) = when {
        leadI is FloatArray && leadII is FloatArray -> {
            val n = leadI.size
            val leadIII = FloatArray(n)
            val aVR = FloatArray(n)
            val aVL = FloatArray(n)
            val aVF = FloatArray(n)
            for (k in 0 until n) {
                val iVal = leadI[k]
                val iiVal = leadII[k]
                leadIII[k] = iiVal - iVal
                aVR[k] = -(iVal + iiVal) / 2f
                aVL[k] = iVal - iiVal / 2f
                aVF[k] = iiVal - iVal / 2f
            }
            Triple(leadI, leadII, DerivedLeads(leadIII, aVR, aVL, aVF))
        }
        leadI is List<*> && leadII is List<*> -> {
            val iList = leadI as List<Short>
            val iiList = leadII as List<Short>
            val n = iList.size
            val iF = FloatArray(n) { idx -> iList[idx].toFloat() }
            val iiF = FloatArray(n) { idx -> iiList[idx].toFloat() }
            val leadIII = ShortArray(n)
            val aVR = ShortArray(n)
            val aVL = ShortArray(n)
            val aVF = ShortArray(n)
            for (k in 0 until n) {
                val iVal = iF[k]
                val iiVal = iiF[k]
                leadIII[k] = (iiVal - iVal).toInt().toShort()
                aVR[k] = (-(iVal + iiVal) / 2f).toInt().toShort()
                aVL[k] = (iVal - iiVal / 2f).toInt().toShort()
                aVF[k] = (iiVal - iVal / 2f).toInt().toShort()
            }
            Triple(iList, iiList, DerivedLeads(leadIII.toList(), aVR.toList(), aVL.toList(), aVF.toList()))
        }
        else -> throw IllegalArgumentException("Lead samples must be FloatArray or List<Short>")
    }

    return buildList {
        when (displayMode) {
            SixLeadDisplayMode.TWO_LEAD -> {
                add(LeadData(samples = iSamples))  // Lead I (channel A)
                add(LeadData(samples = iiSamples)) // Lead II (channel B)
            }
            SixLeadDisplayMode.SIX_STANDARD -> {
                add(LeadData(samples = iSamples))  // I
                add(LeadData(samples = iiSamples)) // II
                add(LeadData(samples = derived.leadIII))       // III
                add(LeadData(samples = derived.aVR))           // aVR
                add(LeadData(samples = derived.aVL))           // aVL
                add(LeadData(samples = derived.aVF))           // aVF
            }
            SixLeadDisplayMode.SIX_ANATOMICAL -> {
                add(LeadData(samples = derived.aVL))           // aVL
                add(LeadData(samples = iSamples))  // I
                add(LeadData(samples = iiSamples)) // II
                add(LeadData(samples = derived.aVF))           // aVF
                add(LeadData(samples = derived.leadIII))       // III
                add(LeadData(samples = derived.aVR))           // aVR
            }
        }
    }
}
