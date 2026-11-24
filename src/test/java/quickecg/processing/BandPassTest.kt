package quickecg.processing

import quickecg.processing.BandAlgorithm.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test
import quickecg.fake.SessionLoader
import quickecg.processing.PythonFixups.compareArrays
import kotlin.math.abs
import kotlin.math.sin

/**
 * Tests for the band-pass filter algorithms (RC, Butterworth, Chebyshev),
 * bidirectional filtering, and config wiring.
 */
class BandPassTest {

    // ── Common helpers ────────────────────────────────────────────────

    /**
     * Generate a sine wave at [freq] Hz with [sampleRate], spanning [duration] seconds
     * inclusive of both endpoints (so `duration * sampleRate + 1` samples).
     *
     * The inclusive endpoint is deliberate: the bidirectional filter odd-extends the
     * signal at both ends, and an odd reflection only continues a sine smoothly if the
     * last sample sits on a zero crossing. Cut the tone mid-cycle instead and the seam
     * gets a curvature kink whose broadband energy rings into the passband, swamping
     * the stopband gain we are trying to measure (scipy's sosfiltfilt does the same —
     * a 100 Hz tone measures gain 0.30 cut mid-cycle vs 0.0009 cut on a zero crossing).
     */
    private fun sineWave(freq: Float, sampleRate: Int, duration: Float): FloatArray {
        val n = (duration * sampleRate).toInt()
        // freq * duration must be a whole number of half-cycles for index n to be a zero crossing.
        require((2 * freq * duration) % 1f == 0f) {
            "sineWave($freq Hz, ${duration}s) does not end on a zero crossing"
        }
        return FloatArray(n + 1) { i -> sin(2f * Math.PI * freq * i / sampleRate).toFloat() }
    }

    /** DC signal (constant). */
    private fun dcSignal(n: Int = 300): FloatArray {
        return FloatArray(n) { 1f }
    }

    /** High-frequency noise at [freq] Hz. */
    private fun hfNoise(freq: Float, sampleRate: Int, duration: Float): FloatArray {
        return sineWave(freq, sampleRate, duration)
    }

    /**
     * Measure how much the signal amplitude was preserved (ratio of output RMS to input RMS).
     * Values close to 1.0 mean the filter passed the signal through.
     */
    private fun passbandGain(input: FloatArray, output: FloatArray): Float {
        val inputRms = kotlin.math.sqrt(input.map { it * it }.average().toFloat())
        val outputRms = kotlin.math.sqrt(output.map { it * it }.average().toFloat())
        return if (inputRms < 1e-10f) 0f else outputRms / inputRms
    }

    // ── Basic behavior ────────────────────────────────────────────────

    @Test
    fun bandPassPreservesSignalLength() {
        val input = FloatArray(100) { it.toFloat() }
        val output = bandPass(input, 300)
        assertEquals(input.size, output.size)
    }

    @Test
    fun bandPassEmptyInput() {
        val input = FloatArray(0)
        val output = bandPass(input, 300)
        assertEquals(0, output.size)
    }

    @Test
    fun bandPassDefaultConfigUsesRc() {
        val input = sineWave(10f, 300, 1f)
        val output = bandPass(input, 300)
        assertNotNull(output)
        assertTrue(output.isNotEmpty())
        val gain = passbandGain(input, output)
        assertTrue("Gain should be > 0.5 for passband signal, got $gain", gain > 0.5f)
    }

    @Test
    fun bandPassWithConfigUsesSpecifiedAlgorithm() {
        val input = sineWave(10f, 300, 1f)

        val outRc = bandPass(input, 300, algorithm = RC, BandPassConfig())
        assertNotNull(outRc)

        val outButter = bandPass(input, 300, algorithm = Butterworth, BandPassConfig())
        assertNotNull(outButter)

        val outCheby = bandPass(input, 300, algorithm = Chebyshev, BandPassConfig())
        assertNotNull(outCheby)
    }

    // ── Band-pass behavior ────────────────────────────────────────────

    @Test
    fun rcAttenuatesDc() {
        val dc = dcSignal(1200)
        val output = bandPass(dc, 300, algorithm = RC, BandPassConfig(bidirectional = false))
        val mid = output.copyOfRange(300, 900)
        val maxOut = mid.map { abs(it) }.maxOrNull() ?: 0f
        assertTrue("DC attenuation failed: max output = $maxOut", maxOut < 0.1f)
    }

