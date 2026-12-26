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
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-alpha-on-dark.svg">
    <img alt="Status: alpha" src="https://www.glassworks.dev/brand/badge-status-alpha-on-light.svg" height="30">
  </picture>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/frames/shelly-wall-display-x2i">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/shelly-wall-display-x2i">Install with Kiln (alpha)</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

Glassworks on the **Shelly Wall Display X2i** (`SAWD-5A1XX10EU0`, codename *Jenna*): a 6.95-inch 1440×720
Rockchip RK3326-S wall panel with 2 GB RAM, 8 GB eMMC, an accelerometer for auto-rotate, an interchangeable
1- or 2-output 5 A mains relay power base, wired wall switch input, proximity & ambient light sensors, and
Wi-Fi 6 / Bluetooth 5.0.

## Status

**Alpha (experimental).** Stock backup, stock U-Boot Copy-A restore, patched boot install with 4-orientation
`RSCE` splashes, app provisioning, reboot persistence, overlays, dual active-high relays, sensors, and full
end-to-end Undo (back to stock Shelly Stargate with `shellyCloudDeviceKey` intact) are verified on a real
X2i (`vJenna.7e9d5e6`, shipping Shelly `2.7.4`). Only the cold-boot 240 kΩ `DOWN`-pin recovery path remains
untested on hardware.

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
2. **Cold hardware `DOWN` pin (U-Boot disassembly verified; cold boot untested on hardware):** Disassembly of
   stock U-Boot found a factory download trigger on `SARADC CH1` wired to the `DOWN` pin of the rear 12-pin
   power-base connector (`1.42`–`1.52 V`, ~`220`–`270 kΩ` resistor between `DOWN` and `GND` while plugging in
   USB-A→USB-C, with the mains power base detached). Because this cold-boot resistor path has not yet been
   bench-tested end-to-end, treat X2i recovery from a non-booting image as **unproven** during alpha.

### Hardware support

| Area | Status |
|---|---|
| SoC / OS | Rockchip RK3326-S (4× Cortex-A35, Mali-G31), 2 GB RAM (+ 1 GB zram), 8 GB eMMC, Android 11 (`arm64-v8a`) |
| Display & rotation | 6.95-inch 1440×720, real `gs_msa311` accelerometer (landscape & portrait auto-rotate supported) |
| Web & Vitro engines | Full GeckoView web dashboard default; Vitro (beta) available in Settings → Labs |
| Relays & switch input | Active-high `/sys/class/strelay/relay1` & `relay2` (1-output or optional 2-output i-series power base) + wired `SW` input (`/dev/input/event7`, `KEY_F11`/`KEY_F12`) |
| Sensors | Ambient light + inverted proximity (`STK3A5x`). No onboard temperature/humidity sensor |
| Audio & Bluetooth | Speaker + microphone (`rk809` / `es7202`), AIC8800 Wi-Fi 6 & BLE proxy (no Zigbee/Thread radio) |
| Root & Undo | Unsigned legacy `LOADER  ` Copy-A unlock (`autoLoader`), Magisk `boot.img` patch, hardened USB ADB (`ro.adb.secure=1`, port 5555 closed), reversible Undo preserving `shellyCloudDeviceKey` |

## Research notes

- [hardware.md](research/hardware.md): Day-1 bench recon, pinhole `G` = `nRESET` dead end, rear `DOWN` pin
  (`SARADC CH1`) U-Boot disassembly, `RSCE` 4-orientation boot logos, `Jenna-Security` OTA audit, and stock
  backup/restore verification.
