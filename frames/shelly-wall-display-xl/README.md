<p align="center">
  <a href="https://www.glassworks.dev/frames/shelly-wall-display-xl">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-shelly-wall-display-xl-on-dark.svg">
      <img alt="Shelly Wall Display XL, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-shelly-wall-display-xl-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Shelly Wall Display XL</h1>

<p align="center">
  <b>A 10.1-inch Shelly wall panel with a mains relay, four bezel buttons and radar presence</b><br>
  Installs from your browser with Kiln over USB, without taking the case apart.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/shelly-wall-display-xl">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-kiln-on-dark.svg">
      <img alt="Glassworks Kiln" src="https://www.glassworks.dev/brand/badge-kiln-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-stable-on-dark.svg">
    <img alt="Status: stable" src="https://www.glassworks.dev/brand/badge-status-stable-on-light.svg" height="30">
  </picture>
  <a href="https://github.com/orgs/GlassworksHQ/projects/1">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-roadmap-on-dark.svg">
      <img alt="Roadmap" src="https://www.glassworks.dev/brand/badge-roadmap-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://www.glassworks.dev/frames/shelly-wall-display-xl">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/frames/shelly-wall-display-xl/clarity-on-dark.svg">
      <img alt="Clarity" src="https://www.glassworks.dev/frames/shelly-wall-display-xl/clarity-on-light.svg" height="30">
    </picture>
  </a>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/frames/shelly-wall-display-xl">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/shelly-wall-display-xl">Install with Kiln</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

