package quickecg.fake

import org.json.JSONObject
import java.io.File

/**
 * Loaded ECG session data from JSON fixtures (synthetic recordings, see
 * signal_proc/generate_synthetic_sessions.py).
 * Use this format for all data-based testing.
 */
data class SessionData(
    val session: Int,
    val sampleRate: Int,
    val samplesA: List<Short>,
    val samplesB: List<Short>?,
    val timestamps: List<Float>
) {
    val channelCount: Int get() = if (samplesB != null && samplesB.isNotEmpty()) 2 else 1
    val durationSec: Float get() = timestamps.lastOrNull() ?: 0f

    public fun samplesAAsDouble(): List<Double> {
        return samplesA.map { it.toDouble() }
    }
}

/**
 * Load session data from JSON fixture files.
 */
object SessionLoader {
    public fun projectRoot(): File {
        // In unit tests, CWD might be the module directory instead of the project root.
        // Walk up to find the project root by its contents.
        var dir = File(System.getProperty("user.dir")!!)
        while (dir != null && !File(dir, "test_data").exists()) {
            dir = dir.parentFile ?: break
        }
        return dir ?: File(".").canonicalFile
    }

    private val SESSIONS_DIR = projectRoot().resolve(
        "test_data/ecg_sessions"
    )

    fun getSessionFiles() : List<File> {
        return SESSIONS_DIR.listFiles { _, name ->
            name.contains("ecg_session_") && name.endsWith(".json")
        }?.toList() ?: emptyList()
    }

    fun getSessionFile(num: Int): File? {
        val files = SESSIONS_DIR.listFiles { _, name ->
            name.contains("ecg_session_${num}_") && name.endsWith(".json")
        }?.toList() ?: emptyList()
        return if (files.isEmpty()) null else files[0]
    }

    fun needSessionFile(num: Int): File {
        val file = getSessionFile(num)
        if (file == null) {
            throw IllegalStateException("Session $num fixture not found in ${SESSIONS_DIR.absolutePath}")
        }
        return file
    }

    fun loadAll(): List<SessionData> {
        return (1..5).map { loadSession(it) }
    }

    fun loadSession(num: Int): SessionData {
        return loadSession(needSessionFile(num))
    }

    fun loadSession(path: File): SessionData {
        val data = JSONObject(path.readText())

        val sessionNum = data.getInt("session")
        val sampleRate = data.getInt("sample_rate")
        val samplesAjson = data.getJSONArray("samples_a")
        val samplesA = (0 until samplesAjson.length()).map { samplesAjson.getInt(it).toShort() }
        val samplesBjson = data.optJSONArray("samples_b")
        val samplesB = samplesBjson?.let{
            arr -> (0 until arr.length()).map { samplesBjson.getInt(it).toShort() }
        }
        val timestampsJson = data.getJSONArray("timestamps")
        val timestamps = (0 until timestampsJson.length()).map { timestampsJson.getDouble(it).toFloat() }
        return SessionData(sessionNum, sampleRate, samplesA, samplesB, timestamps)
    }

    //Shortcut for fixtures that just want the sample list
    fun loadSessionSamplesA(num: Int): List<Short> {
        return loadSession(num).samplesA
    }
    fun loadSessionSamplesA(path: File): List<Short> {
        return loadSession(path).samplesA
    }


}
