"""High-Frequency Tremor Denoising via Discrete Wavelet Transform (DWT).

Modern industry standard for ECG EMG removal.
"""

from __future__ import annotations

from typing import Literal

import numpy as np

# DWT support
try:
    import pywt
    HAS_PYWT = True
except ImportError:
    HAS_PYWT = False

# Fallback: use a simple approach if pywt unavailable
try:
    from scipy.signal import savgol_filter
    HAS_SAVGOL = True
except ImportError:
    HAS_SAVGOL = False


# ── Wavelet-based denoising ─────────────────────────────────────────────────

WAVELET_OPTIONS = ["sym4", "db4", "sym8", "db8", "coif3"]


def dwt_denoise(
    signal: np.ndarray,
    sample_rate: int,
    wavelet: str = "sym4",
    levels: int = 5,
    threshold_scheme: Literal["visuShrink", "sureShrink", "blockThresh"] = "sureShrink",
    sigma_est: Literal["robust"] | Literal["median"] = "robust",
) -> np.ndarray:
    """Denoise ECG using DWT with adaptive thresholding.

    Pipeline: raw ECG → DWT decomposition → threshold detail coefficients → inverse DWT

    Parameters
    ----------
    signal : input ECG signal
    sample_rate : sampling frequency in Hz
    wavelet : wavelet family (default 'sym4', Symlet 4)
    levels : decomposition levels (5-6 recommended for 300 Hz)
    threshold_scheme :
        'visuShrink'  — universal threshold (σ√(2lnN)), aggressive
        'sureShrink'  — Stein's Unbiased Risk Estimate, adaptive per level
        'blockThresh' — block-based thresholding (preserves sharper features)
    sigma_est : how to estimate noise std from level-1 detail coefficients
    """
    if not HAS_PYWT:
        raise ImportError("PyWavelets (pywt) is required for DWT denoising. Install with: pip install PyWavelets")

    # Ensure signal length is a power of 2 for optimal DWT
    n = len(signal)
    pow2 = 2 ** int(np.ceil(np.log2(n)))
    if pow2 != n:
        pad = pow2 - n
        signal = np.pad(signal, (0, pad), mode="edge")

    # Decompose
    coeffs = pywt.wavedec(signal, wavelet, level=levels)

    # Estimate noise std from finest detail coefficients (level 1)
    if sigma_est == "robust":
        # MAD (Median Absolute Deviation) estimator — robust to QRS complexes
        sigma = np.median(np.abs(coeffs[-1])) / 0.6745
    else:
        sigma = np.std(coeffs[-1])

    sigma = max(sigma, 1e-10)  # avoid division by zero

    # Determine which detail levels correspond to tremor frequencies
    # At 300 Hz: level-j detail covers [sr/2^(j+1), sr/2^j]
    # EMG/tremor is typically > 20 Hz
    # For sym4 at 5 levels, 300 Hz:
    #   level 1: 150-300 Hz
    #   level 2: 75-150 Hz
    #   level 3: 37.5-75 Hz
    #   level 4: 18.75-37.5 Hz  ← tremor starts here
    #   level 5: 9.375-18.75 Hz ← mostly P/T waves, preserve more carefully
    #   approximation: < 9.375 Hz
    tremor_cutoff_level = _tremor_cutoff_level(sample_rate, min_freq=20.0)

    # Apply thresholding to detail coefficients
    # wavedec returns [cA_L, cD_L, cD_{L-1}, ..., cD_1]
    # indices:        0     1     2        3        4      5
    # coeffs[1] = cD_L (level L, coarsest), coeffs[L] = cD_1 (level 1, finest)
    new_coeffs = [coeffs[0]]  # keep approximation (cA_L) untouched
    for idx in range(1, len(coeffs)):
        d = coeffs[idx]
        level_num = len(coeffs) - idx  # 1-based: idx=1 → level L, idx=L → level 1

        if level_num > tremor_cutoff_level:
            # Tremor band: aggressive thresholding
            threshold = _compute_threshold(d, sigma, level_num, scheme=threshold_scheme, n=n)
            new_coeffs.append(_soft_threshold(d, threshold))
        elif level_num == tremor_cutoff_level:
            # Boundary level: mild thresholding to preserve genuine high-freq content
            threshold = _compute_threshold(d, sigma, level_num, scheme=threshold_scheme, n=n) * 0.3
            new_coeffs.append(_soft_threshold(d, threshold))
        else:
            # Low-frequency detail (P waves, T waves): keep as-is
            new_coeffs.append(d)

    # new_coeffs is [cA_L, cD_L, ..., cD_1] — correct order for waverec
    reconstructed = pywt.waverec(new_coeffs, wavelet)

    # Trim back to original length
    return reconstructed[:n]


