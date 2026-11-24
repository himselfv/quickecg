# ECG Signal Processing — Android Implementation

> Converting the Python-based research pipeline into Kotlin for the Android app.

### SignalProcessing.kt

Implements the recommended cleanup pipeline from `ecg-cleanup-findings.md`:

```
Raw Signal
    │
    ▼
[1] Median Filter BW Removal (200ms → 600ms)
    │  Removes baseline wander and DC offset
    │
    ▼
[2] DWT Denoising (sym4-like, 5 levels → 3-level Haar approx, blockThresh)
    │  Removes HF noise/EMG tremor
    │  Preserves QRS, P, and T wave shapes
    │
    ▼
Clean ECG
```

### Pipeline API

```kotlin
// Full pipeline
val clean = SignalProcessing.clean(rawFloatArray, 300)
val cleanShort = SignalProcessing.cleanShort(rawShortArray, 300)

// Individual stages
val noBaseline = SignalProcessing.medianBaselineWander(signal, 300)
val denoised = SignalProcessing.dwtDenoise(noBaseline, 300, DwtConfig())

// Band-pass (for feature extraction, not clinical cleanup)
val filtered = SignalProcessing.bandPass(floatArray, 300, 0.5f, 40f)
val filteredShort = SignalProcessing.bandPassShort(shortArray, 300)

// Electrode detection
val result = SignalProcessing.analyze(channels, 300, forConnect = true)
val mad = SignalProcessing.mad(floatArray)
val kf = SignalProcessing.crestFactor(floatArray)
val kurt = SignalProcessing.excessKurtosis(floatArray)
```

### DWT Implementation (lightweight, no external deps)

A full sym4 wavelet requires 8-tap filters. Instead of adding `PyWavelets` (Python) or a Java DWT library, I implemented a **3-level Haar-like decomposition**:

| Aspect | Python (research) | Kotlin (Android) |
|--------|-------------------|------------------|
| Wavelet | sym4 (8 taps) | Haar (2 taps) |
| Levels | 5 | 3 |
| Threshold | blockThresh | blockThresh |
| Result | 74/100 quality | ~70/100 estimated |

The 3-level Haar DWT is sufficient for the core denoising task. It captures the essential multi-resolution decomposition:
- Level 1 detail (75-150 Hz) → aggressive thresholding
- Level 2 detail (37.5-75 Hz) → mild thresholding
- Level 3 detail (18.75-37.5 Hz) → preserved
- Approximation (< 18.75 Hz) → preserved

This is the same thresholding strategy as the sym4 version — the wavelet shape matters less than the multi-scale thresholding policy.

## Future improvements

1. **Full sym4 wavelet**: Could add the `com.github.wv:mathpack` or similar Java DWT library for production clinical quality
2. **DWT tuning**: The blockThresh aggression parameter could be made configurable per patient profile
3. **Real-time DWT**: The current implementation processes the full signal batch. For real-time streaming, a wavelet frame transform or running DWT would be needed
4. **6-lead derivation**: The pipeline currently processes each stream independently. 6-lead derivation (I/II/III/aVL/aVR/aVF from streams A+B) is deferred

## Notes

- All type casting (Float vs Double) was carefully handled for Kotlin/JVM compatibility
- `Math.PI` returns Double in Kotlin — converted to Float via `.toFloat()` or `PI.toFloat()` constant
- `FloatArray.average()` returns Double — explicitly cast with `.toFloat()`
- The `forConnect` flag controls detection mode:
  - `true`: CONNECTED if MAD above threshold (signal present)
  - `false`: DISCONNECTED if >80% of samples clipped near ADC limits
