---
topic: hardware
evidence: read
---

# Amazon Fire Tablets (Fire HD 8 & Fire HD 10): Phase 0 pre-hardware research

**Status (2026-12-29): untested.** Pre-hardware reconnaissance from Amazon Developer device specifications,
public Fire OS ADB documentation, Fire Toolbox / XDA-Developers community research, Fire-Tools, Home Assistant
community reports, and AOSP source reading. No Fire tablet has been verified on a Glassworks bench yet.
Fire HD 8 (10th and 12th gen) and Fire HD 10 (9th, 11th, and 13th gen) run Fire OS 7 (Android 9, API 28) or
Fire OS 8 (Android 11, API 30) on MediaTek SoCs with locked bootloaders, making them a strong unrooted
**`kind: "device"` (`beta`, `unverified: true`)** frame running Glassworks for generic Android over
WebUSB ADB with reversible Fire OS tweaks and 1-click Undo.

Device: Amazon Fire HD 8 — 10th Gen 2020 (`KFONWI`, codename `onyx`), 12th Gen 2022 (`KFRAWI` / `KFRAPWI`,
codename `raspite`), 12th Gen 2024 refresh (`KFRAPWI` / `KFRASWI`, codename `raspite`); Amazon Fire HD 10 —
9th Gen 2019 (`KFMAWI`, codename `maverick`), 11th Gen 2021 (`KFTRWI` / `KFTRPWI`, codename `trona`),
13th Gen 2023 (`KFTUWI`, codename `tungsten`). Tools: public docs, Fire Toolbox / XDA notes, AOSP source.
Starting state: stock unrooted Fire OS 7 or Fire OS 8 with locked bootloader, Amazon apps, and (on subsidized
units) Special Offers lockscreen ads.

## Question

What are the exact hardware, ABI, and Fire OS ADB boundaries across modern Fire HD 8 and Fire HD 10 tablets,
what can a zero-boot-unlock Kiln WebUSB ADB flow safely configure and cleanly reverse in 1-click Undo, and
what stays stock or falls back honestly on locked-down Fire OS 7.3.2.2+ and Fire OS 8.3.x builds?

## How we got here

Amazon Fire HD 8 and Fire HD 10 tablets ($35–$50 used or on sale) are the single most common budget Home
Assistant wall panel hardware in the US, UK, and EU. Today, owners typically have to piece together Fire
Toolbox on Windows, Fully Kiosk Browser, ad-suppression workarounds, and manual Android settings tweaks.

Three constraints shaped our design right away:

1. **Locked bootloader & no root.** Modern Fire HD 8 and Fire HD 10 tablets ship with locked bootloaders and
   verified boot; we do not ship exploits, unlock bootloaders, or rely on "System User" loopholes. Every
   modification must stay strictly within standard unprivileged ADB shell (`uid 2000`) and be reversible.
2. **Mixed 32-bit and 64-bit userspace across identical-looking 64-bit SoCs.** Several Fire HD 8 and Fire HD
   10 generations run 64-bit MediaTek ARMv8 CPUs paired with a **32-bit (`armeabi-v7a`) userspace** to save RAM
   on 2–3 GB devices. Hardcoding `arm64-v8a` would fail on Fire HD 8 (2020), Fire HD 10 (2019), Fire HD 10
   (2021), and 2 GB Fire OS 8 builds. Listing both `["arm64-v8a", "armeabi-v7a"]` in `frame.json` lets Kiln
   read `ro.product.cpu.abilist` over ADB before writing anything and download the exact matching APK.
3. **Fire OS 7.3.2.2+ and Fire OS 8.3.1.9+ protected package lockouts.** Starting in Fire OS 7.3.2.2 (for 9th,
   10th, and 11th gen tablets) and Fire OS 8.3.1.9+ (for 12th and 13th gen tablets), Amazon marked core
   packages—specifically `com.amazon.firelauncher`, `com.amazon.kindle.kso`, and OTA updaters—as protected
   system packages. Standard ADB `pm disable-user --user 0` and `pm uninstall --user 0` fail with
   `SecurityException: Cannot disable a protected package` (or `DELETE_FAILED_INTERNAL_ERROR`). Rather than
   failing the install or bundling fragile Accessibility/Automate hacks, Kiln probes each capability cleanly,
   applies what Fire OS permits with read-back verification, and leaves protected packages untouched with an
   honest report.

