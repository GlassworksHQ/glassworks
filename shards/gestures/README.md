<p align="center">
  <a href="https://www.glassworks.dev/shards/gestures">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-shard-gestures-on-dark.svg">
      <img alt="Gestures, a Glassworks shard" src="https://www.glassworks.dev/brand/banner-shard-gestures-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Gestures</h1>

<p align="center">
  <b>Touch gestures that tell Home Assistant, change the view, or start Assist</b>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/shards">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-shard-on-dark.svg">
      <img alt="Glassworks Shard" src="https://www.glassworks.dev/brand/badge-shard-on-light.svg" height="30">
    </picture>
  </a>
  <a href="../../LICENSE">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-license-mit-on-dark.svg">
      <img alt="License: MIT" src="https://www.glassworks.dev/brand/badge-license-mit-on-light.svg" height="30">
    </picture>
  </a>
</p>

---

Gestures is a shard for Glassworks panels with a touchscreen. A deliberate gesture tells Home Assistant, and can also
change the dashboard's view, start Assist or keep the screen on. It needs a Glassworks version with shard SDK
`apiVersion` 2, so 1.2 can't install it.

## Set it up

1. Open **Shards** in the panel's settings or in Manage and turn on **Gestures**. Glassworks restarts to run it. (To
   install a copy you built yourself, see [Writing a shard](../../docs/shards-authoring.md#install).)
2. Under **Shards → Gestures**, choose what each gesture does.
3. For anything else, make an automation in Home Assistant that starts from the panel's **Gesture** event.

## Gestures

| Gesture | How | Event types |
|---|---|---|
| Swipe with two fingers | Quickly, side by side | `two_finger_swipe_left`, `_right`, `_up`, `_down` |
| Hold two or three fingers | Anywhere, for a second | `two_finger_hold`, `three_finger_hold` |
| Tap a corner two or three times | Top right, bottom left or bottom right | `top_right_double_tap`, `top_right_triple_tap` and so on |
| Hold a corner | Any corner, for a second | `top_left_hold`, `top_right_hold`, `bottom_left_hold`, `bottom_right_hold` |
| Corner sequence | Tap four corners in an order you pick; turn it on first | `corner_sequence` |

- **Top left has no taps.** Five taps there open the panel's settings, and that always works.
- **The sequence hides a view. It doesn't lock it.** Anyone who sees you tap can do the same, and the view is still in
  Home Assistant for everyone who can sign in.
- **The dashboard gets your touches too.** A button in the corner still reacts, and a two-finger swipe can also scroll
  the page or move a map. Pick gestures and places that do nothing else on your dashboard.
- **Taps wait a moment.** Glassworks counts a run of taps 0.4 seconds after the last one, so you can use both two and
  three taps in the same corner.
- **Some gestures may be missing.** Gestures leaves out those with more fingers than the touchscreen follows.
- **Nothing happens** on the touch that wakes the screen or ends the screensaver, or while setup, the settings menu, a
  notification, a call or another shard's full screen is in front.

## What a gesture can do

| Choice | What happens |
|---|---|
| **Only tell Home Assistant** | The event, and nothing else. The default |
| **Next view**, **Previous view** | Goes round the views in **Views to flip through** |
| **Show a view** | Shows the view whose path you enter, such as `/lovelace/kitchen`. You can paste its address too |
| **Start Assist** | Like tapping the microphone |
| **Keep the screen on for 10 minutes** | The idle timeout waits |

The event always goes out, whatever else the gesture does. The settings show the path of the view the dashboard is on,
so you can open a view and copy it. If a gesture can't do its job, the Shards page says why.

## Changes

- **1.0.1:** A gesture that can't do its thing says why on the screen. **Views to flip through** appears right under the
  gesture that needs it.

## How it works

Glassworks recognizes the gestures and tells the shard only which one it was, never where else you touch
([Writing a shard](../../docs/shards-authoring.md#code)). While the shard is off, nothing looks at your touches.
