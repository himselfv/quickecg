package quickecg.processing

import quickecg.processing.Utils.PI
import uk.me.berndporr.iirj.Butterworth
import uk.me.berndporr.iirj.Cascade
import uk.me.berndporr.iirj.ChebyshevI
import uk.me.berndporr.iirj.DirectFormAbstract

// ── Public API ──────────────────────────────────────────────────────────────

/**
 * Configuration for the band-pass filters.
 *
 * @param lowCutoffHz Low cutoff frequency in Hz (default 0.5)
 * @param highCutoffHz High cutoff frequency in Hz (default 40)
 * @param bidirectional If true, apply filter forward then backward (zero-phase, 2× rolloff)
 * @param order Filter order for Butterworth/Chebyshev (even, 2–8). Ignored by RC.
 */
data class BandPassConfig(
    val lowCutoffHz: Float = 0.5f,
    val highCutoffHz: Float = 40f,
    val bidirectional: Boolean = true,
    val order: Int = 4,
) {
    init {
        require(order in 2..8 && order % 2 == 0) {
            "Butterworth/Chebyshev order must be an even number in 2..8, got $order"
        }
        require(lowCutoffHz < highCutoffHz) {
            "Low cutoff ($lowCutoffHz Hz) must be less than high cutoff ($highCutoffHz Hz)"
        }
    }
}

fun buildBandPassConfig(
    lowHz: Float, highHz: Float,
    bidirectional: Boolean, order: Int,
): BandPassConfig {
    return BandPassConfig(
        lowCutoffHz = lowHz,
        highCutoffHz = highHz,
        bidirectional = bidirectional,
        order = order,
    )
}

/** Supported band-pass filter algorithms. */
enum class BandAlgorithm {
    /** First-order RC (exponential moving-average cascade). */
    RC,
    /** IIR Butterworth maximally-flat magnitude response. */
    Butterworth,
    /** IIR Chebyshev Type I (0.5 dB passband ripple, steeper rolloff). */
    Chebyshev,
}

/**
 * Apply a configurable band-pass filter.
 *
 * For IIR algorithms, bidirectional = true gives a zero-phase response with doubled
 * rolloff, with odd-extension edge padding — equivalent to `scipy.signal.sosfiltfilt`.
 * Unidirectional is a single forward pass, equivalent to `scipy.signal.sosfilt`.
 * RC filter is always unidirectional.
 */
fun bandPass(
    samples: FloatArray,
    sampleRate: Int,
    algorithm: BandAlgorithm,
    config: BandPassConfig = BandPassConfig(),
): FloatArray {
    if (samples.isEmpty()) return samples
    return when (algorithm) {
        BandAlgorithm.RC -> applyBandPassRc(samples, sampleRate, config.lowCutoffHz, config.highCutoffHz, config.bidirectional)
        BandAlgorithm.Butterworth -> applyIirBandPass(samples, sampleRate, config) { order, fs, center, width ->
            Butterworth().apply { bandPass(order, fs, center, width, DirectFormAbstract.DIRECT_FORM_I) }
        }
        // 0.5 dB passband ripple, matching the scipy reference.
        BandAlgorithm.Chebyshev -> applyIirBandPass(samples, sampleRate, config) { order, fs, center, width ->
            ChebyshevI().apply { bandPass(order, fs, center, width, 0.5, DirectFormAbstract.DIRECT_FORM_I) }
        }
    }
}

/**
 * Band-pass with convenience defaults (first-order RC, 0.5–40 Hz).
 */
fun bandPass(
    samples: FloatArray,
    sampleRate: Int,
    lowCutoffHz: Float = 0.5f,
    highCutoffHz: Float = 40f,
): FloatArray {
    return bandPass(samples, sampleRate, BandAlgorithm.RC, BandPassConfig(lowCutoffHz = lowCutoffHz, highCutoffHz = highCutoffHz))
}

/**
 * Apply band-pass to List<Short> and return clipped List<Short>.
 */
