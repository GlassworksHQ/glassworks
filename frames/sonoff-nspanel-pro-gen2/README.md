<h1 align="center">SONOFF NSPanel Pro (Gen 2)</h1>

<p align="center">
  <b>A 4-inch 480×480 square SONOFF wall panel with 2 GB RAM, dual mains relays, and an on-board Zigbee radio on Android 11</b><br>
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
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-alpha-on-dark.svg">
    <img alt="Status: alpha" src="https://www.glassworks.dev/brand/badge-status-alpha-on-light.svg" height="30">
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

**Status: alpha.** The SONOFF NSPanel Pro (Gen 2) (`ns_relay_4.7.0`) is a **full frame** for Glassworks on a Rockchip
PX30-S panel with 2 GB RAM, 32 GB eMMC, two built-in mains relays, an EFR32MG24 Zigbee/Thread radio, and Android 11.
Its catalog profile lives in [`design/frame.json`](design/frame.json) (see [frames/README.md](../README.md)) and is
published at [glassworks.dev/frames/sonoff-nspanel-pro-gen2](https://www.glassworks.dev/frames/sonoff-nspanel-pro-gen2).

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
- **Dual mains relays and on-board EFR32MG24 Zigbee coordinator (`CONTRACT=2`).** Both built-in relays
  (`/sys/class/st_relay/relay1` and `relay2`) are exposed as Home Assistant `Switch` entities. The on-board Silicon
  Labs EFR32MG24 (`MG24 A410...`, QFN48, EZSP `nodeMicro=0x18`, `nodePhy=0x0f`, Gecko Bootloader `v2.05.02`,
  EmberZNet `8.0.2.0 build 397`) on `/dev/ttyS5` runs in Zigbee coordinator mode over TCP port 6638 behind a per-IP
  firewall (for ZHA or Zigbee2MQTT) or Off. Zigbee router and Thread modes are not yet enabled because SONOFF does not
  ship an MG24 stock NCP `.gbl` rollback file on the panel (see [hardware.md](research/hardware.md)).
- **Glassworks app, hardware interfaces, and branding.** The Gen 2 app (`dev.glassworks.nspanel_pro_gen2`, in
  [`android/`](android)), STK3A5x proximity wake and ambient light auto-brightness, AIC8800 Wi-Fi 6 and BLE proxy,
  RK809 speaker/microphone, upright 480×480 Rockchip RSCE boot splash, and 480×480 boot animation all run on real
  hardware.

## Hardware

| Specification | Details |
|---|---|
| SoC | Rockchip PX30-S (`rk3326`, quad-core Cortex-A35, Mali-G31), 2 GB RAM (`1,973 MiB` usable + `987 MiB` zram0), 32 GB Samsung eMMC |
| OS | Android 11 (`API 30`, 64-bit and 32-bit apps, software FBE on `/data`, `SELinux Permissive`) |
| SONOFF software | Tested on stock `4.7.0` (`ro.product.version=ns_relay_4.7.0`, Jul 2026) |
| Dimensions | 86 × 86 mm; 39.5 mm deep with the 2-relay rear box |
| Display | 3.95-inch capacitive touchscreen, 480 × 480 @ 160 dpi (480 × 480 dp, square, upright) |
| Radio | Wi-Fi 6 dual-band and Bluetooth 5.0 LE (AIC8800), plus on-board Silicon Labs EFR32MG24 (`nodeMicro=0x18`, QFN48) on `/dev/ttyS5` (`gpio100` reset, `gpio62` boot) |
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
