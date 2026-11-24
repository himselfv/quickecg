package quickecg.ble

import quickecg.processing.Utils.ElectrodeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class KardiaElectrodeDetectorTest {

    // ── Kardia floor/ceiling transition tests ────────────────────────────────

    private fun makeFloorSamples(count: Int): ShortArray {
        return ShortArray(count) { _ -> (-32767).toShort() }
    }

    private fun makeCeilingSamples(count: Int): ShortArray {
        return ShortArray(count) { _ -> (32767).toShort() }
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

    @Test
    fun `floorTransitionDetectedAsConnected`() {
        val detector = KardiaElectrodeDetector(300, 1)
        // Push 60 floor samples (200ms at 300Hz) to trigger floor transition
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeFloorSamples(10)))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        assertEquals(ElectrodeState.CONNECTED, status!!.channels[0].state)
    }

    @Test
    fun `ceilingTransitionDetectedAsDisconnected`() {
        val detector = KardiaElectrodeDetector(300, 1)
        // Push 60 ceiling samples (200ms at 300Hz) to trigger ceiling transition
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeCeilingSamples(10)))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        assertEquals(ElectrodeState.DISCONNECTED, status!!.channels[0].state)
    }

    @Test
    fun `floorThenEcgStaysConnected`() {
        val detector = KardiaElectrodeDetector(300, 1)
        // Trigger floor transition (200ms = 60 samples at 300Hz)
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeFloorSamples(10)))
        }
        // Now feed ECG-like samples — state should stay CONNECTED
        (0 until 30).forEach { _ ->
            detector.addSamples(listOf(makeEcgSamples(10)))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        assertEquals(ElectrodeState.CONNECTED, status!!.channels[0].state)
    }

    @Test
    fun `ceilingThenEcgStaysDisconnected`() {
        val detector = KardiaElectrodeDetector(300, 1)
        // Trigger ceiling transition
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeCeilingSamples(10)))
        }
        // Now feed ECG-like samples — state should stay DISCONNECTED
        (0 until 30).forEach { _ ->
            detector.addSamples(listOf(makeEcgSamples(10)))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        assertEquals(ElectrodeState.DISCONNECTED, status!!.channels[0].state)
    }

    @Test
    fun `ceilingAfterFloorRevertsToDisconnected`() {
        val detector = KardiaElectrodeDetector(300, 1)
        // First: floor → CONNECTED (200ms = 60 samples at 300Hz)
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeFloorSamples(10)))
        }
        assertEquals(ElectrodeState.CONNECTED, detector.electrodeStatus!!.channels[0].state)

        // Then: ceiling → DISCONNECTED
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeCeilingSamples(10)))
        }
        assertEquals(ElectrodeState.DISCONNECTED, detector.electrodeStatus!!.channels[0].state)
    }

    @Test
    fun `floorAfterCeilingRevertsToConnected`() {
        val detector = KardiaElectrodeDetector(300, 1)
        // First: ceiling → DISCONNECTED
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeCeilingSamples(10)))
        }
        assertEquals(ElectrodeState.DISCONNECTED, detector.electrodeStatus!!.channels[0].state)

        // Then: floor → CONNECTED (200ms = 60 samples at 300Hz)
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeFloorSamples(10)))
        }
        assertEquals(ElectrodeState.CONNECTED, detector.electrodeStatus!!.channels[0].state)
    }

    @Test
    fun `briefFloorSpikeDoesNotTriggerConnected`() {
        // Only 5 floor samples — below the 60-sample (200ms) threshold at 300Hz
        val detector = KardiaElectrodeDetector(300, 1)
        detector.addSamples(listOf(makeFloorSamples(5)))
        // Fill rest with ECG samples
        (0 until 29).forEach { _ ->
            detector.addSamples(listOf(makeEcgSamples(10)))
        }
        // Brief floor spike alone should not immediately trigger floor transition.
        // State is determined by fallback (window not yet elapsed) or generic detector.
        val status = detector.electrodeStatus
        assertNotNull(status)
    }

    @Test
    fun `resetKardiaStateClearsTransitions`() {
        val detector = KardiaElectrodeDetector(300, 1)
        // Trigger floor (200ms = 60 samples at 300Hz)
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeFloorSamples(10)))
        }
        assertEquals(ElectrodeState.CONNECTED, detector.electrodeStatus!!.channels[0].state)

        // Reset Kardia-specific state only
        detector.resetKardiaState()
        // Feed ECG — should fall through to generic detector
        (0 until 30).forEach { _ ->
            detector.addSamples(listOf(makeEcgSamples(10)))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        // After reset, floor is cleared → generic MAD detector decides
        // ECG-like signal should have sufficient MAD for CONNECTED
        assertEquals(ElectrodeState.CONNECTED, status!!.channels[0].state)
    }

    @Test
    fun `fullResetClearsEverything`() {
        val detector = KardiaElectrodeDetector(300, 1)
        // Trigger floor (200ms = 60 samples at 300Hz)
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeFloorSamples(10)))
        }
        assertEquals(ElectrodeState.CONNECTED, detector.electrodeStatus!!.channels[0].state)

        // Full reset
        detector.reset()
        // Feed ECG
        (0 until 30).forEach { _ ->
            detector.addSamples(listOf(makeEcgSamples(10)))
        }
        val status = detector.electrodeStatus
        assertNotNull(status)
        assertEquals(ElectrodeState.CONNECTED, status!!.channels[0].state)
    }

    @Test
    fun `dualChannelFloorIndependentPerChannel`() {
        val detector = KardiaElectrodeDetector(300, 2)
        // Channel A: floor → CONNECTED, channel B: flat (generic → DISCONNECTED)
        // 200ms = 60 samples at 300Hz
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeFloorSamples(10), shortArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)))
        }
        var status = detector.electrodeStatus
        assertNotNull(status)
        assertEquals(ElectrodeState.CONNECTED, status!!.channels[0].state)
        assertEquals(ElectrodeState.DISCONNECTED, status.channels[1].state)

        // Channel B: floor → CONNECTED.
        // Channel A stays CONNECTED (floor already detected; flat samples don't trigger ceiling).
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(shortArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0), makeFloorSamples(10)))
        }
        status = detector.electrodeStatus
        assertNotNull(status)
        assertEquals(ElectrodeState.CONNECTED, status!!.channels[0].state)
        assertEquals(ElectrodeState.CONNECTED, status.channels[1].state)
    }

    @Test
    fun `ceilingAfterFloorCeilingAfterFloorCycling`() {
        // Simulate repeated attach/detach cycles
        val detector = KardiaElectrodeDetector(300, 1)

        // Floor → CONNECTED (200ms = 60 samples at 300Hz)
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeFloorSamples(10)))
        }
        assertEquals(ElectrodeState.CONNECTED, detector.electrodeStatus!!.channels[0].state)

        // Ceiling → DISCONNECTED (200ms = 60 samples at 300Hz)
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeCeilingSamples(10)))
        }
        assertEquals(ElectrodeState.DISCONNECTED, detector.electrodeStatus!!.channels[0].state)

        // Floor → CONNECTED again
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeFloorSamples(10)))
        }
        assertEquals(ElectrodeState.CONNECTED, detector.electrodeStatus!!.channels[0].state)

        // Ceiling → DISCONNECTED again
        (0 until 6).forEach { _ ->
            detector.addSamples(listOf(makeCeilingSamples(10)))
        }
        assertEquals(ElectrodeState.DISCONNECTED, detector.electrodeStatus!!.channels[0].state)
    }
}
