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
| Vendor screensaver overlay | `com.elclcd.screensaver` draws a full-screen `APPLICATION_OVERLAY` clock/agenda over Android dreams unless its Calendar Widget setting is set to `None` (`read`). Kiln's USB installer saves `screensaver_enabled` (including `unset` when `settings get` prints `null`) to `glassworks_prev_screensaver_enabled` and `com.elclcd.screensaver`'s package-level `SYSTEM_ALERT_WINDOW` mode to `glassworks_prev_screensaver_overlay`, verifies read-back before changing each setting, and on Undo writes a setting only when it still reads our "off" value and a valid copy is saved—keeping any newer owner choice (and removing the saved copy), changing nothing on unrecognized output, and deleting a saved copy only after read-back confirms the restore (`untested` on real Apolosign hardware). | Owner setup findings (`iT3E/tnwks-ops#1539`, `docs/apps/immichframe.md`); AOSP `AppOpsService.java`, `AppOpsManager.java`, `SettingsService.java` (`android-15.0.0_r32`, `android-16.0.0_r2`) | read / untested |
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
  USB debugging install and direct on-device APK download at `/apolosign-calendar/tablet`. During USB
  install, Kiln attempts to suppress Android's screensaver (`screensaver_enabled=0`) and
  `com.elclcd.screensaver`'s `SYSTEM_ALERT_WINDOW` app-op (`deny`), but only after reading, recognizing,
  saving (`glassworks_prev_screensaver_enabled` / `glassworks_prev_screensaver_overlay`), and reading back
  each prior value. On Undo, Kiln writes a setting only when it reads our "off" (`0` / `deny`) and has a
  valid saved value, confirms read-back, and then removes the saved copy; if the owner already changed a
  setting away from our "off", Undo keeps the owner's newer choice and removes the copy, and any
  unrecognized answer changes nothing (leaving unknown or unconfirmed cases untouched and telling the owner
  on the Done screen).
  Per AOSP `AppOpsService.java` (`android-15.0.0_r32` lines 5776–5873; `android-16.0.0_r2` lines 5867–5964)
  and `AppOpsManager.java` (`MODE_NAMES`: `allow`, `ignore`, `deny`, `default`, `foreground`), `appops get`
  prints either `No operations.` + `Default mode: <mode>`, a package-mode `SYSTEM_ALERT_WINDOW: <mode>` line
  (optionally followed by `; time=…`, `; rejectTime=…`, `; duration=…`, or ` (running)`), or a `Uid mode:`
  line that overrides package mode (`read`). Kiln leaves the overlay permission alone whenever `appops get`
  reports `Uid mode:`, bare `No operations.` without a `Default mode:` line, or any unrecognized output,
  because package-mode `appops set` cannot safely change or restore a UID-level override or unknown state.
  **Untested:** nobody has tried this screensaver save/restore flow on a real Apolosign calendar yet; all
  behavior so far is verified only against AOSP source reading and simulated tests.

## Day-1 verification checklist (read-only first)

Once a real unit is on the bench:

1. **USB-C ADB check:** Connect with a USB-A to USB-C data cable, record VID/PID and USB product string,
   confirm whether Kiln `/apolosign-calendar` completes over WebUSB ADB or requires on-device install.
2. **Confirm `getprop`:** Verify `ro.product.manufacturer`, `ro.product.brand`, `ro.product.device`,
   `ro.product.model`, `ro.build.version.release`, `ro.build.version.sdk`, `ro.product.cpu.abilist`,
   `ro.boot.verifiedbootstate`, and `ro.boot.flash.locked`.
3. **Confirm features & sensors:** Run `pm list features`, `dumpsys media.camera`, and `dumpsys sensorservice`
   to verify `FEATURE_CAMERA_ANY` is absent (or properly gated), ambient light sensor readings, and auto-rotate.
4. **Sleep, backlight, screensaver & launcher check:** Verify Device Admin `lockNow` cleanly turns off the
   backlight and wakes via touch / power button / ESPHome without display artifacts, confirm Glassworks
   persists as `HOME` across reboots, capture exact `settings get secure screensaver_enabled` and
   `appops get com.elclcd.screensaver SYSTEM_ALERT_WINDOW` output before install, after install, and after
   Undo, and check whether `com.elclcd.screensaver` interferes with Glassworks.
   If `appops get` answers with a `Uid mode:` line, Kiln leaves the overlay on, so Apolosign's clock could
   still cover the dashboard after an install: note whether it does.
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
- AOSP `frameworks/base/services/core/java/com/android/server/appop/AppOpsService.java`
  (`android-15.0.0_r32` lines 5776–5873, `android-16.0.0_r2` lines 5867–5964, `Shell` `get`/`set` output and
  `Uid mode:` override behavior)
- AOSP `frameworks/base/core/java/android/app/AppOpsManager.java`
  (`android-16.0.0_r2`, `MODE_NAMES`, `modeToName`, `OP_SYSTEM_ALERT_WINDOW`)
- AOSP `frameworks/base/packages/SettingsProvider/src/com/android/providers/settings/SettingsService.java`
  (`android-16.0.0_r2`, `settings get` printing `null` for unset keys and `settings delete`)
