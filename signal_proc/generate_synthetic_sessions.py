"""Generate the synthetic ECG fixtures in test_data/ecg_sessions/.

The repository ships five patient-free recordings that stand in for real device
captures.  They keep the original file names, JSON schema, capture modes and
sample counts, so every consumer (Kotlin tests, Python research scripts) works
unchanged.

The signals are deterministic: the same seed and NumPy version reproduce the
files exactly, so a regenerated fixture normally shows no diff.

    .venv/Scripts/python signal_proc/generate_synthetic_sessions.py
    .venv/Scripts/python signal_proc/generate_synthetic_sessions.py --verify-only

Signal model per channel: PQRST complexes at a slightly irregular rate (respiratory
sinus arrhythmia), low-frequency baseline wander, white + 50/100 Hz noise, with an
optional movement artifact.  Lead B in dual-lead sessions is lead II of the same
heart vector, so the two channels are correlated but not copies.
"""

from __future__ import annotations

import argparse
import json
import math
import pathlib
from dataclasses import dataclass

import numpy as np

FS = 300
RAW_PER_MV = 3276.8
BASE_SEED = 20261124

# (name, offset_s, amplitude_mV, sigma_s) — a Gaussian bump per wave.
WAVES = {
    "I": (
        ("P", -0.160, 0.10, 0.035),
        ("Q", -0.022, -0.05, 0.012),
        ("R", 0.000, 1.00, 0.017),
        ("S", 0.026, -0.12, 0.016),
        ("T", 0.250, 0.22, 0.065),
    ),
    "II": (
        ("P", -0.160, 0.15, 0.035),
        ("Q", -0.022, -0.08, 0.012),
        ("R", 0.000, 1.18, 0.017),
        ("S", 0.026, -0.18, 0.016),
        ("T", 0.250, 0.30, 0.065),
    ),
}


@dataclass(frozen=True)
class SessionSpec:
    session: int
    mode: str
    frames: int
    bpm: float
    amplitude: float
    baseline_common: float   # shared baseline wander, raw counts RMS
    baseline_own: float      # per-channel baseline wander, raw counts RMS
    noise: float             # white noise sigma, raw counts
    hum50: float
    hum100: float
    lead_b_gain: float = 1.0
    motion: bool = False

    @property
    def dual(self) -> bool:
        return self.mode == "DUAL_LEAD_300HZ"

    @property
    def samples_per_frame(self) -> int:
        # A 20-byte notification holds 10 samples total: 10 in single-lead mode,
        # 5 interleaved A/B pairs in dual-lead mode.
        return 5 if self.dual else 10

    @property
    def sample_count(self) -> int:
        return self.frames * self.samples_per_frame

    @property
    def filename(self) -> str:
        return f"ecg_session_{self.session}_{self.mode}.json"


SPECS = (
    SessionSpec(1, "SINGLE_LEAD_300HZ", 1014, 65.0, 0.95, 0.0, 650.0, 55.0, 40.0, 12.0),
    SessionSpec(2, "SINGLE_LEAD_300HZ", 1007, 72.0, 0.85, 0.0, 900.0, 75.0, 55.0, 18.0),
    SessionSpec(3, "DUAL_LEAD_300HZ", 2319, 68.0, 0.90, 700.0, 450.0, 70.0, 50.0, 15.0, 1.10),
    SessionSpec(4, "DUAL_LEAD_300HZ", 903, 78.0, 0.92, 1000.0, 350.0, 90.0, 45.0, 25.0, 1.05, True),
    SessionSpec(5, "DUAL_LEAD_300HZ", 2158, 60.0, 1.00, 250.0, 850.0, 65.0, 35.0, 10.0, 1.15),
)


def beat_times(duration: float, bpm: float, rng: np.random.Generator) -> np.ndarray:
    """Beat onsets with respiratory RSA and a little jitter."""
    times = []
    t = 0.02
    while t < duration:
        times.append(t)
        rr = 60.0 / bpm * (1.0 + 0.03 * math.sin(2 * math.pi * 0.25 * t)
                           + float(rng.normal(0.0, 0.012)))
        t += rr
    return np.asarray(times)


