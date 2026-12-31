# Why Glassworks

<a href="https://www.glassworks.dev/brand#parts"><picture><source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-core-on-dark.svg"><img alt="Glassworks Core" src="https://www.glassworks.dev/brand/badge-core-on-light.svg" height="30"></picture></a>

Glassworks is an open-source Android app that can draw your existing Home Assistant dashboard with native controls. On a wall panel, it also gives Home Assistant access to the hardware. The same sensor that wakes the screen when you walk up can turn on your hallway lights.

- **For a dedicated display**, [see what one panel can do](#what-can-a-single-panel-do) or [set up a wall panel](getting-started.md).
- **For a phone or tablet you carry**, [try Glassworks Pocket](#can-i-try-it-on-my-phone) in the Android 1.3 beta.

## Can I keep my existing Home Assistant dashboard?

Yes. Sign in, pick a dashboard and keep editing it in Home Assistant. There's nothing extra to install on your server.

Wall panels start in **Browser**, which opens Home Assistant's web interface inside Glassworks. **Vitro (beta)** draws supported cards directly on Android, including many Mushroom and Bubble Card controls. It uses your Home Assistant theme, fonts, and supported card-mod styles.

<img src="https://www.glassworks.dev/dashboards/examples/lake-house/dusk.jpg" alt="The Lake House dashboard at dusk, with five lit windows reflected in the water, room temperatures, and music controls." width="1620" height="1080">

*In [Lake House](https://www.glassworks.dev/dashboards/lake-house), tap a window to switch the light in that room. This Vitro preview uses sample data on an Android emulator.*

Some cards or entire views still need a browser. You can [switch between Browser and Vitro](vitro.md) without changing your dashboard. To see which cards Vitro can draw, paste your dashboard YAML into the [compatibility checker](https://www.glassworks.dev/vitro#vitro-check). It runs locally in your browser.

### How long until I can use the dashboard?

We opened the same dashboard with 120 cards and four live cameras on each device. These are the median times until the dashboard was ready to use, measured over three runs.

<!-- check-status: some frames -->
| Device | Browser | Vitro |
|---|---:|---:|
| Aqara S1 Plus | 41.9 s | **2.4 s** |
| Shelly Wall Display XL | 32.4 s | **2.6 s** |
| Google Pixel Tablet | 2.24 s | **0.22 s** |

The [December 2026 Clarity tests](https://www.glassworks.dev/blog/vitro) used built-in cards. Your results depend on your device and which cards need a browser.

## Can I try it on my phone?

Yes, on an Android phone or personal tablet running Android 8 or newer. **Pocket** is a mode inside Glassworks. It starts with Vitro, so you can open a fully supported view without waiting for the Home Assistant web interface to load. Your home screen stays as it is.

**Pocket is in the GitHub 1.3 beta.** The 1.2 stable download and the Google Play closed beta don't include it. If you upgrade from 1.2.0, you can't downgrade in place.

1. Download the standard APK from the [1.3.0-beta.1 release on GitHub](https://github.com/GlassworksHQ/glassworks/releases/tag/generic-android-v1.3.0-beta.1). Most phones use `arm64-v8a`.
2. On a fresh install, choose **Pocket**, sign in to Home Assistant and pick your dashboard.
3. To try the same dashboard in the browser, open **Glassworks** in the sidebar and change **Drawn by** to **Browser**. The app restarts.

You can switch between homes and use your Home Assistant remote address when you're away. Pocket stops when you leave the app. Keep Home Assistant Companion for notifications, location and phone sensors.

## What can I do with the hardware I already own?

**An Android 8+ tablet or spare phone** can become a wall panel without root. [Download the app on the device](https://kiln.glassworks.dev/android/tablet) or [set it up over USB](https://kiln.glassworks.dev/android). Depending on the hardware, you can wake the screen with the camera or use the panel as a Bluetooth proxy.

**An older Android 6 or 7 tablet** needs the [legacy build](../frames/generic-android/README.md). Its browser is restricted to your Home Assistant address. Vitro has had less testing on these devices. Pocket and add-ons aren't available.

**A wall switch, intercom or smart mirror** needs a model-specific guide. Find your exact model in [supported devices](https://www.glassworks.dev/frames) and check what works, what installation changes and [how to get back to stock](updates.md) before opening [Kiln](https://kiln.glassworks.dev), the browser installer. Some installation methods permanently replace the original software.

Glassworks requires Android 6 or newer and support for ARM apps. It doesn't run on iPhones, iPads or x86-only tablets.

## What can a single panel do?

Home Assistant discovers the panel as [one ESPHome device](esphome.md). What you can do depends on the hardware and which features you turn on.

- **Set a pasta timer.** Ask [Assist](voice-and-timers.md) while your hands are full. The countdown appears over your dashboard.
- **Play music in sync.** Add the panel to a [Music Assistant speaker group](sendspin.md). Its music fades back in after Assist answers, still in sync with the other rooms. You can also [play audio from an iPhone](airplay.md).
- **Leave your photos up.** In the 1.3 beta, tap a light switch over your [Immich photos](https://www.glassworks.dev/shards/photos) without closing the screensaver. Choose a dashboard view that Vitro can draw entirely on its own.
- **Answer the door.** Use [Intercom](https://www.glassworks.dev/shards/intercom) to call another panel or answer a SIP doorbell. With Intercom 1.1, a button on the call screen can run a Home Assistant automation to turn on the porch light.
- **Use the radio inside a light switch.** The Aqara S1 Plus can be your [Zigbee coordinator or Thread border router](../frames/aqara-s1-plus/docs/radio-guide.md), one role at a time. If Home Assistant goes offline, the screen still controls lights wired to the switch.
- **Check on the laundry.** In the 1.3 beta, a Home Assistant automation can show the washer's progress in a [live badge](notifications.md) over your dashboard or screensaver.

Have several panels? The [Manage page](manage.md) in the 1.3 beta lets you copy settings between them and control a screen with permission. You can start [panel updates](updates.md) from Home Assistant under **Settings → Updates**.

<a id="how-glassworks-compares"></a>

## Which app should I choose?

| Option | When to choose it |
|---|---|
| **[Home Assistant Companion](https://companion.home-assistant.io/docs/core/)** | You want one everyday app for your dashboard, notifications, widgets and phone sensors on Android or iOS. |
| **Glassworks** | You want to keep editing your dashboard in Home Assistant and let Vitro (beta) draw supported cards natively on Android. You can also bring a supported panel's sensors, relays and radios into Home Assistant. |
| **[Kiosk Satellite](https://github.com/jxlarrea/kiosk-satellite)** | You want a profile for each person in the house or prefer to build a [native dashboard in Kiosk Satellite's editor](https://github.com/jxlarrea/kiosk-satellite/blob/main/docs/native-dashboards.md). It can also show your existing Home Assistant dashboard in a browser. |
| **[Fully Kiosk Browser](https://www.home-assistant.io/integrations/fully_kiosk/)** | You want detailed control over what a tablet can do in kiosk mode. Home Assistant's integration uses Remote Admin, a paid PLUS feature you can test with a watermark. |
| **ESPHome LVGL or openHASP** | You're building a dedicated interface for a small ESP32 screen. |

Glassworks and Kiosk Satellite both support photo screensavers, intercom calls, voice control, and synchronized music playback.

## What can I build on top of Glassworks?

**An automation.** Start with a [blueprint](blueprints.md) to dim every panel at bedtime. For scripts that manage several panels, see the [local Manage API](https://www.glassworks.dev/docs/manage-api).

**A panel add-on.** Photos and Intercom are [Shards](https://www.glassworks.dev/shards), optional add-ons for panels running Android 8 or newer. You can [write your own](https://www.glassworks.dev/docs/shards) with the Shard SDK (beta). Community add-ons require a GitHub or Kiln build and run with the app's permissions. Only install ones you trust.

**Support for another screen.** [Write a frame](../frames/README.md) to describe your model and how to install Glassworks on it. If you own the hardware and want to help a developer test it, [Gather](https://www.glassworks.dev/docs/gather) lets you work together over USB through your browser.

**Your own app.** On the original lululemon Studio Mirror, [Lemon Glass Panes uses Vitro](https://lemon.glass/docs/community/) to draw its own interface. You can install their Android image through [Kiln](https://kiln.glassworks.dev/lululemon-mirror).

## Engineering under the hood

- **Reuse the code.** Glassworks Core and the [Pane API](../pane-api/src/main/java/dev/glassworks/README.md) use MPL-2.0. You can also use individual MIT-licensed libraries such as [ESPHome](../libs/esphome-api/README.md) and [Sendspin](../libs/sendspin/README.md) in your own app.
- **See how a device works.** The [hardware research notes](research/README.md) document the work behind Kiln's installation steps, including the [Aqara S1 Plus](../frames/aqara-s1-plus/README.md#research-notes) and [lululemon Studio Mirror](../frames/lululemon-mirror/research/stock-firmware-probe.md).
- **Check the security model.** On rooted panels, a [frame agent](frame-agent.md) handles privileged operations. Android Keystore holds the key used to [encrypt credentials](secrets.md).
- **Compare performance.** [Clarity](clarity.md) grades how well a panel handles a set of reference dashboards. The [test specification](perf.md) explains how to reproduce the measurements.

## Where to go next

- [Getting Started](getting-started.md) for setup and Home Assistant adoption
- [Supported Frames](https://www.glassworks.dev/frames) for live hardware status, Clarity grades, and recovery notes
- [Glassworks Principles](principles.md) and [Open Hardware Research](research/README.md) for design rules and bring-up logs
