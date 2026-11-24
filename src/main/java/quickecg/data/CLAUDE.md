# Data layer

## Settings

`AppSettings.kt` — data class with all settings and defaults.

`SettingsRepository.kt` — DataStore wrapper, exposes `settings: Flow<AppSettings>`, provides `updateXxx()` methods. Persistence survives app restart.

`SettingsScreen.kt` collects the flow and calls repository methods on change. `RecordScreen` and `RecordingViewScreen` receive `AppSettings` (already collected) from `MainActivity`.

## Recordings

`model/Recording.kt` — `RecordingMeta` (metadata per session) and `RecordingData` (meta + decoded samples A/B for playback). `RecordingStatus`: COMPLETE / ABORTED / REJECTED.

`RecordingIndex.kt` — JSON index (`list.json`) in the recordings dir. `add()`, `getAll()`, `delete(id)` (also deletes the raw file via `RawFileFormat.delete()`), `upsert()`. Uses `org.json` (ships with Android). All I/O is synchronous — call from IO dispatcher.

### Import/Export
`RawExport.kt` — Exports in `recording.RawFileFormat` accompanied by .json in the exact same format as used internally, all packed into ZIP. On import, either a ZIP or .raw can be given; JSON is optional, will be regenerated with some loss.

`PdfExport.kt` — Multi-page PDF export. `PrintLayoutEngine.computeLayout()` computes lane positions, pagination (samples per page, total pages). `drawLayoutPage()` renders each layout page: grid, leads, lead names, time ruler, amplitude ruler (via shared `WaveformPainter` / `WaveformCanvas` abstraction). One layout page per time slice, stacked on physical print pages.
