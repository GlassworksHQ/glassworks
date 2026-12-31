<p align="center">
  <a href="https://www.glassworks.dev/frames/meta-portal-go">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-meta-portal-go-on-dark.svg">
      <img alt="Meta Portal Go, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-meta-portal-go-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Meta Portal Go</h1>

<p align="center">
  <b>10" portable battery-powered smart display with charging dock, running Glassworks with no root</b><br>
  Stock Android 10 over USB-C, keeping your Meta account, stock launcher, apps, and battery/dock behavior intact.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/meta-portal-go">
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
  <a href="https://www.glassworks.dev/frames/meta-portal-go">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/meta-portal-go">Install with Kiln</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

This folder defines the **Meta Portal Go** device frame (`design/frame.json`, [format](../README.md)), showcased at [glassworks.dev/frames/meta-portal-go](https://www.glassworks.dev/frames/meta-portal-go). For corded 8" Portal Mini and 10" Portal models, see [Meta Portal](../meta-portal/README.md). For 14"/15.6" Portal+ models on a speaker base, see [Meta Portal+](../meta-portal-plus/README.md).

## Status

**Status: beta (unverified on a Glassworks bench unit).** Hardware properties and firmware quirks come from Meta's developer setup documentation and community writeups ([hardware.md](../meta-portal/research/hardware.md)). Third-party reports do not validate Glassworks itself. If you install Glassworks on a Meta Portal Go, let us know how it goes with a [device report](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml).

### Supported model

| Model | `ro.product.device` | FCC / HW model | Android | Screen |
|---|---|---|---|---|
| **Portal Go (10", battery + 45 W charging dock)** | `terry` | `TN49KC` (FCC ID `2AGOZ-H38W`) | Android 10 (API 29) | 1280 × 800 |

*(For corded 8" Portal Mini `atlas` and 10" Portal `omni`/`aloha`, use [Meta Portal](../meta-portal/README.md). For 14"/15.6" Portal+ `cipher`/`ohana`, use [Meta Portal+](../meta-portal-plus/README.md). **Portal TV** `ripley` is excluded and refused before changing anything.)*

## Install

Meta Portal Go runs [Glassworks for Generic Android](../generic-android/README.md) (`dev.glassworks.generic_android`, `arm64-v8a`) over USB-C with no root or OS modification:

1. Stay signed in to your Meta account and open **Settings → Debug → ADB Enabled** (enter your PIN if asked).
2. Find the rubber insert **inside the handle on the back**. Slip a rigid flat edge under the lower lip and gently lift the insert out as shown in [Meta's setup photo](https://developers.meta.com/vr/documentation/android-apps/portal-setup/). Leave the base alone. Plug a USB-C data cable into the exposed port.
3. Open **[kiln.glassworks.dev/meta-portal-go](https://kiln.glassworks.dev/meta-portal-go)** in Chrome or Edge and click **Find device**. Because the Portal's **ADB Enabled** switch reportedly looks the same on and off, Kiln checks over USB whether ADB is actually active before continuing.
4. Pick the Portal Go in the browser list and tap **Allow** on its screen.

Before installing Glassworks, Kiln checks that the Portal can open Android Settings and verifies a saved copy of the original Home setting. If either check fails, installation stops. If Android won’t make Glassworks the home screen, Kiln tries to restore Meta Home and checks the result. Keep the USB cable connected until Kiln finishes. Meta's apps, account sign-in, battery and charging-dock behavior, screensaver setting, and package verifier stay untouched.

### Way back to stock

**Never factory reset to undo.** Losing Meta sign-in can remove the **Debug** menu.

To reach **Android settings** from Glassworks, tap the top-left corner five times within three seconds. Open the page named for your device and tap **Android settings**.

- **With a computer (Kiln Undo):** If the Portal Go restarted, ADB turned off again. Open Android Settings from the Glassworks menu, go to **Debug**, tap **ADB Enabled**, connect over USB-C, and run **Undo install** in Kiln. Kiln restores Meta's saved Home screen first and confirms it, drops device admin if an older install had it active, uninstalls Glassworks, and confirms the app is gone.
- **Without a computer:** Because this frame does not grant Device Admin, open Android Settings from the Glassworks menu and go to **Apps → Glassworks → Uninstall**. (If an earlier install did grant Device Admin, Glassworks' **Device** page also offers **Remove Glassworks** to drop admin and open Uninstall.)

### Known quirks

- **Hidden USB-C port:** On Portal Go, the USB-C data port sits behind a removable protective rubber cover. Keep the Portal Go charged or on its dock when not plugged into a computer.
- **Battery and charging dock:** Unlike the corded Meta Portal and Meta Portal+ frames, Meta Portal Go keeps battery diagnostics enabled (`mayHaveBattery = true`) and preserves standard Android dock detection (`Dock.IF_SEEN`) without altering system battery or power settings. Because `SleepMode.BACKLIGHT_OFF` keeps Android's display awake under a black overlay at brightness 0, battery drain while off the dock is expected to be higher than full suspend (untested on real hardware).
- **ADB turns off on restart:** Re-enable **Settings → Debug → ADB Enabled** whenever you reconnect over USB.
- **ADB Enabled toggle looks the same on and off:** Each tap flips it; Kiln verifies the ADB USB interface so you know when it's on.
- **Updates:** Update over USB with Kiln. Android 10 asks for a tap on Home Assistant updates, and Meta's package verifier is reported to block in-app updates (untested).
- **Screen off and face-presence wake:** Uses backlight-only sleep (`SleepMode.BACKLIGHT_OFF`, no Device Admin) so Meta's Smart Camera presence stays active, paired with ADB-granted `READ_LOGS` for clean-room presence wake (untested on Glassworks). A faint backlight glow may be visible in a pitch-dark room.
- **Camera pane:** Meta's presence service (`com.facebook.portal.aiservice`) holds exclusive camera access, so Kiln does not grant `CAMERA` and the Camera pane is not supported in this beta frame.
- **Microphones:** Far-field microphones are reported to be restricted to Meta-signed apps, so built-in Assist wake-word range may be short.

## Panes

| Pane | Support | Notes |
|---|---|---|
| Assist | Beta | Short microphone range without Meta-signed far-field access |
| Timers | Beta | Requires Assist |
| Sendspin | Beta | Built-in stereo speakers and woofer |
| Video | Beta | Built-in 10.1" display and speakers |
| Notifications | Beta | Standard Generic Android support |
| Bluetooth proxy | Beta | Keyed on ESPHome MAC without root (untested) |
| Diagnostics | Beta | Includes battery diagnostics; no CPU temperature sensor without root |
| Camera | Not supported | Meta's presence service holds the camera; not granted |
| Zigbee / Thread radio | Not supported | No built-in radio |
| Time zone | Not supported | Aqara S1 Plus only |
| Wall base | Not supported | Aqara S1 Plus only |
| Relay | Not supported | No built-in relay |

## Research notes

- [hardware.md](../meta-portal/research/hardware.md): Shared Meta Portal family hardware research (including Portal Go `terry`), codenames, quirks, and real-device verification checklist

## Files

- [`design/frame.json`](design/frame.json): Catalog data and 3D model definition
- [`design/installer.json`](design/installer.json): Kiln USB-debugging (`prepared`) install data
- [`installer/`](installer): Kiln installer wrapper (`@glassworks/meta-portal-go-installer`)
