"""Baseline Wander Removal methods.

Two approaches:
1. Cascaded Median Filtering (200 ms → 600 ms)
2. Linear-phase FIR high-pass (0.5 Hz)

Each method returns the baseline-corrected signal (raw minus estimated baseline).
"""

from __future__ import annotations

from typing import Optional

import numpy as np
from scipy.ndimage import median_filter as nd_median_filter
from scipy.signal import firwin, filtfilt, lfilter, kaiserord


# ── 1. Cascaded Median Filter ────────────────────────────────────────────────

def median_baseline_wander(signal: np.ndarray, sample_rate: int) -> np.ndarray:
    """Remove baseline wander via cascaded median filters.

    Step 1: 200 ms median filter — removes P-waves and QRS complexes.
    Step 2: 600 ms median filter on the result — isolates the baseline.
    Returns original signal minus the estimated baseline.
    """
    # Window sizes in samples
    win200 = int(0.2 * sample_rate)
    win600 = int(0.6 * sample_rate)
    # Ensure odd window sizes (required by median_filter)
    win200 = win200 | 1
    win600 = win600 | 1

    # Pass 1: 200 ms median filter
    filtered_200 = nd_median_filter(signal, size=win200)
    # Pass 2: 600 ms median filter to isolate baseline
    baseline = nd_median_filter(filtered_200, size=win600)
    return signal - baseline


# ── 2. FIR High-Pass Filter ─────────────────────────────────────────────────

def fir_highpass_baseline_wander(
    signal: np.ndarray,
    sample_rate: int,
    cutoff: float = 0.5,
    transition: float = 0.2,
) -> np.ndarray:
    """Remove baseline wander with a linear-phase FIR high-pass filter.

    Uses kaiser window design. Linear phase prevents ST-segment distortion.

    Parameters
    ----------
    signal : input ECG (raw or μV, units don't matter for FIR)
    sample_rate : sampling frequency in Hz
    cutoff : high-pass cutoff frequency in Hz (default 0.5)
    transition : transition bandwidth in Hz (default 0.2)
    """
    nyq = sample_rate / 2.0
    normalized_cutoff = cutoff / nyq

    # Adaptive transition bandwidth: shorter signals need wider transitions
    min_signal_len = len(signal)
    # Ensure transition is wide enough for filtfilt to work (padlen defaults to max(10*len(taps), 10*max(den)))
    max_taps = 301  # reasonable max for short signals
    min_transition = sample_rate / (min_signal_len * 3)  # transition must be fraction of signal length

    # Estimate filter order
    attenuation = 40  # dB (moderate for ECG)
    effective_transition = max(transition, min_transition)
    n_taps = int(np.ceil((attenuation - 7.95) / (14.36 * (effective_transition / nyq)))) + 1
    n_taps = n_taps | 1  # ensure odd (required for high-pass)
    n_taps = min(n_taps, max_taps)

    # If still too long for the signal, use median filter instead
    if n_taps > min_signal_len // 3:
        # Fallback to median filter (already fast enough for baseline)
        return median_baseline_wander(signal, sample_rate)

    taps = firwin(
        n_taps,
        cutoff=normalized_cutoff,
        pass_zero="highpass",
        window=("kaiser", _kaiser_beta(attenuation)),
    )
    # Apply filter with zero-phase forwarding-backward filtering to remove phase shift
    return _filtfilt(signal, taps)


def _kaiser_beta(attenuation: float) -> float:
    """Kaiser window beta parameter from desired attenuation."""
    if attenuation > 50:
        return 0.1102 * (attenuation - 8.7)
    elif attenuation >= 21:
        return 0.5842 * (attenuation - 21) ** 0.4 + 0.07886 * (attenuation - 21)
    else:
        return 0.0


# ── Lightweight helpers (no scipy.signal dependency for medfilt1) ────────────

def _filtfilt(signal: np.ndarray, taps: np.ndarray) -> np.ndarray:
    """Forward-backward filtering to achieve zero-phase response."""
    return filtfilt(taps, [1.0], signal)


# ── ──

# Quick self-test when run directly
if __name__ == "__main__":
    import sys
    sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent))
    from utils import load_session_by_id, plot_signal

    session = load_session_by_id(1)
    sig = session.samples_a

    median_clean = median_baseline_wander(sig, session.sample_rate)
    fir_clean = fir_highpass_baseline_wander(sig, session.sample_rate, cutoff=0.5)

    from utils import zoom_region
    zoom_region(session, median_clean, t_start=5, t_end=10,
                save_path="signal_proc/plots/baseline_median_zoom.png", title="Median cascaded")
    zoom_region(session, fir_clean, t_start=5, t_end=10,
                save_path="signal_proc/plots/baseline_fir_zoom.png", title="FIR HP 0.5Hz")

    print("Plots saved to signal_proc/plots/")
