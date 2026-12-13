# Quick ECG Reader Android App

A lightweight BLE ECG reader: connect to supported devices, record 1-lead or 6-lead ECGs, display the live waveform, save recordings locally and browse/export them (raw + PDF).

## Features

* record 1-lead and 6-lead ECGs
* denoise and normalize signal
* save recordings to internal storage
* browse and review the recordings
* export recordings as raw data
* export recordings as PDF
* no network access, nothing leaves your phone


## ⚠️ Warning — read this before using the app

**This is a hobby project, not a medical device.** It is not certified, cleared or validated by anyone, and it has not been clinically tested. It may misread the device, and it may contain bugs.

**An ECG from this app can never give you a reason not to worry.**

The app does not detect and cannot exclude dangerous heart conditions. **Never rely on it in medical decisions**.

- What you see may not be your real heart signal. Denoising, lead derivation and processing bugs can hide real abnormalities or create fake ones, and you can't tell which from the trace.
- Apart from a few rough estimates (which can also be wrong), the app does not analyse or interpret anything, and a trace that looks normal tells you nothing. Reading an ECG takes training, and even the best consumer ECGs miss many dangerous conditions.
- **If you have symptoms** (chest pain, shortness of breath, fainting, palpitations), **get medical help** no matter what this app shows. In an emergency, call emergency services. Don't stop to take a recording.
- Never start, stop or change a treatment, or put off seeing a doctor, because of this app. If you show a recording to a clinician, tell them where it came from.

**No affiliation.** This project has no connection to any device maker, and they don't endorse it. Kardia and AliveCor are trademarks of their owners and are used here only to say which hardware works with the app. Using unofficial software may break the manufacturer's terms or warranty. For anything health-related, use the official app and follow the manufacturer's instructions.

The software is provided "as is", without warranty of any kind (see [LICENSE](LICENSE)).
You use it at your own risk.


## Supported devices:
* Kardia 6L (see `/proto/kardia/protocol-analysis.md`).



## How to use

### Enable bluetooth
* Start the app
* Enable Bluetooth. On older devices, enable Location services. Give the app permissions to access Bluetooth.
* You should see the Capture screen.

If Bluetooth is not enabled or not all permissions are given, instead of the Capture screen you will be seeing "Prerequisites check failed". Touch various buttons on that screen to re-request permissions. Do not continue until you see the Capture screen.


### Make sure your device works
* Make sure Capture screen is open. The app should say "touch the electrodes to start".
* Touch the electrodes on your device the way the device manufacturer instructs you to.
* Keep the fingers on the electrodes until the app notices your device.

When the app sees your device, its name will be shown in the top panel. The app will start displaying your ECG signal. Proceed to capturing.

**If nothing is happening, try this**:

* Take off your fingers completely for a second
* Restart the app
* Make sure you're holding the device in the correct way, according to manufacturer instructions.
* Check that the device battery has enough charge
* Check that the device works with its official app
* Try to locate the device in the general purpose BLE device scanner when you're holding it
* Maybe it's an unsupported device?


### Capture

* Open "Capture" screen. The app should say "touch the electrodes to start".
* Select capture mode (1-lead or 6-lead)
* Hold the device in the correct orientation. There's usually a mark to indicate which way to hold it.
* Touch the electrodes on your device. Keep the fingers on the electrodes until the app detects your device.

You can see the signal immediately but the app will only start recording once the electrodes are stable (all connected and no noise). Watch the "1-lead/6-lead" indicators. They will turn green once the signal is stable. Orange or red means the electrode is not connected.

* Once the app detects the device and the finger placement, it will start recording. You will see a timer in the bottom right, counting down.
* Keep the fingers on the electrodes until the app finishes recording.
* After 6 seconds you can elect to take your fingers off to stop the recording prematurely.

Once the recording is finished or prematurely stopped, the app will open a screen where you can type in notes and save the recording. If you don't want to save the recording, back out of that screen.

It is strongly advised to always type in your name and important circumstances of the capture. It is very easy to confuse whose ECG you're looking at, later.


### Review
* Open "History" screen
* Scroll left and right to select the month you're interested in.
* Scroll up or down to find the recording you need. Touch it to open.


### Import and export
Open the ECG you want to export. Press the actions button on the top right of the screen. You can:

