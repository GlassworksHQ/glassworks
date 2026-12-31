---
topic: hardware
evidence: untested
---

# Meta Portal family: hardware identity, ADB quirks, and unrooted bring-up

**Status (2026-12-31): untested on Glassworks hardware.** Kiln installers, model guards, Android `DeviceFrame` definitions (`META_PORTAL`, `META_PORTAL_PLUS`, `META_PORTAL_GO`), and simulation tests are built; real-device verification across install, restart, battery/dock behavior (on Portal Go), and all three undo paths is still required before leaving draft/beta.

Devices: corded tabletop Meta / Facebook Portal family — Portal Mini 8" (`atlas`), Portal 10" 2nd gen (`omni`, WD50JM), Portal 10" 1st gen (`aloha`), Portal+ 14" 2nd gen (`cipher`), and Portal+ 15.6" 1st gen (`ohana`) — plus the battery-powered portable Meta Portal Go 10" (`terry`, hardware model `TN49KC`, FCC ID `2AGOZ-H38W`). Excluded: Portal TV (`ripley`, HDMI TV box without touchscreen).

## Question

Can discontinued Meta Portal smart displays (corded tabletop models and battery-powered Portal Go) run Glassworks for generic Android over Meta's official USB-C ADB toggle with no root, no package disabling, normal battery/dock behavior preserved on Portal Go, and a dependable way back to stock even when ADB turns off after a reboot?

## How we got here

Meta exposed **Settings → Debug → ADB Enabled** on discontinued Portal firmware, letting owners sideload Android apps over USB-C without unlocking the locked Qualcomm bootloader or relying on post-boot root exploits.

We compared two architectures:
1. **Rooted `full` frame (like Mirror 1.1):** Ruled out. Unlike the Mirror 1.1's NXP U-Boot (which shipped an open `A53_UART` prompt with `booti`), retail Portals use a locked Qualcomm AVB 2.0 boot chain (`fastboot oem get_unlock_bootloader_nonce` requires an internal Meta-signed response) with no known open UART boot console or public signed Firehose programmer. Community root projects rely on post-boot runtime exploits for temporary root, which cannot install persistent Magisk/agent payloads and risk breaking Meta sign-in.
2. **Unrooted `device` frames on `:generic-android`:** Keeps Meta's OS, apps, account sign-in, battery/dock power management, and security checks untouched while running Glassworks as the Home app with backlight-only sleep (`SleepMode.BACKLIGHT_OFF`, no Device Admin) and clean-room `MetaPortalPresence` reading Meta's Smart Camera presence logs via ADB-granted `READ_LOGS`. Separating **Meta Portal Go** (`meta-portal-go`, `terry`) from the corded **Meta Portal** (`meta-portal`) and **Meta Portal+** (`meta-portal-plus`) frames lets `DeviceFrame.META_PORTAL_GO` keep `mayHaveBattery = true` and normal Android dock detection (`Dock.IF_SEEN`) instead of marking it mains-only, while giving owners Portal Go–specific USB-C rubber-cover instructions in Kiln.

## What we know from external reports

None of the claims below have been verified by Glassworks on real hardware yet. Third-party app reports (such as Kiosk Satellite on Portal Go) describe another app's testing and do **not** validate Glassworks.

