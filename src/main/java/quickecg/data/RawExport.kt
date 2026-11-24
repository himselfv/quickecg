package quickecg.data

import android.app.Activity.MODE_PRIVATE
import android.content.Context
import android.net.Uri
import android.util.Log
import quickecg.data.model.RecordingMeta
import quickecg.data.model.RecordingStatus
import quickecg.ui.MainActivity.Companion.TAG
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Handles import/export of raw recording data as ZIP archives.
 * Export creates a .zip with .raw + companion .json inside.
 * Import accepts ZIP files (backwards-compatible with raw files).
 */
object RawExport {

    fun exportFileName(meta: RecordingMeta): String {
        val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date(meta.timestamp))
        return "ecg_$ts"
    }

    fun stageFile(context: Context, name: String): File {
        val dir = File(context.cacheDir, "exports").also { it.mkdirs() }
        return File(dir, name)
    }

    // ── Export ───────────────────────────────────────────────────────────

    /**
     * Export a recording as a ZIP archive containing the raw data file and a companion JSON.
     * The zip is written to [uri] via ContentResolver.
     */
    fun exportToZip(context: Context, meta: RecordingMeta, uri: Uri) {
        val rawFile = File(meta.rawFile)
        val rawBytes = rawFile.readBytes()
        val jsonBytes = RecordingIndex.toJson(meta).toByteArray()
        val baseName = exportFileName(meta) // "ecg_yyyymmdd_HHMM"

        context.contentResolver.openOutputStream(uri)?.use { outStream ->
            ZipOutputStream(outStream).use { zipOut ->
                // Add raw file entry
                zipOut.putNextEntry(ZipEntry("$baseName.raw"))
                zipOut.write(rawBytes)
                zipOut.closeEntry()
                // Add companion JSON entry
                zipOut.putNextEntry(ZipEntry("$baseName.json"))
                zipOut.write(jsonBytes)
                zipOut.closeEntry()
            }
        }
    }


    // ── Import ───────────────────────────────────────────────────────────

    /**
     * Read an imported file (ZIP or raw) and return extracted bytes + optional companion JSON.
     * For ZIPs: extracts the .raw and .json entries.
     * For raw files: returns the raw bytes with null companion JSON.
     * Companion JSON is null for raw files or ZIPs without a .json entry (backwards-compatible).
     */
    fun readImportedRawFile(context: Context, uri: Uri): Pair<ByteArray, String?> {
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: return Pair(ByteArray(0), null)

        // Peek at magic bytes to detect zip vs raw
        val peek = inputStream.readBytes()
        inputStream.close()

        // ZIP: magic bytes 0x50 0x4B (PK\x03\x04)
        if (peek.size >= 4 && peek[0].toInt() == 0x50 && peek[1].toInt() == 0x4B) {
            return extractFromZip(context, uri)
        }

        // Otherwise: raw file
        return Pair(peek, null)
    }

    /**
     * Extract .raw and .json entries from a ZIP file at [uri].
     * Returns Pair(rawBytes, jsonString) — JSON is null if no .json entry exists.
     */
    private fun extractFromZip(context: Context, uri: Uri): Pair<ByteArray, String?> {
        var rawBytes: ByteArray? = null
        var jsonText: String? = null

        context.contentResolver.openInputStream(uri)?.use { input ->
            java.util.zip.ZipInputStream(input).use { zipIn ->
                var entry: ZipEntry? = zipIn.nextEntry
                while (entry != null) {
                    if (entry.name.endsWith(".raw")) {
                        rawBytes = zipIn.readBytes()
                    } else if (entry.name.endsWith(".json")) {
                        jsonText = zipIn.bufferedReader().readText()
                    }
                    zipIn.closeEntry()
                    entry = zipIn.nextEntry
                }
            }
        }

        // Fallback: if no .raw found, use entire zip content as raw bytes
        return Pair(rawBytes ?: ByteArray(0), jsonText)
    }


    /**
     * Build a [RecordingMeta] from extracted raw bytes and optional companion JSON.
     * Used by import flow after [readImportedRawFile] has extracted data from a ZIP or raw file.
     */
    fun buildImportMeta(rawBytes: ByteArray, companionJson: String?): RecordingMeta? {
        if (rawBytes.size < 10) return null

        val magic = byteArrayOf('K'.code.toByte(), 'R'.code.toByte(), 'D'.code.toByte(), 0x01)
        if (rawBytes[0] != magic[0] || rawBytes[1] != magic[1] ||
            rawBytes[2] != magic[2] || rawBytes[3] != magic[3]) {
            return null
        }

        val modeDigit = rawBytes[4].toInt() and 0xFF
        val sampleRate = rawBytes[5].toInt() and 0xFF or ((rawBytes[6].toInt() and 0xFF) shl 8)
        val channelCount = rawBytes[7].toInt() and 0xFF
        val payloadSize = rawBytes.size - 10
        val sampleCount = payloadSize / (2 * channelCount)
        val durationMs = (sampleCount * 1000L / sampleRate).coerceAtLeast(1000L)

        // Parse companion JSON if present
        var deviceSerial: String? = null
        var bpm: Float? = null
        var title = ""
        var comments = ""

        if (companionJson != null) {
            try {
                val meta = RecordingIndex.fromJson(companionJson)
                deviceSerial = meta.deviceSerial
                bpm = meta.bpm
                title = meta.title
                comments = meta.comments
            } catch (e: Exception) {
                // Invalid JSON — ignore, proceed with raw header info only
                Log.d(TAG, "Invalid companion JSON: ${e.message}")
            }
        }

        return RecordingMeta(
            id = System.currentTimeMillis(),
            timestamp = System.currentTimeMillis(),
            durationMs = durationMs,
            sampleRate = sampleRate,
            channelCount = channelCount,
            sampleCount = sampleCount,
            rawFile = "", // filled in after copy
            status = RecordingStatus.COMPLETE,
            deviceSerial = deviceSerial,
            bpm = bpm,
            title = title,
            comments = comments,
        )
    }

    /**
     * Import a recording: save raw bytes to internal storage and register in the index.
     * Returns the final [RecordingMeta].
     */
    fun importRawBytesWithMeta(context: Context, bytes: ByteArray, meta: RecordingMeta): RecordingMeta {
        val rawPath = saveImportedBytes(context, bytes)
        val finalMeta = meta.copy(rawFile = rawPath)
        RecordingIndex(context).add(finalMeta)
        return finalMeta
    }

    /**
     * Save raw bytes to the app's internal recordings directory.
     */
    private fun saveImportedBytes(context: Context, bytes: ByteArray): String {
        val dir = context.getDir("recordings", MODE_PRIVATE)
        val file = File(dir, "${System.currentTimeMillis()}_import.raw")
        file.writeBytes(bytes)
        return file.absolutePath
    }

}
