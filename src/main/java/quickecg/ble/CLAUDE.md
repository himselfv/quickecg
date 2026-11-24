
## BleManager
Encapsulates most BLE specifics. Start/stop scan, notify about devices, connect/send trigger, receive gatt payloads. No recording/ECG logic here.
Methods that accept ActivityContext may show UI if given one.

StateFlows (no callbacks).

Checks prerequisites. Subscribes to changes of those, otherwise turn off Location services on Android <= 12, scanning continues with no results.

Ideology:
Client: "Find me all compatible devices"
BleManager: reports devices.
Client: "Open this device in this mode"
BleManager: connects, subscribes, writes trigger.
Device: starts streaming.
Client: receives data, waits until electrodes stable, starts recording it.

State machine.
Connection: SCANNING->CONNECTING->OPENING->OPEN. Failure at any point -> GATT dropped, back to SCANNING (`abortOpen`).
Device lost: OPEN->IDLE. Client auto-restarts scan.
BLE lost: OPEN->PREREQUISITES_NOT_MET.
BLE restored: PREREQUISITES_NOT_MET->IDLE. Client auto-restarts scan.
PREREQUISITES_NOT_MET: Manual startScan reattempt allowed. User is given a button to try.

`openMode` — the mode the device is being opened in / was last triggered with (= what it streams).
`updateTriggerMode(mode)` — changes the pending mode while CONNECTING/OPENING; no-op otherwise.
`sendTrigger(mode)` — writes a trigger on the open connection (mode switch without reconnecting).

### DeviceHandler
Base interface for classes that provide detection and handling for specific BLE devices.
- Can we handle this device?
- Connect, open, close.
- Converts incoming stream to generic format and streams to subscribers
- Notifies of electrode state changes (internal machinery can be generic or device specific)
- BLE manager remembers active handler when the device is open, proxies most API

### Session teardown
All teardown paths (client `closeDevice()`, `abortOpen()`, handler reporting `Disconnected`/`Closed`,
GATT `STATE_DISCONNECTED`) go through `endSession(action)`, which:
- is idempotent (`endAction` latch, reset in `openDevice`);
- cancels the three handler subscriptions (state, data, electrode) and nulls the mirrored flows;
- calls `handler.close()`, drops the handler and GATT, clears the discovery list;
- then goes to IDLE (deliberate close / device lost from OPEN) or SCAN (open failure).

`endAction != NONE` tells the GATT disconnect callback the disconnect was initiated by us, so it
does not re-scan behind the client's back (e.g. after entering REVIEW).

### Handler routing
`BleManager` subscribes to the *single, stable* handler flows once per session:
- `handler.dataStream` → forwarded into `ecgPackets` (SharedFlow, buffered);
- `handler.electrodeStatus` → mirrored into `BleManager.electrodeStatus` (StateFlow, stable for the
  manager's lifetime, null when no device is streaming). Clients subscribe once and never re-subscribe
  per session — do not reintroduce per-session flow lists that get rebuilt in `open()`.
- `handler.state` with `drop(1)` — the initial replay is the previous session's final state.

`onRawPacket(uuid, payload)` is called for every characteristic change; the handler filters by UUID.


## ElectrodeDetector
Rolling-buffer class for real-time electrode detection during capture. Override to provide device-specific detection.
Delegates signal analysis to `processing`.
-- `addSamples(decoded)` — push decoded packets into rolling buffer
-- `electrodeStatus` — current electrode state (CONNECTED/DISCONNECTED/UNSTABLE)
-- `setForConnect(value)` — switch between connect and disconnect detection mode


## KardiaDevice
Provides detection and handling for Kardia 6L devices.

### KardiaElectrodeDetector (extends ElectrodeDetector)
Kardia 6L-specific override adding floor/ceiling transition detection.

