---
title: "Turn an Amazon Fire HD 8 or HD 10 into a Home Assistant wall panel from your browser"
date: 2026-12-29
author: "Eduardo"
summary: "Skip juggling Fire Toolbox, Fully Kiosk, and manual ADB tweaks. Kiln now has a beta browser setup for Fire HD 8 and HD 10 with zero root and 1-click Undo."
draft: true
---

If you ask around for the cheapest way to put a Home Assistant dashboard on a wall, the answer is almost always an Amazon Fire HD 8 or Fire HD 10. Used or on sale, they regularly land around $35 to $50, they already have a decent IPS touchscreen, a microphone, stereo speakers, a front camera, Bluetooth LE, and USB-C (plus Qi wireless docks on the Plus models).

The annoying part has never been the price. It is the setup tax.

Until now, turning a Fire tablet into a clean Home Assistant panel meant stitching together Fire Toolbox on Windows, paying for a kiosk browser license, fighting lockscreen ads, figuring out whether your 64-bit Fire tablet secretly runs a 32-bit version of Android, and hoping you remember every ADB toggle if you ever want to hand the tablet back to your family as a normal Fire tablet.

Today we are launching a **beta Amazon Fire Tablet frame** in Kiln at [kiln.glassworks.dev/amazon-fire-tablet](https://kiln.glassworks.dev/amazon-fire-tablet) (and an on-device Silk Browser download at [kiln.glassworks.dev/amazon-fire-tablet/tablet](https://kiln.glassworks.dev/amazon-fire-tablet/tablet)).

Before you plug anything in, here is the honest status up front: **this frame is a brand-new beta and has not been verified on a Glassworks bench unit yet.** Every model check, ABI rule, and Fire OS ADB step was built from Amazon Developer specifications, public Fire Toolbox / Fire-Tools / XDA documentation, and 355 simulated tests. It does not unlock the bootloader, does not root the tablet, and writes zero partitions, so it is safe to try, and we are actively looking for Fire HD 8 and Fire HD 10 owners to test it on real hardware and report what happens.

## Supported models (Fire OS 7 and Fire OS 8)

The [Amazon Fire Tablet frame](https://www.glassworks.dev/frames/amazon-fire-tablet) covers the modern Fire HD 8 and Fire HD 10 generations running Fire OS 7 (Android 9, API 28) and Fire OS 8 (Android 11, API 30):

| Model | Gen and Year | `ro.product.model` | Fire OS (Android) | Screen |
| --- | --- | --- | --- | --- |
| **Fire HD 8 / HD 8 Plus** | 10th Gen (2020) | `KFONWI` | Fire OS 7 (Android 9) | 1280 x 800 |
| **Fire HD 8 / HD 8 Plus** | 12th Gen (2022 / 2024) | `KFRAWI`, `KFRAPWI`, `KFRASWI` | Fire OS 8 (Android 11) | 1280 x 800 |
| **Fire HD 10** | 9th Gen (2019) | `KFMAWI` | Fire OS 7 (Android 9) | 1920 x 1200 |
| **Fire HD 10 / HD 10 Plus** | 11th Gen (2021) | `KFTRWI`, `KFTRPWI` | Fire OS 7 (Android 9) | 1920 x 1200 |
| **Fire HD 10** | 13th Gen (2023) | `KFTUWI` | Fire OS 8 (Android 11) | 1920 x 1200 |

It runs the existing `generic-android` build of Glassworks right now with no special app release needed. (If you own a Fire 7 or Fire Max 11, you can still install Glassworks through the standard [Generic Android](https://www.glassworks.dev/frames/generic-android) frame.)

One detail that trips up manual sideloading on Fire tablets is the **32-bit userspace trap**. Several 64-bit MediaTek Fire models, including the 2020 Fire HD 8, 2019 Fire HD 10, and 2021 Fire HD 10, actually run a 32-bit (`armeabi-v7a`) Android userspace to save RAM. Kiln reads the tablet's live `ro.product.cpu.abilist` over ADB before downloading anything and automatically picks the matching `arm64-v8a` or `armeabi-v7a` APK.

## What Kiln sets up in one browser flow

Everything runs in Chrome or Edge over WebUSB ADB with **zero boot unlock, zero root, and zero partition writes**.

1. **Enable USB debugging once.** Open **Settings → Device Options → About Fire Tablet**, tap **Serial Number** seven times, then turn on **Developer Options** and **USB debugging**. Plug in a USB-C data cable and open [kiln.glassworks.dev/amazon-fire-tablet](https://kiln.glassworks.dev/amazon-fire-tablet). (macOS works out of the box; Windows needs WinUSB bound to the Fire ADB interface `VID 0x1949` via Zadig, and Linux needs a one-line udev rule. If you don't want to touch a computer at all, open [kiln.glassworks.dev/amazon-fire-tablet/tablet](https://kiln.glassworks.dev/amazon-fire-tablet/tablet) in Silk Browser instead.)
2. **Install Glassworks and grant permissions.** Kiln installs the ABI-matched Glassworks APK and grants Microphone, Camera, `WRITE_SECURE_SETTINGS`, overlay (`SYSTEM_ALERT_WINDOW`), and Device Admin (`lockNow`) over ADB so you aren't clicking through five Fire OS permission menus.
3. **Apply reversible Fire OS kiosk tweaks.** Before touching any setting or package, Kiln saves the tablet's prior value and verifies read-back:
   - Turns off the Fire OS screensaver (`screensaver_enabled=0`).
   - Sets `stay_on_while_plugged_in=7` (covering AC, USB, and Qi wireless docks on Plus models) **only when Device Admin is granted**, so Fire OS deep sleep stops surfacing a swipe-to-unlock screen without breaking screen-off fallback.
   - Sets `LOCKSCREEN_AD_ENABLED=0` and disables `com.amazon.kindle.kso` where Fire OS allows it.
   - Sets Glassworks as the home launcher where Fire OS allows it, attempting `cmd package set-home-activity` first so Amazon's launcher is never disabled unless needed.
4. **Connect to Home Assistant over ESPHome.** No custom Home Assistant integration, no REST API keys, and no per-device license fee. Once Glassworks is running, your Fire tablet shows up in Home Assistant as a native ESPHome device with screen control, wake on approach via the front camera, Assist voice with timers, Bluetooth LE proxy, and Sendspin synced audio.

On 2 GB and 3 GB Fire tablets, Glassworks also gives you an optional way past sluggish webviews: [Vitro](../../../docs/vitro.md), our beta native Android Lovelace renderer, draws supported Home Assistant cards natively instead of spinning up a heavy browser engine on tight RAM. (We haven't run Clarity benchmarks on Fire HD hardware yet, so real-world reports comparing Web vs. Vitro on 2 GB units are especially helpful.)

## Honest about Fire OS 7.3.2.2+ and 8.3.1.9+ limits

Starting with Fire OS 7.3.2.2 (on 9th through 11th gen tablets) and Fire OS 8.3.1.9+ (on 12th and 13th gen tablets), Amazon locked core system packages (`com.amazon.firelauncher`, `com.amazon.kindle.kso`, and OTA updaters) as protected packages that reject `pm disable-user` over ADB.

Rather than failing the install, hanging on a dead launcher chooser, or bolting on fragile Accessibility or "System User" hacks, Kiln handles those boundaries cleanly:

- **Launcher behavior:** On older Fire OS builds where `com.amazon.firelauncher` can be disabled over ADB, Kiln only tries after confirming Glassworks is installed. On protected Fire OS 7.3.2.2+ and 8.3.1.9+ builds, Kiln detects the protection immediately, skips the chooser, and tells you upfront that the Home button still returns to Amazon's launcher.
- **Lockscreen ads:** Kiln sets `LOCKSCREEN_AD_ENABLED=0` on every build and disables `com.amazon.kindle.kso` only where Fire OS permits. On locked builds, Amazon background services or updates can flip the flag back; contacting Amazon support remains the permanent way to remove Special Offers.
- **OTA updaters stay untouched:** Kiln never disables Amazon OTA packages.
- **App updates need a tap:** Because Fire OS 7 (Android 9) and Fire OS 8 (Android 11) are below Android 12, updates delivered from Home Assistant prompt for a confirmation tap on the tablet.

## 1-click Undo back to stock Fire OS

Because Kiln records every previous Fire OS setting and package state before changing it, running **Undo** on [kiln.glassworks.dev/amazon-fire-tablet](https://kiln.glassworks.dev/amazon-fire-tablet) puts the tablet back to stock cleanly:

- Kiln restores saved Fire OS settings only when they still match what Kiln wrote, preserving any newer preference you changed yourself.
- Before uninstalling Glassworks, Kiln confirms that `com.amazon.firelauncher` (or another enabled launcher) is active so a Fire tablet is never left stranded without a home screen.
- If you ever uninstall Glassworks manually from Fire OS Settings on an older build where Kiln disabled the stock launcher, re-running Kiln Undo (or `adb shell pm enable com.amazon.firelauncher`) brings it straight back.

## A quick word on batteries and wall mounting

Like any consumer tablet, a Fire HD 8 or HD 10 has a lithium-ion battery inside. If you plan to keep one plugged in on a wall 24/7, put it on a smart plug scheduled to cycle charge rather than pinning it at 100% forever, and test it on a kitchen counter or stand for a day first (our [Android tablet wall panel guide](https://www.glassworks.dev/blog/android-tablet-home-assistant-wall-panel) covers wake on approach, idle timeouts, and mount ideas).

## Standing on the Fire tablet community's research

None of these Fire OS boundaries had to be guessed from scratch. This frame's research note ([hardware.md](../../../frames/amazon-fire-tablet/research/hardware.md)) and installer credits stand directly on years of work by the Fire tablet community:

- **[Fire Toolbox](https://xdaforums.com/t/windows-linux-tool-fire-toolbox-v36-1.3889604/)** by **[Datastream33](https://github.com/Datastream33)** on XDA, which documented the Fire OS 7.3.2.2+ and 8.3.x protected-package boundaries and `LOCKSCREEN_AD_ENABLED` behavior.
- **[Fire-Tools](https://github.com/mrhaydendp/fire-tools)** by **[mrhaydendp](https://github.com/mrhaydendp)**, an open-source cross-platform reference for Fire OS package names and ADB behavior (research reference only; no code is copied or shipped).

## Help us verify it on real Fire HD hardware

If you have a Fire HD 8 (10th or 12th gen) or Fire HD 10 (9th, 11th, or 13th gen) sitting in a drawer or already mounted on a wall, give [kiln.glassworks.dev/amazon-fire-tablet](https://kiln.glassworks.dev/amazon-fire-tablet) a spin and send us a [device report on GitHub](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml).

Let us know your model code, Fire OS version, whether WebUSB connected smoothly, what happened with the launcher and lockscreen ads, how 1-click Undo behaved, and how your dashboard feels in Web vs. Vitro. Once we have real-hardware confirmations across Fire OS 7 and Fire OS 8, we will drop the `unverified` tag and move the frame toward stable.
