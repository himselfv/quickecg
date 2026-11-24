"""Analyze DWT effect vs Butterworth on real ECG data."""
import numpy as np
import json
import math
import sys
import os
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from signal_proc.utils import load_session_by_id

def next_pow2(n):
    return 2 ** int(math.ceil(math.log2(n))) if n > 0 else 0

def estimate_noise_sigma_d1(coeffs, d1_start, d1_len):
    d1 = coeffs[d1_start:d1_start+d1_len]
    med = np.median(d1)
    mad = np.median(np.abs(d1 - med))
    return mad / 0.6745

def apply_neighblock(coeffs, offset, length, cfg, sigma_global):
    """Match the Kotlin Dwt.kt thresholdCoeffs exactly."""
    block_size = cfg["blockSize"]
    n_blocks = length // block_size
    if n_blocks < 1:
        return

    aggression = cfg["aggression"]
    if aggression <= 0:
        return

    noise_power = aggression * sigma_global * sigma_global

    # Precompute block energies
    block_energies = np.array([
        float(np.sum(coeffs[offset + b*block_size:(offset + (b+1)*block_size)]**2))
        for b in range(n_blocks)
    ])

    sm = cfg["stdDevMultiplier"]
    result = np.empty(length)
    for b in range(n_blocks):
        own_energy = block_energies[b]

        if sm <= 0:
            combined = own_energy
        else:
            var = sm * sm
            wsum = 0.0
            ewsum = 0.0
            for d in range(-2, 3):
                ni = b + d
                if ni < 0 or ni >= n_blocks or d == 0:
                    continue
                w = math.exp(-0.5 * d*d / var)
                ewsum += block_energies[ni] * w
                wsum += w
            avg = ewsum / wsum if wsum > 0 else 0.0
            combined = own_energy + sm * avg

        if combined > 1e-30:
            shrinkage = max(0.0, 1.0 - noise_power / combined)
        else:
            shrinkage = 0.0

        start = b * block_size
        end = start + block_size
        result[start:end] = coeffs[offset + start:offset + end] * shrinkage

    # Copy back
    coeffs[offset:offset+length] = result

def dwt_denoise_py(coeffs, signal, config):
    """Pywt-based DWT denoising, matching Kotlin pipeline."""
    import pywt
    n = len(signal)
    pad_len = next_pow2(n)
    inp = np.zeros(pad_len)
    inp[:n] = signal
    inp[n:] = signal[-1]

    coeffs = pywt.wavedec(inp, "sym4", level=5, mode="periodization")

    # Sigma from D1 — use pywt's D1 directly
    d1 = coeffs[-1]
    mad = np.median(np.abs(d1 - np.median(d1)))
    sigma = mad / 0.6745
    # Store on globals for per-level analysis
    global _dwt_sigma
    _dwt_sigma = sigma

    # Apply thresholding to detail coefficients
    configs = [None, config["d5"], config["d3D4"], config["d3D4"], config["d1D2"], config["d1D2"]]
    for level in range(1, 6):
        if configs[level] is None:
            continue
        c = coeffs[level]
        threshold_block(c, configs[level], sigma)
        coeffs[level] = c

    # Reconstruct
    recon = pywt.waverec(coeffs, "sym4", mode="periodization")
    return recon[:n]

