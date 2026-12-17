---
title: "Shelly Wall Display XL (even on 2.8.6), Sonoff NSPanel Pro 120, and 16 fixes upstream to Home Assistant"
date: 2026-12-17
author: "Eduardo"
summary: "Shelly's 2.8.6 update locked out ADB on the Wall Display XL, so we made a sealed-case browser installer that makes it 12x faster. Now stable on Shelly XL, plus Sonoff NSPanel Pro 120 beta (US 120-box, Zigbee radio), Google Play closed beta, native two-way camera talk in Vitro, and 16 bug fixes merged into Home Assistant."
cover_alt: "On a kitchen counter at sunset, the same Home Assistant dashboard fills a wide black Shelly Wall Display XL and a smaller white Sonoff NSPanel Pro 120."
draft: false
---

Earlier this week, Shelly's **2.8.6** update killed the About-Device tap sequence that people used to enable ADB on their Wall Displays.

On the **Shelly Wall Display XL**, you don't need it. Hold one bezel button while plugging in a USB cable (no opening the case, takes under five minutes from Chrome or Edge), and [Kiln](https://kiln.glassworks.dev/shelly-wall-display-xl) takes it straight to Glassworks, backs up your stock firmware first, and turns our 120-card, four-camera dashboard test from **32.4 seconds** in a browser to **2.6 seconds** in Vitro.

**Today, Glassworks is stable on the Shelly Wall Display XL (working right through 2.8.6), the Sonoff NSPanel Pro 120 enters beta (brought up remotely over Discord before I ever held one), Vitro 1.1.8 adds native two-way WebRTC camera talk and deeper post-tap controls, we merged 16 bug fixes upstream into Home Assistant's own frontend, and Glassworks for Android is now in Google Play closed beta.** Under normal circumstances this would have been three separate blog posts, so I'll keep each one tight. Honestly, this was the week Glassworks stopped feeling like a solo project.

