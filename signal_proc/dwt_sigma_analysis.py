"""Where does the ECG live in the wavelet bands, and which noise-sigma strategy is right?

Compares, per band, how much of the P/T/QRS energy survives under three ways of
picking the BlockJS noise sigma:

  global      sigma(D1) for every band      — assumes white noise
  local       each band from its own MAD    — follows coloured noise, but any
                                              stationary in-band content reads
                                              as noise as well
  local_carry D1-D3 local, D4-D5 reuse D3   — coarse bands hold the ECG itself

Run from the project root:
    .venv/Scripts/python.exe signal_proc/dwt_sigma_analysis.py
"""
from __future__ import annotations

import argparse
import pathlib
import sys

import numpy as np

project_root = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(project_root))

from signal_proc.baseline import median_baseline_wander
from signal_proc.qrs import pan_tompkins
from signal_proc.test_dwt import (DEFAULT_CFG, LEVELS, SIGMA_MODES, band_sigmas,
                                 dwt_denoise, jwave_forward, jwave_reverse, pad_pow2)
from signal_proc.utils import load_session_by_id

BAND_NAMES = {5: "D5", 4: "D4", 3: "D3", 2: "D2", 1: "D1"}


def band_edges(level: int, fs: int) -> str:
    """Frequency range covered by detail level `level` (1 = finest)."""
    return f"{fs / 2 ** (level + 1):.1f}-{fs / 2 ** level:.1f} Hz"


def reconstruct_band(padded_coeffs: list[np.ndarray], level: int) -> np.ndarray:
    """Signal reconstructed from a single detail band (all others zeroed)."""
    zeroed = [np.zeros_like(c) for c in padded_coeffs]
    zeroed[LEVELS + 1 - level] = padded_coeffs[LEVELS + 1 - level]
    return jwave_reverse(zeroed)


def window_energy(x: np.ndarray, peaks: np.ndarray, start: int, end: int) -> float:
    """Mean energy of x over [peak+start, peak+end) windows."""
    total, count = 0.0, 0
    for s in peaks:
        a, b = s + start, s + end
        if a < 0 or b > len(x):
            continue
        total += float(np.sum(x[a:b] ** 2))
        count += 1
    return total / count if count else 0.0


def analyse_band_content(session_id: int) -> None:
    session = load_session_by_id(session_id)
    fs = session.sample_rate
    raw = session.samples_a.copy()
    clean = median_baseline_wander(raw, fs)
    padded = pad_pow2(clean)
    coeffs = jwave_forward(padded)

    print(f"\n=== session {session_id}: band content ({fs} Hz, {len(raw)} samples) ===")
    print(f"{'band':4s} {'range':>14s} {'rms':>9s} {'% of signal':>12s}")
    total_rms = np.sqrt(np.mean(clean ** 2))
    for level in range(1, LEVELS + 1):
        band = reconstruct_band(coeffs, level)[: len(clean)]
        rms = np.sqrt(np.mean(band ** 2))
        print(f"{BAND_NAMES[level]:4s} {band_edges(level, fs):>14s} {rms:9.2f} {100 * rms / total_rms:11.1f}%")
    approx = jwave_reverse([coeffs[0]] + [np.zeros_like(c) for c in coeffs[1:]])[: len(clean)]
    rms = np.sqrt(np.mean(approx ** 2))
    print(f"{'C5':4s} {'< ' + band_edges(5, fs).split('-')[0]:>14s} {rms:9.2f} {100 * rms / total_rms:11.1f}%")

    # Per-wave energy: QRS at the R peaks, T roughly 250-450 ms after, P roughly
    # 200-100 ms before. Windows are wide enough to survive a rough R detection.
    peaks = np.flatnonzero(pan_tompkins(clean, fs))
    peaks = peaks[(peaks > 60) & (peaks < len(clean) - 120)]
    print(f"\nR peaks: {len(peaks)}")
    if len(peaks) < 5:
        print("too few R peaks for a per-wave breakdown")
        return
    waves = {
        "QRS": (-15, 25),
        "T": (75, 135),      # 250-450 ms after R
        "P": (-60, -25),     # 200-330 ms before R
    }
    header = f"{'band':4s} " + " ".join(f"{w:>9s}" for w in waves)
    print(header)
    bands = {lv: reconstruct_band(coeffs, lv) for lv in range(1, LEVELS + 1)}
    bands[6] = approx
    for lv, name in [(6, "C5")] + [(l, BAND_NAMES[l]) for l in range(5, 0, -1)]:
        row = f"{name:4s} "
        for start, end in waves.values():
            share = window_energy(bands[lv], peaks, start, end) / window_energy(clean, peaks, start, end)
            row += f"{100 * share:8.1f}% "
        print(row)


def beats(x: np.ndarray, peaks: np.ndarray, start: int = -75, end: int = 150) -> np.ndarray:
    """Beat matrix: one row per R peak, [peak+start, peak+end)."""
    return np.array([x[p + start:p + end] for p in peaks if p + start >= 0 and p + end <= len(x)])