**Status: stable.** The Shelly Wall Display XL (model `SAWD-3A1XE10EU2`, codename Blake) is a **full frame** for
Glassworks on a Rockchip RK3566 panel. Its catalog profile lives in [`design/frame.json`](design/frame.json) (see
[frames/README.md](../README.md)) and is published at
[glassworks.dev/frames/shelly-wall-display-xl](https://www.glassworks.dev/frames/shelly-wall-display-xl). Browser
installation via [Kiln](https://kiln.glassworks.dev/shelly-wall-display-xl), one-click Undo back to stock Shelly
software, the Glassworks app, background frame agent, hardened USB ADB, and boot branding have all been verified end to
end on a real panel.

## Status

**Clarity v1: web D, Vitro A+** (measured 2026-12-31, app 1.3.0-beta.2). On the web engine it's a good wall panel for light Home Assistant dashboards. Typical dashboards without a camera hold it back from a C: scrolling averages 31.5 fps (p95 83 ms) and the main thread stays blocked for 2.5 s after the view is drawn. With [Vitro](../../docs/vitro.md) on, it earns A+ (premium)—every task holds 60 fps on large dashboards: on the 120-card heavy dashboard, scrolling averages 58.9 fps (p95 16.7 ms), live updates land in 72.2 ms (p95), more-info dialogs settle in 169 ms with 0 missed refreshes, and app RAM peaks at 361 MB of 979 MB. See the full reports for [the web engine](clarity/web/report.md) and [Vitro](clarity/vitro/report.md) ([Clarity performance grades](../../docs/clarity.md)).

What works today:

- **No-disassembly browser install and Undo.** Holding the top end of the upper bezel button while plugging in a
  USB-C to USB-A cable enters Rockchip's RockUSB Loader. [Kiln](https://kiln.glassworks.dev/shelly-wall-display-xl)
  checks the partition layout and both copies of U-Boot, writes a temporary read-unlocked loader to Copy A only, backs
  up stock `boot` and `recovery` with double-read verification, patches `boot` with ARM64 Magisk and Glassworks' root
  side, flashes and verifies every byte, restores stock Copy A, and finishes provisioning over USB ADB. Undo puts the
  backed-up stock software back the same way: Undo removes Glassworks and brings Shelly's launcher back with your Wi-Fi
  and settings (from there, use Factory reset in Shelly's own settings to start fresh while keeping Shelly Cloud
  provisioning intact). If Android won't start, **Panel won't start? Skip this** on the Remove Glassworks step goes
  straight to recovery mode. Details in [hardware.md](research/hardware.md).
  Use a USB-C to USB-A cable and a USB port with power to spare. Many computer ports are too weak once Android turns
  the 10.1" screen on, and the panel then keeps restarting. Put it on its powered
  wall base and leave USB-C connected. A powered USB hub that supplies 5 V / 3 A works too.
- **Hardened USB ADB.** Stock firmware exposes unauthenticated network ADB on TCP port 5555 (`ro.adb.secure=0`).
  Glassworks closes port 5555, enforces `ro.adb.secure=1`, bakes Kiln's installer key into the boot image, and lets
  you approve or revoke USB computers in Manage → Security.
- **Over-the-air app and frame updates.** App updates install silently from Home Assistant, and signed frame bundles
  (verified with both Ed25519 and SLH-DSA-SHA2-128s by `glassworks_verify` in the boot image) update the root-side
  scripts, resource overlays, and boot animation from Home Assistant's **Frame update** card without re-running Kiln.
  Panels installed before frame version `0.2.0` (or without a stamped frame version) need one fresh Kiln boot patch to
  pick up the verifier before over-the-air frame updates become available.
- **Glassworks app, hardware interfaces, and branding.** The XL app (`dev.glassworks.shelly_xl`, in
  [`android/`](android)), its [relay pane](#relay-pane), on-board CHT8305 temperature and humidity sensors, radar
  presence (`KEY_F5`/`KEY_F6`), bezel buttons (`KEY_F1`–`KEY_F4`), bezel LEDs (`gpio147`–`150`), latching relay
  (`relay1`), root side ([`tools/root/`](tools/root)), early Rockchip RSCE boot splash, and 1280 × 800 boot animation
  all run on real hardware.
- **Vitro, the native dashboard renderer** (*Settings → Home Assistant & dashboard*, [Try Vitro](../../docs/vitro.md)). Beta · off
  by default; turns itself off if the app keeps crashing right after it starts.

Shelly's own launcher, Stargate, keeps working until it is disabled, and a Glassworks install is meant to
leave it installed so it can be turned back on.

## Install

Open **[kiln.glassworks.dev/shelly-wall-display-xl](https://kiln.glassworks.dev/shelly-wall-display-xl)** in Google
Chrome or Microsoft Edge (Firefox and Safari do not support WebUSB) with a **USB-C to USB-A data cable**.

### One-time setup for your computer

In RockUSB Loader mode, the panel's screen stays dark and Chrome lists it as `Rockchip Loader (2207:350a)`. On a Mac
there is nothing extra to set up. Windows and Linux need a one-time setup before Chrome or Edge can open it:

| Operating system | One-time preparation |
|---|---|
| **macOS** | None. If you have `adb` installed, run `adb kill-server` first so nothing else holds the USB connection. |
| **Windows** | Follow the [Zadig steps below](#windows-winusb-driver-with-zadig) once the panel is in RockUSB Loader (screen dark). |
| **Linux** | Save the udev rules below to `/etc/udev/rules.d/51-shelly-xl.rules`, run `sudo udevadm control --reload`, then unplug the panel and reconnect it. Stop `adb` if it is running (`adb kill-server`). |

```
SUBSYSTEM=="usb", ATTR{idVendor}=="2207", ATTR{idProduct}=="350a", MODE="0660", TAG+="uaccess"
SUBSYSTEM=="usb", ATTR{idVendor}=="2207", ATTR{idProduct}=="0006", MODE="0660", TAG+="uaccess"
```

#### Windows: WinUSB driver with Zadig

Chrome and Edge on Windows can only talk to RockUSB Loader through Microsoft's **WinUSB** driver. Before opening Zadig,
make sure the panel is actually in RockUSB Loader (**screen completely dark**)—if you see the Shelly logo or an
Android robot ("No command"), see [Troubleshooting](#troubleshooting) first, because Zadig will not list `2207:350a`
in that mode.

1. Download and open **[Zadig](https://zadig.akeo.ie/)**.
2. In the top menu, click **Options** and check **List All Devices**.
3. Open the large device dropdown at the top and select the panel. Look at the **USB ID** boxes right below the
   dropdown to confirm you picked the right device: it must read **`2207`** and **`350A`** (the device name in the
   dropdown varies depending on existing drivers—for example `Rockusb Device`, `Class for rockusb devices`, or
   `Unknown Device`).
4. To the right of the green arrow, make sure the target driver is set to **WinUSB** (use the up/down arrows next to
   the box if another driver is selected).
5. Click **Install Driver** (or **Replace Driver** if a Rockchip driver is already installed) and wait for Zadig to
   finish.
6. Close Zadig, unplug the USB-C cable from the panel, hold the top end of the upper bezel button while plugging it
   back in, let go after about 2 seconds, and click **Connect** in Kiln.

If you previously installed Rockchip's driver for `RKDevTool`, switching `2207:350a` to WinUSB stops `RKDevTool` from
seeing the panel until you roll the driver back in Device Manager.

### Troubleshooting

| Symptom | What to try |
|---|---|
| **The screen shows the Shelly logo and then an Android robot ("No command") instead of staying dark** | Holding the top bezel button worked, so the bootloader saw your button press—but when the panel does not detect a USB **data** connection from your computer, it boots Android Recovery ("No command") instead of RockUSB Loader. Unplug USB-C and detach the panel from its wall base, switch to a **USB-C to USB-A data cable** plugged into a data USB-A port on your computer (not a charge-only cable, a USB-C to USB-C cable, or a charging-only port), then hold the top end of the upper bezel button while plugging the cable in and let go after about 2 seconds. While the "No command" screen is showing, Kiln and Zadig will not list `2207:350a`. |
| **`Rockchip Loader (2207:350a)` does not appear in Chrome/Edge, or won't open** | Confirm the panel's screen stayed dark (not normal Android or "No command"). On Windows, complete the [Zadig WinUSB steps](#windows-winusb-driver-with-zadig) for USB ID `2207` `350A`, then unplug and reconnect. On Linux, add the [udev rules](#one-time-setup-for-your-computer) and reconnect. Close any other Kiln tab or `adb` (`adb kill-server`). |
| **The panel keeps restarting once Android turns the screen on** | Many computer USB ports cannot supply enough current for the 10.1-inch backlight. Once it leaves recovery mode, put the panel on its powered wall base with USB-C still connected. A powered **5 V / 3 A** USB hub between the computer and the USB-C to USB-A cable works too. |

## Hardware

| Specification | Details |
|---|---|
| SoC | Rockchip RK3566 (quad-core Cortex-A55), about 2 GB RAM |
| OS | Android 11 (64-bit and 32-bit apps) |
| Shelly software | Verified on Shelly 2.5.0 through 2.8.7 on a real XL (installation and Undo). |
| Dimensions | 272.5 × 155.8 mm; 38.3 mm deep with the rear relay box |
| Display | 10.1-inch capacitive touchscreen, 1280 × 800 |
| Radio | Wi-Fi and Bluetooth LE (AIC8800). No Zigbee or Thread radio |
| Sensors | Radar presence, Sensortek STK3A5x light sensor, CHT8305 room temperature and humidity sensor |
| Audio | Microphone array and stereo speakers (two Awinic AW88399 amplifiers) |
| Extras | One latching mains relay, an external switch input, four bezel buttons and button LEDs |
| Root method | RockUSB Loader through the top bezel button, then a patched boot image |

The nodes, addresses and read-from-firmware details behind every row are in
[hardware-interfaces.md](research/hardware-interfaces.md). Each is tagged **verified**, **read** or
**untested**.

## Panes

| Pane | Support | Notes |
|---|---|---|
| Assist | Stable | Needs the microphone and speaker, which the panel has |
| Timers | Stable | Needs the microphone and speaker, which the panel has |
| Sendspin | Stable | Needs the speaker, which the panel has |
| Zigbee / Thread radio | Not supported | No Zigbee or Thread radio |
| Time zone | Not supported | Keeps the time zone Aqara resets at every boot; the S1 only |
| Diagnostics | Stable | System and app health sensors |
| Bluetooth proxy | Stable | Runs on the built-in AIC8800 Bluetooth LE adapter |
| Notifications | Stable | Rich alerts, snapshots, buttons and dashboard views |
| Video | Stable | Plays a link from Home Assistant or a phone (FCast): video full screen, audio as a small pill you can tap for controls; off by default |
| Camera | Not supported | The panel has no camera |
| Wall base | Not supported | The S1's wall base only |
| Relay | Stable | The mains relay, wall switch input, four bezel buttons and button LEDs; on by default |

Panes without an explicit override in `frame.json` derive their support from the frame's declared hardware
([how it works](../README.md#the-panes-a-frame-runs)). The radar and the light sensor aren't panes: they feed the
screen's presence wake and auto brightness.

## Screen button

Briefly press the side button to turn the screen off or back on. It works even with the relay pane disabled.
A new approach can still wake the screen if presence wake is enabled. Glassworks ignores holds of 0.8 seconds or longer.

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
| Relay name (`relay_1_name`) | Text (Config) | What the panel's own screens call the relay, up to 32 characters; off until you enable it |

All entities stay registered regardless of mode so changing a button or wall switch mode never orphans automations
in Home Assistant. The relay keeps its state over a restart of the app or the panel, and Glassworks never switches
it on its own at boot or during updates.

If Home Assistant stops answering, the relay fills the panel's screen within about 25 seconds, as one large card. Tap it
to switch the relay. Give it a name on the relay page, or from Home Assistant with *Relay name* (off until you enable
it): the name stays on the panel, so it shows during an outage too. The relay page in the panel's settings and on the Manage page has the same toggle at any time.

While Home Assistant is away, the **top bezel button** switches the relay too, and its LED shows whether the relay is on. This
works in Button and Switch mode, and Home Assistant doesn't get those presses. When Home Assistant is back, the button and its LED
go back to how they were. The button keeps its own job if another button is in Relay mode, or if the wall switch isn't
linked to the relay (a relay with smart bulbs behind it should stay on).

The relay toggle (`0` on, `1` off), bezel button order (`KEY_F1` top through `KEY_F4` bottom), radar keys
(`KEY_F5` approach, `KEY_F6` clear), button LEDs (`gpio147`–`150`, active-high top-to-bottom), and the wired wall
switch on `event5` (`KEY_F11` closed, `KEY_F12` open) are all verified live on a panel.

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
| `glassworks_verify`, `glassworks_bundle.keys` | Static ARM64 hybrid verifier (Ed25519 + SLH-DSA-SHA2-128s) and public keyring in the boot image; checks every frame bundle signature and safely copies staged files without following symlinks |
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
- [room-light.md](research/room-light.md) covers the first light reading in a dark or steady room.
- [rsce-splash.md](research/rsce-splash.md): Where the power-on logo lives (Rockchip's resource container
  in the boot image), its format, and how Glassworks replaces it

## Credits

Root access stands on [Magisk](https://github.com/topjohnwu/Magisk) by
[topjohnwu](https://github.com/topjohnwu) (GPL-3.0). Kiln downloads the official release directly and
verifies its hash. Glassworks never bundles Magisk.

Frame credits are declared in [`design/frame.json`](design/frame.json) ([format](../README.md#credits)).