| Claim | Source | Confidence |
|---|---|---|
| Settings → Debug → ADB Enabled (PIN if asked), USB-C cable, tap Allow. Portal builds target API 28–29 (`minSdk 28`, `targetSdk 29`; Portal Go lists `minSdkVersion 29`), no GMS. On **Portal Go**, the USB-C port sits under a protective rubber cover removed with a flathead screwdriver or rigid flat-edge tool | [Meta Portal setup](https://developers.meta.com/vr/documentation/android-apps/portal-setup/) | read |
| Portal Go regulatory identifiers: hardware model `TN49KC`, FCC ID `2AGOZ-H38W` (`H38W` is the FCC product-code suffix, not the hardware model) | [FCC test report (`2AGOZ-H38W`)](https://fccid.io/m/f68057cb676c0e6714d23d8b7c452e1f04292c92152bdf18044fcc59bafdec5d.pdf#page=1) | read |
| Portal Go SoC: Qualcomm QCS605 (`arm64-v8a`) | [Qualcomm Holiday Gift Guide 2021 (Portal+ & Portal Go)](https://www.qualcomm.com/news/onq/2021/12/holiday-gift-guide-2021-wearables-laptops-xr-and-more-powered-qualcomm) | read |
| Portal Go charging dock: 45 W charging dock | [Best Buy: Meta 45W Charging Dock for Portal Go](https://www.bestbuy.com/product/meta-45w-charging-dock-for-facebook-portal-go-10-touchscreen-display-light-grey/J3GKLQKV55) | read |
| Portal Go Android & display details: codename `terry` (`Facebook/terry_prod/terry:10/QKQ1.210213.001/...`), Android 10 (API 29), 10.1" 1280×800 display, internal battery (exact RAM, storage, and battery capacity not yet verified from primary specs or a real device) | [Meta Portal setup](https://developers.meta.com/vr/documentation/android-apps/portal-setup/), community build-prop references | read / untested |
| Third-party Android 10 testing on Portal Go (`QKQ1.210213.001`) reports ADB install, Home launcher replacement surviving reboot, and `READ_LOGS` reading Meta's person-detection logcat tags (does **not** validate Glassworks itself) | [Kiosk Satellite](https://kiosksatellite.com/docs/portal/) | untested |
| WD50JM (10" 2nd gen) = `ro.product.model=Portal`, `ro.product.device=omni`, API 29, `arm64-v8a`, 1280×800 (160 dpi), ~3 GB RAM | [Panel Assistant](https://panel-assistant.io/hardware/panels/meta/portal-10-gen2/), [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/) | untested |
| Portal family codenames: `atlas` = Portal Mini (8", 2nd gen, Android 10), `omni` = Portal (10", 2nd gen, Android 10), `cipher` = Portal+ (14", 2nd gen, Android 10, 2160×1440), `ohana` = Portal+ (15.6", 1st gen, Android 9, 1920×1080), `aloha` = Portal (10", 1st gen, Android 9; some reports also tie `aloha` to 1st-gen Portal+), `terry` = Portal Go (10", battery + charging dock, Android 10), `ripley` = Portal TV (HDMI, excluded) | Community reports, [Hermes](https://github.com/mattcrum/hermes-portal-display), [portal-ha-bridge](https://github.com/RoadRunner-1024/portal-ha-bridge) (PolyForm Noncommercial 1.0.0 — facts only, no code used) | untested |
| The **ADB Enabled** switch looks identical on and off; each tap flips it | [Panel Assistant](https://panel-assistant.io/hardware/panels/meta/portal-10-gen2/), [TECHO5](https://github.com/HuskerMinion/techo5-panel/blob/main/docs/install.md), [Hacker News](https://news.ycombinator.com/item?id=48406640) | untested |
| ADB turns itself off on every reboot; Home (`cmd package set-home-activity`) and device admin (`dpm set-active-admin`) survive reboots | [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/), [Kiosk Satellite](https://kiosksatellite.com/docs/portal/) | untested |
| Portal's own UI refuses Device Admin ("Device Management Policies are not supported") and its default Home dialog won't accept another launcher; both work via ADB | [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/) | untested |
| Device admin (`SleepMode.LOCK`) turns the display fully dark at night, while brightness 0 leaves a faint glow. Some units report sleep/wake loops on Android screen-off | [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/), [Panel Assistant](https://panel-assistant.io/hardware/panels/meta/portal-10-gen2/), [Kiosk Satellite](https://kiosksatellite.com/docs/portal/) | untested |
| Losing Meta account sign-in or disabling `com.facebook.alohaapps.devicesetup` can make the Debug / ADB menu disappear (requiring a wiping reset to recover) | [Panel Assistant](https://panel-assistant.io/hardware/panels/meta/portal-10-gen2/) | untested (treat as critical hazard) |
| Meta's presence service (`com.facebook.portal.aiservice` / `PresenceManager`) holds the camera, emits `PresenceManager:I` heartbeats (`Notify people presence` / `onNotifyPresence presence updated`, ~30 s interval) and `aloha.CameraServiceController` / `aloha.TrackAndHoldAiDirectorDefaultNudgeMovement` fast-track lines to `logcat`, and goes to standby when the display turns fully off | [Kiosk Satellite](https://kiosksatellite.com/docs/portal/), [Reddit guide](https://www.reddit.com/r/homeassistant/comments/1xfesl7/meta_portal_2nd_gen_home_assistant_dashboard_with/) | untested |
| On Portal+ models (`ohana`/`aloha` 1st gen and `cipher` 2nd gen), Meta's background voice service (`com.millennium`) holds the microphone unless disabled; `cipher` has a fixed landscape tilting arm with its accelerometer inside the arm | [portal-ha-bridge](https://github.com/RoadRunner-1024/portal-ha-bridge) (PolyForm Noncommercial 1.0.0 — facts only, no code used) | untested |
| Portal's own "Install unknown apps" switch does not work, and Meta's package verifier may block in-app updates | [Immortal](https://github.com/starbrightlab/immortal), [TECHO5](https://github.com/HuskerMinion/techo5-panel/blob/main/docs/install.md) | untested |

## Kiln walkthrough references

| What the drawing shows | Evidence | Confidence |
|---|---|---|
| **Debug** in the Settings sidebar, then one tap on **ADB Enabled**. The drawing avoids showing a switch changing color. | [Meta’s instructions](https://developers.meta.com/vr/documentation/android-apps/portal-setup/) and a [photograph of the Settings screen](https://www.lprp.fr/2026/08/reutiliser-un-facebook-portal/) | read |
| **Go**. Lift the rubber insert inside the rear handle. Leave the bottom of the device alone. | [Meta’s setup photo](https://developers.meta.com/vr/documentation/android-apps/portal-setup/) and an [owner showing the insert coming out](https://youtu.be/9jPYxNv_Kws) | read |
| **Corded**. The illustration shows the 10″ model’s rear speaker. The 8″ Mini can have its port behind the speaker grille. Owners disagree on how to remove it, so the player doesn’t show a twist or pry motion. | [10″ walk-through](https://www.lprp.fr/2026/08/reutiliser-un-facebook-portal/) and [Mini owners’ reports](https://www.reddit.com/r/FacebookPortal/comments/1v9rwkj) | read / untested |
| **Plus**. On the illustrated 14″ model the USB-C port is above the power jack. | [Portal+ review](https://www.androidcentral.com/facebook-portal-2021-review) | read |

The five taps in the top-left corner open the Glassworks menu within the three-second window in [SettingsMenu.kt](../../../core/src/main/java/dev/glassworks/settings/SettingsMenu.kt). Verify Android settings opens the expected firmware screen on each model. The diagrams show representative hardware and need a physical check on the other generations.

## Result

- **Model guard & frame separation before any write:** Kiln routes each Portal hardware group to its own frame with strict `ro.product.device` + `ro.product.model` + API + `arm64-v8a` checks before writing anything:
  - `meta-portal`: `atlas` (API 29), `omni` (API 29), `aloha` (API 28–29) with `Portal` / `Portal Mini`
  - `meta-portal-plus`: `cipher` (API 29), `ohana` (API 28–29) with `Portal+` / `Portal Plus`
  - `meta-portal-go`: `terry` (API 29) with `Portal Go` / `Portal`
  - Connecting a sibling Portal redirects to its own frame (`OwnFrameRefused`, zero writes). Portal TV (`ripley`) and non-Portal devices are refused (`Refused`, zero writes). All three Portal frames report `identified.tested = false` and `unverified: true` until verified on real Glassworks bench hardware.
- **USB interface check (`UsbFrame.prepared` with `allowPrompt: true`):** Kiln verifies an active ADB USB interface `(255, 66, 1)` on Find device before advancing, so owners know immediately if the identical-looking **ADB Enabled** switch is still off, then shows the standard Allow USB debugging prompt with no 15 s timeout. On `/meta-portal-go`, Kiln also instructs owners to remove the protective rubber cover over the USB-C port per Meta's setup docs.
- **Minimal, reversible install:** Before running `pm install -r` (no `-g`, no `CAMERA`, no `device-admin`), Kiln checks that `android.settings.SETTINGS` resolves and saves Meta's existing Home component into `settings put secure glassworks_prev_home` (preserving it across reinstalls). If either check fails, installation stops before the APK is copied. Adding a launcher can reset the Home preference. If the switch fails, Kiln tries to restore the saved component and reads it back. Kiln grants `android.permission.READ_LOGS` (capped at `maxSdkVersion="29"` in the direct APK and stripped from Google Play) so `MetaPortalPresence` can read Meta's Smart Camera presence logs. No Home chooser fallback, no `pm disable`, no package verifier edits, no `screensaver_enabled` changes, and no battery/power/doze overrides.
- **Backlight-only sleep + presence wake + normal battery/dock behavior on Portal Go:** `DeviceFrame.META_PORTAL`, `META_PORTAL_PLUS`, and `META_PORTAL_GO` all use `SleepMode.BACKLIGHT_OFF` (black overlay at brightness 0, keeping Android's display awake) so Meta's Smart Camera presence service stays active and can wake the screen on approach without Device Admin. Unlike the corded frames (`mayHaveBattery = false`), `META_PORTAL_GO` keeps `mayHaveBattery = true` and `GenericAndroid`'s default `Dock.IF_SEEN` so standard Android battery diagnostics and dock broadcasts work unmodified.
- **Three undo paths:**
  1. Kiln Undo: guards exact target Portal identity via `assertPortalIdentity` before any write (refusing Portal TV and non-Portals and redirecting sibling Portals with zero writes), restores saved Home and confirms it (or, if the saved Home key is missing while Glassworks is installed, refuses before uninstalling unless another enabled non-Glassworks Home app is confirmed), drops device admin only if an older install had it active, uninstalls Glassworks and checks removal with `pm path`. Kiln checks Home again before deleting the saved key. If a read fails, reconnect and retry Undo.
  2. After reboot (ADB off): open Android Settings from Glassworks' menu → **Debug** → **ADB Enabled**, then run Kiln Undo.
  3. Without a computer: open Android Settings → **Apps → Glassworks → Uninstall** directly (no Device Admin blocks uninstall; if an older install had admin active, Glassworks' **Device** page also offers a confirmed **Remove Glassworks** action).

## How to reproduce (real-hardware verification checklist)

Run on each real unit (`omni` 10" 2nd gen, `atlas` 8" Mini, `cipher`/`ohana` Portal+, `aloha` 10" 1st gen, and `terry` Portal Go) before removing `unverified` or merging out of draft. Redact serials, MACs, accounts, and Wi-Fi details.

1. **Read-only recon (zero writes):** Record `ro.product.device`, `ro.product.model`, `ro.product.manufacturer`, `ro.hardware`, `ro.build.version.sdk`, `ro.product.cpu.abilist`, `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME`, `cmd package resolve-activity --brief -a android.settings.SETTINGS`, and USB interfaces with ADB off vs on. On Portal Go (`terry`), also confirm USB-C data enumeration behind the rubber cover both off the dock and while seated on the charging dock.
2. **Pre-install Settings check (before changing Home):** Confirm which Settings UI opens from `ACTION_SETTINGS` and walk both paths: to **Debug → ADB Enabled**, and to **Apps → Uninstall**.
3. **Install & restart:** Run Kiln install, confirm Home and `READ_LOGS` read back (and no Device Admin is set), cold-restart the Portal, confirm Glassworks comes back as Home, and record ADB state after reboot.
4. **All three undo paths:** Verify (a) Kiln Undo while ADB is on, (b) re-enabling ADB via Glassworks' Settings link after reboot then Kiln Undo, and (c) uninstalling directly from Android Settings with no computer. Each must end on a working Meta Home, still signed in to Meta, with **Settings → Debug → ADB Enabled** still present.
5. **Backlight sleep, presence wake & screensaver.** Verify `MetaPortalPresence` receives `PresenceManager:I` and `aloha.TrackAndHoldAiDirectorDefaultNudgeMovement:I` lines inside the app with `READ_LOGS`. Check that the screen dims to black on idle, wakes on approach and on touch, clears to away after ~60 s in an empty room, and stays quiet overnight. After a detection, leave the room and restart the reader. Verify it stays clear until someone returns. The Glassworks app installed by Kiln asks [Android logcat](https://android.googlesource.com/platform/system/core/+/refs/tags/android-9.0.0_r53/logcat/logcat.cpp) for events since the reader started. Check this timestamp filter on Meta's firmware and watch for any screensaver takeover.
6. **Portal Go battery & charging dock checks:** Verify battery percentage/charging diagnostics report accurately, check whether placing/lifting Portal Go on its charging dock emits `ACTION_DOCK_EVENT` (triggering `Dock.IF_SEEN`) or only `ACTION_BATTERY_CHANGED`, measure idle battery drain off the dock under `SleepMode.BACKLIGHT_OFF`, and confirm Meta's Low Power Mode and normal charging/docking behave safely.
7. **Dashboard, audio, and updates:** Verify dashboard rendering, speaker playback, Assist microphone range (especially `com.millennium` behavior on Portal+), and one update attempt from Home Assistant vs Kiln USB update.

## Open questions

- Exact `ro.product.model` strings reported on `terry` (Portal Go — `Portal Go` vs `Portal` vs `TN49KC`; `getprop` matching stays conservative at `^Portal(?:\s+Go)?$` until a real unit is read), `atlas` (Portal Mini), `cipher` (Portal+ 2nd gen), `ohana` (Portal+ 1st gen), and `aloha` (Portal 1st gen), plus actual RAM, storage, and battery capacity on `terry`.
- On Portal Go (`terry`), whether the 45 W charging dock fires standard Android `ACTION_DOCK_EVENT` broadcasts or only AC charging state, and how `SleepMode.BACKLIGHT_OFF` affects battery life off the dock and interacts with Meta's Low Power Mode.
- Whether `ACTION_SETTINGS` and `ACTION_APPLICATION_DETAILS_SETTINGS` open Meta's Settings or AOSP Settings on each model, and whether **Debug** and **Uninstall** are reachable from them once Glassworks is Home.
- Whether `aloha` and `ohana` run `arm64-v8a` userspace (or `armeabi-v7a`) and whether `PresenceManager:I` / `aloha.TrackAndHoldAiDirectorDefaultNudgeMovement:I` log tags match across 1st-gen (API 28), 2nd-gen (API 29), and Portal Go (`terry`, API 29) firmware.
- Whether Meta's screensaver ever activates while Glassworks holds the screen on under `SleepMode.BACKLIGHT_OFF`.

## Licensing note

Factual hardware details (codenames, fixed landscape arm on `cipher`, `com.millennium` mic lock on Portal+) were cross-checked against public documentation in `RoadRunner-1024/portal-ha-bridge`, which is licensed under **PolyForm Noncommercial License 1.0.0**. No source code, scripts, assets, or copied prose from that repository are used in Glassworks. `MetaPortalPresence` was written clean-room from public logcat tag documentation at [Kiosk Satellite](https://kiosksatellite.com/docs/portal/).
