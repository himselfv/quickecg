## Recording pipeline

`Recorder` owns the full capture pipeline. `RawFileFormat` owns file I/O (format, write, read).

### Raw file format (version 1)

10-byte header followed by interleaved Int16 LE samples:

| Offset | Size | Content |
|--------|------|---------|
| 0–3 | 4 | Magic: `K`, `R`, `D`, `0x01` |
| 4 | 1 | Mode digit: `'1'`..`'4'` (last char of trigger code M1..M4) |
| 5–6 | 2 | Sample rate: UInt16 LE (300 or 600) |
| 7 | 1 | Channel count: 1 or 2 |
| 8–9 | 2 | Reserved (0x00) |

Payload: for 2 channels, interleaved as A0, B0, A1, B1, ...

`RawFileFormat.read(path, meta)` returns `RecordingData` (or null on bad header/missing file).
`RecordingIndex.delete(id)` removes both the JSON index entry and the raw file.


### Recorder state machine
`IDLE → WAITING_ELECTRODES → RECORDING → REVIEW`

- `start(mode)` — called by ViewModel when BleManager reaches OPEN (with `bleManager.openMode`, i.e. what the device actually streams), or after re-triggering the device. Discards any capture in progress, moves to WAITING_ELECTRODES. Ignored in REVIEW.
- `reset()` — called when BleManager drops to IDLE. No-op if in REVIEW.
- `accept()` / `retake()` — user decision in REVIEW. Recorder doesn't touch scanning; the ViewModel restarts the scan.
- Entering REVIEW makes the ViewModel close the device.
- Capture settings come from `recorder.settings` (AppSettings), kept current by the ViewModel.

### 1-lead / 6-lead
`mode` = what the device streams (decoding, raw file format). `sixLead` = user's choice.
- Everything streamed is always collected and written to the raw file, unchanged.
- `sixLead = false` on a 2-stream capture hides stream B: the UI doesn't show it, electrode detection
  only requires stream A (the analysis is re-wrapped with `requiredChannelCount = 1`), and
  `persistRecording()` rewrites the file without B (`RawFileFormat.dropChannelB`) at save time.
- Switching 1→6 while the device streams 1-lead (ViewModel): `bleManager.sendTrigger(6-lead)` on the open connection + `recorder.start(newMode)`. No reconnect. (Re-triggering an open device has not yet been verified on real hardware.)

### Electrode gating
Recorder subscribes once in `init` to `bleManager.electrodeStatus` (a stable StateFlow mirrored from
the active handler — see `ble/CLAUDE.md`). `applyElectrodeAnalysis()` re-wraps it with the required
channel count for the current `sixLead` choice and drives the state machine:
- WAITING_ELECTRODES → RECORDING when all required electrodes are connected
  (skipped entirely if `settings.waitForElectrodes` is false);
- RECORDING → silent cancel if an electrode drops within the grace period, otherwise REVIEW(ABORTED)
  (only if `settings.abortOnElectrodeRemoval`).

### Packet subscription
Recorder subscribes to `bleManager.ecgPackets` in `init`, not in `start()`. This avoids a race where packets arrive before the coroutine launched by `start()` is scheduled. The subscription filters by state internally — packets are processed only in WAITING_ELECTRODES and RECORDING.

`onPacket()` is the single recording path: writes samples to the raw file, counts them, updates
elapsed time, feeds the waveform buffer, and auto-stops (COMPLETE) at
`sampleRate * settings.recordingDurationSeconds`.

### Waveform
`_waveformA` / `_waveformB` are updated on every packet regardless of recording state — the UI can show a live preview during WAITING_ELECTRODES.
