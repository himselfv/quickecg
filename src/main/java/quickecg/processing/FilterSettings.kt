package quickecg.processing

/** Which denoising stage to apply (after median baseline wander removal). */
enum class DenoiseType {
    /** No denoising beyond median baseline wander removal. */
    NONE,
    /** DWT wavelet thresholding denoising. */
    DWT,
    /** First-order RC band-pass filter. */
    RC,
    /** Butterworth band-pass filter (maximally-flat). */
    BUTTERWORTH,
    /** Chebyshev Type I band-pass filter (0.5 dB ripple). */
    CHEBYSHEV,
}

/**
 * Complete set of signal-processing (detrend/denoise/display) settings for one context.
 *
 * Bundles denoise configuration together with the display parameters that
 * control waveform appearance, so they can be swapped as a single unit
 * when switching between contexts (capture, review, print, …).
 *
 * @param medianFilterEnabled Whether baseline wander removal is active (detrend checkbox)
 * @param denoiseEnabled Overall denoise stage on/off
 * @param denoiseType Which denoising algorithm to use
 * @param dwtConfig DWT configuration; used when [denoiseType] is DWT
 * @param bandPassConfig Band-pass configuration; used when [denoiseType] is RC, Butterworth, or Chebyshev
 */
data class FilterSettings(
    val medianFilterEnabled: Boolean = true,
    val denoiseType: DenoiseType = DenoiseType.BUTTERWORTH,
    val dwtConfig: DwtConfig? = DwtConfig(),
    val bandPassConfig: BandPassConfig = BandPassConfig(),
) {
    companion object {
        val DefaultCapture = FilterSettings(
            medianFilterEnabled = true,
            denoiseType = DenoiseType.NONE,
            dwtConfig = DwtConfig(),
            bandPassConfig = buildBandPassConfig(
                0.5f,
                20f,
                true,
                4,
            ),
        )
        var DefaultReview = FilterSettings(
            medianFilterEnabled = true,
            denoiseType = DenoiseType.BUTTERWORTH,
            dwtConfig = DwtConfig(),
            bandPassConfig = DefaultCapture.bandPassConfig,
        )
        var DefaultPrint = FilterSettings(
            medianFilterEnabled = true,
            denoiseType = DenoiseType.NONE,
            dwtConfig = null,
            bandPassConfig = BandPassConfig(),
        )
    }
}
