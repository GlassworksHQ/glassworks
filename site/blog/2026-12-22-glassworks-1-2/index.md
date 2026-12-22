---
title: "Glassworks 1.2: Shards, eight new languages, Vitro Beta, and two new 4-inch panels"
date: 2026-12-22
author: "Eduardo"
summary: "Glassworks 1.2 ships Shards (beta) with official Photos/Immich and encrypted Intercom add-ons, draft translations in eight languages, Vitro promoted to Beta (12.5 s to 7.3 s on NSPanel Pro 120), and alpha support for the Shelly Wall Display X1i and SONOFF NSPanel Pro (Gen 2)."
cover_alt: "Glassworks 1.2 hero graphic showing a wall display running the Photos screensaver alongside cards for Photos, Intercom, and eight new languages."
draft: false
---

> **In short:** Glassworks 1.2 is out for Android tablets and supported wall panels. Shards (beta) arrive with **Photos** (Immich + HA My media) and **Intercom** (encrypted panel-to-panel + SIP door calls), **eight draft languages** land across the stack, **Vitro moves out of Labs into Beta**, and two new 4-inch square panels enter alpha (**Shelly Wall Display X1i** and **SONOFF NSPanel Pro Gen 2**).
>
> [Install via Kiln](https://kiln.glassworks.dev/) · [Join Google Play beta](https://groups.google.com/g/glassworks-testers) · [Check your dashboard](https://www.glassworks.dev/vitro#vitro-check) · [GitHub](https://github.com/GlassworksHQ/glassworks)

One of the hardest rules to keep in Glassworks is saying **no** to putting everything inside Core.

People reasonably want photo screensavers, Immich albums, panel-to-panel intercom, and SIP doorbell calls. The problem is that if every good idea gets bolted straight into Core, you end up carrying features you didn't ask for on a 1 GB wall switch, and every new idea has to wait for me to merge it.

**So in 1.2, we stopped bolting them into Core and shipped Shards instead.**

Along the way, Glassworks learned eight more languages, **Vitro graduated out of Labs into Beta**, and two more compact 4-inch square wall panels joined the bench.

*(New to Glassworks? It's a free, open-source Android app that turns any Android 6+ tablet or supported wall panel into a local ESPHome device showing the Home Assistant dashboard you already built. Nothing extra to install in HA, desktop browsers stay untouched, zero telemetry.)*

## Shards (beta): add-ons you actually opt into

Shards are signed `.gwp` add-ons you install from the **Shards** page on the panel or in Manage. Photos and Intercom turn on when you install them; a shard from anyone else stays **off** until you flip it on. Official builds show **From Glassworks**, checked against our signing key, and can be installed straight from the catalog (the Google Play build bundles them right in).

![Side-by-side overview of the official Photos screensaver shard and Intercom incoming-call card on Glassworks panels.](./shards.webp)

Two official Shards ship with 1.2:

- **Photos (screensaver, Android 8+):** A clock over photos from **Home Assistant's My media** or an **Immich** album (2.0.0+) while the screen is idle. Uses a read-only API key (`album.read` and `asset.read`), ships zero native libraries, and opens no browser.
- **Intercom (beta):** Encrypted panel-to-panel calling out of the box with **no server to set up**, plus **SIP** calls with compatible door stations or phone systems. On a video call, you can see who's at the door (H.264 video in, audio out). It shares the mic cleanly with Assist (pauses wake word during calls) and exposes call state and controls over ESPHome.

And if you want to build something I'd never think to ship (baby monitor? calendar screensaver? custom voice UI?), the **Shard SDK (developer preview)** is open. Shards can bundle up to 16 MB of assets, define typed settings (entity pickers, lists, colors, times of day, conditional fields), react to screen, presence, voice, and key events, and claim the camera alongside the camera pane. Start with [Writing a shard](https://github.com/GlassworksHQ/glassworks/blob/main/docs/shards-authoring.md).

## Eight new languages (draft)

Glassworks now speaks more than English across the panel UI, Manage, Kiln, and `/setup`. We pulled first-pass draft translations for **German, French, Spanish, Dutch, Italian, Brazilian Portuguese, Polish, and Swedish**.

![Eight frosted-glass language cards for German, French, Spanish, Dutch, Italian, Brazilian Portuguese, Polish, and Swedish, showing how Glassworks follows your Home Assistant profile language.](./languages.webp)

There is no separate language picker inside Glassworks, because Home Assistant is still the brain:

- **Once signed in:** follows your **Home Assistant user profile language** (live on Vitro).
- **Before sign-in:** follows the device's **Android language**.
- **Kiln and `/setup`:** follows your **browser language**.

Anything a language hasn't finished yet falls back cleanly to English. These are draft translations reviewed once, so if something reads clunky in your language (looking at you, German compound nouns), PRs and quick notes in [Discord](https://discord.gg/hHpf77fBMj) are very welcome.

## Vitro moves to Beta (out of Labs)

Vitro is done hiding in Labs. You can now pick **Vitro (Beta)** and your opening dashboard right during setup, or switch later under **Home Assistant & dashboard**.

What changed since 1.1:

- **Faster on slow hardware:** Ahead-of-time compilation for Vitro's card and camera libraries, lazy video surface creation, and smarter layout batching cut the heavy reference dashboard's median open time on a **SONOFF NSPanel Pro 120** from **12.5 s to 7.3 s**.
- **More cards drawn natively:** Expanded `picture-elements` (`state-badge`, `service-button`, `conditional`, transforms, sizing, opacity), `calendar` day/list views with event details, climate tile features (`fan`, `preset`, `swing`), live area camera snapshots and video, Mushroom taps/chips/vacuum/alarm, and relative dashboard links.
- **Right-to-left (RTL) mirroring:** More Info, History, Activity, legends, and menus mirror properly in Hebrew and Arabic.
- **Quality of life:** Edited dashboards pick up new cards on open, the keyboard closes when it should, holding the sidebar title opens Home Assistant's sidebar editor, and **Return to dashboard when idle** brings panels back from subviews on their own.
- **1 GB RAM survival:** Low-memory panels run the web engine in fewer processes so they stop hitting out-of-memory restart loops.

If you haven't tested your own dashboard yet, paste the YAML into the [Vitro compatibility check](https://www.glassworks.dev/vitro#vitro-check) before you install.

## Two new 4-inch square wall panels (alpha)

Two compact square panels joined the lineup in alpha, both with Kiln browser installs and reversible recovery:

![Side-by-side studio illustration of the Shelly Wall Display X1i and SONOFF NSPanel Pro (Gen 2) 4-inch square wall panels with their key specs and Kiln URLs.](./panels.webp)

- **[Shelly Wall Display X1i](https://www.glassworks.dev/frames/shelly-wall-display-x1i) (alpha):** A 4-inch 720×720 square display with an interchangeable 1- or 2-relay mains base, wired switch input, and Wi-Fi 6. Installs in Chrome or Edge over USB **without opening the case**, and boots straight into Vitro to stay snappy on 1 GB RAM. ([Install with Kiln](https://kiln.glassworks.dev/shelly-wall-display-x1i))
- **[SONOFF NSPanel Pro (Gen 2)](https://www.glassworks.dev/frames/sonoff-nspanel-pro-gen2) (alpha):** A 4-inch 480×480 square display with 2 GB RAM, 32 GB storage, dual mains relays, and an on-board **EFR32MG24 Zigbee & Thread radio** on Android 11. Supports all five radio roles (off, Zigbee coordinator over TCP, Zigbee router, Thread border router, and Thread router) and installs over its internal USB-C port. ([Install with Kiln](https://kiln.glassworks.dev/sonoff-nspanel-pro-gen2))

Two hardware fixes that hit every panel they apply to:

- **Kiln Undo restores stock radio firmware too** on the NSPanel Pro (Gen 2), NSPanel Pro 120, and Aqara Panel Hub S1 Plus.
- **Offline relay control:** Relay panels can now toggle their built-in relays directly on screen even if Home Assistant is unreachable.

## Jump in

- **Android 8+ tablets:** Join the **Google Play closed beta** for auto-updates: [join the testers group](https://groups.google.com/g/glassworks-testers), [opt in](https://play.google.com/apps/testing/dev.glassworks.play), and [install from Google Play](https://play.google.com/store/apps/details?id=dev.glassworks.play).
- **Android 6/7 or wall panels:** Install with [Kiln](https://kiln.glassworks.dev/) in Chrome or Edge (it also points 32-bit tablets straight to the 32-bit APK when Android needs it).
- **Build or translate:** Grab the [Shard SDK guide](https://github.com/GlassworksHQ/glassworks/blob/main/docs/shards-authoring.md), file bugs or translation fixes on [GitHub](https://github.com/GlassworksHQ/glassworks), or come hang out in [Discord](https://discord.gg/hHpf77fBMj).

*(Next up: a standalone write-up on **Gather**, how we brought up the lululemon Studio Mirror 1.1 over WebUSB without touching it, and **Glassworks 1.3 Pocket** for everyday Android phones.)*
