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

## Open questions

- The Mushroom boxes are a whole px narrower than GeckoView's at w150 (126 against 127, 82 against 83.5). That's
  layout, not text.
- The entities card's title has no letter spacing in Vitro; HA's `.card-header` has `-0.012em`.
- More one-line texts could use `GeckoCutText` (the plain `TextView`s with `ellipsize = END` in other cards); this
  change covers the views behind the 30 cases. Multi-line wrapping (`-webkit-line-clamp`) still uses Android's rules.
