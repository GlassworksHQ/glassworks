---
topic: radio
evidence: verified
---

# Mirror Bluetooth proxy: can a failed scan start later?

**Status (2026-12-31): partly working.** Four late registrations observed. Skipping timed restarts
has yet to be tried on the panel.

Device: first-generation lululemon Mirror, stock Android 6.0.1, Glassworks 1.2.0 test build
`43c4b74`. Listen and connect with Home Assistant polling an Airthings Wave Plus.

## What we tried

With the proxy still running, checked USB adb `logcat -b main -v threadtime -d`,
`dumpsys bluetooth_manager`, `dumpsys meminfo com.android.bluetooth` and thread stacks.
The proxy workers weren't blocked in queue enqueue in this snapshot. Advertisements still
arrived, but connection attempts timed out before service discovery.

All four scheduled restarts in the retained logs followed this sequence (redacted excerpt):

```text
03:33:30.675 Glassworks.ESPHome: Bluetooth proxy: scan stopped
03:33:32.786 Glassworks.ESPHome: Bluetooth proxy: scan failed (2)
03:33:33.446 BluetoothLeScanner: onClientRegistered() - status=0 clientIf=18
03:34:03.806 BluetoothLeScanner: onClientRegistered() - status=0 clientIf=19
```

| Failure time | Delay from error 2 to success | Late client ID |
| --- | ---: | ---: |
| 02:42:28.346 | 391 ms | 15 |
| 03:08:00.516 | 361 ms | 17 |
| 03:33:32.786 | 660 ms | 18 |
| 03:59:04.978 | 1,398 ms | 16 |

At 04:08 all four IDs were among 15 GATT clients. IDs can be reused and the map includes
connections too, so it can't tell us how many scans were active.

## Why skip the timer?

[Android 6's scanner](https://android.googlesource.com/platform/frameworks/base/+/android-6.0.1_r79/core/java/android/bluetooth/le/BluetoothLeScanner.java#258)
waits two seconds. On timeout it reports failure without saving the callback in
`mLeScanClients`. A late success can still start a scan that normal stop calls can't reach.
The Mirror's framework bytecode also calls `startScan` from that callback with no unregister
path. [Android 7.1.2](https://android.googlesource.com/platform/frameworks/base/+/android-7.1.2_r39/core/java/android/bluetooth/le/BluetoothLeScanner.java)
explicitly unregisters late successes.

[Android 6's ScanManager](https://android.googlesource.com/platform/packages/apps/Bluetooth/+/android-6.0.1_r79/src/com/android/bluetooth/gatt/ScanManager.java)
lacks the 30-minute downgrade that motivates the timer. Leaving a healthy scan running
removes one recurring chance to hit this race. Initial starts and retries can still hit it.

## Open questions

Bluetooth process PSS rose from 19 MiB at 00:27 to 58 MiB at 01:29 and 190 MiB at 04:09.
The first failed read around 00:36 predates the retained scan logs. The service may already
have been slow enough to trigger the timeouts. We couldn't attribute native allocations to scans.

Compare 24–48 hours from a clean Bluetooth start with the same polling load. Check advertisements
past 30 minutes, successful sensor reads, client count, registration latency and Bluetooth PSS.
If reads still fail without repeated registrations, trace the first connection failure separately.
