---
topic: hardware
evidence: read
---

# Apolosign Digital Calendar (15.6", 21.5", 27"): Phase 0 pre-hardware research

**Status (2026-12-25): untested.** Pre-hardware reconnaissance from Google Play's official
`supported_devices.csv`, FCC filings (`2ABC5-E0087`, `2ABC5-E0095`), product documentation, and live owner
diagnostics from real Apolosign 21.5" and RK3576 units. No unit has been verified on a Glassworks bench yet.
The family runs Google EDLA-certified Android 15–16 (`arm64-v8a`) on Rockchip RK3576 with 4 GB RAM, 64 GB
storage, no battery, and no custom wall-panel peripherals, making it a strong **`kind: "device"` (beta)**
frame running Glassworks for generic Android without root.

Device: Apolosign Digital Calendar family — 15.6" (`FA1569T`, `FA158AT`, `WF1589T`), 21.5" (`FA2169T`,
`WF2189T`; FCC IDs `2ABC5-E0087`, `2ABC5-E0095`), and 27" (`FA2769T`, `FA2769T4K`). OEM: Shenzhen Electron
Technology Co., Ltd.

## Question

How well does the Apolosign Digital Calendar family fit Glassworks, should it be a rooted `full` frame or an
unrooted `device` frame on `generic-android`, and what exact Android properties identify the calendar models
without matching unrelated RK3576 devices?

## How we got here

Apolosign's Digital Calendars (15.6", 21.5", 27", and 27" 4K) are popular wall-mounted Home Assistant displays
because they use matte anti-glare screens, standard VESA 100 × 100 mm mounts, and corded DC power with **no
internal battery**. Unlike locked-down vendor kiosks, they ship with Google EDLA-certified Android 15–16 and
support standard app installation, Developer Options, and ADB.

Two factors rule out a rooted `full` frame right away:

1. **EDLA & verified boot safety boundary.** Google EDLA certification requires CTS/GTS compliance with
   Android Verified Boot (AVB 2.0) and a locked bootloader. Per [bringup.md](../../../docs/research/bringup.md),
   Glassworks does not bypass locked bootloaders or signed boot, and Apolosign does not publish stock firmware
   recovery images.
2. **No proprietary peripherals needing root.** There is no Zigbee/Thread radio, no mains relay, and no
   proprietary wall base or vendor-locked presence sensor. All usable hardware (touchscreen, ambient light
   sensor, quad microphones, stereo speakers, Wi-Fi 6, Bluetooth 5.4) is exposed through standard Android APIs.

Checking Google's official Play Console `supported_devices.csv` alongside live owner diagnostic logs also
solved runtime device identification (`DeviceFrame.kt`):

- Apolosign sets `ro.product.model = "Apolosign Calendar"` across the 15.6", 21.5", and 27" sizes (and
  `ro.product.manufacturer = "Electron"` in live dumps).
- Each size carries a unique `ro.product.device` codename (`FA1569T`, `FA158AT`, `WF1589T`, `FA2169T`,
  `WF2189T`, `FA2769T`, `FA2769T4K`) that has **zero collisions** with any other brand in Google Play's
  certified device catalog.
- Other Apolosign products have different hardware and stay excluded: the 32" commercial signage panel
  (`WF3289T`) includes an 8 MP camera and Ethernet/HDMI, while `PackGo` / `StandMe` portable TVs include
  cameras and internal batteries.

## What the sources say

