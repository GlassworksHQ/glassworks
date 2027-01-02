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
  <a href="https://kiln.glassworks.dev/android">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-kiln-on-dark.svg">
      <img alt="Glassworks Kiln" src="https://www.glassworks.dev/brand/badge-kiln-on-light.svg" height="30">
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
  <a href="https://kiln.glassworks.dev/android">Install with Kiln</a> ·
  <a href="https://kiln.glassworks.dev/android/tablet">Download APK on device</a> ·
  <a href="#install-with-obtainium-android-8-no-computer">Install with Obtainium</a>
</p>

This folder defines the **Generic Android** frame (`design/frame.json`, [format](../README.md)), showcased at [glassworks.dev/frames/generic-android](https://www.glassworks.dev/frames/generic-android).

## Status

**Status: stable.** [Download Glassworks on your phone or tablet](https://kiln.glassworks.dev/android/tablet). It needs support for 32-bit or 64-bit ARM apps. Choose the standard build for Android 8 or newer and the legacy build for Android 6 or 7.

On a Google Pixel Tablet, dashboard loading, Home Assistant ESPHome adoption, automatic pane hiding, and in-place updates are all verified. Hardware testing for wake words, Sendspin audio, and the ambient light sensor is still underway.

**Tested devices:** the [Google Pixel Tablet](../google-pixel-tablet/README.md), tested by Glassworks on stock Android, the [Samsung Galaxy Tab A 10.1 (2016)](../samsung-galaxy-tab-a-10-1-2016/README.md), tested by the community on LineageOS, and the [Samsung Galaxy Tab A 10.1 (2019)](../samsung-galaxy-tab-a-10-1-2019/README.md), Wi-Fi, tested by the community on stock Android 11. Tried Glassworks on another device? Tell us how it went with a [device report](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml), even if everything worked: it's how a device becomes a tested device. If you installed with Kiln, **Tell us how it goes** on its Done screen sends one for you, without a GitHub account.

*(For reference, the Aqara S1 Plus APK also automatically falls back to generic behavior if installed on non-S1 hardware, naming itself after the device model and hiding unsupported panes.)*

### What the Generic Android app includes

The app bundles Glassworks Core with the hardware-neutral panes: **Assist** (with **Timers**), **Sendspin**, **Notifications**, **Bluetooth proxy**, **Camera**, and **Diagnostics**. Any pane whose required hardware is missing (such as a microphone, speaker, Bluetooth LE, or camera) is hidden automatically from setup, settings, the Manage page, and Home Assistant.

Both builds offer **Vitro (beta)**, which draws supported dashboard cards with Android views. Wall panels start with Browser. Pocket starts with Vitro. On a wall panel, choose during setup or in *Settings → Home Assistant & dashboard*. The legacy build has seen the least testing so far. [Try Vitro](../../docs/vitro.md) explains how to turn it on and off, and what happens if it fails.

Key behaviors to know on non-rooted Android tablets and phones:

- **Screen and sensors:** Uses Android's built-in proximity sensor (short-range hand wave, typically under 5 cm) and ambient light sensor when available. To wake the screen as someone walks up, enable the **Camera** pane for motion-based wake on approach (on a phone it works alongside the proximity sensor's hand wave), or simply let the screen sleep after your idle timeout and wake on touch. The screen stays awake until initial setup finishes and until you pick **Screen off** or **Dim** under **Settings → Screen → Sleep mode**.
- **Return to dashboard when idle** opens your saved dashboard when that timeout expires. If you saved a specific view, the tablet returns to that view. To pick up where you left off, turn this switch off under **Screen** on the tablet or in Manage. If **Sleep mode** is **Stay on**, the page stays open.
- **Screen lock warning:** If your Android device has a PIN, pattern, or password enabled, turning the screen off locks Android and requires unlocking on wake. Both Screen settings and the Manage page display an amber reminder explaining how to disable the lock screen or keep the display awake.
- **Changing Wi-Fi after setup:** **Settings → Network** and the Manage page can move the panel to another network, and it goes back to the old one on its own if the new one doesn't work. This needs Android to let the app add networks itself: Android 6–9, Android 10 with Glassworks allowed to draw over other apps, or Glassworks as the [device owner](#device-owner), with location access. On other devices the Network page says to change Wi-Fi in Android's settings ([details](../../docs/manage.md#changing-the-panels-wi-fi)).
- **Bluetooth proxy:** Without a root helper to read the Bluetooth adapter's hardware MAC, Home Assistant keys the scanner on the panel's ESPHome MAC.
- **Non-touch displays:** On touchless screens (like the lululemon Studio Mirror), high or critical notifications without a `timeout` or `tag` dismiss automatically after 2 minutes, and the Camera setup step stays in *Presence only* mode without blocking for touch input.
- **Intent security:** Configuration extras (`adb shell am start -n dev.glassworks.generic_android/dev.glassworks.MainActivity --es …`) require Android's `WRITE_SECURE_SETTINGS` permission (available to `adb shell` only). The launcher icon uses a separate alias that strips extras so other installed apps cannot modify Glassworks settings.

| Detail | S1 app on a tablet | Generic Android app |
|---|---|---|
| `applicationId` | `sh.edm.s1kiosk` | `dev.glassworks.generic_android` |
| Home Assistant model | `<Model> (Glassworks)` | `<Model> (Glassworks)` |
| Included panes | All S1 panes supported by hardware | Assist, Timers, Sendspin, Notifications, Video, Bluetooth proxy, Camera, Diagnostics |
| Presence & ambient light | None | Android proximity and light sensors |

Both apps keep separate data and keys, so both can coexist on a test device—just stop one (`adb shell am force-stop <package>`) before launching the other since both listen on ports `6053` and `8099`.

### The legacy build (Android 6 and 7)

Devices running Android 6 or 7 (API 23–25), including older tablets and the **lululemon Studio Mirror**, use a dedicated legacy build (`dev.glassworks.generic_android.legacy`). It runs a frozen browser engine locked strictly to your Home Assistant address ([why](../../docs/research/legacy-engine.md)), disables remote debugging, and follows its own release channel so it never conflicts with the modern Android 8+ app.

On the Manage page's Overview screen, the legacy build displays a **Legacy** badge next to the version number summarizing those security boundaries.

*(For contributors building locally: run `./gradlew :generic-android:assembleLegacy -Ps1Abi=arm64-v8a -PlegacyAbi=arm64-v8a`, keeping `-PlegacyAbi` matched to `-Ps1Abi`. Because Android Gradle Plugin applies core library desugaring module-wide, the legacy APK includes `desugar_jdk_libs` under GPL-2.0 with the Classpath exception—see `THIRD-PARTY-NOTICES.md`—while the modern Android 8+ APK contains no desugared library code.)*

The app automatically adapts to the device without requiring custom per-device code:

- **Orientation:** Follows Android's auto-rotate or user rotation lock (Kiln locks the Mirror to portrait at first boot), while recognized frames like the Pixel Tablet and the Galaxy Tab A 10.1 (2016 and 2019) use the orientation defined in their `frame.json`. You can override orientation anytime under **Screen → Rotation** on the device, in Manage, or via the disabled-by-default **Screen rotation** entity in Home Assistant.
- **Phone screens:** On a phone, setup and settings rearrange to fit, whichever way it's held. Held upright, setup shows its steps across the top and stacks its buttons. Settings opens on its list of pages and goes back to it with **‹ Settings** or the Back button.
- **Touchless setup:** When no touchscreen input device is detected, first-boot setup automatically switches to network setup from a phone or computer ([Set up over the network](../../docs/manage.md#set-up-over-the-network)).

The standard and legacy APKs get their updates from GitHub Releases. On Android 8 or newer, the [Google Play closed beta](#the-google-play-build) is a separate app.

## Hardware

| Component | Support |
|---|---|
| Radio | None |
| Presence | Built-in proximity sensor and front camera (if present) |
| Audio | Built-in microphone and speaker (if present) |
| Root | Not required |

## Install

Generic Android installs as a standard APK. Open `kiln.glassworks.dev/android` in Chrome or Edge, on a computer the device is plugged into. Kiln reads the device's Android version and processor before it writes anything, then takes the APK that fits from its newest release and checks it against the SHA-256 GitHub lists for it:

- **Android 8 or newer:** the standard build (`generic-android-v*`).
- **Android 6 or 7:** the legacy build (`generic-android-legacy-v*`, `dev.glassworks.generic_android.legacy`).

Both come as 64-bit (arm64-v8a) and 32-bit (armeabi-v7a) APKs. Some tablets with a 64-bit chip run only 32-bit apps, such as Samsung's own Android 8.1 on the Galaxy Tab A 10.1, and they get the 32-bit one. To install an APK you already have, such as a test build, open `kiln.glassworks.dev/android?apk=local` and pick the file.

Kiln's Generic Android recipe ([`installer/`](installer)) guides you through enabling USB debugging for your tablet's brand, then automatically:

1. Checks device compatibility (rejecting devices below Android 6 or devices with their own dedicated frame like the Aqara S1 Plus).
2. Installs or updates Glassworks in place.
3. Grants runtime permissions over adb (microphone, camera, overlay, secure settings, device admin) and verifies each grant.
4. Allows **Install unknown apps** on Android 12+ so future updates install silently ([Silent self-update](#silent-self-update-android-12)).
5. Sets Glassworks as the home screen and checks whether a screen lock PIN/password is active so it can warn you if unlocking will be required after sleep.
6. Hands off to network setup (`http://<panel>:8099/setup`).

For a [signed test build](../../docs/releasing.md#signed-test-builds-of-a-branch), choose `generic` or `legacy` (Android 6–7, including the first-generation Mirror) in **Actions → Generic test build**, or push `test-build/legacy--mirror-ble-scan` for legacy alone.
Download `glassworks-generic-test-<app>-<commit>` from the run and install the APK with `adb install -r <apk>`. The default `all` artifact, `glassworks-generic-test-<commit>`, includes both builds.

### Install with Obtainium (Android 8+, no computer)

If you use [Obtainium](https://obtainium.imranr.dev/) on your tablet or phone, tap below to import Glassworks with release and APK filters already configured:

**[Add Glassworks to Obtainium →](https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522dev.glassworks.generic_android%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252FGlassworksHQ%252Fglassworks%2522%252C%2522author%2522%253A%2522GlassworksHQ%2522%252C%2522name%2522%253A%2522Glassworks%2522%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522fallbackToOlderReleases%255C%2522%253Atrue%252C%255C%2522filterReleaseTitlesByRegEx%255C%2522%253A%255C%2522%255EGlassworks%2520for%2520generic%2520Android%2520%255C%255C%255C%255Cd%255C%2522%252C%255C%2522versionExtractionRegEx%255C%2522%253A%255C%2522%255Egeneric-android-v(%255C%255C%255C%255Cd%252B%255C%255C%255C%255C.%255C%255C%255C%255Cd%252B%255C%255C%255C%255C.%255C%255C%255C%255Cd%252B.*)%2524%255C%2522%252C%255C%2522matchGroupToUse%255C%2522%253A%255C%25221%255C%2522%252C%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522%255Eglassworks-generic-android-(%253F!legacy-).*%255C%255C%255C%255C.apk%2524%255C%2522%252C%255C%2522autoApkFilterByArch%255C%2522%253Atrue%257D%2522%257D)**

Because `GlassworksHQ/glassworks` publishes releases for several frames, the link pre-configures Obtainium to track only `generic-android-v*` releases (excluding legacy and dedicated-frame tags), extract the app version cleanly, and auto-select the `arm64-v8a` or `armeabi-v7a` APK for your device. Obtainium itself requires Android 8 or newer; Android 6–7 devices should use the legacy APK above.

### Without a computer: setup's This device step

If you sideload the APK directly on your tablet without using Kiln over USB, first-boot setup adds a **This device** step right after Panes so you can grant the two key Android roles with a tap:

| Setting | Button | What Android shows |
|---|---|---|
| **Home screen** | Make it the home screen | Android's Home app role prompt (Android 10+) or Home app settings screen |
| **Turn the screen off** | Let it turn the screen off | Android's Device Admin activation prompt, allowing Glassworks to sleep the display immediately when idle or when Home Assistant turns it off |

If you tap **Not now**, both options stay available anytime on the **Device** settings page. When Kiln configures both over adb, setup skips this step automatically.

**Uninstalling later:** If you made Glassworks the [device owner](#device-owner), release that role first. In Android Settings, search for **Device admin apps** and turn off Glassworks if it’s active. Then uninstall the app. Kiln’s **Undo** does both for the standard and legacy APKs, and shows you what to tap if the app can’t give up its device admin itself. Uninstall the Play version separately in Android.

## Choosing a wall mount

Look up the model number under **Settings → About tablet**. Tablets with the same screen size can have different button positions and charging ports. [Worm Pop Labs’ tablet mount finder](https://wormpoplabs.com/pages/tablet-mounts) is one place to check which mounts the vendor offers for your model.

Before mounting, try the tablet in its final orientation with the cable connected. Leave the power button accessible and the front camera clear if you use wake on approach.

## Updates

Updates arrive in Home Assistant under **Settings → Updates** just like on the Aqara S1 Plus ([Updates guide](../../docs/updates.md), [ESPHome App updates](../../docs/esphome.md#app-updates)). Each build tracks only its own GitHub release line so builds never overwrite one another:

| Build | GitHub release tag | APK assets (with `.sha256`) |
|---|---|---|
| Generic Android (Android 8+) | `generic-android-v1.2.3` | `glassworks-generic-android-arm64-v8a-1.2.3.apk`, `glassworks-generic-android-armeabi-v7a-1.2.3.apk` |
| Legacy build (Android 6–7) | `generic-android-legacy-v1.2.3` | `glassworks-generic-android-legacy-arm64-v8a-1.2.3.apk`, `…-armeabi-v7a-…` |
| Aqara S1 Plus | `aqara-s1-plus-v1.2.3` or `v1.2.3` | `s1-kiosk-1.2.3.apk`, `s1-kiosk-arm64-v8a-1.2.3.apk` |
| Google Play build (Android 8+, closed beta) | `generic-android-v1.2.3` for the matching release | Google Play handles installation and updates. The release’s `google-play-1.2.3.txt` tracks availability on the production track. |

You can opt into pre-releases by changing **Update channel** from **Stable** to **Beta** on the panel's Device settings page or the [Manage page](../../docs/manage.md). Switching back to Stable waits for a newer stable release rather than downgrading.

**Glassworks Pocket** (the phone mode) has no Home Assistant device, so it looks for updates itself: once a day while it's open, after the dashboard is on screen, or with **Check for updates** in its settings. A newer version shows as an **Update Glassworks** button in Vitro's sidebar and at the top of Pocket's settings. With **Drawn by: Browser**, it's only in the settings. Nothing downloads before you tap, and where the connection may charge for data, Pocket says the size first. Android asks to allow installs from Glassworks the first time, and may ask again before each install. Glassworks closes while Android installs the update. Open it again, and it's back on the same dashboard. A beta gets newer betas until a newer stable version is out; a stable version gets only stable ones, unless you picked **Beta** while the app was a wall panel.

Without a root update daemon, Generic Android installs updates via Android's `PackageInstaller`. Three paths allow hands-free updates without tapping the screen:

| Method | Android version | One-time setup |
|---|---|---|
| **Silent self-update** | Android 12+ | Allow **Install unknown apps** for Glassworks |
| **Device owner** | Android 8.0+ | Run `dpm set-device-owner` over adb on a device with no accounts |
| **Privileged system app** | Android 6.0+ | Automatic when Kiln flashes the legacy build into `/system/priv-app` (lululemon Mirror) |

Without one of those enabled, Android prompts for a confirmation tap on the screen. Check Home Assistant's **Silent updates** sensor (or the panel's Device page) to see your current status ([esphome.md](../../docs/esphome.md#silent-updates)).

*(Note: The adb commands below use `dev.glassworks.generic_android`. If you are running the S1 APK on a tablet, substitute `sh.edm.s1kiosk/.AdminReceiver` and `sh.edm.s1kiosk/.improv.ImprovActivity`.)*

### Silent self-update (Android 12+)

On Android 12 and newer, Glassworks requests silent self-updates automatically when:

1. **Install unknown apps** is enabled for Glassworks (*Settings → Apps → Glassworks → Install unknown apps*, or `adb shell appops set dev.glassworks.generic_android REQUEST_INSTALL_PACKAGES allow`). Kiln sets this automatically during USB setup unless you opt out.
2. The new APK targets a recent enough Android API level for the device's OS version (Android requires `targetSdk` ≥ 29 on Android 12, 30 on 13, 31 on 14, 33 on 15, 34 on 16, and 35 on 17). Glassworks currently targets API 35, covering everything through Android 17 ([releasing.md](../../docs/releasing.md#raising-targetsdk)).

### Device owner

Making Glassworks the Android **device owner** enables silent updates on any Android version from 8.0 onward and grants tighter kiosk control. Android only allows setting a device owner when the device has **no Google or user accounts** and a single user profile (for example, right after a factory reset):

```sh
adb shell dpm set-device-owner dev.glassworks.generic_android/dev.glassworks.AdminReceiver
adb shell dumpsys device_policy | grep -A3 "Device Owner"

# To undo later (dpm remove-active-admin does not work on release builds):
adb shell am start -n dev.glassworks.generic_android/dev.glassworks.provisioning.ImprovActivity --ez release_device_owner true
```

While active, Android Settings notes the device is managed and prevents uninstalling Glassworks until you release device owner using the command above. See [docs/onboarding.md](../../docs/onboarding.md#device-owner-optional) for additional notes.

### The Google Play build

The Google Play closed beta for Android 8 or newer uses a separate app, `dev.glassworks.play` (the `play` build type, #1499). See [the README](../../README.md) for the tester group and opt-in links.

Play's policy bans an app installing its own updates, so this build has none of that. It has no Install unknown apps,
no Silent updates and no Update channel (Play has its own testing tracks), and Android's privileged-app permissions
are taken out. Glassworks Pocket's own updater isn't compiled into it. Home Assistant's update card still shows a new version, with its notes, once Play serves it:
the release carries `google-play-<version>.txt`, which the release side adds when Play's production track has that
version. Install there wakes the screen and opens Glassworks in Google Play on the panel, where someone taps Update.
Play also updates it on its own, but usually not while it's on screen, which a panel almost always is.

It's its own app beside `dev.glassworks.generic_android`, with Play's signing key, so neither installs over the
other. To move from one to the other, uninstall the first and set the new one up again. It targets API 36, as Play
asks of new apps; the GitHub builds stay at 35 for now ([releasing.md](../../docs/releasing.md#google-play)).

### The legacy build's id

All Android 6–7 devices—including the lululemon Studio Mirror—share the single package ID `dev.glassworks.generic_android.legacy`. Keeping one unified legacy release line avoids duplicating releases and bug fixes while letting Kiln's Mirror recipe verify the package ID before flashing into `/system/priv-app` (where the package ID is permanent and privileged permissions are fixed at install time). Every legacy build declares `INSTALL_PACKAGES`, `REBOOT`, and `WRITE_SECURE_SETTINGS`, verified by `GenericAppTest`.

## Signing

Generic Android uses its own dedicated release signing key (`CN=Glassworks, O=GlassworksHQ`, RSA 4096, SHA-256 `564d1367c4eafeac81e80b5b51d4db090a5df9b615d5aa46a83c4c33d5c67caa`), shared by both `dev.glassworks.generic_android` and `.legacy` and kept separate from the S1 Plus release key. Both official releases ([release.yml](../../.github/workflows/release.yml)) and signed test builds ([generic-test-build.yml](../../.github/workflows/generic-test-build.yml)) sign with this key, and CI verifies the certificate fingerprint against [`tools/release/generic-release-cert.sha256`](../../tools/release/generic-release-cert.sha256) so updates always install cleanly in place.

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
| Zigbee / Thread radio | Not supported | No supported built-in radio |
| Time zone | Not supported | Aqara S1 Plus only |
| Diagnostics | Stable | Included in both builds (no CPU temperature sensor without a frame-defined thermal zone) |
| Bluetooth proxy | Depends on device | Requires Bluetooth LE; included in both builds |
| Notifications | Stable | Included in both builds, with [live activities](../../docs/notifications.md#live-activities) and [dashboard cards in a notification](../../docs/notifications.md#show-dashboard-cards-in-a-notification) |
| Video | Depends on device | Requires a speaker. Plays a link from Home Assistant or a phone (FCast): video full screen, audio as a small pill at the bottom (on a touchscreen, tap it for controls); off by default |
| Camera | Depends on device | Requires a camera; included in both builds |
| Wall base | Not supported | Aqara S1 Plus only |
| Relay | Not supported | Requires a frame with a relay driver |

Panes without an explicit override in `frame.json` derive their compatibility automatically from device hardware capabilities ([how it works](../README.md#the-panes-a-frame-runs)).

## Tests

App-specific unit tests live in `GenericAppTest` (`:generic-android`). Across the broader core, CI runs `CoreConformanceTest` on Android emulators at API 23 (legacy), 26, 29, and 34 ([core-emulators.yml](../../.github/workflows/core-emulators.yml)).

## Research notes

- [device-admin-undo.md](research/device-admin-undo.md): Why Undo needs the app or someone in Settings to turn its device admin off
- [kiln-install.md](research/kiln-install.md): ADB command compatibility across Android versions and pre-debugging USB brand detection
- [screen-lock.md](research/screen-lock.md): Detecting PIN, pattern, or password locks over adb without root

## Files

- [`design/frame.json`](design/frame.json): Catalog data and 3D model definition
- [`android/`](android): Gradle app module (`:generic-android`)
- [`installer/`](installer): Kiln WebUSB installer recipe
- [`budgets.json`](budgets.json): Per-ABI and per-pane APK size budgets ([docs/size.md](../../docs/size.md#budgets))