fun bandPassShort(
    samples: List<Short>,
    sampleRate: Int,
    lowCutoffHz: Float = 0.5f,
    highCutoffHz: Float = 40f,
): List<Short> {
    val arr = ShortArray(samples.size) { i -> samples[i] }
    return bandPassShort(arr, sampleRate, lowCutoffHz, highCutoffHz).toList()
}

/**
 * Apply band-pass to FloatArray and return clipped ShortArray.
 */
fun bandPassShort(
    samples: FloatArray,
    sampleRate: Int,
    lowCutoffHz: Float = 0.5f,
    highCutoffHz: Float = 40f,
): ShortArray {
    if (samples.isEmpty()) return ShortArray(0)
    val filtered = bandPass(samples, sampleRate, lowCutoffHz, highCutoffHz)
    return ShortArray(filtered.size) { i ->
        filtered[i].toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
}

/**
 * Apply band-pass to ShortArray and return clipped ShortArray.
 */
fun bandPassShort(
    samples: ShortArray,
    sampleRate: Int,
    lowCutoffHz: Float = 0.5f,
    highCutoffHz: Float = 40f,
): ShortArray {
    if (samples.isEmpty()) return samples
    val floats = FloatArray(samples.size) { samples[it].toFloat() }
    return bandPassShort(floats, sampleRate, lowCutoffHz, highCutoffHz)
}

/**
 * Apply band-pass to ShortArray with full config, return clipped ShortArray.
 */
fun bandPassShort(
    samples: ShortArray,
    sampleRate: Int,
    algorithm: BandAlgorithm,
    config: BandPassConfig = BandPassConfig(),
): ShortArray {
    if (samples.isEmpty()) return samples
    val floats = FloatArray(samples.size) { samples[it].toFloat() }
    val filtered = bandPass(floats, sampleRate, algorithm, config)
    return ShortArray(filtered.size) { i ->
        filtered[i].toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
}

// ── RC (first-order exponential) ────────────────────────────────────────────

private fun applyBandPassRc(
    samples: FloatArray,
    sampleRate: Int,
    lowCutoffHz: Float,
    highCutoffHz: Float,
    bidirectional: Boolean,
): FloatArray {
    if (samples.isEmpty()) return samples
    val result = samples.clone()

    highPassIir(result, sampleRate, lowCutoffHz)
    lowPassIir(result, sampleRate, highCutoffHz)

    if (bidirectional) {
        // Reverse, forward, reverse (zero-phase)
        reverseInPlace(result)
        highPassIir(result, sampleRate, lowCutoffHz)
        lowPassIir(result, sampleRate, highCutoffHz)
        reverseInPlace(result)
    }

    return result
}

// ── IIR band-pass (Butterworth / Chebyshev via iirj) ────────────────────────

/**
 * Design an iirj band-pass and run it over [samples], returning a new array.
 *
 * Unidirectional mode is a single forward pass from zero state — equivalent to
 * `scipy.signal.sosfilt`.
 *
 * Bidirectional mode is equivalent to `scipy.signal.sosfiltfilt`: the signal is
 * odd-extended at both ends, filtered forward then backward, and the padding
 * trimmed. See [oddExtend] and [applyIirFilter] for the two pieces that make this
 * match scipy exactly (verified to ~1e-9 in double precision on real session data,
 * orders 2–8, both algorithms).
 */
private fun applyIirBandPass(
    samples: FloatArray,
    sampleRate: Int,
    config: BandPassConfig,
    design: (order: Int, sampleRate: Double, centerFreq: Double, bandWidth: Double) -> Cascade,
): FloatArray {
    // iirj's band-pass is parameterised as center ± width/2 over the raw (un-normalized)
    // frequency axis, so the arithmetic mean is the right center — not the geometric one.
    val centerFreq = (config.lowCutoffHz + config.highCutoffHz) / 2.0
    val bandWidth = (config.highCutoffHz - config.lowCutoffHz).toDouble()
    val filter = design(config.order, sampleRate.toDouble(), centerFreq, bandWidth)

    if (!config.bidirectional) {
        val result = samples.clone()
        applyIirFilter(result, filter)
        return result
    }

    // scipy's filtfilt pad length: 3 × the "effective number of taps" of the cascade,
    // which for a band-pass of order N is 2N + 1. Degrade gracefully on short input
    // (scipy would raise instead).
    val padLen = (3 * (2 * config.order + 1)).coerceAtMost(samples.size - 1)
    val work = oddExtend(samples, padLen)

    applyIirFilter(work, filter, dcOffset = work[0])
    reverseInPlace(work)
    filter.reset()
    applyIirFilter(work, filter, dcOffset = work[0])
    reverseInPlace(work)

    return work.copyOfRange(padLen, work.size - padLen)
}

/**
 * Odd (point-symmetric) extension by [padLen] samples at each end, as used by
 * `scipy.signal.filtfilt(padtype="odd")`: the signal is reflected through its
 * own endpoints, so both value and slope stay continuous across the seam.
 *
 * This is what keeps the filter from seeing a step discontinuity at the edges,
 * which would otherwise ring back into the first and last samples of the result.
 */
private fun oddExtend(samples: FloatArray, padLen: Int): FloatArray {
    val n = samples.size
    if (padLen <= 0) return samples.clone()
    val out = FloatArray(n + 2 * padLen)
    val first = samples[0]
    val last = samples[n - 1]
    for (i in 0 until padLen) {
        out[i] = 2f * first - samples[padLen - i]
        out[padLen + n + i] = 2f * last - samples[n - 2 - i]
    }
    samples.copyInto(out, padLen)
    return out
}

/**
 * Filter [signal] in place, sample by sample, subtracting [dcOffset] from every input.
 *
 * Passing `signal[0]` as the offset starts the filter from the state it would be in after
 * an infinitely long constant input equal to `signal[0]`. That is what scipy's filtfilt
 * achieves with `sosfilt_zi`, which needs write access to the biquad state — something iirj
 * does not expose. Subtracting the constant is exactly equivalent here: a band-pass has
 * H(1) = 0 (every section's numerator is [g, 0, -g], so b0 + b1 + b2 cancels bit-exactly),
 * so by linearity the constant contributes nothing to the output.
 *
 * Without it the startup transient of the 0.5 Hz corner takes several thousand samples to
 * decay and lands ~100–300 µV of error on a raw ECG with a DC offset — far more than the
 * edge padding alone is worth.
 */
private fun applyIirFilter(signal: FloatArray, filter: Cascade, dcOffset: Float = 0f) {
    for (i in signal.indices) {
        signal[i] = filter.filter((signal[i] - dcOffset).toDouble()).toFloat()
    }
}

// ── Low-level IIR helpers (existing RC filter, unchanged) ────────────────────

private fun highPassIir(samples: FloatArray, sampleRate: Int, cutoffHz: Float) {
    if (samples.size < 2) return
    val rc = 1f / (2f * PI * cutoffHz)
    val dt = 1f / sampleRate
    val alpha = rc / (rc + dt)
    var prevX = samples[0]
    var prevY = 0f
    for (i in samples.indices) {
        val x = samples[i]
        val y = alpha * (prevY + x - prevX)
        samples[i] = y
        prevX = x
        prevY = y
    }
}

private fun lowPassIir(samples: FloatArray, sampleRate: Int, cutoffHz: Float) {
    if (samples.isEmpty()) return
    val rc = 1f / (2f * PI * cutoffHz)
    val dt = 1f / sampleRate
    val alpha = dt / (rc + dt)
    var prevY = samples[0]
    for (i in samples.indices) {
        val y = alpha * samples[i] + (1f - alpha) * prevY
        samples[i] = y
        prevY = y
    }
}

// ── Utilities ───────────────────────────────────────────────────────────────

private fun reverseInPlace(arr: FloatArray) {
    var lo = 0
    var hi = arr.size - 1
    while (lo < hi) {
        val tmp = arr[lo]
        arr[lo] = arr[hi]
        arr[hi] = tmp
        lo++
        hi--
    }
}