### Deliberate dead ends & non-goals

- **OTA updater blocking (`com.amazon.device.software.ota`, `com.amazon.device.software.ota.override`,
  `com.amazon.settings.systemupdates`, `com.amazon.kindle.otter.oobe.forced.ota`):** Dead end / explicit
  non-goal. On Fire OS 7.3.2.2+ and Fire OS 8.3.1.9+, these packages are system-protected and reject
  `pm disable-user` over ADB. Even on older builds where they can be disabled, blocking OS security updates
  conflicts with keeping tablets maintainable and safe. Kiln leaves Amazon OTA packages untouched.
- **`dpm set-device-owner`:** Dead end for a general guided installer. Android rejects `dpm set-device-owner`
  whenever any user account (including an Amazon account) is signed in or the device is already provisioned,
  requiring a factory reset plus offline setup. Standard `dpm set-active-admin` (for `lockNow()` screen sleep)
  works without wiping the tablet and is cleanly removable via Glassworks' `remove_admin` intent on Undo.
- **Accessibility / Automate / LauncherHijack / "System User" exploits:** Rejected. Installing third-party
  automation apps or exploiting Fire OS privilege boundaries violates Glassworks' simplicity, safety, and
  reversibility principles. Where `com.amazon.firelauncher` is protected, Kiln leaves it enabled and reports
  the stock-launcher boundary honestly.
- **Silent self-updates (`REQUEST_INSTALL_PACKAGES`):** Fire OS 7 (API 28) and Fire OS 8 (API 30) are both
  below Android 12 (API 31), which introduced `UPDATE_PACKAGES_WITHOUT_USER_ACTION`. Without Device Owner,
  updates from Home Assistant prompt for a tap on the tablet.

## What we tried

No physical Fire tablet has been probed on a Glassworks bench yet. All findings below are synthesized from
public documentation and community research (`evidence: read`, untested on our bench).

1. **Amazon Developer Fire Tablet specifications & model mapping** (2026-12-29, read)
   Cross-checked Amazon's `ft-identify-tablet-devices` and `ft-device-specifications-firehd-models` tables
   against XDA and community `getprop` reports for Fire HD 8 (10th/12th gen) and Fire HD 10 (9th/11th/13th gen).
   Confirmed `ro.product.model` codes, codenames, SoCs, Fire OS / API levels, and 32-bit vs 64-bit userspace
   split.

2. **Fire OS 7.3.2.2+ and Fire OS 8.3.x protected package boundaries** (2026-12-29, read)
   Reviewed Fire Toolbox (XDA thread `3889604` by Datastream33) and `mrhaydendp/fire-tools` documentation and
   community reports covering:
   - `pm disable-user --user 0 com.amazon.firelauncher` and `cmd package set-home-activity`
   - `pm disable-user --user 0 com.amazon.kindle.kso` vs `settings put global LOCKSCREEN_AD_ENABLED 0`
   - OTA packages (`com.amazon.device.software.ota`, `com.amazon.device.software.ota.override`,
     `com.amazon.settings.systemupdates`, `com.amazon.kindle.otter.oobe.forced.ota`)

