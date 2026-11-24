package quickecg.processing

import quickecg.processing.Utils.nextPow2
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test
import quickecg.fake.SessionLoader
import quickecg.processing.PythonFixups.compareArrays
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Tests for the DWT denoising pipeline,
 * cross-validated against Python's PyWavelets (pywt) reference implementation.
 */
class DwtTest {

    // -- Common helpers -------------------------------------------------------

    private fun hfNoise(freq: Float, sampleRate: Int, duration: Float): FloatArray {
        val n = (duration * sampleRate).toInt()
        return FloatArray(n + 1) { i -> sin(2f * Math.PI * freq * i / sampleRate).toFloat() }
    }

    private fun dcSignal(n: Int = 300): FloatArray {
        return FloatArray(n) { 1f }
    }

    private fun cleanSine(freq: Float, sampleRate: Int, duration: Float): FloatArray {
        val n = (duration * sampleRate).toInt()
        require((2 * freq * duration) % 1f == 0f) {
            "sineWave($freq Hz, ${duration}s) does not end on a zero crossing"
        }
        return FloatArray(n + 1) { i -> sin(2f * Math.PI * freq * i / sampleRate).toFloat() }
    }

    private fun signalPreservation(input: FloatArray, output: FloatArray): Float {
        val inputRms = kotlin.math.sqrt(input.map { it * it }.average().toFloat())
        val outputRms = kotlin.math.sqrt(output.map { it * it }.average().toFloat())
        return if (inputRms < 1e-10f) 0f else outputRms / inputRms
    }

    private fun rms(arr: FloatArray): Float {
        return kotlin.math.sqrt(arr.map { it * it }.average().toFloat())
    }

    private fun maxAbs(arr: FloatArray): Float {
        return arr.maxOfOrNull { abs(it) } ?: 0f
    }

    private operator fun FloatArray.plus(other: FloatArray): FloatArray {
        require(size == other.size) { "Arrays must be same length" }
        return FloatArray(size) { i -> this[i] + other[i] }
    }

    private operator fun FloatArray.times(scale: Float): FloatArray {
        return FloatArray(size) { i -> this[i] * scale }
    }

    // -- Basic behavior -------------------------------------------------------

    @Test
    fun dwtPreservesSignalLength() {
        val input = FloatArray(100) { i -> i.toFloat() }
        val output = dwtDenoise(input, 300)
        assertEquals(input.size, output.size)
    }

    @Test
    fun dwtEmptyInput() {
        val input = FloatArray(0)
        val output = dwtDenoise(input, 300)
        assertEquals(0, output.size)
    }

    @Test
    fun dwtShortInputReturnsClone() {
        val input = FloatArray(16) { i -> i.toFloat() }
        val output = dwtDenoise(input, 300)
        assertNotNull(output)
        assertEquals(input.size, output.size)
        for (i in input.indices) {
            assertEquals("Index $i", input[i], output[i], 1e-6f)
        }
    }

    @Test
    fun dwtNullConfigReturnsClone() {
        val input = FloatArray(1000) { i -> sin(2f * Math.PI * 10f * i / 300).toFloat() }
        val output = dwtDenoise(input, 300, config = null)
        assertNotNull(output)
        assertEquals(input.size, output.size)
        for (i in input.indices) {
            assertEquals("Index $i", input[i], output[i], 1e-6f)
        }
    }

    @Test
    fun dwtDefaultConfigProducesOutput() {
        val input = cleanSine(10f, 300, 2f)
        val output = dwtDenoise(input, 300)
        assertNotNull(output)
        assertTrue(output.isNotEmpty())
        assertEquals(input.size, output.size)
    }

    // -- Denoising behavior ---------------------------------------------------

    @Test
    fun dwtAttenuatesHighFreqNoise() {
        val hf = hfNoise(80f, 300, 3f)
        val output = dwtDenoise(hf, 300)
        val rmsIn = rms(hf)
        val rmsOut = rms(output)
        assertTrue("DWT should attenuate HF noise: in=$rmsIn, out=$rmsOut", rmsOut < rmsIn)
    }

