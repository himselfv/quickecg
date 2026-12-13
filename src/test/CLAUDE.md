## BandPass tests & cross-validation harness
`processing/BandPassTest.kt` contains the full test suite for band-pass filter algorithms (RC, Butterworth, Chebyshev). It also includes a **Python cross-validation harness** (`crossValidatesAgainstScipy`) that, for every combination of algorithm × order (2/4/6/8) × direction:
1. Loads an ECG session fixture from `test_data/ecg_sessions/` (synthetic, same JSON format used by the Python scripts; regenerate with `signal_proc/generate_synthetic_sessions.py`).
2. Runs the Kotlin `bandPass()` with that config.
3. Spawns `signal_proc/test_bandpass.py` via `ProcessBuilder` with matching params, capturing the JSON output.
4. Decodes the JSON and compares element-wise.

### Python environment
Both harnesses use the project venv if present (`.venv/Scripts/python.exe` on Windows, `.venv/bin/python` elsewhere), otherwise system `python`. Required packages: `pip install -r signal_proc/requirements.txt` (numpy, scipy, matplotlib, PyWavelets). If no usable environment is found, `PythonFixups.assumePythonAvailable()` skips the cross-validation tests instead of failing them (they show as skipped in the report). CI creates the venv and installs the requirements.

### Two traps worth remembering

**The scipy reference must use `output="sos"`.** Scipy's own ba-form filter is unstable at orders 6 and 8. iirj is a biquad cascade, i.e. the `sos` equivalent, and agrees with `sosfilt`.

**Synthetic test tones must end on a zero crossing.** The bidirectional filter odd-extends the signal, and an odd reflection only continues a sine smoothly if the last sample sits at a zero crossing. Real ECG is unaffected (it has passband content and quieter edges).

## DWT tests & cross-validation
`processing/DwtTest.kt` cross-validates `dwtDenoise` against `signal_proc/test_dwt.py` (same harness as above). `runPythonDwt(sessionId, cfg)` forwards the whole `DwtConfig` plus `REFLECTIVE_PADDING`, so the two sides cannot drift apart in parameters again. Agreement is exact after the Float conversion; forward coefficients agree to ~1e-12.

### Traps
**JWave and pywt sample sym4 at a different phase.** Same filters, but JWave correlates and pywt convolves, so per-level alignment differs. Negating detail coefficients (the old approach) or shifting does not help. The reference uses `jwave_sym4()`, which only re-indexes the filters; the transform is still pywt's.

**Synthetic tones expose the noise-σ strategy.** A clean sine is stationary in its band, so a band that estimates σ from its own coefficients treats the sine as noise and removes it. That is why D4–D5 borrow σ(D3) (see `processing/CLAUDE.md`).
