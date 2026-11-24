package quickecg.recording

import android.content.Context
import quickecg.data.model.RecordingData
import quickecg.data.model.RecordingMeta
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Raw ECG file format (version 1).
 *
 * Header (10 bytes):
 *   [0-3]  Magic: 'K','R','D', 0x01
 *   [4]    Mode digit: '1'..'4' (deprecated)
 *   [5-6]  Sample rate: UInt16 LE (e.g. 300 or 600)
 *   [7]    Channel count: 1 or 2
 *   [8-9]  Reserved (0x00 0x00)
 *
 * Payload: interleaved Int16 LE samples.
 *   1-channel: A0, A1, A2, ...
 *   2-channel: A0, B0, A1, B1, ...
 */
object RawFileFormat {

    private const val DIR = "recordings"
    private val MAGIC = byteArrayOf('K'.code.toByte(), 'R'.code.toByte(), 'D'.code.toByte(), 0x01)
    const val HEADER_SIZE = 10

    fun open(context: Context, sampleRate: Int, channelCount: Int): Handle {
        val dir = context.getDir(DIR, Context.MODE_PRIVATE)
        val file = File(dir, "${UUID.randomUUID()}.raw")
        val stream = FileOutputStream(file)
        writeHeader(stream, sampleRate, channelCount)
        return Handle(System.currentTimeMillis(), file, stream)
    }

    /**
     * Read a raw file. Returns null if the file is missing, unreadable, or has an invalid header.
     */
    fun read(path: String, meta: RecordingMeta): RecordingData? = runCatching {
        val bytes = File(path).readBytes()
        if (bytes.size < HEADER_SIZE) return null
        if (bytes[0] != MAGIC[0] || bytes[1] != MAGIC[1] ||
            bytes[2] != MAGIC[2] || bytes[3] != MAGIC[3]) return null

        val channelCount = bytes[7].toInt() and 0xFF
        val payload = bytes.copyOfRange(HEADER_SIZE, bytes.size)
        deinterleave(payload, channelCount, meta)
    }.getOrNull()

    /**
     * Read a raw file without needing metadata first. Returns null on failure.
     */
    fun read(path: String): RecordingData? = runCatching {
        val bytes = File(path).readBytes()
        if (bytes.size < HEADER_SIZE) return null
        if (bytes[0] != MAGIC[0] || bytes[1] != MAGIC[1] ||
            bytes[2] != MAGIC[2] || bytes[3] != MAGIC[3]) return null

        val channelCount = bytes[7].toInt() and 0xFF
        val payload = bytes.copyOfRange(HEADER_SIZE, bytes.size)
        deinterleave(payload, channelCount, RecordingMeta())
    }.getOrNull()

    fun listAll(context: Context): List<String> {
        val dir = context.getDir(DIR, Context.MODE_PRIVATE)
        return dir.listFiles()
            ?.filter { it.name.endsWith(".raw") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { it.absolutePath }
            .orEmpty()
    }

    fun delete(path: String) { runCatching { File(path).delete() } }

    /** Rewrite a 2-channel file in place as 1-channel, keeping only stream A. */
    fun dropChannelB(path: String) {
        val bytes = File(path).readBytes()
        if (bytes.size < HEADER_SIZE || (bytes[7].toInt() and 0xFF) != 2) return
        val sampleRate = (bytes[5].toInt() and 0xFF) or ((bytes[6].toInt() and 0xFF) shl 8)
        val tmp = File("$path.tmp")
        FileOutputStream(tmp).use { out ->
            writeHeader(out, sampleRate, 1)
            var i = HEADER_SIZE
            while (i + 4 <= bytes.size) {          // frame: A lo, A hi, B lo, B hi
                out.write(bytes, i, 2)
                i += 4
            }
        }
        if (!tmp.renameTo(File(path))) throw java.io.IOException("Failed to replace $path")
    }

    fun writeHeader(stream: FileOutputStream, sampleRate: Int, channelCount: Int) {
        stream.write(MAGIC)
        stream.write('0'.code)       // '1'..'4' - deprecated
        val srBuf = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(sampleRate.toShort()).array()
        stream.write(srBuf)
        stream.write(channelCount)
        stream.write(0); stream.write(0)                 // reserved
    }

    private fun deinterleave(data: ByteArray, channelCount: Int, meta: RecordingMeta): RecordingData {
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val frameCount = data.size / (2 * channelCount)
        val a = ShortArray(frameCount)
        val b = if (channelCount > 1) ShortArray(frameCount) else null
        for (i in 0 until frameCount) {
            a[i] = buf.short
            if (b != null) b[i] = buf.short
        }
        return RecordingData(meta = meta, samplesA = a.toList(), samplesB = b?.toList())
    }

    class Handle(
        val id: Long,
        private val file: File,
        val stream: FileOutputStream
    ) {
        val path: String get() = file.absolutePath

        fun writeSamples(decoded: List<ShortArray>) {
            for (i in 0 until decoded[0].size) {
                for (ch in decoded.indices) {
                    val s = decoded[ch][i]
                    stream.write(s.toInt() and 0xFF)
                    stream.write(s.toInt() ushr 8 and 0xFF)
                }
            }
        }

        fun close() { runCatching { stream.flush(); stream.close() } }

        fun delete() { runCatching { stream.close() }; file.delete() }
    }
}
