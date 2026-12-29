---
topic: hardware
evidence: untested
---

# Meta Portal tabletop family: hardware identity, ADB quirks, and unrooted bring-up

**Status (2026-12-29): untested on Glassworks hardware.** Kiln installer, model guard, Android `DeviceFrame`, and simulation tests are built; real-device verification across install, restart, and all three undo paths is still required before leaving draft/beta.

Devices: corded tabletop Meta / Facebook Portal family — Portal Mini 8" (`atlas`), Portal 10" 2nd gen (`omni`, WD50JM), Portal 10" 1st gen (`aloha`), Portal+ 14" 2nd gen (`cipher`), and Portal+ 15.6" 1st gen (`ohana`). Excluded: Portal Go (`terry`, battery-powered) and Portal TV (`ripley`, HDMI TV box without touchscreen).

## Question

Can discontinued corded Meta Portal smart displays run Glassworks for generic Android over Meta's official USB-C ADB toggle with no root, no package disabling, and a dependable way back to stock even when ADB turns off after a reboot?

## How we got here

Meta exposed **Settings → Debug → ADB Enabled** on discontinued Portal firmware, letting owners sideload Android apps over USB-C without unlocking the locked Qualcomm bootloader or relying on post-boot root exploits.

We compared two architectures:
1. **Rooted `full` frame (like Mirror 1.1):** Ruled out. Unlike the Mirror 1.1's NXP U-Boot (which shipped an open `A53_UART` prompt with `booti`), retail Portals use a locked Qualcomm AVB 2.0 boot chain (`fastboot oem get_unlock_bootloader_nonce` requires an internal Meta-signed response) with no known open UART boot console or public signed Firehose programmer. Community root projects rely on post-boot runtime exploits for temporary root, which cannot install persistent Magisk/agent payloads and risk breaking Meta sign-in.
2. **Unrooted `device` frame on `:generic-android`:** Keeps Meta's OS, apps, account sign-in, and security checks untouched while running Glassworks as the Home app with backlight-only sleep (`SleepMode.BACKLIGHT_OFF`, no Device Admin) and clean-room `MetaPortalPresence` reading Meta's Smart Camera presence logs via ADB-granted `READ_LOGS`.

## What we know from external reports

None of the claims below have been verified by Glassworks on real hardware yet.