def threshold_block(coeffs, cfg, sigma_global):
    """Direct in-place thresholding matching Kotlin."""
    block_size = cfg["blockSize"]
    n = len(coeffs)
    n_blocks = n // block_size
    if n_blocks < 1:
        return

    aggression = cfg["aggression"]
    if aggression <= 0:
        return

    noise_power = aggression * sigma_global * sigma_global

    block_energies = np.array([
        float(np.sum(coeffs[b*block_size:(b+1)*block_size]**2))
        for b in range(n_blocks)
    ])

    sm = cfg["stdDevMultiplier"]
    result = np.empty_like(coeffs)
    for b in range(n_blocks):
        own_energy = block_energies[b]

        if sm <= 0:
            combined = own_energy
        else:
            var = sm * sm
            wsum = 0.0
            ewsum = 0.0
            for d in range(-2, 3):
                ni = b + d
                if ni < 0 or ni >= n_blocks or d == 0:
                    continue
                w = math.exp(-0.5 * d*d / var)
                ewsum += block_energies[ni] * w
                wsum += w
            avg = ewsum / wsum if wsum > 0 else 0.0
            combined = own_energy + sm * avg

        if combined > 1e-30:
            shrinkage = max(0.0, 1.0 - noise_power / combined)
        else:
            shrinkage = 0.0

        start = b * block_size
        end = start + block_size
        result[start:end] = coeffs[start:end] * shrinkage

    coeffs[:] = result

def butterworth_filter(signal, low, high, sr, order=4, bidir=True):
    from scipy.signal import butter, sosfiltfilt, sosfilt
    nyq = sr / 2.0
    low_norm = low / nyq
    high_norm = high / nyq
    sos = butter(order, [low_norm, high_norm], btype='band')
    if bidir:
        return sosfiltfilt(sos, signal)
    else:
        return sosfilt(sos, signal)

# Load real session
sess = load_session_by_id(1)
raw = np.array(sess.samples_a_uv)  # already in uV

# Apply median filter (baseline wander removal)
def median_basline_wander(signal, sr):
    win200 = int(0.2 * sr)
    if win200 % 2 == 0:
        win200 += 1
    win600 = int(0.6 * sr)
    if win600 % 2 == 0:
        win600 += 1

    def median_filter(sig, win):
        half = win // 2
        out = np.empty_like(sig)
        padded = np.pad(sig, (half, half), mode='edge')
        for i in range(len(sig)):
            out[i] = np.median(padded[i:i+win])
        return out

    m200 = median_filter(signal, win200)
    baseline = median_filter(m200, win600)
    return signal - baseline

no_baseline = median_basline_wander(raw, 300)

print(f"Signal length: {len(raw)}")
print(f"Raw RMS: {np.sqrt(np.mean(raw**2)):.2f}")
print(f"Median-only RMS: {np.sqrt(np.mean(no_baseline**2)):.2f}")

# DWT config matching app defaults
dwt_cfg = {
    "d1D2": {"aggression": 1.0, "blockSize": 4, "stdDevMultiplier": 2.0},
    "d3D4": {"aggression": 1.0, "blockSize": 4, "stdDevMultiplier": 1.5},
    "d5": {"aggression": 1.0, "blockSize": 8, "stdDevMultiplier": 0.5},
}

# Test DWT with different aggression levels
for agg_mult in [1.0, 2.0, 5.0, 10.0]:
    cfg = {
        "d1D2": {"aggression": 1.0*agg_mult, "blockSize": 4, "stdDevMultiplier": 2.0},
        "d3D4": {"aggression": 1.0*agg_mult, "blockSize": 4, "stdDevMultiplier": 1.5},
        "d5": {"aggression": 1.0*agg_mult, "blockSize": 8, "stdDevMultiplier": 0.5},
    }
    out = dwt_denoise_py(None, no_baseline, cfg)
    rms = np.sqrt(np.mean(out**2))
    diff_rms = np.sqrt(np.mean((no_baseline - out)**2))
    rel_diff = np.mean(np.abs(out - no_baseline) / (np.abs(no_baseline) + 1e-10))
    print("DWT agg=%s: rms=%.2f, diff_rms=%.4f, mean_rel_diff=%.4f" % (agg_mult, rms, diff_rms, rel_diff))

# Test Butterworth for comparison
from scipy.signal import butter, sosfiltfilt
nyq = 150.0
sos_bw = butter(4, [0.5/nyq, 40/nyq], btype='band', output='sos')
bw_out = sosfiltfilt(sos_bw, no_baseline)
bw_rms = np.sqrt(np.mean(bw_out**2))
bw_diff = np.sqrt(np.mean((no_baseline - bw_out)**2))
print(f"Butterworth: rms={bw_rms:.2f}, diff_rms={bw_diff:.4f}")

