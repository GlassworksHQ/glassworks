<p align="center">
  <a href="https://www.glassworks.dev/frames/apolosign-calendar">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-apolosign-calendar-on-dark.svg">
      <img alt="Apolosign Digital Calendar, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-apolosign-calendar-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Apolosign Digital Calendar</h1>

<p align="center">
  <b>Wall-mounted 15.6", 21.5", and 27" matte Android calendars running Glassworks with no root</b><br>
  Corded VESA wall displays with no internal battery, running Glassworks for generic Android out of the box.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/apolosign-calendar">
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
  <a href="https://www.glassworks.dev/frames/apolosign-calendar">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/apolosign-calendar">Install with Kiln</a> ·
  <a href="https://kiln.glassworks.dev/apolosign-calendar/tablet">Download APK on calendar</a>
</p>

This folder defines the **Apolosign Digital Calendar** device frame (`design/frame.json`, [format](../README.md)), showcased at [glassworks.dev/frames/apolosign-calendar](https://www.glassworks.dev/frames/apolosign-calendar).

## Status

**Status: beta (unverified on a Glassworks bench unit).** Hardware details and device identifiers come from Google Play's certified device catalog, FCC filings, and live owner diagnostics ([hardware.md](research/hardware.md)). If you install Glassworks on an Apolosign Digital Calendar, let us know how it goes with a [device report](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml).

### Supported models

| Size | `ro.product.device` | Screen |
|---|---|---|
| **15.6"** | `FA1569T`, `FA158AT`, `WF1589T` | 1920 × 1080 |
| **21.5"** | `FA2169T`, `WF2189T` | 1920 × 1080 |
| **27" FHD** | `FA2769T` | 1920 × 1080 |
| **27" 4K** | `FA2769T4K` | 3840 × 2160 |

*(Apolosign's 32" commercial signage unit `WF3289T` and battery-powered `PackGo` / `StandMe` portable TVs have different hardware—including cameras and/or batteries—and install through [Generic Android](../generic-android/README.md) instead.)*

## Hardware

| Component | Details |
|---|---|
| SoC | Rockchip RK3576 (octa-core, `arm64-v8a`), 4 GB RAM, 64 GB storage |
| Android | Android 15–16, Google EDLA-certified (unrooted, Android untouched) |
| Display | 15.6", 21.5", or 27" anti-glare 10-point touch LCD |
| Power & Mount | Corded DC power (no internal battery), VESA 100 × 100 mm |
| Wireless | Wi-Fi 6, Bluetooth 5.4 |
| Audio | Quad microphone array, dual 3 W speakers |
| Sensors | Ambient light sensor, orientation sensor (no camera or proximity sensor) |

## Install

Apolosign Digital Calendars run [Glassworks for Generic Android](../generic-android/README.md) (`dev.glassworks.generic_android`, `arm64-v8a`) as a normal app with no root or OS modification:

- **With a computer (USB):** Plug a USB-A to USB-C data cable into the calendar's Type-C port and open **[kiln.glassworks.dev/apolosign-calendar](https://kiln.glassworks.dev/apolosign-calendar)** in Chrome or Edge.
- **Without a computer (on-device browser):** Open **[kiln.glassworks.dev/apolosign-calendar/tablet](https://kiln.glassworks.dev/apolosign-calendar/tablet)** directly in Chrome on the calendar to download and install the signed `arm64-v8a` APK, or track updates with [Obtainium](../generic-android/README.md#install-with-obtainium-android-8-no-computer). This is also the recommended fallback if USB-C ADB does not prompt to authorize your computer.

Because the calendars ship on Android 15–16, enabling **Install unknown apps** for Glassworks lets Home Assistant install future app updates silently with nobody at the screen.

### Known quirks

- **No built-in presence sensor or camera:** Wake the screen by touch, the power button, or an external Home Assistant motion/mmWave sensor driving Glassworks' screen switch.
- **Built-in microphone noise gate:** Community logs on RK3576 Apolosign panels report that Rockchip's vendor audio HAL aggressively gates quiet room audio, which can limit built-in microphone wake-word distance in quiet rooms ([hardware.md](research/hardware.md)).
- **Vendor screensaver overlay:** Apolosign's `com.elclcd.screensaver` draws a full-screen clock/agenda overlay over Android's system screensaver (dream). During a USB install, Kiln saves your existing `screensaver_enabled` setting and `com.elclcd.screensaver` overlay permission, checks that the saved values read back, and only then turns them off; Undo writes a setting back only when it still reads Kiln's "off" value and a valid copy is saved (keeping any newer choice you made, changing nothing on an unrecognized answer, verifying the restore before removing the saved copy, and telling you on the Done screen if anything was unknown or unconfirmed; untested on a real calendar so far). If you sideload directly on the calendar without Kiln, turn off Android's screen saver in Settings or set `com.elclcd.screensaver`'s Calendar Widget to **None**.
- **Android 16 `adb install` restriction:** Some Android 16 Apolosign firmware builds have been reported to reject `adb install` with `INSTALL_FAILED_USER_RESTRICTED`; if you hit that over USB, install directly from the calendar's browser at **[kiln.glassworks.dev/apolosign-calendar/tablet](https://kiln.glassworks.dev/apolosign-calendar/tablet)** instead.

## Panes

| Pane | Support | Notes |
|---|---|---|
| Assist | Beta | Quad microphone array (see RK3576 noise gate note above) |
| Timers | Beta | Requires Assist |
| Sendspin | Beta | Dual 3 W speakers |
| Video | Beta | Dual 3 W speakers and 1080p/4K display |
| Notifications | Beta | Standard Generic Android support |
| Bluetooth proxy | Beta | Bluetooth 5.4 (BLE); keyed on ESPHome MAC without root |
| Diagnostics | Beta | No CPU temperature sensor without root on Android 15–16 |
| Camera | Not supported | No built-in camera |
| Zigbee / Thread radio | Not supported | No built-in radio |
| Time zone | Not supported | Aqara S1 Plus only |
| Wall base | Not supported | Aqara S1 Plus only |
| Relay | Not supported | No built-in relay |

## Research notes

- [hardware.md](research/hardware.md): Phase 0 hardware research, Play Console model IDs, live owner findings, and Day-1 bench checklist

## Files

- [`design/frame.json`](design/frame.json): Catalog data and 3D model definition
- [`design/installer.json`](design/installer.json): Kiln USB-debugging and on-device install data
- [`installer/`](installer): Kiln installer wrapper (`@glassworks/apolosign-calendar-installer`)
