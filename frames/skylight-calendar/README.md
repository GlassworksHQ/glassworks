# Skylight Calendar 15

**Status: alpha.** This device frame is for the original **D156 (150-CAL)** running 64-bit
stock Android 12. The USB installer has passed simulation tests. Installation and Undo on
a stock calendar still need verification.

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
tested the D156.V1.3 hardware under Linux.

## Before you start

- Check the model and firmware in the calendar's device information. Skylight also sells a
  Calendar 2 and a Calendar Max. Some 15-inch units have a different Rockchip RK3562 board.
  Screen size or the label alone cannot tell you which software will work.
- Use the wall adapter, a Micro-USB **data** cable and Chrome or Edge on a trusted computer.
  Some D156 builds already have USB debugging on. Others only offer file transfer.
- You need a way to return to Android Settings or reconnect over USB for Undo. If debugging
  is off and the kiosk hides Settings, stop. A [D156 owner](https://www.reddit.com/r/homeassistant/comments/1york8f/smart_home_hub_on_skylight/)
  reached Settings through App info in a System UI dialog. Access varies by firmware.

## Install

1. If needed, go to **Android Settings → About tablet** and tap **Build number** seven times.
   Under **System → Developer options**, turn on **USB debugging**.
2. Keep the calendar on wall power. Open [Kiln](https://kiln.glassworks.dev/skylight-calendar)
   on the computer, connect the cable and select the calendar. If Android prompts you, authorize
   only your computer. Close any other program using ADB first.
3. Follow Kiln's prompts. Before copying the app, Kiln checks the D156 build, Android API level,
   processor support, owner profile and whether Android still offers Skylight as a Home app.
   If it refuses, keep the existing launcher and [check the hardware notes](research/hardware.md#how-to-reproduce).
4. If Android asks, choose **Glassworks → Always**. If you don't see a chooser, open
   **Settings → Apps → Glassworks → Home app** and pick **Glassworks**. The combined
   Default apps list can hide this setting. If Glassworks is already open, tap its top-left
   corner five times quickly. On the device page, look for **Android settings**.
5. Finish setup and sign in to Home Assistant. Check that Home opens Glassworks and that
   Wi-Fi still works. Before mounting the calendar, restart it once and check again.
   If you can get back to Settings to enable debugging for Undo, turn it off when you're done.

Android may require a tap on the calendar for future updates. One owner reported a delay
before a dashboard light icon changed in the Companion app. Glassworks' WebView performance
on this model still needs testing.

## Undo

Reconnect to [Kiln](https://kiln.glassworks.dev/skylight-calendar) with USB debugging on
and choose **Undo install**. Kiln checks that the stock Home app is available again before removing
Glassworks and its local settings. Pick **Skylight** if Android asks. Check that it opens,
including after a restart. If Kiln cannot confirm a fallback, it stops before removing the app.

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

The [original Calendar](https://myskylight.com/pages/compare-calendars) has a 1920 × 1080
touchscreen, 2 GB of RAM and 16 GB of storage. The RK3566 board has a speaker, Wi-Fi and
Bluetooth. The [hardware notes](research/hardware.md) distinguish observed hardware from
estimates in the illustration.

## Panes

| Pane | Support | Notes |
|---|---|---|
| Sendspin | Alpha | Speaker playback needs a stock Android test. |
| Video | Alpha | Test playback on the 1080p screen. |
| Notifications | Alpha | Uses the Android app. |
| Diagnostics | Alpha | Limited to what an unprivileged app can read. |
| Bluetooth proxy | Unknown | Bluetooth LE scanning needs a stock Android test. |
| Camera | Unknown | No camera confirmed on the D156. |
| Assist | Not supported | No built-in microphone reported. |
| Timers | Not supported | Requires Assist. |
| Zigbee / Thread radio | Not supported | No supported radio identified. |
| Time zone | Not supported | No privileged frame agent. |
| Wall base | Not supported | No compatible wall base. |
| Relay | Not supported | No onboard relay. |

## Research notes

- [Can a D156 become a full frame?](research/hardware.md) Board and firmware differences,
  USB and launcher checks, incomplete backups, and what a safe restore still needs.
