---
topic: display
evidence: read
---

# Vitro's copied upstream quirks: which are bugs worth filing, and where they live upstream

**Status (2026-12-12): 14 HA frontend fixes merged upstream.** The maintainer opened PRs for most of the HA
frontend drafts below, and all 14 are merged on home-assistant/frontend `dev`. None is in a 2026.12 frontend release
(20261125.1–20261125.6, checked with the compare API on 2026-12-12), so they ship with HA 2027.1. Vitro still copies
the pinned 20261125.1 behaviour for those it copies. When the parity pin moves to 2027.1 (the runbook in #2072),
each copied quirk in the table below has to be dropped, with its parity case recaptured. Still open in the HA frontend
class (a): H02, H05, H08, H11, H27, H38b and H40.

| ID | Upstream fix (merged) | What it fixes |
|---|---|---|
| H43 | home-assistant/frontend#56260 (2026-11-30) | Dial size when the entity appears after load |
| H46 | home-assistant/frontend#56342 (2026-12-02) | Number formatters cached before their locale data loaded |
| H58 | home-assistant/frontend#56343 (2026-12-02) | Durations losing a minute or second to floating point |
| H01 | home-assistant/frontend#56344 (2026-12-02) | Picture entity footer: long names truncate |
| H30 | home-assistant/frontend#56741 (2026-12-10) | FullCalendar locale for Chinese, Armenian, Tamil, Serbian |
| H44 | home-assistant/frontend#56742 (2026-12-10) | Media control card measures when its player appears |
| H49 | home-assistant/frontend#56743 (2026-12-10) | Alert card shows the entity-not-found warning |
| H19 | home-assistant/frontend#56744 (2026-12-10) | Disabled buttons no longer fade twice |
| H17 | home-assistant/frontend#56745 (2026-12-10) | Error card icon centred for non-admins |
| H23 | home-assistant/frontend#56746 (2026-12-10) | Tile and alarm pulse stops with reduced motion |
| H28 | home-assistant/frontend#56747 (2026-12-10) | Unavailable weather card fills its grid slot |
| H06 | home-assistant/frontend#56748 (2026-12-10) | Select rows shrink in narrow entities cards |
| H03 | home-assistant/frontend#56749 (2026-12-10) | Dial labels show an ellipsis |
| H50 | home-assistant/frontend#56750 (2026-12-10) | Vertical alert cards fill their cell |

**Historical snapshot (2026-12-01), kept as written: inventory complete, nothing filed.** The counts and per-item statuses below are as of that date; the 2026-12-12 block above supersedes them for the fixed items. Vitro copies or tolerates 138 behaviors that come from
somewhere else: 37 are real bugs a user would notice, 73 are intended or too small to file, 12 are browser engine
details and 16 belong to our own harness. Of the 37, eight are already reported or fixed upstream, so 29 have a draft
issue below. Everything here was checked read-only against each upstream's current default branch. The maintainer
decides what gets posted.

Tools: the exp/vitro source at `edc23c3b5`, the bodies of exp/vitro PRs #800–#1380 (`gh pr list --base exp/vitro`),
home-assistant/frontend at `dev` `ae75b0fbb` (2026-12-01) and the parity pin `20261125.1`, home-assistant/core `dev`,
the pinned community cards in `tools/vitro-parity/cards.json` and their default branches, zrender and ECharts 6.1.0
and `master`, `@formatjs/intl-numberformat` 10.1.0–10.1.2, `@home-assistant/webawesome` 3.14.0-ha.2,
mozilla-firefox/firefox `main` `f8af3e04c050`, desktop Firefox 160 and Chrome 158 (headless), Node 24. No panel,
no emulator and no Gradle run.

## Question

Vitro draws Home Assistant's dashboards natively and copies HA's frontend pixel for pixel, as GeckoView draws it.
That includes the parts that look broken: text cut with no ellipsis, a 2 px line in a grid gap, a chart that smears
by a pixel. Each such copy was recorded in passing, in a code comment, a test, a known-list entry or a PR body, and
only two had been filed upstream (home-assistant/frontend#56260, the dial size, merged; piitaya/lovelace-mushroom#1973,
closed). Which of these copied behaviors are real upstream bugs, which project owns each one, are they still there,
has anyone reported them, and what would a good report say?

## How we got here

The copies were spread over four kinds of source, so the first step was a sweep of each, with the same search terms
("as HA does", "as GeckoView does", "HA's own", "quirk", "spills", "clips", "no ellipsis", "upstream", "Mushroom's",
"ECharts", "zrender", "Gecko", and about forty more):

1. **Code comments** in `engines/engine-vitro/src/main`, `engines/engine-vitro-webrtc` and `libs/ha-webrtc`, including
   the island JavaScript and the `why`/`note` strings in `compat/native-options.json`: 78 entries.
2. **Tests and harness data**: `src/test`, `device-known.json`, `baseline.json`, `open.json` and `tools/vitro-parity`:
   49 entries. `device-known.json` turned out to carry no reasons at all (all 3,286 checks say `"pending"`), so the
   known list itself adds nothing; the reasons live in the tests and the PR bodies.
3. **PR bodies** of the 216 exp/vitro PRs (#800–#1380, 1.5 MB of text): 34 + about 45 entries.
4. **The research notes** (`docs/research/vitro-*.md`), `engines/engine-vitro/README.md` and its `docs/source-audit`.

Merging the overlaps left about 140 distinct items. Two of them had already been taken back by later PRs and turned out
to be our harness, not HA. The conditional card that "kept its card after the condition changed" was the fake HA
answering `subscribe_condition` once (#1120). The Mushroom select that "kept Eco" was the harness building unavailable
states without their `options` attribute (#1212). That was the first lesson: a quirk recorded against the fake HA has to
be checked against upstream's source before anyone files it.

So every item was then checked against upstream's **current default branch**, not only against the version Vitro
pins. The point was to file nothing that is already fixed. Five HA items were fixed while we worked: the button row
redraw (#56266, merged 2026-11-30), the dial (#56260), the 0 °C weather extremes (#55687), the camera's MJPEG fallback
(#55861) and the large date card's default size (#56267). Mushroom #1973 was fixed by #1974 on 2026-12-01 but isn't
released. Each item got the exact upstream file and lines, a status (**verified-in-source**, **reproduced** or
**untested**), a class, and a read-only search of the upstream tracker.

The classes:

- **(a) a real bug worth filing.** A user would call it broken: text cut with no ellipsis where the CSS asked for one,
  a control sliced off, a stale layout, a wrong number or language.
- **(b) intended, defensible, or too small for a user to call broken.** That covers documented design (a negative
  margin on purpose), user configs that are invalid anyway (`stat_types: ""`), and real slips nobody would notice
  (an empty `<span>` that costs nothing).
- **(c) a browser engine detail.** Gecko's pixel snapping, border flooring and font metrics follow the spec or the
  engine's long-standing design. Vitro copies them, and nobody has a bug.
- **(d) our own harness.** The fake HA, the capture's timing and the probes.

Three checks changed the story enough to note here:

- **The Intl polyfill isn't a Firefox problem.** The device-parity note says HA installs formatjs's
  `Intl.NumberFormat` polyfill on Gecko because Firefox rejects `trailingZeroDisplay: "stripToMinimum"`. That's true,
  but Chrome 158 and Node 24 reject it too: the value comes from a Stage 3 TC39 proposal that no engine ships, and
  formatjs 10.1.0 (2026-11-17) made its `shouldPolyfill` probe require it. So HA has forced the polyfill in every
  browser since it took 10.1.0 (frontend#56050), which frontend#56117 already reports. What nobody has reported is the
  HA half that turns the polyfill into wrong numbers: `formatNumber` caches each formatter forever, including those
  built before the language's locale data arrived (H46).
- **FullCalendar's strings are translated.** Vitro draws "All-day" and "No events to display" in English for every
  language, on the reading that HA's build has no FullCalendar locales. It has all of them. A German calendar reads
  "Keine Ereignisse anzuzeigen". Only HA's `zh-Hans`, `zh-Hant` and `hy` miss, because FullCalendar names them
  `zh-cn`, `zh-tw` and `hy-am` (H30). That one is a Vitro bug.
- **The Firefox `:has()` bug is wider than disabled inputs and is already filed.** The to-do checkboxes stuck at half
  opacity come from Web Awesome's `:host [part~='base']:has(input:disabled)`. In Firefox 160, *any* rule with `:host`
  to the left of a `:has()` misses the update: attributes, classes, `:checked`, `:disabled`. That's Bugzilla 2049752
  (open since 2026-06), reported for `:focus`.

## What we tried

1. **Sweep of Vitro's own records** (2026-12-01, read). The searches above over the source, the tests, the parity JSON
   and the PR bodies:
   ```
   $ gh pr list --repo GlassworksHQ/glassworks --base exp/vitro --state all --limit 300 --json number,title,body
   216 PRs, #800–#1380, 1,569,486 characters of body text
   $ grep -rEc 'as HA does|as GeckoView does|HA.s own|quirk|bug|spills|overflows|clips|no ellipsis|upstream|HA keeps|Mushroom.s|ECharts|zrender' engines/engine-vitro/src
   594 hits in 141 files
   ```
2. **Upstream sources, read-only** (2026-12-01, read).
   ```
   $ git clone --filter=blob:none https://github.com/home-assistant/frontend.git   # dev ae75b0fbb, tag 20261125.1 fetched
   $ git clone --depth=1 https://github.com/piitaya/lovelace-mushroom.git           # main 30c747d, package 5.3.0
   $ git clone --depth=1 https://github.com/Clooos/Bubble-Card.git                  # main 2c3b43d = v3.4.3
   $ git clone --depth=1 --branch 6.1.0 https://github.com/ecomfe/zrender.git
   ```
   The other cards, HA core, Web Awesome and Gecko were read through `gh api` raw contents and unpkg.
3. **Tracker searches, read-only.** `gh search issues` and `gh search prs` per upstream, and Bugzilla's REST
   quicksearch. The queries for each item are in the inventory. GitHub's issue search found little for the frontend
   repo, so "none found" there is weak evidence: about 110 queries for the layout items alone turned up only a handful
   of related reports.
4. **Reproductions** (2026-12-01, verified). These ran on this Mac, in RAM, and touched no device:
   - **G01**, Firefox 160 headless, with the repo's page `tools/vitro-parity/debug/has-disabled.html` (from #1355's
     branch):
     ```
     shadow DOM, :host [part~=base]:has(input:disabled), attribute: enabled 1 -> disabled 1   -> enabled 1 (stuck)
     shadow DOM, [part~=base]:has(input:disabled) without :host:    enabled 1 -> disabled 0.5 -> enabled 1 (ok)
     ```
     Chrome 158 gets all five cases right. Nine more variants (`:host > .b:has(…)`, `:has(input[disabled])`,
     `:has(input:checked)`, `:has(.x)`, …) all stick in Firefox and pass in Chrome.
   - **E03**, ECharts 6.1.0 server-side rendering in Node 24, 30 daily points from 2026-10-18 at widths of 160–520 px:
     the "Nov" month label is drawn at 0 of 181 widths. When only the `suggestIgnore` sort term is flipped, it's drawn
     at 181 of 181.
   - **F01/H46**: `new Intl.NumberFormat("en", {trailingZeroDisplay: "stripToMinimum"})` throws `RangeError` in
     Firefox 160, Chrome 158 and Node 24. With `@formatjs/intl-numberformat` 10.1.2 `polyfill-force` and English data
     loaded, a cached `Intl.NumberFormat("de")` still prints `1,234.5` after the German data loads; a fresh one prints
     `1.234,5`.
   - **H58**, Node: `Math.floor((1.15 - 1) * 60)` is 8, because `(1.15 - 1) * 60` is `8.999999999999995`.
   - **H30**, FullCalendar 7.1.5 in headless Chromium with `locale: 'de'`: "Keine Ereignisse anzuzeigen".

## Result

### Counts

| Upstream | (a) bug | (b) intended / small | (c) engine | (d) harness | Total |
|---|---|---|---|---|---|
| HA frontend | 25 | 39 | 1 | | 65 |
| HA core | | 2 | | | 2 |
| Mushroom | 3 | 11 | 1 | | 15 |
| Bubble Card | | 6 | | | 6 |
| Other HACS cards (auto-entities, layout-card, swipe-card, weather-card, stack-in-card, card-mod, button-card, modern-circular-gauge, Better Thermostat) | 4 | 12 | | | 16 |
| ECharts / zrender | 2 | 3 | | | 5 |
| formatjs | 1 | | | | 1 |
| Gecko / Firefox / GeckoView | 2 | | 10 | | 12 |
| Our harness | | | | 16 | 16 |
| **Total** | **37** | **73** | **12** | **16** | **138** |

Web Awesome and Lit come up only as triggers. H19's double dimming starts with a Web Awesome change, but HA's own reset
is the part that broke. H20's truthy `nothing` is HA's misuse of Lit, not a Lit bug.

### The class (a) items

| ID | Upstream | What a user sees | Reported? | Confidence |
|---|---|---|---|---|
| H01 | HA frontend | Picture-entity card cuts a long name with no "…" and pushes the state out of sight | none found | verified-in-source |
| H02 | HA frontend | Button card name: one word wider than the card is cut on both sides, no "…" | none found | verified-in-source |
| H03 | HA frontend | Thermostat / water-heater dial label ("Currently 48 °C") cut with no "…" | none found | verified-in-source |
| H05 | HA frontend | Narrow entities card: the state runs past the row; the card's clip rule is dead | none found | verified-in-source |
| H06 | HA frontend | Select / input_select row no longer shrinks: `--ha-select-min-width` isn't read anymore | none found | verified-in-source |
| H08 | HA frontend | Large clock digits spill past a narrow card into its neighbors | none found | verified-in-source |
| H11 | HA frontend | Half-width logbook on a phone wraps entry text one letter per line | none found | verified-in-source |
| H17 | HA frontend | Non-admins see the error card's icon on the left: `.no-title` centering broke in #25747 | none found | verified-in-source |
| H19 | HA frontend | Disabled `ha-button`s dimmed twice (Web Awesome's host opacity defeats HA's reset) | none found | verified-in-source |
| H23 | HA frontend | Alarm / lock tiles blink forever with "reduce motion" on | none found | verified-in-source |
| H27 | HA frontend | One-row button card draws its icon about 5 px below center | none found | untested (check Chrome first) |
| H28 | HA frontend | Unavailable weather card is 100 px tall inside a taller sections slot | none found | verified-in-source |
| H30 | HA frontend | Calendar's FullCalendar strings in English for Chinese and Armenian only | #22747 closed (different ask) | reproduced (German half) |
| H38b | HA frontend | Masonry cards change columns after load: the first layout uses sizes asked before cards (stack children, the alarm panel) have their state | none found (#16262, closed 2024, is the same symptom) | reproduced (HA's frontend in Chromium) |
| H40 | HA frontend | Nested conditional row leaves a 16 px gap (one level fixed by #26355) | none found | verified-in-source |
| H44 | HA frontend | Media control card keeps 0 px artwork when its player appears after first render | none found | verified-in-source |
| H46 | HA frontend | Numbers keep English separators after a language change (formatter cache) | #56117 open (polyfill half only) | reproduced (Node) |
| H49 | HA frontend | Alert card for a removed entity leaves an empty grid cell, no warning | none found | verified-in-source |
| H50 | HA frontend | Vertical alert card doesn't fill its 2-row cell | none found | verified-in-source |
| H58 | HA frontend | Duration 1.15 h reads "1h 8m" (floating-point floor) | none found | reproduced (Node) |
| H41 | HA frontend | Button row keeps its first render | **fixed** by #56266 (dev, 2026-11-30) | verified-in-source |
| H43 | HA frontend | Thermostat dial overflows after the entity appears | **fixed** by #56260 (dev, 2026-11-30) | verified-in-source |
| H56 | HA frontend | Weather card drops a 0 °C high or low | **fixed** by #55687 (2026.12, backported) | verified-in-source |
| H57 | HA frontend | Eight 2026.11 gaps (cover Open, timeline, Stop, fan speeds, gauge, group attributes, timeline colors, step lines) | **fixed** in 2026.12 | verified-in-source |
| H62 | HA frontend | Camera drops to MJPEG when WebRTC fails though HLS plays | **fixed** by #55861 (2026.12) | verified-in-source |
| M01 | Mushroom | Empty template card (the spacer trick) draws a 2 px line in the grid gap | none found | verified-in-source |
| M07 | Mushroom | Weather pictures: snow drawn as rain drops, no rain for "lightning-rainy" | none found | verified-in-source |
| M15 | Mushroom | Select card without `options` keeps its last label | **filed** #1973, fixed by #1974 (unreleased) | verified-in-source |
| X01 | auto-entities | `state: "!= 5"` matches every entity | none found | verified-in-source |
| X05 | weather-card | Never shows a forecast on current HA | **reported** #159, #170, #180, #187; fixed on master, unreleased | verified-in-source |
| X12 | button-card | Default tap doesn't toggle `valve` entities (HA's button card does) | none found | verified-in-source |
| X14 | modern-circular-gauge | Ignores HA's Swiss number format (`quote_decimal`) | none found | verified-in-source |
| E01 | zrender | Charts resampled and soft at a fractional device pixel ratio (bitmap truncated) | related: echarts#13504 open | verified-in-source |
| E03 | ECharts | Time axis never shows the month label ("Nov"); a reversed sort | none found | reproduced (Node) |
| F01 | formatjs | `shouldPolyfill` forces the NumberFormat polyfill in every browser | none found (HA side: #56117) | reproduced |
| G01 | Gecko | `:host … :has()` never re-evaluates: HA to-do checkboxes stuck dimmed | **filed**: Bugzilla 2049752 (open) | reproduced |
| G10 | GeckoView | A touchscreen that also reports a stylus is a fine pointer only | none found | verified-in-source; real pen hardware untested |

Twenty-nine of these have nothing upstream yet. Two of them fit better as comments: H46's cache on frontend#56117 and
E01 on echarts#13504. G01 needs no new bug, only a comment on Bugzilla 2049752 or a one-line Web Awesome workaround
(see below).

## The inventory

Line numbers are on each upstream's current default branch unless the entry says otherwise. For HA's frontend,
`dev` is [`ae75b0fbb`](https://github.com/home-assistant/frontend/tree/ae75b0fbb39836a413323cff0dcb85865ff13922), and
a file is the same at the pin `20261125.1` unless noted. Paths are under `src/`. "Vitro" says whether Vitro copies the
behavior, differs on purpose, or works around it.

### HA frontend: class (a), with drafts

#### H01 Picture-entity footer: the ellipsis does nothing and the state is pushed out (fixed upstream: home-assistant/frontend#56344, ships in HA 2027.1)

- Source: `panels/lovelace/cards/hui-picture-entity-card.ts#L141-L147, #L251-L274`
  ```css
  .footer { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; … }
  .both { display: flex; justify-content: space-between; }
  ```
  `text-overflow` only applies to block containers, and `.footer.both` is a flex container. Its two `<div>`s are flex
  items with `min-width: auto`, their full text width, so the name never shrinks. The footer clips the state off the
  end.
- Status: verified-in-source, present on dev. Vitro copies it (`PictureFooterBoth`, #1373). The web probe still adds
  an ellipsis under any `text-overflow` ancestor, so one text-cut entry stays until the probe skips flex containers.
- Reported: none found ("picture entity card name ellipsis", "picture entity footer overflow state", "picture-entity
  ellipsis", "picture entity card state hidden").
- Draft: **Picture-entity card: long name isn't truncated and pushes the state out of the footer.** With `show_name`
  and `show_state`, a long name keeps its full width and pushes the state past the right edge of the footer, where
  `overflow: hidden` cuts it off. Only part of the name shows and the state isn't visible at all. The footer sets
  `text-overflow: ellipsis`, but `.footer.both` is `display: flex`, where `text-overflow` has no effect, and the child
  divs keep `min-width: auto`. Expected: the name ends in "…" and the state stays visible. Giving the name div
  `min-width: 0; overflow: hidden; text-overflow: ellipsis` and the state `flex-shrink: 0` fixes it.
  ```yaml
  type: picture-entity
  entity: light.bedroom_strip_accent_lighting
  image: /local/bedroom.jpg
  grid_options: { columns: 4 }
  ```

#### H02 Button card: a word wider than the card is cut on both sides

- Source: `panels/lovelace/cards/hui-button-card.ts#L244, #L284-L303`. `ha-card` is a centered flex column
  (`align-items: center; overflow: hidden`), and the name `<span>` has no `overflow-wrap`, `min-width` or ellipsis, so
  a word wider than the card overflows evenly both ways.
- Status: verified-in-source, present. Vitro copies it (`fitSpanWidth`, #1356).
- Reported: none found ("button card long name cut off", "button card name overflow narrow", "button card name wrap").
- Draft: **Button card: a long single word is cut on both sides in narrow buttons.** In a narrow button card (HA allows
  down to 2 grid columns), a name containing a word wider than the card is centered and cut on both sides with no
  ellipsis, so "Entertainment" reads "ntertainmen". Multi-word names wrap fine; nothing handles one long word.
  Expected: the word breaks (`overflow-wrap: anywhere`) or ends in "…", as tile names do.
  ```yaml
  type: button
  entity: switch.entertainment_center
  grid_options: { columns: 2, rows: 2 }
  ```

#### H03 Thermostat and water-heater dial labels cut with no ellipsis (fixed upstream: home-assistant/frontend#56749, ships in HA 2027.1)

- Source: `state-control/state-control-circular-slider-style.ts#L36-L48`
  ```css
  .label { width: 60%; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical;
           overflow: hidden; …; white-space: nowrap; }
  ```
  `white-space: nowrap` came in with 2b18ac8d4 (#19079, 2023). With it, the two-line clamp never fires, and no
  `text-overflow` is set, so the label is cut mid-character.
- Status: verified-in-source, present. Vitro copies it (#1287).
- Reported: none found ("thermostat card label cut off", "water heater card current temperature truncated").
- Draft: **Thermostat / humidifier / water heater cards: dial labels cut off without an ellipsis.** On smaller dials
  the label ("Currently 48 °C", the HVAC action) is cut mid-character. `.label` combines `-webkit-line-clamp: 2` with
  `white-space: nowrap`, so the clamp never applies, and `text-overflow` isn't set. Expected: an overlong label ends in
  "…" (add `text-overflow: ellipsis`), or wraps to the two lines the clamp allows.
  ```yaml
  type: thermostat
  entity: water_heater.boiler
  grid_options: { columns: 6, rows: 3 }
  ```

#### H05 Entities card at narrow widths: the state runs past the row

- Source: `panels/lovelace/components/hui-generic-entity-row.ts#L162-L164, #L226-L239` (pin L123, L184) and
  `panels/lovelace/cards/hui-entities-card.ts#L299-L301`
  ```css
  .info { flex: 1 1 30%; }  .info, .info > * { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  #states > div > * { overflow: clip visible; }   /* entities card */
  .flex ::slotted(*) { min-width: 0; }             /* hui-generic-entity-row */
  ```
  Both guards are dead. The row elements (`hui-sensor-entity-row` and the rest) set no `:host { display }`, so they're
  inline, and `overflow` doesn't apply to inline boxes. Only 5 of the 31 files in `entity-rows/` have a `:host` rule.
  The `.flex` element was removed in d7aaed05b (#5022, 2020), so the `min-width: 0` rule matches nothing.
- Status: verified-in-source, present on dev. The row geometry is from Vitro's device runs. Vitro copies it
  (`EntityRowView.squeezes`). Where not one letter fits before the "…", Gecko draws the first letters instead (G02).
- Reported: none found ("entities card narrow state overflow", "entity row state overflow", "entities card overflow").
- Draft: **Entities card: rows overflow at the narrow widths sections allow.** At `min_columns: 3`, entity rows
  overflow: the name collapses to a letter or two and the state or the row's controls run past the end of the row into
  the card padding. The entities card tries to prevent this with `#states > div > * { overflow: clip visible }`, but
  most row elements are inline custom elements (no `:host { display: block }`), so the rule never applies, and the
  `.flex ::slotted(*) { min-width: 0 }` rule in `hui-generic-entity-row` is dead since there's no `.flex` element.
  Expected: the row stays inside its box, the name ends in "…", and the value shrinks or clips at the row edge.
  ```yaml
  type: entities
  grid_options: { columns: 3 }
  entities:
    - sensor.fridge_temperature
    - cover.living_room_blinds
  ```

#### H06 Select and input_select rows no longer shrink (fixed upstream: home-assistant/frontend#56748, ships in HA 2027.1)

- Source: `panels/lovelace/entity-rows/hui-input-select-entity-row.ts#L78-L81` and `hui-select-entity-row.ts#L97-L100`
  ```css
  ha-select { width: 100%; --ha-select-min-width: 0; }
  ```
  Nothing in `src/` reads `--ha-select-min-width` anymore (aec4a0615, #29392, moved `ha-select` to
  `ha-picker-field`/`ha-dropdown`). The flex item keeps `min-width: auto`: padding, value, gap and the 32 px arrow.
- Status: verified-in-source, present on dev. Vitro copies it (#1357).
- Reported: none found ("select entity row narrow overflow", "input select row width", "ha-select-min-width").
- Draft: **input_select / select rows overflow narrow entities cards since the ha-select rework.** Both rows still set
  `--ha-select-min-width: 0`, but nothing reads that variable anymore. `ha-select` is a flex item with
  `min-width: auto`, so in a narrow card the field stays as wide as its value plus the arrow, runs past the row and is
  cut by the card, and its label wraps. Expected: the field shrinks to the space left and the value ends in "…".
  `min-width: 0` on `ha-select`, or a min-width variable that's read again, fixes it.
  ```yaml
  type: entities
  grid_options: { columns: 4 }
  entities:
    - input_select.house_mode   # options: Morning, Evening, Away
  ```

#### H08 Large clock digits spill past a narrow card

- Source: `panels/lovelace/cards/clock/hui-clock-card-digital.ts#L219-L229, #L262-L267`. `.clock-container` is a
  centered flex row and `.time-parts.size-large` a fixed `64px × --ha-font-size-scale`. `hui-clock-card.ts` gives
  `ha-card` no `overflow`, and `getGridOptions` allows `min_columns: 5`.
- Status: verified-in-source, present. Vitro copies the spill (`CardSurface.contentSpills`). The date line's
  fractional clip (`ha-marquee-text` is a middle-aligned inline-block 27.84 px tall for 28.67 px of text) is a
  sub-pixel engine detail, untested here, and not part of the draft.
- Reported: none found ("clock card large overflow", "clock card overflow", "clock card digits").
- Draft: **Clock card: large digits overflow narrow cards into their neighbors.** With `clock_size: large`, the digital
  clock uses a fixed 64 px font. At the narrowest width sections allow (`min_columns: 5`, about 125–200 px), "12:34"
  with seconds or AM/PM is wider than the card, and because `.clock-container` centers it with nothing clipping, the
  digits spill past both card edges into the next cards. Expected: the large clock scales down to fit (a
  container-query font size) or at least clips inside its card.
  ```yaml
  type: clock
  clock_size: large
  show_seconds: true
  time_format: "12"
  grid_options: { columns: 5, rows: 3 }
  ```

#### H11 Logbook at half width on a phone: one letter per line

- Source: `panels/logbook/ha-logbook-entry.ts#L414-L416, #L674-L680, #L726-L745`
  ```css
  .primary-text { flex: 1; min-width: 0; overflow-wrap: anywhere; }
  .trailing { display: inline-flex; gap: var(--ha-space-2); flex-shrink: 0; }
  .time-chip { flex-shrink: 0; min-width: 4.5em; }
  ```
- Status: verified-in-source (layout). The time crowding the chevron is untested here. Vitro copies it
  (`LogbookInlineLine`, #1367).
- Reported: none found ("logbook card narrow one letter per line", "logbook entry wraps narrow").
- Draft: **Logbook card: entry text wraps one letter per line at half width on phones.** In the inline layout at 6 of
  12 columns (which the card allows), the time chip (`min-width: 4.5em`, `flex-shrink: 0`) and the chevron take nearly
  all the width. `.primary-text` has `min-width: 0` and `overflow-wrap: anywhere`, so it shrinks to a few pixels and
  wraps after every letter; rows grow very tall and the time crowds the chevron. Expected: the text keeps a usable
  minimum width (wrapping by word or truncating), or the time moves under it at narrow widths.
  ```yaml
  type: logbook
  target: { entity_id: [light.kitchen_ceiling, binary_sensor.front_door] }
  grid_options: { columns: 6, rows: 6 }
  ```

#### H17 Error card: the icon isn't centered for non-admins (a regression) (fixed upstream: home-assistant/frontend#56745, ships in HA 2027.1)

- Source: `panels/lovelace/cards/hui-error-card.ts#L67-L80, #L105-L116`
  ```css
  .header { display: flex; align-items: center; gap: …; padding: 16px; }
  .no-title { justify-content: center; }   /* set on ha-card, which is display: block */
  ```
  In 28fe60f02 (#25557, 2025-05) `ha-card` itself was the flex box. d542b52eb (#25747, 2025-06) moved the flex onto a
  new `.header` div and left `.no-title` on `ha-card`.
- Status: verified-in-source through git history, present. Vitro copies it (`ui/ErrorCard.kt`).
- Reported: none found ("error card icon not centered", "error card non admin").
- Draft: **Error card: the icon is no longer centered for non-admin users.** For non-admins, a broken card renders as
  `hui-error-card` with no title, and the icon is meant to be centered (`.no-title { justify-content: center; }`). Since
  #25747 moved the flex layout into a new `.header` div, that rule sits on `ha-card`, which is `display: block`, so it
  does nothing and the icon shows at the left of an empty card. Expected: centered as before; the selector should be
  `.no-title .header`.
  ```yaml
  # as a non-admin user
  type: entities
  entities: "not-a-list"
  ```

#### H19 Disabled `ha-button`s are dimmed twice (fixed upstream: home-assistant/frontend#56744, ships in HA 2027.1)

- Source: HA `components/ha-button.ts#L209-L217, #L243-L245, #L262-L264, #L271-L273` (disabled color tokens, then
  `.button.disabled { opacity: 1; }`). Web Awesome `@home-assistant/webawesome@3.14.0-ha.2`
  `dist/components/button/button.styles.js` L164-L167: `:host([disabled]) { opacity: 0.5; }`. `wa-button` reflects
  `disabled` to the attribute (`webawesome-form-associated-element.js` L95-L98). In Web Awesome `3.0.0-ha.2` the rule
  was `.button.disabled { opacity: 0.5 }`, which HA's reset (fa758f2be, #25564) canceled. By `3.2.1-ha.3` (taken in
  3e55acf53, #29810, 2026-02) it had moved to the host, so the reset has been dead since.
- Status: verified-in-source in both packages, present on dev. Vitro copies it (`EntityRowControls.kt`).
- Reported: none found ("disabled button opacity", "ha-button disabled opacity").
- Draft: **Disabled buttons are faded twice since Web Awesome 3.2.** `ha-button` styles disabled buttons with the
  `--ha-color-*-disabled-*` tokens and cancels Web Awesome's dimming with `.button.disabled { opacity: 1 }`. Since Web
  Awesome 3.2 the dimming lives on the host (`:host([disabled]) { opacity: 0.5 }`) and `wa-button` reflects `disabled`
  to the attribute, so the reset no longer applies: disabled buttons draw the disabled colors at 50% opacity and are
  hard to read. Expected: only the disabled tokens; `:host([disabled]) { opacity: 1; }` in `ha-button` restores that.
  ```yaml
  type: entities
  entities:
    - button.garage_door_opener   # unavailable
  ```

#### H23 Alarm and lock tiles blink forever with "reduce motion" on (fixed upstream: home-assistant/frontend#56746, ships in HA 2027.1)

- Source: `panels/lovelace/cards/hui-tile-card.ts#L410-L415, #L452-L462`
  ```css
  ha-tile-icon[data-domain="alarm_control_panel"][data-state="triggered"], …,
  ha-tile-icon[data-domain="lock"][data-state="jammed"] { animation: pulse 1s infinite; }
  @keyframes pulse { 0% { opacity: 1 } 50% { opacity: 0 } 100% { opacity: 1 } }
  ```
  The same file guards only its timer animation (`#L427-L431`, e09c4084b, #53793). `hui-alarm-panel-card.ts#L437-L441`
  pulses its chip unguarded too. The alert card guards its pulse.
- Status: verified-in-source, present. Vitro copies the pulse (`CoreCards.kt`).
- Reported: none found ("prefers-reduced-motion pulse", "reduced motion animation", "alarm pulse"). Related merged
  work: #29666 "Fix dialogs when reduce motion is active".
- Draft: **Tile and alarm panel cards ignore "reduce motion" for their alarm and lock blink.** With the system's
  reduce-motion setting on, tile cards still blink alarm panels that are pending, arming or triggered, and jammed
  locks: `animation: pulse 1s infinite` fades the icon from fully visible to invisible every second, forever. The alarm
  panel card does the same on its state chip. The tile card already turns its timer animation off under
  `prefers-reduced-motion`, and the alert card swaps its pulse for a static tint. Expected: under
  `prefers-reduced-motion: reduce`, a static state instead of the infinite blink.
  ```yaml
  type: tile
  entity: alarm_control_panel.house   # set to "triggered" or "arming"
  ```

#### H27 One-row button card: the icon sits below center

- Source: `panels/lovelace/cards/hui-button-card.ts#L284-L316` (flex column, 16 px font on a 1.2 line;
  `ha-state-icon { width: 40%; max-height: 80%; --mdc-icon-size: 100% }`) and `components/ha-svg-icon.ts#L38-L47`
  (`display: inline-flex; vertical-align: middle`). Once `max-height` shrinks the icon below the line's strut, the
  strut pushes the svg down out of its box.
- Status: the CSS is verified-in-source. The roughly 5 px drop is Vitro's GeckoView measurement (#1300, #1359), and
  Chrome wasn't checked. If Chrome draws it centered, this is class (c). Vitro copies it (`iconDrop`).
- Reported: none found. #8362 and #8584 (both 2021) handled icon-only spacing before.
- Draft (check in Chrome first): **Button card: icon below center in a one-row card without a name.** A button card
  one row tall with `show_name: false` draws its icon low. `ha-state-icon` is centered and capped at `max-height: 80%`,
  but the `ha-svg-icon` inside is `inline-flex; vertical-align: middle` on the card's 16 px × 1.2 line box; when the
  icon is shorter than that line, the strut pushes it down and it overflows the bottom of its box. Expected: centered,
  for example `ha-state-icon { display: flex; align-items: center; justify-content: center; }` or `line-height: 0`.
  ```yaml
  type: button
  entity: light.hallway
  show_name: false
  grid_options: { columns: 3, rows: 1 }
  ```

#### H28 Unavailable weather card is 100 px tall in a taller slot (fixed upstream: home-assistant/frontend#56747, ships in HA 2027.1)

- Source: `panels/lovelace/cards/hui-weather-forecast-card.ts#L293-L304, #L997-L1005` (pin L998):
  `.unavailable { height: 100px; display: flex; … }` beats `ha-card { height: 100% }` (`#L766-L769`) on specificity.
- Status: verified-in-source, present. Vitro copies it (`GraphAndClimateCards.kt`).
- Reported: none found ("weather card unavailable height", "weather forecast unavailable").
- Draft: **Weather forecast card: the unavailable state doesn't fill its sections slot.** When the weather entity is
  unavailable, the card is exactly 100 px tall at the top of its slot (3–4 rows by default, about 184–248 px), with the
  rest of the slot empty: `.unavailable { height: 100px }` overrides `ha-card { height: 100% }`. Expected: the card
  fills its slot (`min-height: 100px; height: 100%`), as it does when available.
  ```yaml
  type: weather-forecast
  entity: weather.backyard   # unavailable
  forecast_type: daily
  ```

#### H30 Calendar: FullCalendar's own strings stay English in Chinese and Armenian (fixed upstream: home-assistant/frontend#56741, ships in HA 2027.1)

- Source: `panels/calendar/ha-full-calendar.ts#L8, #L105, #L432`: `import allLocales from "fullcalendar/locales-all"`,
  `locales: allLocales`, `locale: this.hass.language`. FullCalendar 7.1.5 matches by lowercase prefix. HA's `zh-Hans`,
  `zh-Hant` and `hy` have no match (FullCalendar has `zh-cn`, `zh-tw`, `hy-am`), and HA's Cyrillic `sr` gets
  FullCalendar's Latin-script `sr`. `fy`, `ga`, `gsw`, `ml`, `te` and `ur` have no FullCalendar locale at all.
- Status: reproduced for German (2026-12-01, headless Chromium: "Keine Ereignisse anzuzeigen"). The zh and hy misses
  were read from FullCalendar's locale list. **Vitro's copy is wrong**: `CalendarCard.kt` draws English for every
  language (see [What this changes for Vitro](#what-this-changes-for-vitro)).
- Reported: #22747 (closed, stale, 2025) asked for the German string in Lokalise. Nothing on the code mismatch.
- Draft: **Calendar shows English "All-day" and "No events to display" in Chinese and Armenian.** `ha-full-calendar`
  passes `hass.language` straight to FullCalendar, which matches locales by lowercase prefix. HA's `zh-Hans`, `zh-Hant`
  and `hy` have no FullCalendar match (it names them `zh-cn`, `zh-tw` and `hy-am`), so those users get English strings
  while the rest of HA is translated; Serbian (Cyrillic) users get FullCalendar's Latin-script `sr`. Expected: map HA's
  codes to FullCalendar's before setting `locale` (`zh-Hans`→`zh-cn`, `zh-Hant`→`zh-tw`, `hy`→`hy-am`, `sr`→`sr-cyrl`,
  `sr-Latn`→`sr`). Repro: profile language 简体中文, a calendar card in list view on a week with no events.
  ```yaml
  type: calendar
  initial_view: listWeek
  entities: [calendar.family_events]
  ```

#### H38b Masonry: cards change columns after the dashboard loads

What a user sees: on a masonry dashboard, cards first land in one set of columns. Later, when the last custom card's
script arrives or at some random moment, the view rebuilds and they move to another. Whether and when that happens
depends on load timing, so the same dashboard can look different from one load to the next. In our runs the Mushroom
fan card on a wall-panel view went to column 1 or column 3, same config (#1386, and the r-wall-panel flake on #1358
and #1360).

**The owner is HA's frontend.** The masonry view weighs each card on a first pass that runs before any card is on the
page. HA's own cards don't have their state yet on that pass. The view only re-weighs on a `card-updated`, which
something unrelated has to fire.

- **The first pass asks cards that aren't on the page.** `hui-view.ts#L378-L389` makes each `hui-card` (`hass`, then
  the config, then `load()`), and `hui-masonry-view.ts#L232-L276` awaits `computeCardSize(el)` for each and places it
  at once (`getColumnIndex`, `#L20-L35`: the first column under 5, else the shortest, ties to the lowest index). A card
  is appended to the page only after it's placed.
- **HA's stacks hand `hass` to their children only once connected.** `hui-stack-card.ts#L43-L51` creates the child
  `hui-card`s in `setConfig`, before the stack has `hass` (`#L87-L94`: `element.hass = this.hass`, still undefined),
  and passes it down only in Lit's `update()` (`#L63-L71`). Lit doesn't run `update()` for an element that isn't
  connected. `hui-card` itself forwards `hass` synchronously in a setter (`hui-card.ts#L39-L52`). The vertical stack,
  the horizontal stack and the grid card all extend `HuiStackCard`, so a card nested in any of them answers
  `getCardSize()` without its state on the first pass.
- **Cards that take their state from context have none before connection either.** Since #55330 (2026-10-27), the
  alarm panel reads its entity through `@consumeEntityState` (`hui-alarm-panel-card.ts#L128-L130`). Context arrives on
  connection, and its `getCardSize` knows it: "Sized before the first update, so the state is not known yet." It
  answers 10 then, and 4 for an alarm without a numeric code once drawn (`#L177-L192`).
- **A re-layout happens only by accident.** `_createColumns` runs again only when `cards`, the config, edit mode,
  `narrow` or the column count change (`hui-masonry-view.ts#L129-L162`). `cards` changes on any card's `card-updated`
  (`hui-view.ts#L383-L386`). `hui-card` fires that when a custom card's script arrives after the card was made
  (`create-element-base.ts#L196-L199`, `ll-rebuild`; `#L214-L217`, `ll-upgrade`) or its config changes. On that pass
  every card is connected and answers with its state. So a dashboard whose community-card scripts all load before the
  view keeps the first-pass layout. One whose scripts arrive later gets the second one, and adding any custom card
  anywhere can move unrelated HA cards.

Not the owner: **stack-in-card** 0.2.0 sizes itself as the vertical stack it wraps (`src/stack-in-card.ts#L187-L193`)
and passes `hass` to that stack synchronously (`#L27-L32`), so its 3-then-4 is HA's stack's gap. **Mushroom**'s light
card sizes by what the light supports (`src/cards/light-card/light-card.ts#L99-L124`,
`src/utils/base-card.ts#L67-L85`), reading `this.hass` synchronously (`base-card.ts#L44-L49`). That's a legitimate
input, and HA's own alarm panel does the same. Mushroom answers correctly as soon as it has `hass`.

The 500 ms timeout in `compute-card-size.ts#L10-L12` isn't a separate risk. A size that misses it weighs 1 on that
pass and is put right only by the same accidental re-layout, so the same fix covers it. It also never showed up in our
emulator runs (#1386). Open PR #56096 ("Fix masonry columns changing width while cards load") reworks how this loop
asks for sizes, but says "the final layout is unchanged", so it doesn't address this.

- Status: **reproduced** 2026-12-01 in HA's frontend `20261125.1`, served by the parity harness's fake HA, in headless
  Chromium (`tools/vitro-parity/layout-probe.mjs` on a throwaway masonry view; RAM only). First answer, then the
  answer once drawn:

  | Card in the masonry view | First pass | Once drawn |
  |---|---|---|
  | `alarm-panel` (no code), directly in the view | 10 | 4 |
  | `vertical-stack` holding that `alarm-panel` | 10 | 4 |
  | `vertical-stack` holding a Mushroom light with brightness | 1 | 2 |
  | `custom:stack-in-card` holding the same Mushroom light | 1 | 2 |

  The Lit half was also checked alone (Chrome, a 30-line page): a Lit stack that forwards `hass` in `update()` reports
  its children's sizes without state (2) until it's connected, then with it (4). With every script loaded first, the
  corpus's `layout.json` has the same Mushroom light at 2 on its own and r-wall-panel's stack-in-card at 3 (1 + 1 + 1).
  The column flip itself was seen on the emulator (#1386). The late-script repro below wasn't run as a whole.
- Vitro models HA's first pass on purpose (`HaCardSize`'s `nested`, `layout.json`). #1386 asks whether to follow the
  settled layout instead, which is what HA shows after any later rebuild.
- Reported: none found. Closest is #16262, "getCardSize isn't called on custom cards in vertical stack on initial
  load" (closed 2024-04-12). It had the same symptom ("the masonry layout to be wrong until something triggers
  re-layout") and was fixed for one cause by #19861, "Rebuild stack card when a child card rebuilds". Searches, all in
  home-assistant/frontend: "masonry getCardSize", "masonry reload", "masonry order", "masonry jump", "masonry random",
  "getCardSize hass", "getCardSize stack", "stack getCardSize", "card-updated masonry", "columns jump", and longer
  phrasings (which GitHub's search returns nothing for). Nothing in piitaya/lovelace-mushroom or
  custom-cards/stack-in-card ("masonry", "getCardSize", "card size", "column").
- Draft (home-assistant/frontend, bug report):

  **Masonry view: cards change columns after the dashboard loads, because the first layout uses sizes taken before cards have their state**

  **The problem.** On a masonry dashboard, cards first land in one set of columns and can move to others later, once
  any custom card's script finishes loading, or on any other `card-updated`. The masonry view asks every card for
  `getCardSize()` before the card is on the page. At that point some cards don't have their state yet. A card inside a
  vertical stack, horizontal stack or grid card has no `hass`, because `HuiStackCard` passes `hass` to its children
  only in `update()`, which Lit doesn't run until the stack is connected; `hui-card` forwards it synchronously. The
  alarm panel card has no entity state either, since it reads it from context, and answers a placeholder 10 ("Sized
  before the first update"). The view places the cards with those answers and never asks again, unless something
  unrelated fires `card-updated` (a custom card defined late, a config change). On that pass every card is connected
  and answers its real size (the alarm panel without a numeric code 4, a Mushroom light with controls 2 instead of 1),
  and the cards move. Whether that second pass happens depends on when custom card resources finish loading, so the
  same dashboard can show either layout, and adding a custom card anywhere changes where unrelated core cards go. This
  is the symptom of #16262, which #19861 fixed for child cards that rebuild, from a cause that fix doesn't cover.

  **Expected behavior.** The same dashboard always ends in the same layout, the one the cards' settled sizes give. For
  example: `HuiStackCard` forwards `hass` to its children synchronously, as `hui-card` does, and the masonry view
  re-asks the sizes once its cards are on the page (and places the cards again if any answer changed), instead of
  relying on an unrelated `card-updated`.

  **Version.** Frontend 20261125.1 (2026.12.0b2) and dev at ae75b0fbb. The code involved is unchanged between them.
  The alarm panel's placeholder size is in 2026.11 too.

  **Example YAML.** A masonry view, with an alarm panel whose entity has no numeric code (here `alarm_control_panel.house`),
  and one custom card defined three seconds late, standing in for any HACS card that loads after the view:
  ```js
  // /local/late-card.js, added as a dashboard resource (JavaScript module)
  setTimeout(() => customElements.define("late-card", class extends HTMLElement {
    setConfig() {} set hass(_) {} getCardSize() { return 1; }
  }), 3000);
  ```
  ```yaml
  views:
    - title: Home
      type: masonry
      cards:
        - type: alarm-panel
          entity: alarm_control_panel.house
        - type: entities
          title: A
          entities: [light.kitchen_ceiling]
        - type: entities
          title: B
          entities: [light.kitchen_counter]
        - type: custom:late-card
  ```
  On load, the alarm panel weighs 10, so A and B go to the second column. Three seconds later the late card's
  `ll-rebuild` rebuilds the view, the alarm panel weighs 4, and A moves under it into the first column. Without the
  late card, the first layout stays until something else rebuilds the view. A `vertical-stack` around any card that
  sizes by its state (Mushroom's light card with `show_brightness_control: true`) moves the same way.

#### H40 A nested conditional row leaves a 16 px gap

- Source: `panels/lovelace/cards/hui-entities-card.ts#L94-L107, #L360-L374` and
  `panels/lovelace/special-rows/hui-conditional-row.ts#L30-L37`:
  `ev.detail?.row?.parentElement!.style.setProperty("display", "none")`. For the inner row of a nested pair,
  `parentElement` is the outer `hui-conditional-row`, so its wrapper `<div>` in `#states` stays a zero-height flex item
  and still takes the 8 px gap. (In passing: `disconnectedCallback` removes a different function than
  `connectedCallback` adds, so the listener stacks up on every reconnect. That's harmless, since the handler is
  idempotent.)
- Status: verified-in-source, present on dev. Vitro copies it on purpose (`CoreCards.kt`, parity case
  `entities-nested-conditional`), with a comment so nobody "fixes" it.
- Reported: #26355 (merged) fixed the single-level case; #7292 and #54949 are related and closed. Nothing on nesting.
- Draft: **Entities card: a hidden nested conditional row still leaves a gap.** #26355 made the entities card hide a
  conditional row's wrapper `<div>` so a hidden row leaves no gap. For a conditional row nested in another, the
  `row-visibility-changed` handler hides `row.parentElement`, which is the outer `hui-conditional-row`, not the
  wrapper; the wrapper stays in the `#states` flex column at zero height and still takes the row gap, so its neighbors
  sit 16 px apart instead of 8. Expected: no extra gap; the handler should hide the row's `#states > div` ancestor.
  ```yaml
  type: entities
  entities:
    - light.kitchen_ceiling
    - type: conditional
      conditions: [{ entity: input_boolean.guest_mode, state: "on" }]
      row:
        type: conditional
        conditions: [{ entity: binary_sensor.front_door, state: "on" }]
        row: { entity: lock.front_door }
    - light.kitchen_counter
  # guest_mode on, front_door off
  ```

#### H44 Media control card never measures when its player appears after the first render (fixed upstream: home-assistant/frontend#56742, ships in HA 2027.1)

- Source: `panels/lovelace/cards/hui-media-control-card.ts#L183-L189` (no state: renders `hui-warning`, no `ha-card`),
  `#L422-L425` (`firstUpdated` attaches the observer and measures), `#L520-L543`:
  ```ts
  const card = this.shadowRoot!.querySelector("ha-card");
  // If we show an error or warning there is no ha-card
  if (!card) { return; }
  this._resizeObserver.observe(card);
  ```
  `updated` (`#L466-L486`) applies themes only, so `_cardHeight` stays 0 and `_narrow`/`_veryNarrow` stay false until
  `setConfig` or a reconnect.
- Status: verified-in-source, present on dev; not run in a browser here. Vitro draws the real size. Both parity
  captures work around it by re-attaching the card once (`MEDIA_MEASURE_JS`, `mediaPending`; #1289, #1367).
- Reported: none found ("media control card artwork missing", "media control card after restart", "media control card
  ResizeObserver"). Same family as #56260.
- Draft: **Media control card: no artwork and the wide layout when the player appears after the first render.** If
  the card's `media_player` doesn't exist yet when the card first renders (a Cast or Sonos player loading a few seconds
  after HA restarts), the card renders `hui-warning` instead of `ha-card`. `firstUpdated` then finds no `ha-card`, so
  `_attachObserver` observes nothing and `_measureCard` measures nothing. When the entity appears, nothing measures
  again: `_cardHeight` stays 0, so the artwork is 0 px wide, and `_narrow`/`_veryNarrow` stay false, so a narrow card
  keeps the wide layout. Leaving and re-entering the view fixes it. Expected: the card measures and observes `ha-card`
  once it exists (attach the observer in `updated()` when `ha-card` first appears). Repro: the card below, then restart
  HA with the dashboard open.
  ```yaml
  type: media-control
  entity: media_player.living_room_speaker
  ```

#### H46 Numbers keep the previous language's format: the formatter cache (fixed upstream: home-assistant/frontend#56342, ships in HA 2027.1)

- Source: `common/number/format_number.ts#L44-L57` (#52583, 2026-06):
  ```ts
  const numberFormatCache = new Map<string, Intl.NumberFormat>();
  const key = JSON.stringify([locale, options]);
  let formatter = numberFormatCache.get(key);
  if (!formatter) { formatter = new Intl.NumberFormat(locale, options); numberFormatCache.set(key, formatter); }
  ```
  It's never cleared. `_selectLanguage` (`state/translations-mixin.ts#L263-L281`) sets `hass.locale.language` at once.
  The new language's polyfill data arrives later, in `computeLocalize` (`common/translations/localize.ts#L98`,
  `await polyfillLocaleData(language)`). A number formatted in between gets a formatter that resolves to the startup
  language, and keeps it for the life of the page. The polyfill itself is now installed in every browser (F01) through
  `resources/polyfills/intl-polyfill.ts#L72-L74`.
- Status: reproduced in Node 24 with HA's cache logic and formatjs 10.1.2 (a cached German formatter prints `1,234.5`
  after the German data loads). Browser steps untested. The device harness works around it by starting GeckoView's
  page in the profile's language (`gw_lang`, #1352) and waiting on `formatsPending` (#1330). Vitro formats from the
  profile and doesn't have the problem.
- Reported: #56117 (open, 2026-11-24) covers the forced polyfill and the ignored number format, not the cache.
- Draft (a comment on #56117 or a follow-up): **formatNumber keeps formatters built before the polyfill's locale data
  arrived.** `getNumberFormatter` caches `Intl.NumberFormat` instances by `[locale, options]` forever. With the formatjs
  polyfill installed (in every browser now, see #56117), a formatter created for a language whose data hasn't been
  fetched resolves to the startup language and stays cached after the data arrives. `_selectLanguage` switches
  `hass.locale.language` before `computeLocalize` awaits `polyfillLocaleData(language)`, so every number formatted in
  that window keeps the old separators until the page reloads. Expected: such formatters aren't reused; clear
  `numberFormatCache` when `polyfillLocaleData` adds data, or key it on `Intl.NumberFormat.supportedLocalesOf(locale)`.
  Repro: browser and profile in English, number format "Use language setting"; switch the profile language to Deutsch.
  A sensor at `1234.5` rendered before the German data arrives keeps showing `1,234.5` until reload.

#### H49 Alert card for a removed entity leaves an empty grid cell (fixed upstream: home-assistant/frontend#56743, ships in HA 2027.1)

- Source: `panels/lovelace/cards/hui-alert-card.ts#L110-L118`: `if (!stateObj) { return nothing; }`. It neither sets
  `hidden` (how `hui-markdown-card.ts#L236` and others collapse their slot; `hui-card.ts#L258-L261`) nor renders
  `createEntityNotFoundWarning` like every other entity card. The card is new (#53758, 2026-08).
- Status: verified-in-source, present. Vitro copies it (#1355).
- Reported: none found ("alert card entity not found", "alert card missing entity").
- Draft: **Alert card: a missing entity leaves an empty slot with no warning.** If an alert card's entity is removed or
  renamed, `render()` returns `nothing`. Other entity cards show the "Entity not found" warning, and cards meant to
  disappear set `hidden` so the view collapses the slot; the alert card does neither, so the dashboard shows an empty
  grid cell with no clue why. Expected: `hui-warning` with the entity-not-found message, as the tile card does, or
  `hidden` so the slot collapses.
  ```yaml
  type: alert
  entity: binary_sensor.removed_smoke_detector
  ```

#### H50 A vertical alert card doesn't fill its two-row cell (fixed upstream: home-assistant/frontend#56750, ships in HA 2027.1)

- Source: `panels/lovelace/cards/hui-alert-card.ts#L100-L107` (`rows: vertical ? 2 : 1`), `#L140-L150, #L204-L214`:
  `:host { display: block }` with no height, so `ha-card { height: 100% }` resolves to auto. The tile card avoids this
  by passing `fixedInfoHeight` to `ha-tile-container`; the alert card doesn't.
- Status: verified-in-source; the shortfall (about 103 of 120 px) is Vitro's measurement. Vitro copies it (#1101).
- Reported: none found ("alert card vertical height").
- Draft: **Alert card: `vertical: true` doesn't fill its grid cell.** In a sections view, a vertical alert card asks for
  2 rows but is shorter than them: its `:host` has no height, so `ha-card { height: 100% }` resolves to auto, and unlike
  the tile card it doesn't pass `fixedInfoHeight` to `ha-tile-container`. Next to a vertical tile it's visibly short.
  Expected: the card fills its cell, via `:host { height: 100% }` or `fixedInfoHeight`.
  ```yaml
  type: grid
  cards:
    - type: alert
      entity: binary_sensor.kitchen_smoke
      vertical: true
    - type: tile
      entity: binary_sensor.kitchen_smoke
      vertical: true
  ```

#### H58 Duration sensors show one minute too few for some values (fixed upstream: home-assistant/frontend#56343, ships in HA 2027.1)

- Source: `common/datetime/format_duration.ts#L233-L250`:
  `const hours = Math.floor(value); const minutes = Math.floor((value - hours) * 60);` (and the same for minutes and
  seconds). `(1.15 - 1) * 60` is `8.999999999999995`.
- Status: reproduced in Node (1.15 h → 8 min, 4.35 h → 20, 2.05 min → 2 s; `Math.round` gives 9, 21, 3). The
  "0h 15m" and "90m" display that Vitro's island copies (`vitroFormatDuration`) is intended (b); the floor is the bug.
- Reported: none found ("duration format wrong minutes", "duration rounding hours minutes", "formatDuration").
- Draft: **Duration sensors show one minute (or second) too few for some values.** `formatDuration` splits a value with
  `Math.floor((value - Math.floor(value)) * 60)`. Binary floating point puts many fractions just under a whole number,
  so 1.15 h shows "1h 8m" instead of "1h 9m", 4.35 h shows "4h 20m" instead of "4h 21m", and 2.05 min shows "2m 2s"
  instead of "2m 3s". Expected: round the sub-unit (or add a small epsilon before flooring).
  ```yaml
  # configuration.yaml
  template:
    - sensor:
        - name: Dishwasher runtime
          unique_id: dishwasher_runtime_demo
          unit_of_measurement: h
          device_class: duration
          state: "1.15"
  # dashboard
  type: entities
  entities: [sensor.dishwasher_runtime]
  ```

#### H69 The Activity panel shows an empty square, or a warning, where an integration's picture belongs

- Source: `panels/logbook/logbook-entry-templates.ts#L92-L112, #L133-L138` (`brandImage`, `renderLogbookGlyph`) hands the
  picture to `state-badge` as `overrideImage`; `components/entity/state-badge.ts#L167-L211` applies it only inside
  `if (stateObj)`, and a row without an entity has none.
- Status: reproduced on the page (Chromium, frontend 20261125.5, 2026-12-23) with rows that have no icon and no entity. A
  loaded integration's row has an empty square; one that isn't loaded has `state-badge`'s warning triangle, as it gets neither
  an icon nor a picture. 20261028.8 and 20260930.5 have the same lines, and so has `dev` on 2026-12-23.
- Reported: none found ("logbook integration icon missing", "activity integration picture empty", "state-badge
  overrideImage", "logbook warning icon integration").
- Vitro: draws the domain's icon in both cases, on purpose (#3730). No parity case has such a row; one that gets it names this
  difference in its own title and mask.
- Draft: **Activity shows an empty square instead of the integration's icon.** Entries an integration writes without an icon or
  an entity (for example `logbook.log` with only a `domain`) should show the integration's brand picture on the timeline. The
  square stays empty, and for a domain that isn't loaded it shows a warning. `state-badge` ignores `overrideImage` when it has
  no `stateObj`. Expected: the picture is applied without a state object too, and a domain that isn't loaded gets a neutral icon.
  ```yaml
  # Developer tools > Actions, then open Activity on a wide screen
  action: logbook.log
  data:
    name: MQTT
    message: reconnected
    domain: mqtt
  ```

#### H70 Tile forecast features reverse their day and hour labels in right-to-left while keeping the bars and line left-to-right

- Source: `panels/lovelace/card-features/common/graph-labels.ts#L35, #L57, #L72, #L104-L122` lays out `.day-labels` and
  `.hour-labels` with `display: flex` and `.hour-slot-labels` with `display: grid` (`grid-column: i + 1`), so under
  `dir="rtl"` day 0 (today) and the earliest hour sit on the right. Meanwhile
  `panels/lovelace/card-features/hui-temperature-forecast-card-feature.ts#L365-L384` (daily/twice-daily `<rect>` bars and
  hourly `<path>` line/area) and `hui-precipitation-forecast-card-feature.ts#L348-L379, #L435-L461` (daily/twice-daily and
  hourly `<path>`/`<circle>` marks) compute `<svg>` coordinates strictly left-to-right (`x = 0` on the left). Every bar and
  hourly point therefore sits above the mirrored (wrong) day or hour.
- Status: reproduced on the page (GeckoView, frontend 20261125.5, 2026-12-23) in Hebrew (`he`) on daily
  `temperature-forecast` and `precipitation-forecast`, and verified in source for hourly charts across `20260930.0`,
  `20261028.1`, `20261125.5`, and `dev` (2026-12-23).
- Reported: none found ("temperature-forecast rtl", "precipitation-forecast rtl", "graph-labels rtl", "forecast rtl").
- Vitro: mirrors the bars and the hourly temperature line horizontally in right-to-left so each bar and point sits above its
  own label, on purpose (#4078, `docs/vitro-differences.md`). The Hebrew parity case (`rtl-he-tile-forecast-features.json`)
  uses symmetric daily and hourly forecasts so every pixel still compares cleanly against GeckoView while Robolectric tests
  verify the mirroring on asymmetric forecasts.
- Draft: **Temperature and precipitation forecast tile features pair bars and hourly lines with the wrong day/hour in RTL languages.**
  In a right-to-left profile language such as Hebrew (`he`), `common/graph-labels.ts` renders `.day-labels` (`display: flex`),
  `.hour-labels` (`display: flex`), and `.hour-slot-labels` (`display: grid`) from right to left (today / earliest hour on the
  right), while the `<svg>` bars in `hui-temperature-forecast-card-feature.ts` and `hui-precipitation-forecast-card-feature.ts`
  and the hourly temperature line plot left to right. Today's label on the right sits under the last day's bar, and every day
  and hour is reversed relative to its data. Expected: flip the SVG plot horizontally in RTL (or keep the chart and labels in
  the same direction) so each bar and point aligns with its label.
  ```yaml
  # User profile language: עברית (Hebrew)
  type: tile
  entity: weather.forecast_home
  features:
    - type: temperature-forecast
    - type: precipitation-forecast
    - type: temperature-forecast
      forecast_type: hourly
    - type: precipitation-forecast
      forecast_type: hourly
  ```

### HA frontend: class (a), already reported or fixed

| ID | What | Source and fix | Vitro |
|---|---|---|---|
| H41 | `hui-button-row` keeps its first render after its entity appears or changes (`hass` wasn't reactive, pin `special-rows/hui-button-row.ts#L32`) | Fixed on dev by #56266 (91a941475, 2026-11-30): `@property({ attribute: false }) public hass`. Not in 20261125.2 | Copies the pin's behavior (`SpecialRows.kt:166`) |
| H43 | Thermostat/humidifier dial sized while the card was the warning, overflows once the entity appears | Fixed on dev by #56260 (c196356d0, 2026-11-30): a `ResizeController` on `.container` | Doesn't copy it (`open.json`, #1074) |
| H56 | `getWeatherExtrema` treated a 0 °C high or low as missing | Fixed by #55687 (502dcdc1a, 2026-11-15), in 20261125.1 and backported to 20261028.7 | Follows the fix on every supported release: the 2026.11 pin is 20261028.8 (#2949), so there's no gate |
| H57 | 2026.11: cover Open disabled without a position (#55614), timeline swallowing a short state (#56131), no Stop on a paused STOP-only player (#54794), fan speed buttons overflowing (#55266), gauge fallback level (#55575; only the no-severity fallback changed, the wording in Vitro's test is unconfirmed), raw group attributes (#56051), timeline colors ignoring the theme (#55930), step lines dropping a held value (#56073) | All in 20261125.1 | Copies per release (`Ha202612Test`, `keepRuns`) |
| H62 | `ha-camera-stream._streams` fell back to MJPEG when HLS played and WebRTC failed, under a "both streams failed" comment | Fixed by #55861 (b1164739c): `data/camera-streams.ts#L64-L70` now keeps HLS | Never copied it (`CameraStreamChoice.kt`) |

### HA frontend and core: class (b)

| ID | What a user sees | Source (dev) | Why it's (b) |
|---|---|---|---|
| H04 | A long entities title ends right against the header toggle | `hui-entities-card.ts#L277-L288` (`.card-header` space-between, no gap) | The title truncates correctly; only spacing is missing |
| H07 | Weather card: fifth day cut at about 305 px; below 180 px "Partly cloudy" spills | `hui-weather-forecast-card.ts#L865-L880, #L1052-L1080` | The cut row is the intended drag-scroll with fade masks (#51580); the spills need under 180 px. #24443 (closed) is older |
| H09 | Alarm panel: chip and 224 px keypad spill in narrow cards; `name: ""` moves the chip to the start | `hui-alarm-panel-card.ts#L429-L435, #L472-L489` | Fixed natural keypad width; plain `space-between` |
| H10 | Plant status readings run into the padding; "µS/cm" wraps | `hui-plant-status-card.ts#L275-L279` | Legacy card, narrow widths only |
| H12 | A large date card wraps and clips its second line | `hui-date-card.ts#L89-L96, #L285-L294` | Default size fixed on dev by #56267 (2026-11-30); a smaller slot is the user's choice |
| H13 | More Info select row: the 40 px badge shrinks | `state-summary/state-card-select.ts#L65-L73` | No background there, barely visible |
| H14 | Markdown `nowrap` table cells overflow a narrow card, which scrolls | `hui-markdown-card.ts#L349-L352`, `components/ha-markdown.ts#L185-L187` | The author's `nowrap`; scrolling is reasonable |
| H15 | Select-menu value and alarm keypad digits read dimmer (225 → 194) under a positioned `::before` fill | `components/ha-control-select-menu.ts#L254-L266`, `ha-control-button.ts#L79-L93` | CSS paint order in every engine, so the design was tuned with it; a `z-index: -1` would fix it |
| H16 | The error card's 12% wash tints its title and icon | `hui-error-card.ts#L94-L104` (`ha-card::after`) | The wash is the design |
| H18 | Code keypad's Clear has `grid-column-start: 0`, which is invalid | `dialogs/enter-code/dialog-enter-code.ts#L251-L254` | Auto-placement puts Clear in the intended cell; dead CSS only |
| H20 | `hide_state` tile keeps a 2 px gap under the name | `hui-tile-card.ts#L273-L282, #L348-L352` | Lit's `nothing` is truthy, but `ha-tile-info` renders the slot either way |
| H21 | `title: ""` / `name: ""` still reserve gaps or padding (clock, date, button, thermostat, plant) | `hui-clock-card.ts#L113-L116`, `hui-date-card.ts#L224-L225`, `hui-button-card.ts#L244`, `hui-thermostat-card.ts#L143, #L226-L232` | Unusual configs, a few pixels |
| H24 | Finished-timer pulse flips to red twice instead of fading (unregistered `--tile-icon-color`) | `hui-tile-card.ts#L417-L425` | Two flashes still read as "done" |
| H25 | An unavailable tile keeps its tinted icon and tap action | `hui-tile-card.ts#L326`, `tile/tile-card-helpers.ts#L33-L37` | Config-driven by design; the action fails harmlessly |
| H26 | A broken `entity_picture` leaves an empty rounded box | `components/tile/ha-tile-icon.ts#L45-L47` (no `@error`) | Polish |
| H29 | `type: section` shows a "Configuration error" card | `create-element/create-card-element.ts#L20-L34` (`section` always loaded, no `hui-section-card`; since d95bf64ed, #19846) | Not a documented card type; a one-line cleanup at most |
| H31 | Markdown `hr` draws in the text color when `--divider-color` is unset | `components/ha-markdown.ts#L130-L134` | HA's themes always set it |
| H32 | Clock `.time-wrapper` ignores card-mod padding | `hui-clock-card.ts#L148-L163` | card-mod only |
| H33 | Text and call-service rows without an icon keep a 16 px icon box | `special-rows/hui-text-row.ts#L24, #L35-L38`, `hui-button-row.ts#L73-L74, #L100-L103` | Keeps alignment with rows that have icons |
| H35 | Gauge value a few percent smaller (whitespace counted in `getBBox`) | `components/ha-gauge.ts#L213-L232, #L247-L261` | Borderline (c): engines treat SVG whitespace differently |
| H36 | `stat_types: ""` stays on "Loading statistics…"; `stat_types: []` draws an empty chart | `hui-statistics-graph-card.ts#L187-L193` | Invalid configs the editor never writes |
| H37 | `show_name: "false"` (quoted) shows the name | `hui-button-card.ts#L172-L173, #L243` | YAML `false` is a boolean; quoting it is a user error |
| H38 | A hidden conditional card still weighs in masonry | `hui-conditional-card.ts#L35-L37`, `hui-card.ts#L79-L85` | Its card's size stands in for a card that's hidden; minor on the legacy view. Cards sized before their state are H38b. #5315 (closed) is older |
| H39 | "Fridge Fridge temperature": a user-set name that repeats its device | `common/entity/compute_entity_name_display.ts#L161-L167`; core `helpers/entity_registry.py#L252-L259` | The 2026 naming model working as designed |
| H42 | Logbook dots keep their first colors; no dot for an entity HA lacks | `panels/logbook/logbook-entry-model.ts#L159-L167, #L482-L495`, `ha-logbook-renderer.ts#L76-L92` | Deliberately doesn't re-render rows on every state change |
| H47 | Line heights depend on the device's Roboto (`local()` first) | `resources/roboto.ts#L3-L14` | Deliberate: no download when the font exists |
| H48 | More Info opens in the user's theme on a themed view | `panels/lovelace/views/hui-view-container.ts#L71-L75` | A view theme is scoped to the view; dialogs are app-level |
| H51 | `name: ""` refused on call-service/text rows but `name: []` accepted; a weblink's `""` hides the URL | `special-rows/hui-call-service-row.ts#L14-L16`, `hui-text-row.ts#L11-L12`, `hui-weblink-row.ts#L26-L30` | Edge configs, consistent with JS truthiness |
| H52 | `title: ""` keeps an entities header with the toggle | `hui-entities-card.ts#L37` | A known way to get a toggle without a title |
| H53 | A statistic card for a nameless, device-less entity shows an empty label | `data/recorder.ts#L414-L426` | Rare registry state |
| H54 | Icon-only chips in a buttons row keep an 8 px icon-label gap | `components/chips/ha-chip-base.ts#L215-L220, #L384` | 8 px asymmetry |
| H55 | A theme's `state-active-color` doesn't reach switch, fan, cover, climate, binary_sensor | `common/entity/state_color.ts#L92-L96`, `resources/theme/color/color.globals.ts#L175-L232` | Documented per-domain variables |
| H59 | A shopping-list card with no to-do list draws nothing | `hui-shopping-list-card.ts#L7-L31`, `hui-todo-list-card.ts#L423-L428, #L457-L460` | Legacy card with nothing to show |
| H60 | A failed statistics fetch shows "Loading statistics…" for an hour | `hui-statistics-graph-card.ts#L475-L477, #L368` | Rare failure, low impact |
| H61 | Range edits send both setpoints (last writer wins between two panels) | `state-control/climate/ha-state-control-climate-temperature.ts#L186-L201` | `climate.set_temperature` takes both ends together |
| H63 | No stream at all when `camera/capabilities` fails | `components/ha-camera-stream.ts#L442-L459` | Its failure cases (camera off, not loaded) break MJPEG too. Vitro plays MJPEG and asks again (`LiveCameraFeed.kt`) |
| H64 | `condition: screen` with `media_query: ""` hides the card | `panels/lovelace/common/validate-condition.ts#L292-L296, #L602-L604` | An unfinished condition |
| H65 | The calendar's month grid opens scrolled to today's week | `panels/calendar/ha-full-calendar.ts#L104, #L459-L461` (FullCalendar 7.1.5) | Reasonable default |
| H66 | Small thermostat dials reach 16 px into the bottom padding | `state-control/state-control-circular-slider-style.ts#L112-L114, #L128-L130` | Deliberate, to tighten small dials |
| H67 | Core `history/stream`: the first message can miss a change the recorder hasn't committed | core `components/history/websocket_api.py#L552-L614` | A catch-up message follows; Vitro's mini-graph path reads `history_during_period` instead |
| H68 | Core `lovelace/config` answers a non-admin for a `require_admin` dashboard | core `components/lovelace/websocket.py#L130-L146` | HA's security policy: "Home Assistant assumes every user is trusted and does not enforce user privileges" |

One HA item is a browser detail (c): **H22**, `components/tile/ha-tile-container.ts#L107-L121`
(`margin: calc(-1 * var(--ha-card-border-width, 1px))`). The CSS is right; the content lands half a device pixel off
only because Gecko floors the drawn border (G03). Mushroom's M02 is the same.

### Mushroom (piitaya/lovelace-mushroom, pin v5.3.0, main `30c747d`)

#### M01 An empty template card draws a 2 px line in the grid gap

- Source: [`src/cards/template-card/template-card.ts#L294-L334`](https://github.com/piitaya/lovelace-mushroom/blob/v5.3.0/src/cards/template-card/template-card.ts#L294-L334)
  ```ts
  let rows = 0;
  const hasContent = Boolean(this._config?.icon || this._config?.picture || this._config?.primary || this._config?.secondary);
  rows = hasContent ? 1 : 0;
  ```
  HA's `hui-grid-section.ts#L122-L126, #L256, #L264-L270` turns `rows: 0` into `grid-row: span 0` (invalid, so one auto
  row) and a fit-rows height of `0 × (56 + 8) − 8`, clamped to 0. The row collapses to 0 px, and the card's two borders
  draw over the gap. `computeCardGridSize` clamps only to the card's own `min_rows`. Mushroom #1925 (2026-07-31)
  removed `min_rows` and restored `rows = 0` on purpose, so a features-only card gets exactly its feature rows.
- Status: verified-in-source on v5.3.0 and main. Vitro copies it (`HaGridLayout.kt`, one 0 px row, card measured at
  its borders).
- Owner: Mushroom. HA's own cards all start at one row, and clamping `rows < 1` in HA would also change Bubble's
  intended fractional sizes (B01).
- Reported: none found ("template card empty", "spacer", "rows 0 grid", "template card border").
- Draft: **[Bug]: Empty template card asks for 0 grid rows and leaves a border line in sections views.** A template card
  with no `icon`, `picture`, `primary`, `secondary` or `features` returns `{ columns: 6, rows: 0 }` from
  `getGridOptions()` but still renders a bordered `ha-card`. In a sections view, `grid-row: span 0` is invalid, so the
  cell takes one auto row, and its fit-rows height `0 × (56 + 8) − 8` clamps to 0: the row collapses between two 8 px
  gaps and the card's top and bottom borders show as a 2 px line in the gap. Empty template cards are a common spacer,
  so the line shows on real dashboards. Expected: an empty template card takes one row, as 5.2.x did with `min_rows`,
  or draws no frame when it has nothing to show. The features-only sizing can stay.
  ```yaml
  type: sections
  sections:
    - type: grid
      cards:
        - type: tile
          entity: light.bedroom_strip
        - type: custom:mushroom-template-card
        - type: tile
          entity: light.kitchen_counter
  ```

#### M07 Weather pictures: snow drawn as rain, no rain for "lightning-rainy"

- Source: [`src/utils/weather.ts#L18, #L153-L170`](https://github.com/piitaya/lovelace-mushroom/blob/v5.3.0/src/utils/weather.ts#L153-L170):
  `rainStates` lacks `"lightning-rainy"`, the three snowflake paths use `class="rain"`, and the style block has no
  `.snow` rule. HA's `data/weather.ts#L186-L191, #L428-L433, #L546-L558` has `lightning-rainy` in `rainStates`,
  `class="snow"` and `.snow { fill: var(--weather-icon-snow-color, #f9f9f9); stroke: … }`, and has since at least
  2023.
- Status: verified-in-source on v5.3.0 and main. Vitro draws Mushroom's version for Mushroom cards (`HaWeatherSvg.kt`).
- Reported: none found ("weather icon snow", "lightning-rainy", "weather svg").
- Draft: **[Bug]: Weather pictures draw snow as rain drops and no rain for "lightning-rainy".** `src/utils/weather.ts`
  is a copy of Home Assistant's `getWeatherStateSVG` that has drifted. The three snowflake paths use `class="rain"`, so
  snow is filled in the rain color, and there's no `.snow` style, so `--weather-icon-snow-color` and
  `--weather-icon-snow-stroke-color` do nothing. `rainStates` also lacks `"lightning-rainy"`, so a thunderstorm with
  rain draws the bolt without drops. Home Assistant's copy uses `class="snow"` (white fill, grey stroke) and lists
  `lightning-rainy`. Expected: the weather chip and the template card's `weather-*` icons match HA's weather cards.
  ```yaml
  type: custom:mushroom-chips-card
  chips:
    - type: weather
      entity: weather.backyard   # state "snowy", then "lightning-rainy"
  ```

#### M15 Select card without `options` (filed)

The select card threw on a state without `options` and kept its last label. Filed as
[piitaya/lovelace-mushroom#1973](https://github.com/piitaya/lovelace-mushroom/issues/1973), fixed on main by #1974
(`getOptions` returns `options ?? []`, 2026-12-01), not released yet. Real HA keeps `options` while an entity is
unavailable, so only restored registry states hit it. Our harness first met it through its own missing attributes
(D02).

#### Mushroom class (b) and (c)

| ID | What a user sees | Source (main `30c747d`) | Why |
|---|---|---|---|
| M02 (c) | Content a device pixel past the card edge in Gecko at 1.5× | `src/shared/card.ts#L32-L37`, `template-card.ts#L645, #L649` | Same as H22: right CSS, Gecko floors the border |
| M03 | Card-mod padding pushes the 56 px template content out of the card | `template-card.ts#L664-L673` | Card-mod is unsupported by Mushroom's policy |
| M04 | Heat/cool climate inputs slice their −/+ at about 150 px | `src/shared/button-group.ts#L49-L56`, `src/shared/input-number.ts#L157-L171, #L204-L210` | Two three-part steppers can't fit; clipping is a defensible degradation. Vitro copies it (`MushroomInputNumberLayout`) |
| M05 | Number slider filled edge to edge without `min`/`max` (NaN) | `src/shared/slider.ts#L49-L61, #L192` | Real HA keeps `min`/`max` while unavailable; only a harness state lacked them |
| M06 | Cover card keeps HA ≤ 2026.11 cover rules (Open disabled without a position, sideways door/gate arrows) | `src/ha/data/cover.ts#L16-L21`, `src/utils/icons/cover-icon.ts#L3-L24` | A sync lag behind HA #55614 (2026-11-16, still beta). Worth a sync issue once 2026.12 is stable |
| M08 | Entity chip icon not colored by state without `icon_color` | `chips/entity-chip.ts#L126-L150` | Documented option, long-standing look |
| M09 | Controls stay live while the state is `unknown` | `src/ha/data/entity.ts#L43-L45` | Matches HA's own controls |
| M10 | Unavailable weather chip: empty 17 × 17 box; missing temperature reads "Unknown" | `chips/weather-chip.ts#L67-L82` | Cosmetic; "Unknown" is HA's formatter |
| M11 | Fan card reserves a controls row for a fan without speeds | `fan-card/fan-card.ts#L83-L89` | The user asked for the controls; stable layout |
| M12 | A chip's own `visibility` and `card_mod` do nothing | `chips-card/chips-card.ts#L100-L112` | Undocumented keys. #1623 (closed as completed in 2025) asked for it, but it isn't in the source |
| M13 | A bare icon name (no `mdi:`) draws nothing | `src/utils/icons/weather-icon.ts#L20-L29`, HA `components/ha-icon.ts#L92-L98` | HA's icon contract |
| M14 | A card without `entity` is an empty one-row slot | `entity-card/entity-card.ts#L65-L68` | Intended for the editor |

### Bubble Card (Clooos/Bubble-Card, v3.4.3 = main `2c3b43d`): all class (b)

| ID | What a user sees | Source | Why |
|---|---|---|---|
| B01 | Separator in a 43.2 px slot, horizontal stack in 75.2 px, each spanning one row | `src/index.js#L563-L575` (`rows = 1.3`, `0.8`) | Deliberate compact sizes; `span 0.8` falls back to one row in every engine |
| B02 | A large button with `rows` under 1 clips its icon | `src/components/base-card/styles.css#L305-L308` | Literally what the user asked for |
| B03 | A button for a missing entity shows an empty icon circle | `src/tools/icon.js#L317-L346` | Bubble's choice: no error card |
| B04 | Layout (large or normal) picked by finding HA's views in the DOM | `src/tools/utils.js#L1042-L1078` | Deliberate heuristic. `card.layout = "grid"` (set by `hui-grid-section.ts#L109`) would be a cleaner signal. Vitro writes the layout into the island's config |
| B05 | Buttons use HA's secondary background (`--background-color-2` is never set) | `src/components/base-card/styles.css#L85` | An intended fallback chain |
| B06 | "31 seconds ago" at 30 s | `src/tools/utils.js#L590-L607` (`value = age + 1`) | One second; the `+ 1` avoids "now". #1228 (closed) fixed the other units |

### Other community cards

#### X01 auto-entities: `!=` matches every entity

- Source: [`src/match.ts#L49-L80`](https://github.com/thomasloven/lovelace-auto-entities/blob/v1.16.1/src/match.ts#L49-L80)
  (v1.16.1 = master `f2ddbad`). The operators are separate `if`s and the matchers are OR-ed, so `"!= 5"` also triggers
  `startsWith("!")`, which parses `"= 5"` to NaN, and `x != NaN` is always true. The glob conversion
  `pattern.replace(/\./g, ".")` (`#L20-L23`) is a no-op, so regex characters in globs aren't escaped.
- Status: verified-in-source. Vitro doesn't copy it: such rules fall back to HA's frontend (`native-options.json`).
- Reported: none found (`"!="`, "not equal", "filter not equal all entities").
- Draft: **`!=` numeric filter matches every entity.** A filter written as `state: "!= 5"` includes all entities, even
  those whose value is 5. In `src/match.ts` the operator checks are separate `if`s whose matchers are OR-ed; `"!= 5"`
  also triggers the `startsWith("!")` branch, which parses `"= 5"` to `NaN`, and `parseFloat(value) != NaN` is always
  true. Expected: `"!= 5"` behaves like the documented `"! 5"`. (Related: the glob conversion
  `pattern.replace(/\./g, ".")` is a no-op, so dots and other regex characters in `*` globs aren't escaped.)
  ```yaml
  type: custom:auto-entities
  card:
    type: entities
  filter:
    include:
      - entity_id: "input_number.demo_*"
        state: "!= 5"
  # input_number.demo_a = 5, input_number.demo_b = 3: both rows show; only demo_b should
  ```

#### X12 button-card: the default tap doesn't toggle valves

- Source: [`src/common/const.ts#L19`](https://github.com/custom-cards/button-card/blob/v7.1.1/src/common/const.ts#L19)
  (`DOMAINS_TOGGLE` without `valve`; same at v7.0.1 and dev `d37e6fc`). HA added `valve` to its list in e427ffca5
  (#19269, 2024-01). button-card copied its list in 2023 and never synced.
- Status: verified-in-source. Vitro copies it (#939, #912).
- Reported: none found ("valve").
- Draft: **Default tap action doesn't toggle `valve` entities.** With no `tap_action`, button-card toggles entities
  whose domain is in `DOMAINS_TOGGLE` and opens more-info for the rest. Home Assistant's own list gained `valve` in
  early 2024 (frontend #19269), so HA's button card toggles a valve on tap while button-card opens more-info. Expected:
  a valve toggles by default; adding `'valve'` to `DOMAINS_TOGGLE` aligns the two.
  ```yaml
  type: custom:button-card
  entity: valve.garden_irrigation
  ```

#### X14 modern-circular-gauge: HA's Swiss number format isn't applied

- Source: [`src/utils/format_number.ts#L5-L20`](https://github.com/selvalt7/modern-circular-gauge/blob/v0.15.0/src/utils/format_number.ts#L5-L20)
  and `src/ha/translation.ts#L1-L8`: a copy of HA's older `numberFormatToLocale` with no `quote_decimal`, which HA added
  in 6efca9318 (#27268, HA 2025.11) as `["de-CH"]`. Other formats and the language are honored.
- Status: verified-in-source (v0.15.0 = main). Vitro copies the card's output (#872).
- Reported: none found ("number format", "quote_decimal", "thousands separator").
- Draft: **Number format "1'234'567.89" (Switzerland) isn't applied.** The card formats with a bundled copy of HA's
  `formatNumber` that predates HA 2025.11's `quote_decimal` format. With that format set in the user profile,
  `numberFormatToLocale` falls to `default` and formats with the profile language, so the gauge shows "1,234.5" or
  "1.234,5" while the rest of HA shows "1'234.5". Expected: the gauge matches HA, which maps `quote_decimal` to
  `["de-CH"]`.
  ```yaml
  # Profile → Number format: 1'234'567.89
  type: custom:modern-circular-gauge
  entity: sensor.demo_power   # 1234.5 W
  max: 5000
  ```

#### X05 weather-card never shows a forecast (reported, fixed, unreleased)

bramkragten/weather-card v1.5.0 (2020) reads the entity's `forecast` attribute (`dist/weather-card.js#L153-L154,
#L245-L247`), which HA removed in 2024. master (`b020ae5`, 2023-12) subscribes to `weather/subscribe_forecast`, but
only as the v2.0.0b0 prerelease, so HACS's stable channel still gets v1.5.0. Already reported: #159 (closed), #170,
#180 and #187 ("v2.0.0b0 should be released as stable"), all open. Vitro copies the empty forecast.

#### Other community cards: class (b)

| ID | Card | What a user sees | Source | Why |
|---|---|---|---|---|
| X02 | auto-entities | `reverse` without a method does nothing; `method: none` never reverses; `count: 0` shows all | `src/sort.ts#L7, #L52, #L98-L100`, `src/main.ts#L289-L292` | `method` is required by the README; `count: 0` is an edge |
| X03 | layout-card, swipe-card | `max_cols: 0`, `min_height: 0` use the defaults; `reset_after: 0` turns reset off | layout-card `src/layouts/base-column-layout.ts#L133-L139`, `masonry.ts#L10`; swipe-card `src/index.js#L177` | Meaningless or reasonable readings of 0 |
| X04 | layout-card | A bare `1fr` column never shrinks below its card's min-content | `src/layouts/grid.ts#L67-L84, #L140-L142` | The user's CSS, passed through as the spec defines it; `minmax(0, 1fr)` is the fix. Vitro copies the sizing (#1288, #1353) |
| X06 | weather-card | The big icon is cut at the card's top | `dist/weather-card.js#L354-L357, #L496-L502` | Deliberate negative margin since 2020 |
| X07 | stack-in-card | Inner cards show their background for half a second | `src/stack-in-card.ts#L62-L73, #L96-L107` | A deliberate two-pass with opt-outs; repo dormant since 2020. #75 (open) is the card-mod side of it |
| X08 | card-mod | Styles nothing outside HA's page (no `home-assistant`/`hc-main`) | `src/helpers/hass.ts#L3-L21` | Out of its scope. Vitro adds a hidden `hc-main` in islands |
| X09 | card-mod | Loaded as a resource, it misses cards made before it; styles apply after the first draw | `src/patch/hui-card.ts#L10-L37`, `src/helpers/apply_card_mod.ts#L159-L160` | Documented; the README recommends `extra_module_url` |
| X10 | card-mod | A rule that ties HA's specificity loses to HA's adopted sheets | `src/card-mod.ts#L308-L312` | Spec cascade order |
| X11 | button-card | `padding: 0;` (trailing `;`) or a `/* */` comment in `styles` does nothing | `src/button-card.ts#L1011-L1032` | Invalid CSS in the user's config |
| X13 | button-card | An off light is steel blue, not grey (`--state-inactive-color: var(--state-icon-color)`) | `src/styles.ts#L4-L9` | Long-standing look; #1128 (open) asks for themes to win |
| X15 | Better Thermostat UI | `custom:better-thermostat-ui-card` shows "Custom element doesn't exist" after 3.x | `src/mini/const.ts#L1-L3`, `src/normal/const.ts#L1-L3` | A documented breaking change in 3.0.0 (#229, #249, #264, closed) |
| X20 | layout-card + card-mod | A `position: fixed` card leaves its grid cell and margins | `src/layouts/grid.ts#L135-L149` | Normal CSS: the wrapper stays in flow. Vitro copies it (`LayoutCardView.PinnedSlot`) |

### ECharts and zrender (pin 6.1.0)

#### E01 zrender truncates the canvas bitmap at a fractional pixel ratio

- Source: [`src/canvas/helper.ts#L104-L127`](https://github.com/ecomfe/zrender/blob/6.1.0/src/canvas/helper.ts#L104-L127)
  (the size from integer `clientWidth`) and `src/canvas/Layer.ts#L35-L36` (`newDom.width = width * dpr`); on master
  `24f08c7`, `helper.ts#L106-L129` and `Layer.ts#L39-L42` (`updateDomByDPR`). The canvas `width` attribute is an
  `unsigned long`, so 639 × 1.5 = 958.5 becomes 958 while the box is 958.5 device px (959 once Gecko snaps it). HA lets
  zrender size itself (`components/chart/ha-chart-base.ts#L938`).
- Status: verified-in-source on 6.1.0 and master; the stretch was seen on GeckoView 159 (#1247, #1370), and Chrome
  wasn't checked. Vitro copies it (`ECharts.canvasStretch`, `ChartView` clips at the canvas's own edge).
- Reported: related, open: apache/echarts#13504 "charts appear blur on canvas" (2020, generic), and
  ecomfe/zrender#76. Closed without a fix: apache/echarts#8620. None names the truncation.
- Draft (a focused apache/echarts issue, or a comment on #13504): At a fractional `devicePixelRatio`, zrender gives each
  layer canvas `width * dpr` device pixels, where `width` is the container's integer `clientWidth`. For an odd width at
  DPR 1.5 (639 px), that's 958.5, which the canvas `width` attribute truncates to 958. The canvas's CSS box stays
  639 px, 958.5 device px, so the browser stretches a 958 px bitmap over it: every line is resampled (soft at 1 px
  widths, defeating `subPixelOptimize`), and positions drift by up to 1 device px toward the far edge. Expected: the
  bitmap matches the box's device-pixel size, by rounding `width * dpr` and scaling the context by
  `bitmapWidth / width`, or with `ResizeObserver`'s `device-pixel-content-box`.
  ```html
  <!doctype html><meta name="viewport" content="width=device-width">
  <!-- 150% browser zoom on a 1x display, or any DPR-1.5 phone -->
  <div id="c" style="width:639px;height:319px"></div>
  <script src="https://cdn.jsdelivr.net/npm/echarts@6.1.0/dist/echarts.min.js"></script>
  <script>
    const chart = echarts.init(document.getElementById('c'));
    chart.setOption({ animation: false, xAxis: { type: 'category', data: ['a','b','c'] },
      yAxis: {}, series: [{ type: 'line', data: [1, 3, 2] }] });
    const cv = document.querySelector('#c canvas'), r = cv.getBoundingClientRect();
    document.body.append(`dpr ${devicePixelRatio}: bitmap ${cv.width}x${cv.height}, box ${r.width * devicePixelRatio}x${r.height * devicePixelRatio}`);
    // DPR 1.5: "bitmap 958x478, box 958.5x478.5"
  </script>
  ```

#### E03 `hideOverlap` keeps the labels the estimate pass hid, so the month label never shows

- Source: [`src/label/labelLayoutHelper.ts#L56-L65, #L522-L529`](https://github.com/apache/echarts/blob/6.1.0/src/label/labelLayoutHelper.ts#L522-L529)
  (same on master `34f4d927e`):
  ```ts
  // It suggests that this label has the lowest priority in ignore-if-overlap strategy.
  suggestIgnore?: boolean;
  …
  labelList.sort(function (a, b) {
      return ((b.suggestIgnore ? 1 : 0) - (a.suggestIgnore ? 1 : 0)) || (b.priority - a.priority);
  });
  ```
  The sort puts `suggestIgnore` labels first, so they're kept, the opposite of the comment. `suggestIgnore` comes from
  the estimate pass (`src/component/axis/AxisBuilder.ts#L1557-L1558`; `src/coord/cartesian/Grid.ts#L819-L846`). HA sets
  `hideOverlap: true` (`ha-chart-base.ts#L1385`) and `containLabel: true` (`statistics-chart.ts#L582`).
- Status: reproduced in Node 24 with ECharts 6.1.0 server-side rendering (2026-12-01): "Nov" drawn at 0 of 181 widths
  from 160 to 520 px; with the sort term flipped, 181 of 181. At 300 px: `20 24 28 31 2 4 …` against
  `19 23 27 Nov 5 7 …`. This is the mechanism behind Vitro's "Nov 2 instead of Nov 1" (#1145, #1283). Vitro copies it
  (`timeLabels` runs both passes).
- Reported: none found (`suggestIgnore`, "hideOverlap time axis label", "time axis month label missing 6.0",
  "outerBounds label hidden"). Related but different: #21181, #18974 (open), #21139 (closed).
- Draft (apache/echarts bug template): **Version** 6.1.0 (also master). **Current behavior**: on a time axis with
  `axisLabel.hideOverlap` whose grid is fitted to its labels, the first-of-month label ("Nov", rich `primary`) is never
  shown; 31 and 2 are drawn around it. **Expected**: the month label wins its overlap, as it does when the grid isn't
  fitted. **Cause**: `hideOverlap` sorts `suggestIgnore` labels first
  (`(b.suggestIgnore ? 1 : 0) - (a.suggestIgnore ? 1 : 0)`), so the labels the estimate pass hid are kept first in the
  final pass, the opposite of the `suggestIgnore` doc comment. Swapping `a` and `b` in that term shows the month label
  at every width from 160 to 520 px.
  ```js
  const data = []; const start = Date.UTC(2026, 9, 18);
  for (let i = 0; i < 30; i++) data.push([start + i * 864e5, 1000 + (i % 7) * 37.5]);
  option = {
    animation: false,
    grid: { left: 1, right: 1 },
    xAxis: { type: 'time', splitNumber: 30, axisLabel: { hideOverlap: true } },
    yAxis: { type: 'value', min: 1000 },
    series: [{ type: 'line', data }]
  };
  // 300×200, TZ=UTC: "… 28 31 2 4 …", no "Nov"
  ```

#### ECharts class (b)

| ID | What | Source (6.1.0 = master) | Why |
|---|---|---|---|
| E02 | Label line height is the advance width of "国", so it depends on the device's CJK font (12 px on GeckoView, 12.252 in desktop Chromium) | zrender `src/contain/text.ts#L42, #L180-L183` (`// FIXME A rough approach.`) | A documented approximation |
| E04 | An axis name sits over the top label with `containLabel`; a `max_y_axis` below the data flips the axis | echarts `src/coord/cartesian/Grid.ts#L937-L938`, `src/coord/axisCommonTypes.ts#L76-L83`, `src/coord/scaleRawExtentInfo.ts#L315-L324` | Documented backward-compatibility; HA could set `nameMoveOverlap`. #17902, #12415 open |
| E05 | The plot sits a fraction of a pixel inside the configured grid (35 → 37.31) | echarts `src/coord/cartesian/Grid.ts#L819-L850` | ECharts 6's `outerBounds` design |

### formatjs

#### F01 `shouldPolyfill` forces the NumberFormat polyfill in every browser

- Source: `@formatjs/intl-numberformat` 10.1.0–10.1.2, `should-polyfill.js`:
  ```js
  const strip = new Intl.NumberFormat("en", { trailingZeroDisplay: "stripToMinimum" });
  return keep.format("1.00") === "1.00" && keep.format(1) === "1" && strip.format("1.00") === "1";
  ```
  Added by formatjs/formatjs#7934 (2026-11-13), first in 10.1.0 (2026-11-17). ECMA-402 allows only `"auto"` and
  `"stripIfInteger"`; `"stripToMinimum"` and string source precision come from the Stage 3 proposal "Keep trailing
  zeros in Intl.NumberFormat and Intl.PluralRules", which no engine ships (Firefox tracks it as Bugzilla 2040666 and
  2044057). HA calls it in `resources/polyfills/intl-polyfill.ts#L72-L74`, and took 10.1.0 in #56050.
- Status: reproduced: the constructor throws `RangeError` in Firefox 160, Chrome 158 and Node 24. It is not a Firefox
  bug.
- Reported: none found in formatjs (`stripToMinimum`, `supportsSourcePrecision`, "shouldPolyfill always true"). The HA
  side is frontend#56117. formatjs fixed the same pattern for DateTimeFormat in #8233.
- Draft (formatjs, in #8233's shape): **Which package?** `@formatjs/intl-numberformat` 10.1.0–10.1.2. **Describe the
  bug**: `shouldPolyfill()` returns a locale in every current engine (Chrome 158, Firefox 160, Node 24; Safari
  untested), so the full polyfill is installed where native `Intl.NumberFormat` is complete. The
  `supportsSourcePrecision()` probe from #7934 requires the Stage 3 keep-trailing-zeros behavior
  (`format("1.00") === "1.00"` and `trailingZeroDisplay: "stripToMinimum"`), which no engine ships yet. **Expected**:
  `shouldPolyfill` reports native support for engines that implement current ECMA-402; the keep-trailing-zeros check
  could be opt-in, or live only in `polyfill-force`, until engines ship it.
  ```js
  import { shouldPolyfill } from "@formatjs/intl-numberformat/should-polyfill";
  console.log(shouldPolyfill("en")); // "en" in Chrome 158 / Firefox 160 / Node 24; undefined with 10.0.4
  new Intl.NumberFormat("en", { trailingZeroDisplay: "stripToMinimum" }); // RangeError in all three
  ```

### Gecko, Firefox and GeckoView

#### G01 `:host … :has()` never re-evaluates: HA's to-do checkboxes stay dimmed (already filed)

- Source: Web Awesome (HA's fork, the version HA pins) `packages/webawesome/src/components/checkbox/checkbox.styles.ts#L69-L73`:
  `:host [part~='base']:has(input:disabled) { opacity: 0.5; cursor: not-allowed; }` (upstream shoelace-style/webawesome
  has the same selector on `[part~='checkbox']`). HA's `hui-todo-list-card.ts` binds `.disabled` on keyed
  `ha-checkbox` elements, so `disabled` flips in place.
- Status: reproduced 2026-12-01 in Firefox 160 (the five-case page from #1355 plus nine variants). Any rule with
  `:host` to the left of a `:has()` subject misses the update, whatever changes: an attribute, a class, `:checked` or
  `:disabled`. Without `:host` it updates. Chrome 158 gets every case right. Vitro doesn't copy it; the shopping-list
  transition cases at 324–672 px stay in `device-known.json` as this quirk.
- Reported: **Bugzilla 2049752** "Firefox fails to invalidate `:host()`-scoped `:has(:focus)` descendant styles on blur"
  (NEW, 2026-06-23). It's the same root cause; triage there says "we aren't 100% with `:has` + `:host`". Related:
  Bugzilla 1913095 and 1922196 (`:host(:has(…))` wpt failures).
- Instead of a new bug: a comment on 2049752 showing it isn't focus-specific, and/or a one-line PR to Web Awesome (and
  HA's fork) dropping the leading `:host ` from the selector, which adds nothing inside the component's own shadow
  stylesheet. A minimal page for either:
  ```html
  <!doctype html><meta charset="utf-8">
  <div id="h"></div><pre id="o"></pre>
  <script>
  const r = h.attachShadow({mode: "open"});
  r.innerHTML = `<style>:host .b:has(input:disabled){opacity:.5}</style><label class="b"><input type="checkbox"></label>`;
  const i = r.querySelector("input"), b = r.querySelector(".b");
  const op = () => getComputedStyle(b).opacity;
  const a = op(); i.disabled = true; const c = op(); i.disabled = false; const d = op();
  o.textContent = `${a} -> ${c} -> ${d} (expected 1 -> 0.5 -> 1)`;  // Firefox 160: 1 -> 1 -> 1
  </script>
  ```

#### G10 GeckoView: a touchscreen that also reports a stylus is only a fine pointer

- Source: mozilla-firefox/firefox `main` `mobile/android/geckoview/src/main/java/org/mozilla/gecko/GeckoAppShell.java#L1168-L1195`:
  ```java
  // Blink checks fine pointer at first, then it check coarse pointer.
  if (hasInputDeviceSource(sources, InputDevice.SOURCE_MOUSE)
      || hasInputDeviceSource(sources, InputDevice.SOURCE_STYLUS) || ...) {
    result |= FINE_POINTER;
  } else if (hasInputDeviceSource(sources, InputDevice.SOURCE_TOUCHSCREEN) || ...) {
    result |= COARSE_POINTER;
  }
  ```
  `widget/android/nsLookAndFeel.cpp#L367-L376` reports coarse only if some device has it. Chromium now sets COARSE for
  any touchscreen source independently (`ui/android/.../TouchDevice.java`, `ReportAllAvailablePointerTypes`,
  crbug 362246576, flag removed 2025-05), so the "same as Blink" comment is stale.
- Status: verified-in-source on both engines; seen on the API 29 emulator, whose touchscreen reports `0x5002` (#1283).
  Untested on real pen hardware: Samsung S Pen devices usually list the pen as a separate input device, which still
  gives coarse. Vitro copies it so the emulator matches (`BrowserPointer.kt`); a plain touchscreen panel keeps 40 px
  legend rows.
- Reported: none found (`pointer coarse stylus android`, `getPointerCapabilities`, `SOURCE_STYLUS`, `any-pointer`).
  Nearest: Bugzilla 1904866 (RESOLVED WORKSFORME, device unknown).
- Draft (Bugzilla, GeckoView): **Steps to reproduce**: on an Android device or emulator whose touchscreen `InputDevice`
  reports `SOURCE_TOUCHSCREEN | SOURCE_STYLUS` (sources 0x5002, for example the stock API 29 x86 emulator; see
  `adb shell dumpsys input`), open the page below in Fenix or any GeckoView app. **Actual**: `pointer: fine`,
  `any-pointer: coarse` false. **Expected**: `pointer: coarse` and `any-pointer: coarse` true, as in Chrome for Android
  on the same device. `GeckoAppShell.getPointerCapabilities` tests stylus before touchscreen with `else if`, so a device
  that has both never reports COARSE. The comment says this mirrors Blink, but Chromium now reports COARSE for any
  touchscreen source independently and prefers coarse for the primary pointer on Android.
  ```html
  <!doctype html><meta name="viewport" content="width=device-width">
  <pre id="o"></pre>
  <script>
    const q = ['(pointer: coarse)', '(pointer: fine)', '(any-pointer: coarse)', '(any-pointer: fine)', '(hover: hover)'];
    document.getElementById('o').textContent = q.map(m => m + ' ' + matchMedia(m).matches).join('\n');
  </script>
  ```

#### Gecko class (c): engine details Vitro copies

| ID | What it does | Source (`main` `f8af3e04c050`) | Vitro |
|---|---|---|---|
| G02 | No lone ellipsis when not one character fits: the first letters show, cut at the box ("Liv", "21", "Ec") | `layout/generic/TextOverflow.cpp#L602-L640` | `CutNameText`, `EntityRowView.squeezes` |
| G03 | Borders floored to whole device pixels (1 CSS px = 1 device px at 1.5×) | `layout/style/nsStyleStruct.h#L554-L555` (`NS_ROUND_BORDER_TO_PIXELS`) | `CardSurface.borderPx` |
| G04 | Box edges snapped to the nearest device pixel, half up, by page position | `gfx/src/nsRect.h#L227-L275`, `gfx/src/nsCoord.h#L300-L302` | Copies; the harness aligns each web card to a whole device pixel (#1368) |
| G05 | `line-height: normal` from the font's OS/2 typo line (a 28 px h1 is 37 CSS px, 33 in Blink) | `gfx/thebes/gfxFT2FontBase.cpp#L369-L387, #L536-L537` | `CssLineBoxSpan.normalLine` ([line boxes note](vitro-device-line-boxes.md)) |
| G06 | Number input width from average character width; no spin buttons on Android | `layout/forms/nsTextControlFrame.cpp#L120-L153` | `EntityRowControls.kt` (#1357) |
| G07 | List bullets painted as shapes, not the font's "•" | `layout/style/CounterStyleManager.cpp#L612-L640` (mapping read; the painting path not located, untested) | `MarkdownRenderer.kt` |
| G08 | Optional ligatures off under any non-zero letter spacing | `gfx/thebes/gfxFont.cpp#L673-L700` (CSS Text asks for it) | `VitroFonts.kt` (#1362) |
| G09 | A top-level page gets an opaque white canvas | `layout/base/PresShell.cpp#L5874-L5877` | Islands paint the view's background (#1288) |
| G11 | `text-overflow` cuts on any overflow, even one app unit (0.025 device px) | `layout/generic/TextOverflow.cpp#L538-L543` | The probe's 0.5 px slack was the harness's mistake (#1379) |
| G12 | Canvas `textBaseline: 'middle'` from em ascent and descent (labels 1 device px higher than Chrome) | `dom/canvas/CanvasRenderingContext2D.cpp#L5430-L5432` | `HaChart.kt` |

### Our harness: class (d)

These are the parity harness's own fakes, timing and probes. They aren't upstream bugs, and some were first recorded
as if they were.

| ID | What happened | Where | Outcome |
|---|---|---|---|
| D01 | "Conditional card keeps its card after the condition changes" (recorded at first as an HA 2026.12 quirk) | #1078, #1099, #1120 | Retracted. The fake HA answered `subscribe_condition` once; the frontend delegates conditions to core since frontend#52904 |
| D02 | "Mushroom select keeps Eco when unavailable" | #1187, #1212 | Retracted. The harness built unavailable states without `options`; real HA keeps them. The Mushroom throw is M15 |
| D03 | A statistic card showed registry precision after removal | #1355 | The capture dropped the registry entry |
| D04 | HA's chart axes 2 px wider than on a panel | #810, #819, #822, #842 | The capture host had no Roboto, so Chrome measured in its fallback; fixed by registering Roboto |
| D05 | Chromium's rules copied (1.5 px border snapping, Blink's leading, Chrome's number-input width) | #822, #836, #926 | Superseded by the device run's GeckoView rules (#1357, #1368) |
| D06 | HA's capture counted a vertical stack's rows as slots (13 to Vitro's 10) | #938 | Stays in `open.json` |
| D07 | Half-drawn captures: lazy icon and chart chunks, pending Lit updates, the previous tab's theme | #1199 | The capture waits on all of them; the extension sends `settheme` until HA has it |
| D08 | Relative times and alert lines read as missing | #1282, #1285, #1326, #1364, #1380 | Text nodes straight in a shadow root; the probe treats the host as the box |
| D09 | Marquee text (HA's `ha-marquee-text`, Bubble's names) never settles | #1199, #1300, #1301, #1354 | Marked unsettled and not judged |
| D10 | The logbook header "drawn twice, 8 CSS px apart" fails the weight gate | #1362, #1367 | Unexplained; recorded as a probe read, worth a look |
| D11 | Playwright's full-page screenshot drops touch emulation, so `(pointer: coarse)` flips | `tools/vitro-parity/lib/pointer.mjs` | The capture grows the window instead |
| D12 | The emulator draws a 12,000 px window black | `tools/vitro-parity/lib/batches.mjs` | Batches stay under 8,100 px |
| D13 | Island stand-ins missing what cards expect: `hass.config.version` (Mushroom), `subscribeMessage` (scheduler-card), `hc-main` (card-mod), `ha-state-icon` internals (modern-circular-gauge), `hass:` icons (mini-graph-card), inline hosts measuring 0 px | #897, #899, #915, #934, #1030, #1361 | Island shims, fixed case by case |
| D14 | Probe models: an ellipsis added under flex containers (H01), 0.5 px text slack (G11) | #1373, #1379 | Open probe fixes |
| D15 | Harness waits for upstream timing: the media card's measure (H44), number formatters (H46), card-mod (X09), bar-card's `action-handler-bar` making the page 50 px taller | `capture.mjs`, `lib/devicepage.mjs`, #1029 | Workarounds that stay while upstream does |
| D16 | Clarity's web side waits for HA's history-held dialogs (`settleDialogs`) | `clarity/VitroClarity.kt` | Vitro has no dialog manager to wait for |

### Not copies: platform bugs Vitro works around

These came up in the same sweep, but Vitro doesn't reproduce them. It works around them, so they aren't in the counts.
None was checked against its upstream for this note.

| Platform | What | Where |
|---|---|---|
| Android 10 HWUI | A 500 ms `dequeueBuffer` stall marks the window surface failed for good, until a relayout | `ui/SurfaceRecovery.kt`, #1327, [device parity note](vitro-device-parity.md) |
| Android | `clipToOutline` with an empty outline skips the view (blank "Entity not found" cards) | `ui/CardSurface.kt`, #1114, #1187 |
| Android 8–10 | `GradientDrawable.getCornerRadii()` throws after `setCornerRadius()` | `ui/OutlineClip.kt`, #980 |
| Android 10 | An unloadable font returns `Typeface.DEFAULT` instead of throwing | `fonts/WebFonts.kt` |
| Android Minikin | Letter spacing rounded to whole pixels unless the paint is linear; ligatures kept under 0.03 em; the ellipsis reserve ceils | `ui/VitroFonts.kt`, #1038, #1362 ([typesetting note](vitro-device-typesetting.md)) |
| Android 6 | A `SurfaceView` stays drawn when an ancestor goes `GONE` | `VitroEngine.kt`, #823 |
| Android | `InetAddress.getLoopbackAddress()` is `::1` | `island/VitroIslandServer.kt` |
| Allwinner A133 HWC | Overlays one rotated video layer only, so SurfaceView cameras force GPU composition | #965 |
| Kotlin stdlib | `toList()` of a one-entry set that changes concurrently throws | `data/EntityStore.kt`, #1132 |
| libwebrtc M150 | `EglRenderer.release()` forgets its thread early; `EglThread.create()` leaks a thread on failure; `VideoFrameDrawer` allocates per frame | `libs/ha-webrtc` |

## What this changes for Vitro

- **The calendar's English strings are a Vitro bug.** `CalendarCard.kt` (the comment at line 563) draws "All-day" and
  "No events to display" in English for every language. HA translates them through FullCalendar's locales. Only
  `zh-Hans`, `zh-Hant`, `hy` and the six languages FullCalendar lacks get English (H30).
- **The device-parity note's polyfill explanation needs a line.** It says HA forces the polyfill on Gecko because
  Firefox rejects `stripToMinimum`. Since formatjs 10.1.0 every engine rejects it, so HA's frontend runs the polyfill in
  Chrome as well (F01, frontend#56117). The harness fix (`gw_lang`) still holds.
- **Follow upstream fixes per release when they ship.** H41's button row (frontend#56266) and H43's dial (#56260) are
  on HA's dev branch only. Vitro copies H41 today (`SpecialRows.kt:166`) and should follow the redraw for the HA
  version that ships it, as it does for 2026.12 (`since202612`). H12's larger date card default (#56267) is the same
  case. Mushroom's select fix (#1974) needs a pin bump in `cards.json` after the next release.

## How to reproduce

All read-only, from a clean shell; nothing touches a device or anything upstream.

1. Upstream sources: the clones in [What we tried](#what-we-tried), step 2. `git -C frontend show 20261125.1:<path>`
   gives the pinned frontend.
2. G01: open `tools/vitro-parity/debug/has-disabled.html` from #1355's branch (or the minimal page under G01) in
   Firefox and in Chrome.
3. E03: `npm install echarts@6.1.0` in an empty directory, render the option under E03 with
   `echarts.init(null, null, {renderer: 'svg', ssr: true, width: 300, height: 200})` and look for "Nov" in
   `chart.renderToSVGString()`. Then swap `a` and `b` in the `suggestIgnore` term of `labelLayoutHelper` and run again.
4. F01: in any current browser's console,
   `new Intl.NumberFormat("en", {trailingZeroDisplay: "stripToMinimum"})`.
5. H58: in any JavaScript console, `Math.floor((1.15 - 1) * 60)`.

## Open questions

- **H27** may be Gecko-only. Render a one-row, nameless button card in Chrome before filing it.
- **G10** needs a real pen device: does any shipping tablet expose touch and stylus as one `InputDevice`?
- **D10**: does HA really paint the logbook's day header twice (a sticky copy?), or is it the probe?
- **G07**: Gecko's painting path for bullet markers wasn't found; the shape claim rests on Vitro's measurements.
- GitHub's issue search over home-assistant/frontend returned little for most queries, so "none found" there is weak.
  A maintainer filing one of these should search once more by hand.
