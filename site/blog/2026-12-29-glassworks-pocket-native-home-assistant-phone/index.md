---
title: "Glassworks Pocket: your Home Assistant dashboard rendered natively on your Android phone"
date: 2026-12-29
author: "Eduardo"
summary: "Use your existing Home Assistant dashboard natively on your Android phone with Glassworks Pocket, powered by Vitro alongside the Companion app."
draft: true
---

We built [Vitro](https://www.glassworks.dev/vitro) to solve a wall-panel problem.

On a 1 GB wall switch or an older Android tablet, Home Assistant's web frontend is the heaviest thing running. Drawing the same Lovelace dashboard with native Android views instead of a browser made slow panels feel usable again. In our [Pixel Tablet test](https://www.glassworks.dev/blog/vitro), a heavy dashboard with 120 cards and four live cameras went from **2.24 seconds** to ready in the browser down to **0.22 seconds** in Vitro.

Almost as soon as people saw that working on a wall panel, the same question started showing up everywhere: *can I just put this on my phone?*

You didn't want a kiosk launcher on your personal phone. You didn't want your phone showing up as an ESPHome wall display. You just wanted your real Home Assistant dashboard to open fast, feel native, and stay out of the way.

That is **Glassworks Pocket**, arriving today in **Glassworks `1.3.0-beta.1`** for Android 8 and newer.

## One Android app, two modes

Glassworks Pocket isn't a separate codebase or a separate dashboard builder. It's a second mode inside the same free, open-source [Glassworks for Android](https://www.glassworks.dev/frames/generic-android) app.

When you open a fresh install on Android 8 or newer, Glassworks asks how you want to use the device:

- **Glassworks Pocket:** your dashboards in a regular app you carry, starting with Vitro (beta).
- **Wall panel:** an always-on display with ESPHome adoption, voice, screensavers, and sensors, starting with Browser.

On a phone, Pocket sits right at the top. Pick it, let it find Home Assistant on your Wi-Fi (or type your remote address), sign in on Home Assistant's own login screen, and pick which dashboard opens first.

Because Pocket is meant for the phone in your pocket, it leaves your phone alone:

- **Normal Android navigation stays intact.** You keep Android's status and navigation bars, system Back gestures, Recents, normal screen rotation, and your regular home screen launcher.
- **No kiosk lockdown and no ESPHome adoption.** Pocket never asks to be your home app or a device administrator, never registers an ESPHome device in Home Assistant, and never runs a background service. When you leave the app, it stops.
- **Home Assistant's header and sidebar stay visible.** Without a wall-panel kiosk hiding them, you move between dashboards, views, and panels the way you already expect.
- **Home, away, and multiple homes.** Pocket tracks both your home Wi-Fi address and your remote address and switches automatically if it loses the connection, without sending your sign-in over plain HTTP on an unfamiliar network unless you say so. If you manage more than one Home Assistant instance, you can add multiple homes with separate sign-ins and switch from the menu (or swipe left and right with three fingers on the dashboard).

If you later retire an old phone or tablet onto a wall stand, open the **Glassworks** entry in Home Assistant's sidebar and choose **Use as a wall panel**. Glassworks restarts as an always-on panel and keeps your dashboard and sign-in.

## Built to sit next to the official Home Assistant Companion app

A common first question is whether Pocket replaces the official Home Assistant Companion app.

It doesn't, and it isn't trying to. Our [Principles](https://www.glassworks.dev/docs/principles) draw a clear line here: anything that needs phone sensors, GPS location tracking, background services, or push notifications already belongs in the official Home Assistant Companion app.

Pocket is meant to run cleanly alongside it. Keep Companion for notifications, location, and device sensors. Open Pocket when you want to tap a light, check a camera, or glance at your energy graphs without waiting on a web view.

If you have the official Home Assistant app installed (either the Google Play version or the minimal build from GitHub and F-Droid), Pocket adds a **Home Assistant app** shortcut right inside its sidebar menu that jumps straight to the same page in Companion.

## Edit one dashboard, see it everywhere

Nothing gets installed in Home Assistant, and there is no Glassworks cloud. Your dashboards stay in Home Assistant, written in the exact Lovelace YAML or visual editor you already use.

Add a tile, rearrange a section, or tweak a theme in Home Assistant once, and the change shows up on both your phone and your wall panels.

## What Vitro draws natively today (and what still uses the browser)

Vitro is still in **beta**, and it's worth being upfront about what it renders natively and where it hands off.

Today, Vitro natively draws **68 built-in Home Assistant card types** (plus `iframe` in a small browser view of its own) and **34 popular HACS cards**, including Mushroom cards, Bubble Card buttons, separators, media players and pop-ups, `button-card`, `mini-graph-card`, `mini-media-player`, `auto-entities`, `swipe-card`, `stack-in-card`, `layout-card`, `bar-card`, `clock-weather-card`, and `modern-circular-gauge`. It also renders Home Assistant's Home overview, Energy (on Home Assistant 2026.12), History, Activity, To-do lists, themes, custom fonts, supported `card-mod` styles, and native More Info dialogs.

Anything Vitro can't draw identically to Home Assistant still works:

- **Unsupported custom cards** run inside a small browser view of their own right where the card belongs.
- **Views that need Home Assistant's full frontend** (such as a map card or an unsupported strategy) open in the app's built-in browser and hand back to Vitro automatically once you navigate away.
- **Switch engines anytime.** Open **Glassworks** in the sidebar and flip **Drawn by** between **Vitro** and **Browser** if you want to compare them on the same view.

Before you install anything, you can paste a dashboard's YAML into the [Vitro compatibility checker](https://www.glassworks.dev/vitro#vitro-check). It runs 100% locally in your browser (your YAML never leaves your device) and shows exactly which cards draw natively and which ones need the browser. See the [Try Vitro guide](https://www.glassworks.dev/docs/vitro) for the full breakdown.

## How to try it today

Glassworks Pocket ships today in **`1.3.0-beta.1`** for Android 8 and newer. (The Android 6 and 7 legacy build stays wall-panel only.)

- **GitHub pre-release:** Download the `generic-android-v1.3.0-beta.1` APK from [GitHub Releases](https://github.com/GlassworksHQ/glassworks/releases) on your Android phone. A fresh install asks you to pick **Glassworks Pocket** or **Wall panel** right away. (Existing wall-panel installs that opt into the **Beta** update channel stay in wall-panel mode so mounted tablets never get interrupted.)
- **Google Play closed beta:** Join the [testers group](https://groups.google.com/g/glassworks-testers) to get beta updates through Google Play.
- **Stable release:** [Glassworks 1.3.0 stable will bring Pocket to the main download at `kiln.glassworks.dev/android/tablet` and to the public Google Play release once the 1.3 beta wraps up.]

If a card looks off on your phone or a view falls back to the browser when you didn't expect it, [open an issue on GitHub](https://github.com/GlassworksHQ/glassworks/issues/new/choose) with a stripped-down YAML snippet and your phone model, or drop by [Discord](https://discord.gg/hHpf77fBMj). Seeing real dashboards on real phones is the fastest way for us to close the remaining gaps in Vitro.
