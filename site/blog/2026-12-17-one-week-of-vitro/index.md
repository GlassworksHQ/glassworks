---
title: "Two wall panels, two desks, and a growing pile of hardware"
date: 2026-12-17
author: "Eduardo"
summary: "Shelly Wall Display XL is now stable (works right through 2.8.6, 32.4s to 2.6s in Vitro), Sonoff NSPanel Pro 120 enters beta (US 120-box, Zigbee radio), Vitro 1.1.8 adds native two-way camera talk, Google Play closed beta opens, and 16 bug fixes merged upstream into Home Assistant."
cover_alt: "On a kitchen counter at sunset, the same Home Assistant dashboard fills a wide black Shelly Wall Display XL and a smaller white Sonoff NSPanel Pro 120."
draft: false
---

Earlier this week, Shelly's **2.8.6** update killed the About-Device tap sequence that people used to enable ADB on their Wall Displays.

On the **Shelly Wall Display XL**, you don't need it. Hold one bezel button while plugging in a USB cable (no opening the case, under five minutes in Chrome or Edge), and [Kiln](https://kiln.glassworks.dev/shelly-wall-display-xl) backs up your stock firmware, installs Glassworks, and turns our 120-card, four-camera dashboard test from **32.4 seconds** in a browser to **2.6 seconds** in Vitro.

Honestly, this was the week Glassworks stopped feeling like a solo project. Shelly XL hit stable with help from owners running newer `2.8.6` builds, a community member on Discord helped bring up the **Sonoff NSPanel Pro 120** before a unit ever landed on my desk, Vitro picked up native two-way camera talk, and outside PRs started landing in the repo. Under normal circumstances this would have been three separate blog posts, so I'll keep each one tight.

