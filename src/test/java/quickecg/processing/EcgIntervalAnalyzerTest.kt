package quickecg.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for PQRST interval analysis using synthetic ECG signals.
 *
 * Validates that EcgIntervalAnalyzer correctly:
 * - Detects beats in synthetic ECG signals
 * - Computes R-R, QRS, P, PQ, QT, QTc, PR intervals with min/max/avg
 * - Reports reliability based on minimum beat count
 */
class EcgIntervalAnalyzerTest {

    private companion object {
        private const val SR = 300

        /**
         * Generate a synthetic ECG signal with well-defined PQRST patterns.
         *
         * For reliable R-peak detection, the signal consists of:
         * 1. Sharp R-peak spikes (high amplitude, narrow width) for the detector
         * 2. P, Q, S, T waveforms at known offsets for interval testing
         *
         * The R-peak must survive the 5-15 Hz bandpass filter, so it uses
         * a very narrow Gaussian (sigma=1.5 samples) with high amplitude.
         */
        fun syntheticEcg(
            numBeats: Int = 15,
            rrMs: Float = 800f,
            noiseLevel: Float = 3f,
            sampleRate: Int = SR,
        ): ShortArray {
            val rrSamples = (rrMs / 1000f * sampleRate).toInt()
            val totalSamples = (numBeats + 1) * rrSamples
            val signal = FloatArray(totalSamples)

            for (b in 0 until numBeats) {
                val base = b * rrSamples

                // R peak — very sharp, very tall (survives bandpass + energy)
                addGaussian(signal, signal.size, base, 1200f, 1.5f)

                // Q wave — small negative ~25ms before R
                addGaussian(signal, signal.size, base - (sampleRate * 0.025f).toInt(), -150f, 2f)

                // S wave — negative ~20ms after R
                addGaussian(signal, signal.size, base + (sampleRate * 0.02f).toInt(), -180f, 2f)

                // P wave — small positive ~100ms before R
                addGaussian(signal, signal.size, base - (sampleRate * 0.1f).toInt(), 80f, 4f)

                // T wave — broader positive ~220ms after R
                addGaussian(signal, signal.size, base + (sampleRate * 0.22f).toInt(), 120f, 6f)
            }

            // Add noise (small relative to signal)
            for (i in signal.indices) {
                signal[i] = signal[i] + (Math.random().toFloat() - 0.5f) * noiseLevel
            }

            return ShortArray(signal.size) {
                signal[it].coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat()).toInt().toShort()
            }
        }

        private fun addGaussian(
            signal: FloatArray,
            size: Int,
            center: Int,
            amplitude: Float,
            sigmaSamples: Float,
        ) {
            val sigma2 = sigmaSamples * sigmaSamples
            for (i in -30..30) {
                val idx = center + i
                if (idx < 0 || idx >= size) continue
                val x = i.toFloat()
                signal[idx] = signal[idx] + amplitude * kotlin.math.exp(-(x * x) / (2f * sigma2))
            }
        }
    }

    @Test
    fun `analyze returns empty stats for empty signal`() {
        val analyzer = EcgIntervalAnalyzer(SR)
        val result = analyzer.analyze(ShortArray(0))
        assertEquals(0, result.beatCount)
        assertEquals(0, result.rr.count)
    }

    @Test
    fun `analyze detects beats in synthetic signal`() {
        val signal = syntheticEcg(numBeats = 10, rrMs = 800f)
        val analyzer = EcgIntervalAnalyzer(SR)
        val result = analyzer.analyze(signal)
        assertTrue("Expected beats detected, got ${result.beatCount}", result.beatCount > 0)
    }

    @Test
    fun `analyze computes R-R interval statistics`() {
        val signal = syntheticEcg(numBeats = 15, rrMs = 800f, noiseLevel = 5f)
        val analyzer = EcgIntervalAnalyzer(SR)
        val result = analyzer.analyze(signal)

        assertTrue("Expected R-R intervals, got count=${result.rr.count}", result.rr.count > 0)
        if (result.rr.count > 0) {
            assertNotNull(result.rr.avgMs)
            // R-R should be close to 800ms
            assertTrue(
                "Expected avg RR ~800ms, got ${result.rr.avgMs}ms",
                result.rr.avgMs!! > 600f && result.rr.avgMs!! < 1000f,
            )
        }
    }

    @Test
    fun `analyze computes PR interval`() {
        val signal = syntheticEcg(numBeats = 15, rrMs = 800f, noiseLevel = 5f)
        val analyzer = EcgIntervalAnalyzer(SR)
        val result = analyzer.analyze(signal)
        assertTrue("Expected PR intervals, got count=${result.pr.count}", result.pr.count > 0)
    }

    @Test
    fun `analyze computes QT and QTc intervals`() {
        val signal = syntheticEcg(numBeats = 15, rrMs = 800f, noiseLevel = 5f)
        val analyzer = EcgIntervalAnalyzer(SR)
        val result = analyzer.analyze(signal)

        assertTrue("Expected QT intervals, got count=${result.qt.count}", result.qt.count > 0)
        if (result.qt.count > 0) {
            assertNotNull(result.qt.avgMs)
            // QT should be shorter than RR (typically ~300-400ms at 75 BPM)
            assertTrue("Expected QT < 600ms, got ${result.qt.avgMs}ms", result.qt.avgMs!! < 600f)
        }
    }

    @Test
    fun `analyze computes QRS duration`() {
        val signal = syntheticEcg(numBeats = 15, rrMs = 800f, noiseLevel = 5f)
        val analyzer = EcgIntervalAnalyzer(SR)
        val result = analyzer.analyze(signal)

        assertTrue("Expected QRS intervals, got count=${result.qrs.count}", result.qrs.count > 0)
        if (result.qrs.count > 0) {
            assertNotNull(result.qrs.avgMs)
            // QRS is typically 60-120 ms
            assertTrue("Expected QRS < 200ms, got ${result.qrs.avgMs}ms", result.qrs.avgMs!! < 200f)
        }
    }

    @Test
    fun `analyze computes PQ interval`() {
        val signal = syntheticEcg(numBeats = 15, rrMs = 800f, noiseLevel = 5f)
        val analyzer = EcgIntervalAnalyzer(SR)
        val result = analyzer.analyze(signal)
        assertTrue("Expected PQ intervals, got count=${result.pq.count}", result.pq.count > 0)
    }

    @Test
    fun `interval reliability check`() {
        val signal = syntheticEcg(numBeats = 3, rrMs = 800f)
        val analyzer = EcgIntervalAnalyzer(SR, minBeatCount = 5)
        val result = analyzer.analyze(signal)
        assertEquals(false, analyzer.isReliable(result))

        val signalLong = syntheticEcg(numBeats = 20, rrMs = 800f)
        val resultLong = analyzer.analyze(signalLong)
        assertEquals(true, analyzer.isReliable(resultLong))
    }
}
