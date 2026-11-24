Kardia 6L is a BLE electrocardiograph which can operate in 1 lead or 6 lead modes. 1-lead mode uses 2 electrodes (left and right hand), 6-lead mode uses 3 electrodes (L, R hands and the left leg). The device is normally serviced by com.alivecor.aliveecg Android package. The way it works is it remains offline until you touch two of its three electrodes with your fingers. It then comes online, the app opens it and holds it open for the 30 seconds it takes to capture the full ECG. Depending on the mode chosen in the app (1 lead or 6 lead), it waits until both main electrodes, or all the three electrodes are connected.

Without the app, if you touch the electrodes the device comes online and shows up in general purpose BLE scanners, you can open it and it will wait for your actions, but once you read any attribute it shuts down.

## Protocol analysis
See protocol-analysis.md. The protocol is mostly understood.
