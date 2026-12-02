---
topic: method
evidence: verified
---

# Vitro's one-line cut, ported from GeckoView's `text-overflow`: which "web keeps one more letter" cases it fixes

**Status (2026-12-01): working.** Vitro's one-line texts now keep the characters GeckoView keeps before the "…"
(`GeckoTextCut`, `GeckoCutText`, `EntityRowView`'s name). On the 64 cases where the device run's web side kept more
characters than Vitro, 24 of the 30 one-character differences now match. The 6 left are Vitro boxes narrower than
GeckoView's (5, Mushroom) and a title Vitro draws without HA's letter spacing (1).

Device: Android emulator, API 29 `default` x86_64 (the CI image), the device run's canvas at density 1.5, GeckoView
159. Tools: `tools/vitro-parity/device.mjs` with #1382's probe, and `DeviceParityReportTest`.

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

The fix: `TileCardView` places a Mushroom card's container as the tile's (`tileContainer`, `measureCard`), which makes
the entity card's box 127; and its info lines take GeckoView's exact box (`exactInfoBoxes`): the card's exact width
(`GridCardLayout.exactWidth`: a grid card's track, 106.5) less the border drawn, plus the variable on each side, less
what Vitro's container leaves out. The layout stays in whole px; only the cut uses the fraction, as `GlanceGrid` does.
`MushroomInfoBoxTest` checks 127, 77.5 and 83.5.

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

## Open questions

- Why GeckoView on Android draws Roboto's "ffi" apart with no letter spacing, where desktop Firefox ligates it (above).
- Multi-line wrapping (`-webkit-line-clamp`, `white-space: normal`) still uses Android's rules.
- Other fractional boxes: a horizontal stack's `flex: 1 1 0` cards are fractions of a px too; only the grid card's
  track reaches its cards' cut so far.