    @Test
    fun butterworthAttenuatesDc() {
        val dc = dcSignal(1200)
        val output = bandPass(dc, 300, algorithm = Butterworth, BandPassConfig(order = 4, bidirectional = true))
        val mid = output.copyOfRange(300, 900)
        val maxOut = mid.map { abs(it) }.maxOrNull() ?: 0f
        // With edge padding the constant extends to a constant, so DC rejection is total.
        assertTrue("DC attenuation failed: max output = $maxOut", maxOut < 1e-6f)
    }

    @Test
    fun chebyshevAttenuatesDc() {
        val dc = dcSignal(1200)
        val output = bandPass(dc, 300, algorithm = Chebyshev, BandPassConfig(order = 4, bidirectional = true))
        val mid = output.copyOfRange(300, 900)
        val maxOut = mid.map { abs(it) }.maxOrNull() ?: 0f
        assertTrue("DC attenuation failed: max output = $maxOut", maxOut < 1e-6f)
    }

    @Test
    fun butterworthPassbandSignal() {
        val input = sineWave(10f, 300, 4f)
        val output = bandPass(input.clone(), 300, algorithm = Butterworth, BandPassConfig(order = 4))
        val gain = passbandGain(input, output)
        assertTrue("Passband gain too low: $gain (Butterworth 4th order)", gain > 0.5f)
    }

    @Test
    fun chebyshevPassbandSignal() {
        val input = sineWave(10f, 300, 4f)
        val output = bandPass(input.clone(), 300, algorithm = Chebyshev, BandPassConfig(order = 4))
        val gain = passbandGain(input, output)
        assertTrue("Passband gain too low: $gain (Chebyshev 4th order)", gain > 0.3f)
    }

    @Test
    fun allAlgorithmsAttenuateHighFreq() {
        val input = sineWave(100f, 300, 4f)

        val outRc = bandPass(input.clone(), 300, algorithm = RC, BandPassConfig())
        val gainRc = passbandGain(input, outRc)
        assertTrue("RC should attenuate 100 Hz: gain = $gainRc", gainRc < 0.3f)

        val outButter = bandPass(input.clone(), 300, algorithm = Butterworth, BandPassConfig(order = 4))
        val gainButter = passbandGain(input, outButter)
        // 100 Hz is 2.5× the 40 Hz corner; zero-phase 4th order puts it ~0.0006.
        assertTrue("Butterworth should attenuate 100 Hz: gain = $gainButter", gainButter < 0.01f)

        val outCheby = bandPass(input.clone(), 300, algorithm = Chebyshev, BandPassConfig(order = 4))
        val gainCheby = passbandGain(input, outCheby)
        assertTrue("Chebyshev should attenuate 100 Hz: gain = $gainCheby", gainCheby < 0.01f)
    }

    // ── Bidirectional filtering ───────────────────────────────────────

    @Test
    fun bidirectionalProducesDifferentOutputThanUnidirectional() {
        val input = sineWave(10f, 300, 4f) + hfNoise(50f, 300, 4f) * 0.5f

        val outBidir = bandPass(
            input.clone(), 300,
            algorithm = Butterworth,
            BandPassConfig(order = 4, bidirectional = true)
        )
        val outUni = bandPass(
            input.clone(), 300,
            algorithm = Butterworth,
            BandPassConfig(order = 4, bidirectional = false)
        )

        var diffSum = 0f
        for (i in outBidir.indices) {
            diffSum += abs(outBidir[i] - outUni[i])
        }
        val meanDiff = diffSum / outBidir.size
        assertTrue("Bidirectional should differ from unidirectional: mean diff = $meanDiff", meanDiff > 0.001f)
    }

    @Test
    fun bidirectionalAttenuatesHfMoreStrongly() {
        val input = hfNoise(60f, 300, 2f)

        val outBidir = bandPass(
            input.clone(), 300,
            algorithm = Butterworth,
            BandPassConfig(order = 4, bidirectional = true)
        )
        val outUni = bandPass(
            input.clone(), 300,
            algorithm = Butterworth,
            BandPassConfig(order = 4, bidirectional = false)
        )

        val outRmsBidir = kotlin.math.sqrt(outBidir.map { it * it }.average().toFloat())
        val outRmsUni = kotlin.math.sqrt(outUni.map { it * it }.average().toFloat())
        assertTrue("Bidirectional should attenuate more: bidir=$outRmsBidir, uni=$outRmsUni",
            outRmsBidir < outRmsUni)
    }

