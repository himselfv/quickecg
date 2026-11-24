package quickecg.processing

import org.json.JSONObject
import java.io.File
import kotlin.math.abs

object PythonFixups {

    // ── Python cross-validation helpers ───────────────────────────────

    public fun projectRoot(): File {
        // In Gradle unit tests, CWD is the module directory (app/).
        // Walk up to find the project root (dir containing app/ and signal_proc/).
        var dir = File(".").canonicalFile
        while (dir != null && !File(dir, "signal_proc").exists()) {
            dir = dir.parentFile ?: break
        }
        return dir ?: File(".").canonicalFile
    }

    public fun scriptPath(scriptName: String): File {
        return File(projectRoot(), "signal_proc/"+scriptName)
    }

    /**
     * Find the Python executable, preferring the project venv.
     * Falls back to system 'python' if no venv is found.
     */
    private fun pythonExe(): String {
        val venvScript = File(projectRoot(), ".venv/Scripts/python.exe")
        val venvUnix = File(projectRoot(), ".venv/bin/python")
        return when {
            venvScript.isFile -> venvScript.canonicalPath
            venvUnix.isFile -> venvUnix.canonicalPath
            else -> "python"
        }
    }

    public fun runPythonTestScript(
        scriptName: String,
        vararg args: String
    ): JSONObject {
        val script = scriptPath(scriptName)
        require(script.exists()) { "Python script not found: ${script.canonicalPath}" }
        val pyExe = pythonExe()

        val cmd = listOf(
            pyExe, script.canonicalPath,
        ) + args

        val process = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .start()
        val stdout = process.inputStream.readBytes()
            .toString(java.nio.charset.StandardCharsets.UTF_8)
        val exitCode = process.waitFor()
        require(exitCode == 0) { "Python script failed: exit=$exitCode\n$stdout" }

        val jsonLine = stdout.trim().split("\n").last { it.trim().startsWith("{") }
        return JSONObject(jsonLine)
    }

    public fun compareArrays(kotlinArr: FloatArray, pythonArr: List<Double>): Pair<Float, Float> {
        require(kotlinArr.size == pythonArr.size) {
            "Length mismatch: Kotlin=${kotlinArr.size}, Python=${pythonArr.size}"
        }
        var maxErr = 0f
        var sumErr = 0f
        for (i in kotlinArr.indices) {
            val err = abs(kotlinArr[i] - pythonArr[i].toFloat())
            if (err > maxErr) maxErr = err
            sumErr += err
        }
        return maxErr to (sumErr / kotlinArr.size)
    }

    public fun getProcessedA(json: JSONObject): List<Double> {
        val arr = json.getJSONArray("processed_a")
        return (0 until arr.length()).map { arr.getDouble(it) }
    }
}