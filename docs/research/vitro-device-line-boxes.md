---
topic: method
evidence: verified
---

# Vitro's line boxes on Android 10: where GeckoView puts HA's headings, titles and list bullets

**Status (2026-11-30): working.** Vitro's Markdown headings, heading card titles and list bullets now sit where
GeckoView puts HA's on the device parity run's emulator. `line-height: normal` follows Android's Roboto OS/2 typo
line, a title's baseline gets GeckoView's unrounded leading split, and a bullet is GeckoView's disc rather than
Chromium's or the font's "•". Markdown-basic went from 97–100% ink to a match at 324 px and 17% at the other widths.
The heading card matches at 324, 498 and 672 px.

Device: Android emulator, API 29 `default` x86_64 (SwiftShader, `-gpu swangle_indirect`), the device run's
1080×5400 CSS px canvas at 1.5, on a Windows host (WHPX). Tools: `tools/vitro-parity/device.sh` and `device.mjs` on
#1199's branch, `DeviceParityReportTest`, fontTools 4 for the font tables, and the dumps' text boxes (`web.json`,
`vitro.json`).

## Question

The device run's reporter filed the Markdown card (#1235) and the heading card (#1238) as "far" ink differences.
Markdown-basic's Vitro card was 6–9 px shorter than HA's, with every line after the h1 a little higher. The heading
card's title and icon were 1 device px higher at every width but 150. Was the cause in each card, or in how Vitro
sets a CSS line?

## How we got here

