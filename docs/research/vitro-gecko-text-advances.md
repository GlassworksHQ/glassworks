---
topic: method
evidence: verified
---

# GeckoView's text advances on Android: not wider, but cut with no slack

**Status (2026-12-01): rule found; the probe has to follow it first.** GeckoView on the API 29 emulator lays text
out exactly as desktop Gecko does: unhinted advances, each glyph rounded to one app unit (1/60 CSS px). It doesn't
measure text 1–2 px wider. What made "Bins go out tonight" read "Bins go out tonig…" is Gecko's `text-overflow`,
which cuts a line that overflows its box by a single app unit, while the device run's web probe gives every line
half a CSS px of slack. The same slack is behind most of the "cut differently" problems where GeckoView seems to keep
one character more than Vitro: on GeckoView's screen it doesn't, and Vitro already matches it.

Device: Android emulator, API 29 `google_apis` arm64-v8a, 1440 px wide at 240 dpi (density 1.5), GeckoView 159.0
(`rv:159.0`), Roboto 2.138 from the image's `/system/fonts`. Tools: `tools/vitro-parity/text-advances/` (serve.py,
page.html, predict.py) with the androidTest `TextAdvanceProbe`, and `tools/vitro-parity/device.sh`.

## Question

The special rows' work ([vitro-device-parity.md](vitro-device-parity.md)) left two rows where GeckoView on the
emulator cut text that desktop Firefox at density 1.5, with the same Roboto files, didn't: `w324/s-row-text-icon-mdi-lamp`
drew "Bins go out tonig…" (desktop Firefox: 176.03 px of text in a 177 px box), and `w150/s-row-button-action_name-go`
drew "Ru" cut under the button where desktop Gecko drew "R…". The guess was that GeckoView on Android draws text 1–2
px wider, and that this is behind the whole "ellipsis cuts at another character" family (#1070): `device-known.json`
held 224 `text-cut` checks, and the 2026-11-30 run (46671479930) 250 "cut differently" problems. If Gecko's Android
font backend measured text another way, Vitro could measure the same way.

## How we got here

Three explanations were on the table: Gecko's FreeType backend hinting advances to whole pixels on Android, a font
size scaled or rounded on the way (the device's font scale, font inflation), or different shaping (kerning, HarfBuzz
features, another font). Reading Gecko first narrowed them. On Android, `gfxAndroidPlatform::FontHintingEnabled()`
is false (gfxAndroidPlatform.cpp:386-400, FIREFOX_159_0_RELEASE), so `gfxFT2FontList` loads faces with
`FT_LOAD_NO_AUTOHINT | FT_LOAD_NO_HINTING` (gfxFT2FontList.cpp:220-222), and `ShouldRoundXOffset` is then false:
advances come from FreeType's `linearHoriAdvance`, unhinted (gfxFT2FontBase.cpp:723-730, `GetFTGlyphExtents`).
`RequiresLinearZoom()` is true on Android (gfxAndroidPlatform.cpp:410-418), so `ShouldHintMetrics()` is false and
`GetRoundOffsetsToPixels` asks the shaper for no pixel rounding at all (gfxFont.cpp:1070-1106). That's the same path
desktop Linux takes with light hinting, and it left nothing for hinting to explain. So the next step was measuring
inside GeckoView rather than reading more.

The first measurement killed the hypothesis: in a plain page on the emulator, GeckoView measures "Bins go out tonight"
at 14 px as 176.025 device px, and "R" + "…" as 27.00, the same as desktop Gecko. Every glyph advance it reported was
a multiple of 0.025 device px, which is one app unit at density 1.5 (Gecko's 60 per CSS px, 40 per device px). That
pointed at the shaper's own rounding, `floor(appUnitsPerDevUnit · advance + 0.5)` for each glyph
(gfxHarfBuzzShaper.cpp:1700-1702), and the rule below came out of it.

If the text isn't wider, the box must be what differs, or the cut must be decided differently. The device run's
dumps for the text row were the clue: the web probe said GeckoView showed "Bins go out tonight" whole and not
ellipsized, while the screenshot of the same run showed "Bins go out tonig…". With the probe's character rects and
the box it reads (a local, uncommitted debug field), the box at w324 is 176.000 device px (HA gives `.name` and
`.text` `flex: 1` each, hui-text-row.ts) and the text 176.025: one app unit over. Gecko's `TextOverflow` draws the
marker for any overflow, `lineRect.IEnd(mBlockWM) > contentArea.IEnd(mBlockWM)` in app units (TextOverflow.cpp:539-544,
with the pixel-snapping allowance only for a box that can scroll sideways, :291-294 and :529-537). The probe
(`tools/vitro-parity/lib/devicepage.mjs`) treats a line as cut only when a character ends more than 0.5 CSS px past the
edge, and keeps a character before the marker while it ends within `edge - marker + 0.5` CSS px. That slack hides this
cut, and it also keeps one character too many in lines that GeckoView does cut.

The button row is a box, not a text, difference: GeckoView's name box there is 26.75 device px (154.00 to 180.75),
too narrow for "R" (12.95) and the marker (14.15), so Gecko draws no marker and clips "Ru" (`MeasureCharClippedText`).
Desktop Gecko had a 28.75 px box. That row belongs with the button's border in the special rows' work.

## The rule

GeckoView's width of a run of text at density d, in device px, with `au = 60 / d` app units per device px:

1. The size FreeType sets is the CSS size × d in 26.6 fixed point: `floor(size · d · 64 + 0.5) / 64`
   (gfxFT2FontBase.cpp:54-61, `FT_Set_Char_Size`). 12.6 CSS px is 18.90625 device px, not 18.9.
2. Each word, and each space, is shaped on its own (Gecko's word cache), so there's no kerning across a space.
3. Each glyph's unhinted advance, kerning included, is rounded to app units: `floor(au · advance + 0.5)`.
4. The width is the sum of those, divided by `au`.

`text-overflow: ellipsis` then works in the same app units with no slack: the line is cut when its width is greater
than the content box, and a character stays when its right edge is at or before `box − marker`, where the marker is
"…" measured by the same rule (14.15 device px for 14 px Roboto at density 1.5).

| Measurement (2026-12-01, verified) | Strings | Within 0.001 px | Worst |
|---|---|---|---|
| The rule from the font file (HarfBuzz, steps 1–4) | 280 | 278 | 0.025 px (1 app unit) |
| The rule on Android's own glyph widths (`Paint.getTextWidths`) | 280 | 222 | 0.275 px |
| Android's sum, no rounding (Vitro now) | 280 | 0 | 0.31 px |
| Desktop Gecko, "Bins go out tonight" and "R…" at 14 px | 2 | 2 | 0 |

The 280 strings are 20 strings (names from the corpus, digits, "WWWWWWWWWW", "iiiiiiiiii", kerned pairs such as
"AVAVAVAV" and "To", a pangram) at 12, 12.6, 13, 14, 16, 20 and 24 CSS px in Roboto 400 and 500. A sample:

| String, Roboto 400 | GeckoView | Rule | Android's sum | Android, `measureText` |
|---|---|---|---|---|
| "Bins go out tonight", 14 px | 176.025 | 176.025 | 175.980 | 176 |
| "Run", 14 px | 36.125 | 36.125 | 36.12 | 37 |
| "Living Room Temperature", 14 px | 239.425 | 239.425 | 239.40 | 240 |
| "0123456789", 14 px | 118.000 | 118.000 | 118.008 | 119 |
| "iiiiiiiiii", 12.6 px | 46.000 | 46.000 | 45.938 | 46 |
| "Bins go out tonight", 12.6 px | 158.500 | 158.500 | 158.375 | 159 |

Android's glyph widths are the font's advance at the exact size, truncated to 1/256 px, so the rule on them misses
where that truncation or the 26.6 size moves a glyph across half an app unit. The last two of the 280 are one app unit
off on the pangram-like "Living Room Temperature" at 12.6 px, which looks like a HarfBuzz version difference in a kern
value (the host's uharfbuzz 0.51.1 against GeckoView 159's).

## What we tried

1. **Read Gecko's Android font path** (2026-12-01, read): gfxAndroidPlatform.cpp, gfxFT2FontList.cpp,
   gfxFT2FontBase.cpp, gfxFT2Fonts.cpp, gfxFont.cpp, gfxHarfBuzzShaper.cpp at FIREFOX_159_0_RELEASE. No hinting, no
   pixel rounding of advances on Android; app unit rounding per glyph in the shaper.
2. **GeckoView against Android in one plain page** (2026-12-01, verified): `TextAdvanceProbe` on the emulator.
   ```
   $ python3 tools/vitro-parity/text-advances/serve.py 18431 out 'Roboto|sans-serif' &
   $ adb reverse tcp:18431 tcp:18431
   $ adb shell am instrument -w -e page http://127.0.0.1:18431 \
       -e class dev.glassworks.engine.vitro.device.TextAdvanceProbe \
       dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner
   OK (1 test)
   ```
   `devicePixelRatio` 1.5, user agent `Mozilla/5.0 (Android 10; Mobile; rv:159.0) Gecko/159.0 Firefox/159.0`. The
   page's `local()` Roboto is the system file, the same one Vitro draws.
3. **The rule against the measurements** (2026-12-01, verified):
   ```
   $ /tmp/hb/bin/python -I tools/vitro-parity/text-advances/predict.py out/web.json out/android.json fonts
   280 strings. Rule from the font: 278 exact, worst 0.025 px. Rule on Android's widths: 222 exact, worst 0.275 px.
   ```
   Shaping whole strings instead of word by word missed "Living Room Temperature" at every size (by 0.35–0.7 px, the
   kerning of a space with the next capital); the size in 26.6 fixed point fixed the 12.6 px rows, which were up to
   0.15 px narrow at 18.9 px.
4. **The two rows in the device run, with the probe's box** (2026-12-01, verified): `device.sh --cases
   's-row-text-icon-mdi-lamp,s-row-button-action_name-go' --no-compare` with a local debug field in the probe's
   text dump (the box's edge, the marker's width, each character's rect; not committed).

   | Card | Box | Text | GeckoView draws | Probe reads |
   |---|---|---|---|---|
   | `w324/s-row-text-icon-mdi-lamp` | 1374.000–1550.000 | 1374.000–1550.025 | "Bins go out tonig…" | "Bins go out tonight" |
   | `w498/s-row-text-icon-mdi-lamp` | 1373.675–1549.700 | 1373.675–1549.700 | "Bins go out tonight" | "Bins go out tonight" |
   | `w150/s-row-button-action_name-go` | 154.000–180.750 | "R" 12.95, "…" 14.15 | "Ru", clipped | "R…" |

5. **The "cut differently" family** (2026-12-01, verified): every case with a "cut differently" problem in run
   46671479930 (137 cases, 31 screens in 1006 s), on the emulator with the same debug field. For each one-line text
   that overflows its box, Gecko's rule, applied to the probe's character rects and box in app units, gives what
   GeckoView keeps; each of the 250 problems in the CI run was then checked against it.

   | "Cut differently" problems in run 46671479930 | All | Web keeps one character more |
   |---|---|---|
   | The probe's slack: GeckoView draws what Vitro draws | 40 | 37 |
   | The probe reads GeckoView right; Vitro differs | 79 | 26 |
   | Not measured: more than one line, or the web text differed in this run | 130 | 0 |
   | No character fits before the marker (clipped) | 1 | 0 |
   | Total | 250 | 63 |

   Seven of the probe's misses, checked by eye in the web screenshot, all draw what the rule says: "Kitchen Pen…"
   (probe "Kitchen Pend…"), "Hallway T…" ("Hallway Th…"), "Route…" ("Router…"), "Due tod…" ("Due today"),
   "Ceiling fan S…" ("Ceiling fan Sp…"), "Stair …" ("Stair L…"), "Armed · night, every door …" ("… door a…").

   Of the 26 real one-character differences, the three glass-theme tiles ("Kitchen Pe…" against Vitro's
   "Kitchen P…") are Android's ceiled marker (below): 0.35 px left before a 19.225 px marker, inside the 0.775 px it
   loses to `ceil`. The others ("Livin…" in the history graph's legend, Mushroom's "Upstairs Gu…" and "Bedroo…") have
   0.35–1.35 px left, more than the window, so Vitro's box is narrower there; that's layout, not text measurement.
   Most of the other 79 are layout too (an alert's state line Vitro shows and HA doesn't, layout-card tiles at
   another width).

## Android 10's ellipsis, for the Vitro side

Vitro's one-line texts are Android `TextView`s with `ellipsize = END`, and Android 10 decides the cut like this
(**read**, android-10.0.0_r47):

- `BoringLayout.isBoring` ceils the line's width (BoringLayout.java:366), and `TextView` keeps the line whole when that
  fits the box. "Bins go out tonight" is 175.98, which ceils to 176 and fits a 176 px box, so Vitro shows it whole
  where GeckoView (176.025) cuts it.
- When the text is cut, `StaticLayout.calculateEllipsis` and `TextUtils.ellipsize` reserve `paint.measureText("…")`
  for the marker (StaticLayout.java:1073, TextUtils.java:1337), and `Paint.measureText` ceils (Paint.java:2179, 2188):
  15 px where Gecko reserves 14.15. A character whose right edge falls in the 0.85 px between `box − 15` and
  `box − 14.15` stays in GeckoView and goes in Vitro.

Both are small windows, and both point the same way: Vitro decides with Android's float widths and a ceiled marker
where Gecko decides with app units. A port is a one-line `TextView` that decides with the rule above (app unit widths
from `getTextWidths`, the box in app units, the marker by the same rule). It isn't in this change, because the device
run can't judge it yet: with the probe's slack, the web dump says "Bins go out tonight" where GeckoView draws
"Bins go out tonig…", so Vitro drawing the cut would move the failure from the weight check to the text check instead
of clearing it.

## Result

- GeckoView's text isn't wider than desktop Gecko's or Android's; the rule above gives its widths to the app unit.
- The probe's 0.5 CSS px of slack (`devicepage.mjs`: `c.r.right > ell.right + 0.5` for a cut line,
  `limit = ell.right - ell.width + 0.5` for the characters kept) makes the web dump disagree with GeckoView's own
  screen. It's behind 40 of the 120 "cut differently" problems measured, 37 of the 63 where the web kept one
  character more, and Vitro is right on those cards. The fix belongs in the probe: compare in app units (`Math.round(x * 60)`), with no
  slack, as `TextOverflow.cpp` does. Five open PRs touch the probe, so it's left to that work.
- After the probe follows Gecko, the remaining Vitro differences are the two Android 10 windows above, and a Vitro port
  of the rule can be judged.

## How to reproduce

`tools/vitro-parity/text-advances/serve.py`'s header has the steps for the plain page; `predict.py`'s header has the
HarfBuzz setup. The fonts come off the emulator (`adb pull /system/fonts/Roboto-Regular.ttf`) and stay out of the
repo. The device run's side is `tools/vitro-parity/device.sh --cases … --no-compare` (README.md, "On the device"),
with an emulator and an adb server of your own.

## Open questions

- Whether HarfBuzz's version explains the last app unit on "Living Room Temperature" at 12.6 px.
- Vitro's box for a text can only be whole pixels, while GeckoView's often isn't (the button row's 26.75 px, the w498
  text row's 1373.675). A port of the rule fixes the text side; the box side stays a pixel apart in places.