def ecg_lead(t: np.ndarray, beats: np.ndarray, beat_amps: np.ndarray,
             lead: str, gain: float) -> np.ndarray:
    """Morphology in raw counts (no baseline, no noise)."""
    x = np.zeros_like(t)
    for centre, amp in zip(beats, beat_amps):
        for _name, offset, wave_amp, sigma in WAVES[lead]:
            x += amp * wave_amp * np.exp(-0.5 * ((t - centre - offset) / sigma) ** 2)
    return x * gain * RAW_PER_MV


def baseline_wander(n: int, rng: np.random.Generator, common: np.ndarray | None,
                    own_rms: float) -> np.ndarray:
    """Low-frequency drift: shared component plus a channel-specific one."""
    t = np.arange(n) / FS
    x = np.zeros(n)
    freqs = ((0.055, 0.45), (0.11, 0.32), (0.23, 0.23))
    norm = math.sqrt(sum(w * w for _, w in freqs))
    for f, w in freqs:
        x += w * np.sin(2 * math.pi * f * t + rng.uniform(0.0, 2 * math.pi))
    x *= own_rms / norm
    if common is not None:
        x += common
    return x


def make_noise(n: int, rng: np.random.Generator, sigma: float,
               hum50: float, hum100: float) -> np.ndarray:
    t = np.arange(n) / FS
    x = rng.normal(0.0, sigma, n)
    x += hum50 * np.sin(2 * math.pi * 50.0 * t + rng.uniform(0.0, 2 * math.pi))
    x += hum100 * np.sin(2 * math.pi * 100.0 * t + rng.uniform(0.0, 2 * math.pi))
    return x


def make_timestamps(frames: int, samples_per_frame: int,
                    rng: np.random.Generator) -> list[float]:
    step = samples_per_frame / FS
    ts = np.cumsum(rng.normal(step, step * 0.02, frames))
    ts -= ts[0]
    return [round(float(v), 6) for v in ts]


def generate(spec: SessionSpec) -> dict:
    rng = np.random.default_rng([BASE_SEED, spec.session])
    n = spec.sample_count
    duration = n / FS
    t = np.arange(n) / FS

    beats = beat_times(duration, spec.bpm, rng)
    beat_amps = 1.0 + rng.normal(0.0, 0.04, beats.size)

    common = None
    if spec.baseline_common > 0:
        common = baseline_wander(n, rng, None, spec.baseline_common)

    a = ecg_lead(t, beats, beat_amps, "I", spec.amplitude)
    a += baseline_wander(n, rng, common, spec.baseline_own)
    a += make_noise(n, rng, spec.noise, spec.hum50, spec.hum100)

    b = None
    if spec.dual:
        b = ecg_lead(t, beats, beat_amps, "II", spec.amplitude * spec.lead_b_gain)
        b += baseline_wander(n, rng, common, spec.baseline_own)
        b += make_noise(n, rng, spec.noise, spec.hum50, spec.hum100)

    if spec.motion:
        envelope = np.exp(-0.5 * ((t - 6.5) / 0.9) ** 2)
        artifact = 1500.0 * envelope * np.sin(2 * math.pi * 1.1 * t)
        a += artifact
        if b is not None:
            b += artifact

    samples_a = np.clip(np.rint(a), -32000, 32000).astype(int).tolist()
    samples_b = ([] if b is None
                 else np.clip(np.rint(b), -32000, 32000).astype(int).tolist())

    first_frame = 1000 + 700 * (spec.session - 1)
    return {
        "session": spec.session,
        "mode": spec.mode,
        "frame_count": spec.frames,
        "duration_sec": round(duration, 1),
        "total_samples_a": n,
        "total_samples_b": 0 if b is None else n,
        "sample_rate": FS,
        "first_frame": first_frame,
        "last_frame": first_frame + spec.frames - 1,
        "samples_a": samples_a,
        "samples_b": samples_b,
        "timestamps": make_timestamps(spec.frames, spec.samples_per_frame, rng),
    }


