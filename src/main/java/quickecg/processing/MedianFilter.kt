package quickecg.processing

/**
 * Sliding-window median filter (border-replicated edges).
 *
 * Pads both ends with the border sample so every output position sees a full
 * window of [windowSize] elements.  A sorted array is seeded once for position 0,
 * then slides by removing the outgoing value and inserting the incoming value via
 * binary-search + arraycopy — O(n·w) total with fast native memory moves.
 */
fun medianFilter(signal: FloatArray, windowSize: Int): FloatArray {
    require(windowSize >= 1 && windowSize % 2 == 1) { "windowSize must be odd and >= 1, got $windowSize" }

    val n = signal.size
    if (n == 0) return FloatArray(0)
    if (windowSize == 1) return signal.clone()

    val half = windowSize / 2

    // Border-replicate padding so every output index sees a full window.
    val padded = FloatArray(n + 2 * half)
    for (i in 0 until half) padded[i] = signal[0]
    signal.copyInto(padded, half)
    for (i in n + half until padded.size) padded[i] = signal[n - 1]

    // Sorted buffer — always holds exactly windowSize elements in order.
    val sorted = FloatArray(windowSize)
    for (i in 0 until windowSize) insertSorted(sorted, padded[i], i)

    val result = FloatArray(n)
    result[0] = sorted[half]

    for (i in 1 until n) {
        removeSorted(sorted, padded[i - 1], windowSize)
        insertSorted(sorted, padded[i + windowSize - 1], windowSize - 1)
        result[i] = sorted[half]
    }

    return result
}

/**
 * Insert [value] into the first [count] slots of [array] (which are sorted),
 * shifting elements right to make room. Uses binary search for the insertion point.
 */
private fun insertSorted(array: FloatArray, value: Float, count: Int) {
    // Binary search for insertion point
    var lo = 0
    var hi = count - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (array[mid] < value) {
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    // Shift elements right and insert
    if (lo < count) {
        System.arraycopy(array, lo, array, lo + 1, count - lo)
    }
    array[lo] = value
}

/**
 * Remove one instance of [value] from the first [count] slots of [array] (which
 * are sorted), shifting elements left to fill the gap. Uses binary search to find
 * the value.
 */
private fun removeSorted(array: FloatArray, value: Float, count: Int) {
    // Binary search for the value
    var lo = 0
    var hi = count - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        when {
            array[mid] < value -> lo = mid + 1
            array[mid] > value -> hi = mid - 1
            else -> {
                // Found — shift remaining elements left
                if (mid + 1 < count) {
                    System.arraycopy(array, mid + 1, array, mid, count - 1 - mid)
                }
                return
            }
        }
    }
    // Value not found — should not happen in a correctly maintained window.
}