    @Test
    fun rcBidirectionalProducesZeroPhase() {
        val input = sineWave(10f, 300, 2f)

        val outBidir = bandPass(input.clone(), 300, algorithm = RC, BandPassConfig(bidirectional = true))
        val outUni = bandPass(input.clone(), 300, algorithm = RC, BandPassConfig(bidirectional = false))

        var diffSum = 0f
        for (i in outBidir.indices) {
            diffSum += abs(outBidir[i] - outUni[i])
        }
        val meanDiff = diffSum / outBidir.size
        assertTrue("RC bidirectional should differ from unidirectional (zero-phase): mean diff = $meanDiff",
            meanDiff > 0.001f)
    }

    // ── Order dependency ──────────────────────────────────────────────

    @Test
    fun higherOrderButterworthAttenuatesMore() {
        val input = hfNoise(50f, 300, 2f)

        val out2 = bandPass(input.clone(), 300, algorithm = Butterworth, BandPassConfig(order = 2))
        val out4 = bandPass(input.clone(), 300, algorithm = Butterworth, BandPassConfig(order = 4))
        val out8 = bandPass(input.clone(), 300, algorithm = Butterworth, BandPassConfig(order = 8))

        val rms2 = kotlin.math.sqrt(out2.map { it * it }.average().toFloat())
        val rms4 = kotlin.math.sqrt(out4.map { it * it }.average().toFloat())
        val rms8 = kotlin.math.sqrt(out8.map { it * it }.average().toFloat())

        assertTrue("Higher order should attenuate more: 2nd=$rms2, 4th=$rms4, 8th=$rms8",
            rms8 < rms4 && rms4 < rms2)
    }

    // ── Config validation ─────────────────────────────────────────────