# ── Verification ─────────────────────────────────────────────────────────────

def band_rms(x: np.ndarray, low: float, high: float) -> float:
    from scipy import signal

    sos = signal.butter(4, [low, high], btype="band", fs=FS, output="sos")
    return float(np.sqrt(np.mean(signal.sosfiltfilt(sos, x) ** 2)))


def verify(spec: SessionSpec, data: dict) -> list[str]:
    """Return a list of failed checks (empty = pass)."""
    from scipy import signal

    errors = []
    n = spec.sample_count
    a = np.asarray(data["samples_a"], dtype=float)
    b = np.asarray(data["samples_b"], dtype=float) if data["samples_b"] else None

    def check(cond: bool, msg: str) -> None:
        if not cond:
            errors.append(msg)

    check(data["session"] == spec.session, "session id")
    check(data["mode"] == spec.mode, "mode")
    check(data["frame_count"] == spec.frames, "frame_count")
    check(len(a) == n and data["total_samples_a"] == n, "samples_a length")
    check(len(data["timestamps"]) == spec.frames, "timestamps length")
    check(all(x1 > x0 for x0, x1 in zip(data["timestamps"], data["timestamps"][1:])),
          "timestamps monotonic")
    check(np.all(np.abs(a) < 30000), "samples_a within ADC range")
    if b is not None:
        check(len(b) == n and data["total_samples_b"] == n, "samples_b length")
        check(np.all(np.abs(b) < 30000), "samples_b within ADC range")
    else:
        check(spec.mode == "SINGLE_LEAD_300HZ", "samples_b present for dual mode")

    low_rms = band_rms(a, 0.05, 0.5)
    qrs_rms = band_rms(a, 8.0, 25.0)
    hf_rms = band_rms(a, 40.0, 149.0)
    check(low_rms > 50.0, f"baseline wander too weak ({low_rms:.1f})")
    check(qrs_rms > 100.0, f"QRS band too weak ({qrs_rms:.1f})")
    check(hf_rms > 5.0, f"HF noise too weak ({hf_rms:.1f})")

    qrs = signal.sosfiltfilt(signal.butter(4, [8, 25], btype="band", fs=FS, output="sos"), a)
    peaks, _ = signal.find_peaks(
        qrs, distance=int(0.4 * FS), prominence=0.3 * float(np.max(qrs)),
    )
    rr = np.diff(peaks) / FS
    if rr.size:
        bpm = 60.0 / float(np.median(rr))
        check(50.0 < bpm < 90.0, f"implausible rate ({bpm:.1f} bpm)")

    check(float(np.ptp(a[:10])) > 200.0, "first batch has no QRS activity")
    if b is not None:
        corr = float(np.corrcoef(a, b)[0, 1])
        check(0.0 < corr < 0.98, f"lead correlation out of range ({corr:.3f})")

    return errors


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--out-dir", type=pathlib.Path,
                        default=pathlib.Path(__file__).resolve().parent.parent
                        / "test_data" / "ecg_sessions")
    parser.add_argument("--verify-only", action="store_true",
                        help="check the existing files instead of regenerating")
    args = parser.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)
    failed = False
    for spec in SPECS:
        path = args.out_dir / spec.filename
        if args.verify_only:
            data = json.loads(path.read_text())
        else:
            data = generate(spec)
            path.write_text(json.dumps(data))
        errors = verify(spec, data)
        status = "FAIL" if errors else "ok"
        a = np.asarray(data["samples_a"])
        print(f"{spec.filename}: {status} | {len(a)} samples | "
              f"min={a.min()} max={a.max()} | "
              f"{' | '.join(errors) if errors else ''}".rstrip(" |"))
        failed |= bool(errors)

    if failed:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
