package quickecg.ble

import java.security.MessageDigest
import java.util.UUID

/*
Shared BLE protocol specifics. Might be useful for other BLE devices, then should be rehosted neutrally.
*/
object BleProtocol {
    val DEVICE_INFO_UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
    val BATTERY_UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    val SERIAL_UUID = UUID.fromString("00002A25-0000-1000-8000-00805f9b34fb")
    val FIRMWARE_UUID = UUID.fromString("00002A26-0000-1000-8000-00805f9b34fb")
    val HARDWARE_UUID = UUID.fromString("00002A27-0000-1000-8000-00805f9b34fb")
    val BATTERY_LEVEL_UUID = UUID.fromString("00002A19-0000-1000-8000-00805f9b34fb")
}

/**
 * Kardia 6L protocol implementation.
 *
 * Trigger command: "M{mode} K{key}"
 * where key = "K" + first 16 chars of SHA256("Triangle" + deviceName)
 *
 * See /proto/kardia6l-protocol-analysis.md for details.
 */
object KardiaProtocol {
    val KARDIA_SERVICE_UUID = UUID.fromString("AC060001-328C-A28F-9846-5A8AA212661B")
    val KARDIA_CMD_UUID     = UUID.fromString("AC060002-328C-A28F-9846-5A8AA212661B")
    val KARDIA_ECG_UUID     = UUID.fromString("AC060003-328C-A28F-9846-5A8AA212661B")

    enum class CaptureMode(
        val triggerCode: String,
        val label: String,
        val sampleRate: Int,
        val channelCount: Int
    ) {
        SINGLE_LEAD_300HZ("M1", "1-lead 300Hz", 300, 1),
        DUAL_LEAD_300HZ("M2", "6-lead 300Hz", 300, 2),
        SINGLE_LEAD_600HZ("M3", "1-lead 600Hz", 600, 1),
        DUAL_LEAD_600HZ("M4", "6-lead 600Hz", 600, 2);

        companion object {
            fun fromTriggerCode(code: String) = values().find { it.triggerCode == code }
        }
    }

    // Compute the unlock key from the device's advertised name.
    // SHA256("Triangle" + deviceName), take first 16 hex chars, prepend "K".
    fun computeKey(deviceName: String): String {
        val input = "Triangle$deviceName"
        val hash = sha256(input)
        return "K" + hash.take(16)
    }

    // Build the trigger payload.
    // Example: "M2 Kfe566a6b91c2f71a"
    fun buildTrigger(mode: CaptureMode, deviceName: String): ByteArray {
        val key = computeKey(deviceName)
        return "${mode.triggerCode} $key".encodeToByteArray()
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(input.encodeToByteArray())
        return hash.joinToString("") { "%02x".format(it) }
    }


    const val BYTES_PER_NOTIFICATION = 20
    const val SAMPLES_PER_NOTIFICATION = 10

    /**
     * Decode a single raw 20-byte ECG notification payload into channel samples.
     * Notification payload format (20 bytes):
     *   10 × Int16 little-endian values
     *
     * 1-lead mode: all 10 sequential samples from a single electrode pair
     * 6-lead mode: 5 interleaved pairs [A0, B0, A1, B1, A2, B2, A3, B3, A4, B4]
     *              even indices = Lead A, odd indices = Lead B
     * TODO: What we should do instead is to just dump all 10-sample packets into a queue,
     *   and take out either 1 or 2 samples per step from the other side, not this overengineered madness.
     *   And we should move this collection to either BleManager or RecordingManager so that clients can just subscribe on electrode updates or something.
     *
     * @return list of sample arrays, one per channel
     */
    fun decodePacket(payload: ByteArray, mode: KardiaProtocol.CaptureMode): List<ShortArray> {
        require(payload.size == BYTES_PER_NOTIFICATION) {
            "Expected $BYTES_PER_NOTIFICATION bytes, got ${payload.size}"
        }

        val samples = ShortArray(SAMPLES_PER_NOTIFICATION)
        for (i in 0 until SAMPLES_PER_NOTIFICATION) {
            val offset = i * 2
            val lo = payload[offset].toInt() and 0xFF
            val hi = payload[offset + 1].toInt() and 0xFF
            samples[i] = (lo or (hi shl 8)).toShort()
        }

        return when (mode) {
            KardiaProtocol.CaptureMode.SINGLE_LEAD_300HZ,
            KardiaProtocol.CaptureMode.SINGLE_LEAD_600HZ -> {
                // All 10 sequential samples from one channel
                listOf(samples)
            }
            KardiaProtocol.CaptureMode.DUAL_LEAD_300HZ,
            KardiaProtocol.CaptureMode.DUAL_LEAD_600HZ -> {
                // Interleaved pairs: even=Lead A, odd=Lead B
                val a = ShortArray(SAMPLES_PER_NOTIFICATION / 2)
                val b = ShortArray(SAMPLES_PER_NOTIFICATION / 2)
                for (i in 0 until SAMPLES_PER_NOTIFICATION / 2) {
                    a[i] = samples[i * 2]     // even index → Lead A
                    b[i] = samples[i * 2 + 1] // odd index → Lead B
                }
                listOf(a, b)
            }
        }
    }


    /**
     * I'm not sure anyone uses the following functions or they have been written just in case.
     * But let's keep them just for reference.
     */

    // Sample value range from the device.
    // Full 16-bit signed range, but device uses ~76%: -25000 to +25000.
    const val ADC_MIN = Short.MIN_VALUE
    const val ADC_MAX = Short.MAX_VALUE
    const val TYPICAL_MIN = -25000
    const val TYPICAL_MAX = 25000
    const val SAMPLES_PER_MV = 3276.8f

    // Normalize a sample to float range [-1.0, 1.0] based on typical values.
    // Use raw values for accurate display; adjust scaling if needed.
    fun normalize(sample: Short): Float {
        return sample.toFloat() / TYPICAL_MAX
    }

    // Check if a single sample is within expected range (not clipped or corrupted).
    fun isSampleValid(sample: Short): Boolean {
        return sample >= TYPICAL_MIN && sample <= TYPICAL_MAX
    }
}
