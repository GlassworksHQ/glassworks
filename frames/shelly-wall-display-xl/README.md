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
[`design/frame.json`](design/frame.json) (see [frames/README.md](../README.md)). Its Glassworks app, root side,
and branding overlays have run on a real panel; its browser Kiln installer is written and tested on a simulated
panel and still needs an end-to-end browser run on a real unit before going public.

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

- **The Glassworks app, hardware interfaces, and root side are verified on the panel.** The XL app
  (`dev.glassworks.shelly_xl`, in [`android/`](android)), its [relay pane](#relay-pane), on-board CHT8305
  temperature and humidity sensors, radar presence (`KEY_F5`/`KEY_F6`), bezel buttons (`KEY_F1`–`KEY_F4`),
  bezel LEDs (`gpio147`–`150`), latching relay (`relay1`), and the root side ([`tools/root/`](tools/root)) with
  both Android 11 RRO branding overlays (`Glassworks` hotspot name and boot strings) have all been verified on a
  real panel with the early RSCE splash and 1280 × 800 boot animation.
- **A Kiln installer, tested on a simulated panel.** [`installer/`](installer) holds the recipe: Kiln reads
  the partition table and both copies of the boot loader before it writes anything, writes a temporary loader
  to the first copy only, backs up the whole boot and recovery partitions, patches boot with ARM64 Magisk,
  writes it and reads every byte back, then puts the stock loader back and checks both copies. Undo runs the
  same way in reverse. Kiln's page for the panel isn't public until this has run end to end in a browser on a
  real panel.

What is still to confirm on a real panel: an end-to-end browser Kiln run (once assets are staged) and which
wired wall-switch (`event5`) key means closed.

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
| Sensors | Radar presence, Sensortek STK3A5x light sensor, CHT8305 room temperature and humidity sensor |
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
| Relay | Planned | The mains relay, wall switch input, four bezel buttons and button LEDs; on by default |

Panes without an explicit override in `frame.json` derive their support from the frame's declared hardware
([how it works](../README.md#the-panes-a-frame-runs)). The radar and the light sensor aren't panes: they feed the
screen's presence wake and auto brightness.

## Relay pane

The relay pane exposes the XL's mains relay, wired wall switch input, four bezel buttons, and button LEDs in Home
Assistant. It starts **on by default**: starting the app only reads the latching relay and LEDs without changing
them, and you can turn the pane off from the panel's settings, the Manage page, or the *Relay pane* configuration
switch in Home Assistant.

| Entity | Kind | What it is |
|---|---|---|
| Relay (`relay_1`) | Switch | The latching mains relay |
| Wall switch (`switch_input_1`) | Binary sensor | The switch wired to the SW terminal, unknown until it first changes |
| Button 1 to Button 4 (`button_1` … `button_4`) | Event | The bezel buttons (top to bottom): `press`, and `long_press` for a hold of 0.8 s or more |
| Button 1 LED to Button 4 LED (`button_1_led` … `button_4_led`) | Switch | Each bezel button's LED (top to bottom) |
| Wall switch linked to relay (`wall_switch_link`) | Switch (Config) | When on *(default)*, flipping the wired wall switch toggles `relay_1` locally; turn off for detached mode |
| Button 1 mode to Button 4 mode (`button_1_mode` … `button_4_mode`) | Select (Config) | Per-button local behavior: **Button** *(default, events only, HA drives LED)*, **Switch** *(short press toggles its LED)*, or **Relay** *(short press toggles `relay_1` and its LED mirrors the relay)* |

All entities stay registered regardless of mode so changing a button or wall switch mode never orphans automations
in Home Assistant. The relay keeps its state over a restart of the app or the panel, and Glassworks never switches
it on its own at boot or during updates.

The relay toggle (`0` on, `1` off), bezel button order (`KEY_F1` top through `KEY_F4` bottom), radar keys
(`KEY_F5` approach, `KEY_F6` clear), and button LEDs (`gpio147`–`150`, active-high top-to-bottom) are all
verified live on a panel. Only the wired wall switch's (`event5`) closed vs. open key remains to be confirmed
with a physical switch attached.

## The app and the root side

The XL runs its own Glassworks app, `dev.glassworks.shelly_xl`: the core with Assist, timers, Sendspin,
notifications, the Bluetooth proxy, diagnostics, room temperature and humidity sensors (CHT8305), and the relay pane.
The radar wakes the screen, and the light sensor drives auto brightness.

The patched boot image adds a small root side, the [frame agent](../../docs/frame-agent.md), as on the Aqara S1
Plus ([`tools/root/`](tools/root)):

| Part | What it does |
|---|---|
| `glassworks.rc` | Starts the loader, the agent and the services at boot, and closes stock firmware's open TCP ADB port (`5555`). Shelly's own startup scripts run as before |
| `glassworks_loader.sh` | Loads a signed frame bundle, sets the frame's version, seeds the installer's ADB key and enforces `ro.adb.secure=1` before `adbd` starts, and shows the Glassworks boot animation over Shelly's |
| `glassworks_agent.sh` | Keeps the time zone, publishes the Bluetooth address for the proxy, opens the setup page on phones that join the setup hotspot, manages authorized USB ADB computers for Settings → Security, and installs the overlays below |
| `glassworks_update.sh` | Installs app updates without a tap, and only as an update of `dev.glassworks.shelly_xl` |
| `overlays/` | Two resource overlays: the setup hotspot is called `Glassworks_NNNN`, and the boot screen says "Glassworks is starting…" and "Glassworks is updating…" |

Every change has a way back. Setting `persist.glassworks.hotspot_name` to `android` gives the hotspot Android's
name again from the next restart, the overlays live in one Magisk module that can be disabled in Magisk, and
restoring the stock boot image removes the root side entirely. The off-device tests are in
[`tools/root/test/`](tools/root/test) (`run.sh`).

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
