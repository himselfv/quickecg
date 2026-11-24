package quickecg.processing

import quickecg.processing.Utils.nextPow2
import jwave.TransformBuilder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max

/**
 * Configuration for BlockJS/NeighBlock thresholding at a single wavelet decomposition level.
 *
 * Each block of detail coefficients is shrunk by a James-Stein factor computed from
 * the block's energy relative to the estimated noise power. Blocks can optionally
 * borrow energy from their neighbours, which stabilises the estimate for short blocks.
 *
 * @param aggression Threshold scale. The block is compared against `aggression * blockSize * sigma^2`,
 *   the energy a pure-noise block of this size is expected to have, so the scale is
 *   size-independent: 1.0 thresholds a block at the noise floor it would have by chance alone.
 *   0.0 disables thresholding for this band (pass-through). Typical range: 0.5–3.0.
 * @param blockSize Number of coefficients per block for energy grouping (4, 8, or 16).
 * @param neighborWeight How much neighbour block energies count toward a block's own estimate.
 *   0.0 = pure BlockJS (each block judged on its own energy — sharpest, noisiest decision).
 *   Larger values average in the surrounding blocks, trading time resolution for a smoother,
 *   less random estimate — the classic NeighBlock behaviour. Typical range: 0.0–2.0.
 */
data class BlockThreshConfig(
    val aggression: Float = 1.0f,
    val blockSize: Int = 4,
    val neighborWeight: Float = 1.0f,
)

/**
 * Configuration for the DWT denoising stage.
 *
 * Uses JWave's sym4 (Symlet 4) wavelet with 5-level decomposition and
 * BlockJS/NeighBlock shrinkage on detail coefficients. Preserves approximation
 * (DC/low-frequency) and coarse details (QRS complex), while shrinking
 * fine details (HF noise/EMG tremor).
 *
 * Aggression defaults differ per band because the bands do not carry the same
 * signal-to-noise: at 300 Hz, D1 (75–150 Hz) and D2 (37.5–75 Hz) hold almost no ECG,
 * D3 (18.75–37.5 Hz) mixes EMG with the sharp edges of the QRS, D4 (9.4–18.75 Hz)
 * carries most of the QRS and D5 (4.7–9.4 Hz) much of the P wave. The T wave sits
 * mostly in the untouched approximation C5 (< 4.7 Hz).
 *
 * @param d1D2 Config for detail levels 1 and 2 (highest frequency bands)
 * @param d3D4 Config for detail levels 3 and 4 (mid frequency bands)
 * @param d5 Config for detail level 5 (coarsest detail band)
 */
data class DwtConfig(
    val d1D2: BlockThreshConfig = BlockThreshConfig(aggression = 3.0f, blockSize = 4, neighborWeight = 1.0f),
    val d3D4: BlockThreshConfig = BlockThreshConfig(aggression = 1.75f, blockSize = 4, neighborWeight = 1.0f),
    val d5: BlockThreshConfig = BlockThreshConfig(aggression = 1.0f, blockSize = 8, neighborWeight = 1.0f),
)
object DwtDefaults {
    val config = DwtConfig()
    val d1D2 get() = config.d1D2
    val d3D4 get() = config.d3D4
    val d5 get() = config.d5
}

fun buildDwtConfig(
    aggressionD1D2: Float, blockSizeD1D2: Int, neighborWeightD1D2: Float,
    aggressionD3D4: Float, blockSizeD3D4: Int, neighborWeightD3D4: Float,
    aggressionD5: Float, blockSizeD5: Int, neighborWeightD5: Float,
): DwtConfig {
    return DwtConfig(
        d1D2 = BlockThreshConfig(aggression = aggressionD1D2, blockSize = blockSizeD1D2, neighborWeight = neighborWeightD1D2),
        d3D4 = BlockThreshConfig(aggression = aggressionD3D4, blockSize = blockSizeD3D4, neighborWeight = neighborWeightD3D4),
        d5 = BlockThreshConfig(aggression = aggressionD5, blockSize = blockSizeD5, neighborWeight = neighborWeightD5),
    )
}

