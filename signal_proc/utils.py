"""Shared utilities for ECG signal processing.

Loading, unit conversion, and plotting helpers reused across all pipeline steps.
"""

from __future__ import annotations

import json
import pathlib
from dataclasses import dataclass
from typing import List, Optional
import sys

import numpy as np
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

# ── Constants ────────────────────────────────────────────────────────────────
RAW_TO_UV = 1.0 / 3276.8          # raw → millivolt
DEFAULT_LEAD_COLORS = {"a": "tab:blue", "b": "tab:orange"}

SESSION_DATA_DIR = "test_data/ecg_sessions"

project_root = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(project_root))


# ── Data loading ─────────────────────────────────────────────────────────────

@dataclass
class Session:
    """Parsed session with samples in both raw and μV units."""
    session_id: int
    mode: str
    duration_sec: float
    sample_rate: int
    samples_a: np.ndarray   # raw integers
    samples_a_uv: np.ndarray  # microvolt
    samples_b: Optional[np.ndarray] = None  # raw
    samples_b_uv: Optional[np.ndarray] = None  # microvolt

    @property
    def time(self) -> np.ndarray:
        """Time axis in seconds for channel A."""
        return np.arange(len(self.samples_a)) / self.sample_rate

    @property
    def channel_count(self) -> int:
        return 2 if self.samples_b is not None else 1


def load_session_by_id(id: int) -> Session:
    session_file = project_root / SESSION_DATA_DIR / f"ecg_session_{id}"
    if not session_file.exists():
        candidates = list((project_root / SESSION_DATA_DIR).glob(f"ecg_session_{id}_*"))
        if candidates:
            session_file = candidates[0]
        else:
            return None

    return load_session(session_file)



def load_session(path: str | pathlib.Path) -> Session:
    """Load a single JSON session file.

    Parameters on the JSON object:
        session, mode, frame_count, duration_sec, total_samples_a, total_samples_b,
        sample_rate, first_frame, last_frame, samples_a, [samples_b]
    """
    p = pathlib.Path(path)
    with open(p, "r") as f:
        raw = json.load(f)

    sa = np.array(raw["samples_a"], dtype=np.float64)
    sb = np.array(raw.get("samples_b", []), dtype=np.float64) if raw.get("samples_b") else None

    return Session(
        session_id=raw["session"],
        mode=raw["mode"],
        duration_sec=raw["duration_sec"],
        sample_rate=raw["sample_rate"],
        samples_a=sa,
        samples_a_uv=sa * RAW_TO_UV * 1000.0,   # mV → μV
        samples_b=sb,
        samples_b_uv=sb * RAW_TO_UV * 1000.0 if sb is not None else None,
    )


def load_all_sessions(directory: str | pathlib.Path = None) -> List[Session]:
    """Return all sessions found in *directory*, sorted by session number."""
    if directory is None:
        directory = SESSION_DATA_DIR
    d = pathlib.Path(directory)
    files = sorted(d.glob("*.json"), key=lambda p: int(p.stem.split("_")[2]))
    return [load_session(f) for f in files]


# ── Plotting helpers ────────────────────────────────────────────────────────

def _trim_for_display(signal: np.ndarray, max_points: int = 3000) -> tuple[np.ndarray, np.ndarray]:
    """Downsample *signal* to *max_points* for fast display without aliasing artifacts."""
    n = len(signal)
    if n <= max_points:
        return np.arange(n), signal
    step = n / max_points
    idx = np.arange(max_points) * step
    # simple linear interpolation via numpy
    return idx, np.interp(idx, np.arange(n), signal)


