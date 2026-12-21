<p align="center">
  <a href="https://www.glassworks.dev/frames/generic-android">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-generic-android-on-dark.svg">
      <img alt="Generic Android, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-generic-android-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Generic Android</h1>

<p align="center">
  <b>Any Android device, installed as a standard app with no root required</b><br>
  Glassworks Core plus every pane your hardware supports—great for tablets, old phones, and off-the-shelf Android panels.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
    <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-stable-on-dark.svg">
    <img alt="Status: stable" src="https://www.glassworks.dev/brand/badge-status-stable-on-light.svg" height="30">
  </picture>
  <a href="https://github.com/orgs/GlassworksHQ/projects/1">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-roadmap-on-dark.svg">
      <img alt="Roadmap" src="https://www.glassworks.dev/brand/badge-roadmap-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://www.glassworks.dev/frames/generic-android">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/frames/generic-android/clarity-on-dark.svg">
      <img alt="Clarity" src="https://www.glassworks.dev/frames/generic-android/clarity-on-light.svg" height="30">
    </picture>
  </a>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/frames/generic-android">Frame page on glassworks.dev</a> ·
  <a href="#install-with-obtainium-android-10-no-computer">Install with Obtainium</a>
</p>

This folder defines the **Generic Android** frame (`design/frame.json`, [format](../README.md)), showcased at [glassworks.dev/frames/generic-android](https://www.glassworks.dev/frames/generic-android).

## Status

**Status: stable.** Glassworks installs on any Android 10+ tablet or phone as a standard APK, from a computer over adb or on the device with Obtainium. On a Google Pixel Tablet, dashboard loading, Home Assistant ESPHome adoption and automatic pane hiding have all been verified.

**Tested devices:** the [Google Pixel Tablet](../google-pixel-tablet/README.md), tested by Glassworks on stock Android, and the [Samsung Galaxy Tab A 10.1 (2016)](../samsung-galaxy-tab-a-10-1-2016/README.md), tested by the community on LineageOS. Tried Glassworks on another device? Tell us how it went with a [device report](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml), even if everything worked: it's how a device becomes a tested device. If you installed with Kiln, **Tell us how it goes** on its Done screen sends one for you, without a GitHub account.

### What the Generic Android app includes

The app bundles Glassworks Core with the hardware-neutral panes: **Assist** (with **Timers**), **Sendspin**, **Notifications**, **Bluetooth proxy**, **Camera**, and **Diagnostics**. Any pane whose required hardware is missing (such as a microphone, speaker, Bluetooth LE, or camera) is hidden automatically from setup, settings, the Manage page, and Home Assistant.

The app offers **Vitro (Beta)**, which draws supported dashboard cards with Android views. Choose it in *Settings → Home Assistant & dashboard*. Browser stays the default. [Try Vitro](../../docs/vitro.md) explains how to turn it on and off, and what happens if it fails.

Key behaviors to know on non-rooted Android tablets and phones:

- **Screen and sensors:** Uses Android's built-in proximity sensor (short-range hand wave, typically under 5 cm) and ambient light sensor when available. To wake the screen as someone walks up, enable the **Camera** pane for motion-based wake on approach (on a phone it works alongside the proximity sensor's hand wave), or simply let the screen sleep after your idle timeout and wake on touch. The screen stays awake until initial setup finishes and until you configure an idle timeout under **Settings → Screen → Turn off when idle**.
- **Return to dashboard when idle** opens your saved dashboard when that timeout expires. If you saved a specific view, the tablet returns to that view. To pick up where you left off, turn this switch off under **Screen** on the tablet or in Manage. If **Turn off when idle** is set to **Never**, the page stays open.
- **Screen lock warning:** If your Android device has a PIN, pattern, or password enabled, turning the screen off locks Android and requires unlocking on wake. Both Screen settings and the Manage page display an amber reminder explaining how to disable the lock screen or keep the display awake.
- **Bluetooth proxy:** Without a root helper to read the Bluetooth adapter's hardware MAC, Home Assistant keys the scanner on the panel's ESPHome MAC.
- **Non-touch displays:** On touchless screens, high or critical notifications without a `timeout` or `tag` dismiss automatically after 2 minutes.
- **Intent security:** Configuration extras (`adb shell am start -n dev.glassworks.generic_android/dev.glassworks.MainActivity --es …`) require Android's `WRITE_SECURE_SETTINGS` permission (available to `adb shell` only). The launcher icon uses a separate alias that strips extras so other installed apps cannot modify Glassworks settings.

