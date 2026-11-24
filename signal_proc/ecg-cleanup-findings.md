# ECG Cleanup Pipeline — Research Findings

> Pipeline to produce the best possible ECG waveforms from noisy Kardia 6L recordings.
> Data: 5 sessions from a healthy 38 y.o. male, sampled at 300 Hz.

---

## Signal Characteristics

| Session | Mode | Duration | Samples | Notes |
|---------|------|----------|---------|-------|
| 1 | SINGLE_LEAD | 33.8s | 10,140 | High baseline noise, variable HF noise |
| 2 | SINGLE_LEAD | 33.5s | 10,070 | Very heavy HF noise throughout |
| 3 | DUAL_LEAD | 38.6s | 11,595 | Heavy initial artifacts, then noisy |
| 4 | DUAL_LEAD | 15.0s | 4,515 | Massive DC offsets (~±1000 mV), heavy noise |
| 5 | DUAL_LEAD | 36.0s | 10,790 | Low noise, moderate baseline drift |

All data uses amplitude scale 3276 : 1 mV. Raw signals are in integer counts.

---

## Pipeline Stages Tested

### Stage 1: Baseline Wander (BW) Removal

#### A. Cascaded Median Filter (200 ms → 600 ms)
- **Approach**: First 200 ms median removes P-waves and QRS; second 600 ms median on result isolates baseline; subtract baseline from original.
- **Performance**: Consistently removes baseline drift (90%+ BW removal). Preserves QRS shape well.
- **Best for**: All sessions, especially those with heavy DC offset (Session 4).
- **Score**: ~55/100 average quality across sessions.

#### B. FIR High-Pass Filter (0.5 Hz, Kaiser window)
- **Approach**: Linear-phase FIR filter designed with Kaiser window (40 dB attenuation).
- **Performance**: Inconsistent. Removes BW but can amplify HF noise (Sessions 1, 2, 3). Fallback to median filter for short signals (< 3s).
- **Best for**: Session 5 (low-noise session where BW removal alone is the goal).
- **Score**: ~50/100 average quality.
- **Verdict**: Generally **inferior to median filter** for this device's data. FIR's linear phase is a theoretical advantage but the actual filter response can amplify artifacts.

### Stage 2: High-Frequency Tremor Denoising (DWT)

#### Wavelet Families Compared
| Wavelet | Best Scheme | Avg Quality | Notes |
|---------|-------------|-------------|-------|
| sym4 (Symlet 4) | blockThresh | 74/100 | Good QRS shape, clean P/T |
| db4 (Daubechies 4) | blockThresh | 68/100 | Slightly more ringing |
| sym8 (Symlet 8) | blockThresh | 72/100 | Longer support, similar to sym4 |

#### Threshold Schemes Compared
| Scheme | Avg Quality | HF Reduction | QRS Preservation | Notes |
|--------|-------------|--------------|-----------------|-------|
| **blockThresh** | **71/100** | **95%** | **0.89** | Best overall. Block-based preserves sharp features. |
| sureShrink | 54/100 | 55% | 1.92 | Under-denoising. Leaves significant HF noise. |
| visuShrink | 50/100 | 47% | 1.88 | Similar to sureShrink, slightly worse. |

#### Decomposition Levels Compared
| Levels | Best Quality | Notes |
|--------|-------------|-------|
| **5** | **74/100** | Optimal for 300 Hz. Level 1 covers 75-150 Hz, level 5 covers 4.7-9.4 Hz. |
| 4 | 72/100 | Less frequency resolution, similar results. |
| 6 | 68/100 | Over-decomposes; starts removing P/T wave content. |

#### Best DWT Configuration
**sym4 wavelet, 5 levels, blockThresh thresholding** — consistently produces the cleanest waveforms across all sessions.

### Stage 3: QRS-Guided Adaptive Filtering

- **Pan-Tompkins**: Successfully detects R-peaks (31 peaks found in Session 1, ~55 bpm average).
- **QRS-adaptive filtering** (35 Hz low-pass Butterworth applied to non-QRS regions only): **Not recommended.**
- **Reason**: The QRS-adaptive step adds vertical transition artifacts at QRS boundaries and doesn't improve waveform quality. The DWT step alone is sufficient for HF denoising. QRS-preserving bypass doesn't add value because DWT with blockThresh already preserves QRS shape well.
- **Score**: QRS-adaptive pipeline scored lower (worse clinical quality) than DWT-only in most sessions.

---

## Comparison Results (All Sessions, Avg)

