---
topic: display
evidence: verified
---

# Vitro: can mini-graph-card draw natively, exactly as the card does?

**Status (2026-12-06): working for the line graph.** Vitro draws `custom:mini-graph-card` 0.13.0 natively for the
options most dashboards use: the smoothed, filled line, the header and states, the legend, the bound labels, the
extrema, `color_thresholds` and several entities on one or two axes. Since 2026-12-22 also bars and `group_by: date`/`hour`
(#3365). `state_map`, `logarithmic`, attributes, the alignments, more than one secondary state and any `card_mod` or `style` sheet still go to
the card's island, option by option.

Tools: mini-graph-card v0.13.0's source (`gh api repos/kalkih/mini-graph-card/contents/src?ref=v0.13.0`) and its pinned
release bundle (`tools/vitro-parity/cards.json`), HA's frontend 20261125.1 on the parity harness's fake HA,
`tools/vitro-parity/debug/mini-graph-probe.mjs` (new), the census sample (`tools/vitro-census/sample-manifest.json`).

## Question

mini-graph-card is the most-used HACS card that still fell back to a GeckoView island: 3.9k stars, and 144 cards in
the census's community sample. Its native renderer had been gated off as a whole (`"gap"` in `native-options.json`)
because it drew its own sparkline: no smoothed, filled line, a smaller state and extra min/max labels. Can Vitro draw
what the card draws, close enough that a person looking at the wall can't tell, and claim only the options it draws so?

## How we got here

The old renderer was a guess at the card's look. The card is small (about 2,100 lines of source), so the only honest
route was a port: the same arithmetic in the same order, and the same CSS boxes.

- **The graph is a 500-wide SVG.** `renderSvg` (`main.js:546-563`) draws into `viewBox='0 0 500 ${height}'` with
  `width='100%'`, and the height follows the width. So everything in `graph.js` is in viewBox units and the whole
  graph scales with the card: a `line_width: 5` line is 4.98 CSS px wide in a 498 px card. Porting `graph.js` as plain
  doubles kept every coordinate identical: the probe's `d` of the corpus's own case matches Vitro's to 1e-9
  (`MiniGraphCardMathTest`).
- **The smoothing isn't a spline.** `getPath` (`graph.js:134-154`) emits `M p0 p0`, then for every point
  `Q <point> <midpoint to the next>`, and closes with `Q pn pn`. Each segment is a quadratic Bézier whose control is a
  sample and whose ends are the midpoints around it, so the line never passes through the samples and the ends are
  straight. The old renderer's cubic S-curves through every sample looked smoother and were wrong everywhere.
- **The x axis is intervals, not time.** `_reducer` (`graph.js:66-77`) puts each state in the interval it falls in,
  counted back from now, and `_calcPoints` spaces the intervals evenly, an empty one repeating the last value. The
  state the window opens with (HA's start-time state) replaces interval 0. `xRatio = width / (hours * points - 1)` uses
  the unrounded product, so a week at 0.04 points an hour draws 7 intervals 87.4 units apart and runs past the right
  edge, clipped, as the card does.
- **The fill isn't a gradient.** The default `fill: true` draws the line's color through the fill path at a flat 15%
  (`@keyframes reveal` ends at `.15`, `style.js:398-401`). Only `fill: fade` adds a mask from opacity 1 to .15
  (`main.js:407-410`) under an overall .4. And with any fill, `ha-card[fill] path` resets the line's caps and joins to
  butt and miter (`style.js:41-44`); unfilled, they're round.
- **Points and labels default to hover.** `show.points` and `show.labels` default to `'hover'`, which renders them at
  opacity 0 until the mouse is over the card (`style.js:25-40`). A panel has no hover, so Vitro draws them only when a
  config sets them to `true`.
- **The header's icon sets its height.** The name is 1.2em with a 1.4em box, but the icon is a 24 px `ha-svg-icon`
  with `vertical-align: middle` in a line box of the header's 14 px font: 24.3 px, the glyph 0.3 px below its top.
  Measured at header sizes 10 to 24 px it fits Blink's line box with rounded ascent and descent and the glyph's middle
  0.275em above the baseline (to 0.2 px). From 16 px up the name is the taller one.

Two behaviors of the card looked like bugs and are kept, since the card does them: a `name` that is an object renders
as text (so Vitro claims only text names), and a state that isn't a number shows as "NaN".

## What we tried

1. **The census's mini-graph-card options** (2026-12-05, verified)
   ```
   $ python3 tools/vitro-census/sample.py fetch tools/vitro-census/sample-manifest.json ~/mgc/sample
   download failed, so the sample is incomplete:   (2 files of one repo; the other 78 repos fetched)
   $ python3 tools/vitro-census/mini_graph_options.py ~/mgc/sample
   cards 144
   show [('icon', 40), ('extrema', 22), ('labels', 22), ('name', 18), ('graph', 18), ('name_adaptive_color', 14), ...]
   entity keys [('entity', 151), ('name', 108), ('color', 38), ('show_state', 21), ('index', 13), ('y_axis', 8), ...]
   claimed by key: 89/144 = 62%
   what sends the rest to the island: [('card_mod', 16), ('style', 15), ('show.graph=bar', 12), ('no entities list', 9),
     ('group_by', 6), ('entity.show', 4), ('show.extreme', 1)]
   ```
   Counted by key (a config passes when every key it sets is one `native-options.json` claims, without the value and
   combination checks), about 62% of the sample's configs are drawn natively: an estimate, not the compat checker's
   verdict on each config. card-mod sheets are counted as fallbacks, since this card's mostly reach inside it.

2. **What the card draws, measured** (2026-12-05, verified)
   ```
   $ node tools/vitro-parity/debug/mini-graph-probe.mjs engines/engine-vitro/src/test/parity/corpus/mini-graph-card.json --out default.json --shot default.png
   div.header flex [1, 17, 498, 40.3]   (16 px padding below)
     span.ellipsis [17, 17.39, 89, 23.52] 'Living room' 16.8px 500 op=0.65
     div.icon [459, 17, 24, 24.3] > svg [459, 17.3, 24, 24]
   div.states flex [1, 57.3, 498, 56.31]
     span.state__value [17, 57.3, 84, 40.31] '19.72' 33.6px 300
     span.state__uom [104.5, 66.25, 20, 31.36] '°C' 19.6px 400 op=0.6
   div.graph [1, 113.61, 498, 99.59]
   svg viewBox 0 0 500 100; path.fill opacity .15, butt/miter; path.line stroke-width 5
   ```
   Ten configs were probed the same way (header sizes 10–24, no name, three entities with labels on two axes,
   extrema with an average, unsmoothed and unfilled, thresholds). The numbers in `MiniGraphLayout.kt` come from
   these, each next to the stylesheet rule that sets it.

3. **The port against the card's SVG** (2026-12-05, verified): `MiniGraphCardMathTest` feeds the corpus references'
   recorded `GET /api/history/period` answers through `MiniGraphGraph` and compares with what the probe read off the
   card: the line's `d` point for point, the fill, the midpoints the points sit on, an unsmoothed line's margins, the
   bound labels with and without `min_bound_range`, the extrema and their times, and a threshold gradient's offsets
   and blended end colors. Reverting the smoothing (each Q's end at the next point, not the midpoint) fails it:

   ```
   $ ./gradlew :engine-vitro:testDebugUnitTest --tests '*MiniGraphCardMathTest*'    # MiniGraphGraph.kt:173 as `zx = nx`
   MiniGraphCardMathTest > theSmoothedLineAndItsFillAreTheCardsPointForPoint FAILED
       java.lang.AssertionError: number 6 of the line expected:<22.727272727272727> but was:<45.45454545454545>
   7 tests completed, 1 failed
   $ ./gradlew :engine-vitro:testDebugUnitTest --tests '*MiniGraphCardMathTest*'    # restored
   BUILD SUCCESSFUL in 21s
   ```
   (2026-12-06, verified.) The sixth number is the first curve's end: the midpoint between the first two intervals
   in the card, the second interval itself without the smoothing.

4. **The parity harness** (2026-12-05/06, verified): the corpus's eight `*mini-graph*` cases plus seven new ones, one
   per group of claimed options, captured from the fake HA (`capture.mjs capture --cases … --frames s1`) and compared
   by `VitroParityHarnessTest -PvitroParityCases='*mini-graph*'`.

## Result

| Area | Native | Falls back (island) |
|---|---|---|
| Graph | `show.graph: line`, `smoothing`, `fill` (true, false, `fade`), `points`, `line_width`, `line_color`, `height`, `hours_to_show` (whole hours), `points_per_hour`, `aggregate_func` (all nine), `group_by` (interval, date, hour), `show.graph: bar` with `bar_spacing` | `logarithmic`, `state_map`, `value_factor`, an entity's `attribute` |
| Header and states | `name`, `icon`, `unit`, `decimals`, `font_size`, `font_size_header`, `show.name`/`icon`/`state`, `name_adaptive_color`, `icon_adaptive_color`, one secondary `show_state`, `show_indicator`, `state_adaptive_color` | `align_header`, `align_icon`, `align_state`, two or more secondary states, `show.state: last` |
| Axes | `lower_bound`, `upper_bound` (fixed or `~` soft), the `_secondary` ones, `min_bound_range` both axes, `y_axis`, `show.labels`, `show.labels_secondary` | |
| Extras | `show.extrema`, `show.average` up to 24 hours, `show.legend`, `color_thresholds` (smooth or hard), entity `color`, `show_line`/`fill`/`points`/`legend`/`graph`, `fixed_value`, `hour24`, `animate` (drawn where it ends), `tap_action` (more-info, navigate, url, call-service, none) | extrema over more than 24 hours (their times gain a day), `card_mod`, `style`, a color that isn't a CSS color or the theme's accent or primary |

Vitro reads each entity's history once per entity over the same window the card does, and again every five minutes
while the card shows and when a graphed entity's state changes (at most once a minute: the card reads on every change,
from its own cache).

`double_tap_action` (and `hold_action`) do nothing in mini-graph-card (`handleClick.js` runs the `tap_action` only),
so Vitro runs none either. `native-options.json` still gives `double_tap_action` the `tap_action`'s spec, as every
card's is (`DoubleTapRoutingTest`), which only narrows what Vitro claims.

**Bars and `group_by`** (2026-12-22, read from the source and run in Node; the captures are in the parity corpus):
`getBars` (`graph.js:195-205`) stands the entities' bars side by side in each interval and draws them down to the SVG's
bottom, so the lowest value still has a bar 2 `line_width`s tall. `MAX_BARS` holds a graph to 96 of them
(`buildConfig.js:172-179`). A group by date or hour sets one interval a day or an hour and ends the window at the next
midnight or full hour in the browser's zone (`main.js:1048-1063`), so today's bar grows until midnight. The expected
numbers in `MiniGraphCardMathTest` come from the card's own `graph.js`, fed the references' recorded history in Node.
A tap on a bar shows its value and time in the card (`setTooltip`), which Vitro doesn't do, for a line's points neither.

An entity whose state isn't a number has nothing to graph without a `state_map`: the card leaves such states out
(`main.js:968`) and shows its spinner. Of the 141 cards in the 57 census dashboards still online, none uses `state_map`.

## How to reproduce

Everything runs on the computer, read-only towards the repo except the probe's `--out`/`--shot` files:

```sh
node tools/vitro-parity/debug/mini-graph-probe.mjs <case.json> --out boxes.json --shot card.png   # fake HA on 127.0.0.1, headless Chromium
./gradlew :engine-vitro:testDebugUnitTest --tests '*MiniGraphCardMathTest*'
./gradlew :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' -PvitroParityCases='*mini-graph*'
```

## Open questions

- Bars (`show.graph: bar`, 12 of 144) are the biggest remaining group after card-mod. `getBars` (`graph.js:195-205`) is
  short; `group_by: date` needs a history read that ends at the next midnight, which the session's history read
  doesn't take yet.
- The icon's line box is fitted, not derived: the x-height Blink uses for `vertical-align: middle` came out between
  0.264 and 0.283 em across header sizes. Header sizes other than 14 and 18 px are within 0.2 px of the fit.
- Two or more secondary states use `.state--small` (0.6em, with a dot hung in the left margin): not drawn yet.