    @Test
    fun bandPassConfigRejectsOddOrder() {
        try {
            BandPassConfig(order = 3)
            assertTrue("Should have thrown for order=3", false)
        } catch (_: IllegalArgumentException) {
        }
        try {
            BandPassConfig(order = 5)
            assertTrue("Should have thrown for order=5", false)
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun bandPassConfigRejectsOutOfRange() {
        try {
            BandPassConfig(order = 0)
            assertTrue("Should have thrown for order=0", false)
        } catch (_: IllegalArgumentException) {
        }
        try {
            BandPassConfig(order = 10)
            assertTrue("Should have thrown for order=10", false)
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun bandPassConfigRejectsLowAboveHigh() {
        try {
            BandPassConfig(lowCutoffHz = 50f, highCutoffHz = 10f)
            assertTrue("Should have thrown for low > high", false)
        } catch (_: IllegalArgumentException) {
        }
    }

    // ── ShortArray variants ───────────────────────────────────────────

    @Test
    fun bandPassShortPreservesLength() {
        val input = ShortArray(100) { i -> (i * 100 - 5000).toShort() }
        val output = bandPassShort(input, 300)
        assertEquals(input.size, output.size)
    }

    @Test
    fun bandPassShortWithConfigPreservesLength() {
        val input = ShortArray(100) { i -> (i * 100 - 5000).toShort() }
        val output = bandPassShort(input, 300, algorithm = Butterworth, BandPassConfig(order = 4))
        assertEquals(input.size, output.size)
    }

    @Test
    fun bandPassShortListPreservesLength() {
        val input = List(100) { i -> (i * 100 - 5000).toShort() }
        val output = bandPassShort(input, 300)
        assertEquals(input.size, output.size)
    }

    // ── Pipeline integration ──────────────────────────────────────────

    @Test
    fun cleanWithBandpassTypePassesSignal() {
        val input = sineWave(10f, 300, 2f)
        val output = Utils.clean(
            input, 300,
            dwtConfig = null,
            bandPassConfig = BandPassConfig(),
            medianFilterEnabled = true,
            denoiseType = DenoiseType.BUTTERWORTH
        )
        assertNotNull(output)
        assertEquals(input.size, output.size)
    }

    @Test
    fun cleanWithNoneTypeReturnsMedianFiltered() {
        val input = sineWave(10f, 300, 2f)
        val output = Utils.clean(
            input, 300,
            dwtConfig = null,
            bandPassConfig = BandPassConfig(),
            medianFilterEnabled = true,
            denoiseType = DenoiseType.NONE
        )
        assertNotNull(output)
        assertEquals(input.size, output.size)
    }

    @Test
    fun cleanSkipsMedianWhenDisabled() {
        val input = dcSignal(600) + FloatArray(600) { sin(2f * Math.PI * 10f * it / 300).toFloat() }
        val output = Utils.clean(
            input, 300,
            dwtConfig = null,
            bandPassConfig = BandPassConfig(),
            medianFilterEnabled = false,
            denoiseType = DenoiseType.NONE
        )
        val mean = output.average()
        assertTrue("DC offset should be preserved when median disabled: mean=$mean", mean > 0.5f)
    }

    // ── Chebyshev vs Butterworth comparison ───────────────────────────

    @Test
    fun chebyshevAndButterworthBothAttenuateStopband() {
        val input = sineWave(60f, 300, 4f)

        val outButter = bandPass(input.clone(), 300, algorithm = Butterworth, BandPassConfig(order = 8))
        val outCheby = bandPass(input.clone(), 300, algorithm = Chebyshev, BandPassConfig(order = 8))

        val gainButter = passbandGain(input, outButter)
        val gainCheby = passbandGain(input, outCheby)

        assertTrue("Butterworth should attenuate 60 Hz: gain = $gainButter", gainButter < 0.1f)
        assertTrue("Chebyshev should attenuate 60 Hz: gain = $gainCheby", gainCheby < 0.1f)
    }

    // ── Helper extension ──────────────────────────────────────────────

    private operator fun FloatArray.plus(other: FloatArray): FloatArray {
        require(size == other.size) { "Arrays must be same length" }
        return FloatArray(size) { i -> this[i] + other[i] }
    }

    private operator fun FloatArray.times(scale: Float): FloatArray {
        return FloatArray(size) { i -> this[i] * scale }
    }

    // ── Python cross-validation helpers ───────────────────────────────

    private fun runPythonFilter(
        sessionId: Int = 1,
        algo: String = "butter",
        order: Int = 4,
        bidi: Boolean = true,
        lowCutoff: Float = 0.5f,
        highCutoff: Float = 40f,
        ripple: Float = 0.5f,
    ): List<Double> {
        val cmd = mutableListOf(
            "--session", sessionId.toString(),
            "--algo", algo,
            "--order", order.toString(),
            "--lowCutoff", lowCutoff.toString(),
            "--highCutoff", highCutoff.toString(),
        )
        if (!bidi) cmd.add("--no-bidi")
        if (algo == "cheby") cmd.addAll(listOf("--ripple", ripple.toString()))

        val json = PythonFixups.runPythonTestScript("test_bandpass.py", *cmd.toTypedArray())
        return PythonFixups.getProcessedA(json)
    }

    // ── Python cross-validation tests ─────────────────────────────────

    private fun sessionSamples(): FloatArray {
        val sessionFile = SessionLoader.needSessionFile(1)
        return SessionLoader.loadSession(sessionFile).samplesA.map{ it.toFloat() }.toFloatArray()
    }

    /**
     * Cross-validate every (algorithm, order, direction) combination against scipy on
     * session fixture data.
     *
     * iirj is a biquad cascade, i.e. the equivalent of scipy's `output="sos"` form, and
     * the designs agree to double precision at every order — including 6 and 8. The
     * measured error is 2.44e-4 for every bidirectional case, which is one float32 ULP
     * at this signal's magnitude (~2000): it is the cost of holding the intermediate
     * array as Float, and is independent of order. Hence the 1e-3 bound.
     *
     * Note the scipy reference must use `output="sos"`. Its default `output="ba"` form
     * puts poles outside the unit circle from order 6 up (max |pole| = 1.04 for
     * Butterworth order 8) and diverges — see the comment in signal_proc/test_bandpass.py.
     */
    @Test
    fun crossValidatesAgainstScipy() {
        val raw = sessionSamples()
        val failures = mutableListOf<String>()

        for (algorithm in listOf(Butterworth, Chebyshev)) {
            for (order in listOf(2, 4, 6, 8)) {
                for (bidi in listOf(true, false)) {
                    val kotlinOut = bandPass(
                        raw, 300,
                        algorithm = algorithm,
                        BandPassConfig(order = order, bidirectional = bidi)
                    )
                    val pythonOut = runPythonFilter(
                        sessionId = 1,
                        algo = if (algorithm == Butterworth) "butter" else "cheby",
                        order = order, bidi = bidi,
                        lowCutoff = 0.5f, highCutoff = 40f, ripple = 0.5f,
                    )

                    val (maxErr, meanErr) = compareArrays(kotlinOut, pythonOut)
                    val label = "$algorithm order=$order ${if (bidi) "bidi" else "uni"}"
                    println("$label: maxErr=$maxErr, meanErr=$meanErr")
                    if (maxErr >= 1e-3f) failures.add("$label maxErr=$maxErr")
                }
            }
        }

        assertTrue("Kotlin/scipy mismatch: ${failures.joinToString("; ")}", failures.isEmpty())
    }
}