def template_metrics(clean: np.ndarray, out: np.ndarray, peaks: np.ndarray) -> tuple[float, float, float]:
    """Separate signal loss from noise removal using the ensemble-averaged beat.

    Averaging ~30 beats leaves the repeatable ECG and cancels most noise, so
      distortion  = how much the average beat changed (signal lost),
      noise ratio = beat-to-beat residual after / before (noise left).
    Also returns the T-wave amplitude ratio measured on the template.
    """
    b_in, b_out = beats(clean, peaks), beats(out, peaks)
    t_in, t_out = b_in.mean(axis=0), b_out.mean(axis=0)
    distortion = np.sqrt(np.mean((t_out - t_in) ** 2)) / np.sqrt(np.mean(t_in ** 2))
    noise = np.sqrt(np.mean((b_out - t_out) ** 2)) / np.sqrt(np.mean((b_in - t_in) ** 2))
    t_win = slice(75 + 75, 75 + 135)   # 250-450 ms after R, in template coordinates
    t_amp = np.ptp(t_out[t_win]) / np.ptp(t_in[t_win])
    return distortion, noise, t_amp


def compare_sigma_modes(session_id: int) -> None:
    session = load_session_by_id(session_id)
    clean = median_baseline_wander(session.samples_a.copy(), session.sample_rate)
    padded = pad_pow2(clean)
    coeffs = jwave_forward(padded)
    details = {lv: coeffs[LEVELS + 1 - lv] for lv in range(1, LEVELS + 1)}

    print(f"\n=== session {session_id}: sigma per band ===")
    print(f"{'band':4s} " + " ".join(f"{m:>12s}" for m in SIGMA_MODES))
    per_mode = {m: band_sigmas(details, len(clean), m) for m in SIGMA_MODES}
    for lv in range(5, 0, -1):
        print(f"{BAND_NAMES[lv]:4s} " + " ".join(f"{per_mode[m][lv]:12.1f}" for m in SIGMA_MODES))

    peaks = np.flatnonzero(pan_tompkins(clean, session.sample_rate))
    peaks = peaks[(peaks > 60) & (peaks < len(clean) - 120)]
    if len(peaks) < 5:
        return
    print(f"\n{'mode':20s} {'QRS E':>6s} {'T E':>6s} {'P E':>6s} {'diff%':>6s} "
          f"{'tmpl distortion':>16s} {'noise left':>11s} {'T amp':>6s}")
    d5_off = {**DEFAULT_CFG, "d5": {**DEFAULT_CFG["d5"], "aggression": 0.0}}
    for cfg_name, cfg in [("", DEFAULT_CFG), (", D5 off", d5_off)]:
        for mode in SIGMA_MODES:
            out = dwt_denoise(clean, cfg, mode)
            qrs = window_energy(out, peaks, -15, 25) / window_energy(clean, peaks, -15, 25)
            t = window_energy(out, peaks, 75, 135) / window_energy(clean, peaks, 75, 135)
            p = window_energy(out, peaks, -60, -25) / window_energy(clean, peaks, -60, -25)
            diff = 100 * np.sqrt(np.mean((clean - out) ** 2)) / np.sqrt(np.mean(clean ** 2))
            dist, noise, t_amp = template_metrics(clean, out, peaks)
            print(f"{mode + cfg_name:20s} {qrs:6.3f} {t:6.3f} {p:6.3f} {diff:5.1f}% "
                  f"{100 * dist:15.1f}% {100 * noise:10.1f}% {t_amp:6.3f}")


def synthetic_cases() -> None:
    """The synthetic signals DwtTest.kt uses."""
    def clean_sine(freq: float, dur: float, fs: int = 300) -> np.ndarray:
        n = int(dur * fs)
        return np.sin(2 * np.pi * freq * np.arange(n + 1) / fs)

    def hf(freq: float, dur: float, fs: int = 300) -> np.ndarray:
        return clean_sine(freq, dur, fs)

    cases = {
        "10 Hz passband sine": clean_sine(10.0, 4.0),
        "80 Hz noise": hf(80.0, 3.0),
        "10 Hz + 0.3x80 Hz": clean_sine(10.0, 3.0) + 0.3 * hf(80.0, 3.0),
    }
    print("\n=== synthetic cases ===")
    print(f"{'case':22s} " + " ".join(f"{m:>12s}" for m in SIGMA_MODES))
    for name, sig in cases.items():
        row = f"{name:22s} "
        for mode in SIGMA_MODES:
            out = dwt_denoise(sig, DEFAULT_CFG, mode)
            row += f"{np.sqrt(np.mean(out ** 2)) / np.sqrt(np.mean(sig ** 2)):12.4f} "
        print(row + "   (output/input RMS)")
    clean = clean_sine(10.0, 3.0)
    mixed = clean + 0.3 * hf(80.0, 3.0)
    print(f"\n{'mixed-signal error':22s} before={np.mean(np.abs(mixed - clean)):.4f}")
    for mode in SIGMA_MODES:
        out = dwt_denoise(mixed, DEFAULT_CFG, mode)
        print(f"{'':22s} {mode:12s} after={np.mean(np.abs(out - clean)):.4f}")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--session", type=int, default=0, help="session id, 0 = all")
    ap.add_argument("--skip-synthetic", action="store_true")
    args = ap.parse_args()

    if not args.skip_synthetic:
        synthetic_cases()
    sessions = [args.session] if args.session else [1, 2, 3, 4, 5]
    for sid in sessions:
        analyse_band_content(sid)
        compare_sigma_modes(sid)


if __name__ == "__main__":
    main()
