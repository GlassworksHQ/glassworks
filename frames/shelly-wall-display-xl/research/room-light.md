---
topic: display
evidence: read
---

# Why can Room light stay blank after startup?

**Status (2026-12-26) · untested on our XL.** [Sopsy, #4703](https://github.com/GlassworksHQ/glassworks/issues/4703)
reports this on Android 11, builds `vBlake.1b8beae` and `vBlake.7a04f24`. The app waits for a
sensor event. The XL can also ask the input driver once for the current value.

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
   | [NSPanel Pro 86 Gen 2](../../sonoff-nspanel-pro-gen2/research/hardware.md) | Likely, not tested | STK3A5x listed. Check for the named node and axis. |
   | [NSPanel Pro 120](../../sonoff-nspanel-pro-120/research/hardware.md) | Unknown | Check the fitted sensor, node and axis. |

   A shell read alone cannot show whether the app has access, the first event goes missing, or
   the driver uses lux. Compare with Android's readings before enabling another frame.

## Result

Only the XL opts into [Stk3a5xLight](../../../core/src/main/java/dev/glassworks/screen/Stk3a5xLight.kt).
Give the sensor 350 ms for its reported 200 ms cycle and scheduling. With no callback, read once
off the main thread. Stop waiting after two seconds. Any event takes precedence, even while the
read is running. A failed read leaves Android's listener in place. No setting or file changes.

[Photos](../../../shards/photos/src/main/kotlin/dev/glassworks/shard/photos/RoomLight.kt) listens
separately while the screensaver shows. The [shard SDK](../../../libs/shard-sdk/src/main/kotlin/dev/glassworks/shard/Panel.kt)
doesn't expose lux. Sharing the app's reading would need a host API that distinguishes unknown
from zero and provides the latest reading when the screensaver starts.

## How to reproduce

On an authorized XL, leave the installed app running and keep the room as it is. Record the most
recent existing `Glassworks.Screen` status for that process if available. A missing log says nothing
about current light. Run five fresh starts of an isolated test app using the same light source and
name lookup. Record milliseconds to the first lux value and whether lookup ran. Compare with the
read-only check above. Stop on an unrelated node, negative value, crash or loss of access. If Android
always responds first, the fallback remains untested. Remove only the test app when done.

## Open questions

Can an ordinary app read both the device name and the input node on each build? Does the current
axis value match Android lux across lighting conditions? A second app can keep the sensor active,
so these five starts alone cannot reproduce every cold boot.
