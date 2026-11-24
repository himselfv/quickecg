"""ECG-specific quality metrics.

Rather than raw SNR (which is misleading for ECG where baseline removal
reduces total power), we measure:

1. HF Noise Reduction: ratio of 40-150 Hz power before/after
2. Baseline Wander Removal: ratio of 0.1-5 Hz power before/after
3. QRS Preservation: how well QRS complexes are preserved (peak ratio)
4. P-wave/T-wave Visibility: mid-freq band (3-15 Hz) preserved
5. Signal-to-Artifact Ratio: HF noise / baseline drift
"""

from __future__ import annotations

import numpy as np
from typing import Dict, List


def _band_power(signal: np.ndarray, sr: int, low: float, high: float) -> float:
    """Compute power in a frequency band via FFT."""
    n = len(signal)
    fft_vals = np.abs(np.fft.rfft(signal)) ** 2 / n
    freqs = np.fft.rfftfreq(n, 1.0 / sr)
    mask = (freqs >= low) & (freqs <= high)
    return float(np.sum(fft_vals[mask]))


def _find_local_peaks(signal: np.ndarray, min_distance: int = 15) -> List[int]:
    """Find local maxima with minimum spacing."""
    peaks = []
    for i in range(min_distance, len(signal) - min_distance):
        if signal[i] > signal[max(0, i - min_distance):i].max() and \
           signal[i] > signal[i + 1:i + min_distance + 1].max():
            peaks.append(i)
    return peaks


def ecg_quality_metrics(original: np.ndarray, cleaned: np.ndarray, sr: int = 300) -> Dict[str, float]:
    """Compute clinically-meaningful ECG quality metrics.

    Returns dict with keys:
        hf_noise_reduction: 0-1, how much HF noise was removed (higher is better)
        baseline_wander_removed: 0-1, how much BW was removed (higher is better)
        qrs_preservation: 0-2, ratio of cleaned/original peak amplitudes (1.0 = perfect)
        p_t_visibility: ratio of 3-15 Hz band power (preserves P/T waves)
        clinical_quality_score: composite 0-100 (higher is better)
    """
    # 1. HF Noise Reduction (40-150 Hz)
    orig_hf = _band_power(original, sr, 40.0, 150.0)
    clean_hf = _band_power(cleaned, sr, 40.0, 150.0)
    hf_reduction = max(0.0, 1.0 - clean_hf / max(orig_hf, 1e-20))

    # 2. Baseline Wander Removal (0.1-5 Hz)
    orig_bw = _band_power(original, sr, 0.1, 5.0)
    clean_bw = _band_power(cleaned, sr, 0.1, 5.0)
    bw_removed = max(0.0, 1.0 - clean_bw / max(orig_bw, 1e-20))

    # 3. QRS Preservation
    # Find QRS peaks in original (largest amplitude features)
    orig_peaks = _find_local_peaks(original, min_distance=15)
    clean_peaks = _find_local_peaks(cleaned, min_distance=15)

    if len(orig_peaks) > 0 and len(clean_peaks) > 0:
        # Match cleaned peaks to original peaks by proximity
        peak_ratios = []
        for cp in clean_peaks:
            dists = np.abs(np.array(orig_peaks) - cp)
            closest_idx = np.argmin(dists)
            if dists[closest_idx] < 20:  # within 20 samples
                if abs(original[closest_idx]) > 1e-10:
                    ratio = cleaned[cp] / original[closest_idx]
                    peak_ratios.append(ratio)
        qrs_preservation = float(np.mean(np.abs(peak_ratios))) if peak_ratios else 1.0
    else:
        qrs_preservation = 1.0

    # 4. P-wave/T-wave visibility (3-15 Hz band)
    orig_pt = _band_power(original, sr, 3.0, 15.0)
    clean_pt = _band_power(cleaned, sr, 3.0, 15.0)
    pt_visibility = float(clean_pt / max(orig_pt, 1e-20))

    # 5. Dynamic range (clinical ECG should have ~200-500 uV range for lead I)
    orig_range = np.ptp(original)
    clean_range = np.ptp(cleaned)

    # ── Composite Quality Score (0-100) ──
    # Each component scored 0-25, then summed
    # HF reduction: good if 30-90% removed
    hf_score = min(25.0, hf_reduction * 40.0)  # 62.5% → 25

    # BW removal: good if 50-95% removed
    bw_score = min(25.0, bw_removed * 50.0)    # 50% → 25

    # QRS preservation: ideal is 0.9-1.1
    if 0.8 <= qrs_preservation <= 1.2:
        qrs_score = 25.0
    elif qrs_preservation < 0.5:
        qrs_score = 5.0
    else:
        qrs_score = 25.0 * (1.0 - abs(qrs_preservation - 1.0))

    # P/T visibility: ideal 0.7-1.3
    if 0.7 <= pt_visibility <= 1.3:
        pt_score = 25.0
    else:
        pt_score = max(0, 25.0 * (1.0 - abs(pt_visibility - 1.0) / 2.0))

    clinical_quality_score = hf_score + bw_score + qrs_score + pt_score

    return {
        "hf_noise_reduction": hf_reduction,
        "baseline_wander_removed": bw_removed,
        "qrs_preservation": qrs_preservation,
        "p_t_visibility": pt_visibility,
        "clinical_quality_score": clinical_quality_score,
        "orig_range_uv": float(orig_range),
        "clean_range_uv": float(clean_range),
        "orig_hf_power": orig_hf,
        "clean_hf_power": clean_hf,
        "orig_bw_power": orig_bw,
        "clean_bw_power": clean_bw,
    }
