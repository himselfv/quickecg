This project is about decoding the protocol and writing an Android app to interact with a BLE ECG device.
The goal is to write a simple alternative to the official app. Key words: lightweight, useful.

Start with README.md.



## Device description
This app services BLE electrocardiographs. These can potentially have up to standard 12 electrodes but lightweight ones typically only have 2 or 3 (making up 1 or 2 electrode pairs) and currently we only support these. Devices that support 3 can typically operate in 1 lead or 6 lead modes. 1-lead mode uses 2 electrodes (left and right hand), 6-lead mode uses 3 electrodes (L, R hands and the left leg).

Each supported device type has its device handler. BLE manager enumerates devices and queries handlers for whether anyone supports them. If a device handler recognizes its device, BLE manager uses the handler to negotiate supported modes, connect, open the device and stream the data (which the handler converts from device-specific to neutral format).


### Kardia 6L
See /proto/kardia/protocol-analysis.md. The protocol is mostly understood although ironing out the exact details may still be needed.
Official app requires pairing the device and adding it to the app's device list before being able to capture from it. This is not neccessary, devices work as is.

#### BLE Protocol
- **Kardia Cmd** UUID: `AC060002-328C-A28F-9846-5A8AA212661B` — write trigger, read status indication
- **Kardia ECG** UUID: `AC060003-328C-A28F-9846-5A8AA212661B` — notifications with ECG data
- **Device Info** UUID: `0000180a-0000-1000-8000-00805f9b34fb` — serial, firmware, hardware
- **Key**: SHA256("Triangle" + deviceName), first 16 chars, prefixed with "K"
- **Trigger**: "M{mode} K{key}" written to cmd characteristic
- **Data**: 20-byte notifications = 10 × Int16 LE samples per notification

#### Device detection
Devices are detected either by the presence of custom handles or by name, whichever works first.


### Capture Modes
| Mode | Label | Trigger | Channels |
|------|-------|---------|----------|
| SINGLE_LEAD_300HZ | 1-lead 300Hz | M1 | 1 (A) |
| DUAL_LEAD_300HZ | 6-lead 300Hz | M2 | 2 (A + B interleaved) |
| SINGLE_LEAD_600HZ | 1-lead 600Hz | M3 | 1 (A) |
| DUAL_LEAD_600HZ | 6-lead 600Hz | M4 | 2 (A + B interleaved) |



## Target architecture

Two independent state axes — **connection** (owned by BleManager) and **capture** (owned by Recorder) — combined for the UI by a thin ViewModel.

