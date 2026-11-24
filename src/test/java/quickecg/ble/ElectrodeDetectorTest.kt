package quickecg.ble

import quickecg.processing.bandPass
import quickecg.processing.dwtDenoise
import quickecg.processing.Utils
import quickecg.processing.Utils.ElectrodeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElectrodeDetectorTest {

    @Test
    fun `flatline single channel detected as disconnected`() {
        val decoded = listOf(shortArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        val status = Utils.analyze(decoded, 300, forConnect = true)

        assertEquals(1, status.channels.size)
        assertEquals(ElectrodeState.DISCONNECTED, status.channels[0].state)
        assertFalse(status.allConnected)
    }

    @Test
    fun `stable signal with variance detected as connected`() {
        val decoded = listOf(shortArrayOf(-100, -80, -50, -20, 0, 20, 50, 80, 100, 50))
        val status = Utils.analyze(decoded, 300, forConnect = true)

        assertEquals(ElectrodeState.CONNECTED, status.channels[0].state)
        assertTrue(status.allConnected)
    }

    @Test
    fun `constant signal detected as disconnected`() {
        val decoded = listOf(shortArrayOf(500, 500, 500, 500, 500,
                                          500, 500, 500, 500, 500))
        val status = Utils.analyze(decoded, 300, forConnect = true)

        // Constant signal has MAD=0 -> disconnected (no signal activity)
        assertEquals(ElectrodeState.DISCONNECTED, status.channels[0].state)
        assertFalse(status.allConnected)
    }

    @Test
    fun `heavy noise detected as connected`() {
        val decoded = listOf(shortArrayOf(-2000, 3000, -1500, 4000, -2500,
                                          3500, -1000, 2000, -3000, 2500))
        val status = Utils.analyze(decoded, 300, forConnect = true)

        assertTrue(status.allConnected)
        assertEquals(ElectrodeState.CONNECTED, status.channels[0].state)
    }

    @Test
    fun `6-lead dual channel both must be connected`() {
        val leadA = shortArrayOf(-100, -80, -50, -20, 0)
        val leadB = shortArrayOf(0, 0, 0, 0, 0)
        val decoded = listOf(leadA, leadB)

        val status = Utils.analyze(decoded, 300, forConnect = true)

        assertEquals(2, status.channels.size)
        assertFalse(status.allConnected)
    }

    @Test
    fun `null electrode analysis is not ready for capture`() {
        val analysis: Utils.ElectrodeAnalysis? = null
        assertFalse(analysis?.allConnected == true)
    }

    // SignalProcessing unit tests

    @Test
    fun `spMadReturnsZeroForFlatSignal`() {
        val samples = floatArrayOf(5f, 5f, 5f, 5f, 5f)
        assertEquals(0f, Utils.mad(samples), 0.001f)
    }

    @Test
    fun `spMadReturnsPositiveForVaryingSignal`() {
        val samples = floatArrayOf(-10f, 0f, 10f, -5f, 5f)
        val mad = Utils.mad(samples)
        assertTrue(mad > 0f)
    }

    @Test
    fun `spCleanReturnsNonNullOrSameLengthArray`() {
        val raw = FloatArray(300) { it.toFloat() }
        val clean = Utils.clean(raw, 300)
        assertNotNull(clean)
        assertEquals(300, clean.size)
    }

    @Test
    fun `spBandPassReturnsSameLength`() {
        val samples = floatArrayOf(1f, 2f, 3f, 4f, 5f)
        val result = bandPass(samples, 300)
        assertEquals(samples.size, result.size)
    }

    @Test
    fun `spDwtDenoiseHandlesShortSignals`() {
        val raw = floatArrayOf(1f, 2f, 3f)
        val result = dwtDenoise(raw, 300)
        assertNotNull(result)
    }

    @Test
    fun `spAnalyzeDetectsDisconnectedFlatline`() {
        val channels = listOf(shortArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        val result = Utils.analyze(channels, 300, forConnect = true)
        assertEquals(ElectrodeState.DISCONNECTED, result.channels[0].state)
        assertFalse(result.allConnected)
    }

    @Test
    fun `spAnalyzeDetectsConnectedSignal`() {
        val channels = listOf(shortArrayOf(-500, 500, -500, 500, -500,
                                           500, -500, 500, -500, 500))
        val result = Utils.analyze(channels, 300, forConnect = true)
        assertEquals(ElectrodeState.CONNECTED, result.channels[0].state)
        assertTrue(result.allConnected)
    }

    private fun makeEcgSamples(count: Int): ShortArray {
        // Simulate ECG-like activity (alternating peaks)
        return ShortArray(count) { i ->
            when (i % 5) {
                0 -> 0
                1 -> -800
                2 -> 1200
                3 -> -400
                4 -> 600
                else -> 0
            }.toShort()
        }
    }

    // ── ElectrodeDetector instance tests (generic) ───────────────────────────

    @Test
    fun `genericDetectorBasicFlow`() {
        val detector = ElectrodeDetector(300, 1)
        // Push some ECG-like samples
        (0 until 30).forEach { _ ->
            detector.addSamples(listOf(makeEcgSamples(10)))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        // ECG signal has enough variance for MAD-based CONNECTED
        assertEquals(ElectrodeState.CONNECTED, status!!.channels[0].state)
    }

    @Test
    fun `genericDetectorFlatlineIsDisconnected`() {
        val detector = ElectrodeDetector(300, 1)
        (0 until 30).forEach { _ ->
            detector.addSamples(listOf(shortArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        assertEquals(ElectrodeState.DISCONNECTED, status!!.channels[0].state)
    }

    @Test
    fun `genericDetectorSetRequiredChannels`() {
        val detector = ElectrodeDetector(300, 2)
        val flat = shortArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        (0 until 30).forEach { _ ->
            detector.addSamples(listOf(makeEcgSamples(10), flat))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        // With both channels, channel B flat → allConnected = false
        assertFalse(status!!.allConnected)
        // Require only 1 channel — need to re-add samples to recompute
        detector.setRequiredChannels(1)
        detector.addSamples(listOf(makeEcgSamples(10), flat))
        assertTrue(detector.electrodeStatus!!.allConnected)
    }

    @Test
    fun `genericDetectorResetClearsState`() {
        val detector = ElectrodeDetector(300, 1)
        (0 until 30).forEach { _ ->
            detector.addSamples(listOf(makeEcgSamples(10)))
        }
        assertNotNull(detector.electrodeStatus)
        detector.reset()
        // reset() clears buffers and nulls status
        assertNull(detector.electrodeStatus)
        // Re-add samples to verify it works after reset
        detector.addSamples(listOf(makeEcgSamples(10)))
        assertNotNull(detector.electrodeStatus)
        assertEquals(ElectrodeState.CONNECTED, detector.electrodeStatus!!.channels[0].state)
    }

    @Test
    fun `genericDetectorDualChannelIndependentAnalysis`() {
        val detector = ElectrodeDetector(300, 2)
        val flat = shortArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        (0 until 30).forEach { _ ->
            detector.addSamples(listOf(makeEcgSamples(10), flat))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        assertEquals(2, status!!.channels.size)
        assertEquals(ElectrodeState.CONNECTED, status.channels[0].state)
        assertEquals(ElectrodeState.DISCONNECTED, status.channels[1].state)
    }
}