const val REFLECTIVE_PADDING = false//true

/**
 * Pad to the next power of 2 (JWave requires it): repeat the last sample, or with
 * [REFLECTIVE_PADDING] mirror the signal back from its end.
 */
private fun padPow2(signal: FloatArray): DoubleArray {
    val n = signal.size
    return DoubleArray(nextPow2(n)) {
        when {
            it < n -> signal[it].toDouble()
            REFLECTIVE_PADDING -> signal[n - 1 - (it - n)].toDouble()
            else -> signal[n - 1].toDouble()
        }
    }
}

/**
 * Forward DWT decomposition to level 5. Returns raw coefficients packed as:
 *   [C5, D5, D4, D3, D2, D1]
 * Detail level k (1 = finest) starts at padLen / 2^k and is padLen / 2^k long;
 * C5 is the first padLen / 32.
 * Output length equals the padded length (power-of-2).
 */
fun dwtForward(signal: FloatArray): DoubleArray {
    if (signal.size < 32) return DoubleArray(0)
    val transform = TransformBuilder.create("Fast Wavelet Transform", "Symlet 4")
    return transform.forward(padPow2(signal), 5)
}

/**
 * High-frequency tremor denoising via Discrete Wavelet Transform (DWT).
 *
 * Uses JWave's sym4 (Symlet 4) wavelet with 5-level decomposition and
 * BlockJS/NeighBlock shrinkage on detail coefficients. Preserves approximation
 * (DC/low-frequency) and coarse details (QRS complex), while thresholding
 * fine details (HF noise/EMG tremor).
 *
 * Noise sigma is estimated per band with MAD (Median Absolute Deviation) for
 * D1–D3, which follows the coloured EMG noise rising towards D3. D4–D5 reuse
 * sigma(D3): they carry most of the ECG itself, so their own MAD would measure
 * the signal, not the noise, and shrink anything stationary in them (a clean
 * 10 Hz sine came out at 2.5% amplitude when D4–D5 estimated their own sigma).
 * Using sigma(D1) everywhere (classic BlockJS) trades off the same way on real
 * ECG, just needing several times the aggression for the same effect.
 *
 * JWave requires power-of-2 input lengths, so we pad and then trim the result.
 *
 * @param config Per-level thresholding configuration. Pass null to skip DWT entirely.
 */
fun dwtDenoise(
    signal: FloatArray,
    sampleRate: Int,
    config: DwtConfig? = DwtConfig(),
): FloatArray {
    // Null config = DWT disabled, return signal unchanged
    if (config == null) return signal.clone()

    val signalLen = signal.size
    if (signalLen < 32) return signal.clone() // too short for meaningful wavelet decomposition

    val input = padPow2(signal)
    val padLen = input.size
    // Only coefficients of real data feed the sigma estimate; a reflected tail counts as real.
    val bodyLen = if (REFLECTIVE_PADDING) padLen else signalLen

    val transform = TransformBuilder.create("Fast Wavelet Transform", "Symlet 4")
    // [C5, D5, D4, D3, D2, D1]: detail level k starts at padLen / 2^k and is as long.
    val coeffs = transform.forward(input, 5)
    val thresholded = coeffs.clone()

    val sigmaD3 = estimateNoiseSigma(coeffs, padLen shr 3, bodyLen shr 3)
    for (level in 1..5) {
        val start = padLen shr level
        val cfg = when (level) {
            1, 2 -> config.d1D2
            3, 4 -> config.d3D4
            else -> config.d5
        }
        // D1–D2 estimate their own sigma; D3 uses its own too (precomputed), D4–D5 borrow it
        thresholdCoeffs(thresholded, start, start, bodyLen shr level, cfg, if (level >= 3) sigmaD3 else null)
    }

    // Reconstruct signal from thresholded coefficients
    val reconstructed = transform.reverse(thresholded, 5)

    // Trim to original length and convert back to FloatArray
    return FloatArray(signalLen) { i -> reconstructed[i].toFloat() }
}

