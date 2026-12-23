---
topic: display
evidence: verified
---

# Bubble Card buttons for a climate, a timer and the sun: what do they color and say?

**Status (2026-12-22): working in tests and in captures, not yet on a panel.** Vitro draws Bubble Card 3.4.3's buttons and sliders for climate, humidifier, water heater and timer entities itself, and attributes that are a moment (#3363).

Device: none (host captures in Chromium at 1.5x). Tools: Bubble Card 3.4.3, frontend 20261125.5, `tools/vitro-parity`.

## Question

Bubble colors and words some entities its own way. Which ones, on a plain button, and what does Home Assistant's page make of it?

## What we tried

1. **Read `getClimateColor`, `renderStateLine` and `computeDisplayTimer`** (2026-12-22, read).
2. **Capture six of these cards from Home Assistant's page** (2026-12-22, verified in Chromium) and compare Vitro's drawing: a climate that heats, one that rests with `state_color`, one with its fan alone, a climate slider, a running timer with a paused one in a sub-button, and the next sunrise. All match.

## Result

| Part | What Bubble does |
|---|---|
| A climate's icon | Heating's or cooling's color while it does that, whatever its mode. At rest, the text color |
| With `state_color` | At rest too, the color of its mode |
| Fan alone | Amber. Home Assistant names its color `--state-climate-fan_only-color`, and Bubble looks for `fan-only` |
| A humidifier's or water heater's icon | The accent color, as for any other entity. Only Bubble's climate card has colors for them |
| A running timer | Counts down as `0:32`, `4:05` or `1:02:03`. Home Assistant writes the first as `32` |
| A paused one | The time left and the word: `2:30 (Paused)` |
| One at zero, or idle | The state's word |
| A calendar's `start_time` and `end_time`, an input_datetime's `timestamp`, the sun's `next_…` | A time ago or ahead ("In 14 hours"), kept current |

**What still goes to a web card:** a forecast, and an attribute inside another (`days[0].high`).

## How to reproduce

```
./gradlew :engine-vitro:testDebugUnitTest --tests '*BubbleCardTest'
```

The cases are `bubble-card-climate-*`, `bubble-card-timer-running`, `bubble-card-sunrise` and `bubble-slider-climate` in `engines/engine-vitro/src/test/parity/corpus`.

## Open questions

- None on a panel yet.
