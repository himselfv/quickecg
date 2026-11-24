"""Comprehensive ECG cleanup pipeline comparison.

Tests all method variants across all sessions and writes a detailed report.
"""

from __future__ import annotations

import json
import pathlib
import sys
import time
from dataclasses import dataclass, asdict
from typing import Dict, List, Tuple

import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent))

from signal_proc.utils import Session, load_all_sessions, plot_signal, zoom_region
from signal_proc.baseline import median_baseline_wander, fir_highpass_baseline_wander
from signal_proc.dwt import dwt_denoise
from signal_proc.qrs import pan_tompkins, qrs_adaptive_filter_auto
from signal_proc.metrics import ecg_quality_metrics


# ── Method definitions ──────────────────────────────────────────────────────

def method_baseline_median(s: Session) -> Tuple[np.ndarray, str]:
    return median_baseline_wander(s.samples_a, s.sample_rate), "Median BW Removal"


def method_baseline_fir(s: Session) -> Tuple[np.ndarray, str]:
    return fir_highpass_baseline_wander(s.samples_a, s.sample_rate), "FIR HP 0.5Hz"


def method_dwt(s: Session, wavelet: str = "sym4", scheme: str = "sureShrink", levels: int = 5) -> Tuple[np.ndarray, str]:
    out = dwt_denoise(s.samples_a, s.sample_rate, wavelet=wavelet, levels=levels, threshold_scheme=scheme)
    return out, f"DWT {wavelet} / {scheme}"


def method_bw_then_dwt(s: Session, wavelet: str = "sym4", scheme: str = "sureShrink", levels: int = 5) -> Tuple[np.ndarray, str]:
    bw = median_baseline_wander(s.samples_a, s.sample_rate)
    out = dwt_denoise(bw, s.sample_rate, wavelet=wavelet, levels=levels, threshold_scheme=scheme)
    return out, f"Median BW + DWT {wavelet} / {scheme}"


def method_full(s: Session) -> Tuple[np.ndarray, str]:
    """Median BW → DWT sym4 → QRS adaptive 35Hz."""
    cleaned = median_baseline_wander(s.samples_a, s.sample_rate)
    cleaned = dwt_denoise(cleaned, s.sample_rate, wavelet="sym4", levels=5, threshold_scheme="sureShrink")
    cleaned, _ = qrs_adaptive_filter_auto(cleaned, s.sample_rate, lowpass_hz=35.0)
    return cleaned, "Full Pipeline (Median+DWT+QRS)"


def method_full_fir(s: Session) -> Tuple[np.ndarray, str]:
    """FIR HP → DWT sym4 → QRS adaptive 35Hz."""
    cleaned = fir_highpass_baseline_wander(s.samples_a, s.sample_rate, cutoff=0.5)
    cleaned = dwt_denoise(cleaned, s.sample_rate, wavelet="sym4", levels=5, threshold_scheme="sureShrink")
    cleaned, _ = qrs_adaptive_filter_auto(cleaned, s.sample_rate, lowpass_hz=35.0)
    return cleaned, "Full Pipeline (FIR+DWT+QRS)"


def method_dwt_only_variants(s: Session) -> List[Tuple[np.ndarray, str]]:
    """Return all DWT-only variants."""
    results = []
    for wavelet in ["sym4", "db4", "sym8"]:
        for scheme in ["visuShrink", "sureShrink", "blockThresh"]:
            for levels in [4, 5, 6]:
                out, label = method_dwt(s, wavelet=wavelet, scheme=scheme, levels=levels)
                results.append((out, label))
    return results


def method_bw_then_dwt_variants(s: Session) -> List[Tuple[np.ndarray, str]]:
    """Return all baseline-corrected-then-DWT variants."""
    results = []
    for wavelet in ["sym4", "db4", "sym8"]:
        for scheme in ["visuShrink", "sureShrink", "blockThresh"]:
            for levels in [4, 5, 6]:
                out, label = method_bw_then_dwt(s, wavelet=wavelet, scheme=scheme, levels=levels)
                results.append((out, label))
    return results


# ── Runner ───────────────────────────────────────────────────────────────────

METHODS = [
    ("baseline_median", method_baseline_median, {}),
    ("baseline_fir", method_baseline_fir, {}),
    ("full", method_full, {}),
    ("full_fir", method_full_fir, {}),
]


