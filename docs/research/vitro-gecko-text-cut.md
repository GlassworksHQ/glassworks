---
topic: method
evidence: verified
---

# Vitro's one-line cut, ported from GeckoView's `text-overflow`: which "web keeps one more letter" cases it fixes

**Status (2026-12-01): working.** Vitro's one-line texts now keep the characters GeckoView keeps before the "…"
(`GeckoTextCut`, `GeckoCutText`, `EntityRowView`'s name). On the 64 cases where the device run's web side kept more
characters than Vitro, 24 of the 30 one-character differences matched after the first round; the second round fixes
the 6 left, Vitro boxes narrower than GeckoView's (5, Mushroom) and a title Vitro drew without HA's letter spacing (1),
ports Gecko's letter spacing into the cut, and moves 37 more one-line texts onto it
([second round](#second-round-the-six-left-letter-spacing-and-the-rest-of-vitros-one-line-texts-2026-12-01)).
The third round adds Gecko's clip with no marker for the texts HA clips bare
([third round](#third-round-the-texts-ha-clips-with-no--2026-12-01)).

Device: Android emulator, API 29 `default` x86_64 (the CI image), the device run's canvas at density 1.5, GeckoView
159. Tools: `tools/vitro-parity/device.mjs` with #1382's probe, and `DeviceParityReportTest`.

**Update (2026-12-03): one-line labels went back to Android's ellipsis.** Copying Gecko's cut point exactly cost a
measure at 32 times the font size on the main thread for every cut label (an entities row asked it several times per
layout), only because the device parity gate failed on a cut a single character off. The maintainer agreed to loosen
that gate instead: two cuts of one text now pass when their kept characters are at most two apart
(`ParityGates.CUT_SLACK_CHARS`), or when one side shows the text whole and it barely fits (one character past the
other side's cut, or within one average glyph of its box). `GeckoCutText`, the entities row's name and the glance
card's lines now cut with `NativeCut` (Android's own widths, at full speed) and keep only how GeckoView *shows* a cut:
no lone "…" where no letter fits (the text clipped at its box), the "…" as a run of its own, and the cut at an exact
fractional box. `GeckoTextCut` and `GeckoWrap` still decide where a text wraps and how many lines it takes, and cut the
lines they break, since that sets a card's height. The rounds below describe the exact port as it was.

## Question

After #1382 made the device run's web probe read a cut as Gecko draws it (app units, no slack), 33 card widths still
showed HA's text keeping one more character than Vitro's ("Livin…" against "Livi…", "Kitchen Pe…" against
"Kitchen P…"). #1379 (`vitro-gecko-text-advances.md` on its branch) had found the rule GeckoView measures and cuts
by, and that these were real Vitro differences. Each one could come from three places: (a) the room Vitro reserves
for the "…", (b) the width of Vitro's box, or (c) the sum of the advances. Which is it, case by case, and does
porting Gecko's rule fix the ones that are Vitro's cut?

## How we got here

#1382's body counts the 33 but doesn't list them, and its A/B data stayed on the machine that ran it. The last full
exp/vitro run (46671479930) had the old probe. So the list had to be redrawn: 72 texts where the web kept one more
character in that run, over 64 cases, drawn again with #1382's probe. The dumps alone can't classify a cut, because
they hold the visible text's box, not the content box it's cut at. A local debug field, not committed, added both
sides' inputs: on the web, each cut line's content edge, the marker's width and every character's edges in app units
(`devicepage.mjs`); in Vitro, the width the text is laid out in, Android's glyph widths (`Paint.getTextWidths`) and
`measureText("…")` (`VitroDump`). Each case then answers three questions. Gecko's rule on Vitro's own box: does it
give the web's cut? If so, does Android's float sum with Gecko's marker alone give it ((a)), or only the app unit
advances ((c))? If not, does Gecko's rule on GeckoView's box give it ((b))?

The first port showed two things the plain rule misses. Android's glyph widths are truncated to 1/256 px, so an "s"
came out at 433 app units where GeckoView has 434. That's #1379's "222 of 280 exact on Android's widths", and it
put one character too many on `w498/m-entities-sensor`. An unhinted advance scales with the size, so measuring at
32 times the size and dividing gives the font's advance to well under an app unit. The second: a view that shows a
cut is narrower than one that shows the whole text, and the history legend's parent measures its label again at the
width it took, so the cut fed on itself down to nothing ("Living", clipped). The view now keeps the width Android
gives the whole text (bounded by the parent and its `maxWidth`, as `TextView.onMeasure` bounds it). And a glance
line's box is `calc(100% / columns)` in HA, 75.5 px in a 175 px row of two, where Android's weights give 88 and 87:
the port made that one worse ("Router…" in 76 px) until `GlanceGrid` handed each line its exact box.

## What we tried

1. **The candidate list** (2026-12-01, verified): every text in run 46671479930's 12 shards where the web keeps
   one character more than Vitro before the "…".
   ```
   $ gh run download 46671479930 -n vitro-parity-<0..11>
   $ python onemore.py run46671479930     # pairs web and Vitro texts by section and stem
   72 rows, 64 cases
   ```
2. **The baseline, with #1382's probe** (2026-12-01, verified): exp/vitro with #1382 merged, plus the debug fields.
   ```
   $ export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<own port> ANDROID_SERIAL=emulator-<port>
   $ node tools/vitro-parity/device.mjs --apk <androidTest.apk> --cases-file cases.txt --out run-base
   device parity: 9 screens in 226 s, 1 app start(s), 0 card(s) failed on their own
   ```
   30 card widths where the web keeps one more character (29 cards and the `d-sections-home` view). #1382 counted 33
   on its own run.
3. **Classification** (2026-12-01, verified), Gecko's rule on each side's inputs:

   | Class | Card widths | Cards | Why |
   |---|---|---|---|
   | (a) the "…" | 24 | `history-graph-*` legends' "Livin…" and "Heat …" (16), the glass tiles' "Kitchen Pe…" (3), the glance's "Pat…", "Living …" and `d-sections-home`'s "Living Room Tempera…" (3), `m-entities-light` and `m-entities-sensor` at w324 (2) | Android reserves `measureText("…")`, rounded up to a px (13, 15, 20, 25 px), where Gecko reserves the shaped "…" (12.05, 14.05, 19.125, 24.075 px). The box is the same to within 0.55 px, and Android's float sum with Gecko's marker already gives the web's cut |
   | (b) the box | 5 | Mushroom's "Upstairs Gu…", "Bedroom St…", "Entity not fou…" (GeckoView 127 px, Vitro 126), "Living …" (77.5, 77), "Bedroo…" (83.5, 82) | Gecko's rule on Vitro's box keeps what Vitro keeps; on GeckoView's box, what HA keeps. Whole px apart, so a layout difference, not rounding |
   | (c) the advances | 1 | `w150/s-entities-title-living-room`: "Living…" against "Livin…" | GeckoView's glyphs carry HA's title letter spacing (-0.288 px a glyph at 24 px); Vitro draws the title without it, 2.5 px wider over "Living" |

   Outside the 30, the same data shows `w324/m-glance-cover`'s "Office…" (Vitro "Office …"): (c) the other way,
   Android's "ffi" ligature 1.8 px narrower than GeckoView's three glyphs ([vitro-device-typesetting.md](vitro-device-typesetting.md)
   has the ligature).
4. **The port, three rounds** (2026-12-01, verified): the same 64 cases after each change, compared by
   `DeviceParityReportTest` against the same `device-known.json`.

   | Run | Web keeps one more | Differing one-line cuts | Cards matching |
   |---|---|---|---|
   | Baseline | 30 | 186 | 164 |
   | Port, Android's widths, cut width | 23 left, the legend clipped to "Living" | 166 | — |
   | Port, 32x widths, whole-text width, glance boxes | 6 left, the (b) and (c) cases above | 131 | 173 |

   25 card widths stop failing a check (22 `text-cut` and `d-sections-home`'s, `s-glance-columns-3`'s `text-extra` and `text-missing`,
   `mushroom-template-cut-in-stack`'s `text-missing`: GeckoView clips "A" and "R" with no "…" in an 8 px box, where
   Android drew a lone "…"). 9 match outright. One new difference: `w150/entities-special-rows`' "Bed time" button row
   reads "B…" where GeckoView clips "Be", because Vitro's name box is 28 px and GeckoView's 26.75 (#1375's 1 px
   border on the pill brings it to 26, where Gecko's rule clips it too). The same 4 cards fail on weight in both runs
   on this emulator and not on CI's, so they're the local machine, not the change.

## Result

The port is the rule from #1379, in `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/ui/GeckoTextCut.kt`:

- a line is cut when its advances, each rounded to an app unit at the 26.6 font size, end past its box by one app
  unit (TextOverflow.cpp:539-544, FIREFOX_159_0_RELEASE);
- the "…" takes its shaped width in the run's font with no letter spacing (`Marker::SetupString`, TextOverflow.cpp:954-980);
- a cluster stays when its end is at or before the box less the "…" (`nsTextFrame::MeasureCharClippedText`,
  nsTextFrame.cpp:7634-7689, `nextAdvance > maxAdvance`);
- no character before the "…" means no "…": the text is clipped at its box (the `retryEmptyLine` pass,
  TextOverflow.cpp:602-640).

`GeckoCutText` applies it to a one-line TextView (`maxLines = 1`, `ellipsize = END`) after Android's own layout, only
where Android's cut keeps other characters, and shows Gecko's choice on one unbounded line clipped at the box. Android
still places the glyphs. Gecko places each at its app unit sum, at most a few hundredths of a px from Android's on
these texts, so the drawing isn't changed.

## How to reproduce

An emulator of your own and an adb server with USB and mDNS off (`tools/vitro-parity/README.md`, "On the device"). On
Windows, the fake HA needs Python with `tzdata` and `PYTHONUTF8=1`. Then `device.mjs --cases-file` with the 64 cases
(the `onemore.py` step above lists them), and `./gradlew :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*'
-PvitroDeviceParity=<out>`. The debug fields aren't committed: they add `dbg` to `pageProbe`'s texts (edge, marker and
character edges, in app units) and to `VitroDump.run` (the laid-out width, `getTextWidths`, `measureText("…")`).
Everything runs on the emulator only.

## Second round: the six left, letter spacing and the rest of Vitro's one-line texts (2026-12-01)

The first round left six of the 30 cases: five Mushroom boxes narrower than GeckoView's (b), and the entities card's
title, drawn without HA's letter spacing (c). Plain `TextView`s with Android's own ellipsis were still all over Vitro.

### (b) The Mushroom boxes

The run's dumps (#1387's debug fields, `run-final`) give each side's box at w150: GeckoView's from the text's first
character to its line's content edge, Vitro's as laid out.

| Case | Text | GeckoView's box (device px) | Vitro's | Card |
|---|---|---|---|---|
| `m-mushroom-entity-sensor-long-name` | "Upstairs Gu…" | 1433.5 to 1560.5: 127 | 126 | `mushroom-entity-card` |
| `mushroom-entity` | "Bedroom St…" | 127 | 126 | `mushroom-entity-card` |
| `mushroom-entity-not-found` | "Entity not fou…" | 127 | 126 | `mushroom-entity-card`, `renderNotFound` |
| `mushroom-template-empty-parts` | "Living …" | 77.5 | 77 | `mushroom-template-card`, text alone, in a two-column grid card |
| `mushroom-template-vertical-grid` | "Bedroo…" | 83.5 | 82 | `mushroom-template-card`, vertical, in a two-column grid card |

Two causes (**read**, Mushroom v5.3.0, the pin in `tools/vitro-parity/cards.json`; **verified** against the dumps):

1. **mushroom-card's host runs past the card's border.** `src/shared/card.ts:36` gives the host `margin: calc(-1 *
   var(--ha-card-border-width, 1px))`: the variable, 1.5 device px at 1.5, while GeckoView draws the border floored to
   1 px. The host is 225 − 2 + 3 = 226 px in a 225 px card, and the info is what the state item's 10 px padding, the
   36 px shape and the 10 px gap (`src/shared/state-item.ts`, `shape-icon.ts`) leave: 226 − 15 − 54 − 15 − 15 = 127.
   Vitro's `MushroomShellCardView` already lays its container out so (the tile's rule: snapped at 0 and one px past
   the far edge). The Mushroom cards `TileCardView` draws (entity, person, and light, fan and cover without
   controls) didn't: their container was the card's own 225 px, so 126.
2. **A grid card's tracks are fractions of a px.** `hui-grid-card` is `repeat(2, minmax(0, 1fr))` with an 8 px gap:
   (225 − 12) / 2 = 106.5 px a card, where `GridCardLayout` gives the cells 107 and 106. The template card's
   `.container` has the same `-1 * var(--ha-card-border-width)` margin (`template-card.ts:649`), 107.5 px in
   GeckoView; Vitro keeps the card's whole px there (its margin is the border drawn less the variable, rounded: 0).
   107.5 − 30 = 77.5 for the text alone (`.content { padding: 0 10px }`), 107.5 − 24 = 83.5 for a vertical card
   (`padding: 10px 8px`).

The fix: `TileCardView`'s Mushroom info lines take GeckoView's box for their cut (`exactInfoBoxes`): the card's exact
width (`GridCardLayout.exactWidth`: a grid card's track, 106.5), less its padding (a card-mod `padding` on ha-card) and
the border GeckoView draws, plus the variable on each side, less what Vitro's container leaves out. The layout stays
as it was; only the cut uses the box, as `GlanceGrid` does. `MushroomInfoBoxTest` checks 127, 77.5 and 83.5.

Two things the first try got wrong (**verified**, 2026-12-01):

- **Laying the container out past the border, as `MushroomShellCardView` does,** gave the entity card its 127 px, but
  a content-sized stack of these cards then ends 0.67 CSS px shorter than HA's, and the host harness's
  `s1/d-mushroom-dense` went past its 2 px bounds gate (2.7 px; 2.0 without it). Keeping the layout and moving only
  the cut's box fixes the five cases without it.
- **The card's own padding.** `mushroom-template-picture` (card-mod `padding: 8px 14px`) and the first card of
  `mushroom-template-vertical-grid` (`padding: 12px 10px`) showed their whole text clipped ("Water th", "Living"),
  where GeckoView cuts "Water t…" and "Livi…": the box counted the padding as the container's. It's taken off now.

### (c) The entities card's title

HA's `.card-header .name` is `white-space: nowrap; overflow: hidden; text-overflow: ellipsis`
(`hui-entities-card.ts:288-294`, frontend 20261125.1), and the header takes ha-card's `::slotted(.card-header)` type,
`letter-spacing: -0.012em` included (`ha-card.ts:39-51`; `font: inherit` doesn't reset letter spacing). Vitro's title
was a plain `TextView` without it. GeckoView's advances in the dump carry it: each character 17 app units narrower
than the glyph (−0.288 CSS px is −17.28 app units).

How Gecko adds it (**read**, FIREFOX_159_0_RELEASE): `ResolveLetterSpacing` resolves the computed length to whole app
units once (nsTextFrame.cpp:1959-1973), and `GetSpacingInternal` puts it after each cluster under the legacy model
(nsTextFrame.cpp:4118-4143), `layout.css.letter-spacing.model`'s default outside Nightly
(modules/libpref/init/StaticPrefList.yaml:11183-11189). Android spreads the spacing over each glyph in float px.
`GeckoTextCut.advances` now measures the glyphs without spacing, rounds each to an app unit and adds the spacing,
rounded once, to each cluster; the "…" still takes none. The title is a `GeckoCutText` with HA's spacing: on the run's
numbers, "Living…" in its 118 px box, where the title without spacing kept "Livin…" (`GeckoTextCutTest`).

### The "ffi" ligature

`w324/m-glance-cover`'s "Office…" (Vitro "Office …") is the other way round: Android draws Roboto's "ffi" ligature,
17.92 device px, where GeckoView's dump has f, f and i apart, 292 + 292 + 204 app units (19.7 px). The glance's
`.name` has no letter spacing (`hui-glance-card.ts`; nothing global sets one), so #1362's rule (no optional ligatures
under any spacing) doesn't reach it. GeckoView shapes it apart at every width (the whole "Office Blind" is 72.13 CSS
px at w498 and w672, Vitro's 107 device px), yet desktop Firefox with HA's own woff2 forms the ligature without
spacing ([vitro-device-typesetting.md](vitro-device-typesetting.md#ligatures-under-letter-spacing-and-whats-left-2026-12-01)).
So something GeckoView on Android does differently decides it, and that isn't found yet. Turning ligatures off for
every Vitro text would be a guess that changes every "fi" and "ffi" on every card: not done (**untested**).

### The rest of Vitro's one-line texts

Every `maxLines = 1`, `TruncateAt.END`, `setSingleLine` and `TextUtils.ellipsize` left in `engines/engine-vitro/src/main`
(about 75 sites) was matched to the HA or HACS element it draws and that element's CSS (**read**: frontend 20261125.1,
Mushroom v5.3.0, Bubble Card v3.4.3, mini-graph-card v0.13.0, mini-media-player v1.16.12, modern-circular-gauge
v0.15.0, the pins in `cards.json`). A text moves to `GeckoCutText` only where HA's element is `white-space: nowrap;
overflow: hidden; text-overflow: ellipsis`.

| Vitro view | HA element and CSS | Sites |
|---|---|---|
| Tile and Mushroom info, vertical too (`TileCardView`, `MushroomShellCardView`) | `ha-tile-info` spans (ha-tile-info.ts:130-138); `mushroom-state-info` (state-info.ts:43-61) | 4 |
| Entities card title | `.card-header .name` (hui-entities-card.ts:288-294), with ha-card's `-0.012em` | 1 |
| Tile select feature's value; More Info's mode and preset pills | `ha-control-select-menu` `.content p` (ha-control-select-menu.ts:216-223) | 2 |
| Heading card title | `.content .heading` (hui-heading-card.ts:238-249) | 1 |
| Entity card name, value and unit | `.name`, `.info > *` (hui-entity-card.ts:354-362, 378-382) | 3 |
| Area card's info | `ha-tile-info` | 2 |
| Alarm panel's state chip; history graph's "+N" chip | `ha-assist-chip` `.label` (ha-chip-base.ts:403-407) | 2 |
| Picture elements' state badge value | `ha-label-badge` `.value` in a `nowrap` badge (ha-label-badge.ts:67, 76-80) | 1 |
| Picture elements' service button; entity rows' plain buttons | `ha-button` `.label` (ha-button.ts:289-292) in a `nowrap` button | 2 |
| Entity rows' select value | `ha-combo-box-item` headline (ha-combo-box-item.ts:167-190) | 1 |
| Gauge, thermostat and humidifier titles | `.title` (hui-gauge-card.ts:384-394, hui-thermostat-card.ts:226-236, hui-humidifier-card.ts:216-226) | 2 |
| Weather condition and name | `.name, .state` (hui-weather-forecast-card.ts:854-859) | 2 |
| Media control title and description | `.media-info` (hui-media-control-card.ts:804-808), `hui-marquee` | 2 |
| Toggle group, shortcut, alert, statistic (`smallText`) | `ha-tile-info`; hui-statistic-card.ts:454-462, 477-481 | 5 |
| Error card title | `.title` (hui-error-card.ts:117-121) | 1 |
| More Info's state rows' time | state-info `.time-ago` (state-info.ts:121-128) | 2 |
| Bubble Card separator name | `h4.bubble-name` (separator/styles.css:16-23) | 1 |
| mini-graph-card legend | `span.ellipsis` (style.js:390-394) | 1 |
| mini-media-player name | `.entity__info__name` (style.ts:306-311) | 1 |
| modern-circular-gauge name | `.name` (modern-circular-gauge.ts:1594-1600) | 1 |

37 views in 20 families. Left on Android's cut, and why:

- **Clipped with no marker** (`nowrap; overflow: hidden` and no `text-overflow`, or the ellipsis on a parent while the
  text sits in a nested block): the calendar's month events (FullCalendar's classic theme), the todo list's summary,
  the picture entity card's footer with name and state ("Bedroom Strip Acc" in GeckoView, "Bedroom Strip…" in Vitro),
  the More Info dialog's header title. `GeckoCutText` only clips where no letter fits before the "…"; a plain clip
  mode is still to come.
- **The entities card's own control rows** (`EntityRowLayout`): their name is `.info`'s ellipsis, but the row runs its
  own squeeze (the name drawn into `.info`'s padding box), which would fight `GeckoCutText`'s.
- **button-card**: its texts follow the card's styles, which can turn wrapping on and off with the state; a view
  showing Gecko's cut doesn't go back to wrapping on its own yet.
- **Text HA doesn't cut by CSS**: wrapping titles (calendar, alarm panel, iframe, stacks, section rows), `-webkit-line-clamp`
  (todo descriptions, tile feature options), visible overflow (heading badges, picture elements' labels, bar card's
  value), JS marquees (Bubble Card's scrolling names), fields.

### The device run (2026-12-01, verified)

The same emulator (API 29 `default` x86_64, read-only AVD, its own adb server with USB and mDNS off), with the six
cases above, the Mushroom cards the tile draws, and every case of a switched card type that `device-known.json` held
a `text-cut` for: 94 case patterns, 18 screens in 644 s.

```
$ node tools/vitro-parity/device.mjs --apk <androidTest.apk> --cases-file cases-final.txt --out run-final
$ ./gradlew :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' -PvitroDeviceParity=run-final
2 regression, 69 open, 4 unsettled, 351 match
```

- The six cases match: `w150/m-mushroom-entity-sensor-long-name`, `mushroom-entity`, `mushroom-entity-not-found`,
  `mushroom-template-empty-parts`, `mushroom-template-vertical-grid` and `s-entities-title-living-room`.
- 62 text checks on 51 card widths pass and leave `device-known.json` (19 entries go whole). Text is exact, so one run
  is enough for them. Other checks that pass in this run (ink, region, shape, size, weight) stay for #1378's prune
  over two full runs. Two `text-cut` entries stay too (`w150/tile-light`, `w150/x-sections-tile-cardmod-dark`): the
  emulator's "Viewing full screen" notice covered them in this run, so its other checks there aren't evidence.
- The two regressions (`w672/entities` weight on "Closed", `w672/m-tile-sensor-long-name` weight) are that same
  system notice, drawn over the top right of the screen on both sides; the unsettled ones are a clock minute and the
  media control's artwork.
- Host side (WSL, CI's image): `:engine-vitro:testDebugUnitTest` and the host parity harness pass.

## Third round: the texts HA clips with no "…" (2026-12-01)

The second round left four texts on Android's cut because HA clips them with no marker: the calendar's month events,
the todo list's summaries, the picture entity card's footer with both name and state, and the More Info header. This
round gives `GeckoCutText` a clip mode and checks each of the four against HA's CSS again, this time against what the
device run's web side (#1382's probe) reads for them.

### Gecko's clip

An element with `overflow: hidden` is a scroll container in Gecko, and what's in it is clipped at its scroll port:
the box inside its border, that is the padding box (`ScrollContainerFrame.cpp:566-577`, `GetScrollPortMargin`, the
border alone outside a single-line text input; `:847-853`, `SetScrollPort`; `:4063-4065` and `:4121-4125`,
`ClipContainingBlockDescendants` with that rect, FIREFOX_159_0_RELEASE). A block whose `text-overflow` is `clip`, the
initial value, gets no marker at all (`TextOverflow.cpp:839-850`, `CanHaveOverflowMarkers`), and `text-overflow` is a
reset property read off the block itself (`:809-814`): an ellipsis on a flex container, or on a block around the
text's own block, never reaches the text. So the whole line is laid out and drawn, and the clip cuts it, through a
glyph if one sits on the edge.

`GeckoCutText.clip` does the same: the text on one unbounded line, never ellipsized (a view that sets `ellipsize`
after it loses it at measure), drawn clipped at its content box, or at `exactBox` in whole app units
(`GeckoTextCut.clipEdge`) when that's narrower. The view's content box stands for the overflow element's padding box.

### The four texts

| Text | HA's CSS (frontend 20261125.1 unless noted) | What the device run's web side reads | Change |
|---|---|---|---|
| Calendar month events | FullCalendar 7.1.5 (`package.json:100`), classic theme: a day grid event title is `fc-classic-TZ4 fc-classic-pKG`, `white-space: nowrap; overflow: hidden`, no `text-overflow` (`themes/classic/index.js:114`, `theme.css`); HA adds nothing on the title (`ha-full-calendar.ts:835-842`) | "Recycling pic", "Garden wast", "Re": clipped, no "…" | Clip mode |
| Todo summaries, one-line rows | 2026.12: `ha-row-item`'s `.headline` has the ellipsis (`ha-row-item.ts:195-198`) and the summary sits in `<div slot="headline" class="column">` (`hui-todo-list-card.ts:769-770`), a block of its own. 2026.11 (20261028.5): mwc-list 0.27.0's `.mdc-deprecated-list-item__text` has it, around the same `.column` (`hui-todo-list-card.ts:748-749`) | "Wipe the o", both releases | Clip mode |
| Todo summaries, rows with a due date or a description | 2026.12's `.multiline .column` is `white-space: normal` (`:1167-1173`) | Wrapped over 2 to 4 lines, in 2026.11 too | None: wrapping stays Android's |
| Picture entity footer, name and state | `.footer.both` is `display: flex; justify-content: space-between` with `nowrap; overflow: hidden; text-overflow: ellipsis`, 16 px padding, `left: 0; right: 0` (`hui-picture-entity-card.ts:142-146, 251-274`): the ellipsis is on the flex container | "Bedroom Strip Acc", and no "Off" | `PictureFooterBoth`: each item at its whole width, the state after the name once they overflow, clipped at the footer's padding box (the card's edge) |
| More Info header title | `.title p` has its own `overflow: hidden; text-overflow: ellipsis` (`ha-more-info-dialog.ts:1281-1287`) and inherits `nowrap` from `ha-dialog-header`'s `.header-content` (`ha-dialog-header.ts:86-92`) | Not drawn by the device run (More Info isn't run there) | None: it is an ellipsis, and `cssText` already makes it a `GeckoCutText` |

So two of the second round's four turned out otherwise on a closer look. The More Info title does get a "…" in this
frontend, and the todo list clips only its one-line rows. The 2026.11 rows with a due date wrap in GeckoView although
the CSS read here gives them no `white-space: normal`; the probe's reading is what the device run compares, so they
stay with the wrapping leftovers. The picture entity footer's "Off" was the visible half of the difference: Vitro drew
the state over the name's "…" at the footer's end, where GeckoView pushes it past the card.

### What it showed (2026-12-01, verified)

The same kind of emulator as above (API 29 `default` x86_64, its own adb server with USB and mDNS off), every case of
the three card types the device run draws: 64 cases, 196 card widths, 32 screens. Before is #1388's APK (fa842ef08),
after is this branch's, both with this branch's `device.mjs`.

```
$ node tools/vitro-parity/device.mjs --apk <androidTest.apk> --cases-file clip-cases.txt --out clip-<before|after>
$ ./gradlew :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' -PvitroDeviceParity=clip-<before|after>
before: 129 match, 67 open
after:  130 match, 66 open, no regression
```

- `w150/s-picture-entity-name-unset` matches.
- All 17 todo and shopping list cases at w150 lose "cut differently: web “Wipe the o”, Vitro “Wipe the…”". They stay
  open for their wrapped multiline rows and the card's height.
- `calendar-month-bars` loses its "…" cuts at every width, but not its differences: the events are clipped now and
  still keep other letters ("Recycling p" against "Recycling pic", "R" against "Re"). Vitro's month grid is an older
  single-day model (22 px events at 12 px), where FullCalendar 7.1.5 draws multi-day bars and 11 px text on a narrow
  day (`xxsTextClass`). That's the calendar's own leftover, not the clip's.
- `device-known.json` loses 4 text checks that failed before and pass now: `text-extra` of
  `w150/s-picture-entity-name-unset`, and `text-cut` of `calendar-month-bars` at w324, w498 and w672. At w498 and w672
  that card now differs as `text-chars` instead; its entry holds it. The weight check of `s-picture-entity-name-unset`
  stays: its siblings pass weight on this emulator (-1.5%) and are listed because they fail on CI's.

## Open questions

- Why GeckoView on Android draws Roboto's "ffi" apart with no letter spacing, where desktop Firefox ligates it (above).
- Multi-line wrapping (`-webkit-line-clamp`, `white-space: normal`) still uses Android's rules, the todo list's
  rows with a due date or a description among them.
- Why HA 2026.11's todo rows with a due date wrap in GeckoView (third round).
- The calendar's month grid: FullCalendar 7.1.5's multi-day bars and its 11 px text on narrow days.
- Other fractional boxes: a horizontal stack's `flex: 1 1 0` cards are fractions of a px too; only the grid card's
  track reaches its cards' cut so far.