    @Test
    fun dwtPreservesPassbandSine() {
        val input = cleanSine(10f, 300, 4f)
        val output = dwtDenoise(input, 300)
        val preservation = signalPreservation(input, output)
        assertTrue("Passband sine should be preserved: gain=$preservation", preservation > 0.5f)
    }

    @Test
    fun dwtReducesNoiseInMixedSignal() {
        val clean = cleanSine(10f, 300, 3f)
        val noise = hfNoise(80f, 300, 3f) * 0.3f
        val mixed = clean + noise
        val output = dwtDenoise(mixed, 300)
        val errBefore = (0 until mixed.size).map { i -> abs(mixed[i] - clean[i]) }.average()
        val errAfter = (0 until output.size).map { i -> abs(output[i] - clean[i]) }.average()
        assertTrue("DWT should reduce error: before=$errBefore, after=$errAfter", errAfter < errBefore)
    }

    @Test
    fun dwtMoreAggressiveReducesMoreNoise() {
        val noise = hfNoise(80f, 300, 3f)
        val cfgMild = DwtConfig(
            d1D2 = BlockThreshConfig(0.5f, 4, 1.0f),
            d3D4 = BlockThreshConfig(0.5f, 4, 1.0f),
            d5 = BlockThreshConfig(0.5f, 8, 0.25f)
        )
        val cfgStrong = DwtConfig(
            d1D2 = BlockThreshConfig(3.0f, 4, 4.0f),
            d3D4 = BlockThreshConfig(3.0f, 4, 3.0f),
            d5 = BlockThreshConfig(3.0f, 8, 1.5f)
        )
        val outMild = dwtDenoise(noise, 300, cfgMild)
        val outStrong = dwtDenoise(noise, 300, cfgStrong)
        assertTrue("Stronger aggression should reduce more: mild=${rms(outMild)}, strong=${rms(outStrong)}",
            rms(outStrong) < rms(outMild))
    }

    @Test
    fun dwtNeighborWeightSmoothsIsolatedBurst() {
        // An isolated 80 Hz burst on top of weak white noise, a few times above the
        // noise floor. With neighborWeight = 0 (pure BlockJS) the burst's blocks are
        // judged on their own energy and mostly survive. A large neighborWeight averages
        // them with the quiet neighbourhood, so the burst is shrunk much harder.
        val sampleRate = 300
        val rnd = java.util.Random(1)
        val input = FloatArray(4096) { (rnd.nextGaussian() * 0.05).toFloat() }
        val burst = 2000 until 2012
        for (i in burst) input[i] += 0.3f * sin(2f * Math.PI * 80f * i / sampleRate).toFloat()
        fun burstRms(nw: Float): Float {
            val cfg = DwtConfig(
                d1D2 = BlockThreshConfig(3.0f, 4, nw),
                d3D4 = BlockThreshConfig(0.0f, 4, 0.0f),
                d5 = BlockThreshConfig(0.0f, 8, 0.0f),
            )
            val out = dwtDenoise(input, sampleRate, cfg)
            return rms(out.sliceArray(burst))
        }
        val sharp = burstRms(0f)
        val smooth = burstRms(4f)
        val rmsIn = rms(input.sliceArray(burst))
        assertTrue("pure BlockJS should mostly keep the burst: in=$rmsIn, out=$sharp", sharp > 0.6f * rmsIn)
        assertTrue("NeighBlock should shrink an isolated burst more: nw=0 -> $sharp, nw=4 -> $smooth",
            smooth < 0.7f * sharp)
    }

    // -- Power-of-2 padding behavior ------------------------------------------

    @Test
    fun dwtNonPowerOf2Input() {
        val input = FloatArray(300) { i -> sin(2f * Math.PI * 10f * i / 300).toFloat() }
        val output = dwtDenoise(input, 300)
        assertEquals(input.size, output.size)
        assertNotNull(output)
    }

