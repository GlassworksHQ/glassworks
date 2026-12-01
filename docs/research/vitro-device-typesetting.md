---
topic: method
evidence: verified
---

# Vitro's text on Android 10: why it drew wider, narrower, bolder and lighter than HA's

**Status (2026-11-29): working.** On the device parity run's 107 text cases, Vitro's text now matches the width
of HA's in GeckoView on every run, and its weight within 1% at the median. Four causes, two in Vitro and two in
the harness, made up the reporter's three text families (#1109, #1110, #1116).

**Update (2026-12-01):** across the whole four-width corpus, text of every size, weight and kind matches within
±1.4% (p10 to p90). One more cause was in Vitro: a letter spacing under 0.03 em kept Roboto's "ffi" ligature, which
Gecko drops for any spacing ([below](#ligatures-under-letter-spacing-and-whats-left-2026-12-01)). What else the six
text families hold is color, clipping and harness measurement, listed there.

Device: Android emulator, API 29 `google_apis` arm64-v8a (SwiftShader), 1440 px wide at 240 dpi (the S1's 960 CSS
px at 1.5). Tools: `tools/vitro-parity/device.sh`, `device.mjs`, `DeviceParityReportTest`, and a script that
measures every text run the way `ParityGates.inkProfile` does (below).

## Question

The device parity run compares HA's frontend in GeckoView with Vitro on one Android 10 emulator. Its reporter
filed three families across 33 card types: text up to 13.5% wider (`Kitchen Pend…` on glance and grid tiles),
weight around −9% on the same runs, Bubble Card's names 7–10% heavier, and the select feature's value 20–24%
heavier. Text weight and width come from how the two engines set type, so the fix had to be in Vitro's shared
text setup (or the harness), not in one card.

## How we got here

The candidates were the font file each engine uses, weight mapping (400/500/600) and synthetic bold, font size
rounding at a density of 1.5, tabular numbers, hinting and subpixel positioning, and the ellipsis.

**The font is the same file.** HA's `@font-face` rules ask for `local("Roboto Regular")`, `local("Roboto Medium")`
and so on before HA's own woff2. A probe of the page on the emulator listed no woff2 or ttf requests and these
faces loaded: `Roboto 400 normal loaded`, `Roboto 500 normal loaded`, `Roboto 700 normal loaded`. So GeckoView
draws Android's own Roboto files, the same ones Vitro's `sans-serif` family uses, and weight 600 picks the Bold
face on both sides. That rules out the font file and weight mapping for Roboto text.

**Splitting the runs by what they had in common** showed separate causes. Every ellipsized run was about 12%
wider, by almost exactly one `…` (15.6 px of 142 px at 21 px Roboto). The Vitro Glass cases were 7% wider in every
run. Text at whole-pixel sizes (12, 14, 16 CSS px, so 18, 21, 24 px on the S1) matched within 2%, while text at
in-between sizes didn't: Bubble Card's 13 px (19.5 px) was +7% heavier and 2% narrower, the button card's 12.6 px
state (18.9 px) +9.6%. The select value ("Eco", "open") was +20% at a whole-pixel size, with the same width.

1. **The web box left out the ellipsis** (harness). The web probe (`lib/devicepage.mjs`) built each run's box from
   the characters it kept, so the `…` that Gecko draws after them fell outside it. Vitro's dump (`VitroDump.run`)
   puts the ellipsis inside. The weight and width gates measure ink inside the box, so every cut text read as wider
   (the ellipsis) and lighter (three thin dots spread over more columns).
2. **Inter on one side only** (harness). The Vitro Glass theme's font list is `Google Sans, Product Sans, Inter,
   system-ui, sans-serif`. Vitro bundles Inter, and the host capture gives Chromium the same pinned file so its
   references draw Inter too. Android has no Inter, so GeckoView fell through to Roboto.
3. **Hinted text at in-between sizes** (Vitro). Android draws text hinted, at whole-pixel glyph positions, with
   whole-pixel hinted advances. Gecko on Android never hints and places glyphs by subpixel. At a whole-pixel size
   the difference is small; at 19.5 px the hinter fits glyphs to the pixel grid as a different size, and they come
   out heavier and narrower. #1084 had already made letter-spaced text linear (`LINEAR_TEXT_FLAG`) for Minikin's
   letter-spacing rounding, but only when the spacing wasn't 0.
4. **The select value under its fill** (Vitro). `ha-control-select-menu`'s fill is `.select-anchor:before`
   (`--control-select-menu-background-color`, the disabled color, at 20%). It's a positioned pseudo-element and the
   value isn't positioned, so HA paints the fill over the value: `rgb(225, 225, 225)` text reads 194 on the dark
   theme's #464646 at 20% (225 × 0.8 + 70 × 0.2 = 194; measured maximum 194). Vitro drew the fill as the row's
   background, under the text, at 225. This one is a color difference, which the weight gate reads as weight.

## What we tried

1. **Baseline** (2026-11-29, verified): the reporter's 102 cases plus six controls (`tile-light`, `tile-sensor`,
   `entities`, `d-sections-home`, `tile-climate`, `entities-controls`) on `exp/vitro` at c4d9cae9b.
   ```
   $ ANDROID_SERIAL=127.0.0.1:5645 tools/vitro-parity/device.sh --apk before.apk --out before --cases "$CASES" --no-compare
   device parity: 11 screens in ~105 s, 1 app start(s), 0 card(s) failed on their own
   ```
2. **Every text run measured** (2026-11-29, verified): a script pairs each web run with Vitro's by slot and visible
   text, and computes each side's ink mass and width inside its box from the screenshots, as `ParityGates.inkProfile`
   does (contrast against the box's most common color, strokes from 12% contrast). 379 runs: weight |median| 2.3%,
   p90 9.3%, 133 past ±6%; 77 past the width gate.
   ```
   ellipsized   n=34  weight median -8.7%  width median +12.1%
   other family n=49  weight median -5.6%  width median +7.1%   (Vitro Glass: Inter vs Roboto)
   css weight 600 n=31 weight median +7.0% width median -2.1%   (Bubble Card's 13 px names)
   size 12      n=69  weight |median| 1.7%                      (whole-pixel sizes match)
   ```
3. **Browser-like text, tried in the test APK only** (2026-11-29, verified): before the Vitro screenshot, every
   TextView got `LINEAR_TEXT_FLAG | SUBPIXEL_TEXT_FLAG` and `HINTING_OFF`. Bubble Card's 600 runs went from +7.0% to
   +0.9%, the button card's 12.6 px "Off" from +9.6% to 0, and the overall weight |median| from 2.3% to 1.1%. The
   select value stayed at +21.7%, which is what pointed at its color instead.
4. **The fix** (2026-11-29, verified): the four changes below, same cases, same emulator.

## Result

| Run | Weight, worst per card: median / p90 | Width, worst per card: median / p90 | Runs past ±6% weight | Runs past ±3% width |
|---|---|---|---|---|
| Before | 7.0% / 20.4% | 2.1% / 12.1% | 133 of 379 | 77 |
| After | 1.8% / 6.2% | 0 / 0 | 33 of 378 | 0 |

| Family | Cases | Before: weight median / p90, width median / p90 | After |
|---|---|---|---|
| #1110, width clear | 33 | 8.7% / 9.1%, 11.8% / 12.1% (33 fail) | 2.4% / 3.0%, 0 / 0 (1 fails, on weight) |
| #1116, weight clear | 16 | 20.4% / 23.7% (16 fail) | 1.8% / 1.8% (none fail) |
| #1109, weight slight | 53 | 6.9% / 7.8% (52 fail) | 1.0% / 6.2% (19 fail, by 0.1–3.2 points) |

The changes:

- `VitroFonts.kt`: `CSS_TEXT_FLAGS` (linear and subpixel text) and hinting off for every text Vitro draws, through
  `cssTypeface`, which every TextView and text paint now takes its face through. `setCssLetterSpacing` no longer
  clears the linear flag when the spacing is 0.
- `HaSelectMenuBox` (`cards/CoreCards.kt`): the select feature's and Mushroom select card's row draws its fill over
  the value and the arrow, and the value gets `.select-anchor`'s 0.25 px letter spacing. Follow-up (#1183,
  2026-11-30): More Info's two `ha-control-select-menu`s, the vacuum's fan speed (`HaControlSelectMenu`) and a
  select's or input_select's row (`MoreInfoStateCard`'s `SelectMenu`), still drew the fill as a background; they now
  extend `HaSelectMenuBox` too. **Verified** by `MoreInfoSelectFillTest` (native graphics, dark theme): the value's
  brightest pixel read 225 before and 194 after, HA's measured maximum.
- `lib/devicepage.mjs`: a cut run's box takes in its ellipsis.
- `lib/inter.mjs`, `device.mjs`, the parity extension: HA's page in GeckoView gets the pinned Inter, as the host
  capture's pages do.

What's left past the weight gate is short runs: `°C` at 16 px (−6.2%, the entity and statistic cards' unit),
`74%` (−6.1%, picture elements), a tile fan's `3` (−9.2%) and a numeric input's `%` (+9.0%). Their crops look the
same; with one or two glyphs, where each engine's layout puts the first glyph within its pixel (Gecko at fractional
CSS positions, Vitro's views at whole pixels) moves a few percent of ink across the 12% contrast cut. The alarm
panel's keypad in `d-sections-home` (digits +13–31%, "Arm home" −51%) isn't text setting and isn't in these
families.

## How to reproduce

`tools/vitro-parity/README.md`, "On the device", has the setup and what the run changes on the emulator. The case
list is the three issues' cases (each issue's hidden `vitro-parity-state` block) and the six controls above.

## Ligatures under letter spacing, and what's left (2026-12-01)

### Question

The four-width device run kept six text families open (#1109, #1110, #1116, #1121, #1128, #1173): text clearly,
slightly or far wider, narrower, bolder or lighter across card types. Was any of it still a shared typesetting
cause, after the fixes above?

### How we got here

The candidates were the same as before (font files, weight mapping, tabular numbers, letter spacing, size rounding,
density), now measured on the whole corpus rather than the issues' cases. The data was the full `exp/vitro` push run
[46671479930](https://github.com/GlassworksHQ/glassworks/actions/runs/46671479930) (1f60b68c9, 12 shards): each
batch's `web.json`, `vitro.json` and screenshots. A script paired every web run with Vitro's by slot and visible text
and measured each side's ink as `ParityGates.inkProfile` does (13,132 runs). Its first table already answered the
broad question:

| Runs (one line both sides, ≥ 30 CSS px of ink, not cut) | n | Width, Vitro vs HA: median (p10, p90) | Weight: median (p10, p90) |
|---|---|---|---|
| 14 px | 3,887 | 0 (−0.5%, +0.7%) | −0.2% (−1.0%, +0.7%) |
| 12 px | 1,566 | 0 (−1.0%, +1.3%) | −0.2% (−1.4%, +0.7%) |
| 16 px | 493 | 0 (−0.5%, 0) | −0.1% (−0.6%, +0.2%) |
| 24 px | 259 | +0.5% (0, +2.2%) | −0.4% (−2.1%, +0.1%) |
| CSS weight 400 / 500 / 700 / 600 (Bold on both) | 4,229 / 2,473 / 354 / 152 | 0 / 0 / 0 / 0 | −0.2% / −0.1% / −0.8% / +0.9% |
| Digits only / letters only | 3,226 / 7,386 (all lengths) | 0 / 0 | −0.1% / −0.2% |

No size, weight, family or kind of text is off as a whole: font files, weight mapping, tabular numbers, size rounding
and density are all ruled out for HA's Roboto text (Light, Regular, Medium and Bold; no corpus text asks for 100,
200, 800 or 900). The one systematic pattern left was in words with "ffi": every "Office" was 2 to 3 px narrower in
Vitro, in the heading card (−4.7%, past the gate), tile, Mushroom, glance, button and gauge cards, while "fi" alone
(`Configuration`, `Humidifier`) matched within a pixel. Zoomed, Vitro drew Roboto's "ffi" ligature and GeckoView
drew f, f and i apart.

**Read** (Android 10's `frameworks/minikin` `libs/minikin/LayoutCore.cpp`, lines 366–371, branch `android10-release`):
Minikin turns `liga` and `clig` off only when `fabs(paint.letterSpacing) > 0.03` (em). **Read** (Gecko's
`gfx/thebes/gfxFont.cpp`, `disableOptionalLigatures`, `master` on 2026-12-01): Gecko turns `liga`, `clig`, `dlig` and
`hlig` off whenever `letter-spacing` isn't zero, as CSS Text asks. HA's heading title has `letter-spacing: 0.1px`
(`hui-heading-card.ts`, frontend 20261125.1, line 230), 0.006 em at 16 px; the tile's and Mushroom's names have
0.1 px at 14 px, the card header −0.012em. Vitro sets each of those spacings, all under Minikin's 0.03 em, so
Minikin kept the ligature.

**Verified** (2026-12-01, desktop Firefox headless, HA's own `Roboto-Regular.woff2` from frontend 20261125.1,
Roboto 2.137): "Office" at 16 px measures 41.52 px without spacing (the ligature), 43.45 px with
`letter-spacing: 0.1px` (no ligature, plus 6 × 0.1 px), and 42.85 px with `font-variant-ligatures: none`. HA's
heading box on the device run was 43.48 px. The font's `uniFB03` ("ffi") advance is 1748 units against 1919 for f,
f and i (2048 to the em): 1.34 px at 16 px, 2 device px at 1.5, which is the gap the run measured.

```sh
firefox -no-remote -profile <empty dir> -headless -screenshot shot.png -window-size=900,700 file:///<dir>/t.html
# t.html: @font-face from HA's woff2; spans "Office" at 80 and 16 px with and without letter-spacing: 0.1px;
# a script writes each span's getBoundingClientRect().width into the page once document.fonts.ready
```

### The fix

`setCssLetterSpacing` (`ui/VitroFonts.kt`), which every letter-spaced text in Vitro takes its spacing through, now
also turns `liga` and `clig` off for any spacing but zero (`cssFontFeatures`), ahead of the text's own feature
settings so those still win, and back on when the spacing returns to 0. Each text drawn with spacing now ligates as
GeckoView's does. `dlig` and `hlig` are off by default on both engines, so they need nothing.

| Text (CSS size, weight) | Cards | Width before (Vitro vs HA) | After (each ligature's advance added back) |
|---|---|---|---|
| "Office" (16 px, 400) | heading (`heading-badges`, 3 widths fail) | −4.7% | −1.6%, inside the 1.5 CSS px slack |
| "Office" (14 px, 500) | Mushroom template | −3.5% | −0.4% |
| "Office Blind" (14 px, 500) | tile, Mushroom cover, layout-card, stacks | −1.8% | −0.2% |
| "Office Blind" (14 px, 400) | glance | −1.9% | −0.2% |

The "after" column is the run's own Vitro width plus the ligature's saving, for texts whose view sets a spacing.
**Verified** on the host: `TileSourcePortTest.aSmallLetterSpacingStillDrawsNoLigature` (native graphics) measures
"Office" at 0.1 px / 16 px spacing as its glyphs apart plus the spacing, and `VitroFontsTest` the settings.

### What's left in these families, and why it isn't typesetting

The run's report has 86 cards that fail only the text weight or width gates. Each cluster's crop and dump:

| Cluster | Cards | Measure | Cause | Where it belongs |
|---|---|---|---|---|
| Alarm panel: "Arm away", "Arm home" | 21 (alarm-panel, `s-alarm-panel-*`, `m-alarm-panel-*-disarmed*`) | weight −51% | Color: HA's action button draws in `rgb(55, 200, 253)`, Vitro's in `#009ac7` on another fill | The alarm panel card's buttons |
| Alarm panel keypad digits "1", "5" | 12 (`*-armed-away`, `-arming`, `-triggered`) | weight +27–31% | Color: HA's digits draw dimmer than the `rgb(225, 225, 225)` its dump reports (an ancestor's opacity), Vitro's at full | The alarm panel card's keypad |
| Logbook "Today · November 12, 2026" | 21 (logbook, `s-logbook-*`) | weight −11% | Both sides draw the header twice, 8 CSS px apart; the second box cuts its glyphs at a fractional row, which rounds a pixel apart. The first copy matches (−0.2%) | Harness (run boxes that cut glyphs) |
| Entities rows' disabled "Press", "Lock" | 3 (`entities-buttons`, `entities-lock`) | weight +15–17% | Same `#5e5e5e` on both sides, 26% contrast at most: the strokes straddle the gate's 12% cut, and the web side's own weight moves 0.42 to 0.47 between widths with the glyphs' subpixel place | Harness (weight on low-contrast text) |
| A weblink's "Help" in Inter | 3 (`entities-special-rows-theme-primary`) | weight +8.7% | The underline: GeckoView's skips the "p" descender (`text-decoration-skip-ink: auto`, its default) and sits a pixel higher; Android's runs through it. In Roboto (`entities-special-rows`, `s-row-weblink-*`) the same row is +1.7% | Vitro's underline (weblink row, markdown links): not fixed here |
| Clock "08", "01" | 6 (`clock-date`, `s-clock-show_seconds-true`) | width −4 to −19% | The web box (114 px tall against Vitro's 77) takes in the next line's "Novemb…", and the seconds case reads a second apart between dump and screenshot | Harness: #1354's probe fix |
| Heading "Office" | 3 | width −4.7% | Ligature (above) | **Fixed here** |
| Bubble names at 150 px | 8, all *unsettled* | width −9 to −38% | Bubble Card's scrolling name moves between screenshots | Not judged |
| Short or cut runs ("74%", "R…", "P…", "On", "12:") | 6 | weight ±12–45% | One or two glyphs on an image, or a clip rather than the font | Card types (picture elements, entities button row, glance, heading badges) |
| "Bins go out tonight", "Partly cloudy", "21.4 °" | 3 | ±3–8% | HA cuts the row's text with an ellipsis where Vitro has room; the weather card clips its "y" earlier in Vitro; markdown's card-mod spacing | Card layout, not type |

The calendar's "+1 more" draws at 11 px in Vitro against HA's 12 (−7.6% width); its cards fail other checks too, so
it sits in the calendar's own family. **What's still open in typesetting is the underline** (its skip-ink and its
position). The rasterizers agree within the gates wherever the text, its color and its box agree, so no part of
these families is a GeckoView vs Android difference Vitro can't match.

### The ellipsis one character early (2026-12-01)

The Mushroom work (#1358) counted 68 cards, of many types, whose text Vitro cuts one character earlier than HA. The
question was whether that's an engine-wide ellipsis rule, such as Android counting letter spacing in the "…".

**The two engines' rules are the same** (**read**). Android 10 cuts in `TextUtils.ellipsize` (BoringLayout) or
`StaticLayout.calculateEllipsis`: it keeps a character while the widths so far, plus `paint.measureText("…")`, fit the
TextView's whole-pixel width. Gecko's `nsTextFrame::MeasureCharClippedText` keeps a cluster while its advance fits the
content box less the marker, in 1/60 px. Both count letter spacing in each character. The one difference is the "…":
Gecko measures its marker with no letter spacing (`TextOverflow::Marker::SetupString`, `GetEllipsisTextRun`), and
Android's `measureText` adds the spacing to it. That's 0.15 device px on a 0.1 px name and 0.6 px on a tile's 0.4 px
state line, and no case below turned on it.

**Measured** on run 46671479930: of 688 runs that either side cut, 631 cut at the same character, 56 a character or
two earlier in Vitro, and 1 later. Comparing each side's drawn ink split the 56 in two:

| What GeckoView drew | Runs | Cases |
|---|---|---|
| The same letters as Vitro (ink widths equal within 3 px) | 26 | the thermostat title at 150 (7), card-mod tiles (11), shortcut (2), entities rows and numbers (4), glance, a Mushroom vertical name |
| One letter more than Vitro | 30 | history graph legend at 150 (14), card-mod tiles at 150 (5, their crops overlap another text), Mushroom entity and template at 150 (4), picture glance title (2), entities rows at 324 (2), the entities title at 150, glance |

**The first half is the probe** (**verified** against the screenshots: GeckoView draws "Hallway T…", the probe reads
"Hallway Th…"). `lib/devicepage.mjs` keeps a character whose right edge is up to **0.5 CSS px past** (edge − ellipsis
width) (`const limit = ell.right - ell.width + 0.5`), where Gecko keeps none past it. The thermostat's title has
88.67 px (150 less its 30 px sides and a 1 px border that Gecko snaps to one device pixel), and "Hallway Th…" needs
88.77: 0.1 px over, so the probe keeps the "h" that GeckoView doesn't draw. That's a harness fix, in the file #1354
changes too.

**The second half is per card** (**read**, not yet fixed). Each one's room for the text comes from its card's own
arithmetic in whole pixels. For example, the history graph's legend rounds its value up
(`ceil(measureText(value))`) and its margins to pixels before giving the name what's left. The history graph doesn't
add up from the dump alone: Vitro's label view is about 50 device px wide, where Android's own rule keeps "Livin…"
(49.1 px), and it still drew "Livi…". So the cause is in that view, not in a shared rule. **Untested** whether one
helper that ellipsizes against the CSS (fractional) width would close several cards at once.

## Open questions

- Underlines: GeckoView skips a descender's ink and places the line from the font's metrics; Vitro's links
  (`Paint.UNDERLINE_TEXT_FLAG`, `UnderlineSpan`) draw one solid line. It shows past the gate only in the Inter theme's
  weblink row so far.
- Chart text (`HaChart`, the history and statistics graphs) still draws with a hinted paint (`VitroFonts.system`),
  left to the graph work in progress. The device run doesn't measure it: chart labels aren't text runs on the web
  side.
- Vitro bundles Inter, so a theme that names it draws in Inter in Vitro and in Roboto in HA's page on a panel. The
  harness now compares like with like there, as the host harness does; whether Vitro should keep drawing Inter
  where the panel's HA can't is a product question, not a typesetting one.