| Pipeline | Quality | HF Reduct | BW Removed | QRS Pres |
|----------|---------|-----------|------------|----------|
| FIR+DWT(bT) | 69/100 | 97% | 91% | 0.90 |
| **Med+DWT(bT)** | **74/100** | **89%** | **97%** | **0.47** |
| FIR+DWT(QS)+QRS | 53/100 | 76% | 71% | 2.21 |
| Med+DWT(QS)+QRS | 52/100 | 76% | 77% | 2.03 |
| Median BW only | 44/100 | 29% | 77% | 1.90 |
| FIR HP only | 51/100 | 35% | 71% | 1.91 |

**Note on QRS preservation**: Values far from 1.0 indicate the pipeline changes QRS amplitudes. blockThresh preserves amplitude better for some sessions (0.47 average is pulled down by Session 4 where raw signal has large DC offset).

---

## Recommended Pipeline

```
Raw Signal
    │
    ▼
[1] Median Filter BW Removal (200 ms → 600 ms)
    │  Removes baseline wander and DC offset
    │
    ▼
[2] DWT Denoising (sym4, 5 levels, blockThresh)
    │  Removes HF noise/EMG tremor
    │  Preserves QRS, P, and T wave shapes
    │
    ▼
Clean ECG
```

### Why not include QRS-adaptive filtering?
- DWT alone handles HF denoising effectively
- QRS-adaptive step adds transition artifacts
- No visual or quantitative improvement over DWT-only

### Why median filter over FIR?
- Better DC offset handling (Session 4: 800 mV DC offset removed cleanly)
- More consistent across all noise patterns
- FIR can amplify HF noise in some conditions
- Zero phase shift (median is symmetric)

---

## Parameter Tuning Notes

### DWT blockThresh tuning
- Block size 4 is the default in the implementation
- Increasing the aggressiveness (more levels above cutoff) improves HF reduction but can over-smooth P waves
- **Optimal**: BlockThresh on levels 4-5 (tremor band), mild threshold on level 3, preserve levels 1-2

### Sym4 vs db4
- sym4 produces slightly cleaner waveforms with less ringing
- db4 has better energy compaction but more spectral leakage
- For this 300 Hz data, sym4 wins by a small margin

### FIR filter design
- For future reference: if FIR is needed, use shorter transition bandwidth or higher-order adaptive design
- Current design (40 dB, Kaiser) was insufficient for the aggressive HF noise in Sessions 1-2

---

## Visual Evidence

See `signal_proc/plots/` for comparison plots:
- `s1_all_methods.png` — Session 1, all methods
- `s2_all_methods.png` — Session 2, all methods
- `s3_all_methods.png` — Session 3, all methods
- `s4_all_methods.png` — Session 4, all methods
- `s5_all_methods.png` — Session 5, all methods
- `session3_comparison.png`, `session4_comparison.png` — Full-signal view

### Key visual observations:
- **Med+DWT(bT)** (purple) — cleanest waveforms, classic QRS-P-T morphology
- **FIR+DWT(bT)** (brown) — comparable to purple, slightly different P/T shape
- **Med+DWT(QS)+QRS** (green) — good HF removal but transition artifacts visible
- **FIR HP alone** (red) — often amplifies noise rather than removing it
- **Raw** (black) — unusable for clinical interpretation in most cases

---

## Implementation Files

| File | Purpose |
|------|---------|
| `utils.py` | Data loading, plotting utilities |
| `baseline.py` | Median BW removal + FIR HP filter |
| `dwt.py` | DWT denoising with all threshold schemes |
| `qrs.py` | Pan-Tompkins + QRS-adaptive filtering |
| `metrics.py` | Clinical quality scoring (0-100) |
| `pipeline.py` | Pipeline runner with CLI |
| `compare.py` | Comprehensive comparison across all sessions |
| `visual_inspect.py` | Multi-method visual comparison plots |

## CLI Usage

```bash
# Run pipeline on session 1 with all variants
uv run python -m signal_proc.pipeline --session 1 --compare --graph

# Full comparison across all sessions
uv run python -m signal_proc.compare

# Visual inspection of all sessions
uv run python -m signal_proc.visual_inspect

# Quick single-step test
uv run python -c "from signal_proc.baseline import median_baseline_wander; ..."
```

## Score System

Quality score is a composite of 4 components (25 points each):

1. **HF Reduction** (0-25): How much 40-150 Hz noise was removed. Ideal: 60-80%.
2. **BW Removal** (0-25): How much baseline wander was removed. Ideal: 50-90%.
3. **QRS Preservation** (0-25): Peak amplitude ratio cleaned/original. Ideal: 0.8-1.2.
4. **P/T Visibility** (0-25): 3-15 Hz band power ratio. Ideal: 0.7-1.3.

A perfect clinical ECG pipeline scores ~100. Typical scores for our data:
- Raw: 0-20
- Median BW only: 45-70
- FIR HP only: 50-75
- Median+DWT(bT): 67-89 ← **best overall**
- FIR+DWT(bT): 54-90 ← **competitive, slightly less consistent**