*(New to Glassworks? It's half a kiosk app and half a hardware platform: a free, open-source Android app that turns any Android 6+ tablet or supported wall panel into a local ESPHome device showing the Home Assistant dashboard you already built. Nothing extra to install in Home Assistant, and desktop browsers stay untouched.)*

## Two panels, two desks

The cover shows the same Home Assistant dashboard running on a 10.1-inch landscape Shelly and a 4.7-inch portrait Sonoff. Edit a card in Home Assistant once and both screens pick it up. The Shelly started on my desk; the Sonoff started over Discord on hardware sitting on someone else's desk before a unit ever made it to mine.

### On my desk: Shelly Wall Display XL (one button, sealed case)

If you made it to the bottom of the [Glassworks 1.0 post](https://www.glassworks.dev/blog/glassworks-1-0), you saw this photo:

![The Shelly Wall Display XL on my desk, booting Glassworks with the factory protective film still on the screen.](../2026-12-01-glassworks-1-0/shelly-tease.webp)

Getting the original Aqara S1 Plus running took weeks and wires taped to a circuit board. The **Shelly Wall Display XL** went from sealed box to booting Glassworks (reading temperature and humidity, waking on radar, and toggling its mains relay) in **a single evening**, with the factory plastic still on the glass.

My favorite bit of [hardware detective work](../../../frames/shelly-wall-display-xl/research/hardware-interfaces.md): as far as Android is concerned, walking up to the Shelly's radar just presses **F5**, and walking away three seconds later presses **F6**. That's it. 😂 Once we mapped those two keys, the rest of Glassworks (Assist, Sendspin, timers, notifications, ESPHome) was already waiting. That left time to wire up all four bezel buttons and their LEDs for relay toggles, long-press scenes, Home Assistant controlled status LEDs, and a quick-press screen toggle on the side button.

On [Clarity](https://www.glassworks.dev/blog/clarity), our heavy 120-card, four-camera dashboard dropped from **32.4 seconds** to usable in the browser to **2.6 seconds** in Vitro, moving the [XL from a D to an A](https://www.glassworks.dev/frames/shelly-wall-display-xl). Even better than our own numbers was seeing [a Shelly XL owner on Reddit](https://www.reddit.com/r/homeassistant/s/UaJME3XQMm) share what happened on their wall:

> I was looking to throw it out, now I am looking to get more due to this upgrade.

(They also noted Assist voice felt faster than their Home Assistant Voice Preview Editions, which made our week.)

**The Shelly Wall Display XL is now stable.** No opening the case, and it works right through Shelly's 2.8.6 firmware (including newer `vBlake` OS builds where Shelly's startup script tried to reclaim Device Owner on every boot, which [ilyaserov](https://github.com/GlassworksHQ/glassworks/issues/2291) helped us trace and fix in an afternoon):

1. Open [Kiln for the Shelly Wall Display XL](https://kiln.glassworks.dev/shelly-wall-display-xl) in Chrome or Edge.
2. Hold the top end of the upper bezel button while plugging in a USB-A to USB-C cable.
3. Pick the panel and click **Install**.

Kiln backs up the stock firmware first and verifies what it writes. Keep that backup. **Undo** restores Shelly's launcher with your settings intact.

*(Have an original **Shelly Wall Display, X2, or X2i** stuck on 2.8.6? This Rockchip installer is XL only, and I don't own the MediaTek models, but I'd be super happy to help bring them up and get 2.8.6 bypassed together. Drop a comment on [issue `#2305`](https://github.com/GlassworksHQ/glassworks/issues/2305) or hop into [Discord `#bringup`](https://discord.gg/hHpf77fBMj), no experience required!)*

### Over Discord: Sonoff NSPanel Pro 120 enters beta

The Shelly was our first Rockchip device, so we built a reusable browser USB library (`@glassworks/rockusb`) and documented every dead end in our [hardware bring-up guide](../../../docs/research/bringup.md) so the next contributor (or coding agent) wouldn't burn an evening hitting the same walls.

The first draft of this post ended by asking if anyone had another Rockchip panel to try. **Mattyb on Discord had a Sonoff NSPanel Pro 120**, the tall 4.7-inch model built for standard US 120-type vertical wall boxes. ❤️

Unlike the Shelly's external USB port and recovery button, the Sonoff hides its micro-USB port inside the case and its "button" is two bare pads on the PCB. Once Mattyb hooked it up to his Windows PC, we wrapped `@glassworks/rockusb` into a single-file HTML backup tool. He dumped the first 32 MiB twice and both files matched byte for byte, proving the work from my desk already traveled to completely different hardware on his.

We've since verified install and warm **Undo** back to stock on **3.7.0**, with Bluetooth proxy, proximity wake, Home Assistant OTA app and frame updates, and **Zigbee coordinator mode over TCP (alpha)** on its EFR32MG21 radio (plus experimental Zigbee repeater and Thread roles on 4.x in `0.5.0`, and hardening that stops SONOFF's background auto-updater and closes stock `daemonsu`). [ilyaserov](https://github.com/GlassworksHQ/glassworks/issues/2410) even brought a newer **4.5.3** panel with a slightly smaller eMMC chip to the table; Kiln stopped safely before writing, we shipped structural layout checks and 4.5.3 support the same evening, and they confirmed Home Assistant app and frame OTAs and proximity wake end to end.

**Join the [NSPanel Pro 120 beta](https://www.glassworks.dev/frames/sonoff-nspanel-pro-120).** This covers the tall 4.7-inch 120 (US 120-type wall box); the square 86 needs a separate guide.

And yes, my desk cart is finally starting to look like an actual hardware bench now:

![From left to right on a white desk cart: an Android phone showing Vitro's native climate thermostat dial, a Shelly Wall Display XL showing room-by-room vacuum controls under its factory protective film, an Aqara Panel Hub S1 Plus showing scene controls, a SONOFF NSPanel Pro 120 showing media players, and an Android tablet, all wired up over USB.](./bench.webp)

*(Next week: what happened when another Discord member offered up a locked 70-pound smart mirror from miles away, and the browser-based live bring-up tool we built for it.)*

## Vitro in the wild

Last week's Vitro launch was about getting your dashboard on screen fast. This week was about **what happens after you tap**, shaped directly by real reports:

- **Native two-way camera talk (`1.1.8`):** For a [three-camera Shelly XL owner](https://www.reddit.com/r/homeassistant/comments/1yhm38p/your_existing_home_assistant_dashboard_drawn/) running [Scrypted Camera Card](https://github.com/digaus/scrypted-camera-card), we fixed a proxy disconnect and wired up microphone access for custom talk buttons. On built-in Home Assistant WebRTC cameras, Vitro's own More Info sheet now includes **Start talking** right under the live picture with a mic level meter, zoom, and fullscreen. One-way cameras and stills open Home Assistant's player cleanly with a stream connection badge.
- **Deeper native controls:** Lights (down to the color picker), Climate, Scripts (run/cancel with live active and queued counts), saved Cover positions, room-by-room Vacuum cleaning, and History/Activity (with trigger filtering) all draw natively now, and scrolled-off custom-card browser islands pause automatically (`#2486`).
- **Sub-1 GB panels and old phones:** [gmontard](https://github.com/GlassworksHQ/glassworks/issues/2069) sideloaded Glassworks onto a sub-1 GB **Shelly Wall Display X2** without root and timed their entrance dashboard at **~1.6 seconds** to first frame in Vitro vs. **~5.8 seconds** in the browser *(one owner's first-frame timing; the X2 remains a community experiment and does not use the XL installer)*, while helping us trace and fix a whole-view Assist fallback in [`#2147`](https://github.com/GlassworksHQ/glassworks/pull/2147). And after we fixed two sensor/brightness bugs [woniol](https://github.com/GlassworksHQ/glassworks/issues/1922) hit on a **Galaxy A41**, they installed Glassworks on an older **Galaxy A8** and wrote:

> I am shocked by the speed of the native engine.

## Built together this week

- **16 bug fixes merged upstream into Home Assistant:** Matching Home Assistant's frontend pixel for pixel in Vitro's test suite caught real bugs in Home Assistant itself, so we've been sending fixes back upstream ([16 merged into `home-assistant/frontend`](https://github.com/home-assistant/frontend/pulls?q=is%3Apr+is%3Amerged+author%3Aaguilaair), 12 just this past week), from [keeping dim RGB lights on when you change their color](https://github.com/home-assistant/frontend/pull/56847) and [stopping covers from snapping back after a swipe](https://github.com/home-assistant/frontend/pull/56821) to alert, weather, media card, reduced-motion, and calendar locale fixes. Even if you never touch Glassworks, your dashboards get a little better for it.
- **Community PRs:** Huge thanks to [Furox-Art](https://github.com/GlassworksHQ/glassworks/pull/2075) and [kartikbhai23](https://github.com/GlassworksHQ/glassworks/pull/2030) for fixing Windows path separators in Kiln's tests, to [flaviomartil](https://github.com/GlassworksHQ/glassworks/pull/2124) for naming Improv's `stopped` state in `improv-serial`, and to [jay23606](https://github.com/GlassworksHQ/glassworks/pull/2123) for adding ESPHome's `date` entity and [clearing Improv's serial error state](https://github.com/GlassworksHQ/glassworks/pull/2367) (with more PRs already in review!).
- **Faster feedback loop (`#1890` & `#2346`):** If you tried Glassworks last week and ESPHome connected while the dashboard couldn't reach Home Assistant, [that sign-in bug is fixed](https://github.com/GlassworksHQ/glassworks/issues/1890). And Kiln's new no-account **Report a problem** button already paid for itself: [an anonymous Shelly 2.8.6 Undo report](https://github.com/GlassworksHQ/glassworks/issues/2346) went from filed to reproduced and fixed on real hardware in about an hour, without wiping user data.

## Jump in

Already running Glassworks? Open **Settings → Updates** in Home Assistant. Starting fresh? [Pick your device in Kiln](https://kiln.glassworks.dev/) and sign in to Home Assistant on the panel. **Vitro is still experimental** on every device: turn it on under **Settings → Labs → Vitro**, or [paste your dashboard YAML here first](https://www.glassworks.dev/vitro#vitro-check) to see what draws natively.

> **Prefer Google Play over sideloading APKs?** Glassworks for Android is now in **Google Play closed beta** for any **Android 8+ tablet or phone** (staying opted in for two weeks also helps clear Google's required pre-launch testing window):
> 1. [Join the testers group](https://groups.google.com/g/glassworks-testers)
> 2. [Opt in with the same Google account](https://play.google.com/apps/testing/dev.glassworks.play)
> 3. [Install from Google Play](https://play.google.com/store/apps/details?id=dev.glassworks.play)

And if you have a stock wall panel or weird Android display sitting in a drawer (**NSPanel Pro 86**, **Shelly X2 / X2i / Gen 1**, **Meta Portal**, **Tuya/Smatek Rockchip**, **Echo Show**, Peloton, Hearth, Crestron, etc.), **no experience required**: drop it in [Discord `#bringup`](https://discord.gg/hHpf77fBMj) or [issue `#2305`](https://github.com/GlassworksHQ/glassworks/issues/2305) and we'll start with a quick 15 to 30 minute zero-install browser check. Everything is open source (MPL-2.0 / MIT), our [hardware bring-up guide](../../../docs/research/bringup.md) is public, and we'd love your PRs.