# Analyze what each DWT level is doing
import pywt
pad_len = next_pow2(len(no_baseline))
inp = np.zeros(pad_len)
inp[:len(no_baseline)] = no_baseline
inp[len(no_baseline):] = no_baseline[-1]
coeffs = pywt.wavedec(inp, "sym4", level=5, mode="periodization")

# Compute energy per level
print("\n=== Energy per DWT level ===")
total_energy = 0
for i, c in enumerate(coeffs):
    e = float(np.sum(c**2))
    total_energy += e
    level_name = "C5" if i == 0 else f"D{i}"
    freq_range = ""
    if i == 0:  # C5
        freq_range = "0-9.375 Hz"
    elif i == 1:  # D5
        freq_range = "9.375-18.75 Hz"
    elif i == 2:  # D4
        freq_range = "18.75-37.5 Hz"
    elif i == 3:  # D3
        freq_range = "37.5-75 Hz"
    elif i == 4:  # D2
        freq_range = "75-150 Hz"
    elif i == 5:  # D1
        freq_range = "150-300 Hz"
    print(f"  {level_name} ({freq_range}): energy={e:.1f}, share={100*e/total_energy:.1f}%, len={len(c)}")

# Now test: what does each level's thresholding do independently?
print("\n=== Per-level DWT effect ===")
for level_idx, cfg_key in [(1, "d5"), (2, "d3D4"), (3, "d3D4"), (4, "d1D2"), (5, "d1D2")]:
    # Make full thresholding config but only for this level
    full_cfg = {k: v.copy() for k, v in dwt_cfg.items()}
    # Only apply to this level, set aggression=0 for others
    for k, c in full_cfg.items():
        c["aggression"] = 0.0
    # Apply to target level
    full_cfg[cfg_key]["aggression"] = 1.0

    # Simple wavelet thresholding (not block-based) to isolate level effect
    test_coeffs = [c.copy() for c in coeffs]
    sig = test_coeffs[level_idx]
    block_size = full_cfg[cfg_key]["blockSize"]
    agg = full_cfg[cfg_key]["aggression"]
    sm = full_cfg[cfg_key]["stdDevMultiplier"]

    n_blocks = len(sig) // block_size
    block_energies = np.array([float(np.sum(sig[b*block_size:(b+1)*block_size]**2)) for b in range(n_blocks)])

    # Estimate sigma from the finest level (D1)
    d1 = coeffs[5]
    mad = np.median(np.abs(d1 - np.median(d1)))
    sigma_est = mad / 0.6745
    noise_p = agg * sigma_est * sigma_est

    if sm <= 0:
        combined = block_energies
    else:
        var = sm * sm
        result_combined = np.zeros(n_blocks)
        for b in range(n_blocks):
            ewsum = 0.0
            wsum = 0.0
            for d in range(-2, 3):
                ni = b + d
                if ni < 0 or ni >= n_blocks or d == 0:
                    continue
                w = math.exp(-0.5 * d*d / var)
                ewsum += block_energies[ni] * w
                wsum += w
            avg = ewsum / wsum if wsum > 0 else 0.0
            result_combined[b] = block_energies[b] + sm * avg

        for b in range(n_blocks):
            c = result_combined[b]
            if c > 1e-30:
                s = max(0.0, 1.0 - noise_p / c)
            else:
                s = 0.0
            start = b * block_size
            end = start + block_size
            sig[start:end] *= s

    test_coeffs[level_idx] = sig
    recon = pywt.waverec(test_coeffs, "sym4", mode="periodization")
    n = min(len(no_baseline), len(recon))
    rms_diff = np.sqrt(np.mean((no_baseline[:n] - recon[:n])**2))
    print("  Level D%d (%s): diff_rms=%.4f" % (level_idx, cfg_key, rms_diff))
