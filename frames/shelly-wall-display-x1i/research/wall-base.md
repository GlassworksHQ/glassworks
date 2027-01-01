---
topic: hardware
evidence: read
---

# Can the X1i and X2i identify the wall base?

**Status (2026-12-31, read).** Unproven. The panel model identifies the display. No source below
establishes a unique, read-only signal for either relay base. Keep the manual choice until a known
base can be identified positively. Silence must never remove a working control.

## What the sources establish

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

## Smallest passive check (untested)

With the maintainer's go-ahead on an already running panel, compare USB alone, a known single
and a known dual base separately, on the same display and software version. Use only existing
safe setups. Leave wiring, load state, drivers and the stock app as found.

On an already stock panel supporting [Shelly.GetStatus](https://shelly-api-docs.shelly.cloud/gen2/ComponentsAndServices/Shelly/#shellygetstatus),
use the existing authorized connection to read just the switch keys. Example with a fictional address
for a panel that permits a local read, filtering the response before it reaches the terminal:

```sh
curl -fsS --max-time 5 http://192.0.2.10/rpc/Shelly.GetStatus |
    jq -ce 'keys | map(select(test("^switch:[01]$")))'
```

One key or two describes what stock exposes. Only a repeatable difference between the labeled
setups would show that stock distinguishes them. Identical results, an empty list, an error or
denied access establish nothing about the hardware. Don't re-enable Stargate for this.

For a passive serial check in an authorized local shell, sample the kernel's UART counters twice.
This never opens the port, steals a reply, changes line settings or sends any bytes. Check that
the driver lists ttyS starting at 0 first.

```sh
grep '/dev/ttyS ' /proc/tty/drivers
for sample in 1 2; do
    grep '^5:' /proc/tty/driver/serial | grep -Eo '(rx|tx):[0-9]+'
    if [ "$sample" = 1 ]; then sleep 5; fi
done
```

RX growth indicates received traffic only. TX and RX growth together suggest an exchange,
possibly unrelated or echoed. TX alone means no reception observed in that interval. Static
counters, absent rows, a different driver or denied access are inconclusive. No listener can
assume a request-only device announces itself. Glassworks does not issue the stock requests.
Record only setup labels, switch keys and counter deltas. No changes need undoing. No panel check ran here.

## What would settle it

Use the maintainer's own offline Stargate.apk for each display. In JADX follow writes to
`DeviceSettings.relayCount` and callers of `Constants.getRelayFile`, including the path that
publishes `switch:1`. Find references to `POWER_PCB_HAS_OWN_MEMORY`, `UART_ENABLED`, `UART_FILE_MAP`,
`vCally`, `vJenna`, `/dev/ttyS5`, `57600`, `STES`, `GET_VERSION`, `READ_VPORT` and `READ_LRELAY`.
Trace the success, timeout and cached-preference branches back to the actual byte, GPIO,
property or user selection. Look for the same branches in native calls if the Java path ends
at JNI. A file-name-only search of decompiled sources keeps secrets out of logs.

```sh
rg -l 'relayCount|getRelayFile|POWER_PCB_HAS_OWN_MEMORY|UART_(FILE_MAP|ENABLED)|ttyS5|57600|STES|GET_VERSION|READ_VPORT|READ_LRELAY|switch:1' sources
```

Require a repeatable positive discriminator for each supported base, including a check against USB
and stale cached values. A missing response, malformed frame, echo, or unknown revision stays
unknown. A future detector can supply the same WallBase value when the manual preference is unset,
label its source on the page, and use the same live-output check and entity refresh as a manual change.
