"""Full ECG cleanup pipeline — master script.

Usage:
    python pipeline.py [--graph] [--session N] [--steps STEPS] [--output-dir DIR]

Processes session data through the ECG cleanup pipeline, tests multiple
approaches, saves plots and metrics.

Pipeline stages (can be enabled/disabled):
  1. baseline_median  — cascaded median filter baseline removal
  2. baseline_fir     — FIR high-pass (0.5 Hz) baseline removal
  3. dwt              — DWT-based tremor denoising
  4. qrs_adaptive     — QRS-guided adaptive filtering
  5. full             — full pipeline: median BW + DWT + QRS adaptive
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys
import time
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Tuple

import numpy as np
import matplotlib
matplotlib.use("Agg")

# Ensure project root is on sys.path
project_root = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(project_root))

from signal_proc.utils import Session, load_session, load_all_sessions, plot_signal, zoom_region
from signal_proc.baseline import median_baseline_wander, fir_highpass_baseline_wander
from signal_proc.dwt import dwt_denoise
from signal_proc.qrs import pan_tompkins, qrs_adaptive_filter_auto


# ── Metrics ──────────────────────────────────────────────────────────────────

def signal_quality_metrics(original: np.ndarray, cleaned: np.ndarray, sr: int = 300) -> Dict[str, float]:
    """Compute quality metrics comparing cleaned signal to raw.

    Metrics:
        snr_improvement: estimated SNR improvement in dB
        rdp: reduction in dynamic range (indicates clipping removal)
        baseline_drift: residual low-frequency drift (0.1-5 Hz band power ratio)
        high_freq_noise: high-frequency noise level (40-150 Hz band power)
        qrs_preservation: peak-to-peak ratio relative to original
        crest_factor: how "peaky" the signal is (lower = more clinical-looking)
    """
    # SNR estimate: power in cleaned signal vs power in residual
    # Use cleaned as signal estimate, residual = original - cleaned as noise estimate
    clean_power = np.mean(cleaned ** 2)
    diff = original - cleaned
    noise_power = np.mean(diff ** 2)

    if clean_power > 0 and noise_power > 0:
        snr_improvement = 10 * np.log10(clean_power / noise_power)
    elif clean_power == 0:
        snr_improvement = -30.0  # signal collapsed
    else:
        snr_improvement = 0.0

    # Dynamic range reduction
    orig_range = np.ptp(original)
    clean_range = np.ptp(cleaned)
    rdp = 1.0 - clean_range / orig_range if orig_range > 0 else 0.0

    # Baseline drift: compute power in 0.1-5 Hz band
    orig_bw = _band_power(original, sr, 0.1, 5.0)
    clean_bw = _band_power(cleaned, sr, 0.1, 5.0)
    baseline_drift = clean_bw / orig_bw if orig_bw > 0 else 0.0

    # High-frequency noise: 40-150 Hz band power
    orig_hf = _band_power(original, 300, 40.0, 150.0)
    clean_hf = _band_power(cleaned, 300, 40.0, 150.0)
    hf_reduction = 1.0 - clean_hf / orig_hf if orig_hf > 0 else 0.0

    # QRS preservation: compare R-peak amplitudes
    orig_peaks = _find_local_peaks(original, min_distance=15)
    clean_peaks = _find_local_peaks(cleaned, min_distance=15)

    if len(orig_peaks) > 0 and len(clean_peaks) > 0:
        # Match peaks by proximity
        peak_ratios = []
        for cp in clean_peaks:
            distances = np.abs(np.array(orig_peaks) - cp)
            closest = orig_peaks[np.argmin(distances)]
            if distances[np.argmin(distances)] < 20:  # within 20 samples
                if abs(original[closest]) > 1e-10:
                    peak_ratios.append(cleaned[cp] / original[closest])
        qrs_preservation = np.mean(np.abs(peak_ratios)) if peak_ratios else 1.0
    else:
        qrs_preservation = 1.0

    # Crest factor
    orig_crest = np.max(np.abs(original)) / (np.sqrt(np.mean(original ** 2)) + 1e-10)
    clean_crest = np.max(np.abs(cleaned)) / (np.sqrt(np.mean(cleaned ** 2)) + 1e-10)

    return {
        "snr_improvement_db": snr_improvement,
        "rdp_dynamic_range": rdp,
        "baseline_drift_ratio": baseline_drift,
        "hf_noise_reduction": hf_reduction,
        "qrs_preservation": qrs_preservation,
        "orig_crest_factor": orig_crest,
        "clean_crest_factor": clean_crest,
        "crest_reduction": orig_crest - clean_crest,
    }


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
        if signal[i] > signal[i - min_distance:i].max() and signal[i] > signal[i + 1:i + min_distance + 1].max():
            peaks.append(i)
    return peaks


# ── Pipeline Steps ───────────────────────────────────────────────────────────

def step_baseline_median(signal: np.ndarray, sr: int) -> np.ndarray:
    """Step 1: Cascaded median filter baseline removal."""
    return median_baseline_wander(signal, sr)


def step_baseline_fir(signal: np.ndarray, sr: int) -> np.ndarray:
    """Step 2: FIR high-pass baseline removal."""
    return fir_highpass_baseline_wander(signal, sr, cutoff=0.5)


def step_dwt(
    signal: np.ndarray,
    sr: int,
    wavelet: str = "sym4",
    levels: int = 5,
    scheme: str = "sureShrink",
) -> np.ndarray:
    """Step 3: DWT-based tremor denoising."""
    return dwt_denoise(signal, sr, wavelet=wavelet, levels=levels, threshold_scheme=scheme)


def step_qrs_adaptive(signal: np.ndarray, sr: int, lowpass: float = 35.0) -> np.ndarray:
    """Step 4: QRS-guided adaptive filtering."""
    filtered, _ = qrs_adaptive_filter_auto(signal, sr, lowpass)
    return filtered


def step_full_pipeline(signal: np.ndarray, sr: int) -> np.ndarray:
    """Full pipeline: median BW removal → DWT denoising → QRS adaptive."""
    # Stage 1: Baseline wander removal
    cleaned = step_baseline_median(signal, sr)
    # Stage 2: DWT denoising
    cleaned = step_dwt(cleaned, sr, wavelet="sym4", levels=5, scheme="sureShrink")
    # Stage 3: QRS-guided adaptive filtering
    cleaned = step_qrs_adaptive(cleaned, sr, lowpass=35.0)
    return cleaned


# ── Runner ───────────────────────────────────────────────────────────────────

@dataclass
class PipelineResult:
    method: str
    metrics: Dict[str, float]
    processed: Optional[np.ndarray] = None
    r_peaks: Optional[np.ndarray] = None
    elapsed_sec: float = 0.0


def run_pipeline(
    session: Session,
    steps: List[str] = ["full"],
    wavelet: str = "sym4",
    save_dir: str = "signal_proc/plots",
    graph: bool = False,
) -> List[PipelineResult]:
    """Run all specified steps on a session.

    Parameters
    ----------
    session : loaded session data
    steps : which steps to run. Options:
        'baseline_median', 'baseline_fir', 'dwt', 'qrs_adaptive', 'full'
    wavelet : wavelet for DWT steps
    save_dir : directory to save plots
    graph : whether to save plots
    """
    save_p = pathlib.Path(save_dir)
    save_p.mkdir(parents=True, exist_ok=True)

    sig = session.samples_a
    sr = session.sample_rate
    results: List[PipelineResult] = []

    # Step definitions
    step_funcs = {
        "baseline_median": ("Median BW Removal", lambda s: step_baseline_median(s, sr)),
        "baseline_fir": ("FIR HP 0.5Hz", lambda s: step_baseline_fir(s, sr)),
        "dwt": (f"DWT {wavelet}", lambda s: step_dwt(s, sr, wavelet=wavelet)),
        "qrs_adaptive": ("QRS Adaptive 35Hz", lambda s: step_qrs_adaptive(s, sr)),
        "full": ("Full Pipeline", lambda s: step_full_pipeline(s, sr)),
    }

    for step_name in steps:
        if step_name not in step_funcs:
            print(f"Unknown step: {step_name}")
            continue

        label, func = step_funcs[step_name]
        t0 = time.time()
        processed = func(sig)
        elapsed = time.time() - t0

        metrics = signal_quality_metrics(sig, processed, sr)
        r_peaks = None

        # Get R-peaks for qrs_adaptive and full steps
        if step_name in ("qrs_adaptive", "full"):
            _, r_peaks = qrs_adaptive_filter_auto(sig, sr)

        result = PipelineResult(
            method=label,
            metrics=metrics,
            processed=processed,
            r_peaks=r_peaks,
            elapsed_sec=elapsed,
        )
        results.append(result)

        # Save plots if requested
        if graph:
            save_pname = save_p / f"session_{session.session_id}_{step_name}.png"
            plot_signal(session, processed, title=label, save_path=str(save_pname))

            # Zoom view
            zoom_pname = save_p / f"session_{session.session_id}_{step_name}_zoom.png"
            zoom_region(session, processed, t_start=8.0, t_end=13.0,
                        save_path=str(zoom_pname), title=label)

            # For qrs_adaptive and full, also plot peak locations
            if r_peaks is not None:
                _plot_peaks(session, processed, r_peaks, label, save_p, session.session_id, step_name)

    return results


def _plot_peaks(session: Session, signal: np.ndarray, peaks: np.ndarray, label: str,
                save_p: pathlib.Path, sid: int, step_name: str):
    """Plot signal with detected R-peaks."""
    import matplotlib.pyplot as plt
    from signal_proc.utils import _trim_for_display

    fig, ax = plt.subplots(figsize=(14, 4))
    t, s = _trim_for_display(signal, 3000)
    ax.plot(t, s, "tab:blue", linewidth=0.7, label="cleaned")

    pt, pp = _trim_for_display(peaks.astype(float), 3000)
    ax.plot(pt, pp, "r.", markersize=8, label=f"R-peaks ({peaks.sum()})")
    ax.set_title(f"{label} — R-peaks marked")
    ax.legend(fontsize=9)
    ax.set_ylabel("μV")
    ax.grid(True, alpha=0.3)
    fig.tight_layout()
    fig.savefig(save_p / f"session_{sid}_{step_name}_peaks.png", dpi=150)
    plt.close(fig)


# ── CLI ──────────────────────────────────────────────────────────────────────

def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="ECG Cleanup Pipeline")
    parser.add_argument("--graph", action="store_true", help="Generate and save plots")
    parser.add_argument("--session", type=int, default=0, help="Session number (0=all)")
    parser.add_argument("--steps", nargs="+", default=["full"],
                        choices=["baseline_median", "baseline_fir", "dwt", "qrs_adaptive", "full"],
                        help="Which pipeline steps to run")
    parser.add_argument("--wavelet", default="sym4", choices=["sym4", "db4", "sym8", "db8", "coif3"],
                        help="Wavelet for DWT steps")
    parser.add_argument("--output-dir", default="signal_proc/results", help="Output directory")
    parser.add_argument("--dwt-schemes", nargs="+", default=["sureShrink"],
                        choices=["visuShrink", "sureShrink", "blockThresh"],
                        help="DWT threshold schemes to test")
    parser.add_argument("--dwt-wavelets", nargs="+", default=["sym4"],
                        choices=["sym4", "db4", "sym8", "db8", "coif3"],
                        help="Wavelets to compare")
    parser.add_argument("--compare", action="store_true", help="Run all method variants and compare")
    return parser.parse_args()


def main():
    args = parse_args()
    output_dir = pathlib.Path(args.output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)

    sessions = load_all_sessions()
    if args.session > 0:
        sessions = [s for s in sessions if s.session_id == args.session]
        if not sessions:
            print(f"No session found with id={args.session}")
            return

    all_results: Dict[int, List[PipelineResult]] = {}

    for session in sessions:
        print(f"\n{'='*60}")
        print(f"Session {session.session_id}: {session.mode} | {session.sample_rate} Hz | {len(session.samples_a)} samples")

        if args.compare:
            # Run full comparison across wavelets and schemes
            for w in args.dwt_wavelets:
                for scheme in args.dwt_schemes:
                    steps = [f"dwt"]
                    results = run_pipeline(
                        session, steps=steps, wavelet=w, graph=args.graph, save_dir="signal_proc/plots"
                    )
                    for r in results:
                        r.method = f"DWT {w} / {scheme}"
                    all_results[session.session_id] = all_results.get(session.session_id, []) + results

            # Also run baseline and full pipeline
            for step in args.steps:
                results = run_pipeline(session, steps=[step], graph=args.graph, save_dir="signal_proc/plots")
                all_results[session.session_id] = all_results.get(session.session_id, []) + results
        else:
            results = run_pipeline(session, steps=args.steps, graph=args.graph, save_dir="signal_proc/plots")
            all_results[session.session_id] = results

    # ── Save metrics summary ───────────────────────────────────────────────
    summary = {}
    for sid, results in all_results.items():
        summary[sid] = []
        for r in results:
            row = {"method": r.method, "elapsed_sec": r.elapsed_sec}
            row.update(r.metrics)
            summary[sid].append(row)

    summary_path = output_dir / "metrics_summary.json"
    with open(summary_path, "w") as f:
        json.dump(summary, f, indent=2)
    print(f"\nMetrics saved to {summary_path}")

    # Print summary table
    for sid, rows in summary.items():
        print(f"\n{'='*60}")
        print(f"Session {sid}")
        print(f"{'Method':<30} {'SNR(dB)':>10} {'BW Ratio':>10} {'HF Reduct':>10} {'QRS Pres':>10} {'Crest d':>10}")
        print("-" * 85)
        for row in rows:
            print(
                f"{row['method']:<30} "
                f"{row['snr_improvement_db']:>10.2f} "
                f"{row['baseline_drift_ratio']:>10.4f} "
                f"{row['hf_noise_reduction']:>10.4f} "
                f"{row['qrs_preservation']:>10.4f} "
                f"{row['crest_reduction']:>10.4f}"
            )


if __name__ == "__main__":
    main()