```
ble/                   See ble/CLAUDE.md.
  BleManager.kt        Encapsulates most BLE specifics. Start/stop scan, notify about devices, connect/send trigger, receive gatt payloads. StateFlows only, no callback vars.
                       Methods that accept ActivityContext may show UI if given one.
                       No recording/ECG logic here.
  ElectrodeDetector.kt Rolling-buffer class for real-time electrode detection.
                       Delegates stat computation to BasicStatsProcessor.

  KardiaProtocol.kt    Modes, computeKey (unlock), buildTrigger, decode. Pure.
  KardiaDeviceHandler.kt Kardia device detection and handling.
  KardiaElectrodeDetector.kt Kardia-specific: floor/ceiling transition detection.

processing/            Pure ECG signal processing: median baseline wander removal, lightweight DWT denoising (sym4-like), band-pass filter, electrode detection, and signal statistics.
                       See processing/CLAUDE.md for further info.

recording/             See recording/CLAUDE.md.
  Recorder.kt          The one orchestrator. Subscribes ecgPackets, decodes, runs electrode detection over a rolling window, gates the trigger, buffers + writes the raw file, auto-stops, persists on accept.
                       Capture state: IDLE → WAITING_ELECTRODES → RECORDING → REVIEW.
  RawFileFormat.kt     Binary file format (10-byte header + interleaved Int16 LE). read() → RecordingData.
  EcgExporter.kt       Share intents for raw export and PDF export (PrintedPdfDocument, no extra deps).

data/                  See data/CLAUDE.md.
  model/Recording.kt   RecordingMeta, RecordingData, RecordingStatus enum.
  RecordingIndex.kt    JSON index (list.json). add/getAll/delete (deletes raw file too).
  AppSettings.kt       Settings data class with defaults.
  SettingsRepository.kt Settings persistence via DataStore. Flow-based.

ui/
  MainActivity.kt      Compose host. Permissions + ACTION_START_CAPTURE intent.
                       Navigation: ModalDrawer with CaptureScreen / SettingsScreen / RecordsScreen / RecordingViewScreen.
                       Holds selectedRecording (RecordingMeta?) and selectedYearMonth (YearMonth) as mutableStateOf.
                       Creates and owns SettingsRepository; collects settings flow once at top and passes AppSettings value to screens.
  DisclaimerDialog.kt  "Not a medical device" text + first-launch dialog (also shown in Settings → About). Keep in sync with README warning and PDF footer.
  viewModel/RecordViewModel.kt   Combines BleManager + Recorder flows into screen state, forwards user actions.

ui/screen
  NavigationDrawer.kt   Menu: Record, Recordings, Settings, Exit.
  CaptureScreen.kt      Capture UI.
  SettingsScreen.kt     Settings UI with sliders and checkboxes.
  RecordsScreen.kt      Recording list with month filter ([<] [Month YYYY] [>], tap → month picker dialog with data-bearing months highlighted). Long-press → View/Delete dialog (with deletion confirmation).
  RecordingViewScreen.kt View a saved recording: scrollable/zoomable EcgWaveformView, export buttons, edit metadata menu item.
  MetadataEditScreen.kt Edit title and comments for a saved recording.

ui/components
  WaveformPainter.kt  Canvas-independent paint functions for ECG graphs. WaveformCanvas interface abstracts Compose DrawScope vs Android Canvas; WaveformPainter draws grid, leads, time ruler, amplitude ruler, lead names.
  EcgWaveformView.kt Scrolling+pinch-zoom canvas with rulers, band-pass filter. Global (shared) vertical scale across all leads via EcgVerticalLayout.
  EcgVerticalLayout.kt Pure, lead-agnostic vertical layout algorithm (mm/mV-based lane stacking, overflow scroll/scale/overlap behaviors). No Compose deps.
  EcgWaveformViewControls.kt Wrapper around the above, wiring filter configuration panel to it.
  EcgLeadExtrapolator.kt  Computes III, aVR, aVL, aVF from raw I/II channels using standard ECG formulas.
  FilterSettingsUI.kt   Detrending and denoising filter UI configuration blocks.
  GraphSettingsUI.kt   EcgWaveformView display settings blocks.

ui/theme
  Theme.kt  Material3 theme.
  LeadColorScheme.kt  Sealed hierarchy of colour schemes (Default, AllBlack, BlueShades, RedShades, GrayShades).
    Schemes bind to lead names, not positions. `applyToLeads()` applies a scheme to a list
    of LeadData. Applied in EcgWaveformView after extrapolation so derived leads also get colours.
```


## Notekeeping and ownership
Keep notes in .md files as feels appropriate to track your progress and document what you have discovered.

The protocol description, notes and various utility scripts are ultimately yours [Claude] so produce, rearrange and update them as you see fit. However nicely orgnanized and supported everything is, that's what you're going to find next time you wake up.


## Design principles

Please don't overengineer! This is a relatively simple app, not a B2B SAAS. Last time you went all business-style model-view-everything and have produced a monster which you yourself then struggled to understand :) Do it properly where the resilience is considered, do it simply where the app's potential for expansion is considered (there will not be much expansion, and we can always complexify things later).

- **Keep it simple**.
- Don't add classes for what could have been a function or a set of functions.
- Don't add functions when making existing things public would suffice.
- Don't add layers, proxies, wrappers, getters, setters etc just to satisfy patterns and good practices. Weigh the costs of complexity vs the costs of simplification.
- Don't just proxy things. a.buzz() -> b.buzz() -> c.buzz() is a smell. Do you need this many layers? Is buzz() really natural to each? Should more complex actions be exposed?
- **Group by areas of responsibility.** Look for a place which most naturally works as a home for the new thing first. Be lazy about adding new such places.
- Keep it resilient but straightforward.

All text persisted in this project (app UI + docs) should be in English. Discussion in whatever language it's happening in.
