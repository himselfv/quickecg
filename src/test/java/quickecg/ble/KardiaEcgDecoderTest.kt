package quickecg.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KardiaEcgDecoderTest {

    private fun buildPayload(vararg shorts: Short): ByteArray {
        val bytes = ByteArray(shorts.size * 2)
        shorts.forEachIndexed { i, v ->
            bytes[i * 2] = v.toByte()
            bytes[i * 2 + 1] = (v.toInt() ushr 8).toByte()
        }
        return bytes
    }

    @Test
    fun `decodePacket 1-lead notification returns single channel with 10 samples`() {
        val payload = buildPayload(0, 1, 2, 3, 4, 5, 6, 7, 8, 9)

        val result =
            KardiaProtocol.decodePacket(payload, KardiaProtocol.CaptureMode.SINGLE_LEAD_300HZ)

        assertEquals(1, result.size)
        assertEquals(10, result[0].size)
        for (i in 0 until 10) {
            assertEquals(i.toLong(), result[0][i].toLong())
        }
    }

    @Test
    fun `decodePacket 6-lead interleaved splits into two channels`() {
        // Build payload: [A0, B0, A1, B1, A2, B2, A3, B3, A4, B4]
        val payload = buildPayload(
            100, 1000, 200, 2000, 300, 3000, 400, 4000, 500, 5000
        )

        val result =
            KardiaProtocol.decodePacket(payload, KardiaProtocol.CaptureMode.DUAL_LEAD_300HZ)

        assertEquals(2, result.size)
        assertEquals(5, result[0].size) // Lead A
        assertEquals(5, result[1].size) // Lead B

        // Check interleaving
        assertEquals(100L, result[0][0].toLong())
        assertEquals(200L, result[0][1].toLong())
        assertEquals(300L, result[0][2].toLong())
        assertEquals(400L, result[0][3].toLong())
        assertEquals(500L, result[0][4].toLong())
        assertEquals(1000L, result[1][0].toLong())
        assertEquals(2000L, result[1][1].toLong())
        assertEquals(3000L, result[1][2].toLong())
        assertEquals(4000L, result[1][3].toLong())
        assertEquals(5000L, result[1][4].toLong())
    }

    @Test
    fun `decodePacket rejects wrong payload size`() {
        val shortPayload = ByteArray(10)
        try {
            KardiaProtocol.decodePacket(shortPayload, KardiaProtocol.CaptureMode.SINGLE_LEAD_300HZ)
            assertTrue("Should have thrown", false)
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `decodePacket handles negative values correctly`() {
        val values = shortArrayOf(
            -1000, -2000, -3000, -4000, -5000,
            -6000, -7000, -8000, -9000, -10000
        )
        val payload = buildPayload(*values)

        val result =
            KardiaProtocol.decodePacket(payload, KardiaProtocol.CaptureMode.SINGLE_LEAD_300HZ)

        for (i in values.indices) {
            assertEquals(values[i].toLong(), result[0][i].toLong())
        }
    }
}