* Export in PDF
* Export in ZIP

Files exported in ZIP can be imported on another phone:

* Open "History"
* Press the "+" button on the top right. Select the ZIP you want to import.
* Add/change notes.

Export the key ECGs regularly. The app may lose them.


### Lead extrapolation and denoising
Below every ECG graph there's a denoising panel. Your settings are saved independently for Capture, for Review and for PDF export modes. "Detrending" means removing long-term level differences. "Denoising" has various algorithms, each one introducing changes to the ECG.
To see the original signal, disable all denoising and detrending.

Below every ECG graph there's a box to select the lead configuration. For 1-lead capture you'll always see just that lead. For 6-lead captures, you can see the original 2 leads or the extrapolated 6 leads, arranged classically or anatomically.

It is advised to keep Capture settings at: 2 leads, no denoising (detrending is fine). This makes it faster.

Always remember that any denoising distorts signal. It is advised to export to PDF with no denoising.


## Building

Debug APK, signed with the debug key:

```
./gradlew assembleDebug
```

Release APK (requires a signing key or falls back to debug signing):

```
./gradlew assembleRelease
```

Expects signing settings from `keystore.properties` or env vars:

```properties
RELEASE_STORE_FILE=
RELEASE_STORE_PASSWORD=
RELEASE_KEY_ALIAS=
RELEASE_KEY_PASSWORD=
```

GitHub Actions builds the debug APK on every push/PR and a signed release APK on every `v*` tag.


## Technical Details

### Device pairing
Pairing the devices is not neccessary. The app looks for any supported devices (where one of device handlers says they support this BLE device) and accepts the first one that it finds.
Unlikely that there could be several in the vicinity and active at the same time, but we can add:
- "Multiple devices around" indicator
- Device selector in place of the current "connected device" card


### Leads, electrodes and data streams
BLE ECG devices typically have 2 or 3 electrodes which produce up to two streams of data, which resolve to 6 leads.

* Electrodes: Physical contact points on the device. (L)eft, (R)ight and (F)oot.
* Streams: Voltage differentials between pairs of electrodes, or isomorphic data. A and B.
* Leads: Logical views into the heart's electrical activity from various structural angles. Some represent real pairs of electrodes, others are derived. I, II, III, aVL, aVR, aVF.

This naming scheme should be preferred. Some sources call streams of data "leads". To keep compatibility we accept this naming too, keep the ambiguity of the term in mind.

| Mode | Electrodes | Streams | Leads |
|------------|-----------|--------------|---------|---------|
| 1-lead | L, R | A | I |
| 6-lead | L, R, F | A, B | I, II, III, aVL, aVR, aVF. |


### Recording States
`IDLE → WAITING_ELECTRODES → RECORDING → REVIEW`

### Mode switching
Some devices support switching between 1-lead or 6-lead modes or choosing recording frequency.

On app start the mode is always 6-lead 300Hz (not persisted). 600Hz can only be toggled before the device is open. 1/6-lead can be toggled anytime: before open it just changes the open mode; on a 6-lead stream (capturing or reviewing) it only hides/shows stream B and decides what is saved; on a 1-lead stream while capturing, switching to 6 re-triggers the open device and restarts the capture. Details in `recording/CLAUDE.md`.

### Raw File Format
10-byte header + interleaved Int16 LE samples. Header: magic `KRD\x01`, mode digit, sample rate UInt16 LE, channel count, 2 reserved bytes. Full spec in `recording/CLAUDE.md`.

### Recording pipeline — current status
Recorder subscribes to `ecgPackets` in `init` (not in `start()`). Electrode detection uses variance thresholds that have not yet been calibrated against a real device — see `recording/CLAUDE.md` for details and tuning guidance. Waveform buffers (`_waveformA`/`_waveformB`) accumulate the full session and are cleared on `cleanUp()` — the live graph shows the entire history. 6-lead derivation (I/II/III/aVL/aVR/aVF from streams A+B) is deferred.



## Note to developers

This app should never implement any sort of ECG interpretation/diagnoses, should keep stats to minimum.



## Contributors

Developed with AI assistance.

Contributions by: Qwen3.6, Sonnet4.6, Gemini3.5, Opus5, Sonnet5, Sonnet5.5, Opus5.5, anyone indicated in the commit log.