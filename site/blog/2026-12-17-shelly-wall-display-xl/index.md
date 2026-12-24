---
title: "One button, zero screws: bringing up the Shelly Wall Display XL in a single evening"
date: 2026-12-17
author: "Eduardo"
summary: "How we went from unboxing a Shelly Wall Display XL to a reversible, browser-flashed Home Assistant wall panel in one evening, and why our open architecture and bring-up docs made it almost effortless."
draft: true
---

<!--
Draft. Hold until the Shelly Wall Display XL frame PRs merge to main and the Clarity grade is recorded.
Before flipping `draft: false`:
- Update `date:` and folder name to match publish day
- Replace `[bracketed]` links, Clarity grade, and beta/stable status
- Add `cover.webp` (1200x630) + `cover_alt` in frontmatter, plus a mounted/dashboard photo once ready
- Mention Vitro explicitly if this publishes after Glassworks 1.1
-->

If you scrolled all the way to the bottom of our [Glassworks 1.0](https://www.glassworks.dev/blog/glassworks-1-0) post, you may have spotted a mysterious screen still wearing its factory protective film.

That was the **Shelly Wall Display XL**. And if you're wondering how long it took to go from plugging in a USB-C cable for the first time to booting custom Glassworks branding, live temperature and humidity sensors, radar presence, relay control, and a full browser installer, the answer is **a single evening**.

We never opened the case, touched a single screw, booted Shelly's stock software once to enable ADB, or risked bricking the hardware.

![The Shelly Wall Display XL booting the custom Rockchip Glassworks splash screen on a wooden desk, still wearing its factory protective film](./boot-splash.webp)

## The easiest install we've shipped so far

Every wall panel we've brought up has had its own personality, and the Shelly Wall Display XL turned out to be the cleanest install of the bunch:

1. Hold the first physical button on the display and plug in USB-C.
2. Open **[Kiln](https://kiln.glassworks.dev)** in Chrome or Edge.
3. Click install.

That's really it. Your stock firmware version doesn't matter, you don't need to chase an exploit tied to a specific software release, and you never have to pry open the housing looking for serial pads.

Because Kiln talks directly to the Rockchip SoC's hardware USB boot mode, the mod has two properties we care deeply about:

- **Fully reversible:** Kiln backs up what it changes before writing and verifies every step, so you always have a clean way back to stock Shelly firmware.
- **Effectively unpatchable:** Because this entry path lives in the chip's boot ROM rather than an Android bug, closing it would require burning a hardware eFuse over the air, which vendors almost never risk shipping to devices in the field.

## What works on the Shelly Wall Display XL

Once it boots, the XL behaves just like every other Glassworks panel. Your own Home Assistant dashboard fills the 1280×800 screen, and the display joins Home Assistant as a single native ESPHome device with nothing to install from HACS, no cloud dependency, and updates right under _Settings → Updates_.

Out of the box, you get the full Glassworks feature set (Assist local voice with `microWakeWord`, Timers, Sendspin synced multi-room audio, Notifications, Diagnostics, Improv BLE onboarding, and Bluetooth Proxy) alongside the XL's own hardware exposed as native entities:

- **Built-in relay**, controllable directly from Home Assistant
- **Radar presence**, waking the screen quickly when someone walks up
- **On-board climate sensors**, reporting live temperature and humidity from the internal CHT8305 sensor
- **Native Rockchip branding**, from the early boot splash and 1280×800 boot animation to the _"Glassworks is starting…"_ screen and `Glassworks_NNNN` setup hotspot

[Clarity grade note: insert the XL's public Clarity grade and summary once measured on main, plus Vitro numbers if this goes out after 1.1.]

## Why it took an evening instead of months

Bringing up the Aqara Panel Hub S1 Plus took weeks of taped UART wires, DRAM timing trial and error, and building every layer of the stack for the first time. Cracking open the stock lululemon Studio Mirror meant writing a fastboot probe and a root kernel-module hook just to see what lived on its partitions.

On the Shelly Wall Display XL, every hard-won piece of architecture from those first two devices paid off all at once.

### Core and the Pane API stayed out of the way

Everything in Glassworks Core (the ESPHome server, web engine, Assist voice pipeline, Sendspin playback, Notifications, Timers, Diagnostics, Improv BLE, and Bluetooth Proxy) ran on the XL with almost zero frame-specific glue.

On the Android side, we only had to write four small, focused pieces:

- `ShellyXlFrame` to wire up the device's hardware profile
- `RadarPresence` for the on-board radar sensor
- `ClimateSensorsPane` for the CHT8305 temperature and humidity readings
- `:pane-xl-relay` to expose the physical relay

Everything else just worked.

### Kiln really is a frame-neutral installer

The Shelly Wall Display XL runs a **Rockchip** SoC, a completely different chip family from the Allwinner A133 in the S1 Plus and the Qualcomm MSM8916 in the Studio Mirror.

Even so, adding Rockchip support to Kiln meant implementing three clean building blocks:

- `@glassworks/rockusb` for talking to Rockchip's USB boot mode over WebUSB
- `arm64-v8a` boot patching
- Rockchip `RSCE` splash image replacement

Those pieces plugged straight into Kiln's existing wizard, backup and restore flow, and contract test suite without duplicating a single UI screen. Better yet, all three are completely frame-neutral, which means the *next* Rockchip Android wall panel someone plugs into Kiln will be even faster to bring up.

### Root contracts and boot branding did the heavy lifting

Because our root-side loader (`glassworks_loader.sh`), `FrameAgentContract`, resource overlays, and boot branding generator already define clear boundaries between the shared core and a specific device, getting from bare hardware to a custom early Rockchip splash, a crisp 1280×800 animation, and a live setup hotspot felt like filling in a specification rather than building a custom ROM from scratch.

## Bring-up docs built for AI agents from day one

One of our strongest rules from the start has been to write everything down: every dead end, every read-first/write-second safety rule, every partition layout, and our step-by-step [hardware bring-up guide](../../../docs/research/bringup.md).

AI coding agents have been part of Glassworks since the very beginning, and we didn't write those docs just for human contributors. We structured them so an agent can actually pick them up and run. Because the repository spells out the exact safety invariants (back up before writing, hash everything, verify reads, keep a reversible path), the architecture contracts (`Frame`, panes, Kiln recipes, root loader), and dozens of real examples from earlier devices, an agent can read the bring-up guide, inspect a newly connected panel over USB, and methodically work through the entire bring-up loop.

You still need a human at the bench reviewing assumptions, checking safety rules, and watching real hardware boot. That's non-negotiable whenever flash storage is involved. Still, turning hardware reverse engineering from tribal knowledge into a documented, testable contract changes what's possible. Supporting a new wall panel stops being a multi-month solo grind and starts looking like an evening project.

## Try it, or help bring up the next Rockchip panel

The Shelly Wall Display XL is available now as a stable frame in **[Kiln](https://kiln.glassworks.dev)**.

- **Frame page & install steps:** [Shelly Wall Display XL](../../../frames/shelly-wall-display-xl/README.md)
- **Hardware research notes:** [Shelly Wall Display XL research notes](../../../frames/shelly-wall-display-xl/README.md#research-notes)
- **Hardware bring-up playbook:** [docs/research/bringup.md](../../../docs/research/bringup.md)
- **Community & testing:** [Glassworks Discord](https://discord.gg/hHpf77fBMj)

Now that Rockchip USB flashing, `arm64-v8a` boot patching, and `RSCE` splash replacement are part of the shared toolkit, a whole new class of wall displays is suddenly within reach. If you have a Rockchip or Allwinner panel sitting on your desk and want to try the bring-up playbook yourself (with or without an agent riding shotgun), jump into `#bring-up` on Discord and let's see what boots next.
