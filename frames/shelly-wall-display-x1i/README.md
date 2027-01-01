<p align="center">
  <a href="https://www.glassworks.dev/frames/shelly-wall-display-x1i">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-shelly-wall-display-x1i-on-dark.svg">
      <img alt="Shelly Wall Display X1i, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-shelly-wall-display-x1i-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Shelly Wall Display X1i</h1>

<p align="center">
  <b>A 4-inch 720×720 square Shelly wall panel with an interchangeable mains relay base</b><br>
  Installs from your browser with Kiln over USB, without taking the case apart.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/shelly-wall-display-x1i">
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
</p>

<p align="center">
  <a href="https://www.glassworks.dev/frames/shelly-wall-display-x1i">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/shelly-wall-display-x1i">Install with Kiln</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

**Status: stable.** The Shelly Wall Display X1i (model `SAWD-6A1XX10EU0`, codename `Cally`) is a **full frame** for
Glassworks on a Rockchip RK3326-S panel with 1 GB RAM and Android 11. Its catalog profile lives in
[`design/frame.json`](design/frame.json) (see [frames/README.md](../README.md)) and is published at
[glassworks.dev/frames/shelly-wall-display-x1i](https://www.glassworks.dev/frames/shelly-wall-display-x1i).

## Status

What works today on real hardware (verified through stock Shelly `2.8.7`, with Stargate Device Owner active):

- **No-disassembly RockUSB Loader entry, backup, and verified Undo.** Unclipping the display from its power base,
  holding the rear pinhole button (just above the crossed-out bin icon), and plugging in a USB-C to USB-A data cable
  enters Rockchip's RockUSB Loader (`2207:330d`). [Kiln](https://kiln.glassworks.dev/shelly-wall-display-x1i) checks
  the partition layout and both copies of the unsigned legacy `LOADER` U-Boot, writes a temporary read-unlocked
  loader to Copy A only, backs up stock `boot` (40 MiB, read twice) and `recovery` (96 MiB), patches `boot` with
  ARM64 Magisk and Glassworks' root side, verifies every written byte, restores stock Copy A, and finishes
  provisioning over USB ADB. End-to-end Undo (`unprovision`, stock `boot` + `uboot` read-back verified restore, and
  clean reboot back into Shelly Stargate as Device Owner + HOME) is verified on real hardware.
- **Hardened USB ADB and Stargate Device Owner handoff.** Stock firmware exposes `ro.adb.secure=0` and copies
  Stargate's Device Owner XML on every boot (`stargate.rc`). Glassworks masks Stargate's template directory at
  `post-fs-data`, closes TCP ADB, enforces `ro.adb.secure=1` with Kiln's baked key, disables `cloud.shelly.stargate`
  (leaving it installed for Undo), and keeps Device Owner + HOME across reboots.
- **Glassworks app, hardware interfaces, and branding.** The X1i app (`dev.glassworks.shelly_x1i`, in
  [`android/`](android)), active-high mains relay pane (`/sys/class/strelay/relay1` and `relay2`), inverted STK3A5x proximity wake
  and ambient light auto-brightness, shared Shelly root side ([`tools/root/`](tools/root) +
  [`frame-agent/glassworks_shelly_stargate_lib.sh`](../../frame-agent/glassworks_shelly_stargate_lib.sh)), upright
  720×720 Rockchip RSCE boot splash, and 720×720 boot animation all run on real hardware.
- **Vitro, the native dashboard renderer** (*Settings → Home Assistant & dashboard*,
  [Try Vitro](../../docs/vitro.md)). Beta. New installs start with it because it needs much less memory than the browser
  on this 1 GB panel. You can switch to the browser at any time; keep dashboards light there.

If Home Assistant stops answering, the relays fill the screen, one lamp each: tap a lamp to switch it. Name
them on the relay page, or from Home Assistant with *Relay N name* (off until you enable them).

The panel finds its wall base by itself, so there's nothing to set. **Relay**, on the panel or in Manage, shows it as
**Wall base**, and Home Assistant gets a switch for each relay the base has:

| Wall base | Relay controls |
|---|---|
| One output (the included base) | Relay 1 |
| Two outputs | Relay 1 and relay 2 |
| Dimmer | None. Glassworks can't control the dimmer yet |
| None (the panel runs on USB) | None |
| Not detected | Relay 1 and relay 2, so a working control never disappears |

Shelly's firmware measures the base once, when the panel starts, so restart the panel if you change the base while it
runs on USB. A relay that is on, or can't be read, keeps its control until it's off. Glassworks never switches a relay
because of the base it found. We've checked the one-output base on a real X1i; the other three come from Shelly's own app
([how it works](research/wall-base.md)).

The relays and the wired wall switch are verified on a powered wall base.

## Install

Open **[kiln.glassworks.dev/shelly-wall-display-x1i](https://kiln.glassworks.dev/shelly-wall-display-x1i)** in Google
Chrome or Microsoft Edge (Firefox and Safari do not support WebUSB) with a **USB-C to USB-A data cable**.

### One-time setup for your computer

In RockUSB Loader mode, the panel's screen stays dark and Chrome lists it as `Rockchip Loader (2207:330d)`. On a Mac
there is nothing extra to set up. Windows and Linux need a one-time setup before Chrome or Edge can open it:

| Operating system | One-time preparation |
|---|---|
| **macOS** | None. If you have `adb` installed, run `adb kill-server` first so nothing else holds the USB connection. |
| **Windows** | Follow the [Zadig steps below](#windows-winusb-driver-with-zadig) once the panel is in RockUSB Loader (screen dark). |
| **Linux** | Save the udev rules below to `/etc/udev/rules.d/51-shelly-x1i.rules`, run `sudo udevadm control --reload`, then unplug the panel and reconnect it. Stop `adb` if it is running (`adb kill-server`). |

```
SUBSYSTEM=="usb", ATTR{idVendor}=="2207", ATTR{idProduct}=="330d", MODE="0660", TAG+="uaccess"
SUBSYSTEM=="usb", ATTR{idVendor}=="2207", ATTR{idProduct}=="0006", MODE="0660", TAG+="uaccess"
```

#### Windows: WinUSB driver with Zadig

Chrome and Edge on Windows can only talk to RockUSB Loader through Microsoft's **WinUSB** driver. Before opening Zadig,
make sure the panel is actually in RockUSB Loader (**screen completely dark**)—if you see the Shelly logo or an
Android robot ("No command"), see [Troubleshooting](#troubleshooting) first, because Zadig will not list `2207:330d`
in that mode.

1. Download and open **[Zadig](https://zadig.akeo.ie/)**.
2. In the top menu, click **Options** and check **List All Devices**.
3. Open the large device dropdown at the top and select the panel. Look at the **USB ID** boxes right below the
   dropdown to confirm you picked the right device: it must read **`2207`** and **`330D`** (the device name in the
   dropdown varies depending on existing drivers—for example `Rockusb Device`, `Class for rockusb devices`, or
   `Unknown Device`).
4. To the right of the green arrow, make sure the target driver is set to **WinUSB** (use the up/down arrows next to
   the box if another driver is selected).
5. Click **Install Driver** (or **Replace Driver** if a Rockchip driver is already installed) and wait for Zadig to
   finish.
6. Close Zadig, unplug the USB-C cable from the panel, hold the rear pinhole button while plugging it back in, let go
   after about 2 seconds, and click **Connect** in Kiln.

If you previously installed Rockchip's driver for `RKDevTool`, switching `2207:330d` to WinUSB stops `RKDevTool` from
seeing the panel until you roll the driver back in Device Manager.

### Troubleshooting

| Symptom | What to try |
|---|---|
| **The screen shows the Shelly logo and then an Android robot ("No command") instead of staying dark** | Holding the rear pinhole button worked, so the bootloader saw your button press—but when the panel does not detect a USB **data** connection from your computer, it boots Android Recovery ("No command") instead of RockUSB Loader. Unplug USB-C and detach the panel from its power base, switch to a **USB-C to USB-A data cable** plugged into a data USB-A port on your computer (USB-C to USB-C and charge-only cables will not work), then hold the rear pinhole button while plugging the cable in and let go after about 2 seconds. While the "No command" screen is showing, Kiln and Zadig will not list `2207:330d`. |
| **`Rockchip Loader (2207:330d)` does not appear in Chrome/Edge, or won't open** | Confirm the panel's screen stayed dark (not normal Android or "No command") and that you are using a USB-C to USB-A data cable. On Windows, complete the [Zadig WinUSB steps](#windows-winusb-driver-with-zadig) for USB ID `2207` `330D`, then unplug and reconnect. On Linux, add the [udev rules](#one-time-setup-for-your-computer) and reconnect. Close any other Kiln tab or `adb` (`adb kill-server`). |
| **The panel keeps restarting once Android turns the screen on** | The computer's USB port may not supply enough power. Once it leaves recovery mode, put the panel on its powered wall base with USB-C still connected. |

## Hardware

| Specification | Details |
|---|---|
| SoC | Rockchip RK3326-S (quad-core Cortex-A35, Mali-G31), 1 GB RAM (`968 MiB` usable + `484 MiB` zram0), 8 GB eMMC |
| OS | Android 11 (`API 30`, 64-bit and 32-bit apps, software FBE on `/data`) |
| Shelly software | Verified on stock Shelly `2.7.1` through `2.8.7` (with Stargate Device Owner active) |
| Dimensions | 86.5 × 86.5 mm; 35.7 mm deep with the rear power base |
| Display | 4.0-inch capacitive touchscreen, 720 × 720 (square, upright) |
| Radio | Wi-Fi 6 dual-band and Bluetooth 5.0 LE (AIC8800). No Zigbee or Thread radio |
| Sensors | Sensortek STK3A5x proximity (inverted: `1.0` near / `0.0` far) and ambient light sensor. No on-board temp/humidity sensor |
| Audio | 1 W speaker and built-in microphone |
| Extras | Interchangeable 1-output (or optional 2-output) 5 A mains relay base (`/sys/class/strelay/relay1..2`, active-high `1`/`0`) and wired SW input (`event5`) |
| Root method | RockUSB Loader through the rear pinhole button (USB-C to USB-A cable), then a patched `boot` image |

## Research notes

Engineering notes for the Wall Display X1i ([see all research notes](../../docs/research/README.md#the-research-notes)):

- [hardware.md](research/hardware.md): Day-1 bring-up on real hardware, rear pinhole RockUSB Loader entry, unsigned
  legacy U-Boot read-wall lift, verified stock backup/restore, Stargate 2.7.1 analysis, and full hardware interface
  inventory
- [wall-base.md](research/wall-base.md): how the X1i and X2i tell which power base is behind them

## Credits

Root access stands on [Magisk](https://github.com/topjohnwu/Magisk) by
[topjohnwu](https://github.com/topjohnwu) (GPL-3.0). Kiln downloads the official release directly and
verifies its hash. Glassworks never bundles Magisk.

Frame credits are declared in [`design/frame.json`](design/frame.json) ([format](../README.md#credits)).
