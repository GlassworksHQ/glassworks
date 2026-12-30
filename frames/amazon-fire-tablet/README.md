<p align="center">
  <a href="https://www.glassworks.dev/frames/amazon-fire-tablet">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-amazon-fire-tablet-on-dark.svg">
      <img alt="Amazon Fire Tablet, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-amazon-fire-tablet-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Amazon Fire Tablet</h1>

<p align="center">
  <b>Budget Fire HD 8 and Fire HD 10 wall panels running Glassworks over WebUSB ADB with no root</b><br>
  Zero-boot-unlock Kiln setup with reversible Fire OS tweaks and 1-click Undo back to stock Fire OS.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/amazon-fire-tablet">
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
  <a href="https://www.glassworks.dev/frames/amazon-fire-tablet">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/amazon-fire-tablet">Install with Kiln</a> ·
  <a href="https://kiln.glassworks.dev/amazon-fire-tablet/tablet">Download APK on tablet</a>
</p>

This folder defines the **Amazon Fire Tablet** device frame (`design/frame.json`, [format](../README.md)), covering Fire HD 8 (10th and 12th gen) and Fire HD 10 (9th, 11th, and 13th gen).

## Credits

This frame's Fire OS ADB research stands on the Fire tablet community's years of reverse-engineering and documentation:

