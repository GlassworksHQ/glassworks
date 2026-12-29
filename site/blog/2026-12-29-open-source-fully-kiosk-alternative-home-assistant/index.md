---
title: "An open-source Fully Kiosk Browser alternative for Home Assistant"
date: 2026-12-29
author: "Eduardo"
summary: "Compare Glassworks and Fully Kiosk Browser for Home Assistant tablets: open-source licensing, local ESPHome control, Vitro rendering, and Android 6+."
draft: true
---

For years, if you asked how to turn an Android tablet into a Home Assistant wall panel, the default answer was Fully Kiosk Browser.

There is a good reason for that. Fully Kiosk Browser is reliable, it works on almost any Android tablet, and it gives you deep kiosk lockdown controls for whatever web page you want on the wall. Plenty of smart homes have run on it happily for years.

At the same time, Home Assistant users keep running into the same set of friction points: a closed-source app with a per-device Plus license for remote control and Home Assistant features, a separate integration or REST and MQTT setup just to dim the screen, and an Android system WebView that can feel sluggish or go stale on older tablets.

We built [Glassworks for Android](https://www.glassworks.dev/frames/generic-android) specifically for Home Assistant panels instead of general web kiosks. If you are looking for a free, open-source alternative, here is an honest look at where Fully Kiosk Browser still makes more sense, where Glassworks differs, and how to test Glassworks alongside your current setup without touching it.

## When Fully Kiosk Browser is still the better fit

Glassworks is opinionated on purpose. As we wrote in [our principles](../../../docs/principles.md), we are not building a general-purpose kiosk browser with hundreds of switches.

You should stick with Fully Kiosk Browser if:

- **Your tablet is not mainly for Home Assistant.** If you want to lock a tablet to a digital signage URL, a rotating playlist of arbitrary web pages, or a non-Home Assistant web app, Fully Kiosk Browser is built for that.
- **You rely on general Android kiosk lockdown features** outside Home Assistant, such as whitelisting other Android apps in a custom launcher or using Fully's cloud remote admin.
- **Your current wall panel already works well.** If your tablet wakes reliably, feels snappy, and you already paid for Plus, there is no rush to rebuild a working setup.

Glassworks only tries to do one job: turn an Android tablet or dedicated wall panel into a fast, local Home Assistant device.

## Where Glassworks differs

### Open source, with no per-device license or Plus paywall

Glassworks is free and open source on [GitHub](https://github.com/GlassworksHQ/glassworks). Glassworks Core (the kiosk shell, rendering engines, and panes) is licensed under **MPL-2.0**, and the standalone protocol libraries and frame apps are **MIT**.

There is no Plus tier, no per-tablet license key, no cloud backend, and no telemetry. Whether you run one kitchen tablet or five panels across the house, you get the same features locally.

### Local ESPHome control, with nothing to install in Home Assistant

Instead of polling a REST API, configuring MQTT, or installing a separate integration, Glassworks exposes your tablet to Home Assistant as one native **ESPHome** device on TCP port `6053`.

Open **Settings → Devices & services** in Home Assistant and adopt the discovered device. That single local connection gives Home Assistant:

- **Screen control:** A `light` entity for screen power and brightness (marked as `CONFIG` so room-wide "turn off the lights" calls skip the tablet), plus screen mode, idle timeout, auto brightness, zoom, and live dashboard switching.
- **Sensors and health:** Presence (proximity sensor or camera motion), ambient light, dock state on docking tablets, battery level and charging for smart-plug automations, Wi-Fi signal, and diagnostics.
- **Audio, voice, and alerts:** A built-in speaker entity for TTS and announcements, a Home Assistant Assist voice satellite with on-device wake word (microWakeWord), Music Assistant (Sendspin) and AirPlay audio, Bluetooth proxy, and rich dashboard notifications.

On Home Assistant 2026.11 and newer, the ESPHome connection automatically sets up Noise encryption using the Android Keystore, so you never have to copy a key by hand. The full entity list is in the [ESPHome reference](../../../docs/esphome.md).

### Native Vitro rendering (Beta), with automatic GeckoView fallback

Most kiosk apps load Home Assistant inside Android's built-in system WebView. On older or budget tablets, that WebView can be outdated, slow to wake, or heavy on RAM.

Glassworks never depends on the system WebView. In Browser mode it uses an embedded **GeckoView** engine. Alongside Browser mode, Glassworks includes **[Vitro](https://www.glassworks.dev/vitro) (Beta)**, a native Android renderer for the Home Assistant dashboard you already built.

Vitro connects straight to Home Assistant's WebSocket API in Kotlin and draws your Lovelace dashboard with native Android views and Canvas. You keep editing your cards in Home Assistant as usual, and nothing gets installed in Home Assistant:

- **Broad card coverage:** Vitro draws **68 built-in Home Assistant cards** (plus `iframe` in a browser island) and **34 popular HACS cards** natively, including most Mushroom cards, `custom:button-card`, Bubble Card buttons, separators, media players, and pop-ups, `mini-graph-card`, `mini-media-player`, `auto-entities`, `layout-card`, `swipe-card`, `stack-in-card`, `clock-weather-card`, and `bar-card`.
- **Automatic fallback:** If your view includes an unrecognized custom card or an option Vitro cannot match faithfully, only that card runs in an isolated loopback (`127.0.0.1`) GeckoView island, or the view hands off cleanly to Home Assistant's web frontend. If every card on a view draws natively, GeckoView never starts at all.
- **Measured on real hardware:** In [our Vitro benchmarks](https://www.glassworks.dev/blog/vitro), a 120-card, four-camera dashboard on a Google Pixel Tablet became ready to use in **0.22 seconds** in Vitro instead of **2.24 seconds** in the browser, while idle RAM dropped from **838 MB to 441 MB**. On a 930 MB Android 6 lululemon Studio Mirror that ran out of memory in the browser, Vitro opened a 50-card dashboard with a live camera in **0.50 seconds** (usable in **1.6 seconds**), peaking at **230 MB**.

Wall panels still default to Browser mode so you can opt in when you are ready. You can pick **Vitro (Beta)** during setup or switch anytime under **Settings → Home Assistant & dashboard**, and an automatic crash guard falls back to Browser mode if startup fails repeatedly ([Try Vitro guide](../../../docs/vitro.md)).

### Android 6+ support via the legacy build

Many wall tablets are older hardware pulled out of a drawer. Glassworks runs without root on Android 6 and newer:

- **Android 8 and newer** use the standard build (`dev.glassworks.generic_android`), with both 64-bit (`arm64-v8a`) and 32-bit (`armeabi-v7a`) APKs.
- **Android 6 and 7** use a dedicated **legacy build** (`dev.glassworks.generic_android.legacy`) on its own release channel, with a frozen browser engine locked strictly to your Home Assistant address. It has had less testing than the Android 8+ build, so expect a few rough edges, but it keeps older tablets usable without relying on an ancient system WebView.

If you later want a photo screensaver (from Home Assistant My media or an Immich album on Android 8+) or encrypted panel-to-panel and SIP intercom calls, Glassworks offers them as optional signed **Shards (beta)** installed on the panel instead of baking them into the core app.

### Guided browser setup with Kiln

You do not need command-line tools to install Glassworks:

- **Right on the tablet:** Open [Kiln on the tablet](https://kiln.glassworks.dev/android/tablet) to grab the APK directly, or use 1-tap Obtainium on Android 8+ from the [Generic Android guide](../../../frames/generic-android/README.md).
- **Guided USB setup:** Plug the tablet into a computer and open [Kiln on your computer](https://kiln.glassworks.dev/android) in Chrome or Edge. Kiln reads the tablet's Android version and CPU architecture (picking 32-bit or 64-bit automatically), checks the release `.sha256` hash, installs the app, grants Android permissions over WebUSB ADB (including **Install unknown apps** on Android 12+ so future updates from Home Assistant install hands-free), and hands off to `/setup` in your browser. For Android 6 or 7, open `kiln.glassworks.dev/android?apk=local` to install the legacy APK over USB, or download it directly on the tablet.

## Fully Kiosk Browser vs. Glassworks

| Area | Fully Kiosk Browser | Glassworks |
| --- | --- | --- |
| **Primary focus** | General-purpose Android web kiosk | Dedicated Home Assistant wall panels and tablets |
| **License and cost** | Closed source; per-device Plus license for remote control and HA features | Open source (MPL-2.0 core, MIT libraries and apps); free on every device |
| **Home Assistant control** | Fully Kiosk integration, REST API, or MQTT | Built-in local ESPHome device (port `6053`); nothing to install in HA |
| **Dashboard rendering** | Android system WebView | Embedded GeckoView, or **Vitro (Beta)** native Android rendering with automatic GeckoView fallback |
| **Older Android support** | Depends on the tablet's system WebView | Standard build for Android 8+; dedicated legacy build for Android 6 and 7 |
| **Voice, audio, and BLE** | Basic TTS and audio via kiosk commands | Assist satellite with on-device wake word, Sendspin and AirPlay audio, Bluetooth proxy |
| **Setup and updates** | Play Store or APK, configured in app or Remote Admin | Browser setup via Kiln, direct APK, or Obtainium; updates surface in HA under **Settings → Updates** |
| **Best fit** | Multi-site web kiosks, app whitelists, or existing Plus setups you are happy with | Home Assistant wall panels that want local ESPHome control, open source, and native dashboard performance |

## Try it alongside your current setup without committing

You do not need to uninstall Fully Kiosk Browser, wipe your tablet, or change anything in Home Assistant to test Glassworks.

1. **Check your dashboard first (optional).** Paste a view's YAML into the [Vitro compatibility checker](https://www.glassworks.dev/vitro#vitro-check). It runs locally in your browser and shows which cards draw natively and which fall back to GeckoView.
2. **Install Glassworks as a regular app.** Open [Kiln on the tablet](https://kiln.glassworks.dev/android/tablet) and install the APK for your Android version. No root is needed.
3. **Keep Fully Kiosk as your launcher while testing.** Open Glassworks, confirm your Home Assistant address, sign in, and pick your existing dashboard. When setup asks to make Glassworks your home screen or device admin, tap **Not now**.
4. **Test both the dashboard and ESPHome control.** In Home Assistant, open **Settings → Devices & services** and adopt the discovered ESPHome device. Toggle a light on the tablet, then dim the tablet's screen from Home Assistant on your phone. Next, tap the top-left corner of Glassworks five times, open **Settings → Home Assistant & dashboard**, switch **Vitro (Beta)** on, and tap **Restart now** to compare Browser mode and Vitro on the exact same view.
5. **Walk away cleanly if you prefer your old setup.** Close Glassworks, remove its ESPHome device in Home Assistant, and uninstall the app (if you turned on Device admin, disable it under Android's **Device admin apps** first). Nothing was added to Home Assistant, and Fully Kiosk Browser stays right where you left it.

If you decide to keep Glassworks on the wall, our [wall-panel setup guide](https://www.glassworks.dev/blog/android-tablet-home-assistant-wall-panel) walks through testing wake on approach, idle timeouts, and picking a mount. And if you hit a card that looks wrong or a tablet quirk we haven't seen yet, share it with us on [GitHub](https://github.com/GlassworksHQ/glassworks).
