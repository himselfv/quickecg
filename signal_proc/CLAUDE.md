Python-based research pipeline for denoising Kardia 6L ECG recordings. Explores multiple signal-processing approaches, scores them clinically and produces comparison plots.


## Files

- pipeline.py: Master CLI runner — executes pipeline steps, computes metrics, saves plots and `results/metrics_summary.json`
- compare.py: Comprehensive comparison across all sessions and method variants — writes `results/full_metrics.json`
- visual_inspect.py: Multi-method overlay plots for visual quality assessment
- qrs.py: Pan-Tompkins QRS detector + QRS-guided adaptive filtering
- metrics.py: Clinical quality scoring — composite 0-100 score from 4 components (25 pts each): HF reduction, BW removal, QRS preservation, P/T visibility
- utils.py Shared utilities: `Session` dataclass, JSON loading, matplotlib plot helpers (`plot_signal`, `zoom_region`), `_trim_for_display` downsampling
- generate_synthetic_sessions.py: Deterministic generator for the five session fixtures in `test_data/ecg_sessions/` (PQRST + baseline wander + noise). `--verify-only` re-checks the existing files.

- baseline.py: Baseline wander removal: cascaded median filter (200 ms → 600 ms) and FIR high-pass (0.5 Hz, Kaiser window)
- dwt.py: Discrete Wavelet Transform denoising (early research variant, not what the app runs)
- test_dwt.py: pywt reference of the app's `dwtDenoise` for `DwtTest.kt` cross-validation. Uses `jwave_sym4()` — sym4 re-indexed onto JWave's sampling grid; plain `pywt.Wavelet("sym4")` does *not* match JWave. `--sigma_mode` (global / local / local_carry, app = local_carry), `--padding` (edge / reflective).
- dwt_sigma_analysis.py: Which bands carry QRS/P/T, and how the noise-σ strategies compare on real sessions (window energies, ensemble-beat distortion vs residual noise).
- test_bandpass.py: SciPy band-pass reference for the Kotlin cross-validation test (`BandPassTest.crossValidatesAgainstScipy`). Must design with `output="sos"` — see below.
- verify_sos_stability.py: Standalone proof that scipy's default `(b, a)` band-pass form is unstable at order ≥ 6 (poles outside the unit circle) while `sos` is not. Explains the former order-6/8 mismatch against iirj.

- ecg-cleanup-findings.md: Detailed research findings document

All runnable scripts should use `argparse`. Common flags:
- `--graph` / `--output-dir DIR` — control plot generation and output location
- `--session N` — process only session N (0 = all)

All scripts use `matplotlib.use("Agg")` for headless rendering and save plots to `signal_proc/plots/` or `signal_proc/results/`.


## Data

Session JSON files live in `test_data/ecg_sessions/`. Five sessions, all sampled at 300 Hz.
They are **synthetic** — no patient data — and generated deterministically by
`generate_synthetic_sessions.py`. They keep the shape of some real captures
(session count, modes, frame/sample counts) so tests and research scripts run unchanged.
Regenerate with:

```
.venv/Scripts/python signal_proc/generate_synthetic_sessions.py
```

Each file is a flat object:

```json
{
  "session": 1,
  "mode": "SINGLE_LEAD_300HZ",
  "frame_count": 1014,
  "duration_sec": 33.8,
  "total_samples_a": 10140,
  "total_samples_b": 0,
  "sample_rate": 300,
  "first_frame": 1000,
  "last_frame": 2013,
  "samples_a": [1032, 1436, ...],
  "samples_b": [],
  "timestamps": [0.0, 0.032892, ...]
}
```

Key fields:
- `session` — integer ID (1-5)
- `mode` — `SINGLE_LEAD_300HZ` (3 sessions) or `DUAL_LEAD_300HZ` (3, 4, 5)
- `total_samples_a` / `total_samples_b` — sample counts per channel
- `sample_rate` — always 300 for these recordings
- `first_frame` / `last_frame` — BLE frame indices
- `samples_a` — integer raw ADC counts (lead A), length = `total_samples_a`
- `samples_b` — integer raw ADC counts (lead B), present only for dual-lead sessions; empty array for single-lead
- `timestamps` — per-notification arrival times in seconds, length = `frame_count`
- Raw values use scale **3276 counts = 1 mV**

A notification carries 10 samples: 10 sequential lead-A samples in single-lead mode,
5 A/B interleaved pairs in dual-lead mode, so dual-lead files have
`total_samples_a = frame_count * 5`.

`generate_synthetic_sessions.py` produces correlated leads (A≈I, B≈II) with respiratory
rate variation, baseline wander, white/50/100 Hz noise and one movement artifact
(session 4). `--verify-only` checks schema, monotonic timestamps, ADC range, spectral
content and plausibility of the detected heart rate.


## Metrics pipeline

Every method variant is scored using `ecg_quality_metrics()` from `metrics.py`:
1. **HF Noise Reduction** (40-150 Hz band power ratio) — target: 30-90%
2. **Baseline Wander Removal** (0.1-5 Hz band power ratio) — target: 50-95%
3. **QRS Preservation** (peak amplitude ratio cleaned/original) — target: 0.8-1.2
4. **P/T Visibility** (3-15 Hz band power ratio) — target: 0.7-1.3

Each scores 0-25, summed to a 0-100 composite. Metrics are saved as JSON (`results/metrics_summary.json`, `results/full_metrics.json`).
