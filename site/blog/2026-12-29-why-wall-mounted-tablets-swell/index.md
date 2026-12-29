---
title: "Why wall-mounted tablets swell, and battery-free Home Assistant panels that don't"
date: 2026-12-29
author: "Eduardo"
summary: "Heat and staying at 100% charge make wall tablets swell. Here is how to protect a tablet you already own, plus battery-free panels that run Glassworks."
draft: true
---

You walk past your hallway tablet one morning and notice a thin line of backlight leaking out along the edge of the glass. You didn't drop it. The battery inside is swelling.

Wall duty is about the hardest job you can hand a consumer tablet battery. If a tablet you own is already visibly bulging or the screen is lifting away from the frame, stop here: unplug it, take it off the wall, and recycle it or have the battery replaced safely. Don't keep charging a swollen cell.

If your tablet is still flat, or you are still deciding what to put on the wall, you have two practical options. You can take much better care of the battery in a tablet you already own, or you can pick a dedicated panel that has no battery at all.

## Why wall-mounted tablets swell

Lithium-ion pouch batteries age fastest when two stresses happen at the same time: high voltage and sustained heat. A tablet mounted on a wall hits both around the clock.

- **Held at 100% continuously.** Consumer tablets expect to charge up, run down on the sofa, and rest in between. Leaving a lithium-ion cell pinned at 100% state of charge for months keeps it at peak voltage nonstop, which speeds up chemical breakdown inside the pouch.
- **Heat trapped behind a flush mount.** On a table, the back of a tablet sheds heat into the room. Press that same tablet flat against drywall or seal it inside a tight frame, and the heat stays right next to the battery.
- **Screen-on heat all day.** An always-on backlight, live camera feeds, or a heavy browser dashboard keep the display and processor warm for 12 to 24 hours a day.

Over months or a couple of years, that combination breaks down the electrolyte inside the cell and produces gas. The sealed pouch expands with nowhere to go, pushing the screen or back cover outward.

## How to protect a tablet you already own

