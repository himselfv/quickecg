# Kardia 6L BLE Protocol Analysis

## Device Info
- **Device**: AliveCor Kardia 6L
- **Firmware**: `3.0.1`
- **Hardware**: `19SC03.03`
- **Chip**: Nordic Semiconductor nRF (based on service UUIDs and CCCD behavior)


### Leads, electrodes and data streams
The device has 3 electrodes which produce up to two streams of data, which resolve to 6 leads. See shared notes on what these terms mean.

| Mode | Electrodes | Streams | Leads |
|------------|-----------|--------------|---------|---------|
| 1-lead | L, R | A | I |
| 6-lead | L, R, F | A, B | I, II, III, aVL, aVR, aVF. |


## Capture Overview

Each measurement session uses a **fresh BLE connection**. The phone does NOT reuse connections.

Connection Lifecycle:

1. **Disconnect** previous connection
2. **Re-enable scanning** (Vendor Command 0xFD57, LE Set Scan Enable/Parameters)
3. **Create new connection** (LE Create Connection → Enhanced Connection Complete)
4. **Read Remote Features** + **Read Remote Version Info**
5. **GATT Discovery** (full service/characteristic enumeration)
6. **Read device info** (serial, firmware, hardware, battery)
7. **Enable notifications/indications** on relevant characteristics
8. **Write trigger data** to start measurement
9. **Receive ECG data** notifications [continuously, for as long as the client wishes]
10. **Disconnect** → next session

Shutdown/bootup:

**Auto-bootup on finger press**. The device is normally off, undiscoverable and not spending energy. It automatically comes online if you place the fingers on the electrodes.

**Auto-shutdown on timeout**. The device goes offline after 10-20 seconds of no BLE capture start trigger received.

**Auto-shutdown on disconnect**. The device goes offline after BLE disconnect from it.

Capture:

**The trigger starts the capture**. Its contents determines the capture mode (1-lead/6-lead). Once the app sends the trigger the ECG starts streaming in.

**Passive endless streaming**. The device will NOT shut down while streaming. It has no session limit and no protocol to configure its timeout. It just continues streaming for however long the app keeps it open.

**CCCD = 0x0001**: Notifications (not indications) are used for the ECG data stream. Indications (0x0002) are used only for the status channel (0x0010).

**No encryption of data payload**: The ECG data is sent unencrypted in standard ATT notifications after bonding.

**No electrode state reporting**: The device doesn't report which electrodes are connected. It just streams all the requested data. The app must detect disconnected electrodes by monitoring signal levels.



## GATT Service Map

### 1. GAP Service (Handles 0x0001-0x000D)
| Handle | Characteristic | Type | UUID |
|--------|---------------|------|------|
| 0x0003 | Device Name | Read | 0x2A00 |
| 0x0005 | Appearance | Read | 0x2A01 |
| 0x0007 | Peripheral Preferred Connection Parameters | Read | 0x2A04 |
| 0x0009 | Central Address Resolution | Read | 0x2AA6 |

### 2. Proprietary Service (Handles 0x000E-0x0018)
This is the **Kardia-specific ECG data service**.

| Handle | Attribute | Properties |
|--------|-----------|------------|
| 0x000f | CD for 0x010 | |
| 0x0010 | ECG Data / Status Characteristic | Write + Indicate |
| 0x0011 | CCCD for 0x0010 | Write (CCCD = 0x0001 = indications) |
| 0x0012 | CD for 0x013 | |
| 0x0013 | ECG Data Stream | Notify (10 samples per notification) |
| 0x0014 | CCCD for 0x0013 | Write (CCCD = 0x0001 = notifications) |
| 0x0015 | CD for 0x016 | |
| 0x0016 | ? | Read |
| 0x0017 | CD for 0x018 | |
| 0x0018 | ? | Read |

- **Kardia Cmd** UUID: `AC060002-328C-A28F-9846-5A8AA212661B` — write trigger, read status indication
- **Kardia ECG** UUID: `AC060003-328C-A28F-9846-5A8AA212661B` — notifications with ECG data


### 3. Device Information Service (Handles 0x0019-0x0023) - Standard UUID 0x180A
| Handle | Characteristic | Type | Value |
|--------|---------------|------|-------|
| 0x001B | Manufacturer Name String | Read | (not read in capture) |
| 0x001D | Model Number String | Read | (not read in capture) |
| 0x001F | Serial Number String | Read | `0000000000000` (redacted; YYYYMMDDnnnnn) |
| 0x0021 | Hardware Revision String | Read | `19SC03.03` |
| 0x0023 | Firmware Revision String | Read | `3.0.1` |