/**
 * Estimate noise standard deviation from detail coefficients using MAD.
 *
 * The robust MAD estimator: sigma = median(|x - median(x)|) / 0.6745.
 * For Gaussian noise, 0.6745 is the 75th percentile of the standard normal,
 * making this an unbiased estimator of sigma.
 */
private fun estimateNoiseSigma(coeffs: DoubleArray, offset: Int, len: Int): Double {
    val segment = DoubleArray(len)
    for (i in 0 until len) {
        segment[i] = coeffs[offset + i]
    }
    // Sort to find median
    val sorted = segment.clone()
    sorted.sort()
    val median = sorted[len / 2]
    // Compute MAD: median of |x - median|
    val deviations = DoubleArray(len)
    for (i in 0 until len) {
        deviations[i] = abs(segment[i] - median)
    }
    val devSorted = deviations.clone()
    devSorted.sort()
    val mad = devSorted[len / 2]
    return mad / 0.6745
}

/**
 * Apply block-based James-Stein/NeighBlock thresholding to a coefficient segment.
 *
 * Applies block-level James-Stein shrinkage with optional neighbor block information,
 * against the given noise [sigma] or, if null, one estimated from the segment itself.
 *
 * Block energies are precomputed once (O(n)) rather than recomputing neighbors
 * for each block (O(5n)), since each coefficient's energy is needed by up to
 * 5 different blocks (itself ±2 neighbors).
 *
 * @param coeffs Coefficient array (modified in place)
 * @param offset Start index of the segment to threshold
 * @param len Length of the segment
 * @param dataLen Number of leading coefficients in the segment that come from real data
 *   (not from an edge-padded tail); only these are used to estimate sigma
 * @param cfg Thresholding configuration
 * @param sigma Noise sigma; null = estimate from this segment with MAD
 */
private fun thresholdCoeffs(
    coeffs: DoubleArray, offset: Int, len: Int, dataLen: Int, cfg: BlockThreshConfig, sigma: Double? = null,
) {
    if (len < 8) return

    // Zero aggression: no thresholding at all (fast pass-through)
    if (cfg.aggression <= 0f) return

    val blockSize = cfg.blockSize
    val nBlocks = len / blockSize
    if (nBlocks == 0) return // segment shorter than one block — nothing to group

    // With edge padding: the signal has been 0-padded to the power of 2 so the tail coefficients also contain ~0s.
    // We can't ignore 0-tail when thresholding since JWave edge-wraps and the data bleeds into 0-tail,
    // but we HAVE to skip with MAD or they would drag the MAD median down (found experimentally
    // to underestimate sigma by ~2.9x on a 30s capture, i.e. ~8.7x in noise power).

    // The start<->end bleed is exponentially worse with every level, so we're really losing precision here.
    // One solution: use reflective padding.

    val sigma = sigma ?: estimateNoiseSigma(coeffs, offset, minOf(dataLen, len))

    // Threshold for a block, in the same units as block energy (sum of squares).
    // A pure-noise block has expected energy blockSize * sigma^2, so scaling by
    // blockSize keeps `aggression` size-independent: 1.0 puts the threshold at
    // the noise floor a block would reach by chance. Omitting this factor made
    // the threshold blockSize times too small, i.e. no visible denoising.
    val noisePower = cfg.aggression * sigma * sigma * blockSize

    // Precompute block energies once — each coefficient is scanned exactly once.
    // Without this, NeighBlock would re-scan neighbors for each block (5× work).
    val blockEnergies = DoubleArray(nBlocks) { b ->
        var e = 0.0
        val start = offset + b * blockSize
        val end = start + blockSize
        for (j in start until end) {
            val c = coeffs[j]
            e += c * c
        }
        e
    }

    // Apply shrinkage using cached energies
    val result = DoubleArray(len)
    for (b in 0 until nBlocks) {
        val startL = b * blockSize
        val endL = startL + blockSize
        applyNeighBlockCached(coeffs, offset, blockEnergies, b, nBlocks, noisePower, result, startL, endL, cfg.neighborWeight)
    }

    System.arraycopy(result, 0, coeffs, offset, nBlocks * blockSize)

    // Coefficients past the last whole block are left untouched rather than
    // copied over from the zero-filled result (which would zero them).
}