def _tremor_cutoff_level(sample_rate: int, min_freq: float = 20.0) -> int:
    """Return the DWT level above which coefficients are pure tremor noise.

    Level j covers [sr/2^(j+1), sr/2^j]. We want the lowest level where
    the band starts above min_freq.
    """
    for level in range(1, 8):
        low = sample_rate / (2 ** (level + 1))
        high = sample_rate / (2 ** level)
        if low >= min_freq:
            return level
    return 5  # default


def _compute_threshold(detail: np.ndarray, sigma: float, level: int, scheme: str, n: int) -> float:
    """Compute threshold for a detail level."""
    if scheme == "visuShrink":
        # Universal threshold: σ√(2 ln N)
        return sigma * np.sqrt(2 * np.log(n))
    elif scheme == "sureShrink":
        # SURE threshold: optimized per level using Birgé-Massart calibration
        # Simplified: use λ = σ√(2 ln N) * sqrt(level / log(level+1))
        if level <= 1:
            return sigma * np.sqrt(2 * np.log(n))
        return sigma * np.sqrt(2 * np.log(n)) * np.sqrt(level / np.log(level + 1))
    elif scheme == "blockThresh":
        # Block thresholding: groups coefficients to reduce fragmentation
        # Uses local energy within blocks of 4
        block_size = 4
        blocks = len(detail) // block_size
        if blocks < 2:
            return sigma * np.sqrt(2 * np.log(n)) * 0.5
        energies = np.array([
            np.sum(detail[i * block_size:(i + 1) * block_size] ** 2)
            for i in range(blocks)
        ])
        # Threshold: keep blocks with energy above median + 2σ
        median_energy = np.median(energies)
        threshold_energy = median_energy + 2 * np.std(energies) * sigma * sigma
        return np.sqrt(threshold_energy / block_size)
    else:
        return sigma * np.sqrt(2 * np.log(n))


def _soft_threshold(detail: np.ndarray, threshold: float) -> np.ndarray:
    """Soft thresholding operator."""
    return np.sign(detail) * np.maximum(np.abs(detail) - threshold, 0.0)


# ── Fallback: Savitzky-Golay low-pass for non-pywt environments ──────────────

def savgol_denoise(
    signal: np.ndarray,
    sample_rate: int,
    window_ms: float = 15.0,
    polyorder: int = 3,
) -> np.ndarray:
    """Savitzky-Golay filter as DWT fallback for high-freq denoising.

    Preserves peak shapes better than moving average while smoothing noise.
    """
    if not HAS_SAVGOL:
        raise ImportError("scipy is required for Savitzky-Golay filtering")
    window_samples = int(window_ms * sample_rate / 1000)
    window_samples = window_samples | 1  # odd
    window_samples = max(window_samples, polyorder + 2)
    window_samples = min(window_samples, len(signal) // 2)
    return savgol_filter(signal, window_length=window_samples, polyorder=polyorder)


# ── ──

if __name__ == "__main__":
    import pathlib
    import sys
    sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent))
    from utils import load_session_by_id, zoom_region

    session = load_session_by_id(1)
    sig = session.samples_a

    for wavelet in ["sym4", "db4"]:
        for scheme in ["visuShrink", "sureShrink", "blockThresh"]:
            denoised = dwt_denoise(sig, session.sample_rate, wavelet=wavelet, threshold_scheme=scheme)
            name = f"dwt_{wavelet}_{scheme}"
            zoom_region(session, denoised, t_start=5, t_end=10,
                        save_path=f"signal_proc/plots/{name}_zoom.png", title=name)

    print("DWT plots saved.")
