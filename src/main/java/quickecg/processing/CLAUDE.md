# SignalProcessing
Pure signal processing functions. ECG cleanup pipeline: see `signal_proc/ecg-cleanup-findings.md`.
Keep static functions at package-level.

## DWT
- `dwtDenoise(signal, sampleRate, config)` — JWave Symlet 4, 5-level decomposition, BlockJS/NeighBlock James-Stein shrinkage
- `DwtConfig` — per-band `BlockThreshConfig` (d1D2, d3D4, d5) with aggression, blockSize, neighborWeight
- `BlockThreshConfig` — single-level threshold config (aggression 0-3, blockSize 4/8/16, neighborWeight 0-4)
- **BlockJS**: James-Stein shrinkage per block of coefficients.
- **NeighBlock**: `neighborWeight > 0` blends a block's energy (convexly) with its neighbours', Gaussian-weighted. It smooths decisions across blocks, it does not move the overall threshold level.
- **Caching**: block energies precomputed in one pass (O(n)), then read from cache per block.
- Bands at 300 Hz: D1 75–150, D2 37.5–75, D3 18.75–37.5, D4 9.4–18.75 (most of QRS), D5 4.7–9.4 (much of P), C5 < 4.7 Hz (most of T, never thresholded).
- **Noise σ** (`σ = MAD / 0.6745`, real-data coefficients only): D1–D3 each estimate their own, D4–D5 reuse σ(D3).
  D4–D5 hold the ECG itself, so their own MAD measures signal: with it a clean 10 Hz sine came out at 2.5 %.
  σ(D1) everywhere (classic BlockJS) lies on the same distortion/noise curve on real ECG, it just needs ~8× the aggression.
  Analysis: `signal_proc/dwt_sigma_analysis.py`.
- `REFLECTIVE_PADDING` switches power-of-2 padding between repeat-last-sample and mirroring; the pywt reference follows it.
- Pass `null` for config to skip DWT entirely (return signal unchanged)
- Pass `aggression == 0` to skip thresholding (fast pass-through, preserves coefficients exactly)
- **JWave vs pywt**: same sym4 filters, different sampling phase (JWave correlates at `2i+j`, pywt convolves at `2i+L/2-m`).
  No sign flip or shift fixes it; `jwave_sym4()` in `signal_proc/test_dwt.py` re-indexes the filters for pywt and then matches to ~1e-12.

## MedianFilter
Rolling window median filter.

## BandPass
- `bandPass(samples, sampleRate, config)` — configurable band-pass: RC, Butterworth, Chebyshev IIR
- `BandPassConfig` — algorithm + low/high cutoff + bidirectional + order (for IIR filters)
- `BandAlgorithm` enum — RC (1st-order), Butterworth (maximally-flat), Chebyshev (0.5 dB ripple)
- Butterworth/Chebyshev are **iirj** (`uk.me.berndporr.iirj`) biquad cascades — no filter design of our own.
- Bidirectional = zero-phase, forward-backward filtering, equivalent to `scipy.signal.sosfiltfilt`.
- Unidirectional = one forward pass from zero state, no padding, equivalent to `scipy.signal.sosfilt`.
- `bandPass(samples, sampleRate, low, high)` — convenience overload (RC, 0.5–40 Hz)
- `bandPassShort(...)` — ShortArray variants

## Utils
- `clean(raw, sampleRate, dwtConfig, bandPassConfig, medianFilterEnabled, denoiseType)` — full pipeline
  - Stage 1: Median baseline wander removal (200ms → 600ms cascaded median)
  - Stage 2: Optional denoising — NONE / DWT / BANDPASS
- `cleanShort(...)` — ShortArray variant
- `medianBaselineWander(signal, sampleRate)` — cascaded median filter for DC/baseline removal
- `analyze(channels, sampleRate, forConnect)` — electrode detection from sample arrays
- `DenoiseType` enum — NONE, DWT, BANDPASS
- `mad`, `median`, `crestFactor`, `excessKurtosis` — signal statistics
- `ElectrodeAnalysis` / `ChannelAnalysis` — result types for electrode detection

## Stats
Signal stats processors: BasicStatsProcessor (MAD, kurtosis, crest factor), EcgStatsProcessor (R-peaks, HRV, BPM, morphology), RPeakDetector.
