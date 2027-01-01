---
topic: display
evidence: verified
---

# Vitro and Home Assistant 2026.12: what HA's frontend changed, and what Vitro draws now

**Status (2026-11-28): Vitro and its parity harness follow HA 2026.12's frontend (`20261125.1`, the one
`2026.12.0b2` requires). Every change to something Vitro draws natively is either followed, routed to HA's frontend,
or listed below as deferred.** Where 2026.12 changed how a card looks and the old look is cheap to keep, Vitro draws
what the connected HA's own frontend would draw, so a panel on 2026.11 still matches its HA. Clarity's frontend pin
(`tools/perf/hafrontend.py`) did not move.

Tools: home-assistant/frontend at tags `20261028.5` and `20261125.1` (a blobless clone, `git diff`), the
`homeassistant` 2026.11.0 and 2026.12.0b2 wheels from PyPI (unzipped, read only), the parity harness
(`tools/vitro-parity`, Chromium 141.0.7390.37 from playwright-core 1.56.1, the fake HA). No real Home Assistant and no
panel.

## Question

Vitro ships after HA 2026.12, so it has to draw cards the way 2026.12's frontend does, while real users still run
older HA. What did the frontend change between `20261028.5` (2026.11) and the 2026.12 beta in the parts Vitro draws
itself, and for each change: does Vitro follow it, follow the connected HA's version, or hand the card to HA?

## How we got here

The frontend moved 510 commits and 1,121 files between the two tags, most of them in the energy dashboard, the
config panels and the editors, which Vitro never draws. So the diff was cut down to what Vitro draws natively: the
card types in `native-options.json`, the entity rows, the tile features it claims, badges, the four view layouts, the
More Info dialogs its sheet draws, state display and formatting, the card-size and grid rules, the theme variables,
and the frontend strings Vitro names. Each changed file was read hunk by hunk and sorted into three groups: no visible
change (a refactor, an accessibility label, an editor), a visible change in something Vitro draws, and a new option or
card Vitro doesn't claim.

Two things shaped the decisions. First, Vitro already knows which HA it talks to: `get_config`'s `version`, and
`auth_ok`'s `ha_version`. HA's frontend ships with core, so a user's frontend is their core's, and drawing what that
frontend draws is the same as following HA. Second, several of Vitro's ports had been taken from the frontend's
development branch (the media control card's `removeSecondaryStopControl`, the gauge's `color`), so part of 2026.12
was already in, ahead of the old pin.

The harness had to move too: its references are HA's own render, and it took its frontend from Clarity's pin. Clarity
grades must stay comparable across runs, so the harness got a pin of its own (`tools/vitro-parity/frontend_pin.py`),
fetched with Clarity's code into the same cache, and the fake HA learned to serve a home module's own frontend and
report its version.

## What we tried

1. **The frontend diff** (2026-11-28, read)
   ```
   $ git clone --filter=blob:none --no-checkout https://github.com/home-assistant/frontend.git
   $ git diff --stat 20261028.5 20261125.1 -- src/panels/lovelace src/state-display src/common/entity \
       src/components/tile src/components/chart src/dialogs/more-info src/state-control src/resources/theme src/data
   ```
   Then `git diff` per file for each card, row, feature, view and dialog Vitro draws (the table below).

2. **The core diff** (2026-11-28, read): the 2026.11.0 and 2026.12.0b2 wheels unzipped side by side for `lovelace`,
   `frontend`, `update`, `weather`, `cover`, `history`, `timer` and the new `timer_list`. Two changes reach the
   dashboard's data: `update/release_notes` now answers `{release_notes, messages}` (and takes a `language`), and
   covers gained `open_tilt_position`, `closed_tilt_positions`, `tilt_start_angle` and `tilt_end_angle`. Core's
   cover icons changed too (`mdi:dock-top`, `mdi:awning`, …); Vitro gets them from HA at run time, and all of them
   are in its MDI 7.4.47 catalog (the frontend still bundles 7.4.47).

3. **The harness re-pin** (2026-11-28, verified): `frontend_pin.py` pins `home_assistant_frontend-20261125.1`
   (SHA-256 `56292fc5…5e72429df89`), `hacore.py` cuts HA core's texts and icons from `homeassistant-2026.12.0b2`
   (`hacore-2026.12.0b2.json`), `fakehome.py` reports 2026.12.0b2 and answers `update/release_notes` in the new
   shape, and `locale-data.mjs` rebuilt Vitro's locale tables from the new frontend (one new language, Malay; no key
   Vitro names went away). Then `tools/vitro-parity/run.sh --refresh` on the fake HA.