| Fact | Value | Source | Confidence |
|---|---|---|---|
| OEM & FCC IDs | Shenzhen Electron Technology Co., Ltd.; 21.5" filings `2ABC5-E0087` (Apr 2025) and `2ABC5-E0095` (Jun 2025) | FCC filings (`fccid.io`, `device.report`) | read |
| Certified device/model pairs | 15.6": `FA1569T` (`Apolosign Calendar` / `FA1569T`), `FA158AT` (`FA158AT`), `WF1589T` (`WF1589T`); 21.5": `FA2169T` (`Apolosign Calendar`), `WF2189T` (`Apolosign Calendar` / `WF2189T`); 27": `FA2769T` (`Apolosign Calendar`), `FA2769T4K` (`Apolosign Calendar`) | Google Play `supported_devices.csv` (checked 2026-12-25) | read |
| Live manufacturer & model | `Build.MANUFACTURER` = `Electron`, `Build.MODEL` = `Apolosign Calendar` (`Electron Apolosign Calendar`) | Live 21.5" logs (`msp1974/ViewAssist_Companion_App#335`, `jxlarrea/kiosk-satellite#462`) | read |
| SoC, RAM, storage | Rockchip **RK3576** (4× Cortex-A72 + 4× Cortex-A53), **4 GB RAM**, **64 GB storage** | Product specs; live logs | read |
| Android & ABI | **Android 15–16** (live 21.5" units on Android 16 / SDK 36), `arm64-v8a` (`aarch64`), Google EDLA-certified | Live 21.5" logs (`#335`, `#462`) | read |
| Displays | 15.6" / 21.5" / 27": **1920 × 1080**; 27" 4K: **3840 × 2160**; 10-point capacitive touch, anti-glare matte LCD, ~300 nits | Product specs & manuals | read |
| Dimensions (21.5") | ~548 × 339 × 35 mm (21.56" × 13.35" × 1.39"), ~3.7 kg, VESA 100 × 100 mm | Product specs | read |
| Battery | **None** (corded DC-in); Android platform reports no battery present | Live 21.5" log (`#462`) | read |
| Camera | **None** (`dumpsys media.camera`: `Number of camera devices: 0`, `has_front_camera: false`); marketed "privacy cover" is a software swipe-to-photo cover | Live 21.5" log (`#335`); specs | read |
| Sensors | **Ambient light sensor** confirmed streaming (`160 lx`, brightness scale `10..255`); G-sensor auto-rotate; no proximity/ToF/mmWave sensor; thermal zones unreadable to unprivileged apps (`[unlisted]`) | Live 21.5" log (`#462`); specs | read |
| Wireless & Audio | Wi-Fi 6 (802.11ax), Bluetooth 5.4, quad microphone array, dual 3 W speakers | Product specs | read |
| RK3576 mic HAL quirk | Vendor audio HAL (`/vendor/lib64/hw/audio.primary.rk30board.so` + `/vendor/etc/rkaudio_effect_preprocess.json`) runs Rockchip ANR + downward expander on all built-in mic sources, zeroing quiet audio (< ~−50 dBFS) and limiting built-in mic wake-word range to ~1 m in quiet rooms; USB mics bypass via `audio.usb.default.so` | Live RK3576 Apolosign adb diagnosis (`jxlarrea/kiosk-satellite#1110`) | read |
| Vendor screensaver overlay | `com.elclcd.screensaver` draws a full-screen `APPLICATION_OVERLAY` clock/agenda over Android dreams unless its Calendar Widget setting is set to `None`; Kiln's USB installer reversibly sets `settings put secure screensaver_enabled 0` and `appops set com.elclcd.screensaver SYSTEM_ALERT_WINDOW deny` (restored on Undo) | Owner setup findings (`iT3E/tnwks-ops#1539`, `docs/apps/immichframe.md`) | read |
| Android 16 `adb install` restriction | On a 27" 4K (`2160 × 3840`) Apolosign running Android 16, `adb install` of a third-party APK failed with `INSTALL_FAILED_USER_RESTRICTED` despite no Android user restriction being set; on-device APK install (`/apolosign-calendar/tablet`) or Google Play is the fallback | Owner setup findings (`iT3E/tnwks-ops`, `docs/apps/immichframe.md`) | read |
| Ports & buttons | DC-in, USB-C (ADB/data — some community reports note finicky USB-C ADB authorization, falling back to Wi-Fi ADB or on-device APK install), USB-A on select revisions; Power, Vol+, Vol− (`Vol+` on boot enters Android recovery) | Manuals; community reports | read |

## Result

- **Frame kind:** `device` (`status: "beta"`, `unverified: true` until bench-verified), running
  `dev.glassworks.generic_android` (`arm64-v8a`) with no root or OS modification.
- **Runtime identity:** `DeviceFrame.APOLOSIGN_CALENDAR` in `core/.../DeviceFrame.kt` matches the seven
  unique `ro.product.device` codenames above, sets `mayHaveBattery = false` and `mayAutoRotate = true`, and
  presents the panel cleanly as **Apolosign Digital Calendar** in Home Assistant instead of
  `Electron Apolosign Calendar`.
- **Kiln install:** `/apolosign-calendar` runs on Kiln's shared `usb` engine (`UsbRoutes`), offering both
  USB debugging install (which reversibly disables Android's screensaver and revokes
  `com.elclcd.screensaver`'s overlay permission, restoring both on Undo) and direct on-device APK download
  at `/apolosign-calendar/tablet`.

## Day-1 verification checklist (read-only first)

Once a real unit is on the bench:

1. **USB-C ADB check:** Connect with a USB-A to USB-C data cable, record VID/PID and USB product string,
   confirm whether Kiln `/apolosign-calendar` completes over WebUSB ADB or requires on-device install.
2. **Confirm `getprop`:** Verify `ro.product.manufacturer`, `ro.product.brand`, `ro.product.device`,
   `ro.product.model`, `ro.build.version.release`, `ro.build.version.sdk`, `ro.product.cpu.abilist`,
   `ro.boot.verifiedbootstate`, and `ro.boot.flash.locked`.
3. **Confirm features & sensors:** Run `pm list features`, `dumpsys media.camera`, and `dumpsys sensorservice`
   to verify `FEATURE_CAMERA_ANY` is absent (or properly gated), ambient light sensor readings, and auto-rotate.
4. **Sleep, backlight & launcher check:** Verify Device Admin `lockNow` cleanly turns off the backlight and
   wakes via touch / power button / ESPHome without display artifacts, confirm Glassworks persists as `HOME`
   across reboots, and check whether `com.elclcd.screensaver` interferes with Glassworks.
5. **Audio & panes:** Test Assist wake word at 1 m and 3 m (check whether the RK3576 HAL noise gate affects
   Glassworks' microWakeWord), Sendspin playback, BLE proxy, silent self-updates (`REQUEST_INSTALL_PACKAGES`
   on Android 15/16), and Clarity benchmarks (Web + Vitro).
6. **Promote:** Drop `unverified: true`, update status/pane notes with measured results, and record bench
   evidence here.

## Open questions

- Does USB-C WebUSB ADB authorize cleanly with a USB-A to USB-C cable on current Android 15/16 firmware, and
  does `pm install` over ADB succeed or return `INSTALL_FAILED_USER_RESTRICTED` (requiring on-device browser
  download at `/apolosign-calendar/tablet` or Google Play)?
- Does `SleepMode.LOCK` (Device Admin `lockNow`) cleanly turn off the backlight and wake reliably, or does
  any batch need `SleepMode.BACKLIGHT_OFF`?
- Does `com.elclcd.screensaver` or the vendor dual-mode calendar launcher ever reassert itself over
  Glassworks as default `HOME`?
- How does Glassworks' microWakeWord perform on the quad-mic array at room distance given the RK3576 HAL
  noise gate reported in `jxlarrea/kiosk-satellite#1110`?

## Sources

- Google Play Supported Devices catalog (`https://storage.googleapis.com/play_public/supported_devices.csv`,
  read 2026-12-25)
- `msp1974/ViewAssist_Companion_App` [issue #335](https://github.com/msp1974/ViewAssist_Companion_App/issues/335)
  (live Apolosign 21.5" Android 16 `Electron Apolosign Calendar` camera/SDK logs)
- `jxlarrea/kiosk-satellite` [issue #462](https://github.com/jxlarrea/kiosk-satellite/issues/462)
  (live Apolosign 21.5" Android 16 sensor, brightness, battery, and thermal logs)
- `jxlarrea/kiosk-satellite` [issue #1110](https://github.com/jxlarrea/kiosk-satellite/issues/1110)
  (RK3576 Apolosign vendor audio HAL denoiser/expander diagnosis)
- `iT3E/tnwks-ops` [issue #1539](https://github.com/iT3E/tnwks-ops/issues/1539)
  (`com.elclcd.screensaver` `APPLICATION_OVERLAY` finding)