3. **Fire OS USB debugging, WebUSB VID/driver, permissions & screen wake research** (2026-12-29, read)
   Reviewed Amazon's ADB connection docs, Home Assistant / Fully Kiosk Fire OS 8 community threads, and AOSP
   `SettingsService` / `PackageManagerShellCommand` behavior:
   - USB VID `0x1949` (Amazon Lab126); Windows users may need Amazon's Kindle Fire USB driver or WinUSB bound
     via Zadig for WebUSB access in Chrome/Edge; macOS and Linux generally work without extra drivers (Linux
     needs a `udev` rule for `ATTR{idVendor}=="1949"`).
   - `pm grant <pkg> android.permission.RECORD_AUDIO`, `CAMERA`, `WRITE_SECURE_SETTINGS` and
     `appops set <pkg> SYSTEM_ALERT_WINDOW allow` + `dpm set-active-admin` work over standard ADB on Fire OS 7
     and Fire OS 8.
   - Letting Fire OS 8 enter deep sleep can surface a swipe-to-unlock lockscreen even when Screen Lock is set
     to None; setting `settings put global stay_on_while_plugged_in 7` (AC + USB + Wireless charging, covering
     Fire HD 8 Plus / HD 10 Plus Qi docks) and `settings put secure screensaver_enabled 0` prevents Fire OS
     idle sleep and screensavers from fighting Glassworks' own screen policy.

## Result

### Target models, Fire OS versions, and userspace ABIs

| Model | Gen & Year | `ro.product.model` | Codename | SoC | RAM | Screen | Fire OS (Android / API) | Userspace ABI (`ro.product.cpu.abilist`) | Confidence |
|---|---|---|---|---|---|---|---|---|---|
| Fire HD 8 / HD 8 Plus | 10th Gen (2020) | `KFONWI` | `onyx` | MT8168 (4× A53) | 2 / 3 GB | 1280 × 800 | Fire OS 7 (Android 9, API 28) | `armeabi-v7a` (32-bit userspace on 64-bit CPU) | read |
| Fire HD 8 | 12th Gen (2022) | `KFRAWI` | `raspite` | MT8169A (6× A55) | 2 GB | 1280 × 800 | Fire OS 8 (Android 11, API 30) | `armeabi-v7a` reported on 2 GB builds; Amazon specs list 32/64-bit | read |
| Fire HD 8 Plus / HD 8 (3 GB) | 12th Gen (2022 / 2024) | `KFRAPWI` | `raspite` | MT8169A (6× A55) | 3 GB | 1280 × 800 | Fire OS 8 (Android 11, API 30) | `arm64-v8a`, `armeabi-v7a` | read |
| Fire HD 8 (4 GB) | 12th Gen (2024) | `KFRASWI` | `raspite` | MT8169A (6× A55) | 4 GB | 1280 × 800 | Fire OS 8 (Android 11, API 30) | `arm64-v8a`, `armeabi-v7a` | read |
| Fire HD 10 | 9th Gen (2019) | `KFMAWI` | `maverick` | MT8183 (4× A73 + 4× A53) | 2 GB | 1920 × 1200 | Fire OS 7 (Android 9, API 28) | `armeabi-v7a` (32-bit userspace on 64-bit CPU) | read |
| Fire HD 10 / HD 10 Plus | 11th Gen (2021) | `KFTRWI` / `KFTRPWI` | `trona` | MT8183 (4× A73 + 4× A53) | 3 / 4 GB | 1920 × 1200 | Fire OS 7 (Android 9, API 28) | `armeabi-v7a` reported on Fire OS 7 (`KFTRWI`); check live `abilist` | read |
| Fire HD 10 | 13th Gen (2023) | `KFTUWI` | `tungsten` | MT8186A (2× A76 + 6× A55) | 3 GB | 1920 × 1200 | Fire OS 8 (Android 11, API 30) | `arm64-v8a`, `armeabi-v7a` | read |

