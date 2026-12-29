---
title: "Running Home Assistant on a secondhand lululemon Mirror (Gen 1 vs. Mirror 1.1)"
date: 2026-12-29
author: "Eduardo"
summary: "You don't need a Raspberry Pi for a lululemon Mirror dashboard. Compare Gen 1 and Mirror 1.1, check which board you have, and install with Kiln."
---

If you picked up a secondhand lululemon Studio Mirror, or have one sitting unplugged in the corner since lululemon discontinued it, you don't need a Raspberry Pi to turn it into a Home Assistant dashboard.

You don't need an aftermarket HDMI controller board either. Both generations of the Mirror already have an Android computer mounted behind the glass. Glassworks reuses that built-in mainboard and installs straight from Chrome or Edge using Kiln.

Before you start, here is the one hardware trade-off to know up front: **neither Mirror has a touchscreen.** If you're picturing a giant wall tablet where you tap light switches and drag sliders, this isn't that. A Mirror works best as an ambient, glanceable dashboard driven by Home Assistant automations, voice commands, and motion wake when someone walks up.

## First: which Mirror do you actually have?

There are two completely different hardware revisions out in the wild:

- **Original Mirror (Gen 1, stable):** a Qualcomm MSM8916 board running Android 6.0.1 (stock software 1.x).
- **Mirror 1.1 (Gen 2, beta):** an NXP i.MX8M Mini board running stock Android 10 (Mirror OS 5.1.0).

**Screen size (40 inches vs. 43 inches), purchase year, and "Studio" branding cannot tell you which board is inside.** Around 2022, lululemon rebranded Mirror to "lululemon Studio Mirror" and shifted marketing from 40-inch Samsung panels to 43-inch BOE panels. That was a display panel change, and as our [Mirror revision notes](../../../frames/lululemon-mirror/research/revisions.md) document, nothing public ties screen size, year bought, or branding reliably to the internal mainboard.

Never guess and flash the wrong installer. The two boards use different processors, bootloaders, and partition layouts, and flashing Gen 1 images onto a Mirror 1.1 can leave it unable to boot.

To identify which one you have before opening the case (or before buying secondhand), check either of these:

- **Stock firmware version:** `1.x` is the Original Mirror (v1 / Gen 1), and `5.x` is Mirror 1.1 (v1.1).
- **FCC ID on the back regulatory label:** `2AOSD-RLSYM1R0` is the Original Mirror (Gen 1), while `Contains FCC ID: VPYLBEE5HY1MW` (the Murata 1MW wireless module) is Mirror 1.1.

Once you open the back cover to install, confirm the board visually before flashing anything:

- **Mirror 1.1 (NXP):** look next to the NXP chip for two 4-pin headers labeled `A53_UART` and `M4_UART`.
- **Original Mirror (Qualcomm):** look for the Qualcomm MSM8916 board and the small green button board carrying the `VOL-` (`SW3`) fastboot button. When you connect in fastboot mode, Kiln also verifies that the unit reports `MSM8916` and the expected partition sizes before writing anything.

![Close-up of the lululemon Studio Mirror 1.1 NXP board showing the 1.8 V A53_UART header next to M4_UART, with GND, RX, TX, and the unused square 1.8 V pad labeled](../../../frames/lululemon-mirror-1.1/research/board-recovery.webp)

## Gen 1 vs. Mirror 1.1 at a glance

| | Original Mirror (Gen 1) | Mirror 1.1 (Gen 2) |
| --- | --- | --- |
| Status | Stable | Beta |
| Stock firmware / FCC ID | `1.x` / `2AOSD-RLSYM1R0` | `5.x` / `VPYLBEE5HY1MW` |
| Processor and memory | Qualcomm MSM8916, 1 GB RAM (930 MB usable) | NXP i.MX8M Mini, 2 GiB RAM, 16 GB eMMC |
| Android and Glassworks build | Android 6.0.1 (legacy Glassworks build) | Stock Android 10 (standard ARM64 Glassworks build) |
| What you need to install | Chrome or Edge, micro-USB data cable, back cover off for `VOL-` | Chrome or Edge, USB cable, 1.8 V USB-TTL adapter on `A53_UART` once |
| Backups and going back | Stock-in-place install saves a restore point for lululemon's system; full image replaces it permanently | Automatic 6-partition browser backup; keeps stock Android 10 partitions untouched (Undo is built and tested in software, not yet confirmed on hardware) |
| Clarity performance grade | Web **E**, Vitro **B (provisional)** | Not graded yet |

## Living with a dashboard that has no touchscreen

No touchscreen sounds limiting until you think about what a full-length mirror is actually good at. Nobody wants fingerprints smeared down the middle of a mirror anyway.

Design the Mirror's view to be read at a glance from a few feet away: weather, calendar, household status, commute times, or a camera feed when someone rings the doorbell. A dark background works especially well behind two-way mirror glass, because black pixels stay reflective while text and status tiles float cleanly over your reflection.

Because Glassworks exposes the Mirror to Home Assistant over ESPHome (with nothing custom installed in Home Assistant), you still have plenty of ways to drive it:

