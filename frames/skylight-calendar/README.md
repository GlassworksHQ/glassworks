# Skylight Calendar & Frame 15

**Status: alpha.** This device frame covers original **D156** units running 64-bit stock
Android 12 on the Rockchip RK3566 (`rk356x`) board: the **Skylight Calendar 15 (`150-CAL`)**
and the **Skylight 15.6-inch photo frame (`150-FRM`)**. The USB installer has passed
simulation tests. Installation and Undo on real stock Calendar and photo frame hardware
still need verification.

[Frame page on glassworks.dev](https://www.glassworks.dev/frames/skylight-calendar) ·
[Install with Kiln](https://kiln.glassworks.dev/skylight-calendar) ·
[Hardware and full-frame research](research/hardware.md) ·
[Report a device](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml)

Kiln installs [Glassworks for Android](../generic-android/README.md) as a regular app and
asks Android to use it as Home. You can use your existing Home Assistant dashboard without
installing the Companion app or anything in Home Assistant. There is no boot patch, root
agent or firmware download.

> **Keep Skylight and its watchdog enabled.** One D156 owner reported getting stuck at
> “Tablet is starting” after disabling them. Another lost the Wi-Fi connection that Skylight
> had set up. Some firmware has no separate watchdog. Leave the vendor packages as you found them.

## Credits

[D156 owners on r/homeassistant](https://www.reddit.com/r/homeassistant/comments/1york8f/smart_home_hub_on_skylight/)
described Home selection and recovery, crediting [dinewby88's Calendar Max guide](https://github.com/dinewby88/SkylightMaxCalendarADB)
for reaching Android Settings. [Wes Bos and contributors](https://github.com/wesbos/photo-frame-dashboard)
documented stock firmware, USB access and boot read-back. [HuskerMinion and the TECHO5 contributors](https://github.com/HuskerMinion/techo5)
tested the D156.V1.3 Calendar hardware under Linux, and a [TECHO5 Panel owner](https://github.com/HuskerMinion/techo5-panel/issues/10)
reported a D156.V1.3 Android 12 15.6-inch photo frame.

## Before you start

- **Do not rely on the retail SKU (`150-CAL` or `150-FRM`) or screen size alone.** The
  original `2AABK-150` FCC filing connects `150-CAL` and `150-FRM` on the D156 platform, but
  later `150-CAL` and `150-FRM` units ship with different hardware (`AY7222A` / Rockchip
  RK3562). Calendar 2, Calendar Max and smaller photo frames are also outside this recipe.
  Kiln checks `ro.hardware`, `ro.board.platform`, `ro.build.fingerprint`, Android API level
  and ABI before writing anything, and stops if they do not match a D156 on stock Android 12.
- Use the wall adapter, a USB **data** cable (Micro-USB on reported D156 Calendars; check
  the physical port on photo frame units) and Chrome or Edge on a trusted computer. Some D156
  builds already have USB debugging on. Others only offer file transfer.
- You need a way to return to Android Settings or reconnect over USB for Undo. If debugging
  is off and the kiosk hides Settings, stop. A [D156 owner](https://www.reddit.com/r/homeassistant/comments/1york8f/smart_home_hub_on_skylight/)
  reached Settings through App info in a System UI dialog. Access varies by firmware.
- Kiln also requires `com.skylight` to be available as an enabled Home app before making any
  changes. If a photo frame firmware ships a different stock launcher package name, Kiln will
  refuse before writing anything; share redacted read-only probes from
  [the hardware notes](research/hardware.md#how-to-reproduce).

## Install

1. If needed, go to **Android Settings → About tablet** and tap **Build number** seven times.
   Under **System → Developer options**, turn on **USB debugging**.
2. Keep the Skylight on wall power. Open [Kiln](https://kiln.glassworks.dev/skylight-calendar)
   on the computer, connect the cable and select the device. If Android prompts you, authorize
   only your computer. Close any other program using ADB first.
3. Follow Kiln's prompts. Before copying the app, Kiln checks the D156 board (`rk30board` /
   `rk356x`), Android 12 build fingerprint, API level, arm64 ABI, owner profile, watchdog
   state and whether Android still offers `com.skylight` as a Home app. If any check fails,
   Kiln stops without changing anything; keep the existing launcher and
   [check the hardware notes](research/hardware.md#how-to-reproduce).
4. If Android asks, choose **Glassworks → Always**. If you don't see a chooser, open
   **Settings → Apps → Glassworks → Home app** and pick **Glassworks**. The combined
   Default apps list can hide this setting. If Glassworks is already open, tap its top-left
   corner five times quickly. On the device page, look for **Android settings**.
5. Finish setup and sign in to Home Assistant. Check that Home opens Glassworks and that
   Wi-Fi still works. Before mounting the Skylight, restart it once and check again.
   If you can get back to Settings to enable debugging for Undo, turn it off when you're done.

Android may require a tap on the Skylight for future updates. One owner reported a delay
before a dashboard light icon changed in the Companion app. Glassworks' WebView performance
on D156 hardware still needs testing.

## Undo

Reconnect to [Kiln](https://kiln.glassworks.dev/skylight-calendar) with USB debugging on
and choose **Undo install**. Kiln checks the D156 identity, watchdog state and that
`com.skylight` is available as Home before removing Glassworks and its local settings.
Pick **Skylight** if Android asks. Check that it opens, including after a restart. If Kiln
cannot confirm a fallback, it stops before removing the app.

### If you previously disabled Skylight

This is a recovery step from the [owner report](https://www.reddit.com/r/homeassistant/comments/1york8f/smart_home_hub_on_skylight/).
Kiln never disables these packages. If you disabled them yourself and still have authorized
ADB access, check which ones are disabled for the owner.

```sh
adb shell pm list packages -d --user 0 skylight
```

Run only the line for each package the command listed. The user number matters.
Skip the watchdog line on firmware without that package.

```sh
adb shell pm enable --user 0 com.skylight
adb shell pm enable --user 0 skylight.watchdog
```

Check the disabled list again and [confirm Skylight is available as Home](research/hardware.md#how-to-reproduce)
before restarting. The owner reported recovering after `adb reboot`. If a package is
missing or a command fails, stop and keep the ADB connection available.

## Hardware

Reported D156 units (both [original Calendar 15](https://myskylight.com/pages/compare-calendars)
and the [D156.V1.3 photo frame report](https://github.com/HuskerMinion/techo5-panel/issues/10))
have a 1920 × 1080 touchscreen, Rockchip RK3566 (`rk356x`), 2 GB of RAM and Wi-Fi.
Peripheral hardware varies or remains unconfirmed across units: a Calendar D156.V1.3 Linux
report noted speaker, Bluetooth and no microphone, while a photo frame D156.V1.3 Android 12
report advertised speaker, microphone and Wi-Fi without advertising Bluetooth LE. The
[hardware notes](research/hardware.md) distinguish observed hardware from estimates in the
illustration and list what still needs real-device testing.

## Panes

| Pane | Support | Notes |
|---|---|---|
| Sendspin | Alpha | Speaker playback needs a stock Android test. |
| Video | Alpha | Test playback on the 1080p screen. |
| Notifications | Alpha | Uses the Android app. |
| Diagnostics | Alpha | Limited to what an unprivileged app can read. |
| Bluetooth proxy | Unknown | Bluetooth LE was not advertised on a reported D156.V1.3 Android 12 photo frame; BLE scanning needs a stock Android test. |
| Camera | Unknown | No camera confirmed on D156 units. |
| Assist | Unknown | Built-in microphone is unconfirmed across D156 units (no mic reported on a Calendar D156.V1.3; Android advertised mic support on one photo frame without verified voice pickup). |
| Timers | Unknown | Requires Assist and a working microphone. |
| Zigbee / Thread radio | Not supported | No supported radio identified. |
| Time zone | Not supported | No privileged frame agent. |
| Wall base | Not supported | No compatible wall base. |
| Relay | Not supported | No onboard relay. |

## Research notes

- [Can a D156 become a full frame?](research/hardware.md) Calendar (`150-CAL`) and photo
  frame (`150-FRM`) board and firmware differences, USB and launcher checks, incomplete
  backups, and what a safe restore still needs.