*(Other Fire tablets such as Fire 7 (`KFQUWI`) or Fire Max 11 (`KFSNWI`) are outside this frame's model table for now and install through [Generic Android](../../generic-android/README.md).)*

### Fire OS ADB boundary matrix

| Capability / Target | Fire OS ≤ 7.3.2.1 & early 8.3 (< 8.3.1.9) | Fire OS 7.3.2.2+ & 8.3.1.9+ | Kiln action | Undo action | Confidence |
|---|---|---|---|---|---|
| Glassworks APK (`generic-android`, minSdk 26) | `pm install -r -g` (ABI matched via `abilist`) | Same | Install & verify `dumpsys package` | Drop Device Admin + `pm uninstall` | read |
| Runtime & special grants (`RECORD_AUDIO`, `CAMERA`, `WRITE_SECURE_SETTINGS`, `SYSTEM_ALERT_WINDOW`, `dpm set-active-admin`) | Supported over ADB | Supported over ADB | Grant & read back each permission | Revoked automatically on uninstall (admin dropped first) | read |
| Home launcher (`com.amazon.firelauncher`) | `pm disable-user --user 0` allowed after Glassworks is installed; `cmd package set-home-activity` succeeds | Protected (`SecurityException: Cannot disable a protected package`); `set-home-activity` may not override Home button | Save `glassworks_prev_firelauncher_state=enabled` (verified read-back) → try disable ONLY after Glassworks is installed; if protected, clean up saved key and keep stock launcher enabled | **BEFORE uninstalling Glassworks:** if disabled by Kiln, run `pm enable com.amazon.firelauncher` and verify enabled; abort uninstall if re-enable cannot be confirmed | read / untested |
| Lockscreen ads flag (`settings global LOCKSCREEN_AD_ENABLED`) | Supported | Supported (note: Fire OS background services or OTAs may reset it) | Save prior value (`0`, `1`, `unset`) to `glassworks_prev_lockscreen_ad_enabled` (verified read-back) → set `0` & read back | Restore exact prior value (or `delete` if `unset`) when current still reads `0`, verify read-back, delete saved key | read / untested |
| Kindle Special Offers (`com.amazon.kindle.kso`) | `pm disable-user --user 0` allowed | Protected (`SecurityException`) | Save `glassworks_prev_kso_state=enabled` (verified read-back) → try disable; if protected, clean up saved key and leave untouched | If disabled by Kiln, run `pm enable com.amazon.kindle.kso`, verify enabled, delete saved key | read / untested |
| System screensaver (`settings secure screensaver_enabled`) | Supported | Supported | Save prior value (`0`, `1`, `unset`) to `glassworks_prev_screensaver_enabled` (verified read-back) → set `0` & read back | Restore exact prior value (or `delete` if `unset`) when current still reads `0`, verify read-back, delete saved key | read / untested |
| Keep awake on power (`settings global stay_on_while_plugged_in`) | Supported | Supported | Save prior value (`0`–`7`, `unset`) to `glassworks_prev_stay_on_while_plugged_in` (verified read-back) → set `7` (AC + USB + Wireless) & read back | Restore exact prior value (or `delete` if `unset`) when current still reads `7`, verify read-back, delete saved key | read / untested |
| OTA updaters (`com.amazon.device.software.ota`, etc.) | Technically disableable | Protected (`SecurityException`) | **Not touched** (deliberate non-goal) | N/A | read |

### USB debugging & host driver notes

- **Enable USB debugging on Fire OS 7 & 8:**
  1. Open **Settings → Device Options → About Fire Tablet**.
  2. Tap **Serial Number** seven times until Developer Options unlocks.
  3. Go back to **Settings → Device Options → Developer Options**, turn on **Developer Options**, and turn on **USB debugging**.
- **USB Vendor ID:** `0x1949` (Amazon Lab126).
- **Host drivers for WebUSB:**
  - **macOS:** Works out of the box in Chrome/Edge (ensure no local `adb` daemon holds the interface: `adb kill-server`).
  - **Linux:** Add a `udev` rule granting user access to `SUBSYSTEM=="usb", ATTR{idVendor}=="1949", MODE="0666", GROUP="plugdev"` and stop any local `adb` server.
  - **Windows:** Chrome/Edge WebUSB requires the **WinUSB** driver bound to the Fire tablet's ADB interface (`VID_1949`). If Windows binds a legacy driver or shows an unknown device, bind WinUSB with [Zadig](https://zadig.akeo.ie/) (Options → List All Devices → select the Fire ADB interface matching `1949` → WinUSB), or use the on-device browser download at `/amazon-fire-tablet/tablet`.

## How to reproduce

All Kiln steps run over standard WebUSB ADB with **zero bootloader unlock and zero partition writes**:

- **Read-only planning:** `getprop` (`ro.build.version.sdk`, `ro.build.version.release`, `ro.product.cpu.abilist`,
  `ro.product.manufacturer`, `ro.product.model`, `ro.hardware`, `ro.build.fingerprint`), `dumpsys package`.
- **Writes to Android user/settings storage only:**
  1. Installs `dev.glassworks.generic_android` matching the tablet's live `ro.product.cpu.abilist`.
  2. Grants `RECORD_AUDIO`, `CAMERA`, `WRITE_SECURE_SETTINGS`, `SYSTEM_ALERT_WINDOW`, and `dpm set-active-admin`.
  3. Starts Glassworks, attempts reversible `com.amazon.firelauncher` disable (only if unprotected) before
     `cmd package set-home-activity`.
  4. Reversibly saves and updates `screensaver_enabled=0`, `stay_on_while_plugged_in=7`,
     `LOCKSCREEN_AD_ENABLED=0`, and (if unprotected) disables `com.amazon.kindle.kso`.
- **How to undo:** Run Kiln's **Undo** flow on `/amazon-fire-tablet`. Kiln re-enables and verifies
  `com.amazon.firelauncher` *before* uninstalling Glassworks (refusing to uninstall if the stock launcher
  remains disabled), drops Device Admin, uninstalls Glassworks, re-enables `com.amazon.kindle.kso` if Kiln
  disabled it, and restores every saved setting back to its exact pre-install value (including deleting keys
  that were originally unset) only when it still reads Kiln's value.

## Recovery and handback

Untested on real hardware so far. Before promoting this frame to `stable` or removing `unverified: true`,
complete the full real-hardware verification checklist below on at least one Fire OS 7 unit (e.g., Fire HD 8
2020 `KFONWI` or Fire HD 10 2021 `KFTRWI`) and one Fire OS 8 unit (e.g., Fire HD 8 2022/2024 `KFRAWI`/`KFRAPWI`
or Fire HD 10 2023 `KFTUWI`):

### Real-hardware verification checklist (read-only first)

1. **WebUSB & driver check:** Connect over USB-C in Chrome/Edge on macOS, Linux, and Windows (record VID/PID,
   USB product string, and whether Windows needed WinUSB via Zadig). Confirm `Allow USB debugging` prompt and
   connection without `adb` CLI.
2. **Capture read-only `getprop` baseline:** Record redacted `ro.product.manufacturer`, `ro.product.model`,
   `ro.product.device`, `ro.build.version.release`, `ro.build.version.sdk`, `ro.build.version.fireos` (or
   build display/incremental version), `ro.product.cpu.abilist`, and `ro.hardware`. Verify whether `KFTRWI`
   and `KFRAWI` report 32-bit-only `armeabi-v7a` or 64-bit `arm64-v8a` on live firmware.
3. **Baseline settings & packages (before install):** Capture exact output of:
   - `settings get secure screensaver_enabled`
   - `settings get global stay_on_while_plugged_in`
   - `settings get global LOCKSCREEN_AD_ENABLED`
   - `pm list packages -e com.amazon.firelauncher` and `pm list packages -d com.amazon.firelauncher`
   - `pm list packages -e com.amazon.kindle.kso` and `pm list packages -d com.amazon.kindle.kso`
   - `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME`
4. **Full Kiln install & permission read-back:** Run `/amazon-fire-tablet` install; verify ABI selection, APK
   install, and read-back for `RECORD_AUDIO`, `CAMERA`, `WRITE_SECURE_SETTINGS`, `SYSTEM_ALERT_WINDOW`, and
   `dpm set-active-admin`. Record exact Fire OS response to `pm disable-user --user 0 com.amazon.firelauncher`,
   `cmd package set-home-activity`, `pm disable-user --user 0 com.amazon.kindle.kso`, and
   `settings put global LOCKSCREEN_AD_ENABLED 0` on both pre-lockdown and post-lockdown builds.
5. **Screen wake, lockscreen & reboot check:** Test pressing Home, rebooting the tablet, idle sleep via
   Device Admin `lockNow()`, wake via touch / power button / ESPHome screen switch, and whether Fire OS 8
   shows a swipe-to-unlock screen or lockscreen ads after 10+ minutes idle or across a reboot.
6. **Panes & hardware check:** Verify ambient light sensor brightness, front camera pane (including orientation
   in landscape), built-in microphone for Assist wake word, dual speakers for Sendspin, BLE proxy, and
   Clarity benchmarks (Web + Vitro) on 2 GB and 3 GB RAM units.
7. **1-click Undo & full handback verification:** Run Kiln Undo; verify `com.amazon.firelauncher` is confirmed
   enabled *before* `pm uninstall`, Glassworks and Device Admin are removed, `com.amazon.kindle.kso` is
   re-enabled (if disabled), all `glassworks_prev_*` keys are deleted, and every setting matches step 3's
   baseline. Reboot once more and confirm stock Fire OS home screen, normal touch/buttons, and lockscreen
   behave identically to starting state.
8. **Promote:** Record redacted bench logs here, flip `evidence: verified`, update `status` and drop
   `unverified: true` in `design/frame.json`.

## Open questions

- Does `KFTRWI` (Fire HD 10 2021) or `KFRAWI` (Fire HD 8 2022, 2 GB) report 32-bit-only `armeabi-v7a` or
  `arm64-v8a` in `ro.product.cpu.abilist` on current Fire OS 7.3.x / 8.3.x OTA builds?
- On Fire OS 7.3.2.2+ and Fire OS 8.3.x where `com.amazon.firelauncher` is protected, does
  `cmd package set-home-activity` still return success or fail, and does pressing Home return to Fire Launcher
  immediately?
- How long does `settings put global LOCKSCREEN_AD_ENABLED 0` persist on current Fire OS 7.3.x and 8.3.x
  before Amazon's background services or a reboot reset it?
- On Fire OS 8, does `SleepMode.LOCK` (`lockNow()`) wake cleanly back into Glassworks without a swipe-to-unlock
  screen when Screen Lock is set to None, or does Fire OS 8 require `locksettings set-disabled true` or
  keeping the screen dimmed?
- Does `pm list packages -e <pkg>` / `pm list packages -d <pkg>` behave identically on Fire OS 7 (API 28) and
  Fire OS 8 (API 30) for `com.amazon.firelauncher` and `com.amazon.kindle.kso`?

## Sources

- Amazon Developer Documentation: [Identify Fire Tablet Devices](https://developer.amazon.com/docs/device-specs/ft-identify-tablet-devices.html)
- Amazon Developer Documentation: [Fire Tablet Device Specifications — Fire HD Models](https://developer.amazon.com/docs/fire-tablets/ft-device-specifications-firehd-models.html)
- Amazon Developer Documentation: [Connect to Fire Tablet through ADB](https://developer.amazon.com/docs/fire-tablets/connecting-adb-to-device.html)
- Datastream33 (XDA-Developers): [Fire Toolbox](https://xdaforums.com/t/windows-linux-tool-fire-toolbox-v36-1.3889604/) (Fire OS 7.3.2.2+ and 8.3.x protected package boundaries, `com.amazon.firelauncher`, `com.amazon.kindle.kso`, `LOCKSCREEN_AD_ENABLED`, and OTA package behavior)
- mrhaydendp: [Fire-Tools](https://github.com/mrhaydendp/fire-tools) (cross-platform open-source Fire OS ADB package and debloat reference)
- Home Assistant Community & Fully Kiosk Fire OS 8 setup reports (screen wake, `stay_on_while_plugged_in`, `locksettings`, and Show Mode notes)