*(New to Glassworks? It's half a kiosk app and half a hardware platform: a free, open-source Android app that turns any Android 6+ tablet or supported wall panel into a local ESPHome device showing the Home Assistant dashboard you already built. Nothing extra to install in Home Assistant, and desktop browsers stay untouched.)*

> **Glassworks is now in Google Play closed beta:** Prefer installing and updating through the Play Store instead of sideloading an APK? Any **Android 8+ tablet or phone** can join the closed beta now (staying opted in for two weeks also helps clear Google's required pre-launch testing window):
> 1. [Join the testers group](https://groups.google.com/g/glassworks-testers)
> 2. [Opt in with the same Google account](https://play.google.com/apps/testing/dev.glassworks.play)
> 3. [Install from Google Play](https://play.google.com/store/apps/details?id=dev.glassworks.play)

## Two panels, two desks

The cover shows the same Home Assistant dashboard running on a 10.1-inch landscape Shelly and a 4.7-inch portrait Sonoff. Edit a card in Home Assistant once and both screens pick it up. The Shelly started on my desk; the Sonoff started over Discord on hardware sitting on someone else's desk before a unit ever made it to mine.

### On my desk: Shelly Wall Display XL (one button, sealed case)

If you made it to the bottom of the [Glassworks 1.0 post](https://www.glassworks.dev/blog/glassworks-1-0), you saw this photo:

![The Shelly Wall Display XL on my desk, booting Glassworks with the factory protective film still on the screen.](../2026-12-01-glassworks-1-0/shelly-tease.webp)

Getting the original Aqara S1 Plus running took weeks and wires taped to a circuit board. The **Shelly Wall Display XL** went from sealed box to booting Glassworks (reading temperature and humidity, waking on radar, and toggling its mains relay) in **a single evening**, with the factory plastic still on the glass.

My favorite bit of [hardware detective work](../../../frames/shelly-wall-display-xl/research/hardware-interfaces.md): as far as Android is concerned, walking up to the Shelly's radar just presses **F5**, and walking away three seconds later presses **F6**. That's it. 😂 Once we mapped those two keys, the rest of Glassworks (Assist, Sendspin, timers, notifications, ESPHome) was already waiting. That left time to wire up all four bezel buttons and their LEDs for relay toggles, long-press scenes, Home Assistant controlled status LEDs, and a new quick-press screen toggle on the side button.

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

We've since verified the install and warm **Undo** back to stock on stock **3.7.0**, with Bluetooth proxy, proximity wake, Home Assistant OTA app and frame updates, and **Zigbee coordinator mode over TCP (alpha)** on its built-in EFR32MG21 radio (plus experimental Zigbee repeater and Thread roles on 4.x in `0.5.0`, and hardening that stops SONOFF's background auto-updater and closes stock `daemonsu` so random apps can't grab root). [ilyaserov](https://github.com/GlassworksHQ/glassworks/issues/2410) even brought a newer **4.5.3** panel with a slightly smaller eMMC chip to the table; Kiln stopped safely before writing, we shipped structural layout checks and 4.5.3 support the same evening, and they confirmed Home Assistant app and frame OTA updates and proximity wake end to end.

**Join the [NSPanel Pro 120 beta](https://www.glassworks.dev/frames/sonoff-nspanel-pro-120).** This covers the tall 4.7-inch 120 (US 120-type wall box); the square 86 needs a separate guide.

And yes, my desk cart is finally starting to look like an actual hardware bench now:

![From left to right on a white desk cart in afternoon sun: Aqara Panel Hub S1 Plus, Shelly Wall Display XL (still with its factory protective film), SONOFF NSPanel Pro 120, and an Android tablet, all wired up over USB with screwdrivers and backplates on the shelf below.](./bench.webp)

*(Next week: what happened when another Discord member offered up a locked 70-pound smart mirror from miles away, and the browser-based live bring-up tool we built for it.)*

## One week of Vitro in the wild

Last week's Vitro launch was about getting your dashboard on screen fast. This week was about **what happens after you tap**, shaped directly by the reports you filed.

### Beyond the home screen

- **Full native controls from Home:** Tap **Lights** down to the color picker, jump into **Climate** (thermostats, fans, locks, switches, media players), run or cancel **Scripts** with live active and queued counts, pick saved **Cover** positions, or browse room, Security, and Maintenance views, all drawn natively without bouncing to a browser.
- **Native History and Activity:** Wake up to a freezing bedroom, open **History** to see when the temperature dropped, and scroll **Activity** (now with trigger filtering) to the exact minute somebody opened the window. Both now draw natively in Vitro.
- **Room-by-room Vacuum cleaning:** If your vacuum supports room selection, pick just the kitchen from the panel instead of sending it across the whole house.
- **Native two-way WebRTC camera talk and stream polish (`1.1.8`):** For that [three-camera Shelly XL owner](https://www.reddit.com/r/homeassistant/comments/1yhm38p/your_existing_home_assistant_dashboard_drawn/) running [Scrypted Camera Card](https://github.com/digaus/scrypted-camera-card), we fixed a proxy disconnect that could drop live feeds and wired up microphone access for custom card talk buttons. On built-in Home Assistant cameras that stream over WebRTC, Vitro's own More Info sheet now includes **Start talking** right under the picture with a live mic level meter, zoom, and fullscreen. One-way cameras and stills open Home Assistant's player cleanly with a stream connection details badge.
- **Smarter custom-card islands:** Browser micro-islands for unsupported custom cards now pause automatically when scrolled out of view (`#2486`), saving CPU and RAM on long dashboards.

### What happened on sub-1 GB panels and old phones

- **Shelly Wall Display X2 (<1 GB usable RAM):** While I was focused on the XL, [gmontard](https://github.com/GlassworksHQ/glassworks/issues/2069) sideloaded the regular Android app onto the smaller Android 8.1 Shelly X2 without root and timed their entrance dashboard: **~5.8 seconds** to first frame in the browser vs. **~1.6 seconds** in Vitro *(one owner's first-frame timing, distinct from Clarity's usable-time metric)*. Even better, they traced a whole-view web fallback down to a single Assist shortcut, which we [fixed in `#2147`](https://github.com/GlassworksHQ/glassworks/pull/2147) so the dashboard stays native underneath Home Assistant's voice dialog. *(The X2 remains a community experiment: Shelly's floating home button stays on screen unless disabled at the cost of relay/sensors, and the XL installer does not apply to it.)*
- **Samsung Galaxy A41 → Galaxy A8:** [woniol](https://github.com/GlassworksHQ/glassworks/issues/1922) reported two bugs on a wall-mounted Galaxy A41 (a proximity sensor stuck "near" while asleep and auto-brightness fighting Android's own adjustments). After we fixed both, they [confirmed the fixes](https://github.com/GlassworksHQ/glassworks/issues/1922#issuecomment-7658071490), installed Glassworks on an even older **Galaxy A8**, and added:

> I am shocked by the speed of the native engine.

## Built together this week

- **16 bug fixes merged upstream into Home Assistant:** Matching Home Assistant's frontend pixel for pixel in Vitro's test suite ended up catching real bugs in Home Assistant itself, so we've been sending fixes back upstream ([16 merged into `home-assistant/frontend`](https://github.com/home-assistant/frontend/pulls?q=is%3Apr+is%3Amerged+author%3Aaguilaair), 12 just in the last week). Everything from [keeping dim RGB lights on when you change their color](https://github.com/home-assistant/frontend/pull/56847) and [stopping covers from snapping back after a swipe](https://github.com/home-assistant/frontend/pull/56821) to alert, weather, media card, reduced-motion, and calendar locale fixes. Even if you never touch Glassworks, your Home Assistant dashboards get a little better for it.
- **Community PRs:** Thank you to [Furox-Art](https://github.com/GlassworksHQ/glassworks/pull/2075) and [kartikbhai23](https://github.com/GlassworksHQ/glassworks/pull/2030) for fixing Windows path separators in Kiln's tests (we merged Furox-Art's fix catching all three spots), to [flaviomartil](https://github.com/GlassworksHQ/glassworks/pull/2124) for naming Improv's `stopped` state in `improv-serial`, and to [jay23606](https://github.com/GlassworksHQ/glassworks/pull/2123) for adding ESPHome's `date` entity and [clearing Improv's serial error state](https://github.com/GlassworksHQ/glassworks/pull/2367) (with even more PRs already in review!).
- **Sign-in fix (`#1890`):** If you tried Glassworks last week and ESPHome connected while the dashboard insisted it couldn't reach Home Assistant, [that bug is fixed](https://github.com/GlassworksHQ/glassworks/issues/1890). Worth another shot!
- **Safer, redesigned Kiln:** Direct Android APK downloads, upfront recovery expectations, automatic wrong-frame detection over ADB, early backup downloads if something fails to parse, browser ADB key export, and **Report a problem** from any step (you review the exact public report first, no GitHub account needed). That no-account button already paid for itself: [an anonymous Shelly 2.8.6 Undo report](https://github.com/GlassworksHQ/glassworks/issues/2346) went from filed to reproduced and fixed on real hardware in about an hour, without wiping user data.

## Jump in

Already running Glassworks? Open **Settings → Updates** in Home Assistant. Starting fresh? [Pick your device in Kiln](https://kiln.glassworks.dev/) and sign in to Home Assistant on the panel. **Vitro is still experimental** on every device: turn it on under **Settings → Labs → Vitro**, or [paste your dashboard YAML here first](https://www.glassworks.dev/vitro#vitro-check) to see what draws natively.

This week happened because people showed up with whatever hardware was sitting on their wall or in a drawer. Here's how to be part of the next one:

- **Have a stock wall panel or weird Android screen we don't support yet?** **No experience required.** Drop it in [Discord `#bringup`](https://discord.gg/hHpf77fBMj) or comment on [issue `#2305`](https://github.com/GlassworksHQ/glassworks/issues/2305). We're especially looking for owners with a stock **NSPanel Pro 86**, **Shelly X2 / X2i / Gen 1**, **Meta Portal**, **Tuya/Smatek Rockchip panel**, or even weirder Android displays (Peloton, Hearth, Cozyla, Crestron, or Poly/Neat conference panels). It starts with a quick 15 to 30 minute zero-install browser session where you just plug in USB and approve every step.
- **Show us what you're running Glassworks on:** Share a photo on [Discord](https://discord.gg/hHpf77fBMj) or [GitHub Discussions](https://github.com/GlassworksHQ/glassworks/discussions) with the model, what works, and the one thing you still reach for your phone to do. If you had to remove a card to keep a view native, tell us which one.
- **Want to hack on a frame, card, or bug?** Everything is open source (MPL-2.0 / MIT), our [hardware bring-up guide](../../../docs/research/bringup.md) is public, and we'd love your PRs.