    @Test
    fun dwtPrimeLengthInput() {
        val input = FloatArray(251) { i -> sin(2f * Math.PI * 10f * i / 300).toFloat() }
        val output = dwtDenoise(input, 300)
        assertEquals(input.size, output.size)
        assertNotNull(output)
    }

    @Test
    fun dwtNextPow2IsCorrect() {
        assertEquals(32, nextPow2(30))
        assertEquals(32, nextPow2(32))
        assertEquals(64, nextPow2(33))
        assertEquals(256, nextPow2(200))
        assertEquals(1024, nextPow2(1000))
    }

    // -- Block thresholding internals -----------------------------------------

    @Test
    fun dwtConfigDefaults() {
        val config = DwtConfig()
        assertEquals(3.0f, config.d1D2.aggression, 0.001f)
        assertEquals(4, config.d1D2.blockSize)
        assertEquals(1.0f, config.d1D2.neighborWeight, 0.001f)
        assertEquals(1.75f, config.d3D4.aggression, 0.001f)
        assertEquals(4, config.d3D4.blockSize)
        assertEquals(1.0f, config.d3D4.neighborWeight, 0.001f)
        assertEquals(1.0f, config.d5.aggression, 0.001f)
        assertEquals(8, config.d5.blockSize)
        assertEquals(1.0f, config.d5.neighborWeight, 0.001f)
    }

    @Test
    fun dwtCustomConfigApplies() {
        val config = DwtConfig(
            d1D2 = BlockThreshConfig(2.0f, 8, 3.0f),
            d3D4 = BlockThreshConfig(0.5f, 16, 0.75f),
            d5 = BlockThreshConfig(1.5f, 4, 1.0f)
        )
        assertEquals(2.0f, config.d1D2.aggression, 0.001f)
        assertEquals(8, config.d1D2.blockSize)
        assertEquals(3.0f, config.d1D2.neighborWeight, 0.001f)
        assertEquals(0.5f, config.d3D4.aggression, 0.001f)
        assertEquals(16, config.d3D4.blockSize)
        assertEquals(0.75f, config.d3D4.neighborWeight, 0.001f)
    }

    @Test
    fun dwtRoundTripZeroAggression() {
        // Verify: with zero aggression, output should match input (within float precision)
        val input = FloatArray(16384) { i -> sin(2f * Math.PI * 10f * i / 300).toFloat() }
        val cfg = DwtConfig(
            d1D2 = BlockThreshConfig(0.0f, 4, 0.0f),
            d3D4 = BlockThreshConfig(0.0f, 4, 0.0f),
            d5 = BlockThreshConfig(0.0f, 8, 0.0f)
        )
        val output = dwtDenoise(input, 300, cfg)
        var maxErr = 0f
        for (i in input.indices) {
            val e = abs(input[i] - output[i])
            if (e > maxErr) maxErr = e
        }
        println("zeroAgg roundtrip (sine): maxErr=$maxErr")
        // With agg=0, thresholding is skipped entirely. Only JWave roundtrip error remains.
        assertTrue("Zero agg roundtrip should be near-zero: maxErr=$maxErr", maxErr < 1e-6f)
    }

    @Test
    fun dwtRoundTripPowerOf2ZeroAggression() {
        // Test with power-of-2 signal (no padding needed) - should have perfect roundtrip
        val input = FloatArray(16384) { i -> ((Math.random() - 0.5) * 1000.0).toFloat() }
        val cfg = DwtConfig(
            d1D2 = BlockThreshConfig(0.0f, 4, 0.0f),
            d3D4 = BlockThreshConfig(0.0f, 4, 0.0f),
            d5 = BlockThreshConfig(0.0f, 8, 0.0f)
        )
        val output = dwtDenoise(input, 300, cfg)
        var maxErr = 0f
        for (i in input.indices) {
            val e = abs(input[i] - output[i])
            if (e > maxErr) maxErr = e
        }
        println("zeroAgg roundtrip (power-of-2, no pad): maxErr=$maxErr")
        // JWave forward/reverse should be near-perfect for power-of-2 signals
        assertTrue("Zero agg power-of-2 roundtrip should be near-zero: maxErr=$maxErr", maxErr < 0.01f)
    }