### 4. Battery Service (Handles 0x0024-0x0027) - Standard UUID 0x180F
| Handle | Characteristic | Properties |
|--------|---------------|------------|
| 0x0026 | Battery Level | Notify (CCCD at 0x0027) |

### 5. Nordic Semiconductor Proprietary Service (Handles 0x0028-0x002C)
- Likely nRF UART or similar Nordic SDK service
- Characteristic at 0x002B with CCCD at 0x002C
- Not actively used in the capture



## ECG Data Protocol

### Triggering a Measurement
The phone writes the trigger to handle **0x0010**. For 1-lead:
```
Write Request to 0x0010: "M1 Kd8a179a137775575"
Raw: 4d31204b64386131373961313337373735353735
```
(Assuming device name "Kardia6L")
For 6-lead:
```
Write Request to 0x0010: "M2 Kd8a179a137775575"
```
M means mode:
```
  SINGLE_LEAD_300HZ = "M1"
  DUAL_LEAD_300HZ = "M2"
  SINGLE_LEAD_600HZ = "M3"
  DUAL_LEAD_600HZ = "M4"
```
600Hz modes do not seem to be supported officially. The analyzis will be focusing on 300Hz modes.
K means key:
```
  sha256Hash = sha256("Triangle" + deviceName); //deviceName from onDeviceDiscovered
  key = "K" + sha256Hash.substring(0, min(sha256Hash.length(), 16));
```

### Device Acknowledgment
After the write the device sends:
1. **Write Response** to 0x0010
2. **Handle Value Indication** at 0x0010 with value `0x01`
3. Phone sends **Handle Value Confirmation**


### ECG Data Stream
- **Handle**: 0x0013
- **Type**: ATT Handle Value Notification (opcode 0x1B) - no ack needed
- Each notification carries **10 samples** (20 bytes of payload = 10 × 16-bit signed LE integers)
- **1-lead mode**: 10 sequential samples from one stream → 300 Hz sampling
- **6-lead mode**: 5 interleaved pairs (A+B) → 300 Hz per stream (60 Hz per stream from 60 notifs/s × 5 samples)
- 6-lead captures have ~2x more notifications than 1-lead (same total bandwidth split across two streams)

The sample rate for each channel is the same in both modes (300 Hz per lead). 6-lead mode sends twice as many notifications because it carries two leads interleaved.


1-lead mode: all 10 samples are **sequential ADC samples from a single electrode pair (L-R)**.

6-lead mode: The 10 samples per notification are **interleaved pairs of two sequential ECG lead streams**.


**Sequential ADC sampling in 1-lead**: The 10 samples per notification are 10 sequential ADC readings from one electrode pair (L-R).

**Interleaved dual-lead in 6-lead mode**: The 10 samples per notification are 5 interleaved pairs: `[A0, B0, A1, B1, A2, B2, A3, B3, A4, B4]`. Even indices = Lead A, odd indices = Lead B.

**Equal total sample rate per lead**: 1-lead: 300 Hz from one lead. 6-lead: 300 Hz split between two leads (60 Hz per lead, 5 samples/notif × 60 notifs/s). Both modes deliver the same ADC sampling rate. 6-lead needs 2× the notifications to carry the extra lead.



### Amplitude encoding
**ADC characteristics**: Full 16-bit signed range, device uses ~76%

Each value is stored as a two-byte integer (-32768..+32767). Amplitude scale is fixed at 3276.8:1mV => amplitude range is -10mV..+10mV. Both streams use this scale.

With this rate typical ECG amplitudes (up to 5-6mV) when stable around 0 fit into -20000..20000 range.


### Electrode disconnection and auto-balancing
Electrode disconnection: sharp jump to the ceiling then gradual fall back towards the baseline, but now with just low-level noise.

Electrode connection: sharp drop down to the floor then gradual climb back towards the baseline, but now with the rhythm.

Disconnected electrode stable: low noise around +-1mV. Levels comparable with low-energy heartbeat.

Testing shows the reconnection/disconnection jumps are reliable: it's inachievable in practice to disconnect and reconnect the electrodes so quickly that one of the jumps is missing. You're always getting both jumps (up and down), each maxed out for at least 0.1s. This can be used to detect finger placement/removal.

Note: This is not a programmed behavior but an artifact of how the chip scales the signal strength. You will not get the initial jump if you connect after the fingers have already been placed. Have to have a backup detection algorithm for these cases.



## Battery charge
The device sometimes notifies of the battery charge level changes. 0x62 is 98(%), 0x61 is 97(%).
