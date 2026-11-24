package quickecg.fake

import quickecg.processing.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Simulates a Kardia 6L device for testing.
 * Streams a recorded ECG session instead of reading from a physical device.
 */
class FakeBleDevice(private val session: SessionData) {

    enum class State { DISCONNECTED, CONNECTED, STREAMING, DISCONNECTED_LATE }

    // Use Default dispatcher so the coroutine runs on a separate thread pool
    private val scope = CoroutineScope(Dispatchers.Default)
    private val _state = MutableStateFlow(State.DISCONNECTED)
    val state: MutableStateFlow<State> = _state

    // Large buffer so no emissions are lost before collection starts
    private val _sampleFlow = MutableSharedFlow<List<kotlin.ShortArray>>(extraBufferCapacity = Int.MAX_VALUE)
    val sampleFlow: SharedFlow<List<kotlin.ShortArray>> = _sampleFlow.asSharedFlow()

    private val _electrodeFlow = MutableSharedFlow<kotlin.Boolean>(extraBufferCapacity = Int.MAX_VALUE)
    val electrodeFlow: SharedFlow<Boolean> = _electrodeFlow.asSharedFlow()

    private var streamJob: Job? = null

    /**
     * Start streaming in a background coroutine.
     * Returns the Job so callers can join on completion.
     */
    fun startStreaming(): Job {
        streamJob = scope.launch {
            _state.value = State.STREAMING

            val samplesPerBatch = 10
            val samplesA = session.samplesA
            val samplesB = session.samplesB
            val totalBatches = samplesA.size / samplesPerBatch

            for (i in 0 until totalBatches) {
                if (!coroutineContext.isActive) break

                val start = i * samplesPerBatch
                val end = (start + samplesPerBatch).coerceAtMost(samplesA.size)

                val batchA = samplesA.subList(start, end).shortArray()
                val decoded = if (samplesB != null && samplesB.isNotEmpty()) {
                    val batchB = samplesB.subList(start, end).shortArray()
                    listOf(batchA, batchB)
                } else {
                    listOf(batchA)
                }

                _sampleFlow.emit(decoded)
                _electrodeFlow.emit(Utils.analyze(decoded, session.sampleRate).allConnected)
            }

            _state.value = State.DISCONNECTED
        }
        return streamJob!!
    }

    /**
     * Synchronous streaming for test use.
     * Emits all batches immediately into the flows.
     */
    fun streamSync(): Int {
        _state.value = State.STREAMING
        var count = 0
        val samplesPerBatch = 10
        val samplesA = session.samplesA
        val samplesB = session.samplesB
        val totalBatches = samplesA.size / samplesPerBatch

        for (i in 0 until totalBatches) {
            val start = i * samplesPerBatch
            val end = (start + samplesPerBatch).coerceAtMost(samplesA.size)

            val batchA = samplesA.subList(start, end).shortArray()
            val decoded = if (samplesB != null && samplesB.isNotEmpty()) {
                val batchB = samplesB.subList(start, end).shortArray()
                listOf(batchA, batchB)
            } else {
                listOf(batchA)
            }

            _sampleFlow.tryEmit(decoded)
            _electrodeFlow.tryEmit(Utils.analyze(decoded, session.sampleRate).allConnected)
            count++
        }

        _state.value = State.DISCONNECTED
        return count
    }

    fun disconnect() {
        streamJob?.cancel()
        _state.value = State.DISCONNECTED
    }
}

private fun List<Short>.shortArray(): ShortArray {
    return ShortArray(size) { i -> this[i] }
}
