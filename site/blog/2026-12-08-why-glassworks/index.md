---
title: "Why build on Glassworks: Home Assistant panels without reinventing the stack"
date: 2026-12-08
author: "Eduardo"
summary: "How Glassworks compares to Fully Kiosk, Kiosk Satellite, the Companion App, and ESPHome LVGL, and why hardware hackers and makers shouldn't have to rebuild kiosk plumbing for every new wall panel."
draft: true
---

<!--
Draft. Planned for after Vitro & Shelly XL (target early Jan 2027).
Update any bracketed launch-week text, Vitro comparison notes, or new frames before setting `draft: false`.
-->

When you look at a Home Assistant wall panel app from the outside, most of the stack feels invisible. You mount a screen, open your dashboard, and assume it works more or less like every other kiosk app.

Under the hood, Glassworks makes two deliberate bets, one for people running panels at home and one for people building or hacking on wall hardware:

1. **For Home Assistant users:** when does Glassworks actually make sense over Fully Kiosk, Kiosk Satellite, the Companion App, or ESPHome LVGL, and when should you pick one of those instead?
2. **For hardware hackers, ROM maintainers, and makers:** why build a new wall switch or smart display on Glassworks instead of shipping your own app or bare ROM?

Laying both out honestly is the clearest way to explain what Glassworks is trying to be (and what it isn't).

## How Glassworks compares

| Option | Best when you want… | Where Glassworks is different |
|---|---|---|
| **HA Companion App** | Quickest setup on an everyday tablet or phone | No kiosk lockdown, local Assist wake word, Sendspin multi-room audio, Zigbee/Thread radio modes, or browser flasher for locked wall hardware. |
| **Fully Kiosk Browser** | Battle-tested web wrapper on a modern Android tablet | Closed source with per-device paid licenses. Relies on the device's system WebView (which breaks on older panels) and doesn't act as a native ESPHome voice/radio/Sendspin device. |
| **Kiosk Satellite** | All-in-one Android tablet app with built-in photo screensavers, view cycling, and intercom today | Source-available (`CC BY-NC-ND 4.0`, can't be forked or bundled on hardware) and targets already-unlocked Android devices. Glassworks is **true open source (MPL-2.0 core + MIT libraries)**, includes **Kiln** for locked vendor hardware, bundles its own engine, exposes hardware radios and relays, and stays strictly native ESPHome with zero HA plugins. |
| **ESPHome LVGL / OpenHASP** | Tiny ESP32 screens with instant boot and ultra-low power | Requires maintaining a separate UI in YAML/JSON instead of your real Home Assistant dashboard. |
| **Rolling your own ROM/app** | Total control for a one-off hack | Every board ends up rebuilding Wi-Fi setup, ESPHome, OTA updates, presence, voice, and an installer across separate repos. |

## When you shouldn't use Glassworks

Glassworks is opinionated on purpose ([docs/principles.md](../../../docs/principles.md)), so other tools are a better fit when:

- **You're using an ESP32 or microcontroller display:** use **ESPHome LVGL** or **OpenHASP**.
- **You just want a casual dashboard on a normal tablet** without kiosk lockdown, Assist wake word, Sendspin, or ESPHome sensors: use the official **Home Assistant Companion App**.
- **You want built-in photo-frame screensavers, view rotation, or tablet intercom today:** Glassworks keeps Core focused on hardware and Home Assistant until [Shards](https://github.com/GlassworksHQ/glassworks/issues/940) arrives in 1.2. **Kiosk Satellite** or **Fully Kiosk** fit better if you want those baked in now.
- **You're on iPad (iOS) or Raspberry Pi / Linux touchscreens:** Glassworks targets Android panels, mirrors, and tablets today.
- **You want to keep vendor apps and cloud features on locked panels:** Glassworks replaces the vendor launcher (keeping a guided restore path back to stock where hardware allows it).

## The wall-panel tax (and why we built a shared core)

If you've followed community threads for unlocking a wall switch, smart mirror, or discontinued display, you've seen the same wall every project hits. Someone does heroic reverse engineering to get Android or Linux booting, and then runs into the second mountain:

- How do regular users flash it without installing `platform-tools` and nervously pasting 15 `fastboot` commands?
- How do they join Wi-Fi without a keyboard or touchscreen?
- How does it talk to Home Assistant without a custom HACS integration and manual tokens?
- What happens when the stock 2018 WebView can't load Home Assistant?
- Who maintains OTA updates, wake-word detection, Music Assistant playback, camera presence, and a browser settings UI for the next three years?

Most bring-up projects stall right there, not because the hardware hack failed, but because maintaining the software stack around one device is a full-time job. Glassworks exists so nobody has to pay that tax again.

## What you get out of the box

### 1. Frames as data
Each device is a self-contained folder under [`frames/<id>/`](../../../frames/README.md): a `design/frame.json` declaring specs and capabilities (`provides`), optional hardware recovery diagrams, an optional Kiln recipe, and research notes.

Glassworks Core handles everything else automatically: full-screen Home Assistant dashboards (embedded GeckoView, legacy Android 6–7 engine, and Vitro in 1.1), local Wi-Fi onboarding (Improv BLE, hotspot, or browser), native ESPHome discovery and updates under *Settings → Updates*, consistent native overlays for voice/timers/notifications, and a PIN-protected local Manage web UI.

### 2. One browser installer (Kiln), including community images
[Kiln](https://kiln.glassworks.dev) is a single WebUSB engine driven by per-frame recipes: SHA-256 verification, animated recovery guides, automatic stock backups and guided restore, and FEL/fastboot/RockUSB/ADB orchestration right in Chrome or Edge.

**If you maintain a community image for a smart display, mirror, or panel, I'd love to collaborate so your users can flash it through Kiln.** On the lululemon Studio Mirror, Kiln pulls [Lemon Glass Panes](https://github.com/git-nimrod/glass-panes) directly from its maintainer's GitHub release via pass-through proxy with full credit and rollback back to the plain image.

### 3. Modular panes matched by hardware
Features live behind the [Pane API](../../../pane-api/src/main/java/dev/glassworks/README.md). A pane declares what it `requires` and a frame declares what it `provides`:

- Add a board with a mic and speaker and it inherits Assist voice, timers, and Sendspin synced music with zero extra code.
- Unique hardware (relays, radar, climate sensors) takes one small frame pane, with the [frame agent](../../../docs/frame-agent.md) providing an audited root boundary when needed.
- Optional panes stay off until enabled, so low-RAM panels never pay for unused features.

### 4. Standalone MIT protocol libraries
Even if you never touch Glassworks Core, every protocol client is published as an **MIT-licensed** standalone library:

- [`esphome-api`](../../../libs/esphome-api/README.md) (Maven Central) & `esphome-api-android`
- [`improv`](../../../libs/improv/README.md): Improv Wi-Fi provisioning
- [`sendspin`](../../../libs/sendspin/README.md): Music Assistant synced multi-room audio
- [`bluetooth-proxy`](../../../libs/bluetooth-proxy/README.md): Home Assistant Bluetooth proxy
- [`voice`](../../../libs/voice/README.md): local wake-word detection and Assist satellite audio

### 5. MPL-2.0 open core for hackers and hardware makers
Because **MPL-2.0** is file-level copyleft, community contributors know the core can never close up behind a paywall, while commercial hardware makers can ship Glassworks on their own panels and keep separate proprietary drivers or panes independent (only modifications to covered Glassworks files need to stay open).

### 6. Honest benchmarks and permanent research notes
Every frame gets [open hardware research notes](../../../docs/research/README.md) checked straight into the repo (exact commands, redacted logs, dead ends), a public [Clarity grade](../../../docs/clarity.md), and shared update-compatibility checks so OTA updates keep installing cleanly in place.

## Build a frame or bring your image to Kiln

If you have a locked wall panel on your bench, a community ROM looking for a browser installer, or custom smart-home hardware you want to ship with Glassworks:

- Browse the architecture and libraries on [glassworks.dev/developers](https://www.glassworks.dev/developers)
- Read [Adding a device](../../../frames/README.md), [Pane API](../../../pane-api/src/main/java/dev/glassworks/README.md), and [Glassworks Principles](../../../docs/principles.md)
- Jump into `#bring-up` on [Discord](https://discord.gg/hHpf77fBMj) or open a thread in [GitHub Discussions](https://github.com/GlassworksHQ/glassworks/discussions) ([CONTRIBUTING.md](../../../CONTRIBUTING.md))

Let's stop rebuilding the same kiosk plumbing ten times over and put that energy into unlocking more great hardware.

Eduardo
