<h1 align="center">SONOFF NSPanel Pro (Gen 2)</h1>

<p align="center">
  <b>A 4-inch 480×480 square SONOFF wall panel with 2 GB RAM, dual mains relays, and an on-board EFR32MG24 Zigbee & Thread radio on Android 11</b><br>
  Installs from your browser with Kiln over its internal USB-C port.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/sonoff-nspanel-pro-gen2">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-kiln-on-dark.svg">
      <img alt="Glassworks Kiln" src="https://www.glassworks.dev/brand/badge-kiln-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-beta-on-dark.svg">
    <img alt="Status: beta" src="https://www.glassworks.dev/brand/badge-status-beta-on-light.svg" height="30">
  </picture>
  <a href="https://github.com/orgs/GlassworksHQ/projects/1">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-roadmap-on-dark.svg">
      <img alt="Roadmap" src="https://www.glassworks.dev/brand/badge-roadmap-on-light.svg" height="30">
    </picture>
  </a>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/frames/sonoff-nspanel-pro-gen2">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/sonoff-nspanel-pro-gen2">Install with Kiln</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

**Status: beta.** The SONOFF NSPanel Pro (Gen 2) (`ns_relay_4.7.0`) is a **full frame** for Glassworks on a Rockchip
PX30-S panel with 2 GB RAM, 32 GB eMMC, two built-in mains relays, an EFR32MG24 Zigbee/Thread radio, and Android 11.
Its catalog profile lives in [`design/frame.json`](design/frame.json) (see [frames/README.md](../README.md)) and is
published at [glassworks.dev/frames/sonoff-nspanel-pro-gen2](https://www.glassworks.dev/frames/sonoff-nspanel-pro-gen2).

**Check the model number.** Look for `NSPanel86PB-Relay` (gray) or `NSPanel86PW-Relay` (white). The
[original NSPanel Pro 86](../../docs/research/sonoff-nspanel-pro-86-bringup.md) lacks the `-Relay` suffix. The Gen 2 installer does not support it.

## Status

What works today on real hardware (tested on stock SONOFF `4.7.0` / `ns_relay_4.7.0`):

- **RockUSB Loader backup, patched boot, and verified Undo.** Detaching the display from its rear relay base, removing
  the 4 corner screws and back plate, loosening the 4 top board screws and unclipping the two side clips to tilt the
  PCB slightly for the internal USB-C port, and holding the internal `UBOOT` button (below `RST`, next to the Zigbee
  chip) while plugging in USB-C enters Rockchip's RockUSB Loader (`2207:330d`).
  [Kiln](https://kiln.glassworks.dev/sonoff-nspanel-pro-gen2) checks the
  partition layout and both copies of the unsigned legacy `LOADER` U-Boot, writes a temporary read-unlocked loader to
  Copy A only, backs up stock `boot` (40 MiB, read twice) and `recovery` (96 MiB), patches `boot` with ARM64 Magisk
  and Glassworks' root side, verifies every written byte, restores stock Copy A, and finishes provisioning over USB
  ADB.
- **Hardened USB ADB and clean eWeLink suppression.** Stock firmware has no Device Owner, runs `watchdog.sh` to restart
  `com.eWeLinkControlPanel` every second, and lets `com.eWeLinkControlPanel` turn off USB ADB at startup. Glassworks
  stops `watchdog_script` at boot, keeps `com.eWeLinkControlPanel` stopped while Glassworks is HOME (leaving it
  installed for Undo), closes TCP ADB, and enforces `ro.adb.secure=1` with Kiln's baked key.
- **Dual mains relays and full EFR32MG24 Zigbee & Thread radio (`CONTRACT=3`).** Both built-in relays
  (`/sys/class/st_relay/relay1` and `relay2`) are exposed as Home Assistant `Switch` entities. The on-board Silicon
  Labs **EFR32MG24A420F1536IM48** (+20 dBm PA, 1536 KiB flash, 256 KiB RAM, QFN48, Gecko Bootloader `v2.05.02`,
  `38.4 MHz` HFXO, `PC1`/`PC2` UART on `/dev/ttyS5`) supports all five single-protocol roles: **Off**, **Zigbee
  coordinator over TCP** (port 6638 behind a per-IP firewall, for ZHA or Zigbee2MQTT), **Zigbee router** (repeater),
  **Thread border router** (`otbr-agent` REST `:8081`), and **Thread router**. Switching back to Off or running Kiln
  Undo automatically restores reproducible EmberZNet `8.0.2.0` / EZSP v14 Zigbee NCP firmware so stock eWeLink keeps
  working cleanly (see [hardware.md](research/hardware.md)).
- **Glassworks app, hardware interfaces, and branding.** The Gen 2 app (`dev.glassworks.nspanel_pro_gen2`, in
  [`android/`](android)), STK3A5x proximity wake and ambient light auto-brightness, AIC8800 Wi-Fi 6 and BLE proxy,
  RK809 speaker/microphone, upright 480×480 Rockchip RSCE boot splash, and 480×480 boot animation all run on real
  hardware.

If Home Assistant stops answering, the relays fill the screen, one lamp each: tap a lamp to switch it. Name
them on the relay page, or from Home Assistant with *Relay N name* (off until you enable them).

## Install

Open **[kiln.glassworks.dev/sonoff-nspanel-pro-gen2](https://kiln.glassworks.dev/sonoff-nspanel-pro-gen2)** in Google
Chrome or Microsoft Edge (Firefox and Safari do not support WebUSB) with a **USB-C data cable**.
Leave the rear relay base detached while the cover is open so the board is powered over USB only.

### One-time setup for your computer

In RockUSB Loader mode, the panel's screen stays dark and Chrome lists it as `Rockchip Loader (2207:330d)`. On a Mac
there is nothing extra to set up. Windows and Linux need a one-time setup before Chrome or Edge can open it:

| Operating system | One-time preparation |
|---|---|
| **macOS** | None. If you have `adb` installed, run `adb kill-server` first so nothing else holds the USB connection. |
| **Windows** | Follow the [Zadig steps below](#windows-winusb-driver-with-zadig) once the panel is in RockUSB Loader (screen dark). |
| **Linux** | Save the udev rules below to `/etc/udev/rules.d/51-nspanel-pro-gen2.rules`, run `sudo udevadm control --reload`, and stop `adb` if it is running (`adb kill-server`). Then, with the rear relay base still detached, unplug USB-C, hold the internal `UBOOT` button while plugging USB-C back in, and let go after about 2 seconds. |

```
SUBSYSTEM=="usb", ATTR{idVendor}=="2207", ATTR{idProduct}=="330d", MODE="0660", TAG+="uaccess"
SUBSYSTEM=="usb", ATTR{idVendor}=="2207", ATTR{idProduct}=="0006", MODE="0660", TAG+="uaccess"
```

#### Windows: WinUSB driver with Zadig

Chrome and Edge on Windows can only talk to RockUSB Loader through Microsoft's **WinUSB** driver. Before opening Zadig,
make sure the panel is actually in RockUSB Loader (**screen completely dark**)—if you see the SONOFF logo or an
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
6. Close Zadig. With the rear relay base still detached, unplug the USB-C cable, hold the internal `UBOOT` button while
   plugging it back in, let go after about 2 seconds, and click **Connect** in Kiln.

If you previously installed Rockchip's driver for `RKDevTool`, switching `2207:330d` to WinUSB stops `RKDevTool` from
seeing the panel until you roll the driver back in Device Manager.

### Troubleshooting

| Symptom | What to try |
|---|---|
| **The screen shows the SONOFF logo or an Android robot ("No command") instead of staying dark** | The panel either missed the `UBOOT` button press or did not detect a USB **data** connection from your computer (a charge-only cable or charging-only port). With the rear relay base detached, unplug USB-C, switch to a USB-C **data** cable plugged directly into your computer, hold the internal `UBOOT` button (below `RST`, next to the Zigbee chip) while plugging the cable in, and let go after about 2 seconds. While Android or "No command" is showing, Kiln and Zadig will not list `2207:330d`. |
| **`Rockchip Loader (2207:330d)` does not appear in Chrome/Edge, or won't open** | Confirm the panel's screen stayed dark. On Windows, complete all six [Zadig WinUSB steps](#windows-winusb-driver-with-zadig) for USB ID `2207` `330D` (including re-entering Loader in step 6). On Linux, add the [udev rules](#one-time-setup-for-your-computer) and re-enter Loader by holding `UBOOT` while plugging USB-C back in (rear relay base detached). Close any other Kiln tab or `adb` (`adb kill-server`). |

## Hardware

| Specification | Details |
|---|---|
| SoC | Rockchip PX30-S (`rk3326`, quad-core Cortex-A35, Mali-G31), 2 GB RAM (`1,973 MiB` usable + `987 MiB` zram0), 32 GB Samsung eMMC |
| OS | Android 11 (`API 30`, 64-bit and 32-bit apps, software FBE on `/data`, `SELinux Permissive`) |
| SONOFF software | Tested on stock `4.7.0` (`ro.product.version=ns_relay_4.7.0`, Jul 2026) |
| Dimensions | 86 × 86 mm; 39.5 mm deep with the 2-relay rear box |
| Display | 3.95-inch capacitive touchscreen, 480 × 480 @ 160 dpi (480 × 480 dp, square, upright) |
| Radio | Wi-Fi 6 dual-band and Bluetooth 5.0 LE (AIC8800), plus on-board Silicon Labs EFR32MG24A420F1536IM48 (+20 dBm, QFN48) on `/dev/ttyS5` (`PC1`/`PC2`, `38.4 MHz` HFXO, `gpio100` reset, `gpio62` -> `PC0` boot) |
| Sensors | Sensortek STK3A5x proximity (`wakeUp`) and ambient light sensor, plus accelerometer |
| Audio | Built-in speaker and microphone (RK809) |
| Extras | Two built-in mains relays (`/sys/class/st_relay/relay1` and `relay2`, active-high `1`/`0`) |
| Root method | RockUSB Loader through the internal USB-C port and `UBOOT` tactile button, then a patched `boot` image |

## Research notes

Engineering notes for the NSPanel Pro (Gen 2) ([see all research notes](../../docs/research/README.md#the-research-notes)):

- [hardware.md](research/hardware.md): Day-1 bring-up on real hardware, RockUSB Loader entry, unsigned legacy U-Boot
  read-wall lift, verified stock backup, EFR32MG24 silicon verification on `/dev/ttyS5`, dual relay verification, and
  stock watchdog / ADB behavior

## Credits

Root access stands on [Magisk](https://github.com/topjohnwu/Magisk) by
[topjohnwu](https://github.com/topjohnwu) (GPL-3.0). Kiln downloads the official release directly and
verifies its hash. Glassworks never bundles Magisk.

Frame credits are declared in [`design/frame.json`](design/frame.json) ([format](../README.md#credits)).
