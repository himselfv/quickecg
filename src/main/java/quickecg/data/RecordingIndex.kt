package quickecg.data

import android.content.Context
import quickecg.data.model.RecordingMeta
import quickecg.data.model.RecordingStatus
import quickecg.recording.RawFileFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * JSON-based index for recording metadata.
 * Maintains a list.json file in the recordings directory.
 * Uses org.json (shipped with Android).
 */
class RecordingIndex(private val context: Context) {

    companion object {
        private const val RECORDINGS_DIR = "recordings"
        private const val INDEX_FILE = "list.json"

        fun toJson(meta: RecordingMeta): String {
            return JSONObject().apply {
                put("id", meta.id)
                put("timestamp", meta.timestamp)
                put("durationMs", meta.durationMs)
                put("sampleRate", meta.sampleRate)
                put("channelCount", meta.channelCount)
                put("sampleCount", meta.sampleCount)
                put("rawFile", meta.rawFile)
                put("status", meta.status.name)
                put("deviceSerial", meta.deviceSerial ?: "")
                put("bpm", meta.bpm ?: JSONObject.NULL)
                put("title", meta.title)
                put("comments", meta.comments)
            }.toString()
        }

        fun fromJson(json: String): RecordingMeta {
            val obj = JSONObject(json)

            val status = try {
                RecordingStatus.valueOf(obj.optString("status", "COMPLETE"))
            } catch (e: Exception) {
                RecordingStatus.COMPLETE
            }

            return RecordingMeta(
                id = obj.optLong("id"),
                timestamp = obj.optLong("timestamp"),
                durationMs = obj.optLong("durationMs"),
                sampleRate = obj.optInt("sampleRate", 300),
                channelCount = obj.optInt("channelCount", 1),
                sampleCount = obj.optInt("sampleCount", 0),
                rawFile = obj.optString("rawFile", ""),
                status = status,
                deviceSerial = obj.optString("deviceSerial", "").takeUnless { it.isEmpty() },
                bpm = if (obj.isNull("bpm")) null else obj.optDouble("bpm", Double.NaN).toFloat(),
                title = obj.optString("title", ""),
                comments = obj.optString("comments", "")
            )
        }

        fun parseJsonArray(json: String): List<String> {
            val arr = JSONArray(json)
            val items = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                items.add(arr.getJSONObject(i).toString())
            }
            return items
        }

        fun save(list: List<RecordingMeta>, file: File) {
            val arr = JSONArray()
            for (meta in list) {
                arr.put(JSONObject(toJson(meta)))
            }
            file.writeText(arr.toString(2))
        }
    }

    private val recordingsDir: File
        get() = context.getDir(RECORDINGS_DIR, Context.MODE_PRIVATE)

    private val indexFile: File
        get() = File(recordingsDir, INDEX_FILE)

    private fun load(): List<RecordingMeta> {
        return try {
            if (!indexFile.exists()) return emptyList()
            val json = indexFile.readText().trim()
            if (json.isEmpty()) return emptyList()
            parseJsonArray(json)
                .mapNotNull { jsonStr -> try { fromJson(jsonStr) } catch (e: Exception) { null } }
                .sortedByDescending { it.timestamp }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getAll(): List<RecordingMeta> = load()

    fun add(meta: RecordingMeta) {
        val list = load().toMutableList()
        list.add(meta)
        save(list, indexFile)
    }

    fun delete(id: Long): Boolean {
        val all = load()
        all.find { it.id == id }?.rawFile?.let { RawFileFormat.delete(it) }
        save(all.filter { it.id != id }, indexFile)
        return true
    }

    fun latest(): RecordingMeta? = load().firstOrNull()

    fun upsert(meta: RecordingMeta) {
        val list = load().filter { it.id != meta.id }.toMutableList()
        list.add(meta)
        save(list, indexFile)
    }
}