def plot_signal(
    session: Session,
    processed_a: Optional[np.ndarray] = None,
    processed_b: Optional[np.ndarray] = None,
    title: str = "ECG Signal",
    save_path: Optional[str] = None,
    y_limits: Optional[tuple[float, float]] = None,
) -> plt.Figure:
    """Plot raw and (optionally) processed ECG channels.

    Channels A and B are shown in separate subplots stacked vertically.
    Raw trace in dark grey, processed in colour.
    """
    n_ch = session.channel_count
    fig, axes = plt.subplots(n_ch, 1, figsize=(14, 3 * n_ch), sharex=True)
    if n_ch == 1:
        axes = [axes]

    colors = DEFAULT_LEAD_COLORS
    channels = [("a", session.samples_a_uv, processed_a),
                ("b", session.samples_b_uv, processed_b)]

    for ax, (key, raw, proc) in zip(axes, channels):
        t_raw, sig_raw = _trim_for_display(raw, max_points=3000)
        ax.plot(t_raw, sig_raw, color="lightgrey", linewidth=0.5, alpha=0.7, label="raw")
        if proc is not None:
            t_proc, sig_proc = _trim_for_display(proc, max_points=3000)
            ax.plot(t_proc, sig_proc, color=colors[key], linewidth=0.8, label="processed")
        ax.set_ylabel("μV")
        ax.set_title(f"Lead {key.upper()} — {title}")
        ax.legend(loc="upper right", fontsize=8)
        ax.grid(True, alpha=0.3)
        if y_limits:
            ax.set_ylim(y_limits)

    axes[-1].set_xlabel("Time (s)")
    fig.suptitle(f"Session {session.session_id} | {session.mode} | {session.sample_rate} Hz | {session.duration_sec:.1f}s",
                 fontsize=11, fontweight="bold")
    fig.tight_layout()

    if save_path:
        fig.savefig(save_path, dpi=150, bbox_inches="tight")
    plt.close(fig)
    return fig


def zoom_region(
    session: Session,
    processed_a: Optional[np.ndarray] = None,
    t_start: float = 5.0,
    t_end: float = 10.0,
    save_path: Optional[str] = None,
    title: str = "",
) -> plt.Figure:
    """Zoom into a time region for detailed visual inspection."""
    t = session.time
    mask = (t >= t_start) & (t < t_end)
    n_zoom = min(mask.sum(), 1500)

    fig, axes = plt.subplots(2, 1, figsize=(12, 5), sharex=True)
    colors = DEFAULT_LEAD_COLORS

    for ax, key in zip(axes, ["a", "b"] if session.channel_count == 2 else ["a"]):
        raw_ch = session.samples_a_uv if key == "a" else session.samples_b_uv
        proc_ch = processed_a if key == "a" else processed_a  # type: ignore[arg-type]

        ax.plot(t[mask], raw_ch[mask], color="lightgrey", linewidth=0.5, alpha=0.6, label="raw")
        if proc_ch is not None:
            ax.plot(t[mask], proc_ch[mask], color=colors[key], linewidth=1.0, label="processed")
        ax.set_ylabel("μV")
        ax.set_title(f"Lead {key.upper()} zoom {t_start:.1f}–{t_end:.1f}s | {title}")
        ax.legend(fontsize=8)
        ax.grid(True, alpha=0.3)

    axes[-1].set_xlabel("Time (s)")
    fig.tight_layout()

    if save_path:
        fig.savefig(save_path, dpi=150, bbox_inches="tight")
    plt.close(fig)
    return fig


# ── Session JSON serialization ───────────────────────────────────────────────

def session_to_json(session: Session, processed_a: Optional[np.ndarray] = None,
                    processed_b: Optional[np.ndarray] = None) -> dict:
    """Serialize a *Session* (optionally with processed channels) to a JSON-able dict.

    Keeps the same top-level keys as the raw session files, plus ``processed_a``
    and ``processed_b`` keys when the corresponding arrays are provided.
    """
    result: dict = {
        "session": session.session_id,
        "mode": session.mode,
        "duration_sec": session.duration_sec,
        "sample_rate": session.sample_rate,
        "samples_a": session.samples_a.tolist(),
        "samples_a_uv": session.samples_a_uv.tolist(),
    }
    if session.samples_b is not None:
        result["samples_b"] = session.samples_b.tolist()
        result["samples_b_uv"] = session.samples_b_uv.tolist()  # type: ignore[union-attr]

    if processed_a is not None:
        result["processed_a"] = processed_a.tolist()
    if processed_b is not None:
        result["processed_b"] = processed_b.tolist()

    return result


def save_session_json(session: Session, processed_a: Optional[np.ndarray] = None,
                      processed_b: Optional[np.ndarray] = None,
                      path: str | pathlib.Path = "stdout") -> None:
    """Write a *Session* (optionally with processed channels) as JSON.

    Defaults to stdout; pass a file path to write to disk.
    """
    data = session_to_json(session, processed_a, processed_b)
    json_str = json.dumps(data)
    if str(path) == "stdout":
        print(json_str)
    else:
        with open(pathlib.Path(path), "w") as f:
            f.write(json_str)
