# ECG Cleanup Pipeline — Quick Reference

## Recommended Pipeline

```
Raw Signal → [Median BW Removal] → [DWT Denoise] → Clean ECG
             (200ms→600ms)        (sym4, 5 levels, blockThresh)
```

## Key Results

- **Best overall**: Median BW + DWT(sym4, blockThresh) → 74/100 average quality
- **Runner-up**: FIR HP + DWT(db4, blockThresh) → 69/100 average quality
- **QRS-adaptive filtering**: Not recommended — adds artifacts without improvement
- **FIR HP vs Median BW**: Median consistently better for this device's data
- **DWT threshold**: blockThresh outperforms visuShrink and sureShrink
- **Wavelet**: sym4 slightly better than db4 or sym8
- **Levels**: 5 is optimal for 300 Hz sampling

## Files

- `ecg-cleanup-findings.md` — Full findings document (detailed)
- `pipeline.py` — Pipeline runner with CLI
- `compare.py` — Full comparison across all sessions
- `visual_inspect.py` — Multi-method visual comparison plots
- `utils.py` — Loading, plotting utilities
- `baseline.py` — Median BW removal + FIR HP filter
- `dwt.py` — DWT denoising (sym4, db4, sym8; sureShrink, visuShrink, blockThresh)
- `qrs.py` — Pan-Tompkins QRS detector + QRS-adaptive filtering
- `metrics.py` — Clinical quality scoring (0-100)

## Usage

```bash
# Full comparison
uv run python -m signal_proc.compare

# Visual inspection plots for all sessions
uv run python -m signal_proc.visual_inspect

# Single session pipeline
uv run python -m signal_proc.pipeline --session 1 --graph
```

## Notes

- Session 4 had massive DC offsets (~±1000 mV) — median filter handles this best
- All sessions show the same quality ranking pattern
- DWT blockThresh preserves QRS shape while removing 89-97% of HF noise
- FIR HP filter can amplify noise — avoid for this device
- QRS-adaptive step adds transition artifacts — skip it
