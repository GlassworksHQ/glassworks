---
topic: method
evidence: verified
---

# Vitro's text on Android 10: why it drew wider, narrower, bolder and lighter than HA's

**Status (2026-11-29): working.** On the device parity run's 107 text cases, Vitro's text now matches the width
of HA's in GeckoView on every run, and its weight within 1% at the median. Four causes, two in Vitro and two in
the harness, made up the reporter's three text families (#1109, #1110, #1116).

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

## Open questions

- Chart text (`HaChart`, the history and statistics graphs) still draws with a hinted paint (`VitroFonts.system`),
  left to the graph work in progress. The device run doesn't measure it: chart labels aren't text runs on the web
  side.
- Vitro bundles Inter, so a theme that names it draws in Inter in Vitro and in Roboto in HA's page on a panel. The
  harness now compares like with like there, as the host harness does; whether Vitro should keep drawing Inter
  where the panel's HA can't is a product question, not a typesetting one.