4. **The first full refresh** (2026-11-28, verified) captured 884 of 886 pages and wrote nothing: bar-card's page on
   the S1 and the tablet stayed 50 px taller than the window however far it grew (`680 > 630 px`). A probe of the
   page at three window heights, on both frontends, showed the same: bar-card 3.2.0 hangs its `action-handler-bar`
   on `<body>` (absolute, 100 px on a touch screen, `translate(-50%, -50%)`, no pointer events), so it sits half below
   whatever height `<body>` has. It isn't 2026.12's: the old reference had been captured before that element existed
   on the page. The capture now measures the page without such a helper, and the second refresh captured all 886.

5. **The comparison** (2026-11-28, verified): with Vitro's changes, 760 match, 72 known drift, 51 open (all as
   before), and 3 regressions, the `todo-list` case on each frame, whose rows 2026.12 made taller. That geometry was
   then ported (see the table). Without them (the re-pin alone), the same references gave 36 regressions and 3 errors
   (`more-info-update-notes`, whose 2026.12 answer Vitro couldn't read), which is why the re-pin and Vitro's changes
   land together.

6. **An inventory miss, found in review** (2026-11-28, read): frontend `0d84bb01e` ("Make switches and buttons follow
   custom theme colors") generates a custom theme's primary palette from its `primary-color`. The first pass read
   `apply_themes_on_element.ts` only for its default-theme branch. Its color math (culori 4.0.2's OKLCH and WCAG
   luminance, `convert-color.ts`'s Lab) was ported and checked against HA's code run with culori itself
   (`normalizeLuminance` and `generateColorPalette` on seven colors, in and out of the luminance range).

## What changed, and what Vitro does

| Area | What 2026.12 changed | Vitro affected? | What we did |
|---|---|---|---|
| Sensor card graph (`hui-graph-base`) | A stretch where the sensor went quiet is drawn flat, not as a curve to the next reading (`holdQuietStretches`) | Yes, drawn natively | Ported; follows the connected HA |
| Chart down-sampling (`down-sample.ts`) | A frame keeps its last value when the next point is more than a frame away (step lines) | Yes: history graph, statistics graph, More Info history, sensor footer | Ported; follows the connected HA |
| Timeline down-sampling | A run of short states never disappears into the neighbour it touches | Yes: history graph timeline | Ported; follows the connected HA |
| Timeline colors | A state without a state color takes the theme's `--state-<domain>[-<device class>]-<state>-color` | Yes | Ported; follows the connected HA |
| Cover buttons (`data/cover.ts`, `cover_icon.ts`) | A cover without a position is never "fully open" (its open button stays enabled); doors and gates show door and gate icons; an awning opens down | Yes: the tile's `cover-open-close` | Ported; follows the connected HA. Mushroom keeps its own copy of the old helpers, so its cover card doesn't change |
| Cover active color | `--state-cover-active-color` is blue, was purple | Yes: tiles, rows, badges | Follows the connected HA (the theme catalog carries HA's version) |
| Cover More Info | Redrawn (`ha-state-control-cover`, 839 lines with the cover's shapes for seven device classes, drag with spring physics, position and tilt modes) | Yes, the sheet drew the old one | At first handed to HA's frontend on 2026.12 (slower to open than the sheet). Now drawn natively (`MoreInfoCover.kt`, `MoreInfoCoverDrawing.kt`, ported from 20261125.1): every shape, the springs and wave, drag, swipe and keys, the request hints and the favorites; editing the favorites (HA's edit mode) opens HA's dialog. On 2026.11 the sheet still draws the older one. The `more-info-cover-*` parity cases judge it |
| Media player More Info | Stop moves to a row of secondary controls while play or pause is the main control | Yes, the sheet had no such row | The sheet draws that row with the Stop (a 48 px round button on the quiet neutral fill) on 2026.12; the dialog stays native. The row's other controls (browse, join, source, sound mode) aren't drawn, in either release |
| Media control card | `computeMediaControls` rewritten with `removeSecondaryStopControl`: the same buttons, except a paused player that can't play now shows Stop | Vitro had ported 2026.12's ahead of the pin | That one case follows the connected HA (no Stop before 2026.12) |
| Custom theme colors (`apply_themes_on_element.ts`, "Make switches and buttons follow custom theme colors") | A custom theme that sets `primary-color` and no `ha-color-primary-*` key gets its own primary palette (`--ha-color-primary-05` … `-95`, from the color with its luminance normalized to 0.3–0.6) and light, dark and darker primary shades, so switches, filled buttons, primary borders and links follow it | Yes: filled buttons (special rows), the calendar's toggles, the update dialog's buttons, the logbook's initials and every `--ha-color-*-primary-*` reader fell back to HA's default blue | Ported (`theme/HaPalette.kt`, OKLCH as culori 4.0.2 computes it, checked against HA's code run with culori); the semantic variables built on the palette follow it; follows the connected HA. The profile's own picked colors aren't read by Vitro, in either release |
| Group attribute values (`compute_attribute_display.ts`, `data/icons.ts`) | A group's attribute value (a light group's effect) takes a member's translation and icon | Yes, where Vitro shows attribute values | Ported; follows the connected HA. A member's translations are there when its integration's were loaded (an entity of it on the dashboard) |
| Update More Info | `update/release_notes` answers `{release_notes, messages}`; messages are `ha-alert`s of their severity | Yes: Vitro read a string and would show no notes on 2026.12 | Reads both answers, draws the messages, sends `language` only to 2026.12 (an older HA refuses the key) |
| Timer display | A timer's `finishes_at` in `state_content` is a date and time | Yes | Follows the connected HA |
| `timer_list` (new core domain) | State colored, active while its count isn't 0, its own More Info | Yes | Added to the state-color and active tables; its dialog goes to HA's frontend; tile domain not claimed |
| Fan speed feature | Buttons fall back to the slider when they don't fit at 24 px each; new `style` option | Yes | Width rule ported (follows the connected HA); `style` stays unclaimed, so it routes to HA's frontend |
| Gauge | Named segment colors go through the theme (`computeCssColor`); new `color`; the single level starts at `min` | Partly: only hex segment colors are claimed | The `min` level follows the connected HA; `color` and named colors stay unclaimed (routed) |
| Weather card | Today's high/low counts 0°; hourly forecasts drop day labels | The extrema, yes; hourly is already routed | Extrema follow the connected HA |
| Clock and date cards | Date presets (`short` … `iso`) and `separator-comma` | Not drawn | Routed to HA's frontend (site checker and audit script agree) |
| Bar gauge and cover tilt features | Severity and segment colors; the tilt gradient follows the cover's tilt angles | Not claimed by Vitro | Nothing (already routed) |
| New cards | `timer-list`, `gas-sankey`, `gas-flow-sankey` | Drawn natively | The flows since #3823, the timer list since #5712 |
| Entities card header | `h1.card-header` became `div.card-header` with an `h1.name` | Same look (margin 0, font inherit) | Nothing: every entities case still matches |
| To-do list card | `ha-check-list-item` became `ha-list-item-option` (`ha-row-item`): 12 px above and below each row, a 1.6 line height, the text 24 px after the checkbox, no 8 px list padding. Rows of 46.4 and 81.6 px, were 40 and 58 | Yes: the only regressions the re-captured corpus showed (`todo-list`, every frame) | Geometry measured on HA's render and ported; follows the connected HA. The add-item row's spacing in 2026.12 isn't in the corpus yet |
| Masonry view | Columns reused between renders | Placement unchanged | Nothing |
| Camera More Info and stream | `ha-camera-player`, the dialog sized to the picture | Yes | Deferred to the camera work, which owns those files |
| Sliders, tile icon, state badge, light pickers, toasts | Accessibility labels, focus and pending-value handling, brand images' dark variant, a toast's supporting text | No visible change in what Vitro draws | Nothing |

The harness keeps 2026.11 reproducible: `frontend_pin.py` pins both releases (2026.12 the default), `hacore.py`
cuts either release's texts and icons, and `capture.mjs --ha 2026.11` captures the cases marked `"ha": "2026.11"` with
2026.11's frontend. Six such cases (`ha2611-*`, on the S1) keep 2026.11's references for the version-dependent cards,
so the harness checks both looks.

## Version compatibility

`HaRelease` (`data/HaRelease.kt`) reads the version HA reports; a version it can't read counts as the newest. These
follow the connected HA, because the old look costs a branch or a constant to keep: the graph and timeline
down-sampling and the quiet-stretch hold, the timeline's theme colors, the cover buttons and active color, the
timer's `finishes_at`, the to-do list's rows, a custom theme's primary palette, a group's attribute values, the media card's Stop for a paused player, the fan speed width rule, the gauge's single level, the weather extrema, the release-notes
request's `language`, the cover More Info routing, and the media sheet's secondary Stop. Reading the new release-notes answer and the
`timer_list` tables need no check: an older HA never sends them.

Each of these gates is now a row of `HaChange` (`data/HaRelease.kt`), listed with where it's handled in the engine
README's [Home Assistant releases](../../engines/engine-vitro/README.md#home-assistant-releases) table.

## What it rules out

- Moving Clarity: not done here. Clarity grades HA's frontend on the panels, so its pin moving changes what every
  grade measures. Whether Clarity should move to 2026.12 is the maintainer's call (see the PR).
- A Vitro that only follows 2026.12: a 2026.11 user would see blue covers, a re-enabled open button and flat graph
  stretches their own HA doesn't draw.

## Open

- The cover entity row's buttons (`ha-cover-controls`) and the media player row's wrapping in 2026.12: the rows are
  being reworked separately (#991).
- Camera More Info sizing in 2026.12: with the camera work (#989).
- Claiming the gauge's `color`, the clock and date presets, and the fan speed `style` natively.