def run_all_sessions(save_plots: bool = True, output_dir: str = "signal_proc/results") -> Dict:
    """Run all methods on all sessions and return results."""
    sessions = load_all_sessions()
    save_p = pathlib.Path(output_dir)
    save_p.mkdir(parents=True, exist_ok=True)

    all_results: Dict[int, List[Dict]] = {}
    summary_rows: List[Dict] = []

    for session in sessions:
        print(f"\n{'='*70}")
        print(f"Session {session.session_id}: {session.mode} | {session.sample_rate} Hz | {len(session.samples_a)} samples")

        session_results: List[Dict] = []
        sig = session.samples_a
        sr = session.sample_rate

        # ── Core methods ──
        for method_key, method_fn, kwargs in METHODS:
            t0 = time.time()
            processed, label = method_fn(session)
            elapsed = time.time() - t0

            metrics = ecg_quality_metrics(sig, processed, session.sample_rate)
            metrics["method"] = label
            metrics["method_key"] = method_key
            metrics["session"] = session.session_id
            metrics["elapsed_sec"] = elapsed

            session_results.append(metrics)
            summary_rows.append(metrics)

            print(f"  {label:40s} Quality={metrics['clinical_quality_score']:5.1f}/100  "
                  f"HF-red={metrics['hf_noise_reduction']:5.3f}  "
                  f"BW-rem={metrics['baseline_wander_removed']:5.3f}  "
                  f"QRS={metrics['qrs_preservation']:5.3f}")

            # Save plots for best methods
            if save_plots and method_key in ("full", "full_fir"):
                plot_signal(session, processed, title=label,
                            save_path=str(save_p / f"s{session.session_id}_{method_key}.png"))
                zoom_region(session, processed, t_start=8.0, t_end=13.0,
                            save_path=str(save_p / f"s{session.session_id}_{method_key}_zoom.png"),
                            title=label)

        # ── DWT sweep (best variants from core methods first) ──
        print(f"\n  --- DWT after baseline correction sweep ---")
        dwt_results = method_bw_then_dwt_variants(session)
        for processed, label in dwt_results:
            metrics = ecg_quality_metrics(sig, processed, session.sample_rate)
            metrics["method"] = label
            metrics["method_key"] = f"dwt_bw_{label.split(' ')[1]}"
            metrics["session"] = session.session_id
            metrics["elapsed_sec"] = 0.0
            session_results.append(metrics)

            if metrics['clinical_quality_score'] > 50.0:  # only show promising ones
                print(f"    {label:50s} Quality={metrics['clinical_quality_score']:5.1f}/100  "
                      f"HF-red={metrics['hf_noise_reduction']:5.3f}  "
                      f"BW-rem={metrics['baseline_wander_removed']:5.3f}")

            # Save best DWT variant plot
            if metrics['clinical_quality_score'] > 70.0 and save_plots:
                plot_signal(session, processed, title=label,
                            save_path=str(save_p / f"s{session.session_id}_{label.replace('/', '_').replace(' ', '_')}.png"))

        all_results[session.session_id] = session_results

    # ── Save metrics ──
    summary_path = save_p / "full_metrics.json"
    with open(summary_path, "w") as f:
        json.dump(summary_rows, f, indent=2)
    print(f"\nFull metrics saved to {summary_path}")

    # ── Print summary table ──
    print(f"\n{'='*70}")
    print("COMPARISON SUMMARY (all sessions)")
    print(f"{'Method':<50} {'Quality':>8} {'HF Reduct':>10} {'BW Removed':>10} {'QRS Pres':>10}")
    print("-" * 95)

    method_groups: Dict[str, List[Dict]] = {}
    for row in summary_rows:
        key = row["method"]
        if key not in method_groups:
            method_groups[key] = []
        method_groups[key].append(row)

    for method, rows in sorted(method_groups.items(),
                                key=lambda x: -np.mean([r["clinical_quality_score"] for r in x[1]])):
        avg_q = np.mean([r["clinical_quality_score"] for r in rows])
        avg_hf = np.mean([r["hf_noise_reduction"] for r in rows])
        avg_bw = np.mean([r["baseline_wander_removed"] for r in rows])
        avg_qrs = np.mean([r["qrs_preservation"] for r in rows])
        marker = " ←" if avg_q > 70 else ""
        print(f"{method:<50} {avg_q:>8.1f}/100 {avg_hf:>10.4f} {avg_bw:>10.4f} {avg_qrs:>10.4f}{marker}")

    return all_results


if __name__ == "__main__":
    run_all_sessions(save_plots=True)
