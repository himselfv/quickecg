"""QRS-Guided Adaptive Filtering.

Pan-Tompkins algorithm to detect R-peaks, then selectively filter only
the non-QRS regions to preserve QRS complex shape.
"""

from __future__ import annotations

from typing import List, Tuple

import numpy as np
from scipy.signal import butter, filtfilt


# ── Pan-Tompkins QRS Detector ────────────────────────────────────────────────

def pan_tompkins(
    signal: np.ndarray,
    sample_rate: int = 300,
) -> np.ndarray:
    """Pan-Tompkins algorithm for QRS complex detection.

    Returns a boolean array: True where R-peaks are detected.

    Pipeline:
    1. Band-pass filter (5-15 Hz)
    2. Derivative
    3. Squaring
    4. Moving-window integration (20 ms)
    5. Adaptive thresholding
    6. Peak detection
    """
    nyq = sample_rate / 2.0

    # Step 1: Band-pass 5-15 Hz (Butterworth, order 2)
    b, a = butter(2, [5.0 / nyq, 15.0 / nyq], btype="band")
    bp = filtfilt(b, a, signal)

    # Step 2: Derivative
    deriv = np.diff(bp, prepend=bp[0])

    # Step 3: Squaring (non-linear enhancement)
    squared = deriv ** 2

    # Step 4: Moving window integration (20 ms)
    win = max(int(0.02 * sample_rate), 1)
    cumsum = np.cumsum(np.insert(squared, 0, 0))
    integrated = (cumsum[win:] - cumsum[:-win]) / win
    # Pad to original length
    integrated = np.concatenate([integrated[:1], integrated, integrated[-1:]])
    if len(integrated) > len(signal):
        integrated = integrated[:len(signal)]

    # Step 5: Adaptive thresholding
    signal_thresh = 0.125 * np.max(integrated)
    noise_thresh = 0.25 * signal_thresh

    # Step 6: Find peaks above signal_thresh with minimum spacing
    min_rr = int(0.25 * sample_rate)  # max 240 bpm = 250 ms between beats
    peaks: List[int] = []

    i = 0
    while i < len(integrated):
        # Look for local maximum in a 120 ms window ahead
        window_end = min(i + int(0.12 * sample_rate), len(integrated))
        window = integrated[i:window_end]

        if window.max() > signal_thresh and i > 0:
            # Candidate: find the local max in the window
            peak_local_idx = int(np.argmax(window))
            peak_idx = i + peak_local_idx
            peak_val = integrated[peak_idx]

            # Verify it's a local maximum (within ±3 samples or ±10 ms)
            search_range = max(int(0.01 * sample_rate), 3)
            left_min = max(0, peak_idx - search_range)
            right_max = min(len(integrated), peak_idx + search_range + 1)
            is_local_max = True
            for k in range(left_min, peak_idx):
                if integrated[k] >= peak_val:
                    is_local_max = False
                    break
            for k in range(peak_idx + 1, right_max):
                if integrated[k] >= peak_val:
                    is_local_max = False
                    break

            if is_local_max:
                peaks.append(peak_idx)

                # Update thresholds
                signal_thresh = 0.875 * signal_thresh + 0.125 * peak_val
                noise_thresh = 0.5 * noise_thresh + 0.25 * peak_val

        # Advance: always move at least 1 sample forward
        if peaks:
            last_peak = peaks[-1]
            next_i = max(last_peak + min_rr, i + 1)
        else:
            next_i = i + 1

        i = next_i

    # Build boolean mask
    is_peak = np.zeros(len(signal), dtype=bool)
    for p in peaks:
        if 0 <= p < len(is_peak):
            is_peak[p] = True

    # Fallback: if no peaks found, use simple amplitude-based detection
    if not is_peak.any():
        threshold = np.percentile(np.abs(signal), 90)
        candidates = np.abs(signal) > threshold
        is_peak = _find_local_peaks_mask(candidates.astype(float), min_distance=15)

    return is_peak


def _find_local_peaks_mask(signal: np.ndarray, min_distance: int = 15) -> np.ndarray:
    """Find local maxima as boolean mask. Vectorized."""
    result = np.zeros_like(signal, dtype=bool)
    # Use a simple sliding window: a point is a peak if it's larger than its neighbors
    for d in range(1, min_distance + 1):
        left = np.roll(signal, d)
        right = np.roll(signal, -d)
        result = result | ((signal > left) & (signal > right) & (signal > 0))
    return result


# ── QRS-Guided Adaptive Filtering ────────────────────────────────────────────

QRS_PROTECTION_MS = 60  # 60 ms around each R-peak to protect


def qrs_adaptive_filter(
    signal: np.ndarray,
    sample_rate: int,
    qrs_peaks: np.ndarray,
    lowpass_hz: float = 35.0,
) -> np.ndarray:
    """Apply filtering only to non-QRS regions.

    Parameters
    ----------
    signal : input signal
    sample_rate : sampling frequency
    qrs_peaks : boolean array of R-peak locations
    lowpass_hz : low-pass cutoff for non-QRS regions (default 35 Hz)
    """
    nyq = sample_rate / 2.0
    b, a = butter(4, lowpass_hz / nyq, btype="low")
    filtered = filtfilt(b, a, signal)

    protection_samples = int(QRS_PROTECTION_MS * sample_rate / 1000)
    protected = np.zeros(len(signal), dtype=bool)
    for idx in np.where(qrs_peaks)[0]:
        start = max(0, idx - protection_samples)
        end = min(len(signal), idx + protection_samples)
        protected[start:end] = True

    result = signal.copy()
    result[~protected] = filtered[~protected]
    return result


def qrs_adaptive_filter_auto(
    signal: np.ndarray,
    sample_rate: int,
    lowpass_hz: float = 35.0,
) -> Tuple[np.ndarray, np.ndarray]:
    """Run QRS-guided adaptive filtering with automatic QRS detection.

    Returns (filtered_signal, r_peaks_boolean).
    """
    peaks = pan_tompkins(signal, sample_rate)
    filtered = qrs_adaptive_filter(signal, sample_rate, peaks, lowpass_hz)
    return filtered, peaks


# ── ──

if __name__ == "__main__":
    import pathlib
    import sys
    sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent))
    from utils import load_session_by_id

    session = load_session_by_id(1)
    sig = session.samples_a

    filtered, peaks = qrs_adaptive_filter_auto(sig, session.sample_rate)
    print(f"Detected {peaks.sum()} R-peaks in {len(peaks)} samples ({session.duration_sec}s recording)")
    print(f"Estimated HR: {60.0 * peaks.sum() / session.duration_sec:.1f} bpm")