    @Test
    fun dwtJwaveDirectRoundtrip() {
        // Test JWave forward/reverse directly (not through dwtDenoise)
        val transform = jwave.TransformBuilder.create("Fast Wavelet Transform", "Symlet 4")

        // Test with len=8, level=3
        val small = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0)
        val coeffs = transform.forward(small, 3)
        val recon = transform.reverse(coeffs, 3)
        var maxErr = 0.0
        for (i in small.indices) {
            val e = kotlin.math.abs(small[i] - recon[i])
            if (e > maxErr) maxErr = e
        }
        println("JWave direct (8, level=3): maxErr=$maxErr")

        // Test with len=16, level=4
        val arr16 = DoubleArray(16) { i -> (i + 1).toDouble() }
        val c16 = transform.forward(arr16, 4)
        val r16 = transform.reverse(c16, 4)
        var maxErr16 = 0.0
        for (i in arr16.indices) {
            val e = kotlin.math.abs(arr16[i] - r16[i])
            if (e > maxErr16) maxErr16 = e
        }
        println("JWave direct (16, level=4): maxErr=$maxErr16")

        // Test with len=32, level=5
        val arr32 = DoubleArray(32) { i -> (Math.random() * 1000 - 500).toDouble() }
        val c32 = transform.forward(arr32, 5)
        val r32 = transform.reverse(c32, 5)
        var maxErr32 = 0.0
        for (i in arr32.indices) {
            val e = kotlin.math.abs(arr32[i] - r32[i])
            if (e > maxErr32) maxErr32 = e
        }
        println("JWave direct (32, level=5): maxErr=$maxErr32")
        assertTrue("JWave direct roundtrip should be near-zero: maxErr=$maxErr32", maxErr32 < 1e-8)
    }

    @Test
    fun dwtJwaveLargeRoundtrip() {
        val transform = jwave.TransformBuilder.create("Fast Wavelet Transform", "Symlet 4")

        // len=1024, level=5
        val arr1024 = DoubleArray(1024) { (Math.random() * 1000 - 500).toDouble() }
        val c1024 = transform.forward(arr1024, 5)
        val r1024 = transform.reverse(c1024, 5)
        var maxErr1024 = 0.0
        for (i in arr1024.indices) {
            val e = kotlin.math.abs(arr1024[i] - r1024[i])
            if (e > maxErr1024) maxErr1024 = e
        }
        println("JWave direct (1024, level=5): maxErr=$maxErr1024")

        // len=4096, level=5
        val arr4096 = DoubleArray(4096) { (Math.random() * 1000 - 500).toDouble() }
        val c4096 = transform.forward(arr4096, 5)
        val r4096 = transform.reverse(c4096, 5)
        var maxErr4096 = 0.0
        for (i in arr4096.indices) {
            val e = kotlin.math.abs(arr4096[i] - r4096[i])
            if (e > maxErr4096) maxErr4096 = e
        }
        println("JWave direct (4096, level=5): maxErr=$maxErr4096")

        // len=16384, level=5
        val arr16384 = DoubleArray(16384) { (Math.random() * 1000 - 500).toDouble() }
        val c16384 = transform.forward(arr16384, 5)
        val r16384 = transform.reverse(c16384, 5)
        var maxErr16384 = 0.0
        for (i in arr16384.indices) {
            val e = kotlin.math.abs(arr16384[i] - r16384[i])
            if (e > maxErr16384) maxErr16384 = e
        }
        println("JWave direct (16384, level=5): maxErr=$maxErr16384")
        assertTrue("JWave 16384 roundtrip should be near-zero: maxErr=$maxErr16384", maxErr16384 < 1e-8)
    }

    @Test
    fun dwtRoundTripSession1ZeroAggression() {
        val raw = sessionSamples()
        val cfg = DwtConfig(
            d1D2 = BlockThreshConfig(0.0f, 4, 0.0f),
            d3D4 = BlockThreshConfig(0.0f, 4, 0.0f),
            d5 = BlockThreshConfig(0.0f, 8, 0.0f)
        )
        val output = dwtDenoise(raw, 300, cfg)
        var maxErr = 0f
        for (i in raw.indices) {
            val e = abs(raw[i] - output[i])
            if (e > maxErr) maxErr = e
        }
        println("zeroAgg roundtrip (session1): maxErr=$maxErr")
    }

    @Test
    fun dwtCoefficientsMatchPywt() {
        // JWave's forward coefficients vs pywt's wavedec on the same sym4 filters.
        // The two libraries sample the filter at a different phase, so pywt is given
        // the filters re-indexed onto JWave's grid (see jwave_sym4 in test_dwt.py);
        // decomposition itself is still pywt's own.
        val raw = sessionSamples()
        val pythonOut = runPythonCoeffs(sessionId = 1)
        val full = dwtForward(raw)
        val n = full.size

        // JWave forward(signal, 5) packs: [C5, D5, D4, D3, D2, D1]
        // with lengths: [N/32, N/32, N/16, N/8, N/4, N/2]
        val lens = intArrayOf(n / 32, n / 32, n / 16, n / 8, n / 4, n / 2)
        val names = arrayOf("C5", "D5", "D4", "D3", "D2", "D1")

        var offset = 0
        for (idx in lens.indices) {
            val kArr = full.copyOfRange(offset, offset + lens[idx])
            val pArr = pythonOut.getJSONArray(names[idx])
            assertEquals("Length mismatch for ${names[idx]}", kArr.size, pArr.length())

            var maxErr = 0.0
            for (i in kArr.indices) maxErr = max(maxErr, abs(kArr[i] - pArr.getDouble(i)))
            println("coeff ${names[idx]}: len=${kArr.size}, maxErr=$maxErr")
            // Session values reach ~10^4; 1e-6 is well above double rounding, far below any real bug.
            assertTrue("${names[idx]} differs from pywt: maxErr=$maxErr", maxErr < 1e-6)

            offset += lens[idx]
        }
    }

    // -- Diagnostic: measure actual DWT effect size on the session fixture -------

    @Test
    fun diagnostic_DwtEffectOnSessionFixture() {
        val raw = sessionSamples()
        val cfg = DwtConfig()

        // Apply full pipeline as the app does (median filter + DWT)
        val noBaseline = Utils.medianBaselineWander(raw, 300)
        val dwtOut = Utils.clean(
            raw, 300,
            dwtConfig = cfg,
            medianFilterEnabled = true,
            denoiseType = DenoiseType.DWT
        )

        // Compare raw vs median-only vs median+DWT
        val rmsRaw = rms(noBaseline)
        val rmsDwt = rms(dwtOut)
        val maxDiff = (0 until raw.size).map { i -> abs(raw[i] - dwtOut[i]) }.maxOrNull() ?: 0f
        val maxDiffScaled = (0 until raw.size).map { i -> abs(noBaseline[i] - dwtOut[i]) }.maxOrNull() ?: 0f

        // Per-sample relative change
        val relChanges = (0 until raw.size).map { i -> if (abs(noBaseline[i]) > 0.01f) abs(dwtOut[i] - noBaseline[i]) / abs(noBaseline[i]) else 0f }
        val meanRelChange = relChanges.average()
        val maxRelChange = relChanges.maxOrNull()

        println("=== DWT Effect Diagnostic ===")
        println("Signal length: ${raw.size}")
        println("Median-only RMS: $rmsRaw")
        println("Median+DWT RMS:  $rmsDwt")
        println("RMS reduction: ${(1 - rmsDwt/rmsRaw) * 100}%")
        println("Max abs diff (raw vs DWT): $maxDiff")
        println("Max abs diff (baseline vs DWT): $maxDiffScaled")
        println("Mean relative change (baseline vs DWT): $meanRelChange")
        println("Max relative change (baseline vs DWT): $maxRelChange")
    }

    @Test
    fun diagnostic_ParameterSweep() {
        val raw = sessionSamples()
        val results = mutableListOf<String>()

        for (aggressionD1D2 in listOf(0f, 0.5f, 1f, 2f, 3f, 5f, 10f)) {
            val cfg = DwtConfig(
                d1D2 = BlockThreshConfig(aggressionD1D2, 4, 2f),
                d3D4 = BlockThreshConfig(1f, 4, 1.5f),
                d5 = BlockThreshConfig(1f, 8, 0.5f)
            )
            val out = dwtDenoise(raw, 300, cfg)
            val rmsOut = rms(out)
            val rmsRaw = rms(raw)
            results.add("agg=${String.format("%.1f", aggressionD1D2)}: rms=${String.format("%.2f", rmsOut)}, ratio=${String.format("%.4f", rmsOut/rmsRaw)}")
        }

        println("=== Parameter Sweep (varying D1D2 aggression) ===")
        results.forEach { println(it) }

        // Also sweep neighborWeight
        results.clear()
        for (sm in listOf(0f, 0.5f, 1f, 2f, 4f, 8f)) {
            val cfg = DwtConfig(
                d1D2 = BlockThreshConfig(1f, 4, sm),
                d3D4 = BlockThreshConfig(1f, 4, 1.5f),
                d5 = BlockThreshConfig(1f, 8, 0.5f)
            )
            val out = dwtDenoise(raw, 300, cfg)
            val rmsOut = rms(out)
            val rmsRaw = rms(raw)
            results.add("neighborWeight=${String.format("%.1f", sm)}: rms=${String.format("%.2f", rmsOut)}, ratio=${String.format("%.4f", rmsOut/rmsRaw)}")
        }

        println("=== Parameter Sweep (varying D1D2 neighborWeight) ===")
        results.forEach { println(it) }
    }

    /**
     * Diagnostic: print the actual James-Stein shrinkage factors the current
     * implementation produces on the session fixture, per band, plus the per-band
     * sigma estimates (real-signal region only) and the sigma each band actually uses.
     */
    @Test
    fun diagnostic_ShrinkageFactors() {
        val raw = Utils.medianBaselineWander(sessionSamples(), 300)
        val n = raw.size
        val padLen = nextPow2(n)
        val coeffs = dwtForward(raw)
        println("=== Shrinkage diagnostic ===")
        println("n=$n padLen=$padLen padding=${"%.1f".format(100.0 * (padLen - n) / padLen)}%")

        fun mad(seg: DoubleArray): Double {
            val s = seg.clone(); s.sort()
            val med = s[seg.size / 2]
            val dev = DoubleArray(seg.size) { abs(seg[it] - med) }
            dev.sort()
            return dev[seg.size / 2] / 0.6745
        }
        fun ownSigma(level: Int): Double {
            val start = padLen shr level
            return mad(coeffs.copyOfRange(start, start + (n shr level)))
        }
        val sigmaD3 = ownSigma(3)

        val cfg = DwtConfig()
        for (level in 5 downTo 1) {
            val name = "D$level"
            val offset = padLen shr level
            val len = padLen shr level
            val c = when (level) { 5 -> cfg.d5; 4, 3 -> cfg.d3D4; else -> cfg.d1D2 }
            val sigma = if (level >= 3) sigmaD3 else ownSigma(level)
            println("$name own sigma=${"%.1f".format(ownSigma(level))} used sigma=${"%.1f".format(sigma)}")
            val bs = c.blockSize
            val nb = len / bs
            val energies = DoubleArray(nb) { b ->
                var e = 0.0
                for (j in offset + b * bs until offset + (b + 1) * bs) e += coeffs[j] * coeffs[j]
                e
            }
            val lambda = c.aggression * sigma * sigma * bs
            // Weighted-energy gamma exactly as applyNeighBlockCached computes it
            val gammas = DoubleArray(nb) { b ->
                var ws = 0.0; var wsum = 0.0
                val variance = (c.neighborWeight * c.neighborWeight).toDouble()
                if (c.neighborWeight > 0) {
                    val reach = kotlin.math.ceil(2f * c.neighborWeight).toInt()
                    for (d in -reach..reach) {
                        if (d == 0) continue
                        val k = b + d
                        if (k < 0 || k >= nb) continue
                        val w = exp(-0.5 * d * d / variance)
                        ws += energies[k] * w; wsum += w
                    }
                }
                val comb = if (c.neighborWeight > 0) {
                    (energies[b] + c.neighborWeight * (if (wsum > 0) ws / wsum else 0.0)) / (1.0 + c.neighborWeight)
                } else energies[b]
                if (comb > 1e-30) max(0.0, 1.0 - lambda / comb) else 0.0
            }
            val sortedE = energies.clone().also { it.sort() }
            val sortedG = gammas.clone().also { it.sort() }
            // Energy-weighted mean gamma: what actually matters for the waveform
            val totalE = energies.sum()
            val ewGamma = if (totalE > 0) energies.indices.sumOf { energies[it] * gammas[it] } / totalE else 0.0
            println("$name bs=$bs neighborWeight=${c.neighborWeight} blocks=$nb " +
                    "lambda=${"%.1f".format(lambda)} medianBlockEnergy=${"%.1f".format(sortedE[nb / 2])} " +
                    "-> gamma median=${"%.4f".format(sortedG[nb / 2])} " +
                    "mean=${"%.4f".format(gammas.average())} " +
                    "energyWeightedMean=${"%.4f".format(ewGamma)} " +
                    "frac(<0.9)=${"%.3f".format(gammas.count { it < 0.9 }.toDouble() / nb)}")
        }

        // End-to-end: how much of the signal does the default config actually remove?
        val out = dwtDenoise(raw, 300, cfg)
        val rmsIn = rms(raw)
        val resid = rms(FloatArray(n) { raw[it] - out[it] })
        println("removed RMS=${"%.3f".format(resid)} = ${"%.2f".format(100 * resid / rmsIn)}% of signal RMS")
    }

    // -- Edge cases -----------------------------------------------------------

    @Test
    fun dwtConstantSignalReturnsSimilar() {
        val input = FloatArray(512) { 5.0f }
        val output = dwtDenoise(input, 300)
        val meanOut = output.average()
        assertTrue("Constant signal mean close to input: input=5.0, mean=$meanOut", abs(meanOut - 5.0f) < 0.1f)
    }

    @Test
    fun dwtZeroSignalReturnsZero() {
        val input = FloatArray(512) { 0f }
        val output = dwtDenoise(input, 300)
        for (i in output.indices) {
            assertEquals(0f, output[i], 1e-10f)
        }
    }

    // -- Pipeline integration -------------------------------------------------

    @Test
    fun cleanWithDwtTypeProcessesSignal() {
        val input = cleanSine(10f, 300, 2f)
        val output = Utils.clean(
            input, 300,
            dwtConfig = DwtConfig(),
            bandPassConfig = BandPassConfig(),
            medianFilterEnabled = true,
            denoiseType = DenoiseType.DWT
        )
        assertNotNull(output)
        assertEquals(input.size, output.size)
    }

    @Test
    fun cleanWithDwtNullConfigSkipsDwt() {
        val input = cleanSine(10f, 300, 2f)
        val output = Utils.clean(
            input, 300,
            dwtConfig = null,
            bandPassConfig = BandPassConfig(),
            medianFilterEnabled = true,
            denoiseType = DenoiseType.DWT
        )
        assertNotNull(output)
        assertEquals(input.size, output.size)
    }


    // -- Python cross-validation helpers --------------------------------------

    private val pythonPadding get() = if (REFLECTIVE_PADDING) "reflective" else "edge"

    /** Run the pywt reference with exactly the parameters of [cfg]. */
    private fun runPythonDwt(sessionId: Int, cfg: DwtConfig): List<Double> {
        val args = mutableListOf("--session", sessionId.toString(), "--padding", pythonPadding)
        for ((name, band) in listOf("d1D2" to cfg.d1D2, "d3D4" to cfg.d3D4, "d5" to cfg.d5)) {
            args += listOf(
                "--${name}_aggression", band.aggression.toString(),
                "--${name}_block_size", band.blockSize.toString(),
                "--${name}_neighbor_weight", band.neighborWeight.toString(),
            )
        }
        return PythonFixups.getProcessedA(PythonFixups.runPythonTestScript("test_dwt.py", *args.toTypedArray()))
    }

    private fun runPythonCoeffs(sessionId: Int = 1): JSONObject {
        return PythonFixups.runPythonTestScript(
            "test_dwt.py",
            "--session", sessionId.toString(),
            "--padding", pythonPadding,
            "--coeffs",
        )
    }

    // -- Python session data loader -------------------------------------------

    private fun sessionSamples(sessionId: Int = 1): FloatArray {
        return SessionLoader.loadSession(sessionId).samplesA.map{ it.toFloat() }.toFloatArray()
    }

    // -- Python cross-validation tests ----------------------------------------

    /**
     * Compare dwtDenoise against the pywt reference (signal_proc/test_dwt.py) for [cfg].
     * Inputs are raw ADC counts (~10^4), the output goes through Float, so 1e-3 leaves
     * room for float rounding only.
     */
    private fun assertMatchesPywt(label: String, cfg: DwtConfig, sessionId: Int = 1) {
        val kotlinOut = dwtDenoise(sessionSamples(sessionId), 300, cfg)
        val pythonOut = runPythonDwt(sessionId, cfg)
        val (maxErr, meanErr) = compareArrays(kotlinOut, pythonOut)
        println("$label: maxErr=$maxErr, meanErr=$meanErr")
        assertTrue("Kotlin/pywt mismatch ($label): maxErr=$maxErr", maxErr < 1e-3f)
    }

    @Test
    fun crossValidatesAgainstPywt() {
        assertMatchesPywt("default", DwtConfig())
    }

    @Test
    fun crossValidatesHighAggression() {
        assertMatchesPywt("high aggression", DwtConfig(
            d1D2 = BlockThreshConfig(3.0f, 4, 4.0f),
            d3D4 = BlockThreshConfig(3.0f, 4, 3.0f),
            d5 = BlockThreshConfig(3.0f, 8, 2.0f),
        ))
    }

    @Test
    fun crossValidatesDifferentBlockSizes() {
        for (blockSize in listOf(4, 8, 16)) {
            assertMatchesPywt("blockSize=$blockSize", DwtConfig(
                d1D2 = BlockThreshConfig(1.0f, blockSize, 2.0f),
                d3D4 = BlockThreshConfig(1.0f, blockSize, 1.5f),
                d5 = BlockThreshConfig(1.0f, blockSize, 0.5f),
            ))
        }
    }

    @Test
    fun crossValidatesMultipleSessions() {
        for (sessionId in listOf(1, 2, 3, 4, 5)) {
            if (SessionLoader.getSessionFile(sessionId) == null) {
                println("Skipping session $sessionId: no file found")
                continue
            }
            assertMatchesPywt("session $sessionId", DwtConfig(), sessionId)
        }
    }

    /**
     * Sanity check: DWT output length matches input for all test sessions.
     */
    @Test
    fun dwtOutputLengthMatchesInputForAllSessions() {
        for (sessionFile in SessionLoader.getSessionFiles()) {
            val session = SessionLoader.loadSession(sessionFile)
            val raw = session.samplesA.map { it.toFloat() }.toFloatArray()
            val output = dwtDenoise(raw, sampleRate = session.sampleRate)
            assertEquals("Length mismatch for $sessionFile", raw.size, output.size)
        }
    }
}
