"""Visual inspection script for ECG pipeline comparison.

Generates zoomed-in plots of each session with all major methods.
Useful for clinical-quality visual assessment.
"""

from __future__ import annotations

import pathlib
import sys

import numpy as np
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent))

from signal_proc.utils import load_all_sessions, Session
from signal_proc.baseline import median_baseline_wander, fir_highpass_baseline_wander
from signal_proc.dwt import dwt_denoise
from signal_proc.qrs import qrs_adaptive_filter_auto


def make_pipeline_session(session: Session, method: str) -> np.ndarray:
    """Apply a method to a session."""
    sig = session.samples_a
    sr = session.sample_rate

    if method == "raw":
        return sig

    if method == "median_bw":
        return median_baseline_wander(sig, sr)

    if method == "fir_hp":
        return fir_highpass_baseline_wander(sig, sr)

    if method == "median+dwt+qrs":
        c = median_baseline_wander(sig, sr)
        c = dwt_denoise(c, sr, "sym4", 5, "sureShrink")
        c, _ = qrs_adaptive_filter_auto(c, sr)
        return c

    if method == "fir+dwt+qrs":
        c = fir_highpass_baseline_wander(sig, sr)
        c = dwt_denoise(c, sr, "sym4", 5, "sureShrink")
        c, _ = qrs_adaptive_filter_auto(c, sr)
        return c

    if method == "median+dwt_block":
        c = median_baseline_wander(sig, sr)
        c = dwt_denoise(c, sr, "sym4", 5, "blockThresh")
        return c

    if method == "fir+dwt_block":
        c = fir_highpass_baseline_wander(sig, sr)
        c = dwt_denoise(c, sr, "sym4", 5, "blockThresh")
        return c

    if method == "fir+dwt_db4_block":
        c = fir_highpass_baseline_wander(sig, sr)
        c = dwt_denoise(c, sr, "db4", 5, "blockThresh")
        return c

    raise ValueError(f"Unknown method: {method}")


METHODS = ["raw", "median_bw", "fir_hp", "median+dwt+qrs", "fir+dwt+qrs",
           "median+dwt_block", "fir+dwt_block", "fir+dwt_db4_block"]
LABELS = ["Raw", "Median BW", "FIR HP 0.5Hz", "Med+DWT(QS)+QRS", "FIR+DWT(QS)+QRS",
          "Med+DWT(BT)", "FIR+DWT(BT)", "FIR+DWT(db4,BT)"]
COLORS = ["black", "tab:blue", "tab:red", "tab:green", "tab:orange",
          "tab:purple", "tab:brown", "tab:pink"]


def plot_all_sessions(save_dir: str = "signal_proc/plots"):
    """Generate comparison plots for all sessions."""
    sessions = load_all_sessions()
    save_p = pathlib.Path(save_dir)
    save_p.mkdir(parents=True, exist_ok=True)

    # For each session, plot 4 zoomed regions
    for session in sessions:
        fig, axes = plt.subplots(len(METHODS), 1, figsize=(14, 3 * len(METHODS)), sharex=True)

        # Zoom regions to show typical ECG
        zoom_starts = [5.0, 10.0, 15.0, 20.0]
        zoom_duration = 4.0  # seconds

        for mi, (method, label, color) in enumerate(zip(METHODS, LABELS, COLORS)):
            try:
                cleaned = make_pipeline_session(session, method)
            except Exception:
                continue

            for zs in zoom_starts:
                t = np.arange(len(cleaned)) / session.sample_rate
                mask = (t >= zs) & (t < zs + zoom_duration)
                axes[mi].plot(t[mask], cleaned[mask], color=color, linewidth=0.7, alpha=0.8)

            axes[mi].set_ylabel(label, fontsize=8)
            axes[mi].grid(True, alpha=0.3)
            # Zoom y-axis for clinical ECG range
            axes[mi].set_ylim(-500, 500)

        axes[-1].set_xlabel("Time (s)")
        fig.suptitle(f"Session {session.session_id} | {session.mode} | {session.sample_rate} Hz | Lead A",
                     fontsize=11, fontweight="bold")
        fig.tight_layout()
        fig.savefig(save_p / f"s{session.session_id}_all_methods.png", dpi=150, bbox_inches="tight")
        plt.close(fig)

        print(f"Saved: s{session.session_id}_all_methods.png")


if __name__ == "__main__":
    plot_all_sessions()
    print("Done.")