The dumps hold each text run's box on both sides, so the first step was arithmetic rather than pixels. In
markdown-basic at 324 px, GeckoView's h1 box starts 18.33 CSS px into the card and is 33.33 px tall (Roboto's
FreeType ascent and descent at 42 device px, rounded out: 39 + 11). The card has a 1 px border and 16 px of
padding, so the h1's line starts at 17 and its half-leading is 1.33 px. A 33.33 px glyph box with 1.33 px above it
puts the line at about 36–37 px, where Vitro, like Blink, used 33 (Roboto's hhea ascent and descent, 1.17 em). The h2
and the h3 of markdown-cardmod-has gave the same story at their sizes (40 and 32 device px against 36 and 29).

That ratio, about 1.32 em, isn't in HA's own Roboto (`/static/fonts/roboto`: hhea 1900/−500, typo 1536/−512/102).
The typesetting note had already shown that GeckoView draws HA's text in Android's system Roboto through
`local("Roboto")`. Android 10's `/system/fonts/Roboto-Regular.ttf` (2.138), read from the SDK's system image, has
the same hhea but OS/2 typo 2146/−555/0: 2701/2048 = 1.3188 em. Gecko's `gfxFT2FontBase::InitMetrics` takes the
typo line when the font has one, rounds `max(typo line, ascent + descent)` to a device pixel, and that is
`line-height: normal`. Round(1.3188 × 42) = 55, round(1.3188 × 30) = 40 and round(1.3188 × 24.575) = 32: the three
headings.

The heading card's offset was the same rule from the other side. Its title has an explicit 25.6 px line
(38.4 device px). GeckoView splits the leading without rounding: 23 + (38.4 − 29) / 2 = 27.7 px to the baseline,
drawn at 28. Vitro's row is 38 px and its text view put the baseline at 27. The 18 px icon is centered the same
way: 5.7 px down in GeckoView (6), 5 in Vitro.

Once the lines matched, markdown-basic's ink came down to the list bullets. Vitro drew Chromium's disc
(`ListMarker`'s symbol geometry). GeckoView's counter style for `disc` is the text "• " (CounterStyleManager's
kDiscCharacter and a space), so the next try set that text in the item's font. It drew a disc of about 4.4 px, where
GeckoView's is 7–8 px, so this GeckoView still paints a shape. Its size and place match Gecko's bullet geometry:
0.8 × ascent / 2 across (8 px for a 20 px ascent), its bottom ascent / 8 above the baseline, and half an em before
the text.

## What we tried

1. **Font tables** (2026-11-30, verified)
   ```
   $ 7z x system.img system/fonts/Roboto-Regular.ttf   # from the SDK's android-29 default x86_64 image
   $ python -c "...TTFont(f)['OS/2'].sTypoAscender..."
   Roboto-Regular.ttf (Android 10, 2.138)  hhea 1900 -500 0  typo 2146 -555 0  win 2146 555  USE_TYPO_METRICS no
   Roboto-Regular.woff2 (HA's /static)     hhea 1900 -500 0  typo 1536 -512 102  win 1946 512
   core/src/main/res/font/inter.ttf        hhea 1984 -494 0  typo 1984 -494 0   USE_TYPO_METRICS yes
   ```
2. **Gecko's metrics code** (2026-11-30, read): `gfx/thebes/gfxFT2FontBase.cpp`, `InitMetrics`. The ascent and
   descent come from FreeType's size metrics (hhea, rounded out to whole pixels) unless the font sets
   USE_TYPO_METRICS. The line height is the typo ascent − descent + gap when `sTypoAscender` is set, then
   `floor(max(lineHeight, maxHeight) + 0.5)`.
3. **`line-height: normal` from the typo line** (2026-11-30, verified on the device run). Markdown-basic's card height
   matches GeckoView's (444 device px on both sides), and its lines land within 0.3 px.
4. **The bullet as "• " text** (2026-11-30, verified, dead end): a 5 px disc 6 px to the right of GeckoView's.
   GeckoView's marker isn't the font's glyph.
5. **The bullet as Gecko's shape** (2026-11-30, verified): the size, row and column all match. Ink drops from about
   75% to 17%. What's left is sub-pixel: GeckoView's disc isn't snapped to a pixel, and Vitro's lands about 0.6 px
   left of and above it.
6. **The bullet as `-moz-bullet-font`'s glyph** (2026-12-01, read, then measured on run 46671479930's strips). Try 4
   set "• " in the item's font, but GeckoView sets it in a font of its own: `layout/style/res/html.css` opens with an
   `@font-face` for `-moz-bullet-font`, a WOFF2 in a data URI whose glyphs draw the old bullet shapes, and Gecko's
   `::marker` for `disc`, `circle` and `square` uses it. Decoded with fontTools:
   ```
   upem 1024  hhea 819 -41
   U+2022 bullet   advance 574  one contour 115..458 x 133..476 (a circle 343 units across)
   U+25E6 circle   advance 574  outside 105..473 x 134..502, inside 128..449 x 158..479
   U+25AA square   advance 574  123..450 x 142..469
   U+0020 space    advance 410
   ```
   At 14 px and 1.5x that's a disc 7.03 px across, its center 6.24 px over the baseline and (984 − 286.5) / 1024 em =
   14.3 px before the text. markdown-basic at 324 px, `w324/markdown-basic.png`, ink-weighted over each disc:
   GeckoView 7.14 px across (anti-aliasing adds a little), center 6.24 px over the "L"'s baseline (row 331 → 324.76),
   14.3 px before the content; Vitro's 0.8 × ascent / 2 shape 8.02 px across, a quarter more ink. The shape of
   try 5 was nsBulletFrame's, which Gecko removed; the 0.6 px left over there was the glyph's smaller size and
   center. `MdListSymbol` now draws the glyph's box.
7. **The marker's own line box** (2026-12-03, read, then checked against run 47063149165's strips; #1437). On
   `x-census-markdown-titled-sections-full-width` GeckoView's list items were 35 and 34 px apart at 1.5x, Vitro's 34
   and 34, and each item's text sat a pixel lower in GeckoView than the 33.6 px line explains. The marker is more than
   a painted shape: an outside `::marker` is an inline box on its item's first line (`nsLineLayout::AddMarkerFrame`),
   in `-moz-bullet-font`, and it takes part in that line's height. Its metrics, read from GeckoView 159's own copy
   (`assets/omni.ja` in the cached `geckoview-x86_64-159.0.20261102144711.aar`, `chrome/toolkit/res/html.css`, the
   WOFF2 decoded with fontTools; a read-only script, nothing written to a device):
   ```
   upem 1024  hhea 819 / -41 / 0  OS/2 typo 819 / -41 / 100  win 819 / 41  fsSelection 0x40 (no USE_TYPO_METRICS)
   ```
   At 14 px and 1.5x FreeType rounds that out to 17 px up and 1 down. Centered in the item's 33.6 px line, the
   marker's box reaches 24.8 px over the baseline, a px above Roboto's 23.8 (20 + 6 in the same line), so every
   item's first line is 34.6 px and its text 24.8 px under the line's top. Checked by row against the device strips:
   GeckoView's first item at 200 px from the card's top (Vitro 198), then 235 and 269. `MdListSymbol.markerRun` adds
   that box to the first line (`CssLineBoxSpan.firstLine`).
8. **The Markdown card's title line** (2026-12-03, read; #1437). The same case's title and h2 were each a pixel high
   too, from the card's header. HA's `.card-header` (ha-card's styles, frontend 20261125.1) is 24 px on
   `--ha-line-height-condensed`, 1.2: a 43.2 px line. Vitro's Markdown card set the title as a bare TextView, a 42 px
   line with its baseline 33 down, where GeckoView's is 34.1. The glance and to-do cards already used the 1.2 line;
   the Markdown card now does too, with GeckoView's split.

## Result

| What | GeckoView (the reference) | Vitro before | Vitro now |
|---|---|---|---|
| `line-height: normal`, Android's Roboto | round(1.3188 × size) device px, at least the rounded-out hhea ascent + descent | hhea ascent + descent, each rounded to CSS px (Blink) | GeckoView's |
| Baseline in an explicit line (heading title) | ascent + (line − ascent − descent) / 2, rounded once | each part rounded | GeckoView's (heading card only) |
| `disc` bullet | `-moz-bullet-font`'s U+2022: 343/1024 em across, its center 304.5/1024 em over the baseline, the marker "• " 984/1024 em wide ending at the text | Chromium's `ListMarker` shape, then nsBulletFrame's 0.8 × ascent / 2 | GeckoView's |
| A list item's first line | The marker's `-moz-bullet-font` box in the line too: 34.6 px for 14 px text on a 22.4 px line at 1.5x | The text's line alone, 33.6 | GeckoView's, each item's line rounded on its own |
| Markdown card title | 24 px on a 1.2 line, baseline 34.1 px into its 43.2 | A bare TextView: a 42 px line, baseline 33 | GeckoView's |

Code: `CssLineBoxSpan.normalLine` and `geckoAbove` (MarkdownRenderer.kt), `MdListSymbol`, `HeadingRow` (CoreCards.kt).
Against the host harness's Chromium references, Markdown cards with headings are now 2.5–7.7 px taller. Those
cases have `baseline.json` entries that say why.

## How to reproduce

`tools/vitro-parity/README.md`, "On the device", has the setup. The cases are
`*heading*,*markdown*,*shortcut*,clock,clock-date,locale-fr-clock,s-clock-*`. Each side's `web.json` and `vitro.json`
under the capture directory hold the text boxes this note's arithmetic uses.

## Open questions

- Explicit line heights elsewhere (the tile's 16 px fixed line, the clock's `line-height: 0.8` digits) still use
  Blink's whole-CSS-px split. GeckoView's split would move some of them by a device pixel (the small clock's digits
  look 1 px high on the device run). That's a change across card types, so it's left for its own pass with those
  cards' cases.
- The `circle` and `square` markers use their own `-moz-bullet-font` glyphs (step 6), but no device case checks them yet.
- GeckoView stacks a Markdown card's blocks unrounded, while Vitro rounds each block (and each list item) to a whole
  device px. After step 7, three 34.6 px items are 34 + 34 + 34 in Vitro and 103.8 in GeckoView, so the text under
  a list sits up to a px high (`x-census-markdown-titled-sections-full-width`: within a px on every row at every
  width, from 1 to 3 px before). Stacking the blocks unrounded would close that, but it moves every Markdown card,
  so it's left for its own pass.
