---
topic: hardware
evidence: verified
---

# How the X1i and X2i tell which wall base they have

**Status (2027-01-01).** The panel's firmware says it, in the read-only property `ro.hardware.power.board.mv`.
**Verified** on both models for the one-output base. The values for two outputs, a dimmer and no base are **read** in
Shelly's own app and **untested**: no such base has been on a panel of ours.

## The signal

Shelly's app 2.8.6 reads the property when it starts, and nothing else, to decide which base it has (**read**,
2027-01-01):

| `ro.hardware.power.board.mv` | Base | Confidence |
|---|---|---|
| 250 to 349 | Two outputs | read, untested |
| 350 to 449 | Dimmer | read, untested |
| 1000 and up | No base | read, untested |
| Any other number | One output | verified at 166 and 167 |
| Missing | Shelly: one output. Glassworks: not detected | read, untested |

Real panels, read over adb on 2027-01-01, each on USB power with its one-output base attached (**verified**):

```sh
adb shell getprop ro.hardware.power.board.mv       # X1i: 166, X2i: 167; the same after 60 s
adb shell getprop -Z ro.hardware.power.board.mv    # u:object_r:vendor_default_prop:s0
```

- **It's set once per boot.** Android's `init` refuses a second value for any `ro.*` property, so a base changed while
  the panel runs on USB shows only after a restart. That's why there's no refresh button, and the page says to restart
  where that helps.
- **The Shelly Wall Display XL doesn't have it.** Its base is fixed, and nothing changes there.

## Can the app read it?

Probably on these panels, but not proven yet from an app.

- **The policy says no** (**read**, AOSP `android-11.0.0_r48`, the release both panels run). `property_contexts` labels
  `ro.hardware.` as `vendor_default_prop`, and on a device that launched with the separated vendor properties
  `private/domain.te` grants it to `{domain -coredomain -appdomain}`: no app, privileged or not. `private/app.te` adds
  `dontaudit appdomain vendor_default_prop:file read`, so a refusal leaves no line in the log. Android 13, 14 and 15
  have the same rules.
- **The policy isn't enforced** (**verified**): `getenforce` says `Permissive` on both, on Shelly's stock firmware
  ([X1i](hardware.md), [X2i](../../shelly-wall-display-x2i/research/hardware.md)), and the property file is `0444`. Then
  an app's read goes through. Shelly could change that in any update.

So Glassworks reads the property itself, and when that comes back empty takes the number from the frame agent
([docs/frame-agent.md](../../../docs/frame-agent.md)), on a frame that publishes it. The diagnostics download in
Manage lists both, as the app sees them: a number after `ro.hardware.power.board.mv` there settles this question.

The app is the launcher and can start before the number is there, so while there is none it asks again for two minutes.

## What Glassworks does with it

