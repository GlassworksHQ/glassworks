---
title: "How to use the Shelly Wall Display XL with Home Assistant on firmware 2.8.6"
date: 2026-12-17
author: "Eduardo"
summary: "Already updated your Shelly XL? Install Glassworks over USB without developer mode or a downgrade, connect your dashboard and keep a way back to Shelly’s launcher."
draft: false
---

**Yes, you can install Glassworks on a Shelly Wall Display XL running 2.8.6.** If tapping About Device no longer gets you into developer mode, you can stop tapping. The button you need is on the edge of the screen.

We tested both installation and Undo on a real XL running 2.8.6. You can keep that firmware and your Shelly settings. You don't need to open the display case or factory reset it.

On two XLs with the newer `vBlake.7d50f31` build, [one owner confirmed](https://github.com/GlassworksHQ/glassworks/issues/2291#issuecomment-7721091107) that Glassworks stayed in control after restarting.

The steps below are for the **10.1-inch Shelly Wall Display XL** only. Each Shelly panel uses different hardware and a different way to enter recovery, so follow the page for your model:

- **[Shelly Wall Display X1i](https://www.glassworks.dev/frames/shelly-wall-display-x1i)** (4-inch square): [Install with Kiln](https://kiln.glassworks.dev/shelly-wall-display-x1i)
- **[Shelly Wall Display X2i](https://www.glassworks.dev/frames/shelly-wall-display-x2i)** (6.95-inch wide): [Install with Kiln](https://kiln.glassworks.dev/shelly-wall-display-x2i)

Have the **original Wall Display** or **X2**? Those still use different hardware, so [tell us which model and firmware you have](https://github.com/GlassworksHQ/glassworks/issues/2305).

## What will change on my XL?

Glassworks makes your existing Home Assistant dashboard the panel's home screen. It also lets Home Assistant use the radar, four bezel buttons and their LEDs, relay, temperature and humidity sensors through ESPHome.

[Kiln](https://kiln.glassworks.dev/shelly-wall-display-xl), our browser installer, backs up the original software, modifies the boot image to give Glassworks root access and disables Shelly's launcher. The launcher stays installed so you can restore it later. If you want to keep using Shelly's interface every day, consider that trade-off before you start.

## Which button do I hold?

![The upper button on the right bezel of the Shelly Wall Display XL. Press the top end beside the white LED.](../../../docs/img/shelly-xl-recovery-button.webp)

Look for the white LED near the top-right corner. Press the **top end of the upper rocker**, right beside that LED. The bottom end of the same rocker is a different button.

## Install Glassworks over USB

Start with the display detached from its wall base and unplugged from USB. If it's already mounted, follow Shelly's instructions for removing the display safely. Leave the mains wiring alone.

1. Open [Kiln for the Shelly Wall Display XL](https://kiln.glassworks.dev/shelly-wall-display-xl) in **Chrome or Edge on your computer**. Have a **USB-A to USB-C data cable** ready. Avoid USB-C to USB-C for this install because the XL can lose power during a write.
2. Hold the button shown above while you connect the XL to your computer. Release it after about two seconds. **The screen should stay dark.**
3. Click **Connect** in Kiln and select **Rockchip Loader** in the browser's device picker. Follow the prompts to save the backup and install Glassworks. Keep the backup ZIP somewhere you can find it again.
4. **Leave USB connected through the restarts.** When Android starts, the panel may sit at **“Wall Display XL is starting…”** or **“Glassworks is starting…”** while Kiln finishes setup. Glassworks deliberately keeps Shelly’s launcher from starting so it can’t take back control of the panel. Continue in Kiln and select the device it names if the browser asks again.

### If Kiln can’t find the XL on the first connection

If you see the Shelly home screen in step 2, the panel started normally. Before you click **Install**, you can unplug USB and repeat step 2. If the screen stays dark but the device picker is empty, check that the cable carries data and follow Kiln's driver guidance for your computer.

## Connect the panel to Home Assistant

Join Wi-Fi, confirm your Home Assistant address and sign in using the QR code. Pick your dashboard. In Home Assistant, go to **Settings → Devices & services** and add the discovered ESPHome device. You don't need a custom integration.

Try it in both directions. Tap a light on the XL, then open the XL's device page in Home Assistant and adjust the panel brightness. If both work, you're ready to set up the [buttons and relay](../../../frames/shelly-wall-display-xl/README.md#relay-pane).

If the dashboard feels sluggish, tap the top-left corner five times to open Glassworks settings. Under **Labs**, turn on **Vitro renderer** and tap **Restart now**. [Vitro](../../../docs/vitro.md) is experimental. You can switch back the same way.

## Can I go back to Shelly?

Yes. Open the [XL installer](https://kiln.glassworks.dev/shelly-wall-display-xl) again, choose **Undo** and follow the prompts with the backup from that panel. A normal Undo removes Glassworks and brings back Shelly's launcher with your Wi-Fi and settings intact. If Android won't start, Kiln also offers **Restore boot only** during removal. That recovery option leaves app data in place.

## What about firmware 2.8.7?

We tested installation and Undo through Shelly 2.8.7 on the XL. No developer mode, firmware downgrade or factory reset is required (see our [Shelly 2.8.7 hardware notes](../../../frames/shelly-wall-display-xl/research/hardware.md#shelly-287-compatibility)). If you're already running Glassworks, avoid applying a Shelly firmware update over it. Shelly's updater can try to take control of the panel again.

For the latest testing status, check the [Shelly Wall Display XL device page](https://www.glassworks.dev/frames/shelly-wall-display-xl). If you get stuck, use **Report a problem** in Kiln and tell us which firmware you started with and what you see on the screen.