- **[Fire Toolbox](https://xdaforums.com/t/windows-linux-tool-fire-toolbox-v36-1.3889604/)** by **[Datastream33](https://github.com/Datastream33)** (XDA-Developers): documented the Fire OS 7.3.2.2+ and Fire OS 8.3.x protected-package boundaries for `com.amazon.firelauncher`, `com.amazon.kindle.kso`, and OTA services, as well as the `LOCKSCREEN_AD_ENABLED` setting behavior.
- **[Fire-Tools](https://github.com/mrhaydendp/fire-tools)** by **[mrhaydendp](https://github.com/mrhaydendp)** (GPL-3.0, research reference only — no code is copied or shipped): cross-platform open-source reference for Fire OS ADB package management and device behavior.

## Status

**Status: beta (unverified on a Glassworks bench unit).** All model identifiers, ABI notes, and Fire OS ADB behaviors come from Amazon Developer documentation and public community research ([hardware.md](research/hardware.md)). Real-hardware verification is required before promoting this frame to `stable`. If you test Glassworks on a Fire HD 8 or Fire HD 10, let us know with a [device report](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml).

### Supported models

| Model | Gen & Year | `ro.product.model` | Fire OS (Android) | Screen | ABI |
|---|---|---|---|---|---|
| **Fire HD 8 / HD 8 Plus** | 10th Gen (2020) | `KFONWI` | Fire OS 7 (Android 9, API 28) | 1280 × 800 | `armeabi-v7a` |
| **Fire HD 8 / HD 8 Plus** | 12th Gen (2022 / 2024) | `KFRAWI`, `KFRAPWI`, `KFRASWI` | Fire OS 8 (Android 11, API 30) | 1280 × 800 | `armeabi-v7a` / `arm64-v8a` |
| **Fire HD 10** | 9th Gen (2019) | `KFMAWI` | Fire OS 7 (Android 9, API 28) | 1920 × 1200 | `armeabi-v7a` |
| **Fire HD 10 / HD 10 Plus** | 11th Gen (2021) | `KFTRWI`, `KFTRPWI` | Fire OS 7 (Android 9, API 28) | 1920 × 1200 | `armeabi-v7a` / `arm64-v8a` |
| **Fire HD 10** | 13th Gen (2023) | `KFTUWI` | Fire OS 8 (Android 11, API 30) | 1920 × 1200 | `arm64-v8a` / `armeabi-v7a` |

*(Kiln reads `ro.product.cpu.abilist` over ADB before installing and automatically picks the matching `arm64-v8a` or `armeabi-v7a` build—important because many Fire tablets run a 32-bit userspace on a 64-bit CPU.)*

## Hardware

| Component | Details |
|---|---|
| SoC | MediaTek MT8168 / MT8169A (Fire HD 8) or MT8183 / MT8186A (Fire HD 10); 2–4 GB RAM |
| Android | Fire OS 7 (Android 9, API 28) or Fire OS 8 (Android 11, API 30), unrooted, locked bootloader |
| Display | 8" (1280 × 800) or 10.1" (1920 × 1200) IPS touch LCD |
| Wireless | Dual-band Wi-Fi (802.11ac), Bluetooth 5.0–5.3 LE |
| Audio | Built-in microphone, dual stereo speakers |
| Camera & Sensors | Front and rear cameras (2–5 MP), ambient light sensor, accelerometer |
| Power | USB-C charging, internal battery (Qi wireless charging on Plus models) |

## Install

Amazon Fire Tablets run [Glassworks for Generic Android](../generic-android/README.md) (`dev.glassworks.generic_android`) with no root, no bootloader unlock, and no partition writes:

- **With a computer (WebUSB ADB):** Enable USB debugging (**Settings → Device Options → About Fire Tablet → tap Serial Number 7 times → Developer Options → USB debugging**), connect a USB-C data cable, and open **[kiln.glassworks.dev/amazon-fire-tablet](https://kiln.glassworks.dev/amazon-fire-tablet)** in Chrome or Edge. On Windows, WebUSB requires WinUSB bound to the Fire ADB interface (`VID 0x1949`, e.g. via Zadig).
- **Without a computer (on-device browser):** Open **[kiln.glassworks.dev/amazon-fire-tablet/tablet](https://kiln.glassworks.dev/amazon-fire-tablet/tablet)** directly in Silk Browser to download and install the matching APK.

### What Kiln configures (and reverses on 1-click Undo)

Every Fire OS tweak saves its prior value and verifies read-back before writing, and Undo restores each one cleanly (keeping any newer choice you made and reporting anything unknown or unconfirmed on the Done screen):

1. **Glassworks app & permissions:** Installs the matching `arm64-v8a` or `armeabi-v7a` APK and grants Microphone, Camera, `WRITE_SECURE_SETTINGS`, Show over other apps (`SYSTEM_ALERT_WINDOW`), and Device Admin (`lockNow`).
2. **Launcher (`com.amazon.firelauncher`):** Kiln tries `cmd package set-home-activity` first so it never disables Amazon's launcher unless needed. If Fire OS keeps the stock launcher, Kiln attempts to disable `com.amazon.firelauncher` *only after* Glassworks is verified installed and retries `set-home-activity` (succeeds on Fire OS 7.3.2.1 and earlier, or pre-8.3.1.9). On **Fire OS 7.3.2.2+ and Fire OS 8.3.1.9+**, Amazon protects `com.amazon.firelauncher` from ADB disable; Kiln skips the chooser immediately and leaves it stock without failing. On Undo, Kiln confirms `com.amazon.firelauncher` (or another enabled launcher) is active **before** uninstalling Glassworks so the tablet is never left without a launcher.
3. **Lockscreen ads (`LOCKSCREEN_AD_ENABLED` & `com.amazon.kindle.kso`):** Sets `settings put global LOCKSCREEN_AD_ENABLED 0` (reversibly) and disables `com.amazon.kindle.kso` where Fire OS allows it (skipping gracefully on protected 7.3.2.2+ / 8.3.x builds). Note that Amazon background services or OTA updates may re-enable the global flag on ad-supported units; contacting Amazon support remains the permanent way to remove Special Offers on locked builds.
4. **Screen & screensaver policy:** Sets `screensaver_enabled=0`, and sets `stay_on_while_plugged_in=7` (AC, USB, and Qi wireless docks) only when Device Admin (`lockNow`) was granted so Fire OS deep sleep does not fight Glassworks without breaking screen-off fallback.
5. **OTA updates left alone:** Kiln deliberately does not disable Amazon OTA packages.

### Manual recovery if uninstalled outside Kiln

If you ever uninstall Glassworks directly from Fire OS Settings on an older build where Kiln disabled `com.amazon.firelauncher`, re-run Kiln Undo at `/amazon-fire-tablet` or re-enable the stock launcher over ADB:

```bash
adb shell pm enable com.amazon.firelauncher
```

### Known quirks

- **Fire OS 7.3.2.2+ / 8.3.x Home button:** Because Amazon protects `com.amazon.firelauncher` on recent firmware, pressing the Home button may return to Amazon's stock launcher unless Fire OS accepts `set-home-activity`.
- **No silent self-updates:** Fire OS 7 (Android 9) and Fire OS 8 (Android 11) are below Android 12 (API 31), so Glassworks updates delivered through Home Assistant prompt for a tap on the tablet.
- **Fire OS 8 sleep & swipe screen:** Deep sleep on Fire OS 8 can briefly show a swipe-to-unlock screen even with Screen Lock set to None; keeping the tablet plugged in with `stay_on_while_plugged_in=7` avoids unsolicited OS sleep timeouts.

## Panes

| Pane | Support | Notes |
|---|---|---|
| Assist | Beta | Built-in microphone |
| Timers | Beta | Requires Assist |
| Sendspin | Beta | Dual stereo speakers |
| Video | Beta | Dual stereo speakers and 8"/10.1" IPS display |
| Notifications | Beta | Standard Generic Android support |
| Camera | Beta | Built-in front camera (2–5 MP) |
| Bluetooth proxy | Beta | Bluetooth 5.0–5.3 LE; keyed on ESPHome MAC without root |
| Diagnostics | Beta | Standard Generic Android diagnostics |
| Zigbee / Thread radio | Not supported | No built-in radio |
| Time zone | Not supported | Aqara S1 Plus only |
| Wall base | Not supported | S1 only |
| Relay | Not supported | No built-in relay |

## Research notes

- [hardware.md](research/hardware.md): Phase 0 Fire HD 8 / HD 10 hardware matrix, userspace ABI audit, Fire OS 7.3.2.2+ / 8.3.x ADB lockout boundaries, and real-hardware verification checklist

## Files

- [`design/frame.json`](design/frame.json): Catalog data, credits, and 3D model definition
- [`design/installer.json`](design/installer.json): Kiln USB-debugging and on-device install data
- [`installer/`](installer): Kiln installer recipe (`@glassworks/amazon-fire-tablet-installer`)
