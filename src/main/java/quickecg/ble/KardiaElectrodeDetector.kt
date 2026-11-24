package quickecg.ble

import quickecg.processing.bandPass
import quickecg.processing.Utils
import kotlin.math.abs

/**
 * Kardia 6L-specific electrode detector extending [ElectrodeDetector] with
 * floor/ceiling transition detection.
 *
 * Kardia 6L has a device-specific electrode state trait:
 * - **Detach**: channel spikes to the ceiling (>= ~24000) for >= ~200ms
 * - **Attach**: channel floors (<= -24000) for >= 200ms before climbing to baseline
 * The jumps are likely inevitable given the design, but the thresholds are empiric.
 *
 * Detection logic per channel:
 *   1. Floor/ceiling transitions (definitive Kardia behavior)
 *      - Floor transition → CONNECTED (state stays until ceiling is seen)
 *      - Ceiling transition → DISCONNECTED (state stays until floor is seen)
 *      - ECG signals CANNOT trigger a ceiling transition once floor is detected
 *   2. Initialization fallback (if transition missed):
 *      stable DC + sufficient MAD + positive kurtosis → CONNECTED
 *   3. Generic MAD/clipping (for non-Kardia fallback or within init window)
 */
class KardiaElectrodeDetector(
    sampleRate: Int,
    channelCount: Int,
) : ElectrodeDetector(sampleRate, channelCount) {

    companion object {
        private const val TAG = "KardiaElectrodeDetector"

        // Floor/ceiling detection constants observed in reality
        const val FLOOR_THRESHOLD = -24000
        const val CEILING_THRESHOLD = 24000

        // How long samples must stay at floor/ceiling to confirm transition.
        // Both typically last ≥200ms.
        const val FLOOR_CONSECUTIVE_MS = 200
        const val CEILING_CONSECUTIVE_MS = 200

        // Initialization fallback window: if no floor/ceiling seen within this many seconds
        // of receiving data, try the fallback heuristic (stable DC + MAD + kurtosis).
        // Can happen if we missed the initial touch-jump when connecting.
        const val INIT_FALLBACK_WINDOW_S = 2f

        // Minimum MAD for fallback to consider signal "connected".
        // Higher than CONNECT_MAD_MIN (30) because we're on raw (unfiltered) data.
        const val INIT_FALLBACK_MIN_MAD = 50f
    }

    // ── Kardia floor/ceiling state (per channel) ──────────────────────────────

    /** Whether a floor transition has been detected (fingers placed) */
    private var detectedFloor = BooleanArray(channelCount)
    /** Whether a ceiling transition has been detected (electrode detached) */
    private var detectedCeiling = BooleanArray(channelCount)

    /** Consecutive sample count at floor for each channel. */
    private var floorSamplesSince = IntArray(channelCount)
    /** Consecutive sample count at ceiling for each channel. */
    private var ceilingSamplesSince = IntArray(channelCount)

    /** Sample index of last floor event (for comparison when both transitions seen). */
    private var lastFloorSampleIdx = IntArray(channelCount)
    /** Sample index of last ceiling event (for comparison when both transitions seen). */
    private var lastCeilingSampleIdx = IntArray(channelCount)

    /**
     * Push new samples into the rolling buffers, detect Kardia floor/ceiling transitions,
     * then recompute electrode status via the base class.
     */
    override fun addSamples(decoded: List<ShortArray>) {
        // Advance sample counter for init fallback timing
        sampleCounter += decoded[0].size

        // Detect Kardia floor/ceiling transitions per channel
        detectFloorCeilingTransition(decoded[0], 0)
        if (decoded.size > 1) detectFloorCeilingTransition(decoded[1], 1)

        // Delegate to base class for buffer management and status computation
        super.addSamples(decoded)
    }

    /**
     * Detect floor/ceiling transitions for a single Kardia channel.
     *
     * A sample at the floor (≤ -FLOOR_THRESHOLD) is added to the floor streak;
     * a sample at the ceiling (≥ CEILING_THRESHOLD) is added to the ceiling streak.
     * If the streak exceeds the configured duration, the transition is committed.
     * Non-floor/ceiling samples reset both streaks.
     */
    private fun detectFloorCeilingTransition(samples: ShortArray, chIdx: Int) {
        val floorSamplesNeeded = (FLOOR_CONSECUTIVE_MS * sampleRate / 1000).coerceAtLeast(1)
        val ceilingSamplesNeeded = (CEILING_CONSECUTIVE_MS * sampleRate / 1000).coerceAtLeast(1)

        for (s in samples) {
            val isFloor = s.toInt() <= FLOOR_THRESHOLD
            val isCeiling = s.toInt() >= CEILING_THRESHOLD

            if (isFloor || isCeiling) {
                // At an extreme: extend the matching streak, reset the other
                if (isFloor) {
                    floorSamplesSince[chIdx]++
/*                    if (ceilingSamplesSince[chIdx] > 0) {
                        Log.d(TAG, "ch#" + chIdx.toString() + " ceiling drop after: "+ceilingSamplesSince[chIdx].toString())
                    }*/
                    ceilingSamplesSince[chIdx] = 0
//                    Log.d(TAG, "ch#" + chIdx.toString() + " flooring: "+samples.joinToString( ", " ))
                } else {
                    ceilingSamplesSince[chIdx]++
/*                    if (floorSamplesSince[chIdx] > 0) {
                        Log.d(TAG, "ch#" + chIdx.toString() + " floor drop after: "+floorSamplesSince[chIdx].toString())
                    }*/
                    floorSamplesSince[chIdx] = 0
//                    Log.d(TAG, "ch#" + chIdx.toString() + " ceiliing: "+samples.joinToString( ", " ))
                }

                // Check for committed floor transition
                if (isFloor && floorSamplesSince[chIdx] >= floorSamplesNeeded) {
                    detectedFloor[chIdx] = true
                    lastFloorSampleIdx[chIdx] = sampleCounter
                    floorSamplesSince[chIdx] = floorSamplesNeeded // clamp
//                    Log.d(TAG, "ch#" + chIdx.toString()+" floor")
                }

                // Check for committed ceiling transition
                if (isCeiling && ceilingSamplesSince[chIdx] >= ceilingSamplesNeeded) {
                    detectedCeiling[chIdx] = true
                    lastCeilingSampleIdx[chIdx] = sampleCounter
                    ceilingSamplesSince[chIdx] = ceilingSamplesNeeded // clamp
//                    Log.d(TAG, "ch#" + chIdx.toString()+" ceiling")
                }
            } else {
/*                if (ceilingSamplesSince[chIdx] > 0) {
                    Log.d(TAG, "ch#" + chIdx.toString() + " ceiling drop after: "+ceilingSamplesSince[chIdx].toString())
                }
                if (floorSamplesSince[chIdx] > 0) {
                    Log.d(TAG, "ch#" + chIdx.toString() + " floor drop after: "+floorSamplesSince[chIdx].toString())
                }*/
                // Not at an extreme: reset both streaks
                floorSamplesSince[chIdx] = 0
                ceilingSamplesSince[chIdx] = 0
            }
        }
    }

    /**
     * Override to add Kardia-specific floor/ceiling transition detection before
     * falling back to the generic MAD/clipping detector.
     */
    override fun detectStateForChannel(
        window: ShortArray,
        madVal: Float,
        idx: Int,
        totalSampleCount: Int,
    ): Utils.ElectrodeState {
        // ── Kardia floor/ceiling transitions ──
        // Once a floor or ceiling has been observed, the state is locked:
        // only the opposite transition can change it.
        if (detectedFloor[idx] && detectedCeiling[idx]) {
            // Both transitions detected: the more recent one wins
            return if (lastFloorSampleIdx[idx] > lastCeilingSampleIdx[idx])
                Utils.ElectrodeState.CONNECTED
            else
                Utils.ElectrodeState.DISCONNECTED
        }
        if (detectedCeiling[idx]) return Utils.ElectrodeState.DISCONNECTED
        if (detectedFloor[idx]) return Utils.ElectrodeState.CONNECTED

        //If we're here, no floor or ceiling condition has yet been observed.
        // ── Initialization fallback ──

/*
        // No definitive transition yet. If we've had enough data, try fallback.
        // This does not work well. But the fallback to generic detection sort of works.
        val hasData = bufA.size + bufB.size > 0
        if (hasData) {
            val elapsedSamples = totalSampleCount - lastFloorSampleIdx[idx] - lastCeilingSampleIdx[idx]
            val elapsedSec = elapsedSamples.toFloat() / sampleRate

            if (elapsedSec >= INIT_FALLBACK_WINDOW_S) {
                val fallback = computeFallback(window, idx)
                if (fallback != null) return fallback.state
            }
        }*/

        // ── Generic MAD/clipping detector (base class) ──
        return super.detectStateForChannel(window, madVal, idx, totalSampleCount)
    }

    /**
     * Reset Kardia floor/ceiling detection state.
     * Called when the device mode changes or a new session starts.
     */
    fun resetKardiaState() {
        detectedFloor.fill(false)
        detectedCeiling.fill(false)
        floorSamplesSince.fill(0)
        ceilingSamplesSince.fill(0)
        lastFloorSampleIdx.fill(0)
        lastCeilingSampleIdx.fill(0)
    }

    override fun reset() {
        super.reset()
        resetKardiaState()
    }

    // ── Initialization fallback ───────────────────────────────────────────────

    /**
     * Fallback heuristic for initialization: detect connected state when
     * we haven't seen a floor/ceiling transition within the init window.
     *
     * Heuristic: stable DC offset + sufficient signal MAD + positive kurtosis
     * (indicating a peaked/ECG-like distribution rather than flat noise).
     *
     * Returns null if not enough data or conditions not met.
     */
    private fun computeFallback(window: ShortArray, idx: Int): Utils.ChannelAnalysis? {
        if (window.size < sampleRate) return null // need at least ~1s of data

        val floats = FloatArray(window.size) { window[it].toFloat() }
        val mean = floats.average().toFloat()

        // Stable DC: offset within ±500 of the mean
        if (abs(mean) > 500f) return null

        // Sufficient MAD on raw data (noise floor for disconnected is typically < 50)
        val devFromMean = FloatArray(window.size) { abs(floats[it] - mean) }
        devFromMean.sort()
        val rawMad = devFromMean[devFromMean.size / 2]
        if (rawMad < INIT_FALLBACK_MIN_MAD) return null

        // Positive kurtosis on bandpass-filtered signal: peaked distribution
        val filtered = bandPass(floats, sampleRate)
        val kurt = Utils.excessKurtosis(filtered)

        return Utils.ChannelAnalysis(
            index = idx,
            state = if (kurt > 0f) Utils.ElectrodeState.CONNECTED else Utils.ElectrodeState.DISCONNECTED,
            dcOffset = mean,
            mad = rawMad,
            min = window.minOrNull()?.toFloat() ?: Short.MIN_VALUE.toFloat(),
            max = window.maxOrNull()?.toFloat() ?: Short.MAX_VALUE.toFloat(),
            crestFactor = Utils.crestFactor(filtered),
            kurtosis = kurt,
            estimatedBpm = null,
        )
    }
}
