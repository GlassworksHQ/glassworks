---
title: "Best Home Assistant wall panels in 2027, tested with Clarity"
date: 2026-12-29
author: "Eduardo"
summary: "Compare Home Assistant wall panels, PoE intercoms, tablets, and smart mirrors using real Clarity grades, Android versions, and regional wall-box notes."
draft: true
---

Most Home Assistant wall-panel guides start with product photos and a spec table. That's backwards.

Two things decide whether a wall panel actually gets used every day: whether it fits the wall, power, and box you have, and how long you stand there waiting after you tap a light. A quad-core CPU and 2 GB of RAM look fine on a store page, right up until a real dashboard freezes for four seconds after opening.

That's why we built [Clarity](https://www.glassworks.dev/blog/clarity), an open performance benchmark that runs a pinned Home Assistant frontend against four fixed reference dashboards (from 20 cards to 120 cards with four live WebRTC cameras) and gives each panel an A+ to E grade.

Below is how every wall panel, PoE intercom, smart mirror, and tablet supported by Glassworks actually stacks up as of late December 2026. If you want to filter by your country, wall box, and neutral wire first, start with the [panel buying guide](https://www.glassworks.dev/buying-guide).

## What Clarity has measured so far

Let's be upfront about what is measured and what isn't. Four devices in the Glassworks catalog have published Clarity runs right now, tested on both the default browser engine (GeckoView) and [Vitro](https://www.glassworks.dev/vitro) (our native Android dashboard renderer, now in beta). Every other panel in this guide is ungraded so far, and I'm not going to guess a letter for them.

All times below are medians across three runs from each device's published `clarity.json` summary ([full benchmark spec](../../../docs/perf.md)).

| Device | Stage | Browser grade | Browser usable (typical / heavy) | Vitro (beta) grade | Vitro usable (typical / heavy) | Cold restart (Browser / Vitro) |
| --- | --- | --- | --- | --- | --- | --- |
| [Google Pixel Tablet](https://www.glassworks.dev/frames/google-pixel-tablet) | Stable | **B** | 0.67 s / 2.24 s | **A+ (premium)** | 0.16 s / 0.22 s | 1.7 s / 0.39 s |
| [Shelly Wall Display XL](https://www.glassworks.dev/frames/shelly-wall-display-xl) | Stable | **D** | 6.5 s / 32.4 s | **A** | 0.62 s / 2.6 s | 15.0 s / 2.0 s |
| [Aqara Panel Hub S1 Plus](https://www.glassworks.dev/frames/aqara-s1-plus) | Stable | **D** | 6.0 s / 41.9 s | **A+ (premium)** | 0.56 s / 2.4 s | 15.5 s / 2.8 s |
| [lululemon Studio Mirror (Gen 1)](https://www.glassworks.dev/frames/lululemon-mirror) | Stable | **E** | 20.1 s / OOM (lost) | **B (provisional)** | 1.6 s / 8.1 s | 23.5 s / 4.5 s |

Two things jump out from those numbers:

- **In a browser, dedicated mains wall panels struggle past light dashboards.** Both the Shelly Wall Display XL and the Aqara S1 Plus score a **D** in GeckoView. Light 20-card dashboards feel fine (1.8 s and 1.2 s to usable), but a typical 50-card dashboard without a camera blocks the main thread for 2.3 s on the XL and 2.8 s on the S1 Plus. On the heavy 120-card view, neither finishes opening a more-info dialog.
- **Vitro changes what modest hardware can handle.** On dashboards built from cards Vitro draws natively, the Aqara S1 Plus jumps from **D** to **A+ (premium)** while idle memory drops from 1,039 MB to 269 MB. The Shelly XL jumps from **D** to **A** (just shy of A+ because its more-info open animation misses a few refreshes, even though the dialog settles in 176 ms) and drops idle memory from 918 MB to 298 MB. Even the 930 MB Android 6 Studio Mirror moves from **E** (out of memory on heavy) to a provisional **B** (one clock tie was looser than 20 ms).

One important caveat: Clarity's reference dashboards use built-in Home Assistant cards. Custom cards that Vitro can't draw natively still open in small browser islands, which adds memory and work. Before buying a 1 GB or 2 GB panel for a custom-heavy view, paste your dashboard YAML into the [Vitro compatibility checker](https://www.glassworks.dev/vitro#vitro-check) to see what runs natively.

## Dedicated mains wall panels

These replace a wall switch or mount directly over an in-wall electrical box. Every one of them **requires a neutral wire**. Before you order, check three things with an electrician: your mains voltage, your wall-box shape and depth, and how much clear wall sits beside the box (the wide 7-inch and 10-inch panels overhang to one side).

### Shelly Wall Display XL (stable, Clarity D in Browser / A in Vitro beta)

If you want a big, clean wall panel with real hardware controls and the easiest Kiln install in the in-wall category, start with the [Shelly Wall Display XL](https://www.glassworks.dev/frames/shelly-wall-display-xl).

- **Hardware and OS:** 10.1-inch screen (`1280 x 800`), Rockchip RK3566, 2 GB RAM, Android 11 (verified through Shelly firmware 2.8.7). Radar proximity and ambient light sensors, four-microphone array, stereo speakers, four physical bezel buttons with individual LEDs, one latching mains relay, and a wired switch input.
- **Wall box and region:** The European model (`SAWD-3A1XE10EU2`) fits round European boxes with 60 mm and 83.5 mm screw slots, runs on 230 V AC with a neutral wire, and is 38.3 mm deep overall. A US version exists; ask Shelly for the exact US model number, wall-box fit, and voltage label before buying.
- **Install effort (easy):** Automatic browser install in Chrome or Edge via [Kiln](https://kiln.glassworks.dev/shelly-wall-display-xl) over USB without opening the case. Hold the top bezel button beside the white LED to connect. No developer mode or firmware downgrade needed through 2.8.7, and Undo restores Shelly's launcher with your settings intact ([full XL setup guide](https://www.glassworks.dev/blog/shelly-wall-display-xl-home-assistant)).

### Shelly Wall Display X2i (stable, ungraded)

The [Shelly Wall Display X2i](https://www.glassworks.dev/frames/shelly-wall-display-x2i) is the mid-sized 6.95-inch option (`1440 x 720`) with an accelerometer that auto-rotates between landscape and portrait.

- **Hardware and OS:** Rockchip RK3326-S, 2 GB RAM, 8 GB storage, Android 11, Wi-Fi 6, Bluetooth 5.0 (no Zigbee or Thread), proximity and light sensors, 0.8 W speaker, and mic. Uses an interchangeable 1-output (5 A) or optional 2-output relay base with a wired switch input.
- **Wall box and region:** European round 60 mm box (`SAWD-5A1XX10EU0`, 100 to 240 V AC, neutral wire, 25 mm into the wall). The box sits behind the left half, so leave about 90 mm of free wall to the right. Availability fluctuates, so check stock before planning around it.
- **Install effort (medium):** Installs in Chrome or Edge via [Kiln](https://kiln.glassworks.dev/shelly-wall-display-x2i) over USB without opening the case, with full backup and Undo. We tested USB install on Shelly 2.7.4 (owners reported 2.8.4 and 2.8.5 with USB debugging). Firmware 2.8.6 and later need a 220 kOhm resistor across two rear pins to enter recovery.

### Shelly Wall Display X1i (stable, ungraded)

The [Shelly Wall Display X1i](https://www.glassworks.dev/frames/shelly-wall-display-x1i) puts a sharp 4-inch square screen (`720 x 720`) in the footprint of a single light switch.

- **Hardware and OS:** Rockchip RK3326-S, **1 GB RAM**, 8 GB storage, Android 11 (verified through Shelly 2.8.7), Wi-Fi 6, Bluetooth 5.0 (no Zigbee or Thread), proximity and light sensors, 1 W speaker, mic, and the same interchangeable 1- or 2-relay (5 A) base with wired switch input.
- **Memory note:** Because it only has 1 GB of RAM on Android 11, new Glassworks installs default to **Vitro (beta)** to keep memory low. If you switch back to the browser engine, keep your dashboard very light.
- **Wall box and region:** European round 60 mm box (`SAWD-6A1XX10EU0`, 100 to 240 V AC, neutral wire, 25 mm into the wall).
- **Install effort (easy):** Automatic browser install in [Kiln](https://kiln.glassworks.dev/shelly-wall-display-x1i) over USB without opening the case (hold the rear pinhole button), reversible with Undo.

### Aqara Panel Hub S1 Plus (stable, Clarity D in Browser / A+ premium in Vitro beta)

The [Aqara Panel Hub S1 Plus](https://www.glassworks.dev/frames/aqara-s1-plus) is the panel Glassworks was originally built around. It combines a 6.9-inch wide screen (`1440 x 720`) with a built-in Silicon Labs EFR32MG21 Zigbee and Thread radio (supporting coordinator, router, and Thread modes, all out of beta) and two mains relays (up to 8 A total) in the wall base.

- **Hardware and OS:** Allwinner A133, 2 GB RAM, 32-bit Android 10, VI5300 time-of-flight presence sensor, mic, and speaker.
- **Wall box and region:** **200 to 240 V AC only. Never wire it to 120 V.** Made for a square 86 mm box with 30 mm of depth plus wire room (check carefully if you have a round European box). The box sits behind the right half, so leave about 86 mm of free wall to the left.
- **Install effort (medium):** Automatic browser install via [Kiln](https://kiln.glassworks.dev/aqara-s1-plus), but the back cover comes off once to press the recovery button. Reversible with Undo, which also restores stock radio firmware.

### SONOFF NSPanel Pro 120 (beta, ungraded)

If you have a tall North American or 120-style wall box and don't need built-in relays, the [SONOFF NSPanel Pro 120](https://www.glassworks.dev/frames/sonoff-nspanel-pro-120) is a 4.7-inch portrait (`750 x 1334`) option in **beta**.

- **Hardware and OS:** Rockchip RK3326-S, 2 GB RAM, 8 GB storage, Android 8.1 (tested on stock 3.7.0; 4.5.3 listed), proximity and light sensors, 1 W speaker, two mics, and an EFR32MG21 Zigbee/Thread radio (in beta).
- **Wall box and region:** Tall 120-style box (front `122.5 x 74.5 mm`, 100 to 240 V AC, neutral wire, about 26 mm into the wall). **No built-in relays** (it controls lights through Home Assistant only). Ask an electrician about single-gang fit and local electrical approval before installing.
- **Install effort (medium):** Browser install via [Kiln](https://kiln.glassworks.dev/sonoff-nspanel-pro-120), but you have to open the case to reach the internal micro-USB port and UBOOT pad. Reversible with Undo.

### SONOFF NSPanel Pro (Gen 2) (beta, ungraded)

The [SONOFF NSPanel Pro (Gen 2)](https://www.glassworks.dev/frames/sonoff-nspanel-pro-gen2) (`NSPanel86PB-Relay` / `NSPanel86PW-Relay`) is a 3.95-inch square (`480 x 480`) switch-box panel in **beta** that packs a lot into an 86 mm box.

- **Hardware and OS:** Rockchip PX30-S, 2 GB RAM, 32 GB storage, Android 11 (verified on stock 4.7.0), Wi-Fi 6, Bluetooth 5.0 LE, proximity and light sensors, mic, speaker, **two built-in mains relays** (up to 5 A each, 10 A total), and an on-board EFR32MG24 (+20 dBm) Zigbee/Thread radio supporting all five single-protocol roles (off, Zigbee coordinator over TCP, Zigbee router, Thread border router, and Thread router).
- **Wall box and region:** Square 86 mm box or round European box with 60 mm screw spacing, 100 to 240 V AC with neutral wire, 25.5 mm into the wall.
- **Install effort (medium):** Browser install via [Kiln](https://kiln.glassworks.dev/sonoff-nspanel-pro-gen2) over the internal USB-C port. You need to remove the back plate, loosen the four top board screws, and tilt the board slightly to reach USB-C and the internal UBOOT button (with mains disconnected). Reversible with Undo, including automatic rollback to stock EmberZNet radio firmware.

## PoE and intercom panels

If you have an Ethernet drop in the wall (or a low-voltage intercom spot you own), PoE avoids mains wiring, neutral wires, and Wi-Fi dropouts all at once.

### Dahua VTH5341G-W (beta, ungraded)

The [Dahua VTH5341G-W](https://www.glassworks.dev/frames/dahua-vth5341g) (`DHI-VTH5341G-W`) is a 10-inch (`1024 x 600`) landscape PoE intercom panel currently in **beta**.

- **Hardware and OS:** Rockchip PX30, 2 GB RAM, 8 GB storage, 64-bit Android 8.1 (verified on shipping firmware `V4.400.0000003.0.R.20210721`). Powered by **802.3af PoE** over 100 Mbps Ethernet (or 12 V DC), plus 2.4 GHz Wi-Fi (no Bluetooth, Zigbee, or Thread). Built-in mic and speaker, **8 wired dry-contact alarm inputs**, **2 wired GPIO outputs**, tamper switch, and microSD slot.
- **Mount and presence:** Sits 15 mm thick on a surface wall bracket, not inside a switch box (check whether the bracket is included, and ask your building before replacing a shared apartment intercom). There is no built-in proximity or radar sensor, so plan on tap-to-wake or waking the screen from a room motion sensor in Home Assistant.
- **Install effort (medium):** Browser install via [Kiln](https://kiln.glassworks.dev/dahua-vth5341g). The first install opens the rear cover (four screws) to connect internal Micro-USB and briefly bridge `TP1` and `TP2` during PoE boot. Kiln leaves U-Boot and `/system` untouched and masks the 22 stock Dahua apps in RAM via Magisk, freeing roughly 1.1 GB of RAM across 25 stock background processes. Future updates and Undo need no tools.

### What to look for in an Android PoE panel

Shopping for a PoE Android panel outside the supported list? A few things matter far more than the marketing copy:

- **True 802.3af/at PoE and native Android Ethernet:** Make sure the Ethernet port powers the panel directly from a PoE switch or injector and shows up cleanly in Android's network stack.
- **ARM CPU, Android 8+, and at least 2 GB of RAM:** Glassworks needs a 32-bit or 64-bit ARM chip (avoid Intel/x86). Android 8 or newer gets the standard app and regular updates instead of the legacy build, and 2 GB of RAM gives you breathing room.
- **Stock background bloat:** Intercom vendors often ship dozens of background services. On the Dahua VTH5341G-W, stock processes ate more than half of the 2 GB RAM before we masked them.
- **Wake hardware:** Many PoE intercoms skip radar and proximity sensors. Check before mounting whether you'll wake the screen by tap or from an existing Home Assistant presence sensor.

If you have an Android PoE intercom you want supported, [tell us the exact model on GitHub](https://github.com/GlassworksHQ/glassworks/issues/2305).

## Secondhand full-length display: lululemon Studio Mirror

If you want a 40-inch glanceable dashboard in a hallway, bedroom, or home gym, used lululemon Studio Mirrors (originally sold as Mirror by Mirror.co) show up regularly in the US and Canada. They plug into a normal 120 V outlet and lean on a floor stand or mount flat on the wall.

Neither generation has a touchscreen. You look at the dashboard and control your home from your phone, voice, or automations.

**Check the board before you buy or flash.** Screen size (40" vs. 43"), purchase year, and "Studio" branding [cannot identify which hardware is inside](../../../frames/lululemon-mirror/research/revisions.md). Never flash the original Qualcomm Mirror image onto an NXP Mirror 1.1.

- **[lululemon Studio Mirror (Gen 1, Qualcomm MSM8916)](https://www.glassworks.dev/frames/lululemon-mirror) (stable, Clarity E in Browser / B provisional in Vitro beta):** Android 6.0.1 (legacy build), 930 MB RAM, 5 MP camera, mic, and stereo speakers. **Medium** install via [Kiln](https://kiln.glassworks.dev/lululemon-mirror) (open the rear cover and press a button for fastboot; partly reversible, and both install paths erase app data). In the browser it scores an **E** and runs out of memory on heavy dashboards; switching to **Vitro (beta)** brings typical dashboards with a camera down to 1.6 s usable while peaking at 230 MB of RAM.
- **[lululemon Studio Mirror 1.1 (NXP i.MX8M Mini)](https://www.glassworks.dev/frames/lululemon-mirror-1.1) (alpha, ungraded):** Stock Android 10, 2 GB RAM, 16 GB storage. Reuses the built-in Android board with no Raspberry Pi swap needed. **Hard** install via [Kiln](https://kiln.glassworks.dev/lululemon-mirror-1.1): requires opening the rear cover once and connecting a **1.8 V USB-TTL adapter** to `A53_UART` alongside USB. End-to-end install is verified on real hardware; Undo is built and covered by tests, though we haven't confirmed it on a physical Mirror 1.1 yet.

## Existing Android tablets (and corded wall displays)

Before spending money on dedicated hardware, check your drawers. If you already own a working Android tablet, try it on the kitchen counter for a day first ([step-by-step tablet guide](https://www.glassworks.dev/blog/android-tablet-home-assistant-wall-panel)).

- **[Any Android 6+ tablet](https://www.glassworks.dev/frames/generic-android) (stable, ungraded as a category):** **Easy** install with zero root, no modifying Android, and instant uninstall. Works on nearly any 32-bit or 64-bit ARM tablet (avoid Intel/x86), including Amazon Fire tablets. Android 8 and newer run the standard app via [Kiln on a computer](https://kiln.glassworks.dev/android) or [directly on the tablet](https://kiln.glassworks.dev/android/tablet); Android 6 and 7 use the legacy build (frozen browser engine, less testing, meant for your local Home Assistant only). Mount it on a tabletop stand or a model-specific wall mount with a wall charger.
- **[Google Pixel Tablet](https://www.glassworks.dev/frames/google-pixel-tablet) (stable, Clarity B in Browser / A+ premium in Vitro beta):** 10.95-inch (`2560 x 1600`), Tensor G2, Android 13 at launch (updated by Google; tested on Android 17), with a magnetic Charging Speaker Dock that Home Assistant can sense. It's the fastest device we've graded so far (0.22 s heavy usable and 0.39 s cold restart on Vitro). Google no longer sells it directly, so check retail or used listings.
- **[Samsung Galaxy Tab A 10.1 (2019, SM-T510)](https://www.glassworks.dev/frames/samsung-galaxy-tab-a-10-1-2019) and [(2016, SM-T580)](https://www.glassworks.dev/frames/samsung-galaxy-tab-a-10-1-2016) (stable, ungraded):** Both are common 10.1-inch (`1920 x 1200`) tablets tested with Generic Android. The 2019 Wi-Fi model (SM-T510, 2 or 3 GB RAM) works on Samsung's stock Android 11 (32-bit apps only; LTE SM-T515 is untested). The 2016 model (SM-T580, 2 GB RAM) was tested on an unofficial 64-bit LineageOS build (flashing LineageOS is a separate step that wipes the tablet; Samsung's stock 32-bit Android 8.1 is untested).
- **[Apolosign Digital Calendar](https://www.glassworks.dev/frames/apolosign-calendar) (beta, unverified, ungraded):** If you want a huge 15.6", 21.5", or 27" matte wall calendar with no battery and VESA 100 x 100 mounting (corded DC power, Rockchip RK3576, 4 GB RAM, Android 15 to 16, US market), it runs Generic Android (`easy` install). Note that it has no built-in camera or proximity sensor, and it hasn't been verified on a Glassworks bench unit yet.

## How I'd pick

- **Already have a spare Android tablet?** Start there for free. Put it on the counter for a day, test wake-on-approach, and use the [kitchen light test](https://www.glassworks.dev/blog/slow-home-assistant-dashboard-android) to see whether you even need new hardware.
- **Want the easiest dedicated mains panel with a big screen and physical buttons?** [Shelly Wall Display XL](https://www.glassworks.dev/frames/shelly-wall-display-xl) (stable, Clarity A on Vitro, no disassembly; check EU vs. US box model).
- **Want a wide 230 V switch-box panel with a built-in Zigbee/Thread radio and dual relays?** [Aqara Panel Hub S1 Plus](https://www.glassworks.dev/frames/aqara-s1-plus) (stable, Clarity A+ on Vitro, 230 V only).
- **Want a 4-inch square switch replacement?** [Shelly Wall Display X1i](https://www.glassworks.dev/frames/shelly-wall-display-x1i) (stable, no disassembly, 1 GB RAM on Vitro, EU box) or [SONOFF NSPanel Pro (Gen 2)](https://www.glassworks.dev/frames/sonoff-nspanel-pro-gen2) (beta, 2 GB RAM, dual relays, built-in Zigbee/Thread radio, opens back cover).
- **Have a tall US switch box and no need for a local relay?** Look at the [SONOFF NSPanel Pro 120](https://www.glassworks.dev/frames/sonoff-nspanel-pro-120) (beta, check local electrical approval) or verify the US Shelly XL variant.
- **Have an Ethernet drop in the wall?** [Dahua VTH5341G-W](https://www.glassworks.dev/frames/dahua-vth5341g) (beta, 10-inch PoE with eight wired alarm inputs).
- **Want a full-length hallway display from the used market?** [lululemon Studio Mirror](https://www.glassworks.dev/frames/lululemon-mirror) (verify Gen 1 Qualcomm vs. Mirror 1.1 NXP before flashing).

Still narrowing down your wiring and wall box? Walk through the [interactive buying guide](https://www.glassworks.dev/buying-guide) or browse every supported device on [glassworks.dev/frames](https://www.glassworks.dev/frames). And if you run Clarity on a tablet or wall panel we haven't graded yet, [share your report in GitHub Discussions](https://github.com/GlassworksHQ/glassworks/discussions/1391).
