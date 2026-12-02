<h1 align="center">Shelly Wall Display XL</h1>

<p align="center">
  <b>A 10.1-inch Shelly wall panel with a mains relay, four bezel buttons and radar presence</b><br>
  Being opened up for Glassworks over USB, without taking the case apart.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-under-development-on-dark.svg">
    <img alt="Status: under development" src="https://www.glassworks.dev/brand/badge-status-under-development-on-light.svg" height="30">
  </picture>
  <a href="https://github.com/orgs/GlassworksHQ/projects/1">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-roadmap-on-dark.svg">
      <img alt="Roadmap" src="https://www.glassworks.dev/brand/badge-roadmap-on-light.svg" height="30">
    </picture>
  </a>
</p>

**Status: under development.** The Shelly Wall Display XL (model `SAWD-3A1XE10EU2`, codename Blake) is a
**full frame** for Glassworks on a Rockchip RK3566 panel. Its catalog profile lives in
[`design/frame.json`](design/frame.json) (see [frames/README.md](../README.md)). There is no Kiln installer
yet; an ARM64 Magisk boot patch and the generic Glassworks Android app have booted on a panel, while the
XL-specific app, relay pane, and root agent are next.

## Status

What works today is the way in, and what we know about the hardware:

- **A way in without opening the case.** Holding the top bezel button while the panel powers up starts
  Rockchip's RockUSB Loader, and the whole eMMC can be read over USB. Shelly's own boot loader adds a read
  limit on top of that, and a one-instruction patch to one of its two copies removes it. The details and the
  proof are in [hardware.md](research/hardware.md).
- **Stock Android is open to `adb`.** The panel authorizes any host with no prompt, so the hardware nodes in
  the table below can be read without root.
- **A byte-exact backup is possible.** Every partition can be read back and hashed before anything is
  written.
- **The boot image has nothing in the way.** It is an Android boot image v2 with an uncompressed ARM64 kernel,
  no dm-verity, no file-based encryption, and a `vbmeta` image that already disables verification
  ([hardware-interfaces.md](research/hardware-interfaces.md)).

What is not done: the Kiln recipe, the XL-specific app and hardware pane, and the root frame agent. The
relay's polarity, the button LEDs and the temperature sensor are read from Shelly's firmware but not yet
tried on a panel.

Shelly's own launcher, Stargate, keeps working until it is disabled, and a Glassworks install is meant to
leave it installed so it can be turned back on.

## Hardware

| Specification | Details |
|---|---|
| SoC | Rockchip RK3566 (quad-core Cortex-A55), about 2 GB RAM |
| OS | Android 11, stock software 2.5.0 (64-bit and 32-bit apps) |
| Dimensions | 272.5 × 155.8 mm; 38.3 mm deep with the rear relay box |
| Display | 10.1-inch capacitive touchscreen, 1280 × 800 |
| Radio | Wi-Fi and Bluetooth LE (AIC8800). No Zigbee or Thread radio |
| Sensors | Radar presence, Sensortek STK3A5x light sensor, a CHT8305 temperature and humidity sensor (listed in the device tree, not yet confirmed) |
| Audio | Microphone array and stereo speakers (two Awinic AW88399 amplifiers) |
| Extras | One latching mains relay, an external switch input, four bezel buttons and button LEDs |
| Root method | RockUSB Loader through the top bezel button, then a patched boot image (planned) |

The nodes, addresses and read-from-firmware details behind every row are in
[hardware-interfaces.md](research/hardware-interfaces.md). Each is tagged **verified**, **read** or
**untested**.

## Panes

| Pane | Support | Notes |
|---|---|---|
| Assist | Planned | Needs the microphone and speaker, which the panel has |
| Timers | Planned | Needs the microphone and speaker, which the panel has |
| Sendspin | Planned | Needs the speaker, which the panel has |
| Zigbee / Thread radio | Not supported | No Zigbee or Thread radio |
| Time zone | Not supported | Keeps the time zone Aqara resets at every boot; the S1 only |
| Diagnostics | Planned | System and app health sensors |
| Bluetooth proxy | Planned | The AIC8800 handles Bluetooth LE; not yet tried on a panel |
| Notifications | Planned | Rich alerts, snapshots, buttons and dashboard views |
| Camera | Not supported | The panel has no camera |
| Wall base | Not supported | The S1's wall base only |

Panes without an explicit override in `frame.json` derive their support from the frame's declared hardware
([how it works](../README.md#the-panes-a-frame-runs)). The relay, the bezel buttons, the radar and the
light sensor have no pane yet.

## Research notes

Engineering notes for the Wall Display XL ([see all research notes](../../docs/research/README.md#the-research-notes)):

- [hardware.md](research/hardware.md): Day-1 bring-up, the button-only entry into RockUSB Loader, the read
  limit in Shelly's boot loader, and the non-bricking patch that removes it
- [hardware-interfaces.md](research/hardware-interfaces.md): The relay, backlight, buttons, radar,
  sensors, audio and radio nodes, the boot image and `vbmeta`, read from the firmware and the device tree
- [rsce-splash.md](research/rsce-splash.md): Where the power-on logo lives (Rockchip's resource container
  in the boot image), its format, and how Glassworks replaces it

## Credits

Root access stands on [Magisk](https://github.com/topjohnwu/Magisk) by
[topjohnwu](https://github.com/topjohnwu) (GPL-3.0). Kiln downloads the official release directly and
verifies its hash. Glassworks never bundles Magisk.

Frame credits are declared in [`design/frame.json`](design/frame.json) ([format](../README.md#credits)).
