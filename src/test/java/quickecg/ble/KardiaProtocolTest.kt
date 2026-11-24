package quickecg.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KardiaProtocolTest {

    @Test
    fun `computeKey returns K prefix + 16 hex chars`() {
        val key = KardiaProtocol.computeKey("Kardia 6L")
        assertTrue(key.startsWith("K"))
        assertEquals(17, key.length) // K + 16 chars
        // Rest should be hex
        assertTrue(key.drop(1).all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `same device name always produces same key`() {
        val key1 = KardiaProtocol.computeKey("Kardia 6L")
        val key2 = KardiaProtocol.computeKey("Kardia 6L")
        assertEquals(key1, key2)
    }

    @Test
    fun `different device names produce different keys`() {
        val key1 = KardiaProtocol.computeKey("Kardia 6L")
        val key2 = KardiaProtocol.computeKey("Kardia 6LXXXXX")
        // Very high probability they differ (SHA256)
        assertTrue(key1 != key2)
    }

    @Test
    fun `buildTrigger produces correct format`() {
        val trigger =
            KardiaProtocol.buildTrigger(KardiaProtocol.CaptureMode.SINGLE_LEAD_300HZ, "Kardia 6L")
        val text = String(trigger)
        assertTrue(text.startsWith("M1 K"))
    }

    @Test
    fun `buildTrigger uses correct mode codes`() {
        val modes = mapOf(
            KardiaProtocol.CaptureMode.SINGLE_LEAD_300HZ to "M1",
            KardiaProtocol.CaptureMode.DUAL_LEAD_300HZ to "M2",
            KardiaProtocol.CaptureMode.SINGLE_LEAD_600HZ to "M3",
            KardiaProtocol.CaptureMode.DUAL_LEAD_600HZ to "M4"
        )

        for ((mode, expected) in modes) {
            val trigger = KardiaProtocol.buildTrigger(mode, "Kardia 6L")
            val text = String(trigger)
            assertTrue("Expected $expected for $mode but got: $text", text.startsWith("$expected K"))
        }
    }
}
