---
topic: display
evidence: verified
---

# Why can Room light stay blank after startup?

**Status (2026-12-27) · verified in darkness and daylight on one XL (`vBlake.7a04f24`); wired into `ShellyXlFrame`.**
After two restarts in the dark, the isolated probe waited for Android and ran its fallback on all ten starts. Paired daylight readings across 36 distinct nonzero raw levels (`1..178`) confirmed an exact **1:1 identity (`lux = float(raw)`)** with `+0.000 s` timestamp match between kernel `ABS_MISC` (`0003 0028`) and Android's `TYPE_LIGHT` sensor. `ShellyXlFrame.light` now wraps `AmbientLight` in `Stk3a5xLight`, seeding once with `raw.toFloat()` if Android stays silent for 350 ms.

[Sopsy, #4703](https://github.com/GlassworksHQ/glassworks/issues/4703) reported the issue on
Android 11, builds `vBlake.1b8beae` and `vBlake.7a04f24`. Our measurements ran on one XL
(`vBlake.7a04f24`, Glassworks 1.2.0); `vBlake.1b8beae` was not tested by us.

## Question

If the room stays dark or the light stays steady, can auto brightness start before the light changes?

## How we got here

[ScreenPolicy](../../../core/src/main/java/dev/glassworks/screen/ScreenPolicy.kt) starts with unknown
lux. With auto brightness enabled, it keeps Android's brightness until the first reading. Zero lux
is a valid reading and selects the minimum. [AmbientLight](../../../core/src/main/java/dev/glassworks/screen/AndroidSensors.kt)
registers for changes. It has no separate initial read.

Sopsy attributes the silence to duplicate suppression and a pending event that fails to wake the
vendor sensor library. The report says the driver's live `ABS_MISC` value is already in lux. We
haven't independently checked the library or calibrated that conversion.

## What we tried

1. **Trace the first reading** (2026-12-26, read).

   ```sh
   rg -n 'var lux|light\?\.start|fun onLux|lux.isNaN' core/src/main/java/dev/glassworks/screen/ScreenPolicy.kt
   rg -n 'lightsensor-level|ABS_MISC' frames/shelly-wall-display-xl/research/hardware-interfaces.md
   ```

   The [input inventory](hardware-interfaces.md) confirms the node name and axis. Device numbers
   can change. Use [InputDevices.find](../panes/relay/src/main/java/dev/glassworks/shellyxl/relay/InputEvents.kt)
   by name and check the name in the reply too. Never guess a node number.

2. **Check other frames** (2026-12-26, read). Run this read-only check from an Android shell.
   It selects the current value on axis 0028 of the named device. No output is inconclusive.

   ```sh
   getevent -p | sed -n '/name: *"lightsensor-level"/,/^add device/{s/.*0028 *: value \([-0-9]*\),.*/ABS_MISC=\1/p;}'
   ```

   | Frame | Same startup gap | What to check |
   |---|---|---|
   | [X1i](../../shelly-wall-display-x1i/research/hardware.md) | Likely, not tested | STK3A5x and `lightsensor-level` documented. Check for a current value on 0028. |
   | [X2i](../../shelly-wall-display-x2i/README.md) | Likely, not tested | STK3A5x listed. Check for the named node and axis. |
   | [NSPanel Pro 86 Gen 1](../../../docs/research/sonoff-nspanel-pro-86-bringup.md) | Likely, not tested | Confirm the node and axis on this unit. An alternate STK3x3x is listed. |
   | [NSPanel Pro 86 Gen 2](../../sonoff-nspanel-pro-gen2/research/hardware.md) | Likely, not tested | STK3A5x listed here. [OHpanel](https://github.com/bruestel/ohpanel/blob/0f57e6da02062db863d033757b49ad2fda61f025/docs/nspanel-pro-gen2.md#L170-L175) observed a different part. Check the actual unit. |
   | [NSPanel Pro 120](../../sonoff-nspanel-pro-120/research/hardware.md) | Unknown | Check the fitted sensor, node and axis. |

   A shell read alone cannot show whether the app has access, the first event goes missing, or
   the driver uses lux. Compare with Android's readings before enabling another frame.

3. **Trace the units** (2026-12-26, read). [Android's light event](https://developer.android.com/reference/android/hardware/SensorEvent#values)
   specifies lux. The [XL inventory](hardware-interfaces.md) verified live light events and
   identified the input node. It contains no simultaneous nonzero axis and Android readings.

   - Rockchip's [4.19 input layer](https://github.com/rockchip-linux/kernel/blob/f39b590ea11da2d897644e42119ba5099b2eefc8/drivers/input/sensors/sensor-dev.c#L1898-L1905)
     assigns the same node name and axes to different light drivers. Its
     [STK3171](https://github.com/rockchip-linux/kernel/blob/f39b590ea11da2d897644e42119ba5099b2eefc8/drivers/input/sensors/lsensor/ls_stk3171.c#L175-L206) and [STK3410](https://github.com/rockchip-linux/kernel/blob/f39b590ea11da2d897644e42119ba5099b2eefc8/drivers/input/sensors/lsensor/ls_stk3410.c#L240-L274) drivers send a level from
     0 to 7. Even the [advertised range](https://github.com/rockchip-linux/kernel/blob/f39b590ea11da2d897644e42119ba5099b2eefc8/drivers/input/sensors/lsensor/ls_stk3410.c#L323-L335) matches the report's 100 to 65535.
     That range cannot tell us the unit.
   - An older Rockchip HAL takes [that axis](https://github.com/rockchip-android/hardware-rockchip-sensor/blob/fff93d34ef015ed8d37f12d6763b5cd6d7c21866/st/nusensors.h#L114-L116)
     through a lookup table on [enable and subsequent events](https://github.com/rockchip-android/hardware-rockchip-sensor/blob/fff93d34ef015ed8d37f12d6763b5cd6d7c21866/st/LightSensor.cpp#L60-L152).
     Sopsy reports a table for the initial value and direct conversion for later events on the XL.
   - A different platform's STK3A5x driver [converts to lux](https://github.com/mer-hybris/s19mps-kernel-modules/blob/2dd216c02c768a5f917de7c0c47c3ed86d6cd3da/input/misc/stk3a5x/stk3a5x.c#L4030-L4037)
     before [reporting the axis](https://github.com/mer-hybris/s19mps-kernel-modules/blob/2dd216c02c768a5f917de7c0c47c3ed86d6cd3da/input/misc/stk3a5x/stk3a5x.c#L1221-L1237). Neither example identifies the XL's implementation.
     The [public 4.19 drivers](https://github.com/rockchip-linux/kernel/tree/f39b590ea11da2d897644e42119ba5099b2eefc8/drivers/input/sensors/lsensor)
     lack the XL's `ls_stk3a5x`. We found no matching public source for its Android 11 HAL.

4. **Check cancellation and restart** (2026-12-26, verified off device). In temporary copies of
   [the tests](../android/src/test/java/dev/glassworks/shellyxl/frame/Stk3a5xLightTest.kt), removing
   either cancellation started an unexpected command. Removing the queued-result guard delivered
   the old value after restart. Bypassing the command failed both tests. The tests use a synthetic
   conversion to catch accidental delivery of raw counts. It says nothing about the XL's scale.

5. **Start in the dark** (2026-12-26, verified on a real XL). Speed confirmed the bound driver
   name `ls_stk3a5x`. The room stayed dark and the input axis read zero throughout. The separate
   probe ran five times per condition, once per fresh process. Each start produced one reading.
   All times are milliseconds from the start of the probe, including the 350 ms grace period
   when the lookup ran.

   | Panel state | Node lookup | First reading | Value |
   |---|---|---|---:|
   | Up for 4.5 days | None of 5 | 83–90 ms | 0 |
   | After the B3 pinner trial reboot | Found on 5 of 5, 521–578 ms | 656–711 ms | 0 |
   | After the final reboot without a trial module | Found on 5 of 5, 383–556 ms | 499–689 ms | 0 |

   Android responded before lookup on the long-running panel. After each reboot the listener
   was still waiting when the lookup began. The same behavior after module removal means we
   cannot attribute the delay to B3. After the first reboot `dumpsys sensorservice` showed no
   Android light events. Glassworks logged finding the sensor but had no existing lux status
   line. The installed app's brightness and time to first reading remain unmeasured.

   The evening probe used the original reader before the conversion was separated. The logs
   confirm the fallback ran and found the node. They do not tag the winning source if a callback
   races the read. Zero in the dark fits both a level and a lux reading.

6. **Daylight paired readings** (2026-12-27, verified on a real XL, `vBlake.7a04f24`). Speed
   captured 21 windows across morning light (`06:40`–`10:00` local time, zero missing windows,
   zero uptime or clock shifts): 18/21 valid snapshots and 62/62 timed `ABS_MISC` (`0003 0028`)
   transitions across **36 distinct nonzero raw levels (`1..178`)**.

   - Every snapshot (`5, 6, 13, 19, 34, 44, 55, 68, 75, 82, 96, 106, 117, 132, 145, 165, 173`)
     and every steady-state transition matched **1:1 (`lux = float(raw)`)** with `+0.000 s`
     timestamp delta between kernel `ABS_MISC` and Android `Light sensor` — no scale factor, no
     offset, no saturation (tested to 178), and no smoothing.
   - The first three dark windows (`06:40`–`07:00`) stayed at `raw=0` with zero Android events.
     On the very first `0 -> 1` kernel transition (`ts=10875.798`), Rockchip's HAL flushed a
     single synthetic `10.00 lux` event from `setInitialState()`'s old 8-step table, followed
     1.86 ms later (`ts=10875.800`) by the real `1.00 lux` reading for that same `raw=1` event.
     All 8 subsequent `raw=1` transitions and all levels `5..178` reported exact 1:1 lux,
     confirming Sopsy's HAL analysis live on our unit.

## Result

[ShellyXlFrame](../android/src/main/java/dev/glassworks/shellyxl/frame/ShellyXlFrame.kt) now wraps
`AmbientLight` in [Stk3a5xLight](../android/src/main/java/dev/glassworks/shellyxl/frame/Stk3a5xLight.kt)
with direct 1:1 conversion (`raw.toFloat()`, rejecting negative values). It waits 350 ms after
registration; if no Android `TYPE_LIGHT` event arrives, it resolves `lightsensor-level` by name,
reads `ABS_MISC` once off the main thread (bounded to 2 s), logs `light: initial read <lux> lx (raw=<raw>)`,
and delivers the initial lux. Any real `SensorManager` event cancels the fallback (even while in
flight or queued) and takes over. Other frames stay on `AmbientLight` until independently verified.

[Photos](../../../shards/photos/src/main/kotlin/dev/glassworks/shard/photos/RoomLight.kt) listens
separately while the screensaver shows. The [shard SDK](../../../libs/shard-sdk/src/main/kotlin/dev/glassworks/shard/Panel.kt)
doesn't expose lux. [Sharing the app's reading](https://github.com/GlassworksHQ/glassworks/issues/4710) would need a host API that distinguishes unknown
from zero and provides the latest reading when the screensaver starts.

## How to reproduce

On an authorized XL, leave the installed app running and keep the room as it is. Record the most
recent existing `Glassworks.Screen` status for that process if available. A missing log says nothing
about current light. Run five fresh starts of the isolated probe. Record milliseconds to the
first value and whether lookup ran. The original probe labels both paths as lux. A result after
lookup cannot serve as independent evidence for the unit.

Pair a stable axis reading with a genuine Android light event at several light levels on each build.
Use events after a change to avoid a stale initial sample. Include values above seven and repeat a
level when possible. Zero alone fits both explanations. A match establishes agreement with Android,
not physical calibration. Stop on an unrelated node, negative value, crash or loss of access.
Remove only the test app when done.

## Open questions

- Does an ordinary app have the same `/dev/input/event*` + `getevent` access on `vBlake.1b8beae` (we only verified `vBlake.7a04f24`; Sopsy reported both)?
- Do other STK3A5x frames (X1i, X2i, NSPanel Pro Gen 2) share the same HAL startup gap and 1:1 `ABS_MISC` unit?
- Sharing the initial reading with the Photos screensaver is tracked separately in [#4710](https://github.com/GlassworksHQ/glassworks/issues/4710).
