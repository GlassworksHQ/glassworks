---
topic: display
evidence: verified
---

# Bubble Card's slider button drawn natively: how full is it, and when does a press become a slide?

**Status (2026-12-22): working in tests and on the parity emulator, not yet on a panel.** Vitro draws Bubble Card 3.4.3's slider button (`button_type: slider`) itself (#3363). A slider sub-button (#3544), a slider in a pop-up's header and one for a climate entity still go to a web card or Home Assistant's frontend.

Device: none (Bubble's own code run in Node, host captures in Chromium and the parity emulator's GeckoView 159, both at 1.5x). Tools: Bubble Card 3.4.3, frontend 20261125.5, `tools/vitro-parity`.

## Question

29 of the 76 public dashboards we looked at use a slider button, 7 in 10 of them for a light. What does it show for each kind of entity, what does it send, and how does it tell a slide from a tap and from a scroll?

## How we got here

The rules are in `components/slider`: `helpers.js` turns a state into a percentage and back, `changes.js` calls the services, and `create.js` handles the finger. The first two only compute, so they can answer for themselves.

## What we tried

1. **Run Bubble's own `helpers.js` and `changes.js` in Node** (2026-12-22, verified). 51 states and settings, each with the finger at six places: the percentage, the number shown and the service call. `BubbleSliderTest` checks Vitro against all of them (`bubble-sliders.json`).
2. **Capture 20 sliders from Home Assistant's page** (2026-12-22, verified in Chromium) and compare Vitro's drawing. 17 differ in 0.3% of their pixels or fewer. Three color sliders differ more (0.4%, 0.7% and, for the one from the top, 7.9%) because Chromium moves the cursor to a whole CSS px, up to 0.5 px away. GeckoView 159 on the parity emulator puts the cursor, the line in it and the fill's end on the nearest device px instead, and Vitro does the same.
3. **Read the finger's rules from `create.js`** (2026-12-22, read; tested only against our reading of them).

## Result

| Part | What Bubble does |
|---|---|
| Fill | From the left, behind the icon and the name, over the whole card. Whole percents after the first drawing |
| Color | The accent color. A light's brightness has the light's own color, a step darker, 70% opaque |
| Hue, saturation, white | A gradient over the whole card, with an 8 px white cursor drawn over the icon and the name |
| A press becomes a slide | After 200 ms, or once it moves 2 px sideways and at most 4 px up or down |
| A press is a scroll | More than 10 px up or down, and 4 px more than sideways |
| A press is a tap | Under 5 px of movement. Past that nothing is tapped, slide or not |
| With `tap_to_slide` | A press slides at once. It's the page's scroll after all when it moves over 10 px up or down before 4 px sideways |
| While it slides | The icon and the name fade away, and the number shows at the end |
| No number | With `slider_value_position: hidden`, on a color's gradient, and with `tap_to_slide` |
| When the finger lifts | One service call. With `slider_live_update` also one every 200 ms on the way |
| A light | Never goes under 1%, so a slide doesn't turn it off, unless `tap_to_slide` or `allow_light_slider_to_0` is set |
| From the page's first 30 px | No slide: Home Assistant's sidebar opens from there |

**Not the same as Bubble, on purpose:** keys and TalkBack can move the slider, which Bubble's can't.