| Claim | Source | Confidence |
|---|---|---|
| Settings → Debug → ADB Enabled (PIN if asked), USB-C cable, tap Allow. Portal builds target API 28–29 (`minSdk 28`, `targetSdk 29`), no GMS | [Meta Portal setup](https://developers.meta.com/vr/documentation/android-apps/portal-setup/) | read |
| WD50JM (10" 2nd gen) = `ro.product.model=Portal`, `ro.product.device=omni`, API 29, `arm64-v8a`, 1280×800 (160 dpi), ~3 GB RAM | [Panel Assistant](https://panel-assistant.io/hardware/panels/meta/portal-10-gen2/), [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/) | untested |
| Portal family codenames: `atlas` = Portal Mini (8", 2nd gen, Android 10), `omni` = Portal (10", 2nd gen, Android 10), `cipher` = Portal+ (14", 2nd gen, Android 10, 2160×1440), `ohana` = Portal+ (15.6", 1st gen, Android 9, 1920×1080), `aloha` = Portal (10", 1st gen, Android 9; some reports also tie `aloha` to 1st-gen Portal+), `terry` = Portal Go (battery), `ripley` = Portal TV (HDMI) | Community reports, [Hermes](https://github.com/mattcrum/hermes-portal-display), [portal-ha-bridge](https://github.com/RoadRunner-1024/portal-ha-bridge) (PolyForm Noncommercial 1.0.0 — facts only, no code used) | untested |
| The **ADB Enabled** switch looks identical on and off; each tap flips it | [Panel Assistant](https://panel-assistant.io/hardware/panels/meta/portal-10-gen2/), [TECHO5](https://github.com/HuskerMinion/techo5-panel/blob/main/docs/install.md), [Hacker News](https://news.ycombinator.com/item?id=48406640) | untested |
| ADB turns itself off on every reboot; Home (`cmd package set-home-activity`) and device admin (`dpm set-active-admin`) survive reboots | [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/), [Kiosk Satellite](https://kiosksatellite.com/docs/portal/) | untested |
| Portal's own UI refuses Device Admin ("Device Management Policies are not supported") and its default Home dialog won't accept another launcher; both work via ADB | [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/) | untested |
| Device admin (`SleepMode.LOCK`) turns the display fully dark at night, while brightness 0 leaves a faint glow. Some units report sleep/wake loops on Android screen-off | [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/), [Panel Assistant](https://panel-assistant.io/hardware/panels/meta/portal-10-gen2/), [Kiosk Satellite](https://kiosksatellite.com/docs/portal/) | untested |
| Losing Meta account sign-in or disabling `com.facebook.alohaapps.devicesetup` can make the Debug / ADB menu disappear (requiring a wiping reset to recover) | [Panel Assistant](https://panel-assistant.io/hardware/panels/meta/portal-10-gen2/) | untested (treat as critical hazard) |
| Meta's presence service (`com.facebook.portal.aiservice` / `PresenceManager`) holds the camera, emits `PresenceManager:I` heartbeats (`Notify people presence` / `onNotifyPresence presence updated`, ~30 s interval) and `aloha.CameraServiceController` / `aloha.TrackAndHoldAiDirectorDefaultNudgeMovement` fast-track lines to `logcat`, and goes to standby when the display turns fully off | [Kiosk Satellite](https://kiosksatellite.com/docs/portal/), [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/) | untested |
| On Portal+ models (`ohana`/`aloha` 1st gen and `cipher` 2nd gen), Meta's background voice service (`com.millennium`) holds the microphone unless disabled; `cipher` has a fixed landscape tilting arm with its accelerometer inside the arm | [portal-ha-bridge](https://github.com/RoadRunner-1024/portal-ha-bridge) (PolyForm Noncommercial 1.0.0 — facts only, no code used) | untested |
| Portal's own "Install unknown apps" switch does not work, and Meta's package verifier may block in-app updates | [Immortal](https://github.com/starbrightlab/immortal), [TECHO5](https://github.com/HuskerMinion/techo5-panel/blob/main/docs/install.md) | untested |

## Result

- **Model guard before any write:** Kiln accepts only the five corded tabletop codenames (`atlas`, `omni`, `cipher` on API 29; `aloha`, `ohana` on API 28–29) with a Portal `ro.product.model` (`Portal`, `Portal Mini`, `Portal+`, `Portal Plus`) and `arm64-v8a`. Portal Go (`terry`), Portal TV (`ripley`), and non-Portal devices are refused with zero writes.
- **USB interface check (`UsbFrame.prepared` with `allowPrompt: true`):** Kiln verifies an active ADB USB interface `(255, 66, 1)` on Find device before advancing, so owners know immediately if the identical-looking **ADB Enabled** switch is still off, then shows the standard Allow USB debugging prompt with no 15 s timeout.
- **Minimal, reversible install:** Before running `pm install -r` (no `-g`, no `CAMERA`, no `device-admin`), Kiln checks that `android.settings.SETTINGS` resolves and saves Meta's existing Home component into `settings put secure glassworks_prev_home` (preserving it across reinstalls). If either fails, Meta's Home stays in place. Kiln grants `android.permission.READ_LOGS` (capped at `maxSdkVersion="29"` in the direct APK and stripped from Google Play) so `MetaPortalPresence` can read Meta's Smart Camera presence logs. No Home chooser fallback, no `pm disable`, no package verifier edits, and no `screensaver_enabled` changes.
- **Backlight-only sleep + presence wake:** `DeviceFrame.META_PORTAL` uses `SleepMode.BACKLIGHT_OFF` (black overlay at brightness 0, keeping Android's display awake) so Meta's Smart Camera presence service stays active and can wake the screen on approach, avoiding reported `lockNow()` wake loops and eliminating the need for Device Admin.
- **Three undo paths:**
  1. Kiln Undo: restores saved Home and confirms it, drops device admin only if an older install had it active, uninstalls Glassworks, confirms removal, and deletes the saved Home key. Any failure surfaces directly.
  2. After reboot (ADB off): open Android Settings from Glassworks' menu → **Debug** → **ADB Enabled**, then run Kiln Undo.
  3. Without a computer: open Android Settings → **Apps → Glassworks → Uninstall** directly (no Device Admin blocks uninstall; if an older install had admin active, Glassworks' **Device** page also offers a confirmed **Remove Glassworks** action).

## How to reproduce (real-hardware verification checklist)

Run on each real unit (`omni` 10" 2nd gen, `atlas` 8" Mini, `cipher`/`ohana` Portal+, `aloha` 10" 1st gen) before removing `unverified` or merging out of draft. Redact serials, MACs, accounts, and Wi-Fi details.

1. **Read-only recon (zero writes):** Record `ro.product.device`, `ro.product.model`, `ro.product.manufacturer`, `ro.hardware`, `ro.build.version.sdk`, `ro.product.cpu.abilist`, `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME`, `cmd package resolve-activity --brief -a android.settings.SETTINGS`, and USB interfaces with ADB off vs on.
2. **Pre-install Settings check (before changing Home):** Confirm which Settings UI opens from `ACTION_SETTINGS` and walk both paths: to **Debug → ADB Enabled**, and to **Apps → Uninstall**.
3. **Install & restart:** Run Kiln install, confirm Home and `READ_LOGS` read back (and no Device Admin is set), cold-restart the Portal, confirm Glassworks comes back as Home, and record ADB state after reboot.
4. **All three undo paths:** Verify (a) Kiln Undo while ADB is on, (b) re-enabling ADB via Glassworks' Settings link after reboot then Kiln Undo, and (c) uninstalling directly from Android Settings with no computer. Each must end on a working Meta Home, still signed in to Meta, with **Settings → Debug → ADB Enabled** still present.
5. **Backlight sleep, presence wake & screensaver:** Verify `MetaPortalPresence` receives `PresenceManager:I` and `aloha.TrackAndHoldAiDirectorDefaultNudgeMovement:I` lines inside the app with `READ_LOGS`, confirm the screen dims to black overlay on idle, wakes on approach and on touch, clears to away after ~60 s in an empty room, and stays quiet overnight with no wake loop and no Meta screensaver takeover.
6. **Dashboard, audio, and updates:** Verify dashboard rendering, speaker playback, Assist microphone range (especially `com.millennium` behavior on Portal+), and one update attempt from Home Assistant vs Kiln USB update.

## Open questions

- Exact `ro.product.model` strings reported on `atlas` (Portal Mini), `cipher` (Portal+ 2nd gen), `ohana` (Portal+ 1st gen), and `aloha` (Portal 1st gen).
- Whether `ACTION_SETTINGS` and `ACTION_APPLICATION_DETAILS_SETTINGS` open Meta's Settings or AOSP Settings on each model, and whether **Debug** and **Uninstall** are reachable from them once Glassworks is Home.
- Whether `aloha` and `ohana` run `arm64-v8a` userspace (or `armeabi-v7a`) and whether `PresenceManager:I` / `aloha.TrackAndHoldAiDirectorDefaultNudgeMovement:I` log tags match across both 1st-gen (API 28) and 2nd-gen (API 29) firmware.
- Whether Meta's screensaver ever activates while Glassworks holds the screen on under `SleepMode.BACKLIGHT_OFF`.

## Licensing note

Factual hardware details (codenames, fixed landscape arm on `cipher`, `com.millennium` mic lock on Portal+) were cross-checked against public documentation in `RoadRunner-1024/portal-ha-bridge`, which is licensed under **PolyForm Noncommercial License 1.0.0**. No source code, scripts, assets, or copied prose from that repository are used in Glassworks. `MetaPortalPresence` was written clean-room from public logcat tag documentation at [Kiosk Satellite](https://kiosksatellite.com/docs/portal/).
