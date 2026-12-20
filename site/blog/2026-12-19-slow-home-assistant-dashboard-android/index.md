---
title: "Why is my Home Assistant dashboard slow on my Android tablet?"
date: 2026-12-19
author: "Eduardo"
summary: "Use one light, one camera and a spare dashboard view to find out where the delay starts. Then compare the browser and Vitro on the tablet you already own."
draft: false
---

If you tap the kitchen light and nothing happens for three seconds, look up at the actual light.

Did it turn on straight away while the tile still said Off? Or did you spend three seconds standing in the dark?

Those two problems look identical if you're watching the tablet. You can tell them apart before changing a single setting or installing anything.

## Try the same light from your phone

Put the phone and tablet on the same Wi-Fi, use the same Home Assistant address and open the same view. Give the dashboard time to finish loading. Use each device in turn to switch the same light.

| What happens | What I'd try next |
| --- | --- |
| The light takes a few seconds from either device. | Try another light on a different integration. If only the first one lags, start with that device and its integration. |
| The light responds and the phone updates immediately, but the tablet still says Off. | Check whether other tiles on the tablet are updating. Reload the view and try the smaller test below. |
| Both devices work once the view is open, but the tablet takes ages to accept the first tap. | Time a fresh start separately from waking the screen. |
| The controls work but a camera stays blank. | Open the same camera by itself on both devices. Time the first live picture separately. |

This is a way to narrow down the cause. A slow tablet can be waiting for the network, busy drawing the page, or doing both.

## How much dashboard can the tablet handle?

Make a temporary view in Home Assistant. Leave the dashboard your family uses alone.

1. Add one built-in Tile card for that light. Open the view on the tablet and try it.
2. Add the camera you check most often. Try the light again while the camera is playing.
3. Add your busiest graph or custom card. Scroll past it, then come back and try the light again.

If adding a live camera makes everything else sluggish, try a still preview on the main view and open the live stream on tap. If a particular graph changes the feel of the page, put the full history on a separate view and keep the current reading on the main one.

Try each change on its own. Otherwise you'll end up with a wonderfully fast dashboard and absolutely no idea which of your favorite cards you can put back.

## Measure the first useful tap

I care about three different waits on a wall tablet.

- **Starting the app.** From a fresh launch, when can you first change the light?
- **Waking the screen.** Leave the dashboard open, let the display go to sleep, then wake it and try the same control.
- **Opening a camera.** When do you see a moving picture? A cached still can appear well before the stream starts.

Run each test three times and take the middle result. If the app takes ten seconds to start but wakes instantly all day, I'd spend my time on whatever keeps closing the app.

## Compare the browser and Vitro on the same tablet

If the delay follows the tablet, here's one more experiment. We built Glassworks, a free Android app for Home Assistant, with two ways to display the same dashboard. You can switch between them without rebuilding your layout.

1. Open [Glassworks for Android](https://www.glassworks.dev/frames/generic-android), sign in and select the original dashboard. Time the first useful tap in the default browser mode.
2. Tap the top-left corner five times, open **Settings → Labs**, enable **Vitro renderer** and tap **Restart now**.
3. Repeat the same test on the same view. Keep the live cameras and graphs exactly as they were.

Vitro draws supported cards with Android's native controls. It's experimental and only changes how Glassworks displays the dashboard on that device. To switch back, turn Vitro off and restart.

On our [Pixel Tablet test](https://www.glassworks.dev/blog/vitro), a dashboard with 120 cards and four live cameras was ready to use in **2.24 seconds in the browser** and **0.22 seconds in Vitro**. Both already scrolled at about 59 frames per second. If all we'd tested was scrolling, we'd have missed the difference entirely.

For a repeatable test across different devices, [Clarity](https://www.glassworks.dev/blog/clarity) uses the same reference dashboards on each one. For deciding whether to keep *your* tablet, I'd trust the kitchen light.

## What if Vitro feels the same?

Try the [dashboard checker](https://www.glassworks.dev/vitro#vitro-check) with your view's YAML. A custom card can run in a little browser of its own. Some layouts and options send an entire view to Home Assistant's web frontend. The checker explains which parts need the browser.

One [Shelly X2 owner](https://github.com/GlassworksHQ/glassworks/issues/2069) narrowed a full-page fallback down to a single Assist shortcut. Removing it let the whole view draw natively. We've since [merged a fix for that shortcut](https://github.com/GlassworksHQ/glassworks/pull/2147).

That's why a tiny example helps so much. If you find a card that changes the result, [send us the smallest example that reproduces it](https://github.com/GlassworksHQ/glassworks/issues/new/choose), with private details removed. Include the tablet model, Android version and which wait you measured. “The light turns on immediately, but the tablet takes three seconds to notice” gives us a great place to start.