- **Wake on approach.** On Gen 1, the Camera pane uses the built-in 5 MP front camera for local motion detection. In *Presence only* mode, no images leave the Mirror, and the screen wakes when you walk up. When idle, Glassworks turns off only the backlight rather than using Android's own screen-off, which otherwise leaves lines across this panel.
- **Voice and speakers.** On Gen 1, the built-in microphone runs Assist with local wake word detection and on-screen voice timers. The stereo speakers support synced Music Assistant playback through Sendspin.
- **Automations and alerts.** Home Assistant can control screen brightness, play a video or audio link, or pop up notifications. Because there is no touch input, urgent notifications with no tag or timeout dismiss automatically on Gen 1 after two minutes.
- **Bluetooth LE proxy.** On Gen 1, the built-in Bluetooth LE radio (WCN3660B) acts as a Home Assistant Bluetooth proxy once location permission is granted.

Mirror 1.1 has a camera, microphone, quad-channel speaker output, Wi-Fi, and Bluetooth LE verified on the board, and runs the standard ARM64 Glassworks app. Because the Mirror 1.1 frame is still in beta, per-pane support and testing there are still catching up to Gen 1.

You also don't need a touchscreen to set either Mirror up. Kiln walks you through Wi-Fi and Home Assistant sign-in from your computer browser or from your phone via QR code.

## Original Mirror (Gen 1, Qualcomm MSM8916)

