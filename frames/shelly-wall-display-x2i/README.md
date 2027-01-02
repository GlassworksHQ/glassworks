<p align="center">
  <a href="https://www.glassworks.dev/frames/shelly-wall-display-x2i">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-shelly-wall-display-x2i-on-dark.svg">
      <img alt="Shelly Wall Display X2i, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-shelly-wall-display-x2i-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Shelly Wall Display X2i</h1>

<p align="center">
  <b>A 6.95-inch 1440×720 wide Shelly wall panel with 2 GB RAM, auto-rotate, and an interchangeable mains relay base</b><br>
  Installs from your browser with Kiln over USB, without taking the glued case apart.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/shelly-wall-display-x2i">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-kiln-on-dark.svg">
      <img alt="Glassworks Kiln" src="https://www.glassworks.dev/brand/badge-kiln-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-stable-on-dark.svg">
    <img alt="Status: stable" src="https://www.glassworks.dev/brand/badge-status-stable-on-light.svg" height="30">
  </picture>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/frames/shelly-wall-display-x2i">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/shelly-wall-display-x2i">Install with Kiln</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

Glassworks on the **Shelly Wall Display X2i** (`SAWD-5A1XX10EU0`, codename *Jenna*): a 6.95-inch 1440×720
Rockchip RK3326-S wall panel with 2 GB RAM, 8 GB eMMC, an accelerometer for auto-rotate, an interchangeable
1- or 2-output 5 A mains relay power base, wired wall switch input, proximity & ambient light sensors, and
Wi-Fi 6 / Bluetooth 5.0.

## Status

**Stable.** Stock backup, stock U-Boot Copy-A restore, cold-boot 220 kΩ `DOWN`-pin RockUSB
Loader entry, full Kiln WebUSB install with 4-orientation `RSCE` splashes, app provisioning, reboot
persistence, overlays, dual active-high relays, sensors, and full end-to-end Undo (back to stock Shelly
Stargate with `shellyCloudDeviceKey` intact) are all verified on a real X2i (`vJenna.7e9d5e6`).

**Clarity v1: web D, Vitro A+** (measured 2026-12-31, app 1.3.0-beta.2). See the full reports for
[the web engine](clarity/web/report.md) and [Vitro](clarity/vitro/report.md)
([Clarity performance grades](../../docs/clarity.md)).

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
because of the base it found. We've checked the one-output base on a real X2i; the other three come from Shelly's own app
([how it works](../shelly-wall-display-x1i/research/wall-base.md)).

### Entering RockUSB Loader (no disassembly)

Unlike the Shelly Wall Display X1i (which has a rear pinhole wired to `VOL+`), the X2i's bottom pinhole (`G`)
is hardware `nRESET` and the front glass is glued. Two non-invasive paths exist for Rockchip RockUSB Loader
(`2207:330d`):

1. **Over USB ADB (verified on shipping `2.7.4`; `2.8.4`–`2.8.5` reported with USB debugging enabled):**
   Connect a **USB-C to USB-A data cable** (USB-C to USB-C cables do not enumerate this panel) and let Kiln
   restart into Loader (or run `adb reboot loader`; note `adb reboot bootloader` enters locked U-Boot
   Fastboot, not RockUSB Loader). Out of the box on `2.7.4`, USB debugging is already open (`ro.adb.secure=0`).
   During Undo, Kiln queues a detached graceful `svc power reboot loader` atomically with re-enabling
   Stargate so `PackageManagerService` flushes `package-restrictions.xml` and the reboot survives Stargate
   disabling ADB on `2.8.6+`.
2. **Cold hardware `DOWN` pin (verified on hardware with a 220 kΩ resistor):** Stock U-Boot checks a factory
   download trigger on `SARADC CH1` wired to the `DOWN` pin of the rear 12-pin power-base connector
   (`1.42`–`1.52 V`, `220`–`270 kΩ` resistor between `DOWN` and `GND` while plugging in USB-A→USB-C, with the
   mains power base detached; `220 kΩ` verified end-to-end into RockUSB Loader and Kiln install). This path
   enters Loader before Android starts. Use it when ADB is unavailable, including on `2.8.6+`, or when Android won't start.