The app automatically adapts to the device without requiring custom per-device code:

- **Orientation:** Follows Android's auto-rotate or user rotation lock, while recognized frames like the Pixel Tablet and the Galaxy Tab A 10.1 (2016) use the orientation defined in their `frame.json`. You can override orientation anytime under **Screen → Rotation** on the device, in Manage, or via the disabled-by-default **Screen rotation** entity in Home Assistant.
- **Phone screens:** On a phone, settings rearrange to fit, whichever way it's held. Settings opens on its list of pages and goes back to it with **‹ Settings** or the Back button.

## Hardware

| Component | Support |
|---|---|
| Radio | None |
| Presence | Built-in proximity sensor and front camera (if present) |
| Audio | Built-in microphone and speaker (if present) |
| Root | Not required |

## Install

Generic Android installs as a standard APK on Android 10 or newer. Download the newest `generic-android-v*` release from [GitHub Releases](https://github.com/GlassworksHQ/glassworks/releases). Each release has one APK per architecture, each with a `.sha256` file: `glassworks-generic-android-arm64-v8a-<version>.apk` for most devices from the last several years, and `armeabi-v7a` for older 32-bit ones.

Turn on **USB debugging** in the device's developer options, connect it to a computer with [adb](https://developer.android.com/tools/adb), and run:

```sh
adb install -r glassworks-generic-android-arm64-v8a-<version>.apk
```

`-r` installs over an existing copy and keeps its settings. Then open Glassworks and follow [Getting started](../../docs/getting-started.md#2-connect-it-to-home-assistant). To check a download, compare its SHA-256 with the one in the release's `.sha256` file.
To test an unreleased branch, grab the APK from the `glassworks-generic-test-<commit>` artifact produced by [generic-test-build.yml](../../.github/workflows/generic-test-build.yml) and run `adb install -r <apk>`.

### Install with Obtainium (Android 10+, no computer)

If you use [Obtainium](https://obtainium.imranr.dev/) on your tablet or phone, tap below to import Glassworks with release and APK filters already configured:

**[Add Glassworks to Obtainium →](https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522dev.glassworks.generic_android%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252FGlassworksHQ%252Fglassworks%2522%252C%2522author%2522%253A%2522GlassworksHQ%2522%252C%2522name%2522%253A%2522Glassworks%2522%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522fallbackToOlderReleases%255C%2522%253Atrue%252C%255C%2522filterReleaseTitlesByRegEx%255C%2522%253A%255C%2522%255EGlassworks%2520for%2520generic%2520Android%2520%255C%255C%255C%255Cd%255C%2522%252C%255C%2522versionExtractionRegEx%255C%2522%253A%255C%2522%255Egeneric-android-v(%255C%255C%255C%255Cd%252B%255C%255C%255C%255C.%255C%255C%255C%255Cd%252B%255C%255C%255C%255C.%255C%255C%255C%255Cd%252B.*)%2524%255C%2522%252C%255C%2522matchGroupToUse%255C%2522%253A%255C%25221%255C%2522%252C%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522%255Eglassworks-generic-android-(%253F!legacy-).*%255C%255C%255C%255C.apk%2524%255C%2522%252C%255C%2522autoApkFilterByArch%255C%2522%253Atrue%257D%2522%257D)**

Because `GlassworksHQ/glassworks` publishes releases for several frames, the link pre-configures Obtainium to track only `generic-android-v*` releases (excluding legacy and dedicated-frame tags), extract the app version cleanly, and auto-select the `arm64-v8a` or `armeabi-v7a` APK for your device. Obtainium itself requires Android 8 or newer; Android 6–7 devices should use the legacy APK above.

### Uninstalling

Android prevents uninstalling an app while it is an active device admin. Open Android's Settings, search for **Device admin apps**, and turn off Glassworks first. If Glassworks is the device owner, release that first (see [Device owner](#device-owner)).

## Choosing a wall mount

Look up the model number under **Settings → About tablet**. Tablets with the same screen size can have different button positions and charging ports. [Worm Pop Labs’ tablet mount finder](https://wormpoplabs.com/pages/tablet-mounts) is one place to check which mounts the vendor offers for your model.

Before mounting, try the tablet in its final orientation with the cable connected. Leave the power button accessible and the front camera clear if you use wake on approach.

## Updates

Glassworks has no in-app updater, and Home Assistant does not install updates for it. Install a newer release the same way you installed the first one, with `adb install -r` or Obtainium ([Updating and removing](../../docs/updates.md)). Settings, the Home Assistant sign-in and the dashboard carry over.

Each build tracks only its own GitHub releases:

| Build | GitHub release tag | APK assets (with `.sha256`) |
|---|---|---|
| Generic Android (Android 10+) | `generic-android-v1.2.3` | `glassworks-generic-android-arm64-v8a-1.2.3.apk`, `glassworks-generic-android-armeabi-v7a-1.2.3.apk` |

### Device owner

Making Glassworks the Android **device owner** is optional. It lets Glassworks lock the screen and change settings without asking, and the Manage page's **Reboot** needs it (or a system app). Android only allows setting a device owner when the device has **no Google or other user accounts**, so do it on a freshly reset or account-free device:

```sh
adb shell dpm set-device-owner dev.glassworks.generic_android/dev.glassworks.AdminReceiver
adb shell dumpsys device_policy | grep -A3 "Device Owner"
```

While it is active, Android Settings notes that the device is managed and prevents uninstalling Glassworks. `dpm remove-active-admin` does not work on release builds, so release it by starting Glassworks with the `remove_admin` extra:

```sh
adb shell am start -n dev.glassworks.generic_android/dev.glassworks.MainActivity --ez remove_admin true
```
## Signing

Generic Android uses its own dedicated release signing key (`CN=Glassworks, O=GlassworksHQ`, RSA 4096, SHA-256 `564d1367c4eafeac81e80b5b51d4db090a5df9b615d5aa46a83c4c33d5c67caa`). Releases are signed with it ([docs/releasing.md](../../docs/releasing.md)), and its certificate fingerprint is in [`tools/release/generic-release-cert.sha256`](../../tools/release/generic-release-cert.sha256), so updates install in place.

Local release signing reads environment variables (if none are set, Gradle builds an unsigned APK):

| Environment variable | Purpose |
|---|---|
| `GENERIC_KEYSTORE_FILE` | Path to the PKCS12 keystore |
| `GENERIC_KEYSTORE_PASSWORD`, `GENERIC_KEY_ALIAS`, `GENERIC_KEY_PASSWORD` | Keystore password, alias (`glassworks`), and key password (must match for PKCS12) |
| `GENERIC_REQUIRE_RELEASE_SIGNING=true` | Fail the build instead of producing an unsigned APK if credentials are missing |

## Panes

| Pane | Support | Notes |
|---|---|---|
| Assist | Depends on device | Requires a microphone |
| Timers | Depends on device | Requires Assist |
| Sendspin | Depends on device | Requires a speaker |
| Diagnostics | Stable | Included in both builds (no CPU temperature sensor without a frame-defined thermal zone) |
| Bluetooth proxy | Depends on device | Requires Bluetooth LE; included in both builds |
| Notifications | Stable | Included in both builds |
| Video | Depends on device | Requires a speaker. Plays a link from Home Assistant or a phone (FCast): video full screen, audio as a glow along the bottom edge (on a touchscreen, pull it up for the controls); off by default |
| Camera | Depends on device | Requires a camera; included in both builds |

Panes without an explicit override in `frame.json` derive their compatibility automatically from device hardware capabilities ([how it works](../README.md#the-panes-a-frame-runs)).

## Tests

App-specific unit tests live in `GenericAppTest` (`:generic-android`). Across the broader core, CI runs `CoreConformanceTest` on Android emulators at API 23 (legacy), 26, 29, and 34 ([core-emulators.yml](../../.github/workflows/core-emulators.yml)).

## Files

- [`design/frame.json`](design/frame.json): Catalog data and 3D model definition
- [`android/`](android): Gradle app module (`:generic-android`)
- [`budgets.json`](budgets.json): Per-ABI and per-pane APK size budgets ([docs/size.md](../../docs/size.md#budgets))
