package quickecg.data.model

object Recording {
    //Value scale used in internal recording format.
    const val SAMPLES_PER_MV = 3276.8f

    /** Produce a human-readable mode label from channel/sample-rate alone. */
    fun textLabelForMode(channelCount: Int, sampleRate: Int): String =
        when (channelCount) {
            1 -> "$sampleRate Hz"
            2 -> when (sampleRate) {
                300 -> "6-lead 300Hz"
                600 -> "6-lead 600Hz"
                else -> "2-lead $sampleRate Hz"
            }
            else -> "$channelCount-ch $sampleRate Hz"
        }
}

/**
 * Metadata for a recorded ECG session.
 */
data class RecordingMeta(
    val id: Long = 0L,
    val timestamp: Long = 0L,
    val durationMs: Long = 0L,
    val sampleRate: Int = 0,
    val channelCount: Int = 0,
    val sampleCount: Int = 0,
    val rawFile: String = "",
    val status: RecordingStatus = RecordingStatus.COMPLETE,
    val deviceSerial: String? = null,
    val bpm: Float? = null,
    val title: String = "",
    val comments: String = ""
)

enum class RecordingStatus { COMPLETE, ABORTED, REJECTED }

/**
 * Complete recording data for playback/review.
 */
data class RecordingData(
    val meta: RecordingMeta,
    val samplesA: List<Short>,
    val samplesB: List<Short>? = null
)
