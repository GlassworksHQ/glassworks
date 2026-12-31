<p align="center">
  <a href="https://www.glassworks.dev/frames/meta-portal">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-meta-portal-on-dark.svg">
      <img alt="Meta Portal, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-meta-portal-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Meta Portal</h1>

<p align="center">
  <b>Corded tabletop smart displays (8" Mini, 10", and Portal+) running Glassworks with no root</b><br>
  Stock Android 9–10 over USB-C, keeping your Meta account, stock launcher, and apps intact.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/meta-portal">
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
  <a href="https://www.glassworks.dev/frames/meta-portal">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/meta-portal">Install with Kiln</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

This folder defines the **Meta Portal** device frame (`design/frame.json`, [format](../README.md)), showcased at [glassworks.dev/frames/meta-portal](https://www.glassworks.dev/frames/meta-portal). For 14"/15.6" Portal+ models on a speaker base, see [Meta Portal+](../meta-portal-plus/README.md). For the battery-powered 10" Portal Go, see [Meta Portal Go](../meta-portal-go/README.md).

## Status

**Status: beta (unverified on a Glassworks bench unit).** Hardware properties and firmware quirks come from Meta's developer setup documentation and community writeups ([hardware.md](research/hardware.md)). If you install Glassworks on a Meta Portal, let us know how it goes with a [device report](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml).

### Supported models

| Model | `ro.product.device` | Android | Screen |
|---|---|---|---|
| **Portal Mini (8", 2nd gen)** | `atlas` | Android 10 (API 29) | 1280 × 800 |
| **Portal (10", 2nd gen, WD50JM)** *(3D model shown)* | `omni` | Android 10 (API 29) | 1280 × 800 |
| **Portal (10", 1st gen)** | `aloha` | Android 9 (API 28) | 1280 × 800 |

*(For **Portal+** 14" `cipher` and 15.6" `ohana`, use [Meta Portal+](../meta-portal-plus/README.md). For battery-powered **Portal Go** `terry`, use [Meta Portal Go](../meta-portal-go/README.md). **Portal TV** `ripley` is excluded and refused before changing anything.)*

## Install

Meta Portal tabletop models run [Glassworks for Generic Android](../generic-android/README.md) (`dev.glassworks.generic_android`, `arm64-v8a`) over USB-C with no root or OS modification:

1. Stay signed in to your Meta account and open **Settings → Debug → ADB Enabled** (enter your PIN if asked).
2. Find the rear USB-C port. On the 10″ model it can sit under a rubber tab next to the rear speaker. On the 8″ Mini, owners report a port behind the speaker grille. Stop if the cover resists. Connect a USB-C data cable and open **[kiln.glassworks.dev/meta-portal](https://kiln.glassworks.dev/meta-portal)** in Chrome or Edge.
3. Click **Find device**. Because the Portal's **ADB Enabled** switch reportedly looks the same on and off, Kiln checks over USB whether ADB is actually active before continuing.
4. Pick the Portal in the browser list and tap **Allow** on its screen.

Before making Glassworks the home screen, Kiln checks that Android Settings resolves and saves Meta's current Home component. If either check fails, Kiln leaves Meta's Home screen in place and tells you. Meta's apps, account sign-in, screensaver setting, and package verifier stay untouched.

### Way back to stock

**Never factory reset to undo.** Losing Meta sign-in can remove the **Debug** menu.

To reach **Android settings** from Glassworks, tap the top-left corner five times within three seconds. Open the page named for your device and tap **Android settings**.

- **With a computer (Kiln Undo):** If the Portal restarted, ADB turned off again. Open Android Settings from the Glassworks menu, go to **Debug**, tap **ADB Enabled**, then run **Undo install** in Kiln. Kiln restores Meta's saved Home screen first and confirms it, drops device admin if an older install had it active, uninstalls Glassworks, and confirms the app is gone.
- **Without a computer:** Because this frame does not grant Device Admin, open Android Settings from the Glassworks menu and go to **Apps → Glassworks → Uninstall**. (If an earlier install did grant Device Admin, Glassworks' **Device** page also offers **Remove Glassworks** to drop admin and open Uninstall.)

### Known quirks

- **ADB turns off on restart:** Re-enable **Settings → Debug → ADB Enabled** whenever you reconnect over USB.
- **ADB Enabled toggle looks the same on and off:** Each tap flips it; Kiln verifies the ADB USB interface so you know when it's on.
- **Updates:** Update over USB with Kiln. Android 9–10 asks for a tap on Home Assistant updates, and Meta's package verifier is reported to block in-app updates (untested).
- **Screen off and face-presence wake:** This frame uses backlight-only sleep (`SleepMode.BACKLIGHT_OFF`, black overlay at brightness 0, no Device Admin) so Meta's Smart Camera presence service stays active instead of entering standby, and to avoid wake loops reported under Android's `lockNow()`. Kiln grants `READ_LOGS` over ADB so Glassworks can read Meta's `PresenceManager` and camera fast-track logcat events to wake the screen on approach and expose room presence to Home Assistant (untested on real hardware). A faint backlight glow may be visible in a pitch-dark room.
- **Camera pane:** Meta's presence service (`com.facebook.portal.aiservice`) holds exclusive camera access, so Kiln does not grant `CAMERA` and the Camera pane is not supported in this beta frame.
- **Microphones:** Far-field microphones are reported to be restricted to Meta-signed apps, so built-in Assist wake-word range may be short. On Portal+ models (`ohana`, `cipher`, and some 1st-gen `aloha` builds), Meta's background voice service (`com.millennium`) is reported to hold the microphone unless disabled; Glassworks leaves vendor packages untouched.
- **Portal+ 2nd gen (`cipher`) orientation:** Fixed landscape orientation on its tilting arm. Glassworks leaves rotation as Android sets it (`Orientation.ANY`).

## Panes

| Pane | Support | Notes |
|---|---|---|
| Assist | Beta | Short microphone range; Portal+ `com.millennium` may hold the mic |
| Timers | Beta | Requires Assist |
| Sendspin | Beta | Built-in speaker |
| Video | Beta | Built-in display and speaker |
| Notifications | Beta | Standard Generic Android support |
| Bluetooth proxy | Beta | Keyed on ESPHome MAC without root (untested) |
| Diagnostics | Beta | No CPU temperature sensor without root |
| Camera | Not supported | Meta's presence service holds the camera; not granted |
| Zigbee / Thread radio | Not supported | No built-in radio |
| Time zone | Not supported | Aqara S1 Plus only |
| Wall base | Not supported | Aqara S1 Plus only |
| Relay | Not supported | No built-in relay |

## Research notes

- [hardware.md](research/hardware.md): Phase 0 hardware research, model codenames, firmware quirks, and real-device verification checklist

## Files

- [`design/frame.json`](design/frame.json): Catalog data and 3D model definition
- [`design/installer.json`](design/installer.json): Kiln USB-debugging (`prepared`) install data
- [`installer/`](installer): Kiln installer wrapper (`@glassworks/meta-portal-installer`)