/**
 * Neighbour-aware BlockJS (NeighBlock) shrinkage using precomputed block energies.
 *
 * Turns into simple BlockJS when neighborWeight == 0.
 *
 * The classic James-Stein estimator shrinks each coefficient by a factor:
 *   gamma_j = max(0, 1 - lambda / E_b)
 * where E_b is the block energy (sum of squared coefficients) and
 * lambda = aggression * blockSize * sigma^2 is the noise power scaled by aggression.
 *
 * This shrinks noise-dominated blocks (low E_b, gamma ≈ 0) more than
 * signal-dominated ones (high E_b, gamma ≈ 1), preserving signal
 * structure within blocks.
 *
 * Unlike hard/soft thresholding, James-Stein provides continuous shrinkage
 * that avoids the discontinuity of thresholding.
 *
 * NeighBlock averages the current block's energy with its neighbours' using a
 * Gaussian kernel. The average is a weighted mean in the same units as a single
 * block's energy, and the blend is convex:
 *   E_combined = (E_self + neighborWeight * E_neighbors) / (1 + neighborWeight)
 * so neighborWeight = 0 gives pure BlockJS and larger values trust the local
 * neighbourhood more. Neither the blend nor the kernel may scale the overall
 * level: an earlier version added the neighbour term without normalising, which
 * *raised* combined energy as neighborWeight grew and so weakened shrinkage,
 * making the knob behave opposite to its documented meaning.
 *
 * @param blockEnergies Precomputed block energies (cached, no re-scanning of coeffs)
 * @param blockIndex Current block index within this segment
 * @param totalBlocks Total number of blocks in this segment
 * @param noisePower aggression * blockSize * sigma^2 — the shrinkage threshold
 * @param result Output array (local indices)
 * @param startL Local start index in result (inclusive)
 * @param endL Local end index in result (exclusive)
 * @param neighborWeight How far the estimate leans toward the neighbourhood average
 */
private fun applyNeighBlockCached(
    coeffs: DoubleArray,
    offset: Int,
    blockEnergies: DoubleArray,
    blockIndex: Int,
    totalBlocks: Int,
    noisePower: Double,
    result: DoubleArray,
    startL: Int,
    endL: Int,
    neighborWeight: Float,
) {
    val ownEnergy = blockEnergies[blockIndex]

    val combinedEnergy = if (neighborWeight <= 0f) {
        ownEnergy
    } else {
        // Gather neighbouring block energies with Gaussian weights from precomputed cache.
        // Reach is wider than the kernel so the tail is still sampled for large weights.
        var weightedEnergySum = 0.0
        var weightSum = 0.0
        val variance = neighborWeight * neighborWeight
        val reach = ceil(2f * neighborWeight).toInt()

        for (d in -reach..reach) {
            val neighborIdx = blockIndex + d
            if (neighborIdx < 0 || neighborIdx >= totalBlocks) continue
            if (d == 0) continue // self is handled by ownEnergy

            // Look up energy from precomputed cache (O(1) vs O(blockSize) re-scan)
            val neighborE = blockEnergies[neighborIdx]

            // Gaussian weight based on block distance
            val weight = exp(-0.5 * d * d / variance)
            weightedEnergySum += neighborE * weight
            weightSum += weight
        }

        val neighborAvg = if (weightSum > 0) weightedEnergySum / weightSum else 0.0
        (ownEnergy + neighborWeight * neighborAvg) / (1.0 + neighborWeight)
    }

    // James-Stein shrinkage factor
    // gamma = max(0, 1 - noisePower / energy)
    val shrinkage = if (combinedEnergy > 1e-30) {
        max(0.0, 1.0 - noisePower / combinedEnergy)
    } else {
        0.0
    }

    // Apply: y_j = gamma * x_j (local indices into result)
    for (j in startL until endL) {
        result[j] = coeffs[offset + j] * shrinkage
    }
}
