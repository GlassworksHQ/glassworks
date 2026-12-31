<p align="center">
  <a href="https://www.glassworks.dev/frames/meta-portal-plus">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-meta-portal-plus-on-dark.svg">
      <img alt="Meta Portal+, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-meta-portal-plus-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Meta Portal+</h1>

<p align="center">
  <b>14" tilting tabletop smart display on a fabric speaker base, running Glassworks with no root</b><br>
  Stock Android 9–10 over USB-C, keeping your Meta account, stock launcher, and apps intact.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/meta-portal-plus">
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
  <a href="https://www.glassworks.dev/frames/meta-portal-plus">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/meta-portal-plus">Install with Kiln</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

This folder defines the **Meta Portal+** device frame (`design/frame.json`, [format](../README.md)), showcased at [glassworks.dev/frames/meta-portal-plus](https://www.glassworks.dev/frames/meta-portal-plus). For 8" Portal Mini and 10" Portal picture-frame models, see [Meta Portal](../meta-portal/README.md). For the battery-powered 10" Portal Go, see [Meta Portal Go](../meta-portal-go/README.md).

## Status

**Status: beta (unverified on a Glassworks bench unit).** Hardware properties and firmware quirks come from Meta's developer setup documentation and community writeups ([hardware.md](../meta-portal/research/hardware.md)). If you install Glassworks on a Meta Portal+, let us know how it goes with a [device report](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml).

### Supported models

| Model | `ro.product.device` | Android | Screen |
|---|---|---|---|
| **Portal+ (14", 2nd gen)** *(3D model shown)* | `cipher` | Android 10 (API 29) | 2160 × 1440 (3:2) |
| **Portal+ (15.6", 1st gen)** *(rotating body)* | `ohana` | Android 9 (API 28) | 1920 × 1080 |

*(For 8" Portal Mini `atlas` and 10" Portal `omni`/`aloha`, use [Meta Portal](../meta-portal/README.md). For battery-powered Portal Go `terry`, use [Meta Portal Go](../meta-portal-go/README.md). **Portal TV** `ripley` is excluded and refused before any write.)*

## Install

Meta Portal+ runs [Glassworks for Generic Android](../generic-android/README.md) (`dev.glassworks.generic_android`, `arm64-v8a`) over USB-C with no root or OS modification:

1. Stay signed in to your Meta account and open **Settings → Debug → ADB Enabled** (enter your PIN if asked).
2. Connect a USB-C data cable to the rear port. On the 14″ model, it’s just above the power jack on the speaker base. Open **[kiln.glassworks.dev/meta-portal-plus](https://kiln.glassworks.dev/meta-portal-plus)** in Chrome or Edge.
3. Click **Find device**. Because the Portal+'s **ADB Enabled** switch reportedly looks the same on and off, Kiln checks over USB whether ADB is actually active before continuing.
4. Pick the Portal+ in the browser list and tap **Allow** on its screen.

Before installing Glassworks, Kiln checks that the Portal can open Android Settings and verifies a saved copy of the original Home setting. If either check fails, installation stops. If Android won’t make Glassworks the home screen, Kiln tries to restore Meta Home and checks the result. Keep the USB cable connected until Kiln finishes. Meta's apps, account sign-in, screensaver setting, and package verifier stay untouched.

### Way back to stock

**Never factory reset to undo.** Losing Meta sign-in can remove the **Debug** menu.

To reach **Android settings** from Glassworks, tap the top-left corner five times within three seconds. Open the page named for your device and tap **Android settings**.

- **With a computer (Kiln Undo):** If the Portal+ restarted, ADB turned off again. Open Android Settings from the Glassworks menu, go to **Debug**, tap **ADB Enabled**, then run **Undo install** in Kiln. Kiln restores Meta's saved Home screen first and confirms it, drops device admin if an older install had it active, uninstalls Glassworks, and confirms the app is gone.
- **Without a computer:** Because this frame does not grant Device Admin, open Android Settings from the Glassworks menu and go to **Apps → Glassworks → Uninstall**.

### Known quirks

- **ADB turns off on restart:** Re-enable **Settings → Debug → ADB Enabled** whenever you reconnect over USB.
- **Screen off and face-presence wake:** Uses backlight-only sleep (`SleepMode.BACKLIGHT_OFF`, no Device Admin) so Meta's Smart Camera presence stays active, paired with ADB-granted `READ_LOGS` for clean-room presence wake (untested).
- **Camera pane:** Meta's presence service (`com.facebook.portal.aiservice`) holds exclusive camera access, so Kiln does not grant `CAMERA` and the Camera pane is not supported.
- **Microphones:** Far-field microphones are reported to be restricted to Meta-signed apps, and Meta's background voice service (`com.millennium`) on Portal+ is reported to hold the microphone unless disabled; Glassworks leaves vendor packages untouched.
- **14" 2nd gen (`cipher`) orientation:** Fixed landscape tilting arm. Glassworks leaves rotation as Android sets it (`Orientation.ANY`).

## Research notes

- [hardware.md](../meta-portal/research/hardware.md): Shared Meta Portal family hardware research, codenames, quirks, and real-device verification checklist

## Files

- [`design/frame.json`](design/frame.json): Catalog data and 3D model definition
- [`design/installer.json`](design/installer.json): Kiln USB-debugging (`prepared`) install data
- [`installer/`](installer): Kiln installer wrapper (`@glassworks/meta-portal-plus-installer`)