### One-time setup for your computer

In RockUSB Loader mode, the panel's screen stays dark and Chrome lists it as `Rockchip Loader (2207:330d)`. On a Mac
there is nothing extra to set up. Windows and Linux need a one-time setup before Chrome or Edge can open it:

| Operating system | One-time preparation |
|---|---|
| **macOS** | None. If you have `adb` installed, run `adb kill-server` first so nothing else holds the USB connection. |
| **Windows** | Follow the [Zadig steps below](#windows-winusb-driver-with-zadig) once the panel is in RockUSB Loader (screen dark). |
| **Linux** | Save the udev rules below to `/etc/udev/rules.d/51-shelly-x2i.rules`, run `sudo udevadm control --reload`, then unplug the panel and reconnect it. Stop `adb` if it is running (`adb kill-server`). |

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
6. Close Zadig, unplug the USB-C cable, re-enter RockUSB Loader, and click **Connect** in Kiln.

If you previously installed Rockchip's driver for `RKDevTool`, switching `2207:330d` to WinUSB stops `RKDevTool` from
seeing the panel until you roll the driver back in Device Manager.

### Troubleshooting

| Symptom | What to try |
|---|---|
| **The screen shows the Shelly logo and then an Android robot ("No command") instead of staying dark** | U-Boot saw the recovery trigger, but did not detect a USB **data** connection from your computer, so it booted Android Recovery ("No command") instead of RockUSB Loader. Unplug USB-C and detach the panel from its power base, switch to a **USB-C to USB-A data cable** plugged into a data USB-A port on your computer (USB-C to USB-C and charge-only cables will not work), and try again. While the "No command" screen is showing, Kiln and Zadig will not list `2207:330d`. |
| **`Rockchip Loader (2207:330d)` does not appear in Chrome/Edge, or won't open** | Confirm the panel's screen stayed dark and that you are using a USB-C to USB-A data cable. On Windows, complete the [Zadig WinUSB steps](#windows-winusb-driver-with-zadig) for USB ID `2207` `330D`, then unplug and reconnect. On Linux, add the [udev rules](#one-time-setup-for-your-computer) and reconnect. Close any other Kiln tab or `adb` (`adb kill-server`). |
| **The panel keeps restarting once Android turns the screen on** | The computer's USB port may not supply enough power. Once it leaves recovery mode, put the panel on its powered wall base with USB-C still connected. |

### Hardware support

| Area | Status |
|---|---|
| SoC / OS | Rockchip RK3326-S (4× Cortex-A35, Mali-G31), 2 GB RAM (+ 1 GB zram), 8 GB eMMC, Android 11 (`arm64-v8a`) |
| Display & rotation | 6.95-inch 1440×720, real `gs_msa311` accelerometer (landscape & portrait auto-rotate; reboot once after changing mounting orientation so U-Boot's splash and boot animation follow) |
| Web & Vitro engines | Full GeckoView web dashboard default; Vitro (beta) available in Settings → Home Assistant & dashboard |
| Relays & switch input | Active-high `/sys/class/strelay/relay1` & `relay2` (1-output or optional 2-output i-series power base) + wired `SW` input (`/dev/input/event7`, `KEY_F11`/`KEY_F12`) |
| Sensors | Ambient light + inverted proximity (`STK3A5x`). No onboard temperature/humidity sensor |
| Audio & Bluetooth | Speaker + microphone (`rk809` / `es7202`), AIC8800 Wi-Fi 6 & BLE proxy (no Zigbee/Thread radio) |
| Root & Undo | Unsigned legacy `LOADER  ` Copy-A unlock (`autoLoader`), Magisk `boot.img` patch, hardened USB ADB (`ro.adb.secure=1`, port 5555 closed), reversible Undo preserving `shellyCloudDeviceKey` |

## Research notes

- [hardware.md](research/hardware.md): Day-1 bench recon, pinhole `G` = `nRESET` dead end, rear `DOWN` pin
  (`SARADC CH1`) U-Boot disassembly, `RSCE` 4-orientation boot logos, `Jenna-Security` OTA audit, and stock
  backup/restore verification.