If you already have a spare Android tablet and want to try it as a dashboard (our [Android tablet wall panel guide](https://www.glassworks.dev/blog/android-tablet-home-assistant-wall-panel) walks through testing one on the counter first), four changes take most of the stress off the battery.

### 1. Turn on the tablet's built-in charge limit

Before buying extra hardware, check Android's battery settings. Many recent tablets can stop charging around 80% on their own:

- **Samsung Galaxy tablets:** look for **Battery protection** in Android Settings. Maximum mode stops charging at 80%.
- **Lenovo tablets:** many models include a battery protection mode that holds the battery in a lower band while plugged in continuously.
- **Google Pixel Tablet:** turn on **Charging optimization** (Limit to 80%), or rely on Hub Mode's built-in charge limiting when docked.

If your tablet has a native 80% cap, use it. It handles the battery at the hardware level and never forgets when Wi-Fi blips.

### 2. Cycle power with Home Assistant and a smart plug or PoE switch

Older and budget tablets often have no built-in charge limit. If you run [Glassworks for generic Android](https://www.glassworks.dev/frames/generic-android), the tablet joins Home Assistant as a native ESPHome device with **Battery level** and **Charging** sensors enabled out of the box (see the [Diagnostics entities reference](https://www.glassworks.dev/docs/esphome#diagnostics)).

Plug the tablet's charger into a smart plug, or feed it from a PoE splitter on a manageable PoE switch, and set up two simple rules in Home Assistant:

1. Turn the charger on when **Battery level** drops below 25% or 30%.
2. Turn the charger off when **Battery level** reaches 75% or 80%.

You can also enable **Battery temperature** and **Battery health** on the tablet's device page in Home Assistant if you want a notification whenever the battery runs unusually warm.

### 3. Let the screen sleep when nobody is looking

An always-on display is one of the easiest sources of heat to remove.

- In Glassworks, set **Settings → Screen → Turn off when idle** (or use the `idle_timeout` entity in Home Assistant) so the backlight turns off a couple of minutes after the last tap.
- Wake the screen by touching it, using the tablet's proximity sensor, or turning on the **Camera** pane for motion-based wake on approach.
- Import the [Panel night mode blueprint](https://www.glassworks.dev/docs/blueprints#panel-night-mode) to shorten idle timeouts and cap automatic brightness overnight.

### 4. Give the mount some airflow

Avoid completely sealed flush mounts that trap the back of the tablet tight against the wall. Look for a mount with ventilation cutouts or a small air gap behind the tablet, and make sure you can lift it out easily if you ever need to check the case or replace a cable. Our [Android wall mount notes](https://www.glassworks.dev/docs/frames/generic-android#choosing-a-wall-mount) cover what to check before ordering. Keep the panel out of direct afternoon sun and away from heaters or stoves.

## Battery-free panels that run Glassworks

Good charge habits can add years to a tablet, but a lithium-ion battery is still a wear item. If you are buying new hardware for a permanent wall spot, choosing a display built without a battery removes the swelling problem altogether.

Glassworks supports several battery-free panels across mains-wired wall switches, PoE intercoms, corded mirrors, and commercial Android displays:

| Panel | Screen | Power | Status | Key details |
| --- | --- | --- | --- | --- |
| [Shelly Wall Display XL](https://www.glassworks.dev/frames/shelly-wall-display-xl) | 10.1" (1280×800) | Mains (in-wall) | Stable | Built-in mains relay, radar presence, 4 physical bezel buttons with LEDs. |
| [Shelly Wall Display X2i](https://www.glassworks.dev/frames/shelly-wall-display-x2i) | 6.95" (1440×720) | Mains (in-wall) | Stable | 2 GB RAM, auto-rotate, interchangeable 1- or 2-relay base (EU wall boxes). |
| [Shelly Wall Display X1i](https://www.glassworks.dev/frames/shelly-wall-display-x1i) | 4" square (720×720) | Mains (in-wall) | Stable | Compact switch-sized panel, 1 GB RAM (starts on Vitro beta to save memory). |
| [Aqara S1 Plus](https://www.glassworks.dev/frames/aqara-s1-plus) | 6.9" (1440×720) | Mains (in-wall, 230 V) | Stable | Wired wall base, time-of-flight presence, built-in Zigbee and Thread radio. |
| [SONOFF NSPanel Pro 120](https://www.glassworks.dev/frames/sonoff-nspanel-pro-120) | 4.7" portrait (750×1334) | Mains (120-type box) | Beta | Built-in Zigbee and Thread radio (beta), no relays fitted. |
| [SONOFF NSPanel Pro (Gen 2)](https://www.glassworks.dev/frames/sonoff-nspanel-pro-gen2) | 3.95" square (480×480) | Mains (86/EU box) | Beta | 2 GB RAM, Android 11, dual mains relays, built-in Zigbee and Thread radio (beta). |
| [Dahua VTH5341G-W](https://www.glassworks.dev/frames/dahua-vth5341g) | 10" (1024×600) | 802.3af PoE | Beta | Wired Ethernet and PoE, 2 GB RAM, 8 wired alarm inputs and 2 GPIO outputs. |
| [lululemon Studio Mirror](https://www.glassworks.dev/frames/lululemon-mirror) | 40" portrait (1080p) | AC cord | Stable | Touchless two-way mirror, legacy Android 6.0.1 build, Qualcomm board only. |
| [lululemon Studio Mirror 1.1](https://www.glassworks.dev/frames/lululemon-mirror-1.1) | 40"/43" portrait (1080p) | AC cord | Alpha | NXP Android 10 board, touchless, requires a 1.8 V USB-TTL adapter once. |
| [Apolosign Digital Calendar](https://www.glassworks.dev/frames/apolosign-calendar) | 15.6", 21.5", 27" | DC cord | Beta | Matte wall-mounted Android 15/16 calendar, runs generic Android (no root). |
| [Generic Android PoE/DC panels](https://www.glassworks.dev/frames/generic-android) | Varies | PoE or DC | Stable | Commercial battery-free Android wall panels running the standard or legacy app. |

### Mains-powered in-wall displays

If you already have a light switch box with a neutral wire, an in-wall display is the cleanest battery-free option. Everything runs off mains power behind the drywall, with no trailing cables and no battery to check.

- **Shelly Wall Display XL, X2i, and X1i (stable):** All three install over USB through Kiln without opening the case and keep a reversible Undo path back to Shelly's software. The XL is the easiest to live with as a main room dashboard thanks to its 10.1-inch screen, radar presence, and four physical buttons. The X1i has 1 GB of RAM on Android 11, so new installs start with Vitro (beta) to keep memory usage low. On the X2i, Shelly firmware 2.8.6 and later requires a 220 kΩ resistor across two rear pins to enter recovery.
- **Aqara S1 Plus (stable):** A 6.9-inch wide panel for 230 V, 86-type wall boxes with a wired relay base, time-of-flight presence sensor, and a built-in Zigbee and Thread radio. The back cover comes off once during Kiln setup to press the recovery button.
- **SONOFF NSPanel Pro 120 and Gen 2 (beta):** Compact mains-powered panels with on-board Silicon Labs Zigbee and Thread radios. Both are currently in beta and require opening the case once (with mains disconnected) to reach the internal USB port and UBOOT button or pad. The 120 fits tall 120-type boxes and has no relays; Gen 2 fits 86/EU boxes and includes two built-in mains relays plus 2 GB of RAM on Android 11.

### PoE intercom panels

If you have Ethernet pulled to the wall instead of mains wiring, a PoE wall panel delivers data and power over one cable with no battery inside.

- **Dahua VTH5341G-W (beta):** A 10-inch landscape intercom running 64-bit Android 8.1 with 2 GB of RAM, 802.3af PoE Ethernet, 8 wired dry-contact alarm inputs, and 2 wired GPIO outputs. It has no built-in presence sensor, so you wake it by tapping the screen or triggering it from a room sensor in Home Assistant. First install opens the rear plastic shell once to bridge two test pads during PoE boot; updates and Undo after that need no tools.

### Wall-powered mirrors and large corded displays

Some of the biggest battery-free Home Assistant displays are corded wall screens that never included a battery in the first place.

- **lululemon Studio Mirror (stable) and Mirror 1.1 (alpha):** Discontinued 40-inch and 43-inch fitness mirrors sold used, with a portrait 1080p screen behind two-way glass, stereo speakers, a microphone, and a front camera for wake on approach. There is no touchscreen. The original Qualcomm MSM8916 revision is stable on the legacy Android 6.0.1 build (frozen browser engine locked to your Home Assistant address). The later NXP Android 10 revision (Mirror 1.1) is experimental alpha and needs a 1.8 V USB-TTL adapter once during installation. Check the board before flashing, because screen size alone doesn't identify which revision you have.
- **Apolosign Digital Calendar (beta):** 15.6-inch, 21.5-inch, and 27-inch matte wall-mounted Android calendars powered by a DC cord with no battery. They run Glassworks for generic Android as a normal app with no root. Status is beta and not yet verified on a Glassworks bench unit.

### Generic battery-free Android PoE and DC panels

Commercial wall tablets built for conference rooms, reception desks, and digital signage are often sold without an internal battery, powered by 802.3af/at PoE or a 12 V DC barrel jack. Most run standard Android 8 or newer and work with [Glassworks for generic Android](https://www.glassworks.dev/frames/generic-android) (stable) with no root required. Install with [Kiln over USB](https://kiln.glassworks.dev/android) or download the APK directly from [Kiln on the panel](https://kiln.glassworks.dev/android/tablet).

One small detail we built for these panels: some battery-free Android boards still report a dummy battery reading under 1 V in software. Glassworks detects that and hides the battery entities in Home Assistant automatically instead of showing a stuck 0% battery.

## Choosing what fits your wall

If you already own a working Android tablet, there is no reason to throw it out. Cap charging at 80% (or cycle a smart plug with Glassworks' battery sensor), let the screen turn off when idle, and give the back of the tablet room to breathe.

If you are buying something new for a permanent spot on the wall, skip the battery from day one. Browse [all supported frames](https://www.glassworks.dev/frames), or use the [Glassworks buying guide](https://www.glassworks.dev/buying-guide) to filter battery-free panels by your country, wall box, neutral wire, and screen size.