`WallBase.of` in the shared relay pane turns the number into a base, and the base decides which relays have a control:
[README](../README.md#status).

- **Not detected keeps both relays.** Shelly takes a missing value for one output. We don't: silence must never remove a
  working control. Anything that isn't a plain number from 0 to 5000 counts as missing, because no base can measure that.
- **A relay that is on keeps its control**, and so does one that can't be read, until it reads off. With the one-output
  base nothing is wired behind relay 2, and "on" is only the state of its driver. But three of the four ranges are
  untested, and a base read wrong must not leave a load running with nothing to turn it off.
- **Nothing is switched.** The detection reads. It never writes a relay.

There's no setting for it. A choice existed for a day on `main` (#5710) and was never in a release.

## Still to check on a real panel

1. That the app reads the number itself (the diagnostics download, above).
2. The two-output base, the dimmer base, and a panel with no base.

## Earlier sources and dead ends

What we had on 2026-12-31, before the property was found.

- Shelly documents the supplied single output on the [X1i](https://kb.shelly.cloud/knowledge-base/shelly-wall-display-x1i)
  and [X2i](https://kb.shelly.cloud/knowledge-base/shelly-wall-display-x2i) and the optional
  [two-output base](https://kb.shelly.cloud/knowledge-base/shelly-2-output-power-base-for-wall-display).
  The specifications give no identification protocol or controller inventory. The
  [vendor changelog](https://github.com/ShellyGroup/Wall-Display-Changelog/blob/main/README.md)
  describes separate Matter exposure for one relay, two relays and a dimmer. It doesn't explain
  how Stargate chooses the profile. [Panel Assistant](https://panel-assistant.io/hardware/panels/shelly/wall-display-x2i/)
  reports X2i switching and the USB limitation, without a base identification method.
- Previous panel work **verified** both relay nodes on [Cally](hardware.md) and
  [Jenna](../../shelly-wall-display-x2i/research/hardware.md), including both on USB alone on Jenna.
  Their levels describe the driver's state. The kernel's “relay detect” input reports the wired switch.
  Neither counts outputs. Jenna's J1 labels include ZERO, IO1, IO2 and DOWN. No pair is labeled UART.
  DOWN reaches the recovery ADC. Leave it alone. Even the [fixed-base XL](../../shelly-wall-display-xl/research/hardware-interfaces.md)
  has a ttyS5 node. File permissions alone do not prove app access or a connected controller.
- **Read** in the existing Stargate notes above: Constants maps vCally and vJenna to /dev/ttyS5.
  POWER_PCB_HAS_OWN_MEMORY is a capability flag in the Cally notes. Neither it nor the relay init
  properties identify what is attached. The XL DeviceSettings default of one is specific evidence
  for Blake. We haven't traced the i-series assignments.
- **Read** in [ShellyElevate](https://github.com/RapierXbox/ShellyElevate/tree/4e15dddf6b5fe452541a29281dbc018b8ed936b9)
  (Apache-2.0, source only). [DeviceModel](https://github.com/RapierXbox/ShellyElevate/blob/4e15dddf6b5fe452541a29281dbc018b8ed936b9/app/src/main/java/me/rapierxbox/shellyelevatev2/DeviceModel.java#L28-L42)
  assigns two relays to both models. [DeviceHelper](https://github.com/RapierXbox/ShellyElevate/blob/4e15dddf6b5fe452541a29281dbc018b8ed936b9/app/src/main/java/me/rapierxbox/shellyelevatev2/helper/DeviceHelper.java#L320-L359)
  checks that fixed limit. [Issue 53](https://github.com/RapierXbox/ShellyElevate/issues/53)
  reports two-output support without a trace or chip identification. It leaves open whether
  either relay base contains the controller used for dimming and metering.
- [UartHelper](https://github.com/RapierXbox/ShellyElevate/blob/4e15dddf6b5fe452541a29281dbc018b8ed936b9/app/src/main/java/me/rapierxbox/shellyelevatev2/helper/UartHelper.java#L138-L154)
  tries ttyS5 first at 57600 8N1. [StesProtocolHandler](https://github.com/RapierXbox/ShellyElevate/blob/4e15dddf6b5fe452541a29281dbc018b8ed936b9/app/src/main/java/me/rapierxbox/shellyelevatev2/stes/StesProtocolHandler.java#L112-L122)
  waits 600 ms for a framed answer to GET_VERSION. Its initial check accepts a valid header
  and checksum without checking returned length, opcode or echo. The [version parser](https://github.com/RapierXbox/ShellyElevate/blob/4e15dddf6b5fe452541a29281dbc018b8ed936b9/app/src/main/java/me/rapierxbox/shellyelevatev2/stes/StesProtocolHandler.java#L380-L393)
  reads body bytes 2–3 as a version, optionally 6–8 as firmware and 9–11 as hardware (zero-based).
  No output count or mapping appears there. No unsolicited announcement is documented.

For recognizing an existing trace only, the [frame builder](https://github.com/RapierXbox/ShellyElevate/blob/4e15dddf6b5fe452541a29281dbc018b8ed936b9/app/src/main/java/me/rapierxbox/shellyelevatev2/stes/StesProtocolHandler.java#L307-L339)
gives `AA 55 02 30 00 CE`. The body length is 2 and the sum from length through checksum is zero
modulo 256. [StesCommand](https://github.com/RapierXbox/ShellyElevate/blob/4e15dddf6b5fe452541a29281dbc018b8ed936b9/app/src/main/java/me/rapierxbox/shellyelevatev2/stes/StesCommand.java)
calls 30 hex GET_VERSION and assigns different codes to latch writes. This describes the client's
intent. The board and firmware on the other end are unconfirmed. Do not transmit the frame.

Two plans were never run, because the property made them unnecessary: comparing the `switch:N` keys of stock's
`Shelly.GetStatus` between bases, and watching the kernel's UART counters for a reply on ttyS5.
