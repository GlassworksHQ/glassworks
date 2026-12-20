---
title: "How to turn an old Android tablet into a Home Assistant wall panel"
date: 2026-12-20
author: "Eduardo"
summary: "Try your existing dashboard on the kitchen counter first. Set up Glassworks, test wake on approach and find out whether the tablet deserves a spot on the wall."
draft: false
---

My first Home Assistant wall panel was a Pixel Tablet. I used the front camera to wake it when someone walked up. It also woke up every time I turned on the lights.

That's why I'd give an old tablet a day on the kitchen counter before buying a mount. You can learn quite a bit about a motion detector by making coffee in the dark.

If you already have Home Assistant and a working Android tablet, you can try this for free. Glassworks runs as a regular Android app. You don't need root, a factory reset or a custom integration in Home Assistant.

## Start with a dashboard you actually use

Open Home Assistant in the tablet's browser and try the three things you'd do walking through that room. In my kitchen I'd turn on a light, check the front door camera and add something to the shopping list.

Pay attention to how long it takes before you can *use* the screen. Try it in portrait and landscape. A dashboard that looks great at your desk can have surprisingly tiny buttons at arm's length.

## Install Glassworks on the tablet

1. Check the Android version under **Settings → About tablet**. Android 8 and newer use the standard app. Android 6 and 7 use the legacy build, which has had less testing.
2. Open [Kiln on the tablet](https://kiln.glassworks.dev/android/tablet) to download the app. For guided USB setup, open [Kiln on your computer](https://kiln.glassworks.dev/android) in Chrome or Edge and follow the instructions for your device.
3. Open Glassworks, confirm your Home Assistant address and sign in. Pick the dashboard you just tried. If the tablet asks to make Glassworks your home app, you can choose **Not now** while you try it out.
4. In Home Assistant, open **Settings → Devices & services** and add the discovered ESPHome device. This gives Home Assistant controls for the tablet itself, including its screen.

Here's a quick way to check both connections. Turn the kitchen light on from your tablet. Then use Home Assistant on your phone to adjust the tablet's brightness. The first tap tests your dashboard. The second tests whether Home Assistant can control the tablet.

If you want a different view, tap the top-left corner of Glassworks five times and open **Home Assistant & dashboard → Dashboard**. You can keep editing the cards in Home Assistant as usual.

## Give it a day on the counter

Set **Settings → Screen → Turn off when idle** to a short interval for testing. If you installed the app yourself, Android may ask you to allow Glassworks to turn off the screen. The [Android setup guide](../../../frames/generic-android/README.md#without-a-computer-setups-this-device-step) explains the permission and how to undo it.

Try these before you pick a permanent spot.

- **Walk past with your hands full.** If you want the screen to wake automatically, enable the Camera pane on a tablet with a front camera. Try walking toward it, walking across the room and switching on the lights. If it wakes more often than you want, try waking it by touch instead.
- **Let the tablet lock.** Android can ask for a PIN when the display wakes. Decide whether you're comfortable with what anyone in that room could control before changing the lock settings.
- **Restart it.** If the tablet is staying on the wall, make Glassworks the home app in **Device** settings and check that it comes back to your dashboard after a restart.

If the screen wakes promptly but the dashboard lags, time how long it takes before you can tap a light. Then try **Settings → Labs → Vitro renderer → Restart now**. Vitro is experimental. It draws supported cards directly on Android and uses the browser for the parts it can't draw. You can switch it off again in the same place.

## Now pick the mount

Hold the tablet where you want it, with the charging cable plugged in. Can you reach the power button? Will the cable bend around the edge? Can the camera still see you approaching? Leave enough clearance to lift the tablet out again.

Check the exact model number in Android settings before ordering. The [mounting notes in the Android guide](../../../frames/generic-android/README.md#choosing-a-wall-mount) include a mount finder. Two tablets sold under the same name a year apart can have the charging port in completely different places.

And if you do end up putting it on the wall, [tell us which tablet you used](https://github.com/GlassworksHQ/glassworks/discussions/1391). I'd especially like to know how well it wakes up when the only person moving in the kitchen is the one making coffee.