If you have the Qualcomm board, the [lululemon Studio Mirror frame](https://www.glassworks.dev/frames/lululemon-mirror) is stable and installs from Chrome or Edge at [kiln.glassworks.dev/lululemon-mirror](https://kiln.glassworks.dev/lululemon-mirror).

You will need a micro-USB data cable and to remove the back cover (or open the rear service hatch if your unit has one) to hold the **VOL- (SW3)** button while switching power on. Don't hold both buttons, since that enters Qualcomm EDL mode, and `VOL+` opens lululemon's updater. On macOS there is no driver setup; Windows uses Zadig to bind WinUSB to `18d1:d00d` once, and Linux needs a one-line udev rule (both are documented in the [Mirror setup guide](../../../frames/lululemon-mirror/README.md#one-time-setup-for-your-computer)).

Kiln gives you two ways to install:

1. **Glassworks on the stock software (recommended if you want a way back to lululemon's system).** This keeps lululemon's Android 6.0.1 system in place and changes only `services.jar` (plus the boot animation where it can) across two fastboot trips. Before writing anything, Kiln saves a verified restore point of those exact blocks in your browser and offers a copy to download. App data starts fresh, and lululemon's own apps and offline setup hotspot are turned off. If you ever want to go back, open [kiln.glassworks.dev/lululemon-mirror/undo](https://kiln.glassworks.dev/lululemon-mirror/undo) with your restore point.
2. **Glassworks (full image).** This flashes the community Lemon Glass Panes Android 6.0.1 image with Glassworks bundled as a privileged system app and unused phone and carrier apps removed to free RAM. Because the Mirror's Qualcomm bootloader cannot read partitions back, Kiln cannot back up lululemon's original firmware on this path, so the full image permanently replaces lululemon's system. If you want to switch away later, Kiln offers a one-click path to flash the plain Lemon Glass Panes image instead.

Either way, Gen 1 runs the legacy Android 6 build of Glassworks (a frozen browser engine locked strictly to your Home Assistant address) and gets updates through Home Assistant under **Settings → Updates**.

### Performance on Gen 1: why Vitro makes the difference

The original Mirror has 1 GB of RAM, with 930 MB available to Android. That is tight for a modern web dashboard.

In our [Clarity](https://www.glassworks.dev/blog/clarity) benchmark, the Gen 1 Mirror scored **Clarity E** in browser mode. Light dashboards open in about 2.2 seconds, typical dashboards keep the browser busy for several seconds after drawing, and on the heavy 120-card test dashboard the Mirror ran out of memory in all three runs so Android closed the page.

Turning on [Vitro](../../../docs/vitro.md), our experimental native Android renderer (beta on Gen 1), jumps the exact same hardware to **Clarity B (provisional)**. Views open in about half a second, typical dashboards with a live WebRTC camera play smoothly (first frame around 1.4 seconds with zero stalls), and peak app memory drops from 346 MB in the browser to 230 MB. Heavy 120-card views still keep the board busy for about 3 seconds after drawing, and the grade is provisional only because one Clarity clock check ran slightly past its 20 ms limit over the Mirror's network connection.

Two practical tips for living with 1 GB of RAM on Gen 1:

- **Check your YAML first.** Run your Mirror view through the [Vitro dashboard checker](https://www.glassworks.dev/vitro#vitro-check) to see if any custom card or layout option forces the page back into the browser.
- **Keep the Mirror's live camera stream off unless you need it.** Using the Camera pane in *Presence only* mode to wake the screen is fine, but turning on the Mirror's ONVIF/RTSP video stream for Home Assistant uses memory the dashboard needs and can cause reloads.

## Mirror 1.1 (Gen 2, NXP i.MX8M Mini)

If you opened the back and found the NXP chip with `A53_UART` and `M4_UART`, use the [Mirror 1.1 frame](https://www.glassworks.dev/frames/lululemon-mirror-1.1) and [kiln.glassworks.dev/lululemon-mirror-1.1](https://kiln.glassworks.dev/lululemon-mirror-1.1).

This frame is in **beta**, with confirmed real-hardware installs running end-to-end through Wi-Fi, Home Assistant sign-in, and cold restarts back into the dashboard.

Compared to Gen 1, the one-time setup asks for a little more hardware prep: alongside USB, you connect a **1.8 V USB-TTL serial adapter** to the `A53_UART` pads (`GND`, `RX`, and `TX`; leave the square `1.8 V` pad disconnected, and never apply 3.3 V or 5 V). There is no JTAG and no command line to type by hand. Kiln talks to stock U-Boot over WebSerial in Chrome or Edge and sends payloads over WebUSB fastboot.

Under the hood, Mirror 1.1 has a cleaner backup story than Gen 1:

- **Automatic backups before any write.** Kiln backs up six stock partitions in your browser, including a double-read check on `boot_a`, before modifying anything on the Mirror.
- **Stock Android 10 stays intact.** The signed hardware boot partitions (`boot0` and `boot1`), `boot_a`, `dtbo_a`, `vbmeta_a`, and the entire `super` partition (`system`, `vendor`, and `product` under `dm-verity`) remain untouched.
- **Reversible by design, with one beta caveat.** Kiln writes a Magisk-patched boot image (downloaded directly from Magisk and hash-verified) to `boot_b`, updates the 4 KiB U-Boot environment slot at `0x400000`, and disables all eight stock Mirror packages cleanly rather than uninstalling them. Switching from Trusty Keymaster to stock Android's software Keymaster requires wiping `/data` once. Clearing `0x400000` and restoring `boot_b` returns the Mirror to factory boot; Undo is built and covered by tests, **but we haven't confirmed it on a real Mirror 1.1 yet**, so save your backup download somewhere safe.

Once installed, Mirror 1.1 runs the standard ARM64 build of Glassworks on Android 10 with 2 GiB of RAM (plus 600 MiB of zram), and supports silent app updates and signed frame updates from Home Assistant. Vitro isn't published or Clarity-graded on Mirror 1.1 yet, so plan on browser rendering for now. For the full engineering breakdown, read the [Mirror 1.1 hardware notes](../../../frames/lululemon-mirror-1.1/research/hardware.md).

## Built on the mirror-repurposing community's work

Glassworks brings the panel app and the browser installer, but unlocking these mirrors in the first place came from community hardware researchers who spent months probing bootloaders, kernels, and partitions:

- **Original Mirror (Gen 1):** [git-nimrod](https://github.com/git-nimrod) built [Lemon Glass Panes](https://github.com/git-nimrod/glass-panes), the Android 6.0.1 system image Kiln fetches through a pass-through proxy without storing it. Hardware and revision research came from [repairman29](https://github.com/repairman29) ([lululemon-mirror-repurpose](https://github.com/repairman29/lululemon-mirror-repurpose)), [Onemoremichael](https://github.com/Onemoremichael) ([lulu-mirror-software-only](https://github.com/Onemoremichael/lulu-mirror-software-only)), [olm3ca](https://github.com/olm3ca) ([mirror](https://github.com/olm3ca/mirror)), and [MDME](https://mdthats.me/) ([Smart Mirror Teardown](https://mdthats.me/projects/lululemon-smart-mirror-p1/)).
- **Mirror 1.1 (Gen 2):** [John Aselton](https://github.com/jaselton) ([mirror-imx8-research](https://github.com/jaselton/mirror-imx8-research)), [jmurzy](https://github.com/jmurzy) ([mirror1.1](https://github.com/jmurzy/mirror1.1)), and [ikiiftekhar2](https://github.com/ikiiftekhar2) ([LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror)) documented the NXP board, `A53_UART` U-Boot access, backups, and persistent `boot_b` booting, alongside [topjohnwu](https://github.com/topjohnwu)'s [Magisk](https://github.com/topjohnwu/Magisk) for root.

## Where to start

If you haven't opened your Mirror yet, take the back cover off first and confirm which board you have:

- **Qualcomm MSM8916 (Gen 1):** start on the [lululemon Studio Mirror page](https://www.glassworks.dev/frames/lululemon-mirror) or open [Kiln](https://kiln.glassworks.dev/lululemon-mirror).
- **NXP i.MX8M Mini (Mirror 1.1):** review the [Mirror 1.1 page](https://www.glassworks.dev/frames/lululemon-mirror-1.1) and [README](../../../frames/lululemon-mirror-1.1/README.md) before opening [Kiln for Mirror 1.1](https://kiln.glassworks.dev/lululemon-mirror-1.1).

If you open yours up and find a board label or stock software build that doesn't match either guide, stop before writing anything and [open an issue on GitHub](https://github.com/GlassworksHQ/glassworks/issues/new/choose) with what you see.
