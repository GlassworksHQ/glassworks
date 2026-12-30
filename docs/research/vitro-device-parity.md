---
topic: method
evidence: verified
---

# Vitro parity on the device: which of the host harness's differences are real, and why the device run judges alone

**Status (2026-11-29): working, and the device run is the visual judge.** It draws HA's frontend in GeckoView and Vitro
on one API 29 emulator, every card at four card widths (150, 324, 498 and 672 CSS px) on one canvas, tied to no panel,
and fails on a difference its known list (`device-known.json`) doesn't link to an issue. The host harness (Chromium
against Robolectric) checks structure only. The 2026-11-28 slice below is how we learned the host's pixels and text
couldn't be trusted; [The device run as the judge](#the-device-run-as-the-judge-2026-11-29) is the redesign.

Device: Android emulator, API 29 `google_apis` arm64-v8a with SwiftShader (this Mac); CI runs the API 29 `default`
x86_64 image with `swangle_indirect`. 1620×8100 px at 240 dpi since 2026-11-29 (1440×3600, the S1's width, before).
Tools: `tools/vitro-parity/device.sh`, `device.mjs`, `lib/batches.mjs`, `DeviceParityReportTest`.

## Question

The host parity harness compares HA rendered in desktop Chromium with Vitro rendered in Robolectric on the computer.
On the Laundry card it showed Vitro's text 7–16% heavier than HA's. On the Pixel Tablet, the same dashboard in
GeckoView and in Vitro matched in color, with text weight within 1–2%. Which of the harness's differences would a
panel show, and which does it invent or hide?

## How we got here

Neither side of the host harness is what a panel draws. Robolectric rasterizes text with the host's font engine, not
Android's, and Chromium cuts long text by its own rules, not Gecko's or Android's. An emulator runs Android's own
HWUI, Skia, Minikin and Roboto, and GeckoView is the web engine the panels run. So both engines on one emulator,
read the same way, give a like-for-like comparison. API 29 is the S1's Android 10. SwiftShader instead of a GPU
matters little, because Skia rasterizes text on the CPU either way.

The first CI run drew every screen, but the web side never answered the probe. The test web extension's content
script ran (it hid HA's header), but a `browser.runtime.connectNative` port from it never reached the app in the
test APK. Logging showed no `onConnect` for the web session at all. Its only port messages came from Vitro's own
synthetic port (`dashboards`, `ready`, `haTheme`). Instead of chasing GeckoView's messaging, the page now fetches
probe requests from the driver's control server and posts the answers back over HTTP. The next run answered in
5.7 s.

A clock bug showed up in the screenshots: they said "Good evening", but the fake's instant is 10:08. Toybox `date`
on Android 10 ignored `date @<epoch>` without failing. The driver now sets `MMDDhhmmCCYY.ss` in UTC and checks it.

The first gate numbers flagged every text, because Gecko and Android place glyphs at different subpixel offsets:
text runs differ by a median 0.5 px across and 0.8 px down (246 runs). The text gates already judge text exactly
(characters, ellipsis, lines, weight, width), so ink share and shape now leave text boxes out.

## What we tried

1. **The slice on the device** (2026-11-28, verified): 60 cases (long-name and unavailable tiles, entities rows,
   Mushroom cards and their unavailable states, two dense dashboards) on 7 screens, 105 s, one app start, no
   crash. Every screen had the same number of card slots on both sides.
   ```
   $ ANDROID_SERIAL=127.0.0.1:5641 tools/vitro-parity/device.sh --cases '<the 60 ids>' --host-report <host report>
   device parity: 7 screens in 105 s, 1 app start(s), 0 card(s) failed on their own
   ```
2. **The same cases on the host** (2026-11-28, verified): `VitroParityHarnessTest -PvitroParityFrames=s1`, whose
   crops `DeviceParityReportTest` scored with the same gates.

## Result

| | Host (Chromium vs Robolectric) | Device (GeckoView vs Vitro) |
|---|---|---|
| Worst text weight per card, median (p10, p90) | **+10.7%** (+9.0%, +15.4%) | **−2.7%** (−4.7%, +3.1%) |
| Cards past the ±6% weight gate | 58 of 60 | 1 of 60 |
| Cards the host flags that are clean on the device | 10 (`tile-sensor`, `tile-climate`, `tile-person`, `tile-timestamp`, `tile-state-content`, `tile-name-parts`, `mushroom-entity`, `mushroom-light-on`, `entities-timestamp`, `m-mushroom-chip-entity-sensor-unavailable`) | |

Real on the device:

| Difference | Cases | Host harness |
|---|---|---|
| The ellipsis cuts at another character: `Hall…` / `Hallw…`, `Reading…` / `Reading N…`, and `Reading …` with a space in the vertical Mushroom card (#1070) | `tile-light`, `m-tile-vertical-light-long-name`, `m-mushroom-entity-vertical-sensor-long-name` | Accepted as drift in `baseline.json` (`tile-light`), or not seen |
| An unavailable tile loses its icon's background circle (#1071) | `m-tile-fan-unavailable`, `-light-`, `-switch-` | Hidden as "sub-pixel text" in `baseline.json` (`m-tile-fan-unavailable`) |
| Mushroom unavailable: no "?" badge and no control track, content centered | `m-mushroom-number-…`, `-select-`, `-climate-` | Open (owner #1033) |
| Mushroom climate unavailable reads `unavailable`, HA `Unavailable` | `m-mushroom-climate-climate-unavailable` | Open, under the badge entry |
| The weather chip reads `Unavailable`, HA `Unavailable ⸱ Unknown` | `m-mushroom-chip-weather-unavailable` | Open |
| Entities rows: a dimmed light's icon at full color, an unavailable light's icon blue with its toggle enabled; an unavailable binary sensor's icon blue | `m-entities-light`, `m-entities-binary-sensor` | Open for lights; binary sensor not seen |
| Text ink 3–4% wider in Vitro on some runs (`Unavailable` +3.1%, `Office Blind` −3.6%) | most tiles | Not measured. Small, consistent: probably letter spacing |

`mushroom-person` is an island on the device (a `WebIslandCardView`): GeckoView draws it inside Vitro, so its texts
aren't views and its text gates are skipped.

## How to reproduce

`tools/vitro-parity/README.md`, "On the device", has the setup. It touches only the emulator it's given (it refuses a
real device), and that README lists what the run changes there and how to put each setting back. The slice above, on
an API 29 emulator, with its own adb server (USB and mDNS off):

```sh
SLICE='d-mushroom-dense,d-sections-home,entities,entities-controls,entities-name-parts,entities-secondary-info,entities-special-rows,entities-timestamp,m-entities-alarm,m-entities-binary-sensor,m-entities-fan,m-entities-light,m-entities-sensor,m-entities-switch,m-mushroom-alarm-alarm-control-panel-unavailable,m-mushroom-chip-entity-sensor-unavailable,m-mushroom-chip-weather-unavailable,m-mushroom-climate-climate-unavailable,m-mushroom-cover-cover-unavailable,m-mushroom-entity-sensor-long-name,m-mushroom-entity-sensor-unavailable,m-mushroom-entity-vertical-sensor-long-name,m-mushroom-fan-fan-unavailable,m-mushroom-light-light-long-name,m-mushroom-light-light-unavailable,m-mushroom-number-number-unavailable,m-mushroom-select-select-unavailable,m-tile-alarm-control-panel-unavailable,m-tile-binary-sensor-unavailable,m-tile-cover-unavailable,m-tile-fan-unavailable,m-tile-light-long-name,m-tile-light-unavailable,m-tile-lock-unavailable,m-tile-number-unavailable,m-tile-select-unavailable,m-tile-sensor-long-name,m-tile-sensor-unavailable,m-tile-switch-unavailable,m-tile-vertical-light-long-name,m-tile-weather-unavailable,mushroom-chips,mushroom-climate,mushroom-cover,mushroom-entity,mushroom-light-on,mushroom-person,mushroom-template,mushroom-title,tile-climate,tile-cover,tile-fan,tile-grid-clamped,tile-light,tile-name-parts,tile-person,tile-sensor,tile-state-content,tile-timestamp,tile-vertical-hide-state'
./gradlew :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' -PvitroParityFrames=s1 \
    "-PvitroParityCases=$SLICE" -PvitroParityOut=/tmp/host-report          # the host harness, for the same cases
ANDROID_SERIAL=<the emulator> tools/vitro-parity/device.sh --cases "$SLICE" --host-report /tmp/host-report
```

The corpus has grown since (#1057's `s-*` cases, HA's 2026.12 frontend), so a rerun now measures today's references.
These are the 2026-11-28 tools: since the redesign below, `device.sh` takes neither `--host-report` nor
`--frames`, and draws every card at four widths instead of the S1's.

## The device run as the judge (2026-11-29)

### Question

The slice above showed the host harness can't judge how a card looks: Robolectric's text is heavier than any device
draws it, and Chromium cuts long text by its own rules. Its answer was a growing list of exceptions: `baseline.json`
held 85 entries of drift that was really the two hosts' rendering (38 of them island pages drawn by CI's Linux
Chromium, #1107), and `open.json` 139 entries that only a pixel or region check had found. The maintainer's decision
(2026-11-29): comparing against an S1, a Mirror or a tablet is performative, and exceptions for how one engine renders
text are finicky. What matters is that a card renders the same in Vitro as in Home Assistant whatever the device. So:
compare against Android rendering, tie nothing to a frame or an Android version, and make the device run the visual
judge, with a known list of real bugs only.

### How we got here

The split follows from what each half can see truly. The host sees structure the same as any device would (where a
card sits, how many there are, which texts it holds and at what size), so it keeps those checks and drops its pixel,
ink, region-color and text weight/width gates. The emulator sees what Android draws, so it judges everything visual,
and since both engines draw on the same Android, nothing it finds is platform drift.

Without a frame, the run needed another reason for its card sizes. A card's layout changes with its own width, not
the screen's, so the run draws every card at a spread of widths chosen from where layouts change. We read every width
breakpoint from HA's frontend (2026.12) and the pinned community cards (`offsetWidth`, `clientWidth`, container
queries): the weather forecast at 180, 300 and 375 px, the media control card at 300 and 350, entity rows at 300, the
energy period selector at 275 and 425, the thermostat dial at 130, 190 and 250, the calendar at 870. The aim was one
width in each band that matters, each at least 20 px from every breakpoint.

The first layout put a case's four widths in one row of a 37-column Sections view on a theme that pins the columns
to 32 px. HA drew it (40 slots for 10 cases), but two things ruled it out. A section of span n is a 12n-column grid
with 8 px gaps, so a span-5 section needs 472 px of gaps alone, and its card overflowed under its neighbours.
At the time, Vitro also handed views with `max_columns` over 6 to HA's frontend (#3378),
so the driver split every screen down to single cards. Six columns with spans 2/3/4/6 failed the same way: the rule
caps a section's `column_span` at 4. Within six columns and four-column sections the widths are a series of one
step, so the run uses a 150 px column with 24 px gaps: 150, 324, 498 and 672 px. These are HA's own common widths as
well: a half-width tile in the narrowest column (156), a full card there (320), a full card in the default column (500)
and a card two columns wide. Three cases' twelve sections fill five whole rows.

The canvas is then narrow (six columns, 1068 CSS px) and as tall as the emulator draws: 2700×6000 px and 1620×8100 px
drew, but a 1140×12000 px window came out black (every pixel 0, no card in 42 s), past the GPU emulation's texture
size. At 1080×5400 CSS px and density 1.5 the corpus plans into 124 screens.

Islands came out blank on the new canvas: every island slot one flat color (pixel standard deviation 0.0, against
about 51 for HA's render of the same card). Vitro's page says it's ready once its views are laid out, but each island
is a web page of its own that loads its card's code and draws later, and a blank island is as stable as a drawn one,
so two identical screenshots captured it empty. The run now waits, after Vitro is ready, until every island slot
shows more than a flat fill (up to 20 s).

Three more things made the first full runs slow or wrong, each fixed in the driver:

- **The test app ran out of heap.** The result carried its screenshot as base64 inside the JSON it posted, a few
  times the PNG's size in strings; on the local `google_apis` image (a 48 MB growth limit) that threw
  `OutOfMemoryError` in `JSONStringer` on the tall canvas. The screenshot now goes up raw in a request of its own, and
  the driver raises the image's growth limit to its heap, as CI's `default` image has it.
- **Screens with too many islands went to HA's frontend.** Vitro hands a view with more island pages than its budget
  (12 on a device with 2 GiB or more, `IslandBudget.LARGE`) to HA's frontend, and the driver then split the screen in
  halves until each card was alone: 58 such cascades in one run, about two thirds of its screens. A screen now holds 12
  island pages at most, and an island card is drawn at 150 and 498 only (an island runs the card's own code, so its
  width behaviour is the card's).
- **One card sent its whole screen to HA's frontend.** Vitro logs why (``Vitro doesn't draw a row
  `custom:auto-entities` matched…``); the driver reads that line and gives the cards it names a screen of their own at
  once, instead of halving.

## What the full run found (2026-11-29)

### Calibrating the gates

The first full run on the new layout (6,193 cards) failed 3,860 on gates set from the 60-card S1 slice. Most of them
were the two engines rasterizing the same icon: Gecko draws HA's icons from SVG, Android from its vector paths, and a
narrow card's icon is a large share of its ink. The run's own distributions set the device gates (verified 2026-11-29,
on `/tmp/gw-vp-full`'s report):

| Gate | Before | After | Why |
|---|---|---|---|
| Shape (worst square's SSIM) | ≥ 0.80 | ≥ 0.50 | Two groups: another shape under 0.2 (910 cards), the same shape antialiased 0.6 and up; 131 between 0.2 and 0.5 |
| Ink share | ≤ 5% | ≤ 15% | Icon edges alone reach about 15% of a narrow card's ink (a lamp, a fan, the date card's digits, checked by eye) |
| Region color | none | Δ ≤ 0.05 | A 16 CSS px square's mean color catches a small icon in the wrong color even when most of the card matches. |

Text weight and width keep their gates: below their breaks (about ±12% weight, 6–10% width) sat Vitro's own
typesetting, which #1156 then fixed (width failures went from 756 cards to 118 on the next run). Runs of one to three
glyphs get a weight gate that fits their size (±24/12/8%), where #1156 found identical crops failing ±6%.

### The run the known list comes from

On this branch merged with exp/vitro after #1185, #1187, #1200, #1214 and #1215, with the calibrated gates and every
readiness fix below (verified 2026-11-30, `/tmp/gw-vp-final`): 151 screens in 97 minutes on one emulator, 0 screens
failed. `t-*` transitions are skipped (#1187): the device run draws their state before the change on both sides, so
their results say nothing. Four cards that errored were drawn again and matched; two cases fixed by #1214 and #1215
(`s-mushroom-fan-entity-unset`, `route-tile-double-tap`) were drawn again after the merge.

| | Cards |
|---|---:|
| Drawn | 5,123 (1,396 cases) |
| Differing (in the known list) | 1,476 (601 cases): 1,107 past a gate by the clear margin, 369 nearer it |
| Unsettled (moved, an island that never drew, a live camera): not judged | 101 |
| Differing only at the 150 px width | 213 cases |
| Text only (text, weight, width) | 487, of which 56 only cut at another character |
| Look only (ink, shape, region, size, card count) | 653 |
| Both | 336 |
| A shape under SSIM 0.2 (another shape, or a card drawn blank) | 496 |

By check: ink 780, shape 557, region 530, weight 397, size 378, text cut 233, text missing 191, other characters
165, extra text 127, line count 79, width 63, card count 8. By width: 558 at 150, 299 at 324, 334 at 498, 275 at 672,
10 whole views.

The ten card types with the most differing cards (not counting cards that differ only in text weight or width):
Entities 132, Mushroom chips 101, Statistics graph 100, History graph 80, Weather forecast 76, Tile 65, Mushroom in an
island 48, Calendar 48, Glance 41, Logbook 32. One issue per card type (maintainer, 2026-11-30) makes 90 families:
5 of text weight or width across card types, already filed (#1109, #1110, #1116, #1121, #1128; 320 cards), and 85
card types (1,051 native cards, 105 in islands) whose issue CI's reporter files after the merge, closing 97 older
per-check issues as their duplicates. Until then, the list's 3,508 checks read `"pending"`. After the CI fixes below (the size gate, the glance and lamp-chip offsets listed at every width) and #1247's graphs drawn again, the list holds 1,567 cards and 3,506 checks.

The narrowest width finds the most: at 150 px HA's own layout often runs a name into its value (an entities row's
"Frid3.4 °C") where Vitro cuts it with an ellipsis. That is a real difference, and the reason the width is in the set.

### A gate CI and a desk agree on (2026-11-30)

The first CI run of this design (46351740914) flagged cards the local run hadn't, mostly in two screens of shard 0 and
a few others. Read from its artifacts (verified 2026-11-30):

| What CI showed | Why | Now |
|---|---|---|
| A whole screen's web capture near black (mean luma 17), its cards laid out in the page | GeckoView's surface not composited when two identical (black) screenshots said "stable" | A flat capture while the page holds cards is taken again, then the screen is drawn once more, then it's an error |
| A dark batch drawn light by HA, dark by Vitro | Every screen opens a new tab on the same origin: HA read the previous screen's `selectedTheme` before the extension wrote this one's | The extension sends HA's `settheme` until HA's state has the screen's mode; the web side waits for it |
| Islands blank at 20 s ("2 of 4 drawn after 20,878 ms") | CI's emulator draws islands slower | 40 s. A card whose island page draws nothing where HA's card shows more is unsettled, not judged. One whose island wasn't drawn at the capture gets its screen drawn once more, then couldn't be compared (#1442, below) |
| A Bubble Card's name at another point of its scroll | An animation | A card that changed between the last two screenshots is unsettled |
| HA's page half drawn: no icons, no graph lines, no forecast, cards still empty (shard 1 of run 46360459892: 42 cards on one screen; locally shard 0's `m-light-*` and `s-date-*`) | HA loads icons, charts and some cards in lazy chunks and holds still meanwhile: two equal captures 400 ms apart called it stable | The probe counts icons not drawn, Lit updates queued, undefined elements and charts not drawn; the web side waits for each to reach 0 (or hold 3 s), at least 5 s, then three equal captures a second apart. Shards 0 and 1 locally: 0 regressions, twice the same counts |
| Vitro's cards 23 px off their crops, under an island still sizing itself (shard 10 of run 46374659283: the Glass tiles, the Mushroom chips) | The dump of where the cards are was read after the stable screenshots, and an island that grew in between moved every card below it | Each screenshot is taken between two dumps, and counts only when both agree with each other and with the last round's; the report pairs the screenshot with that dump |
| `clock` and `clock-date` texts, and a quiet sensor graph's ink, differing at some widths only (run 46393481695) | The clock was set to the fake's instant when each engine started a screen; HA's page now settles for up to a minute, so one side read 10:09 and the other 10:08, and a graph's time axis moved with it | The clock goes back to the fake's instant right before each engine's capture |
| Mushroom fan and sensor cards' captures one flat color on the web side, called blank and failed as an error | A blank capture was any flat one, but a card HA draws as nothing leaves HA's own background, which is flat too | Blank is only the pure black or white the page opened with |
| A live camera card's picture different on each side | Two streams never show the same frame | A `camera_view: live` card is unsettled, not judged |
| 41 chip and heading cards in one shard 10 screen at ink near 100%, their Vitro crops empty (run 46420839844, job 141855410541) | Vitro's dump and screenshot were from different moments: the dump had the islands at their final 60 px, the screenshot still showed them at their placeholder height, so every card below sat about 930 px lower than its crop. On CI's emulator the render thread lagged the layout, and two equal stale screenshots between two equal dumps passed as settled | Each Vitro screenshot waits for a frame the window commits after the dump before it (`registerFrameCommitCallback`, API 29); a round with no fresh frame within 5 s isn't settled |
| Five cards in one shard 0 screen (b000b: `button` at w498 and w150, the Bubble Card button, separator and empty column) at ink near 100%, each crop about a card off (run 46492000414, job 142162439104) | Vitro's window handed the screen no frame after its last layout: the Bubble Card slider's island had grown from its placeholder, the dumps (in agreement) had every card below it where it now sits, and the screen still showed them about 160 px higher. All 16 rounds waited out the 5 s frame wait, and the last screenshot went with the last dump anyway: the check made the screen "not stable" but still judged its crops | The run records whether its capture followed a fresh frame (`framed`). An unframed Vitro capture gets a forced layout pass and a 15 s wait for a frame; still unframed, the driver draws the screen again in halves until the card that stops the frames is alone, and the report marks a card left unframed unsettled with the reason and prints a warning naming it, instead of judging another card's pixels. **Untested** on CI until the next run |
| The split, **verified** on CI (2026-12-01): screens with no frame found their cards, and two shards still ran out of time (#1199's run 46563483858 shard 6 at 40 min; #1285's run 46575090724 shard 10 at 50 min; #1317's run 46588856955 shard 9 at 50 min even with 10 redraws, 14 unframed screens) | Each unframed capture waited out all 16 rounds (about 110 s), and some screens have many such cards: on #1285's shard 10 every glass-theme tile in a container (`x-horizontal-stack-tile-plain-glass`, `x-layout-card-tile-*-glass`, `x-sections-tile-plain-glass`) stopped Vitro's frames, so the halving went down to each card. The other cards that did it were the playing media control cards (`media-control-playing`, `s-media-control-*`) | Three frame waits in a row that time out end the capture early (about 35 s), the shard gets 60 minutes, and a shard spends at most 6 redraws on unframed screens; past that, a screen's cards stay unsettled and the log says so. Why those cards stop the frames is a Vitro bug of its own (its issue), **untested** beyond CI's logs |
| #1446's run 47106823343 shard 10 at its 60-minute limit: screens b070 (12 cards, five `custom:auto-entities` cases) and b118 drawn again over about 25 screens, while the same shard on B0 (run 47094986531) named the auto-entities cases at once and finished in 26 minutes (#1447) | The emulator was slow throughout (web renders about 32 s against 26 s), and no reason for a hand-over to HA's frontend was read in the whole shard. The read was `logcat -d -t 2000` with a 15 s timeout: on a slow emulator it can time out, and, if logd applies `-t` before logcat's tag filter (likely, **untested**), a busy screen's Gecko lines can push Vitro's out of the last 2000. With no reason, the driver halved each screen down to every card, about 45 s a screen | (**read** from the code and CI's logs, 2026-12-03; the fix is **untested** on CI) The read (`lib/culprits.mjs`) takes the main buffer's whole content since the app started (it's cleared at each start), filtered by Vitro's tag, and reads once more with 30 s when the first read times out or has no line for the screen. With no line read, each case whose card decides at run time (`custom:auto-entities`) gets a screen of its own, and the warnings say which path was taken. Halving is capped per original screen (6 halvings or 10 minutes): past that, the part's cards are unsettled in the manifest (`unsettled`), and the report lists each card-width as unsettled with a warning |
| `clock` "08" against "09", a Bubble Card's "36 minutes ago" against "35" (shards 1 and 7 of the same run) | Both screens never held still, so each side's 16 rounds ran half a minute past the pin, and the minute turned on one side only | After the rounds, the clock is pinned again and the capture taken once more 1.5 s later, on both sides, kept if the layout is the one the rounds paired |
| "size Δ3.0 px" on cards whose boxes were 0.7 px apart | Inside `buildList`, a bare `size` was the list's own size: any card failing three other gates also failed size, and a card off only in size never did | The card's own size. This drops 188 false size checks and finds 43 cards whose box really is 2.7 CSS px off (4 device px), plus `s-alert-vertical-true` at 16.7 px (#1101) |
| `s-glance-show_icon-true` at w498, ink 21.1% on CI, 11.7% here | Real: every glance card is 2 px taller in Vitro (203 against 201) with its content about 1 px lower, on both machines; how much ink that makes depends on sub-pixel placement, so it lands on either side of the 15% gate | Listed: every glance case at every width with the offset, under the Glance card type's issue. The same holds for the lamp chips (`s-chip-*-icon-mdi-lamp`): every chip is 1 device px taller in Vitro, and the lamp's ink swings between 11.6% and 28% with sub-pixel placement, here as on CI. `ha2611-sensor-graph-quiet` too: its ink failed at w672 (38.2%) on one CI run and at w498 (28.9%) on the next (run 46492000414, shard 11), so it is listed at all four widths |
| Entities rows at w150 reading "…" on the web where GeckoView shows "Ru" (found by the Entities work, #1269) | The probe modelled Blink's ellipsis: where not even one letter fits before the "…", GeckoView draws no lone ellipsis but the first letters, clipped at the padding box | The probe does the same. Drawn again on the Entities and row cases (2026-11-30): no new difference; the rows that differ now are already listed, and #1269 makes Vitro draw the letters too |
| A "°" 55% heavier | A single glyph's ink is a few pixels' noise | Runs under 6 CSS px of ink aren't weighed |
| The same card failing other checks than locally (`s-media-control-base`: shape here, ink, shape, region and size there) | Which checks a differing card trips moves near the gates | A listed card is known whatever it fails; an unlisted one fails only past a gate by 1.3× |

### Time

| | Cards | Screens | One emulator | A CI shard |
|---|---:|---:|---:|---|
| The S1's width (before) | 1,185 compared | 157 | about 40 min of drawing | 10–14 min a job, 12 shards (measured on CI) |
| Four widths (after) | 5,123 compared | 151 | 97 min (this Mac, under other sessions' load) | about 13 screens, 12 shards (CI measures it) |
| A pull request's selection (2026-12-01) | the cases its change can affect, plus 5 smoke cases | about 1 per 9 cases | | 1 shard per 120 cases, 12 at most; none when nothing drawn changed |

Twelve shards on every pull request didn't fit the runner pool: on GitHub's Free plan an organization runs at most 20
jobs at once, and each pull request into `exp/vitro` added the 12 device shards to about 13 other jobs. With 8 or 9
open on the night of 2026-11-30, 122 jobs were queued, and shards waited 95 to 123 minutes to start, then ran for 12
to 27 (a push run's, 2026-12-01: 12 to 45). Most of those pull requests changed a few card types. Since then a pull
request draws only what its change can reach (`tools/vitro-parity/affected.py`, [On a pull
request](../../tools/vitro-parity/README.md#on-a-pull-request)); pushes to `main` and `exp/vitro` and the nightly
still draw the whole corpus, and only those file or close issues.

How the cases are picked, and why not by rendering: the preferred design rendered every case with Vitro on the host at
the base and at the head and drew those whose output changed. It was dropped on cost and on what it can see (read from
the push run 46574902619, 2026-12-01): the host renders every case in two jobs, `app-tests (engine-vitro-parity)` (10
min) and `vitro-parity-generated` (31 min, islands drawn by Chromium), so a base and a head render is about 80 runner
minutes and 40 minutes before a shard could start; reusing the pull request's own host jobs would chain the device run
behind the 31-minute one and need the base's push run to have saved its renders (2 of the last 5 `exp/vitro` push runs
were cancelled by a newer push); and the host draws at the three panels' sizes, not the device run's four card widths,
so a change that only shows at 150 px could hash the same. Instead `affected.py` climbs Vitro's Kotlin by names, from
each changed top-level declaration to the card types Vitro's card switch builds (no table kept by hand), and treats
what every card runs as everything. It takes 3 to 7 seconds (this Mac, 2026-12-01: two `git show`s of the module's
195 files and the climb). Over the last 60 merges into `exp/vitro`, 9 would have drawn a selection (5 to 544 cases, 1
to 5 shards: the reporter's own change the 5 smoke cases, the plant and media control cards 27, the weather card 28,
the Mushroom chips 82, the entities rows 108, the graphs 181, the tile 500, the thermostat dial 544, since the tile
names the thermostat class), 5 nothing, and 46 the whole corpus: 27 for the workflow, the harness, the core or the
build, 19 for code every card runs (`CardSurface`, `VitroView`, `HaConfigErrors`, `HaGridSize`) or that VitroView uses
outside its card switch. **Verified** by running it over those
commits (`git log --first-parent -n 60 origin/exp/vitro`); the CI run of a one-card change is in the PR.

A screen now holds about 34 cards where the S1's held 8, so four widths cost a little over twice the drawing time
for four times the cards. The readiness waits above (HA's page settling, three equal captures) are most of the rest. Two screens that crashed were redrawn card by card, the run's slowest stretch.

## Text the probe misread (2026-11-30)

### Question

The parity agents working through the device run's issues kept finding cards where the two captures showed the same
pixels but the text checks failed: a glance card's "Patio …" against "Patio…", a tile's cut name read as
"pstairs…", "In 3 hours" reported as text only Vitro shows. Each one sat in `device-known.json` as a known
difference, so the list both hid real differences behind readout noise and kept issues open that no Vitro change
could close. Which of these were the probe's, and which were real?

### How we got here

Every suspect was checked against the captures before anything changed: crop both screenshots at the run's text
boxes, scale them up, and read the glyphs. That split the reports in two. Some were the probe describing a capture
wrongly; others were real differences the probe had been describing wrongly in a way that happened to look like
another check. The rule that came out of it is the one the README states: each side reports the glyphs its engine
draws, read the same way, and nothing else.

| What the run reported | What the captures show (verified 2026-11-30, on an API 29 `default` image) | Whose it was | Now |
|---|---|---|---|
| Glance, tile, media control, Mushroom entity and vacuum names: web "Front Door…", Vitro "Front Door …" | Both engines draw the space before the "…" | The web probe: it trimmed whitespace before the ellipsis it adds | It keeps a space whose box fits before the ellipsis, as GeckoView does (`lib/devicepage.mjs`) |
| Mushroom select at 150 px: both read "Heat Pump…", the width gate failed by 4% | GeckoView draws "Heat Pump …", Android's ellipsis drops the space there ("Heat Pump…"); it keeps it at the secondary line's 12 px and in the glance and tile names | Real: Vitro. The trimmed web read hid it as a width failure | The text check names it ("cut differently: web “Heat Pump …”, Vitro “Heat Pump…”"); the same at w324 on `m-glance-sensor` ("Living …") |
| Entities rows at 150 px: web "Frid", Vitro "Fridge Tem" | Both draw the name cut at its box, no ellipsis (#1269) | Vitro's dump: it read a row's text against the whole row, not the name's clip | It reads each text inside the clip it's drawn in: a row's name and state their own boxes (`EntityRowView.DrawnText`), a TextView its content box across |
| `m-tile-vertical-light-long-name` at w324: Vitro "pstairs Guest Bedroom…" | The "U" is drawn, a pixel past the line's left edge | Vitro's dump: it kept a character only when its whole advance was inside the clip, where the web keeps one whose middle is | Both sides keep a character whose middle is inside the clip |
| Tile, glance and entities timestamps: "In 3 hours" extra in Vitro | GeckoView draws it | The web probe: `hui-timestamp-display` renders its text straight into its shadow root, a text node with no parent element, which the probe skipped | The host of a shadow root is the box of a text node in it |
| `s-mushroom-template-primary-empty` and `-unset`, every width: a card in Vitro, none on the web | HA draws the empty card's 2 px frame in a grid cell that asks for 0 rows | The web probe: it read the cell, 0 px tall | A cell with no height or width while its card draws is read by the card's own box, as the host capture reads it |
| `view/view-layout-fixed`: 3 tiles in the flow on the web, 2 in Vitro, on one CI run and in 2 of 3 local runs | The pinned tile without its card-mod `position: fixed` | The harness: card-mod is a Lovelace resource on the fake, loaded after the dashboard's config, and a card made before it patches `hui-card` never gets its styles on that load (a panel loads card-mod first, with `extra_module_url`) | The page reports `cardModPending` and the capture waits on it; once card-mod is in, the extension runs card-mod's own `hui-card` hook (`_add_card_mod`) on a card made before it: 5 runs of 5 drew 2 tiles on both sides |

Two dead ends, kept here so nobody tries them again:

- **Waiting on `cardModPending` alone.** The flag counts a card whose config has `card_mod` and no `card-mod` element
  attached yet, but when card-mod arrives after the card was made, it stays 1 for good (it read 1 at the capture of
  a failing run); the readiness rule then takes the page after the count has held for 3 s, as it must for a count
  that never moves.
- **Loading card-mod first, as the host capture does.** The extension added card-mod's resource as a module script
  before HA's code. It fixed `view-layout-fixed` (7 runs of 7), and in 3 subset runs of 3 `locale-de-entities` then
  read "3.4 °C" and "1,019.3 hPa" on the web in a German profile whose labels stayed German ("Küche", "Vor 5
  Stunden"), first with card-mod first on every screen, then only on screens whose cases use it. The same code
  drawing only the card-mod screen and the German one, and the 22 flagged cases in another order, read German
  formats, and the code without it read them in 3 subset runs of 3. Nothing in card-mod reads the language, so it
  moved a race in HA's number formats on a later screen, and the load order stays HA's. The race itself showed up on
  CI after this merged with no card-mod on the screen or before it (below).

### The German numbers (2026-12-01)

After the above merged, CI (run 46637635737, shard 4) read `locale-de-entities` at 324, 498 and 672 with English
number formats ("3.4 °C", "1,249 W", "1,019.3 hPa") and German everything else, on the shard's second screen, with
no card_mod case on it or before it and `cardModPending` 0. So it wasn't card-mod.

- **Hypothesis, read from HA's built app (2026.12's `app.*.js`):** `home-assistant` rebuilds its formatters
  (`_updateFormatFunctions`, async: it waits on two lazy chunks) whenever `hass.locale` changes, from the locale of
  that moment. The page starts in the browser's `en` and gets the profile's `de` and `decimal_comma` later, so a page
  can end up with formatters built for the locale before.
- **Verified, 2026-12-01:** the probe now reports `formatLocale` and `formatsPending`: HA's own `formatEntityState` on
  a made-up 1234.5 W sensor against the same number formatted as `hass.locale` says. In the screen order that
  reproduced it (card-mod loaded first on every screen, a local experiment only), the German screen held
  `{"language": "de", "number_format": "decimal_comma"}` and formatted "1,234.5 W": stale formatters, which never
  caught up (the flag held at 1, so the readiness rule took the page after 3 s).
- **Fix:** the capture waits on `formatsPending`, and the extension calls HA's `_updateFormatFunctions()` again when
  it's set, at most every 2 s. The same experiment then read "3,4 °C" and "1.019,3 hPa", and no screen of 21 kept
  stale formatters.
- **A throttle on the wrong clock:** the next run without the experiment kept `locale-fr-entities` in English
  ("1,234.5 W" under `fr` and `space_comma`). The extension throttled the rebuild with `Date.now()`, and the run sets
  the emulator's clock back to the fake's instant every 20 s, so the time since the last rebuild went negative and
  held the next one off through the capture. It's timed by `performance.now()` now. With it (verified
  2026-12-01, the 343 cases on `gw_readout_api29`): `locale-de-entities` and `locale-fr-entities` read their own
  formats at every width, no screen was captured with `formatsPending` set, and no other card changed.

### The polyfill's cache (2026-12-01)

The rebuild wasn't the cause. The first exp/vitro push run with it (46671479930, head 1f60b68c9, shard 4, screen
`b016`, `locale-de-entities` and `locale-de-weather-forecast` alone) captured the German screen after 19.9 s with
`formatsPending` still 1 and `formatLocale` `{"language": "de", "number_format": "decimal_comma", "sample": "1,234.5
W"}`: the extension had called `_updateFormatFunctions()` every 2 s for the whole wait, and the formatters stayed
English. The card read "3.4 °C" and "1,019.3 hPa" but "1.249 W", English and German on one card. Formatters built
for the wrong locale can't do that; a cache of formatters, some made earlier than others, can.

- **Read, HA's built app (frontend 20261125.1, the number module in `app.*.js` and its lazy chunks):** HA's
  `formatNumber` makes an `Intl.NumberFormat` per locale list and options and keeps it in a module-level `Map`
  keyed by `JSON.stringify([locales, options])`, for good. `decimal_comma` asks for `["de", "es", "it"]`. Each entity
  row's options differ (a `display_precision` of 1, an integer state), so each has its own entry, made when that row
  first formats.
- **Read, same file:** before HA's code runs, its Intl module installs formatjs's polyfills where the browser falls
  short, with `polyfill-force`, and loads their locale data for the page's starting language
  (`/static/locale-data/intl-numberformat/<lang>.json`). Its `Intl.NumberFormat` check requires
  `trailingZeroDisplay: "stripToMinimum"`.
- **Verified, 2026-12-01, desktop Firefox 160 (headless, the same checks on a local page):** `new
  Intl.NumberFormat("en", {trailingZeroDisplay: "stripToMinimum"})` throws `RangeError: invalid value
  "stripToMinimum" for option trailingZeroDisplay`. Every other check HA makes passes. So on Gecko (GeckoView 159 in
  the run is the same engine generation) HA always replaces `Intl.NumberFormat` with the polyfill, and the polyfill
  formats a language whose data it hasn't loaded in its default, the first data it got: English.
- **Correction (2026-12-01): not Gecko only.** Every engine rejects that value, not just Firefox: #1384's upstream
  inventory (`docs/research/vitro-upstream-bugs.md`, F01 and H46) reproduced the `RangeError` in Chrome 158 and Node
  24 as well. `"stripToMinimum"` comes from a Stage 3 TC39 proposal ("Keep trailing zeros in Intl.NumberFormat and
  Intl.PluralRules") that no engine ships, and formatjs's `shouldPolyfill` has required it since
  `@formatjs/intl-numberformat` 10.1.0 (2026-11-17), which HA's frontend took in frontend#56050. So HA loads the
  polyfill in Chrome too (reported upstream as frontend#56117). The race below and the `gw_lang` fix hold as written.
- **The race:** the run's extension removes `selectedLanguage` so no screen inherits the language before, which
  makes every page start in the browser's English: the polyfill loads `en` only. The profile's `de` arrives over the
  websocket; HA sets `hass.locale` to it at once (`_selectLanguage`) and loads the polyfill's `de` data only while it
  builds the German `localize`. A row that formats in between gets an `Intl.NumberFormat(["de", "es", "it"])` that
  resolved to `en`, and HA's `Map` keeps it. Rebuilding the formatters reaches the same cache entry. The host capture
  never showed the race, but not because Chromium passes HA's checks: it fails the same one (see the correction
  above), so HA's page runs the polyfill there too. Why the host capture never hit it isn't known
  (**untested**).
- **Fix:** the device run starts GeckoView's page in the screen's profile language: `device.mjs` sends it
  (`profileLanguage` in `lib/batches.mjs`, the batch fixture's `user_data`, else the home's, as the fake answers it),
  `DeviceParityRun` puts it in the URL as `gw_lang`, and the extension writes it as `selectedLanguage` before HA's
  code runs (and removes it when the screen has no profile language). That's the state HA leaves behind itself:
  `_selectLanguage` stores the language it applies, so a panel's page starts in its profile's language from the
  second load on. The polyfill then loads `de` before HA formats anything. The probe also reports
  `formatLocale.polyfilled`.
- **Verified, 2026-12-01, `device.sh --cases 'locale-*'` on `gw_devparity_api29`:** every screen reported
  `polyfilled: true` (the polyfill is in on GeckoView 159), and with `gw_lang` the German screen sampled "1.234,5 W"
  and the French ones "1 234,5 W", `formatsPending` 0 on all three. `locale-de-entities` read "3,4 °C" and
  "1.019,3 hPa" on the web at every width, with no text difference from Vitro, and `DeviceParityReportTest` passed.
  The race is intermittent, so the proof is the mechanism (the cache, read; the polyfill, verified) rather than one
  green run.
- **Since frontend 20261125.5 the polyfill is out again** (2026-12-23, **verified** in the pinned page in Firefox 159 and in GeckoView
  159 on the emulator): HA has a check of its own now, which Firefox passes, and the page keeps the browser's `Intl` for all 69
  languages of the tables. Its answers are the browser's, so Vitro's tables come from Firefox whole (`locale-data.mjs`, #3974). In
  20261125.1 the check for `stripToMinimum` still stood.
- **What it means for a panel:** only the first page load after a profile's language changes, on a device whose
  browser language differs, can show a few numbers in the old format, until the next reload. That's HA's behavior in
  any browser with formatjs 10.1.0 or later, not Vitro's; Vitro formats from the profile.

What the new readout found that's real, and stays listed under the card's issue: Mushroom's narrow horizontal
layout, where GeckoView clips the first letters ("H", "O") and Vitro draws a lone "…" (the 11 `m-mushroom-*-horizontal-*`
and `mushroom-light-horizontal` entries); entities switch rows at 150 px, where GeckoView shows "Pati" and Vitro
"Pat"; and the space Android drops before an ellipsis.

One more change keeps the sides alike: Vitro's dump now reads a horizontally scrolled TextView where it's drawn (its
`scrollX`), which brought in an input_number box's value ("16.5"). HA's is an `<input>`'s value, which holds no text
node for the web probe, so a text field's value isn't read on either side.

### Result

Measured on `gw_readout_api29` (API 29 `default` arm64 image, CI's skin, density, heap and time zone), 2026-11-30 and
12-01: 343 cases (1,107 cards at their widths), the before run from #1199's head and the after run on the merged
branch, fresh captures each time.

| | Cards matching | Open (listed) | Unlisted failures | Text problems |
|---|---:|---:|---:|---:|
| Before | 823 | 250 | 17 | 335 |
| After | 882 | 192 | 16 | 189 |

58 listed cards and `view/view-layout-fixed` went to match; none that matched before differs. The 16 unlisted
failures are the same cards before and after (a weblink row's "Help" and "/config" weight, `w672/entities`'s
"Closed"); they fail on this image and not on CI's, so they're the emulator's, not Vitro's. The rest of the corpus,
drawn after the change in three shards, flagged 28 more unlisted cards (weight and width of short runs, mostly at
w672). Those cases drawn again by the before code and by the after code, in the same batches, failed the same 21 on
both: none is the change's.

`device-known.json` loses only what the fixes account for: a listed check that failed in the before run and passes
in both after runs, a text check or `cards` (or a width or weight check whose card now fails a text check instead).
27 entries go and 42 lose a check; ink, shape, region and size entries CI sees stay as they are.

| Fix | Entries dropped | Entries trimmed |
|---|---:|---:|
| The space before an ellipsis | 11 (tile and Mushroom lock and vacuum names, `s-glance-show_state-false`, `s-row-text-base`, `w324/s-mushroom-select-layout-horizontal`, `w498/m-mushroom-entity-sensor-long-name`) | 13 text checks (glance, media control) and 19 width or weight checks now named as the text difference they are (Mushroom select, `w324/m-glance-sensor`, `w150/mushroom-template-empty-parts`) |
| Cut lines, each text in its own clip | 2 (`m-tile-vertical-light-long-name` at 150 and 324) | 4 (entities rows, `mushroom-template-vertical-grid`) |
| `hui-timestamp-display` | 6 (`tile-timestamp` at every width, `entities-timestamp` at 324 and 672) | 6 (glance timestamps, `entities-timestamp` at 150 and 498) |
| The card's own box in a 0 px cell | 8 (`s-mushroom-template-primary-empty` and `-unset` at every width) | |
| card-mod pending | `view/view-layout-fixed` wasn't listed; it matches in 5 runs of 5 | |

Two system overlays covered captures during this work and weren't caught by the run: Android's "System UI isn't
responding" dialog over every screen of one run, and the "Viewing full screen" hint over a clock card on a fresh
AVD's first start. Both make a card fail on pixels that aren't either engine's.

## Transition cases on the device (2026-11-29)

The device run's transition families (#1114, #1163: "a card whose entity appears"; #1124, #1125, #1138–#1140,
#1152, #1164, #1169) looked like Vitro failing to redraw after an update. They weren't measuring an update at all.

- **What the run drew** (read: `lib/batches.mjs`, `device.mjs`, 2026-11-29). A batch's fixture is its cases'
  `fixture` blocks merged, and nothing in the driver or `DeviceParityRun` reads a case's `transition`. So each `t-*`
  card was drawn once, in its states *before* the change, by both engines. The numbers show it: `-added-to-removed`
  and `-available-to-unavailable` score exactly the same (thermostat SSIM 0.64 in both, humidifier 0.66) because both
  draw the entity as it was, available, and the thermostat's strip shows "Heating 21.0" on both sides. The logbook
  cases score the same in all four directions. The host harness is the only run that applies the change.
- **What the "appears" family really found** (verified on the run's artifacts, run 46302877502). With the entity
  missing, GeckoView draws HA's "Entity not found"; Vitro's crop was empty, without even the card's background. Its
  view dump still had the warning's text, laid out where it should be. The static case `tile-missing-entity` failed
  the same way (SSIM 0.01), so it wasn't about transitions. Across the run's screens, every card that shows the
  warning through `CardSurface.showEntityNotFound` (tile, button, entity, gauge, thermostat, humidifier, light, media
  control, alarm panel, picture entity, to-do list, weather) was blank. Cards with their own warning (entities rows,
  glance, Mushroom) drew.
- **Why** (read: API 34's `View.sizeChange` bytecode in Robolectric's android-all jar; verified with Robolectric's
  hardware renderer). `sizeChange` calls `onSizeChanged`, then `rebuildOutline()`, while the background drawable
  still has empty bounds, so the outline is empty. `View.draw` → `drawBackground` normally sets the bounds and builds
  the outline again. `CardSurface.draw` skips `super.draw` while the warning shows, so a card that shows it from its
  first frame keeps the empty outline, and with `clipToOutline` on, HWUI skips the node as having nothing to draw.
  Robolectric's software draw has no such skip, which is why the host harness showed the warning.
  `EntityNotFoundGpuTest` captures the window through `robolectric.pixelCopyRenderMode=hardware`: before the fix,
  99.5–99.6% of each card's pixels differed from its software draw; after it, they match.
- **After the fix** (verified 2026-11-29, `s1leak_api29`, API 29): `tile-missing-entity` SSIM 0.01 → 0.99 (match),
  `tile-missing-entity-user` match.

The device run now skips `t-*` cases with a reason, so it no longer files the cards' states before a change as
transition bugs. Drawing the change itself needs the fake to push it between the two screenshots
(`POST /vitro-parity/transition`, as the host capture does), which is left to the device run's rework.
`TransitionConsistencyTest` covers the update path off-device: of 602 comparisons (every native `t-*` case both
ways), the update matched a fresh bind in all but 13. One was a bug (a start margin changed in place, below), two
were the history graph's legend, which #1145 has since fixed, and the rest follow HA's own quirks or are a gap in the
test's inputs (a history graph built without its entity has no recorded history to load).

- **A start margin changed in place isn't applied** (verified). `MarginLayoutParams.marginStart` set on params
  already resolved stays unresolved until `setLayoutParams`, so `LinearLayout` keeps the old `leftMargin`. A tile's
  stop button that appeared on an update sat flush with the open button. The heading badge's gap and the script
  row's cancel button had the same pattern.

## Transitions drawn on the device (2026-12-01)

### Question

Twelve open issues (#1072, #1114, #1124, #1125, #1138–#1140, #1152, #1163, #1164, #1169, #1174) were about a card
whose entity appears, disappears, goes unavailable or comes back. Which of them are Vitro drawing a change wrong, and
which were the run measuring something else?

### How we got here

- **The device families measured no change** (read: `lib/batches.mjs` before this PR, and the note above). All ten
  device issues come from runs before #1187, which drew each `t-*` card once in its states *before* the change on both
  sides. Their numbers are the static cards' (a humidifier "becoming unavailable" at 74.6% ink is the available
  humidifier), so they say nothing about transitions, and they stopped being measured when #1187 skipped `t-*` cases.
  To judge a transition on the device the run has to push the change, as the host capture does.
- **The host harness had two left** (verified on the push run 46671479930's `vitro-parity-generated-report`, 2026-12-01).
  Of the 301 transition cases, 295 matched, 4 were the layout card's baseline drift, and 2 were open under #1072:
  `t-alert-added-to-removed` and `t-statistic-added-to-removed`.
- **The alert card: Vitro closed the gap** (read: `hui-alert-card.ts` at frontend 20261125.1, `render()`:
  `if (!stateObj) return nothing`; `hui-card.ts` `_updateVisibility`). HA renders no ha-card, but the card never sets
  `hidden`, so `hui-card` keeps its grid cell: HA's reference has one empty 246 × 56 slot. Vitro set the card `GONE`,
  which dropped the cell (0 slots) and would move every card after it in a section.
- **The statistic card: a capture gap, not Vitro** (read: `hui-statistic-card.ts` `render()`:
  `formatNumber(value, locale, getNumberFormatOptions(undefined, hass.entities[entity]))`). HA formats the value with
  the entity registry's `display_precision`, which outlives the state (`hass.entities` is the registry, untouched when a
  state goes): "21.5" with `dp: 1`. Vitro reads the same (`HaDisplay.displayPrecision`), but the reference's display
  data held only entities that still had a state (`capture.mjs` built it from `referencedEntities(config, states)`),
  so the harness gave Vitro no registry entry, and it fell back to two digits ("21.49"). On a panel Vitro gets the
  whole registry from `config/entity_registry/list_for_display` and draws "21.5".

### What we tried

- **Packing transitions as the static cases are** (read, `planBatches` on the corpus). A transition changes its
  entities for every card on its screen, so an entity one case changes can be in no other case there. 134 of the 301
  transitions change the same light (`light.light_on_dimmed`), 20 another, 16 a switch: first fit gave 144 screens,
  most of them one card, on top of the corpus's 103.
- **Each transition its own entity** (`aliasTransitions`): the second and later transitions of an entity get it under
  another id (`light.light_on_dimmed_tr2`), renamed wherever the case names it, as a whole id only (not a longer id it
  starts, not a file name). Both engines draw the renamed entity, so they're still compared like for like; only a
  text that shows the id itself reads the new one. 20 screens, 123 in all.

### Result

- **Device run** (read; CI's device run on this PR is the first to draw them): a transition's screen holds
  transitions only; each engine draws the states before, waits for the slot count of the transition the other way
  round (`-added-to-removed` against `-removed-to-added`, or its own), holds 2 s, has the control server push the
  screen's merged change (`POST /transition`, which posts it to the fake's `/vitro-parity/transition`), waits for its
  cards again and captures. `t-tile-available-to-unavailable` joins the smoke set, so every pull request's device run
  goes through it.
- **Alert card** (verified 2026-12-01, `NativeCardsAndRowsTest`): with its entity gone the card stays in its cell,
  draws nothing, takes no tap and hides from TalkBack; outside a grid cell it has no height, as HA's empty host has
  none; it fills again when the entity comes back.
- **Statistic card** (verified 2026-12-01): the capture keeps a removed entity's registry entry in a transition's
  display data; the 57 transitions that remove an entity with a registry entry were captured again.
- **Host harness after both fixes** (verified 2026-12-01, every `t-*` case on this Mac): 297 match, the layout card's 4
  are its known baseline drift (#1282, GeckoView's tile height), none open. `t-alert-added-to-removed` and
  `t-statistic-added-to-removed` left `open.json` ("21.5" on both sides; one empty 56 px cell on both).
  `TransitionConsistencyTest` on the alert and statistic transitions: 12 compared, none differ.
- **Still open: what the device judges.** The ten device issues were filed from the states before; the first device
  run that draws the changes says which transitions differ on Android, and the reporter links each to its family.

### The first device run through the changes (2026-12-01)

Run 46688785054 (this PR's, whole corpus) drew the 301 transitions on 20 screens. Two shards failed on `t-*` cases
alone (36 card-widths), each compared with its static case on exp/vitro's push run 46671479930 (verified from the
two runs' `report.json` and strips):

| Cases | What fails | Against the static case | Verdict |
|---|---|---|---|
| `t-alarm-panel-*` (5) | 150: ink, shape, region, size, "House Alarm" missing, "A rm"; 324–672: weight −50.8/−51.5% on "Arm home" | `s-alarm-panel-base` / `m-alarm-panel-*` in the same end state: the same checks, the same numbers (weight −51.5%, size Δ65.3 px, region Δ0.56) | Static. One number differs: `removed-to-added` at 150 has ink 50.3% against 25.6%, because Vitro's card is 65 px shorter (the static size difference) and its crop takes in the next row's card |
| `t-shopping-list-*` at 150 (3) | ink 92.7–96.5%, size Δ256 px, the rows' texts | `s-shopping-list-base` at 150: ink 96.4%, size Δ256 px, same texts | Static |
| `t-shopping-list-{available-to-unavailable,unavailable-to-available}` at 324–672 | ink 58.5–59%, region Δ0.19–0.23 | `s-shopping-list-base` matches there | **HA quirk** (maintainer, 2026-12-01): GeckoView's HA keeps the completed checkboxes from before the change; Vitro draws the end state, as a fresh HA render and desktop Chromium do. Vitro is not changed to copy it. Listed in `device-known.json` with the gates that fail (ink, region). The cause is Gecko's, below |
| `t-logbook-unavailable-to-available` | 150: ink 88.2% and the cut header; 324–672: weight −11.1 to −11.3% on the header | `s-logbook-base`: ink 86.9%, weight −11.1 to −11.3% | Static (the probe reading the header twice) |
| `t-picture-elements-*` at 150 (4) | weight −11.7/−11.8% on "74%" | `s-picture-elements-base`: −11.7% | Static |
| `t-alert-{removed-to-added,unavailable-to-available}` at 150 | "Open · 5 min.…" against "Open" | `s-alert-base` at 150: the same text | Static |
| `t-alert-available-to-unavailable` at 150 | ink 32.7%, "Unavailable ·…" against "Unavailable" | No static unavailable alert | The same narrow alert text issue as `s-alert-base` (maintainer, 2026-12-01), to be fixed with it: listed with `s-alert-base`'s gates at 150 (`text-cut`, `text-missing`). Its ink (32.7%) is past those gates, so the card stays a failure until that fix |
| `t-alert-added-to-removed` at 150 | ink 100%, region Δ0.56 | (both sides draw nothing for the card) | **Not the alert.** HA's alarm panel in the section to the left overflows its 150 px card with its "Disarmed" chip into the alert's empty cell; Vitro's doesn't. The alarm panel's own 150 px difference, seen in its neighbour's crop, which #1364 ports. Not listed: the device run stays red on it until #1364 merges |
| `t-statistic-added-to-removed` at 150 | "Average to…" against "Average today", region Δ0.14 | `s-statistic-base` matches | **Transition only, a Vitro bug, fixed here.** `ha-state-icon` renders nothing without a state or an icon, so its box takes no width; Vitro kept a 24 px invisible icon, which cut the name. It's `GONE` now |

The static ones got `device-known.json` entries copied from their static case at the same width (`pending`, as
those are). Of the transition-only ones, the shopping list and `t-alert-available-to-unavailable` were listed after
the maintainer's call (above), and `t-alert-added-to-removed` waits on #1364.

### The shopping list's checkboxes: Gecko's `:has()` inside a shadow root (2026-12-01)

**Question.** Why does GeckoView's HA keep a to-do list's checkboxes as they were before the entity's availability
changes, when HA in Chromium and a fresh render both draw the new state?

**How we got here.** The card is HA's to-do list card (`hui-shopping-list-card.ts` only picks the entity and extends
`hui-todo-list-card.ts`). Read at frontend 20261125.1, `hui-todo-list-card.ts`: `render()` computes
`unavailable = stateObj.state === UNAVAILABLE || stateObj.state === UNKNOWN` (line 473) and `_renderItems` (line
721) lays the items out with a keyed `repeat(items, (item) => item.uid, …)` (line 723), each with
`<ha-checkbox .checked=${item.status === Completed} .disabled=${unavailable || !supportsUpdate} …>` (lines 753–768).
Everything is a property binding, the items keep their keys, so the same `ha-checkbox` elements get
`disabled` flipped in place. Lit does that correctly in every browser: the probe below reads `disabled` true, then
false. `ha-checkbox` (`src/components/ha-checkbox.ts`) extends Web Awesome's `WaCheckbox`, whose template puts the
property on its own `<input ?disabled=${this.disabled}>` and whose stylesheet draws the disabled look as
`:host [part~=base]:has(input:disabled){opacity:.5;cursor:not-allowed}` (read: the pinned build's
`frontend_latest/12622.651bcf31b8e247e9.js`). Nothing restores form state here (no navigation, no `autocomplete`);
the stale value is the style, not the input.

**What we tried** (verified 2026-12-01, desktop Firefox 160 and Chrome on this Mac):

- HA's card on the parity fake in desktop Firefox (`tools/vitro-parity/debug/firefox-transition.mjs --case
  t-shopping-list-unavailable-to-available`): before the change every `ha-checkbox` is `disabled` with its base at
  opacity 0.5; after it, every one is enabled and still at 0.5. The other direction (`…-available-to-unavailable`):
  enabled at 1, then disabled and still at 1. So desktop Firefox has the quirk too; it isn't GeckoView's or the
  device run's.
- A page with no HA at all (`tools/vitro-parity/debug/has-disabled.html`): a shadow root with
  `:host [part~=base]:has(input:disabled){opacity:.5}` and `<label part=base><input type=checkbox></label>`. Toggling
  the input's `disabled` (attribute or property) never changes the label's computed opacity in Firefox, whichever
  state it started in: the first style is right, no later change reaches it. The same selector without `:host`,
  and the light-DOM `.b:has(input:disabled)`, update. Chrome updates all of them.

**Result.** A Gecko style-invalidation bug: a `:has()` whose subject compound sits after `:host` in a shadow tree
isn't invalidated when its relative selector's state (`:disabled`) changes. Web Awesome's checkbox is the first
place HA's cards meet it. Vitro draws the end state, as HA means it to look, and isn't changed to copy the quirk
(maintainer). Upstream: Mozilla (style invalidation), with Web Awesome as a possible workaround
(`[part~=base]:has(input:disabled)` without `:host`, which Gecko invalidates). Not filed from here.

### The first full device run after the batch merge (2026-12-01)

**Question.** exp/vitro's push run 46804049500 (the 23-pull-request batch, c591f900a..68b4b516f) failed 10 of 12
shards with 59 regressions, 56 of them `t-*` card-widths. Was the batch's merge breaking transitions, or were these
differences there before?

**How we got here.** Every regression was held against #1355's own device runs on its branch, before the other 22
pull requests (46688785054 at 9711683f9, and 46769957022), read from the shards' `report.json`: 35 of the 56 card-widths
failed there with the same numbers (the humidifier's ink 93.0/96.9/96.7%, the row button's 18.6-19.7%, the
mushroom chips' 81%, the picture glance's SSIM 0.06-0.29, the logbook's added-to-removed 31.8-32.4%, the thermostat,
the calendar and the media control). The other 21 sat in shards those runs cancelled, so they were never judged
before. Shard 7's 40 unsettled cards are Bubble Card screens that were as unsettled there (36). So the batch broke no
transition; #1355's first device run through the changes was never seen whole, and its leftovers merged with it.

The common cause came from the strips. Every failing screen holds `removed-to-added` cases, and the cards whose HA
keeps what it drew before a change (a logbook's dots, a button row's layout) showed Vitro's fresh look in *both*
directions: `t-row-button-removed-to-added` grew the icon HA's row never gets, `-added-to-removed` lost the one HA
keeps; `t-logbook-removed-to-added` gained dots, `-added-to-removed` lost them. Something drew the whole screen fresh
after the change. It was `VitroView.rebuildWhenStatesLand`: a build notes every entity it reads without a state as a
guess ("its states hadn't landed") and builds the whole view again when one lands. An entity HA has said it doesn't
have counted as a guess too, so on a transition screen the first `removed-to-added` entity to come back rebuilt every
card on it. On a panel, the same happened to a whole view whenever an entity it names was created.

| Cases | Verdict | Done |
|---|---|---|
| `t-logbook-*`, `t-row-button-*`, `t-mushroom-chips-added-to-removed` (part), `t-picture-glance-added-to-removed` | **Vitro: the view rebuilt fresh** (above) | Fixed: an entity HA says it doesn't have isn't a guess (`VitroView.stateForBuild`, `CardModAndOverlayTest`); its arrival updates the cards in place, as a hass update does |
| `t-mushroom-chips-added-to-removed` (every width, ink 81%) | **Vitro.** Mushroom's entity chip renders `nothing` without its entity, but the element stays a flex item, so the row's 8 px gap still falls after it and the next chip starts 8 px in (GeckoView and the Chromium reference alike). Vitro took the chip out of the row | Fixed: a missing chip is a 0 x 0 item that keeps its gap (`TransitionUpdatesTest`) |
| `t-logbook-removed-to-added` text ("off" against "Off") | **Both.** Without a state object HA writes the raw state (`computeLogbookValue`: `stateObj ? localizeStateMessage(...) : item.state`) and draws it "Off" with `.primary-text:first-letter { text-transform: capitalize }`; the probe read the DOM's "off", and Vitro wrote HA's words for the state | Fixed: the probe reads a `::first-letter` text-transform (`devicepage.e2e.test.mjs`); the logbook writes the raw state for an entity HA doesn't have, and draws its rows again once HA has answered for each row's entity (`LogbookCardTest`) |
| `t-glance-added-to-removed` at 324 (150 borderline) | **Vitro.** CSS start-aligns a line too wide for its box before the ellipsis cuts it; `GlanceLine` centered the cut text, about 6 device px right of HA's | Fixed: start-aligned when it doesn't fit (`GlanceCardTest`) |
| `t-grid-added-to-removed` at 150 | **Vitro.** hui-error-card's `.header` (16 px padding, no `overflow`) lets the 24 px icon run into its right padding in a 44 px cell; Vitro's `LinearLayout` clipped it at its padding | Fixed: `clipToPadding = false` in `errorCardContent` |
| `t-thermostat-removed-to-added`, `t-humidifier-removed-to-added` at 324-672 | **HA's own bug, in every browser.** `hui-thermostat-card.ts` (frontend 20261125.1, lines 29-35, 137-139) and `hui-humidifier-card.ts` (28-33, 138-139) size the dial from a `ResizeController` on the host that reads `.container`'s `clientHeight`. While the entity is missing the card is `hui-warning`, with no `.container`; when it comes back the host keeps its size, the observer never fires, and the dial has no `max-width` (the Chromium references show it too). Vitro draws the dial as a fresh render does | Known (`ink`, `region`, `shape`), pending the maintainer's call on copying it |
| `t-todo-list-{available-to-unavailable,unavailable-to-available}` at 324-672 | The shopping list's Gecko `:has()` quirk (above): `hui-shopping-list-card` is the to-do card | Known, as the shopping list's |
| `t-todo-list-*` at 150, `t-calendar-*` at 672, `t-layout-*` at 150, `t-media-control-*` at 324 | Static: the same checks and numbers as `s-todo-list-base`, `s-calendar-base`, `s-layout-base` and `s-media-control-base` at those widths | Known, with the static case's checks |
| `t-media-control-available-to-unavailable` at 324 | The media control family's 324 px layout (shape 0.04, as every `m-media-control-*` there), plus its more-info button 4 CSS px left of HA's while unavailable (no static unavailable case to hold it against) | Known, the family's |
| `t-alert-added-to-removed` and `t-light-available-to-unavailable` at 150; `s-markdown-text_only-true` and `x-sections-island-cardmod-dark` at 150 | **Not these cards.** HA's neighbour overflows into the crop (the alarm panel's "Disarmed" chip, the layout card at 150, a sections glass tile); the four matched where their screen held other neighbours | Not listed: the neighbours' own known differences |
| `t-row-entity-sensor-available-to-unavailable` at 150 | Pixel-identical (ink 0.0%, SSIM 1.00); the probe reads "Unavaila", cut at an ancestor's box the text visibly draws past, and Vitro's dump "Unavailable" | Not listed: a probe reading to look into |
| `sensor-graph-quiet` at 672 | The line a few px off along the time axis on one width only; matched in the run before | Not listed: looks like timing |

**Result.** One common cause, older than the batch: the whole-view rebuild an entity's arrival set off. Five Vitro
fixes, one probe fix, known entries for HA's dial bug, the to-do list's quirk and the static twins, and six
single-width cases left visible. The batch's hand-merged spots (CssLineText, PictureFooterBoth, the calendar clip,
`awaitReady`, `VitroDump`) play no part. Confidence: causes **read** (HA's source at the lines above, the shards'
dumps and strips, #1355's runs); fixes **verified** by the unit tests named; their effect on the device run
**untested** until CI's next run.

### What the batch's fix left: the device run after the in-place update (2026-12-01)

**Question.** Run 46820072777 (batch 5, with the entity's arrival updating cards in place) still failed 18
`t-*` card-widths in 12 cases the batch write-up expected to be cured or hadn't listed: `t-row-button-added-to-removed`
and `t-picture-glance-added-to-removed` (all four widths), seven Mushroom cases at 150 (`vacuum`/`climate`/
`alarm-control-panel` added-to-removed, `light`/`fan`/`entity`/`cover` removed-to-added), `t-logbook-{added-to-removed,
removed-to-added}` at 150 and `t-glance-added-to-removed` at 324. Did the in-place update cause them, or did the
old whole-view rebuild only hide them?

**How we got here.** The batch's explanation for the row button and the picture glance was that the rebuild drew
them fresh in both directions, so the in-place update would cure `-added-to-removed`. That can't be right for a
direction the rebuild never touched: it ran when an entity *arrived*, and `-added-to-removed` removes one. So each
case was read against HA's source (the frontend checkout at 20261125.1, Mushroom 5.3.0) and the strip, and held
against what Vitro's update path does for an entity with no state. Three answers came out, none of them the rebuild:

| Cases | Cause | Fix | Test |
|---|---|---|---|
| `t-row-button-added-to-removed` (4 widths) | **Vitro's update, always.** `hui-button-row` declares `hass` as a plain field (no `@property`, `hui-button-row.ts` 32), so HA renders the row once and never again: the bulb icon stays when the entity goes. `buttonRow.render(null)` drew the row fresh, with no icon (`INVISIBLE`). The rebuild had nothing to do with it | A row that has drawn once leaves itself as it was when the store says the entity is missing (`SpecialRows.kt` `buttonRow`) | `TransitionUpdatesTest.aButtonRowKeepsWhatItDrewWhenItsEntityGoes` |
| `t-picture-glance-added-to-removed` (4 widths) | **Vitro, fresh or updated.** `_renderEntity` draws `hui-warning-element` (24 px `mdi:alert-outline` in `--warning-color`, 8 px either side, no action, at the row's top) for an entity HA doesn't have. Vitro asked the state icon for the missing entity's icon and drew `mdi:bookmark` | The glance icons draw the warning triangle, top-aligned, with no tap, hold or double tap, and the entity's icon and actions back once it exists (`CoreCards.kt` `buildGlanceIcons`) | `TransitionUpdatesTest.aPictureGlanceIconWarnsInsteadOfDrawingTheDefaultIconWhileItsEntityIsGone` |
| The seven Mushroom cases at 150 | **Vitro's update, hidden in one direction.** `GeckoCutText` decides Gecko's cut of a one-line text at measure. A new text in a view of fixed width (`match_parent`) isn't measured again when its height is the same (`TextView.checkForRelayout`), so the name kept the previous text's cut: `Bedroom Cei` and a clipped "…" where a fresh card draws `Bedroom C…`, or Android's own `Entity not fo…` where Gecko cuts `Entity not fou…`. `removed-to-added` showed it only now because the rebuild used to draw those four cards fresh; the three `added-to-removed` cases (and `t-mushroom-{cover,entity,fan,light}-added-to-removed`, already known as `text-cut`) always had it | A text change on a cut line asks for a new measure (`GeckoCutText.onTextChanged`, skipped while the view measures itself) | `TransitionTextCutTest` (the view; a Mushroom fan removed and back, compared with a fresh card), failing before: `67%|0|null` where a fresh card has `END` |
| `t-glance-added-to-removed` (324) | **Vitro's layout of a warning.** A LinearLayout shares what's left after the margins by weight, so the warning (`width: calc(50% - 4px); margin: 0 2px`) was 3 px wider than HA's (and its neighbour 3 px narrower and shifted); its three rounded lines made it 128 px tall, HA's box is 127.2 and sits 21 px under the row's top, not 20.5 rounded down. Every text in it sat 1–2 px off, which is the 20.7% ink | Beside a warning every item of the row gets exact widths from the column edges, and the warning's lines and top are cumulative edges rounded once (`GlanceGrid.columns`, `place`) | `GlanceCardTest.aWarningBesideAnItemIsLaidOutWithExactEdgesAsGeckoViewDoes`: 212 px wide, 127 tall, 21 under the top |
| `t-logbook-{added-to-removed,removed-to-added}` (150) | **The static logbook at 150, not the transition.** The twin `s-logbook-base` fails the same checks (3 times, "9:03:00 A" against "9:03:0"). HA's time chip runs on over the chevron to the card's edge; Vitro cut it 24 px short: the inline row is a `LinearLayout` with 16 px of padding that clips its children to the padding box unless told not to (`clipChildren = false` alone doesn't) | `row.clipToPadding = false` on an inline logbook row (`ExtendedCoreCards.kt`) | `LogbookCardTest.aNarrowCardWrapsTheValueAndTheTimeRunsOnOverTheChevron`: no ancestor of the chip clips to a padding |

All six new tests fail on the batch's code (`expected:<mdi:[alert-outline]> but was:<mdi:[bookmark]>`, `expected:<212> but
was:<215>`, `a new text asks for its own cut`, `LinearLayout clips to its 16 px end padding`, no icon left in the row),
and pass with the fixes.

**What this rules out.** The whole-view rebuild wasn't the common cause for these twelve: it hid the Mushroom text
cut in four `removed-to-added` cases, and nothing else. The batch's expectation that the in-place fix cured the row
button and the picture glance was wrong for `-added-to-removed`, which only the update path draws.

**Left alone** (named in the task): `t-alert-added-to-removed` and `x-sections-island-cardmod-dark` (a neighbour's
overflow), `t-row-entity-sensor-*` (a probe reading) and `sensor-graph-*`. No known entry was added: none of the twelve
is a documented HA quirk. The static twins' `pending` entries in `device-known.json` that these fixes may make stale
(`s-logbook-*` at 150, the `t-mushroom-*-added-to-removed` text cuts) are for the device run's `--prune-known` to drop.

**Result.** Five Vitro fixes, none of them a gate or a known entry. Confidence: causes **read** (HA's and Mushroom's
source at the lines above, the shards' strips and `report.json`, the pixel boxes measured on `t-glance-added-to-removed`'s
strip) and **verified** on the host by the tests named (2026-12-01, Robolectric API 34, `--max-workers=2`); the effect
on the device run is **untested** until CI draws them. The 150 px glance case (borderline) may keep a pixel of text
offset.

### How to reproduce

```sh
node tools/vitro-parity/capture.mjs capture --cases t-statistic-added-to-removed   # the reference, with its registry entry
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' -PvitroParityCases='t-*'
node --test tools/vitro-parity/test/batches.test.mjs                                # packing and aliasing
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 't-tile-*'        # the device run, its changes pushed
```

## Windows that stop drawing: a surface Android dropped (#1318, 2026-12-01)

### Question

On some CI shards, Vitro's window handed the screen no frame after a screen's layout: `registerFrameCommitCallback`
never fired, even after a forced layout pass and a 15 s wait, and the run logged "NO FRAME after its layout". Halving
such a screen pinned it on glass-theme tiles in containers, playing media control cards and, once, a Bubble Card
island that grew. Was Vitro leaving the screen stale (a panel would show it too), or was the harness's probe waiting
wrongly?

### How we got here

The issue's leads were all about the cards: the glass theme's full-window backdrop on a hardware layer, a playing
media card's progress ticker, or an island resizing in a loop. The first thing to rule out was the probe itself, a
frame-commit callback on a view whose window had nothing dirty.

- **The cards don't do it alone** (verified 2026-12-01, METIS: the API 29 `default` x86_64 image on WHPX,
  `swangle_indirect`, 1620×8100, CI's emulator options). `x-horizontal-stack-tile-plain-glass` alone drew a frame,
  and so did a screen of `media-control-playing`, `mini-media-player` and the two `s-media-control-name-*` cases. So
  did all 23 cases of CI's b057, and all of shard 10/12 (8 screens, 303 s, its 32 glass cases included).
- **CI's history says it isn't the cards either** (verified: `gh run view --job … --log | grep -c "NO FRAME"`).
  The same cards gave 30 NO FRAME lines on shard 10 of run 46575090724 and none on run 46584912553. Over four runs
  it hit shards 0, 2, 4, 5, 6, 7, 9, 10 and 11, with 0 to 30 lines each. In the artifacts the state is sticky: once
  a screen misses its frame, its halves miss too, and the chain breaks at an arbitrary card (in run 46575090724's
  shard 10, `x-horizontal-stack-tile-cardmod-glass` drew between two failing neighbors; in run 46588856955's shard 9,
  `media-control-playing` and `mini-media-player` each drew alone but not together). Shard 9's plan rebuilt exactly
  from the corpus, so the case names in the issue are right; they're just whatever was on screen when it happened.
- **Load does it.** Starving the emulator from inside (two busy loops on 2 cores) changed nothing: the app runs at a
  higher priority. On CI, though, the 4 vCPUs are shared with the GPU emulation (SwiftShader runs on the host).
  Pinning the emulator's host process to 2 of METIS's 24 logical CPUs still drew. Pinning it to 1 reproduced CI's
  cascade on the first screen: b057's 23 cases, then b057a, aa, ab, aba, as on CI (5 unframed screens before it was
  stopped).

A diagnostic `awaitFrame` (counting draw listeners, Choreographer callbacks and frame metrics while it waits, then
`dumpsys power`, `gfxinfo` and `window`) showed what an unframed window looks like (verified, 22 misses):

```
diag NO FRAME in 15000 ms: onDraw 0, vsync callbacks 112, frame metrics 0, attached true, view 1620x8100
dirty true layoutReq false, root dirty true layoutReq false hw true vis 0 focus true display state 2
```

The main thread runs, the display is on, the window is visible, focused and dirty, and the window manager still
shows its 1620×8100 surface. But `ViewRootImpl.draw()` never reaches the draw listeners, so no frame is even
attempted. The app's log (OpenGLRenderer, warnings) had the reason, a pair before each run of misses (7 pairs):

```
W/OpenGLRenderer: dequeueBuffer failed, error = -110; switching to fallback
W/OpenGLRenderer: reserveNext failed, error = -2147483648 (Unknown error -2147483648)
```

Android 10's source explains the chain (read: `android10-release`, frameworks/base):

1. `CanvasContext::setSurface` gives the window's surface a 500 ms dequeue timeout. A stalled buffer queue (here,
   SurfaceFlinger composing a 1620×8100 screen in software on one CPU, with the run's full-screen screenshots in
   between) makes `dequeueBuffer` time out (`-110`).
2. `ReliableSurface::dequeueBuffer` draws that frame into a scratch buffer and sets `mInErrorState`, which nothing
   ever clears. The next `reserveNext` returns `UNKNOWN_ERROR` (`INT32_MIN`).
3. `CanvasContext::prepareTree` treats any error but `TIMED_OUT` as a dead surface: `setSurface(nullptr)`.
4. `DrawFrameTask` reports `SyncResult::LostSurfaceRewardIfFound`, and `ThreadedRenderer.draw` turns the renderer off,
   calls `mViewRootImpl.mSurface.release()` and invalidates.
5. From then on each traversal still measures, lays out and runs the pre-draw listeners, but `draw()` returns at
   `if (!surface.isValid())`, before `dispatchOnDraw`. A new `Surface` only comes from `relayoutWindow`, and
   `performTraversals` relays the window out only on its first pass, a resize, an insets or visibility change, new
   window attributes or `mForceNextWindowRelayout`. None of them comes. The screen keeps the last frame.

That also explains the rest. `view.invalidate()` (the probe's, the forced pass's) does nothing after the first: an
invalidated view that never draws keeps `PFLAG_INVALIDATED` and skips the next one. And the window comes back on its
own between screens: each batch draws the web side first, and a GeckoView's `SurfaceView` asks for transparent regions
when it attaches, which changes the window's attributes and relays it out.

**Vitro or the harness?** Not the harness: the probe waits correctly, and the screen really is stale. Not the cards
either: the trigger is the emulator's starved buffer queue, and the window that fails to recover is Android's. But it
is Vitro's window that freezes. On a panel (Android 10 on the S1), any buffer stall over 500 ms would leave Vitro's
dashboard on its last picture until something relays the window out. We haven't seen one on a panel
(**untested**), but nothing in Vitro would recover from it. So the fix goes in Vitro.

### What we tried

| Attempt | Result |
|---|---|
| A glass tile in a stack alone, on METIS (fast) | Drew: framed, stable in 5 s |
| `media-control-playing`, `mini-media-player`, two `s-media-control-name-*` on one screen | Drew in 21 s |
| CI's b057 (23 cases) | Drew in 21 s (82 s and NO FRAME on CI) |
| All of shard 10/12 | 8 screens drew, none unframed |
| Two busy loops in the guest, 2 cores | Shard 10 drew (the app outranks the loops) |
| The emulator's host process on 2 logical CPUs | Shard 10 drew |
| The emulator's host process on 1 logical CPU | b057's cascade, as on CI: 5 unframed screens |
| Reading `ViewRootImpl`'s fields from the probe | Blocked by hidden-API checks (`NoSuchFieldException`); the draw-listener count told enough |

### The fix

`SurfaceRecovery` (engine-vitro, `ui/SurfaceRecovery.kt`), which `VitroView` attaches to its window. A pre-draw
listener posts a check that runs after the traversal. If the traversal never reached the draw listeners while the
window is visible and the display on, it asks for another traversal. This has to be a layout request, since
`invalidate()` is ignored, as above. After 3 in a row, it hands the window its own layout params again
(`WindowManager.updateViewLayout`, what `Window.setAttributes` does). That sets `mWindowAttributesChanged`, so
`performTraversals` calls `relayoutWindow`. The window gets a valid `Surface` copied from its `SurfaceControl`,
`ThreadedRenderer.initialize` turns the renderer back on, and the next frame redraws the whole window. One held-back
frame, a hidden window or a display that's off (`performDraw` returns early on `STATE_OFF`) don't count. Relayouts
are at least 1 s apart, and the guard stops after 3 that bring no frame, so a window that can't draw for another
reason isn't relaid out forever.

`SurfaceRecoveryDeviceTest` (androidTest, API 29) puts a window in step 4's state through the hidden fields, as
`ThreadedRenderer.draw` does, since an app can't make a buffer queue stall on purpose. Results (verified 2026-12-01,
METIS):

- A plain view's window commits no frame for 3 s after the loss, nor after a change and a layout pass. This is the
  harness's "forced layout pass".
- A view with `SurfaceRecovery`, and a `VitroView`, commit one within 3 s. They also do after a second loss.
- With `VitroView`'s `surfaceRecovery.attach()` commented out, `vitroViewRecoversItsWindow` fails ("a frame after the
  surface went").

`SurfaceRecoveryTest` (JVM) covers when the watch acts. The harness keeps its probe; on a miss it now logs how many
times the window drew meanwhile, and the driver keeps HWUI's and Vitro's warnings in each launch's log, so a CI run
shows a lost surface and its recovery.

### Result

Both runs used the same starved emulator (1 host CPU, the guest's busy loops still on) and the same cases, b057's 23
and the glass ones (51 cases, 4 screens), on 2026-12-01 (verified):

| | Before | After |
|---|---|---|
| Lost surfaces (the `dequeueBuffer`/`reserveNext` pair in the log) | 7 | 4 |
| Vitro asking for a new surface | n/a | 2, each about 0.7 s after the loss |
| Unframed Vitro screens | 5 of the 7 drawn (b000, a, aa, ab, aba), and the halving went on until stopped | 0 of 7 |
| Frame waits that timed out | 22 | 0 |

All 7 screens of the run after the fix were framed, b057's 23 cases on one screen included. That screen was still
"not stable" after 120 s, because its playing media cards keep changing on so slow an emulator. The two losses with
no recovery line came while no Vitro screen waited for a frame. The driver resets the clock before each screen, so
the log's order can't place them; the web side is likely, since a GeckoView page's attach relays the window out
anyway. One app restart in the run after was the harness's HTTP call to the control server ("unexpected end of
stream") on b003. Its 4 cards then drew one by one, all framed.

### How to reproduce

On a computer with panels on USB, start an adb server of your own first (`ADB_USB=0 ADB_MDNS=0
ANDROID_ADB_SERVER_PORT=<free port>`). Boot the API 29 emulator with CI's options (`-gpu swangle_indirect -skin
1620x8100 -no-snapshot`), pin its host process to one logical CPU (Windows: `(Get-Process qemu-system*).ProcessorAffinity
= 1`; Linux: `taskset -p 1 <pid>`), then run `tools/vitro-parity/device.sh --cases '<b057's cases>'`. Without the
fix, the run's log shows the `dequeueBuffer`/`reserveNext` pair, then "NO FRAME after its layout". With it, Vitro's
log shows "its surface is gone: asking for a new one" and the screen is framed. To check the recovery alone:
`am instrument -w -e class dev.glassworks.engine.vitro.ui.SurfaceRecoveryDeviceTest
dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner`.

## A crash while a web view moves and the surface goes (2026-12-30, #4949)

On CI's Android 10 emulator the app once crashed with a null pointer in `hwuiTask1`, right where the window lost its
surface. Read in Android's source (`android-10.0.0_r41`, verified on an API 29 emulator):

1. A buffer takes longer than HWUI waits for it, and HWUI draws that frame into a scratch buffer (`ReliableSurface`). The
   limit (`CanvasContext::setSurface`) is 500 ms in r1, r2, r17 and r47, and 4 s in r30 and r41. The emulator and the S1
   have 500 ms.
2. The next frame's `prepareTree` queues "the `SurfaceView` moved" for a worker, then `reserveNext` fails.
3. `DrawFrameTask::run` lets the UI thread go before it waits for the workers. `ThreadedRenderer.draw` releases the
   window's `Surface`.
4. The worker calls `deferTransactionUntilSurface` with that `Surface`, whose native pointer is now 0: fault address `0xd0`.

It is Android's own bug, with any `SurfaceView`. Android 9 has no step 2, and Android 11 keeps the surface in step 3 (read).
`SurfaceRecovery` runs after all of it and can't help.

**The fix** (`LostSurfaceGuard`, engine-gecko): HWUI waits for its workers before it lets the UI thread go if the frame
holds a mutable bitmap it can't keep as a texture. A frame that may crash draws one, 65,536 pixels wide and clipped away.

| On an API 29 emulator | Without | With |
|---|---|---|
| A test app, 12 moving `SurfaceView`s, producer disconnected | crashed at the 1st or 2nd loss, 3 of 3 runs | 34 losses, no crash |
| The same with one `SurfaceView` | 60 losses, no crash: the race is rare | 40 losses, no crash |
| `LostSurfaceGuardDeviceTest`, 12 of our web views | crashed at the 2nd loss | 60 losses in 3 runs, no crash |
| 12 of our web views, SurfaceFlinger's thread held up for 0.9 s just after the screen came on | crashed at the 1st loss, 3 of 3 runs | 48 wakes, 17 losses, no crash |

The first two rows had the bitmap in every frame: they show that the wait works. `LostSurfaceGuardDeviceTest` shows it
with our own view, after a frame that reports late. It doesn't stall a buffer: that frame's report waits instead. It is
run by hand, not in CI. In the last row the buffers do stall (`dequeueBuffer failed, error = -110`), as on a panel.

**When a frame waits.** In every moving frame, the wait made frames up to twice as long. So a frame has it only after one
that stalled, or in the first 2 s after the screen or the page came up once frames overlap. A stall starts another 2 s,
and so does each web view that joins the window. One guarded view makes the whole window's frame wait. A limit of 30
frames instead of 2 s was too short: those wakes crashed.

**Not covered:** after those 2 s, any frame that starts before a stalled one has reported. That can be a step of a scroll
(seen in a test that forces it), or a single card's update on a still page.

**On a build that waits 4 s** a buffer that is late by less costs a pause, not the surface. A frame counts as stalled from
400 ms there too, so the next one waits without need. A guarded frame that stalls itself holds the UI thread until its
buffer comes, up to 4 s instead of 500 ms.

On a page with 5 web views, no frame waited outside those 2 s: a fling, a slow drag, and an animation that asks for its
next frame while it draws, 13,505 decisions of the 5 views, about 2,700 frames. An idle page draws no frames. In the 2 s, with a page heavy enough to
overlap its frames, a frame took about 25% longer (48.7 instead of 38.6 ms, a noisy shared emulator).

Android 10 doesn't report every frame a pre-draw announces: a traversal with nothing to draw takes its commit callback
along, and the next frame's replaces it. So the guard numbers its frames, and `SurfaceRecovery` asks again at every
traversal of a round.

**On an S1** (verified 2026-12-30, a test app with made-up data, three web cards in view that move while the page comes
up): asleep for 5.3 to 5.8 s each time, 9 of 15 wakes lost the surface to a real buffer timeout (`error = -110`). The app
lived through all 9, `SurfaceRecovery` repaired each, and the screenshots taken after them show the page complete with its
web cards. Not tried there: the same without the guard, scrolling, and the full web page.

To run it: `am instrument -w -e class dev.glassworks.engine.vitro.ui.LostSurfaceGuardDeviceTest
dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner`, with `-e plain true` to see the crash.

## A frame that never reached the screen reports as committed (2026-12-30, #5481)

The first step above has a second effect, also without web views. On Android 10, HWUI reports the frame in the scratch
buffer as committed, and drops the surface only when the next frame starts (read in `android-10.0.0_r41`, verified on an API
29 emulator). `SurfaceRecovery` took that report at its word:

- **A still page** has no next frame. The change that was in the lost frame stays off the screen until something else changes.
- **A recovery** ended its round with such a frame, so a stuck buffer queue took longer to get its new surface.

**The fix**, on Android 10 only: a frame that reports 400 ms or more after its start gets one more frame. If the surface is
gone, that one finds out, and the recovery starts. At most three in a row, until a frame is on time again, so a page
whose every frame is slow doesn't redraw itself forever. In a recovery, only a round's second frame ends it. Nothing is asked for while
the window is hidden, asleep or detached, and a round without a second frame ends there.

Frames are asked for their report only during a recovery and for 10 s after the screen came on, the window showed or the
view was attached, which is when a panel's display stalls. After that a healthy window's frames register nothing.

| API 29 emulator | Before | After |
|---|---|---|
| The only frame of a still page fails | the old picture stayed (10 s watched), 3 of 3 runs | the change shows after 1.0 to 1.3 s, 4 of 4 runs |
| A stuck queue under a changing page | the picture was back after 0.7 to 9.2 s, 7 runs | after 0.7 to 4.1 s, 8 runs |

The frames fail there because the test takes the producer away, which is quick; for the still page the test holds back that
frame's report for 520 ms, as a real wait for a buffer does. That row is `SurfaceRecoveryDeviceTest`, run by hand. The
stuck queue was measured before the 10 s limit. It isn't kept as a device test, since every run passed without the fix
too; `SurfaceRecoveryReportsTest` covers it.

**Not covered**, on a page that then stands still: a frame that fails at once instead of after HWUI's wait, as its report is
as quick as a real one's, and one that fails later than those 10 s.

## Islands captured before their icons (2026-12-01)

### Question

Three pull requests that didn't touch the Mushroom alarm panel failed its island cases at w150 and w498: #1379
(docs and tools only; run 46749319248, shard 9: `fill_container-true`, `layout-vertical` and `name-empty-list` at
w150, each ink about 31%, SSIM 0.03), #1375 (run 46740204007, shard 5: `entity-unset` at w150, ink 100%) and #1369
(run 46707466828, shard 9: the shape drawn and the shield inside missing, and five more alarm islands unsettled
because they never drew). The same cases match on other runs (exp/vitro's 46671479930). Which side is late, the web
(GeckoView) or Vitro's island, and why do the settle checks let it through?

### How we got here

The crops answer the first half (**verified**, the runs' artifacts, `gh run download -n vitro-parity-9`). In all
three runs the web side drew the shield; on #1379's and #1369's crops Vitro's island drew the card, the name, the state
and the round shape, with nothing inside it. On the passing run both sides drew it. So Vitro's island was late.

Each alarm card in those cases is an island: Mushroom's own card in a GeckoView page of its own, with Vitro's
stand-ins for HA's elements. The island's `ha-state-icon` resolves the icon at once (the panel sends it with the
state), but its `ha-icon` fetches the path from Vitro's island server (`/__vitro/icon/shield-off`) after the card has
drawn, so the island paints its shape first and its icon a fetch later. On CI's emulator that gap is long. Its log
for #1379's screen (`logcat-9-of-12.txt`) says "islands: 0 of 10 drawn after 40730 ms", with HWUI's lost-surface
pair (`dequeueBuffer failed, error = -110`) throughout: a starved emulator, as in #1318.

The harness had three chances to wait for the icon, and each missed it (**read**, `DeviceParityRun.kt`):

1. `waitForIslands` waited until each island slot was "more than a flat fill". The card's frame and shape pass that.
2. The capture loop waits for two equal screenshots in a row. b057 holds playing media cards, so it never holds
   still (`stable: false` in all four runs' `vitro.json`), and the capture is the last of 16 rounds, whatever it shows.
3. The "moving" check compares the last two screenshots. An island that sat without its icon for both passed it.

The web side's own wait (`iconsPending` in `devicepage.mjs`) never looks into an island page, and it had its own gap:
HA's `ha-state-icon` draws nothing at all, no `ha-icon` to count, while its icon task runs (frontend 20261125.1:
`render()` returns `nothing` until `_iconTask` resolves). It wasn't what failed here, but it's the same kind of wait.

**#1375 is something else** (**verified**, its b026). Its `entity-unset` alarm card draws nothing on either side; its
crop at w150 sits right of `s-layout-layout-padding-4px-0px-4px-0px`, whose layout-card overflows its 150 px column
on the web side (a known difference, `open` in the same report), and the overflow's "Bedroom Strip Accent" lands in
the empty card's crop. #1375 added cases, so its batches packed differently. Neither side was late there.

### The fix

The island pages report where they are, and the run waits on that. Test only, except one getter:

- The parity extension's content script (`androidTest/assets/parity-extension/content.js`) also runs in Vitro's island
  pages (127.0.0.1 too). HA's page keeps the control server's address in the extension's storage (the web side of a
  screen always draws first). Each island page posts its state to `POST /island/state` when it changes, and every
  2 s: its `window.__vitroIsland` (card settled, HA's error card, a script still on its way, a card handed to HA's
  frontend), its stand-in `ha-icon`s that name an MDI icon and have no path yet, Lit updates queued, and elements not
  defined yet. `device.mjs` keeps them per screen (`GET /island/states`).
- `VitroDump` names each island slot's page (`islandIds`, from `WebIslandCardView.islandSlotId`).
- `waitForIslands` waits until every island has drawn, its page is done (settled with no icon still loading, or an
  error card, or handed to HA's frontend; Lit updates and undefined elements as the web probe counts them, with a
  count that holds 3 s taken as kept), and every island crop is the same on two screenshots in a row (Gecko composites
  a change a frame or more after its page makes it). An island that keeps changing gets 5 s more at most, and one
  whose page is done and that stays one flat fill for 5 s draws nothing (it stays unsettled in the report). The wait
  runs up to 60 s, never past the screen's budget less 20 s for the capture. Without a single report the pixels
  decide after 10 s, as they used to. Its log line says when every island first drew and when every page was done.
- `devicepage.mjs` counts an `ha-state-icon` with a state and nothing drawn yet as an icon pending, on the web side.

The icon really is drawn a fetch later in Vitro's island, for users too, but so it is in HA's frontend: HA's `ha-icon`
loads each icon asynchronously, from its icon database or a chunk. So this is the harness capturing a moment, not a
drawing to change.

### Result

The Mushroom alarm panel's cases (`s-mushroom-alarm-control-panel-*` and `mushroom-alarm-*`: 29 cases, 88 cards on 3
screens, 12 of them islands at w150 and w498) were drawn 5 times on this branch's head, on the API 29 emulator
(`gw_devparity_api29`, `-gpu swangle_indirect`, 1620×8100), 2026-12-01 (**verified**): twice idle, and three times
under load (`-cores 1`, two busy loops in the guest). Each island's log line says how long it showed more than a flat
fill (all the old wait looked for) before its page said it was done:

| Run | Islands drawn but not done, longest (b000, b001, b002) | Island cards | All cards |
|---|---|---|---|
| Idle 1 | 0, 0, 0 ms | 10 match, 2 unsettled | 86 match, 2 unsettled |
| Idle 2 | 0, 0, 0 ms | 10 match, 2 unsettled | 86 match, 2 unsettled |
| Load 1 | 3,594, **6,285**, 0 ms | 10 match, 2 unsettled | 86 match, 2 unsettled |
| Load 2 | 2,889, 0, 0 ms | 10 match, 2 unsettled | 86 match, 2 unsettled |
| Load 3 | 0, 0, 0 ms | 10 match, 2 unsettled | 86 match, 2 unsettled |

So 50 island captures with an icon, none failed and none unsettled. Under load, an island stood drawn for up to 6.3 s
before its page was done (load 1's b001, the 12 alarm islands: all drawn at 21.7 s, all done at 25.9 s), and the run
waited it out. That gap is the window the old wait could capture in. The 2 unsettled cards in every run are
`s-mushroom-alarm-control-panel-entity-empty` at w150 and w498: its card draws nothing, on the web side too, so its
island stays one flat fill and the run calls it unsettled, as it did before. The wait now gives such an island 5 s
after its page is done, instead of its whole 40 s: b000's Vitro side took 26 s idle, against 77 s with only the page
reports and no such limit.

Two things about this Mac's emulator, not the change. Android's framework restart in `lib/emulator.mjs` (`stop`,
`start`) crashed QEMU on 4 of 5 boots ("Failed to find ColorBuffer", segfault), with `swangle_indirect`,
`swiftshader_indirect` and `host` alike. For these runs only, zygote alone was restarted (`setprop ctl.restart
zygote`, which gives the app the same 576 MB heap), and the file was put back after. And macOS's background band for
the emulator (`taskpolicy -b`) starved it too far to draw one screen in 17 minutes. CI's own runs on this branch are
the next check (**untested** there).

### How to reproduce

`ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 's-mushroom-alarm-control-panel-*,mushroom-alarm-*'`,
on an emulator started with `-cores 1` for the load. The test app's log (`logcat-*.txt` in the run's folder) has one
line per Vitro screen with islands: `islands: 12 of 12 drawn, 12 of 12 pages done after 29505 ms: in and still; all
drawn at 21699 ms, all pages done at 25946 ms, an island drawn but its page not done for up to 6285 ms`.

## The last card types' known checks (2026-12-01)

### Question

Twelve open device issues (Markdown, heading, sensor, shortcut, humidifier, plant status, picture elements, picture
glance, Mushroom chips) held 230 `device-known.json` checks, all `pending`. Which still differ, and why?

### How we got here

Each case at each width was read from the two latest full `exp/vitro` push runs (46657752120 and 46671479930, all 12
shards). 139 matched in both with at least half of every gate to spare (ink ≤ 7.5%, SSIM ≥ 0.75, region ≤ Δ 0.05,
weight and width within half their tolerance, size ≤ 1 px, no text problem) and left the list. Of the rest, most fail
only on text width, weight or an ellipsis one letter apart (`heading-badges`, `picture-elements`, `picture-glance`,
`shortcut`, `markdown-cardmod`): the typesetting work's. Three causes were left.

**Fractional page positions.** Every failing Mushroom entity chip (ink 18–30%, all four widths, both runs) has Vitro's
icon one device px below HA's and its label one px above. The web dump has the card at a fractional device y
(`b025`: y = 1503.233 CSS px, 2254.85 device px). GeckoView snaps the chip's edge to 2255 but its icon at 2254.85 + 1
(border) + 13.5 (centered in the 54 px row) = 2269.35 to 2269: 14 px under the chip's top, where Vitro, at a whole
pixel, draws 15. The chips at fraction 0 (`person-zone`, both conditional chips) draw with ink 0; every failing one
sits at 0.575, 0.6 or 0.85 (**verified**, both runs). `s-heading-icon-mdi-lamp`, `markdown-cardmod-has` and the quiet
sensor graphs follow the same split: they fail only where the web side's y fraction is 0.5 or more. That's the
batch's layout, not the card: left to the harness.

**`mdi:home-assistant`.** `m-mushroom-chip-action` sits at fraction 0 and still fails (SSIM 0.6): Vitro drew MDI 7.4.47's
house with a chimney, HA the current logo. HA's `ha-icon` replaces five names before MDI (`CUSTOM_ICONS` in
`src/components/ha-icon.ts`, frontend 20261125.1): `home-assistant`, `music-assistant`, `esphome`, `matter` and
`mqtt`, the last four not in MDI at all (Vitro drew its `home` fallback). `HaBrandIcons` now holds those paths
(**read**, from the source).

**A Markdown table that can't wrap.** `markdown-table` at w150 failed every check: its `td { white-space: nowrap }`
cells broke letter by letter in Vitro. The web dump shows Gecko's auto table layout: "Living Room" starts 20 px after
the content edge (the `width: 32px` icon column gets its 20 px icon, not 32), and each text column is exactly its
text's width, so the table is 185 px in a 114 px box, cut at the card's edge (`hui-markdown-card.ts`:
`ha-card { overflow-y: auto }`, so overflow-x is auto too). That is Gecko's `BasicTableLayoutStrategy` in standards
mode: a length raises a column's preferred width, never its minimum. `MdTableView` now knows a nowrap cell's
min-content and hands out the width in Gecko's order (mins, then sized columns, then auto columns to max-content, then
the rest by max-content); the Markdown card clips across only, while something spills past its sides (**read**; the
device run on the pull request is the check).

### Dead end: the list bullet

`markdown-basic` keeps 17–21% ink at every fraction: its three discs. Gecko's disc is 7.2 device px across (area 40.0
px², centered 0.26 px lower than Vitro's), Vitro's 8.0 (the old `nsBulletFrame` rule, `0.8 × ascent / 2`, #1301).
Current Gecko has no shape path for markers: `CounterStyleManager.cpp` gives `disc` the text U+2022, and the UA sheet
gives `::marker` no font of its own. But the API 29 image's `Roboto-Regular.ttf` (2.138) draws "•" 4.2 × 4.5 px at 21
px, too small to be it (**verified**: the font read from the emulator's system image with `debugfs`, offset 3 MiB).
Where Gecko's 7.2 px comes from is open, so the bullet stays as it is.

## History graphs: a canvas a device pixel wider (#1306, 2026-12-01)

### Question

Every `history-graph-*` and `s-history-graph-*` card failed the ink gate in the full `exp/vitro` push run
46671479930: 15–27% ink, 23–34% at w672. #1367 had found that HA's plot insets, chart height and grid-line snapping
equal Vitro's, yet the lines sat 1–2 device px off, alternating from line to line. #1368 ruled out the card's page
position: the 34 cards at a whole device y still had a median ink of 23.5%. Where do the offsets come from?

### How we got here

The strips of run 46671479930 told most of it before any new run. On `w672/s-history-graph-base`:

- **Vitro's lines were crisp and HA's weren't.** A 1 CSS px split line in Vitro covered two device rows (one full,
  one half). In HA it was spread over three, with partial weights such as 0.92 / 0.54 / 0.04 or 0.5 / 0.75 / 0.25.
  That is a bitmap resampled at a scale a hair off 1, not a vector drawn at a fractional offset.
- **The drift was linear, not alternating.** Each line's centroid, HA's less Vitro's, across the plot:
  vertical lines +0.05, 0.17, 0.32, 0.47, 0.61, 0.75, 0.92 device px from x 81 to 902 (a slope of 0.00106), and
  horizontal ones +0.08 to +0.92 from y 41 to 463 (0.00197). The "alternating" offsets were the same drift crossing
  ECharts' half-pixel snapping (`subPixelOptimize`) at different lines, so a line could jump by 1.5 px either way.
- **HA's right edge line was a device pixel past Vitro's, and cut in half.** It sat at x 983, one pixel at full
  weight, where Vitro drew 1.5 px at 980.5–982. That said HA's canvas was wider than Vitro's chart.

The chart's container explains the size. GeckoView draws HA's 1 CSS px card border one device px wide at 1.5x
(Vitro's `CardSurface.borderPx` does too), so a 672 px card's content box is 672 − 2/1.5 − 32 = 638.67 CSS px.
`ha-chart-base` makes the chart half that tall, 319.33 px (`_getDefaultHeight`). ECharts takes its size from zrender's
`getSize` (zrender 6.1.0 `src/canvas/helper.ts`): the container's `clientWidth` and `clientHeight`, which round to
whole CSS px, so 639 × 319. zrender gives the canvas element that CSS size and a bitmap of `width * dpr` (`Layer.ts`
`resize`), which the canvas truncates: 958.5 × 478.5 becomes 958 × 478. Vitro laid the chart out at 638.67 × 319.33,
with no stretch, since 958 px is whole.

A 958 px bitmap shown over 958.5 px would give a slope of 0.00052. The measured 0.00106 is 959/958, and 0.00197 is
close to 479/478: GeckoView snaps the canvas's box to whole device pixels (25 to 983.5 becomes 25 to 984) and scales
the bitmap over that. The old `canvasStretch` (#1038) assumed the unsnapped box, 349.5/349 for a 233 px chart, from
a desktop Chromium capture.

To check, both dumps now record each chart (`charts`). A local run on the API 29 emulator (2026-12-01, verified)
read HA's canvases as 639 × 319 CSS px with a 958 × 478 bitmap at w672, 291 × 200 (436 × 300) at w324, 464 × 232
(696 × 348) at w498 and 117 × 200 (175 × 300) at w150, all at x +25 and y +13 device px in the card, as Vitro's.

The bottom inset was the last offset. With the stretch fixed, HA's bottom grid line sat 1.25 px below Vitro's. HA's
grid ends 20 px above the chart's bottom, where Vitro used 8 + 12.252. ECharts' label box height is zrender's
`getLineHeight`, the canvas width of "国" (`src/contain/text.ts`). Desktop Chromium measured 12.252 from its fallback
font. GeckoView on Android draws "国" from Noto Sans CJK at one em, 12 px, and 8 + 12 is HA's 20 (**read**, and
matched by the lines: **verified**).

### The fix

- `ECharts.clientSize`: the chart's scene is built at its box rounded to whole CSS px, round half up.
- `ECharts.canvasStretch`: the bitmap (`floor(size * dpr)`) is shown over the box snapped to device pixels
  (`floor(size * dpr + 0.5)`, from Vitro's whole-pixel origin), so 959/958 and 479/478 here.
- `ChartView` clips to the canvas's edge and lets its parents show the one device column past its box, up to the
  first parent with padding to hold it (HA's `.content` is `overflow: visible` around the chart). Without it Vitro
  never drew the plot's right edge, which HA draws in that column.
- `ChartText.LABEL_H` is 12, the label box GeckoView measures.
- `HaGridLayout.LayoutParams.exactWidthCss`: a grid cell's width as GeckoView lays it out. GeckoView sizes a grid's
  tracks in whole app units (1/60 CSS px), so a 3-column section's 36 tracks are 6.05 px each and its full-width card
  497.8 px, not 498 (the run's web slot read 497.8). That card's chart box is 464.47 px and ECharts takes 464. Vitro's
  card is 747 device px, whose 697 px chart alone reads 464.67 and rounds to 465. Layout stays in whole device px:
  only the chart reads the exact width, less what sits around it in the cell.

### Result

A local device run (2026-12-01, verified: `gw_devparity_api29`, API 29 `google_apis` arm64-v8a, `-gpu
swangle_indirect`, the fake HA) drew 10 history and statistics graph cases at the four widths. That is 40 cards, next
to the same cards in run 46671479930:

| | Run 46671479930 | This fix |
|---|---|---|
| Cards over the ink gate (15%) | 20 | 2 |
| Median ink, all 40 | 15.0% | 2.2% |
| Median ink, the 32 history graphs | 15.4% | 3.4% |
| Cards that match | 15 | 28 (the other 12: text at 150 px, the 2 below, a shape or a region) |

- w498, where the grid cell's exact width matters: 0.4–4% (25.9% before on `s-history-graph-base`). Every grid line,
  the plot's right edge and its bottom land within 0.01 device px of HA's.
- w672 at a canvas page fraction under 0.5: 0.2–6%. w150: 0.4–7%, text aside.
- The two still over the gate are w672 cards whose canvas landed at a page fraction of 0.6
  (`s-history-graph-max_y_axis-2` 20.5%, `-hours_to_show-6` 19.6%): see below.

A run without the exact cell width showed the w498 cards at 20–23%, and a first version of it, which cut 309.99998
app units to 309, put a 150 px card at 149.8 and its chart at 116 (13–19% ink at w150). `HaGridLayout` takes a
thousandth of an app unit as whole.

### What's left

- **A canvas at a fractional page y.** GeckoView snaps the canvas's box from where it lands on the page: shown rows =
  round(y + 478.5) − round(y). A canvas at a fraction under 0.5 is stretched over 479 rows, as Vitro draws it. One at
  0.5 or more is shown 478 rows tall, unstretched and starting a row lower, so its lines drift back up to 1 px. In the
  local runs every w672 card at a fraction of 0.6 kept 7–21% ink (`s-history-graph-max_y_axis-2` 20.6%,
  `-hours_to_show-6` 19.6%), and every one at 0.2 or 0.4 fell to 0.2–6%. The harness's alignment of each card to a
  whole device pixel ([Every card at a whole device pixel](../../tools/vitro-parity/README.md), #1368) puts an
  untitled card's canvas at +13.0 in the card and a titled one at +86.2, both under 0.5, which is the case Vitro
  draws. A panel's own page has no such alignment, so there a graph can sit a device pixel off this way.
- **A section in a view whose columns aren't whole.** `exactWidthCss` comes from the section's own width in whole
  device px. Where the view's sections grid makes a section's width fractional (a panel's own column math), the chart
  can still round to the other side of HA's.
- **The text at 150 px.** "Livin…" against "Livi…" in the legend is #1367's, and the statistics graph's
  "Temperatur" clip belongs to the text-metrics lane.

## History graphs: the window's first point, and titles past the card (2026-12-01)

### Question

After #1370 (the canvas stretch and the grid cell's exact width), the graphs were still the biggest family in
`device-known.json`: 154 cards of `history-graph-*`, `s-history-graph-*`, `s-statistics-graph-*` and
`statistics-graph*` with 256 checks. Which of them still differ at `exp/vitro`'s head (68b4b516f), and why?

### How we got here

A local device run of the 53 graph cases that draw on the device (212 cards: API 29 `google_apis` arm64-v8a,
`-gpu swangle_indirect`, the fake HA) at 68b4b516f matched 171 cards, and 201 of the listed checks already passed by a
clear margin: #1370 had fixed most of the family without pruning it. 34 cards were open, in four groups:

| Cards | What differed | Cause |
|---|---|---|
| w150 titles (`history-graph-legend-*`, `statistics-graph*`) | "Temperatur" where GeckoView shows "Temperatures" | Vitro clips the title at the card |
| w150 `history-graph-rows`, `-legend-more` (shape, SSIM 0.04) | A "›" in the crop's left margin on the web side only | The neighbouring 150 px card's title chevron, spilling into this card's margin in HA |
| w672 `s-history-graph-hours_to_show-6` (shape 0.21) | A short vertical stub per series at the plot's left edge in Vitro | A statistics point before the window |
| w150 and w324 statistics graphs (shape 0.46) | One y label a device row off | Not found (below), found on 2026-12-02 (the section on graph labels) |

**The stub.** The history graph merges long-term statistics before the first recorded state (`mergeHistoryResults`,
`src/data/history.ts`): with a 6 h window from 10:08, the last hourly mean before it ends at 10:00. Vitro drew a step
from that point, at 1013.5, up to the first state at 10:08, a vertical at the plot's edge. HA didn't. `ha-chart-base`
gives an all-line chart a `dataZoom` with `filterMode: "boundaryFilter"` (`_getDataZoomFilterMode`,
`src/components/chart/ha-chart-base.ts`), and the pinned ECharts 6.1.0 has no such mode: `AxisProxy.filterData`
(`lib/component/dataZoom/AxisProxy.js`) treats anything but `none`, `weakFilter` and `empty` as `filter`, a strict
`selectRange` on the window (`DataStore.selectRange`), so no point outside it is kept, not even the nearest one (**read**).
Vitro had ported the intent (`boundaryFilter`), not what runs.

> **Corrected on 2026-12-25 (#4429): this reading was wrong.** The frontend adds the mode to ECharts itself
> (`src/resources/echarts/axis-proxy-patch.ts`, the same in 2026.10, 2026.11 and 2026.12): the nearest point outside
> each end is kept (**verified** on its own page: a week and a month of statistics start at the graph's left edge, and
> a tap there shows the hour before it). There was no stub in this case because the first *state* was nearer than the
> statistic at 10:00: on a running clock it's a moment before the window, and so it's the point that's kept. What
> follows about `historyWindowStart` is history too: that function is gone, and a line graph keeps the nearest point
> outside, zoomed or not.

Filtering at the time axis' start broke 28 cards that matched before (shape 0.09 to 0.33). The first state the
history stream sends sits at the moment the card subscribed (the request's `start_time`), and the chart's window is
`now - hours_to_show` when it computes the chart (`state-history-charts.ts`), so a monotonic clock would put the
first state just outside the window and HA would drop it too. On the device run HA keeps it: the run sets the
emulator's clock back to the fake's instant every 20 s (`device.mjs`), so HA's window can start before the stream's
first state (**verified**: the web side draws the first state's segment at the edge in every history case). Vitro's
window now starts at the window's start or the first state, whichever is earlier (`historyWindowStart`), and drops
what's before it: the statistics, an hour or more before the window.

**The titles.** `ha-card` has no `overflow: hidden` (`src/components/ha-card.ts`), and neither do the graph cards'
`.card-header` styles (`hui-history-graph-card.ts`, `hui-statistics-graph-card.ts`), so a title word wider than the
card runs past its end, over the gap and into the next column, and its chevron with it. Vitro's header row already
laid the word out at its own width (`CardHeaderRow`, min-content); three things cut it, found one run at a time:

1. the header row's padding box (`clipToPadding`, its 16 px sides): "Temperatur";
2. the card's hardware layer, which the view gives a card as it builds it, before anything is measured;
3. the card's own padding box, its border inset: "Temperature", the last letter cut at the card's edge. A ViewGroup
   clips to its padding whatever `clipChildren` says. Logging on the device showed the layer gone and
   `clipToOutline` off while the letter was still cut (**verified**).

`CardHeaderRow` now finds the spill as it measures and calls `CardSurface.spillContent()`, which sets `contentSpills`
(no child or outline clip), clears the card's padding clip and its layer, and the view's layer rule skips such a card
on later layouts. The neighbour's chevron in the w150 crops came with it.

### Dead end: the statistics labels

At w150 and w324 one y label of a statistics graph sits a device row above or below HA's ("23" one row lower, "20"
one row higher, the rest equal), which is the whole shape failure (SSIM 0.46, the gate is 0.50). ECharts lays the
grid out exactly as Vitro does: a temporary probe in the web dump read the grid rect (25.5, 21, 264.5 × 159 at w324)
and every label's zrender position (y 52.8 for "23", 148.2 for "20") from the chart itself (**verified**). The rows
differ after that, in how the glyphs land.

A probe page (`tools/vitro-parity/text-advances/canvas_baseline.py`) drew "23" in GeckoView's canvas at 200
fractional positions, as zrender draws a label: GeckoView steps the glyph down a row where the label's middle passes
.205 of a device row with the system Roboto, and .003 with HA's woff2 Roboto (**verified**). The system Roboto's rule
puts every label where Vitro puts it; the web chart has "23" and "20" a row off in opposite directions, which neither
rule gives. Which screens show it changes from run to run (two in one run, four in the next), so something about the
page when the chart draws (a font still loading when its labels are drawn, say) decides it. Left open; those checks
stay listed.

### Result

Local device runs of the 53 graph cases (212 cards), same emulator and fake HA (2026-12-01, **verified**):

| | 68b4b516f | This change, run 1 | Run 2 |
|---|---|---|---|
| Cards that match | 171 | 193 | 184 |
| Open | 34 | 16 | 23 |
| Borderline | 7 | 3 | 5 |
| History graph cards (88) open | 4 | 0 | 3 |

Every history graph title and every `hours_to_show-6` width matches in both runs. Most history cards matched before too (#1370): for them what changes is the list, below. The history cards still open in one
run but not the other are a titled w498 card's title a row off (`history-graph-two`, `s-history-graph-title-pressure`,
SSIM 0.31) and `w672/s-history-graph-max_y_axis-2` (0.42), the fractional canvas y of #1306's "What's left"; the rest
are the statistics labels above. `device.sh --compare-only --prune-known` on run 2, less the two checks run 1 didn't
also pass clearly, removed 197 checks (95 entries gone, 22 trimmed) from `device-known.json`.

The prune's writer (`DeviceParityReportTest`) wrote every key's `/` as `\/` (Android's `JSONObject.quote`), so the
list's whole diff changed; it now writes `/` as the file has it.

## Graph labels by the font's rule, and text boxes that held too much (#1333, #1116, 2026-12-02)

### Question

Two families were left. The statistics graphs at w150 and w324 (`statistics-graph`, `statistics-graph-rows` and 36
checks of `s-statistics-graph-*`) failed the shape gate (SSIM 0.46 against 0.50) on one y label a device row off, which
the previous lane couldn't explain. And #1116's three cases, `calendar-month`, `media-control-playing` and
`s-media-control-name-reading-lamp`, read text clearly heavier than HA's. Data: run 46832386994's shards 0, 4, 9 and 10,
the screenshots and dumps of their batches. There was no device run of my own: the emulators on this machine were other
lanes'.

### How we got here: the y labels

The previous lane had read ECharts' own positions for the labels and they matched Vitro's, so the glyphs had to land
differently. The screenshots show it directly. For each chart whose bitmap isn't stretched vertically (a height whose
device size is whole: 200, 146, 114 and 232 CSS px, so every w150, w324 and w498 chart) I took the y labels' last ink
row on both sides and set it against the label's center, `21 + (H - 41) * i / (n - 1)` CSS px from the canvas' top
(the grid's top inset and its 20 px bottom inset, which the dumps' first and last labels confirm), times 1.5. The
glyphs are the same bitmaps on both sides (same peak values, same shape), so only the baseline row differs, and the
row is a step function of the center's fractional device row `f`:

| Side | Baseline row for a label centered at row `y` | Steps down a row at |
|---|---|---|
| HA's chart in GeckoView (every chart of shard 4 and most of 9 and 10) | `floor(y) + 5`, `+ 6` from the first `f` over 0 | `f` between 0.0 and 0.1 |
| Vitro, before this change | `round(y + 5.25)` | `f` between 0.2 and 0.3 |

Labels at `f` of 0.1 and 0.2 ("23" at w324 is 79.2 device px, "22" at w498 146.1) are HA a row lower and Vitro a row
higher: one label per chart, which is the whole shape failure. The step at .003 is what the canvas probe of the previous
section read for HA's woff2 Roboto, and the one at .205 is the system Roboto's, which the previous lane took for the
rule everywhere. Gecko draws a canvas label in a `@font-face` face by a different rule than in the system font the
page names directly. HA's page defines "Roboto", so its canvas takes the user font even where `local()` resolves it to
Android's file (**verified** by the 145 labels below, **read** for the reason).

**What changed from page to page** (the lead from another lane). In one page, batch b082 of shard 10,
`s-statistics-graph-stat_types-mean` at w324 draws its y labels by the first rule, and the same case at w498, on the
same screen, by the second. Its `-min`, `-unit-empty` and `-unit-kwh` w498 charts take the second too, while b081 of
shard 9 draws w498 charts by the first. A chart that draws before its font face is loaded takes the next family of
"Roboto, Noto, sans-serif": the system Roboto, step at .205. That is a draw-time race, and it explains why the failing
screens changed from run to run (**verified** that both rules occur in one page; **read** that the cause is the face's
load, since nothing in the dumps says when each chart drew). The harness's probe already waits for
`document.fonts.ready`, but the charts had drawn before it, and ECharts doesn't redraw its labels when a face arrives
(zrender caches text widths by font string, and nothing marks the labels dirty).

### The fix

- **Vitro draws a chart label on the row HA draws it** (`ChartView.baselineY`, `HaChart.kt`): the baseline sits
  `MIDDLE_EM` = 0.305417 em (5.4975 device px at 12 px, 1.5x) under the label's center, the row is the nearest whole
  bitmap row, and that row is what's drawn (#1306's stretch applies to the row, as the browser stretches the bitmap).
  The old split was the hhea one, 0.2917 em. Modelling the 145 labels of the four shards whose chart layout matches
  Vitro's (heights 200, 146, 114 and 232): the old rule agrees with HA on 126, the new on 139. The other 6 are two
  w498 charts of b082 drawn by the system rule (above) and four `t-history-graph-*` charts whose rows aren't on the grid
  the model assumes.
- **HA's side is made deterministic** (`parity-extension/content.js`): the extension adds HA's six Roboto faces
  (`src/resources/roboto.ts`: the same `local()` names and woff2 sources) to `document.fonts` at document start and
  loads them, so the faces are in place before any chart draws and the canvas never falls back. They come after the
  page's own faces, so a "Roboto" text or canvas takes them. **Untested on a device**:
  `tools/vitro-parity/test/parity-extension.test.mjs` runs the script on a stub page and pins the faces and their
  sources, nothing more. If a later run still shows a chart by the .205 rule (a baseline one row above `ceil(y) + 5`),
  the race isn't closed.

Both halves are needed. With only Vitro changed, the charts that drew early would be a row off in the other direction
(the 6 above). With only the harness changed, every label with `f` in (.003, .2) would still be a row high in Vitro.

`device-known.json` isn't pruned: that comes from a device run (`device.sh --compare-only --prune-known`), which this
lane didn't have. The 36 `s-statistics-graph-*` checks and the two `statistics-graph` cases should come off it then.

### How we got here: the weight

The weight gate is ink per column of a run's box. For a Vitro run the box comes from the layout's lines, for the web
from Range rects, and the two aren't the same shape.

**The media control card at w150** ("Living Room Speaker" +19.1%, "Reading Lamp" +13.8%; both 2-line names). The card
gives the name 22.4 px lines (`lineBox(..., 1.6f)`: 33.6 device px). Gecko's range rect for a line is the font's glyph
box, the ascent and the descent each rounded up to a device px: 21, 26 and 31 device px at 16.5, 21 and 25.2 px text,
which are all three box heights in the dumps (14, 17.33 and 20.67 CSS px). So the web's box is 33.6 + 26 = 59.6 px
tall, and the TextView's is 2 * 33.6 = 67.2, which VitroDump rounded to 68. The extra 8 px reach down over the
artwork's pale sun, which the gate reads as ink in the text's color direction. Re-running the gate's ink profile on the
same Vitro screenshot gives +19.6% in the 68 px box and -0.5% in a 60 px one, and +14.4% against -1% to -3% for
"Reading Lamp" (**verified** from the screenshots). The glyphs are equal (SSIM 0.76 at w150, no ink share over the
gate), so this is a measurement of Vitro's box, not a difference in how the text is drawn.

`VitroDump.run` now takes each line's box as its glyph box around the baseline, ceil(ascent) above and ceil(descent)
below (`GeckoTextBoxTest` pins the rule with the dumps' numbers). **Untested on a device**: the effect is the gate's
own arithmetic on the saved screenshots.

**The calendar's "+1"** (w324, +12.0% against a ±12.0% limit for a run of one to three glyphs) has another cause. The
"+N" link sits right above the day's number, and each side's box takes in some of the number's glyph tops. Vitro's
link text is 1 to 3 device rows below HA's: the "+" glyph's centroid, by week row, is +2.9, +3.5 and +2.3 at w324, +2.0,
+2.0 and +1.0 at w498, and +1.0 in every row at w672. So its box holds more of the number. The offset is 2 rows in the
first week rows and 1 in the last, which a single constant doesn't fix: the week rows' tops differ by a rounding as
well. I didn't change `CalendarCard`'s link placement without a device to read the rows back (**not fixed**). It needs
the rows' device tops from HA's page (`.fc-daygrid-day-frame` rects) to place the link by its row.

**w672's "+1 more" +81.9%** is a different failure. HA shows Fri Nov 6's one event as a dot, and Vitro, whose first
week row is short, says it doesn't fit and draws "+1 more" there (the "extra in Vitro" text check). A run with no
partner has no weight to compare, and the 81.9% is the gate pairing it with a neighbor. That row's fit rule is off by
under a CSS pixel at that width (**not fixed**; **read** from the screenshot and the dump's boxes).

Update 2026-12-21 (#3495, **verified** on 244 weeks of its device dumps): a week's events have the week's height less its
day top, 1 px **and the week's own bottom line** (FullCalendar's `computeFgDims`: the shortest day's `main` box); the last
week's line is the box's. Vitro counted that line in. Weeks at their minimum height come out at 0.000 px of room only with
it taken off, and a 672 px week with 46.98 px hides the two events that need 47.07.

### Result

No device run, so the effects are **verified** only by the gate's arithmetic on the saved screenshots and dumps, with
host tests for the rest.

- #1333: the statistics graphs' labels should match at w150 and w324, and every other chart with a label at `f` in
  (.003, .2). Confirm with a device run, then prune.
- #1116: `media-control-playing` and `s-media-control-name-reading-lamp` should lose their weight failure at w150 (their
  w324 shape, SSIM 0.06, is a separate known check). `calendar-month` keeps its weight at w324 and its text at w672,
  for the causes above.

## Special rows: a button 1 px short, and text that fits by a pixel (2026-12-01)

### Question

`device-known.json` held 101 card-widths of `s-row-*` cases, the entities card with one special row (button,
call-service, perform-action, conditional, entity, sensor, text, weblink). Which still differ, and why?

### How we got here

The list came from the device run's first full pass, and fixes since then (the row name cut at its box, #1269; the
error card in place of a row HA can't make) had already changed most of these cases. So the first step was the two
latest completed exp/vitro push runs, 46657752120 (fa60b6608) and 46671479930 (1f60b68c9), all twelve shards
(`gh run download <run> -n vitro-parity-<n>`). Of the 220 `s-row-*` card-widths, 218 matched in both runs. Two
differed, each on the weight check alone:

| Card | GeckoView | Vitro |
|---|---|---|
| `w150/s-row-button-action_name-go` (name "Run", button "Go") | "Ru", cut under the button | "R…" |
| `w324/s-row-text-icon-mdi-lamp` (text "Bins go out tonight") | "Bins go out tonig…" | "Bins go out tonight" |

The button row looked like a squeeze rule gone wrong, since `EntityRowView.squeezes` decides between "R…" and a
cut name. Measuring the strips pointed elsewhere first. At every width and in all 20 button-row cases, GeckoView's
pill was 1 device px wider than Vitro's (fill coverage on a row 6 px into the pill: 48.88 px against 47.82 for "Go",
58.88 against 57.82 for "Run"), with the right ends in the same place. HA's `ha-button` is Web Awesome's button:
12 px in (`size="s"`, ha-button.ts:98-105) inside a transparent border of `--wa-form-control-border-width`
(wa.globals.ts:46 and 24, core.globals.ts:6: 1 px), with its fill painted under the border. Gecko floors a border to
whole device px, so at 1.5 the pill is the label + 24 px + 2 device px. Vitro's other `ha-button` ports already count
that border (13 px sides for the plain buttons, 17 px for the 40 px one). The button row left it out, so its pills were
1 px short. **Read** (frontend 20261125.1) and **verified** against the strips.

That doesn't settle "R…" against "Ru", though. To isolate GeckoView's layout, the rows went into desktop Firefox
(the same Gecko layout) at `layout.css.devPixelsPerPx` 1.5, with HA's CSS for both rows and the emulator's own
Roboto 2.138 (`/system/fonts` of the API 29 `default` image, read with `debugfs` at the system partition's offset in
`super`), measured through Marionette after `document.fonts.ready`:

| | Desktop Gecko, Roboto 2.138 |
|---|---|
| Name box beside the "Go" button | 28.75 device px (button 64.25: 26.25 + 36 + 2 of border) |
| "R" + "…" | 12.95 + 14.05 = 27.00 |
| Text row's text box at w324 | 177.00 |
| "Bins go out tonight" | 176.03 |

Desktop Gecko draws "R…" and the whole text, as Vitro does, and Gecko's marker logic agrees: `TextOverflow.cpp`
keeps a character whose advance fits before the marker (`nsTextFrame::MeasureCharClippedText`), and drops the marker
only when none does. GeckoView on the API 29 emulator cuts both strings, so there its text measures 1-2 px wider than
on desktop Gecko or Android's own text stack, with the same font files. Rounding each glyph to a whole pixel would
explain the text row (178) but not the button row (13 + 14 = 27, still under 28.75). **Untested** beyond that: it
needs a measurement inside GeckoView on the emulator. It's the family of the ellipsis that cuts at another character
(#1070), not a row's port, so both cards stay in `device-known.json`.

### Result

- The button row's pill counts its 1 px border (`SpecialRows.buttonRow`, `CardSurface.borderPx`).
- 99 `s-row-*` entries left `device-known.json`: their cases matched at all four widths in both runs. The two above
  stay.

## A section whose cards are all hidden (2026-12-02)

### Question

On the device run's screens, a section holds one card, so a conditional that hides its card should leave no section.
Does Vitro drop it as HA does, and what moves when it doesn't?

### How we got here

- **The symptom** came from the #1358 lane: `w150/t-conditional-state-on-to-outlet-on` got the alarm panel's chip in
  its GeckoView crop and not in Vitro's, as if the cards around it sat one cell off.
- **HA's rule** (read: frontend 20261125.1, and `dev` at the time of writing). `hui-card` sets `hidden` on itself when
  its conditions fail or the element it holds is `hidden` (a conditional card). `hui-section._updateVisibility`
  hides the section when `content.length > 0 && content.every((element) => element.hidden)`, and re-runs on every
  `card-visibility-changed`. `hui-sections-view` has `.section:has(hui-section[hidden]) { display: none }`, so the
  section's cell is dropped from the grid, and `_computeSectionsCount` adds up `column_span` of the sections that are
  not `hidden` into `_sectionColumnCount`, which gives `--content-column-count` (and the span a section can take).
  A section with no cards at all stays (`content.length > 0`).
- **Vitro's gap.** `buildSectionsLayout` wrapped a section in its own `visibility` conditions only. A conditional card
  inside went `GONE`, but its section stayed in the grid: an empty cell with a row gap, and a column count that
  included it.
- **What the run says** (verified: run 46820072777's `batch.json`, `web.json`, `vitro.json`, 2026-12-02). Of all
  the screens, only `b091` holds hidden sections: `t-conditional-added-to-removed`, `-available-to-unavailable` and
  `-state-on-to-off` at all four widths, 12 sections. HA's page has no slot for them, and Vitro's dump has none
  either. The cards after them are placed differently: 44 of that screen's slots are
  more than 1.5 px off HA's. The first, `w672/t-conditional-state-on-to-outlet-on`, sits 72 px too low (three hidden
  rows, 24 px of row gap each), and the 498 and 150 rows after them land in other columns (`w498/t-entity-added-to-removed`
  at x 30 where HA has it at x 552, beside the card before it). The crops follow each card's own box, so
  most cases still matched, but a card's overflow lands in the crop of whatever sits beside or below it, so the
  neighbor of a shifted card can fail on pixels that are not its own.

### Result

- A section hides itself when it has cards and every one is `GONE` (the cards a state change shows or hides, and an
  error card in a slot), with no fade of its own, and shows again when one comes back. A card's
  hide or show tells its grid (`HaGridLayout.childVisibilityChanged`), the section's check runs again, and the
  sections grid counts its columns again from the span of the sections that show (`buildSectionsLayout`). A
  `full`-width card follows its section's columns (`HaGridLayout.LayoutParams.full`).
- A section with a `title` stays (the title shows), as a heading card would.
- `SectionsHiddenTest`: a hidden-only section, one that comes back and goes again on a state change, one with a
  hidden and a shown card, one with no cards, a wide section, and the row gap.
- **Untested on the device** here: no emulator run. Expected to change: the 44 shifted slots of `b091` and the
  `t-conditional-*` cases' neighbors in any screen with a hidden-only section; none of them was in
  `device-known.json`, so there is nothing to prune yet.

## Logbook rows and the alert tile at 150 px (#1312, #1334, #1050, 2026-12-02)

### Question

PR #1416's device run (46820072777, all twelve shards) left 8 logbook cases and 7 alert card-widths failing. All of them
were at the narrowest width except the vertical alert's four. What differs in each, and is it Vitro's?

### How we got here

The shards' `report.json` and dumps (`web.json`, `vitro.json`) were read for every non-matching `logbook` and `alert` case.
At 324, 498 and 672 px the logbook cases already matched (the issue's 31 cases came from an older run), so what was left
was `w150`: SSIM 0.17 and "shows other characters" on the time ("9:03:00 A" on the web, "9:03:0" in Vitro). The alert
had three kinds of failure: a text cut (`alert-clear`: "Locked · 3 hr.…" against "Locked · 3 hr…"), a neighbor's bleed
(`alert` and `s-alert-entity-unset`: SSIM and region color on the card's left margin) and the vertical card's slot (a size
of 16.7 px at all four widths).

**The logbook's time.** The strips show HA's time chip running on over the chevron to the card's edge, and Vitro's cut
off 17 CSS px short of it, with no chevron at all. 17 is the row's 16 px of padding plus the card's border: `row` cleared
its children (`clipChildren = false`) but not `clipToPadding`, which a `ViewGroup` with padding has on, so everything the
trailing block spilled past the padding was cut. HA's scroller (`ha-logbook`'s `.container`) clips at the card's border.
**Read** (the code's own comment said the card's scroller does the clipping) and **verified** against the strips.

**The logbook's rows, a few px low.** With the clip understood, the strips showed a second difference: Vitro's second day
header ("Yesterday") sat 2 px lower than HA's at its first line and 3 px by its third. Measured on the strips, the text
bands drift apart by about 1 px per three-line value. `CssLineBoxSpan` rounds each line's height on its own (22.4 CSS px
is 33.6 device px, so 34), where Gecko stacks line boxes unrounded and snaps each edge where it falls: three lines are
101 px, not 102. The rows have the same problem one level up. A three-line value's track is 33.6 × 3 plus `.body`'s 1 px
border, 101.8 px; a day's last row (no border) is 100.8; `LinearLayout` gave each a whole number. Over a header of two
lines, three rows and the next header that adds up to 2.4 px, against the 2 px seen in the strips (**verified**: the same
arithmetic from both sides).

**The alert's width.** `web.json` has HA's info box at 84.67 CSS px (127 device px) and Vitro's at 126.
`ha-tile-container`'s `margin: calc(-1 * var(--ha-card-border-width, 1px))` is 1.5 device px where GeckoView draws the
border at 1 (floored), so the container runs half a px past each edge and snaps to a px past the far one (`TileCardView`
already does this, #1284). `HaTileLikeCardView` didn't, so "3 hr." missed fitting by a pixel. The vertical alert's
"Open · 5 min. ago · Ha…" (web) against "… · H…" (Vitro) is the same pixel (an info of 202 and 201). **Read**: the web's
text starts at 955.667 CSS px, the card at 900, so the container starts at 899.667.

**The neighbor's bleed.** The gray at the left of `w150/alert` is the alarm panel's state chip in the cell beside it. HA
draws it past the card's edge into the 24 px gap, and Vitro cut it at the header's 16 px of padding (`AlarmHeader` had
`clipChildren = false` but not `clipToPadding = false`, the logbook's bug again). The alert's own pixels match.
**Read** from the strips' pixels (158 gray in the alert's margin only on the web side); **untested** as a fix.

**The vertical alert's slot.** `hui-alert-card`'s host is a block that fills its two-row cell (120 px) around an `ha-card` as
tall as its content (103 px). Vitro made the view the card, so the slot HA's page reports (the host) and Vitro's (the
view) differed by 16.7 px, with the pixels matching. The view is now the host: it fills the cell, and its surface, border
and shadow stop at the card (`HaCardDrawable.bottomInset`); a touch below the card isn't the card's.

| Cases | Cause | Fix |
|---|---|---|
| `w150/logbook`, `logbook-user`, `s-logbook-*` (6), and `t-logbook-*` at 150 | the row clipped at its padding; line boxes rounded one by one; rows in whole px | `row.clipToPadding = false`; `CssLineBoxSpan(cumulative)`; `LogbookList` places each row at the rounded running total (`LogbookCardTest`) |
| `w150/alert-clear`, `s-alert-vertical-true` text | the info a px narrow | `AlertCardView`'s container margin (`ConfigOptionParityTest`) |
| `w150/alert`, `s-alert-entity-unset` | the alarm panel's chip clipped at its header's padding | `AlarmHeader.clipToPadding = false` (`CoreCardParityTest`) |
| `s-alert-vertical-true` at every width | the view was the card, not HA's host | the host fills the cell, the surface stops at the card (`ConfigOptionParityTest`) |

### Result

Four causes, each a few lines. The known entries of every case they explain left `device-known.json`, and the vertical alert
left `open.json`. **Untested on the device**: the host tests pin each number, but the device run on this branch's pull
request is what shows whether the eight logbook cases and the alert's seven card-widths match.

### How to reproduce

```sh
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*LogbookCardTest*' --tests '*ConfigOptionParityTest*' --tests '*CoreCardParityTest*'
gh run download 46820072777 -p "vitro-parity-[0-9]*" -D <an empty folder>   # the shards the numbers above come from
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 'logbook*,s-logbook-*,alert*,s-alert-*'
```

## Mushroom's unavailable look, and a vertical card a px low (#1345, #1242, #1340, 2026-12-02)

### Question

Run 46820072777 left the Mushroom select card's unavailable look (`m-mushroom-select-select-unavailable`, ink 17 %
at all four widths) and `s-mushroom-select-icon_type-none` (ink 29-33 %), the number card's
(`m-mushroom-number-number-unavailable`, ink 16.6 %), and the grid card's `mushroom-template-empty-parts` (ink 19-30 %)
open. Was it one cause?

### How we got here

The strips showed no card of its own: the number and select cards drew the same card as HA with a few small shapes
differing, and `ink` leaves the text boxes out, so the share of a card with little ink is the share of those shapes.
`s-mushroom-select-icon_type-none` has no icon at all, so its non-text ink is the menu's arrow alone: 33 % was one
arrow in the wrong gray. Measuring the pixels of the strip's PNGs (**verified**, 2026-12-02):

| What | HA | Vitro |
|---|---|---|
| The select menu's arrow | 225 (the text color) | 194, under the menu's fill |
| An unavailable number or select's icon | 111 gray symbol, 24 px, on the 20 % disc | the secondary text color on an 8 % disc, 22 px |
| The `?` badge | 3 px past the shape (the strip's tops 63) | 4 px (64) at 1.5x |

The arrow is an `ha-svg-icon` (`position: relative`), painted after the menu's `::before` fill, where Vitro drew
the fill over every child. The icon is Mushroom's `.shape.disabled` (`--icon-color-disabled`, `--shape-color-disabled`)
at `--icon-symbol-size: 0.667em` of its 36 px, and `isActive` is false for `unavailable`, `unknown` and `off`. Both
came from PR #1358's branch (`edu/vitro-mushroom-parity`), whose merge into batch 5 this note follows. The template
card's `empty-parts` is its height fix (the 83 px row and the 22.4 + 14.4 px lines, `MushroomTemplateHeightTest`).

So the three issues were one family, and #1358's changes were the fix. What the merged branch drew on one API 29
emulator (own AVD, own adb server; the card ids above plus `grid`, `mushroom-select` and `mushroom-number`, 11 cases,
44 cards, **verified** 2026-12-02):

- Before the second fix, 43 of 44 cards matched, and `w498/mushroom-template-vertical-grid` was borderline at ink 15.4 %,
  where run 46820072777 had it at 0.0 %. The new row heights had moved the sofa on the padded card.
- Vitro's row for that card sat at 19 px, HA's content at 17.5, drawn at 18. `buildMushroomTemplate` centers the row
  in a `FrameLayout` with margins of 0 and -1 px (`.container`'s -1 px against the 1 px GeckoView draws).
  `FrameLayout` centers the child's box and then shifts it by `topMargin - bottomMargin`, a whole px down, where the web
  centers the margin box. A card with nothing to center (the card-mod padding fills it) drew a px low; its neighbor,
  centered in a taller box, rounded the same way by luck.

### The fix

`TileCardView.layoutCard` centers a Mushroom row by its margin box: `padding + round(free / 2) + topMargin`.

### Result

All 44 cards matched at the four widths. Ink at the worst widths: select unavailable 2.7 %, number unavailable 3.6 %,
icon_type none 3.2 %, empty parts 9.4 %, vertical grid 8.6 % (w498; 15.4 % before). `device-known.json` lost its
entries for `grid`, `grid-square` (w150), `mushroom-template-empty-parts` and `s-mushroom-select-icon_type-none`.

### What's left

- The text in a padded vertical card sits 1 px low in Vitro at every width: the first line's baseline is HA's
  `round(top + b)` with `top` fractional (101.5), Vitro's `top + round(b)`. Text boxes are out of the ink, so it
  doesn't fail anything (**read**, from the dump's boxes and the strip's rows; not fixed).
- The `?` badge sits 1 px lower than HA's at 1.5x (`px(3f)` is 4, HA's -4.5 snaps to 5). Not measured as a failure
  (**read**).

## The date card's lines, a Bubble name's ellipsis, and a run's box (#1405, #1341, #1311, 2026-12-02)

### Question

Run 46832386994 (the full device run of PR #1416, twelve shards) still lists the date card's four cases
(`s-date-date_size-large`, `-medium`, `s-date-title-living-room`, `date-large-title`), the markdown card's
`markdown-table` and `markdown-cardmod`, and Bubble Card's `m-bubble-state-cover-closed-position` and
`m-bubble-state-wrap-sensor-long-name`. All of them fail at 150 CSS px only. What differs in each, and what can a host
test pin of it?

### How we got here

The shards' dumps (`web.json`, `vitro.json`, the two screenshots of every screen) have everything a card's strip shows,
so each case was read from them: its slot and its text runs with their boxes (`tools/vitro-parity/debug/device-dump-read.py
slot`), and the screenshots' ink rows (a throwaway script over the PNGs: the rows of pixels that differ from the
background, one run per line of text). HA's side was read from its source at the frontend release the harness
pins (20261125.1, `hui-date-card.ts`) and Bubble Card's at v3.4.3 (`text-scrolling.js`, MIT).

**The date card, two causes.**

1. *Lines.* The strips differ in the words ("Thur… Nov…" against "Thurs day,", and "Thursd… Novem… 12" against
   "Thursda y, Nov ember"). `.date-text` is `white-space: pre-line; overflow: hidden; text-overflow: ellipsis;
   max-width: 100%` (hui-date-card.ts, **read**). In Gecko a line breaks at a space only, so a word wider than its
   box (at 40 px "Thursday," is wider than the card's 116.67 px) stays whole, overflows its line and takes its own "…"
   from the block's `text-overflow`; an overflowing line is start-aligned, and only a line that fits is centered (CSS
   Text 3, 7.1). Android's StaticLayout breaks inside the word. **Verified** against the web dump (`lines: 2`, `visible:
   "Thur… Nov…"`) and the strips.
2. *One pixel.* `date-large-title` fails ink (18.3%) and `s-date-title-living-room` weight (+11.2%) at 150 px with the
   text the same on both sides, and both pass at the wider widths. The ink gate leaves the text runs' boxes out, so a
   glyph shifted by a pixel shows only where ink sits outside the boxes: here the clipped halves of the title ("Today",
   cut at the bottom) and of "12", which the dumps don't list as texts. Rows of ink in the two screenshots, in device px
   from the card's top (`date-large-title`, w150):

   | | Title | "Thu" | "12" |
   |---|---|---|---|
   | GeckoView | 32–43 | 73–118 | 146–154 |
   | Vitro | 31–42 | 72–117 | 145–154 |

   Both sat a pixel higher in Vitro, the clip at the bottom at the same row; at w324 the title was 1 px higher and the
   date 2 px. Two causes, both **verified** by predicting the web's rows:

   - The baseline. `CssLineText` put it where Blink does (the font's ascent and descent rounded to whole CSS px, the
     half-leading floored): 33 px under the title line's top at 36 px, where GeckoView's 34.1 (FreeType rounds 33.4 and
     8.8 out to 34 and 9, the 43.2 px line's spare 0.2 split evenly) lands on 34. `CssLineBoxSpan.geckoAbove` has done
     this for the other cards since #1300; the date card still used the Blink split.
   - The heights. `DateColumn` shrank its items with integer heights (the title 43, the date 216, the room 112:
     41 and 71). Flex works on exact ones: the title (43.2) and date (216) and the 18 px gap overflow the 130 px inside
     the padding by 147.2, so the title shrinks to 18.67 and the date to 93.33, which puts the date's top at
     24 + 18.67 + 18 = 60.67 inside the column (61 + 1 for the border), its bottom at 154 (the web's last row
     of "12"), and its first baseline on the pixel nearest 60.67 + 56.5. At w324 the same arithmetic gives the date's top
     at 85 (the web's range starts at 85.5 with its half-leading).

**The Bubble name.** With `scrolling_effect: false` Bubble sets `display: -webkit-box; -webkit-line-clamp: 2;
text-overflow: ellipsis` on the name (`applyNonScrollingLayout`, **read**). The web at 150 px shows "Upstairs / Guest…",
Vitro "Upstairs / Guest Bed…". Gecko lays the lines out first and puts the "…" after the last kept line's own text, and
"Bedroom" didn't fit line 2, so it isn't on it. Android's END ellipsis fills the last line from the text that follows. At
324 px the web reads "…Window By Th…", the same rule: line 2 is "Next To The Window By The", and "The…" doesn't fit, so one
letter goes. **Verified** (both strips, and the web probe's own model of the clamp, which already worked this way).

**The cover case's neighbor.** `m-bubble-state-cover-closed-position` at 150 px fails ink (68.8%), shape (SSIM -0.12) and
region color (Δ0.45) with the card itself drawn the same on both sides (name, state and icon at the same boxes). The
web crop holds something else: a light grey pill ("…able") at the bottom left. Batch b015's section 30, the card
before it, is `m-alarm-panel-alarm-control-panel-unavailable`, and HA doesn't clip its state chip: the chip's text runs
from x = 496.4 to 559.2 CSS px, past its card's right edge at 528, into the Bubble's crop, which starts 8 px before its
slot at 552. Vitro's alarm panel clips the chip at the card's edge ("Un" in the strip). So the difference is the alarm
panel's, seen from its neighbor: **verified** from the dumps' boxes and both strips.

**The markdown card.** Six of the issue's seven cases already match: `markdown-basic` (four widths) and
`markdown-cardmod-has` (w324, w672) are listed as stale, as are five of `markdown-table`'s six checks, and
`s-markdown-text_only-true` matches at all four widths. Two cases remain at 150 px.

- `markdown-cardmod` width +3.9% (“21.4 °”). Both sides' ink runs from device px 1124 to 1257 (133 px), the same. The
  gate measures the ink inside the run's box, and the web box (the union of Gecko's per-character ranges) ends at
  (748 + 88.13) × 1.5 = 1254.2: under `h1 { letter-spacing: -0.02em }` each character's range is its advance less the
  spacing, so the last glyph overhangs its range by up to the spacing, and the web side measured 3 px less ink than it drew.
  Vitro's box (137 px) holds it all. A probe artifact, not a rendering difference: **verified** by the two ink extents.
- `markdown-table` text characters ("21." and "3." on the web, "21" and "3" in Vitro). The table is `nowrap` and wider than
  the 150 px card, so every column takes its min-content and the third starts where the second's text ends. The web's
  starts at 1028.67 CSS px (942 + 86.67, Gecko's advance of "Living Room", which is also HarfBuzz's at wght 400 and opsz 15 on
  core's `inter.ttf`: 86.66), Vitro's at 1031.33 (942 + 89.33, the Android measure rounded up to 134 device px). So the "."
  of "21.4°" falls just past the card's edge in Vitro and just inside it on the web. The cause is one step further: Vitro's
  text is wider than Gecko's.

**Where the width comes from (partly).** Pairing every single-line run of an Inter page (family `Google Sans, Product
Sans, Inter…`; `device-dump-read.py widths`) in the twelve shards by slot and text, 315 pairs, Vitro's box less the web's, in device px (three
more sizes, 9.4, 9.6 and 12.25 px, are within 0.08 a character):

| Size, weight | Runs | Mean difference | Per character |
|---|---|---|---|
| 12, 400 | 124 | +0.55 | 0.22 |
| 12, 600 | 8 | +0.63 | 0.10 |
| 14, 400 / 500 | 22 / 115 | +0.35 / +0.56 | 0.04 / 0.05 |
| **15, 400** | **18** | **+2.36** | **0.31** |
| 17, 400 | 6 | +0.41 | 0.10 |
| 24, 400 | 4 | +0.40 | 0.10 |
| 56, 300 | 3 | +0.83 | 0.17 |

Only 15 px at weight 400 is wide (all 18 runs are the markdown card's table cells and `h4`): "Living Room" 133 device px
against Gecko's 130, "Fridge" 69 against 67.15, "Humidity 47%" 154 against 149.85. The Robolectric host measures all
three as Gecko does (86.67, 45.33 and 100.0 CSS px, an exact multiple of one device px at 1.5), so the difference is
the API 29 emulator's. What it isn't: hinting's whole-pixel advances (the rounded sum for "Living Room" is 129, the
ceilinged 136, the observed 133); letter spacing (17 px text in the same table is within 0.1); weight in the glyphs
(the widths match Inter at wght 600 to 0.15 px for all three strings, 88.53 / 45.91 / 102.63 CSS px against 88.67 /
46.0 / 102.67, but the ink's weight gate is +3.0%, nowhere near what 600 would give). **Untested** beyond that: an
androidTest that prints `Paint.measureText` and `getRunAdvance` of "Living Room" at 22.5 px for opsz 14 to 17 would
say whether Skia's FreeType on API 29 mishandles an in-between optical size, and it needs a device. Not fixed here.

### Result

- The date card's `.date-text` and `.date-title` are `GeckoWrapText` (`GeckoWrap`): lines break at spaces, each
  overflowing line takes its own ellipsis and starts at the box's start, a line that fits is centered, a title is one
  cut line. `DateColumn` flexes exact heights and snaps each edge to the nearest device px; `FlowLineSpan` puts each
  baseline on the px nearest its exact place with GeckoView's split (`SmallCoreCards.kt`).
- Bubble's wrapped name is a clamped `GeckoWrapText` (`BubbleTextLine`): the "…" goes after the last kept line's own words
  (`GeckoTextCut.keepForClamp`).
- The web probe's run box takes a negative `letter-spacing` back (`devicepage.mjs`); a Chromium test pins it.
- `device-known.json` lost the eight entries these changes fix (the four date cases, the Bubble name case, `markdown-cardmod`)
  and the stale ones the run listed (`markdown-basic` ×4, `markdown-cardmod-has` ×2, five of `markdown-table`'s six
  checks). **Untested on a device**: the host tests below pin the layout's numbers and the algorithm, and the next device
  run is what confirms the cases pass; if one doesn't, its entry goes back with the numbers it measures.
- Still open: `m-bubble-state-cover-closed-position` (the alarm panel's chip, above) and `markdown-table`'s text characters
  (the 15 px Inter width).

Tests (host): `GeckoWrapTest` (the break and cut rules on stand-in advances, `FlowLineSpan`'s rounding for the date's three
sizes), `CoreCardParityTest` (a 150 px date's words cut and aligned, the column's boxes 24–43 and 61–154 at 1.5x, a title
cut on one line), `BubbleWrapTest` ("Upstairs\nGuest…" at 150 px, the full second line at 324), `devicepage.e2e.test.mjs`
(the letter-spacing box, with `GW_VITRO_DEVICEPAGE_E2E=1`).

## Layout card and Sections cases: what the glass theme and a spill left (2026-12-02)

### Question

PR #1416's device run (46832386994, head `ba931998b`) still failed 14 card-widths across nine issues that all sit in a
layout-card, a Sections view or a Masonry view: #1338 (layout-card), #1343 and #1121 (a tile in a layout-card), #1349,
#1406, #1404 and #1409 (an island in a layout-card or a Sections card), #1109 (a Sections tile's text weight) and
#1413 (a whole Masonry view). Most were the `glass` variant. What does the glass theme change, and which of the 14 is a
Vitro drawing bug, which a measurement, and which a limit of how Vitro draws an island?

### How we got here

The issues' own tables were stale: the layout-combos lane had already fixed most of what they list (a tile's
min-content in a `1fr` column, a layout-card that paints past its edges). So the run itself was the spec. The shards
that hold these cases were read from `gh run download 46832386994 -n vitro-parity-<n>` (shards 0, 1, 2, 5, 8, 10 and 11),
and the cases' rows read out of each `report.md`. What still failed, and the check that failed:

| Case at the width | Fails |
|---|---|
| `w324/layout-card`, `w324/s-layout-layout-grid-template-columns-1fr-1fr` | visible text of one tile |
| `w150/s-layout-layout-padding-4px-0px-4px-0px` | visible text of two tiles |
| `w324/x-layout-card-tile-plain-glass` | visible text of one tile |
| `w150/x-layout-card-tile-plain-dark` | weight -46%, width -16% of "Patio Heater" |
| `w150/x-sections-tile-cardmod-light` | weight -6.1% of "Kitchen Pe…" (limit 6%) |
| `w150/x-layout-card-island-cardmod-glass`, `-plain-glass`; `w150/x-sections-island-cardmod-dark`, `-glass`, `-light`; `w150/x-sections-island-plain-glass` | ink, shape, region color |
| `view/d-masonry-home` | shape (SSIM 0.19) |

Every other width of every other case in the list matched. Each case's batch (`build/vitro-parity-device/b<n>/`) holds
both engines' raw dumps (`web.json`, `vitro.json`) and screenshots, which is where the numbers below come from.

#### 1. Four text cases: the window clipped Vitro's text, not the card

`w324/layout-card`'s web text is "Reading Lamp Reading" and Vitro's "Reading Lam", and the cards look the same. The
text boxes say why: the grid's second column starts 277 CSS px into a 324 px card (the first tile keeps its whole
min-content), so that tile's name runs from 1002 to 1149 CSS px, and the canvas is 1080 wide. Vitro's dump
(`VitroDump.run`) read the visible rect with `View.getGlobalVisibleRect`, which ends at the *window*. The web probe
(`devicepage.mjs`, "every clipping ancestor up to the card") has no viewport in its clip. The other three cases have
the same shape: the card's last column of tiles sits at 900 CSS px, and "Patio Heater" ends past 1050 plus its spill.
Read from `vitro.json` against `web.json` (**verified**, 2026-12-02): every cut text's box ends at or past 1620 device px,
the canvas's width, and the same tiles at the widths where they end inside it matched.

The cards drew alike, so the fix is in the dump. `SlotClip.visibleRect` walks `ViewGroup.getChildVisibleRect`'s rules level
by level and stops at the card, as the web probe does: a child's matrix and offset; a group's bounds when its own parent
clips children (AOSP's rule, which a first draft of the walk got wrong by clipping to the card's padding box even with
no padding: `CLIP_TO_PADDING_MASK` needs some padding as well); its padding when it clips to padding and has some.

#### 2. `x-layout-card-island-cardmod-glass`: a lock card 7 CSS px narrower than HA's

This case opens its row, so nothing spills over it, and yet its shape fails: the unlock button's icon sits 3 to 5 device px
left of HA's. Measured across the pill's row in the two screenshots (**verified**): HA's pill runs 225 device px (150
CSS), Vitro's 215 (143.3), and the layout-card's second tile starts 6.7 CSS px closer (text at 291.3 against 298 in the
dumps). The dark twin matched. The one thing the glass theme changes for an island is its font, `Google Sans, Product
Sans, Inter`. The island measures its card's min-content once, with `width: min-content`, and reports it again only when
`#mount` resizes. Inter loads after that measure, `#mount`'s box doesn't change, and nothing measures again. "Front Door
Lock" is 108 CSS px in Inter (the dump) and about 100 in Roboto, the fallback, which is the 7 px. The number fits,
but the order of the load and the measure wasn't observed (**read**; **untested** on a device: it needs the island
page's log).

The page now measures again on every `loadingdone` of `document.fonts` and when `ready` resolves (`WebIslandCardView`,
`wireResize`).

#### 3. The islands and tiles a neighbor's spill lies under: left as they are

Five island cases and `x-layout-card-tile-plain-dark`'s weight share a cause that isn't the card. A layout-card whose
first tile is wider than half the grid paints its second column past its slot (HA does, and Vitro draws that since the
layout-combos lane). At w150 the second tile lands on the next section. When that section is a native card, Vitro paints
the two as HA does. When it is an island, HA shows the tile through the island's card (`card_mod: ha-card { background:
none }`, or the Glass theme's 4.5% white fill) and Vitro doesn't: an island's page paints an opaque color under its
card (`WebIslandCardView.themeCss`: Gecko gives a page an opaque canvas), so what lies under the island is hidden.
Read off the strips and the dumps (**verified**):

| Case | The spill HA shows under or in it |
|---|---|
| `x-layout-card-tile-plain-dark` | its second tile's "Patio Heater" runs 620 to 700 CSS px, under the island of `x-sections-island-cardmod-dark` (552 to 702): the island hides Vitro's copy of the text, so its weight is 46% under |
| `x-sections-island-cardmod-dark`, `-light`, `-glass` | the tile of the layout-card on their left, which shows through their transparent card |
| `x-layout-card-island-plain-glass`, `x-sections-island-plain-glass` | the same tile, seen through the Glass card's fill |

The plain dark and plain light islands match, because their opaque card hides the spill in HA too. Drawing these means an
island that is transparent where its card is, composited over the native views under it. The note in `themeCss` says a
GeckoView page can't do that (it is white where transparent), and this lane had no emulator to try it on. **Not fixed**:
the cases stay in `device-known.json` with their issues. (The section "Spills over islands" draws the spill over the island instead, and [the island's page paints it under its card](#island-cards-inter-in-the-page-and-the-spill-under-the-card-1349-1404-1406-1409-1161-1221-2026-12-02) since.)

#### 4. `x-sections-tile-cardmod-light`: 6.1% against a 6% limit, with nothing to see

The tile's "Kitchen Pe…" is overlapped by the previous section's "Patio Heater", which both sides draw. The two screenshots'
ink in the run's box, summed as contrast over its background, is 786.1 (web) and 788.8 (Vitro), +0.3%, and the text
boxes sit at the same CSS px in both dumps (781 and 781.3). The profile gate's 6.1% comes from how the overlap splits the
columns of the ink profile. No gate was touched and nothing changed for it: no one could point at the difference.

#### 5. `d-masonry-home`: the toggle's border, thumb and shadow

The worst SSIM square (0.19) sits at the first toggle, and the strips differ there by more than antialiasing. The strip is
1:1 device px, so its columns read straight (**verified**, 2026-12-02; the track's top-left corner is column 3, row 158):

| | Gecko (HA's `ha-switch`) | Vitro before |
|---|---|---|
| Track border | one solid device px (rows 158 and 187, `(0, 154, 199)`) | 1.5 px: row 158 and half of 159 |
| Thumb, on | columns 35 to 55, rows 163 to 183, edge pixels solid | 34.5 to 55.5, 162.5 to 183.5: half a pixel into each neighbor |
| Green channel of the track (46) in the rows under the thumb (184 to 186) | 22, 28, 35 | 20, 25, 68 (the last blended with the border) |
| The same above it (160 to 162) | 45, 44, 41 | 43, 37, then the thumb's half-covered edge |

Gecko floors a border to whole device px, and snaps a box to the pixel grid once it settles. The thumb's room in the track
is (30 - 21) / 2 = 4.5 px, which rounds half up to 5 (the web thumb's top is 5 below the track's); its position when on is
57 - 4.5 - 21 = 31.5 from the left, which rounds to 32 (the web's 35 - 3). The shadow is `--ha-box-shadow-s`, `0 1px 2px` at
0.4 and `0 1px 3px` at 0.5 of black (dark). Vitro faded each from `R - sigma` to `R + 2 sigma`, centered half a sigma too far
out, which draws a dark halo above the thumb where a Gaussian's is faint. A disc blurred by a Gaussian of `sigma` has
alpha `a x Phi((R - d) / sigma)` at distance `d` from its center. With the thumb snapped and the shadow 1 CSS px down that
gives 21, 28 and 35 under the thumb and 45, 44 and 40 above it, against the strip's 22, 28, 35 and 45, 44, 41 (arithmetic
in Python with `math.erf`, 2026-12-02).

`HaSwitchView` now draws the border as a filled ring 1 device px wide (a 1 px *stroke* is a hairline to Skia, and left a
tenth of the border's color in the row inside it: the test's first run read 43 in the row where the model said 35), the
thumb snapped to whole px when it isn't sliding, and the shadow as a radial gradient with a stop every half sigma. Every
toggle in the corpus draws through it, so `entities-controls` (`w150`, SSIM 0.08) and the other toggle rows' shape entries
should follow; **untested** on a device.

### Result

- `SlotClip` (new, in `src/deviceParity`) reads a text's visible rect up to its card, and `VitroDump` uses it. The four
  layout-card cases' text, which Vitro read cut at the window's edge, is whole
  (`SlotClipTest`: a spill past the window, a card that clips, a clip below the card, a text outside a clip).
- An island measures its min-content again when a font finishes loading
  (`LayoutCardMinContentTest.anIslandMeasuresItsMinContentAgainWhenAFontArrives`).
- `HaSwitchView`'s border, thumb and shadow match Gecko's pixels
  (`EntityRowViewTest.theSwitchSitsOnWholePixelsAsGeckoDrawsIt`: the border rows, the thumb's first and last column and
  row, and the green channel in the three rows above and below it).
- Not changed: the cases whose island hides a neighbor's spill (3 above) and the 0.1% weight case (4).

### What a device would confirm

- That the island's min-content is reported before Inter loads (the page log), and that the report after `loadingdone`
  puts `x-layout-card-island-cardmod-glass`'s unlock icon where HA's is.
- That the switch's new pixels hold at the other widths and in the light theme (the test is dark, at 1.5).
- That no case's text now reads as *more* than HA's because it lies off the canvas: the web probe has no viewport clip
  either, so the two should agree.

## The entities card at 150 px: a flex row that shrinks, and a probe that clipped too much (2026-12-01)

### Question

#1305 held 77 card-widths of the entities card (`entities*`, `m-entities-*`, `locale-*-entities`, the `s-row-*` leftovers),
most of them at w150. After the earlier fixes, 15 were still `open` in the last full run (46804049500). Which causes are
left, and which of them are Vitro's?

### How we got here

The run's shards hold both sides' dumps (`web.json`, `vitro.json`) and screenshots for every screen, so the first step
was a script that lines up each case's texts (visible text, box, lines) on the two sides and crops both renders at the
card's slot. Three symptoms came out of it, and each pointed at HA's CSS rather than at a Vitro constant.

**1. The web side read texts clipped that GeckoView draws whole.** `m-entities-sensor` and `-binary-sensor` differed only
as "web “Unavaila”, Vitro “Unavailable”". The strip shows "LUnavailable" running to the card's edge on both sides, and
the ink of a scene row's "Activate" (93.3 to 144.7 px in a 150 px card) ends well past the row's 134 px content edge. The
probe (`lib/devicepage.mjs`) clips a text at every ancestor with `overflow` set. HA's card has
`#states > div > * { overflow: clip visible }` (hui-entities-card.ts), which reaches each row's host. `overflow` doesn't
apply to a non-replaced inline box, and `hui-sensor-entity-row` and the script, scene, lock and select rows declare no
`:host { display }`, so they're inline and clip nothing: their state or button runs on to the card's own edge. The block
hosts (`hui-input-number-entity-row`, `hui-number-entity-row`: `:host { display: block }`) do clip, at 134 px. The probe
ignored `display`; it now skips an ancestor that is `inline` or `contents` (**verified**, `devicepage.e2e.test.mjs`).
That changes what the web side *reads*, not a gate.

**2. A state wraps.** `m-entities-alarm` has "Armed away" as two lines ("Armed" 41.5 px wide, the row 44.8 px tall) and
`entities-timestamp` "In 3 hours" over 2 lines and "2 days ago" over 3 (a 67.2 px row), at 150 px. The state sits in
`<div class="text-content value"><div class="state">`, a flex item of the row with no `white-space: nowrap` and no
overflow, so its `min-width: auto` is its widest word. The row is the 40 px badge, `.info` (`flex: 1 1 30%`, 16 + 8 px of
padding, `overflow: hidden` so it can shrink to nothing) and that state. When they don't fit, the shrink is shared by flex
base size: the state gives up `over × state / (30 % + state)`, but not below its widest word, which then keeps the width
and `.info` takes the rest. The lines are 22.4 px apart (the card's 1.6 × 14 px), and the height of two of them is the
row's. `21.4 °C` doesn't wrap because HA writes the blank before a unit as a no-break space (`blank_before_unit.ts`), where
Vitro's formatted state has a plain blank (`HaFormat.blankBeforeUnit`, which the other cards' tests pin), so the row glues
the unit on for its layout only (`EntityRowView.stateUnit`). **Verified** against the strips and the probe's boxes.

**3. The control rows are flex items too.** The same flex algorithm explains three more things in `entities-number`,
`entities-controls*` and `entities-buttons`:

| What | HA at 150 px | Cause |
|---|---|---|
| Number box ("Away target", `°C`) | 46.4 px wide, the value gone, the unit 16 px in | `.box` (`min-width: 45px`) shrinks to its least: `ha-input`'s field goes to nothing, so the 16 + 16 px sides and the unit. The "min" box stops at 55.4, wider than 45 |
| A slider's thumb and track end | clipped at 134 px | the block host's `overflow: clip visible` |
| "Cancel 2" | "Cancel" over "2", the button 36 px tall | a button shrinks to its widest word and wraps, `line-height: 1`, 4 px of label padding above and below |
| Every button pill | 1 device px narrower on each side than Vitro's 13 px (20 device px at 1.5) | 12 px plus the 1 px border GeckoView floors to whole device px, as the button row already counted |

Vitro's rows were a `LinearLayout` with one weighted name, so none of them shrank.

### What we didn't do

- **The text's own advances.** "Hall" against "Hal" in `entities-nested-conditional` and the `locale-*` name cuts are the
  text-metrics family (#1070, the cut in [vitro-gecko-text-cut.md](vitro-gecko-text-cut.md)); the row boxes agree.
- **Sub-device-pixel offsets** of toggles and icons (`entities`, `entities-secondary-info`): the diffs are 1 device px
  rims, from the divider row's 1.5 px and a toggle's outline. Not measured further.
- **Select rows' label by 1.2 px** (`entities-controls`): the dropdown's own offsets.

### Result

- The probe reads an inline host's text unclipped (`lib/devicepage.mjs`).
- `EntityRowView` wraps a state at its blanks by `fitState` (HA's flex shrink), 22.4 px a line, and glues a unit.
- `EntityRowControls`: the number box shrinks (`numberBoxWidthPx`), buttons shrink and wrap (`ButtonStrip`,
  `flexShrink`), a number row clips at its end, and a button's sides are 12 px + the border.
- Host tests pin HA's measurements above (`EntityRowViewTest`, `EntityRowControlsTest`); **untested on the device**: no
  emulator was run for this change, the run that counts is the next full exp/vitro one.

## Calendar and media control transitions: a cover's colors and a "+N" a row low (#1308, #1332, #1400–#1403, 2026-12-02)

### Question

PR #1416's run 46832386994 left eight transition cases open: the four `t-calendar-*` (#1308, #1400–#1403) and four
`t-media-control-*` (#1332). A transition draws the card, changes its entity and compares after the change, so the
first suspect was something Vitro keeps from before the change. That run came before the calendar-2 and media control
lanes. Then the PR's next run, 46863748797 (the media control lane in, calendar-2 not), turned media control into
regressions at every width: ink 45%, SSIM 0.40, region Δ0.26 at w150 and 31%, 0.15, 0.26 at w498 and w672 on every
case with album art, and the calendar's w324 "+1" weight to +20.8% against ±12%. Which of these are transitions, and
which lane did what?

### How we got here

**None of the eight is a transition bug.** In run 46832386994 each `t-*` case failed exactly where its static twin
did, with the same numbers: the calendar at w672 ("+1 more" extra in Vitro, SSIM 0.21, like `s-calendar-base`) and
media control at w324 (SSIM 0.06, like `s-media-control-base`). `t-media-control-available-to-unavailable` at w324
added its More info dots 4 CSS px left of HA's, the narrow 40 px button the media control lane ported. So the work was
the two cards' static drawing.

**A device run at this branch's head before any change** (verified 2026-12-02, `gw_devparity_api29`, `device.sh
--cases 't-calendar-*,t-media-control-*,calendar-month,s-calendar-base,media-control,media-control-playing,
s-media-control-base'`):

| Cases | Before | Why |
|---|---|---|
| `t-calendar-*` (4) | Match at every width | The calendar-2 lane's day cells and dot fit took the w672 "+1 more" away |
| `t-media-control-added-to-removed` | Match at every width | |
| `t-media-control-*` (the other 4), `s-media-control-base`, `media-control-playing` | ink 45%/27%/31%, SSIM 0.40/0.40/0.15, region Δ0.26 at w150/w324/w498 (CI's 46863748797 numbers to the decimal) | Below |
| `t-media-control-available-to-unavailable` | region Δ0.22, SSIM 0.37–0.38 at every width | The same, greyed |

The strips showed it at once: HA's card is dark purple (46, 31, 87) with gold text (246, 202, 117), and Vitro's
mauve (143, 83, 90) with white text. The unavailable card is that mauve in grey. The colors come from the album cover
through HA's `extractColors` (node-vibrant with HA's generator), which Vitro ports in `ArtworkColors`.

**The media control regression is the media control lane's own change, not a mix of lanes.** Its commit (c47bbfb1d)
decodes the artwork as ARGB_8888 instead of RGB_565, to stop the sky gradient banding. A port of `ArtworkColors` in
Python (`quantize` and `pick` as the Kotlin has them, `tools/vitro-parity/debug/artwork_colors.py`) on the corpus's
`album.png` (300 × 300, a fifth is 60 × 60):

| Downscale to a fifth | On RGB_565 values | On 8-bit values |
|---|---|---|
| Vitro's, Chrome's mipmaps (2 × 2 box halvings to 75, then bilinear) | (44, 31, 87) behind (247, 203, 117) | **(143, 83, 90), no foreground with contrast: white** |
| Bilinear, no mipmaps (each pixel the 2 × 2 around its center: at a whole fifth, source pixel 5x + 2) | (46, 31, 87) behind (246, 202, 117) | **(46, 31, 87) behind (246, 202, 117)**, HA's exactly |
| PIL's box | (44, 31, 87) behind (247, 203, 117) | (211, 147, 99) behind (50, 36, 92) |
| PIL's Lanczos | (212, 148, 99) behind (44, 31, 87) | (211, 148, 99) behind (46, 31, 88) |

The cover's three biggest swatches are near-tied: 615 mauve, 593 purple and 394 orange pixels of 3,600 under the
mipmaps. Which comes first depends on how the picture is scaled. The 5-bit values happened to tip Vitro's mipmaps the
way HA goes, and the full-color ones didn't. The mipmaps were the bug all along: they model Chrome's canvas. HA's page
on a panel, and in the device run, is GeckoView, and Gecko draws `drawImage` with
`SkSamplingOptions(SkFilterMode::kLinear)` and no mipmaps (**read**: `DrawTargetSkia::DrawSurface`,
`gfx/2d/DrawTargetSkia.cpp` in gecko-dev). That sampling gives HA's two colors exactly at either depth (**verified** by
the port above and by the device run below).

**The calendar's +20.8% is a mix of lanes.** Run 46863748797's head doesn't hold calendar-2, and between its base and
run 46832386994's (+12.0%) the graphs-3 lane's 6fbc2c08a changed how VitroDump measures a text's box (Gecko's range
rect, ceil(ascent) above the baseline and ceil(descent) below). With the old link placement that box takes in more of
the day number under the "+1". With calendar-2's placement it read +10.4 to +11.1% on this branch, under the gate but
not by a clear margin.

Where the rest comes from: on the before run's screenshots (`tools/vitro-parity/debug/link_rows.py`), every narrow
"+N" (w324 and w498) has its glyphs one device row under HA's, in every week row (the "+" glyph's first ink row 1156 against 1157, 1216 against 1217, …). HA's
link line tops are 309.43, 369.35 and 430.45 device px into the card, with the text on rows 324, 384 and 445. GeckoView
keeps a line's top unrounded, splits the leading evenly around the font's ascent and descent rounded out to device px
(16 + 5 for 11 px Roboto at 1.5x, on an 18 px line: 14.5 above the baseline) and snaps only the baseline. Vitro
rounded the link's top first and centered the text in it with Android's integer metrics. Its tops sit a fraction of a
pixel under HA's, past the half pixel (they rounded to 310, 370 and 431), so the text landed a row low.

### The fix

| What | Where | Test |
|---|---|---|
| The artwork is scaled to a fifth with plain bilinear sampling, as Gecko's canvas does it | `ArtworkColors.downscale` (`MediaControlCard.kt`) | `ArtworkDecodeTest.theCorpusAlbumCoverGetsGeckoViewsColors` (the corpus cover, decoded as the card decodes it, gives (46, 31, 87) and (246, 202, 117)); `MediaControlCardTest.aWholeFifthReadsOneSourcePixelAsGeckoSamplesIt` |
| A "+N" link is placed by its baseline: the line's top unrounded plus Gecko's split (`CssLineBoxSpan.geckoAbove`), rounded once | `CalendarCardView.moreLinkTop` (`CalendarCard.kt`) | `CalendarMoreLinkTest`: HA's measured line tops land on its rows (324, 384, 445), and a top past the half pixel (309.55) stays on HA's row where rounding it first gave 325 |

### Result

A device run after both fixes (verified 2026-12-02, at b0f44db62, every `calendar*`, `s-calendar-*`, `media-control*`,
`s-media-control-*`, `m-media-control-*` and the eight `t-*` cases: 34 cases on the device, 136 cards): 112 match, 19
unsettled, 5 open, and the gate passes.

| Cases | Before | After |
|---|---|---|
| `t-calendar-added-to-removed` | match at all four | match at 150, 324 and 672; unsettled at 498 ("Vitro's render was still moving"; it matched in the run before) |
| `t-calendar-available-to-unavailable`, `-removed-to-added`, `-unavailable-to-available` | match at all four | match at all four |
| `t-media-control-added-to-removed` | match at all four | match at all four |
| `t-media-control-available-to-unavailable` | region Δ0.22 at all four | match at all four (SSIM 0.99) |
| `t-media-control-state-playing-to-paused` | ink 45/27/31/32% | match at all four |
| `t-media-control-removed-to-added`, `-unavailable-to-available` | ink 45/27/31/32% | match at 150 and 324; unsettled at 498 and 672 (the playing progress bar, another lane's) |
| `s-media-control-*`, `m-media-control-*`, `media-control-playing` | ink 45% at 150, 27% at 324 | match wherever settled |

`device.sh --compare-only --prune-known` on that run dropped the checks it passes by a clear margin: every w324
media control entry (#1332, #1401–#1403), the w150 `media-control-playing`, `s-media-control-name-reading-lamp` and
`m-media-control-media-player-idle` entries, and the four `t-calendar-*` w672 entries down to `shape` (SSIM 0.573
against the 0.50 gate, kept as the static `calendar-month` and `s-calendar-base` keep it).

Still open in that run, none of them this change: `media-control` at w150 (SSIM 0.49 against 0.50, the card without
artwork, the same in run 46863748797) and `s-calendar-title-living-room` (its scroll, a known check).

**What's left.** The w324 "+1" weight reads +10.2 to +10.8% after the fix, still near its ±12% gate. Only the third week
row's link moved up: in the first two rows Vitro's link tops sit more than half a pixel under HA's. HA's link tops don't
keep one step from their row's day numbers either (48.0 device px in one row, 47.4 in the next), so placing them exactly
needs HA's row frames (`.fc-daygrid-day-frame` rects), which the dump doesn't carry (**not fixed**).

### How to reproduce

```sh
python3 -I tools/vitro-parity/debug/artwork_colors.py engines/engine-vitro/src/test/parity/fixtures/images/album.png
python3 -I tools/vitro-parity/debug/link_rows.py <device.sh --out>/b000 s-calendar-base    # the "+N" glyph rows, both sides
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ArtworkDecodeTest*' --tests '*MediaControlCardTest*' \
  --tests '*CalendarMoreLinkTest*' --tests '*CalendarCardTest*'
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 't-calendar-*,t-media-control-*,calendar-*,s-calendar-*,media-control*,s-media-control-*,m-media-control-*'
```

## Spills over islands: what HA paints, and what an island's page cuts away (2026-12-02)

### Question

Six cases still failed at 150 px in PR #1416's device run (46832386994) because a neighbor's spill lands on an island:
`x-layout-card-island-plain-glass` (#1406), `x-sections-island-cardmod-dark`, `-glass` and `-light` (#1404),
`x-sections-island-plain-glass` (#1409), `x-layout-card-tile-plain-dark` (#1121, text weight), and
`m-bubble-state-cover-closed-position` (#1311), whose crop holds the end of the next-door alarm card's chip. The note above
left the first five "not fixed": an island needs to be transparent where its card is, and a GeckoView page is white where
it is transparent. What does HA paint there, in which order, and can Vitro paint it?

### How we got here

The strips are the spec (shards 0, 2, 3 and 11 of the run, read as data). Four facts, each read off them:

1. **The spill is a native card's, and a later island hides it.** In `x-sections-island-cardmod-dark` HA's strip shows the
   yellow tile icon and "Patio Heater On" over the island's "Front Door" card; Vitro's shows only the island. The tile is
   the second item of the layout-card in the section to the left: the text boxes in `web.json` put "Patio Heater" at 620 to
   700 CSS px, and the island's slot at 552 to 702 (read in the section above; **read** again here from the strip). The same cell's crop in
   `x-layout-card-island-plain-glass` holds the tile of the layout-card of the section before it: its "Patio Heater" box
   runs 298 to 381 (slot 10 in batch b119 of shard 11, **verified**, 2026-12-02), and slot 11, which is next to it, starts at
   204 and is 150 wide.
2. **HA paints in DOM order, and a card's `ha-card` lies over what an earlier card spilled.** Dark and light islands with no
   `card_mod` (`x-sections-island-plain-dark`, `-light`) already matched: their opaque card hides the spill in HA too, so
   Vitro's opaque page agrees. The cases that fail are the ones whose card lets it through: `background: none`, and the
   Vitro Glass theme's `rgba(255, 255, 255, 0.045)`. Native cards in the same place matched, because Vitro's views paint in
   the same order (the layout-combos lane's work).
3. **An island's page is a hole in the window and an opaque canvas.** The page is a GeckoView `SurfaceView`, which punches a
   hole where it sits (`IslandSessionsTest` finds it as the page view's first child). Whatever an earlier view drew there is
   gone, and Gecko paints an opaque canvas in the hole (`WebIslandCardView.themeCss` has the page paint what lies under its
   card). So no card an island is drawn over can show through it, whatever HA's `ha-card` lets through.
4. **The alarm chip is a different bug.** In `m-alarm-panel-alarm-control-panel-unavailable` at 150 px HA's chip runs past the
   card's right edge, and its end ("ble" of "Unavailable") is in the crop of the Bubble card next to it. Vitro's chip stops
   25 device px inside the card's edge, 16 CSS px of the header's padding.

The options for the island, in the order the maintainer listed them:

| Option | What it takes | Verdict |
|---|---|---|
| (a) Make the page transparent where HA's card is | Gecko to paint a transparent canvas for a top-level page. `PresShell.cpp` gives one an opaque backstop where the widget is opaque (upstream-bugs G09), the reason the pages paint their own backdrop since #1288. An earlier build left the page transparent and composited it over the native views, which the better-thermostat note suspects of the white arcs on Bubble's slider | Not tried: no emulator or device on this lane, and the one source line we have says it won't work. Nothing here rules it out; **untested** |
| (b) Draw the spilling native content above the island | After the SurfaceView's hole, over it, in the window's own canvas | Done, below |

For (b), HA's paint order says what to draw: the island is later in the DOM than the spilling layout-card, so in HA its
`ha-card` lies over the spill and its content over that. A tile after the island in the same layout-card lies over the
island in Vitro already, as in HA (its view comes after the island's page). So only cards *before* the island need to come
back, and only as much as the island's card lets through: `1 - alpha` of its fill, times a `card_mod` opacity.

### The change

`WebIslandCardView.dispatchDraw` (after `super.dispatchDraw`, which draws the page and punches its hole) calls
`IslandSpill.replay`, which draws again, clipped to the island's box, each native card before the island in draw order that
paints past its edges: a card inside a `SpillsPastEdges` view (layout-card), or one whose `contentSpills` is set. They go
through one layer at `letsThrough()`:

| Island's card | `letsThrough()` | What lies over the page |
|---|---|---|
| Opaque (HA's dark and light default, an opaque `card_mod` fill) | 0 | Nothing: as before |
| `card_mod: background: none` | 1 | The spill, whole |
| Vitro Glass (4.5% white) | 0.955 | The spill, at that |
| A translucent `card_mod` fill, or an `opacity` | 1 - alpha x opacity | The spill, at that |
| A gradient or layered fill, a view-sized island, a card inside a stack that took its card away | 0 | Nothing (alpha can't be told) |

The fills of the cards the island sits in count as well (a stack's opaque card hides what is under it, as in HA). A card
that holds an island, a camera or any surface is left out of the replay: a SurfaceView drawn twice has two places in the
window for one surface.

The island's own ink still lies *under* the spill here; in HA it lies over it. Where the two overlap (the tile's "Patio
Heater" over the lock's "Front Door") both are the same light text, and the tile's translucent icon fill sits over the
lock's green circle instead of under it. That is the part of the diff a device run can still show.

(Superseded, 2026-12-02: drawn over the page, an opaque tile's fill hid the island's own text and icons. The spill is
now given to the island's page, which paints it under its card:
[Island cards: Inter in the page, and the spill under the card](#island-cards-inter-in-the-page-and-the-spill-under-the-card-1349-1404-1406-1409-1161-1221-2026-12-02).)

What a review of the first version found, and what the replay does now (all **host-tested**, none run on a panel):

- **It goes stale.** The cards' places are recorded into the island's display list, and a layout pass that moves a card
  without touching the island doesn't record the island again. The island's pre-draw (`IslandSpill.check`) reads, for each
  card, its place, size, alpha and shown and culled state, plus what the island's card lets through, and invalidates the
  island when that changed. A card records itself again when anything in it changes, and then says so
  (`CardSurface.replayWatchers`), so its recorded copy isn't kept. The cards are found again when any card view attaches or
  detaches (`IslandSpill.treeChanged`), and a layout pass only measures their extents again. An island whose card is opaque
  holds no cards and watches none, as one that is detached or not shown.
- **It must not undo culling.** A card the masonry view culled (`CardSurface.culled`, which `ViewportCull` sets on every card
  of a column child it leaves out), a hidden card and one with an alpha under 0.4% aren't replayed. A card that says its
  content spills is tested by its extent, its box and every view under it, not as unbounded.
- **Layers.** One `saveLayerAlpha`, as big as what shows of the cards, around all of them; none when the island's card lets
  everything through; one more only for a card with an alpha of its own.
- **Cost of a search.** One walk down the tree, once per change (a rescan of every subtree at each level, as
  `VitroView.spillsPastCard` does, cost more than it saved).
- **Failures.** A throw in the setup ends the replay for that island and a throw in a card's replayed draw ends it for the
  card, for good (`CardSurface.replayFailed`, which a rebuilt list keeps); each is reported once (`VitroFailures`,
  `replay`), and the island isn't failed.
- **The canvas.** The first version read `canvas.saveCount` and then clipped and translated without a `save()`, so its
  `restoreToCount` undid nothing: the second card's offset added to the first's, and the island-wide clip leaked. Both
  now `save()` (`IslandSpillTest`: a green and a red tile before one island 300 px wide; the red one is where it is).
- **Extents** follow each child's translation, scale and rotation (`View.getMatrix`).
- **Left out, as before:** the clips of the replayed card's ancestors and its own outline.
- `letsThrough()` also counts the `card_mod` opacity of the cards the island sits in.

The alarm panel: `AlarmPanelCardView` clipped its chip three times, at the header's padding (16 CSS px in), at the
column's padding (the card's own width) and at the card's own border inset. A `ViewGroup` with any padding clips what it
draws to it, `clipChildren = false` doesn't change that, and the chip is the one thing in that card that is meant to pass the
card's edge. The three get `clipToPadding = false`: the header's is the same line `edu/vitro-logbook-alert` adds (the
text is identical, so the two merge), the other two are new here and don't touch #1358's.

### Tests

- `IslandSpillTest` draws a section with a tile 200 px wide in a 100 px slot, then an island with a blue (opaque) page, to a
  bitmap with the real draw path: with `background: none` the island's pixels are the tile's red; with an opaque card they
  stay the page's blue; at a half-transparent `card_mod` fill 128/127; in the Glass theme red is 0.955 of the way. Which
  cards come back: only those before the island, not the island's own later tile, not a card that doesn't spill, not a card
  with an island in it, nothing for a hidden card or a view-sized island.
- `HardwareRedrawTest` records real display lists: a layout pass that moves the tile 30 px and nothing else records the island
  again at the new offset, and then no more; a tile that records itself again records the island again; a culled tile, a tile
  too faint to see, a content-spilling card whose content stops short of the island, and a spilling card before an island
  with an opaque card aren't replayed (the island records nothing extra, frame after frame); a card that throws when
  replayed is reported once and the island works, and is never replayed again after a layout pass and a new card view; an
  island that leaves the window, or whose card turns opaque, watches no card; a replaced card is found and the old one
  let go; an island in a stack records alone when a tile spilling on it does (the stack's guard keeps its list); a child's
  translation and scale count in whether a content-spilling card reaches the island. Two other tests in that class (`aChangeInACardInsideAStackInCardLeavesTheStackAlone`,
  `aChangeInATileInsideAVerticalStackLeavesTheStacksGuardAlone`) fail on native Windows with and without this branch.
- The alarm chip test draws a 150 px alarm card in `unavailable` and reads the chip's pixels at the header's padding edge and
  past the card's edge. It failed until all three clips were off (the header's alone gave the padding edge, not the card's).

### What a device would confirm

- That a SurfaceView's hole doesn't also take what is drawn after it in the island's own canvas. This is how a view over
  a SurfaceView works (the toast, the notification overlay), but no case here has run it on a panel.
- That the order inside the island (its ink under the spill) doesn't tip a case over the ink or region gates.
- That `x-layout-card-tile-plain-dark`'s weight at 150 px comes back (its "Patio Heater" is the spill the island hid), and the
  Bubble crop's "ble" with it. `device-known.json` is unchanged: nothing there was verified on a device.
- That a replayed card isn't stale: its own drawing is recorded into the island's display list and updates with it; its
  children are drawn as view nodes, so they follow. A card that changes its own `onDraw` and no child (a fill that animates)
  may lag until the island redraws.
- Whether Gecko can paint a transparent canvas (a GeckoView setting this lane didn't find). If it can, (a) draws HA's order
  exactly and the replay goes.

## Near-closed families: eight causes behind 15 cards (2026-12-02)

### Question

Nine Vitro parity issues were one to four failing cases from closing in exp/vitro's full run 46804049500 (68b4b516f):
#1173/#1341 (Markdown table), #1177/#1192 and #1309 (weather), #1344, #1197, #1405, #1347, #1310 and #1314. What was
left in each?

### How we got here

The run's twelve shards (`gh run download 46804049500 -p "vitro-parity-[0-9]*"`) hold, per screen, both engines'
screenshots and dumps (`web.json`, `vitro.json`: every card's box and every text's box and visible characters). For each
case the dump says what differs (a text's visible characters or box), and cropping both screenshots at the card's slot
(HA's at 1.5x its CSS box, Vitro's in device px) shows where. Fixes were checked on an API 29 emulator with
`tools/vitro-parity/device.sh --cases ...`, and 1,206 of the cases a change could reach against the run's statuses.

| Case | What the dumps and strips showed | Cause | Status |
|---|---|---|---|
| `w150/m-entity-sensor-unknown` | HA cuts "Unkno…", Vitro shows "Unknown" | `.value` is `.first-part { margin-right: 4px }` with or without a unit; Vitro put the 4 px on the unit | fixed, **verified** |
| `w150/s-date-date_size-large`, `-medium` | HA "Thur… / Nov…", Vitro "Thurs / day," | `.date-text` is `pre-line` + `ellipsis`: a word wider than the box overflows and is cut with its own "…", never broken; Android broke it | fixed, **verified** |
| `w150/date-large-title` | the date's lines a px high | a flex column shrinks in fractions of a px and GeckoView splits leading over rounded-up ascent and descent | fixed, **verified** |
| `w150/s-clock-clock_size-large` | HA's digits show past the card's edges, Vitro's stop at the border | `contentSpills` turned `clipChildren` off but a ViewGroup with padding (the border inset) still clips to its padding box (`clipToPadding`) | fixed, **verified** |
| `w150/weather-current` | the "y" of "Partly cloudy" cut | the same | fixed, **verified** |
| `w150/markdown-table` | HA "21.", Vitro "21": Vitro's column 3 px late | `AbsoluteSizeSpan` takes whole px: 15 CSS px at 1.5x (22.5) drew at 23, 2.2% wide, "Living Room" 133 px for HA's 130 | fixed, **verified** |
| `w672/m-glance-cover` | four of five icons 1 px left | LinearLayout's whole-px columns; GeckoView rounds each icon's left edge from its exact position | fixed, **verified** |
| `w498/m-button-binary-sensor-door-open` | glyph 0.5 px off | same, for the button card's `ha-state-icon` | fixed, **verified** |

### What's left

A run of the four shards that hold these cases (8, 10, 11 and 1 of 12, 2,416 card-widths, emulator API 29) matched 15 more
cards than the baseline and made none worse but `w498/history-graph-two` (shape SSIM 0.31 on a chart card these changes
don't reach, matched at the other three widths).

- `w150/tile-state-content-weather` (#1309): HA cuts "Partly cloudy…" and keeps a "·" beside it as a text of its own,
  Vitro draws one text. **Read** only: it needs the tile's state parts as separate flex items.
- `w150/m-glance-cover`, `w324/m-glance-cover`: GeckoView shows "Of" where Vitro's "Off" fits by a px, a text-cut case
  of the family in #1070.
- `w150/clock`, `s-clock-border-true`, `s-clock-clock_size-medium` (#1347): the digits now spill as HA's do, and what
  is left is glyph rasterization, 1 to 2 px: the "1" of "10" is 11 device px wide in GeckoView and 10 in Vitro, and
  every glyph after it sits that far off (ink 21 to 43%, no layout difference in the dumps).
- The thermostat cards (#1314) differ in ink only (16%, the gate 15%): the target's digits sit a px apart, not a
  layout cause found.

## Near-closed families, second pass: the weather tile, glance, clock and thermostat (2026-12-02)

### Question

Four cases were left after the first pass: `w150/tile-state-content-weather` (#1309), `m-glance-cover` at w150 and w324
(#1310), the clock cards (#1347) and the thermostat's ink at w324 and w672 (#1314). What did the full run's own dumps and
screenshots say about each?

### How we got here

No emulator ran for this pass (the build host had 0.5 GB free beside someone else's emulator), so the evidence is the
device run of PR #1416, [46820072777](https://github.com/GlassworksHQ/glassworks/actions/runs/46820072777) (10929c5a2),
downloaded for the shards that hold these cases (1, 3, 4, 5 and 11 of 12) into an empty folder and read as data. That run
predates the first pass's fixes (it has 68b4b516f but not 5997c8bfb), so a clock's spill is still clipped in its Vitro
screenshots. Every measurement below is a card-relative offset or a width, which the earlier fixes don't touch. HA's
frontend (20261125.1) was read from the wheel in `~/.cache/glassworks-perf`, and Roboto's advances from HA's own
`Roboto-Regular.woff2` (2.137) with fontTools.

| Case | What the dumps and crops showed | Cause | Status |
|---|---|---|---|
| `w150/tile-state-content-weather` | HA and Vitro crops identical (ink 0.0%, SSIM 1.00); the dumps differ: HA reads "Partly cloudy" and "·" as two texts, Vitro "Partly cloudy…" | `state-display` renders each state part as a text node, joined by `" · "` nodes of their own, and the cutting block (`.secondary`, ellipsis) cuts the **line**. The probe read each node alone, so it kept the `" · "` node's "·" and drew no "…". HA's pixels show the "…" and no "·" | probe fixed, **verified** in Chrome; GeckoView's own cut is **read** (TextOverflow clips the line) |
| `w150`, `w324/m-glance-cover` | HA "Of" and "Office…", Vitro "Off" and "Office …" | GeckoView sets glance names without Roboto's `ff` ligature though the card gives them no letter spacing: HA's "Office Blind" is 72.13 CSS px (letters apart 72.08, ligature 70.92), Vitro's Minikin draws 71.3 | fixed, **read** (widths from the dumps) |
| `thermostat`, `m-thermostat-climate-off` (w324, w672) | dial arcs identical (diff 0.03 to 0.08 of 255), the title and the current-temperature row 1 px high at every width | Android centers a line using its own ascent (22.27 px at 24 px); GeckoView rounds ascent and descent up and splits the rest of the line over them | fixed, **read**; the ink gain is **untested** on a device |
| `clock`, `s-clock-border-true`, `s-clock-clock_size-medium` | Vitro's digits a px high at all four widths (HA's "0" spans rows 54 to 123 of the card, Vitro's 53 to 122) | the free space of the flex column was halved in whole px (a 77 px line, 51 down, 71 under it: 122), where GeckoView keeps 76.8 and 51.6 + 71.4 = 123 | fixed, **read** |

### The weather tile: the probe, not Vitro

The crops at 6x are the same picture, "Partly cloudy…" with the "…" right after the "y". HA's dump nevertheless lists a
text "·" with a box at x 337.3 (the `" · "` node's middle character) and no text carries a "…". `lib/devicepage.mjs`
decides a cut per text node: the `" · "` node runs past the block's edge, none of its characters ends before the edge
less the "…" (8.03 px at 12 px Roboto), and the probe's rule for "no character fits" (GeckoView draws the text clipped,
no "…") keeps its "·". That rule is right for a block with one text node. Gecko's `TextOverflow` clips the line as a
whole, over every frame on it, so the node that holds the cut loses its characters and the "…" follows the last
character kept, in the node before.

`onText` now reads the text nodes of one cutting block's line together (`mates`) and, only when that line is cut, emits one
run for the line (the line's first node speaks for the rest). A line that fits still reads node by node. Chrome run on a
made-up page (`devicepage.e2e.test.mjs`): five nodes `"Partly cloudy"`, `" · "`, `"12.2 °C"`, `" · "`, `"76 %"` in a box
with room for the first and the "…" read as one text, "Partly cloudy…". "On", " · " and "65 %" in a wide box stay three
texts, and a cut inside the first node stays one. It applies to every state-content tile that overflows too
(`tile-state-content` at w150, whose Vitro text is already one cut string); that case was **not** re-read.

```sh
cd tools/vitro-parity && npm install --no-save playwright-core@1.56.1
CHROME="<path to chrome>" GW_VITRO_DEVICEPAGE_E2E=1 node --test test/devicepage.e2e.test.mjs   # 10 pass (2026-12-02)
```

### Glance: the ligature

`m-glance-cover` at w150 has five 23.3 CSS px columns and 15.3 px of text box. HA reads "Of", Vitro "Off". Roboto's
advances at 14 px: O 9.625, f 4.860, the `ff` ligature 8.661. "Of" in HA's dump is 14.5 px wide, O and one f, so GeckoView
set the f's apart. Vitro's "Off" box was 27 device px (18.0 CSS), the ligature's. At w672 the same text is 72.13 px in HA
and 107 device px (71.3 CSS) in Vitro. At w324 the 50.1 px box fits "Office " and the 8.0 px "…" only with the
ligature: the space ends at 40.96 px without it and 40.0 with it, against a 40.74 limit, so HA reads "Office…" and Vitro
"Office ". `GlanceLine` now sets `fontFeatureSettings = NO_OPTIONAL_LIGATURES`.

The same pattern is in the run's other cards: texts with "ff" in `EntityRowView` ("Offline Meter", +1.75 device px in
HA) and `GeckoCutText` ("Office Printer…", +1.5 to +1.7) read narrower in Vitro by about a ligature. **Untested:**
whether GeckoView drops the ligature everywhere, not only under letter spacing as the first typesetting note concluded.
If it does, the ligature setting becomes a default for every text.

### Thermostat: text a px high, not the dial

Shifting regions of Vitro's crop to find the best match: the arcs match at 0 (diff 0.05 of 255), "Off" at 0, the title and
the current-temperature row at one px up for every width and both cases. The title is 16 px on `p.title`'s
`line-height: var(--ha-line-height-expanded)` (32 px) under 8 px of padding: GeckoView puts its baseline at
12 + 23 + (48 - 29) / 2 = 44.5, the 45th device px, where a `TextView` centering the line has it at 44. The dial's
`.label.secondary` is 16 px on 1.6: 27.7 under its top in GeckoView, 27.4 in Android. `ThermostatCardView.titleLine`
and `ThermostatDialView.geckoLineBaseline` use `CssLineBoxSpan.geckoAbove`. The big number and the state keep Blink's
split: they matched. Moving the title and the row down 1 px in a copy of Vitro's crop cut the differing share of the
ink union by about a quarter (0.49 to 0.37, by a stand-in for `ParityGates.inkShare`; the gate's own number was not
computed), against an overrun of 1 to 1.4 points of the 15% gate (16.3%, 16.2%, 15.3%, 15.4%). The thermometer icon
moves with the text.

### Clock: the digits a px high

At every width Vitro's digits start a row early. `.time-parts` is `line-height: 0.8` on 64 px, a 76.8 px line at 1.5x.
`FlexColumn` made it 77, centered it with an integer half of the free space, and drew its baseline `round(70.5)` = 71
under its top: 51 + 71 = 122. GeckoView, in the large clock's wrapper (24 px of padding, 132 px of height): 24 + (132 - 76.8) / 2 = 51.6, plus `geckoAbove` 71.4 = 123.0.
`FlexColumn.layoutInFractions` does that for the digits line.

**Not found, not fixed:** the first pass's "the 1 is 11 px wide in HA and 10 in Vitro" (after the spill fix) did not show
in this run's data. Both engines' "1" stems are 12 px wide (one partial and 11 full columns) and the digits' pixels match
up to a whole-px offset. The horizontal offsets are at most 1 px per group: "10" starts 0.6 px right in HA, "08" 0.8 px
left, from the ceil of each text's width (110, 26 and 110 device px where HA's are 109.2, 31.4 less the margins and 109.2),
which makes the row 2.25 px wider. That is the next thing to try.

### Host tests

`NearClosedDeviceParityTest` (Robolectric, native graphics, 1.5x) pins the values above. Without the fixes it reads what
the device run drew: the clock digits' baseline at 122 and the thermostat title's at 44 px, the glance name with no
feature settings. With them it reads HA's 123, 45 and `'liga' 0`. The existing glance, thermostat, climate, clock
(GeckoLayoutParityTest), accessibility and parity-harness tests for these cards pass; `StateControlCardsTest` compared a
title's `text == "…"` and now takes `toString()`, since the title is a `Spanned`.

## Text widths that weren't the font: seven cases of #1110, #1128, #1173, #1177, #1192, #1197 and #1344 (2026-12-02)

### Question

Run 46832386994 (`ba931998b`, 12 shards) left these cases past a gate, all but one on text width: `w150/weather-current`
(width −3.9% against ±3%, the one case that kept #1177, #1192 and part of #1128 open), `clock-date` and
`markdown-cardmod` (#1128), `m-glance-switch` (#1110), `heading-badges-options` (#1173), `m-entity-sensor-unknown`
(#1344) and `w498/m-button-binary-sensor-door-open` (#1197, ink 16.1% against 15%). The typesetting note had ruled out
fonts, weights and ligatures for Roboto text, and another lane found GeckoView drawing glance names without Roboto's
`ff` ligature. Was it that cause again?

### How we got here

The run's shards 0, 1, 8, 10 and 11 hold the cases (`gh run download 46832386994 -p vitro-parity-N`). Each batch has
both sides' `web.json` and `vitro.json` (text boxes: web in CSS px, Vitro in device px) and both screenshots, so every
case was measured the same way: the boxes first, then the ink inside them as `ParityGates.inkProfile` reads it, then
a crop of both screenshots. The width gate measures ink inside each run's box, so a wide gap with equal boxes means the
two sides' ink differs, and a gap with unequal boxes means the layout does.

**The ligature isn't the cause.** None of these texts has an "ff", "fi" or "fl", and none has a letter spacing under
0.03 em other than "Office" (fixed in #1362). Every one of them has its own cause, and one is the harness reading the
two sides' boxes differently, not Vitro's text.

### Findings

| Case | What the data says | Cause | Now |
|---|---|---|---|
| `w150/weather-current`, "Partly cloudy" (24 px) | Boxes equal (137.97 and 138.00 CSS px) but Vitro's "y" is cut: in a wide crop the web draws the "y" to 231 device px, Vitro to 224 | `CardSurface.contentSpills` (#1354) cleared `clipChildren` only. A ViewGroup with padding clips to its padding box whenever `clipToPadding` is on, whatever `clipChildren` says (`ViewGroup.dispatchDraw`: `FLAG_CLIP_TO_PADDING` and `FLAG_PADDING_NOT_NULL`), and the card's border is 1 device px of padding. **Verified** on the host: a native-graphics draw of the card in an unclipped root had no pixel past the card (−1) and has 231 now, HA's 232 less anti-aliasing | `CardSurface.kt`: `contentSpills` also clears `clipToPadding` |
| `w150/m-glance-switch`, "P…" | Vitro's box 16.67 CSS px against 18.12, ink −12%. In the crop GeckoView's first dot is 4 device px right of Vitro's, and the dots' own spacing is equal | Kerning. Roboto kerns "P" and a dot ("P…" measures 24 px against 27 for "P" plus "…" at 21 px; F 24/26, T 25/27, r 20/21; n and R none). Minikin shapes the kept text and Android's ellipsis as one run, and Gecko lays its marker out as a run of its own. In the run's ellipsized pairs the letters that kern ("F…", "Fir…", "P…") were the ones where Vitro was narrower, by 0.9 to 1.5 CSS px, where the others were 0.4 to 1 px wider from the box's rounding | `GeckoCutText.kt`: the view takes Gecko's cut (its own text, Android's ellipsis off) when Android's "…" would kern against the last kept letter, and the "…" carries an empty `MetricAffectingSpan`, which makes Minikin shape it apart. **Verified** on the host: with the span "P…" measures 27, as the parts do. Gecko's own marker code (`TextOverflow.cpp`, `CreateMarkers`) places it after the kept text |
| `w150/m-entity-sensor-unknown`, "Unknown" (28 px) | HA cuts it to "Unkno…" (box 97.97), Vitro shows it whole (116.00 against 115.73 CSS px of text); at 324 both show it whole | `hui-entity-card.ts:241, 401-405`: `.value` takes `.first-part { margin-right: 4px }` with or without a unit after it. `.info` leaves 116.67 px at 150 (150 less 1.33 of snapped border and 32 of padding), less the 4 px: 112.67, under the word's 115.73. Vitro put the 4 px on the unit, which isn't there for a state | `ExtendedCoreCards.kt`, `EntityCardView`: the margin is on the value |
| `heading-badges-options` w150 "On", w324 "12:" | Weight +39% and width +23% on a run the card's edge cuts. The crop shows the web fading "On" out and Vitro drawing it whole, its "n" cut by the edge | `hui-heading-card.ts:144-145` and `scroll-fade-controller.ts`: `.badges` is `overflow: auto` and gets `scroll-fade-end` while it holds more than it shows, a `mask-image` that fades its last 16 CSS px to nothing. Vitro had no mask | `CoreCards.kt`, `HeadingRow.badges`: while its row is wider than its box, the last 16 px fade through a `DST_IN` gradient |
| `clock-date` w324 and w672, "08" | Boxes equal (72.77 and 73.33 CSS px, same x) and the digits equal: the web's screenshot read in a box cut to Vitro's height gives 101 device px, Vitro's own gives 101, the web's whole box gives 105 | The web probe reads a character's rect, which is the font's content area (Gecko: ceil(ascent) + ceil(descent) device px; 10,690 of 10,790 one-line Roboto runs in these shards match that to 0.05 px), 76 CSS px tall for 64 px digits. With `line-height: 0.8` the line box is 51.2, Vitro's dump reads that, and the web's box reached 8 CSS px into the date's line, so the tops of "Thursday No…" counted as ink of "08" | `lib/devicepage.mjs`: a one-line run whose `line-height` is at most 0.9 of its box is cut to that line box, about the same center. Runs near the content area (1.2 on 14 px, 1 on 16 px) keep their rects |
| `markdown-cardmod` w150 "21.4 °" | Line 1 of the h1 is 133 device px of ink on both sides. "Humidity 47%" (15 px) is 145 on the web and 149 in Vitro | `MarkdownRenderer.styleRun` set `AbsoluteSizeSpan(round(15 × 1.5))`: 23 px for GeckoView's 22.5, 2.2% big (the host report says 15.33 CSS px; the dump reads the view's paint, so the device report never showed it). The h1 and the 12 px label are whole px at 1.5x. A desktop Firefox at 1.5x measures "Humidity 47%" in Inter at opsz 15 as 99.90 CSS px, the web's 99.9 exactly | `MarkdownRenderer.kt`, `MdSizeSpan`: keeps the fraction, and stays an `AbsoluteSizeSpan` for what reads the rounded one |
| `w498/m-button-binary-sensor-door-open` | Ink 16.1% (gate 15%); the icon and the label sit about 1 device px right of the web's, at 498 only (the other three widths match) | **Read, not fixed.** The web card is 497.8 CSS px wide: the section's 36 columns of 6.0556 px round to 363 app units each in Gecko's grid, 29,868 in all. Vitro's views are whole device px, 747 for 746.7, so its centered content lands half a device px away. A fix would have the grid carry the fraction into a card's centering | open; the name was the part left, and every width's name was a px right ([A button's name on the exact box](#a-buttons-name-on-the-exact-box-1197s-last-case-2026-12-02)) |

The other lane's ligature was checked against the cases that remain: `m-glance-switch` has "Patio Heater" and "Unavailable"
(no ligature letters), and Roboto's `ff` doesn't turn up in any of the other six. Making "no optional ligatures" the default
for Gecko-cut text has no evidence behind it here, so it isn't done.

### What it rules out and what's left

- **Kerning is wider than the cut cases.** Any ellipsized run whose last kept letter kerns against "…" (P, F, T, V, W, Y, r, y, 7
  and others in Roboto) was narrower in Vitro than in GeckoView. #1128's `Upstairs Guest Bedroom R…` (+5.2%) and #1110's
  `Kitchen Pen…` (+12.7%) end in letters that don't kern, so those families aren't this cause.
- **The dump reads two different boxes.** Vitro's dump box is the layout line (the CSS line box for Markdown and clock text, the
  font's own height elsewhere) where the web's is the content area: 4,441 of 9,188 one-line Vitro runs in these shards aren't the
  content area's height (14 px tile and glance names: 16 against 17.33 CSS px). A change to Vitro's side for all of them was tried
  on the data first (the web's screenshots, the same runs with a content-area box about Vitro's center): it failed 24 more weight
  checks than it passed, mostly calendar day numbers, because the center isn't the baseline. It needs Vitro's baseline in the
  dump, so only the web's short line boxes were changed, where the two clearly disagree.
- **`heading-badges-options` was *unsettled* at w498 and w672** (and moving at w150): the laundry timer counted down, so "12:31" (web)
  and "12:32" (Vitro) were a second apart between the two captures. That was the corpus's fixture, not Vitro. See
  [Fixtures that read the clock](#fixtures-that-read-the-clock-2026-12-02) for the fix and for the other cases that read the clock.
- **Nothing here ran on a device.** The weather clip, the fade, the kerning and the Markdown size were verified on the host's
  native graphics (Robolectric's Roboto and Inter). How far the kerning and the fade match the emulator's GeckoView (the dots'
  exact place, the fade's easing) is **untested** until the next device run.
- `device-known.json` keeps every entry: only a run's `--prune-known` may drop one.

### Tests

- `TextWidthsParityTest` (host, native graphics): the weather condition's pixels past the card's edge; "P…" laid out as "P" plus
  "…", and the control "n…" left as Android's; the entity card cut one step before the margin-less width; the heading badges'
  faded last column, and none with room; the Markdown run's 22.5 px span.
- `devicepage.e2e.test.mjs`: the clock digits' box is the line box about the content area's center, and the other line heights
  keep theirs (`GW_VITRO_DEVICEPAGE_E2E=1`, Chrome).

## Fixtures that read the clock (2026-12-02)

### Question

Run 46832386994 left `heading-badges-options` (#1173) unsettled at w150, w498 and w672. The device run captures HA's page and
Vitro a few seconds apart on an emulator whose clock is set back to the fake's instant every 20 s (`device.mjs`), so anything
that shows a running clock moves between the two captures. Which corpus cases do that, and which of them are the fixture's doing?

### How we got here

The case's timer badge is the only text that differs ("12:31" on the web, "12:32" in Vitro, no other text problem at w498 and
w672). A running timer's time left is `finishes_at` minus the device's clock, to the second, so the two sides can't agree
unless both capture inside the same second. Pinning `finishes_at` to the fixed instant doesn't help: the instant is fixed, the
emulator's clock isn't (it runs up to 20 s between resets). A **paused** timer has no `finishes_at` (core's `Timer.async_pause`
clears `_end` and keeps `remaining`), so HA's `timerTimeRemaining` and Vitro's `HaStateDisplay.timerRemaining` both read the
`remaining` attribute and print "12:34 (Paused)" whatever second it is. The badge still shows the time, and its option
(`show_icon: false`) is unchanged, so the case still tests what it was for.

To find the other cases, the 12 shards' `report.json` were read for every non-match whose text problems mention a digit, a
relative word or a time, and the web side's text for "ago", "In n", "Today" and clock digits was listed per batch.

### Findings

| Case | What reads the clock | Run 46832386994 | Fixed? |
|---|---|---|---|
| `heading-badges-options` | `timer.laundry` active, its time left counts down | unsettled w150, w498, w672 (the web moved) | **Yes**: the timer is paused, `remaining: 0:12:34`, no `finishes_at`; references recaptured |
| `tile-timer` | The same active timer, shown as the tile's state ("12:31" web, "12:29/12:30" Vitro) | unsettled at all four widths | **No**: the case is the countdown, so it needs an active timer, and no fixture value holds the time still. `tile-timer-paused` already covers the paused look and the time format. It needs the run to hold the emulator's clock still (a `device.mjs` change), or a case that is allowed to be unsettled |
| `s-clock-show_seconds-true` | The clock card's seconds ("03" web, "02" Vitro) | unsettled at all four widths | **No**: a clock reads the clock by design; same remedy as above |
| `clock-date` (w150), `locale-fr-clock` | The clock card's digits and date | unsettled (w150; all four widths for the French clock) | **No**, and not a fixture problem: the two sides cut the text differently ("10" against "0", "AM" missing; "eudi 12 nov" against "2 novembre 2"), and each moved on both sides. The time shown holds at 10:08 inside the 20 s window |
| `tile-timer-finishes-at`, `ha2611-tile-timer-finishes-at` | An active timer, shown as its finish *date and time* | match at every width | Nothing to fix: the finish time is a fixed date |
| Relative times ("5 min. ago", "35 minutes ago", "3 hours ago") in `entities-timestamp`, `alert*`, the Mushroom `last-changed` and `last-updated` sweeps, `tile-*-relative` | `last_changed`, a whole number of minutes or hours before the instant | match; the ones *open* (`alert-clear`, `s-alert-vertical-true`, `entities-timestamp` w150) differ in how the line is cut or wrapped, not in the time | Nothing to fix. **Read** (not run): HA rounds a relative time to the nearest unit, so a drift of up to 20 s flips one only if a fixture's seconds sit near the half-minute; the corpus's are whole minutes and hours |
| Bubble Card relative times (`t-bubble-*`, `m-bubble-*`, `s-bubble-*`: "text: 1") | `last_changed` | unsettled w150 | Left to the Bubble Card lane |
| `sun`, next dawn, `relative_time` templates | `home.json`'s fixed instant, resolved by the fake (`"@D+1 14:30"`) | match | Nothing to fix |

### What it rules out and what's left

- **Pinning `finishes_at`** can't settle an active timer on the device: the clock is only held within 20 s.
- **Nothing here ran on a device.** The paused badge is wider than the active one by " (Paused)", so w150 and w324 (already
  *open* with `pending` text-cut and text-extra entries in `device-known.json`) will cut it at another letter. The next run
  decides whether those entries still describe it. The three references were recaptured on a Linux WSL host whose Chromium draws
  Roboto text about 3% wider than the committed references' host (an untouched case, `tile-timer-paused`, came out the same
  way: 32.2 to 33.41 and 86.67 to 88.61 CSS px), so their texts' widths read a little different from their neighbors'.
- `tile-timer` and `s-clock-show_seconds-true` stayed unsettled until the harness held both sides' clocks still for the
  capture, which isn't a fixture change: see [Frozen clocks](#frozen-clocks-for-the-cases-that-read-the-clock-2026-12-02).

### Tests

- `test_fakehome.py`: `heading-badges-options`' timer is paused with `remaining: 0:12:34`, no `finishes_at`, and `expect` says
  paused; the badge keeps `show_icon: false`; and no other case may hold an active timer except the three above, so the next
  one that counts down fails here instead of showing up as unsettled in a device run.

## Merging the near-closed and text-widths lanes onto batch 6 (2026-12-02)

### Question

Two lanes were cut from an older exp/vitro: the near-closed one (`edu/vitro-near-close` and `-2`, #1344 and #1405) and the
text-widths one (`edu/vitro-text-widths`, #1110 to #1344). The batch had since taken the date lane's rewrite of the same
date-card line breaking. What does each side do that the other doesn't, so none of the fixes are lost?

### How we got here

Both lanes fixed the date card's "Thurs / day," (a word wider than the box, which Gecko leaves whole and cuts with its
own "…") from the same device dump, each with its own code. The near-closed lane put the breaking inside the card's
private `CssLineText` (`breakLines`, `showLines`, a 2 px `SLACK` so Android never wraps a line Gecko keeps whole). The
batch's lane made it `GeckoWrapText`, shared with Bubble Card's clamped name, and gave the column `FlowLineSpan` for the
baselines. The batch's is the newer one and has two users, so it stays, and the other's behaviors were listed one by one
and checked against it:

| Behavior of the near-closed date | In the batch's `GeckoWrapText` | Decision |
|---|---|---|
| Break at spaces only, overflow keeps its word whole | Same (`GeckoWrap.breakLines`) | Nothing to port |
| Cut a line with its own "…" from `GeckoTextCut.keep`; an overflowing line starts at the box's start | Same | Nothing to port |
| Baselines on the device px nearest each line's exact top (`tops` rounding in `DateColumn`) | `FlowLineSpan` with the column's fraction, same answer by a different path | Batch's kept |
| The "…" shaped apart from the last letter (`ScaleXSpan(1f)`) | Missing; the text-widths lane has the same fix for `GeckoCutText` (`MarkerRun`) | **Ported**: that span is now `GeckoMarkerRun`, shared, and each cut line of a `GeckoWrapText` carries it |
| Thai, CJK and full-width dates left to Android (Gecko breaks between those characters; `GeckoWrap` would keep the date as one word and cut it) | Missing | **Ported**: an unclamped, wrapping block shows such a text whole (`GeckoWrap.breaksBetweenChars`); Bubble's clamped name is unchanged |
| `SLACK`, a box 2 px wider than the column on each side | Missing | Not ported: it only guards a line Gecko fits but Android's float widths push over, and `GeckoCutText`'s notes put Gecko's app-unit sums at or above Android's, not below (**read**, no case seen) |

**The test that was wrong.** `NearClosedParityTest.aDateCardCutsAWordWiderThanItItsLineAndNeverBreaksIt` used a 70 px card
(a 36 px box at 40 px). That box has no room for even a letter and the "…", so every
word fell to Gecko's clip case. The near-closed code showed the whole words there, and its test checked the string only,
never the layout (Android would have broken each word again in a view 4 px wider than the box: **read**, not run). The batch shows
what fits ("W", "D", "2", **verified** 2026-12-02: texts `W|D|2` in a 36 x 86 px view) and the test's finder, which
looks for a line starting with the word's first two letters, found nothing. The test now runs at 150 px (a 116 px box,
where a word wider than the box is cut with its own "…") and also pins the layout: one Android line to a word. The
70 px case is a test of its own for the clip: each line the start of its word, one line a word.

**`geckoAbove` has two overloads, and the batch didn't change either.** The four-argument one (face-aware: Roboto's and
Inter's typo metrics) serves the thermostat, the climate title, the clock, the glance and the batch's date; the
three-argument one serves the button cards and Bubble's name, whose measured values (`ButtonCardsDeviceTest`) it was
made for. The near-closed date used the three-argument one and now uses the four-argument one, as the batch's does. Folding
the two (the TODO on the three-argument one) would move the button cards' baselines, so it stays out of a merge.

**The rest.** `MdSizeSpan` (text-widths) and `MdTextSizeSpan` (near-closed) were the same class; `MdSizeSpan` stays,
since `ParityRender` and `TextWidthsParityTest` read its `px`. The probe keeps both lanes' reads: the near-closed
`read(group)` for a line of several text nodes, with the batch's letter-spacing overhang and `::first-letter`
transform, and the text-widths line-box clip of a tall rect. `device-known.json` was changed by none of the three
branches, so nothing was added or removed there.

### Result

- Host tests (Robolectric, native graphics, 2026-12-02): `GlanceCardTest`, `GeckoWrapTest`, `GeckoClipTextTest`,
  `GeckoTextCutTest`, `GeckoLayoutParityTest`, `TextWidthsParityTest`, `NearClosedDeviceParityTest`,
  `NearClosedParityTest` (the CJK test fails with the guard off, **verified**), `HardwareRedrawTest`,
  `CoreCardParityTest`, `DeviceKnownTest`, the Bubble and button card tests, the climate
  tests and the entity row tests all pass. `DeviceParityReportTest` skips itself without a device run (`-PvitroDeviceParity`).
- The probe's e2e tests pass in Chrome on Windows (15 of 15). Playwright's headless shell in WSL has no real sans-serif
  and fails the line-height test, on `edu/vitro-text-widths` alone too, so that result says nothing about the merge.
- **Untested on a device**: the marker run and the CJK hand-off. The next full exp/vitro device run is the one that
  counts.

## A button's name on the exact box: #1197's last case (2026-12-02)

### Question

`w498/m-button-binary-sensor-door-open` was the one case holding #1197 open (ink 16.1% against 15%). The text-widths
lane read the cause as "Gecko's grid makes the card 497.8 CSS px, Vitro's views are whole device px, so the centered
content lands half a px away" and left it unfixed. Which part of the card is off, and does carrying the grid's fraction
into the card's centering fix it?

### How we got here

Run 46832386994 shard 8, batch `b020` (`gh run download 46832386994 -p vitro-parity-8`): both engines' screenshots and
dumps for the whole button family at all four widths. The first check was to cut both screenshots at the card
(x 45, y 3972, 747 x 180 device px) and look for the shift that makes them agree, region by region (mean absolute
difference over the icon's rows and the name's rows, shifts of -2 to 2 px):

| Region | Zero shift | Best shift | Best error |
|---|---|---|---|
| icon | 3.64 | Vitro 1 px right | 2.90 |
| name "Back Door" | 10.21 | Vitro 1 px right | 4.56 |

Both are a px right, but the run is of `ba931998b`, which doesn't have `d49eea180` (the button's glyph snapped from its
exact box, `ButtonCardView.glyphShift`), so the icon half of the diagnosis was already fixed on the branch. What was
left was the name.

**The name is wrong at every width, not only 498.** Joining the dumps' text boxes to the same shift measured on the ink
for all 116 `hui-button-card` names and states in the five shards downloaded (29 per width), Vitro's name sits a px
right of the web's in 25 of 29 at 324, 25 of 29 at 672, and 1 of 29 at 150 and at 498. The door-open case is the one at
498, and its name is a px right at all four widths. The other cases pass their gates (a px of a 16 px name is 2 to 3%
ink), which is why only this one kept an issue open.

Why: Vitro's name is a `TextView` with `gravity = center_horizontal`, and `android.text.Layout` draws a centered line at
the integer `(right + left - (int(lineMax) & ~1)) >> 1` (`Layout.drawText`). Gecko centers the span in app units
(1/60 CSS px, flex `align-items: center`) and draws the run from that position rounded to a device px. The two agree
only by chance. For "Back Door" (109.97 device px of text):

| Width | Card (device px, exact) | Web start (card-relative) | Vitro's line start | Result |
|---|---|---|---|---|
| w672 | 1008 | 449.0 | 450 | a px right |
| w324 | 486 | 188.0 | 189 | a px right |
| w498 | 746.7 (view 747) | 318.35 | 319 | a px right |
| w150 | 225 | 57.5 | 58 | a px right |

The fraction matters at 498 only through rounding (318.35 drawn at 318, where 318.5 from the whole-px view drew at
319), but the shift is wrong at all four, so carrying the fraction alone wouldn't have made the case match at the
other widths either.

### The rounding rule, measured

For every button name and state in the shards, the web's text box (`box.x`, the probe's range rect, less the card's left)
against where the web drew it (Vitro's start from its dump, less the shift the ink needed):

| Fraction of the exact start | Web drew it at | Cases |
|---|---|---|
| .00 to .45 | the integer below | 57 |
| .50 exactly | the integer below | 5 |
| .55 to .95 | the integer above | 59 |

(A handful of long names ellipsized differently on the two sides fall outside, a separate cause.) So GeckoView rounds a
half down, which fits Gecko's app-unit arithmetic reaching the font as a float (56300 app units is 938.3333 CSS px,
and times 1.5 is 1407.4999 in the dump). The card's own left is whole in all 116 cases (the sections' lefts are 30,
726, 552 and 900 CSS px), so card-relative rounding is the absolute one.

The model that reproduces the web's start: `columnAu` is the card's exact width in app units less the two border px,
`textAu` is the line's width in app units, and the start is the border plus `trunc((columnAu - textAu) / 2)` app
units, rounded half down. It gives the web's 363.35 at 498 and the drawn column in all 116.

### The fix

`CoreCards.kt`, `ButtonCardView.Column.snapShift` (called from `place`): for a one-line, center-gravity span in a
sections-grid cell (where `HaGridLayout.LayoutParams.exactWidthCss` is known), compute that start from the cell's exact
box (the grid's fraction goes to the column), compute where `Layout` will draw the line, and move the view the whole px
between the two. Nothing is drawn at a fraction, and the text keeps Android's alignment inside its view. Spans of several
lines keep Android's centering (each line centers on its own width), and a card outside a grid cell (masonry: the
column's fraction isn't carried, and none of the shards holds a masonry button case) is untouched.

The grid itself wasn't changed. `HaGridLayout` already carries each cell's exact width, and nothing else needed the cell's
exact left: the cards' lefts are whole device px in all 116 cases, the tile's and glance's texts don't read the
cell's fraction (the glance snaps its icons from exact positions in `snapIcons`), and `HaGridLayout.onLayout` places the
views as it did. A tile and a glance at 498 stay where the run measured them (below).

### Measured positions (card-relative device px, run 46832386994)

| Element | Web (exact) | Vitro before | Vitro after | Test |
|---|---|---|---|---|
| door-open name, w498 | 318.35, drawn at 318 | 319 | 318 | `theGridsFractionReachesTheButtonsCentering`, `theDoorOpenButtonsNameStartsWhereGeckoViewRoundsItsExactPosition` (host ink columns) |
| the same, w672 and w324 | 449.0 and 188.0 | 450 and 189 | 449 and 188 | the same |
| door-open icon, w498, glyph left | 224 + (298 - side) / 2 | centered, 0.5 px right | `glyphShift` of -0.5 | `theDoorOpenIconIsCenteredOnTheExactBoxAtTheDevicePxGeckoViewPicks` |
| tile "Kitchen Pendant", w498 | 83.5, drawn at 84 | 84 | 84 | `aTileAndAGlanceInTheSameGridStayWhereTheDeviceRunMeasuredThem` |
| glance "Next sunrise", w498 | 140.75 | 141 | 141 | the same |

With the shift disabled the host test fails with the name's line at 319 and, at w672, the rendered ink a px right:
**verified** on the host (2026-12-02).

### What's left

- **Not run on a device.** The host tests read the ink columns of Robolectric's native graphics at API 29, which runs the
  same `Layout.drawText` as the emulator, but nothing here ran GeckoView against the new Vitro. The expected result is
  the door-open case's ink dropping under 15% at 498 and the names at 324 and 672 matching to the px; the next full
  device run decides.
- **The half-px cases.** w150's "Back Door" starts at 57.5 exactly, and GeckoView drew it at 57. Whether Vitro lands
  there depends on its text width agreeing with Gecko's to one app unit (0.025 device px). The host's Roboto measured a
  hair under, so that width isn't pinned by a test.
- **Masonry cards** keep Android's centering until a masonry run says whether the same px is lost there. The fraction
  would have to come from the masonry layout.
- The rounding rule is measured at 1.5x only (the panel's density, and every case of the corpus).
- The cards in the shards sit at whole device px lefts. A section at a fractional left would need the exact left
  carried as well (**untested**).
- `device-known.json` is unchanged: only a run's `--prune-known` drops an entry.

### Tests

`GridFractionParityTest` (host, native graphics): the name's ink column at 1008, 486 and 747 px against the web's start
plus the glyph's bearing; the 497.8 exact width and the 318 px start `Layout` draws; the icon's drawn left at w498 and
w672; the tile's and glance's text lefts at 498. `ButtonCardsDeviceTest`, `SectionsHiddenTest`, `CoreParityTest` and
`GlanceCardTest` pass with it.

## A narrow alarm panel cut at its padding, not at its bounds (#1336, 2026-12-01)

### Question

Every alarm panel case failed at w150 and only there (12 cases in #1336, the alarm ones of #1121 and its
`t-alarm-panel-*` transitions): SSIM about 0, region color Δ0.5, the keypad's "7" weighed +26.7% and its "6"
measured -38.9%. #1364 had ported HA's narrow layout (the name wraps, the chip and the 224 px keypad run past the card,
the buttons stack), set `contentSpills` and turned `clipChildren` off. The next full exp/vitro run still failed the
same cases, and the w150 alert transition next to one failed too. Why did the spill never show?

### How we got here

The strips of the last full run (`alarm-panel`, batch `b000aa`, shard 0) answered the first part. Cropping the two
screenshots around the w150 card (`web.png` and `vitro.png`, 1620 × 8100) showed Vitro laying everything out where
HA does: the keypad's "1" and "3" columns at the same x, the chip right after "Alarm". But the keypad stopped at the
card's border and the chip stopped about 25 device px inside the card's end, where HA drew both whole, the chip under the
next card (the later section paints on top, in GeckoView and in Android alike). `w150/clock` had the same cut, its
"8" stopping at the border, so it wasn't the alarm panel's layout.

What cut them wasn't `clipChildren`, which #1364 turned off on the card, the column and the header, but
`clipToPadding`. It's true by default, and `ViewGroup.dispatchDraw` clips every child to the padding box of a group
with padding, whatever `clipChildren` says. The header has 16 px of side padding, which matches the chip's cut (24
device px, plus the card's 1 px border inset). The column has 16 px at its bottom, so its padding box is the
column's full width and the keypad stopped at the card's content edge. The card surface's own padding is its border
inset. The host tests checked the flags (`contentSpills`, `clipChildren`, no layer), never the pixels, so they
passed. **Verified** with a host test that draws the card inside a wider parent and counts the ink past its edges:
0 px past the start on exp/vitro, the keypad's columns and the chip there with the fix. The clock's test fails and
passes the same way.

The run's other alarm difference was text: `alarm-panel-armed-away` read "Armed aw…" on the web and "Ar" in Vitro.
HA's chip is `ha-chip-base`, `:host { display: inline-flex; max-width: 100% }`, with its label `min-width: 0;
overflow: hidden; text-overflow: ellipsis` (frontend 20261125.1). So the chip is never wider than the header's
content box: 116.67 CSS px in a 150 px card with Gecko's 1 device px border, which leaves the label 66.67 px for
"Armed away" (about 68). It doesn't shrink below that for the name either, since a flex item's automatic minimum is
its min-content clamped by its max-width, so it runs past the card from right after "Alarm". The web dump agrees: the
label starts at x 142.97, 34 px after the name's end at 108.97 (8 + 18 + 8 px of padding, icon and gap). **Read**
and **verified** against the dump.

`entities-buttons` (#1121) failed at w150 on text alone: the web read "Cance" and "Cance" / "2", Vitro "Cancel" and
"Cancel 2" on one line. Zoomed, GeckoView's pixels show the whole "Cancel", its "l" from x 511.3 to 513.7, past the
row's end at 511.33. So the web side's "Cance" was the probe's. HA's `#states > div > * { overflow: clip visible }`
lands on `hui-script-entity-row`, an inline custom element, and `overflow` applies to block, flex and grid
containers only. The probe read every element whose computed `overflow` isn't `visible` as a clip, inline ones
included, and cut at the row's box. What Vitro got wrong is the wrap. HA's `.button` sets `text-wrap: wrap`
(ha-button.ts), and the row's `.info` (`flex: 1 1 30%`, `overflow: hidden`, so its minimum is 0) shrinks to its
padding first. The button gets what's left (60.65 px) but never less than its min-content, its longest word plus
padding (66.9 px), so "Cancel 2" wraps to "Cancel" over "2", centered on 14 px lines (`line-height: 1`). That's the
"2" under "Cancel" in the strip. **Read** and **verified** against the strip and the dump's line count (2).

### The fix

- `CardSurface.contentSpills` turns `clipToPadding` off with `clipChildren`, and the alarm panel's column and header
  turn it off too. The clock card, which sets the same flag, spills past its border with it (its host test fails
  and passes the same way).
- The alarm header measures its chip no wider than its content box (`AlarmHeader.onMeasure`), and the chip's label
  cuts as Gecko does there (`GeckoCutText`).
- A row's plain buttons shrink and wrap with the name, as CSS flexbox does (css-flexbox-1 9.7). This lane first wrote
  it as `RowButtonText` and a shrink in `EntityRowLayout`: the name's `.info` from 30% of the row down to nothing,
  each button from its one-line width down to its longest word. `edu/vitro-entities` had already done the same in
  `EntityRowControls.ButtonStrip` (`flexShrink`), so the merge into batch 6 kept `ButtonStrip`, which has the more
  tests and had been through batch 5's CI, and dropped `RowButtonText` with its one shrink test. This lane's
  `aSqueezedRowButtonWrapsDownToItsLongestWordAsHas` (a queued script's "Cancel 2" and Run at w150) stays and runs
  against `ButtonStrip`. A first version that handled only a lone button left that row on one line on the device.
- The alarm title has ha-card's header letter spacing (`::slotted(.card-header) { letter-spacing: -0.012em }`, which
  reaches the h1 because it's slotted into ha-card). The chip's label is in a `<button>`, which resets it. Without it
  "House" measured 104 device px in Vitro against 101.6 in GeckoView, and the chip after it sat 2.4 px further along,
  so the crop's edge showed less of "Unavailable" (width -6.0%) and cut the "d" of "Disarmed" after "Reading".
- The device probe (`lib/devicepage.mjs`) skips `overflow` on `display: inline` and `contents` elements. A test in
  `devicepage.e2e.test.mjs` fails without it.

### Result

Two device runs on this Mac's emulator (`gw_devparity_api29`, API 29), 2026-12-01 and 2026-12-02, with
`device.sh --cases`. **Verified** there:

| Cases (every width) | Before (full exp/vitro run) | After |
|---|---|---|
| `alarm-panel`, `alarm-panel-armed-away`, `s-alarm-panel-*` (5 drawn; `-entity-empty` HA's frontend draws), `m-alarm-panel-*` (6) | w150 failed in all: SSIM about 0, region Δ0.5, keypad weight and width | match, all four widths |
| `t-alarm-panel-*` (6) | w150 failed in 5 | match, all four widths |
| `t-alert-added-to-removed` (the chip spilled into its crop) | w150 regression, ink 100% | match |
| `clock` | w150 failed, ink 100%, width -12.5% | match |
| `entities-buttons` | w150 failed, "Cance" / "Cancel 2" | match |
| `entities-lock` | match | match |
| `entities-controls`, `entities-controls-light` | w150 failed: text, shape, region | w150 still fails on shape and region (the number row's slider, which HA draws shorter and without a thumb, and the select row), and the light row's "Aw" and "°C"; their row buttons' text problems are gone |
| `entities-secondary-info` | SSIM 0.47 at every width | the same |

The first run, before the flex shrink and the letter spacing, still failed `entities-buttons`,
`m-alarm-panel-alarm-control-panel-unavailable`, `t-alarm-panel-available-to-unavailable` and
`s-alarm-panel-name-reading-lamp` at w150, which led to the two fixes above.

### How to reproduce

```sh
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<a port of your own>
ANDROID_SERIAL=<the emulator> tools/vitro-parity/device.sh --cases 'alarm-panel*,s-alarm-panel-*,m-alarm-panel-*,t-alarm-panel-*,t-alert-added-to-removed,entities-buttons,clock'
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*CoreCardParityTest*' --tests '*OutlineClipSdkTest*' --tests '*EntityRowControlsTest*'
GW_VITRO_DEVICEPAGE_E2E=1 node --test tools/vitro-parity/test/devicepage.e2e.test.mjs
```

## To-do lists, a layout card, a narrow grid and an alert after a change (2026-12-02)

### Question

PR #1416's full device run (46832386994, the head of `edu/vitro-batch-5`) still had seven transition cases open:
`t-todo-list-{available-to-unavailable,unavailable-to-available}` and the shopping list's two at every width,
`t-layout-removed-to-added`, `t-grid-available-to-unavailable` (borderline) and `t-alert-available-to-unavailable` at
150 px (#1400–#1403, #1334). Which of them is Vitro failing to rebuild what HA rebuilds after the change, and which is
something else?

### How we got here

Only the four shards that drew these cases were downloaded (1, 5, 9 and 11, found by planning the run's screens with
`lib/batches.mjs` as `device.mjs` does, `run-*.json`'s screens) and each case's strip, `report.json` entry and both
dumps were read. There were four causes, and none of them was Vitro failing to rebuild what HA rebuilds after the
change.

- **The to-do and shopping lists** (verified on the strips, all eight cases and four widths). Every difference is the
  checkboxes' opacity: GeckoView's page keeps them as they were before the change, at 1 after
  `available-to-unavailable` and at 0.5 after `unavailable-to-available`, and Vitro draws the end state. That is the
  Gecko `:has()` invalidation bug [above](#the-shopping-lists-checkboxes-geckos-has-inside-a-shadow-root-2026-12-01),
  which the maintainer decided Vitro doesn't copy. The only other ink is the rows' texts a device px apart, which the
  `removed-to-added` cases have too and match with. At 150 the static checks listed for these cases (`size`,
  `text-chars`, `text-cut`) pass now: the to-do lane's due-line fix (7e4747d13) took them. So nothing Vitro can change
  closes these cases.
- **The layout card** (verified on the emulator). Vitro's dump read "Bedroom Strip Acc" and "Reading Lamp Rea" where
  the web read both names whole. A layout-card's `1fr` track takes its widest tile's min-content (30da9a7fb), so at
  150 px its tiles are 318 device px wide in a 213 px card and their names run on past it, as HA's do. The first guess
  was the update: the tile that shows HA's warning before the change has no min-content, and the track might keep the
  narrower size. The host didn't reproduce it (the grid built missing and then updated, attached or not, laid out as a
  fresh build), and neither did the emulator with the four layout cases alone: all matched. With PR #1416's own screen
  (b097's 11 cases) it did, so temporary logs went into `LayoutCardView.onMeasure` and `TileCardView.minContentWidthPx`:
  the mins were right (`[308, 318, 210, 204]` px after the change, `[0, 318, …]` before) and every tile measured 318 px.
  The difference was where the card sat: on that screen `removed-to-added` lands in the canvas's last column, its card
  ends at 1575 px and its tiles at 1680, past the screen's 1620. Both screenshots show the names cut at the screen's
  edge. Vitro's dump reads each text inside the window (`getGlobalVisibleRect`), and the web probe read every character
  inside its clipping ancestors with no screen around them, so it read the whole name. A probe reading, not Vitro.
- **The alert** (verified on the strip and the dumps). GeckoView draws "Unavailable · …", Vitro "Unavailable ·…", and
  the probe read "Unavailable", "·" and "1". Two causes:
  - *Vitro's box.* `hui-alert-card` writes its state, " · " and an `ha-relative-time` in one cut span inside
    `ha-tile-info`, in `ha-tile-container`, whose `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }`
    takes the variable while GeckoView floors the 1 px border to one device px. The container runs half a px past each
    edge of the card, and the line box with it: 781.67 to 866.33 CSS px in the web dump, 127 device px. Vitro's row
    gave its lines 126. Gecko keeps a character whose end is at or before the box less the "…": the space after "·"
    ends 76.18 CSS px in, the box less the marker is about 76.3, so the space stays by about a tenth of a px. One device
    px less and it goes. `TileCardView` already lays its container out that way, and the Mushroom cards give their
    lines the exact box (`exactInfoBoxes`); the alert, shortcut and toggle-group cards (`HaTileLikeCardView`) did
    neither.
  - *The probe.* Gecko's `TextOverflow` cuts a line box once, across every node on it, and drops the marker only when
    no character of the whole line fits before it (the `retryEmptyLine` pass). The probe decided that per text node:
    the time's node had no character left before the "…", so it read it as Gecko's marker-less clip and kept "1".
- **The narrow grid** (verified on the strip, zoomed). In a grid card's 44 CSS px column at 150 px, HA's tile icon
  (36 px, `flex: none`, 10 px in) ends 2 px past the card's right edge, and its `ha-tile-badge` (16 px, 3 px out from
  the icon's corner) 5 px past it, over the gap to the next tile: `ha-card` has no `overflow: hidden`, and
  `ha-tile-container`'s only clip is its `.background`, the ripple's. Vitro's tile clipped both at its edge, which cut
  the badge's right third (SSIM 0.40).

### What we tried

- The layout card's update path on the host: `LayoutCardView` with the first tile's entity missing, then added, against
  a fresh build, measured directly and in an activity's window: identical. Dropped once the emulator showed the cause.
- A reference that draws the to-do list's end state (verified in desktop Firefox 160, a shadow root styled through
  `adoptedStyleSheets` with Web Awesome's `:host [part~=base]:has(input:disabled){opacity:.5}`): after the input's
  `disabled` changes, reassigning the root's `adoptedStyleSheets` to the same sheets, hiding and showing the host, or
  toggling the label's `part` each makes Gecko restyle it to 0.5; without any, it stays at 1. So the device run's web
  side could restyle each shadow root once after a transition's change and draw what Chromium and a fresh render draw.
  Not done: it would change what the judge treats as HA's look on GeckoView, which is the maintainer's call after the
  2026-12-01 decision. The cases stay in `device-known.json` as they were.

### The fixes

| Case | Cause | Fix | Test |
|---|---|---|---|
| `t-alert-available-to-unavailable` (150) | Vitro: the info lines' box 1 px short of `ha-tile-container`'s | `HaTileLikeCardView.exactLineBoxes` gives the lines the container's exact box (the card's width less its padding and the border drawn, plus the variable on each side), as `exactInfoBoxes` does for Mushroom's; the toggle-group card, which lays its container out itself, keeps its row's | `TileLikeLineBoxTest`: 127 device px in a 150 px alert card, the row's 126 + 1 |
| | Probe: a line's cut decided per node | `devicepage.mjs` keeps what each cutting block's earlier nodes keep on a line (`lineMarks`); a node with no character left before the "…" shows the "…" alone, after them, when they keep one | `devicepage.e2e.test.mjs`: "Unavailable", "·", "…" with the "…" at the kept space's end (read "1 m" before) |
| `t-layout-removed-to-added` (150, when in the canvas's last column) | Probe: no screen edge | The probe's first clip is the viewport, as the screenshot and Vitro's dump are | `devicepage.e2e.test.mjs`: a name past the viewport's right edge reads up to it (read whole before) |
| `t-grid-available-to-unavailable` (150) | Vitro: the tile clipped its icon and badge at its edge | `TileCardView.spillIcon`: while the icon or its badge reaches past the card's edge, the card lets its content spill (`contentSpills`); a tile whose icon fits keeps its clip | `TileIconSpillTest`: a 44 px tile spills, a 150 px one doesn't, one that widens takes its clip back |
| `t-todo-list-*`, `t-shopping-list-*` (availability, every width) | Gecko's `:has()` invalidation (HA quirk, maintainer 2026-12-01) | None in Vitro. A reference-side restyle is possible (above), pending the maintainer | |

### Result

All on this Mac's emulator (`gw_devparity_api29`, API 29 `google_apis` arm64, SwiftShader), 2026-12-02:

- **A selection of 133 cases** (106 drawn on the device, 424 card-widths): the seven cases and every transition of their
  five card types, their static twins (`s-todo-list-*`, `s-shopping-list-*`, `s-layout-*`, `s-alert-*`, `alert*`,
  `layout-*`) and the cards the changes reach (`x-layout-card-tile*`, `s-grid-*`, `s-shortcut-*`, `shortcut*`,
  `s-tile-*`). 418 match, 6 open, none regressed; the 6 are known entries of other cases (`s-alert-vertical-true` at
  every width, `x-layout-card-tile-plain-glass` at 324) and `t-alert-available-to-unavailable` at 150, which the
  probe's one-line fix below then closed.
- **Then the alert and layout cases again** (`t-alert-*`, `s-alert-*`, `alert*`, `t-layout-*`), with the probe giving the
  lone "…" its line (the report joins a line's runs only when each is on one line, `ParityGates.cutLines`): 96 match,
  the 4 open are `s-alert-vertical-true`'s known entries.
- **And PR #1416's own screen** (b097's 11 cases, where `t-layout-removed-to-added` lands in the canvas's last column):
  the web reads "Bedroom Strip Acc" as Vitro does, and the case matches at every width.

| Case | 150 | 324 | 498 | 672 |
|---|---|---|---|---|
| `t-alert-available-to-unavailable` | match, SSIM 1.00 (was text: 3) | match | match | match |
| `t-layout-removed-to-added` | match, also in the last column (was text: 2) | match | match | match |
| `t-grid-available-to-unavailable` | match, SSIM 0.84 (was borderline, 0.40) | match | match | match |
| `t-todo-list-{available-to-unavailable,unavailable-to-available}` | match | match | match | match |
| `t-shopping-list-{available-to-unavailable,unavailable-to-available}` | match | match | match | match |

The to-do and shopping rows prove nothing about the fix: nothing here changed how either side draws them. On this
emulator GeckoView drew the checkboxes' end state after the change (ink 0.8–2.3%), so the Gecko quirk didn't show,
where CI's GeckoView kept the state before in every run since 2026-12-01. Why it shows on CI and not here is
**untested** (a guess: whether HA's to-do items had rendered before the change, the subscription's answer racing the
2 s hold). They keep their `device-known.json` entries for the quirk (`ink`, `region`, and `shape` at 150).

`device-known.json` loses what CI's run and this one both found stale for these cases (`--prune-known`'s rule): the
alert's three 150 px entries, the layout card's four, the lists' `removed-to-added` at 150, and `size`, `text-chars` and
`text-cut` of the lists' availability cases at 150 (the to-do lane's due-line fix took those).

Confidence: the causes are **verified** (strips, dumps, the emulator's logs of the layout card's track sizes, desktop
Firefox for the checkbox restyle) and **read** (`hui-alert-card.ts`, `ha-tile-container.ts`, `ha-tile-icon.ts`,
`hui-tile-card.ts` at frontend 20261125.1; Gecko's `TextOverflow.cpp` as `GeckoTextCut` cites it). The fixes are
**verified** on the emulator as above and by the tests named, each failing before its fix. CI's run on the device,
the judge, is still owed: the probe's changes reach every case (a text past the screen's edge, a line cut across
nodes), so `affected.py` draws the whole corpus for them.

### How to reproduce

```sh
# PR #1416's screen b097, with the layout card in the canvas's last column:
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 't-layout-*,t-light-available-to-unavailable,t-light-removed-to-added,t-light-state-*,t-media-control-added-to-removed,t-media-control-available-to-unavailable,t-mushroom-alarm-control-panel-added-to-removed'
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 't-alert-*,s-alert-*,alert*'
GW_VITRO_DEVICEPAGE_E2E=1 node --test tools/vitro-parity/test/devicepage.e2e.test.mjs
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*TileLikeLineBoxTest*' --tests '*TileIconSpillTest*'
```

## Batch 6, pre-built on batch 5: six lanes and the three places two of them did the same thing (2026-12-02)

### Question

`edu/vitro-near-close-3`, `edu/vitro-b5-followups-2`, `edu/vitro-grid-fraction`, `edu/vitro-alarm-panel`,
`edu/vitro-list-transitions` and `edu/vitro-sensor-footer` were each cut from a different point of batch 5, and three
of them changed the same device-run reading or the same card from another side. Which side stays where two lanes fixed
one thing, and what has to be carried over from the other?

### How we got here

Merging in that order, `edu/vitro-grid-fraction` and `edu/vitro-sensor-footer` applied without a conflict, and the
other four had text conflicts, most of them two lanes appending to the same files. Three rules decided each one: a removal on either side stays removed, the fix with
more tests (and a CI run behind it) stays, and what the other fix did that the first lacks is ported.

- **An entities row's buttons (`edu/vitro-alarm-panel`).** The alarm lane made a running script's "Cancel 2" shrink and
  wrap with the name (`RowButtonText`, and a shrink in `EntityRowLayout`). `edu/vitro-entities`, already in batch 5, had
  made the same row do it in `EntityRowControls.ButtonStrip` (`flexShrink`), with its own unit tests, an `EntityRowViewTest`
  case and the device run's 150 px numbers. Both ran together, a `RowButtonText` inside a `ButtonStrip`, each
  setting the button's width, so one had to go: `ButtonStrip` stays, `RowButtonText` and its one shrink test left, and
  the alarm lane's behavior test (`aSqueezedRowButtonWrapsDownToItsLongestWordAsHas`, Cancel 2 and Run at w150) runs
  against `ButtonStrip`.
- **How the probe reads a line HA writes in several nodes (`edu/vitro-list-transitions`).** Batch 6's near-close lane
  reads the nodes of one cut line as one run (`group` in `onText`), because Gecko cuts the line once. The transitions
  lane reached "Unavailable · …" in an alert card the other way: each node read alone, with `lineMarks` carrying what
  the earlier nodes kept so the last node could show the "…" alone, and the report's `ParityGates.cutLines` joining the
  three runs again. The one-run read gives that line without any of it, in the first run's own box, so `lineMarks`, the
  marker box and the two owner variables went, and the transitions lane's test was kept with its page and its numbers
  and asserts the one run: `Unavailable · …`, one line, ending where the "…" does. `cutLines` stays for the lines the
  probe doesn't group (a clamped block's). The viewport as the probe's first clip, which the one-run read doesn't have,
  came over as it was.
- **`GeckoWrap` (`edu/vitro-b5-followups-2`).** The follow-ups replaced the shown-text key with the shown lines
  (`shownLines`) and the near-close lane added the case where Android, not Gecko, breaks a text between characters
  (`android`). The merged `onMeasure` restores the whole text for either, tested on `shownLines`, and the cut line's
  "…" run (`GeckoMarkerRun`) and the follow-ups' `scrollLines` both run when the text is shown.
- **An alert's info line box (`edu/vitro-list-transitions`).** Batch 5 gave the alert's row a margin that runs it to
  ha-tile-container's far edge (127 px at 150 px, `AlertCardView.measureCard`); the transitions lane got the same 127 px
  for every tile-like card with `exactLineBoxes`, the container's exact box less what the row has. They add up, since the
  second only measures what the row still lacks (nothing, at a whole px; the fraction, otherwise), so both stay. Their
  tests had each pinned the other's geometry: `anAlertsLinesCutAtTheContainersBoxNotTheRows` expected an exact box where
  the row already has the 127 px, and the alarm lane's `aSqueezedRowButtonWrapsDownToItsLongestWordAsHas` expected a 32 px
  button with 28 px of lines, where `ButtonStrip` (and the web's strip) has 36 px. Both assert the cut and the height as
  `ButtonStrip` and the row now give them.
- **`TileCardView.layoutCard`.** The Mushroom centering of this batch and the transitions lane's `spillIcon` each
  overrode it, so one override calls `spillIcon()` and then centers a Mushroom row.
- **The probe's `overflow` rule and the alarm title's clip.** The same rule twice (an inline box or `display: contents`
  clips nothing), once with the entities lane's wording and once with the alarm lane's. One stays, with the wording that
  says why the number rows are still clipped; the alarm lane's e2e test for it stays too. `CardSurface.contentSpills`
  clears `clipToPadding` in both lanes, the same lines.
- **`device-known.json`.** Merged by card and check against each lane's own base, not by hand: a check one side removed
  stays removed (the alarm lane's w150 alarm, clock and entities-button checks, the transitions lane's w150 alert,
  layout and to-do checks), a check only one side has stays, and an issue number replaces "pending". Neither lane added a
  check the other lacked.

### Result

Both unit-test source sets compile and the classes each lane added or touched pass; the probe's end-to-end tests (21,
with the adapted alert test) pass in Chrome on Windows. **Untested on a device**: the checks the two lanes removed from
`device-known.json` were each measured on a base that didn't have the other lane's change, and the ones that rest on the
alarm lane's `RowButtonText` (`w150/entities-buttons`) are now carried by `ButtonStrip`, so the next full exp/vitro run
is the one that says whether they hold together.

## Frozen clocks for the cases that read the clock (2026-12-02)

### Question

`tile-timer` (an active timer counting down) and `s-clock-show_seconds-true` (a clock with seconds) never settle on the device:
the clock moves between the captures of HA's page and Vitro, which keeps their issues open. The fixture can't hold a countdown
still. Can the run give both sides the same frozen instant for such a case, without Vitro's production behavior changing?

### How we got here

The run already sets the emulator's clock to the fake's instant (`home.json`'s `now`, 10:08:00) before each engine draws, and
every 20 s. That keeps every *minute* the same, but a case that prints seconds or counts down changes every second, and each
engine takes its captures seconds apart. Three ideas:

1. **Stop the emulator's clock.** There is no way to: `date -u` sets it, and Android's time keeps running. Setting it every
   second from adb costs a round trip per second, still gets the second wrong by up to the round trip, and moves the clock
   backwards under everything else the system times. Rejected.
2. **Freeze only what the two sides read.** HA reads time in JavaScript, Vitro in Kotlin. Replacing what each reads, and
   leaving the system clock alone, can't confuse anything outside the two. This is what the run does.
3. **Freeze every case.** The simplest, and wrong: HA's code isn't written for a `Date` that never moves (a loop that waits
   on `Date.now()` would not end), and most cases don't show the time. Only cases that read the clock are frozen.

*Time sources, HA's side* (frontend 20261125.1's source, **read** in `~/.cache/glassworks-perf/src/home-assistant__frontend-20261125.1`):

| Text | Code | Reads |
|---|---|---|
| A timer's time left (tile, entity row, badge) | `data/timer.ts` `timerTimeRemaining` (`finishes_at` minus now); `TimerRemainingTimeController` re-renders every 1 s | `new Date().getTime()` |
| The clock card's digits, seconds and date | `hui-clock-card-digital.ts` `_tick` (1 s), `hui-clock-card-analog.ts` `_updateDate` | `new Date()` |
| "5 minutes ago" | `hui-timestamp-display.ts`, `common/datetime/relative_time.ts` | `new Date()` |
| A graph's time axis | `hui-graph-header-footer.ts` and others | `Date.now()` |

None reads `performance.now()` for the text, and each re-renders on a timer to the same text once `Date` is fixed, so only
`Date` needs freezing. The `setInterval` stays, and so do animation frames.

*Time sources, Vitro's side* (**read**, `engines/engine-vitro/src/main`): there was an injectable clock,
`VitroCardContext.now`, which the timer (`TimestampText`, `HaStateDisplay.timerDisplay`), the relative times, the graphs and
the date card already read, but its default was `System::currentTimeMillis`, and about nine other places read the system clock
on their own: the clock card (`Date()`), `EntityStore.relativeLastChanged`, `HaFormat.formatShortDateTimeWithConditionalYear`,
`mediaProgressFraction`, the graph's own `now`, `LovelaceModel` (time conditions and the weekday), `VitroView`'s periodic
visibility check, `HaDashboardClient.fetchHistory` and the date text of a `time` state. Not wall-clock time of day and left
alone: `SystemClock.uptimeMillis()` and `elapsedRealtime()` (marquees, spinners, camera timeouts, caches) and the
`Choreographer`.

### The seam

`VitroClock` (`engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/VitroClock.kt`): an `internal object` whose `now()`
is the system clock unless `freeze(epochMs)` was called. The defaults above now read it, so a card that isn't given a `now` of
its own (every card in the app) reads the same value, and an app never freezes it: `freeze` and `reset` are `internal`, used by
the engine's tests and its androidTest. In production `VitroClock.now()` is `System.currentTimeMillis()` plus a volatile read,
so nothing changes. `DeviceParityRun` freezes it before it opens Vitro's page for a screen and resets it when the screen ends
(and at the start of every Vitro screen, so none inherits another's).

### What the extension freezes

For a screen with a `gw_now` in the URL the extension injects, before HA's code runs, a `Date` that returns the instant for
`Date.now()` and `new Date()` (and `Date()` as a string). `new Date(x)` with arguments, `Date.parse`, `Date.UTC`, `instanceof`
and the prototype are the real ones, so every date HA computes from a state is unchanged; `performance.now()`, timers,
`requestAnimationFrame` and CSS animations still run, so the page settles and redraws as usual. Vitro's island pages (its own
server, same extension) take the instant from the extension's storage, which HA's page of the screen wrote: HA's page opens
first. `Intl` formatters called without a date read the engine's own clock; HA always passes one.

### Which cases settle

`freezesClock` (`lib/batches.mjs`) picks them: a clock card (any style, also in a stack or a view), a fixture with an active
timer, and `"freeze_clock": true`. Those are `tile-timer`, `tile-timer-finishes-at`, `ha2611-tile-timer-finishes-at`, `clock`,
`clock-date`, `locale-fr-clock` and the `s-clock-*` sweep cases (`s-clock-show_seconds-true` among them). Their texts now read
10:08:00 on both sides and a timer shows its fixture's time left, exactly. A frozen case only shares a screen with frozen cases
(it is part of the batch key), so every other screen keeps the emulator's clock. `tile-timer`'s fixture is unchanged.

**The 20 s reset stays.** It still serves every screen that isn't frozen (relative times in minutes, graph windows, the sun),
which are the great majority, and it keeps the *emulator's* clock near the fake's instant for what the system itself reads. A
frozen screen simply stops depending on it.

### What it rules out and what's left

- **Not frozen**: `performance.now()`, `Intl` calls with no date, and the Bubble Card's relative times (`t-bubble-*`,
  `m-bubble-*`, `s-bubble-*`, unsettled at w150: Bubble's own lane). They read `last_changed` against the clock, so they could be
  listed with `"freeze_clock": true` once that lane wants to try it.
- **Nothing here ran on a device** (no emulator was started for this lane). The Kotlin and the extension are covered by host and
  Node tests, and `:engine-vitro:compileDebugAndroidTestKotlin` compiles `DeviceParityRun`'s changes. Unconfirmed until a run:
  that GeckoView's content script runs the freeze before HA's first `new Date()` (it runs at `document_start`, as the font and
  token set-up does), that the analog clock's hands then agree to the pixel, that the island pages' storage hand-off beats their
  first script, and that the frozen screens stay within their budget.
- `tile-timer` and `s-clock-show_seconds-true` should now settle at all four widths; whether they *match* is another question
  (their open text and shape entries in `device-known.json` stay until a run's `--prune-known` drops them).

### Tests

- `VitroClockTest` (host, Robolectric): the clock follows the system until frozen; a timer tile given no `now` shows "12:31" at
  the frozen instant, still after 7 s of idle looper time, and "11:31" once the seam moves; `HaStateDisplay` timer text; a clock
  with seconds shows "37" through six ticks and moves with the seam.
- `parity-extension.test.mjs`: with `gw_now` the page's `Date.now()`, `new Date()` and `Date()` are the instant and stay put;
  dates with arguments, `Date.parse`, `Date.UTC`, `instanceof` and `performance.now()` are the real ones; nothing is frozen
  without it (empty, 0 or garbage); the instant reaches an island page. The stub page also lacked `browser`, which made two of
  the three existing tests there fail at HEAD (**verified** 2026-12-02): fixed.
- `batches.test.mjs`: which cases freeze, that a screen is all frozen or none, a view that reads the clock, and the corpus's own
  cases.

## Cards that never held still (2026-12-02)

### Question

Nine "Vitro parity" issues stayed open mostly because their cases came out *unsettled* in the last full `exp/vitro`
run (46804049500 on 68b4b516f). Among them were 26 Bubble Card cases in the text weight family (#1109), six Bubble
Card islands (#1161, #1221, #1223), clock-weather-card (#1296), mini-media-player (#1297), a live camera (#1275) and
two whole views (#1254, #1293). An unsettled card is never judged, and the reporter closes an issue only when every
case of it matches. So the question was why each one never held still, and whether the capture or Vitro was at fault.

### How we got here

"Unsettled" has three causes in `DeviceParityReportTest`. The card differed between the run's last two screenshots on
either side (`moving`, from `DeviceParityRun`'s 16 rounds), its island still showed one flat fill after 40 s
(`undrawnIslands`), or its case shows a live camera. The run's artifacts told the cases apart.

- **The Bubble Card names moved in Vitro only.** At w150, "Kitchen Pendant" and "Living Room Temperature" are wider
  than the name's box, so Bubble scrolls them in a marquee. On HA's page that is an endless CSS animation
  (`bubble-scroll` in Bubble's `text-scrolling.js`), and the capture probe's `freeze` cancels it, which leaves the
  name at its start. Vitro's `BubbleTextLine` draws the same marquee itself, frame after frame, and nothing stopped
  it. The strips showed it plainly: the web's name at its start, Vitro's half a loop on ("lant | Kitche").
- **The Bubble Card islands moved in Vitro only.** These were the same marquee in an island's own GeckoView page,
  which the web probe never reaches.
- **The playing media players moved on both sides.** That covers the media control cards at w498 and w672, the media
  cluster in both views and mini-media-player. Their position is `media_position` plus the time since
  `media_position_updated_at`, read from `Date.now()` each second (HA's `getCurrentProgress`, the same in
  mini-media-player). The run sets the emulator's clock back to the fake's instant every 20 s and before each capture,
  but the clock runs on between, so the progress bar grew a pixel between screenshots. Before this change, the
  media-control lane on METIS read HA's bar at 66% where the instant gives 62% (92 + 60 of 245 s).
- **clock-weather-card moved on both sides.** The new per-slot log (below) put the change in the big weather icon.
  The case asks for still icons with `animated_icons: false`, the option's v2 name. The card is pinned at v3.1.0,
  which reads `sections.header.animated_icons` (true by default) and ignores the old key. So the header drew an
  animated SVG in an `<img>`, whose own CSS animation no page script can reach. The host reference is
  `stable: false` for the same reason.
- **`s-bubble-card_type-sub-buttons`'s island "never drew".** It had drawn: the card is an empty pill, and its inside
  is one flat fill on both sides.

### What we tried

| Change | Where |
|---|---|
| A view with an endless animation of its own (`HoldsStill`) goes back to its start and stays there on each capture dump, as the web probe's cancel leaves HA's. Bubble's name line is the one | `ui/HoldsStill.kt`, `BubbleTextLine.holdStill`, `DeviceParityRun.holdStill` |
| An island's page cancels its endless animations and finishes the rest before every frame, as the probe does on HA's page | the parity extension's `content.js` |
| The capture holds the time: the probe sets HA's page's `Date.now()` to the fake's instant (`now` in `freeze`), Vitro's cards read a clock held there (`VitroEngine`'s `now`, `DeviceParityRun.heldNow`), and an island's page asks the fake for it through Vitro's proxy (`GET /api/vitro-parity/held`, set by `POST /clock` in Vitro's stage) | `lib/devicepage.mjs`, `device.mjs`, `fakehome.py`, `content.js` |
| An island flagged as never drawn whose inside is the same flat fill as HA's card's is judged | `DeviceParityReportTest.undrawnIsland` |
| The clock-weather-card case says `sections.header.animated_icons: false`, so its icons are still as its title says | `corpus/clock-weather-card.json` |
| A moving card's log line says where inside it the two screenshots differ | `DeviceParityRun.changedArea` |

Two dead ends:

- **The extension's storage.** The island's page first got the control server's address from HA's page through
  `browser.storage.local`. Nothing reached it: no island page ever asked the control server. A logging run showed no
  request at all (**verified** 2026-12-02). Moving the instant to the fake, which the island already reaches through
  Vitro's proxy, made it work. In the same run mini-media-player's bar at w498 ended at 462 px on both sides; it had
  ended 5 px further on in Vitro before (467 against 462).
- **A built-in extension's manifest.** GeckoView's `ensureBuiltIn` keeps an installed extension whose version hasn't
  changed, so a manifest change only applies once the version changes too. The version is now 1.1.

### What it showed

Once the Bubble names held still, the Bubble cases at w150 differ in one text: the web reads "Kitchen Pen" and
Vitro "Kitchen Pend". In the CI run that was about 20 cases, all unsettled until now. The strips look the same, and
both cut the "d" through its bowl. A debugging run printed the probe's clip and each character's middle
(**verified** 2026-12-02, `m-bubble-state-light-off`). On HA's page the name's box spans 59.67 to 133.33 CSS px from
the card's left edge, and the "d"'s middle sits at 133.68, just past it. Vitro's name view spans 60 to 134 (90 to 201
device px), so the same middle falls inside it. That's a real difference of one device pixel at the name box's right
end, from where Vitro rounds the name column. It wasn't fixed here.

Dead end: the probe snapping a clip's edges to device pixels, on the idea that GeckoView paints the clip there. It
changed no verdict in a 15-case check of cut texts, and it couldn't change this one: the web's edge is already at a
whole device pixel (200).

`s-bubble-card_type-media-player` at w150 held still and then differed for real (ink 84.5%). HA's page shows Bubble's
next and volume buttons, and Vitro's island shows the name and a play button. Bubble picks those by the width it
measures, so the island seems to measure another width. That needs an issue of its own.

### Result

On the emulator (`gw_devparity_api29`, API 29, 2026-12-02), every case below held still on both sides:

| Case (issue) | Widths | Before (CI run 46804049500) | Now |
|---|---|---|---|
| `m-bubble-state-sensor-power`, `m-bubble-switch-lock-locked` (#1109) | all 4 | w150 unsettled | match |
| `m-bubble-state-light-off`, `m-bubble-switch-light-on-ct`, `m-bubble-switch-details-light-on-dimmed`, `s-bubble-base`, `s-bubble-show_icon-true` (#1109) | all 4 | w150 unsettled | w324–w672 match; w150 differs: "Kitchen Pen" against "Kitchen Pend" (above) |
| `s-bubble-button_type-custom`, `s-bubble-button_type-slider`, `s-bubble-card_layout-empty`, `s-bubble-card_type-climate`, `s-bubble-rows-auto`, `bubble-card-button` (#1161, #1221, #1223) | 150, 498 | w150 unsettled | match |
| `s-bubble-card_type-sub-buttons` (#1161) | 150, 498 | unsettled (island never drew) | match |
| `clock-weather-card` (#1296) | 150, 498 | unsettled on both sides | match |
| `mini-media-player` (#1297) | 150, 498 | unsettled | match |
| `d-sections-home` (#1293), `r-tablet-home` (#1254, #1293) | view | unsettled on both sides | match |
| `m-media-control-media-player-playing`, `media-control-playing`, `s-media-control-base` | 498, 672 | unsettled on both sides | match |
| `s-bubble-card_type-media-player` | 150 | unsettled | differs (above) |
| `picture-glance-camera-live` (#1275) | all 4 | unsettled (live camera) | unsettled (live camera) |

The live camera (`picture-glance-camera-live`, #1275) stays unsettled by rule. Two streams never show the same frame,
so this case can close only when the video area is masked on the device as the host harness masks it (its `masks`).

## One held clock, and Bubble names at 150 px (2026-12-02)

### Question

Two lanes each built a way to hold time still during a device capture, and they overlapped:
[Frozen clocks](#frozen-clocks-for-the-cases-that-read-the-clock-2026-12-02) froze `Date` in HA's page for clock and
timer cases only and added `VitroClock`; [Cards that never held still](#cards-that-never-held-still-2026-12-02) held
`Date.now()` on every screen, but only at the capture's probe, and gave `VitroEngine` a `now`. Which one should stay,
on each side? And the second lane left about 20 Bubble cases at w150 reading "Kitchen Pen" on HA's page and "Kitchen
Pend" in Vitro, plus `s-bubble-card_type-media-player` at w150 drawing other buttons in its island.

### How we got here

**Vitro's side** had to be one source of truth. `VitroEngine.now` reached only `VitroCardContext.now`, so everything
that reads the clock without a card context stayed on the system clock: `EntityStore.relativeLastChanged`,
`HaFormat.formatShortDateTimeWithConditionalYear`, the visibility conditions in `LovelaceModel`, `VitroView`'s periodic
check, `HaDashboardClient.fetchHistory`, `mediaProgressFraction` and the clock card. `VitroClock` is the default of
every one of those and of `VitroCardContext.now`, so it stays, and `VitroEngine`'s `now` goes. Two more reads joined
it: `VisibilityCondition.evaluate`'s and `currentLocalSeconds`' `Calendar.getInstance()` (**read**,
`engines/engine-vitro/src/main`).

**The page's side** had to be in place before HA's first `new Date()`, on HA's page and in every island page. Neither
lane's was:

| | Frozen clocks | Cards that never held still | Kept |
|---|---|---|---|
| What it holds | `Date`, `Date.now()`, `new Date()` | `Date.now()` only | `Date`, `Date.now()`, `new Date()` |
| When, on HA's page | document start (the URL's `gw_now`) | the capture's probe, after the page had drawn with the running clock | document start |
| When, in an island | after `browser.storage.local.get` answers (asynchronous) | the first answer of a 300 ms poll of the fake | document start |
| How an island learns it | the extension's storage, written by HA's page | `GET /api/vitro-parity/held` through Vitro's island proxy | the same request, synchronous |

The storage hand-off was the weak point: the second lane found that an island page never got the control server's
address that way (**verified** 2026-12-02, its "What we tried"). Its request to the fake did reach the fake, but
only after the island's own scripts had run. So the extension's content script (`holdClock`, at `document_start`)
now asks the fake once, synchronously, for both pages: HA's page on its own origin, and an island under its
capability path, through the island proxy. The fake answers whatever `device.mjs` set as the engine's screen began
(`POST /vitro-parity/held` right after `POST /vitro-parity/case`, which clears it). The answer is in place before any
page script runs. The probe's late `Date.now()` hold and the island's poll are gone, and so is the URL's `gw_now`.

**Which screens.** Frozen clocks argued that HA's code isn't written for a `Date` that never moves. The other lane had
held every screen, but only at capture time and only `Date.now()`, which is a weaker test. So both were run on the
emulator with the single mechanism above, on the same APK: a mixed selection of 25 cases (the clock and timer cases,
Bubble, media control and mini-media-player, clock-weather-card, `r-tablet-home`, `d-sections-home`, tiles, entities,
an alert, two graphs) at all four widths.

| Moved between the last two screenshots (`gw_devparity_api29`, 2026-12-02) | Clock and timer cases held | Every case held |
|---|---|---|
| `media-control-playing`, `m-media-control-media-player-playing` at w498 and w672 | web and Vitro | still |
| `mini-media-player` | web at w150, both at w498 | still |
| `s-bubble-card_type-media-player` at w498 | web | still |
| `d-sections-home`, `r-tablet-home` | web (one card each, the media cluster) | still |
| `clock-date`, `locale-fr-clock` at w150 | web | web |
| Every other card at every width (75 of 88) | still | still |
| The 7 screens took | 584 s | 423 s |

The movers in the first column sit where a media control card draws its progress bar (`moved within (660, 264)–(675,
277) px of its 1008×300`, the per-slot log), and they all held still once every screen was held. Nothing that held
still with the clock running moved with it held: no graph, no relative time, no card that waits on a timer. **Every
screen is held**, and a case can still keep the running clock with `"freeze_clock": false` (`holdsClock` in
`lib/batches.mjs`); none does. The two clock cases at w150 moved in the same place in both runs, in the date line
under the digits (x 25 to 201, y 118 to 153 of the 225×180 card), with the clock held, so the clock isn't what
moves there. That's left to the clock card's own issue.

The animation holds of the second lane stay as they were: the probe's `freeze` on HA's page, `HoldsStill` in Vitro and
the island pages' own loop.

### Bubble names at 150 px: Gecko's border, at whole device px

A debugging probe printed the clip and each character's middle on HA's page (a temporary `debug` option of the
probe, not kept; **verified** on `gw_devparity_api29`, 2026-12-02). For `m-bubble-state-light-off` at w150, the clip and
the characters relative to the card:

```
clip [60, 133.667]   (the name's box: 60 to 134)
chars ... ('n', 126.375), ('d', 133.683), ('a', 140.833) ...
div.scrolling-container 959.000..1034.333   (border box, page px; the card starts at 900)
div.bubble-name         960.000..1034.000
```

Bubble's marquee is a `.scrolling-container` with `width: 100%`, `border-inline: 1px solid transparent` and
`margin-inline: -1px` (its stylesheet says the border is there to give the mask a pixel of slack). The margin is 1 CSS
px, 1.5 device px at the canvas's density. Gecko draws the border at whole device px, rounded down and at least one
(`NS_ROUND_BORDER_TO_PIXELS` in nsStyleStruct.h, **read**, not at a pinned revision; the measured border box is what it
gives): 1 device px, 0.667 CSS px. So the container's border box is 75.33 px wide where
Chromium's is 76, and its content box, which clips the text and where the text starts, is 59.67 to 133.67 of the card,
half a device px left of the name's box. Chromium lays the same card out at exactly 60 to 134 (**verified** in headless
Chromium on the fake HA, 2026-12-02). The "d" of "Kitchen Pendant" has its middle at 133.683, just past 133.667, so HA's
page reads "Kitchen Pen".

Vitro's name view is 90 to 201 device px (60 to 134). Its dump counts a character whose middle is up to half a device
px past a whole-px clip, standing for a fraction a whole-px clip can't hold, and the "d" (middle at about 201) counted.
The first fix gave Vitro's marquee Gecko's geometry. While the name overflows, `BubbleTextLine` draws the text
`ExactTextClip.hairlineShift(density)` device px left (0.5 at 1.5x, 0 at whole densities), clips it that much short of
its right edge, and lays the fade over the container's border box. `ExactTextClip` tells the dump both fractions, and
the dump then cuts at the exact edge with no slack.

That wasn't enough: the next emulator run still read "Kitchen Pend" (the dump's text now started at 89, so the shift was
in). The "d" is a hair from the edge: its middle is 74.016 CSS px, 111.024 device px, from the text's start on HA's page,
and the port's edge is 111.0 from it. A throwaway host test printed both models for the same paint:

```
TMPPROBE n android mid=100.006 gecko-model mid=100.063
TMPPROBE d android mid=110.963 gecko-model mid=111.025
TMPPROBE a android mid=121.688 gecko-model mid=121.750
```

Gecko rounds each glyph's advance to an app unit (1/40 device px at 1.5x) at FreeType's 26.6 size, and the rounding
adds up over the line. `GeckoTextCut.advances` models that, and it lands within 0.001 px of what HA's page measured.
Android's own layout puts the "d" 0.06 px further left, inside the edge. So the marquee now draws each cluster at
Gecko's advance (`BubbleTextLine.geckoStarts`), and `ExactTextClip.drawnX` gives the dump those places. In this card
that puts the "d" at 110.525 from the view's left against an edge at 110.5: out, as on HA's page.

A second w150 card on the same screen (`s-bubble-base`) had no marquee on HA's page at capture time (Bubble hadn't
set it up), so its clip was the name's box itself, 60 to 134, with the "d" at 134.017. Vitro read it in through the
same half-px slack. With the fix both cards cut at the same place in Vitro.

### `s-bubble-card_type-media-player` at w150: the island's viewport

Bubble's media player hides buttons by the viewport's width, not its own:

```css
@media screen and (max-width: 250px) { .bubble-previous-button { display: none; } }
@media screen and (max-width: 206px) { .bubble-next-button { display: none; } }
@media screen and (max-width: 160px) { .bubble-volume-button { display: none; } }
```

HA's page is the dashboard's 720 CSS px window, so none of them matches. An island's page is as wide as its card, 150
px, so all three did, and the name took the buttons' room. The island page now starts with `vitroHostViewport`
(`WebIslandCardView.ISLAND_VIEWPORT_JS`). It rewrites every viewport width and height feature in the page's media
queries to one that always or never matches, as it would for the display's CSS size, which is what HA's page has. That
covers style sheets in the document and in every shadow root (as each is attached, and as a `<style>` or `<link>` comes
in) and constructed sheets (`replaceSync`, `replace`, `insertRule`), and `matchMedia` gets the rewritten query. Other
features (hover, orientation, color scheme) stay as they are. In headless Chromium, with Bubble's pinned script and
the island page at 150 px (`island-probe.mjs`), a host width of 720 showed three media buttons and gave the name no
width, as HA does. A host width of 150 showed one button and a 36 px name, which is what the device run saw
(**verified** 2026-12-02).

### Result

On the emulator (`gw_devparity_api29`, API 29), with every fix above:

Each draw's statuses are against `device-known.json` as it stood before this change (`regression`: a difference the list
didn't hold). r1 ran before the Bubble fixes, r3 with all of them.

**The mixed selection, every screen held, final code (r3)**, 88 cards: 54 match, 7 borderline, 14 open, 11 regression,
2 unsettled. Under the clock-only hold (r1) the same cards gave 48 match, 13 unsettled.

| Case | w150 | w324 | w498 | w672 | Clock-only hold (r1) |
|---|---|---|---|---|---|
| `tile-timer`, `tile-timer-finishes-at`, `tile-timer-paused`, `heading-badges-options`, `tile-light`, `alert-clear`, `ha2611-sensor-graph-quiet`, `history-graph-two` | match | match | match | match | the same |
| `clock` | open (#1347) | match | match | match | the same |
| `s-clock-show_seconds-true` | borderline (weight −12.2%) | match | borderline (−12.1%) | match | w150 regression (ink 97%) |
| `clock-date` | unsettled (date line moves) | open | regression (width +8.2%) | open | the same |
| `locale-fr-clock` | unsettled (date line moves) | open | open | open | the same |
| `entities`, `entities-secondary-info`, `entities-timestamp` | open | borderline or match | borderline, open or match | borderline or match | the same |
| `clock-weather-card` | match | | match | | the same |
| `mini-media-player` | match | | match | | unsettled at both |
| `media-control-playing` | open | open | regression (ink 31%) | regression (ink 32%) | unsettled at w498, w672 |
| `m-media-control-media-player-playing`, `s-media-control-base` | regression (ink 45%) | open | regression (ink 31%) | regression (ink 32%) | unsettled at w498, w672 |
| `m-bubble-state-light-off`, `s-bubble-base` | **match** | match | match | match | w150 regression ("Kitchen Pend") |
| `s-bubble-card_type-media-player` | **match** | | match | | w150 regression (ink 84.5%) |
| `d-sections-home`, `r-tablet-home` (whole views) | regression (ink 31% and 19%, the media cluster) | | | | unsettled |

Held, the media control cards and both views are judged for the first time, and what they show is a real difference,
of the media control card's family (#1332), which already had them open at w324 with the same kind of ink difference. `device.sh
--update-known` on r3 listed them with their families' issues (#1332, #1254, #1293, #1347; `backfill_known.py` filled
those, and four checks it had no family for were linked by hand to the view's and the clock card's issues), and
dropped the checks r3 passes, so the next full run starts from what the held clock shows.

**Every Bubble case** (69 cases, 234 cards):

| Draw | Code | Match | Regression | What differed |
|---|---|---|---|---|
| r1 | before both Bubble fixes | 208 | 26 | 25 cards at w150 read "Kitchen Pen" on HA's page and "Kitchen Pend" in Vitro (`m-bubble-state-light-off` and `-on-dimmed`, the five `m-bubble-switch-light-*` and `m-bubble-switch-details-light-on-dimmed`, twelve `s-bubble-*` sweep cases, five `t-bubble-*` transitions), and `s-bubble-card_type-media-player` at w150 (ink 84.5%) |
| r2 | the island viewport and the port's edge, not the advances | 209 | 25 | the same 25 names; the media player matches |
| r4 | final | **234** | 0 | nothing; every card holds still on both sides |

Every Bubble card at every width matches, and none moves. The ten island cards that are one flat fill inside
(`s-bubble-card_type-empty-column`, `-horizontal-buttons-stack`, `-n-a`, `-sub-buttons`, `s-bubble-entity-n-a`, at w150
and w498) were the same in every draw, and the report judges them, since HA's card is the same fill.
`device.sh --prune-known` on r4 dropped three Bubble checks it passes by a clear margin
(`w150/m-bubble-state-cover-closed-position`, `w150` and `w498/s-bubble-card_type-separator`).

r3's own Bubble draw never ran: the emulator's QEMU died at the end of its first draw ("Failed to find ColorBuffer",
this Mac's known emulator crash, not the app), after every screen of the mixed selection was in. r4 drew the Bubble
cases again on a fresh boot of the same code.

### What it rules out and what's left

- **Holding only the cases that show the time** leaves every playing media player unsettled, on both sides.
- **A capture-time hold** comes after the page has drawn with the running clock, and an asynchronous one after an
  island's first script. Only a hold in place before the first script gives both pages the same instant.
- `clock-date` and `locale-fr-clock` at w150 still move in their date line on HA's page with the clock held.
  Something else redraws there.
- The island viewport covers width and height media features in px, em and rem. A card that reads
  `window.innerWidth` itself still sees its island's width.

### Tests

- `parity-extension.test.mjs`: the page asks the fake once, synchronously, before anything else it injects. The
  held clock reads the instant for `Date.now()`, `new Date()` and `Date()` (a timer's time left and a media position
  among them), and doesn't move with real time. Dates with arguments, `Date.parse`, `Date.UTC`, subclasses and
  `performance.now()` are the real ones. No instant, a bad one or no fake leaves the real clock. An island page asks
  through its capability path, holds the same instant and runs its animation loop.
- `batches.test.mjs`: every case is held unless it says `freeze_clock: false`, which gets a screen of its own kind;
  no corpus case opts out.
- `test_fakehome.py`: the held instant, cleared by the next case, rejecting a bad value (a `true` read as 1 ms before);
  no active timer runs on a live clock.
- `VitroClockTest` (kept as it was).
- `devicepage.e2e.test.mjs`: the probe's freeze cancels endless animations and holds no clock.
- `BubbleMarqueeTest`: Gecko's border rounding at 1, 1.5, 2, 2.625, 3 and 0.75x. A scrolling name at w150 is 90 to
  201 device px, drawn from half a px left and cut at 110.5. With the emulator's numbers the "d" is out and the "n"
  in. A name that fits is drawn as its box says. The held marquee draws the same frame as time passes.
- `IslandViewportTest`: the viewport script is the island's first, with the display's CSS size, and under node it
  rewrites Bubble's three queries, min/max/exact and range forms in px, em and rem, leaves other features alone,
  rewrites `matchMedia` and constructed and shadow-root sheets once each.

### Review follow-ups to the two fixes above (PR #1419's in-house review, 2026-12-02)

Both fixes ran on every production page or frame, on a slow panel, so the review looked at what they cost. **Read** and
tested off the device (Robolectric and node); not run on the S1.

- **The marquee drew a char at a time.** Its cluster loop grouped chars whose Gecko start equalled the first's, and a base
  char has a non-zero advance, so every cluster was one char: an emoji's surrogates were drawn apart, a combining accent
  came loose and Arabic lost its joining, on a name that overflows and scrolls, and a frame cost two `drawText` calls a
  char. `BubbleTextLine.drawGecko` now draws runs: a run keeps Android's own advances and ends where they would drift
  from Gecko's by more than an eighth of a device px (Skia places glyphs on quarter px), at a cluster's edge (a char and
  the chars after it that advance 0), through `drawTextRun` on the whole text as the shaping context. "Kitchen Pendant"
  is a few calls. A name with a char outside Latin, Greek and Cyrillic, or with a surrogate, a combining mark or a bidi
  control (`isSimpleText`, by code point range because the engine runs down to API 23), is drawn by one `drawText` of
  the whole string, as Android shapes it. The clip decision (`drawnX`) still follows Gecko's advances.
- **The viewport script's cost.** It re-walked every style sheet on each DOM mutation, and the whole sheet after each
  `insertRule`, which is quadratic for CSS-in-JS. It now scans only after a mutation that added a `<style>` or `<link>`
  (or a node holding one), changed a `<style>`'s text or a `media` attribute, queued on one animation frame; skips the
  sheets already done at the current size (a `<style>` whose text changes is a new sheet); and rewrites only the rule
  `insertRule` inserted (`CSSGroupingRule.insertRule` too). `IslandViewportTest` counts the rules visited: 100 redraws
  of other content visit none, and 100 `insertRule` calls visit 100 rules, not about 5,000.
- **A rotation.** The window's size was baked into the page, so after a rotation or a multi-window resize an open
  island answered for the old one. The island card tells its pages the new size (`viewport` message, from
  `onSizeChanged` and `onConfigurationChanged`, and to every page that connects); the script rewrites its rules from the
  text each list first had and fires `change` on the `matchMedia` lists the new size flips
  (`__vitroViewportResize`; `IslandViewportSyncTest` and `IslandViewportTest`).
- **Also.** `<link media>` and `<style media>` (the sheet's own list) and an `@import`'s media are rewritten, and
  `matchMedia(q).media` is the text the page asked.
- **Smaller.** A tile whose icon fits again restores `clipToPadding` and tells the view (the layer budget); a history
  graph's header row leaves its card's spillers when it leaves the window; a wrapped line gets Gecko's marker run only
  when it was cut (`GeckoWrap.Shown.cut`), not when its own text ends in "…"; the heading badges' fade gradient is
  made once per width.

## Media control at 150 px, and the calendar's weeks by GeckoView's lines (#1332, #1308, 2026-12-02)

### Question

After the calendar and media control transitions lane, two cases still sat on a gate. `media-control`, the idle speaker
with no artwork, failed at 150 px with shape SSIM 0.49 against 0.50, on CI and on the emulator (#1332). The calendar's
narrow "+1" (w324) passed with its text weight at +10.2 to +10.8% against ±12%, and that lane had found the cause in
the first two weeks only: Vitro's link line tops sat more than half a device px under HA's, and placing them needed HA's
week rows, which the run didn't record. A third case, `s-calendar-title-living-room`, scrolls its weeks short of today's
on HA's side, and no lane had modeled it.

### How we got here: media control

The w150 strip of the previous lane's own run showed three things in orange: "Speaker", the end of the controls row and
a line under the card. Reading both screenshots row by row (white-ish pixels in the card's crop, canvas rows):

| | Name and icon rows | Controls rows | Last fill row |
|---|---|---|---|
| HA (GeckoView) | 1953–2007 | 2062–2097 | 2121 |
| Vitro, before | 1953–2008 | 2063–2098 | 2122 |

**A line a row low.** The name wraps at 150 px ("Living Room" over "Speaker"): two 22.4 CSS px lines, 33.6 device px
each. GeckoView keeps the second line's top unrounded at 33.6 px under the first and snaps only its baseline: 33.6 +
23.8 (14 px Roboto's FreeType ascent and descent rounded out, 20 + 6, and the rest of the line split evenly) = 57.4, so
row 57. Vitro's name used the Blink-style line box: each line rounded to 34 px, the text 24 px down in it, so the second
baseline fell at 58. The block, and the card with it, came out a px taller (202 device px against HA's 201.2, which
GeckoView ends at a whole px).

**A clipped join button.** HA's `.end` never shrinks under its buttons (`min-width: auto`), so at 150 px (play 56,
browse 44 and join 44 in a 128.67 px row) join overflows the row into the player's 16 px padding, and HA draws it whole
there: `.player` has no `overflow`. Vitro laid join out in the same place, past the row's end, and cut its icon at x =
200 device px, the padding's edge. The first fix, `clipToPadding = false` on the player, wasn't enough (the next run
still showed it cut): a `LinearLayout` also clips each child at its own bounds (`clipChildren`), and the rows under the
name end at that same padding edge. The existing test walked up from the button to the player and stopped one parent
short, so it never checked the player's own `clipChildren`.

With both fixed, the w150 card matched by a clear margin (SSIM 0.948). The w324 card, which had passed at SSIM 0.502,
showed two more differences in its pixel columns:

| Icon (w324) | HA's ink, columns × rows | Vitro's, before |
|---|---|---|
| Play | 36–59 × 108–137 | 35–58 × 107–136 |
| Browse | 356–385 × 108–137 | 356–385 × 107–136 |
| Join | 416–445 × 102–143 | 418–443 × 104–139 |

**Half pixels.** A narrow card's play icon is 36 px in a 50 px button, 10.5 px in at 1.5x, and its 40 px browse and join
buttons sit 7.5 px down the 50 px row. GeckoView snaps each box to the nearest device px, so the half goes down and
right. Android's `Gravity.CENTER` drops it. **The join icon's size.** `ha-icon-button.join-media { --mdc-icon-size:
24px }` and `.narrow ha-icon-button { --mdc-icon-size: 28px }` are equally specific, and the narrow rule comes later
in the sheet, so a narrow card's join icon is 28 px (42 device px, as HA's ink shows). Only browse has a narrow rule
of its own (`.narrow ha-icon-button.browse-media`, 24 px). **Read** in `hui-media-control-card.ts` (frontend 20261125.1),
**verified** on the device.

### How we got here: the calendar's weeks

The web probe now records each calendar's month grid (`calendars` in the web dump): every week's box and its tallest
day top, the events, the "+N" links and every scrolling box with its scroll. FullCalendar 7's own class names are hashed
(`fc-classic-C1x`), so the probe finds the parts by the names HA gives them in its options (`dayRowClass:
"ha-fc-day-row"`, `dayCellTopClass`, `dayCellInnerClass`, `eventClass`, `moreLinkClass`). The first run with it
(verified 2026-12-02, `s-calendar-base`, device px from the card's top):

| | w324 and w498 | w672 |
|---|---|---|
| Week tops | 184.325, 245.425, 306.55, 367.65, 428.775, 489.875 | 189.375, 249.625, 309.9, 370.175, 430.45, 490.725 |
| Week heights (CSS px) | 40.733 and 40.75 by turns, the last 40.083 | 40.167 to 40.183, the last 39.517 |
| "+N" box tops | 307.93, 367.85, 428.95 | 314.62, 373.7, 433.97 |

Each link's box starts exactly at its week's tallest day top (no event level above it), and its line 11.5 device px
lower (the narrow link's 6 px padding, the theme's 1 px and its border, one device px), the same rule Vitro uses. So the
half pixel came from the week tops themselves. Two things in them weren't Vitro's:

- **The lines.** HA's weeks are 40.733 CSS px apart in a 243.73 px body: (243.73 + 0.667) / 6. FullCalendar gives each
  week `flex-grow: 1` from a zero basis (`basis` is 0 for a fixed-height month of six weeks or fewer; **read** in the
  bundle's `Nt(visibleWidth, rows, …)`), so the weeks share the body with their bottom lines, and GeckoView draws a
  1 CSS px line one device px wide (0.667 CSS px). Vitro counted 1 CSS px for each line and for the box's top border,
  which put the first week half a device px low and gave every week 0.056 CSS px too little.
- **The minimums.** When the month doesn't fit (a narrow card whose header wraps), HA's weeks are 30.867, 36.667 (today's
  26 px disc), 35.867 and, last, 35.2 CSS px: the day top (5 + 25.2 + 4), 1 px and the line. Vitro's were each 2 px
  over the day top, with a 25.19 px number box where 3 + 19.2 + 3 is 25.2.

Bounding Vitro's own week pitch from its three w324 baselines (325, 385, 445 before the fix) gives 60.92 to 60.94 device
px, against HA's 61.11. The model with GeckoView's lines predicted Vitro's baselines at 324, 384 and 445 at w324 and
332, 391 and 451 at w672, all HA's rows. One residual stays: HA's grid starts 159.46 device px into the card at w324
(258.155 at w150), and Vitro's layout starts it on a whole px, 0.54 px lower at w324 (0.155 higher at w150). That isn't
enough to move a baseline at these sizes.

**The day numbers moved too.** Their placement carried a −0.6 CSS px tweak, measured against the old week tops, and
with the weeks half a px higher it took some numbers a row up (w324's second week: 260 against HA's 261). HA's numbers
follow the links' rule: the baseline 32.4 device px under the week's top (5 + 3 px of padding, then 17 + (28.8 − 22) /
2 on the 19.2 px line), snapped once. So they're placed the way the links are now.

### How we got here: the scroll that stops short

FullCalendar scrolls a grid that doesn't fit to today's week's top **plus one** (`updateScrollY`: `n && n++`, from
the rows' measured heights; **read** in the bundle), when its row heights change, as far as the grid then scrolls. HA's
card changes after that: it measures itself narrow, its header wraps, and the grid's body gets shorter without its rows
changing, so nothing scrolls again. What the probe read (CSS px):

| Width | This lane's two runs | The calendar transitions lane's timeline | Body | Weeks | What it is |
|---|---|---|---|---|---|
| w150 | 3.167, 3.167 | 31.867 | 133.17 | 210.333 | Not the same from run to run |
| w324 | 3.167, 3.167 | 3.167 | 198.97 | 210.333 | The range while the card was still wide (207.17 px body) |
| w498 | 11.367, 11.367 | 11.367 | 198.97 | 210.333 | Today's 31.867, cut to the range: 210.333 − 198.97 |
| w672 | 14.733, 14.733 | 14.733 | 195.6 | 210.333 | The same: 210.333 − 195.6 |

Vitro now scrolls to today's top plus one, cut to its range, on GeckoView's lines. That's HA's w498 and w672, where its
weeks now sit where HA's do (the links at 288, 343, 397 and 451 against HA's 288.28, 343.28, 397.07 and 450.87). w324
depends on when HA's card measured itself narrow, and w150 isn't deterministic, so neither is modeled (**not fixed**).

### The fix

| What | Where | Test |
|---|---|---|
| A wrapped media control name stacks its lines unrounded, each baseline snapped as GeckoView snaps it | `lineBox(…, gecko = true)` (`HistoryGraphCards.kt`), `CssLineBoxSpan`'s `baselineAbove` (`MarkdownRenderer.kt`), the name in `MediaControlCardView.render` | `MediaControlCardTest.aWrappedNamesSecondLineSitsWhereGeckoViewSnapsIt` (hdpi: baselines 24 and 57, the card 201 px) |
| The player doesn't clip what overflows into its padding | `MediaControlCardView.player` (`clipChildren`, `clipToPadding`) | `theEndButtonsOverflowAFullRowInsteadOfShrinkingTheStartOnes` now checks the player too |
| Icons and buttons centered with the half px snapped down and right; a narrow card's join icon 28 px | `GeckoCenterFrame`, `GeckoCenterRow`, `geckoCenter` (`MediaControlCard.kt`) | `aNarrowCardsIconsSitWhereGeckoViewSnapsThem` (play icon 11 px in, end buttons 8 px down, join 42 px) |
| The month grid's lines are GeckoView's device px in the weeks' share, their minimums and the scroll range; the scroll is today's week plus one | `MonthGrid.lineCss`, `layoutRows`, `onLayout`, `onDraw` (`CalendarCard.kt`) | `CalendarWeeksTest` (HA's 40.733 share, minimums and scroll) |
| Day numbers placed by their snapped baseline; their box 25.2 px | `MonthGrid.onLayout`, `NUMBER` (`CalendarCard.kt`) | `CalendarMoreLinkTest.aDayNumbersBaselineIsItsWeeksTopPlusGeckoViewsSplit` |
| The web probe records each calendar's weeks, day tops, events, links and scroll | `pageProbe`'s `calendars` (`tools/vitro-parity/lib/devicepage.mjs`) | `devicepage.e2e.test.mjs`: "calendars" |

### Result

Three device runs on this lane's branch (verified 2026-12-02, `gw_devparity_api29`, the same 34 cases each: every
`media-control*`, `s-media-control-*`, `m-media-control-*`, `t-media-control-*`, `calendar-*`, `s-calendar-*` and
`t-calendar-*`, 136 cards): before any calendar change, after the weeks, and after the day numbers. The last: 112
match, 20 unsettled (the playing cards' moving progress bar and HA's still-moving pages, as in the runs before), and
the 4 `s-calendar-title-living-room` cards stay open, a known check.

| Case | Before this lane | After |
|---|---|---|
| `media-control` w150 | shape SSIM 0.49 (CI and the emulator) | match, SSIM 0.948 |
| `media-control` w324 | match on the gate, SSIM 0.502 | match, SSIM 0.903 |
| `media-control` w498, w672 | match, SSIM 0.975, 0.978 | the same |
| `s-calendar-base` and `calendar-month` w324 | match, "+1" weight +10.2 to +10.4% (±12%) | match, the worst text weight −5.9% ("24"); every "+N" on HA's ink rows (`link_rows.py`: offsets 0.0 to 0.19, from 0.8 to 1.1 in the first two weeks) |
| `s-calendar-base` w498 | match, weight +7.2% | match, −8.5% ("25"), the "+N" on HA's rows |
| `s-calendar-base` w672 | match, weight +7.7% | match, −8.0% ("17"), the "+N" on HA's rows (they were a row low in the first week) |
| `s-calendar-base` w150 | match, "+1" weight −10.7%; links 1 to 2.6 device px low in weeks 2 to 4 | match, "+1" −11.0%; every "+N" glyph on HA's rows (offsets −0.07 to 0.63) |
| `t-calendar-*` w150 | match or unsettled, "+1" −10.6 to −10.8% | match or unsettled, −10.8 to −11.4%: half a point nearer the gate, though the glyphs now sit on HA's rows |
| `s-calendar-title-living-room` | open at all four (ink 13 to 17%, SSIM 0.04 at w150) | open at all four: w498 and w672 now scroll where HA's do, but their day numbers sit a row off where the grid's top rounds (below); w150 and w324 are HA's scroll history |

The w150 "+1" weight stays near its gate on the other side: the glyph rows match, and what's left is how each engine
shades the "+" when the grid is scrolled 47.8 device px. Day numbers: of HA's rows (each box rounded), Vitro's are now
all on them at w150 except one, one off at w324 (the first week, 193 against 192), and three off at w672, where the
grid's own top (0.54 px under HA's) takes a baseline past the half pixel; before this lane w150 had three off and w672
three.

### What's left

- The grid's own top: HA's sits a fraction of a device px off a whole one (159.46 into the card at w324, 258.155 at
  w150), and Vitro's on a whole px. Carrying that fraction would need the header's exact height to reach the grid.
- `s-calendar-title-living-room` at w150 and w324: HA's scroll depends on when its card measured itself narrow.

### How to reproduce

```sh
GW_VITRO_DEVICEPAGE_E2E=1 node --test --test-name-pattern=calendars tools/vitro-parity/test/devicepage.e2e.test.mjs
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*MediaControlCardTest*' --tests '*CalendarWeeksTest*' \
  --tests '*CalendarMoreLinkTest*' --tests '*CalendarCardTest*'
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 'media-control,media-control-*,s-media-control-*,m-media-control-*,t-media-control-*,calendar-*,s-calendar-*,t-calendar-*'
python3 -I tools/vitro-parity/debug/link_rows.py <device.sh --out>/b001 s-calendar-base   # the "+N" glyph rows, both sides
```

Each `web.json` now holds `dump.calendars`: for a card's section, `rows[k].y` less the slot's `y`, times 1.5, gives
the device px tables above.

## `s-sensor-graph-line`: a viewBox measured alone left HA's line in 149 px (run 46917921912, 2026-12-02)

### Question

In batch 6's device run (`edu/vitro-batch-6` at 1e915199b, run 46917921912, shard 3) `s-sensor-graph-line` fails at w324 (ink
76.1%, shape SSIM -0.08, weight -10.8%) and w498 (84.3%, -0.08, -12.0%), where `exp/vitro`'s green run (46891349949) had it
at ink 0.0%. Which side changed, HA's or Vitro's, and which batch-6 lane did it: `graphSettle`, the narrowed line-box cut, or
the held clock?

### How we got here

**Which side.** Both runs' strips and dumps (shard 3, screen b075). Vitro's side is the same picture in both runs. The web's
isn't: in the green run HA's line and fill span the card; in the failing run the fill ends partway across, and the line is a
different shape (the wave seen over part of the card, at another scale). The dump's other fields (`ready`, `stable`, `moving`,
`chartsPending`) are the same and the card's text matches, so the line-box cut isn't involved: the failures are the line's
ink, and "hPa" weighs less only because the line crosses it.

**Where the fill ends.** The rightmost fill-colored pixel on the card's bottom row of the web panel, per width (strip
pixels; **verified** from the two artifacts, 2026-12-02):

| Width | green run | failing run |
|---|---|---|
| w150 | 241 | 241 |
| w324 | 502 | 247 |
| w498 | 763 | 248 |
| w672 | 1024 | 247 |

In the failing run the fill's right edge sits at the same distance from the card's left at all three wider cards, 148-149
CSS px: 46%, 30% and 22% of 324, 498 and 672 px, which is `149 / width`. 149 is the footer's width in the 150 px card. So
HA's points in those three cards are laid out for a footer 149 px wide.

**Why that is a state HA can be in.** `hui-graph-header-footer._computeCoordinates` (frontend 20261125.1, **read**) lays its
points out in its own `clientWidth`: `x = (lu - minX) / (maxX - minX) * width`, and the last point is `[width, y]`. It runs
when the history arrives and from a timer every minute (`_redrawGraph`). The base measures its size (`_measureSize`) when
its points change. A footer that took its points while its card was 149 px wide (the screen draws a 150 px section and three
wider ones, and a section may not be at its width yet) has points in 149 px *and* a viewBox of 149 x 30, and the svg
stretches that viewBox over the card as it is (`preserveAspectRatio="none"`): the line still fills the card, at about a
fifth of its width in height. That is what the green run drew, and it is the stale viewBox the section above chased as 1-2
px of height.

**What batch 6 changed.** `graphSettle` measured the base again whenever its viewBox wasn't `round(w) x round(w / 5)`. A
149 x 30 viewBox in a 323 px footer isn't, so it was measured again at 323 x 65 while the points stayed in 149 px: the line
now fills 46% of the card. The settle loop's last dump (`graphs`) shows `was` equal to `now` and `reset: false` for all four
footers, because by then they had been measured again and a later probe finds nothing to do; it can't show the earlier step,
and it had no field for the points' width. The rule was written for a footer whose *height* differs, on the assumption that
HA's points are right as they stand, which fails whenever the width differs.

**Ruled out.** The held clock: `minX`, `maxX` and the history request all read the held `Date`, and the fake's history is
relative to the same instant, so the x axis is the same; the other graph cases of that run (the w672 `sensor-graph-quiet`
the settle was made for among them) are fine under the same clock. The line-box cut (it changes a text's box, not a path).
Vitro (the same picture in both runs).

### Fix

- `lib/devicepage.mjs` (`graphSettle`): a footer whose points were laid out for another width than it has (the largest x of
  `b.coordinates` differs from its `clientWidth` by more than 1 px) has its `hui-graph-header-footer` lay them out again with
  HA's own `_computeCoordinates`, as its next minute's redraw does, and then goes through the same fresh-measure steps as
  before (hidden svg, measure, show, measure, the glide ended on the same points). The result carries the width the points
  were laid out for (`graphs[].points`) and `recomputed`. A capture's probe (`freeze`) still only reads. A footer whose points
  are in the card's width and only its height was stale (the w672 `sensor-graph-quiet` case) takes the old path, unchanged.

### What is not confirmed

- **Untested on the device run.** The cause fits the artifacts (the fill's edge at 149 px on every width, the viewBox right in
  the dump, the green run drawing the stretched version), but nothing recorded the points' width, so that the footers' points
  were 149 wide in the failing run is inferred from the picture. The next web dump says (`graphs[].points`, `recomputed`).
- **Why the three footers took their points at 149 px** isn't known: a section laid out at the first screen's width, or a
  card measured before the grid theme applied, are the guesses. The fix doesn't depend on it, since it settles whatever the
  width was.
- With the points laid out at the card's width, HA's line has Vitro's shape (the same history, `minX` and `maxX`;
  `GraphFooterRowsTest` pins Vitro's rows). The green run's line came from a stretched 149 x 30 viewBox, so a px or so of
  difference from the green run's rows at w324 and w498 is possible; Vitro's rows are the ones this is for.

### Tests

- `graphsettle.e2e.test.mjs` ("points laid out for another width"; `GW_VITRO_DEVICEPAGE_E2E=1`, Chrome; **verified**
  2026-12-02): a footer with points for 149 px and a 149 x 30 viewBox, in a 670 px card. A `freeze` probe leaves it. The
  settle probe has the footer lay the points out again (last x 670), the base measures 670 x 134 and shows, `graphs` carries
  `points: 149` and `recomputed`, and the next probe does nothing. Against the old `graphSettle` the test fails (the points
  stay at 149).

## The whole views, the clock's seconds and media control under the held clock (#1254, #1293, #1347, #1332, 2026-12-02)

### Question

With [one held clock](#one-held-clock-and-bubble-names-at-150-px-2026-12-02) on both sides, cards that had never settled
were judged for the first time, and four families came back with real-looking differences that the last lane listed as
known: the two whole views `view/r-tablet-home` (#1254) and `view/d-sections-home` (#1293), the clock card with
`show_seconds` (#1347, weight −12% at w150 and w498, −8.5% at w324 and w672), and media control at w498 and w672
(#1332, ink about 31%). Which of these are Vitro drawing differently, and which are something else?

### How we got here

**The views were one card.** A per-slot comparison of the last lane's r3 draw (`tools/vitro-parity/debug/view_slots.py`: each
slot's crop on both sides, the share of pixels whose luma differs by more than 24, and each crop's mean color) put almost
all of each view's difference in one slot, the media control card. In `d-sections-home` its crop differed at 82% of
pixels, with a mean color of (67, 47, 89) on HA's page and (140, 88, 98) in Vitro. In `r-tablet-home` the same card
inside its `stack-in-card` differed at 66%. Every other slot stayed under 5%. That's the album cover's color
extraction that [batch 5 fixed](#calendar-and-media-control-transitions-a-covers-colors-and-a-n-a-row-low-1308-1332-14001403-2026-12-02)
(`ArtworkColors.downscale`, Gecko's plain bilinear sampling), which this branch didn't have when r3 ran. After the
merge the same slots differ at 0.6% and 0.5%, with the same mean color on both sides (**verified**, run a4 below). The
media control cases at w498 and w672 were the same cover, so the merge took them too.

What the views still show is smaller. A card under one with a fractional height sits a device pixel higher in Vitro:
HA's media control is 200.067 CSS px tall and Vitro's 300 device px, so `d-sections-home`'s second row of sections
starts at 807 on HA's aligned page and 806 in Vitro, and the cards under `r-tablet-home`'s 25.6 px heading do the same.
`HaGridLayout` places whole-px children, so the fraction is lost. Both views now pass every gate with that offset
(SSIM 0.77 and 0.70), so it's noted here and not fixed.

**The seconds were weighed in two different boxes.** The weight gate reads each run's ink inside its text box and
divides by the run's own peak contrast. The last lane's numbers came back exactly from a Python port of
`ParityGates.inkProfile` (`tools/vitro-parity/debug/run_weight.py`) on r3's screenshots (−12.23% at w150, −8.48% at w324, −12.05% at w498, −8.49% at w672). The
boxes weren't the same shape:

| Side | "00" box at w150 | What's in it |
|---|---|---|
| HA's page | y 2408, 14 px (9 CSS px: `line-height: 0.9` of 10 px) | the seconds' strokes, rows 2409 to 2420 |
| Vitro | y 2407, 18 px (the font's ascent and descent, each rounded up) | the seconds, and rows 2423 and 2424: the top of the "AM" under them |

The AM/PM is drawn at 0.6 opacity and the seconds at 0.4, so the AM's top rows set the peak in Vitro's box (0.349 against
0.31), and the seconds' own strokes then counted for less of it. In a 14-row box Vitro's "00" weighs 88.75 against the
web's 89.24 (−0.5% in mass). What's left is one extra column of antialiasing, because Vitro draws the "00" about
0.6 px left of HA's (197 against 197.625): −6%, inside the ±12% two-glyph gate with room to spare.

Two lanes had crossed. One, near-closed (`a02389754`), taught the web probe to cut a one-line run to its line box when the
`line-height` is at most 0.9 of its glyph box, "as Vitro's dump reads it". The other, graphs-3 (`6fbc2c08a`), changed
Vitro's dump from the line box to Gecko's range rect. Each was right on its own branch. On `exp/vitro` neither side
cuts. On the held-clock branch the web cuts and Vitro doesn't, and that's the branch these numbers came from.

The first fix cut Vitro's `box` the same way, and a draw (a1) showed the cost. The ink and shape gates mask every
run's box, so a glyph's subpixel placement isn't judged twice, and a large clock's digits at `line-height: 0.8` reach
well past their line box. Cut, those overflow rows came out of the mask: `w150/clock` and `clock-date` at w324 to
w672 went from ink 0% to 95–100% (of about 22 sample cells, almost all subpixel edges). The known list held those
cards, so the run passed, but that was the list hiding a difference this change made. So the dump keeps `box` as the
glyph box, for the masks, and adds `weighBox`, the cut box, which only the weight and width gates read
(`DeviceParityReportTest.profiles`). On the web side `box` is already the cut one.

**The calendar's "+N" had the same mismatch**, and the regression set showed it: `w324/s-calendar-base` weighed +39.8%
and its width +20% on this branch, where batch 5 measured about +10% on `exp/vitro`. HA's link is 11 px text on a 12 px
line, so the web probe cuts it, but Vitro draws it as a plain `TextView` placed by its baseline, whose own line is the
font's, and nothing cut it. The link now says its CSS line (`CssLineHeight`), and the dump weighs it in that. That
brings w324 to +26 to +29% and w150 to +13%. The rest is real: on the held clock's month, the "+N" baseline in the first
two week rows is a device row under HA's at w324 and w498 (HA's at 324 and 384 px into the card, Vitro's at 325 and
385), and at w150 in rows two to four. The day numbers match, so it's the link's line top, which is what batch 5 left
open under #1308 ("placing them exactly needs HA's row frames"). Those checks are listed under #1308.

### The fix

| What | Where | Test |
|---|---|---|
| Vitro's dump gives a one-line run a `weighBox`, its line box about the glyph box's middle, when its line is at most 0.9 of its glyph box, rounded as the report rounds the web's box | `RunBox.cut` (`src/deviceParity`), `VitroDump.run` | `RunBoxTest`: r3's seconds (glyph box 2407 to 2425 → 2409 and 14 rows, above the AM's 2424), the digits' 28.8 px line, runs that keep their glyph box, and the gate's own arithmetic on a made-up crop where a brighter line under the run sets the peak |
| The weight and width gates read `weighBox` when a run has one; the ink and shape masks keep `box` | `ParityGates.Run.weighBox`, `DeviceParityReportTest.runs`/`profiles` | `ParityGatesTest`, `DeviceKnownTest` (unchanged, still pass) |
| The clock's seconds and AM/PM keep their 9 px CSS line through each tick, so the dump has a line to cut to | (as it was: `ClockCardView`, `MarkdownRenderer.cssLine`) | `RunBoxTest`: 13 or 14 device px per tick, under 0.9 of 18 |
| A calendar "+N" link tells the dump its CSS line: 12 px narrow, 16 wide | `CalendarCardView.MoreLink`, `ui/CssLineHeight` | `CalendarCardTest.aMoreLinkTellsTheDeviceRunItsCssLine` |

No drawing changed: the clock, the calendar and every other card draw the same pixels as before.

### Result

Emulator `gw_devparity_api29` (API 29), this branch with the fixes above (a4 and a5), against the last lane's r3 on the
held-clock branch before the merge:

| Case | r3 (before) | a4 (after) |
|---|---|---|
| `view/d-sections-home` | regression: ink 31.2%, SSIM 0.15, region Δ0.26 | **match**: ink 0.6%, SSIM 0.77, region Δ0.03 |
| `view/r-tablet-home` | regression: ink 19.4%, SSIM 0.02, region Δ0.26 | **match**: ink 9.6%, SSIM 0.70, region Δ0.02 |
| `view/d-mushroom-dense` | (not drawn) | match: ink 11.9%, SSIM 0.63 |
| `s-clock-show_seconds-true` w150 / w324 / w498 / w672 | borderline −12.2% / match −8.5% / borderline −12.1% / match −8.5% | **match** −6.1% / −6.4% / −6.0% / −6.4% |
| `media-control-playing` w498 / w672 | regression: ink 30.8% / 31.8% | **match**: ink 0.3% / 0.2% |
| `m-media-control-media-player-playing`, `s-media-control-base` w150 to w672 | ink 27 to 45%, SSIM 0.15 to 0.40 | **match** at every width (SSIM 0.72 to 0.99) |
| `media-control` (no artwork) w150 / w324 | | open: SSIM 0.49 / 0.50 against the 0.50 gate (as in batch 5) |
| `clock`, `clock-date`, `locale-fr-clock` | as before | as before: the ink is back to r3's after the `weighBox` split; `locale-fr-clock` at w324 and w672 reads ink 100% in both |

`w150/clock-weather-card` failed in the focus batch (shape SSIM −0.12) and matched with SSIM 0.99 drawn alone. In that
batch it sits right of `w150/clock-date`, whose date line spills into its crop and still moves on HA's page with the
clock held (the last lane's note), so the difference is the neighbor's, not this card's.

The regression set (a5: every tile case, the glance, Mushroom, calendar month, heading, thermostat, weather, gauge,
entity and sensor graph cases, and `d-masonry-home` and `d-bubble-sections`: 116 cases, 456 cards and 2 views) passes
the gate: 449 match, 9 open, none unlisted. That's the same 449 as before the `weighBox` split (a1), whose 4
regressions were the calendar's "+N" weight. `--prune-known` on it dropped 38 checks that a1 and a5 both pass by a
clear margin, most of them fixed by batch 5 and the held clock rather than here: glance at w150 to w672
(#1310), Mushroom's chips and unavailable alarm (pending), the thermostat at w150 (#1314), `entity-filter`,
`weather-current` and `tile-state-content-weather` at w150, and `d-masonry-home`'s ink (#1413, which keeps `shape`).

Two draws were lost to this Mac's emulator crash ("Failed to find ColorBuffer", then a segfault after the framework
restart), not to the app: a3's first screen and a4's regression set, which a5 drew again on a fresh boot.

`device.sh --compare-only --prune-known` on a4's focus, calendar and clock-weather-card draws dropped both views'
entries, every media control check at w498 and w672 and the playing ones at w150 and w324 (`w324/media-control-playing`
keeps `shape` at SSIM 0.52, too near its gate to drop), the seconds' weight at w150 and w498, and the clock checks the
`weighBox` made stale (`s-clock-clock_size-large` and `-medium` at w150, `width` on `clock-date` and `locale-fr-clock`).
The calendar's "+N" weight and width at w324 and its weight at w498 are listed under #1308 for the row placement above.

### What it rules out and what's left

- **The views aren't a layout bug.** Their differences were the media control card's cover colors. What's left there is
  a device pixel of fractional height that `HaGridLayout` rounds away, under every gate.
- **The clock's seconds aren't light.** Weighed in the same box, Vitro's strokes carry the web's ink to half a percent.
  The "00" sits about 0.6 px left of HA's and a row lower, inside the gates.
- **A cut box can't mask.** Whatever box the weight is read in, the ink and shape gates need the whole glyphs.
- **Not fixed:** the calendar "+N" a row low in the narrow month's first rows (#1308); a plain `TextView` on a CSS line
  under 0.9 of its font that doesn't say so (`CssLineHeight`) is still weighed in its glyph box against the web's line
  box; `media-control` without artwork at w150 and w324 sits at the SSIM gate.

### How to reproduce

```sh
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*RunBoxTest*' --tests '*CalendarCardTest*' \
  --tests '*ParityGatesTest*' --tests '*DeviceKnownTest*'
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 'd-sections-home,r-tablet-home,d-mushroom-dense,*clock*,*media-control*'
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 'calendar-*,s-calendar-*'
python3 -I tools/vitro-parity/debug/view_slots.py <out>/b002                    # a whole view's slots, both sides
python3 -I tools/vitro-parity/debug/run_weight.py <out>/b003 198,2408,17,14 197,2409,18,14   # one run's weight, any boxes
```

## Inter at 15 px and the calendar's scroll (#1341, #1308, 2026-12-02)

### Question

Run 46832386994 (PR #1416's full device run) left `markdown-table` failing on its text characters at 150 px ("21." on
the web, "21" in Vitro), which [The date card's lines](#the-date-cards-lines-a-bubble-names-ellipsis-and-a-runs-box-1405-1341-1311-2026-12-02)
traced to Vitro's 15 px Inter measuring wider on the API 29 emulator than on the host, and `s-calendar-title-living-room`
failing at all four widths with its rows right and its scroll wrong. Why does the emulator measure Inter wider, and
where does HA's page leave the titled month scrolled, and why there?

### How we got here

**Inter's width.** The open question named the suspects: hinting, the font file or its version, the text size
rounded to a whole pixel, the paint's flags, and the optical size axis. They can't be told apart from a dump, so the
new androidTest `InterAdvanceProbe` measures them on the emulator (`gw_devparity_api29`, API 29 `google_apis`
arm64-v8a): each of "Living Room", "Fridge", "Humidity 47%" and three more at 12 to 24 CSS px and weights 400 and 600,
with Vitro's paint (`setCssText`) on the face Vitro builds (`Inter.typeface`), and beside it the size rounded to a
whole pixel, ±0.01 px, Android's hinted default and `getRunAdvance`, in both orders of building the faces.

| "Living Room", 15 px (22.5 device px) | Device px |
|---|---|
| HarfBuzz on core's `inter.ttf`, wght 400, opsz 15 (host) | 129.99 |
| GeckoView on the emulator (run 46832386994's web dump) | 130.0 |
| Vitro's paint, `getRunAdvance` (emulator) | **129.97** |
| Vitro's paint, `measureText` (emulator, rounded up) | 130 |
| The same paint at 23 px | **133** |
| Hinted default paint | 125 |
| wght 600 at 22.5 px | 132.78 |

So Android measures Inter exactly as Gecko does on API 29 (**verified** 2026-12-02, and "Fridge" 67.13 against 67.15,
"Humidity 47%" 149.81 against 149.84). The run's 133, 69 and 154 are the three strings at 23 px, which the paint gives
exactly, and the order of building the faces changes nothing. The wider text was the size: the Markdown renderer gave a
run's size through `AbsoluteSizeSpan`, which takes whole pixels, so 15 px at 1.5x drew at 23. The near-closed and
text-widths lanes had fixed that already (`MdSizeSpan`, after run 46832386994 was built), and the "only 15 px is
wide" pattern was this case alone: every 15 px Inter run in the corpus is in that card. The 12 px runs' +0.22 px a
character in the width table is Vitro's box rounded up to a whole device px ("8": 10.13 against 11), not the text.

With the size fixed, the emulator (this branch, two runs) draws the table's third column at 333.33 CSS px against
GeckoView's 332.67, and `w324`, `w498` and `w672` match. At 150 px the pixels matched too (ink 0.0%, SSIM 1.00, "21." cut
at the same pixel on both), but the text check still failed: Vitro's dump read "21.4°", "3.4°" and "47%" as shown.
`SlotClip`, which reads the clips up to the card the way the web probe reads HA's, stops at the card and leaves out
the card's own bounds. On the web side `ha-card` sits inside the probe's slot (the grid cell), so its own clip counts
there; in Vitro, a card that doesn't spill is cut at its bounds as it draws, by its hardware layer or by a parent that
clips children. `SlotClip` now counts that, and a group's outline clip (`clipToOutline`) too, and the case matches at
all four widths in both runs (**verified**).

**The calendar's scroll.** The previous lane's reading was that the web stops scrolling short of today's week. Two
sources say how that can happen. FullCalendar 7.1.5 scrolls the day grid to today's week (its top, plus 1 for the
line above it) each time a row's measured height changes (`DayGridLayout.updateScrollY`, chunks/34962c89.js:230-244,
through `rowHeightRefMap`), and the browser clamps that to the scroll there is at that moment. HA's calendar card
starts with `_narrow` false and sets it through a 250 ms debounced ResizeObserver (hui-calendar-card.ts:298-311), so
FullCalendar first lays out under the wide header. Reading the order from the source wasn't enough, so a temporary
logger in the parity extension (local only, not committed) recorded the web scroller's `scrollTop`, its height, each
week's top and height, and the header's height in every animation frame, in three runs of `s-calendar-title-living-room`
and `s-calendar-base` and one more of the titled case alone, with the header's children in its wide state.

What it showed, for the titled month (CSS px; the weeks at their least are 30.87, 36.67, 35.87, 35.87, 35.87 and 35.2,
210.33 in all, today's week the second):

| Width | Wide header | Its window | Narrow header | Its window | Final `scrollTop` |
|---|---|---|---|---|---|
| 150 | 97.77 (h1 on 2 lines) | 207.17 | 171.77 | 133.17 | 3.17 in 3 runs of 5 (CI's included), 31.87 in 2 |
| 324 | 97.77 | 207.17 | 105.97 | 198.97 | 3.17 (5 of 5) |
| 498 | 68.97 (h1 on 1 line) | 236 (rows stretched) | 105.97 | 198.97 | 11.37 (5 of 5) |
| 672 | 68.97 | 233 | 105.97 | 195.6 | 14.73 (5 of 5) |

At 324 px the weeks already overflow the wide window, so they sit at their least height there: FullCalendar scrolls to
31.87, the browser clamps it to 210.33 - 207.17 = 3.17, and when the header turns narrow only the window shrinks. No row
changes height, so nothing scrolls again. At 498 and 672 px the wide window holds the weeks stretched; the narrow header
shrinks them to their least, that's a row change, and the scroll goes to today's week clamped to the narrow window.
At 150 px the order is a race: in two runs of five a row changed once more after the switch (the log caught the
scroller at 141 px, between the two headers) and the scroll went to today's week. 3.17 is the more common outcome and
the one CI's run drew.

The wide header is HA's flex row: Today (its text, 12 px of padding and a 1 px border each side, Gecko's border one
device px: 62.6), 20 px, two 32 px buttons, the h1 and the 138 px view toggles, as wide as its content between its
min-content (394.83 for "November 2026") and its max-content (454.72), with no padding; the h1 wraps at its spaces in
what's left, 28.8 px a line between 16.08 px margins, 8 px under all (**verified**, the logger's rects).

Vitro's rows also differed by a third of a pixel each: a row's least height was its day top and 2 px, where Gecko's is
its day top, 1 px and its line, which it draws one device px wide (2/3 px at 1.5x). That left a scrolling grid 1.6 px
too long. The grid's stretched layout keeps its old arithmetic; only the least height and the scroll's content and
window use Gecko's line.

**The "+N more" link, and where its failures came from.** The confirmation runs on this branch failed 32 calendar
checks no entry holds: the link's weight at 324 and 498 px (+39% on "+1"), with the link's glyphs about a device px
under GeckoView's. They were the same with this lane's calendar changes and without them, so a run of
`edu/vitro-calendar-2` alone told where they came from: there `calendar-month` and `s-calendar-base` match at all four
widths. The difference is in the web probe: the near-closed lane's probe (a02389754) cuts a one-line run's box to its
line box when `line-height` is at most 0.9 of the content area, and the link's 11 px text on its 12 px line qualifies,
so the web read "+1" in a 12 px box (206.28 to 218.28 CSS px in the card) where it had read 14 (205.28 to 219.28).
Vitro's dump kept the glyph box, 21 device px, whose bottom takes in the top of the day number under the link. The dump
now cuts the same way (`RunBox`: what the view draws of the line, its own height or the view's when that's shorter),
and the link's weight went from +39% to +29% at 324 px, +15.7% to +11% at 498 and +23% to +17% at 150 (one run,
**verified**). What's left is the link itself: Vitro's sits 0.62 CSS px lower in its week than GeckoView's (its line
top 43.28 px under the week's top against 42.66, `w324/s-calendar-base`, the week of the 8th). Setting its text in a
CSS line box with Gecko's split moved nothing (the baseline lands on the same pixel row, 14.5 against 14.65 device px
down), so that was reverted. **Not fixed**: the 0.62 px wants FullCalendar's more-link placement read from its source.

**The clock, seen in passing.** The same branch draws `clock-date` 20 CSS px lower in Vitro than GeckoView at 498 px
(ink 100%), where run 46832386994 matched. None of this lane's changes touch the clock card, so it comes with the
near-closed lane's clock change or the merge; it's listed below and not fixed here.

### Result

- `CalendarCard`: the scroll rule above (`MonthGrid.scrollFor`), the wide header's height (`NarrowHeader.wideHeightCss`),
  the narrow header measured at the grid's width before it's read (`heightCssAt`), and a row's least height in Gecko's
  line. Host test `CalendarScrollTest` (native graphics, 1.5x): the titled month at 3.17, 3.17, 11.37 and 14.73 px (Vitro
  3.13, 3.46, 11.53, 14.90), the untitled one at 31.87 at 150 px and 0 wider.
- `SlotClip`: the card's own bounds and outline clips (`SlotClipTest`). `RunBox`: a one-line run's box cut to its line
  box as the web probe cuts it (`RunBoxTest`).
- On the emulator (`gw_devparity_api29`, every calendar and Markdown case, five runs over the day, and the clock and date
  cases in the last): `markdown-table` matches at all four widths in every run after the `SlotClip` fix (3 of 3), and so
  do the other Markdown cases. `s-calendar-title-living-room` draws its weeks where GeckoView's are at every width (the
  strips agree row for row; its ink, region and shape checks pass at 324, 498 and 672 in every run), and fails only on
  the "+1" link's weight at 150 (+12.2%, a gate of ±12.0%) and on single digits at the grid's clipped edge (a "7" at
  498, -27.7%; a "4" under the names at 672, -54.8%).
- `device-known.json`: the stale checks those runs pass by a clear margin go (`markdown-table`'s text characters, the
  titled month's ink, region and shape at 324, the transition cases' checks at 672). Nothing was added.
- Not fixed: the link's 0.62 px, the 150 px race (no rule can match every run), and the clock's 20 px (not this lane's).

## The calendar's grid on GeckoView's lines: the weekday row, the days, and text at a fractional x (#1308, 2026-12-02)

### Question

The last calendar lane left three things. HA's grid seemed to start a fraction of a device px above Vitro's (159.46
device px into the card at 324 px, against Vitro's whole 160), which left one row of day numbers off at w324 and three
at w672, and was thought to keep `s-calendar-title-living-room` failing at w498 and w672. The narrow "+1" at 150 px
read −10.8 to −11.4% on the weight gate (±12%), though its glyphs sat on HA's rows. And the title case at w150 and w324
depends on HA's scroll history, which isn't deterministic.

### How we got here: the grid's top

The 159.46 was a derived number: the first week's top (184.325, from the web probe's `calendars`) less the weekday
row as Vitro modeled it, 1 device px of border and 15.91 CSS px (23.865 device px). Reading the header's own texts
from the same dump (a script that prints each text's box on both sides, device px from the slot's top) gave the rest:

| w324 | HA's text box top | Its baseline (box + ceil ascent) | Vitro's box top | Vitro's baseline |
|---|---|---|---|---|
| "November 2026" (24 px, 34 above the baseline) | 25.225 | 59.225 → 59 | 24 | 58 |
| "Today" (14 px, 20) | 103.45 | 123.45 → 123 | 103 | 123 |
| "S", the weekday names (10 px bold, 14) | 163.15 | 177.15 → 177 | 162 | 176 |

The ink rows on both screenshots said the same: the title and the names a device row high in Vitro, every first-week
number a row low, the later weeks right at w324. Working down from the title with Gecko's units:

- The h1's margin is 0.67em of 24 px, 16.08 px, which Gecko keeps in app units (1/60 px): 965, 16.083 px, 24.125
  device px. Its 28.8 px line puts the baseline 34.1 device px under the line's top (34 + 9 rounded out, the 0.2 left
  split): 1 + 24.125 + 34.1 = 59.225, HA's to the thousandth. "Today" then starts the second row at 91.45, and the
  header ends at 1 + 60.967 + 37 + 8 CSS px: **159.95** device px, not 159.46. Vitro's view starts at 160.
- The rest of the 0.54 is the weekday row. HA's names sit at 177.15, 16.2 under the grid's border: 2 px of padding,
  then 13.18 on the 10.91 px line (14 + (16.365 − 18) / 2). The row is 2 + 10.91 + 2 px and its bottom line, which
  GeckoView draws one device px wide like every other 1 px line here: **15.577 CSS px** (23.365 device px), where
  Chromium's 1 px line made it 15.91. 159.95 + 1 + 23.365 = 184.315, HA's 184.325. Wide (w672): 18.28 + 0.667 =
  18.947 CSS px, 189.37 against HA's 189.375.
- At 150 px the title wraps and the buttons take two rows: 1 + (89.767 + 74 + 8) × 1.5 = 258.65, against HA's
  scroller top less the row, 283.02 − 23.365 − 1 = 258.655. Under a card title (16 px over a 28.8 px line, 44.8 px,
  nothing after it): 227.15, HA's.

So the fix wasn't the header's fraction alone (that's 0.05 px at w324) but the weekday row's line. Both are now
carried: the header's exact height (its unrounded lines and margins, `NarrowHeader.exactHeight`) less the whole px its
views take gives the grid a `shift`, and everything in the grid is placed from its exact top.

**The days have GeckoView's lines too.** HA's day cells at 150 px are 27.275 to 27.3 device px wide, 28.283 apart, in a
197 px row: (197 − 6) / 7 = 27.286, so the line between two days is one device px. Vitro's cells counted 1 CSS px a
line (26.71 device px each), and its columns drifted up to 0.5 device px from HA's. A bar's width still counts the
borders it crosses at 1 CSS px each (HA's three-day bar at 150 px is 81.9: 3 × 27.286 + 2 × 1.5 − 3), as FullCalendar's
`computeSpanWidth` adds them in script.

### How we got here: the "+1" at 150 px

The weight gate divides a text's ink by its ink's column span (`ParityGates.Profile.weight`: mass per column), so a
replay of the gate on single texts (`tools/vitro-parity/debug/text_weight.py`, the gate's own `inkProfile` in Python)
found the −11.0% at once: in the run before this lane, the last week's "+1" at 150 px had the same mass on both sides
(62.7 against 59.6) but its ink spanned 16 columns in Vitro and 15 in HA. A two-glyph run gains a whole column from a
fraction of a px.

Where the glyphs sit horizontally:

| | HA | Vitro, before |
|---|---|---|
| The "+1"'s text box x (device px) | 987.75, 902.9, 959.475, 846.325, 931.175 … (fractional) | 988, 903, 960, 847, 932 … (whole) |
| Ink centroid less the text's own x | 8.26 to 8.52 | 8.39 to 8.45 (less its whole x) |
| Centroid, Vitro less HA | | +0.00 to +0.81 at 150 px, −0.86 to +0.48 at 324 |

HA's centroid follows its fractional x to a tenth of a px: GeckoView draws text at fractional x (Skia's subpixel glyph
positions), where Android started Vitro's centered line on a whole px, and Vitro's columns were already off by the
lines above. Vitro's text already asks Skia for subpixel positions (`CSS_TEXT_FLAGS`), so the fix is to put the line
where HA's is: the "+N" links, day numbers and weekday names are laid out on whole px and translated by the rest
(`MonthGrid.textAt`), each centered in its day or at its link's start as HA's CSS puts it.

### How we got here: what the fixes turned up

The first device run with those fixes (at 530333f89) matched 68 of the 72 calendar cards. Two things came out of it:

- **A bar title cut a letter later.** `calendar-month-bars` at w324 showed "Boiler se" where HA shows "Boiler s". The
  new day width made the bar 61.575 device px, which Vitro rounded alone to 62 while its title kept the left padding's
  whole px (83 against HA's 83.55), so the "e" fell inside Vitro's clip. GeckoView snaps the bar's two edges (81.05 and
  142.625: 81 to 143) and draws its title at 83.55, so the bar is now its snapped edges and its title HA's x rounded
  once (84).
- **A scrolled-away week still in Vitro's dump.** At w672 under a card title HA's month scrolls 14.733 px and the first
  week goes under the names, where HA's probe doesn't count its numbers. Vitro cut them in `drawChild` with a canvas
  clip, which the screen shows but Vitro's dump (`SlotClip`, which reads the views' own clips) doesn't, so the text
  check paired HA's December "4" with Vitro's hidden November one: weight −51%. The weeks are now in a box of their
  own from the weekday row's line down, as HA's are in their scroller, and Android's clip cuts them.

The next run (at aa6276e78) matched 69 of 72, and the title case at w672 read −24.0% on a "3", on its ±24% gate. Its box
holds the "e" of "+2 more", which overflows the week of the 26th onto December 3rd's number. On HA's screenshot the
dimmed "3" crosses the "e" and darkens it; on Vitro's, the "e" is whole. HA paints the weeks in DOM order (each day's
number, events and link, week by week), so a week's number draws over a link from the week above; Vitro drew every
number first and every link last. The weeks now paint in HA's order.

### The fix

| What | Where | Test |
|---|---|---|
| The weekday row is 14.91 (18.28 wide) CSS px and GeckoView's one-device-px line, not Chromium's 15.91 (19.28) | `NARROW_HEADER_BOX`, `HEADER_BOX`, `MonthGrid.onMeasure` (`CalendarCard.kt`) | `CalendarGeckoGeometryTest.theFirstWeekStartsWhereHasDoes`: HA's first week at 184.325 (w324, w498), 189.375 (w672), its scrolling body at 283.02 (w150) and 251.515 under a card title |
| The header's exact height (its unrounded title lines, the h1's 965/60 px margins, Today's rows) reaches the grid as a `shift` from its whole-px view, and the grid is laid out from its exact top | `NarrowHeader.exactHeight`, `CalendarCardView.gridShift`, `MonthGrid.shift` | the same; `CalendarWeeksTest` measures the weeks from the grid's exact height |
| The title's and the card title's baselines where GeckoView snaps them | `lineBox(…, gecko = true)` on both titles, `NarrowHeader.onLayout` | `theHeadersBaselinesLandOnHasRows`: 59 and 102 (two lines at w150), 126 under a card title |
| The weekday names, day numbers and today's number placed by their snapped baselines | `MonthGrid.onLayout` (`moreLinkTop` on the names' 10.91 px line and today's 26 px one) | `theHeadersBaselinesLandOnHasRows` (names at 177 and 180), `theFirstWeeksNumbersSitOnHasRow` (209, and today's 278) |
| The days share the row with one-device-px lines | `MonthGrid.cellCss`, `cellLeft` | `aNarrowLinksTextIsCenteredInItsDayAtAFractionalX` |
| The "+N" links, day numbers and names drawn at HA's fractional x (laid out on whole px, translated by the rest, from the view's start) | `MonthGrid.textAt`, `textWidth` | the same: every "+1" centered at 14 + 28.286c + 13.643 device px at w150, to 0.01 |
| A bar's box between its two snapped edges, its title at HA's x rounded once | `MonthGrid.onMeasure` (bars) | `aBarsEdgesAndTitleSnapAsGeckoViewSnapsThem`: 278 to 339, the title at 280 |
| The weeks in a box of their own under the names, clipped by Android, as HA's scroller is | `MonthGrid.weeks`, `weeksTop` | `aWeekScrolledUnderTheNamesIsOutsideTheWeeksBox` |
| The weeks paint in HA's order: each week's numbers, bars, dots and links, then the next week | `MonthGrid` init | `aWeeksNumbersDrawOverTheLinksOfTheWeekAbove` |

A bug the first change brought in and the tests caught: the card title's `NoWrapLine` set its padding through `apply`
on a nullable property, which bound to the card's own `setPaddingRelative`.

### Result

Device runs on the emulator (verified 2026-12-02, `gw_devparity_api29`, every `calendar-*`, `s-calendar-*` and
`t-calendar-*` case, 18 cases and 72 cards each; the calendar's day and list views aren't drawn on the device). Before is
the previous lane's last run, on the calendar code this branch starts from (ac397a6ba), over the same 18 cases. After is this lane's third run, at d23c9ed20: 70 match, 2 open, none unsettled, and the gate passes.

| Case | Before | After |
|---|---|---|
| `s-calendar-*`, `calendar-month`, `t-calendar-*` w150 | match, "+1" weight −10.5 to −11.4% (±12%), four unsettled | match at all of them, the "+1" at most −8.4%; the worst text a single digit ("2" +15.7%, "30" +7.7%) on its ±24% |
| the same, w324 | match, worst weight −5.8 to −5.9% ("24", "26") | match, +5.8 to +6.0% ("13") |
| the same, w498 | match, −8.2 to −8.9% | match, −8.5 to −9.4% |
| the same, w672 | match on known `shape` entries: SSIM 0.573 to 0.578 against 0.50 (#1308, #1400–#1403) | match, SSIM 0.762 to 0.786; the known `shape` entries pruned |
| `calendar-month-bars` w324 | match | match (a regression in between: "Boiler se", above) |
| `s-calendar-title-living-room` w498 | open, weight −27.7% ("7") | **match** (weight −17.4% on a "3", ink 13.8% against 15%, which stays a known check) |
| `s-calendar-title-living-room` w672 | open, weight −55.2% ("4") | **match** (+4.2% on "+1 more", ink 14.0%) |
| `s-calendar-title-living-room` w150, w324 | open | open: HA's scroll there depends on when its card measured itself narrow ([the scroll that stops short](#how-we-got-here-the-scroll-that-stops-short)); Vitro's weeks are a scroll apart from HA's |

Every day number and "+N" box in `s-calendar-base`, at all four widths, now starts at HA's box top rounded (the
probe's rows), where three were a row off at w672 and one at w324, and the title and the weekday names sit on HA's
rows. The narrow "+1"'s weight replay, pair by pair, is −7.5 to +5.6% at w150.

`device.sh --compare-only --prune-known` on that run dropped 26 entries and two checks: the ten w150 `weight: pending`
entries (`calendar-month`, the six `add_event_*`, `s-calendar-base`, `show_add_event-false`, `title-empty`), the
eleven static w672 `shape` entries (#1308), the four `t-calendar-*` w672 `shape` entries (#1400–#1403), and the
`weight` check of `s-calendar-title-living-room` at w498 and w672, whose `ink` check (13.8 and 14.0% against 15%)
stays.

### What's left

- `s-calendar-title-living-room` at w150 and w324: HA's scroll history, not modeled.
- **A small, steady x offset in centered text** (**untested** cause). After the fix, the ink centroid of a text Vitro
  centers in its day (names, numbers, the narrow "+N") sits 0.24 to 0.32 device px left of HA's on average (sd 0.07 to
  0.23, over 208 texts), with no link to the fraction of HA's x (so the translation does draw at a fraction), and the
  wide "+N more", placed from its start, sits +0.10 (sd 0.17). Centering on HA's own width (18.625 for "+1", which
  Roboto's advances at 16.5 px also give) where Vitro centers on Android's line width is the first thing to check; the
  run's dumps give only whole-px widths on Vitro's side.

### How to reproduce

```sh
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*CalendarGeckoGeometryTest*' --tests '*CalendarWeeksTest*' \
  --tests '*CalendarMoreLinkTest*' --tests '*CalendarCardTest*'
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 'calendar-*,s-calendar-*,t-calendar-*'
python3 -I tools/vitro-parity/debug/text_weight.py <device.sh --out>/b001 s-calendar-base 150 '\+\d+' cols   # the gate's weight, pair by pair
python3 -I tools/vitro-parity/debug/text_weight.py <device.sh --out>/b001 s-calendar-base 324 '[A-Z]+|\d+'     # where each side's glyphs sit
```

## Open questions

- The calendar's centered text in Vitro sits about 0.3 device px left of HA's
  ([The calendar's grid on GeckoView's lines](#the-calendars-grid-on-geckoviews-lines-the-weekday-row-the-days-and-text-at-a-fractional-x-1308-2026-12-02)): Android's line width against Gecko's advances is the
  first suspect.
- Whether a panel ever drops its window's surface. The S1's buffer queue would have to stall for 500 ms. Its logcat
  would show the `dequeueBuffer`/`reserveNext` pair, and Vitro's log the recovery.
- The Bubble Card island sighting (#1199's run 46492000414, shard 0) fits the same state: a stale screen, an island
  that had grown, and dumps that agreed with each other. It wasn't reproduced (**untested**).

- More Info cases, cases with their own stylesheets and `route: frontend` cases aren't drawn on the device yet, so
  nothing judges how they look since the host stopped judging pixels (#1012's Mirror More Info centering, for one).
- The calendar card's desktop toolbar (870 px and up) is out of the widths' reach: a fifth width would need a
  section wider than Vitro lays out. Vitro draws HA's desktop calendar since #1860 (one-row toolbar, timed events
  with their time and title, FullCalendar's non-strict levels); only the host harness (`calendar-month-bars` on the S1
  and the tablet, 896 and 1032 px) and `CalendarDesktopMonthTest` (Robolectric, 896 px) check it (**read**).
- Text width and weight across card types: answered in [vitro-device-typesetting.md](vitro-device-typesetting.md).
- Why GeckoView on the API 29 emulator measures "R…" and "Bins go out tonight" 1-2 px wider than desktop Gecko
  with the same Roboto files ([Special rows](#special-rows-a-button-1-px-short-and-text-that-fits-by-a-pixel-2026-12-01)).
- Where FullCalendar puts the "+N more" link in its week: Vitro's is 0.62 px lower on the emulator, enough to fail the
  link's weight at 150, 324 and 498 px ([Inter at 15 px and the calendar's scroll](#inter-at-15-px-and-the-calendars-scroll-1341-1308-2026-12-02)).
- Why `clock-date` draws 20 px lower in Vitro after the near-closed and calendar lanes met (it matched in run 46832386994).
- Whether Vitro's alarm panel should draw its state chip past the card's edge, as HA does at 150 px: its neighbor's
  crop (`m-bubble-state-cover-closed-position`) holds the chip's end until it does.
- Whether the device run's web side should restyle each shadow root once after a transition's change, so GeckoView
  draws the to-do list's end state as Chromium and a fresh render do, and why the quirk shows on CI's emulator and not
  on this Mac's ([To-do lists, a layout card, a narrow grid and an alert](#to-do-lists-a-layout-card-a-narrow-grid-and-an-alert-after-a-change-2026-12-02)).

## The logbook's badges and times at 150 px, and two sensor graphs a px or two off (2026-12-02)

### Question

The batch's device run (46863748797, head fa0a800b7) listed 10 logbook cases at 150 px as regressions (shape SSIM 0.26,
against 0.17 in the run before the logbook lane was merged) and `sensor-graph-quiet` and `sensor-graph-no-state-class` at
672 px (ink 37.6% and 26.5%). Did another lane's change interact with the logbook lane's fix, and is the sensor's the
graph lanes'?

### How we got here

**Not an interaction.** The logbook card's code is the same in the batch as in the lane (`git diff c1b700acd fa0a800b7`
over `LogbookParts.kt` and the card is the lane's own); the batch's other changes (`GeckoWrapText`, `recut()`, the graph
lanes' `spillContent`) don't reach it. The lane's note said its fix was untested on a device, and it was: 0.17 became 0.26,
better, but under the 0.5 gate. The reporter calls a case a regression once its known entry has gone.

**What was left.** The strips of `w150/logbook` look the same; aligned on each card's own top (the harness crops each
side at its card) the rows' text, dividers and dots sit on the same pixels. The worst square (the gate's 16 CSS px SSIM,
text boxes excluded; a port of `ParityGates.worstSsim` found it at 0.30 against the report's 0.26) is the card's bottom
right: HA draws the top pixel row of the fourth row's time chip and chevron under the scroller's clip, Vitro none. The
rows themselves are a pixel off in a few places (**verified**, from the shards' pixels, card-relative):

| | HA | Vitro |
|---|---|---|
| Badge of rows 1-3 (glyph top) | 155, 240, 325 | 154, 239, 324 |
| Time of row 4 (glyph top) | 538 | 539 |
| Time of the first two rows at 324 | 105, 165 | 106, 166 |

**Gecko's rule.** `.primary` is a flex row with `align-items: center`, so the badge (30 px) and the chip (a 22 px line) sit
at `rowTop + (content - h) / 2` of the *unrounded* row top, and Gecko snaps them where they fall: a box to the nearest
device px, a text's baseline down. With the first header 91.2 px (24 and two lines of 33.6), the rows 101.8, 68.2 and
100.8: the badge of row 1 is round(91.2 + 35.4) = 127 from the list's top, Vitro's whole-px centering 126.4 -> 126; the
chip of row 4 has its baseline at floor(486.8 + 22.6 + 17.5) = 526, where Vitro's (67 - 21) / 2 centering under the row's rounded top put it a px lower.
The formula reproduces every measured badge and time at 150 (8 values) and 324 (4 values). **Verified** against the
shards' pixels, 2026-12-02.

**The titled card.** `s-logbook-title-living-room` (0.94, passing) had every row a px high: its two title lines are 43.2
px each in Gecko and 43 in Vitro, so the list starts 0.4 px lower than the px it sits on, and every rounding starts from
there (the web's badge boxes at 244, 329 and 414, Vitro's at 243, 328 and 413).

**A feedback in the day header.** `LogbookDate.fractionalHeight` read `totalPaddingBottom`, which for a taller view adds
the room under its text: the px the list rounded the header up to came back as padding, and every row under it moved a
px. It reads `paddingBottom` now.

### The fix

`LogbookInlineLine.placeAt` puts the badge and the time at those positions (the list tells each row its exact top after it
lays out); `LogbookList` starts its running total at `originOffset`, the card's title lines' remainder
(`CardHeaderRow.titleLinesRemainder`), read at layout because the header is measured more than once a pass. Tests:
`LogbookCardTest` (`aRowsBadgeAndTimeSitWhereGeckoSnapsThemNotWhereTheRoundedRowCentersThem`,
`aTwoLineTitlesUnroundedLinesPushTheListsRowsDownTheTenthsTheyLeftOut`). **Untested on the device.**

### The sensor graphs

Not the graph lanes'. `w672/sensor-graph-quiet` is the open #1408's case (28.8% in its first run, 29.0% in the run before
this one). Vitro's footer is the same at the run before this one and at this head (read with a Robolectric probe: a 180 px
card at 672 px has its 201 px footer from -22 to 179, the same at ba931998b and fa0a800b7). The line is a pure translation
between the two sides (**verified**: the web's line is 1 px higher at 498, 2 px at 672, 0 at 324 and 150; it was 1 px at
498 and 672 in the run before): HA's footer sits 1 or 2 px higher, growing with its height, and the run before it was 1.
`hui-graph-base` takes its svg's viewBox height from its own `clientHeight` each time its coordinates change
(`_measureSize`), and the svg is as tall as its width times that ratio, so the footer's top, pinned to the card's bottom,
follows how many times the page measured it. That would be the web page's state, which a fixed Vitro can't follow; the only web-side change between the two runs is
the parity extension's early Roboto faces (6fbc2c08a), which would change when the page measures. **Read** from HA's
bundle (`hui-graph-base`, frontend 20261125.1) and the shards' pixels, **not reproduced**: it needs a web page run. Left as #1408's.

## The sensor graph's footer: HA never measures it again, and a slow page keeps a stale size (#1408, 2026-12-02)

### Question

`w672/sensor-graph-quiet` and `w672/sensor-graph-no-state-class` fail on ink (37.6% and 26.5%) in the batch's device
run (46863748797), and the web's line sits 0, 0, 1 and 2 device px above Vitro's at 150, 324, 498 and 672 px. The
section above says that is HA measuring the footer a different number of times, which a fixed Vitro can't follow. What
state does HA end in once it has settled, is it deterministic, and who is off, Vitro or the capture?

### How we got here

**HA's code, read** (frontend 20261125.1: `hui-sensor-card` is `hui-entity-card` with a graph footer,
`hui-graph-header-footer` and `hui-graph-base`). Two things in the section above were off. `hui-graph-base` has **no
ResizeObserver**, in this build or in 2026.11's (the two bundles hold the same class). And its size isn't read whenever the
page measures: it is read in `_setCoordinates`, which runs when its `coordinates` change (the loading line, the history
arriving, and `_redrawGraph` each minute), and nowhere else:

```js
_measureSize() { const t = this.clientWidth || 500; return { width: t, height: this.clientHeight || t / 5 }; }
_setCoordinates(t) { this._size = this._measureSize(); … }   // render: viewBox="0 0 ${width} ${height}", preserveAspectRatio="none"
```

`:host { width: 100%; height: 100%; display: flex }` holds an svg with `width="100%" height="100%"`, so the base is as tall as
its svg, and the svg is as wide as the footer and as tall as its viewBox's ratio makes it. `hui-graph-header-footer` computes
the line's points in `clientWidth` x `clientWidth / 5`. In a sections grid `.with-fixed-footer` pins the footer to the bottom
of the card (`position: absolute; bottom: 0; left: 0; right: 0`), so its top is the padding box's bottom less the svg's
height, and **every row of the line follows the viewBox of the last measure**.

**What a fresh mount ends at.** The first measure finds an empty base (`clientHeight` 0): a viewBox `w x w/5`, so an svg a fifth
as tall as it is wide. The second, when the history arrives, reads the svg that drew: its `clientHeight`, rounded to a whole CSS
px. That gives `round(w) x round(w/5)`, and it is a fixed point, which is the catch: measuring again returns
`round(w * h / w) = h`, so *any* whole px of height a measure once took is kept for good. Nothing in HA brings a footer back to
the fresh mount's height, so the settled state isn't one the page converges to; it is the one a fresh mount reaches.

**Measured, in real Gecko** (**verified**, 2026-12-02). The device run needs an emulator, which this lane didn't have, and desktop
Firefox 161 is the same Gecko. `tools/vitro-parity/graph-footer-probe.mjs` serves the harness's fake HA with the corpus case as the
device run's sections view (`batchView`, the grid theme, one section of the span asked for, density 1.5) and reads HA's real page:

| Card (CSS px) | footer width | viewBox | svg height | svg top (device px, card border box) |
|---|---|---|---|---|
| 150 | 148.667 | 149 x 30 | 29.933 | 134.1 |
| 324 | 322.667 | 323 x 65 | 64.933 | 81.6 |
| 497.8 | 496.467 | 496 x 99 | 99.100 | 30.35 |
| 672 | 670.667 | 671 x 134 | 133.933 | -21.9 |

The same at the first poll after the page loaded and 35 s later, for all three sensor-graph cases. A three-column section is 497.8
px wide in Gecko, not 498 (its 36 sub-columns add up to it), and the device run's card, 747 device px wide, is that rounded. The
footer's width is the card's less two device px of border (Gecko rounds a 1 CSS px border down to 1 device px at 1.5x). Gecko
draws the svg (it has masks, so it paints into a surface snapped to a device px) at its top *rounded*: -21.9 is -22, 81.6 is 82,
30.35 is 30.

**Against the shards** (**verified**, shard 2 of run 46863748797; `tools/vitro-parity/shard-line-rows.py` takes, per column, the
centroid of the accent-colored pixels on each side of the strip, card-relative, and prints the web's minus Vitro's):

| Card | web (GeckoView, the run) minus Vitro, device px | desktop Gecko minus Vitro | rows of the quiet case's flat stretch: web / Vitro / desktop |
|---|---|---|---|
| 150 | 0.00 | 0.00 | 155-157 / 155-157 / 155-157 |
| 324 | 0.00 | 0.00 | 130-131 / 130-131 / 130-131 |
| 498 | -0.99 | 0.00 | 103-105 / 104-106 / 104-106 |
| 672 | -2.00 | 0.00 | 77-78 / 79-80 / 79-80 |

The three cases (`sensor-graph-quiet`, `sensor-graph-no-state-class`, `sensor-graph`) come out the same, every column's shift
within 0.02 px of those, and the fit of one side's rows to the other's has a slope of 1.000 (a translation, not a scale).
**Vitro is at HA's settled rows at every width**: its footer is 45, 97, 149 and 201 device px tall from 134, 82, 30 and -22,
which is where Gecko's rounding puts HA's (134.1, 81.6, 30.35, -21.9). The run's web side isn't settled: its footer is 1 px
taller at 498 and 2 at 672.

**Why it isn't settled.** A viewBox of height 135 at width 671 gives a footer 134.93 tall and a line 1.00 px above the settled
one (**verified**: set on the real page in desktop Gecko, 2026-12-02: `_size = {671, 135}` moved every column of the line by
-1.00 px, and measuring it again put it back). The run saw -1 at 498 and 672 before and -2 at 672 now, so its viewBox heights
differed from run to run. What made them differ **isn't reproduced**: a desktop page that loads in under a second measures the
fresh mount's way every time, with the same sequence at every poll. It takes a measure at a moment when the base was taller than
a fifth of its final width (a section wider for a moment, or a base already drawn), the kind of thing a slow emulator does and a
fast desktop doesn't. Commit 6fbc2c08a (HA's Roboto faces at document start) changes when the card's text settles, which is one
way to move that moment; it was not tested.

**Ruled out.** Vitro's footer (the same at the batch's head and the run before, and equal to desktop Gecko's). A ResizeObserver
(there is none). HA's animation (the line glides between its coordinates over `--ha-animation-duration-slow` and ends on the
same points; the shift is a pure translation). Fonts alone: the footer's size doesn't depend on any text.

### The fix

HA's settled state is the fresh mount's, and it is deterministic given the card's width. The maintainer decided (2026-12-02) that
Vitro matches HA's settled layout, and it already does at all four widths, so **nothing changes in Vitro**. The harness was
drawing the web side in whatever viewBox its page happened to measure, so the fix is there. `graphSettle`
(`tools/vitro-parity/lib/devicepage.mjs`) runs in the device probe before the page is read, as `masonrySettle` does for the
masonry view. For each `hui-graph-base` that isn't loading or hidden and whose viewBox isn't `round(w) x round(w/5)`, it measures
the footer again from the start with HA's own code: the svg hidden (an empty base, `clientHeight` 0), `_setCoordinates`, the svg
shown and drawn, `_setCoordinates` again, and the glide ended on the same points. It never recomputes a coordinate. It does
nothing on a capture's probe (`freeze`), which only reads. It counts the footers it measured again and the ones not drawn yet
in `graphsPending`, which the screen waits on like its other flags (`DeviceParityRun`'s `flags`), and the probe's result carries
`graphs` (each footer's width and its viewBox before and after). There is no "wait for the last resize" to add: nothing
resizes, and waiting doesn't bring a footer back.

**Real HA, real Gecko** (**verified**, 2026-12-02, desktop Firefox 161): with a stale viewBox (671 x 135) a `freeze` probe left
the footer alone (134.93 tall, the line 1 px high); the settle probe measured it again to 671 x 134 (133.93), the line back on
the rows of the page as it loaded (0.00 px apart); the next probe did nothing.

### Tests

- `tools/vitro-parity/test/graphsettle.e2e.test.mjs` (Chromium, `GW_VITRO_DEVICEPAGE_E2E=1`; ran on Chrome here): a stand-in
  `hui-graph-base` with HA's `_measureSize` and render in a card with a pinned footer. A fresh mount is left alone; a stale
  viewBox (136 at 670) is left by a `freeze` probe and measured again by the settle probe to 134, with the points as they were
  and the svg shown, then nothing more; a footer still loading or hidden isn't touched, and the loading one counts as pending.
- `GraphFooterRowsTest` (`:engine-vitro`, host): the sensor card in a 120 px sections cell at 1.5x and the four widths. Its
  footer's height and top against HA's settled rule (the viewBox rule above and Gecko's rounding), pinned as numbers as well: 45,
  97, 149 and 201 px from 134, 82, 30 and -22. And a flat line's centre against the same rule (`top + 0.1 * footer width * dp`)
  within 0.6 px at all four widths, so a change to Vitro's footer height, the card's border or the path's rows fails there.

### What is not confirmed

- That `graphSettle` brings the emulator's web side to Vitro's rows. It brings real HA in desktop Gecko there from a stale
  viewBox, and the run's state (a footer 1-2 px taller than the fresh mount's) is the same kind of state, but the device run was
  not repeated: **untested on the device run**. Its next web dump says (`graphs`: `was`, `now`).
- What put the run's footers in that state (above): a theory that fits the numbers, not shown.
- The 498 px case rests on the section being 497.8 px wide, read in desktop Gecko; the strip's 747 px card is that rounded, and a
  498.0 px card is 747 too. At exactly 498.0 the settled top would be 30.6, which rounds to 31, a px under Vitro's 30. The run's
  `graphs` record has the footer's width to check it.

## Batch 6's blank screen, and a text box cut too short (run 46908809976, 2026-12-02)

### Question

Batch 6's CI run (`edu/vitro-batch-6` at 904c12ca5, run 46908809976) had 103 card widths in `regression` where
`exp/vitro`'s green run (46891349949) had none. 54 of them read "ink 100.0%; shape SSIM 0.00", as if one side drew
nothing, and about 40 more were text weight and width failures on cards that read no clock. Batch 6's held-clock lane
holds `Date` on every screen, and an earlier lane had warned that HA's code isn't written for a `Date` that never moves.
Is that what blanked the cards?

### How we got here

The first suspect was the held clock: weather forecasts, statistics over a period, sensor graphs and relative times all
read the time, and a frozen `Date.now()` stalls any code that waits on `Date.now() - start`. So the questions were which
side is blank, and whether it's the whole screen or only the time-reading cards. Both runs' artifacts (all 11 shards
the failing run uploaded, and the green run's) answered it.

**Which side, which screen.** The blank side is the web (GeckoView) side, at every width. The 54 failures are the cards
of one screen, `b086` of shard 2 (14 cases, 4 widths: 54 of its 56 card widths failed). That screen also holds
`shortcut`, `shortcut-area` and `section-card`, which read no clock, and they are blank too. The whole `web.png` of that
screen is 1620×8100 of pure black with one white box in the middle: "System UI isn't responding" (Close app / Wait). It is
51 KB, where the same screen's capture in the green run is 644 KB. No other screen of any shard shows it.

**What HA drew meanwhile.** `web.json` of the same screen, taken before the screenshot, has HA's page complete: the same
720 texts in the same order as the green run's (`Sunny`, `15.3`, `Kitchen Energy`, `96.6`, `kWh`), the same slots to the
pixel, nothing pending (`iconsPending`, `chartsPending`, `formatsPending`, `undefinedElements` all 0), and `ready`,
`loaded` and `stable` true. So the held `Date` didn't stop the weather, statistics or graph cards from drawing: the DOM
drew them, and the screenshot is what was black. Vitro's side of the same screen drew normally. Time-reading cards on
the other shards drew under the same held clock and matched: the 99 cards that were `unsettled` in the green run and are
`match` now are what the hold was for.

**Where the dialog came from.** Shard 2's logcat has the only `ANR in com.android.systemui` of the run's 11 logs:
`Reason: Broadcast of Intent { act=android.intent.action.BOOT_COMPLETED ... }`, systemui at 68% kernel CPU, and a
`CPU usage from 63081ms` window that starts at the boot's unlock (the framework had been restarted once by
`prepareEmulator` for the app heap). A persistent process in an ANR gets its dialog from Android, and an emulator
with nobody to press "Wait" leaves it there. The green run's shard 2 booted the same way (the same `DeadSystemException`
of the restart) without the ANR. The emulator's clock is pinned to 10:08 every 20 s, so every logcat line reads 10:08:00
to 10:08:19 and the lines can't be put in order: **when the dialog went up is not known**, only that it is in the b086
capture and that the log has the ANR.

**Why the run didn't redraw it.** `DeviceParityRun` has a blank guard (a capture of one flat fill is taken again for
10 s, and `device.mjs` draws the screen once more), but it asked for the whole screenshot to be flat. A dialog box in
the middle made the capture not flat, so the guard said nothing and the report judged a black screenshot.

**The weight and width failures.** 29 calendar widths (`s-calendar-*`, `t-calendar-*`, `calendar-month`: "+1" at 150
and 324 px, "+1 more" at 498 px), 9 `picture-entity` widths ("Accent" +9.1%), `m-mushroom-chip-row` ("Away" +25%) and the
two `s-row-entity-*` widths don't read the clock. Their screenshots are the same pixels as the green run's (`b046`, the
calendar screen: no pixel differs by more than 30 levels on either side), and Vitro's dump is the same text for text. The
web dump is not: every "+1" is 12 px tall where it was 14, "Accent" 16 where it was 19.33, "Away" 10.8 where it was
13.33, about the same center. That is batch 6's probe cutting a text's box to its line box (`outBox` in
`lib/devicepage.mjs`, written for the clock's digits): it cut when `line-height` was at most 0.9 of the characters'
rect. Gecko's rect on the emulator is `ceil(ascent) + ceil(descent)`, 1.2 em for Roboto, so every `line-height: 1` text
qualified (a 16 px line over a 19.33 px rect is 0.83), though the rule was meant for a line well under the font's size.
Across the 122 screens that are the same in both runs, 659 texts at 16 px, 577 at 12 px, 397 at 14 px, 355 at 10.8 px
and 391 at 11 px lost a few tenths of their box that way, against about 400 that really are a line under the font's
size (the clock digits at 0.8). Vitro's dump doesn't cut those, so each side's ink was weighed in a box of another
height, and the gates (weight ±6%, ±12% to ±24% for a run of three glyphs or fewer) moved over identical pixels.

**The calendar.** It is that same cause, not the batch's calendar changes. `CalendarCard.kt`'s only change is a day
width that can't go negative (`cellCss`), which doesn't touch a 150 px or wider grid, and the calendar reads today,
which the emulator's own clock was already pinned to: the held `Date` gives the page the same 10:08 it had. The
calendar's pixels are unchanged.

### Fix

- `lib/devicepage.mjs` (`outBox`): the line box cuts the box only when `line-height` is at most 0.9 of the font's SIZE
  (and, as before, of the characters' rect). The clock digits at 0.8 still read their line box; `line-height: 1`, 1.2
  and normal keep the characters' rect, as before the cut existed.
- `lib/emulator.mjs` (`prepareEmulator`): `settings put global hide_error_dialogs 1`, after the framework restart and
  before `wm size` and `wm density`. As I remember AOSP (Android 10's ActivityTaskManagerService), the setting is read
  into "show dialogs" whenever the configuration changes, which those two commands do: with it set Android draws no ANR
  or crash dialog and kills the process instead of waiting for a click. **Read from memory, untested.**
- `DeviceParityRun.kt` (`blankOf`): a capture is blank when its corner is the black or white a page is opened with and
  **each card's own area** is one flat fill of that color, not the whole screenshot. A dialog box over a black capture
  is a blank capture: it is taken again for 10 s and, still blank, the screen is drawn once more.

The held clock is unchanged: nothing in the data says it stalls the page, and the 99 unsettled cards it settled stay
settled. A `Date.now()` that advances from the held instant was weighed and rejected: it would put the capture back at
the mercy of which second each side draws in, which is what the hold removed (a media position, the clock's digits).

### What it rules out and what's left

- **The held `Date` is not what blanked the screen.** HA's DOM for those cards was complete in the failing run, and the
  cards that read no clock were as blank as those that do. This is read from one run's artifacts: a re-run of shard 2
  without the ANR is the confirmation, and it needs a device run.
- That `hide_error_dialogs` keeps the dialog off on API 29 is not shown. If it doesn't, `blankOf` now makes the screen
  draw twice, and a dialog that outlives both draws still blanks it, reported as "the web capture stayed blank".
- Not explained, not touched: `x-sections-island-plain-light` at w498 (Vitro's island drew neither of its two lock
  icons while the page's icon requests are the same count as in the green run, ink 96.9%: an island not yet drawn at
  capture, or a timing flake), `view/button-name-wrap` (ink 94%) and `s-history-graph-hours_to_show-6` at w672 (a
  one-pixel stub at the left of the web's line). `clock`, `clock-weather-card`, `history-graph-two` and
  `s-bubble-button_type-custom` at w150 were `open` or `unsettled` in the green run and are judged now, so they need
  `device-known.json` entries from a device run (`--update-known`). `t-layout-removed-to-added` is the batch's own clip
  change.

### Tests

- `devicepage.e2e.test.mjs` ("a text whose line-height is well under its font's height reads its line box"): a
  `line-height: 1` text over a face with a 1.2 em content area (`ascent-override` and `descent-override`, whatever the
  host's font is) keeps the characters' 20 px, where the old rule gave 16 (**verified** 2026-12-02: the test fails on the
  old rule with "keeps the 20 px (16)" and passes on the new one); a 0.85 line is cut to 13.6 px; the clock digits at
  0.8 and the 1.2 and 1 lines are as before. Needs `GW_VITRO_DEVICEPAGE_E2E=1` and a Chrome.
- `emulator.test.mjs`: `hide_error_dialogs` is set after the framework restart and before `wm size` and `wm density`.
- `DeviceParityRun.blankOf` runs only on a device: no test, and not compiled here.

## The last two cases of #1405 and #1343: dots that kerned, and a tile's fill over an island's text (2026-12-02)

### Question

Run 46891349949 (exp/vitro `9c2a30787`, twelve shards, green) left one case each open for two issues:
`w150/s-date-date_size-large` (#1405), *borderline* at width −3.1% against ±3%, and `w150/x-layout-card-tile-plain-dark`
(#1343), weight −30.2% of "Patio Heater" and width −12.5% of "On". Batch 6 carries the near-close lane's "…" shaped apart
in `GeckoWrapText`. Does that change the date case, and why does the dark layout-card tile differ when its light and
glass twins match?

### How we got here

Shard 0 holds the date case (batch b048, section 103) and shard 2 the dark tile (b110, section 42); the light and glass
twins are in shards 8 and 10 (b008, b010). Each batch has both sides' dumps and screenshots, so the cases were read
the same way as before (`tools/vitro-parity/debug/device-dump-read.py slot`, then crops of the two PNGs at 3x).

**The date card.** Both sides break the lines the same way now ("Thur… Nov… 12"), so the gate's −3.1% is the width of
the ink inside the run's box, and the box is Vitro's 162 device px against the web's 111.05 CSS px = 166.6. The crops
say where the 4.6 px come from: on both cut lines GeckoView's three dots start 5 px right of Vitro's (about 153 against
148 px from the card's left on line 1, 135 against 130 on line 2, read off the 3x crops), the letters themselves in the same places. Roboto kerns "r" and "v"
against a following dot, and Minikin shapes the kept text and Android's "…" as one run, where Gecko's marker is a run of
its own after the last letter's advance (the same cause as `m-glance-switch`'s "P…" in "Text widths that weren't the
font"). The host's Roboto gives the same numbers (**verified** on the host, native graphics, 40 CSS px at 1.5x):
`measureText("Thur…")` is 162.0 (the dump's Vitro box, to the pixel) and "Thur" plus "…" is 168.0; the card's own layout,
with the marker run, ends the line at 166.55 (the web's 166.6) and starts the dots at 124.2.
The marker run is what batch 6 added to `GeckoWrapText` (`GeckoWrap.kt:337`); exp/vitro, where this run was taken,
didn't have it. So the date case is expected to match on the next run, with no change to the code here, but the host
test that pinned only that the span exists now pins where the dots end (`CoreCardParityTest`).
**Untested on a device**: the emulator's own Minikin has to give the same advance for the marker as the host's does.

**The dark tile.** Neither the text color, the dark card's background nor an island's opaque backdrop *as such*: the
cases are the same card at the same width, and the three themes only differ in what their batch puts next to it.

| Case at 150 px | Slot x of the layout-card (CSS px) | What lies under the second tile's spill |
|---|---|---|
| `x-layout-card-tile-plain-dark` | 378 | slot 552: `x-sections-island-cardmod-dark`, an island whose card is `background: none` |
| `x-layout-card-tile-plain-light` | 552 | slot 726: `x-sections-tile-cardmod-light`, a native tile |
| `x-layout-card-tile-plain-glass` | 552 | slot 726: `x-sections-tile-cardmod-glass`, a native tile |

The dark case's neighbor is the lock island (the corpus lays its cases out in batches, and a case's column depends on
the batch it falls in, so the same card lands in another place in b110 than in b008 and b010). Native neighbors are painted in HA's order, so
light and glass match. The island is the case of "Spills over islands": HA draws the tile's fill, its ink, and then the
island's page (its card transparent) over both, and Vitro draws the page, and the replay of the tile over the page.
The crops show the result: HA's strip has the lock's green icon disc and "Front Door / Locked" over the tile's "Patio
Heater / On", Vitro's shows the tile alone, its opaque fill hiding the whole island. **Verified** by the ink inside the
"Patio Heater" box (the sum of each pixel's distance from the box's background, grey 28 on both sides): 201,277 on
the web, 138,856 in Vitro, a ratio of 0.69, the report's weight −30.2%. The extra 45% on the web side is the lock's text, which
the web draws over "Patio Heater" and Vitro has covered. "On" is cut across by "Locked" in the same way (width −12.5%).

### The change

`HaCardDrawable.draw` leaves its fill out while `IslandSpill.replaying`, and draws its border: a replayed card puts
its content and its border over the island's page, and the page's own ink stays visible where the fill was. What it
trades: the fill's place shows the island's backdrop (what lies under the island's card) instead of the tile's fill,
and where the two texts overlap the tile's ink lies over the island's, not under it. The fills are the page's
`#111111` and the card's `#1c1c1c` in the dark theme, 0.06 apart in the region gate's scale (limit 0.10) and under
pixelmatch's threshold (squared 0.004 against 0.01), so the gates shouldn't see the fill; the border's lines they do see,
which is why it stays. A gradient card, and a fill with no border, draws nothing while replayed.

Only the cases whose island lets a spill through replay anything (an opaque card replays nothing), and those are the
six that still fail at 150 px for this reason (`x-layout-card-tile-plain-dark`, `x-layout-card-island-plain-glass`,
`x-sections-island-cardmod-{dark,glass,light}` and `x-sections-island-plain-glass`), so no case that matches now draws
differently. Their known entries stay in `device-known.json`: nothing here was run on a device, and a check that passes
is dropped by a run's own `--prune-known`.

### What a device would confirm

- That the island's ink and the tile's now both show, and the four cases' gates pass: the weight of "Patio Heater" and
  the width of "On" for `x-layout-card-tile-plain-dark`, ink, shape and region for the island cases. The fill's
  absence is argued from the gates' thresholds and the strips' colors, not measured on Vitro's pixels.
- That the overlap where tile and lock icons (translucent discs: yellow, green) lie over each other, drawn in the
  other order, stays under the ink gate.
- That the Glass island (the tile at 0.955) and a tile with a strongly colored `card_mod` fill under an island
  (its color is lost now) don't turn a case that matches into one that doesn't; none of the run's cases has the latter.

### Tests (host)

- `CoreCardParityTest.aCutDateLinesDotsStartWhereTheLettersEndNotKernedAgainstTheLastOne`: at 150 px, each cut line's dots
  start at the letters' advance, the line ends 3 px or more past the kerned whole, and "Thur…" is the web's 166.6 px.
- `IslandSpillTest.aReplayedCardPaintsItsContentAndBorderButNotItsFillSoTheIslandsInkStaysVisible`: a tile with an
  `HaCardDrawable` fill and border, spilled onto a transparent island: its fill isn't over the page (blue), its
  content and its border are.

## Batch 6's three regressions: the held clock met a chart's window, and two lanes disagreed about the screen's edge (2026-12-02)

### Question

Run 46891349949 (`exp/vitro`, green) matched three cases that batch 6 (PR #1419) fails: `w498/x-sections-island-plain-light`
and `-cardmod-light` (ink about 96%, SSIM 0.00), `w150/t-layout-removed-to-added` (text-chars 2) and
`w672/s-history-graph-hours_to_show-6` (shape SSIM 0.30, was 0.66). Which side changed in each, and why?

### How we got here

The artifacts of shards 0, 1 and 5 of the green run, of 46908809976 (shard 0) and of 46917921912 were downloaded into a
fresh folder and read as data: each case's strip, `report.json` entry, both dumps and the screen's logcat. Two of the three
causes then reproduced without an emulator, in desktop Firefox 160 (the panels' engine) with HA's pinned frontend and the
fake HA, through the BiDi harness `graph-footer-probe.mjs` is built on.

#### `t-layout-removed-to-added` at 150: two lanes, one screen edge

The strip is the same pixel for pixel in both runs. Only the web dump's text moved. Slot 35, the last column's tile
(`x` 963.7 CSS px, 139.5 wide), reads `visible: "Bedroom Strip Accent"` in the green run and `"Bedroom Strip Acc"` in
batch 6, with Vitro's dump reading it whole in both. The two lanes that met in batch 6 had opposite beliefs about the same
edge:

- `a2513b0ee` (list transitions) made the probe's first clip the viewport (`window.innerWidth`), believing "Vitro's dump
  stops at the window".
- `b0a055430` (layout-card tiles off the canvas, already in the green run) made Vitro's dump read a text up to its card and
  no further (`SlotClip`: "the window's edge isn't a clip there") and left the probe unclipped, so the web read whole.

After the merge the probe clipped and Vitro's dump didn't: the web read less than Vitro (**verified**, the two dumps above).
Both screenshots cut the name at the screen's edge, so the pixels never disagreed.

#### `s-history-graph-hours_to_show-6` at 672: the held clock put a chart's step on its edge

The web's strip differs from the green run's by 141 pixels over the threshold, all at the left edge of the plot: a vertical
segment from the 1013 line up to 1014 at the axis' minimum, in both series, which the green run's web and Vitro don't have.
Held-clock (`holdClock`) is batch 6's, and `graphSettle` only touches `hui-graph-base` footers, not ECharts, so the held clock
was the suspect.

It reproduces in Firefox (**verified** 2026-12-02): the case at span 4, HA's frontend, `prefers-reduced-motion` on as on the
emulator (`animator_duration_scale 0`), a `Date` held at the fake's instant against one running from it. The held page draws
the same stub as CI's strip (three crops side by side were compared); the running one draws none. Reading the chart's
option shows why:

| | held clock | running clock |
|---|---|---|
| x-axis `min` | 04:08:00.000 | 04:08:00.534 |
| first points of "Living room" | `[04:00:00, 1013.5]`, `[04:08:00.000, 1014]` | `[04:00:00, 1013.5]`, `[04:08:00.498, 1014]` |

(Times are the chart's, as its x-axis shows them; the offsets are what matters.) HA's chart puts a point before the window
(1013.5) and steps to the first state at the window's start, which is the history request's `start_time`, `now - 6 h`
read when the card subscribes. The axis' `min` is `now - 6 h` read again when the chart draws. On a live clock the request
is a few ms before the axis, so that step sits just left of the plot and ECharts clips it. On a clock that stands still both
reads are the same millisecond, and the step stands on the plot's edge and is drawn. It is HA's, drawn only because time
never moved; Vitro, which has no point before the window, draws none.

Also found: with the held clock and *normal* motion the whole chart stays empty. zrender, ECharts' animation clock, reads
`(new Date).getTime()` (`P()` in the pinned frontend's `frontend_latest/19141…js`), so its 500 ms entry animation never
advances under a held `Date`. On the emulator `prefers-reduced-motion` turns that animation off (`animation:
!this._reducedMotion`), which is why CI's chart was complete. A chart whose animation is on would be empty under the
hold; none of the corpus's seems to be on the device.

#### `x-sections-island-plain-light` at 498 (and `-cardmod-light`): not explained

What the artifacts say:

- Both batch 6 runs draw the island, its circle, its texts and its button, with **neither lock icon** (the header's and
  the button's). The wide direct Mushroom lock islands are slots 2 and 3 of `b120` (8 islands, light theme); the same card
  at 225 px (slots 6, 7), inside a layout card (slots 0, 1, 4, 5), and all of the 12-island screens `b060` and `b072` are
  pixel-identical to the green run (0 differing pixels in both runs). So it is specific to this screen, not to islands in
  batch 6 in general.
- The missing icons are not drawn in any colour: the card region has no `(76,175,80)` or `(20,20,20)` pixel left; its circle
  colour has 603 more pixels than green's and the button's grey 472 more, the area the icons covered. Either the icons are
  absent, or they are drawn in their background's colour.
- Run 1 lost one island (slot 3), run 2 two (slots 2 and 3); the pages said they were done each time (`card`, `settled`,
  `iconsPending` 0), and the island server was asked for the same number of icons.
- Island pages were slower in batch 6: "all pages done at" 251 ms in the green run against 997 ms and 2743 ms, and 293 ms
  against 5172 ms on a 12-island screen. Whether that is the cause or the load is not known.

Ruled out by reading (**read**): Mushroom 5.3.0 has no `@media` rule in its card CSS, only in an editor's (`max-width:
450px`), and no `matchMedia`; so `ISLAND_VIEWPORT_JS` has nothing of the card's to rewrite, and its `viewport` message on
connect (`currentViewport()`) equals the size baked into the page, so `__vitroViewportResize` returns at once. `IslandSpill`
and `cacheCardAsLayer` for an island (it stays off a layer) are unchanged; the only change in `WebIslandCardView` is the
viewport. The island's own JavaScript reads `Date` for a relative time and a theme event only, nothing for icons. A held
`Date` and the island `freeze` loop were tried on HA's own page in Firefox with the same light theme at span 3: its lock
icons draw (506 green pixels both ways), which says nothing about the island page.

Not done: no change of behaviour for this case. The island's DOM at capture is the thing not in the artifacts, and a guess at
the cause would be a guess. What this lane adds is to record it: each island page's report now lists its first eight
`ha-svg-icon`s with whether they have a path, their size, display, visibility, opacity, colour and fill, and `device.mjs`
writes the last report of every island of a screen to `islands.json` beside `batch.json`. A re-run of shard 0 says whether
the icons are absent or the colour of their background (`tools/vitro-parity/device.sh --cases 'x-sections-island-*-light'`).

### The fixes

| Case | Which side changed | Fix | Test |
|---|---|---|---|
| `t-layout-removed-to-added` (150) | Probe: the viewport clip from `a2513b0ee` against `SlotClip` from `b0a055430` | `devicepage.mjs`: no screen in the probe's clips again, a text is read up to its card, as Vitro's dump does | `devicepage.e2e.test.mjs`: a name past the viewport's right edge reads whole (it read "Bedroom Strip" with the clip, **verified**) |
| `s-history-graph-hours_to_show-6` (672) | Web: the held clock (batch 6) made two reads of "now" the same millisecond | `parity-extension/content.js` (`holdClock`): each read is 1 ms after the one before, to 999 ms past the instant | `parity-extension.test.mjs`: three tests (reads differ, the second never changes over 5000 reads, a window start read twice differs), failing on the old clock (**verified**) |
| `x-sections-island-{plain,cardmod}-light` (498) | Not found | A record of the island's icons (`islands.json`), no change of behaviour | |

### What is unconfirmed

- That the `holdClock` change closes the history graph on the emulator: it is **verified** in desktop Firefox with the
  case's frontend (the stub appears with the held clock and not with a clock that moves, and the 1 ms-per-read clock draws
  none), not on GeckoView in the device run. A page reads the clock about 80 times by the chart's draw there, far below 999,
  so the clock doesn't saturate before the chart reads its window twice.
- That removing the probe's viewport clip closes `t-layout-removed-to-added`: the dump says both sides read the name whole
  then (Vitro already did), and the unit test shows the probe doing so; the device run is the judge.
- The island case, all of it.

### How to reproduce

```sh
# The history graph's stub, in desktop Firefox (tools/vitro-parity/clock-probe.mjs, built on graph-footer-probe.mjs):
REDUCED=1 node tools/vitro-parity/clock-probe.mjs s-history-graph-hours_to_show-6 --span 4 --clock held    # the stub
REDUCED=1 node tools/vitro-parity/clock-probe.mjs s-history-graph-hours_to_show-6 --span 4 --clock mono    # none: 1 ms per read
node --test tools/vitro-parity/test/parity-extension.test.mjs
GW_VITRO_DEVICEPAGE_E2E=1 node --test tools/vitro-parity/test/devicepage.e2e.test.mjs
```

## Batch 6's wide island locks without icons: the island pages' held clock waited behind their card scripts (2026-12-02)

### Question

`w498/x-sections-island-plain-light` and `-cardmod-light` were green on `exp/vitro` (run 46891349949) and fail on batch 6
(runs 46908809976, 46917921912). The section above narrowed it down to the two wide, direct Mushroom lock islands of
`b120`, which draw their circle, texts and button with **neither lock icon**, while the pages say they're done
(`iconsPending` 0). What changed for them?

### How we got here

Only the island side changed: the web strip and dump match the green run. Batch 6 changed three things in an island page.
`ISLAND_VIEWPORT_JS` is in the page itself, and the parity extension adds two more on the device run: `holdClock`, a
synchronous `GET /api/vitro-parity/held` at the page's start, and the per-frame `freeze` loop. The leads were the light
theme (a colour or theme race), the held clock and the cancelled animations, and the slowdown (all pages done at 251 ms
on green, 2743 ms on batch 6).

**The theme lead doesn't hold.** `b120` is the light screen, but it is also the last screen of shard 0, and the dark and
glass cases sit on other screens of other shards. The same card at 225 px and inside a layout card, on the same screen in
the same theme, draws its icons. So "light only" says where the cases landed. It says nothing about colour.

**The slowdown is the held clock's request.** The island server numbers each request as it arrives, so its log orders
them. On `b120` (logcat of shard 0, read as data):

| | green (46891349949) | batch 6 (46917921912) |
|---|---|---|
| island pages | 6 at 00.62 | 8 at 00.32–01.35 |
| card scripts (`hacsfiles`) | 104 at 00.93–03.43 | 96 at 02.56–05.31, then 8 more at 05.42–06.58 |
| held clock (`/api/`) | none | 8 at 05.35–05.40, **request ids 711–718, after all 96 scripts (615–710)** |
| bridges (`/__vitro/ws/`) | 03.59–03.95 | 06.75–08.95 |
| lock icons | 03.84 | 07.57 |

(Seconds past 10:08 on the emulator's clock, **verified** from the artifacts.) Each island page's first line was the
extension's synchronous request. Gecko had already preloaded every card script the pages name, and the request for the
instant reached the island server only after all of them, about 100 (**verified**, the ids). Why it queued there is
**read**, not measured: Gecko keeps a few connections per server (6 by default), and all island pages share one server. Every island page sat at
its first line until the answer came back. Its bridge connected 2.4 s later than on green, and on the 12-island screens
"all pages done" went from 293 and 245 ms to 5172 and 9997 ms.

**The DOM is right, and the island page draws in Gecko.** The page Vitro serves for the card (`IslandPageDumpTest`, light
theme, `grid` 120) was run in headless desktop Firefox 161 over WebDriver BiDi, with a fake island server and bridge (the
theme, grid, viewport, `conn` and snapshot messages Vitro sends on connect) and the extension's island scripts injected
before the page's first script. It drew both lock icons in all four combinations (no extension, the held clock alone with
a 2.5 s answer, the `freeze` loop alone, both). The page reported the same as the device run: both `ha-svg-icon`s with a
path, 24 and 21 px, `opacity` 1, `fill` (76,175,80) and (20,20,20) (**verified** 2026-12-02). So a single page's DOM and style
aren't what loses the icons. The device's screenshot shows a frame of the island drawn before its icons arrived: the
circle and button are there, and the icon areas hold their background. That points at a frame the island's surface
never presented after the late load, with eight GeckoView pages loading at once on CI's emulator. This could not be run
here (no emulator on this machine), so the last step is **untested**.

### The fix

The island page no longer asks for the instant. Vitro holds its own clock for the run already (`VitroClock`, which
`DeviceParityRun` freezes at the screen's instant before the view is built), and an island is Vitro's page:

- `WebIslandCardView.heldClockScript` writes `vitroHoldClock(window, <VitroClock.now()>)` as the page's first script while
  `VitroClock` is frozen. It reads like the extension's clock: 1 ms per read, up to 999 ms past the instant. While the
  clock runs (always, in an app) it writes nothing.
- The parity extension's `holdClock` runs on HA's page only. An island page makes no request before its first script.

The island pages then load in the order they did on `exp/vitro` (scripts, bridge, icons), with the held clock the screen
needs.

Ruled out along the way (**read** unless marked): the viewport script has nothing of Mushroom's to rewrite (the section
above). Mushroom 5.3.0's lock card sets no animation on its icon in any state (the `pulse` class is the alarm panel
card's), so the `freeze` loop cancels nothing on it. Its only transitions are `color 280ms` on the slotted icon and the
shape's `background-color`, which the loop finishes to their end values. The held `Date` reaches no icon code: the
island's `ha-icon` fetches by name, and Mushroom 5.3.0 has no `Date.now()`. The island server's icon count is the same
as on green (one `lock`, one `lock-open`, from Gecko's cache after that). The spill replay over an island
(`IslandSpill`) draws only where the card lets the view through, which the plain card's opaque `ha-card` doesn't.

### Tests

| Test | What it checks | Before the fix |
|---|---|---|
| `parity-extension.test.mjs`: "an island page … asks for no instant" | the extension makes no request on an island page, injects no held clock there, and still injects the `freeze` loop | fails (it asked `/<cap>/api/vitro-parity/held` synchronously) |
| `IslandHeldClockTest` (Robolectric) | with `VitroClock` frozen, the page's first script holds the clock at its instant, before the viewport and the card's script, and nothing in the page asks for it; with the clock running, no script | doesn't compile (no `heldClockScript`) |
| `IslandHeldClockTest.thePageReadsTheInstantAsHasPageDoes` (node) | `Date`, `Date.now()`, `Date()` read the instant, 1 ms per read up to 999 ms; dates with arguments, `parse`, `UTC` and subclasses are real; a missing or bad instant leaves `Date` alone | doesn't compile |

### What is unconfirmed

- That the icons come back. The fix restores the green run's order of loading, which is what changed. That the late load
  is what left the icons unpainted is inferred, since the page's DOM is right and desktop Gecko draws it. The device
  run is the judge: `tools/vitro-parity/device.sh --cases 'x-sections-island-*-light'`, then the island report in
  `b120/islands.json` from the section above.
- The `freeze` loop still walks every island page's tree on every frame. It wasn't the slowdown (the request order above
  accounts for it), but it costs a little CPU on a slow emulator.

### How to reproduce

The Firefox probe is a scratch script, not kept in the repo: the island page from `IslandPageDumpTest` (a case's
`"dark": false` needs a one-line local change there), served by a small Node server with a bridge socket, loaded in
`firefox -headless --remote-debugging-port` with the extension's `holdClock` and `freeze` sources as a BiDi preload
script. The request order is in every shard's `logcat-*.txt` (`island: [id] GET …`).

## Batch 6's tile timer: a held clock that moves reads past the instant on both sides (2026-12-02)

### Question
PR #1419's run on 6335496c3 failed `tile-timer` at all four widths on text alone: HA showed "12:33" and Vitro "12:34". The fixture's timer finishes at the held instant + 12 min 34 s. The case matched on exp/vitro's green run 46891349949.

### How we got here
- The batch's history-graph fix makes HA's held `Date` move 1 ms per read, up to 999 ms past the instant. Without it, a chart's window start and its axis minimum were the same millisecond.
- By the time HA's timer reads the clock, it stands a few ms past the instant. `timerTimeRemaining` gives 753.99 s, and `secondsToDuration` floors it to 12:33.
- Vitro's clock stood exactly at the instant, giving 754 s, or 12:34. On a live clock both sides would read a few ms past any whole second, and both would show 12:33.
- **Verified:** from the shard's report (`not in Vitro: "12:33"`, `extra in Vitro: "12:34"`, ink 0 %, SSIM 1.00). **Read:** HA's `timerTimeRemaining` and `secondsToDuration`.

### The fix
`DeviceParityRun` freezes `VitroClock` 1 ms past the screen's instant (`HELD_PAST_MS`). Both sides then read just after the instant, and a time HA floors at a whole second from it floors the same way in Vitro. Island pages start their held clock at `VitroClock.now()`, so they also start 1 ms past the instant. No time that a card prints at minute or second precision moves.

### What is unconfirmed
The next device run is the first check. A fixture that rounds, rather than floors, at a whole second from the instant would still agree, because both sides stay within the same millisecond window.

## Batch 6's island icons, again: the island pages' animation loop kept them painting every frame (2026-12-02)

### Question
After the island clock fix (6335496c3), `w498/x-sections-island-cardmod-light` and `w150/x-sections-island-plain-light` still failed, with 97 % ink and both lock icons missing from Vitro's islands. Run 46932897871, shard 0.

### How we got here
- **The page had its icons.** `b120/islands.json` from that shard lists both `ha-svg-icon`s in every lock island with a path, 24 × 24 and 21 × 21 boxes, visible, opacity 1, and HA's colors (`rgb(76, 175, 80)`, `rgb(20, 20, 20)`). So the page drew them and the screen didn't show them yet.
- **Islands drew far behind their pages.** The logcat's `islands:` lines for the same shard:

  | Screen | Pages done | Islands drawn |
  |---|---|---|
  | 12 islands | 3000 ms | 8328 ms |
  | 12 islands | 3221 ms | 2 never drawn, captured on the empty-page rule |
  | `b120` | 1062 ms | 1062 ms |

  On green run 46891349949, pages were done and drawn together at about 250 ms.
- **The batch's change:** `holdStill` for island pages (`edu/vitro-held-clock`) injects a `requestAnimationFrame` loop into every island page. It walks the page and its shadow roots and cancels endless animations before every frame. A page that asks for a frame on every frame keeps Gecko's refresh driver and compositor running for that page. On CI's software-drawn emulator, a screen of up to twelve island pages then competed for every frame.
- **Why the capture missed it:** the device run waits for each island's page to be done and its crop to be the same on two screenshots in a row. An island whose last paint hasn't been composited yet is the same on both.
- **Confidence:** the page state and the timings are **verified** from the shard's artifacts. That the frame loop is what slowed the compositing is **read** and inferred: it's the only per-frame work batch 6 added to island pages, and the run is the check.

### The fix
`parity-extension/content.js` stills an island page's animations on a 100 ms timer instead of on animation frames. A timer asks for no frame, so a page with nothing moving paints nothing. The steps are the same: walk the shadow roots, cancel endless animations, finish the rest.
- `parity-extension.test.mjs` checks that the injected script requests no animation frame, sets one 100 ms timer, and cancels or finishes as before. It fails on the old loop.

### What is unconfirmed
- The next device run is the check.
- An animation a card starts again can move for up to 100 ms before it's stilled. The two-screenshot wait covers that.

## The text families on batch 6: what still holds #1109, #1110, #1121, #1128 and #1173 (2026-12-02)

### Question

Five cross-card text issues stay open: #1109 (slightly bolder or lighter), #1110 (clearly wider or narrower), #1121 (far
bolder or lighter), #1128 (slightly wider or narrower) and #1173 (far wider or narrower). The reporter closes one only when
every case it recorded draws as a match in a complete device run, a case it recorded at `s1/<case>` counting at every
width. Which cases hold each one on batch 6 (PR #1419), and which of them is a text cause no other lane owns?

### How we got here

The plan was to start from the reporter's own verdict rather than from `device-known.json`: the issues' recorded cases (the
state blocks in their bodies and comments) are what a closing run must see match, and `device-known.json` names only the
checks still listed. The dry run (`report_issues.py <run dir>`) gives a verdict only for an issue no family of the run links
to, so a short script read `Issue.recorded_cases()` from the open issues and `device_run()`'s statuses for two runs, both
downloaded into a fresh folder and read as data:

- exp/vitro's last green push run, [46891349949](https://github.com/GlassworksHQ/glassworks/actions/runs/46891349949)
  (`9c2a30787`);
- batch 6's own full run, [46917921912](https://github.com/GlassworksHQ/glassworks/actions/runs/46917921912) (`1e915199b`,
  every shard, four of them red on regressions the next batch-6 commits answer).

| Issue | Not a match on exp/vitro (46891349949) | Not a match on batch 6 (46917921912) |
|---|---|---|
| #1109 | 27 Bubble cases unsettled at w150, `w672/sensor-graph-quiet` (ink) | none |
| #1110 | `s-alarm-panel-name-reading-lamp`, `t-alarm-panel-available-to-unavailable` (w150), `w150/t-grid-available-to-unavailable` (borderline) | none |
| #1121 | the two above, `alarm-panel-armed-away` and its `m-` twin (cut), `heading-badges-options` at w324, and four below | `w150/entities-timestamp`, `locale-de-entities`, `m-entities-alarm`, `x-layout-card-tile-plain-dark` |
| #1128 | `entities` at every width (shape), `w150/heading-badges` and `w498/t-mushroom-alarm-control-panel-removed-to-added` (unsettled), `w150/weather-current` | `entities` at every width (shape SSIM 0.43 to 0.44) |
| #1173 | `w150/markdown-table`, `heading-badges-options` at w150 and w324 | `w150/markdown-table` |

Batch 6's lanes (the alarm panel, the frozen clocks, the unsettled cards, the near-closed and text-width passes) closed
everything in #1109 and #1110 and most of the rest. Seven cases are left, and only one of them is a text cause outside
another lane's cards:

| Case | What the dumps and crops show | Cause | Whose |
|---|---|---|---|
| `w150/markdown-table` | Both screenshots cut the row at "21." and "3." at the card's edge (crops identical, ink 0.0%). The web dump reads "21." and "3."; Vitro's reads "21.4°", "3.4°" and a "47%" laid out at 1,611 device px, past the card's right edge at 1,575 | Vitro's dump. `MarkdownCardView.syncSideClip` cuts a table that spills sideways with `clipBounds` (HA's `ha-card { overflow-y: auto }`, which makes `overflow-x` auto), which `getGlobalVisibleRect` honors. `SlotClip` replaced that walk on 2026-12-02 (`b0a055430`, so a text past the window's edge reads whole) and copied `getChildVisibleRect` without its `mClipBounds` step | fixed here |
| `w150/entities-timestamp`, `locale-de-entities`, `m-entities-alarm` (#1121) | Boxes and cuts agree; the state that wraps to two lines ("3 days", "Armed away", "Nicht verfügbar") is 39.7 CSS px tall on the web and 33.3 in Vitro. The crops show HA's second line about 22 px under the first and Vitro's about 16 | `EntityRowView` sets a wrapped state's lines closer than HA's line height | the entities lane (#1305) |
| `entities`, every width (#1128) | shape only | not a text cause | the entities lane |
| `w150/x-layout-card-tile-plain-dark` (#1121) | "Patio Heater" and "On" at the same place on both sides (619.6 CSS px, 930 device px); in HA the next section's transparent island draws "Front Door / Locked" over the spilled tile, in Vitro the tile covers it | paint order of a spill over an island | the islands lane (`edu/vitro-last-1343-1405`: "a replayed card leaves its fill off so an island's own text shows over a spill") |

### The fix

`SlotClip.visibleRect` now intersects each group's `clipBounds`, the card's own included, after its bounds and padding, as
`ViewGroup.getChildVisibleRect` does. Only `MarkdownCardView` sets `clipBounds` in the engine, so no other card's reading
changes. With it, the dump keeps a character whose middle is inside the card's 225 device px: "2", "1" and "." of "21.4°"
(the "." ends at 1,578, its middle at 1,575), "3." of "3.4°", and no "47%", which is what the web reads.

### What it rules out and what's left

- **Read**, not run on a device: no emulator ran for this pass. The host tests use the real `MarkdownCardView` and the
  framework's own `getChildVisibleRect` under Robolectric, and the same `SlotClip` runs in the device dump.
- The ligature, kerning and line-box causes in the sections above don't turn up in the seven cases.
- `device-known.json` keeps every entry: only an emulator run's `--prune-known` may drop one. Batch 6's run matched the
  #1109 and #1110 checks it still lists (`t-picture-elements-*`, `layout-card-horizontal`, `-vertical`, `m-glance-switch`,
  `locale-fr-clock`), so they are the next prune's.
- When the entities lane and the islands lane land, #1109 and #1110 can close on batch 6's next full run, #1173 with this
  fix, and #1121 and #1128 with those two lanes.

### Tests

- `SlotClipTest`: a card's own `clipBounds` cut what it draws, `clipBounds` below the card cut and can hide a text, and
  AOSP's `getChildVisibleRect` (the framework's code under Robolectric) cuts at `clipBounds` as the walk does. All three
  fail without the fix (the walk reads 0 to 200 px for 0 to 100).
- `MarkdownEngineTest.theDeviceRunReadsTheTableAsTheCardsSideClipCutsIt`: the corpus's own `markdown-table` card (its
  card_mod, `text_only`, its templates as the fake renders them) at 150 px in a section that lets cards spill: every cell
  is read up to the card's edge and no further. Without the fix "47%" reads to 181 px of a 150 px card.

```sh
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*SlotClipTest' --tests '*MarkdownEngineTest'   # 51 pass (2026-12-02)
```

## The entities card's rows at their unrounded heights (#1305, 2026-12-02)

### Question

The first entities lane fixed the flex rows at 150 px but ran no emulator. On the batch (ef9a53e52, which holds that lane),
which of #1305's cases still differ, and why?

### Before

A local device run of every `entities*`, `s-entities-*`, `m-entities-*`, `locale-*-entities` and `s-row-*` case (121 cases,
83 drawn: the device doesn't run the generated cases it lists as not run) at the batch head, on `gw_devparity_api29`, gave
312 card-widths matching, 10 open and 10 borderline, the same cases and the same numbers as the batch's CI run
(46863748797), so the CI shards' dumps could be read for the causes:

| Case | 150 | 324 | 498 | 672 |
|---|---|---|---|---|
| `entities` | SSIM 0.43 | borderline 0.45 | borderline 0.44 | borderline 0.45 |
| `entities-secondary-info` | SSIM 0.44 | borderline 0.43 | SSIM 0.44 | borderline 0.43 |
| `entities-special-rows` | SSIM 0.49 | borderline 0.49 | borderline 0.44 | borderline 0.49 |
| `entities-number` | SSIM 0.06, "Bo"/"B", weight +188% | match | match | match |
| `entities-timestamp` | weight -52.8% ("3 days") | match | match | match |
| `locale-de-entities` | weight -40.9% | match | borderline 0.46 | match |
| `locale-fr-entities` | match | match | borderline 0.46 | match |
| `m-entities-alarm` | weight -32.1% ("Armed away") | match | match | match |
| `s-row-text-icon-mdi-lamp` | match | "Bins go out tonig…" / whole | match | match |
| `entities-nested-conditional` | "Hal" / "Hall" | match | match | match |

### How we got here

**The rows drift.** The SSIM cases fail at every width, so not a flex row at 150. The dumps' text tops, card-relative in
device px (`tools/vitro-parity/debug/device-dump-read.py slot`), put Vitro's rows 0.2 px high at the top of `entities` and
a whole px high after its divider; `entities-secondary-info` drifts 0.2 px a row to 1.6 px by its seventh row; and
`entities-special-rows` 0.25 px a row to 1.7 at its buttons. Every one of those is a height Vitro rounds and Gecko doesn't.
The dumps hold no row boxes, so a probe of HA's page reads them (`tools/vitro-parity/debug/entities-rows.mjs`, Chromium's
layout of the same CSS): the header is 20 + 28.8 + 16 = 64.8 px, a divider row 1 px, a row with a secondary line 44.78,
the button, call-service, text and weblink rows 40.30, and `#states` is a flex column with an 8 px gap. Gecko's own
heights come from the web text's pitch on the device: 79.2 device px between two-line rows (44.8 CSS px with the gap
taken off), 72.25 between the icon rows in Roboto (40.17) and 72.58 in the glass theme's Inter (40.39). Each of those is
a whole number of Gecko's app units (1/60 px), not a whole device px. **Verified** (the dumps of 46863748797 and of the
local before-run).

**Why an icon row is 40.17.** The rows whose start is an `ha-icon` (`padding: 8px` round a 24 px `ha-svg-icon`,
`vertical-align: middle`) are as tall as the icon's line box: the strut of the row's font on HA's 1.6 line height
(33.6 device px), and the icon centered half the x-height above the baseline. Gecko rounds a font's ascent and descent out
to whole device px (`CssLineBoxSpan.geckoAbove`, as `MarkdownRenderer` already had it), not the x-height. In Roboto 14 px
at 1.5 the strut reaches 23.8 px above the baseline and the icon 12.45 below: 36.25, so 60.25 with the padding; in Inter,
36.58 and 60.58. Both are the measured rows to the hundredth. Chromium's 40.30 is its own rounding of the same model.
**Verified** against both cases' pitch.

**Why the text in a row is a px off.** With the rows in place (the first after-run below), the glyphs' ink
(`tools/vitro-parity/debug/text_ink.py`, which reads each text's first and last pixel row on both sides, since the two
engines' text boxes come from different font metrics) still had a row's text a px high where its exact top's fraction
crossed a half. Gecko centers the text's 33.6 px line in the row's unrounded height and snaps the baseline to the nearest
device px: `round(top + (H − 33.6) / 2 + above)`, 37.125 px into a Roboto icon row and 37.79 into an Inter one. That rule
gives every web row's ink in both cases. **Verified**.

**A wrapped state's weight.** `entities-timestamp`, `locale-de-entities` and `m-entities-alarm` failed only on the text
weight of a state that wraps at 150 px. The strips match. `EntityRowView` draws such a state a line every 22.4 CSS px
(`RowText.drawLines`), but the parity dump read its lines' baselines from the layout, a line every Android line height: a
two-line box of 50 px where the web's is 59.6, which cut half the second line out of the box the weight is judged in. The
dump now adds each line's shift (`DrawnText.lineShift`). **Verified** on the device (the three cases match).

**A number's field.** At 150 px the web's `number.boiler_offset` field is 90 px wide in a 45 px `.box`, running out over
the name and the icon to the left. `hui-number-entity-row` sets no width on its `ha-input`, so the flex item keeps its
content's width, and `.box`'s `justify-content: flex-end` pushes the overflow out of its start edge.
`hui-input-number-entity-row` sets `ha-input { width: 100% }`, so that field shrinks with its box (the first lane's
model, still right for it). The name under the field keeps what a 45 px box leaves it ("Bo", "Se"). **Read** from both
rows' styles (frontend 20261125.1) and **verified** on the strips.

**Two text cuts.** `s-row-text-icon-mdi-lamp` at 324: both engines give the text 176 device px; Android's advances fit
"Bins go out tonight" with a px to spare and Gecko's don't, so its `div`s are `GeckoCutText` now. In the glass theme at
150 px that alone kept "Ga…" where Gecko keeps "G…": LinearLayout gave the two halves 45 and 46 px where Gecko's are 45.5
each, so the row now tells each its exact share (`exactBox`).

**"Hall" and "Hal".** Both engines clip the name at 143 device px. Gecko's "Hal" is 31.5 px wide where Android's is 31.0, so
the fourth letter's middle lands at 143.0 in Gecko, on the edge the probe doesn't count, and 142.5 in Vitro. That's the
text-advances family (#1070, [vitro-gecko-text-advances.md](vitro-gecko-text-advances.md)), not layout. **Read** from the
dumps. (Corrected in ["A name cut bare at its box"](#a-name-cut-bare-at-its-box-the-letter-on-the-edge-1305-2026-12-02):
Android's "Hal" is 31.51, and the dump's half px of slack kept the letter.)

### The fix

- `FractionalColumn` (`cards/FractionalColumn.kt`): the logbook's list, generalized. Each child with an exact height is
  given the difference between the running total rounded now and one child before, and is told its exact top
  (`placeAt`). The entities card's column is one: the titled header (64.8 px), a divider (1 px), a two-line row
  (`TwoLineLabels.exactHeight`, 44.8), an icon row (`SpecialRows.IconRowLayout`, 16 px and `haIconLinePx`), a wrapped
  state (`EntityRowView`, its lines at 22.4), and a conditional row as its row.
- `IconRowLayout.placeAt`: the text, the button box and the icon where Gecko snaps them from the row's exact top.
- `NumberBox.keepsField`: a `number` row's field keeps its width and starts before its box; the row and the control's
  holder no longer clip to their own bounds, only at the row's end.
- The text row's `div`s are `GeckoCutText`, at their exact share.
- `EntityRowView.DrawnText.lineShift`, read by `VitroDump`.
- The list measures its rows again when its width changes (`FractionalColumn.onMeasure`, `forceMeasure`). `View.measure`
  answers a width spec it has cached without measuring the row's value, so a card back at 150 after 324 laid its logbook
  rows out by 324's line counts. **Verified** by a test that fails without it (`[0, 58, 118, 178, 235]` against
  `[0, 91, 193, 294, 419]`).

Tests: `EntitiesColumnTest` (the row tops of `entities`, `entities-secondary-info` and `entities-special-rows`, the icon
line box in Roboto and Inter, the text baselines, an untitled card's padding, the number field, the text row's cuts and
exact shares, a wrapped state's line shift) and `LogbookCardTest.aWidthTheListWasMeasuredAtBeforeMeasuresItsRowsAgainNotFromTheMeasureCache`.

**A mistake on the way.** The second after-run moved every untitled card's single special row 24 px up: the column's
running total started at its own top, not under its 16 px padding, so `placeAt` put the row's contents where a titled
card's would be. The titled cases hid it. `anUntitledCardsRowsArePlacedUnderTheColumnsTopPadding` pins it.

### Result

The same 121 cases on the same emulator at this lane's head, with the regression set beside them (every `tile*`, `glance*`,
`button*`, `logbook*` and `s-logbook-*` case): of the entities family's 332 card-widths, 326 match (312 before), 4 are
open and 2 borderline (10 and 10 before). **Verified**, 2026-12-02.

| Case | 150 | 324 | 498 | 672 |
|---|---|---|---|---|
| `entities`, `entities-special-rows`, `entities-number`, `entities-timestamp`, `locale-de-entities`, `locale-fr-entities`, `m-entities-alarm`, `s-row-text-icon-mdi-lamp` | match | match | match | match |
| `entities-secondary-info` | SSIM 0.48 | borderline 0.48 | SSIM 0.45 | borderline 0.48 |
| `entities-special-rows-theme-primary` | match | match | SSIM 0.45 (match before) | match |
| `entities-nested-conditional` | "Hal" / "Hall" | match | match | match |

The regression set: 212 of 217 card-widths match; `tile-state-content-weather` at 150 ("Partly cloudy" cut) and
`tile-timer` (unsettled: its clock moves) are as they are in the batch's CI run. `device.sh --prune-known` on this run took
the entities, `s-entities-*`, `s-row-*` and logbook checks it passes by a clear margin out of `device-known.json`; the two
glance ones it also found stale stay (no change here reaches the glance card).

### What's left

- **`entities-secondary-info`.** The rows now stand where Gecko's do (their names' ink is the web's to the px in every
  row but one), but the secondary lines still differ by a px in three rows of seven, and two texts at the rows' end (`Run`,
  `12.4 °C`) are a px high. Their web ink lands 37.0 to 38.4 px
  under rows whose exact tops are 79.2 px apart, and no one snapped offset gives that (37.0 at a top's fraction .0 and
  38.4 at .6 need offsets that don't overlap), so this isn't the rows. **Read** from the after-run's pixels; not pursued.
- **`entities-special-rows-theme-primary` at 498.** It matched before, its rows 2 to 4 px high all together, which the
  shape gate's shift tolerance absorbs. Now its rows are in place and three things are a px high: the `Run` and `Go` labels
  inside their pills, the conditional entity row's name, and the chips. All three are texts Vitro centers itself in Inter,
  whose line Android makes taller than Gecko. Giving `EntityRowView` the icon rows' baseline rule fixed its name but broke
  `EntityRowViewTest`'s pixel equivalence between the flat row and the view row in five cases (other scripts, whose
  fallback fonts `geckoAbove`'s face table doesn't know), so it was taken back: both row paths would have to change
  together. The card is in `device-known.json` (its weight at 498), so the run lists it, not fails.
- **"Hall"**: the dump's reading at a whole-px edge, not the advances (["A name cut bare at its box"](#a-name-cut-bare-at-its-box-the-letter-on-the-edge-1305-2026-12-02)).

### How to reproduce

```sh
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*EntitiesColumnTest*' --tests '*LogbookCardTest*' --tests '*EntityRowViewTest*'
node tools/vitro-parity/debug/entities-rows.mjs engines/engine-vitro/src/test/parity/corpus/entities-special-rows.json --widths 324
python3 -I tools/vitro-parity/debug/text_ink.py <device.sh --out> entities-special-rows 498      # glyph rows, both sides
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 'entities*,s-entities-*,m-entities-*,locale-*-entities,s-row-*'
```

## The last few cases of five issues: the thermostat's thermometer and dot, and the clock at 150 px (2026-12-02)

### Question

Five open issues were down to one or two cases each on `exp/vitro`'s last green device run (46891349949):
`history-graph-two` (#1306), `tile-state-content-weather` (#1309), `markdown-table` (#1341), `s-clock-border-true`,
`s-clock-clock_size-large` and `s-clock-clock_size-medium` (#1347), and `thermostat` and `m-thermostat-climate-off`
(#1314). Which of them does batch 6 already close, and what holds the rest?

### What batch 6 already covers

Batch 6's own device run (46917921912, at 1e915199b) has every one of these cases. Read from its shard reports
(**verified**, the artifacts):

| Case | exp/vitro (46891349949) | batch 6 (46917921912) | Here |
|---|---|---|---|
| `history-graph-two` | w498 open: shape SSIM 0.31 | matches at all four widths (SSIM 0.65 to 0.82) | dropped: batch 6 |
| `tile-state-content-weather` | w150 open: text-cut, text-missing | matches at all four widths | dropped: batch 6's "·" read as one cut run |
| `s-clock-clock_size-large` | w150 open: region, text | matches at all four widths | dropped: batch 6's spill and digits |
| `s-clock-border-true` | w150 open: ink 100% | w150 open: ink 17.5% | fixed below |
| `s-clock-clock_size-medium` | w150 open: ink 100%, width | w150 open: ink 27.7% | fixed below |
| `thermostat` | w324, w672 open: ink 16.2% | w150, w324, w672 open: ink 15.1 to 16.4% | fixed below (w324, w672) |
| `m-thermostat-climate-off` | w324, w672 open: ink 15.3% | w150, w324, w672 open: ink 15.1 to 15.6% | fixed below (w324, w672) |
| `markdown-table` | w150 open: text-chars, text-extra | w150 open: the same | left open, see below |

### How we got here: the thermostat

Every thermostat case in a heating or cooling mode passed (ink 0.2 to 1.5%). Only the two that are off failed, at
15 to 16%, just past the 15% gate. Off, the dial has little ink: no colored arc, only the track, the text, the
thermometer beside the current temperature and the current temperature's dot on the ring. The diff's worst square
sat on the thermometer at every width.

The strips were read pixel by pixel (the ink centroid of each blob in the line, the card's top-left corner as the
origin; the scripts were scratch, below). HA's thermometer and Vitro's, w324, in device px:

| | HA (GeckoView) | Vitro |
|---|---|---|
| the icon's ink centroid | (199.99, 344.34) | (199.50, 343.65) |
| the text after it ("17.5", "°C"), across | 244.86, 286.95 | +0.16, +0.22 |
| the dot on the ring | (73.37, 326.03) | (73.22, 325.20) |

The same pattern held at w498, w672 and w150, and in `s-thermostat-base` (where it passes, drowned by the arc's ink).
HA's icon centroid has the same fraction at every width (.49 across, .84 down): **GeckoView draws the icon's
`<svg>` on whole device px**. Vitro's fraction moves with the layout.

**Across: the line is narrower in GeckoView.** HA's dump gives the line exactly: "17.5 °C" is 52.98 CSS px wide and starts
at 871.55 in a card centered on 888, so the line (icon, space, text) is 73.07 px and starts at 851.47: the icon's left is
188.2 device px into the card, drawn at 188. The space is 4.08 px (Roboto's 3.96 and the info's `letter-spacing: 0.1px`).
Vitro centered the line with Android's `measureText`, and a throwaway Robolectric probe of the dial's paint
(`sans-serif-medium`, 24 px, the same letter spacing) answered 7.0 for " " and 80.0 for "17.5 °C", where GeckoView has
6.09 and 79.47. Those are the numbers Vitro's pixels imply on the device too (its icon at 187.5, its text start 0.2 px
right of HA's), so Robolectric reproduces the device here. The line came out 1.4 px wider, its icon 0.7 px left. With
GeckoView's widths (`GeckoTextCut.advances`, which the cut and wrap code already use), the icon starts at 188.2 and
GeckoView's rounding puts it at 188: HA's 212.2 → 212, 473.2 → 473 and 342.55 → 343 (w324, w672, w498 in strip px), and
w150's 88.5 → 89 (**verified** against the strips; the rounding rule is inferred from these four).

**Down: `vertical-align: middle` and `bottom: 5%` as GeckoView takes them.** HA's markup is
`<p class="label secondary"><ha-svg-icon></ha-svg-icon> 17.5 °C</p>` (frontend 20261125.1,
`ha-state-control-climate-temperature`), with `.label ha-svg-icon { bottom: 5% }` and `ha-svg-icon`'s own
`position: relative; vertical-align: middle`. Vitro put the icon on the middle of the line box, raised 5% of the
icon. Two things differ in GeckoView:

- `middle` sets the icon's middle half the parent's x-height above the baseline, and GeckoView rounds that x-height to
  a device px (`nsFontMetrics::XHeight`, as it rounds the ascent and descent up). Roboto's is 1082 of 2048: 12.68 px at
  24 px, taken as 13 (**read**).
- `bottom: 5%` on a relatively positioned box is 5% of its containing block's height: the `.label` paragraph's 1.6 line
  (38.4 px), not the 24 px icon. 1.92 px, not 1.2.

The line's top in HA's dump (its text's content box at 219.13 CSS px less 23 px of ascent and the 4.7 px half leading)
is 324.0 px; the icon then sits 351.7 - 6.5 - 12 - 1.92 = 331.28 px down, drawn at 331. HA's pixels say 331 (its ink
rows 333 to 352, the glyph two rows into its box). Vitro's old rule gave 330.3. The same rule gives HA's 382 in
`s-thermostat-base` and 331 at w150 (**verified** against the strips). Unrounding the x-height gives the same answer at
w324 and misses w150 by 0.03 px, so the rounding is the better reading, but only just.

**The dot: HA's dash starts half a unit early.** The current temperature's dot is `<path class="current">` along the
ring with `stroke-dasharray` and `stroke-dashoffset` from `_strokeCircleDashArc`: a zero-length dash with round caps
at `-(p·L − 0.5)`, so its center is half a unit (of the 320-unit dial) before the value. Every colored arc's dash is
offset the same way. Vitro put the dot on the value. At w324 that is 0.61 device px along the ring, clockwise. The
device showed Vitro's dot 0.85 px clockwise of HA's low on the left (`thermostat`, 17.5 on 16 to 31) and 0.30 px at the
top (`m-thermostat-climate-off`, 17.5 on 7 to 30). The rest, about 0.3 px either way, fits HA's ring being about
half a device px wider than Vitro's and a quarter px right of it: its right edge is 0.4 to 0.6 px right of Vitro's
and its left edge the same (**verified**, the track's edges in the strips). That is left alone here.

### How we got here: the clock at 150 px

At w150, `s-clock-border-true`'s digits sat 1.27 px (hour) and 0.75 px (minute) left of HA's, and
`s-clock-clock_size-medium`'s minutes 1.0 px right. The dumps give each part's x. Vitro built the hour, the colon
and the minute as a horizontal LinearLayout of TextViews, each as wide as its text rounded up: `10`, `:` and `AM` are
41, 10 and 24 device px at 24 px and 10 px, where GeckoView lays them out at 40.9, 9.55 and 23.1. The small clock's group
came out 1.55 px wider, and LinearLayout centered it with a floored half: 48 px into the card where HA has 49.28. The
medium clock overflows its 150 px cell. HA centers the overflow on both sides (`justify-content: center` on
`.clock-container`), and its minute starts 106.95 px after its hour, where Vitro's started 108 px after. At w324 and up
the same error was there (179 against HA's 179.78) but under the gates.

### `markdown-table` at 150 px: left open

Both screenshots draw the same: the table is wider than the card, and "21." and "3." show past the card's right edge,
cut at the crop's edge. The text gate differs because the two probes cut in different places. HA's markdown card is
`ha-card { overflow-y: auto }`, so the web probe cuts at the card's padding box (1049 CSS px), which keeps "21." and
"3." and drops "47%" and "49 W". Vitro's dump walks the clips up to the card and finds none, so it reads "21.4°", "3.4°",
"47%" and "49 W" whole. What cuts HA's drawing at that edge, if anything, can't be told from strips cropped 8 px
past the card. Neither can whether Vitro's card clips there on the device: the dump's walk (`SlotClip`) models
`clipChildren` and padding, not a card's outline clip or a layer's bounds. A change to the dump's
clip without that answer would move other cases' texts too, so this lane leaves it to a run that captures past the
crop.

### The fixes

- `ThermostatDial.kt`, `drawCurrentRow`: the current temperature's line is measured with GeckoView's advances
  (`measureCurRow`, cached per text and size), and the thermometer goes where `GeckoMiddleIcon` puts it: the rounded
  x-height and 5% of the line, on whole device px across and down.
- `ThermostatDial.kt`, `dashAngleOf`: the current temperature's dot, the marker on a colored arc, and the colored arcs
  start half a unit before their value, an arc never before the ring's start (`DASH_SHIFT_DEG`). The thumbs keep the
  value's angle, as HA rotates them there.
- `ClockCard.kt`: `DigitsRow` lays the hour, the colon (its 2 px margins unrounded) and the minute out at GeckoView's
  widths, and `ClockParts` places the seconds and AM/PM after them and the whole grid where `.clock-container`'s
  `justify-content` puts it, unrounded. Each part keeps a whole-px layout and moves the fraction as a translation.

### Tests

| Test | What it checks | Before the fix |
|---|---|---|
| `ThermostatCurrentLineTest.theThermometerSitsOnTheDevicePxHaDrawsItOn` | w324: the icon's ink is HA's columns 195 to 204 and rows 333 to 352 | columns from 194, rows from 332 (the device's Vitro pixels) |
| `ThermostatCurrentLineTest.theSmallDialsThermometerSitsInHasColumns` | w150: HA's columns 71 to 79 | 70 to 78 |
| `ThermostatCurrentLineTest.theCurrentTemperaturesDotStartsHalfAUnitBeforeItsValueAsHasDashDoes` | the dot's center is 0.198° before 162° on the dial's own ring | x 73.20, 0.19 px off (the device's Vitro dot is at 73.22) |
| `ThermostatCurrentLineTest.aGeckoMiddleIcon…` | the rule's arithmetic: 331.28 and 330.52, snapped to 331 | doesn't compile (no `GeckoMiddleIcon`) |
| `ClockGeckoLayoutTest` (three tests) | each part's x at w150 (small and medium) and w324 against HA's dump, within 0.2 px | 48 for 49.28, 103 for 102.08, 179 for 179.78: the device's Vitro dump |

Run with them, all passing: `NearClosedDeviceParityTest`, `NearClosedParityTest`, `ClimateRangeTest`,
`StateControlCardsTest`, `GeckoLayoutParityTest`, `OutlineClipSdkTest`, `VitroClockTest`, and `VitroParityHarnessTest`
for the clock, thermostat and humidifier cases.

### What is unconfirmed

- That the thermostat cases pass the ink gate at w324 and w672 on the device. On the strips, putting HA's icon pixels
  in Vitro's place took a rough text-masked ink share from 5.0% to 1.9%, and the dot too to 0; the gate's own
  measure scales from 16.4%. The device run is the judge.
- w150 thermostat: the icon's columns now match, its rows stay one high. The whole small dial sits about half a px
  above HA's (the ring's top edge too: 184.57 against 185.09), which this lane doesn't touch. Its known entries stay.
- The dot's leftover 0.3 px and HA's half-px-wider ring.
- The clock at w150: the x of each part is HA's in Robolectric. The AM's row is not touched: on the device it sat a
  px low in `s-clock-border-true` and 0.8 px high in `s-clock-clock_size-medium`. Whether the ink passes with that left
  is for the run.
- `markdown-table`, above.

### How to reproduce

`gh run download 46917921912 -p 'vitro-parity-*'` into an empty directory. The strips are
`vitro-parity-<n>/engines/engine-vitro/build/reports/vitro-parity-device/img/w<width>/<case>.png` (web, Vitro, diff,
side by side, 522 px apart at w324). The dumps are `vitro-parity-<n>/build/vitro-parity-device/b<nnn>/{web,vitro}.json`,
with `batch.json` mapping each section to its case and width. The centroids came from a scratch script that splits the
current temperature's line into blobs by empty columns and weighs each pixel by its luma over the card's.

## The host harness's last open entries: a cut text filed under the card beside it (2026-12-02)

### Question

`open.json` held three entries on batch 6: `tablet/d-sections-home` (#1024, "tile icon color doesn't follow HA's
stateColorCss") and `s1/d-masonry-home` and `tablet/d-masonry-home` (#1010, already closed by #1119). #1024's last comment
says the tile colors match HA on `exp/vitro` and that what still failed was the glance card cutting "Living Room Tem…" a
letter earlier than Vitro. Does anything in these entries still differ, and if so, what?

### How we got here

**The host never judged that cut.** A text Vitro cuts while HA shows it whole counts as found on the host
(`TextCheck.elided`), and where a long text is cut is the device run's `text-cut` check. `device-known.json` has no
`text-cut` for `view/d-sections-home` (only `ink` #1254 and `region`/`shape` #1293), so the device run doesn't hold a glance cut
against #1024 either. So the cut in the comment couldn't be what kept the host entry open.

**The host run said which text it was.** `tools/vitro-parity/run.sh --cases d-sections-home,d-masonry-home --frames
s1,tablet,mirror` on batch 6 (6335496c3, **verified** 2026-12-02): the tablet's sections home matched every measure but
one, with 103 of 104 texts found and "Living Room Temperature" missing. In the reference, that run sits under slot 10, the
fan tile, at x −140, with a whole 163.11 px width and `clipped: true`. Slot 9, the temperature tile, starts 196 px to its
left: 644 − 140 = 504 = 448 + 56, the temperature tile's own name. The name is cut by an ellipsis in its 188 px tile, but
`Range.getBoundingClientRect()` measures the whole text, so the run's box reached 23 px into the fan tile. The capture's
slot test (`within`, more than a pixel inside the slot) kept it there too, and Vitro's fan tile never shows that text.
On the S1 the same copy ends 0.89 px short of the fan tile (x −164), which `ParityReference.touchesOnly` already drops.
That was the only reason the S1 matched.

**The masonry entries were the same flaw, from both sides.** On the tablet, the glance's "21.4 °C" was missing, and the
weather card's fifth-day "15.3" and "°" were filed under the glance slot beside it. HA's forecast row clips that day at
the card's edge, and the high's "°" starts 0.41 px left of the glance. HA's run list for the glance then began with a
lone "°", which took the "°" of Vitro's "21.4 °C" (matching goes in order, each text used once), so "21.4 °C" was left
over. The font Δ2 on both frames (HA 14 px, Vitro 16 px, 11 px away) went the other way. HA's capture rightly leaves out
the fifth high's "°", which shows nowhere. Vitro's high is one view, "15.3°", whose "°" lies past the card's edge under the
forecast's `HorizontalScrollView`. So HA's lone low "°" was matched to Vitro's hidden high "°".

A scan of every committed reference for cut runs crossing their slot's left edge found exactly these two, plus the
clock card's centered date (`clock-date`, `locale-fr-clock`), which really is the clock card's (**verified**).

### The fix

One rule on both sides: a text belongs to the slot where it shows.

- **HA's side** (`tools/vitro-parity/lib/texts.mjs`, the capture's text reader moved out of `capture.mjs` so a test can
  run it): the slot test takes the run's box clipped by every ancestor up to its `ha-card` whose overflow isn't
  `visible`. The run keeps its whole range. Only the slot decision changes.
- **Vitro's side** (`ParityCompare.shownOccurrence`, `VitroRender.showsIn`): an occurrence of HA's text counts only if
  Vitro lays it out more than a pixel inside the same slot, across and down, which is the capture's own `within`.

The first version of the Vitro check took the line's center for "down". That was stricter than the capture, and the full
run caught it: the More Info dialog's last activity row ("Open", 1.4 px of it above the dialog's bottom, kept by HA) went
missing on the tablet. It now takes the line's top and bottom.

Recaptured from the fake HA: `d-sections-home` and `d-masonry-home` on all three frames. The only change in the references
is the stray runs, gone: the copy under slot 10 on the S1 and the tablet, and the "15.3" and "°" under the tablet's glance.
Every PNG and every other field is byte for byte the same (**verified**).

| Entry | Before | After | Where it went |
|---|---|---|---|
| `tablet/d-sections-home` (#1024) | 103/104 texts | 103/103, bounds 0.2 | dropped: matches |
| `tablet/d-masonry-home` (#1010) | 84/85 texts, font Δ2 | 84/84, font 0, bounds 0.5 | dropped: matches |
| `s1/d-masonry-home` (#1010) | font Δ2, bounds 3.7 | font 0, bounds 3.7 | `baseline.json`: GeckoView's 1 px card border (#1284), as `mirror/d-masonry-home` and `s1/d-sections-home` already are, at the open entry's 3.1 px, so the gate stays where it was |

`open.json` is empty now.

### What it rules out

- The tile colors (#1024's title) and the Plugs header toggle and media art its reason listed: the host doesn't judge
  colors, and none of them left a structural difference. How they look is the device run's (`view/d-sections-home`'s
  `ink`, #1254, and `region`/`shape`, #1293).
- A glance cut on the host: the host counts a cut text as found. Whether Vitro's glance cuts where GeckoView does is the
  device run's `text-cut`, which passes `view/d-sections-home` in `device-known.json` (no entry).

### Tests

| Test | What it checks | Before the fix |
|---|---|---|
| `texts.e2e.test.mjs` (Chromium, `GW_VITRO_TEXTS_E2E=1`) | a tile's cut name counts in its own slot only, though its range runs into the next; a name that overflows visibly is kept in both; a centered date its own card cuts on both sides stays its card | the first fails (the next tile has the name) |
| `ParityHarnessSelfTest.aTextPastTheSlotsEdgeIsNoMatch` | the forecast's high "15.3°" laid out with its "°" past the slot: "15.3" matches, the "°" doesn't, the low's "°" does; down, the capture's 1 px edges; scrolled back into view, it matches | doesn't compile (no `shownOccurrence`) |
| `VitroParityHarnessTest`, the whole corpus, all frames | 2417 match, 51 known drift, nothing open, no regression (**verified** 2026-12-02, 20m45s) | the three open entries |

### How to reproduce

```sh
tools/vitro-parity/run.sh --refresh --cases d-sections-home,d-masonry-home --frames s1,tablet,mirror
tools/vitro-parity/run.sh --cases d-sections-home,d-masonry-home --frames s1,tablet,mirror
GW_VITRO_TEXTS_E2E=1 node --test tools/vitro-parity/test/texts.e2e.test.mjs
```

## The clock's date and AM/PM rows: a column that left out its date, and rows in whole px (#1347, 2026-12-02)

### Question

Batch 6's device run (46932897871, at 6335496c3) still failed five clock cases: `clock` (w150), `clock-date` (all
four widths), `locale-fr-clock` (all four), `s-clock-border-true` and `s-clock-clock_size-medium` (w150). The section
above (`edu/vitro-few-cases`, on top of that run's commit) fixed where the parts start across. It left the AM's row: a
px low in `s-clock-border-true`, 0.8 px high in `s-clock-clock_size-medium`. Another lane had seen `clock-date` drawn
about 20 CSS px lower than HA's at w498 on a branch built from near-close-3. What holds each case, and does the dated
clock drop show on batch 6's run?

### What the run says

From the shard reports (**verified**, the artifacts):

| Case | Width | Reasons |
|---|---|---|
| `clock` | w150 | region Δ0.18, width +6.0% ("08") |
| `clock-date` | w324, w498, w672 | region Δ0.44 to 0.47, width +8.2% ("10") |
| `clock-date` | w150 | unsettled: region, width +4.8%, the marquee's text ("hursday No" against "Thursday November 12") |
| `locale-fr-clock` | w324, w672 | ink 100%, region Δ0.45, width +6.0% ("08") |
| `locale-fr-clock` | w498 | region Δ0.44, width +5.0% |
| `locale-fr-clock` | w150 | unsettled: region, the marquee's text |
| `s-clock-border-true` | w150 | ink 17.5% |
| `s-clock-clock_size-medium` | w150 | ink 27.7% |

### How we got here: the dated clock

The strips show it at once: in `clock-date` and `locale-fr-clock`, Vitro's whole clock sits lower than HA's. The ink
rows of the w324 strips (strip px, the digits' band and the date's):

| | HA | Vitro |
|---|---|---|
| `clock` (no date) | digits 99–168 | digits 99–168 |
| `clock-date` | digits 75–144, date 163–197 | digits 99–168, date 188–222 |

Vitro's dated clock has its digits exactly where the clock without a date has them, and the date hangs under them:
24 to 25 device px (16 CSS px) under HA's. The dumps say the same at every width, w498 included (device px from the
card's top; HA's boxes are line boxes and text boxes, Vitro's the views'):

| `clock-date` | HA | Vitro |
|---|---|---|
| "10" | line box 27.30, 76.80 high | view at 33 (the no-date clock's) |
| "AM" | line box 71.70, 32.40 high | view at 90 |
| "Thursday November 12" | text box 111.40, 43 high | view at 136 |

So the other lane's 20 px drop is on batch 6 too, at w324, w498 and w672 alike. The cause is batch 6's own fix for
`w150/clock` (#1347): `FlexColumn.layoutInFractions` lays the column out unrounded and puts "the digits line, the last
item" where GeckoView draws its baseline. It took the last item's height to be the digits' 76.8 px line. With a date,
the last item is the clock and its date together, so the date's 50 px never entered the centering: the time stayed
where the dateless clock has it, and the date went under it, near the card's bottom edge. The `width` failures are the
same drop. The width gate measures each run's ink inside its own box, and Vitro's "10" box (33 to 147) reached into
the misplaced date's ascenders ("Th", "jeu" and "12"). The ink and region failures are the drop, too.

What HA's column is, then, to the hundredth of a px. HA's markup is `.clock-container` (the grid), then
`.date-container { margin-top: var(--ha-space-1) }` with `.date { line-height: 1.1 }` around an `ha-marquee-text` per
line. The marquee's styles (frontend 20261125.1):

```css
:host { width: 100%; display: block; overflow: hidden }
.marquee-container { white-space: nowrap; width: 100%; overflow: hidden }
.marquee-text { vertical-align: middle; font-size: 1em; display: inline-block }
```

The date line isn't the 39.6 px of its `line-height`, and it isn't the text's 43 px either. The inline-block holds
one 39.6 px line. `vertical-align: middle` puts its middle half the parent's x-height over the baseline, and GeckoView
rounds that x-height to a device px (Roboto's 1082 of 2048 at 36 px is 19.02, taken as 19, as for the thermostat's
thermometer above). The line's strut, 24 px Roboto with its ascent and descent rounded out to 34 and 9 device px,
reaches 34 + (39.6 − 43) / 2 = 32.3 over the baseline and 7.3 under it. The block reaches 9.5 + 19.8 = 29.3 over and
19.8 − 9.5 = 10.3 under. The line box takes the larger of each: 32.3 + 10.3 = 42.6 px.

The column is then 76.8 + 6 + 42.6 = 125.4 px. Centered in the 132 px `.time-wrapper` under its 24 px padding, it starts
at 24 + (132 − 125.4) / 2 = 27.30, which is HA's "10" line box exactly. The date line starts at 27.30 + 76.8 + 6 = 110.1.
Its text's baseline is 32.3 − 29.3 + 32.3 = 35.3 under that, at 145.4, and the text box starts 34 over the
baseline, at 111.40: HA's dump again, to the hundredth (**verified** against the dump; the rule is **read** from the
styles above and GeckoView's line layout).

Across, the date is centered on GeckoView's width: 372.22 px in 438, from 56.88. Vitro's whole-px width and floored half
put it at 56.

### How we got here: AM/PM

HA's dumps give each part's line box, so where GeckoView draws each baseline follows from the line-box rule the
digits already use (`CssLineBoxSpan.geckoAbove`): the face's ascent and descent rounded out to device px, half the
leading unrounded, the baseline on the nearest device px (a half up). AM/PM is `line-height: 0.9` at the bottom of the
grid, since the seconds' row is empty:

| Case | HA's digits: line top → baseline | HA's AM: line top → baseline | Vitro's AM |
|---|---|---|---|
| small (`s-clock-border-true`) | 27.60 + 26.9 = 54.5 → 55 | 42.90 + 11.75 = 54.65 → 55 | 56 |
| medium | 61.20 + 53.3 = 114.5 → 115 | 97.20 + 19.3 = 116.5 → 117 | 116 |
| large | 51.60 + 71.4 = 123.0 → 123 | 96.00 + 28.7 = 124.7 → 125 | 124 |
| large with a date (`clock-date`) | 27.30 + 71.4 = 98.7 → 99 | 71.70 + 28.7 = 100.4 → 100 | |

Vitro's column (above) put the digits on GeckoView's row. Its grid didn't do the same for AM/PM. The grid's rows were
whole px (the digits' 28.8 px line taken as 29, AM's 13.5 as 14), and AM's view put its baseline where Blink's
whole-CSS-px split does (`CssLineBoxSpan.above`). That is 26 under the digits' top and 12 under AM's in the small clock,
where GeckoView has 26.9 and 11.75. So the small clock's AM came out a px under its digits' baseline, where HA has both
on one row, and the medium and large ones a px over HA's. The strips agree at w324, where the gates pass (ink rows of
the AM column, strip px): small, HA 90–99 and Vitro 91–100; medium, 145–161 and 144–160; large, 145–169 and 144–168, with
the digits on the same rows on both sides. That is the device's "a px low" and "0.8 px high" from the section above
(**verified** against the strips and the dumps).

### The fix

- `ClockCard.kt`, `DigitalBlock` (new): `hui-clock-card-digital` as one view, with the clock container and, when the
  card shows a date, the date container's margin and its lines. It reports its height as GeckoView lays it out
  (`geckoHeight`). Given the fraction of a px its top falls on, it stacks its parts unrounded, the way GeckoView does.
- `ClockCard.kt`, `FlexColumn.layoutInFractions`: centers the whole clock with its date at that height, and hands the
  block its fraction, where it used to center the digits' line alone.
- `ClockCard.kt`, `ClockParts`: the rows in GeckoView's line boxes (`GeckoLine`), each part's baseline on the device px
  GeckoView draws it on (`geckoSnap`, in app units, so a float's 114.49999 is the 114.5 it stands for).
- `ClockCard.kt`, `DateLine`: GeckoView's line box for the marquee's middle-aligned inline-block (`geckoHeight`), the
  text's baseline snapped, the clip at that box, and a line that fits centered at GeckoView's width.

A clock whose digits' `line-height` is `normal` (card-mod) keeps the whole-px layout it had.

### Tests

`ClockGeckoLayoutTest`, against the run's dumps, in Robolectric at 1.5x:

| Test | What it checks | Before the fix |
|---|---|---|
| `aSmallClocksAmPmSitsOnTheDigitsBaselineAsInGeckoView` | w150, `border: true`: "10" and "AM" baselines on 55 | AM on 56 |
| `aMediumClocksAmPmSitsTwoPxUnderItsDigitsAsInGeckoView` | w150, medium: 115 and 117 | AM on 116 |
| `aLargeClocksAmPmSitsTwoPxUnderItsDigitsAsInGeckoView` | w324, large: 123 and 125 | AM on 124 |
| `aClockWithADateCentersTheTimeAndTheDateTogetherAsInGeckoView` | `clock-date` at w324: 99, 100 and 145, the date from 56.88 across | "10" on 123 |

The three tests of the section above, which check where the parts start across, still pass. So do the tests the clock
appears in: `NearClosedDeviceParityTest` (the digits' baseline on HA's row), `NearClosedParityTest`,
`GeckoLayoutParityTest`, `VitroClockTest`, `OutlineClipSdkTest`, `VisualParityWave2Test`, `MarkdownEngineTest`,
`ScrollPathTest`, `MasonrySlicesTest`, `IslandHeldClockTest`, and `VitroParityHarnessTest` on every `*clock*` case.

The host harness compares against HA's page in desktop Chromium, not GeckoView, but the drop shows there as well.
Its numbers before and after, on the S1 frame (share of pixels off, tolerant; region Δ):

| Case | Before | After |
|---|---|---|
| `clock-date` | 21.3%, 0.44 | 4.9%, 0.14 |
| `locale-fr-clock` | 19.1%, 0.48 | 5.1%, 0.11 |
| `s-clock-border-true` | 0.58%, 0.011 | 0.59%, 0.011 |
| `s-clock-clock_size-medium` | 0.41%, 0.011 | 0.42%, 0.011 |
| `s-clock-clock_size-large` | 0.70%, 0.015 | 0.79%, 0.015 |
| `clock` | 0.65%, 0.015 | 0.65%, 0.015 |

The sweep cases move by a hundredth of a point because Chromium rounds AM's line the Blink way, which Vitro no longer
follows. They stay far inside their gates.

### What is unconfirmed

- The device run decides whether these cases now pass their gates. Removing their known entries in
  `device-known.json` (`w324/clock-date`, `w498/clock-date`, `w672/clock-date`, the three `locale-fr-clock`,
  `w150/s-clock-border-true`, `w150/s-clock-clock_size-medium`) waits for that run.
- `w150/clock` (region, width on "08"): no date and no AM/PM, so nothing here moves it. Its digits run past the card's
  right edge, and the part across is the section above's fix (HA's "08" at 128.23 against Vitro's 129). It needs a run
  with that fix.
- w150 `clock-date` and `locale-fr-clock` are unsettled on the marquee: both sides scroll a date longer than the card,
  caught at different points of the scroll. That's the marquee's timing against the capture, not its layout, and
  nothing here changes it.
- The date line uses Roboto's x-height. A card-mod font with another x-height would sit the date a fraction off.
- That GeckoView rounds a baseline at exactly half a px up: the medium clock's digits (114.5) and AM (116.5) land
  there, and HA's strips put both a row down, as the rule says. Two ties in one case aren't many.

### How to reproduce

`gh run download 46932897871 -p 'vitro-parity-*'` into an empty directory. The `clock-date` boxes are in shard 1's
`b001/{web,vitro}.json` and the sweep cases' in shard 11's `b047` (each text's `box` with its `slot`; HA's in CSS px,
times 1.5). The ink rows came from a scratch script that counts, per strip row, the pixels with luma over 120 in a column
range of each panel (the strips are 3 panels side by side, 526 px apart at w324).

## Island cards: Inter in the page, and the spill under the card (#1349, #1404, #1406, #1409, #1161, #1221, 2026-12-02)

### Question

Ten island issues were open: #1296 (clock-weather-card), #1297 (mini-media-player), #1349 and #1406 (an island in a
layout-card, with and without `card_mod`), #1404 and #1409 (an island in a Sections view, with and without `card_mod`),
and #1161, #1221, #1222 and #1223 (Bubble Card). The reporter closes an issue only once every case it recorded draws as
a match on a complete device run. Which cases still hold each one, and what do the most common of them have in common?

### How we got here

The issues' own records were the starting point: every `vitro-parity-state` block in each issue's body and comments,
read with `gh issue view <n> --json body,comments`. A case recorded at `s1/<case>` stands for that case at every width.
Then each of those cases was looked up in the reports of two runs, read as data: `exp/vitro`'s newest green run
(46891349949, head `9c2a30787`) and batch 6's latest run (46917921912, head `1e915199b`, which holds everything on this
branch's base but the island-icons lane). Both were downloaded whole (`gh run download <run> -n vitro-parity-<i>`,
12 shards each). `report_issues.py`'s dry run on the green run gave the same picture in its "stays open" notes.

| Issue | Held on the green run by | Held on batch 6's run by |
|---|---|---|
| #1161 | 13 cases unsettled (Vitro moved, or the island never drew) | `w150/s-bubble-button_type-custom`: shape SSIM 0.07, region Δ0.17 |
| #1221 | the same case and `w150/s-bubble-rows-auto`, unsettled | `w150/s-bubble-button_type-custom` |
| #1222 | `w150/s-bubble-card_type-climate`, unsettled | nothing: 8 of 8 match |
| #1223 | `w150/bubble-card-button`, `w150/s-bubble-button_type-slider`, unsettled | nothing: 4 of 4 match |
| #1296 | `clock-weather-card` at 150 and 498, unsettled | `w150/clock-weather-card`: shape SSIM -0.12 |
| #1297 | `mini-media-player` at 150 and 498, unsettled | nothing: 2 of 2 match |
| #1349 | `w150/x-layout-card-island-cardmod-glass`: ink 33.3%, SSIM 0.02 | the same |
| #1406 | `w150/x-layout-card-island-plain-glass`: ink 15.8%, SSIM -0.09, region Δ0.20 | the same |
| #1404 | `w150/x-sections-island-cardmod-dark` (ink 19.9%), `-glass` (46.1%), `-light` (46.4%) | the same |
| #1409 | `w150/x-sections-island-plain-glass`: SSIM 0.11 | the same |

Batch 6's held clocks settled every Bubble case but one, so seven cases hold the ten issues. The seven island-combo
numbers are identical in the two runs, though the spill replay over islands (the section "Spills over islands") was
already in both. Two causes cover six of the seven, read off the screenshots (`b119`, `b110`, `b120`, `b013`, `b001`,
cropped with neighbors from each batch's `web.png` and `vitro.png`).

#### 1. A Glass island drew Roboto: the page had no Inter

The Glass cases (`b119`, slots 10 to 13) show the same picture: Vitro's island text is narrower than HA's. "Front Door
Lock" spans about 151 device px in Vitro's strip and 162.5 in HA's (the web dump says 108.33 CSS px), "Locked"
about 61 against 65.9,
and "Front Door..." is cut one letter sooner. Everything to the island's right in a layout-card (the "Patio Heater" tile)
sits 7 to 10 device px left of HA's, because layout-card sizes its first column by the island's min-content. That is
the 7 px the section "Layout card and Sections cases" put down to Inter loading after the island measured itself, and it
added a measure on `loadingdone`. The measure wasn't the problem. Inter never loaded at all (**read**, then
**verified** below):

- The Vitro Glass theme's body font is `"Google Sans", "Product Sans", Inter, system-ui, sans-serif`.
- HA's page in the device run gets Inter from the parity extension (`content.js`: `new FontFace('Inter',
  control + '/font/inter.ttf')`, served by `device.mjs` from core's `inter.ttf`), and Vitro's own cards draw the bundled
  Inter (`VitroFonts`).
- The island page is Vitro's own page on the island server. That server serves no font, and Android has no Inter, so
  the page falls through to `system-ui`, which is Roboto.
- In the dark and light themes both sides draw Roboto, which is why `-dark` and `-light` of the plain cases match.

#### 2. A neighbor's spill went over the island's content: HA paints it under the card

In `x-sections-island-cardmod-dark` (`b110`, slot 43) and `-light` (`b120`, slot 6), HA shows the layout-card tile
that spills from the section on the left *under* the island's lock: the tile's yellow icon and "Patio Heater On" behind
the lock's circle, name and button, all visible through the island's `ha-card { background: none }`. Vitro shows the
tile alone. Its opaque card fill (the theme's card color) covers the lock's name, state, circle and button. The
replay over the island draws the whole tile, fill included, after the island's page. The earlier section called the
order a detail where two light texts overlap. With an opaque tile it hides the island's content: that is the ink
19.9% and 46.4%.

`s-bubble-button_type-custom` at 150 (`b013`, slot 45) is the same order from the other side. Zoomed 6× on the island's
left edge: in HA the alarm panel's "Disarmed" chip (a native card's spill, from the section on the left) runs under the
Bubble Card's pill, which is cut round it. In Vitro the chip stops at a rounded edge a few px outside the pill: the
island page's opaque backdrop. The island got no replay at all, because Bubble Card's `ha-card` is transparent round
its pill and Vitro reads the theme's opaque card color (`letsThrough()` 0, **read** from `WebIslandCardView`). The page knows its
own card. Vitro doesn't.

#### What this lane leaves

`clock-weather-card` at 150 (`b001`, slot 37) has two differences. One is the clock card's "AM", which spills onto the
island's left margin and comes from a native card, so the change below gives it to the page. The other is the island's
own forecast column ("13°C", "11°C"), which HA draws past the card's right edge (no overflow clip on `ha-card`) and
Vitro cuts at the island's bounds: the page is a surface the island's size. Drawing an island's own overflow needs a
surface bigger than its card, with what lies under the margin painted in it. That isn't done here.

The options weighed for 2, in the order of the earlier section's table:

| Option | Verdict |
|---|---|
| A transparent page over the window | Still not possible: Gecko gives a top-level page an opaque backstop (the earlier section's G09). Not tried here, with no emulator |
| The replay over the page, minus the island's content | Vitro has no pixels of the page to cut it with (`capturePixels` is asynchronous and costs a frame each time) |
| The spill *into* the page, as a layer under its card | Done: the page then paints HA's order itself, whatever its card is (card_mod, Bubble's styles, the Glass fill) |

### The fixes

| Fix | Where | What it does |
|---|---|---|
| Inter for island pages | `VitroIslandServer` (`/__vitro/font/inter.ttf`, `fonts`), `VitroEngine` (core's `Inter.load`), `WebIslandCardView.INTER_FONT_FACE` | The page declares `@font-face { font-family: "Inter"; src: url("/__vitro/font/inter.ttf"); font-weight: 100 900 }`, as the extension declares it on HA's page; a font list without Inter never loads it |
| The spill under the card | `IslandSpill` (`render`, `paint`, `between`), `WebIslandCardView` (`spillWanted`, `sendSpill`, `spillMessage`, the page's `#vitro-spill` and its `spill` message) | The earlier cards that reach the island are drawn into a bitmap the island's size and sent over the bridge as a PNG. The page lays it on a fixed box with `z-index: -1`, which is the body's first child: over the root's background and the view's backdrop (`html::before`), under every box of the card. Vitro no longer paints anything over the page |

What changed in how the spill is chosen and kept:

- The island's own card no longer gates it: the page paints its card over the spill, so a Bubble pill, a
  `background: none` and the Glass fill each show what HA shows. The cards round the island that don't hold the
  spilling card still count, by their fills (`between`). In HA they lie over the spill too. A card that holds both
  (a stack with a tile before the island) doesn't.
- It renders again when `check()`'s signature changes (places, sizes, alpha, culling, the fills between, the island's
  size) or a card records itself again (`replayWatchers`). That happens at most every 100 ms (`MIN_GAP_MS`), and a bitmap
  equal to the last one sent isn't sent again. A page that connects gets the spill as it is now. A page clears its layer
  when its bridge opens, so a page handed over from an earlier build of the card drops that build's spill.
- The card is drawn on a software canvas. Its elevation shadow isn't in that, and a card holding a surface (an island,
  a camera) is still left out. A card that throws is reported once and left out for good, as before.
- An island with no page connected holds no cards and renders nothing.

### Tests

Run in WSL Ubuntu 24.04 (`./gradlew :engine-vitro:testDebugUnitTest --tests … --max-workers=2`), on the base
`6335496c3` with only the test files (one line using a new API taken out) and then with the fix:

| Test | Checks | Base (**verified**) | With the fix |
|---|---|---|---|
| `IslandInterFontTest.theIslandPageDeclaresTheInterVitroBundles` | a Glass page's head holds an `@font-face` for Inter, weights 100 to 900, at the island server's `/__vitro/font/inter.ttf`, before the rule that sets the body's font | fails | passes |
| `VitroIslandServerTest.interIsServedFromTheBundleForTheIslandsFontFace` | the path serves the bundled bytes as `font/ttf`, reads them once, 404 for any other name and on a server with no fonts, never proxied | doesn't compile (`fonts`) | passes |
| `IslandSpillTest` (8 new) | the page is sent a PNG the island's size with the tile in it, and the window paints nothing over the page (#1404); an island Vitro reads as opaque still gets it (#1221); the Glass island gets it whole; a translucent card round the island halves it, an opaque one hides it, and a tile inside that card still shows; two tiles each at their own offset; a hidden tile takes the spill away; the page's layer is the body's first child with `z-index: -1` | 8 fail | pass |
| `HardwareRedrawTest` (spill section, rewritten) | a relayout renders the spill again at the new offset and the island never records its display list for it; a tile's own redraw renders again but sends nothing when the pixels are the same; culled, faint and non-reaching cards aren't drawn; a page that connects late gets the spill; a card that throws is reported once | 5 fail | pass |

Also run, all passing with the fix: `IslandConnectionBridgeTest`, `IslandSessionsTest`, `IslandOriginAndBridgeTest`,
`IslandHassContractTest`, `IslandHeldClockTest`, `IslandViewportTest`, `LayoutCardMinContentTest`,
`CardModAndOverlayTest` (184 tests in the 12 classes).

**In desktop Gecko** (**verified**, Firefox 161 headless over WebDriver BiDi, `layout.css.devPixelsPerPx` 1.5): the
island page `IslandPageDumpTest` writes with this branch was served with a stand-in island server, a fake bridge and a
made-up card shaped like Mushroom's lock card (`ha-card` with `background: none`), with the Glass theme's font list:

| Page | "Front Door Lock" (14 px, 500) | `document.fonts` |
|---|---|---|
| as served | 106.83 CSS px | `Inter: loaded`, one request for `/__vitro/font/inter.ttf` |
| without the `@font-face` | 99.53 (the system's font) | none |

Mushroom adds `letter-spacing: 0.1px` to its name. With 15 characters that is 1.5 px, so 106.83 + 1.5 = 108.33,
HA's width in the device run's dump. With a `spill` message (a yellow box over the left 60% of the island), the
screenshot shows the yellow under the card's translucent circle (olive where they meet), under "Front Door Lock" and
"Locked" (white over yellow) and under the button's 5% fill, over the page's backdrop. That is HA's order. The probe is
a scratch script, not kept (its parts are listed under "How to reproduce").

### What a device would confirm

- That the Glass cases' text and the layout-card's tile now sit where HA's do (`x-layout-card-island-*-glass`,
  `x-sections-island-*-glass`) on GeckoView for Android. The page now loads the same file HA's page is given, and desktop
  Gecko gives HA's width.
- That the dark and light `x-sections-island-cardmod` islands show their lock over the tile, and that
  `s-bubble-button_type-custom` shows the chip under the pill. Also, from the same change: `x-layout-card-tile-plain-dark`'s
  "Patio Heater" weight (#1121, #1343), which the island hid, and the alarm chip's end in
  `m-bubble-state-cover-closed-position` (#1311).
- That a spill arriving after the page's first paint doesn't leave a capture between the two: the run's capture waits
  for two equal screenshots, and the spill is sent within 100 ms of the frame that changed it.
- That a card drawn on a software canvas looks as it does on the window. Any card with a hardware bitmap in it throws
  there and is left out, once reported.
- `clock-weather-card` at 150 stays different at its right edge (the island's own overflow) and may move from a
  left-edge worst square to a right-edge one. #1296 stays open on it.
- `device-known.json` is unchanged. The entries for these cases are dropped by `device.sh --update-known` after a run
  that shows them matching, not before.

### How to reproduce

```sh
# Which recorded case holds an issue, on a run's artifacts (one folder per shard):
gh run download 46917921912 -n vitro-parity-11 -D s11     # and the other shards
gh issue view 1404 --json body,comments                     # the vitro-parity-state blocks: the recorded cases
python3 tools/vitro-parity/report_issues.py <folder of shards>   # dry run: why each issue stays open
# The island page this branch serves, for a made-up card case (`card`, `resources`, `fixture`):
./gradlew :engine-vitro:testDebugUnitTest --tests '*IslandPageDumpTest*' -PvitroIslandCase=<case.json>
```

The Firefox probe served that page at `/page`, `/__vitro/font/inter.ttf` from core's `inter.ttf`, and a WebSocket
bridge sending `conn`, a `snapshot`, then a `spill` with a generated PNG. It measured the name's box with
`getBoundingClientRect` after `document.fonts.ready`, ran once without the `@font-face` line, and took
`browsingContext.captureScreenshot`.

## An island's card past its edge, and two issues nothing closes (#1296, #1412, #1413, 2026-12-02)

### Question

Three issues were open with no failing case of their own to point at. #1296 (`w150/clock-weather-card`): HA draws the
card's forecast column past the card's right edge, and Vitro cut it at the island's edge (the section "What this lane
leaves" above). #1412 (`w150/x-sections-tile-plain-glass`) and #1413 (`view/d-masonry-home`) had no failing finding on
`exp/vitro`'s last green run (46891349949, head `9c2a30787`). What clips #1296's column, and what keeps the other two
open?

### How we got here

#### #1296: three things clipped the column, in layers

HA's side is in the device run's own web dump (`b001/web.json`, shard 1 of 46891349949, read 2026-12-02). The card
sits at x 552 CSS px and is 150 wide, so it ends at 702. Its forecast's last column ("15°C", "13°C", "11°C", "14°C",
"15°C") runs from 688.35 to 718.72, which is 16.7 CSS px past the card and into the 24 px gap before the next section
at 726. HA's `ha-card` has no `overflow: hidden`, and nothing in clock-weather-card clips it. Zoomed 4× on PR #1419's
run (46932897871, head `6335496c3`, slot 37 of `b001`), HA shows "13°C" whole across the card's border, and Vitro
shows "13" cut at it.

The three candidates were the island view's bounds, the browser, and the page's `overflow`. **Read**: all three clip,
one inside the other, so lifting any one of them alone shows nothing.

| What | Where | What it does |
|---|---|---|
| The page | `buildIslandHtml`: `html, body { …; overflow: hidden }`, `#mount { width: 100% }` | The card is the viewport's width, and a page paints nothing outside its viewport. `overflow: hidden` on `body` also makes it a box that clips at the viewport's width |
| The browser | `addView(page.view, LayoutParams(MATCH_PARENT, h))` | The GeckoView, and its SurfaceView's surface, is exactly the island's size: the viewport is the card |
| The island view | `CardSurface` (a `FrameLayout`) | `clipChildren` is true, and its padding box clips whatever `clipChildren` says |

Above the island nothing clips. A Sections view's cards sit in nested `HaGridLayout`s (`clipChildren = false`), which
the native cards that spill past their edges already rely on (`CardSurface.spillContent`).

So the island needs a bigger surface, and only when its card runs past it, since an island must not grow a bigger
texture than it needs. The options weighed:

| Option | Verdict |
|---|---|
| A fixed margin round every island's page | Every island's surface grows, for the few cards that run past their edges. Rejected for the cost |
| The page's whole document overflow (`document.documentElement.scrollWidth`) | Measures nothing: `body` clips at the viewport, so it reads the viewport's width (150 in the Firefox probe below) |
| The card's own overflow, `#mount.scrollWidth − clientWidth`, with the view widened by just that | Done. An element's `scrollWidth` is its scrollable overflow, through its shadow roots, short of anything that clips on the way. That is exactly the part of HA's card that shows past it |

**Verified** in desktop Gecko (Firefox 161 headless, 2026-12-02) on a synthetic page shaped like the island's:
`html, body { overflow: hidden }`, `#mount` at `width: 100%`, a custom element whose shadow root holds a bordered card
and a five-column grid 53 px wider than the card, a 400 px child inside an `overflow: hidden` box, and a 900 px
`position: fixed` box. In a 150 px window:

| Read | Value |
|---|---|
| `#mount.clientWidth`, `scrollWidth` | 150, 203: the grid's 53 px past the card, and neither the clipped child nor the fixed box |
| `document.documentElement.scrollWidth` | 150 |
| With `#mount` at `calc(100% - 17px)` | 133, 203: the content stays where it is, so the measure stays the card's own |

The width the card is laid out at must not follow the wider view, or it would lay out wider and measure again. Three
orderings were weighed: the page shrinking its card before the view widens (one frame of a card 17 px too narrow),
the panel sending the card's width (a message behind every relayout of every island), and the one done. The page pins
`#mount` at its current width in px as it reports a new overflow, and the panel answers with how far the view reaches.
The page then sets `#mount` to `calc(100% − end)`, which follows the island's width with no further message. The view
widens through a negative end margin on a `MATCH_PARENT` child, so it follows the island's width too.

#### #1412 and #1413: the reporter never looks at them

`report_issues.py`'s dry run on 46891349949's artifacts, with that run's corpus (`git archive 9c2a30787
engines/engine-vitro/src/test/parity`), listed 26 tracked families and "Nothing to close". It had notes for #1109,
#1161, #1296 and others, and **no line at all** for #1412 or #1413. On that run (**verified**, `report.json` of shards
10 and 5):

| Case | Status | Ink | SSIM |
|---|---|---:|---:|
| `w150/x-sections-tile-plain-glass` (324, 498, 672) | match | 1.6% (0.0%) | 0.76 (0.88) |
| `view/d-masonry-home` | match | 13.2% | 0.60 |

`plan_closes` skips any issue that isn't `filed_by_reporter`, and that needs `author.is_bot`. Both issues carry the
reporter's marker, state and sign-off, but `gh issue list` gives a person's account as their author (`is_bot: false`):
the reporter was run by hand with `--apply`, from a person's token. They are the only two issues shaped like the
reporter's that a person's account filed. The rule is deliberate: `test_others_issues_are_never_closed` checks that an
issue a person wrote with the reporter's body is never closed, so it stays. The fix is that the dry run now says so,
instead of leaving them out.

#1413 also has a `device-known.json` entry, `view/d-masonry-home: {ink, shape}`. It doesn't hold the issue open:
`device_entries` links only failing cases, and
`test_an_issue_closes_on_matching_cases_whether_or_not_device_known_still_lists_them` checks that. On the green run
neither check was stale. Ink 13.2% and SSIM 0.60 pass their gates (15%, 0.50), but not by the clear margin a stale
check needs (11.5%, 0.65). On PR #1419's run (46932897871, head `6335496c3`, an ancestor of this branch), the masonry
view measured ink 1.3% and SSIM 0.60, and its report lists `stale: ["ink"]`. Cropped per card from `b005`, the
thermostat's title and "19.5 °C" rows now sit where HA's do (they were a row lower), which is batch 6's thermostat
work, not noise. So `ink` goes, as `device.sh --prune-known` would drop it from that report, and `shape` stays.

What's left in the masonry view is a device px or two per card (the weather forecast's rows, the glance icons; every
card's slot is within 1 px of HA's). The original finding, SSIM 0.19 from cards dealt into other columns (#1046's
family), is gone.

### The fixes

| Fix | Where | What it does |
|---|---|---|
| The page reports its card's overflow | `WebIslandCardView.ISLAND_OVERFLOW_JS` (`vitroOverflowEnd`, `vitroPinMount`, `vitroOverflowGiven`); `reportSize` in the page's script | Each size report carries `overflowEnd`: `#mount.scrollWidth − clientWidth`, rounded up, left to right only. When it changes, the page pins `#mount` at its width and says so (`overflowPinned`). A new state reports again, since a longer temperature can run further without resizing `#mount` |
| The island's view reaches that far | `WebIslandCardView.applyOverflow`, `pageParams`, `roomPastEnd`; the `resize` handler; `layoutWatch` | `overflowEnd` × density, no further than the dashboard's right edge, as a negative end margin on the page's view. While it's above 0, the island stops clipping (`spillContent`, as a native card that spills). At 0 the view is the island's size and it clips again. A new height keeps the reach |
| The page hears it | `overflowMessage`; the page's `overflow` message | `calc(100% − end)` on `#mount`. Answered on every change and every pinned report. A page that connects to an island that ran past gets it before anything else |
| A new build keeps it | `Island.overflowEndCss` | A theme change's new build of the card adopts the page with its reach, since the page reports only changes |
| The dry run says why #1412 and #1413 stay open | `report_issues.py`: `Issue.reporter_body`, `by_hand_notes`, `plan_closes` | "#1412 isn't closed by the reporter: a person's account filed it, … Every case it records matches (…): close it by hand." Nothing closes that didn't before |
| A stale check pruned | `device-known.json`: `view/d-masonry-home` keeps `shape` (#1413) and drops `ink` | Run 46932897871 reports it stale |

On 46891349949's artifacts, the dry run now ends with:

```
> #1412 isn't closed by the reporter: a person's account filed it, and the reporter closes only what it filed itself. Every case it records matches (`w150/x-sections-tile-plain-glass`): close it by hand.
> #1413 isn't closed by the reporter: a person's account filed it, and the reporter closes only what it filed itself. Every case it records matches (`view/d-masonry-home`): close it by hand.
```

### Tests

Run in WSL Ubuntu 24.04 (`./gradlew :engine-vitro:testDebugUnitTest --tests … --max-workers=2`; the reporter's with
`python3 -m unittest`), first on the base `6e175ffb9` with only the test files (**verified**), then with the fix:

| Test | Checks | Base | With the fix |
|---|---|---|---|
| `island-hass.test.mjs` (3 new, run by `IslandHassContractTest`) | a card 16.4 px past its end reports 17 and pins `#mount` at `150px`; the panel's 17 sets `calc(100% - 17px)`; a new state with the same overflow reports nothing; back to 0, it pins again, and the panel's 0 clears it; a card that fits never reports or pins; a right-to-left page reports none | 3 fail | 43 of 43 pass |
| `IslandOverflowTest` (7) | the message's CSS px; a 150 px island whose page reports 16.4 widens its view to 167 from its start, stops clipping, holds no layer and tells the page 17; a new height keeps it; 0 brings back 150 and the clip; a card that fits keeps the island's size; 10 px from the window's edge it reaches 10, then 17 once moved, then 0 against the edge, answered anyway; a pinned report is always answered; a page that connects hears the reach first; the next build keeps it | doesn't compile (`overflowMessage`, `overflowEndPx`) | pass |
| `VitroEngineTest` (2 updated) | the page's resize report carries `overflowEnd` and compares it | 2 fail | 83 pass |
| `test_report_issues.py` (1 new) | the reporter's text a person filed isn't closed; a note for all-matching cases, and one for an unsettled case; nothing from an incomplete run | fails | 79 pass |

### What a device would confirm

- That `w150/clock-weather-card`'s forecast column shows past the island's right edge as far as HA's (17 CSS px, into
  the gap), on GeckoView for Android with a SurfaceView. The read is that the view's surface follows its size, and that
  the hole its window leaves follows its parent's clip, which the island no longer applies. That hasn't run on a device.
- That nothing flashes as an island widens. The page pins its card first, so the order of the view's resize and the
  page's answer shouldn't matter, but the device run captures two equal screenshots and would show a card laid out wide.
- **#1296 may still stay open.** Its worst square on both runs is at the card's left edge, not the right. The "AM" of
  `clock-date`'s big clock (the native card in the section to the left) runs into the gap, and Vitro draws it about 16
  CSS px lower than HA does (its box 71.7 device px below the card's top in HA's dump, 90 in Vitro's; the glyph 24 px
  lower, zoomed 6×). That belongs to the native clock (#1347's family; `w150/clock-date` is unsettled on 46932897871),
  and this branch doesn't touch it.
- That an island near the dashboard's right edge draws nothing past it, and that an island whose overflow changes often
  (a state a second) costs nothing visible. Each change resizes the view, which a forecast's temperatures rarely do.

Left out: a right-to-left page's overflow (it runs past the start, where the view would have to move left, and its
backdrop and spill with it), overflow below the card (the island's height is the card's), and a card sized in `vw`
units, which the wider viewport would widen. None is in the corpus.

### How to reproduce

```sh
gh run download 46891349949 -p 'vitro-parity-*' -D <new empty dir>
git archive 9c2a30787 engines/engine-vitro/src/test/parity | tar -x -C <corpus dir>
python3 tools/vitro-parity/report_issues.py <dir> --corpus <corpus dir>/engines/engine-vitro/src/test/parity   # dry run
gh issue list --search '"Vitro parity" in:title' --state all --json number,author --jq '.[] | select(.author.is_bot|not)'
# HA's forecast column: in shard 1's b001/web.json, the slot of section 37 and every text whose slot is 37
```

The Firefox probe was a static page opened with `firefox -headless --window-size=150,400 --screenshot`, with its
numbers written into the page and no server.

## The thermostat's ring: a rounded clientHeight and an svg drawn from a rounded origin (#1314, 2026-12-02)

### Question

After the few cases above, #1314 had two things left. At w150 the whole small dial of `thermostat` and
`m-thermostat-climate-off` sat about half a device px above HA's: the thermometer's columns matched, its rows were one
high. And HA's ring was about half a px wider than Vitro's, which left about 0.3 px of the current temperature's dot
off. Where do the half pixels come from: the card's padding, the dial's size rounding, the SVG's viewBox scale or the
info's line boxes? The `t-thermostat-removed-to-added` and `t-humidifier-removed-to-added` cases are left alone: the
maintainer is deciding how to handle them.

### How we got here: the ring

The earlier reading took the track's edges along one row. Batch 6's run (46932897871, at 6335496c3, before the few
cases' fixes) was read again, around the whole ring this time: along a ray every degree of the 270° track, the track's
coverage (`(luma - card) / (track - card)`, sampled every 0.05 px) gives the stroke's middle and width, and a
least-squares fit of the middles to `dr + dx cos t + dy sin t` gives the ring's center and radius. Card px, pixel
centers at +0.5 (**verified**, the strips; the script is `tools/vitro-parity/debug/state-control-ring.py`):

| Width | HA's center | HA's radius (its svg) | Vitro's center | Vitro's radius (its svg) |
|---|---|---|---|---|
| w150 | (112.50, 282.46) | 90.17 (199.0) | (112.50, 281.99) | 90.15 (199.0) |
| w324 | (243.27, 270.25) | 178.72 (394.4) | (243.00, 270.00) | 178.52 (394.0) |
| w498 | (373.25, 270.24) | 178.70 (394.4) | (373.50, 270.00) | 178.52 (394.0) |
| w672 | (504.25, 270.24) | 178.70 (394.4) | (504.00, 270.00) | 178.52 (394.0) |

`m-thermostat-climate-off` reads the same to 0.02 px. The strokes match (29.48 against 29.52 px, 14.70 against 14.90),
so anti-aliasing doesn't widen HA's ring: its radius is bigger. Its center is also a quarter px down, and a quarter
px right at w324 and w672 but left at w498. Three readings were weighed:

- **A wider stroke in GeckoView's rasterizer.** Ruled out by the strokes above.
- **The viewBox scaled into a snapped box.** If GeckoView drew the `<svg>` into its box with both edges rounded to
  device px, a 394.5 px box would still draw at 394 or 395. HA's 394.4 is neither, and a moved center with an
  unrounded size doesn't fit it.
- **HA's dial is 394.5 px, not 394.** This came from reading the layout.

HA's layout (frontend 20261125.1, **read**): `hui-thermostat-card` is a flex column, `.title` (8 + 32 + 8 px) over
`.container` (`flex: 1`, centering what it holds). A `ResizeController` sets the control's `max-width` to
`${container.clientHeight}px`. The control (`ha-state-control-climate-temperature`) has `width: 320px`, gets
`.container > * { padding: 8px }`, and below the large size its slider has `margin-bottom: -16px`. The slider's
`<svg>` is `width: 100%` with `viewBox="0 0 320 320"`, its track `r = 145` and `stroke-width: 24px`.

- `ha-card` has a 1 px border. GeckoView rounds a border's width down to whole device px (at least one), so at 1.5x
  it's one device px, 0.67 CSS px. The 312 px cell leaves the container 312 − 1.33 − 48 = 262.67 CSS px (394 device
  px).
- `clientHeight` is a whole CSS px, rounded: 263. The control is capped at 263 px, and its svg is 263 × 1.5 = 394.5
  device px. A border of 1 CSS px would leave 262 (393 device px, radius 178.08): HA's radius, 178.72, rules that out.
- Vitro took the same 394 px container and capped its dial there, a whole-px view: 394.
- The control (263 + 16 = 279 px) is centered in the 262.67 px container: its svg's box starts at (45.75, 72.75) in
  the card at w324 (the border, then (484 − 394.5) / 2 across and (394 − 418.5) / 2 + 12 down).
- GeckoView draws an outer `<svg>` from its box's origin rounded to a device px, at its box's size: from (46, 73),
  centered at (243.25, 270.25). At w498 the box starts at 176.25 across (HA's card is 497.8 CSS px; in Vitro's 747 px
  card the same .25 comes from (745 − 394.5) / 2), which rounds down to 176: center 373.25, left of Vitro's 373.5. At
  w672 it's 306.75, rounded up to 307: 504.25.

Every center and radius in the table is within 0.06 px of that (**verified**). That a box's origin rounds half up and
its size stays is inferred from these four widths, as the thermometer's rule was (`GeckoMiddleIcon`).

### How we got here: the small dial at w150

At w150 the control isn't capped: it's 150 − 1.33 − 16 = 132.67 CSS px wide, a 199 px dial at the small size, and
132.67 px tall with the slider's −16 px. Centered in the 262.67 px container, its box starts 65 + 8 = 73 CSS px into
it, 182.5 device px into the card. Vitro already put the dial's box there (FrameLayout's floored half, put back as a
0.5 px shift) and drew the ring there. GeckoView draws it from 183: the ring's 0.47 px.

The texts are HTML, not the svg, and don't round with it. The thermometer moved anyway, so the info's column was
checked against HA's dump. It holds an empty label (`min-height: 1.5em`, 21 px at the small size's 14 px), "Off"
(`.primary-state`, 36 px on a 57.6 px line) and the current temperature (22.4 px), 2 px apart: 105 CSS px in an info
104.67 px tall (the svg's 132.67, less 16 below and `margin-top: 12px`). Centered, the column overflows a sixth of a
px at each end. That puts "Off"'s content box at 163.63 and "17.5 °C"'s at 218.63 CSS px into the card. HA's dump has
163.80 and 218.80. At w324, the same reading gives the dump's 157.533 and 219.133 exactly.

The sixth of a px is flexbox. The column is a flex container (`flex-direction: column; justify-content: center`), and
an overflowing flex column shrinks its items before anything overflows. "Off" can't shrink (its minimum is its
content's height), and neither can the empty label (it's at its `min-height`). The current temperature's line is a
`.label`, though: `overflow: hidden` drops its automatic minimum to 0, and only its `min-height: 1.5em` (21 px) holds
it. It gives the 0.33 px, the column fits, and it starts at the info's top: 163.80 and 218.80 (**verified** against
the dump, to the 1/60 px it prints). Vitro centered the overflow. Its current line's baseline sat at 347.95 device px,
not HA's 348.2, and the thermometer's top (`GeckoMiddleIcon`) came out 330.27, which rounds to 330 where HA's 330.52
rounds to 331: the row.

### The dot

The dot is a zero-length dash on HA's ring, so it moves with it. Where HA's ring (above) and the half unit put it,
against the strips (**verified**):

| Case, width | HA's dot | On HA's ring | On Vitro's whole-px ring |
|---|---|---|---|
| `thermostat` w150 | (26.80, 310.67) | (26.84, 310.66) | (26.84, 310.16) |
| `thermostat` w324 | (73.35, 326.03) | (73.43, 326.08) | (73.40, 325.75) |
| `thermostat` w498 | (203.35, 326.03) | (203.43, 326.08) | (203.90, 325.75) |
| `m-thermostat-climate-off` w150 | (94.00, 194.23) | (93.85, 194.28) | (93.85, 193.78) |
| `m-thermostat-climate-off` w324 | (206.37, 95.27) | (206.28, 95.36) | (206.07, 95.33) |
| `m-thermostat-climate-off` w498 | (336.37, 95.27) | (336.28, 95.36) | (336.57, 95.33) |

w672 reads as w324. The few cases' leftover 0.3 px was the ring.

### The fixes

- `ThermostatDial.kt`, `GeckoDialBox`: HA's dial size (320 px at most, 16 px narrower than the card's content box, no
  more than the container's `clientHeight` rounded), its box's left and top in the container, and the half-up rounding
  GeckoView draws an svg's origin with.
- `ThermostatDial.kt`, `ThermostatDialView.setGeckoBox` and `updateGeometry`: the card hands the dial HA's box. The
  ring, its arcs, the dot and the thumbs are drawn from the box's origin rounded to a device px, at the box's fractional
  size. The info (its texts and the thermometer) sits in the unrounded box, centered on its middle (`infoCx`). The
  view keeps its whole-px bounds; without a box (the More-Info sheet) it draws in its own square as before. This
  replaces `centerShiftY`.
- `ThermostatDial.kt`, `GeckoInfoColumn` and `drawInfo`: an info column taller than the info shrinks its `.label`
  lines (in proportion to their heights, none under 1.5 em) before the rest overflows, centered.
- `GraphAndClimateCards.kt`, `ThermostatCardView.measureCard`: hands the dial its box from `GeckoDialBox`, and takes
  the size class from HA's dial size.

### Tests

| Test (`ThermostatCurrentLineTest`) | What it checks | Before the fix |
|---|---|---|
| `theRingIsDrawnFromHasSvgBoxRoundedToADevicePx` | w324: the track's middle crosses row 270 at 243.25 ∓ 178.76; w150: it crosses the card's middle column at 282.5 − 90.17 | right 421.54 for 422.01 |
| `theCurrentTemperaturesDotStartsHalfAUnitBeforeItsValueOnHasRing` | w324: the dot's centroid at (73.43, 326.08), on HA's ring, within 0.1 | y 325.77 |
| `theSmallDialsThermometerSitsWhereHaDrawsIt` | w150: HA's columns 71 to 79, and its ink centroid 342.67 down, within 0.2 | 341.83, a row high |
| `hasDialBoxComesFromTheContainersRoundedHeight` | `GeckoDialBox`'s arithmetic: 394.5, −0.25, 44.75, 199, 109.5, and the rounding | doesn't compile |
| `anOverflowingInfoColumnShrinksItsLabelLinesFirst` | `GeckoInfoColumn`: w150's 0.5 device px from the current line, the split, the floor | doesn't compile |

The w150 thermometer is compared by its centroid, not by its rows' ink box. The glyph's round top covers a quarter of
row 332 in both renders, 39 over the card in GeckoView and 49 under Robolectric, either side of the 40 the box takes.

"Before" is the base commit (ee169fac7) with the new test file, less the two tests that can't compile there.
`ThermostatCurrentLineTest` (7), `ClimateRangeTest` (16) and `NearClosedDeviceParityTest` (4) pass after the fix.

### What is unconfirmed

- The device run: whether `thermostat` and `m-thermostat-climate-off` pass at w150 with the ring and the thermometer
  moved, and whether the other thermostat cases (heating, heat/cool, the humidifier and the water heater,
  `s-thermostat-*`), which move by the same quarter px, still pass. Their w150 known entries stay until a run drops
  them (`--update-known`).
- The svg's rounding rule outside these four widths, and at a density other than 1.5x.
- A thermostat in a masonry column (no fixed height): the cap doesn't bind there, and the rounding moves nothing while
  the box sits on whole px. No case puts one at a fractional offset.
- HA's measured radius is 0.04 to 0.06 px under what a 394.5 px svg gives: within the method, not explained.

### How to reproduce

`gh run download 46932897871 -p 'vitro-parity-*' -D <empty dir>`, then, for a strip
(`vitro-parity-3/engines/engine-vitro/build/reports/vitro-parity-device/img/w324/thermostat.png`, and
`m-thermostat-climate-off.png` in `vitro-parity-5`):

```sh
python3 -I tools/vitro-parity/debug/state-control-ring.py <strip> 324 16 31 17.5   # thermostat: 16 to 31, 17.5 °C
python3 -I tools/vitro-parity/debug/state-control-ring.py <strip> 324 7 30 17.5    # m-thermostat-climate-off
```

HA's text boxes are in `vitro-parity-3/build/vitro-parity-device/b087/web.json` (sections 50 and 3: w150 and w324)
and `vitro-parity-5/build/vitro-parity-device/b029/web.json` (section 57: w150). The layout is HA's
`hui-thermostat-card.ts`, `state-control-circular-slider-style.ts` and `ha-control-circular-slider.ts` at 20261125.1.

## The media control's join button and the charts' Roboto (#1332, #1306, 2026-12-02)

### Question

Batch 6's run 46932897871 still failed two cases on the shape gate. `media-control` (no artwork) at w150 and w324 read
SSIM 0.49 and 0.50 (the gate is 0.50) and has done so since batch 5. `w498/s-history-graph-title-pressure` read 0.31,
the same as `w498/history-graph-two`, which has its own known entry. What differs, card by card?

### How we got here: the media control

- **Where the gate looks.** `debug/slot_ssim.py` ports `ParityGates.worstSsim` and prints the worst squares of one
  slot. It reads 0.48 and 0.49 here (the report's 0.50 and 0.49), and at both widths the worst square is the bottom-right
  corner: the join button (`mdi:speaker-multiple`), not the text. It shows squares where they start; since #3628 the
  report may have judged one with only a line's soft edge a few px over.
- **The glyphs, side by side** (white ink in the bottom row of each crop, device px, b032 of shard 8):

  | Width | Side | Play | Browse | Join |
  |---|---|---|---|---|
  | w672 | web / Vitro | 27 × 34 / 27 × 33 | 30 × 30 / 30 × 30 | 26 × 36 / 26 × 36 |
  | w324 | web / Vitro | 24 × 30 / 24 × 30 | 30 × 30 / 30 × 30 | **30 × 42** / 26 × 36 |
  | w150 | web / Vitro | 27 × 34 / 27 × 33 | 30 × 30 / 30 × 30 | 26 × 36 / **23** × 36 |

- **w324 is HA's cascade.** In the pinned frontend (20261125.1), `ha-icon-button.browse-media,
  ha-icon-button.join-media { --mdc-icon-size: 24px }` comes before `.narrow ha-icon-button { --ha-icon-button-size:
  40px; --mdc-icon-size: 28px }`. Both selectors are (0,1,1), so the later one wins for both buttons. Only
  `.narrow ha-icon-button.browse-media { --mdc-icon-size: 24px }` takes browse back to 24. The join button's icon is a
  slotted `<ha-svg-icon>` (`width: var(--mdc-icon-size, 24px)`), so it reads the button's 28 px: 42 device px, as the
  screenshot shows. Vitro gave join 24 px at every width (**verified** in the screenshots, **read** in the bundle).
- **w150 is a clip.** Play (56), browse (44) and join (44) don't fit a 150 px card's 130 px row, and HA lets them
  overflow. The existing test (`theEndButtonsOverflowAFullRowInsteadOfShrinkingTheStartOnes`) checked every parent up to
  the player but not the player. `player` was a plain `LinearLayout`, which clips its children to its padding, so the
  join icon stopped at the padding's edge, 3 device px short (**verified**: the glyph is 23 px wide and ends at x 200,
  the player's content edge, where HA's is 26 px and ends at 203).
- **And one more px at w150.** "Living Room" over "Speaker" put "Speaker" 1 px lower in Vitro, and with it the controls
  and the card's bottom (Vitro's card was 202 px, HA's 201). HA's name lines are 22.4 CSS px, 33.6 device px. GeckoView
  stacks them unrounded and snaps each baseline to the device px nearest its exact place: 23.8 px under each line's
  top, so 24 and 57.4 → 57, 33 apart, in a 67 px block. Vitro's `lineBox` rounded each line to 34 px (68 in all, second
  baseline 34 under the first). Measured from the ink: the lines' first rows are 32 apart on the web and 33 in Vitro,
  and their descenders 33 and 34 (**verified**). The shape gate leaves text out, so this isn't what failed it. It's still
  what HA draws.

### How we got here: the pressure history graph

- **Not the title.** An earlier lane listed this card as "a titled w498 card's title a row off". Vitro's "Pressure" is
  1 px high and its chevron 2 px high, but in run 46832386994 as well. The title is a text run (the gate skips it), and
  2 px sits within the gate's 1 CSS px shift steps. `slot_ssim.py` puts the worst square (0.34) on the y-axis labels at
  the bottom left.
- **The labels are a row off, the chart isn't.** Every grid line matches to 0.01 device px. The step lines' flat
  segments, which aren't snapped, match to 0.005 px, so ECharts placed every value at the same y on both sides. Only
  "1,017" and "1,014" draw a row lower in Vitro.
- **Which rule.** GeckoView draws a `textBaseline: 'middle'` label on row `floor(cy + 6 - s)`. Vitro's `MIDDLE_EM`
  models HA's woff2 Roboto, `s` = 0.0025, from run 46832386994's statistics graphs. Android's own Roboto steps at
  0.1986: its OS/2 typo metrics, 2146 up and 555 down, put the middle 1591 / 5402 em (5.30 px) above the baseline, where
  the canvas probe read 0.205. `debug/chart_labels.py` finds, for every unstretched chart of a run, the label centers
  that give Vitro's rows, and which rule then gives HA's:

  | Run | HA's page | Charts only one rule fits | Statistics label at 146.1 device px |
  |---|---|---|---|
  | 46832386994 (batch 5, before 6fbc2c08a) | HA's own Roboto faces | none (Vitro drew by 0.25 then) | row 152, woff2 (and 119.1 → 125, woff2) |
  | 46891349949 (exp/vitro, green) | the run's copies of HA's faces (6fbc2c08a) | 24 Android, 0 woff2 | row 151, Android, 7 of 7 |
  | 46932897871 (batch 6) | copies, held clock and animations | 51 Android, 0 woff2 | row 151 on 8 charts, 152 on 7 |

  The Android rule gives HA's rows on all 103 unstretched charts of batch 6 and all 39 of the green run. Vitro's rule
  gives them on 52 and 15. The label at 79.2 device px (52.8 CSS) lands on row 85 in every run, which rules out a 0.205
  step and fits 0.1986 (**verified**, the runs' screenshots).
- **What changed is the harness.** 6fbc2c08a (batch 5) added six `FontFace`s to HA's page at document start, with HA's
  own sources (`local("Roboto Regular")`, `local("Roboto-Regular")`, the woff2). They come after HA's, so every Roboto
  text and canvas takes them. From that commit on, HA's charts draw by Android's rule. Before it, the same emulator drew
  139 of 145 labels by the woff2's. Which file the copies resolve to (Android's by `local()`, or a face that fails and
  leaves the canvas on the next family, the system Roboto) isn't in the dumps. DOM text can't tell: 12, 14 and 16 px
  widths are identical in both runs and the 24 px titles' boxes have the same height, so both files share their
  advances and hhea. Either way the page drew labels by a rule its own faces don't (**verified** that the change
  follows the commit, **untested** which mechanism).
- **It explains `history-graph-two` too.** Its w498 labels are off the same way (`.+.+..+..`, Vitro lower), at the
  same SSIM 0.31. Its known entry stays until a run shows it.

### The fix

- **Media control** (`MediaControlCard.kt`): the join icon is 28 px in a `.narrow` player (`narrow && !veryNarrow`) and
  24 px otherwise. The player clips neither its children nor to its padding (only `ha-card` hides what spills). The
  name's lines stack as GeckoView stacks them (`lineBox(…, geckoBaselines = true)`).
- **`CssLineBoxSpan`** (`MarkdownRenderer.kt`) takes `baselineAbove`. In cumulative mode, each line's baseline then
  lands on the px nearest the line's exact top plus GeckoView's split (`geckoAbove`), and the line's box keeps the
  cumulative edges. `lineBox` (`HistoryGraphCards.kt`) passes it with `geckoBaselines`. Only the media control's name
  uses it. The logbook's dates keep `cumulative` alone, unchanged.
- **The harness** (`parity-extension/content.js`) adds no Roboto faces of its own. It loads HA's own faces as soon as
  HA defines them (a 50 ms timer until `document.fonts` holds them), and once they're in (or have failed), calls
  `resize()` on every `ha-chart-base`'s ECharts instance. That renders each chart again, so a chart that drew before
  the face arrived (6 of 145 labels in run 46832386994) draws with it. Vitro's woff2 rule stays.
- Tests that fail before and pass after:
  - `MediaControlCardTest`: `theJoinIconIs28PxOnlyInANarrowPlayer` (24 at w324 before),
    `thePlayerLetsTheEndButtonsDrawIntoItsPadding` (the player clipped to its padding) and
    `aWrappedNameStacksItsLinesAsGeckoViewDoes` (68 px before, 67 after, at 1.5x).
  - `CssLineBoxGeckoBaselineTest`: baselines 24 and 57 in lines of 34 and 33 (doesn't compile before).
  - `parity-extension.test.mjs`: no Roboto faces of the run's own, HA's faces loaded once defined, charts drawn again
    only after they load (4 fail on the old script).
  - `LogbookCardTest` still passes (the cumulative dates).

```sh
gh run download 46932897871 -p 'vitro-parity-*' -D <dir>
python3 -I tools/vitro-parity/debug/device-dump-read.py slot <dir> media-control 324     # its batch and section
python3 -I tools/vitro-parity/debug/slot_ssim.py <dir>/vitro-parity-8/build/vitro-parity-device/b032 13
python3 -I tools/vitro-parity/debug/chart_labels.py <dir>                # which rule each chart fits
python3 -I tools/vitro-parity/debug/chart_labels.py --statistics <dir>   # HA's rows at the statistics labels' centers
```

### What is unconfirmed

- No device run of this branch: the next one is the check (this machine's emulator is for the panel's lanes).
- That HA's own faces, loaded early, draw by the woff2 rule on every chart. Run 46832386994 says so for 139 of 145
  labels. If a run shows Android's rule on most charts again, the faces themselves resolve to Android's file, and
  `ChartView.MIDDLE_EM` should follow (0.294521 em; `chart_labels.py` shows it).
- That `resize()` redraws a chart's labels with the loaded face. ECharts renders the whole chart again on it, and
  GeckoView's canvas picks up a font set's new faces on the next draw (**read**).
- The `device-known.json` entries for these cases (`w150/media-control`, `w324/media-control`,
  `w498/history-graph-two`) stay until a run prunes them.

## Glance (#1310), the alert going unavailable (#1402) and the next prune, on batch 6 (2026-12-02)

### Question

Two glance cases, `m-glance-binary-sensor` and `m-glance-cover`, failed on exp/vitro's last green device run
([46891349949](https://github.com/GlassworksHQ/glassworks/actions/runs/46891349949), `9c2a30787`). Batch 6's
list-transitions lane had fixed `t-alert-available-to-unavailable` at 150 px. Does anything of either still fail at any
width? And which of the text families' known checks (#1109, #1110, #1128) can now leave `device-known.json` with evidence?

### How we got here

The first step was to read batch 6's own full run
([46917921912](https://github.com/GlassworksHQ/glassworks/actions/runs/46917921912), `1e915199b`, every shard) next to
the green one, before touching any code. Both runs' `report.json` files were downloaded into a fresh folder and read as
data: each card's verdict, its measures and its `stale` list.

| Card | exp/vitro (46891349949) | batch 6 (46917921912) |
|---|---|---|
| `w324/m-glance-binary-sensor` | match, ink 12.8%, SSIM 0.77 | match, ink 0.0%, SSIM 1.00 |
| `w672/m-glance-binary-sensor` | ink 16.2% (known) | match, ink 0.0%, SSIM 1.00 |
| `w150/m-glance-cover` | "Of" read as "Off" six times (known) | match, ink 10.5%, SSIM 0.74, no text problem |
| `w324/m-glance-cover` | ink 17.1%, cut "Office …" against HA's "Office…" (known) | match, ink 0.0%, SSIM 1.00 |
| `w672/m-glance-cover` | ink 17.6% (known) | match, ink 0.0%, SSIM 1.00 |
| `w150/t-alert-available-to-unavailable` | "Unavailable · …" cut against HA's "Unavailable", "·" and "1" missing (known) | match, "Unavailable · …" on both sides |
| `t-alert-available-to-unavailable`, w324–w672 | match | match |

Batch 6 had already fixed all three before this branch began. The glance icons sit at the device pixel GeckoView snaps
them to (`d49eea180`), which takes the ink to zero at w324 and up. Glance names no longer use the `ff` ligature
(`51fffd363`), which fixes "Of"/"Off" and "Office …". The alert's line cuts at `ha-tile-container`'s box (`a2513b0ee`)
with exact line boxes (`d562d8641`), at 150 px as everywhere else. The strips agree: at w150 both sides read
"Back Door / Unavailable · …" in the same place, and the glance cover's five columns cut "Of", "Op", "Clo" and "Un" alike.
So neither issue needed a code change. All 20 of #1310's known entries reported as stale on batch 6's run, every
check of each, `w150/glance`, `w150/glance-timestamp` and the `s-glance-*` entries included. That left the evidence a
prune needs.

### The emulator pass

`device.sh` on this Mac's emulator (`gw_devparity_api29`, API 29 `google_apis` arm64, `-gpu swiftshader_indirect`), with
a local edit to `lib/emulator.mjs` that restarts zygote alone (`setprop ctl.restart zygote`) for the app heap, since
`stop`/`start` takes this host's QEMU down (restored after each run). One attempt under `-gpu swangle_indirect` hung on that restart and QEMU then segfaulted on
the fallback reboot, so nothing was drawn.

**Run 1** (**verified** 2026-12-02): `--cases 't-picture-elements-*,layout-card-horizontal,layout-card-vertical,
m-glance-*,locale-fr-clock,clock-date,heading-badges,glance,glance-timestamp,s-glance-*,t-alert-*'`, 32 cases on 4 screens.
The compare failed on one card it doesn't list, `w498/m-glance-binary-sensor` (ink 16.6%, SSIM -0.03, region Δ0.19),
and `w150/glance` failed its listed `shape` (SSIM -0.12). Neither difference is the glance card's. In this
selection, `w150/clock-date` sits between them on the screen (slots 20, 21 and 22 of the first screen). Its 64 px clock
spills past a 150 px column on both sides, as HA's does, and Vitro draws that clock lower than HA (#1347, region Δ0.38–0.47 on batch 6
too). The failing squares are that spill: a digit's edge in the gutter right of the w498 card, and a letter left of
the w150 glance. On CI's full run the clock has other neighbors, and both glance cards match.

**Run 2** (**verified** 2026-12-02): the same without `clock-date` and `locale-fr-clock`, 30 cases (120 cards) on 3
screens. No card failed alone, and the compare passed. `device.sh --compare-only --prune-known` then dropped 28 entries,
every check of each card at its width, all of which also pass by a clear margin on batch 6's CI run:

| Issue | Entries pruned | Worst measure in run 2 |
|---|---|---|
| #1310 | `w150/glance`, `w150/glance-timestamp`, `w150/m-glance-cover`, `w150/m-glance-lock`, `w150/s-glance-columns-3`, `w324/m-glance-binary-sensor`, `w324/m-glance-cover`, `w324/m-glance-sensor`, `w324/m-glance-switch`, `w498/s-glance-*` (7), `w672/m-glance-binary-sensor`, `w672/m-glance-cover`, `w672/s-glance-show_name-true`, `w672/s-glance-title-empty` | `w150/m-glance-cover`: ink 10.5%, SSIM 0.74 |
| #1109 | `w150/t-picture-elements-*` (4, weight) | weight +3.4% on "74%" (gate ±8% for three glyphs) |
| #1110, #1338 | `w150/layout-card-horizontal`, `-vertical` (width, and their ink, region, shape and pending weight) | ink 0.4%, SSIM 0.90, weight -4.6% |
| #1110, #1116 | `w150/m-glance-switch` (width, weight) | width 0, weight +2.9% |
| #1128 | `w150/heading-badges` (width, pending weight) | width 0, weight +1.0% |

With these entries gone, `device-known.json` lists no #1310 check. `t-alert-available-to-unavailable` matched at every
width in both runs (SSIM 0.66 at w150 and w498, the same as on CI).

### What still holds

- **#1310:** nothing in the known list. The reporter closes it once a complete run matches every case it recorded.
- **#1402:** `w672/t-calendar-available-to-unavailable` (shape SSIM 0.57 on batch 6, under the 0.65 a stale check needs),
  and the to-do and shopping-list cases at every width (ink 59–64%, region Δ0.23). Those wait on a maintainer decision
  about GeckoView's `:has()` quirk, and this pass didn't touch them.
- **`clock-date` width (#1128) and `locale-fr-clock` width (#1110, #1128) stay.** Both fail on batch 6's CI run and on
  run 1: "10" draws 8.2% wider at w324–w672 on `clock-date`, and "08" 5.0–6.0% wider on `locale-fr-clock`, the latter
  unsettled on CI. They are the large clock's digits (64 px, `line-height: 0.8`), and the same cards carry the clock's
  vertical offset (#1347): Vitro's date line sits 16 CSS px lower than HA's in `clock-date` (web dump at 767.6 against
  Vitro's 784, card top 693.3). The plain `clock` card's "10" matches at every width. **Read**, from the dumps; the
  clock card's own lane owns both.

### How to reproduce

```sh
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<a port of your own> ANDROID_SERIAL=<the emulator>
tools/vitro-parity/device.sh --cases 't-picture-elements-*,layout-card-horizontal,layout-card-vertical,m-glance-*,heading-badges,glance,glance-timestamp,s-glance-*,t-alert-*' --out <dir>
tools/vitro-parity/device.sh --compare-only --prune-known --out <dir>
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*DeviceKnownTest*'   # 10 pass (2026-12-02)
python3 -m unittest discover -s tools/vitro-parity/test -p 'test_backfill_known.py'   # and test_affected, test_summary, test_report_issues: OK
```

## Text baselines from a row's unrounded top, in Gecko's app units (#1305, 2026-12-02)

### Question

The rows lane above put the entities card's rows at Gecko's unrounded heights and left two cases. One it caused:
`entities-special-rows-theme-primary` matched before and failed at 498 after, because three things drew a px high in
the glass theme's Inter (the button rows' "Run" and "Go" labels, the conditional entity row's "Porch Lamp", the
buttons row's chips). The other was `entities-secondary-info`, SSIM 0.45–0.48 at every width, where three secondary
lines sat a px off and no one snapped offset seemed to give the web's ink. What rule does Gecko use, and can both row
paths (the one-view `EntityRowView` and the row of views `EntityRowViewTest` holds it to) follow it together?

### Before

The rows lane's last local run, at this lane's base (7341b0502: its code, then its note and known list), on
`gw_devparity_api29`:

| Case | 150 | 324 | 498 | 672 |
|---|---|---|---|---|
| `entities-special-rows-theme-primary` | match, SSIM 0.55 | match, 0.56 | **SSIM 0.45** (known: weight, "pending") | match, 0.56 |
| `entities-secondary-info` | SSIM 0.48 | borderline 0.48 | SSIM 0.45 | borderline 0.48 |

The glyphs' ink (`tools/vitro-parity/debug/text_ink.py`) at 498, Vitro against the web: in the glass theme "Run", "Go",
"Porch Lamp" and both chip labels 1 px high, the rest in place; in `entities-secondary-info` the second, third and
seventh secondary lines 1 px high, "Desk lamp" 1 px low, the script's "Run" and the sensor's "12.4 °C" 1 px high. The
same offsets at 150, 324 and 672: the glass theme's case only crossed the shape gate at 498. The Roboto twin,
`entities-special-rows`, had its chips 1 px high at every width and passed.

### How we got here

**Read the boxes, not the ink.** The rows lane judged by the glyphs' first ink row, and in `entities-secondary-info`
that mixes capitals ("Off"), ascenders ("switch.coffee_maker", "3 hours ago") and figures ("65%"), whose ink starts at
different heights over one baseline: that is why "no one snapped offset gives it". The dumps' text boxes are better
evidence. Gecko's box for a line of text is its content area, the font's ascent and descent in whole device px (26 px
for 14 px Roboto at 1.5, 20 above the baseline; 25 for Inter, 20 above), at the unrounded position layout gave it. So
the box's top plus the ascent is the baseline before it's snapped (`tools/vitro-parity/debug/text_boxes.py` prints
the boxes). In `entities-secondary-info` at 498 the names lie at 48.8, 128.0, 207.2, 286.4, 365.6, 444.8 and 524.0 px
(under the card's top) and the secondary lines at 82.4, 161.6, 240.8, 320.0, 399.2, 478.4 and 557.6: each 79.2 apart,
and each drawn on the nearest px (49, 128, 207, 286, 366, 445, 524; 82, 162, 241, 320, 399, 478, 558). Vitro drew
"Desk lamp" at 287 and the secondaries at 161, 240 and 557: every miss is a place where rounding the web's exact
baseline and centering in Vitro's whole-px row land on different px. **Verified** against all fourteen texts.

**`.info` is two 22.4 px lines.** With the rows 79.2 px apart from 25 px down (the 1 px border and the 16 px padding),
the names' exact baselines are 23.8 px into each row and the secondaries' 57.4: two 33.6 px line boxes stacked from the
row's top (67.2 px, the row's own height), Roboto's ascent and half its leading into each (20 + 3.8). The end of the
row (the script's Run, the sensor's state) is one such line centered in the row: 40.6 px in. `TwoLineLabels` placed
the lines at Chromium's 16.5 and 50.1 px from its whole-px top (Chromium's `.info` metrics, 3 + 16 + 6.39 + 16 +
3.39), which lands on the other px in three rows of seven.

**The same rule for a 40 px row, and why only Inter showed it.** A line centered in a row whose top is unrounded has
its baseline at `top + (H − L) / 2 + (L − a − d) / 2 + a`, with the ascent `a` and descent `d` rounded as Gecko rounds
them. In Roboto (`a` 20, `d` 6) a 40 px row puts it 37.0 px in, a whole px, so the row's fraction rounds the same way
as the row: nothing to see in the default theme. In Inter (`a` 20, `d` 5) it is 37.5 px in, so the baseline lands
on the px under the whole row's centering whenever the row's top lies at or below its px (a fraction from 0 to under a
half), and centering puts it a px high. The conditional row's top is 388.5 px down the card in Gecko, its name's
baseline at 426.0. Vitro's float column had it a hair under that (the icon rows above it 60.568 px each, not 60.575: 388.47,
computed), laid it out at 388 and centered the name on 425: "Porch Lamp" a px high.

**App units decide the halves.** The glass theme's chips gave a baseline at exactly 503.5 px (box 485.5, ascent 18),
and the web drew it at 504. A float model of the same rows lands a hair either side of a half: the rows lane's icon row
was 60.58 px where Gecko's is 60.575, and its text sat 37.79 px in where the web's box (115.975 + 20 = 135.975 from the
row at 98.2) puts it 37.775 in. Gecko lays out in app units, 60 to a CSS px (40 to a device px at 1.5), and halves
with integer division: the Inter icon row is 2423 units, its 1344-unit line (22.4 px) starts (2423 − 1344) / 2 = 539
units down, not 539.5, and its baseline 172 + 800 units under that: 1511, 37.775 px. The x-height is in app units
too: `nsFontMetrics` rounds Inter's 11.46 px to 459 units, and `vertical-align: middle` puts the icon's top
(459 + 1440) / 2 = 949 units over the baseline, which makes the line box 972 + 491 = 1463 units and the row 2423 (in
Roboto, 444 units, 942 over, a 1450-unit line and a 2410-unit row, 60.25 px). With every height in app units the
column's tops are Gecko's exactly: the buttons row at 460.5 (98.2 + 4 × 72.575 + 72), its chips' labels (on a 1050-unit
1.25rem line, 720 + 85 units into it, centered in the 1920-unit chip) at 503.5, which snaps to 504. **Verified** on
the web boxes of both glass and Roboto cases.

**A pill's label lies on the name's baseline.** The web's "Run" and "Hall Lamp" boxes both start 115.975 px down, so
the label Web Awesome centers in its 32 px pill, which the row centers, ends on the same exact baseline as the name.
Android centered the label in the pill's whole-px box, a px higher in Inter. The pill itself stays where Gecko snaps
its box (`(2423 − 1920) / 2` units into the row); only its label moves, on its top padding.

**Both row paths together.** The rows lane gave `EntityRowView` the icon rows' rule alone and broke
`EntityRowViewTest`'s pixel match with the row of views in five cases, so it took it back. Here the rule lives in one
place (`GeckoSnap.centeredBaseline`) and both forms call it from the row's exact top: the one-view row keeps that
top's fraction (in app units) and places its name and a one-line state on the snapped baselines every time it places
them (a new state lays the row out on its own, without the column); `EntityRowLayout` moves its name, state and
`ha-button` labels the same way, after its own layout too. A new test draws Inter rows at unrounded tops both ways:
the pixels match on Android 8, 10 and 14, and the text moved (38 px into each row, where centering put it at 37;
Android 8 has no Inter and stays in Roboto, at 37).

**Then the icons and toggles.** With every text on the web's px (the first after-run), `entities-secondary-info`'s SSIM
didn't move: 0.48, 0.48, 0.45, 0.48. Its strip's diff outlined each row's state badge icon and toggle instead. Gecko
centers the 40 px badge (its 24 px icon 8 px in) and the 20 px toggle in the 67.2 px row from its exact top, and draws
each at the nearest px: the icon (2688 − 1440) / 2 = 624 app units (15.6 px) in, the toggle 744 (18.6 px). Centering in
the whole-px row floors those: the icon was a px high in the rows whose fraction put 15.6 past a half (the first,
second, sixth and seventh; the fifth, its icon 356.4 px down the column, reads a px high in the ink too, where Gecko's
antialiased edge crosses the threshold on the next row), the first toggle a px high (drawn at 42 where Gecko's 42.6
rounds to 43; the others land on their px). **Read** from the first after-run's ink in the icon and toggle columns, the
rule checked on the four toggles and six icons it predicts. In a 40 px row both land on whole px from any top, so only
taller rows change.

**A mistake on the way.** A pill's label moved by its top padding had no layout for the rest of the pass:
`TextView.setPadding` drops it until the next measure, and the test's second layout pass, which settled the column's
offset, set a new padding and left the label with a baseline of -1. The label is measured again in its box right after
(`baselineAt`).

### The fix

- `GeckoSnap` (`cards/GeckoSnap.kt`, new): app units per device px, a position's snapped px (a half down the page),
  a line's baseline in its line box (`baselineInLine`, the ascent and descent from
  `CssLineBoxSpan.geckoAscentDescent`, split out of `geckoAbove`), a centered line's snapped baseline
  (`centeredBaseline`), and `TextView.baselineAt`, which moves a text (or, for one with its own fill, its text inside
  its box) onto a baseline.
- `SpecialRows.IconRowLayout`: the row's height in app units (`haIconLineAu`: the x-height and the icon's middle
  rounded and halved as Gecko does them), its texts, pills and icon placed from them, and a pill's label on the name's
  baseline.
- `SpecialRows.ChipsRow`: the buttons row as a `FractionalHeight` of whole px whose chips' labels are snapped from its
  unrounded top.
- `EntityRowView.placeAt`: the one-view row keeps its unrounded top's fraction and puts its name and a one-line state on
  the snapped baselines whenever it places them.
- `EntityRowLayout.placeAt` (`CoreCards.kt`): the same for its name, its state (`value`), its `ha-button` labels
  (`RowButtonLabel`, `EntityRowControls.kt`) and its two lines (`TwoLineLabels.snap`: two lines of half the box each,
  from the row's top), again after a layout of its own.
- Both row forms put the state badge's icon and the toggle at the px nearest their centered, unrounded tops
  (`GeckoSnap.centeredTop`).

Tests: `EntitiesColumnTest.inInterAButtonsLabelAConditionalRowsNameAndTheChipsLieOnTheBaselinesGeckoSnaps` (the glass
theme's baselines, the pill's box), `twoLineRowsPutTheirNamesSecondaryLinesAndEndsOnTheBaselinesGeckoSnaps`
(`entities-secondary-info`'s fourteen lines, its Run, its state, its seven icons and five toggles),
`anIconsLineBoxIsTheStrutAboveAndTheIconBelowInRobotoAndInInter` (now to the app unit: 36.25 and 36.575 px), and
`EntityRowViewTest.interRowsAtUnroundedTopsDrawAsTheirViewsDidOnGeckosBaselines` (the two row forms in Inter, pixel for
pixel, on Gecko's baseline). The three new ones fail at 7341b0502 (Run 134 and Go 207 for 135 and 208; "Desk lamp" 286
for 285; an Inter row's text 37 px in for 38) and pass here.

### Result

Two local device runs on `gw_devparity_api29`, **verified** 2026-12-02. The first (7ae7d4f9e, the texts alone) drew the
entities family and a regression set (every `tile*`, `glance*`, `button*`, `logbook*`, `s-logbook-*`, `mushroom-*`,
`entity-filter*` and `route-entities-*` case: 739 card-widths). The glass theme's case matched again at every width,
and every text in both cases had its ink on the web's px, but `entities-secondary-info` kept its SSIM: its icons and
toggles were the rest. The second (with them) drew the entities family, the entity filter and the logbook again:
399 of 400 card-widths match, the one open being "Hal" / "Hall".

| Case | 150 | 324 | 498 | 672 |
|---|---|---|---|---|
| `entities-special-rows-theme-primary` | match, 0.86 (0.55) | match, 0.86 (0.56) | match, 0.79 (**0.45**) | match, 0.86 (0.56) |
| `entities-secondary-info` | match, 0.86 (0.48) | match, 0.85 (0.48) | match, 0.78 (0.45) | match, 0.85 (0.48) |
| `entities-nested-conditional` | "Hal" / "Hall", as it was | match | match | match |

Elsewhere nothing moved by more than 0.02 but upward: `entities-timestamp` and `m-entities-alarm` at 150 (0.90 and
0.93 to 1.00, their wrapped states' rows) and `s-row-entity-sensor-secondary_info-last-changed` at every width (0.94
to 1.00). The regression set's tiles, glance, buttons, Mushroom cards and logbook are as they were (`tile-timer`
unsettled, its clock moving; `tile-state-content-weather` at 150, #1309). `device.sh --prune-known` on the second run
took out the checks both runs pass by a clear margin: `entities-secondary-info` at 150 and 498, the glass theme's
weight at 498 (the "pending" entry the rows lane added for its regression), and `entity-filter` at 150 and 498 and
`entity-filter-header-toggle` at 150 (SSIM 0.77 to 0.97 in both runs). The glass theme's region check at 150 (#1305)
stays: the run doesn't call it stale.

What's left: "Hall" (#1070, text advances). The state badge icon in a two-line row whose exact top's fraction puts it
0.4 px under a px reads a px high in the ink (Gecko draws the SVG where it falls, antialiased, where Vitro draws it
on whole px); the shape gate doesn't see it.

### How to reproduce

```sh
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*EntitiesColumnTest*' --tests '*EntityRowViewTest*' --tests '*CoreCardParityTest*'
python3 -I tools/vitro-parity/debug/text_boxes.py <device.sh --out> entities-secondary-info 498   # exact baselines, both sides
python3 -I tools/vitro-parity/debug/text_ink.py <device.sh --out> entities-special-rows-theme-primary 498
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 'entities*,s-entities-*,m-entities-*,locale-*-entities,s-row-*,entity-filter*,logbook*'
```

## The island spill's cost: a crop, a reused bitmap, an encode off the main thread (batch 7 review, 2026-12-02)

### Question

An independent review of batch 7 found that the spill under an island's card (the section "Island cards: Inter in the
page, and the spill under the card") cost too much on the main thread. Every render, up to 10 a second, allocated an
ARGB bitmap as big as the island, drew the spilling cards into it in software, ran `sameAs`, then PNG-encoded it,
base64-encoded it, put it in a `JSONObject` (which escapes every `/`), turned that into a string and then UTF-8 bytes:
five copies of a string of about 1 MB. Islands whose card is opaque paid too, since the old `letsThrough()` skip had been
taken out for #1221. A 1440 × 2000 island allocated 11 MB, an `OutOfMemoryError` wasn't caught, and the bridge's
queue was capped at 512 messages, not at a number of bytes. Can the spill keep HA's paint order (under the island's
card) and cost a fraction of that?

### How we got here

- **Where the pixels can show.** HA paints the earlier card's spill first and the island's `ha-card` over it. The
  pixels can only show where the island's page leaves them open, so only that part needs drawing. Two things bound it:
  the planned cards' extents, clamped to the island (a tile running 50 px into a 150 px island needs a 50 px wide
  bitmap), and the island's card.
- **Do an opaque card's corners matter?** Yes. An opaque `ha-card` hides the spill except outside its rounded corners,
  where HA shows the earlier tile past the curve (and anywhere outside the card's box). Dropping them would be a
  difference of a few pixels at each corner a spill reaches. Keeping them is cheap: the crop shrinks to the corner
  squares, so a tile entering an opaque island from the left costs a strip about 13 px wide (8 CSS px corners at 1.5x,
  plus one antialiased pixel), not the island. A spill that reaches no open part draws and allocates nothing, and its
  card can move without a render (`check()` skips it).
- **Who knows the card is opaque?** Not Vitro. The theme reads Bubble Card's empty `ha-card` as the opaque card color
  (#1221). That misreading is why the old skip went, and bringing `letsThrough()` back would break #1221 again. The page
  knows, so it says so: `cover`, sent once the card has drawn and again whenever it changes. A box goes with it only
  when the page is sure: one solid `rgb()` or alpha-1 color, `background-clip: border-box` (so the border doesn't let the
  spill through), no background image, transform, clip-path or mask, px radii only, and nothing translucent (opacity,
  filter, blend) between the `ha-card` and the page. Anything else says "no box", and the panel draws the whole spill,
  as before. The page checks again after each update, the theme, card-mod's styles, stack-in-card's late
  `background: transparent`, and 0.5, 1.5 and 4 s after the card settles. Until a page says anything, it gets the
  whole spill. Wrongly saying "opaque" would lose pixels, and wrongly saying "not opaque" only costs a render, so every
  doubt goes to "not opaque".
- **Off the main thread without a race.** The main thread paints into one scratch bitmap and compares it with the last
  one sent. When they differ, the two swap: the encoder reads the sent one, and the main thread never paints into a
  bitmap the encoder holds. Only one encode runs at a time. A newer spill waits for it and is encoded next. A result
  older than what the page should have (a `generation` counter) is dropped, so a stale PNG can't land after a newer
  spill or a "no spill". The encode builds the bridge line as bytes directly (base64 needs no JSON escaping), so the
  PNG's text is copied once, not five times.
- **One spill per bridge.** The bridge's queue now keeps a coalescing message once per type (`VitroIslandServer.Outbox`):
  a newer spill takes the place of the one still waiting, at its position, and so does a "no spill". A page that reads
  slowly holds at most one spill line, and the count cap still drops a page that reads nothing.

### The fixes

| Finding | Fix | Where |
|---|---|---|
| A bitmap the island's size each render | Cropped to the planned cards' extents, clamped to the island, and to the parts an opaque page card leaves open. The page places it at `x`, `y` | `IslandSpill.paint`, `opens`, `piece`, `crop`; the page's `spill` handler (`left`/`top`) |
| A new bitmap each render | One scratch bitmap, reused (`reconfigure` when it is big enough), swapped with the sent one; never one the encoder holds, and never recycled while it is out (`release`, `encoded`) | `IslandSpill.target`, `render`, `encoded` |
| PNG, base64 and JSON on the main thread | On one background thread (`IslandSpill.encoder`), from a bitmap the main thread leaves alone; the line built as bytes | `IslandSpill.encode`; `WebIslandCardView.spillLine`, `NO_SPILL`; `VitroIslandServer.Line` |
| Uncaught `OutOfMemoryError` | Caught at the allocation, the draw and the encode: no spill, reported once, and that island's spill stops. A crop past 1440 × 720 px (`MAX_SPILL_PIXELS`) is no spill, reported once | `IslandSpill.render`, `encode`, `paint`, `fail` |
| Opaque islands paid too | The page's `cover`: under an opaque card, only the rounded corners and what lies outside its box are drawn; nothing when the spill reaches neither | the page's `vitroCoverOf`/`vitroReportCover`; `WebIslandCardView` `cover` handler, `coverOf`; `IslandSpill.setCover` |
| Megabytes queued for a slow page | The newest spill only, per bridge | `VitroIslandServer.Outbox` |
| A full-screen page's pin never answered | Its page never pins (`VITRO_FILL`: no overflow), and the panel answers any pin with 0 | the page's `reportSize`; the `resize` handler |
| A pin with no page view never answered | Answered with the reach the page has now, and the asked one kept for when a view comes | the `resize` handler |
| `feedCard` measured before Lit rendered | Measured after the card's `updateComplete` and the next frame, once per frame, read again if an update came meanwhile, and only for min-content or an inline island (a full-screen one has no overflow) | the page's `vitroAfterUpdate`, `resizeMeasure` |
| Inter read twice | The island server takes its bytes from Inter's own buffer (`Inter.fileBytes`); the file is read once | `core/.../ui/Inter.kt`; `VitroEngine.islandServer` |

On "only when overflow is wanted": an inline island's card can start running past its end on any state change, without
`#mount` resizing, so every inline island still measures after an update. After `updateComplete` and a frame, that
measurement is the frame's own layout (`getBoundingClientRect`, `scrollWidth`), not an extra one. The forced layouts of
the min-content measure run only when a container asked for it.

### Tests

Run on macOS (`./gradlew :engine-vitro:testDebugUnitTest --max-workers=2 --tests …`, **verified** 2026-12-02), all
passing: `IslandSpillTest` (19), `HardwareRedrawTest` (27), `IslandOverflowTest` (10), `IslandSessionsTest` (35),
`VitroIslandServerTest` (38), `VitroEngineTest` (84), `IslandHassContractTest` (4, which runs `island-hass.test.mjs`
under node).

| Test | Checks | Before the fix |
|---|---|---|
| `IslandSpillTest.theSpillIsCroppedToWhereTheCardsReachAndThePageIsToldWhere` | a 200 × 40 tile 30 px down: a 100 × 40 bitmap, `y` 20 CSS px | doesn't compile (`crop`) |
| `IslandSpillTest.underAnOpaquePageCardOnlyItsRoundedCornersAreDrawn` | whole reach before the page says; a 13 × 100 strip under 8 px corners; nothing under square ones; whole again when the card lets it through | doesn't compile |
| `IslandSpillTest.aRenderWithNothingToShowAllocatesNoBitmap` | an opaque square page card: no allocation, no render, no encode across redraws | doesn't compile (`allocations`) |
| `IslandSpillTest.eachRenderPaintsIntoABitmapItReuses` | six different spills, two bitmaps | doesn't compile |
| `IslandSpillTest.theEncodeRunsOffTheMainThreadOnABitmapTheMainThreadLeavesAlone` | nothing sent until the encoder runs, off the main thread; one encode at a time; a stale result dropped, the newer one encoded | doesn't compile (`encoder`) |
| `IslandSpillTest.aHeapWithNoRoomForTheBitmapShowsNoSpillAndIsReportedOnce` | an `OutOfMemoryError` at the allocation: no spill, one report, the island not failed | doesn't compile (`allocate`) |
| `VitroIslandServerTest.aBridgeKeepsOnlyTheNewestSpillItHasntWritten` | 100 spills between two messages: three queued, the 100th written in the first spill's place; "no spill" replaces one; a page that reads nothing is still dropped | doesn't compile (`Outbox`) |
| `IslandOverflowTest.aFullScreenIslandAnswersAPinAndItsPageNeverPins`, `aPinIsAnsweredWhenTheIslandHasNoPageViewAnyMore`, `aStateUpdateIsMeasuredOnceTheCardHasDrawnIt` | the pin answers, `VITRO_FILL`, `feedCard` calling `vitroAfterUpdate` | fail (by reading the old handler and page) |
| `VitroEngineTest.theIslandsInterIsTheCopyTheCardsTypefacesRead` | Inter's file read once for the cards and the island server | doesn't compile (`fileBytes`) |
| `island-hass.test.mjs`: "a state update is measured once the card has drawn it" | a card whose update lands 120 ms after its hass: the overflow it then has is reported | fails on the old `feedCard` (**verified**: the built module with only that line put back) |
| `island-hass.test.mjs`: "a page tells the panel … only when it can be sure" | without `getComputedStyle`, the page says "no box", once | new |

The base wasn't run as a whole. The "before" column above is what the old code can't compile or do.

### What is unconfirmed

- No emulator or device run: this machine's emulator lock was held by another lane. The island cases to watch on the
  next device run are `x-sections-island-*`, `x-layout-card-island-*`, `s-bubble-*` and `clock-weather-card`.
- That GeckoView's computed styles for a card-mod `background: none` reach the page before its last cover recheck. If a
  card-mod style lands later than 4 s after the card settles, without an update, the panel would keep drawing corners
  only until the next update. `x-sections-island-cardmod-*` on a device run would show it as a missing tile under the
  lock.
- That `Bitmap.reconfigure` reuses the scratch bitmap on Android 10's Skia as it does under Robolectric.

## mini-media-player's bar and the held clock (#1297, 2026-12-02)

### Question

#1297 ("mini card in an island draws far different shapes than HA") had one case left open: `w498/mini-media-player`.
It came out **unsettled** on exp/vitro's green device run
([46952727794](https://github.com/GlassworksHQ/glassworks/actions/runs/46952727794), `6af92720d`), so the reporter
couldn't judge it. The case is a HACS card (mini-media-player 1.16.12, `artwork: cover`) in a Vitro island. Which side
moved, where, and why only at 498 px?

### How we got here

All 12 artifacts of the green run were downloaded into a fresh folder. Shard 9 drew the case on screen `b033`, a screen
of 24 cases: the media control, mini-media-player and 22 Mushroom and Bubble cases.

- **The web side moved, and only on that screen.** `b033/web.json` says `stable: false` after 67.8 s and lists
  `moving: [39, 71, 74, 76]`, while `vitro.json` held still in 25.4 s. Slot 39 is `w498/mini-media-player`. The other
  three are `w150/mushroom-entity-timestamp`, `w150/mushroom-fan` and `w150/mushroom-light-horizontal`, and all four
  came out unsettled. `w150/mini-media-player` (slot 63) held still and matched.
- **Where, in the last two screenshots.** The per-slot log said `b033 web: slot 39 moved within (361, 67)–(365, 71) px
  of its 746×193`. That is a 4×4 device px patch at the top of the "l" in "Placeholder" on the info line, not the
  progress bar. The three Mushroom cards moved in the same pair of screenshots.
- **The other runs.** Four device runs of batch 6
  ([46908809976](https://github.com/GlassworksHQ/glassworks/actions/runs/46908809976),
  [46917921912](https://github.com/GlassworksHQ/glassworks/actions/runs/46917921912),
  [46932897871](https://github.com/GlassworksHQ/glassworks/actions/runs/46932897871) and
  [46938322943](https://github.com/GlassworksHQ/glassworks/actions/runs/46938322943)) put the same screen, with the same
  cases, on shard 9. In all four, `b033` held still on both sides in 29–52 s, and mini-media-player matched at 150 and
  498 px. The green run's head is batch 6 merged into exp/vitro, so the harness was the same.
- **But the bar never agreed.** The orange progress bar's right end in slot 39, read from each run's `web.png` and
  `vitro.png` (bottom rows of the slot, **verified** 2026-12-02):

  | Run | Web (GeckoView) | Vitro (island) |
  |---|---|---|
  | 46908809976 | 462 | 462 |
  | 46917921912 | 462 | 462 |
  | 46932897871 | 463 | 462 |
  | 46938322943 | 463 | 462 |
  | 46952727794 (unsettled) | 464 | 462 |

  Vitro's bar ended at the same pixel every time, while HA's wandered over three. HA's media control
  (`media-control-playing`) differed between runs the same way (a max Δ of about 120 at its bar's end). Its gates
  absorbed that, so it never showed.

That pointed at the held clock rather than at the card. Both cards compute their position as `media_position` plus the
time since `media_position_updated_at` (mini-media-player's `get progress()`: `Date.now() - new Date(updatedAt)`), and
recompute it every second on a `setInterval` (mini-media-player's `trackProgress`, HA's media control `_tick`). The
held clock (the parity extension's `holdClock`, and the island's `vitroHoldClock`) gives each read 1 ms more than the
one before, up to 999 ms. That way a chart's request and its axis never read the same millisecond, and the second never
changes. So the position depends on **how many times the page has read the clock**.

**Desktop Firefox against the fake** (`debug/firefox-held-clock.mjs`, the run's own content script installed as a
temporary add-on, `b033`'s 24 cases on one Sections view, 1.5 dppx, **verified** 2026-12-02):

| | HA media control position | mini-media-player bar end, w498 | mini-media-player bar end, w150 |
|---|---|---|---|
| 2 s | 152.075 s | 308.17 CSS px | 92.27 |
| 30 s | 152.343 s | 308.72 | 92.43 |
| 60 s | 152.643 s | 309.30 | 92.62 |
| 90 s | 152.951 s | 309.95 | 92.80 |

HA's page read the clock about ten times a second, so it crept 951 ms in 90 s. At 498 px the bar's 729 device px stand
for 245 s, about 3 device px a second, so the bar grew 2.85 device px and crossed a pixel about every 30 s. At 150 px it
grew 0.86 px, under one pixel. A page of mini-media-player alone (what an island holds) read the clock about 3 times a
second (bar end 308.10 → 308.22 between 10 s and 40 s), and Vitro's own clock stood 1 ms past the instant. So HA's page
drew the bar 1 to 2 px further than the island did (more on a longer screen), and on a screen that took long to settle
the bar could step between the run's screenshots. That is the 462/463/464 above, and why only w498 is affected. The
green run's web screen ran 67.8 s, the longest of the five, and ended at 464.

**What it isn't.**

- **A breakpoint.** mini-media-player sets `break` below 390 px (`computeRect`: `width + 2·left < 390`). That changes
  the w150 layout, not w498's. **Read**, `mini-media-player-bundle.js` 1.16.12.
- **The info line scrolling.** The marquee only runs with `info: scroll` (`computeOverflow`), which the case doesn't
  set, and the strips show the line still. **Read**.
- **A late image.** The `cover` artwork is the same on every capture of both sides, and the runs' diffs of the slot
  outside the bar are anti-aliasing (max Δ 6). **Verified** from the five runs' PNGs.

**Not explained.** The 4×4 patch on the glyph, and the three Mushroom cards that moved in the same pair of screenshots,
are low-amplitude changes (the five runs' web captures differ from each other by Δ ≤ 6 on text everywhere). They hit
non-island cards with no clock in them. They look like screen-wide noise on that one GeckoView screen, not this card.
The bar creep is what made this card's capture differ run to run, and it can step between screenshots. Whether the
creep's repaints are also what kept `b033`'s web screen from three identical screenshots in a row there is
**untested**: the run keeps no earlier screenshot to compare.

### The fix

A timer's tick reads the end of the held second. The held clock still creeps 1 ms a read, except inside a
`setInterval` callback, which always reads the instant plus 999 ms and counts no read. Vitro's own cards read the same
999 ms. Every side then draws a playing media player's position at one place on every tick, however many cards share
the page.

- `engines/engine-vitro/src/androidTest/assets/parity-extension/content.js` (`holdClock`): the `ticking` count, and
  `setInterval` wrapped so its callbacks run with it set.
- `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/WebIslandCardView.kt` (`ISLAND_HELD_CLOCK_JS`):
  the same for the island page. `heldClockScript` now writes the screen's instant (`VitroClock.instant()`), so the
  island's clock starts where HA's page starts.
- `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/VitroClock.kt`: `HELD_TICK_MS = 999`, `hold(instant)`
  (Vitro reads instant + 999 ms, pages start at the instant), and `instant()`.
- `engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/device/DeviceParityRun.kt`:
  `VitroClock.hold(frozenAt)` replaces `freeze(frozenAt + HELD_PAST_MS)` (1 ms). A time HA floors at a whole second
  still floors the same on both sides: tile-timer's instant + 12:34 reads "12:33" at 999 ms as at 1 ms.

Reads outside a tick still creep, so a chart's request and its axis still differ. HA's history graph redraws on its own
`setInterval` (every 10 s to 5 min, `_setRedrawTimer`), so its axis then reads 999 ms, later than its request, as on a
live clock.

With the fix, the same Firefox run held mini-media-player's bar at **310.03** CSS px (w498) and **92.83** (w150) from
2 s to 90 s, on `b033`'s 24 cases and on a page of the card alone (**verified** 2026-12-02).

**What it leaves.** HA's media control still creeps, about 4 ms a second instead of 10 (152.065 s at 2 s, 152.426 s at
90 s). Its tick asks for a Lit update, and the render that update runs reads the clock again outside the callback.
Holding the microtasks a tick sets off would cover that too. It wasn't done here because that case matches.

A dead end: having the capture's probe (`freeze`) settle the clock at 999 ms. HA's page would follow, but an island
page has no probe. Its mini-media-player only redraws on its next tick, up to a second later, and Vitro takes two
identical screenshots 400 ms apart, so it could capture the island before the bar moved.

### Tests

They fail before and pass after:

- `tools/vitro-parity/test/parity-extension.test.mjs`: "a timer's tick reads the end of the instant's second every
  time…" (four ticks with 300 reads between each read 152.999 s, where the old clock crept) and "a tick counts no read…".
  Both fail on the base `content.js`; 16 of 16 pass (WSL, node 24, 2026-12-02).
- `IslandHeldClockTest`: the node case "a timer's tick reads the end of the instant's second, and counts no read" fails
  on the base `ISLAND_HELD_CLOCK_JS`, and `aHeldScreenStartsItsPagesAtTheInstantAndVitroWhereTheirTimersReadIt` doesn't
  compile before (`VitroClock.hold`). 4 of 4 pass, none skipped (Gradle in WSL, `--max-workers=2`), and
  `:engine-vitro:compileDebugAndroidTestKotlin` builds.

### What is unconfirmed

- No device run of this branch. The next run of exp/vitro with it is the check: `w498/mini-media-player` should match,
  with the bar's end on the same pixel on both sides.
- That the bar's step was what kept `b033`'s web screen moving on the green run. The glyph patch and the three
  Mushroom movers may be a separate, intermittent GeckoView effect. If a run shows them again with the bar held, that's
  a capture question for the whole screen, not #1297.
- That HA's own code is untouched in what it shows. Every `setInterval` on HA's page now reads 999 ms: its clock card,
  timers, relative times and the history graph's redraw. All stay in the instant's second. A tick that stores the time
  and a later read outside a tick could see the clock go back by under a second (**read**, not seen).

### How to reproduce

```sh
gh run download 46952727794 -R GlassworksHQ/glassworks -n vitro-parity-9 -D <dir>/vitro-parity-9
# b033: web.json's "moving", the per-slot log line, and the bar's end in web.png and vitro.png (slot 39, bottom rows)
grep "b033 web: slot" <dir>/vitro-parity-9/build/vitro-parity-device/logcat-9-of-12.txt
node tools/vitro-parity/debug/firefox-held-clock.mjs --batch <dir>/vitro-parity-9/build/vitro-parity-device/b033/batch.json --seconds 90
node --test tools/vitro-parity/test/parity-extension.test.mjs
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests 'dev.glassworks.engine.vitro.IslandHeldClockTest'
```

## The clock's digits weren't wider: their width checks weighed a date and a neighbour's "1" (#1128, #1110, #1347, 2026-12-02)

### Question

`device-known.json` held three families of width checks on the large clock's digits: `clock-date` at w324, w498 and
w672 ("10" +8.2%, #1128), `locale-fr-clock` ("08" +5 to 6%, #1110 and #1128) and `w150/clock` ("08" +6.0%, #1347). The
reading so far was that Vitro draws the 64 px digits wider than GeckoView. Candidates: tabular against proportional
figures (`font-variant-numeric`, or something in HA's clock CSS), the font size or weight `clock_size: large` resolves
to, letter-spacing, GeckoView's per-glyph advance rounding at a large size, or the box the dump weighs each side's run in
(the dump now has `weighBox`, `RunBox`, and clock-2 made the digits a `DigitalBlock` with `ClockParts`). Which is it?

### How we got here

**The run.** `exp/vitro`'s green run 46952727794 (at 6af92720d, batch 6's merge, all 12 shards downloaded) has every one
of these checks: `clock-date` +8.2% on "10" at w324, w498 and w672, `locale-fr-clock` +6.0%, +5.0% and +6.0% on "08" at
w324, w498 and w672 (and the w150 marquee unsettled), and `w150/clock` +6.0% on "08". That commit has neither clock-2
(the dated clock centered with its date, `DigitalBlock`) nor the dump's `weighBox`, so the boxes in its dumps are the
glyph boxes: 114 device px tall for Vitro's digits, the 76.8 px line box (77) for the web's.

**First, the digits themselves.** `tools/vitro-parity/debug/section_ink.py` ports `ParityGates.inkProfile` and prints each
run's ink extent inside its dump box. In the plain clock (no date, w324 to w672, the cases that pass), the gate read:

| Run | HA (web) | Vitro |
|---|---|---|
| "10" | 97 device px (cols 432–528) | 98 (430–527) |
| "08" | 100 to 101 | 101 |

Within one column, inside the gate's 2.25 px of slack. The digits' ink rows match too (71 rows on both sides). So the
glyphs are the same width; whatever widened the failing checks had to be something else inside the box.

**HA's side in desktop Firefox.** `tools/vitro-parity/clock-digits-probe.mjs` (new, on the fake HA with the page's clock
held, as the device run's extension holds it) reads each `.time-part`'s computed style and the advance of each character
by `Range`. For `clock` (span 1), `clock-date` (span 2) and `locale-fr-clock` (span 2), every digit part is Roboto 500 at
64 px with `font-variant-numeric: normal`, `font-feature-settings: normal`, `letter-spacing: normal` and
`font-kerning: auto`. Every digit's advance is 36.383 CSS px ("1", "0", "6", "8" alike: Roboto's figures are tabular by
default), so a two-digit part is 72.767 CSS px, the run's web box (72.77) to the hundredth. Vitro lays the same parts out
at GeckoView's advances (`DigitsRow`, `GeckoTextCut.advances`, since few-cases). Nothing in the font, the size, the weight,
the figures or the spacing differs (**verified**, Firefox 2026-12-02, and the run's dumps).

**Then what the box held.** The failing checks:

| Case | HA's ink | Vitro's ink | What else is in Vitro's box |
|---|---|---|---|
| `clock-date` w672, "10" | 97 × 71 | **105 × 94** | the date's top rows: Vitro's box ran to 1187, the date's ink started at 1183 |
| `clock-date` w498, "08" | 100 × 71 | 105 × 94 | the same |
| `locale-fr-clock` w324, "08" | 100 × 71 | **106 × 94** | "jeudi 12 novembre 2026"'s ascenders |
| `w150/clock`, "08" | 100 × 71 | **106 × 71** | the "1" of the card to its right (`w150/clock-date`), in its last 6 columns |

94 rows of ink in a 71-row glyph: the date. The date line spans the card's width, so its ascenders fill every column of
the box, and the ink's width becomes the box's (105 to 106 of 110). 105 / 97 − 1 = +8.2% and 106 / 100 − 1 = +6.0%, the
reported numbers exactly. The date was there because of the drop clock-2 fixed: batch 6's `FlexColumn.layoutInFractions`
centered the digits' line alone and hung the date 24 px under HA's ([The clock's date and AM/PM rows](#the-clocks-date-and-ampm-rows-a-column-that-left-out-its-date-and-rows-in-whole-px-1347-2026-12-02)).

`w150/clock` has no date, so its own column was right. Its neighbour wasn't. At 150 px both clocks' digits overflow their
cells (`.clock-container` centers them, `ha-card` doesn't clip), and the dated clock at 378 CSS px starts its "10" 31 CSS
px left of its card, under the plain clock's "08". HA centers that dated clock with its date, so its digits sit 25
device px higher than the plain clock's (line boxes at 6549 and 6574): the "1"'s flag ends above the plain "08"'s line box, and its stem (columns
545–557) is right of the "08" box (434–542). Vitro's dated clock had the digits on the plain clock's row, so the flag
crossed the "08" box at columns 539–543, and the stem began at 544, inside Vitro's 110-column box (435–544). Ink to 544:
106 columns. The same drop, one card over (**verified**, the run's screenshots, columns read per row).

So the three families are one cause, #1347's dated clock, and none is the digits' width.

**What this branch does about it.** Two of the branch's changes reach these checks, and both are needed:

- `weighBox` (`RunBox.cut`, the views-seconds lane): Vitro's digits are weighed in their 77-row line box, as the web's
  are, and no longer in the 114-row glyph box. The glyph box reaches 23 rows under the digits' line, and HA's own date
  starts there: on this branch's draw (below) Vitro's glyph box still holds 94 rows of ink and reads "08" at 105, with
  the date exactly where HA has it. The cut alone also kept the dropped date out (in run 46952727794 the line box ended
  at 1169, 14 rows above the date's ink), but not the neighbour's "1" at w150, which crossed the line box's own rows.
- clock-2 (`DigitalBlock`, `FlexColumn.layoutInFractions`): the dated clock's time and date are centered together, as
  GeckoView centers them. At w150 the neighbour's "1" moves up to HA's row, above the plain clock's line box.

### Result

Emulator `gw_devparity_api29` (API 29), this branch at 11fdd0639 with nothing changed in the app, every `clock*`, `s-clock-*`
and `locale-*-clock` case at all four widths (31 cases drawn, 122 cards; 9 analog and island cases aren't run on the
device), two draws (a1 and a2, 2026-12-02, identical numbers):

| Case | Run 46952727794 | a1 and a2 |
|---|---|---|
| `clock` w150 | region Δ0.18, width +6.0% ("08") | **match**: width 0, region 0.004 |
| `clock-date` w324, w498, w672 | region Δ0.44 to 0.47, width +8.2% ("10") | **match**: width 0, region 0.004 to 0.011 |
| `locale-fr-clock` w324, w672 | ink 100%, region Δ0.45, width +6.0% ("08") | open on **ink 100%** alone: width 0, region 0.004, SSIM 1.00 |
| `locale-fr-clock` w498 | region Δ0.44, width +5.0% | **match** |
| `clock-date`, `locale-fr-clock` w150 | unsettled (the marquee) | unsettled (the marquee) |
| `s-clock-border-true`, `s-clock-clock_size-medium` w150 | ink 17.5%, 27.7% | **match** |
| `s-clock-show_seconds-true` w150, w498 | weight −12.6%, −12.2% | **match** (weight −0.2%, +4.2%) |
| `clock-weather-card` w150 | shape SSIM −0.12 (the dated clock's date beside it) | **match**, SSIM 0.99 |

The digits' boxes on this branch's draw, as the gate reads them (`section_ink.py`):

| | HA | Vitro, glyph box (114 rows) | Vitro, `weighBox` (77 rows) |
|---|---|---|---|
| `clock-date` w672, "08" | 101 × 71 | 105 × 94 | **101 × 71** |
| `clock-date` w498, "10" | 97 × 71 | 98 × 94 | **98 × 71** |
| `locale-fr-clock` w324, "10" / "08" | 97 / 100 | 102 / 106 (× 94) | **97 / 100** |
| `clock` w150, "08" | 100 × 71 | 105 × 89 (the neighbour's "1" at rows 5700–5716) | **100 × 71** |

Glyph for glyph the same as HA's, with the date and the neighbour where HA has them, and both outside the line box.

`device.sh --compare-only --prune-known` on a2 dropped (a1 passes every one of them by the same margin):

- every check of `w150/clock` (region, width), `w324/clock-date`, `w498/clock-date`, `w672/clock-date` (region, width) and
  `w498/locale-fr-clock` (region, width);
- `region` and `width` of `w324/locale-fr-clock` and `w672/locale-fr-clock`, which keep `ink` (#1347);
- `w150/s-clock-border-true`, `w150/s-clock-clock_size-large`, `w150/s-clock-clock_size-medium`,
  `w150/s-clock-show_seconds-true` and `w498/s-clock-show_seconds-true` (#1347), and `w150/clock-weather-card` (#1296).

`locale-fr-clock`'s ink at w324 and w672 is 100% of a handful of ink cells outside every text box (pixel difference
0.004%, SSIM 1.00, both draws): not the digits, and left to #1347.

### What it rules out

- **Tabular figures, `font-variant-numeric`, `font-feature-settings`, letter-spacing, size and weight.** HA's computed
  styles are all `normal`, every digit advances 36.383 CSS px, and Vitro's digits draw at those advances.
- **GeckoView's advance rounding at 64 px.** The two sides' glyphs are 97/98 and 100/101 device px wide in the cases that
  pass. A per-glyph rounding difference would show there too.
- **The digits' box as a width.** Vitro's box is a column wider than the web's (110 against 109), but no digit's ink
  reaches its last column; the extra columns only counted when another glyph stood in them.

### Still open

- The dump's box is outward-rounded on Vitro's side (`lineLeft.toInt()` to `ceil(lineRight)`: 110 columns for a 109.15 px
  run), where the report rounds the web box's x and width each to the nearest px (109). A run with another card's glyph
  within a column of its right edge would still read one column more on Vitro's side. Nothing in the corpus shows it once
  the neighbour is where HA puts it, so the box is left as it is.

### Tests

`ClockDigitsWidthTest` (Robolectric, native graphics, 1.5x) draws the cases on HA's dark page and reads each run's ink
with `ParityGates.inkProfile` in the box VitroDump weighs it in (glyph box cut by `RunBox.cut`), against the widths the
gate read on HA's page in run 46952727794:

| Test | What it checks | `ClockCard.kt` at 6335496c3 (the run's) | at ee169fac7 (few-cases, before clock-2) | this branch |
|---|---|---|---|---|
| `aDatedClocksDigitsWeighOnlyTheirOwnInk` | `clock-date` at w324, w498, w672: "10" within the gate of 97, "08" of 101 | passes (the cut alone keeps the dropped date out) | passes | passes |
| `aPlainClockAtW150LeavesItsNeighboursDigitsOutOfItsOwn` | `clock` at w150 with `clock-date` 174 CSS px to its right, as b001 places them: "08" within the gate of 100 | **fails**: 106, as on the device | **fails**: 105 | passes |

`ClockGeckoLayoutTest`, `NearClosedDeviceParityTest` and `RunBoxTest` pass on this branch.

### How to reproduce

```sh
gh run download 46952727794 -R GlassworksHQ/glassworks -n vitro-parity-1 -D <dir>/vitro-parity-1   # and -5 for locale-fr-clock
python3 -I tools/vitro-parity/debug/section_ink.py <dir>/vitro-parity-1/build/vitro-parity-device/b001 35 4 24 --cols
python3 -I tools/vitro-parity/debug/section_ink.py <dir>/vitro-parity-5/build/vitro-parity-device/b017 0 1 2
TZ=UTC node tools/vitro-parity/clock-digits-probe.mjs clock-date --span 2      # HA's computed styles and advances, Firefox
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ClockDigitsWidthTest*'
ANDROID_SERIAL=<an emulator> tools/vitro-parity/device.sh --cases 'clock*,s-clock-*,locale-*-clock'
```

## A name cut bare at its box: the letter on the edge (#1305, 2026-12-02)

### Question

`entities-nested-conditional` at w150 was the entities family's last open text failure: HA's side read "Hal", Vitro's
"Hall" (exp/vitro's run 46952727794, shard 9: `text-extra`, "extra in Vitro: “Hall”" twice). The last entities lane
filed it under the text-advances family (#1070): both engines clip the name at 143 device px, and it read Gecko's "Hal"
as half a px wider than Android's (31.5 against 31.0; that turns out to be wrong, below). Batch 6 gave GeckoView's cut to ellipsized texts (`GeckoCutText`) and its clip to
texts HA clips bare (`GeckoCutText.clip`, `ExactTextClip`). This name is neither a TextView nor ellipsized: it's an
`EntityRowView` name too narrow for a letter and the "…" (`EntityRowView.squeezes`), which GeckoView draws cut at
`.info`'s padding box. Two things to settle: how each side decides that a letter on the edge is shown, and whether
the advances should change.

### How we got here

**What the two screens draw.** The first step was the pixels, not the dumps. A column profile of each name in both
screenshots (the largest difference from the card's background in each device px column over the text's rows; a few
lines of PIL over the shard's `web.png` and `vitro.png`) gives, for "Hall Lamp", in card-relative device px:

| Columns | 110–122 | 125–134 | 137–138 | 142 | 143 on |
|---|---|---|---|---|---|
| Both sides | "H" | "a" | the first "l" | the second "l"'s stem, one column of its two | the toggle's track |

The web and Vitro profiles are the same to the unit across "Hall", and both cut the second "l" after one of its two
columns. Both screens show the same half letter, so the difference is in how the letters are read, not in how they
are drawn (**verified**, the strips of run 46952727794).

**How each side reads a letter on the edge.** Both count a character as shown when the middle of its *advance* is
inside the clip, not its ink:

- The web probe (`lib/devicepage.mjs`, `shown`) takes each character's range rect, which is Gecko's advance box, and
  checks `(left + right) / 2 <= clip.r`. The clip is the padding box of every non-inline ancestor with `overflow`, up
  to `ha-card`.
- Vitro's dump (`VitroDump.run`) takes each character's place in the Android layout and checks its middle
  `<= clip.right + 0.5`. The half px stands for the fraction a whole-px clip can't hold. Only a view that knows its edge
  exactly (`ExactTextClip.clipRightPx`, Bubble's marquee) went without it.

So both sides use the same rule on different inputs: Gecko's advances against Gecko's edge, and Android's advances
against Android's edge plus half a px.

**Gecko's advances.** Gecko's rule (`GeckoTextCut.advances`: the 26.6 size, each glyph's unhinted advance rounded to an
app unit, 40 a device px at 1.5), with Roboto's widths shaped by HarfBuzz at 21 device px, gives "H" 599, "a" 457 and
"l" 204 app units. "Hal" is 1260 app units, 31.5 device px, which is the web dump's box to the float (20.999985 CSS
px). That puts the second "l"'s advance at 140.5 to 145.6, its middle at **143.05**. Kerning counts: "Patio Heater" in
the same kind of row reads "Pati" on both sides, and its "i" has its middle at 143.10 unkerned but at **142.975** with
Roboto's "P"–"a" pair (−5 app units, which gives the web box's 24.35 CSS px exactly).

**Gecko's edge.** No Firefox was at hand for this lane, so the edge comes from the layout and the probe's answers. A
Chromium probe of HA's rows (`tools/vitro-parity/debug/entities-name-clip.mjs`) puts the badge at 17–57 and `.info`
(`overflow: hidden`, 8 px end padding) at 57–95 CSS px from the card's border box, in every toggle row of this card,
`s-entities-title-empty` and `m-entities-switch`. Chromium draws the card's 1 px border as 1 CSS px. Gecko draws it at
whole device px, rounded down (`NS_ROUND_BORDER_TO_PIXELS`, as `ExactTextClip.hairlineShift` has it), so 1 device px at
1.5, and its row starts 0.333 CSS px further left and is 0.667 wider. The names start at 72.667 CSS px in the web dump
(109.0 device px), as that predicts. `.info`, the row's one flexible box, takes the extra width and ends at 95.333 CSS
px: **143.0 device px**, 5720 app units, whole. Every toggle row's name in the run agrees with that edge: every letter
the web shows has its middle at or before 143.0 ("Pati" 142.975, "Stai" 142.33), and every letter it drops has its
middle after it ("Hall" 143.05). **Verified** against the run's dumps for the w150 names cut bare (below); the border
rounding is **read** (Gecko source, as the hairline shift already uses it) and fits the web's 72.667.

**Why Vitro read "Hall".** Vitro clips the name at the toggle's left (`nameLeft + nameShown`), 143 from the card's left:
the same edge. The advances aren't what differs. The row's paint has no subpixel flag, which made whole-px advances a
suspect, but Android's layout of "Hall Lamp" (Robolectric, SDK 26, 29 and 34, the row as the card builds it) puts its
letters at 0, 14.98, 26.40, **31.51** and 36.61, within a hundredth of a px of Gecko's 0, 14.975, 26.4, 31.5 and 36.6.
The device agrees: Vitro's dumped box for "Hall" is 37 px wide, `ceil(109 + 36.61) − 109`, where whole-px advances
(15 + 11 + 5 + 5) would give 36. The earlier note's "Android's is 31.0" was wrong. So the last "l"'s middle is 143.06
in Vitro and 143.05 in Gecko, both just past the edge, and the dump kept it only because of the half px of slack. That
slack is right for a whole-px clip that stands in for an edge Gecko may hold between pixels. Here the edge is whole on
both sides (**verified**: the new test fails with "Hall" when the row hands the dump no exact edge).

The advances still matter at this margin. Android's float sums can drift from Gecko's per-glyph rounding by up to a
third of a px over a line (#1379's 280 strings), while "Pati"'s "i" sits 0.025 px inside the edge and "Hall"'s "l"
0.05 past it. So the reading takes Gecko's advances (`GeckoTextCut.advances`, which the ellipsis cut already uses) as
well as the exact edge.

### What we weighed

- **Read the ink.** Both screens draw exactly half of the letter's stem, so an ink rule ties here, and the web probe
  can't see ink anyway (range rects are advances). Dropped.
- **Change the web probe.** It's the reference for every case, and its rule is right for what it reads. Dropped.
- **Draw the name at Gecko's advances.** The pixels already agree, and moving glyphs by a fraction of a px would change
  what the image gates see in every narrow row, only to fix a reading. Dropped.
- **Drop the slack everywhere.** It would move every whole-px clip the dump reads, most of which stand in for an
  edge Gecko holds between pixels. Dropped.
- **Read Vitro's cut name as the probe reads HA's** (taken): at Gecko's advances, from where the name starts, against
  the clip's own edge with no slack. That's `ExactTextClip`'s job already, and batch 6 used it for Bubble's marquee. It
  touches only the names `EntityRowView.squeezes` cuts bare, which are left to right.

### The fix

| What | Where | Test |
|---|---|---|
| A squeezed name's `DrawnText` carries an `ExactTextClip`: each char at Gecko's advances (`GeckoTextCut.advances`, kerning included) from the name's start, and the clip's edge | `GeckoBareCut`, `EntityRowView.drawnTexts` (`cards/EntityRowView.kt`) | `EntityRowViewTest.aNameCutBareAtItsBoxIsReadAtGeckosAdvances`: the five toggle rows at 150 px read "Hal", "Stai", "Por", "Pati" and "Kitc", HA's letters, each name starting at 109 and clipped at 143 on the card. Before the change it reads "Hall". `aNameThatFitsKeepsAndroidsReading` |
| The rule itself, shared by the dump and the host tests: a char's advance middle inside the clip, half a px of slack at a whole-px edge, none at an exact one | `ShownChars` (`src/deviceParity`), used by `VitroDump.run` | `ShownCharsTest` |
| The dump reads an `EntityRowView` text's `exact` as it reads a TextView's | `VitroDump.drawnTexts` (androidTest) | Compiled only; the device run reads it |

### What it could move

Only names cut bare in an `EntityRowView` (`squeezes`: no room for one letter and the "…", left to right), which happens
at w150 only. In run 46952727794 they are the names in the table's cases below: `Kitc`, `Pati`, `Acc`, `Frid`, `Liv`,
`Ups` and the like. What can move is a letter whose middle sits within half a px past Vitro's clip, which the slack
used to keep, as it kept "Hall"'s. In the toggle rows the edge is 143 on both sides, and at Gecko's advances every
name there reads as the web reads it, "Hall" included ("Pati"'s "i" is 0.025 px inside, "Hall"'s "l" 0.05 past; the
test pins both). A name beside a state instead of a toggle (`Liv`, `Up`, `Ba`, `Ho`, `Nex`) has its edge where the
state's width puts it, which Vitro lays out in whole px and the dumps don't hold, so whether one of those had a letter
in the slack only the device run shows. The cases with such names:

- `entities`, `entities-header-toggle-one`, `entities-name-parts`, `entities-nested-conditional`,
  `entities-special-rows`, `entities-special-rows-theme-primary`, `entities-timestamp`, `entity-filter`,
  `entity-filter-header-toggle`, `locale-de-entities`, `locale-fr-entities`
- `m-entities-alarm`, `-binary-sensor`, `-fan`, `-light`, `-sensor`, `-switch`
- `s-entities-show_header_toggle-false`, `s-entities-title-empty`, `s-entities-title-living-room`,
  `s-entity-filter-base`, `s-row-conditional-base`, `s-row-entity-*`
- the `t-entities-*`, `t-entity-filter-*`, `t-row-conditional-*` and `t-row-entity-*` transitions

**Untested on the device**: no emulator was run for this change. The run that counts is the next exp/vitro one.

### How to reproduce

```sh
gh run download 46952727794 -R GlassworksHQ/glassworks -n vitro-parity-9 -D <dir>/vitro-parity-9
python3 -I tools/vitro-parity/debug/device-dump-read.py slot <dir> entities-nested-conditional 150   # "Hal" / "Hall"
node tools/vitro-parity/debug/entities-name-clip.mjs engines/engine-vitro/src/test/parity/corpus/entities-nested-conditional.json --widths 150
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*EntityRowViewTest*' --tests '*ShownCharsTest*' \
  --tests '*EntitiesColumnTest*' --tests '*SlotClipTest*' --tests '*GeckoTextCutTest*'
```

## The calendar lanes merged: a measure cache and the "+1"'s weigh box (#1308, 2026-12-02)

### Question

Two calendar lanes changed `CalendarCard.kt` from different bases: the table lane's scroll rule ("Inter at 15 px and
the calendar's scroll") and the GeckoView grid ("The calendar's grid on GeckoView's lines"). Merged, does each keep
what it measured, and what does the emulator show for every calendar case at the four widths?

### How we got here

The merge kept the grid lane's geometry (the grid's exact top, GeckoView's lines, text at a fractional x, the weeks'
own box) and the table lane's scroll rule, fed the grid's exact height. Two tests then failed, and neither was the
geometry.

**A measure the header didn't take.** `CalendarScrollTest`'s titled month at 150 px read 29.14 where the rule gives
3.17. A print in the header's `onMeasure` showed the title "November 2026" measured at 166 px wide, 86 px tall (two
lines), while its `layout` was still the 256 px one-line layout from an earlier pass: `View.measure` answers a spec it
has seen before from its measure cache and skips `onMeasure` (and so the TextView's new layout). The grid lane read the
title's lines from `layout.lineCount`; the measured height, which the cache keeps right, gives them. The table lane's
`heightCssAt` hit the same cache: it re-measured the header at the grid's width, the cache answered, and the header's
height stayed the one from the last width `onMeasure` ran at. It now calls `forceLayout()` first (**verified**,
Robolectric: `CalendarScrollTest`, `CalendarWeeksTest`). `CalendarWeeksTest` had passed its 150 px scroll check only
through that stale height. With the header's real height (two title lines, two rows of controls: 171.77 px), a 226 px
grid is shorter than the wide header's window too, so the scroll stays where that window clamped it. The check now uses
the grid a 376 px card gives (292 px), where the wide window holds the weeks. Its 672 px check measures the grid at
672 px, not at the test window's width.

**The "+1" weighed in two boxes.** The first emulator run matched every calendar case but 14 at w324, all on one
reason: `weight -17.6% ("+1")`. The dumps showed why. The web's "+1" box was 14 CSS px (21 device px), with no cut.
Vitro's had a `weighBox` of 18 px. `lib/devicepage.mjs` cuts a run to its line box only when `line-height` is at most
0.9 of the glyph box **and** of the font size (d562d8641: "the line-box cut hit every line-height 1 text"). Vitro's
`RunBox.cut` had only the glyph-box condition, so it cut the "+1" (11 px on a 12 px line: 18 of 21 px) where the web
didn't. `RunBox.cut` takes the font size now, and VitroDump passes the paint's (**verified**, emulator run below:
"+1" boxes 21 px on both sides). The clock's seconds (10 px at 0.9) and digits (0.8) still cut.

### Results

`gw_devparity_api29`, 1.5x, `tools/vitro-parity/device.sh` with the calendar cases (`calendar-*`, `s-calendar-*`,
`t-calendar-*`) and tiles, glance, entities, logbook, media control and clock (2026-12-02, **verified**):

| Width | Calendar cases | Others |
|---|---|---|
| 150 | 18 of 18 match | 15 match, 1 unsettled (`clock-date`: the minute turned during the capture) |
| 324 | 18 of 18 match | 16 of 16 |
| 498 | 18 of 18 match | 16 of 16 |
| 672 | 18 of 18 match | 16 of 16 |

The titled month at w150 and w324 matched in this run. It depends on HA's scroll history, so a run where GeckoView
ends on today's week can still show it. `--prune-known` dropped the checks this run passes by a clear margin.

### What is unconfirmed

- How often the titled month at w150 lands on the other side of HA's race on CI (GeckoView took the rule's side in
  3 of 5 runs, "Inter at 15 px and the calendar's scroll").
- One emulator run, on this Mac's emulator with `setprop ctl.restart zygote` in place of the framework restart.

## A live camera shows one still on both sides (#1275, 2026-12-02)

### Question
`picture-glance-camera-live` (#1275) could never close. The device run reported it *unsettled* by rule
(`DeviceParityReportTest`: "it shows a live camera"), and an unsettled case is never judged, so the issue's family
never matched. [Cards that never held still](#cards-that-never-held-still-2026-12-02) left it there and suggested
masking the video on the device. How do we judge a live camera card without either engine's video moment in it?

### How we got here
- **Two streams never show the same frame.** The fake played Clarity's camera loop: `testsrc` with its burnt-in
  counter (`tools/perf/camera.py`), 15 fps, over HLS and MJPEG. HA's page in GeckoView and Vitro's player each start
  the stream at their own moment, so the two screenshots show different frames, and each side changes between its own
  two last screenshots. That is why the rule existed.
- **Options weighed.** Keep the rule (the issue never closes). Mask the video area on the device as the host does
  (the card's largest part goes unchecked, and the device run has no masks today). Or make the video hold still. The
  maintainer chose the last: the fake serves one fixed picture on every camera path, both engines draw that picture,
  and the comparison checks the card's layout around it with every gate as it is.
- **Which paths a live camera takes.** Read from `LiveCameraFeed.kt` and `tools/perf/fakeha.py`: the poster and
  snapshot polling use `/api/camera_proxy/<entity>`, MJPEG uses `/api/camera_proxy_stream/<entity>`, and HLS asks
  `camera/stream` over the WebSocket, then fetches `/api/hls/<token>/…`. WebRTC needs the fake's aiortc peer, which
  the harness's home never starts (no `WEBRTC_CAMERAS`), so an offer fails on both sides and HLS plays. The corpus's
  only live camera, `camera.clarity_hls_1`, offers HLS alone.
- **The snapshot already matched.** `fakehome.py` served a camera's `entity_picture` from `fixtures/images/` as its
  `/api/camera_proxy` picture, so HA's poster and Vitro's still were already one drawn picture
  (`fixture_images.py`'s `camera.png`). MJPEG and HLS still played the counter.
- **An HLS still that really holds still.** A video of one picture coded with P-frames isn't one picture: each P-frame
  codes a little of what the IDR's quantizer lost, so the decoded picture creeps through each segment, and a bitrate
  target can give each IDR another quantizer. So every frame is an IDR (`-g 1`) at one fixed quantizer (`-qp 18`),
  bitexact and one thread. Each frame is then coded alone from the same picture, and each decodes to the same pixels.
- **Dead end, avoided:** reusing Clarity's per-profile 120-segment loop with a shorter still loop under it. The
  playlist's `EXT-X-DISCONTINUITY` is placed by the loop's length, so a 4-segment still under a 120-segment count would
  jump its timestamps back with no discontinuity marked. `fakeha.py` now asks the home for its loop length too.
- **Committed, not encoded on the runner (review follow-up, 2026-12-02).** The first version encoded the loop with
  ffmpeg on first use into the perf cache. So all 12 device shards installed ffmpeg for one case on one shard, and two
  fake HAs sharing the cache could delete a folder the other was serving. The corpus has one camera still (every
  camera's `entity_picture` is `images/camera.png`), so its loop (136 KB) is committed under
  `fixtures/videos/camera-still/`, made by `tools/vitro-parity/still_video.py`, and the fake finds it by the picture's
  SHA-256 and never encodes. A still without a committed video answers its HLS segments with a 500 that names the tool,
  and a corpus test (`test_every_camera_shows_a_drawn_still`) fails before that. The device job no longer installs
  ffmpeg, and the cache race went with the cache.
- **The check is byte for byte, not frame for frame.** The scripts job makes the loop again and compares bytes. x264
  writes its build (`x264 - core 164 r3108 31e19f9`) and its options into the first frame, so the bytes hold only with
  the x264 that made them. Comparing decoded frames instead wouldn't hold across x264 builds either, since another
  build's mode decisions can move the decoded pixels. So the stricter check it is, on the packages it was made with:
  CI's ubuntu-24.04 (ffmpeg 6.1.1-3ubuntu5, libx264 0.164.3108), the same as WSL's Ubuntu 24.04 here. With another
  x264 the rebuild test skips; on CI it fails and says to run the tool again. A second test needs only ffmpeg's decoder:
  the committed loop decodes to 60 frames of one picture (the SHA-256 in `source.json`; not an MD5, whose 32 hex
  digits `ParityHarnessSelfTest` would read as an HA registry id), H.264 Main at level 3.1, tagged
  BT.601 limited range. The scripts job now installs ffmpeg when `tools/vitro-parity` or the still and its video
  change (`parity_ffmpeg` in `tools/ci/changes.py`), and for such a change both tests fail on CI without ffmpeg
  rather than skip (the step passes the rule's answer as `GW_PARITY_FFMPEG`; on a change that can't reach them, they
  skip). Before, a PR touching only the harness skipped both, and an encode regression would have shown up only as an
  unsettled card on the device.
- **Color tags.** The first encode tagged neither its matrix nor its range, which left each decoder to guess. It now
  converts with BT.601's matrix to limited range (`out_color_matrix=bt601:out_range=tv`) and says so (`smpte170m`,
  `tv`).
- **The master playlist names the video's own size** (512x288, from `source.json`), not the camera profile's 640x360,
  and the encode pins level 3.1 so the playlist's `avc1.4d401f` is true (512x288 is 576 macroblocks, 8,640 a second
  at 15 fps; level 3.1 allows 3,600 and 108,000).
- **A width that is a multiple of 64.** `camera.png` is 480x270, and the first committed loop was coded at that size.
  The [emulator run below](#the-live-camera-on-the-emulator-autoplay-refused-and-a-480-px-video-drawn-too-wide-1275-2026-12-02)
  found GeckoView on the API 29 emulator drawing a 480 px video about 7% too wide, and a 512 px one where it belongs.
  So `still_video.py` scales the width up to a multiple of 64 and keeps the picture's shape
  (`scale=ceil(iw/64)*64:-2`, in the same filter as the BT.601 conversion): the loop is 512x288. `size()` says what
  the scale makes, `make()` checks it against `ffprobe`'s reading of the stream, and `source.json` records it. The
  poster stays the 480 px PNG; both are the same picture, drawn into the same box. An MJPEG stream of a camera the case doesn't
  have is a 404, as HA answers.

### What changed
| Change | Where |
|---|---|
| A camera's one still: its fixture `entity_picture`, else `fixtures/images/camera.png`, served as its snapshot | `fakehome.py` `camera_still`, `http_get` |
| MJPEG: the snapshot's bytes again and again, twice a second, with their own type (`image/png`) | `fakehome.py` `camera_mjpeg`, `fakeha.py` `mjpeg` (a home's `camera_mjpeg` hook) |
| HLS: a 4-segment loop of the still, all IDR at `-qp 18`, BT.601 limited range and tagged so, its width up to a multiple of 64 (512x288), committed with its `source.json` | `still_video.py`, `fixtures/videos/camera-still/`; served by `fakehome.py` `camera_video`, `still_video` and `fakeha.py` `hls` (a home's `camera_video` hook, which also gives the master playlist's size) |
| An MJPEG stream of a camera the case doesn't have is a 404 | `fakehome.py` `camera_mjpeg` |
| The device run judges a live camera's card like any other: the "it shows a live camera" rule is gone | `DeviceParityReportTest` |
| The scripts job installs ffmpeg for `tools/vitro-parity` changes too, and the two ffmpeg tests fail on CI without it; the device job installs none | `.github/workflows/pr.yml`, `tools/ci/changes.py` (`parity_ffmpeg`), `test_fakehome.need_ffmpeg` |

Clarity's own camera streams are unchanged: a home without the hooks plays `camera.py`'s loop as before. The host
capture is unchanged too: headless Chromium still shows the poster, which is the same picture as before, and the
video's area stays masked there.

### Confidence
- **Verified** (2026-12-02, WSL Ubuntu 24.04, ffmpeg 6.1.1-3ubuntu5 with libx264 0.164.3108, `test_fakehome.Cameras`):
  over HTTP, the snapshot and three MJPEG parts are byte for byte `camera.png`, and an unknown camera's MJPEG is a
  404. The master playlist says 512x288. The HLS playlist wraps at segment 4 with one discontinuity, and every segment
  served is the committed file's bytes (segment 4 is segment 0's). The 60 frames of the loop decode to one
  frame hash, `ffprobe` reads Main, level 31, 512x288 and the BT.601 tags, and `still_video.py --check` makes the same
  bytes.
- **Read:** the camera paths in `LiveCameraFeed.kt`, `MjpegStreamPlayer.kt` (decodes any picture `BitmapFactory`
  reads, PNG included) and `fakeha.py`, and that GeckoView's `<img>` shows a `multipart/x-mixed-replace` stream of
  PNG parts.
- **Untested:** the device run itself. No emulator ran here; the next CI device run is the check. If HA's page or
  Vitro shows the poster where the other shows the decoded video, the two differ by more than the H.264 quantizer's
  loss at `-qp 18`: the video's color is 4:2:0, half the poster's resolution each way, which blurs color edges, and a
  decoder that ignores the BT.601 tags would undo the wrong matrix. If either one's stream fails, it shows the poster,
  which is the same picture.

### What it leaves
`s1/s-picture-glance-aspect_ratio-2-1`, the other case in #1275, has no camera: it shows `/static/icons/favicon-192x192.png`
at 2:1. Its SSIM of 0.76 is about how the picture fills that box, not about a stream, so this change doesn't touch it.

## The live camera on the emulator: autoplay refused, and a 480 px video drawn too wide (#1275, 2026-12-02)

### Question
The still above was untested on a device. Batch 8's head (5f0c2cc76), drawn on this Mac's API 29 emulator, failed
`picture-glance-camera-live` at all four widths: it was no longer unsettled by rule, so the gates judged it. What made
the two sides differ, when both should show one picture?

### How we got here
- **The first local run (b8 at 5f0c2cc76, `gw_devparity_api29`, SwiftShader).** All four widths regressed: shape SSIM
  -0.11 to 0.01, region color Δ0.19 to 0.37, and at 150 px ink 19.8% and the name's weight -27%. The strip showed the
  still on both sides, and on the web side Gecko's round click-to-play button over its middle. Batch 7's CI run
  (46964534124) had shown a dark empty box on the web side where Vitro showed the picture, unsettled by rule then.
- **A paused video, not a missing one.** On Android, Gecko draws click-to-play over a `<video>` without controls while
  it is paused. HA's `ha-hls-player` sets `autoplay` and `muted` and never calls `play()` on the hls.js path, so
  something kept the muted video from starting.
- **The logcat said why.** A run of the one case with an unfiltered `adb logcat` beside it: HA's page logged
  *"Autoplay is only allowed when approved by the user, the site is activated by the user, or media is muted."*, and
  the run's own log *"Refusing content permission 4 … not Home Assistant or a secure host"*, and the same for 5. Those
  are GeckoView's `PERMISSION_AUTOPLAY_INAUDIBLE` and `PERMISSION_AUTOPLAY_AUDIBLE`. `GeckoEngine` sets
  `media.autoplay.default` to 0, but GeckoView still asks the page host, and `DeviceParityRun`'s host trusted nothing
  ("a page host that grants nothing"). A panel's host trusts its signed-in Home Assistant (`TrustedPages`, #847), so
  there the muted stream plays. Batch 7's CI logcat has the same refusals.
- **With autoplay granted, the video drew too wide.** The run's host now trusts the run's Home Assistant: the fake's
  exact origin, as a panel trusts its own, and not the island pages on other loopback ports. The log then read
  "Granting content permission 4" and 5, and the web side played the HLS still. It still failed, on SSIM -0.21 to -0.25
  and region color Δ0.25 to 0.43 at 324 to 672 px: GeckoView drew the video about 7% too wide, anchored at its left
  edge. `camera.png` puts its building at 144-336 of 480 px, which is 189-442 px of a 631 px card. Vitro drew it at
  190-442, and the web side at 201-472, with the right edge cut off. The vertical placement was the same.
- **The emulator's decoder alignment.** 480 × 1.067 is 512, the next multiple of 64. A one-case run with the still
  coded at 512 x 288 (the same 16:9 picture) matched at every width: ink 0.0%, SSIM 0.96 to 0.97, region color Δ0.010
  to 0.012. So the stretch comes from how GeckoView on the emulator shows a frame whose width needs padding, not from
  HA or Vitro. A panel's hardware decoder is not this one.

### What changed
| Change | Where |
|---|---|
| The run's page host trusts the run's Home Assistant (the plan's `origin`, exact origin only), so HA's page gets the permissions a panel gives it, autoplay among them | `RunTrust` (`src/deviceParity`), `DeviceParityRun.Host`, `RunTrustTest` |
| The HLS still's width goes up to a multiple of 64, with the picture's shape (`scale=ceil(iw/64)*64:-2`): `camera.png` is coded at 512 x 288 | `still_video.py` `args` and `size`, the committed `fixtures/videos/camera-still/`, `test_fakehome.Cameras` |

### Confidence
- **Verified** (2026-12-02, `gw_devparity_api29`, API 29 `google_apis` arm64-v8a, `-gpu swiftshader_indirect`): the
  refusals and the autoplay warning in the logcat before, and the grants after. `picture-glance-camera-live` matched at
  all four widths with both changes. With the host change alone, every other case of a 140-case selection (every
  calendar case, every picture case and batch 8's new sweep cases) drew as before: 348 cards matched, and the camera
  was the only one that failed.
- **Untested:** CI's emulator (`swangle_indirect` on Linux). Its run on these changes is the check. If its GeckoView
  stretches a 512 px video too, the alignment it needs is another one.
- **Untested on the emulator:** the committed loop as it is now. The local runs above used the first design, which
  encoded the still with ffmpeg into the perf cache, untagged and with no pinned level. The committed loop
  ([above](#a-live-camera-shows-one-still-on-both-sides-1275-2026-12-02)) has the same 512 x 288 size and the same
  all-IDR `-qp 18` coding, plus the BT.601 limited-range conversion and tags and level 3.1, so its frames aren't
  byte for byte the ones those runs drew.

## The calendar's text weight in run 46964534124, and the weekday row's fill (#1109, #1116, #1121, 2026-12-02)

### Question

The device run on batch 7's earlier head (46964534124, at b4963c750) left 13 calendar cases open on the weight gate,
filed under #1109, #1116 and #1121: `calendar-month`, `s-calendar-base`, the three `add_event_size` cases, the three
`add_event_style` ones, `show_add_event-false`, `title-empty` and `title-living-room`. That head had neither the grid
lane ("The calendar's grid on GeckoView's lines": 530333f89 to d23c9ed20) nor the merged lane's `RunBox.cut` (f7e974fae).
It did have e9617d745, which first cut a run to its line box. Which of these failures do those two lanes already fix,
and is anything left?

### How we got here

All twelve shards came down one at a time (`gh run download 46964534124 -n vitro-parity-<n>`). Every failure is one of
three runs, and the same at each width in every untitled case, since those cards draw the same month:

| Width | Run | Gate's reading | Vitro's `weighBox` | The web's box |
|---|---|---|---|---|
| w150 | "+1" (narrow link) | −13.0 to −13.1% (±12%) | 19 × 18 | 19 × 21 |
| w324 | "+1" | −15.1 to −15.2% (±12%) | 19 × 18 | 19 × 21 |
| w498 | "+1 more" (narrow: 11 px on a 12 px line) | −6.2% (±6%) | 61 × 18 | 61 × 21 |
| w498, titled | "7" (first week) | −27.7% (±24%) | | |
| w672, titled | "4" | −54.9% (±24%) | | |

**The "+N" runs are the box.** The dump's `weighBox` for every link is 18 rows, 2 under its 21-row glyph box: e9617d745
cut a run to its line box when its line was at most 0.9 of the glyph box (18 ≤ 18.9) and didn't ask the font size,
which the web probe also asks (18 > 0.9 × 16.5). That is the bug f7e974fae fixed after the merged lane's emulator run.
Replaying the gate on this run's screenshots (`text_weight.py`, then the same script reading Vitro's `weighBox`) splits
it cleanly:

| Width | Worst run, Vitro in its 18-row `weighBox` | Worst run, both in the 21-row glyph box |
|---|---|---|
| w150 | −13.0% | −11.0% (the last week's "+1") |
| w324 | −14.7% | −5.3% |
| w498 | −6.3% | −1.4% |

The masses say the same thing: at w324 the cut box drops 2.5 to 17% of each link's ink mass, and in the glyph box
the two sides are within 2.4%. At w150 the glyph box alone leaves −11.0%, which is the one-column gain the grid lane traced to text
drawn at a whole x where GeckoView draws it at a fractional one. Its own device run read the narrow "+1" at most −8.4%
(**read**, that lane's section above).

**The titled month is the grid lane's geometry.** At w672 under a card title, HA's month scrolls the first week under
the names. Vitro's dump still held November 1st to 7th at y 2678, so the text check paired them with HA's December
numbers (the replay pairs "4" at x 544 with HA's at 824). That is the clip the grid lane moved into the weeks' own box
(`aWeekScrolledUnderTheNamesIsOutsideTheWeeksBox`). At w498 the first week shows only slivers under the names. Each
number's box takes in the bottom rows of the name above it and the top of its own glyph, and both sat a device row high
in Vitro: the names' ink ends at row 5215 on Vitro's screenshot and 5216 on HA's. That lane put the names on HA's
snapped baselines and the grid on its exact top, and its run matched both titled widths (**read**, its table).

**What the screenshots showed beside the weight: the weekday row's fill.** Reading row profiles for the names turned
up a difference the weight gate doesn't see. HA's weekday row is luma 39 to 40 (a dithered 39.6), against the card's 28,
in every calendar case at every width. Vitro's row is 28. The row's bottom line reads 62 on HA's side, where a week's
line is 52. At frontend 20261125.1, `fullcalendar-theme.ts` paints `.ha-fc-table-header` with
`linear-gradient(var(--table-header-background-color), …) var(--fc-classic-background)`.
`--table-header-background-color` is `--input-fill-color`: `#ffffff0d` in dark, so 28 + 13/255 × 227 = 39.6, and
`#f5f5f5` in light. The 12% divider drawn over that fill gives 61.8, so the line sits on the fill. At the top corners
HA's fill follows the box's inner radius (6 − 1 = 5 device px): its first row starts 2.8 px in. An older
frontend (FullCalendar 6) filled `th.fc-col-header-cell` with the same color, so read the tag the run used
(**read**: the frontend at 20261125.1, and the run's screenshots).

The fill doesn't move the weight gate. Its contrast against the card is 0.047, which is 0.06 of a glyph's peak, under
`INK_CUT`'s 0.15, so it counts as background on both sides. It does change the ink and shape gates' pixels
over the whole row, though, and the names' boxes, whose background is now the fill's on both sides.

### The fix

| What | Where | Test |
|---|---|---|
| The "+N" runs weighed in their glyph box: the line-box cut also asks the font size (already in this branch, f7e974fae) | `RunBox.cut`, `VitroDump.run` | `RunBoxTest`: this run's own boxes, 663 + 18 and 2367 + 18 without the font size, 661 + 21 and 2365 + 21 with it |
| The weekday row filled with `--table-header-background-color` over the card, inside the border, under the names and lines, its top corners on the inner radius | `CalendarCard.tableHeader`, `MonthGrid.onDraw` | `CalendarGeckoGeometryTest.theWeekdayRowIsFilledUnderItsLineAsHasTableHeaderIs`: the row 39.6 ± 1 and 28 under it; its line and a day line hold one divider line's ink over the fill (22.6, so 62 on one row) and the day line 24 over the card (52). Robolectric's canvas spreads a line at a fractional y over two rows where the device draws one, so the test sums them. `theLightWeekdayRowIsOpaqueF5F5F5WithRoundedTopCorners`: the light row is `#f5f5f5` itself and white under it, and the corner's first pixel inside the border stays the card's white |

### Result

No device run: this lane was barred from the emulator, so CI's next run on batch 7 is the check.

- The w150, w324 and w498 "+N" failures in all 12 untitled cases come from the box, which f7e974fae fixed (**verified**
  by replaying the gate on this run's screenshots), plus, at w150, the whole-px x the grid lane fixed (**read** from its
  run). The merged lane's emulator run matched all 18 calendar cases at the four widths.
- `s-calendar-title-living-room` at w498 and w672: the grid lane's clip and baselines (**read** from its run). w150 and
  w324 matched in this run, and they still depend on HA's scroll history.
- The weekday row's fill: **untested on a device**. The Robolectric test pins the drawn pixels against HA's, in the
  dark theme and the light one (`#f5f5f5`, opaque, its top corners rounded).
- `device-known.json`'s `w498/s-calendar-title-living-room` and `w672/s-calendar-title-living-room` ink entries (#1308)
  were filed against a row with no fill. The fill changes the ink gate's pixels over the whole weekday row, so those
  two entries may go stale: they stay as they are, and the next device run decides (`--prune-known` if it passes them
  by a clear margin).
- `device-known.json` still holds `w498/s-calendar-add_event_style-below: weight` (#1308), which the merged lane's prune
  kept. It needs a run that passes it by a clear margin (`--prune-known`) before it comes off; nothing here adds an entry.

## Transitions the reference draws wrong (#1401–#1403, #1425, 2026-12-02)

### Question

Three reporter issues hold the device run's transition cases: #1401 (an entity appears, 20 cases), #1402 (it goes
unavailable, 16) and #1403 (it comes back, 13), all filed from exp/vitro's run 46804049500. Two of their causes were
already put down to the reference, not Vitro: the thermostat and humidifier dial after `removed-to-added`, and the
to-do and shopping list checkboxes after an availability change. Which of the 49 card-widths are Vitro's to fix, which
are the reference drawing wrong, and can the second kind be proven rather than assumed?

### How we got here

- **Most of the issues' cases were already fixed** (verified on exp/vitro's push run 46952727794 at 6af92720d, the
  newest complete device run, all 12 shards downloaded one artifact at a time and every `report.json` read). Of the
  1,188 transition card-widths it drew, 1,166 match. Every case the three issues list matches, apart from 22: the
  logbook (the whole-view rebuild and the inline row's padding clip, batch 5), the button row (the rebuild), the
  layout card and the alert (the probe's viewport and the alert's line box), the calendar and media control (the "+N"
  placement and the artwork sampling), the narrow alarm panel (#1336), the light at 150 (its neighbour, the alarm
  panel), the sensor row (a probe reading) and the lists' 150 px and `removed-to-added` cases (the to-do lane's due
  line). Each fix is in the sections above; the run is what shows they hold.
- **What's left is exactly the two suspected causes.** The 22 open card-widths are `t-thermostat-removed-to-added` and
  `t-humidifier-removed-to-added` at 324, 498 and 672 (ink 93.0–97.6%, SSIM −0.37 to −0.63, region Δ0.71–0.78), and
  `t-todo-list-*` and `t-shopping-list-*` going unavailable or coming back at every width (ink 58.5–64.2%, region
  Δ0.19–0.23). The strips show the dial on the web side as wide as the card, cut off below with its −/+ buttons, and
  the web's checkboxes at the opacity they had before the change, where Vitro's are at the end state's. The rest of
  the list's ink is its row texts a device pixel apart, which the matching `removed-to-added` cases have too.
- **Is Vitro's end state the right one?** For the dial, a fresh GeckoView render says so: every static thermostat and
  humidifier case (`s-thermostat-*`, `s-humidifier-*`, `m-thermostat-climate-heat`, …) matches at 324–672. For the
  checkboxes there's no static unavailable list in the corpus, so the answer comes from the repro below: Gecko's
  *first* style of a disabled checkbox is 0.5, as Chromium's is and as Vitro draws.

### The dial: HA's bug, in every engine

**Read** (`hui-thermostat-card.ts` at frontend 20261125.1, lines 29–36 and 137–139; `hui-humidifier-card.ts` 28–35 and
138–139). The dial's `max-width` comes from a `ResizeController` that observes the card's host, and its callback reads
`shadowRoot.querySelector(".container")?.clientHeight`. With the entity missing, `render()` returns `hui-warning`,
with no `.container`, so the value is `undefined`. The device run lays its cards out in a Sections view, where a
thermostat's host takes 5 grid rows: its web dump has every `t-thermostat-*` host 312 CSS px tall, the same before and
after the change. A host that keeps its size doesn't fire the observer again, so the value stays `undefined` and the
control has no `max-width`. In a masonry view the host's height changes with the content and the dial recovers.

**Verified, without HA** (2026-12-02, `tools/vitro-parity/debug/engine-repro.mjs` on `resize-host.html`, a stand-in
card that renders a warning, then a container with a square dial, its observer on the host or on the container):

| Layout, observer | Entity from the start | Entity appears after load |
|---|---|---|
| Sections cell, on the host (20261125.1) | value 272, dial 272 × 272 | **value `undefined`, dial 500 × 500** |
| Sections cell, on `.container` (the upstream fix) | value 272, dial 272 × 272 | value 272, dial 272 × 272 |
| Masonry, either | value 500, dial 500 × 500 | value 500, dial 500 × 500 |

Chromium 141 and Gecko 159 (Playwright's headless builds) print the same table. The host harness's committed
reference for `t-thermostat-removed-to-added`, which headless Chromium captured from HA itself, has the same
oversized dial; the host harness compares structure only, so it never failed there.

**The fix upstream.** `home-assistant/frontend#56260` (merge commit `c196356d0`, 2026-11-30) observes `.container`
itself (`target: null`, `${this._resizeController.target()}` on the element, the element through `@query`). Its
description measures the same numbers in headless Chrome. It's on `dev` and in none of 20261125.1–20261125.4 (read
through GitHub's contents API, 2026-12-02), so the harness's pin can't carry it yet. These six entries should start
matching when `frontend_pin.py` moves to the first frontend release cut from `dev` after it, and `--prune-known` can
drop them then.

### The checkboxes: GeckoView's bug

**Read** (`hui-todo-list-card.ts` at 20261125.1, lines 473, 723 and 753–763; the shopping list card extends it):
`unavailable` is the entity's state, and a keyed `repeat` binds each item's `<ha-checkbox .disabled=${unavailable ||
…}>`, so the same checkboxes have `disabled` flipped in place. `ha-checkbox` extends Web Awesome's checkbox, whose
shadow stylesheet draws the disabled look as `:host [part~=base]:has(input:disabled){opacity:.5}` (the pinned build's
`frontend_latest/12622.651bcf31b8e247e9.js`).

**Verified** (2026-12-02, `engine-repro.mjs` on `has-disabled.html`, which this note's 2026-12-01 section wrote for
desktop Firefox): as the input's `disabled` toggles, Chromium 141 reads 1 → 0.5 → 1 → 0.5 in every variant. Gecko 159
reads 1 → 1 → 1 → 1 for the `:host` selector, whether the attribute or the property changes, and 0.5 throughout when
the input starts disabled. The light-DOM selector and the same one without `:host` update in both engines. So Gecko
doesn't invalidate a `:has()` whose subject follows `:host` in a shadow tree, and only its first style is right.

### What changed

- **A new tracking issue, #1425** ("Vitro parity: cases where the reference draws wrong", labeled `parity-keep-open`,
  open by design): one write-up per cause, with the upstream fix that will resolve the dial. The 22 card-widths'
  entries in `device-known.json` now name #1425, with the same checks as before (no gate moved).
- **The reporter follows those links** (`report_issues.py`, `holds`, `held_part`). A device family links to the
  reporter's own issue by its marker before it reads `device-known.json`, and a transition's marker is the whole
  direction (`device · native · transition:removed-to-added`). So moving the entries alone would have kept the dial on
  #1401, and once #1401 was closed by hand the next run would have reopened it. Now a device case that
  `device-known.json` links to an open, hand-filed `parity-keep-open` issue forms its own part of the family and goes
  to that issue first; a case moved that way no longer holds its old issue open. On run 46952727794 the dry run puts
  the three parts on #1425 and finds #1401, #1402 and #1403 closable: every case they recorded matches, or is #1425's.
  `test_report_issues.py`: a moved case goes to #1425 and its old issue closes; it doesn't reopen a closed one; a
  link to an issue without the label stays with the family's marker. The first two fail without the change (they
  read `#1300 (marker)` and a reopen of #1300).
- **No Vitro change.** No case under the three issues is Vitro's to fix on this run.

### What's left

- The four `w672/t-calendar-*` entries keep `shape` under #1400–#1403. They're the static calendar's difference
  (`s-calendar-base` and `calendar-month` hold the same check under #1308), SSIM 0.573 against the 0.50 gate in this
  run, so they stay as known. Once those issues close, the entries name closed issues, as `t-calendar-added-to-removed`
  already does with #1400; moving them to #1308 is a call for whoever prunes them.
- Why CI's GeckoView shows the checkbox quirk and this Mac's emulator didn't on 2026-12-02 is still **untested** (see
  the to-do list section above).

Confidence: the case sorting is **verified** on run 46952727794's reports and strips; the causes are **read** (HA's
source at 20261125.1, the pinned build's bundle, `home-assistant/frontend#56260`) and **verified** by the two repros in
Chromium 141 and Gecko 159; the reporter change is **verified** by its unit tests and a dry run against that run.

### How to reproduce

```sh
(cd tools/vitro-parity && npm ci) && node tools/vitro-parity/debug/engine-repro.mjs   # [--firefox <Playwright's Gecko>]
python3 -I tools/vitro-parity/report_issues.py <run 46952727794's vitro-parity-N folders> --run-url <its URL>   # dry run
python3 -m unittest discover -s tools/vitro-parity/test -p 'test_report_issues.py'
```

## The masonry layout-card's 2.7 px: four tiles at GeckoView's height (2026-12-02)

### Question

The coverage sweep's layout-card cases with `layout_type: masonry` (`s-layout-layout-card-margin-16px-4px`,
`s-layout-layout-max-cols-1`, `-max-width-400`, `-min-height-2`, `-width-200`) fail the host harness on one reason:
`bounds Δ2.7 px > 2.0`, Vitro's card 265.3 CSS px tall where HA's is 268. The texts, their sizes and x match. The
same gap in five cases that each change a different option pointed at one shared rule. Which one: the column's
padding, `card_margin` on the last card, the `min_height` rule, or the outer container's padding?

### How we got here

**The masonry rule is the same on both sides.** In layout-card v2.4.7 (`src/layouts/base-column-layout.ts`, the
version `cards.json` pins), `#columns` has `padding: var(--layout-padding)` (`4px 0px 4px 0px` by default), each
card in a column is `display: block` with `margin: var(--card-margin)` (`4px 4px 8px` by default), and `.column` is a
grid item, so the first card's top margin and the last card's bottom margin stay inside it while two cards' margins
collapse to 8. One column of four 56 px tiles comes to 4 + 4 + 4 × 56 + 3 × 8 + 8 + 4 = 268 px, the reference's
height (**read**). `LayoutCardView.placeColumns` lays it out the same way: the layout's padding on the card, the first
card's top margin, each card's bottom margin and `max(0, top − bottom)` between two, which is also 268 dp for 56 dp
tiles (**read**). `min_height` only decides which column a card goes in, and with one column it changes nothing.

**The gap is one device px per tile.** 2.67 CSS px is 4 device px at 1.5x. The report's text offsets step down a px
at a time from the first tile to the fourth: the names' dy is −0.06, −0.73, −1.40 and −2.06 CSS px
(`s-layout-layout-max-cols-1`, **verified**, host harness). A tile's one px is #1282: `TileCardView.measureCard`
snaps the tile's container where GeckoView snaps it, so a 56 CSS px tile is 83 device px tall, as the device run
measured it. The host's references are drawn by Chrome, which gives the tile 84.

**Masonry has nothing to do with it.** `s-layout-base`, `s-layout-layout-margin-0px-4px-0px-4px` and
`s-layout-layout-padding-4px-0px-4px-0px` stack the same four tiles in a one-column grid. They come out at the same
2.67 px and pass only through their `baseline.json` entries ("up to 2.7 px shorter tiles", #1282). The two-column
grids (`layout-card`, `s-layout-layout-grid-template-columns-1fr-1fr`) stack two tiles and stay at 1.33 px, under
the gate. The base case passed through its baseline entry, not because the grid lays out differently.

### Result

There is no Vitro change. A 268 px card would put the tile back at Chrome's 84 px and undo #1282 on the device, which
judges how a card looks. The five cases have the grid cases' known host drift. They get the grid cases'
`baseline.json` entries, the same way (`bounds` 2.7, measured `pixel` and `region`, the #1282 reason): the five turn
from `regression` to known drift, and no other result changes (verified 2026-12-02, host harness, 34 results).

Host harness, `VitroParityHarnessTest` with `GW_VITRO_ISLAND_E2E=1`, every `s-layout-layout*` and
`x-layout-card-*` case plus `layout-card`, `-masonry`, `-horizontal` and `-vertical` (46 results over the frames),
on the WSL build host (2026-12-02, **verified**):

| Status | Cases |
|---|---|
| match | 39 |
| drift (in `baseline.json`) | `s-layout-layout-margin-0px-4px-0px-4px`, `s-layout-layout-padding-4px-0px-4px-0px`: bounds 2.67 |
| regression | the five masonry cases above: bounds 2.67, `not in baseline.json` |

### What is unconfirmed

- The device run hasn't drawn the five masonry cases. That GeckoView draws them 265.3 px tall, as Vitro does, is
  **untested**; it follows from #1282's tile height and four tiles in one column.

## Cases from the census sample's common shapes (2026-12-02)

### Question

The branch sweep (`s-*`) sets one config field at a time. Real dashboards set several at once, nest cards and theme
them, and that's where earlier misses hid: a Mushroom template card with no icon, an island in a stack-in-card that
ignored card_mod. Which option combinations do real dashboards use most on the cards Vitro draws, and does the corpus
have them?

### How we got here

The island census's community sample (`tools/vitro-census/sample-manifest.json`) is the only record of real configs
the project keeps, so the shapes come from it. A shape is a card's type and the set of keys it sets, with a nested
object's own keys (`severity{green,red,yellow}`), a row list's key sets (`entities=[{entity,name}]`), `card_mod` as
one key, and for a container the set of its cards' shapes, so the nesting depth is part of it. Tap, hold and
double-tap actions and `view_layout` are left out: they don't change the drawing, and the sweep skips them too.

The first ranking took "native" from `CensusLocalTest`, the census's verdict, and drafted 40 cases. The routes dump
then sent 12 of them to HA's frontend: a gauge's `unit`, a sensor card's `line_color`, `vertical-stack-in-card`,
`input_datetime` and `input_text` rows, an auto-entities `area` rule, a camera tile. `CensusLocalTest` only asks
whether a card goes to an island. It never sees the view-level fallback (`webFallbackReason`) that `ParityRoute`
checks first, so it counts 2,334 configs as native where the strict rule draws 1,557. The ranking was redone with
the strict rule itself: each config was written as a temporary case into a throwaway detached worktree, routed by
`ParityRoutesDumpTest`, and the worktree was removed (**verified**, 2026-12-02).

### What we did

| Step | Configs | Shapes |
|---|---|---|
| The pinned sample as fetched (92 files; `Shah-Home/automation` is gone, as in [the census note](vitro-island-census.md)), census.py's walk, folders with 5 or more cards | 3,772 | |
| Routed natively by the strict rule (1,431 go to an island, 784 to HA's frontend) | 1,557 | |
| Drawable by the harness: core cards and the community cards `cards.json` pins (custom:button-card, the largest left out, isn't pinned) | 1,340 | |
| Standalone: not the inner card of auto-entities or entity-filter | 1,290 | 340 |
| Already in the corpus (any card at any depth of any case, before this change) | 466 | 57 |

From the shapes left, the cases take every shape with 6 or more configs, the 5-config shapes seen in 2 or more
dashboards, and the most common grid shape (4 configs) so a grid is among the nestings. Left out: `vertical-stack` with
no cards (12 configs: an empty `cards` or an `!include`) and entities cards with no `entities` (11 and 4), which HA
shows as config errors; `picture-entity` with `camera_view: live` (6 in 2 dashboards), whose video the harness can
only mask by hand; and the five 5-config shapes from a single dashboard. No `vertical-stack-in-card` config in the
sample routes natively ("Vitro keeps the inner cards' borders and gaps"), so none of the 38 has one.

Each shape is rebuilt in `combos.py` (`x-census-<shape>`, on the S1) with the matrix's made-up entities, a few
made-up helpers on a "House" device and a camera showing the fixture picture. Names, texts and card_mod sheets are
new; nothing from the sample is in the repo but these counts.

| Shape | Configs | Dashboards | Case (`x-census-…`) |
|---|---|---|---|
| tile: color, icon, name | 26 | 1 | `tile-color-icon-name` |
| entities: entity rows, header toggle off | 21 | 3 | `entities-rows-no-header-toggle` |
| entity-button: icon, name | 18 | 3 | `entity-button-icon-name` |
| vertical-stack: card_mod markdown over a card_mod glance | 16 | 1 | `vertical-stack-markdown-glance-cardmod` |
| picture-entity: camera, no name, no state | 15 | 1 | `picture-entity-camera-bare` |
| tile: icon, name | 13 | 2 | `tile-icon-name` |
| entities: entity ids, title, header toggle off | 13 | 6 | `entities-ids-titled-no-header-toggle` |
| picture-entity: camera, no state | 13 | 1 | `picture-entity-camera-no-state` |
| glance: rows with icon and name, title, no state | 13 | 2 | `glance-icons-titled-no-state` |
| entities: named rows, title, `grid_options` full width | 12 | 1 | `entities-sections-full-width` |
| button: no entity, icon, name, no state, `grid_options` 6×2 | 12 | 1 | `button-no-entity-grid` |
| light: icon, name | 12 | 2 | `light-icon-name` |
| glance: card_mod, columns, named rows, no icons | 11 | 1 | `glance-cardmod-columns-no-icons` |
| markdown: title, `grid_options` full width | 11 | 1 | `markdown-titled-sections-full-width` |
| entities: named rows, header toggle off | 10 | 5 | `entities-named-rows-no-header-toggle` |
| entities: entity rows, title | 10 | 4 | `entities-rows-titled` |
| glance: rows with icon and name, title | 10 | 1 | `glance-icons-titled` |
| entities: rows with last-changed and state color | 9 | 1 | `entities-last-changed-state-color` |
| picture-entity: camera, name, no state | 9 | 1 | `picture-entity-camera-named-no-state` |
| picture-entity: entity alone | 9 | 3 | `picture-entity-camera` |
| entities: entity rows, title, header toggle off | 8 | 3 | `entities-rows-titled-no-header-toggle` |
| tile: visibility | 8 | 1 | `tile-visibility` |
| entities: named rows, card_mod | 8 | 1 | `entities-named-rows-cardmod` |
| Mushroom template: vertical, fill_container, icon color | 8 | 1 | `mushroom-template-vertical-fill` |
| entities: named rows, title, header toggle off | 7 | 5 | `entities-named-rows-titled-no-header-toggle` |
| history-graph: named, 48 h, title, `grid_options` full width | 6 | 1 | `history-graph-timeline-48h-sections-full-width` |
| Bubble Card button: switch, state, attribute, empty `button_action` | 6 | 1 | `bubble-button-switch-attribute` |
| horizontal-stack of vertical-stacks (card_mod markdown and glance) | 6 | 1 | `horizontal-stack-of-vertical-stacks` |
| entities: rows with icon and name, title, header toggle off | 6 | 2 | `entities-icon-name-rows-titled-no-header-toggle` |
| Mushroom template: card_mod and color templates, vertical, features_position | 6 | 1 | `mushroom-template-cardmod-color-vertical` |
| history-graph: named, hours_to_show, title | 5 | 3 | `history-graph-named-titled-24h` |
| sensor: graph, detail, hours_to_show, name | 5 | 2 | `sensor-graph-detail-24h` |
| heading: heading_style, icon | 5 | 2 | `heading-title-icon` |
| auto-entities: an `include` filter into a titled entities card | 5 | 2 | `auto-entities-glob-titled` |
| horizontal-stack of light cards with icon and name | 5 | 2 | `horizontal-stack-lights-icon-name` |
| horizontal-stack of light cards | 5 | 2 | `horizontal-stack-lights` |
| conditional: a card_mod Mushroom template card | 5 | 2 | `conditional-mushroom-template-cardmod` |
| grid: tiles with color, icon, name | 4 | 1 | `grid-tiles-color-icon-name` |

### Result

All 38 route natively (`ParityRoutesDumpTest`), and the capture drew every one on the fake HA. On the host
(`vitro-parity-generated`'s task with `-PvitroParityCases` set to the 38, `GW_VITRO_ISLAND_E2E=1`, 2026-12-02,
**verified**), 36 match HA and 3 checks fail:

| Case | What fails |
|---|---|
| `x-census-auto-entities-glob-titled` | Vitro draws the title and no rows (82 px tall, HA 219): the `entity_id: "sensor.*"` pattern matches nothing in Vitro, though the strict rule claims the card |
| `x-census-markdown-titled-sections-full-width` | Vitro's card is 14.5 px taller than HA's (headings, a list and a table under a title) |
| `x-census-picture-entity-camera-bare` (a11y) | With `show_name: false` the picture card has no accessible name, on the card and in its More Info view |

None is in `open.json`, `baseline.json` or `a11y-open.json` yet, and no gate was changed. They're for the batch that
triages them. With the 38 cases the corpus has 97 of the 340 native shapes, covering 857 configs (466 before). The top
of what's left is the shapes set aside above.

### How to reproduce

`tools/vitro-census/shapes.py` does the grouping and the scratch-worktree routing (it refuses to write into the
checkout it runs from):

```sh
python3 tools/vitro-census/sample.py fetch tools/vitro-census/sample-manifest.json ~/census-sample
git worktree add --detach /tmp/census-scratch HEAD
python3 tools/vitro-census/shapes.py scratch ~/census-sample /tmp/census-scratch
(cd /tmp/census-scratch && ./gradlew :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*'     '-PvitroParityCases=zz-census-*' -PvitroParityRoutes=$HOME/census-sample/shape-routes.json)
git worktree remove --force /tmp/census-scratch
python3 tools/vitro-census/shapes.py rank ~/census-sample --skip x-census-   # the ranking before these cases
python3 tools/vitro-parity/combos.py --list | grep x-census          # the 38 cases
./gradlew :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' -PvitroParityCases='x-census-*' -PvitroParityRoutes=/tmp/routes.json
tools/vitro-parity/run.sh --refresh --cases 'x-census-*'
GW_VITRO_ISLAND_E2E=1 ./gradlew :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' --tests '*VitroA11yCorpusTest*' -PvitroParityCases='x-census-*'
```

## The census cases' three failures, traced (2026-12-02)

### Question

The census cases above left three checks failing on the host: an auto-entities card with an `entity_id: "sensor.*"`
include drew its title and no rows (82 px tall, HA 219), a titled Markdown card in a full-width sections slot was
14.5 px taller than HA's, and a camera `picture-entity` with `show_name: false` and `show_state: false` had no
accessible name, on the card and with its More Info open. Each looked like a Vitro bug. Which part of each was one?

### How we got here

**auto-entities.** The first guess was the glob: Vitro escaped everything but `*`, and the filter sorted its matches
by entity id. Reading auto-entities 1.16.1 (the release `tools/vitro-parity/cards.json` pins; `src/match.ts`,
`src/filter.ts`, `src/main.ts`, `src/sort.ts`) showed three real differences, but none of them explains *no* rows:
`sensor.*` matches the same three sensors either way. The reference did: its `states` was `{}`. The capture keeps
the states of the entities a config names (`referencedEntities`), and a glob names none, so Vitro's store was empty.
On a panel that never happens, because Vitro subscribes a view with auto-entities to every entity
(`CardRouter.followsAllEntities`), so most of the 136 px was a capture gap (**verified**, 2026-12-02: the old
reference, then a recapture with 3 states, the PNG byte for byte the same). What auto-entities does, and Vitro
didn't (**read**, auto-entities 1.16.1):

| Rule | auto-entities 1.16.1 | Vitro before |
|---|---|---|
| Order of an include's matches | `Object.keys(hass.states)`: the order HA added them (an entity removed and added again goes last) | sorted by entity id |
| A `*` glob | `*` becomes `.*`, anchored, nothing else escaped (`.replace(/\./g, ".")` is a no-op), so a dot is any character and `[ab]` is a class | every other character escaped |
| `name` | `entity.attributes?.friendly_name`: an entity without one has no name to match | Vitro's display name, made up from the id |
| Sort by `name` | `friendly_name \|\| entity_id.split(".")[1]`, compared with `localeCompare` (so `Power, sensor_battery_low, Temperature`) | the made-up name, by code point (capitals first) |
| An entity with no state | never matches a rule (`get_filter` needs `hass.states[id]`) | the same, since Vitro filters its store |

HA's reference drew the three sensors in the fixture's order (temperature, power, battery), not the id order Vitro
used.

**Markdown.** HA's `ha-markdown` sheet at the pinned frontend (20261125.1, the chunk with `--markdown-table-padding-block`)
is the one `MdCascade.HA` copies, rule for rule, apart from parts Vitro doesn't draw (`ha-alert`, `svg`, checkbox
items, `div:has(>table){overflow:auto}`), so no margin is wrong. The harness's per-text `dy` put the drift in every
block: +1.8 px after the h2, +0.28 px per list line, +1.9 px around the h3, +2.94 px per table row, and a probe test
of the card's views at 1.5x showed where the rows went. A pipe table is `border-collapse: collapse` with 1 px cell
borders. Each cell box took its whole border on both sides as padding (`(3.5 + 1) × 1.5 = 7` device px) and drew it,
and `MdTableView` put the 2 device px collapse width between rows as well, so every shared border counted three times:
33.33 CSS px a row against HA's 30.39 (22.4 + 2 × 3.5 + 1). In the collapsed model Chromium and Gecko both give a
cell half of each border it shares. A collapsed table's cells now take their padding alone and the table draws the
shared lines once: 30.67 px a row, the 0.27 px over HA being the line box in whole device px (**verified**, 2026-12-02).

That left 6.5 px. Swapping Blink's `line-height: normal` (Roboto's 1.17 em hhea line) into `CssLineBoxSpan.normalLine`
for one throwaway run (reverted) made the case match at 1.1 px (**verified**, 2026-12-02). So the rest is the
headings: HA sets `h1…h6 { line-height: initial }`, and Vitro lays `normal` out as GeckoView does on Android's Roboto,
a 1.32 em OS/2 typo line: a 20 px h2 is 26.67 CSS px there and 23.44 in Chromium, a 16.38 px h3 21.33 and 19.19.
That's the choice `markdown-basic` and `markdown-img-natural` record in `baseline.json` (7.7 and 3.2 px), not a bug.

**picture-entity.** `hui-picture-entity-card` at the pinned frontend sets no `aria-label` or `title` (its clickable
`.image-container` has `tabindex` and a `role` of `"0"`, nothing else). What a screen reader names is the footer
when it shows and otherwise `hui-image`'s still, `<img alt=${this.entity}>`: the card's entity id (**read**, chunk
`98046`, `hui-image` in chunk `83079`). The live player's `Preview of the … camera.` is only for `camera_view: live`.
Vitro now names a picture-entity card with no footer after its entity id, and leaves the name off while the
"Entity not found" warning, which names itself, is in its place. More Info's walk failed on the same card behind the
dialog, so the one fix covers both.

### What changed

- The capture (`tools/vitro-parity/capture.mjs`, `lib/states.mjs`): a config with auto-entities keeps every state the
  page held, in the page's `hass.states` order (`followsAllEntities`, `snapshotStates(…, pageOrder)`); every other
  case keeps its sorted, referenced states. `x-census-auto-entities-glob-titled` was recaptured.
- `EntityStore.ordered()`: the entities in the order they arrived. auto-entities, the matched-rows fallback check and
  an island's first `hass.states` read it, and `AutoEntitiesFilter` keeps that order, builds globs and matches `name`
  as auto-entities does.

A review of the first version found that arrival alone isn't HA's order. Vitro subscribes one view at a time: a view
without auto-entities follows the dashboard's entities (the current view's first), and a view with auto-entities
follows every entity. An entity kept the number it got from the first subscription that brought it, so opening a view
that shows `sensor.sensor_power` before the auto-entities view listed power, temperature, battery, where HA lists
temperature, power, battery. HA's frontend has one subscription to every entity, and on a reconnect it takes its whole
collection from the new subscription's first snapshot (the review's reading of the frontend; not re-read here). So the store now numbers every entity afresh, in the
snapshot's key order, when an every-entity subscription's first event lands (after removing what it lacks); a
narrower subscription's snapshot moves nothing (**verified** in `EntityStoreTest`, 2026-12-02). The same review
tightened the rest: `ordered()` copies each entity's number under one lock with the state map and sorts the copy (a
sort reading numbers the socket thread changes can throw "Comparison method violates its general contract"); a glob
or `/regex/` compiles once per pattern, and one that throws while matching (a deep `(a|b)+`) matches nothing; the
glob's end anchor is `\z`, since JS's `$` doesn't match before a final line break and Java's does; and text sort keys
compare with a `java.text.Collator` for HA's language, as `localeCompare` does.
- `MarkdownRenderer`: a collapsed table's cells take no borders of their own.
- `PictureCardView`: the bare picture-entity card's name.

### Result

Host, the 38 `x-census-*` cases (`vitro-parity-generated`'s task, `GW_VITRO_ISLAND_E2E=1`, `--no-daemon
--max-workers=2`, with `VitroA11yCorpusTest`, 2026-12-02, **verified**): 37 match HA and the a11y walk passes.
`x-census-markdown-titled-sections-full-width` is down from 14.5 to 6.5 px and still fails: what's left is GeckoView's
`line-height: normal` above. It isn't in `baseline.json`; whether to record it there, as for `markdown-basic`, is the
maintainer's call. The device run, which judges GeckoView, hasn't seen any of these cases yet (**untested**).

### How to reproduce

```sh
# auto-entities' source at the pinned release (MIT), read only
gh api 'repos/thomasloven/lovelace-auto-entities/contents/src/match.ts?ref=v1.16.1' --jq .content | base64 -d
# the recapture: collect, then capture, for the one case
node tools/vitro-parity/capture.mjs prepare --cases x-census-auto-entities-glob-titled
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' \
  -PvitroParityCases=x-census-auto-entities-glob-titled -PvitroParityCollect=true
node tools/vitro-parity/capture.mjs capture --cases x-census-auto-entities-glob-titled
# the 38 cases
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest \
  --tests '*VitroParityHarnessTest*' --tests '*VitroA11yCorpusTest*' '-PvitroParityCases=x-census-*'
```

## "Hall" and "Hal": a half px the dump allowed at an edge GeckoView puts on a whole px (#1305, 2026-12-02)

> **Superseded in batch 8 (2026-12-02):** a sibling lane (`edu/vitro-clip-advances`, in batch 7) fixed the same reading more generally: a name cut bare at its box is read at GeckoView's advances against its exact edge (`GeckoBareCut`, `ShownChars`), and its test `EntityRowViewTest.aNameCutBareAtItsBoxIsReadAtGeckosAdvances` pins "Hal" for this very row. The batch kept that fix, so `EntityRowView.nameClipEdge` below isn't in the code; the cause, the evidence and the emulator run stand, and this lane's known-entry prunes are kept.

### Question

The batch's device run 46964534124 still held three of #1305's cases: `entities-special-rows-theme-primary` (w150 and
w498), `entities-secondary-info` (SSIM 0.45–0.49 at every width) and `entities-nested-conditional` at w150 (`extra in
Vitro: "Hall"`, twice: HA reads "Hal"). The note above left the last one to the text-advances family (#1070). Is it
that, and what is left of the other two?

### How we got here

**The run predates the lane that fixed two of them.** It ran on b4963c750, which holds none of the entities-3 commits
(7ae7d4f9e, 5613c671b, 0ccb12f3e: the baselines, the icons and toggles from a row's unrounded top). Its SSIM failures in
`entities-secondary-info` and `entities-special-rows-theme-primary` are the "Before" numbers of the section above, which
that lane's runs took to 0.78–0.86. **Read** (`git merge-base --is-ancestor`), and **verified** again on the emulator
below.

**"Hall" isn't a difference in what is drawn.** In shard 9's b009 both screenshots, cropped at the name in the first row,
have the same column sums to within one grey level, and both show the second "l" as one bright column at 142 px into the
card. **Verified** (PIL on `web.png` and `vitro.png`). So it isn't the advances either: Android draws the glyphs where
Gecko does. Roboto's own advances (2048 units to the em) at 21 device px are 14.97 ("H"), 11.42 ("a") and 5.10 ("l"),
1260 app units for "Hal": 31.5 px, the web box's width (20.999985 CSS px). The earlier note's "Android's is 31.0" was
the dump's whole-px box, not a width. **Read** (fontTools on the SDK's Roboto-Regular.ttf, and the web dump).

**The reading differed.** The name is clipped at `.info`'s padding box, which ends where `ha-entity-toggle` (38 px)
starts after the card's 16 px padding: on a card of whole device px, 9000 − 2 × 40 (the 1 device px border) − 960 −
2280 = 5680 app units from the card's inner left edge, 142.0 device px, 143.0 from the card's outer one. That is a whole
device px, and it is the px Vitro's `EntityRowView` clips the name at too. The second "l" starts at 109 + 31.5 = 140.5
and its middle lies at 143.05. Both readers count a letter as shown when its middle is inside the clip. The web probe
(`lib/devicepage.mjs`) compares with 143.0 exactly, so the "l" is out ("Hal"). `VitroDump` allows half a px past any
whole-px clip, for the fraction a Gecko box can end on and a view's clip can't hold, so it took the "l" in at 143.5
("Hall"). At a toggle there's no such fraction. **Read** from both readers and the dumps; the arithmetic matches the web
boxes.

**Why only this name.** Across every entities, `m-entities-*`, `locale-*-entities` and `s-*` entities case in that
run's dumps, "Hall Lamp" is the one text whose shown letters differ between the two sides: no other cut letter's middle
fell in the half px past its edge. The other cut names in the same card ("Stai", "Por") have their next letter well past
it. **Verified** (each case's texts paired by text and shown letters, all twelve shards).

**Rows ending in a state keep the half px.** There `.info` ends where the state's `div` starts, and that box is the
text's width in app units, which falls between px. Vitro's state box is the text's width in whole px, rounded up. The
dump can't know Gecko's fraction there.

### The fix

- `EntityRowView.nameClipEdge()`: a cut (squeezed) name in a row ending in a toggle reports its clip edge as exact,
  when the toggle (38 px) and the row's padding (16 px) are whole device px at the screen's density (1.5, 2, 3) and the
  edge is the row's end less both. Otherwise null: no cut, right to left, a state at the end, a fractional toggle.
- `EntityRowView.DrawnText.exactRight` carries it, and `VitroDump` passes it as the drawn text's exact right edge, which
  it already reads with no slack (`ExactTextClip`'s path: `min(clip.right + 0.5, exactRight)`).

Nothing Vitro draws changes. Only the dump's reading of that one edge moves, to the web probe's rule, and no gate moves.

Tests: `EntityRowViewTest.aNameCutAtItsToggleIsClippedOnGeckosOwnEdgeWithNoFractionLeft` (the toggle row of "Hall Lamp"
at 150 px: the edge is the toggle's left and the row's clip, the reader's rule gives "Hal" and with the half px "Hall";
a state row has no exact edge), on Android 8, 10 and 14. With `EntitiesColumnTest` and `DeviceKnownTest` (the pruned
list's own rules): 95 tests, 0 failures, 2026-12-02.

### Result

`gw_devparity_api29` on this Mac (1.5x, `setprop ctl.restart zygote` in place of the framework restart, as before),
`device.sh --cases 'entities*,m-entities-*,locale-*-entities,s-entities-*'`: 33 cases, 28 drawn (5 `s-entities-*` HA's
frontend draws with Vitro on too), 9 screens in 280 s, **112 of 112 card-widths match**. **Verified**, 2026-12-02.

| Case | 150 | 324 | 498 | 672 |
|---|---|---|---|---|
| `entities-nested-conditional` | match, 0.86 ("Hal" on both sides; was "Hal"/"Hall") | match, 0.90 | match, 0.79 | match, 0.90 |
| `entities-secondary-info` | match, 0.86 (0.49 in 46964534124) | match, 0.85 (0.48) | match, 0.78 (0.45) | match, 0.85 (0.48) |
| `entities-special-rows-theme-primary` | match, 0.86 (0.50) | match, 0.86 | match, 0.79 (0.41) | match, 0.86 |

The run named seven `device-known.json` entries stale (listed, and passing by a clear margin): `w150/entities-buttons`,
`entities-controls-light` at 324, 498 and 672, `w150/entities-nested-conditional`, and `entities-secondary-info` at 324
and 672. They're out. Each also passed in 46964534124 or, for `entities-secondary-info`, in both of entities-3's runs.
`w150/entities-special-rows-theme-primary`'s region entry stays: the run doesn't call it stale.

### What's left

- The same half px can still read one letter more in Vitro where a name is cut before a state, if a letter's middle
  falls within it. None did in this run or in 46964534124.
- One local run. The next full CI run of the batch is the one that can close #1305.

### How to reproduce

```sh
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<a port of your own> ANDROID_SERIAL=<the emulator>
tools/vitro-parity/device.sh --cases 'entities*,m-entities-*,locale-*-entities,s-entities-*' --out <dir>
python3 -I tools/vitro-parity/debug/device-dump-read.py slot <dir> entities-nested-conditional 150   # "Hal" on both sides
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*EntityRowViewTest*' --tests '*EntitiesColumnTest*'
```

## More Info and stylesheet cases on the device (#1258, 2026-12-02)

### Question

The device run is Vitro's visual judge, and `lib/batches.mjs`'s `skipReason` left two groups out: the 24 More Info
cases (`more_info`: `more-info-*` and `ha2611-more-info-update-notes`) and the 3 cases with their own stylesheets
(`resources`: `font-cardmod`, `font-markdown`, `font-theme-web`). Nothing judged how they look; the host checks their
structure only. Can the device run draw them, on both sides, the way the host capture does?

### How we got here

**More Info.** The run compared cards only: every crop is a card's rect, read from each side's dump. The host capture
already compares a dialog (capture.mjs's `openMoreInfo` and `DIALOG_JS`, `ParityRender`'s `view.openMoreInfo`): it
opens the dialog over the card's view once the card settled, and crops the dialog's surface as the one slot. Three
ways to bring that to the device were weighed:

- *A second capture on every More Info screen* (the cards first, then the dialog): the cards are drawn elsewhere
  already (the same card types, in other cases), and a second capture doubles the screen's time and the code's paths.
- *A dialog-only page* (HA's `more-info-entity-id` URL, no card): HA's frontend would open it, but Vitro has no such
  URL, and the host opens it over the card's view. Rejected to stay like the host.
- *The dialog as the screen's slot, once the cards are in* (chosen): a More Info case gets a screen of its own (its
  batch key is the case), its card is drawn at the four widths as any card, and when the screen is ready the test
  opens the entity's More Info on each side and waits again, now for the dialog. Each side's dump then holds one slot,
  the dialog's surface, and only the texts inside it, so the rest of the run (stability, the held clock, blank
  checks, moving slots, the report's crops and gates) works on it unchanged. It's keyed `dialog/<case>`.

How each side opens it, as a tap on the card would: on the web side the probe (`moreInfoDialog`, `lib/devicepage.mjs`)
sends HA's `hass-more-info` to `home-assistant` and reads the dialog the same way capture.mjs does (the `<dialog>` in
the `wa-dialog` or `wa-drawer` that `ha-adaptive-dialog` picked, once `ha-more-info-info` is in); in Vitro the test
calls `VitroView.openMoreInfo`, and `VitroDump` reads the sheet's surface (`MoreInfoSheet.surface`). A text under the
scrim isn't the dialog's even where it lies inside the dialog's rect: on the web side only texts the dialog holds count
(no geometric fallback), in Vitro only the sheet's views are read. The emulator's animations are off for the whole run
(`lib/emulator.mjs`), as the host turns them off while its sheet draws.

**The masks.** The first emulator run of the dialogs (12 cases) failed 11 of them, 7 with one same pair of numbers:
shape SSIM 0.00 and region Δ0.39. The side-by-side showed why: HA's dialog has Settings (a gear) and its ⋮ menu in
its header, which the fake's admin user sees and Vitro's sheet leaves out by design. The host masks exactly that
(`masks` in 17 of the More Info cases, "HA's admin-only Settings and menu buttons"), but the device report never read
a case's masks: until now every device unit was a card, and the one card case with masks (a live camera) is judged
unsettled by rule. So a More Info case's dialog now takes its case's masks as the host reads them (CSS px from the
slot's top-left, a negative x from HA's slot's right edge), out of the pixel diff, the ink and the shape on both
crops; cards keep every pixel. Compared again with the masks (the same captures), 5 of those 12 matched, and the 7 that
still fail show what the dialog draws differently (below).

**Stylesheets.** The host capture adds a case's sheets to its page itself (a `<link>` per sheet, as HA's
`loadLovelaceResources` does) and Vitro's host test gets them from `ParityRender`'s `lovelace/resources` answer. On the
device neither side can be reached that way: HA's page is GeckoView's and Vitro asks the fake HA. So the fake lists the
screen's sheets as Lovelace resources (`lovelace/resources`, after the community cards), from `POST /vitro-parity/case`'s
new `resources`, until the next screen: HA's frontend loads them as on a panel, and Vitro's `WebFonts` loads the fonts
they declare. The files were already served at `/local/vitro-harness-fixtures/` from the corpus's `fixtures/`. A
sheet reaches every card on its page, so the sheets are in the batch key: only cases with the same ones share a screen.

**`affected.py`.** It mirrors `skipReason` (`drawn`), and treated the More Info sheet's code as never on a device
screen. Now a change to `cards/MoreInfo*.kt`, or to what `VitroView` names only where the sheet opens, picks the More
Info cases (a pseudo card type, `(more info)`, as `(island)` stands for every island).

`route: frontend` cases stay skipped: Vitro hands their view to HA's frontend, so both sides would be HA's.

### Results

`gw_devparity_api29` (API 29, SwiftShader), 1.5x on the 1080 × 5400 canvas, `tools/vitro-parity/device.sh --cases …`
on this branch, two runs of 12 and 16 screens (2026-12-02, **verified**). Every case was drawn and compared on both
sides: each More Info screen's dump held one slot on each side, the dialog (`b000 web: 1 slots, 22 texts`, `b000
vitro: 1 slots, 19 texts`), and no screen failed, timed out or went unready. A More Info screen took about 30 s (12
screens in 341 s). The first run's captures were compared again after the masks change (the same PNGs and dumps).

| Group | Compared | Match | Fails, and on what |
|---|---:|---:|---|
| More Info dialogs | 24 | 12 | 12, in four families below |
| Stylesheet cases, four widths each | 12 | 7 | `font-cardmod` at all 4 widths: weight −13.5% to −13.8% on "Off" (Vitro's lighter); `font-markdown` at w150: size Δ2.7 px |
| Controls (`tile-light`, `entities`, `vertical-stack`) | 12 | 12 | none: the run is unchanged for cards |

The dialogs that match: `more-info-alarm-disarmed`, `-activity-binary-sensor`, `-activity-sensor`, `-alert-idle`,
`-alert-on`, `-input-select`, `-number-slider`, `-select`, `-sensor-history`, `-sensor-statistics`,
`-vacuum-cleaning`, `-vacuum-docked`. The ones that fail, by what the side-by-sides show (**verified** by eye on the
report's strips; the causes in Vitro's code are **untested**):

| Family | Cases | What differs |
|---|---|---|
| A relative day's capital | `more-info-activity-binary-sensor-quiet`, `-activity-device-tracker-quiet`, `-activity-sensor-quiet`, `-input-button`, `-input-number-box` | HA's Activity reads "Yesterday", Vitro's "yesterday" |
| A device tracker's state | `more-info-activity-device-tracker` | HA "Away", Vitro "Not home" (the state row and the Activity entries) |
| An update entity's dialog | `ha2611-more-info-update-notes`, `more-info-update-notes`, `-update-installing`, `-update-skipped` | Vitro's state row reads "On" where HA's reads "Update available"; the header's device name weighs −19.7%; the versions block sits tighter (the dialog 6.7 to 8.7 px shorter); Vitro's footer has square bottom corners |
| A timestamp entity's history colors | `more-info-button`, `more-info-event` | the timeline bars and the Activity dots take other colors than HA's (HA: blue, amber, red; Vitro: amber, red, teal, or purple, pink, brown) |

Both sides drew each sheet's font (Pacifico, Comic Neue, the theme's web font) on the stylesheet screens: the web
dump's `family` names it and the strips show it on both sides. Nothing was added to `device-known.json`; the root
files these from CI's run.

### What it rules out

- That the dialog crops are off: the alert, select and sensor dialogs match within 0.5% ink, so the crop, the
  readiness and the held clock hold for a dialog as for a card.
- That a case's stylesheet needs a page of its own on the device: through `lovelace/resources` HA's page loads it on
  the screen's first load, as a panel's does.

### What is unconfirmed

- CI's emulator (x86_64, `swangle_indirect`) hasn't drawn these yet; the root's CI run is the first.
- An entity whose More Info Vitro hands to HA's frontend (`MoreInfoRoute`) would show no sheet; none of the 24 does.
  The report then lists the case with the ones the device doesn't compare, which is untested on the emulator.
- The first emulator start for these runs died right after the framework restart (`Failed to find ColorBuffer`, the
  local QEMU crash in this note's earlier sections); the second start ran both runs cleanly. The local runs use
  `setprop ctl.restart zygote` in place of `stop`/`start`, reverted after each run.
- `picture-glance-camera-live` still isn't masked on the device: the masks apply to a dialog only, and that case stays
  unsettled by its live-camera rule.

### How to reproduce

```sh
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<your port>
ANDROID_SERIAL=emulator-<port> tools/vitro-parity/device.sh \
  --cases 'ha2611-more-info-update-notes,more-info-*,font-*,tile-light,entities,vertical-stack' --out build/vitro-parity-device-mi
```

### Tests

| What | Where |
|---|---|
| A More Info case gets a screen of its own that names its entity; stylesheet cases share a screen only with the same sheets; every `more_info` and `resources` case is drawn now | `test/batches.test.mjs` |
| The probe opens HA's More Info once, reads the dialog as the one slot and only its texts | `test/devicepage.e2e.test.mjs` (`GW_VITRO_DEVICEPAGE_E2E=1`) |
| The fake lists a screen's sheets after the cards' and drops them with the next case; only `type: css` under the fixtures folder | `test/test_fakehome.py` |
| More Info code reaches the More Info cases in `affected.py` | `test/test_affected.py` |
| `dialog/<case>` keys in reports and `device-known.json` | `DeviceKnownTest` |

## The More Info and stylesheet cases made to match (#1258, 2026-12-02)

### Question

The section above made the device run draw the 24 More Info dialogs and the 3 stylesheet cases, and left 17 of their
units failing. They are real differences Vitro always had; the run had just never judged them. What draws differently in
each, and is it Vitro, the probe, or the reference?

### How we got here

**The full list first.** Both of that section's capture sets (12 and 16 screens) were compared again with the current
report code (`device.sh --compare-only`, no emulator), so every one of the 27 cases was judged with the masks in: 17
units failed, 7 in the first set and 10 in the second.

| Family | Units | What the report said |
|---|---|---|
| A relative day's capital | `more-info-activity-binary-sensor-quiet`, `-activity-device-tracker-quiet`, `-activity-sensor-quiet`, `-input-button`, `-input-number-box` | text: HA "Yesterday", Vitro "yesterday" |
| Untranslated states | `more-info-activity-device-tracker`, `ha2611-more-info-update-notes`, `more-info-update-notes` | text: HA "Away" / "Update available", Vitro "Not home" / "On" |
| The update dialog | `-update-installing`, `-update-notes`, `-update-skipped`, `ha2611-…` | weight −19.7 % on "Hallway Display", size Δ6.7–8.7 px, shape and region |
| Timeline colors | `more-info-button`, `more-info-event` | ink 78–83 %: every bar and dot one palette step off |
| A tall web font | `font-cardmod` w150/w324/w498/w672 | weight −13.5 % to −13.8 % on "Off" |
| A web font's line | `font-markdown` w150 | size Δ2.7 px |

Each was then traced to HA's source at the pinned frontend (`20261125.1`, its git tree in
`~/.cache/glassworks-perf/src`), or to its built CSS where the rule lives in a library (webawesome).

**"Yesterday".** state-info's time in a dialog is `<ha-relative-time capitalize>` (`src/components/entity/state-info.ts`),
which runs `capitalizeFirstLetter`. Vitro's three dialog state rows (`MoreInfoSheet`, `MoreInfoStateCards`,
`MoreInfoUpdate`) printed `relativeTime` as is. "2 hours ago" reads the same either way, which is why only the cases
whose last change was a day back failed.

**"On" and "Not home".** The words come from `component.<domain>.entity_component._.state.*`, which Vitro asks HA for
only for the domains of the entities it follows (`HaDashboardClient.loadDisplayFor`). A run of just the two screens
drew "Update available" and "Away": nothing was followed, so everything was, and every domain's words loaded. In a
longer run, logging the follow (a temporary `Log.i`, removed) showed every screen following exactly one entity, a
`button.*`. The fake serves the run's screens as one dashboard, so Vitro follows the union of the views' entities.
An update or a device tracker that only a markdown card names is outside it, and its domain's words never load. This
is a real gap and not the harness's: HA's frontend holds every state and loads `entity_component` for every component,
so a More Info opened from a markdown's tap, a logbook entry, or a large dashboard's other view has its words, where
Vitro's didn't. The sheet now follows the entity it opens (`ctx.watchEntity`, the path a card takes for an entity it
reads at runtime). The new subscription's first event loads that domain's words and icons, and the sheet draws again.
The run after that fixed the update dialogs and left the tracker's Activity rows on "Not home": the words now came, but
after the logbook stream's first rows, and the rows were written only when the stream or the day changed. They are now
written again when HA's words change (`HaDisplay.labelRevision`, checked on each change of the sheet's entity, which a
display load sends to every subscriber).

**The update dialog.** Three causes, each read from HA's source:

- The breadcrumb ("Hallway Display" over "Firmware") is a `<button>` for an admin and a `<p>` for anyone else
  (`ha-more-info-dialog.ts`, `isAdmin`). A button's UA font resets the weight to 400; the `<p>` inherits the header
  title's 500 (`.header-title`, `ha-dialog-header.ts`). The update cases' fixture has `"admin": false`, and the other
  More Info cases' user is an admin, which is why only the update cases failed. Vitro drew 400 always; now 500 for a
  user who isn't an admin (`moreInfoBreadcrumbWeight`).
- The h3, the version rows and the release link sit on `line-height: normal` lines: GeckoView's for Roboto, 28 device px
  for 14 px at 1.5x (the typo line, 1.3188 em), where Vitro's text lines were 24. The web dump showed the rows 28.07 px
  apart and the h3's text box 29 px tall on a 32 px line. Each row was 4 px short, and the dialog 13 px; with each view
  at least `CssLineBoxSpan.normalLine` tall and centered, the rows land where HA's do.
- The footer's bottom corners: the dialog's `GradientDrawable` took its radius as an array of 8, whose outline is a path,
  and Android before 13 doesn't clip to a path outline. The footer's square fill covered the rounded corners. One
  `cornerRadius` gives a round-rect outline, which clips.

The installing dialog then still failed shape (SSIM 0.17) on three things that move or are disabled:

- The progress bar's loading highlight (`.progress-bar::after` in `ha-progress-bar.ts`): half the bar wide, over the whole
  track and not just the indicator, a gradient through `oklch(from var(--indicator-color) 85% c h)` at half opacity, swept
  by an infinite animation. The web probe's freeze cancels infinite animations (`lib/devicepage.mjs`), which leaves it
  at rest at the bar's start (translateX 0). Vitro drew nothing with animations off, and while animating clipped it to the
  indicator in a lighter HSV color. It now draws HA's color over the track, and at rest without animations.
- The Update button's spinner: webawesome's `.indicator` at rest is `stroke-dasharray: 0.597C 0.796C` from
  `stroke-dashoffset: -0.04C` (from the built CSS, `frontend_latest/66352…js`): an arc from 14.4° to 229.3°, clockwise
  from 3 o'clock. Vitro's still frame was 270° from 12 o'clock.
- The disabled Skip: webawesome's button sets `:host([disabled]) { opacity: .5 }` (`app…js`), and ha-button resets only
  `.button.disabled`'s own opacity. Measured on the captures: HA's "Skip" peaked at 61 on its 28 background and Vitro's at
  94, both in `--ha-color-on-disabled-quiet` (#5e5e5e). `HaButton` now draws a disabled button at half opacity.

**Timeline colors.** `computeTimelineColor`'s generic colors come from a module-level map in `timeline-color.ts`: one
graph color per state value, in the order the page first meets them. HA's page is a fresh one on every screen; Vitro's
`HaTimelineChart` map lives as long as the test process, across every screen, so a button's timestamps took the colors
after those an earlier screen's timeline had used (the side-by-side: HA blue, amber, red; Vitro amber, red, teal). The
host harness already resets it per case (`ParityRender`); `DeviceParityRun` now does it per Vitro screen. The probe was
reading a state the reference never has, not a Vitro bug: a panel's page and Vitro both keep their maps for their
lifetime.

**A tall web font (`font-cardmod`).** Pacifico has a 1.756 em content area (hhea and typo 1303/−453, USE_TYPO_METRICS).
On the tile's 12 px state line (`line-height: 1.2`: 21.6 device px at 1.5x) that's 31 px of content on a 22 px line.
CSS centers a line's content area on its line box, half the leading above and half below, also when the leading is
negative. The web dump's text box was 31 px tall and sat 4–5 px above Vitro's, and the strip showed HA's "Off" cut
evenly by the span's `overflow: hidden` while Vitro's lost its ff descenders. Android's `CENTER_VERTICAL` centers only a
text shorter than its box; a taller one starts at the top and overflows at the bottom, where the view clips it. So the
weight gate saw a lighter "Off" because part of it was clipped away. `GeckoCutText.lineBoxShiftPx` puts a one-line,
vertically centered line where GeckoView does, its baseline at `(box − A − D) / 2 + A` rounded (A and D as GeckoView
rounds them), and `VitroDump` reads the text where it's drawn. It acts only past a px of rounding: Inter's 1.21 em on a
1.2 line overflows by at most a px (21 on 22, 29 on 29), where Android's place stands, as the rest of the run measured it.

**A web font's line (`font-markdown`).** GeckoView takes a USE_TYPO_METRICS face's ascent and descent from OS/2's typo
values, rounded to a device px, and any other face's from FreeType's hhea values, rounded out
(`CssLineBoxSpan.geckoAscentDescent`). It knew only Roboto and Inter, so Comic Neue (USE_TYPO_METRICS, 900/−250) was
rounded out: 14 px at 1.5x was 19 + 6 px where GeckoView has 19 + 5 (the web dump's text box: 24), and the h3's
`line-height: normal` was 30 px where GeckoView's is 28. The card stood 2.7 px taller at w150 (the widest wrap) and 1.9 to
2.1 px elsewhere, under the 2 px gate. `WebFonts` now reads each face it loads (`Sfnt.metrics`: `head`, `hhea`, `OS/2`)
and registers it (`CssLineBoxSpan.registerWebFace`), so its lines round as GeckoView rounds them.

### Results

`gw_devparity_api29` (API 29, SwiftShader, 1.5x on the 1080 × 5400 canvas), `tools/vitro-parity/device.sh --cases
'ha2611-more-info-update-notes,more-info-*,font-*,tile-light,entities,vertical-stack'`, 2026-12-02 (**verified**):

| Group | Units | Before (the earlier captures, compared again) | After | Runs to get there |
|---|---:|---:|---:|---|
| More Info dialogs | 24 | 12 match | 24 match | fix run 1: 20 of 24 (the three untranslated states left, and the installing dialog's shape); then 23 of 24 (the tracker's Activity rows); then 24 |
| Stylesheet cases, four widths each | 12 | 7 match | 12 match | 12 from fix run 1 on |
| Controls (`tile-light`, `entities`, `vertical-stack`) | 12 | 12 match | 12 match | unchanged in every run |

The last run: 28 screens in 723 s on the first emulator start, 48 of 48 units matching, the report's gate passing with
nothing added to `device-known.json` and nothing pointed at #1425. Per case:

| Case | Cause | Fix | Result |
|---|---|---|---|
| `font-cardmod` (4 widths) | Pacifico's content area overflows the tile's 1.2 line; Android anchors it at the top and clips the bottom | `GeckoCutText.lineBoxShiftPx` centers the line on its CSS line box; `VitroDump` reads it there | match at w150, w324, w498, w672 |
| `font-markdown` w150 | Comic Neue's ascent and descent rounded out, not as its OS/2 typo values; the h3's `normal` line 2 px tall | `Sfnt.metrics` + `CssLineBoxSpan.registerWebFace` | match at every width |
| `font-theme-web` | (matched before) | Bitter is registered too; its tile line doesn't overflow | match at every width |
| `-activity-*-quiet` (3), `-input-button`, `-input-number-box` | state-info's time is `capitalize`d | `HaFormat.capitalize` in the three dialog state rows | match |
| `-activity-device-tracker` | its domain's words never loaded; then the Activity rows weren't written again | the sheet follows its entity; the rows rewrite on a label change | match |
| `-update-notes`, `ha2611-…-update-notes` | the same unloaded words ("On"); breadcrumb weight; `normal` lines; square footer corners | follow; `moreInfoBreadcrumbWeight`; `normalLine` rows; one `cornerRadius` | match |
| `-update-skipped` | breadcrumb weight, `normal` lines, footer corners | as above | match |
| `-update-installing` | as above, plus the resting progress highlight, spinner arc and disabled Skip | `HaProgressBar`, `HaSpinner`, `HaButton` at rest as HA's | match |
| `-button`, `-event` | Vitro's generic timeline colors carried across screens | `DeviceParityRun` resets them per Vitro screen | match |

### What it rules out

- That the 17 failures were the probe's crop or readiness: each traced to a rule in HA's source or built CSS, and the
  same captures matched once Vitro drew that rule.
- That the device tracker's and the update's words were the fake's: in a run where Vitro followed every entity it asked
  for those domains, the fake answered (17 and 15 keys), and the dialogs drew HA's words. In the longer runs Vitro never
  asked.
- That any of these is a reference bug: nothing went to #1425, and nothing was added to `device-known.json`.

### What is unconfirmed

- CI's emulator (x86_64, `swangle_indirect`) hasn't drawn these yet.
- A sheet's entity is followed through `VitroEngine.watchRuntimeEntity`, which waits `RUNTIME_RESUBSCRIBE_MS` and is
  capped at `MAX_RUNTIME_ENTITIES`. Past the cap, a More Info for an unfollowed entity still shows the old words
  (**untested**; no case reaches the cap).
- `lineBoxShiftPx` acts on any vertically centered one-line `GeckoCutText`. Only the tile's lines were run with a font
  tall enough to trigger it (**verified** for `font-cardmod`). Other cards' one-line texts in such a font are
  **untested**.
- The local emulator crashed once right after the framework restart ("Failed to find ColorBuffer"), even with
  `setprop ctl.restart zygote`. The run was started again with a watchdog that restarts the emulator when QEMU dies;
  the runs above then went through on the first start.

### How to reproduce

```sh
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<your port>
ANDROID_SERIAL=emulator-<port> tools/vitro-parity/device.sh \
  --cases 'ha2611-more-info-update-notes,more-info-*,font-*,tile-light,entities,vertical-stack' --out build/vitro-parity-device-mi
# The earlier captures, judged again by the current report: tools/vitro-parity/device.sh --compare-only --out <dir>
```

### Tests

| What | Where |
|---|---|
| The version rows, h3 and link are at least GeckoView's `normal` line, centered; the state row's age is capitalized | `MoreInfoUpdateTest` |
| A non-admin's breadcrumb is 500, an admin's 400 | `MoreInfoUpdateTest` |
| The dialog's outline is a round rect that clips its footer | `MoreInfoUpdateTest` (`w1440dp-h720dp`) |
| The sheet follows its entity | `MoreInfoUpdateTest`, `MoreInfoActivityTest` |
| The Activity rows are written again once the domain's words arrive ("Away") | `MoreInfoActivityTest` |
| A disabled button is half opaque; the spinner's resting arc; the highlight's OKLCH color | `MoreInfoUpdateTest` |
| A face's metrics read from its tables (TTF, WOFF); a USE_TYPO_METRICS web face rounds as GeckoView; an unknown one is rounded out | `WebFontLineBoxTest` |
| Pacifico's line centered on its line box (baseline 19 px down, not 23); Inter's left where Android puts it | `WebFontLineBoxTest` (native graphics) |

## Chart labels on GeckoView's accelerated canvas, and this Mac's short screen (batch 7's borderlines, 2026-12-02)

### Question

An emulator regression check of batch 7 (#1423) on this Mac, at 667b38e63, reported cards that CI's exp/vitro run
46952727794 had as match: `s-statistics-graph-*` and `t-statistics-graph-*` at SSIM 0.46 (w150, w324), and
`t-calendar-*` on the weight of the "+1" link (−12.9 to −13.1% at w150, −15.2% at w324, −6.1% "+1 more" at w498).
Borderline cards don't fail the gate, but they sit by a threshold and can't close an issue. Was each a real Vitro
difference, or only this Mac's emulator, whose screen comes out 1620×7200 where CI's is 1620×8100 (50 screens of that
full run drawn again in halves for running past it)?

### How we got here

**CI's run was the wrong baseline.** 46952727794 ran exp/vitro at 6af92720d, before batch 7's code. Batch 7's own CI
run, 46964534124 at b4963c750 (`gh run download 46964534124 -n vitro-parity-N`, shards 0 and 4 to 10), reports the
same borderlines with the same numbers: the four `t-calendar-*` cases at −13.1/−15.2/−6.2%, and six statistics cards
at 0.46. So none of them were this Mac's alone (**verified**, its `report.json`s).

**The calendar was fixed on the way.** Both runs above predate calendar-4 and calendar-5. At the branch head
(223a66f91, with f7e974fae's weigh box), every calendar card matched on this Mac (runs A and B below, 72 of 72 each),
and in head's own CI run 47012380112 all 206 calendar and statistics graph cards match (**verified**).

**The statistics graphs: one label, one row.** Every failing chart is 200 CSS px tall, and in each the "20" y label
(centered 148.2 CSS px down, device row 222.3) ends a device row higher on the web side than in Vitro (bottom ink row
226 against 227). The grid, the split lines (31.7, 79.55, 150.59, 222.44, 270.3 device px) and every other label are
the same on both sides and in both states, and the glyphs are the same bitmap moved by one row (ink centroid −2.08
against −1.12 rows from the center; the other labels move under 0.03). A temporary probe field read each label's
zrender element at capture (`labels`: text, transform, `style.y`, animators): "20" sat at exactly 148.2 with no
animation in both states, in the same font string (`normal normal 12px Roboto, Noto, sans-serif`). So HA laid the label
out the same way and GeckoView drew it a row apart (**verified**, run A).

Ruled out on the way:

| Suspect | Test | Result |
|---|---|---|
| The screen drawn in halves | Run B, `-skin 1620x8100` (CI's), 0 halved screens | Still 30 of 36 "20" labels on the high row |
| The harness's chart redraw once HA's Roboto loads (1d886e5d6) | A temporary mark on each chart `redraw()` resized | None were redrawn in run B (the faces were in before any chart drew), still high |
| A font race | Faces' status at capture | All six weights loaded |
| One page state | Rows per chart | Both rows on one screen: run B's b002 has w324 high and w150 not; CI head's b088 is high, its b079 not |

A row that changes per canvas, with the layout and the face fixed, pointed at how the canvas draws.
GeckoView hands a 2D canvas to its accelerated (WebGL-backed) path a canvas at a time, under its own limits, and
falls back to Skia otherwise. Run C set `gfx.canvas.accelerated: false` (a temporary edit to the Gecko prefs) and drew
every "20" on row 228, Vitro's, on every page: 36 of 36 (**verified**). Which canvases GeckoView accelerates, and why
that path rounds the baseline differently, isn't read; the pref is the whole test.

**With the software canvas, one rule fits every chart.** On the software canvas HA's y labels all follow Android's
Roboto rule (`debug/chart_labels.py`): the baseline 1591 / 5402 em under the label's center, rounded to the nearest
row, so a label steps down a row from .1986 of a row past a whole row. Run D, all 70 history and statistics graph cases
(228 cards on the device): 56 charts fit only that rule, 56 fit both rules, none fit only the woff2 rule (.0025) that
`ChartView.MIDDLE_EM` had modelled since #1333 (**verified**). The labels the two rules split land by Android's rule
every time: 146.1 device px (the w498 chart's "22") on 151 in 15 of 15 charts, 119.1 on 124. On the accelerated runs
the same labels scatter (run B: 146.1 on 152 in 17 of 17, 222.3 on 227 in 30 of 36), which no rule of the center gives.
The .0025 rule came from runs whose canvases GeckoView could accelerate (46832386994 and the probe of
"Dead end: the statistics labels"); whether those canvases were accelerated isn't in their artifacts (**untested**).
The earlier note's own fallback, "`ChartView.MIDDLE_EM` should follow (0.294521 em)" if a run showed Android's rule on
most charts, now has its run.

**The 7200 px screen.** The AVD on this Mac (`gw_devparity_api29`) is 1440×3600, the S1's size. `wm size 1620x8100`
lays the page out at the canvas, but the app's window and its screenshots follow the display, scaled to its width:
1620×7200 (`dumpsys display`: real 1440×3600). Booted with `-skin 1620x8100`, as CI does, the display is 1620×8100 and
no screen is halved (run B, **verified**). The cards come out the same either way; their screens and neighbors don't,
so a local run's list can't be set against CI's screen by screen.

### The fixes

| What | Where | Test |
|---|---|---|
| HA's page draws on GeckoView's software canvas in the device run (`gfx.canvas.accelerated: false`), the run's only Gecko pref of its own; the apps pass none | `GeckoEngine`'s `extraPrefs` and `geckoPrefs` (engine-gecko), `DeviceParityRun.GECKO_PREFS` | `GeckoPrefsTest`: a test's prefs go in last, over the app's and the guard's; the apps' prefs name no canvas pref. On the device, run C |
| Vitro's chart labels by Android's Roboto rule, 1591 / 5402 em (was 0.305417, the .0025 step) | `ChartView.MIDDLE_EM` (`HaChart.kt`) | `ChartLabelBaselineTest`, with run D's rows: 79.4 CSS px (119.1 device) on 124 and 97.4 (146.1) on 151, which the old rule put a row lower, and the step between 270.19 and 270.21 |
| The run warns when the emulator's display isn't the canvas, naming CI's `-skin` | `lib/emulator.mjs` (`physicalSizeOf`, `displayWarning`, after `wm size`) | `emulator.test.mjs`: the S1's 1440×3600 under the 1620×8100 canvas warns once, read after the override; the canvas's own display doesn't |
| `--prune-known` on run E | `device-known.json` | 32 checks off: 23 `shape` of #1333 (statistics graphs at w150, w324, w672) and 9 of #1306 (history graphs at w498, and `max_y_axis-2` and `title-pressure` at w150 and w672) |

### Result

`gw_devparity_api29` (API 29 `google_apis` arm64, `-gpu swiftshader_indirect`, `ctl.restart zygote` in place of the
framework restart, which this Mac's QEMU doesn't survive), 2026-12-02, **verified**:

| Run | Code | Screen | Cases | Report | Statistics graph SSIM, min / median at w150, w324, w498, w672 |
|---|---|---|---|---|---|
| A | head | 1620×7200 (3 screens halved) | statistics and calendar, 65 | 16 open (#1333), 10 borderline, 178 match | .46/.58, .46/.72, .66/.82, .49/.81 |
| B | head | 1620×8100 | the same | 25 open, 15 borderline, 164 match | .46/.46, .46/.46, .66/.83, .70/.80 |
| C | head, canvas acceleration off | 1620×8100 | the same | 204 match | .59/.70, .71/.93, .66/.67, .70/.80 |
| D | the harness fix | 1620×8100 | history and statistics graphs, 70 | 227 match, 1 borderline | .59/.70, .71/.93, .66/.67, .70/.80 |
| E | both fixes | 1620×8100 | the same | 227 match, 1 borderline | .57/.68, .91/.93, .81/.84, .87/.90 |

The calendar cases matched at every width in A, B and C. Across the 1010 y labels of run D's 162 charts,
131 sat a row apart from Vitro's; in run E, 22, all on w672 charts, whose canvas is stretched (#1306's rule). History
graph SSIM at w498 went from .66/.86 to .83/.96.

| Case | Cause | Real or emulator |
|---|---|---|
| `t-calendar-*` "+1" at w150, w324 (and "+1 more" at w498) | Vitro's dump weighed the narrow "+1" in a cut box; fixed by calendar-5 (f7e974fae) before this lane | real, on CI too (46964534124); fixed at the head |
| `s-statistics-graph-*`, `t-statistics-graph-*` at w150, w324 (SSIM 0.46) | HA's "20" label a row high on GeckoView's accelerated canvas, on some canvases | the harness's reference, on CI too, more often on this Mac; fixed in the harness |
| The w498 history and statistics labels a row low (within the gate) | Vitro's label rule (.0025) against the software canvas's (.1986) | real; fixed in Vitro |
| The screens drawn in halves (50 in the full local run) | This Mac's AVD display (1440×3600) | emulator only: start it with `-skin 1620x8100`; the run now warns |

`w672/history-graph-timeline` stays borderline (SSIM 0.47) in every run here and on all three CI runs above: a
timeline bar's "Off" text near a segment's edge, not a y label. Left as it is.

### What is unconfirmed

- CI with the software canvas: every run here is this Mac's arm64 image on SwiftShader, and CI's x86_64 image on
  `swangle_indirect` is the next check. CI's head run drew most labels by Android's rule already (146.1 on 151 in 13
  of 15, 222.3 on 228 in 31 of 33), so its canvases were mostly the software ones.
- What a panel shows. GeckoView on a panel picks its canvas by its GPU, so HA's chart labels there can land either way
  for a label near a step. The software canvas is the one rule that holds on every chart.
- Why the accelerated canvas moves a label: not read in Gecko's source.
- The prune came from one local run of the graph cases; the next CI run of them is the check.

### How to reproduce

```sh
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<a port of your own>
emulator -avd <avd> -skin 1620x8100 -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim -timezone America/Chicago &
ls engines/engine-vitro/src/test/parity/corpus | sed 's/\.json$//' | grep -E '^(s-|t-)?(history-graph|statistics-graph)' > graphs.txt
ANDROID_SERIAL=<the emulator> tools/vitro-parity/device.sh --cases-file graphs.txt --out <dir>
mkdir -p <fit>/x/build && ln -s <dir> <fit>/x/build/vitro-parity-device
python3 -I tools/vitro-parity/debug/chart_labels.py <fit> 0.1986          # every chart fits Vitro's rule
python3 -I tools/vitro-parity/debug/chart_labels.py --statistics <fit>    # HA's row at each statistics label's center
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ChartLabelBaselineTest*' :engine-gecko:testDebugUnitTest --tests '*GeckoPrefsTest*'
node --test tools/vitro-parity/test/emulator.test.mjs
```

## The census sample's next tier and its island shapes (2026-12-02)

### Question

[The first census set](#cases-from-the-census-samples-common-shapes-2026-12-02) covered the native shapes with 6 or
more configs. Two gaps were left: the native shapes just below that line, and every shape Vitro hands to its island web
view. The corpus's island cases are one card at a time (the sweep's `s-*`) or Mushroom's lock card in each container
(`x-*-island-*`), and none matches a shape from the sample. Island bugs come from integration: the island's size and
slot, card_mod reaching into the card, and HA's variables and themes. Which island shapes do real dashboards use most,
and can the harness draw them?

### How we got here

The sample is the same: `sample.py fetch` from the pinned manifest gives the 92 files the first set used, byte for byte
(`Shah-Home/automation` is still gone). The strict rule was run again over all 3,772 configs in a throwaway worktree on
this branch's base, which holds the first set's fixes. Its routes match the first run's for every config (0 of 3,772
differ, **verified** 2026-12-02), so the counts below line up with the first set's.

For the islands, `shapes.py rank` gained `--route island`. It ranks the configs the strict rule sends to an island (a
card built in an island at any depth, as `ParityRoute` reads it), keeps the ones whose custom cards are all pinned in
`cards.json`, and counts a shape as covered only by a case that draws its islands for real (`"islands": true`).
Without that flag the committed corpus loads no card scripts, and the case compares Vitro's native fallback instead of
the island. Most island configs can't be drawn: button-card (331 configs, plus 19 with card-modder), apexcharts-card
(87) and a long tail of unpinned cards make up 776 of the 1,431. What's left is Mushroom with card_mod, mini-graph-card,
mini-media-player, bar-card and Bubble Card.

Island shapes come mostly from one dashboard each, so the 2-dashboard rule for natives would leave almost none. The
island cut is every shape with 6 or more configs, plus the one shape with 3 or more configs from 2 or more dashboards.
The routes dump gives the reason each sample config goes to an island. Each rebuilt card keeps that reason:

| What sends the sample's card to an island | Shapes |
|---|---|
| A card_mod selector inside the card (`mushroom-shape-icon`, `.header`, `.container .primary`) | 6 |
| `border-left` in a Mushroom card's card_mod (one is the vertical stack, whose first island child is a Mushroom entity card) | 3 |
| The whole card: mini-graph-card 0.13.0 (7) and mini-media-player 1.16.12 (4), for their graph, bars and cover art | 11 |
| The whole card: bar-card 3.2.0 | 1 |
| Bubble Card's `sub_button` (1), Mushroom light's `fill_container` (2) | 3 |

### What we did

| Step | Native | Island |
|---|---|---|
| Configs the strict rule routes this way | 1,557 | 1,431 |
| Drawable by the harness (core cards and the cards `cards.json` pins) | 1,340 | 655 |
| Standalone (not the inner card of auto-entities or entity-filter) | 1,290 in 340 shapes | 655 in 299 shapes |
| In the corpus before this change | 97 shapes, 857 configs | 0 |
| Picked here | 10 shapes, 36 configs | 24 shapes, 234 configs |
| In the corpus after | 107 shapes, 893 configs | 24 shapes, 234 configs |

Native: every remaining shape with 3 to 5 configs seen in 2 or more dashboards. None with 5 configs was left; the
5-config shapes from one dashboard, the empty `vertical-stack`, the entities card with no rows and the live camera stay
out for the first set's reasons. The configs count only those the strict rule draws natively (the glance has a fifth
config that goes to HA's frontend, and the auto-entities shape five more).

Each shape is rebuilt in `combos.py` (`census_shapes_2`, `census_islands`) with the matrix's made-up entities and
helpers on the made-up "House" device (two more scripts and a watering sensor were added). The graphs get made-up
waves or steps of history, each state set where its series is at the home's `now`, as `fakehome.py sync` writes it
(`_wave` reads the fake HA's own `Series`). The speaker group uses the matrix's three made-up media players. Names, texts, colors
and card_mod sheets are new, and each sheet keeps only the selector or property that sends the card to an island. Hex
colors are digits only, since the capture's scrub refuses hex that could be part of a MAC. A check script compared
each rebuilt card with `shapes.shape()`: all 34 are exactly their sample shapes. Nothing from the sample is in the
repo but these counts.

Native (`x-census-…`, on the S1):

| Shape | Configs | Dashboards | Case | Route |
|---|---|---|---|---|
| entities: rows with icon and name, title | 4 | 2 | `entities-icon-name-rows-titled` | native |
| glance: rows with icon and name | 4 | 3 | `glance-icons-named` | native |
| glance: entity rows, title | 4 | 2 | `glance-rows-titled` | native |
| horizontal-stack of entity-buttons with icon and name | 4 | 2 | `horizontal-stack-entity-buttons-icon-name` | native |
| picture-glance: camera still, entity ids, title | 4 | 2 | `picture-glance-camera-ids-titled` | native |
| entity: icon, name | 4 | 2 | `entity-icon-name` | native |
| markdown: `grid_options` full width | 3 | 2 | `markdown-sections-full-width` | native |
| sensor: graph | 3 | 3 | `sensor-graph-line` | native |
| auto-entities: `include` patterns, `sort` by name, into a titled entities card | 3 | 2 | `auto-entities-include-sorted-titled` | native |
| Bubble Card separator: name | 3 | 2 | `bubble-separator-name` | native |

Island (`x-census-…`, on the S1, `"islands": true`):

| Shape | Configs | Dashboards | Case | Route |
|---|---|---|---|---|
| Mushroom template: card_mod (inside), icon, vertical, primary | 36 | 1 | `mushroom-template-cardmod-nav-vertical` | island |
| Mushroom template: card_mod (inside), empty icon, primary, secondary | 16 | 1 | `mushroom-template-cardmod-stat` | island |
| Mushroom template: card_mod (`border-left`), icon color, horizontal | 16 | 1 | `mushroom-template-cardmod-horizontal-stripe` | island |
| Mushroom title: card_mod (inside), title | 14 | 1 | `mushroom-title-cardmod` | island |
| mini-media-player: entity | 12 | 3 | `mini-media-player-bare` | island |
| mini-media-player: artwork | 10 | 3 | `mini-media-player-cover` | island |
| mini-graph-card: a week, points per hour, `show` graph and icon | 10 | 1 | `mini-graph-card-week-line-no-icon` | island |
| mini-graph-card: color thresholds, `index`, 24 h, lower bound | 9 | 1 | `mini-graph-card-thresholds-24h` | island |
| mini-media-player: full-cover art, border, icon, progress, source | 8 | 1 | `mini-media-player-full-cover-progress-source` | island |
| bar-card: center-split, inside title, height, padding, severity | 8 | 1 | `bar-card-split-inside-severity` | island |
| mini-graph-card: card_mod, font size, height, line color and width | 8 | 1 | `mini-graph-card-cardmod-big-state` | island |
| mini-graph-card: animate, thresholds, extrema, legacy `style` | 8 | 1 | `mini-graph-card-thresholds-extrema-style` | island |
| vertical-stack: card_mod markdown, Mushroom entity and templates with card_mod | 8 | 1 | `vertical-stack-markdown-mushroom-cardmod` | island |
| Mushroom entity: card_mod (`border-left`), icon, horizontal, name | 8 | 1 | `mushroom-entity-cardmod-horizontal-stripe` | island |
| mini-graph-card: two axes, labels on both, minimum ranges | 8 | 1 | `mini-graph-card-two-axes-labels` | island |
| mini-graph-card: font size, height, line width, bounds | 7 | 1 | `mini-graph-card-bounds-small` | island |
| Bubble Card separator: large, icon, modules, sub-buttons | 7 | 1 | `bubble-separator-large-sub-buttons` | island |
| mini-media-player: artwork, `hide`, speaker group | 7 | 1 | `mini-media-player-speaker-group` | island |
| Mushroom title: card_mod (inside, a `vw` font size), title, subtitle | 6 | 1 | `mushroom-title-cardmod-subtitle` | island |
| horizontal-stack with card_mod on its host, of Mushroom navigation templates | 6 | 1 | `horizontal-stack-cardmod-mushroom-nav` | island |
| mini-graph-card: daily maximum bars, a week, icon, color, unit | 6 | 1 | `mini-graph-card-weekly-bars` | island |
| conditional: a Mushroom light card, `fill_container`, brightness | 6 | 1 | `conditional-mushroom-light-fill-brightness` | island |
| Mushroom light: `fill_container`, horizontal, brightness | 6 | 1 | `mushroom-light-fill-brightness` | island |
| Mushroom template: card_mod (inside), icon color, primary, secondary | 4 | 2 | `mushroom-template-cardmod-alert-inner` | island |

Two shapes test something the island page has to get right beyond the card itself. The subtitle title card sizes its
title with `clamp(…, 6vw, …)`, and a `vw` in an island page is the island's width, not the screen's. The navigation
bar's horizontal stack styles its own `:host` with card_mod around four islands.

### Result

All 34 route as intended (`ParityRoutesDumpTest` over the whole corpus, then `combos.py --routes`, 2026-12-02,
**verified**): the 10 native shapes natively, and the 24 island shapes to an island for the same reason as their sample
configs. `sweep.py --routes` changed nothing. `combos.py --check` and `sweep.py --check` pass.

The HA references weren't captured on the machine that wrote the cases. WSL's Chromium measures text differently from
the corpus's capture host, so the 34 ids are in `tools/vitro-parity/RECAPTURE.txt` for a capture there. Until then,
`test_combos`'s references check fails on exactly these 34 cases (68 files), and the harness hasn't compared any of
them (**untested**).

### How to reproduce

```sh
python3 tools/vitro-census/sample.py fetch tools/vitro-census/sample-manifest.json ~/census-sample
git worktree add --detach /tmp/census-scratch HEAD
python3 tools/vitro-census/shapes.py scratch ~/census-sample /tmp/census-scratch
(cd /tmp/census-scratch && ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' \
    '-PvitroParityCases=zz-census-*' -PvitroParityRoutes=$HOME/census-sample/shape-routes.json)
git worktree remove --force /tmp/census-scratch
python3 tools/vitro-census/shapes.py rank ~/census-sample --top 400                   # native, what the corpus lacks
python3 tools/vitro-census/shapes.py rank ~/census-sample --top 400 --route island    # island
python3 tools/vitro-parity/combos.py
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' -PvitroParityRoutes=/tmp/routes.json
python3 tools/vitro-parity/combos.py --routes /tmp/routes.json && python3 tools/vitro-parity/sweep.py --routes /tmp/routes.json
python3 tools/vitro-parity/combos.py --check && python3 -m unittest tools/vitro-parity/test/test_combos.py
# on the capture host
GW_VITRO_ISLAND_E2E=1 tools/vitro-parity/run.sh --refresh --cases "$(grep -v '^#' tools/vitro-parity/RECAPTURE.txt | paste -sd, -)"
```

## Pinning button-card, and its census shapes (2026-12-02)

### Question

[The census's island shapes](#the-census-samples-next-tier-and-its-island-shapes-2026-12-02) left 776 of the sample's
1,431 island configs undrawable, because their cards aren't pinned in `cards.json`. custom:button-card (331, plus 19 with
card-modder) and apexcharts-card (87) are most of that. button-card is the most used community card in the sample, and
Vitro draws it natively without JavaScript templates (`ButtonCardView`, routed by `ButtonCardCompat`), yet no corpus case
had one. Can the harness load both cards, and which of their shapes should it compare first?

### How we got here

Pinning starts with the licences. button-card's repository and its v7.1.1 tag are MIT, and the bundle's dependencies
(lit, @ctrl/tinycolor, fast-copy, memoize-one, parse-duration, yaml, home-assistant-js-websocket) are MIT,
BSD-3-Clause, ISC and Apache-2.0 (**read**, `package.json` at the tag, 2026-12-02). apexcharts-card's own code is MIT
too, but its releases since v2.2.0 bundle ApexCharts 5 (`"apexcharts": "^5.3.3"`, the lockfile resolves 5.3.3 in
v2.2.3). ApexCharts 5's `LICENSE` is a dual licence: a community licence free only for organizations under 2 million
USD of revenue, with no use in competing products, and a paid commercial one. ApexCharts 4.7.0 was MIT, and
apexcharts-card v2.1.2 still bundled ApexCharts 3 (**read**, the repositories at those tags, 2026-12-02). The file the
harness would download is therefore not MIT, so apexcharts-card isn't pinned. Pinning v2.1.2 would work, but HACS users
run v2.2.3, so that's the maintainer's call.

The first ranking with button-card counted as drawable turned up a flaw in the census's routing. Of the 214 button-card
configs it sent to an island, 146 went there only because the template they named "isn't in the dashboard's
`button_card_templates`". On a panel, Vitro merges those templates when it parses the dashboard, but `shapes.py scratch`
wrote each config as a case on its own and dropped the dashboard's templates. A case now carries them
(`button_card_templates`, next to its `card`): `ParityCase.dashboardJson` puts them at the top of the dashboard Vitro
parses, and `capture.mjs` puts them at the top of the harness dashboard, where button-card reads them in HA's page.
`scratch` writes each dashboard's templates into its configs' cases, and `rank` shapes a button-card with its templates
merged as button-card merges them (a Python port of `ButtonCardTemplates.expand`), marking every option that holds a
JavaScript template `~js`.

The routing was then run again over all 3,772 configs in a throwaway worktree on this branch (**verified**,
2026-12-02). Exactly 106 configs moved, all from island to native: the button-cards whose templates the dashboard
holds, and the stacks around them. The 76 that name a template the sample doesn't have (it lives in an `!include` file
the sample didn't fetch) still go to an island, and button-card shows an error for them in HA too. Those can't be
rebuilt faithfully, so none of the cases comes from them.

### What we did

| Step | Native | Island | Frontend |
|---|---|---|---|
| Configs the strict rule routes this way, before (templates dropped) | 1,557 | 1,431 | 784 |
| The same, with each dashboard's templates | 1,663 | 1,325 | 784 |
| Configs with a button-card at any depth | 311 | 260 | 34 |
| The button-card itself (17 dashboards) | 228 | 144 | |
| Standalone, drawable by the harness, in shapes | 311 in 129 | 224 in 99 | 19 in 18 |
| In the corpus after this change | 13 shapes, 135 configs | 6 shapes, 57 configs (7 cases) | 0 |

apexcharts-card stays as the census found it: 87 configs, all to an island, 82 of them the card itself, from 7
dashboards, in 62 shapes. The most common shape has 6 configs (`apex_config`, `graph_span`, `grid_options`, `header`,
`series`, `yaxis`). None is drawable until it's pinned.

On the maintainer's call later the same day, apexcharts-card v2.2.3 is pinned too (MIT; its ApexCharts 5.3.3 used under ApexCharts' free tier, for test references only, never redistributed), and `combos.py` rebuilt its 13 most common shapes (`x-census-apexcharts-card-*`, 33 of its 87 configs; with its 5 configs inside containers counted on their own, `rank` finds 67 shapes) on the fake's REST history, which now honors `skip_initial_state`, and its 5-minute statistics, with the capture dropping the card's IndexedDB cache before each load; all 13 route to an island (`ParityRoutesDumpTest`, **verified** 2026-12-02), and their references are **untested** until the corpus host captures them.

From button-card's shapes, the cases take the 13 most common native ones (5 or more configs each) and the 7 most common
island ones that don't name a missing template, including the JavaScript-template idioms of the sample. Those are
`state` rules with `operator: template` and a JavaScript tap action, JavaScript card styles, a JavaScript icon and icon
styles, and a custom field holding HTML from a JavaScript template. The three most common native shapes are template
merges, so their cases name a template and carry it: a name-and-state row (`census_name_state_row`) and a header bar
(`census_header_bar`). The cases are rebuilt in `combos.py` (`census_button_cards`) with the matrix's made-up entities,
the made-up House helpers and the fixture album picture behind the picture cards. Names, colors (`rgb()` only), sheets
and scripts are new. The custom field gets a name of its own, so it's the one case whose shape differs from its sample
shape, and only by that field's name. Nothing from the sample is in the repo but these counts.

Native (`x-census-…`, on the S1):

| Shape | Configs | Dashboards | Case | Route |
|---|---|---|---|---|
| a template row: name and state on a tinted card, no icon (`layout: name_state`, card styles) | 29 | 1 | `button-card-template-name-state` | native |
| a template header bar: a bold name, no icon or state (card styles) | 21 | 1 | `button-card-template-header` | native |
| `color_type: blank-card`, a spacer | 13 | 3 | `button-card-blank` | native |
| a horizontal stack of template name-and-state rows | 11 | 1 | `horizontal-stack-button-card-template-name-state` | native |
| no entity: an icon on a card of its own color | 9 | 2 | `button-card-card-color-icon` | native |
| entity, name and a legacy `style` sheet | 9 | 1 | `button-card-legacy-style` | native |
| the template row with `state` colors | 7 | 1 | `button-card-template-name-state-states` | native |
| a small door button whose icon and color follow `state` | 7 | 1 | `button-card-states-size` | native |
| the old top-level `action` and `service`, and a `style` list | 6 | 1 | `button-card-legacy-action-style-list` | native |
| a card colored by `state`, no name | 6 | 1 | `button-card-card-color-state-no-name` | native |
| no entity: an icon of a set size and a name | 6 | 1 | `button-card-icon-name-size` | native |
| a navigation icon, card, icon and icon cell styled with values that end in `;` | 6 | 1 | `button-card-nav-icon-styles` | native |
| a select option lit by `state`, no state shown | 5 | 1 | `button-card-select-highlight` | native |

Island (`x-census-…`, on the S1, `"islands": true`):

| Shape | Configs | Dashboards | Case | Route, and why |
|---|---|---|---|---|
| entity, name, a picture as the card's `background` | 27 | 1 | `button-card-picture-background` | island: `styles.card` `background` |
| a horizontal stack of those | 10 | 1 | `horizontal-stack-button-card-picture-background` | island: `styles.card` `background` |
| card_mod, JavaScript `state` rules and tap action | 8 | 1 | `button-card-js-state-cardmod` | island: JavaScript in `tap_action`, `state` |
| a picture background, no name | 6 | 1 | `button-card-picture-background-no-name` | island: `styles.card` `background` |
| no icon, JavaScript card styles | 4 | 1 | `button-card-js-card-styles` | island: JavaScript in `styles` |
| JavaScript icon, icon styles and tap action, a tooltip, a `style` sheet, keys button-card ignores | 2 | 1 | `button-card-js-icon-styles-tooltip` | island: JavaScript in `tap_action`, `icon`, `styles` |
| a bare card of one custom field, HTML from JavaScript, laid out by grid styles | 1 (4 in the family) | 1 | `button-card-js-custom-field-html` | island: JavaScript in `custom_fields` |

### Result

All 20 route as intended (`ParityRoutesDumpTest` over the whole corpus, then over the 20 again after the last edit,
with `combos.py --routes`, 2026-12-02, **verified**): the 13 native shapes natively, and the 7 island shapes to an
island for the same reason as their sample configs. `sweep.py --routes` changed nothing. `combos.py --check`,
`sweep.py --check` and `branches.mjs` (only `cards.json`'s hash moved) pass. The new self-test checks that a case's
templates reach the dashboard and that its card routes natively with them and to an island without them.

The HA references weren't captured on the machine that wrote the cases, for the same reason as the previous set, so
the 20 ids are in `tools/vitro-parity/RECAPTURE.txt` after the earlier 34. Until a capture on the corpus host,
`test_combos`'s references check fails on those 54 cases (108 files), and the harness hasn't compared any of the 20
(**untested**). The capture also loads button-card on every page now, since a pinned card is a Lovelace resource of
the fake HA. It defines its element and draws nothing else, so the committed references should come out the same
(**untested**).

Two failures predate this change, and both are on the branch it starts from: `test_fakehome`'s fixture check
(`s-area-exclude_entities-…` and the auto-entities pattern case) and
`ParityHarnessSelfTest.committedFixturesHoldNothingPrivate`, which flags `source_list` in
`x-census-mini-media-player-full-cover-progress-source`.

### How to reproduce

```sh
python3 tools/vitro-census/sample.py fetch tools/vitro-census/sample-manifest.json ~/census-sample
git worktree add --detach /tmp/census-scratch HEAD
python3 tools/vitro-census/shapes.py scratch ~/census-sample /tmp/census-scratch     # with each dashboard's templates
(cd /tmp/census-scratch && ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' \
    '-PvitroParityCases=zz-census-*' -PvitroParityRoutes=$HOME/census-sample/shape-routes.json)
git worktree remove --force /tmp/census-scratch
for r in native island frontend; do
  python3 tools/vitro-census/shapes.py rank ~/census-sample --top 40 --route $r --card custom:button-card
done
python3 tools/vitro-parity/combos.py
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' -PvitroParityRoutes=/tmp/routes.json
python3 tools/vitro-parity/combos.py --routes /tmp/routes.json && python3 tools/vitro-parity/sweep.py --routes /tmp/routes.json
# on the capture host
GW_VITRO_ISLAND_E2E=1 tools/vitro-parity/run.sh --refresh --cases "$(grep -v '^#' tools/vitro-parity/RECAPTURE.txt | paste -sd, -)"
```

## Capturing batch 8 on the capture host (2026-12-02)

### Question

Batch 8's sweep (`s-*`) and census (`x-census-*`) lanes wrote their cases in WSL on a Windows machine. Those that
captured references there measured text differently from the rest of the corpus: "Kitchen Pendant" at 13px/600 was
93 px wide in the new references and 96.28 px in all 40 older ones, so the host harness compared Vitro with
misplaced text boxes. The later lanes (coverage fixes, the next census tier, button-card, apexcharts-card) didn't
capture at all and listed their ids in `RECAPTURE.txt`. Every one of those references had to be taken on the Mac
the corpus is captured on, and the harness settled on them.

### How we got here

The first pass recaptured the 76 references batch 8 added since batch 7 (`capture.mjs prepare`, the collect run,
`capture.mjs capture`, only those cases). Text widths then agreed with the older references: of the 77 strings
shared at the same size and weight, 75 have a width in common, "Kitchen Pendant" 13px/600 included (96.28). The
other two are different cards' text with their own spacing (Bubble Card's "35 minutes ago" against Mushroom's,
which adds a secondary letter spacing; a button's "Energy" against a heading's) (**verified**).

Pinning button-card and apexcharts-card put both scripts on every captured page, so 14 existing cases were captured
again alongside: two tiles, two entities cards, Markdown, the sections dashboard on all three frames, an island case,
Mushroom, a gauge, a history graph, clock-weather-card, glance, and two of the batch's own. Every reference came out
byte for byte the same except clock-weather-card's, whose structure was identical and whose `stable` went from false
to true: its animated weather icon was caught at another frame. That's the card's animation, not the new scripts, so
the committed one stays (**verified**).

The rest of the run turned up five things that weren't capture-host problems:

- **A lone blank button-card has no box.** `{"color_type": "blank-card"}` alone in a section is 0×0 on HA's page
  (`layout-probe.mjs`: `box=230,80,0,0`), so the capture found no card and refused the whole run. A spacer spaces
  something, so the case now puts it beside a button-card in a horizontal stack.
- **`width: 200` alone draws one masonry column.** The coverage lane gave layout-card's column keys a base of
  `width: 200`, expecting two columns in the 500 px card. Layout-card's masonry fills a column until its cards weigh
  `min_height` (5 by default) and drops empty columns, so the four tiles (1 each) stay in one column, and
  `max_cols: 1` drew exactly what `width: 200` did. The WSL reference showed the same single column. The column keys
  (`max_cols`, `rtl`, `column_widths`) now start from `width: 200, min_height: 2`, which `min_height`'s own case
  shows draws two columns.
- **The unchanged check couldn't see a wrap.** `sweep.py unchanged` leaves text boxes out of its pixel comparison,
  since hosts measure text differently. Bubble Card's `scrolling_effect: false` wraps a long name to two lines where
  the default cuts it on one, and that difference sits entirely inside the text box. Whether a text is cut now
  counts too.
- **An island's templates need islands in the collect run.** Four island cases with Mushroom templates came back
  "capture input missing" because the collect run, without `GW_VITRO_ISLAND_E2E=1`, never draws the island that asks
  for them. Collected again with it set, their references hold their templates.
- **The fixture check read a glob as an id.** `test_fakehome` read auto-entities' `input_boolean.house_*` as the id
  `input_boolean.house_`. A glob now has to match one of the case's states instead.

### Result

Every case in `RECAPTURE.txt` has its references, and the file is gone (**verified**, 2026-12-02). `sweep.py
unchanged` flags nothing, and the tools' Python tests and `ParityHarnessSelfTest` pass. The host harness, with
islands, over the 196 cases the lanes added or changed plus every `s-layout-layout-*` case: 151 match, 7 known
drift, 14 regressions, 24 errors.

- **Known drift:** `x-census-markdown-titled-sections-full-width` has a new baseline entry (6.5 px, GeckoView's
  heading line height, as `markdown-basic`), and the masonry layout cases keep their #1282 entries at 2.7 px with
  this capture's pixel and region. `s-layout-layout-min-height-2` now matches and lost its entry.
- **Errors, a harness gap:** 17 island cases whose card reads history over REST (10 apexcharts-card, 7
  mini-graph-card) fail because the island page asks the fixture server for `/api/history/period/…`, which serves
  only captured files. Seven button-card islands with JavaScript templates subscribe to `service_registered` and
  `service_removed` events, which the harness reads as a graph call HA's page never made.
- **Regressions:** ten native button-card cases miss the card's name text (one each, two in the horizontal stack),
  and the template header is 18 px off. Two Mushroom title islands with card_mod are 32 and 20.8 px off, a
  button-card navigation island is 190.7 px off, and a Bubble separator misses its sub-button's "21.4 °C".
- `HaLayoutAnswersTest`: with `layout.json` probed again, Vitro answers 3 where HA answers 1 for the horizontal stack
  of two template button-cards.

### How to reproduce

```sh
git diff --name-only --diff-filter=A origin/edu/vitro-batch-7-next...HEAD -- '*/refs/*'   # what batch 8 added
node tools/vitro-parity/capture.mjs prepare --cases "$CASES"
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest \
    --tests '*VitroParityHarnessTest*' "-PvitroParityCases=$CASES" -PvitroParityCollect=true -q
node tools/vitro-parity/capture.mjs capture --cases "$CASES"
node tools/vitro-parity/layout-probe.mjs engines/engine-vitro/src/test/parity/corpus/x-census-button-card-blank.json --frame s1
python3 tools/vitro-parity/sweep.py unchanged
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest \
    --tests '*VitroParityHarnessTest*' --tests '*ParityHarnessSelfTest*' "-PvitroParityCases=$CASES"
```

## Batch 8's island errors: REST history, HA's page subscriptions and the island's time zone (2026-12-02)

### Question

[Capturing batch 8](#capturing-batch-8-on-the-capture-host-2026-12-02) left 24 island cases erroring on the host
harness: 17 whose card reads history over REST (10 apexcharts-card, 7 mini-graph-card), and 7 button-card islands that
subscribe to `service_registered` and `service_removed`. Were these Vitro's calls differing from HA's, or gaps in the
harness? And can the harness answer them without letting through a call HA's page never made?

### How we got here

**REST history.** The capture already records every `/api/history/period` request HA's page makes (apexcharts-card's
too, not only mini-graph-card's) with its answer, in the reference's `ws` as `rest/history/period` (`lib/wsdata.mjs`
`restHistoryRequest`, and `capture.mjs`'s `request` and `requestfinished` hooks). `x-census-apexcharts-card-line-title`'s
reference holds one such call per series, with its start and end times (**verified**, the committed reference). Vitro's
native cards get these answers through `fetchHistory`. An island's card calls `hass.callApi` itself, though: the island
server passes `GET /api/history/period/…` on to the fixture server (`FixtureHttp`), which only served files and listed
the path as a missing capture input. The data was there; only the island's route to it was missing.

The fixture server now answers that path from `ParityWs.restHistoryHttp`. It reads the URL into the request the capture
records (the path's start time and the query decoded as a browser's `URL` does, the flags as HA's history API reads
them) and returns the recorded answer only when the request matches field for field, times included. A URL HA's page
never fetched goes into `unmatched` and fails the case, as a WebSocket call that differs does. The capture's JavaScript
and the harness's Kotlin are held to the same URLs (`tools/vitro-parity/test/rest-history-urls.json`), so "the same
call" means the same thing on both sides.

**Page subscriptions.** The button-card references hold no subscriptions at all. The recorder keeps only the graph and
data commands (`RECORDED_TYPES`), and it records a case's calls from its navigation on, on a page the capture keeps
across cases. So did HA's page make the island's subscriptions? On the fake HA with the pinned frontend, HA's page sends
`{"type": "subscribe_events", "event_type": "service_registered"}` and `service_removed` right after it connects, then
`get_services`, whatever card it shows (**verified**, a throwaway Playwright probe of the page's WebSocket frames,
2026-12-02; **read**, `subscribeServices` in the 20261125.1 frontend's `core` bundle). An island's `hass.services` makes
the same two subscriptions, as HA's `subscribeServices` does (`askServices` in `WebIslandCardView`).

Recording them would mean recording page-level subscriptions in every reference, where only the first case on each
page would see them, and then a full recapture. The harness names them instead: `page-subscriptions.json` in the corpus
lists exactly these two, and `ParityWs.subscribe` accepts them, with no events, when no reference call matches. Nothing
else passes: another event type, or the same one in another shape, still has to match the reference.
`tools/vitro-parity/test/page-subscriptions.e2e.test.mjs` opens HA's page on the fake for every pinned release and fails
if the frontend stops sending one of them, so the allowance can't outlive what HA's page does.

**The island's time zone.** With both fixes, 2 of the 27 cases still erred. apexcharts-card's `span: {start: day}` asked
for `2026-11-12T07:50:00Z` to `2026-11-13T08:00:00Z` where HA's page asked for `05:50Z` to `06:00Z`, and
mini-graph-card's `group_by: date` week started 2 hours later in the same way. HA's page is captured in HA's zone
(America/Chicago, `home.json`), and the harness sets the JVM's zone to it while Vitro draws, but `island-shot.mjs`
started Chromium in the host's zone: America/Los_Angeles on this machine, UTC on CI. A panel's web view shares the
panel's zone, so the island page now gets the zone the harness gives Vitro (`timeZone` in the job, Chromium's
`timezoneId`). That also put apexcharts-card's time axes on HA's ticks, which cleared most of the missing tick labels the
first run showed.

### Result

The 27 island cases of the three cards (the 24 that erred, plus the three other apexcharts-card islands) on the host
harness with islands: no errors, 23 match, 4 regressions (**verified**, WSL Ubuntu 24.04, 2026-12-02). No case needed a
new reference.

| Case | Result |
|---|---|
| `x-census-apexcharts-card-`: `all-series-columns`, `day-power-annotated`, `donut-title`, `line-title`, `minimal-stacked-areas`, `pie-energy`, `power-kw-chrome`, `radialbar-voltage-colorized`, `stacked-colorized`, `statistics-mean-column` | match |
| `x-census-apexcharts-card-color-threshold-header` | regression: 3 of HA's x-axis labels missing ("09:45:00 am", "09:55:00 am", "10:05:00 am"); the island draws every other tick |
| `x-census-apexcharts-card-offset-states` | regression: 4 x-axis labels missing ("09:20:00 am", "09:30:00 am", "09:50:00 am", "10:00:00 am") |
| `x-census-apexcharts-card-boolean-5min-delay` | regression: 5 x-axis labels missing ("10:03:50" to "10:07:10"); bounds within 0.3 px |
| Every `x-census-mini-graph-card-*` island (7) | match |
| `x-census-button-card-`: `js-card-styles`, `js-custom-field-html`, `js-state-cardmod`, `picture-background`, `picture-background-no-name`; `x-census-horizontal-stack-button-card-picture-background` | match |
| `x-census-button-card-js-icon-styles-tooltip` | regression: the island is 22.1 px taller than HA's card (283.3 against 261.2) |

The four regressions are in what the island draws, not in what it's fed: every call it makes matches HA's. ApexCharts
thins its time axis when labels would overlap, and the island page drops alternate ticks that HA's page keeps; the
tooltip card's extra height is the island's own. [The next section](#batch-8s-last-island-regressions-the-panels-sans-and-button-cards-tooltip-2026-12-02) finds both causes.

The island's `get_services`, which follows its subscriptions, is still answered "unknown command" (the island branch of
`callWs` for a command no reference holds), where HA's page got the fake's services. No case draws differently for it
today.
## The census button-cards made to match (batch 8, 2026-12-02)

### Question

[Capturing batch 8](#capturing-batch-8-on-the-capture-host-2026-12-02) left the native button-card cases failing on the
host harness: ten missed their name text ("Washer: Washing", "Attic: 21.4 °C", "Load: 1,235 W", "Back door: Open",
"House Movie Time", "All off", "TV", "Reading", "Side gate", "Eco"), the template header was 18 px off and missed
"Garden", the navigation icon was 190.7 px off, and `HaLayoutAnswersTest` had Vitro answering 3 where HA answered 1 for
a horizontal stack of two template button-cards. Which of these does Vitro draw wrong, and which does the harness
measure wrong?

### How we got here

The strips answered the first question before any code did. Vitro drew every one of the ten "missing" names, in the
right place and size: the harness didn't find what was plainly on screen. Ten cases with one card type and one cause
pointed at something they share. Button-card's names are one-line `TextView`s that scroll horizontally
(`setHorizontallyScrolling`, for `white-space: nowrap`) and are centered. Such a view lays its text out on a line about
a million px wide (`TextView`'s `VERY_WIDE`), centers it there, and scrolls itself back by about half that line. The
harness placed text by the view's top-left plus the layout's offset, without the view's own `scrollX`, so every name
sat half a million px to the right of its slot and failed `showsIn` (**verified**: `ParityHarnessSelfTest`'s new case
asserts `scrollX` > 1000 and that the top-left alone puts the text past the slot). The device run's `VitroDump` already
subtracts `scrollX`, so only the host harness lacked it. Earlier native cards hadn't hit it, because their scrolling
texts are left-aligned, where `scrollX` stays 0.

The stack's `getCardSize` turned out to be the probe's error, not Vitro's. `layout-probe.mjs --all` builds one page
whose dashboard had no `button_card_templates`. A button-card naming a template is an error card there, so the probe
dropped the cards' own answers (`hui-error-card` entries are left out) and recorded the stack of two error cards as 1.
button-card v7.1.1's `getCardSize` is `this._config?.card_size || 3` (`src/button-card.ts`, **read**), and the merged
template sets no `card_size`, so the answer is 3, which Vitro already gave.

The template header is a real Vitro difference. Its template sets `height: 24px` on the card, and HA's card is 42 px.
`ha-card` is `box-sizing: border-box` with button-card's own `padding: 4% 0` (20 px each way at 500 px), and a
border-box height can't go under its padding and border, so the card is 20 + 20 + 2. Its content box is 0 tall. The
name still shows, centered at y 13–29. In v7.1.1's `styles.ts`, `#container` is a grid with `height: 100%` (0 here),
the layout's only row is `1fr`, and `#name` has the class `ellipsis` (`overflow: hidden`). A grid item that hides its
overflow has an automatic minimum of 0, so the row shrinks to 0, and the name, `align-self: center`, overflows it
equally up and down into the card's padding. `#container` doesn't clip, and only `ha-card`'s `overflow: hidden`, at
its padding box, would. Vitro forced the card to 24 px, which put the 40 px of padding over its whole height. Its
`ButtonGridLayout` already centered the name on the 0 px row (y −8), but three things then cut it: the grid's own
`clipChildren`, the surface's `clipToPadding`, and the surface's `clipChildren`. The last one makes Android skip a
0 px tall child whole (`quickReject` in software, and the child RenderNode's clip on the device).

The navigation icon's values all end in `;` (`width: 24px;`, `padding: 0;`). Vitro's `ButtonCardCss` dropped them as
values the browser rejects, and the existing unit test said so too. HA's reference disagrees: the card is 50 px (a
48 px cell and two 1 px borders, no padding) with a 24 px icon. In the pinned bundle's lit, `styleMap.update` returns
`render()`'s text on an element's first render, `prop:value;` for each entry, which becomes the `style` attribute
(**read**, `button-card.js` of v7.1.1 from `cards.json`'s pin, the directive with `_$` minified to `ft`). There,
`width:24px;;` is a whole declaration followed by an empty one. Only later renders go through `setProperty`, which
rejects `24px;` and leaves the first render's value in place. The old test's expectation came from the `setProperty`
path, which a first render never takes.

### What we did

| Finding | Cause | Fix |
|---|---|---|
| Ten names "missing" | The host harness placed a scrolling `TextView`'s text without its `scrollX` | `ParityViews.contentOrigin` (`offsetIn` less the view's own scroll) for `textMetrics` and `showsIn` |
| Stack answers 3, HA 1 | `layout-probe.mjs` had no `button_card_templates`, so HA drew error cards | `startFake(…, {templates})`, every case's templates in the probe's dashboard (the case's own in `island-check.mjs`); `layout.json` probed again |
| Header 24 px, "Garden" missing | Vitro took `height` below the padding, and clipped the overflowing name three ways | The card is at least its padding and border; the grid and the surface don't clip children; the surface cuts at its padding box (`dispatchDraw`'s `clipRect`) |
| Nav icon 190.7 px | Values ending in `;` were dropped | `ButtonCardCss` strips trailing `;` as the attribute text does; a value with more after its `;` (`red; font-size: 20px`) would set more properties there, so `ButtonCardCompat` sends it to an island |

`HaLayoutAnswersTest` now merges each case's `button_card_templates` into the config before it asks Vitro, as Vitro
parses a dashboard, so a template's `card_size` would count. No gate was widened, and no baseline, open or known entry
was added.

### Result

The host harness over every `x-census-*button-card*` case (`GW_VITRO_ISLAND_E2E=1`, S1, 2026-12-02, **verified**):

| | Match | Regression | Error |
|---|---|---|---|
| Before (batch 8's head) | 2 | 11 | 7 |
| After | 13 | 0 | 7 |

All 13 native cases match: the template header at 0.7 px bounds with "Garden" found, the navigation icon at 0.7 px,
and the ten names found. The 7 errors are the island cases. Their pages subscribe to `service_registered` and
`service_removed`, which the harness reads as a call HA's page never made. That's the harness gap the batch 8 capture
already recorded, and it's unchanged here. The before run errored on them earlier, because this worktree hadn't
installed playwright yet.

`layout-probe.mjs --all` changed only the template cases: five new button-card answers (3 each) and the stack's
answer from 1 to 3. Every other answer came out byte-identical. `HaLayoutAnswersTest` passes. The baseline cases that
record missing text, with every Bubble Card and calendar case (the other cards with scrolling text), give 17 known
drift and 22 matches, with no entry gone stale (**verified**).

On the emulator at the four device widths: **untested**. The clipping change (the surface's `clipChildren` off, its
`dispatchDraw` cutting at the padding box) is meant to keep the 0 px grid's RenderNode drawing on the device as it does
under Robolectric, and the device run should confirm it.

### How to reproduce

```sh
npm ci --prefix tools/vitro-parity && python3 tools/vitro-parity/cards.py fetch
CASES=$(cd engines/engine-vitro/src/test/parity/corpus && ls x-census-apexcharts-card-*.json x-census-mini-graph-card-*.json \
  x-census-button-card-js-*.json x-census-button-card-picture-background*.json x-census-horizontal-stack-button-card-picture-background.json \
  | sed 's/\.json$//' | paste -sd,)
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' \
  "-PvitroParityCases=$CASES"
GW_VITRO_ISLAND_E2E=1 node --test tools/vitro-parity/test/page-subscriptions.e2e.test.mjs
npm ci --prefix tools/vitro-parity
node tools/vitro-parity/layout-probe.mjs --all          # writes layout.json; only the template cases change
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest \
  --tests '*VitroParityHarnessTest*' --tests '*HaLayoutAnswersTest*' '-PvitroParityCases=x-census-*button-card*'
```

### Tests

| What | Where |
|---|---|
| The harness reads each shared REST history URL as the capture does | `ParityHarnessSelfTest`, `lib.test.mjs` (`rest-history-urls.json`) |
| The fixture server gives HA's recorded answer for the same URL, its error for an error, and fails a URL HA never fetched | `ParityHarnessSelfTest` |
| Only HA's two page subscriptions pass without a recorded call, with no events | `ParityHarnessSelfTest` |
| HA's page on the fake still sends each page subscription, for every pinned release | `page-subscriptions.e2e.test.mjs` |
| A centered, horizontally scrolling text is placed where its view draws it | `ParityHarnessSelfTest.aCenteredScrollingTextIsWhereItsViewDrawsIt` |
| A `height` under the padding keeps the padding and border (42 px), the name sits at y 13 and is drawn | `ButtonCardViewTest.aHeightUnderThePaddingKeepsThePaddingAndShowsTheName` |
| Values that end in `;` apply (a 50 px card, a 24 px icon at x 238) | `ButtonCardViewTest.stylesThatEndInASemicolonApply` |
| `;`-ended values are kept, one that goes on past its `;` is dropped and routes to an island | `ButtonCardModelTest` |
| A case's templates are merged before Vitro answers | `HaLayoutAnswersTest` |

## Batch 8's last island regressions: the panel's sans, and button-card's tooltip (2026-12-02)

### Question

With [the island's calls fixed](#batch-8s-island-errors-rest-history-has-page-subscriptions-and-the-islands-time-zone-2026-12-02),
four island cases still drew differently from HA's page. Three apexcharts-card charts dropped every other time label
(`color-threshold-header`, `offset-states`, `boolean-5min-delay`), and `x-census-button-card-js-icon-styles-tooltip`
was 22.1 px taller than HA's card (283.3 px against 261.2 px). Was the cause in the island page, the island server or
the harness, and what does a panel draw?

### How we got here

**The charts.** ApexCharts hides a time label that would overlap its neighbor, and it measures each label in the font
it draws it in. So the island had to be drawing at another width, density or font than HA's page. The width (500 CSS px)
and density (1.5) were HA's, but the font wasn't: in the report's crop, the island's axis labels, the y axis's too,
were wider and in another face than HA's.

ApexCharts draws its text in `chart.fontFamily`, which apexcharts-card leaves at ApexCharts' default,
`"Helvetica, Arial, sans-serif"` (**read**, apexcharts-card v2.2.3's bundle, in the chart defaults beside
`foreColor:"#373d3f"`). HA's page, captured on the Mac, drew it in Helvetica, and every label HA drew has exactly
Helvetica's (and Arial's) advances. "09:40:00 am" at 12 px is 66.72 px wide in the reference: six digits at 0.556 em,
two colons and a space at 0.278 em, an `a` at 0.556 em and an `m` at 0.833 em make 5.56 em, or 66.7 px. `10:03:10` is
46.72 px, Arial's width too (**verified**, the committed references of the three cases).

The island shot runs in headless Chromium on the harness host, which has neither family. In WSL, `fc-match Arial`,
`fc-match Helvetica` and `fc-match sans-serif` all give DejaVu Sans, the host's only sans (**verified**, WSL Ubuntu
24.04, 2026-12-02). DejaVu Sans is about 15 % wider. "09:40:00 am" comes to about 76.7 px, more than the 73.3 px
between HA's ticks, so ApexCharts kept every other label.

What does a panel draw? Islands run in GeckoView on Android, whose font config aliases Arial, Helvetica, Tahoma and
Verdana to `sans-serif`, which is Roboto (`<alias name="arial" to="sans-serif" />` and the three after it; **read**,
AOSP `frameworks/base/data/fonts/fonts.xml` on `android10-release`). Whether or not Gecko reads those aliases,
ApexCharts' list ends at `sans-serif`, so a panel draws these labels in Roboto, whose advances are close to Arial's
(about 66.3 px for "09:40:00 am") (**untested** on the panel). The island shot already added HA's Roboto as the page's
own font. It now adds the same faces under each of Android's four aliases too (`tools/vitro-parity/lib/panel-fonts.mjs`,
used by `island-shot.mjs`), so a card that names one of them measures its text as on a panel, not in the host's
fallback. This fix is to the harness's model of the panel. The island page itself is unchanged: on a panel it already
gets Roboto.

Among the pinned cards, only apexcharts-card names one of these families in what it draws. Bubble Card names Verdana,
but only in a console banner (**verified**, a grep of the card cache). Text set in the generic `sans-serif` alone still
falls to the host's sans in the shot, because Chromium can't make a face added from bytes the generic family. No pinned
card draws in it alone today.

**The tooltip.** The report's island crop showed "Arm the h…" under the card: the card's `tooltip` text, drawn in the
flow. button-card 7.1.1 draws a `tooltip` in `<wa-tooltip id="tooltip" for="card">` beside the card and doesn't define
that element itself. It's Web Awesome's tooltip, which HA's frontend defines (**read**, button-card's bundle and the
20261125.1 frontend). HA's host is `display: inline-block; position: absolute`, and its popup shows the text only while
it's open (a pointer hovers its anchor, or focuses it), so it takes no room in HA's card. The island page had no
`wa-tooltip`, and an undefined element draws its text inline. The frontend watch didn't report it either, because `wa-`
isn't one of HA's prefixes. The page now defines a stand-in, as it does for HA's other elements: out of the flow, with
a shadow root and no slot, so the text doesn't draw. It never opens, and a finger on a panel can't hover to open it
anyway. HA's `ha-tooltip`, which scheduler-card draws, is still left to the frontend watch.

### Result

| Case | Before | After |
|---|---|---|
| `x-census-apexcharts-card-color-threshold-header` | regression: 14/17 texts, pixels 6.6 % | match: 17/17, 1.2 % |
| `x-census-apexcharts-card-offset-states` | regression: 19/23, 6.6 % | match: 23/23, 1.2 % |
| `x-census-apexcharts-card-boolean-5min-delay` | regression: 8/13, 2.8 % | match: 13/13, 0.9 % |
| `x-census-button-card-js-icon-styles-tooltip` | regression: bounds Δ22.1 px | match: bounds Δ0.1 px |
| The other 10 apexcharts-card islands | match, pixels 0.8 % to 8.8 %, region Δ up to 0.32 | match, pixels 0.2 % to 1.4 %, region Δ up to 0.07 |
| The other button-card and mini-graph-card islands | match | match, with the same numbers |

All 92 `x-*` cases with `"islands": true` ran on the host harness with islands: 89 match and 3 are regressions
(**verified**, WSL Ubuntu 24.04, 2026-12-02). The three are `x-census-bubble-separator-large-sub-buttons` (one HA text
missing), `x-census-mushroom-title-cardmod` (bounds Δ32.0 px) and `x-census-mushroom-title-cardmod-subtitle`
(bounds Δ20.8 px, font Δ20.0 px). They fail with the same numbers on fbcaf6f94, before this change (**verified**, the
same three cases run there), and none of them names a family this change aliases or draws a tooltip. No reference or
baseline entry changed. The other 153 island cases weren't run, because none of the cards they draw names an aliased
family or draws `wa-tooltip`.

### How to reproduce

```sh
npm ci --prefix tools/vitro-parity && python3 tools/vitro-parity/cards.py fetch
CASES=$(cd engines/engine-vitro/src/test/parity/corpus && grep -l '"islands": true' x-*.json | sed 's/\.json$//' | paste -sd,)
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' \
  "-PvitroParityCases=$CASES"
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*IslandPageDumpTest*' \
  -PvitroIslandCase=$(ls $PWD/tools/vitro-parity/island-cases/test-*.json | paste -sd, -)
GW_VITRO_ISLAND_E2E=1 node --test tools/vitro-parity/test/island-detect.e2e.test.mjs
```

### Tests

| What | Where |
|---|---|
| The island shot gets each Roboto weight as Roboto and as Arial, Helvetica, Tahoma and Verdana | `lib.test.mjs` |
| The island's `wa-tooltip` is out of the flow, draws no text and adds no height (without the stand-in, its text draws and the card is 22.4 px taller) | `island-detect.e2e.test.mjs`, `island-cases/test-tooltip.json` |
| A card with a `wa-tooltip` doesn't hand off to HA's frontend | `island-detect.e2e.test.mjs` (every `test-*.json`) |

## Batch 8's three census islands: viewport units, a card_mod rule, and what the harness gave islands (2026-12-02)

### Question

Batch 8's census cases left three island shapes failing on the host harness (`vitro-parity-generated`'s task with
`GW_VITRO_ISLAND_E2E=1`): `x-census-mushroom-title-cardmod` 32 px off, `x-census-mushroom-title-cardmod-subtitle`
20.8 px off with its title 20 px too small, and `x-census-bubble-separator-large-sub-buttons` without the "21.4 °C"
its temperature sub-button shows in HA. The subtitle card sizes its title by card_mod with `clamp(30px, 6vw, 44px)`,
and a `vw` in an island's page is a share of the island's width, not of the screen's.

### How we got here

The `vw` case looked like the whole story for the subtitle card, so the first change was in the island page:
`ISLAND_VIEWPORT_JS` already rewrites every width and height media query to answer for the dashboard's window (the
Bubble media player at w150), and a viewport length is the same problem one level down. In a 498 px island, `6vw` is
29.9 px, so the clamp gives 30; on the S1's 960 px window HA's page gives 57.6, clamped to 44 (the reference's 44 px
title). HA defines no `--vw`-like variable a card could use instead (its `:root` table, `theme/ha-root-vars.json`,
has none), so the page has to resolve the unit itself. It now rewrites every `vw`, `vh`, `vi`, `vb`, `vmin` and
`vmax` (and the `s`, `l` and `d` forms) in a style rule's declarations to CSS px of the window, on the same passes as
the media lists (a sheet as it's made, a rule as it goes in, a `<style>` as it lands in any shadow root), from the
rule's text as the page gave it, so a rotation rewrites it again. Quoted text, `url()` and names that only end in a
unit (`--x6vw`) are left alone, a rule with none is read once and never again, and a media query's own `vw` length
is read the same way. Headless Chromium with the script in a 498 px page and a 960 px window: the title's computed
size is 44 px and `1vw` padding 9.6 px; after `__vitroViewportResize(400, 300)` they're 30 and 4 (**verified**,
2026-12-02). Gecko has the same CSSOM and lookbehind regexes, but this Mac's Playwright Firefox build doesn't match
its playwright-core, so it wasn't run there (**untested** on Gecko). Inline styles (an element's `style` attribute)
aren't rewritten.

The baseline report then showed the title cards weren't islands at all. Vitro's text sizes were Mushroom's own
defaults (24 px title, 16 px subtitle) at Mushroom's `--title-padding` (24 12 8 px): the card_mod hadn't applied.
`island-probe.mjs` on the same card with every pinned script loaded drew it at 32 px with `padding: 0`, exactly as HA
does, so the island page was fine. The harness was drawing `MushroomTitleCardView`, Vitro's native port.
`CardVerdict.inIsland` keeps a ported card native when its only fallback reason is its card_mod and `card-mod.js`
isn't a Lovelace resource, and `ParityIslands.resources` leaves card-mod out, as a panel that loads it through
`frontend: extra_module_url` does. `ParityRoute` checks routes with `IslandScripts.ANY` (card-mod assumed), so the
case said `island` while the render was native. The rule predates `cardModFallback` (#1042), which since 2026-11-29
has the island page apply a card's plain card_mod style itself when no card-mod loads in it. With that, the rule's
condition is too strict: a card whose card_mod is one plain style (a string, or `{".": …}`, no template, no
shadow-root path, no `class`) goes to its island without card-mod (`CardVerdict.cardModPlain`). A path-keyed style, a
`class` or a template still needs card-mod. That's a change on panels too, the ones that load card-mod through
`extra_module_url`. There, such a card used to draw natively without its card_mod style.

With the title cards in islands, the subtitle case failed differently: the island's Mushroom asked for its subtitle
through its own `render_template` subscription, and the harness only answered history and statistics calls HA's page
had recorded. The reference already held HA's rendering of that exact template, so the harness now answers an island
card's `render_template` from the reference's `templates` (asked for in a collect run like Vitro's own), unless the
template reads one of the card's variables (`config`, `user`, `entity`), which HA's bare rendering wouldn't have.

The Bubble separator's island printed "21.42 °C" (`island-probe.mjs`). Bubble formats a sub-button's state with
`hass.formatEntityState`, which in the island page reads the registry's `display_precision`, and the island had no
registry: on a panel `VitroEngine` feeds islands `hass.entities`, `devices`, `areas` and `floors`
(`watchIslandRegistries`), but the harness's `VitroCardContext` had no `watchRegistries`. It now gets them built from
the reference's `display` block with `HassRegistries.build`, as `HaDashboardClient` builds them from HA. With a
registry the card drew "21.4 °C" and then failed on something else: the new `hass` makes Bubble's render gate compare
every key of it, including `hass.services`, so the page opened HA's two `hass.services` listeners
(`subscribe_events` for `service_registered` and `service_removed`). The harness had counted those as graph calls
HA's page never made, which batch 8 had also hit on seven button-card islands. HA's frontend holds the same two
listeners on every page, and the capture doesn't record them as a card's call, so the harness now holds them with no
event (`ParityWs.isServiceListener`).

### Result

Host harness, `GW_VITRO_ISLAND_E2E=1 -PvitroParityCases='x-census-*,x-*island*'` (153 cases on the S1), before
(batch 8's head 152e83266) and after (**verified**, 2026-12-02):

| | Before | After |
|---|---|---|
| Match | 114 | 123 |
| Known drift | 1 | 1 |
| Regression | 14 | 12 |
| Error | 24 | 17 |

| Case | Before | After |
|---|---|---|
| `x-census-mushroom-title-cardmod` | bounds 32 px | match, 0 px |
| `x-census-mushroom-title-cardmod-subtitle` | bounds 20.8 px, font 20 px | match, 0.1 px |
| `x-census-bubble-separator-large-sub-buttons` | "21.4 °C" missing | match |
| `x-census-horizontal-stack-cardmod-mushroom-nav`, `x-census-vertical-stack-markdown-mushroom-cardmod` | match, 1.7 px | match, 0 px |
| Six button-card islands (`js-card-styles`, `js-custom-field-html`, `js-state-cardmod`, the three `picture-background`) | error (service listeners) | match |
| `x-census-button-card-js-icon-styles-tooltip` | error (service listeners) | regression, bounds 22.1 px: a real difference the error hid, not traced here |

No `x-*island*` case changed. The 17 errors left are the 17 history-reading islands (10 apexcharts-card,
7 mini-graph-card) that ask the fixture server for REST history it doesn't serve, as before. The other 11
regressions are batch 8's button-card ones, unchanged: ten native cases and the navigation island at 190.7 px.

The registries and the card_mod rule reach every case drawn with islands, so the other 153 (`"islands": true` outside
`x-census-*` and `x-*island*`: the Bubble Card, Mushroom and chip sweeps, `island-cardmod-translucent-gradient`) ran
too, before and after: 153 match both times, none with another bound, font size or text (**verified**, 2026-12-02).
The device run is unchanged by the harness's part: there card-mod is a Lovelace resource on the fake, and Vitro gets
HA's registries from its own client. The island page's viewport lengths and the card_mod rule do reach it, and it
hasn't run (**untested** on the emulator).

### How to reproduce

```sh
npm ci --prefix tools/vitro-parity && python3 tools/vitro-parity/cards.py fetch
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest \
    --tests '*VitroParityHarnessTest*' '-PvitroParityCases=x-census-*,x-*island*'
# One island page as Vitro serves it, and what its card draws (a case file with the card, its resources and fixture):
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*IslandPageDumpTest*' -PvitroIslandCase=<case.json>
node tools/vitro-parity/island-probe.mjs <case.json> --frame s1 \
    --eval 'c => getComputedStyle(c.shadowRoot.querySelector("ha-card")).padding'
```

### Tests

| What | Where |
|---|---|
| `clamp(30px, 6vw, 44px)` at 1440 px is 86.4 px; every viewport unit, calc, custom properties, shorthands; quotes, `url()` and names untouched; nested and shadow-root rules; a rule with none read once; a resize rewrites from the page's text; `(max-width: 50vw)` answers for the window | `IslandViewportTest` (node) |
| A ported card whose only fallback is its card_mod, a plain style included, stays native without card-mod as a resource and goes to its island with it (after the review below) | `CompatCheckerTest.aCardGoesToTheIslandOnlyWhenTheIslandCanDrawIt` |
| The reference's display block as the island's registries; an island's `render_template` answered unless it reads the card's variables | `ParityIslandInputsTest` |
| card_mod on an island's card, with card-mod's element in the card's shadow root beside its ha-card, as HA's page has it, alone and in a stack-in-card (after the review below) | `tools/vitro-parity/test/island-cardmod.e2e.test.mjs` |

### Review follow-up: the rule back as it was, and the harness given card-mod (PR #1428's review, 2026-12-02)

An independent review of batch 8 took issue with two of the choices above.

**The card_mod rule.** `cardModPlain` changed what panels do, not just what the harness drew. On a panel whose HA
has no card-mod at all, HA ignores `card_mod` and draws the card plain. With the new rule Vitro would have built a
Mushroom card with a plain `card_mod.style` in an island anyway, applied a style HA doesn't show, and paid an island's
browser page per card on the S1 for it. A panel that loads card-mod through `extra_module_url` can't be told apart from
one with no card-mod at all from the dashboard's resources, so the rule can't favor the first without hurting the
second. The rule is back as it was: a ported card whose only fallback reasons are its card_mod stays native unless
`card-mod.js` is a Lovelace resource. `WebIslandCardView.cardModFallback` (#1042) stays as it is, for the islands
that are built anyway (a card with another reason, or a custom card with no native renderer).

The census cases still have to draw as on HA's page, so the fix moved to the harness, where the mismatch really was.
HA's page in the capture had card-mod as a Lovelace resource: the fake lists every pinned card that isn't
`on_demand` (`cards.py resources`), card-mod included, and `capture.mjs` finds `card-mod.js` among
`lovelace/resources` and loads it first (**read**, `capture.mjs` around `cardModUrl`, `cards.json`). Vitro's side
left it out (`ParityIslands.resources`: "card-mod isn't a card"). It now lists the same resources HA's page had,
card-mod included, so the old rule routes the census's Mushroom title cards to their islands, as it would on a panel
where card-mod is a resource, and the island page loads card-mod to apply their card_mod.

`ParityRoute` checks routes with `IslandScripts.ANY`, which assumes card-mod, so the committed routes don't move with
either change (the routes dump below). What does move is the host render of an `"islands": true` case: every island
page in the harness now loads card-mod. 36 of those cases have a card_mod for it to apply, and no theme in the corpus
has card-mod keys, but card-mod also changes a page without either (below).

**The service listeners.** `ParityWs.isServiceListener` held an island's `service_registered` and
`service_removed` subscriptions before `ParityWs.subscribe` saw them. `page-subscriptions.json` already allows exactly
those two, with no events, for any page ("Batch 8's island errors" above), so there were two allowances for one fact, and
the earlier one also swallowed the subscription when a reference had recorded it with events. The branch, the
function and its test are gone, and the JSON list is the one allowance.

**What card-mod in the island showed.** With card-mod among the harness's resources, the island set (`x-census-*`,
`x-*island*`, `island-cardmod-*`: 154 cases on the S1) against batch 8's head 02e58b348 changed in one case:
`x-census-mini-graph-card-thresholds-extrema-style` went from a match (bounds 0.05 px) to a regression, the island
16 px taller than HA's 281.4 px card (**verified**, 2026-12-02). Its card has no `card_mod`, only a legacy top-level
`style`, which card-mod 4.2.1 doesn't apply, so loading card-mod alone moved it. `island-probe.mjs` on the island
page with and without card-mod: 297 px against 281, the graph 100 px in both, and mini-graph-card's last block
(`.info`) with `padding-bottom: 16px` only with card-mod. mini-graph-card pads every block that isn't its ha-card's
last child, and card-mod had put its `<card-mod>` element in the ha-card, after `.info`.

Where card-mod puts that element depends on how it got to the card (**read**, the pinned `card-mod.js` 4.2.1). Its
ha-card patch, from ha-card's `firstUpdated`, appends it to the ha-card itself, but returns early when the ha-card's
host sits in a `hui-card`. Its hui-card patch, from `hui-card`'s `_loadElement`, applies the card's card_mod to the
card element with the shadow root as the target, so the element goes in the card's shadow root, beside its ha-card.
HA's dashboards wrap every card in a `hui-card`, so a dashboard's card gets the second way, and only cards nested in
other cards get the first. The island page has no `hui-card`. Its ha-card shim called the patched `firstUpdated` for
every ha-card, and `vitroCardModHook` (the hui-card way, through `CardMod.applyToElement`) ran only when that hadn't,
so the island's own card always got the ha-card way. This was already the case on any panel whose HA has card-mod as a
Lovelace resource; the harness just hadn't loaded card-mod in its islands before.

The shim now leaves an ha-card that sits right in the island card's shadow root to `vitroCardModHook`, which runs for
the island's card whenever card-mod is defined, as HA's hui-card patch does. Nested cards' ha-cards keep the ha-card
way, as in HA. The page's module publishes its card as `window.__vitroCardEl` for the shim, which runs in the page's
first, classic script. On the island page the card is 281 px with card-mod as without, and a real card_mod (`border-radius:
3px`, `.info` in red) still applies, with card-mod's element in the card's shadow root (**verified**, `island-probe.mjs`,
2026-12-02).

### Result (review follow-up)

Host harness, `GW_VITRO_ISLAND_E2E=1 -PvitroParityCases='x-census-*,x-*island*,island-cardmod-*'` (154 cases on the
S1), batch 8's head 02e58b348 against this follow-up, case by case: 151 match, 1 known drift
(`x-census-markdown-titled-sections-full-width`) and 2 regressions (`x-census-button-card-legacy-action-style-list`
and `x-census-button-card-blank`, bounds 2.1 px) on both. No case's status, bounds, font size, texts or notes changed
(**verified**, 2026-12-02). That covers all 36 `"islands": true` cases that have card_mod, among them
`x-census-mushroom-title-cardmod` and `-subtitle`, which still match. The routes dump (`ParityRoutesDumpTest`, then `combos.py --routes` and `sweep.py --routes`) restamped
no case, and both `--check`s pass. `island-cardmod.e2e.test.mjs`, `island-detect.e2e.test.mjs` and
`page-subscriptions.e2e.test.mjs` pass. The first now checks card-mod's element beside the card's ha-card, where HA's
page has it, rather than inside. The device run hasn't run on this follow-up (**untested** on the emulator). There
card-mod was a resource all along, so the island page's change is the only part of it that reaches that run.

## Batch 8's device run triaged: every failing case, and what was quick to fix (2026-12-02)

### Question

Batch 8's CI device run (PR #1428, run 47030787609, head 152e83266) failed 10 of its 12 shards. Every failure but one was a
case batch 8 added; the exception, `weather-forecast` at w150, is an older case that may have regressed. Which of these
cards does Vitro draw wrong, which does the harness measure wrong, and which of them can be fixed quickly?

### How we got here

The artifacts of every failing shard (`gh run download 47030787609 -n vitro-parity-N`, shards 0 and 2 to 10) hold each
screen's dumps and screenshots, so most cases could be read without a device: the strip shows what differs, and the
dumps say where each side put each box and text. The local emulator run came after, to see which cases the head
(batch 8's button-card fixes and island harness gaps, after 152e83266) already fixed, and to check the fixes below.

**`weather-forecast` at w150 isn't the weather card.** Its only failing check is `shape` (SSIM 0.09), and two
apexcharts-card cases on the same screen (`b139b`) fail at w150 with exactly the same 0.09. The worst square sits at the
card's top corner, outside the weather icon and text. The screenshot shows why: the w150 cards sit in the row under
`x-census-apexcharts-card-day-power-annotated` at w498, whose card (`grid_options.rows: 8`, a 504 px cell) holds a
430 px chart plus its header and legend. On HA's page the card runs past its cell: its legend ("Solar: 2,843.5 W …")
and its card background reach into the next row, behind the three w150 cards under it (`weather-forecast`,
`all-series-columns`, `boolean-5min-delay`). So their rounded corners show the apexcharts card's fill on the web side
and the page on Vitro's (**verified**, `b139b/web.png` against `vitro.png`, rows 2200 to 2460). Neither of the suspects
batch 8 introduced is involved: the software canvas (`gfx.canvas.accelerated`) and `ChartView.MIDDLE_EM` only move
chart labels, and the weather card has none. It isn't a regression of the weather card, and it needs no known entry: it
goes away when the island draws its overflow (below) or when the screen's packing changes.

**The rest, by what the strips and dumps show:**

- *Chips with no entity.* `{"type": "entity"}` and `{"type": "weather"}` with no `entity`: Mushroom 5.3.0's chips
  return `nothing` before they read one (`entity-chip.ts` 68, `weather-chip.ts` 57, the light and alarm chips at 69,
  **read**), so HA draws an empty flex item and the next chip one gap in. Vitro drew a `mdi:home` chip in the primary color.
- *Picture-glance.* HA colors its icons with `stateActive()` (`state-on`, white): a sensor's value is active. Vitro used
  its own `isActive`, which is only `on`/`open`/`home`, so the thermometer was grey (region Δ0.12 to 0.14). At 150 px the
  title's box is 4 px wide: GeckoView draws the first letter clipped ("F"), and Android's ellipsis drew a lone "…".
- *Bubble separator.* `h4.bubble-name` has `text-overflow: ellipsis`, but the base card's styles make it `display: flex`
  (`components/base-card/styles.css` 241 to 246, **read**), and a flex container draws no "…": HA clips "Today and to"
  at its box. The box was wrong too: LinearLayout measured the name before it counted the line's 14 px end margin, so
  Vitro's name had 104 of the 150 px where CSS's flex shrink leaves 90.
- *button-card's tooltip.* `x-census-button-card-js-icon-styles-tooltip`'s island was 22 px taller than HA's card, with
  "Arm the house" drawn under it. button-card 7.1.1 puts its tooltip in Web Awesome's `<wa-tooltip>`, which HA's page
  defines and an island page didn't, so its `<span>` drew as a line. The island's check for missing HA elements looks
  only at `ha-`, `hui-`, `state-` and `more-info-` names, so it never saw it.
- *Markdown line boxes.* `x-census-markdown-sections-full-width` was 0.8, 1.07, 1.46 and 2.4 px taller than HA's card at
  its four widths, which is 0.27 CSS px per line (3, 4, 5 and 9 lines). HA's markdown line is 1.6 × 14 = 22.4 CSS px,
  33.6 device px at 1.5x. Vitro's `inlineView` gave each line box 34. `CssLineBoxSpan` already has the cumulative mode
  that stacks lines unrounded as GeckoView does, but only the history cards used it.

### What we changed

| Case | Cause | Fix | Test |
|---|---|---|---|
| `s-chip-entity-entity-unset`, `s-chip-weather-entity-unset` (all widths) | An entity, weather, light or alarm chip with no `entity` drew a default chip | It's an empty flex item, as for a missing entity (`MushroomChipsCardView`, `ENTITY_CHIPS`) | `CoreParityTest.entityChipsWithoutAnEntityDrawNothingButKeepTheirGap` |
| `x-census-picture-glance-camera-ids-titled` (all widths) | Icons tinted by Vitro's `isActive`, the title cut by Android | Icons follow `HaStateActive`; the caption is a `GeckoCutText` | `CoreParityTest.aNarrowPictureGlanceShowsItsTitlesFirstLetterAndASensorIconIsOn` |
| `x-census-bubble-separator-name` (w150) | Ellipsis on a flex `h4`, and the name's box 14 px too wide | The name clips (`GeckoCutText.clip`); the line's end margin is the row's end padding | `BubbleCardTest.aSeparatorsLongNameIsClippedWithNoEllipsisInWhatTheLineLeavesIt` |
| `x-census-button-card-js-icon-styles-tooltip` (w150, w498) | `wa-tooltip` undefined in the island page | A stand-in with a shadow root and no slot (`WebIslandCardView`) | `VitroEngineTest.islandHtmlShimsTheHaElementsUpstreamCardsUse` |
| `x-census-markdown-sections-full-width` (w150) | Markdown's line boxes rounded one by one | `inlineView`'s `CssLineBoxSpan` is cumulative | `MarkdownEngineTest`, `MarkdownInPlaceTest`, `MarkdownSvgDrawTest` pass unchanged |

No gate was widened, and no known, open or baseline entry was added.

### Result

The 26 failing cases plus every case with a Markdown card (26 more, More Info update notes and two whole views among
them: 48 cases, 148 cards), on this Mac's `gw_devparity_api29` booted with CI's `-skin 1620x8100`, at the head with the
fixes above, 2026-12-02 (**verified**): 112 match, 2 borderline, 34 differ. Every Markdown case matches at every width,
the dialogs and views included, so stacking the lines unrounded broke none.

| Case | CI (152e83266) | Here | Bucket | Cause and fix |
|---|---|---|---|---|
| `weather-forecast` | w150 shape 0.09 | match | a | Not the weather card: the w498 apexcharts card above it spilled into its corners (see `day-power-annotated`) |
| `s-chip-entity-entity-unset`, `s-chip-weather-entity-unset` | all 4 | match | b | Fixed: a chip with no entity is an empty flex item |
| `x-census-picture-glance-camera-ids-titled` | all 4 | match | b | Fixed: `stateActive` tint, Gecko's cut of the title |
| `x-census-bubble-separator-name` | w150 text-cut | w150 match; w498 ink 100% | b | Fixed at w150. The new w498 failure is the apexcharts card above it spilling into its crop (`day-power-annotated`) |
| `x-census-markdown-sections-full-width` | w150 size 2.7 | match | b | Fixed: cumulative line boxes |
| `x-census-button-card-js-icon-styles-tooltip` | w150, w498 | match | b | Fixed: the `wa-tooltip` stand-in |
| `x-census-button-card-nav-icon-styles` | all 4 | match | a | Fixed at the head by the trailing `;` (08d2d0211) |
| `x-census-apexcharts-card-all-series-columns` | w150 | match | a | The same neighbor spill as `weather-forecast` |
| `x-census-apexcharts-card-boolean-5min-delay` | w150 | w150 match; w498 borderline (ink 15.6%) | a | The same neighbor spill |
| `x-census-apexcharts-card-day-power-annotated` | w150, w498 | w150 SSIM 0.31; w498 SSIM −0.04, region Δ0.12 | c | The island doesn't spill past a fixed grid cell (below) |
| `x-census-apexcharts-card-donut-title` | w498 ink 20.4% | the same | c | The island is 1.6 device px taller than HA's card at w498 |
| `x-census-apexcharts-card-statistics-mean-column` | w150, w498 | w498 ink 15.1%, SSIM 0.08 | c | The island draws other statistics columns than HA's page |
| `x-census-button-card-blank`, `-icon-name-size`, `-legacy-action-style-list`, `-legacy-style`, `-select-highlight`, `-states-size` | size 2.7 at w324 or w672; ink at w150, w498 | the same | c | Native button-card is 1.5 to 2.7 px shorter than HA's |
| `x-census-entities-named-rows-cardmod`, `x-census-vertical-stack-markdown-glance-cardmod`, `x-census-horizontal-stack-of-vertical-stacks` | all 4 | the same | c | card_mod's `border-left` on a built-in card isn't drawn; and the weight of "Humidity" |
| `x-census-horizontal-stack-lights-icon-name` | w150 | the same | c | The light card under its dial's 100 px minimum |
| `x-census-markdown-titled-sections-full-width` | all 4 | the same | c | Markdown tables at a narrow width; list and table rows a px or two apart |
| `x-census-mini-graph-card-thresholds-extrema-style` | w150, w498 | the same | c | The island is 16 px taller, its graph lower |
| `x-census-mushroom-title-cardmod-subtitle` | w150, w498 | the same | c | `vw` in an island page is the island's width |

No case was a reference bug (d).

### What's left (c)

- **An island's card that runs past a fixed grid cell** (`day-power-annotated` at w150 and w498; through its neighbors, the
  CI failures of `weather-forecast`, `all-series-columns` and `boolean-5min-delay` at w150, and this run's
  `bubble-separator-name` at w498). `grid_options.rows: 8` gives a 504 px cell. The card holds a 430 px ApexCharts chart
  (`apex_config.chart.height`), its header and its legend, and HA's `ha-card` grows past the cell, legend and fill drawn
  over the next row. Vitro's island is the cell's height, so the legend is cut and the next row shows the page. The
  island reports how far its card runs past its end across (`overflowEnd`, #1296) but not down. Likely files:
  `WebIslandCardView.kt` (`overflowEndCss`, `applyOverflow`, `pageParams`), the island page's overflow report, and
  `IslandSpill.kt` for what such a spill paints onto the native cards under it.
- **apexcharts-card's island at w498** (`donut-title`): HA's card is 450.93 px (676.4 device px) and the island 678
  device px, so the legend sits a px lower (ink 20.4%, mostly legend text, which an island's text gates don't
  exclude). Every apexcharts island at w498 is 1 to 1.6 device px taller than HA's card while the w150 ones round to
  it. HA's section is 497.8 px wide and Vitro's 498. Cause not read.
- **apexcharts-card's statistics** (`statistics-mean-column`, w498): HA's page draws one mean column at about 17:30, the
  island two smaller ones at about 13:30 and 00:30. The 5-minute statistics come from the fake's history, so the
  island's `recorder/statistics_during_period` request (its start, end or period) likely differs from HA's page on the
  device. The host harness matched this case. Likely files: the island's WebSocket bridge (`WebIslandCardView`'s
  `callWs`), the fake's statistics (`tools/perf/fakeha.py`), the held clock in the island page (`heldClockScript`).
- **Native button-card's height** (six cases): HA's card is the padding (4% of the width each way), a 1 px border each
  way and 71.97 px of content for a 50 px icon and a 16.8 px name. Vitro's is 1.5 to 2.7 px shorter at every width:
  its name's text box is 20.67 px, its padding rounds down to whole device px, and its total holds one border's
  worth (for example `icon-name-size` at w672: HA 127.07, Vitro 124.67). Fails the 2 px size gate at w324 or w672, and the
  25 px icon of `states-size` lands a device px off (ink 17 to 21%). Read from the dumps only. Likely files:
  `ButtonCardView.kt` (`onMeasure`, `cardPadding`), `ButtonCardGrid.kt`, and button-card 7.1.1's `styles.ts`
  (`ha-card { line-height: normal }`, `#img-cell`, the vertical layout's grid rows).
- **card_mod `border-left` on built-in cards** (three cases, all four widths): `ha-card { border-left: 4px solid … }`.
  Built-in cards stay native for card_mod they can't draw (`CardCompat`: "the island can't draw built-in cards yet"),
  and `border-left` isn't in `CARD_PROPERTIES`, so Vitro draws the theme's 1 px border on every side. HA's content
  also moves 3 px right and is 3 px narrower, which reflows the 150 px stacks ("H u m i d it y"). The weight of
  "Humidity" (−10.3%) is a second difference: `ha-card { font-weight: bold }` plus `**Humidity**` is `bolder`, 900,
  which Vitro's cascade computes (`MarkdownCss`); which face each side draws at 900 isn't read. Likely files:
  `CardSurface.kt` (one uniform border today), `CardCompat.kt`, `VitroSupport.CARD_PROPERTIES`.
- **The light card in a 63 px slot** (`horizontal-stack-lights-icon-name`, w150): HA keeps the dial at its 100 px
  minimum (`#slider { min-width: 100px }`) and lets it overflow the card, and the name's words stay whole ("Dining"
  overflows). Vitro clips the dial at the card and breaks "Din / ing". Likely files: `ExtendedCoreCards.kt`
  (`LightCardView`, `BrightnessDialView`), the card's clip, and `cssWrap` with a longest-word width as button card has
  (d065d76e8).
- **Markdown at narrow widths** (`markdown-titled-sections-full-width`): at 150 px HA keeps each word in a table cell
  whole and clips the table at the card ("Targe"), where Vitro breaks inside words ("Targ et", "Bedroo m") and grows
  42.7 px. At every width the table's columns are a few px wider in Vitro, and list and table rows sit a px or two from
  HA's (ink 33%). Likely file: `MarkdownRenderer.kt` (table layout, min-content of cells).
- **mini-graph-card's island on GeckoView** (`thresholds-extrema-style`): the island is 16 px taller than HA's card at
  both widths, with the graph that much lower; the extrema block matches. The host harness matched it, so it's
  GeckoView's island page. Cause not read.
- **`vw` in an island** (`mushroom-title-cardmod-subtitle`): `font-size: clamp(30px, 6vw, 44px)` is 44 px on HA's page
  (6% of the 1080 px canvas) and 30 px in the island, whose viewport is the card. The census note saw this coming.
  Likely files: `WebIslandCardView.kt` (its page's viewport, or `vw` in card_mod sheets rewritten to the dashboard's
  width).

### How to reproduce

```sh
for n in 0 2 3 4 5 6 7 8 9 10; do gh run download 47030787609 -R GlassworksHQ/glassworks -n vitro-parity-$n -D <dir>/vitro-parity-$n; done
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<a port of your own>
emulator -avd <avd> -port <port> -skin 1620x8100 -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim -timezone America/Chicago &
./gradlew --no-daemon --max-workers=2 :engine-vitro:assembleDebugAndroidTest -PvitroDeviceAbi=arm64-v8a
node tools/vitro-parity/device.mjs --apk engines/engine-vitro/build/outputs/apk/androidTest/debug/engine-vitro-debug-androidTest.apk \
  --out <out> --cases-file <the cases above, one a line>
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' -PvitroDeviceParity=<out>
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' \
  '-PvitroParityCases=x-census-entities-named-rows-cardmod,x-census-mushroom-entity-cardmod-horizontal-stripe' -PvitroParityRoutes=<routes.json>
```

On this Mac, `device.mjs`'s framework restart was replaced by `setprop ctl.restart zygote` for the run (a local edit
to `lib/emulator.mjs`, reverted after), as earlier runs here did.

### Tests

| What | Where |
|---|---|
| An entity, weather, light or alarm chip with no entity is 0 × 0 and the next chip starts one gap in | `CoreParityTest.entityChipsWithoutAnEntityDrawNothingButKeepTheirGap` |
| Picture-glance tints a sensor white and an `off` door grey; its 4 px title shows its text clipped, with no "…" | `CoreParityTest.aNarrowPictureGlanceShowsItsTitlesFirstLetterAndASensorIconIsOn` (native graphics) |
| A separator's long name clips in 90 of 150 px with no ellipsis; the line keeps 14 px from the end | `BubbleCardTest.aSeparatorsLongNameIsClippedWithNoEllipsisInWhatTheLineLeavesIt` (native graphics) |
| The island page defines `wa-tooltip` with a shadow root and no slot | `VitroEngineTest.islandHtmlShimsTheHaElementsUpstreamCardsUse` |
| Markdown's own tests with cumulative line boxes | `MarkdownEngineTest`, `MarkdownInPlaceTest`, `MarkdownSvgDrawTest` |

## The last clock and history graph cases: HA's own marquee, a "j" cut by its opacity, and labels on a stretched canvas (#1347, #1306, 2026-12-02)

### Question

exp/vitro's device run [47020654673](https://github.com/GlassworksHQ/glassworks/actions/runs/47020654673) (head
d96a25c42, after batch 7) closed 16 parity issues. Two stayed open on a handful of cases:

| Issue | Case | Width | Status |
|---|---|---|---|
| #1347 (clock) | `locale-fr-clock` | w324, w672 | open: a known `ink` entry, "ink 100.0%" |
| #1347 | `locale-fr-clock` | w150 | unsettled: web "udi 12 nov", Vitro "jeudi 12 novembre 2026" |
| #1347 | `clock-date` | w150 | unsettled: web "hursday No", Vitro "Thursday November 12" |
| #1306 (history graph) | `history-graph-two` | w498 | open: a known `shape` entry, SSIM 0.31 |
| #1306 | `history-graph-timeline` | w672 | borderline: shape SSIM 0.47, on several CI runs |

"Unsettled" was odd, because every screen's clock is held now (`VitroClock`, the page's held `Date`). What still moved,
and what are the rest?

### How we got here

**The unsettled clocks: HA's marquee, not the clock.** The two w150 cases are the only clock cases whose date is wider
than the card. The web dump flagged slot 3 as moving and Vitro's didn't, and the strips showed each side's date at another
point of a scroll ("eudi 12 nove" against "vembre 202"). HA's digital clock puts each date line in `ha-marquee-text`
(`hui-clock-card-digital.ts`, `speed="10" pause-duration="1500"`). In the pinned frontend (20261125.1, **read** in its
`frontend_latest` chunk `16318.*.js`), the marquee is no CSS animation: `_animate` moves the text's `translateX` a step
each `requestAnimationFrame` (`speed / 60` px a frame) and pauses with a `setTimeout` at either end. The probe's `freeze`
cancels and finishes `document.getAnimations()`, which never sees it, so HA's date scrolled on between every screenshot.
Held time can't stop it either: the loop counts frames, not time. Vitro's `DateLine` draws the same marquee from its
own frame callbacks, which nothing held either (only Bubble Card's name line was a `HoldsStill`).

A second fault hid behind it. Vitro's dump read the whole date ("jeudi 12 novembre 2026") where HA's shows "jeudi 12 nov".
`DateLine` cut the line in its own `dispatchDraw` (`canvas.clipRect`), which the dump's `SlotClip` can't see, since it
reads view clips (`clipChildren`, `clipBounds`, outlines). So a held date would still have failed `text-chars`.

**The French clock's "ink 100%": one glyph's hook.** The caption said "0.0% differ, ink 100.0% (0.0% with text)": a
difference too small to see, holding all of the ink left outside the text boxes. A temporary print in
`DeviceParityReportTest` listed the unmasked ink samples of `b017` (shard 5): two at w672 and two at w324, each just left
of the date's text box (x 322–324 device px of the crop where the box starts at 324), in the descender rows, web grey
(#7c7c7c, #707070) where Vitro has the card's background (#1c1c1c). That is the hook of "jeudi"'s "j", which reaches
left of the glyph's origin (Roboto's "j" at 24 px and 1.5x: 2 device px). The device pixels show it plainly (row 150 of
the date, **verified**): HA's hook starts at column 310 (66, then 182), Vitro's at 312, already at full ink (186), cut.
English dates have no glyph that reaches left of the text, which is why only the French case failed, and only at the two
widths where the date is centered inside its box (at w498 it matched, at w150 the date starts at the box's edge).

What cut it took three tries to find, with a host test drawing the French card (`ClockGeckoLayoutTest`):

1. `DateLine` clipped its children (`clipChildren` true by default). Turned off: still cut.
2. `CssLineText.onDraw` clips its text across at its own content box ("Horizontal clipping stays"). Turned off for the
   date (`clipsInline`): still cut.
3. Drawing each view alone settled it: the TextView alone drew the hook, `DateLine` alone didn't. `.date { opacity: 0.8 }`
   was on the TextView (`MarkdownRenderer.cssLine` sets `alpha`), and Android draws a view with alpha through a layer
   of its own bounds, HWUI's on the device and `saveLayerAlpha` in software, so whatever a glyph draws past the view's
   bounds is dropped. In HA the opacity belongs to `.date`, the box `DateLine` stands for, whose bounds are the line's
   `overflow: hidden` cut anyway.

**`history-graph-two` at w498.** Its known entry was already gone on batch 8's snapshot: the borderlines lane's software
canvas and Android Roboto label rule fixed the y labels a row off ("Chart labels on GeckoView's accelerated canvas")
and pruned it. The emulator run below checks it on this branch.

**`history-graph-timeline` at w672: a label on a stretched canvas.** `debug/slot_ssim.py` put the worst square (0.466)
on the "PM" of the x axis's "8:00 PM", not on a bar's "Off". A w672 chart is 639 CSS px, a 958 px bitmap that GeckoView
shows 959 px wide (#1306's `canvasStretch`). The x labels' ink centroids, web minus Vitro (`debug/chart_xlabels.py`,
**verified** on b012b of shard 0):

| Chart | Labels' centroid x, device px | Web − Vitro |
|---|---|---|
| w672 (958 → 959) | 195, 336, 478, 618, 765, 907 | −0.05, −0.12, **+0.33**, +0.10, −0.08, −0.01 |
| w498 (696, whole) | 174, 272, 370, 466, 569, 667 | −0.02, −0.02, 0.00, +0.03, 0.00, 0.00 |

A first idea, that GeckoView snaps each glyph to a whole bitmap px before the stretch, predicts ±0.5 px on nearly every
label, which the table rules out. The columns tell the rest. HA's "8" is the same glyph spread over one more column, its
peaks softer (about 205 where Vitro's reach 225). That is the bitmap stretched with bilinear filtering. A label's glyphs
move `x · (959/958 − 1)` px, 0.5 at the bitmap's middle, x 479, exactly where "8:00 PM" stands, and the filter blurs most
there. Near either edge they move by almost nothing, or by almost a whole px, and stay nearly sharp, so those labels
matched. Vitro drew its labels straight under the stretch, sharp on a whole device px everywhere.

Drawing each label into a bitmap of its own on the chart bitmap's grid and then drawing that stretched with a filtering
paint was the first fix, and the host test caught it failing near the canvas' start. Skia draws a scaled bitmap whose
mapped bounds round to its own size as a sprite, unfiltered (`SkTreatAsSprite`): an 80 px label moved 0.004 px qualifies,
the 958 px canvas never does. So Vitro now resamples the label itself, bilinear at each device px's center
(`(i + 0.5) / s − 0.5` bitmap px), its coverage only, since a label is one color. That doesn't depend on Skia's shortcuts,
in software or on the GPU.

### What changed

| Cause | Fix | Where | Test |
|---|---|---|---|
| HA's `ha-marquee-text` scrolls by animation frames, which `freeze` can't cancel | Before each capture the probe cancels the marquee's next frame and pause and puts it back at 0, where HA's `_setupAnimation` starts it | `lib/devicepage.mjs` (`freeze`) | `devicepage.e2e.test.mjs`: a stand-in with HA's fields and loop stops at 0 and stays there (fails on the old probe) |
| Vitro's date marquee had no hold | `DateLine` is a `HoldsStill`: back to the box's start, no more frames | `ClockCard.kt` | `ClockGeckoLayoutTest.aDateWiderThanItsCardScrolls…`: scrolls, held at 0, stays after 5 s (fails on the old code: no `HoldsStill`) |
| The date's cut was invisible to the dump | `DateLine` cuts with `clipBounds` (the same rect the old `dispatchDraw` clipped) | `ClockCard.kt` | the same test: the clip spans the box, on the line box |
| The "j"'s hook cut at the text's own box | `DateLine` carries the date's opacity and doesn't clip its child; the date's `CssLineText` doesn't clip itself across (`clipsInline`) | `ClockCard.kt`, `MarkdownRenderer.kt` | `ClockGeckoLayoutTest.aGlyphThatReachesLeftOfTheDatesStartIsDrawnWhole`: ink left of the text at 1.5x, opacity still 0.8 (fails on the old code) |
| Sharp labels on a stretched chart canvas | On a stretched canvas, each label is drawn on the bitmap's grid and resampled bilinearly, cached per scene; an unstretched one is drawn as before | `HaChart.kt` (`ChartView.drawStretchedText`, `rasterize`) | `ChartStretchedLabelTest`: the middle label's centroid moves 0.5 px and it is filtered; one near the start moves as little as its bitmap does; an unstretched canvas draws as before (the first two fail on the old code) |

The README's "What the capture holds still" lists HA's marquee next to the endless animations.

One test fix on the way: `ClockGeckoLayoutTest` and `ClockDigitsWidthTest` set the default zone to UTC but not
`HaLocale`'s kept device zone, so run after `CalendarCardTest` in one JVM, their clocks read 2:08 for 10:08 (Los Angeles,
read after that class's own reset; **verified** 2026-12-02, nine failures that ran clean alone). Both now clear it with the
default, as `CalendarCardTest` does.

### Results

`gw_devparity_api29` (API 29 `google_apis` arm64, `-skin 1620x8100`, `-gpu swiftshader_indirect`, `ctl.restart zygote`
in place of the framework restart), 2026-12-02, **verified**. Even the zygote restart took this Mac's QEMU down
("Failed to find ColorBuffer") on four of six boots this time. The control run below skipped the restart, which a screen of
12 cards survives on the image's 48 MB growth limit. The branch is batch 8's snapshot (`edu/vitro-batch-8-next`)
with these changes.

| Run | Cases | Report |
|---|---|---|
| A | the clock cases (`clock`, `clock-date`, `locale-fr-clock`, the `s-clock-*` sweep) and `history-graph-two`, `-timeline`: 41, of which HA's frontend draws 9 with Vitro on | 128 match |
| B | every history and statistics graph case: 70, of which 13 HA's frontend draws | 228 match |

The cases that held the issues open, against CI's run 47020654673:

| Case | Width | CI | Run A |
|---|---|---|---|
| `locale-fr-clock` | w150 | unsettled ("udi 12 nov" / "jeudi 12 novembre 2026") | match, ink 0.0%, SSIM 1.00 |
| `locale-fr-clock` | w324, w672 | open, ink 100% (known) | match, ink 0.0%, SSIM 1.00 |
| `locale-fr-clock` | w498 | match | match, ink 0.0% |
| `clock-date` | w150 | unsettled ("hursday No" / "Thursday November 12") | match, ink 0.0%, SSIM 1.00 |
| `clock-date` | w324, w498, w672 | match | match, ink 0.0%, SSIM 1.00 |
| `history-graph-two` | w498 | open, SSIM 0.31 (known on exp/vitro, pruned on batch 8) | match, SSIM 0.91 |
| `history-graph-two` | w150, w324, w672 | match | match, SSIM 0.66, 0.78, 0.82 |
| `history-graph-timeline` | w672 | borderline, SSIM 0.47 | match, SSIM 0.92 |
| `history-graph-timeline` | w150, w324, w498 | match | match, SSIM 0.60, 0.85, 0.98 |

Every graph card's SSIM, CI's run against runs A and B, the 57 cases both drew (min / median):

| Width | CI 47020654673 | This branch |
|---|---|---|
| w150 | 0.52 / 0.65 | 0.58 / 0.66 |
| w324 | 0.56 / 0.91 | 0.57 / 0.94 |
| w498 | 0.31 / 0.81 | 0.81 / 0.91 |
| w672 | 0.47 / 0.82 | 0.77 / 0.95 |

w498 is batch 8's label rule (it has no stretch). w672, w324 and w150 have stretched canvases (958 → 959, 436 → 437,
175 → 176 px). Two cards fell more than 0.05 from CI's: `s-statistics-graph-max_y_axis-2` at w150 (0.81 → 0.58) and
`s-history-graph-max_y_axis-2` at w324 (0.66 → 0.57), both on their x axis labels. A control run on the same emulator, with only `HaChart.kt` back at batch 8's,
drew both of them and the timeline (**verified**):

| Card | Width | Batch 8's labels | This branch |
|---|---|---|---|
| `history-graph-timeline` | w672 | borderline, SSIM 0.47 | match, SSIM 0.92 |
| `history-graph-timeline` | w150, w324, w498 | 0.60, 0.85, 0.98 | 0.60, 0.85, 0.98 |
| `s-statistics-graph-max_y_axis-2` | w150, w324, w498, w672 | 0.57, 0.95, 0.97, 0.89 | 0.58, 0.95, 0.97, 0.95 |
| `s-history-graph-max_y_axis-2` | w150, w324, w498, w672 | 0.81, 0.56, 0.92, 0.87 | 0.81, 0.57, 0.92, 0.87 |

So the timeline's 0.47 reproduces here and the label change is what lifts it, and the two low cards are batch 8's
baseline, not this change, which leaves them equal or a little better (CI's head drew another x label text in Vitro at
w150, 18 px narrower than HA's, so CI's numbers for them aren't comparable). The ink outside text drops at every
stretched width (`s-statistics-graph-max_y_axis-2` at w672: 1.8% to 0.1%). What's left on them is their x labels a
fraction of a row apart (w150: Vitro's 0.62 rows higher), the same with either label code, within the gates.

`--prune-known` on run A dropped `w324/locale-fr-clock` and `w672/locale-fr-clock` (`ink`, #1347). Run B marked nothing
stale: `history-graph-climate`'s `region` entries (#1306, w324 and w672) read Δ 0.082, inside the gate but not by the clear
margin (0.077), so they stay. That card matches, so it doesn't hold #1306 open.

### What it rules out, and what's left

- **The held clock was never the problem here.** Both sides read 10:08 on every screenshot; the moving part was the
  marquee, which counts frames.
- **Not a glyph snapping rule.** GeckoView's stretched canvas doesn't snap labels to the bitmap's px and then move them:
  that predicts ±0.5 px on nearly every label. It filters the bitmap.
- **The bars, grid and lines of a stretched chart** are still drawn straight under the stretch: they passed the shape gate
  in every run, and resampling them would cost a whole-chart bitmap per chart (about 1.8 MB at w672). Unchanged.
- **Unconfirmed:** GeckoView's compositor filtering is read from the screenshots (blur where the model says, sharp where
  it doesn't), not from WebRender's source. A panel's GPU may filter with less precision than the CPU resample here.
- Another island page's `ha-marquee-text` (a card HA's frontend draws inside Vitro) isn't held: the parity extension's
  own freeze only cancels animations, as before. No corpus case puts one in an island.

### How to reproduce

```sh
gh run download 47020654673 -R GlassworksHQ/glassworks -n vitro-parity-5 -D <dir>/vitro-parity-5   # one shard at a time
python3 -I tools/vitro-parity/debug/slot_ssim.py <dir>/vitro-parity-0/build/vitro-parity-device/b012b 6   # the timeline's worst square
python3 -I tools/vitro-parity/debug/chart_xlabels.py <dir>/vitro-parity-0/build/vitro-parity-device/b012b 6 80 100   # its x labels, both sides
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<a port of your own>
emulator -avd <avd> -port <port> -skin 1620x8100 -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim -timezone America/Chicago &
ANDROID_SERIAL=emulator-<port> tools/vitro-parity/device.sh --cases 's-clock-*,clock,clock-date,locale-fr-clock,history-graph-two,history-graph-timeline' --out <dir>
ANDROID_SERIAL=emulator-<port> tools/vitro-parity/device.sh --cases-file graphs.txt --out <dir2>   # every history and statistics graph case
tools/vitro-parity/device.sh --compare-only --prune-known --out <dir>
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ClockGeckoLayoutTest*' --tests '*ChartStretchedLabelTest*'
GW_VITRO_DEVICEPAGE_E2E=1 node --test --test-name-pattern=freeze tools/vitro-parity/test/devicepage.e2e.test.mjs
```

## Native button-card's height: GeckoView's line and padding (2026-12-02)

### Question

[Batch 8's triage](#whats-left-c) left six native button-card cases failing the device run's size gate
(`x-census-button-card-blank`, `-icon-name-size`, `-legacy-action-style-list`, `-legacy-style`, `-select-highlight`,
`-states-size`): Vitro's card was 1.5 to 2.7 CSS px shorter than HA's at every width, and the triage read three causes
off the dumps: a 20.67 px name, padding rounded down to whole device px, and a total that held one border. What exactly
does GeckoView make the card, and which of those is real?

### How we got here

The triage's decomposition didn't add up once the dumps were read at every width. It took HA's border as 1 CSS px each
way, but GeckoView snaps a 1 CSS px border to whole device px: 60 app units over the 40 a device px holds at 1.5x is
1 device px, which `CardSurface.borderPx` already models and Vitro already drew on both sides. With 1 device px each
way, HA's four heights for `icon-name-size` (CI run 47030787609, shard 4, batch `b148a`, `web.json`, **verified**) fall
into place, in device px:

| Width (CSS px) | HA's card | Padding, 2 × 4% in app units | Borders | Icon | What's left: the name's line |
|---|---|---|---|---|---|
| 150 | 128.00 | 2 × 9.0 (360 AU) | 2 | 75 | 33.0 |
| 324 | 148.85 | 2 × 19.425 (777 AU, from 777.6) | 2 | 75 | 33.0 |
| 497.8 | 169.70 | 2 × 29.85 (1194 AU, from 1194.72) | 2 | 75 | 33.0 |
| 672 | 190.60 | 2 × 40.3 (1612 AU, from 1612.8) | 2 | 75 | 33.0 |

The line is 33 device px at every width, and the padding is 4% of the width in app units floored to one, unrounded in
device px. The other five cases fit the same sum (`legacy-style` at 150: 18 + 2 + an 89.2 px icon, 40% of the 148.67 px
content box inside the borders, + 33 = 142.2). The name's position confirms the line: HA's text box (the 24 px ascent
and 7 px descent, Roboto's rounded out, 31 px) starts 1 px under the name row's top and ends 1 px over the content's
bottom, so it's centered in a 33 px line.

33 px is what `CssLineBoxSpan.normalLine` already gives for 16.8 px Roboto at 1.5x (25.2 px: ascent 24 and descent 7
rounded out, Android's Roboto typo line of 2701/2048 em is 33.2, rounded to 33). Vitro's button-card didn't use it. Its
`setText` laid `line-height: normal` out as Blink does, ascent and descent each rounded to a CSS px (16 + 4 = 20 CSS
px, 30 device px), which is what the Chromium references of the host harness show, and what the code's comment said
it was for. The 20.67 px the triage read was the text box, not the line. So Vitro's card was 3 px short on the line and
up to 0.6 px short on the padding (40.3 rounded to 40 on each side), and nothing was missing from the borders.

HA's page draws its frontend's own Roboto web font (`static/fonts/roboto/Roboto-Regular.woff2`), whose tables are hhea
1900/−500/0 and OS/2 typo 1536/−512/102 with no USE_TYPO_METRICS (read with fontTools, 2026-12-02, **read**). Taken at
its own tables, `normalLine` would make that a 31 px line. GeckoView's 33 is what Android's system Roboto (typo
2146/−555/0) gives instead. Why GeckoView's line follows the system face's typo metrics rather than the web font's
isn't read (**untested**); the model matches the measurement, which is what matters here.

### The fix

| Part | Before | After |
|---|---|---|
| The name, state, label and custom fields with `line-height: normal` | Blink's line: ascent and descent rounded to CSS px (30 device px for 16.8 px at 1.5x) | GeckoView's line from `CssLineBoxSpan.normalLine` (33), the TextView's 31 px line centered in it with padding |
| The card's padding | Each side `round(4% × width)` in device px | `ButtonCardView.geckoPaddingPx`: in app units, a percentage floored to one; `snapSides` rounds the top once and gives the bottom what rounding both adds (40.3 + 40.3 is 40 above, 41 below) |
| Borders | 1 device px each way | Unchanged: already GeckoView's |

The two parts are separate commits on `edu/vitro-b8-button-height`: the padding first, which leaves the host harness
as it was, then the line, which is what the device needs and what the host's Chromium references disagree with (below).

### Result

Predicted from the CI dumps (Vitro's old height, plus 3 px of line and the padding's new rounding; the device run
itself is **untested** here, since this machine runs no emulator), in device px:

| Case | HA | Vitro before | Vitro after |
|---|---|---|---|
| `icon-name-size` | 128.0, 148.85, 169.7, 190.6 | 125, 145, 167, 187 | 128, 149, 170, 191 |
| `legacy-style`, `select-highlight` | 142.2, 267.45, 392.58, 518.0 | 139, 264, 390, 514 | 142, 268, 393, 518 |
| `legacy-action-style-list` | 209.1, 412.65, 615.98, 819.8 | 206, 409, 613, 816 | 209, 413, 616, 820 |
| `states-size` | 90.5, 111.35, 132.2, 153.1 | 88, 108, 130, 150 | 91, 112, 133, 154 |
| `card-color-icon`, `card-color-state-no-name` (no name; passing) | 109.2, 234.45, 359.57, 485.0 | 109, 234, 360, 484 | 109, 235, 360, 485 |

Every case is within 0.9 device px (0.6 CSS px) of HA's height, where the six were 2.2 to 4 device px short. What's
left is `states-size`'s 25 px icon: GeckoView keeps it 37.5 device px tall, and Vitro's grid rows are whole px, so the
card is 0.5 to 0.9 px taller than HA's. Its ink failures at w150 and w498 (17 to 21%) came from the name sitting 3 px
high under the icon, which the line fixes. Whether that clears them is the device run's call (**untested**).

The host harness over every button-card case (`GW_VITRO_ISLAND_E2E=1`, S1, 2026-12-02, **verified**):

| Case | Before (f02e12a9b) | The padding alone | The padding and the line |
|---|---|---|---|
| `button-card-blank` | match, Δ0.08 (139.3 / 139.3) | match, Δ0.08 (139.3 / 139.3) | regression, Δ2.08 (139.3 / 141.3) |
| `button-card-card-color-icon` | match, Δ0.52 (241.2 / 240.7) | match, Δ0.52 (241.2 / 240.7) | match, Δ0.52 (241.2 / 240.7) |
| `button-card-card-color-state-no-name` | match, Δ0.52 (241.2 / 240.7) | match, Δ0.52 (241.2 / 240.7) | match, Δ0.52 (241.2 / 240.7) |
| `button-card-icon-name-size` | match, Δ0.67 (112 / 111.3) | match, Δ0.67 (112 / 111.3) | match, Δ1.33 (112 / 113.3) |
| `button-card-js-card-styles` | match, Δ0.00 (56 / 56) | match, Δ0.00 (56 / 56) | match, Δ0.00 (56 / 56) |
| `button-card-js-custom-field-html` | match, Δ0.00 (20 / 20) | match, Δ0.00 (20 / 20) | match, Δ0.00 (20 / 20) |
| `button-card-js-icon-styles-tooltip` | match, Δ0.14 (261.2 / 261.3) | match, Δ0.14 (261.2 / 261.3) | match, Δ0.14 (261.2 / 261.3) |
| `button-card-js-state-cardmod` | match, Δ0.00 (60 / 60) | match, Δ0.00 (60 / 60) | match, Δ0.00 (60 / 60) |
| `button-card-legacy-action-style-list` | match, Δ0.08 (410.6 / 410.7) | match, Δ0.08 (410.6 / 410.7) | regression, Δ2.08 (410.6 / 412.7) |
| `button-card-legacy-style` | match, Δ0.52 (261.2 / 260.7) | match, Δ0.52 (261.2 / 260.7) | match, Δ1.48 (261.2 / 262.7) |
| `button-card-nav-icon-styles` | match, Δ0.67 (50 / 49.3) | match, Δ0.67 (50 / 49.3) | match, Δ0.67 (50 / 49.3) |
| `button-card-picture-background` | match, Δ0.14 (261.2 / 261.3) | match, Δ0.14 (261.2 / 261.3) | match, Δ0.14 (261.2 / 261.3) |
| `button-card-picture-background-no-name` | match, Δ0.14 (261.2 / 261.3) | match, Δ0.14 (261.2 / 261.3) | match, Δ0.14 (261.2 / 261.3) |
| `button-card-select-highlight` | match, Δ0.52 (261.2 / 260.7) | match, Δ0.52 (261.2 / 260.7) | match, Δ1.48 (261.2 / 262.7) |
| `button-card-states-size` | match, Δ0.33 (87 / 86.7) | match, Δ0.33 (87 / 86.7) | match, Δ1.67 (87 / 88.7) |
| `button-card-template-header` | match, Δ0.67 (42 / 41.3) | match, Δ0.67 (42 / 41.3) | match, Δ0.67 (42 / 41.3) |
| `button-card-template-name-state` | match, Δ0.00 (24 / 24) | match, Δ0.67 (24 / 23.3) | match, Δ2.00 (24 / 26) |
| `button-card-template-name-state-states` | match, Δ0.00 (24 / 24) | match, Δ0.67 (24 / 23.3) | match, Δ2.00 (24 / 26) |
| `horizontal-stack-button-card-picture-background` | match, Δ0.08 (139.3 / 139.3) | match, Δ0.08 (139.3 / 139.3) | match, Δ0.08 (139.3 / 139.3) |
| `horizontal-stack-button-card-template-name-state` | match, Δ0.00 (24 / 24) | match, Δ0.67 (24 / 23.3) | match, Δ2.00 (24 / 26) |

Each cell: status, bounds Δ, and HA's and Vitro's card heights, CSS px. In all: 20 match before; 20 with the
padding alone; 18 and 2 regressions with the line.

The host's references are Chromium, whose `line-height: normal` line for 16.8 px Roboto is 20 CSS px where GeckoView's
is 22. A card with a name now stands about 1.3 to 2.1 CSS px taller than Chromium's card, and two cases cross the
host's 2 px bounds gate by 0.08 px: `blank` and `legacy-action-style-list`. That's the same engine difference
`markdown-basic`'s baseline entry records for its headings, and Vitro follows GeckoView there on purpose. No gate was
widened and no baseline, open or known entry was added, so the host harness fails on those two cases until someone
decides how the host should treat GeckoView's line (see What's left).

### What's left

- **The host harness on `x-census-button-card-blank` and `-legacy-action-style-list`**: bounds Δ2.08 and Δ2.08 against
  the 2.0 gate, both from GeckoView's 22 px name line against Chromium's 20. The three template cases with a 14 px name
  sit at exactly 2.0 for the same reason (GeckoView's 28 device px line against Chromium's 24). Either a baseline entry
  for each, as `markdown-basic` has, or a host gate that knows the two engines' `line-height: normal`. Not decided
  here. Taking the padding commit alone keeps the host green and leaves the device 3 px short.
- **Wrapped text**: a name with `white-space: normal` gets GeckoView's line only above its first line and below its
  last; the lines between keep TextView's 31 px. No census case wraps. Likely file: `ButtonCardView.setText`.
- **Fractional content**: an icon or picture whose size isn't whole device px (25 px at 1.5x) is rounded in the grid,
  where GeckoView keeps the half px. Likely file: `ButtonCardGrid.kt` (`rowSizes`), the image cell's `naturalHeight`.

### How to reproduce

```sh
gh run download 47030787609 -R GlassworksHQ/glassworks -n vitro-parity-4 -D <dir>
# <dir>/build/vitro-parity-device/b148a/web.json: dump.slots (CSS px) and dump.texts; vitro.json: the same in device px
npm ci --prefix tools/vitro-parity && python3 tools/vitro-parity/cards.py fetch
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest \
  --tests '*VitroParityHarnessTest*' --tests '*HaLayoutAnswersTest*' --tests '*.ButtonCardViewTest' --tests '*.ButtonCardsDeviceTest' \
  '-PvitroParityCases=x-census-button-card-*,*button-card*'
```

### Tests

| What | Where |
|---|---|
| `icon-name-size` at the four widths and 1.5x: HA's height within 0.5 px, a 33 px name line, its baseline where HA's text puts it, a 75 px icon; `states-size` within 1 px | `ButtonCardViewTest.theCardIsAsTallAsGeckoViewMakesIt` |
| 4% of 672 CSS px is 40.3 device px (1612 AU), of 150 exactly 9; 3 px is 4.5; 40.3 + 40.3 snaps to 40 and 41 | `ButtonCardViewTest.thePaddingIsGeckosAndTheCardRoundsItsEdgesOnce` |
| The Chromium-measured mdpi geometry, each `line-height: normal` line taken at GeckoView's 22 px (2 px over Chromium's 20) | `ButtonCardViewTest` (six tests' expectations) |
| HA's button card and Bubble's button, unchanged | `ButtonCardsDeviceTest` |

## A light card in a narrow slot, and Markdown tables at GeckoView's widths (batch 8, 2026-12-02)

### Question

Batch 8's device run (47030787609, shard 7, screen `b151`) left two of the triage's (c) cases: the light cards of
`x-census-horizontal-stack-lights-icon-name` at w150, and `x-census-markdown-titled-sections-full-width` at every width.
What does GeckoView do there that Vitro doesn't, following CSS and HA's styles at the pinned frontend (20261125.1)?

### How we got here

Both cases were read from the run's artifacts (`gh run download 47030787609 -n vitro-parity-7`): each screen's
`web.json` and `vitro.json` dumps say where each side put each text, in CSS px on the web side and device px (1.5x) in
Vitro's. Nothing here ran on a device or an emulator.

**The light card.** HA's two cards in the 150 px stack are 71 CSS px each (the stack's 8 px gap), so `#info`'s content
box is 37 px (a 1 px border and 16 px of padding a side). The web dump puts "Sofa" (34.53 px) at 18.23, centered in
it, and "Dining table" at 95.67: the second card's content edge (79 + 17, snapped), with "Dining" (47.2 px) running
past the box on its first line. That is CSS's rule for a line that doesn't fit: it's start-aligned, whatever
`text-align` says (CSS Text 3), and `white-space: normal` never breaks inside the word. Vitro's name was an Android
TextView, which broke "Din" / "ing" and grew the card a line (Vitro's slot 216 CSS px, HA's 189.98). The dial is
`#slider { width: 100%; min-width: 100px; max-width: 200px }` in `#controls { display: flex; justify-content: center;
padding: 16px }` (`hui-light-card.ts` at 20261125.1, **read**): the slider stays 100 px in a 37 px box, and `center`
lets a flex item overflow both sides evenly, over the padding, up to `ha-card { overflow: hidden }`. Vitro's dial was
100 px too, centered by its FrameLayout, but the FrameLayout clips to its padding, so only the middle 37 px showed (the
strip's "clipped dial").

**The Markdown table at 150 px.** The table's columns' min-content is each column's longest word with its padding:
"Bedroom" (56.88) and the bold "Target" (40.3), 7 px a side, plus three 1 px lines: about 128 px in a 116 px box. The
web dump keeps "Bedroom" and "Target" on one line each and reads "Targe": the table runs past the content edge and is
cut there, 16 px before the card's own edge. Two things in HA's frontend explain the cut (**read**): its markdown
worker wraps every table in a `div` (`markdown-worker.ts`, `renderer.table`: "the property 'overflow' cannot be applied
to elements of display type 'table'"), and `ha-markdown`'s sheet in the pinned build has `div:has(>table){overflow:auto}`
(the compiled chunk in `~/.cache/glassworks-perf/hass_frontend-20261125.1`). Vitro's `MdHtml` already wrapped the
table, but `MdCascade.HA` left that rule out, and `MdTableView` gave a wrapping cell a min-content of 0, so the 116 px
were shared by max-content and Android broke "Targ et" and "Bedroo m" (the card 42.7 px taller).

**The columns and rows at every width.** At w324 the web dump puts "Room" 36.5 device px and "Target" 143.8 from the
card's content edge, and its rows 45.1 device px apart (30.07 CSS). That is GeckoView's collapsed table at 1.5x: a
1 px border is floored to one device px (`NS_ROUND_BORDER_TO_PIXELS`, as `CardSurface.borderPx` has it), each
`padding-inline: 0.5em` is 10.5 device px, the line box 33.6, so a row is 33.6 + 2 × 5.25 + 1 = 45.1, and the second
column starts after "Bedroom" (85.3), 21 px of padding and the line. Vitro rounded every part on its own: the line to
2 px, each padding to 11 (and 5 above and below), each row to 46, each column's text to a whole px. So "Target" sat
4.2 px late and each row 0.9 px low (Vitro's dump: 148 and 46). The host harness compares with Chromium, which keeps a
1 px border at 1.5 device px (its rows are 30.4 CSS px), so the host shows the opposite sign; the device run is the
judge.

### What we did

| Case | Cause | Fix | Test |
|---|---|---|---|
| `x-census-horizontal-stack-lights-icon-name` (w150) | `#controls`' padding clipped the 100 px dial | The dial draws over the padding, up to the card's clip (`clipToPadding = false`) | `StateControlCardsTest.aLightCardInANarrowSlotOverflowsItsDialAndKeepsItsNamesWordsWhole` |
| the same | Android broke a word wider than `#info` | `LightCardView.fitName`: a name with a word wider than the box breaks at spaces as GeckoView does (`GeckoWrap.breakLines`), a line that fits is centered in the box, one that doesn't starts at its start and runs on over the padding; a name whose words all fit keeps Android's centered layout with simple, unhyphenated breaks | the same |
| `x-census-markdown-titled-sections-full-width` (w150) | A wrapping cell's min-content was 0; the table's `div` didn't clip | `MdTableView` measures each cell's min-content (its widest run between line-break opportunities, with its spans) and max-content unrounded; `div:has(>table) { overflow: auto }` is in `MdCascade.HA`, `overflow: auto` and `scroll` clip as `hidden` does, and an `MdBox` that clips sets its `clipBounds` (which the dump's `SlotClip` reads) | `MarkdownEngineTest.aPipeTableKeepsItsWordsWholeAndItsDivCutsWhatOverflows` |
| the same (all widths) | Columns and rows built from rounded parts | Columns and rows are placed unrounded and each cell box snaps to the px nearest its exact edges, its padding what lies between; a collapsed line is `CardSurface.borderPx`; a row's height is its cells' exact content (`CssLineBoxSpan.exactHeight`, the cumulative line boxes' unrounded total) | `MarkdownEngineTest.aPipeTablesColumnsAndRowsAreGeckosUnroundedOnes` |

A cell's content box is never narrower than its text's unrounded width rounded up, so Android doesn't wrap a word
GeckoView keeps on its line (the column's next edge stays where the exact layout puts it). Auto layout now always
takes Gecko's order (`autoWidthsFromMins`: mins, sized columns, autos up to max-content, the rest by max-content),
since every column has a known min-content; with room for every max-content, that gives each column its max-content,
as before.

No gate was widened, and no known, open or baseline entry was added; the case's host baseline entry for its heading
line heights is unchanged.

### Result

Host harness, every `*light*` and `*markdown*` corpus case (204 cases, 238 frame results), `GW_VITRO_ISLAND_E2E=1`,
`--no-daemon --max-workers=2`, in WSL Ubuntu 24.04, 2026-12-02 (**verified**): 228 match and 10 known drift both at
the base (94e0fbde2) and with these changes, the same cases in each. Nothing changed status. Three results moved, all
closer to HA's references:

| Case | Bounds Δ before | after |
|---|---:|---:|
| `markdown-table` (its three frames) | 1.11, 1.11, 0.56 | 0.44, 0.44, 0.06 |
| `x-census-markdown-titled-sections-full-width` | 6.45 | 3.79 (its baseline entry allows 6.5) |

The titled case's host texts now sit 0.4 CSS px a table row above Chromium's, where they were 0.27 below: the host's
reference is Chromium, whose 1 px border stays 1.5 device px. The rows match GeckoView's on paper (45.1 device px,
the web dump at w324). `x-census-horizontal-stack-lights-icon-name` matches on the host before and after. The host
draws one width, so its w150 failure never showed there.

Unit tests: `MarkdownEngineTest` (47), `MarkdownInPlaceTest`, `MarkdownSvgDrawTest`, `StateControlCardsTest` (18),
`SlotClipTest`, `GeckoLayoutParityTest`, `TextWidthsParityTest` and `CompatCheckerTest` pass (89 tests, WSL, 2026-12-02).

Nothing here ran on GeckoView (**untested** on a device or emulator): the next device run is the judge for both cases
at w150 and the table's columns and rows at every width.

### What's left

- **List items in GeckoView are 1 device px taller than their line.** The w324 web dump puts the three list items
  23.07 CSS px apart (34.6 device px), and each wrapped item's later lines 22.4 apart: only an item's first line is a
  device px taller. Chromium (the host references) keeps 22.4. Vitro's items are 34 device px apart (Vitro's dump:
  178, 212, 246), so each is 0.6 device px short of GeckoView's pitch and the third item sits 0.8 CSS px higher, against
  the first, than GeckoView's. Around the list the gaps differ the other way, so "Heating" ends up 1.3 CSS px high at
  w324 (the web dump 203.32, Vitro's 202), about where the first item already was (−1.26); that offset is not traced.
  The first line is the one with the marker, so the likely cause is the marker's font: the earlier "list bullet" dead
  end found GeckoView's disc too big for Roboto's U+2022, so it comes from another font, whose ascent and descent
  split a 22.4 px line box differently and widen the line it sits on (**untested**). Not fixed here: it needs that
  font's metrics from a device, and `markdown-basic`'s list matches on the device as it is. Likely files:
  `MarkdownRenderer.listItem`, `MdListSymbol`.
- **A block's height still rounds to whole px between blocks.** Two paragraphs, or a list's items, each round their
  own line boxes, where GeckoView stacks them unrounded across blocks (inside one block the lines are cumulative since
  batch 8, and inside a table now too). Each block adds up to half a px.
- **The headings' `line-height: normal`** stays what the case's host baseline entry records.

### How to reproduce

```sh
gh run download 47030787609 -R GlassworksHQ/glassworks -n vitro-parity-7 -D <dir>
# screen b151 holds both cases; web.json and vitro.json's `dump` give each text's box per slot
gh api 'repos/home-assistant/frontend/contents/src/panels/lovelace/cards/hui-light-card.ts?ref=20261125.1' --jq .content | base64 -d
gh api 'repos/home-assistant/frontend/contents/src/resources/markdown-worker.ts?ref=20261125.1' --jq .content | base64 -d
grep -o 'div:has(>table){overflow:auto}' -r ~/.cache/glassworks-perf/hass_frontend-20261125.1 | head -1
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*MarkdownEngineTest*' --tests '*StateControlCardsTest*'
CASES=$(cd engines/engine-vitro/src/test/parity/corpus && ls *light*.json *markdown*.json | sed 's/\.json$//' | paste -sd,)
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' "-PvitroParityCases=$CASES"
```

### Tests

| What | Where |
|---|---|
| A 100 px dial in a 71 px light card is centered past both sides, its padding not clipping it; "Dining table" breaks only at the space, "Dining" starts at the box's start and runs over the padding, a word that fits stays centered, and a name that fits keeps the centered block | `StateControlCardsTest.aLightCardInANarrowSlotOverflowsItsDialAndKeepsItsNamesWordsWhole` (native graphics) |
| The case's pipe table in a 116 px box keeps every word on one line, runs past the box, and its `div` clips it there (`clipBounds`), "Target" cut at the div's edge | `MarkdownEngineTest.aPipeTableKeepsItsWordsWholeAndItsDivCutsWhatOverflows` (hdpi, native graphics) |
| With room, "Target" starts 1 + 10.5 + "Bedroom" + 10.5 + 1 + 10.5 px in, the table is its columns' max-content, and the rows sit at 1, 46 and 91 (45.1 px apart), 136 px in all | `MarkdownEngineTest.aPipeTablesColumnsAndRowsAreGeckosUnroundedOnes` (hdpi, native graphics) |
| Markdown's and the light card's other tests, unchanged | `MarkdownEngineTest`, `StateControlCardsTest` |

## card_mod borders side by side, and text past bold (2026-12-02)

### Question

[Batch 8's device run triage](#batch-8s-device-run-triaged-every-failing-case-and-what-was-quick-to-fix-2026-12-02) left
three census cases failing at every width: `x-census-entities-named-rows-cardmod`,
`x-census-vertical-stack-markdown-glance-cardmod` and `x-census-horizontal-stack-of-vertical-stacks`. Their card_mod
puts a colored stripe down one side of a built-in card (`ha-card { border-left: 4px solid var(--accent-color); }`),
which Vitro didn't draw, and the stacks' "Humidity" drew 10.3% lighter in Vitro. Can the card surface draw a border
side by side the way CSS does, and which face does each side draw at the weight "Humidity" computes to?

### How we got here

**Why the stripe was missing.** `CardCompat` keeps a built-in card native whatever its card_mod ("the island can't
draw built-in cards yet") and only notes `border-left` as something it would have fallen back for, since it isn't in
`CARD_PROPERTIES`. Below that, `CardSurface` had one border width and `HaCardDrawable` one ring, so the card drew HA's
1 px border on every side. In HA, `ha-card`'s own `:host` rule sets `border-width: var(--ha-card-border-width, 1px);
border-style: solid; border-color: var(--ha-card-border-color, var(--divider-color))` (**read**, frontend 20261125.1,
`ha-card.ts`). card-mod's `ha-card { … }` comes from the card's shadow root, outside `ha-card`'s own, and for the
shadow host an outer rule beats a `:host` rule (CSS Scoping §3.3). So the left side becomes 4 px of the accent color
and the other three keep HA's 1 px. At 1.5x that's 6 device px against 1 (GeckoView's floor, `CardSurface.borderPx`),
so HA's content box starts 5 device px, or 3.33 CSS px, further right and ends where Vitro's does. The host report
said exactly that: every text in a striped card at dx −3.33, the texts in the glance card below it at about 0
(**verified**, the baseline sweep below).

**What CSS asks of the sides.** Three rules mattered beyond the widths:

1. A shorthand resets what it doesn't name. `border-left: 4px red` has no style, so it's `none`, and that side has no
   border at all. A missing width is `medium` (3 px), a missing color `currentcolor`, which on `ha-card` is
   `--primary-text-color` unless the card_mod sets `color`.
2. Every border declaration takes part. `border`, `border-width`, `border-style` and `border-color` set all four sides,
   `border-left` and its longhands one, and for each side and part the cascade's winner counts (`!important` first,
   then the later one). The old one-border parser only weighed `border` against `border-width` and `border-color`.
3. The padding box's corners are the outer radius less each adjoining side's width, each axis on its own (CSS
   Backgrounds 3, §5.2). HA's 12 px corner beside a 4 px left and a 1 px top is 8 px across and 11 px down inside, an
   ellipse. Where two colors meet, the line between them runs from the border box's corner toward the padding box's
   (§5.4).

**Where the stripe is drawn, and where it isn't.** The census also has Mushroom cards with the same stripe
(`x-census-mushroom-entity-cardmod-horizontal-stripe`, `x-census-vertical-stack-markdown-mushroom-cardmod`), whose
corpus route is `island`. Mushroom's container, like HA's tile, runs `margin: calc(-1 * var(--ha-card-border-width,
1px))` past each edge whatever the sides' own widths, and Vitro's ports lay their content out from the card's outer
edge (`contentInsideBorder` false: the tile, toggle group, shortcut and alert cards, Mushroom, Bubble). Adding the side
properties to `CARD_PROPERTIES` as such would have sent those Mushroom cards native, where Vitro doesn't model that
margin against a 4 px side. So the side properties are their own set, `CARD_SIDE_BORDER_PROPERTIES`, honored on the
built-in cards whose content sits inside the border (`VitroSupport.drawsSideBorders`: `CORE_CARD_TYPES` less
`NO_SIDE_BORDER_TYPES`), as `font-size` is honored only on `FONT_SIZE_TYPES`. On any other card a side border is a
reason as before: a Mushroom stripe keeps its island and a tile stays native with a note. The surface itself draws the
sides on every card (a tile's surface shows the stripe too, its content where it was), since that's what the card's
`ha-card` shows.

**A corner no side owned.** The first drawable cut each side's ring with the trapezoid between the border box's edge
and the padding box's. A host test on the inner corner caught it: the ring reaches past the padding box's corner where
the inner radii curve, and that part was in no trapezoid, so it drew as the card's fill. Each side's area now runs
along its corners' lines on into the box (as far as the largest radius, never past the middle), so the corners' areas
meet on those lines.

**The weight.** HA's frontend declares Roboto at 100, 300, 400, 500, 700 and 900, each `local("Roboto <Face>")`
before its own woff2: the 900 rule is `local("Roboto Black"), local("Roboto-Black"),
url(/static/fonts/roboto/Roboto-Black.woff2)` (**read**, frontend 20261125.1, the `@font-face` rules in
`frontend_latest/app.b64f3cdeb78eeb1b.js`; `static/fonts/roboto` ships all 12 faces). The card's `font-weight: bold`
around Markdown's `strong { font-weight: bolder }` is 900 (CSS Fonts 4's relative weights), which Vitro's cascade
computes too (`MarkdownCss`, the reference's `weight: 900`). CSS matches 900 to the 900 face, Roboto Black, which an
Android 10 panel has as `/system/fonts/Roboto-Black.ttf` for `local()`, or loads from the woff2. Vitro's
`VitroFonts.system` put every weight from 550 up into `Typeface.create("sans-serif", BOLD)`, Roboto Bold. The device
report's weight is `vitro / web − 1` (`DeviceParityReportTest`, the `pv.weight / pw.weight - 1` line), so −10.3%
means Vitro's ink was the lighter one, as Bold against Black would be (**read**; that this closes the 10.3% is
**untested** on a device). The same rule gives Roboto Thin under 300, where Vitro drew Light.

### What we changed

| Cause | Fix | Where |
|---|---|---|
| card_mod's side borders weren't parsed | Each side's width, style and color as the cascade leaves them, with the shorthands' initial values; null where nothing sets a part, so HA's own rule gives it. Only when a side is set apart (a side property, `border-style`, or a `border-width` or `border-color` of more than one value): a border all round keeps the one-border path | `ThemeResolver.parseBorderSides`, `CardModStyle.borderSides` |
| One ring all round | `HaCardDrawable.setBorderSides`: the ring between the border box and the padding box, inner radii per axis, each side clipped to its corner lines; one color all round is one ring. Under a gradient, GradientDrawable's fill with its stroke off | `HaCardDrawable.kt` |
| One inset all round | The content inset by each side's width (`setBorderInsets`, `contentInsets`, `drawnBorderSides`); a side of `none` or `hidden` is 0, a side nothing sets is the theme's, solid. Seamless cards keep their sides, square and unfilled | `CardSurface.kt` |
| Widths that assumed one border | The glance card's icon snapping, the history and statistics graphs' chart width and button-card's clip read each side | `CoreCards.kt`, `HistoryGraphCards.kt`, `ButtonCardView.kt` |
| `border-left` was a fallback reason | `CARD_SIDE_BORDER_PROPERTIES` on built-in cards whose content sits inside the border; a dashed or dotted side is still a reason (only solid borders) | `VitroSupport.kt`, `CardCompat.kt` |
| The site's checker | The same two lists in `vitro-compat.json`, the same rule in `vitroCompat.ts` | `site/` |
| Weights past 700 drew Roboto Bold | Roboto Black (`sans-serif-black`) past 700, Roboto Thin (`sans-serif-thin`) under 300 | `VitroFonts.system`, `systemFaceWeight` |

No gate was widened, and no known, open or baseline entry was added.

### Result

The host harness with islands (`GW_VITRO_ISLAND_E2E=1`), every `*cardmod*` and `x-census-*` case (166 card-widths on
the S1 frame; no case name holds `card_mod`), on batch 8's snapshot (`94e0fbde2`) and on this branch, WSL Ubuntu 24.04,
2026-12-02 (**verified**): 162 match and 4 known drift on both, no status changed. Three cases moved, the three this is
for:

| Case | Texts' dx (CSS px) | Pixels | Region Δ |
|---|---|---|---|
| `x-census-entities-named-rows-cardmod` | −3.33 → 0.00 (the four names) | 2.3% → 0.8% | 0.13 → 0.13 |
| `x-census-vertical-stack-markdown-glance-cardmod` | −3.33 → 0.00 ("Humidity") | 1.0% → 0.7% | 0.14 → 0.02 |
| `x-census-horizontal-stack-of-vertical-stacks` | −3.33 → 0.00 ("Humidity", "Boost") | 1.6% → 1.0% | 0.15 → 0.02 |

The Mushroom stripe cases kept their island with the same numbers. The entities card's region Δ is somewhere else in
the card, unchanged by this. The host harness judges structure only and draws the S1's 960 px frame, so the 150 px
reflow and the weight are the device run's to confirm.

### What's left

- **A device run.** None was made here (this machine's rule: no emulator). The three cases at all four widths, the
  weight of "Humidity" and the stripe's pixels are the device run's to confirm (**untested**).
- **The color line at a rounded corner.** CSS puts the change of color "at an angle proportional to the ratio of the
  border widths"; Vitro's line runs from the border box's corner through the padding box's, which is that angle at a
  square corner. GeckoView's own corner at 1.5x isn't compared pixel by pixel (**untested**).
- **Side borders on cards laid out from the outer edge** (tile, Mushroom, Bubble): still a reason, so still an island
  for a custom card. Drawing them natively means modeling `margin: calc(-1 * var(--ha-card-border-width))` against
  sides that differ.
- **A theme's `card-mod-card`** sets one border only (`ThemeResolver.parseCardMod(vars)`): side borders from a theme
  aren't parsed.
- **The island shot's Roboto** (`tools/vitro-parity/lib/panel-fonts.mjs`, `capture.mjs`) adds Light, Regular, Medium
  and Bold, not Thin or Black, so an island's text at 900 is synthesized bold in the host's island shot. HA's
  references load HA's own `@font-face` and draw Black, and a panel's island has the system's. No census island draws
  past 700 that we know of.

### How to reproduce

```sh
npm ci --prefix tools/vitro-parity && python3 tools/vitro-parity/cards.py fetch
GW_VITRO_ISLAND_E2E=1 ./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*' \
  '-PvitroParityCases=*cardmod*,x-census-*'
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*CompatCheckerTest*' --tests '*CardModAndOverlayTest*' \
  --tests '*HaCardDrawableTest*' --tests '*RobotoWeightTest*'
npm ci && (cd site && npx vitest run src/lib/vitroCompat.test.ts)
```

### Tests

| What | Where |
|---|---|
| Each side's parts as the cascade leaves them: a shorthand's initial values, longhands against shorthands, `!important`, one to four values, keywords, an invalid declaration dropped | `CardModAndOverlayTest.parsesEachSideOfTheBorderAsTheCascadeLeavesIt` |
| The content inset by each side, with a card_mod padding inside it; a side of none; sides alike are one border; a template that drops the rule | `CardModAndOverlayTest.aSideBorderInsetsTheContentByItsOwnWidth` |
| The census's Markdown header: "Humidity" 32 px in from the left, 29 from the right (fails on the old code: 29 and 29) | `CardModAndOverlayTest.aMarkdownCardsTextSitsInsideItsStripe` |
| An outer-edge card draws its sides with its content at the edge; a seamless card keeps its sides square | `CardModAndOverlayTest.anOuterEdgeCard…`, `aSeamlessCard…` |
| Each side's width and color in pixels; the inner corner 12 by 17 px (a ring pixel the old trapezoids left as fill); one color is one ring, and a stroke takes the sides' place | `HaCardDrawableTest` (native graphics) |
| A side border is native on entities, Markdown and glance, a dashed one isn't; a tile notes it, a Mushroom card keeps its island | `CompatCheckerTest.aSideBorderIsNativeOnBuiltInCardsWhoseContentSitsInsideIt`, `vitroCompat.test.ts` |
| Each CSS weight's Roboto face; 900 is Roboto Black, wider than Bold (fails on the old code: 700) | `RobotoWeightTest` (native graphics) |

## Batch 8's three GeckoView-only island differences: a cell's fraction of a px, and where card-mod puts its element (2026-12-02)

### Question

[Batch 8's triage](#batch-8s-device-run-triaged-every-failing-case-and-what-was-quick-to-fix-2026-12-02) left three island
cases that differ only on the device run, with GeckoView drawing both sides; the host harness, in Chromium, matched all three:
`x-census-apexcharts-card-donut-title` at w498 (the island 1.6 device px taller than HA's card),
`x-census-apexcharts-card-statistics-mean-column` at w498 (other statistics columns than HA's page), and
`x-census-mini-graph-card-thresholds-extrema-style` (the island 16 px taller at w150 and w498, its graph lower). What
in the island page, or in its bridge, makes GeckoView draw these cards differently from HA's page?

### How we got here

A device run only shows the two screenshots and the slots, so the first step was to see inside both pages. A temporary
probe in the run's web extension (`content.js`, injected into HA's page and into every island page, not kept) walked
each `apexcharts-card` and `mini-graph-card`, through their shadow roots, and wrote every element's box, `clientWidth`,
font and display to the fake HA (a temporary `POST /api/gwdbg`, through the island proxy for an island page). The
fake also logged every WebSocket message with its connection (a temporary `log_path` for `fakeha.serve`). Island pages
don't log to logcat (Vitro's GeckoView runtime has no console output), hence the HTTP route. `gw_devparity_api29`,
CI's `-skin 1620x8100`, 2026-12-02 (**verified**).

**The statistics request was the same.** The first suspect was the island's `recorder/statistics_during_period`: a
time zone, a period or the held clock. The fake's log has HA's page and the island asking for exactly the same
thing, `start_time` `2026-11-11T16:08:00.0xxZ`, `end_time` a day later, `period` `5minute`, the same entity, only the
held clock's creeping milliseconds apart (**verified**). The fake buckets on whole 5 minutes from the start, so both
got the same 288 rows. On this run HA's page drew no column and the island one, a thin line at about 13:30 (the
triage's CI run: one on HA's side, two on the island's). 288 columns across about 430 px are thin, so the first guess
was that which ones show depends on where each lands on the device grid, and that a chart a fraction of a px wider
would move them. That pointed at the donut, which was a px off for a reason of its own (below). The guess about the
columns turned out wrong: see the Result.

**The donut: `clientWidth`.** ApexCharts sizes its SVG from its box's `clientWidth`, less padding (`getDimensions`), and
a chart with no height of its own is `svgWidth / 1.2` tall (a donut; `svgWidth / 1.61` for an axis chart)
(**read**, apexcharts-card v2.2.3's bundle, `setSVGDimensions`). `clientWidth` is a whole CSS px. The probe:

| | Card | `#graph`'s box | `clientWidth` | SVG |
|---|---|---|---|---|
| HA's page, w498 | 497.8 × 450.93 | 496.47 | 496 | 496 × 411 |
| Island, w498 | 498 × 451.93 | 496.67, then 497 | 497 | 497 × 412 |
| HA's page and island, w150 | 150 | 148.67 (the 300 px header outgrows it) | 300 | the same |

HA's sections grid makes a full-width card 497.8 px (36 tracks of 6.05 px, in whole app units:
[`HaGridLayout.LayoutParams.exactWidthCss`](#history-graphs-a-canvas-a-device-pixel-wider-1306-2026-12-01)), less a
1-device-px border each side (0.67 CSS px) is 496.47, and `clientWidth` rounds that to 496. The island is 747 device px,
498 CSS px, so its box is 496.67, which rounds to 497: the chart is 1 px wider and 0.83 px taller (1.2 to 1.6 device px
once the island rounds its height), and the grid track grows to the SVG (497). Every apexcharts island at w498 is a px
or so taller for this; at w150 the card's 300 px header sets the width on both sides, which is why those round alike. The
statistics chart's x axis is the same 1 px wider, which moves each of its thin columns.

Native charts already read the cell's exact width (`HaChart.boxWidthCss`, ECharts' `clientWidth`). An island's page is
a whole number of device px, so it can't be 497.8 px wide, but the card inside it can.

**mini-graph-card: a `<card-mod>` inside `ha-card`.** The probe's trees agree element for element except one block:

| `.info` (the min/max block) | top | height | `padding-bottom` |
|---|---|---|---|
| HA's page | 113.15 | 67.2 | 0 |
| Island | 113.15 | 83.2 | 16 px |

and the island's `ha-card` has one more child, last: `<card-mod>`. mini-graph-card 0.13.0 pads every block of its card
16 px at the bottom except the last (`ha-card > div { padding: 0 16px 16px }`, `ha-card > div:last-child {
padding-bottom: 0 }`, `src/style.js` 14 to 19, **read**). The graph is shown last (`order: 10`) but rendered before
`.info`, which is the last child in HA's page. In the island, card-mod's element came after it, so `.info` kept its 16 px
and pushed the graph 16 px down.

Why card-mod put it there: card-mod is one of the run's Lovelace resources, and it adds its element to every card it
looks at, this one included, though it applies none of the case's legacy top-level `style:` (the island's computed
background stays the theme's, in a headless Chromium probe of the island page, **verified**). The host harness's islands
load no card-mod (they apply a plain `card_mod` style themselves, `cardModFallback`), which is why Chromium matched. card-mod 4.2.1 has two ways in (**read**, its bundle): its `ha-card` patch (`firstUpdated`)
applies a card's `card_mod` with `shadow` false, which puts `<card-mod>` in the ha-card's own children (appended, or
prepended for a Lit element whose `renderBefore` is null); its `hui-card` patch (`_add_card_mod`) applies it to the card
element with `shadow` true, into the card's shadow root. The `ha-card` patch returns at once when the card's host sits
in a `hui-card` (`this.parentNode.host.parentNode.localName === "hui-card"`), as every dashboard card does on HA's page:
there only the second way runs. HA's tree has `<card-mod>` last in the card's shadow root, beside `ha-card`. The
island had no `hui-card`, called the patched `firstUpdated` from its `ha-card` stand-in, and skipped its own
`hui-card`-style hook (`vitroCardModHook`) whenever that had run (#1030's order, which took the `ha-card` patch as
card-mod's usual way).

### The fixes

| Cause | Fix | Where |
|---|---|---|
| The island's card was its view's whole device px, a fraction of a px wider than HA's sections cell | The island finds its grid cell's exact width (`exactWidthCss`, as `HaChart` does) and tells its page how much narrower than the view the card is (`trim`, CSS px, under a device px); the page keeps `#mount` the viewport less the trim, and less any overflow (#1296) | `WebIslandCardView.exactTrimCss`, `trimMessage`, `ISLAND_OVERFLOW_JS` (`vitroTrimGiven`) |
| card-mod styled the island's card from inside its `ha-card` | The `ha-card` stand-in doesn't call card-mod's patch for the island's own card (`__vitroIslandCard`), as card-mod skips it for a card in a `hui-card`; `vitroCardModHook`, the `hui-card` patch's way, always styles that card once card-mod is defined. A card a custom card makes inside the island keeps the `ha-card` patch, as on HA's page | `WebIslandCardView` (the `ha-card` shim, `vitroCardModHook`) |

Both are general: the trim applies to every island in a sections cell, the card-mod change to every island card whose
page loads card-mod.

### Result

The 13 apexcharts-card and 7 mini-graph-card island cases, the 37 island cases whose card has a `card_mod` or a
`style` (the containers, Sections, layout-card and stacks around an island, in the light, dark and glass themes),
and four plain islands (`x-sections-island-plain-light`, `-dark`, `x-census-button-card-js-card-styles`,
`x-census-button-card-picture-background`; `s-bubble-card_type-media-player` and `mini-media-player` too): 61 cases,
52 of them compared at the island widths (w150 and w498), 104 cards. The other 9 send their view to HA's frontend on
both sides, as before. Drawn twice in one session of `gw_devparity_api29` (CI's `-skin 1620x8100`), first with the
base's APK (f02e12a9b), then with this change's, 2026-12-02 (**verified**):

| | Base (f02e12a9b) | This change |
|---|---|---|
| match | 93 | 98 |
| borderline | 3 | 0 |
| differ | 8 | 6 |

| Case | Base | This change |
|---|---|---|
| `x-census-apexcharts-card-donut-title` w498 | ink 20.4% | match |
| `x-census-mini-graph-card-thresholds-extrema-style` w150 | size Δ16.0 px, ink 76.9% | match |
| `x-census-mini-graph-card-thresholds-extrema-style` w498 | size Δ16.7 px, ink 93.4% | match |
| `x-census-apexcharts-card-line-title`, `-boolean-5min-delay`, `-color-threshold-header` w498 | borderline, ink 15.5 to 15.9% | match |
| `x-census-apexcharts-card-statistics-mean-column` w498 | SSIM 0.08 | SSIM 0.07 (below) |
| `x-census-apexcharts-card-statistics-mean-column` w150 | match | SSIM 0.18 (below) |
| `x-census-apexcharts-card-day-power-annotated` w150, w498; `-boolean-5min-delay`, `-color-threshold-header` w150 | SSIM 0.09, −0.04 | the same: the card that runs past its fixed grid cell, and its spill onto its neighbors (the triage's first open item) |

No other card changed: every other case matched on both sides, the card_mod islands in every container and theme
included.

**What still holds `statistics-mean-column`: a column animation that never finishes, on both sides.** With the card
the cell's width, the island matched HA's page in every box and text, and the case still differs at w498 (SSIM 0.07),
and now at w150 too (0.18, where the base had matched). A second probe read ApexCharts' own state from the card's
`_apexChart` on both pages (**verified**, 2026-12-02, at 8 s and 20 s after each page loaded):

- The data and the axis are the same: 288 statistics values, none null (594, 611, 566 W…), `minXDiff` 119,96x ms
  (the line series' first point, at the window's start, to its first 5-minute point), `minX` and `maxX` the held
  instant less a day and the instant, the creeping ms apart, `gridWidth` 427.9 px (w498) and 231.9 (w150) on both
  sides.
- Almost every column is undrawn: its path's `d` is a bare `M 0 221.47` (w498) or `M 0 75.74` (w150), with its geometry
  only in `pathFrom`. HA's page at w150 had drawn one column (index 5); the island, none; both at w498, none. Nothing
  changed between 8 s and 20 s.

ApexCharts grows each column in from `pathFrom` to its path with SVG.js (800 ms, `animateGradually` 150 ms more per
column, about 43 s for 288), timed by `performance.now()`, which the run's held clock leaves running (**read**,
apexcharts-card v2.2.3's bundle: `animatePathsGradually`, SVG.js's `Timeline` time source). It stalls on both pages,
so which handful of columns a capture shows is whatever the animation reached, and the island isn't fed anything
different: its request, data, x range and now its width are HA's page's. The run's `freeze` (HA's page, at capture) and
the island pages' 100 ms loop finish only Web Animations (`getAnimations()`), which SVG.js's aren't. Why SVG.js's
timeline stops is **not read**: the held `Date` (ApexCharts' own code, or apexcharts-card redrawing the chart), or
GeckoView's frames for these pages, are the next things to look at. Until then the case's drawing is the animation's,
not the island's.

### What it rules out

- The island's statistics request and time zone: the request is HA's page's, to the held clock's creep of a few ms
  (**verified**, the fake's WebSocket log), and so are the 288 values and the chart's x range (**verified**, the probe).
- The island's fonts, line heights and devicePixelRatio for these cards: the probe's trees match in every other box,
  dpr 1.5 on both sides (**verified**).

### How to reproduce

```sh
# The probe: the patch of this section's temporary hooks (content.js, fakeha.py, fake.mjs, fakehome.py) isn't kept; its
# idea is a walk of the card's shadow roots posting each element's getBoundingClientRect and clientWidth to the fake.
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<a port of your own>
emulator -avd <avd> -port <port> -skin 1620x8100 -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim -timezone America/Chicago &
./gradlew --no-daemon --max-workers=2 :engine-vitro:assembleDebugAndroidTest -PvitroDeviceAbi=arm64-v8a
node tools/vitro-parity/device.mjs --apk engines/engine-vitro/build/outputs/apk/androidTest/debug/engine-vitro-debug-androidTest.apk \
  --out <out> --cases-file <cases>
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' -PvitroDeviceParity=<out>
```

As before on this Mac, `device.mjs`'s framework restart was `setprop ctl.restart zygote` for the runs (a local edit to
`lib/emulator.mjs`, reverted after).

### Tests

| What | Where |
|---|---|
| An island in a 36-track section at 1.5x tells its page 0.2 px, once, and again to a page that connects later; none at 150 px | `IslandOverflowTest.aCardInASectionsCellIsTheCellsExactWidthInItsPage` |
| An island outside a grid cell trims nothing | `IslandOverflowTest.anIslandOutsideAGridCellIsItsOwnWidth` |
| The page keeps its card the viewport less the trim and any overflow, and ignores a trim of a device px or more | `island-hass.test.mjs` (through `IslandHassContractTest`) |
| card-mod's element in the card's shadow root, not its ha-card, for a Mushroom card alone and in a stack, and mini-graph-card's last block with no bottom padding under a legacy `style` | `tools/vitro-parity/test/island-cardmod.e2e.test.mjs`, `island-cases/mini-graph-card-mod-style.json` |

## An island's card past the bottom of its grid slot (batch 8, `day-power-annotated`, 2026-12-02)

### Question

Batch 8's triage left one island difference that also spoiled the cards around it:
`x-census-apexcharts-card-day-power-annotated` has `grid_options.rows: 8`, a 504 CSS px slot, and holds a 430 px chart
(`apex_config.chart.height`), its header and its legend. On HA's page the card runs past its slot: legend and fill are
drawn over the next row, under the three w150 cards there, whose rounded corners show the apexcharts fill. Vitro's
island stopped at the slot, so the legend was cut, the next row's corners showed the page, and CI's run 47030787609
failed the card at w150 and w498 and, through it, `weather-forecast`, `all-series-columns` and `boolean-5min-delay` at
w150. The island already reached past its card's end for #1296 (the section "An island's card past its edge" above),
but not below. What does it take to reach below, and does it hold for every island?

### How we got here

**HA's side, measured.** On this branch's run of CI's screen (`b139b`: the same six cases, the same slots, below), the
w498 card's fill runs 60 device px (40 CSS px) past its slot's bottom, read in the 24 px gap between the w150 cards at
x = 190 CSS px, and the w150 card's 162 device px (108 CSS px) into an empty row (**verified**, `web.png`, 2026-12-02).
CI's own Vitro screenshot stops 3 device px past the slot (its border).

**Where the cut could be.** Across, three things clipped in layers (#1296): the island view, the browser's view and the
page. Below there is a fourth difference: a slot of a fixed height measures the island exactly
(`HaGridLayout.onMeasure`, `EXACTLY`), so the island can't simply be taller without pushing the next row, which HA
doesn't do. The island has to keep the slot's height and let its page view run past its bottom, as it lets it run past
its end. A `FrameLayout` lays a child out at its own `LayoutParams` height whatever the parent's, so a page view taller
than its island is laid out from the island's top and draws past it while the island has `clipChildren` off.

The options weighed:

| Option | Verdict |
|---|---|
| Grow the island to the card's height | Pushes the next row. HA's grid doesn't: the slot is `rows` rows tall, whatever the card |
| Measure below every island (`#mount.scrollHeight − clientHeight` everywhere) | An `auto` slot (masonry, a section's `auto` rows) is the card's height already, so the only thing past it is out of flow (an absolutely placed popup, a hidden menu). Reporting those would grow surfaces for nothing. Rejected |
| Measure only a slot of a fixed height, grow the page view by it, keep the island's height | Done |

**First device run: the panel's half worked, the page's didn't draw.** With the report and the taller view in, the run
of 27 cases still drew the card cut at its slot (w498 SSIM −0.04, as on CI). A temporary log on the device (removed)
showed the whole chain doing its part: the page reported `overflowBottom` 39 at w498 and 107 at w150, the island
widened nothing and grew its page view from 756 to 815 and 917 device px, no ancestor between it and the scroller
clipped (`HaGridLayout`s with `clipChildren` and `clipToPadding` off, no layer), and the island's own clip was off.
The screenshot is `UiAutomation.takeScreenshot()`, which composites SurfaceViews, so the harness wasn't cutting it
either. That left the page.

**The page clipped it.** The island page sets `html, body { overflow: hidden }` (no scrollbars, no scrolling), which
makes `body` a box that clips at its own size. Across, `body` is the viewport's width, so widening the view widened
`body` and #1296 never saw the clip. Down, `body` is as tall as its content, `#mount`, which the grid holds at 504 px:
a viewport of 543 px still had a `body` of 504 that cut the card there. `scrollHeight` saw past it, since `#mount`
itself doesn't clip, which is why the report was right and the drawing wasn't (**read**: CSS Overflow 3, a block's
height and `overflow: hidden` on `body` when the root's own `overflow` isn't `visible`; **verified** by the next run).
In a fixed slot `html` is now the viewport's height and `body` at least that. Nothing in a fixed slot can be sized by
`body`'s height: `#mount` is a height in px.

### The fix

| What | Where | What it does |
|---|---|---|
| The page reports how far its card runs below a fixed slot | `ISLAND_OVERFLOW_JS`: `vitroOverflowBottom(mount, fixed)`; `reportSize` (`overflowBottom`, compared with the last); `vitroSlotFixed`, from the page's first slot and every `grid` message | `#mount.scrollHeight − clientHeight`, rounded up, only while the grid gives `#mount` a height. No pin: `#mount` keeps the slot's px height in a taller viewport, so the card lays out the same |
| It measures again after the card draws late | `settleCard`'s rechecks (500, 1,500 and 4,000 ms) run a size report, which reads the cover too | A chart's legend drawn after the chart rendered runs past the slot without resizing `#mount`, so the resize observer never fires |
| `body` fills the viewport in a fixed slot | `html.vitro-slot-fixed { height: 100% }`, `html.vitro-slot-fixed body { min-height: 100% }`; the class on `<html>` from the first slot, toggled by the `grid` message | `body` no longer clips the card at `#mount`'s height |
| The island's page view reaches below it | `WebIslandCardView`: `overflowBottomCss`, `overflowBottomPx`, `pageParams(…, bottomPx)`, `pageHeight`, `roomBelow`, `applyOverflow` | The view is the slot's height plus the reach, laid out from the island's top; the island keeps the slot's height, so the next row stays where it is and draws over the spill, as in HA. No further than the bottom of what the view scrolls (the `ScrollView`'s content), so it doesn't change as the view scrolls. While it reaches below or past the end, the island spills (`spillContent`); with neither, it clips again. The page isn't told: its card's height doesn't follow the view |
| A new build keeps it, and the island's height stays the slot's | `Island.overflowBottomCss`; `handOff` hands on `pageHeight`, not the view's height | A theme change's new build of the card adopts the page with its reach |

No gate was widened, and no known, open or baseline entry was added.

### Result

On this Mac's `gw_devparity_api29`, booted with CI's `-skin 1620x8100` (CSS 1080 × 5400 at 1.5), 2026-12-02,
**verified**. CI's screen first: the six cases of `b139b`, which the planner packs into the same slots as CI's run.

| Case | CI (47030787609) | First run here, before the `body` fix (27 cases, packed otherwise) | With it (`b139b`) |
|---|---|---|---|
| `x-census-apexcharts-card-day-power-annotated` w498 | SSIM −0.04, region Δ0.12 | SSIM −0.04, region Δ0.12 | match, SSIM 0.74, region Δ0.02 |
| `x-census-apexcharts-card-day-power-annotated` w150 | SSIM 0.31 | match, SSIM 0.55 | match, SSIM 0.99 |
| `weather-forecast` w150 (under the w498 card) | shape 0.09 | (other screen) | match, SSIM 0.86 |
| `x-census-apexcharts-card-all-series-columns` w150 (under it) | fails | (other screen) | match, SSIM 0.89 |
| `x-census-apexcharts-card-boolean-5min-delay` w150 (under it) | fails | (other screen) | match, SSIM 0.99 |
| `weather-forecast` w324, w498, w672; the other four cases at both widths | | | as before: `boolean-5min-delay` and `color-threshold-header` w498 borderline (ink 15.9%, as the triage found); `donut-title` w498 ink 20.4% (its 1.6 px, below) |

On that screen HA's w498 card runs 40 CSS px past its slot and Vitro's island 41.3; the w150 card 108 and 109.3
(device px read in `web.png` and `vitro.png`, the gap at x = 190 and the empty row under the w150 card).

Then every island overflow case, the other twelve apexcharts islands and the island regression set (27 cases, 58
cards: `clock-date`, `clock-weather-card`, `d-bubble-sections`, `island-cardmod-translucent-gradient`,
`weather-forecast`, the 13 `x-census-apexcharts-card-*`, `x-census-bubble-separator-name`,
`x-census-mini-graph-card-thresholds-extrema-style`, `x-grid-island-plain-dark` and the six `x-sections-island-*`),
before the `body` fix and with it, packed the same way both times:

| Case | Before | With it |
|---|---|---|
| `x-census-apexcharts-card-day-power-annotated` w498 | regression, SSIM −0.04 | match, SSIM 0.74 |
| `x-census-apexcharts-card-day-power-annotated` w150 | match, SSIM 0.55 | match, SSIM 0.99 |
| `x-census-bubble-separator-name` w498 (in the row under the w498 card on this packing) | regression, ink 100%, SSIM 0.06 | match, ink 11.1%, SSIM 0.89 |
| `clock-weather-card` w150, w498 (#1296, across) | match, SSIM 0.98, 0.72 | match, SSIM 0.99, 0.72 |
| `x-census-apexcharts-card-statistics-mean-column` w150, w498 | regression, SSIM 0.12, 0.08 | regression SSIM 0.08, borderline SSIM 0.45 (its statistics request, the triage's; not this) |
| The other 51 cards | 44 match, 3 borderline (apexcharts w498 ink 15.5 to 16%), `donut-title` w498 regression (ink 20.4%), `mini-graph-card-thresholds-extrema-style` w150 and w498 regression (its island 16 px taller), `clock-date` w150 unsettled | the same verdicts; ink within 0.2 points and SSIM within 0.02 of the first run |

Every `x-sections-island-*` case and every other island matched as before, so `body` filling the viewport in a fixed
slot changed nothing for a card that fits it. The report's stale checks (`weather-forecast` w498 and four
`x-sections-island-*` w150 entries) are the same in both runs and left for `--prune-known` on CI's run.

### What's left, and what a device would confirm

- **Two islands over each other.** A spill that reaches an island in the next row lies under that island's page, a
  second SurfaceView: which surface shows is the windows' z-order, not HA's paint order. None in the corpus.
- **The spill over a native card that draws in its own layer**, and an island near the view's bottom on a panel. The
  emulator draws both like any card; a panel's GPU hasn't run it.
- **`donut-title` w498** (ink 20.4%) is the 1 to 1.6 device px every apexcharts island at w498 is taller than HA's card,
  untouched here.
- A right-to-left page's overflow and a card sized in `vw` units, as #1296 left them.

### How to reproduce

```sh
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<a port of your own>
emulator -avd <avd> -port <port> -skin 1620x8100 -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim -timezone America/Chicago &
./gradlew --no-daemon --max-workers=2 :engine-vitro:assembleDebugAndroidTest -PvitroDeviceAbi=arm64-v8a
printf '%s\n' weather-forecast x-census-apexcharts-card-all-series-columns x-census-apexcharts-card-boolean-5min-delay \
  x-census-apexcharts-card-color-threshold-header x-census-apexcharts-card-day-power-annotated x-census-apexcharts-card-donut-title > <cases>
node tools/vitro-parity/device.mjs --apk engines/engine-vitro/build/outputs/apk/androidTest/debug/engine-vitro-debug-androidTest.apk --out <out> --cases-file <cases>
./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' -PvitroDeviceParity=<out>
```

As in the earlier runs here, `lib/emulator.mjs`'s framework restart was replaced by `setprop ctl.restart zygote` for
the runs (a local edit, reverted after).

### Tests

Run with `./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest --tests …` on this Mac, 2026-12-02
(**verified**):

| Test | Checks |
|---|---|
| `IslandOverflowTest` (6 new) | a page 73.6 px past a 504 px slot grows its view to 578 from the island's top, the island stays 504, the next row stays at 504, the island spills and the page isn't told; a new slot height keeps the reach; 0 clips again. The reach ends with what the view scrolls (40 under the last row, 120 once the content grows, the same when scrolled). Both reaches at once, and the end going alone keeps the spill. A new build keeps the reach and hands on 504, not 578. A resize that says nothing of the bottom keeps the island's height. A fixed slot's page has `vitro-slot-fixed` and its rules; an `auto` slot, a masonry card and a full-screen island don't |
| `island-hass.test.mjs` (3 new, run by `IslandHassContractTest` on a grid page it now writes too) | 73.6 px past a fixed slot reports 74 with no pin and no width; the same again reports nothing; 0 reports 0; an `auto` slot reports none, a fixed one again reports; a page outside a grid never reports below; a card that grows after it settled is measured on the rechecks (48 of 48 pass) |
| `VitroEngineTest` (2 updated) | the resize report carries `overflowBottom` and compares it |
| `IslandSpillTest` | passes unchanged |

`VitroEngineTest.aFullViewportIslandFillsTheScreen` fails on this branch's base too: the inline page holds `100vh` in
the viewport-length rewrite b0661b76a added, which the test says it mustn't. This change adds no `vh` or `vw`.

## An island composited only down to a line counts as undrawn (#1442, 2026-12-03)

**The problem.** Batch 8's run on `dd5415faf` failed shard 8 twice, on eight apexcharts island cards of one screen (`b140`, twelve islands): `x-census-apexcharts-card-line-title`, `-offset-states` and `-pie-energy` at w150 and w498, and `-power-kw-chrome` and `-radialbar-voltage-colorized` at w498. The run on `6f69e1e70` failed three others on the same screen at w150. Nothing that draws had changed between those heads: only a unit test and the two judging lists. Vitro's captures showed each card's title and the top of its chart, then pure black down to the card's bottom.

**What it was.** These islands weren't drawn wrong. Their GeckoView surfaces were composited only partway: the island page was done, and its surface had reached the screen only down to a line. The run already sets an island aside as undrawn when its whole inside is one flat fill (`DeviceParityRun`'s `flat`), but a partly composited island isn't flat, so it counted as drawn, was captured, and was judged a regression. The same screen draws all 40 of its cards matching on the local emulator (verified 2026-12-03).

**The rule.** `IslandComposite` (in `src/deviceParity`, shared by the run and the report) asks whether an island's inside ends in a band of exact opaque `#000000` reaching its bottom edge, every third px across, at least the island's 8 dp inset tall. HA never draws that black: its dark card is `#1c1c1c` and its page `#18181b`. Two places use it:
- The island wait counts such an island as not drawn and keeps waiting for it. Unlike a flat island whose page is done, it is never taken for a card that draws nothing.
- After the capture, the island goes into `undrawnIslands`, and the report calls the card unsettled ("its island never drew"). That happens unless HA's card shows the same black band, in which case the island drew what HA draws and the card is judged.

**Evidence** (verified 2026-12-03 with a Python copy of the rule over the shards' own `vitro.png` captures):
- On `dd5415faf`'s shard 8, it flags exactly the eight failing cards, plus one the flat test already caught.
- On `6f69e1e70`'s shard 8, it flags exactly that run's three failing cards, plus two already caught.
- On every other screen with islands it flags nothing: 84 of them, across all twelve shards of `152e83266` and shards 5–7 of `6f69e1e70`.

Why GeckoView leaves some surfaces partly composited on CI's busy emulator is still open (#1442).

## The calendar's scroll is a race in HA's page: the run draws Vitro at HA's outcome (#1453, 2026-12-04)

### Question

`w324/s-calendar-title-living-room` and `w150/s-calendar-title-living-room` failed some device runs and passed others
on code that couldn't change them: run 47303335908 (PR #1473), shard 2, failed both on its first attempt and passed both
on its second. [The calendar's scroll](#inter-at-15-px-and-the-calendars-scroll-1341-1308-2026-12-02) had already
found HA's page ending the titled month at 150 px in one of two places, and called it a race no rule could match. Was
this the same race at 324 px, and can the gate judge it without loosening anything else?

### How we got here

The web probe records every calendar's scrollers (`calendars[].scrollers` in each batch's `web.json`), so the two
attempts can be read side by side. Screen `b074` holds the five calendar cases at 672 and 324 px, and `b074`'s other
sections the rest (slot 8 is the titled month at 672, 9 at 324, 32 at 498, 46 at 150). HA's `scrollTop`, CSS px:

| `s-calendar-title-living-room` | Attempt 1 (failed) | Attempt 2 (passed) | The wide header's limit | The narrow header's limit |
|---|---|---|---|---|
| w150 | 31.867 | 3.167 | 3.17 | 31.87 (today's week) |
| w324 | 11.367 | 3.167 | 3.17 | 11.37 |
| w498 | 11.367 | 11.367 | none (the weeks stretch) | 11.37 |
| w672 | 11.367 | 14.733 | none (the weeks stretch) | 14.73 |

The untitled calendars were at 31.867 at 150 px and didn't scroll wider, in both attempts. The weeks were 210.33 px
at their least in both, so the rows were the same and only the scroll moved (**verified**, the artifacts' `web.json`).

So the 150 and 324 px cases are the race the earlier note described. FullCalendar scrolls to today's week each time a
row's measured height changes (`DayGridLayout.updateScrollY`), and the browser clamps that to the scroll there is
then. HA's card lays out under its wide header and turns narrow 250 ms later. If no row changes after the switch, the
grid stays at the wide window's limit (3.17); if one does, it goes to the narrow window's (11.37 at 324, today's week at
150). Vitro's `scrollFor` modeled one branch per card, the wide one at 150 and 324, so a run where HA's page took the
other failed those two.

The 672 px column showed a third place nobody had seen. 11.367 isn't the narrow window's limit there (14.73): it's
210.33 less 198.97, the window at 324 and 498 px. At 672 px the weekday names are FullCalendar's wide ones, whose row is
3.37 px taller than the narrow names' (`HEADER_BOX` 18.28 against `NARROW_HEADER_BOX` 14.91 in `CalendarCard.kt`), and
195.6 + 3.37 = 198.97. So at some point HA's grid sat under the narrow header with the narrow names, a row changed, the
scroll was clamped to that window, and the names then turned wide, which shrank the window without changing a row.
That is the same mechanism with a third window (**read** from the numbers, which agree to the hundredth; the order of
events in the page is **untested**). The case is open in `device-known.json` for its ink alone, so this outcome would
fail its shape, weight and text checks today.

Two fixes were weighed. Resetting HA's scroll before the capture (#1475, closed) broke five cases that matched because
Vitro models the scroll. Capturing the web side twice and passing if either matched would be weaker: it lets any
difference through that happens to come and go. Under the triage rule
([Parity or a browser quirk](../../engines/engine-vitro/README.md#parity-or-a-browser-quirk)) every one of FullCalendar's
outcomes is what HA draws on a wall, so the honest comparison is Vitro drawn at the outcome HA's page took on that
screen, judged by the same gates.

### The fix

- **The rule's outcomes** (`MonthScroll` in `CalendarCard.kt`): today's week clamped to each window the grid can have
  had at its rows' last change. The final window always counts; the wide header's and the narrow names' count only when
  they're larger than the final one and the weeks already overflowed them at their least height (in a window that held
  them, they stretch, and the next change moves their rows and scrolls again). Vitro still draws the one its rule always
  drew (`MonthScroll.settled`: the wide header's limit when there is one, else the final window's), so the app draws
  nothing new.
- **What the card exposes**: `CalendarCardView.monthScrollOutcomes` and `monthScrollWindow`, and a test-only
  `monthScrollHold` that draws the grid at one of its outcomes. Nothing in the app sets it.
- **The run** (`DeviceParityRun`): after the web side's capture it reads where each of HA's calendars stopped
  (`CalendarScrollPick.webScrolls`, by section, in page order). On the Vitro side, once the cards are ready and before
  the capture waits for the screen to hold still, `VitroDump.holdCalendarScrolls` pairs each Vitro calendar with HA's in
  the same section. If HA's `scrollTop` is within 0.5 px of one of Vitro's *other* outcomes (`CalendarScrollPick.pick`),
  the grid is held there. If it's at Vitro's own, or at none of them, nothing changes and the gates judge Vitro's own
  scroll as before. HA's scroll is never touched.
- **What the report says**: Vitro's dump lists each calendar's scroll, its outcomes and whether it was held
  (`calendars`), and the report notes a held one on its row ("the calendar drawn where HA's grid stopped scrolling").

The 0.5 px is the margin between Vitro's outcomes and GeckoView's: `CalendarScrollTest` has Vitro within 0.3 px of HA's
page at every width (3.46 against 3.17 at 324 px is the widest), and the nearest two outcomes of one grid are 3.4 px
apart (11.37 and 14.73 at 672).

### Result

- Host tests (`./gradlew --no-daemon --max-workers=2 :engine-vitro:testDebugUnitTest`, this Mac, 2026-12-04,
  **verified**): `MonthScrollTest` (the outcomes for the titled and untitled month at 150, 324, 498 and 672 px from the
  numbers above, a grid without today, an earlier window no larger than the last), `CalendarScrollTest` (the same
  outcomes from the card's own layout, and a held outcome drawn), `CalendarScrollPickTest` (HA at Vitro's own outcome,
  at the other one, at neither, with no reading; the web dump's scrollers by section).
  59 tests in the calendar and harness classes, none failing; the androidTest APK compiles.
- The device run (PR #1480's run 47327904776, **verified** 2026-12-04): all twelve shards draw, and shards 1 and 2
  (every calendar case) pass. Shard 2 ran four times. Vitro's outcomes on the emulator, read from its dump's
  `calendars`: 3.14 and 31.87 at 150 px, 3.14 and 11.34 at 324, 11.34 at 498, 14.71 and 11.34 at 672, each within
  0.03 px of HA's. In all four attempts HA's page took the common outcome (3.17, 3.17, 11.37 and 14.73), so no grid was
  held and every calendar case matched. The held path ran on the computer only (`CalendarScrollTest`): HA's rarer
  outcome didn't come up in these four attempts (it came up in 2 of 5 local runs at 150 px, and in one of the two
  attempts of run 47303335908).
- Not fixed: `locale-fr-clock` (#1453's other half) failed shard 9 at 324 px, as on the base.

## The French clock's date line: a marquee captured where it had been (#1453, 2026-12-04)

### Question

`w324/locale-fr-clock` failed the ink gate at random (ink 25.0%, 7.5% with text) on runs whose code couldn't change it: batch 9's run on #1450, the two baseline runs for #1417, and shard 9 of run 47327904776 (#1480's branch). The issue guessed at a clock: the web and Vitro captures landing on different minutes.

### How we got here

The clock was the obvious suspect, so it came first. Every screen's clock is held (`holdsClock` is true unless a case says `"freeze_clock": false`, and this case doesn't): HA's page reads the fake's instant through the parity extension's `holdClock`, and Vitro reads it from `VitroClock`. The failing capture agrees with that. Both sides read "10:08" and "jeudi 12 novembre 2026", and the digits' crops differ by a mean of 0.02 (of 255) per pixel. The French format isn't the problem either: 24-hour time, ":" as the separator and no seconds, the same on both sides. So it isn't a minute boundary, a 12/24-hour mix-up, seconds or a narrow space (**verified** from the run's `b021/web.json`, `vitro.json` and the strip, 2026-12-04).

The diff sits on the date line alone. The two sides' text boxes for it match exactly: x 760 CSS px (1140 device px), 255.98 CSS px (384 device px) wide. Their pixels don't. Vitro's ink centroid sits 0.43 device px right of the web's in the failing capture, against 0.06 in a passing one.

The next question was which side moves. Six runs of the same screen (`b021`, shard 9 in each) give the answer: Vitro's capture of it is the same in every run, to the pixel, and the web's moves. Each run's web capture against run 47303335908's, as `debug/web_shift.py` finds the shift (the best fit over ±1.5 device px in 0.05 steps, by text box):

| Run | w672 date | w324 date | w498 date | w150 date | Gate at w324 |
|---|---:|---:|---:|---:|---|
| 47297230976 (push) | 0 | 0 | 0 | 0 | match |
| 47312667179 (push) | 0 | 0 | 0 | 0 | match |
| 47324699729 (pull request) | 0 | 0 | 0 | 0 | (no report) |
| 47327904776 (#1480) | 0 | **−0.50** | 0 | 0 | **ink 25.0%** |
| 47334824023 (push) | 0 | **−0.80** | 0 | 0 | match (inside the 1 px shift tolerance) |

The web's w324 date line moves left by about whole multiples of 0.25 device px (the fit is to a few hundredths: each position rasterizes the glyphs anew), and nothing else on the screen moves. HA's `ha-marquee-text` (frontend 20261125.1) steps its text by `speed / 60` px a frame, and the clock card sets `speed="10"`, so a step is 1/6 CSS px, 0.25 device px at 1.5. The failing capture is two steps left of 0 and the passing one about three. That's the marquee, caught 2 and 3 frames into a leftward sweep. Meanwhile the probe read the text at 0, and three screenshots a second apart agreed (`stable: true`, nothing `moving`).

Two things have to be true for that:

1. **The marquee scrolls at 324 px at all.** Its text fits there: desktop Firefox lays it out at 255.8 CSS px in a 290.67 px box, HA's setup measures no overflow (`_maxOffset` 0), and it never moves (**verified** with `debug/firefox-marquee.mjs`, 2026-12-04). HA measures that overflow once, at setup (`firstUpdated`). It never measures again, since its `updated` watches a `text` property the element doesn't have. So a marquee set up while its card was narrower than its text keeps a measure of a px or two and scrolls a text that fits. On a slow emulator GeckoView can lay the view out narrower first. That would also explain why only 324 px does it: 498 and 672 have room to spare, and 150 overflows by 139 px whatever the moment. **Untested** on the device. The web dump now records each marquee's `measured` and `overflow` (`lib/devicepage.mjs`), so the next runs will show it.
2. **The capture shows it where it had been.** The probe's `freeze` cancels the marquee's frame and pause and puts its text back at 0 before every screenshot, and it reads the text at 0. Yet GeckoView's screenshot (`uiAutomation.takeScreenshot()`, the last composited frame) showed it 0.5 or about 0.75 device px left, three times in a row. The marquee's span is `will-change: transform`, its own layer. A layer moved by script under a device pixel, then put back by the probe, was evidently still shown where it last drew. **Read** from the captures; **untested** on the device which part of GeckoView keeps it.

The probe only stops a marquee after it has moved, so neither stopping it sooner nor waiting longer after it removes the second condition. Holding it still from the start removes both: a marquee that never moves has nothing to show but 0.

Dead end: hooking `customElements.define` to patch the class as HA defines it. HA installs the scoped custom element registry polyfill. It replaces `window.customElements` after the extension runs, and it hands the native `define` a stand-in class, not HA's (**verified** in Firefox: the hook never saw `ha-marquee-text`'s class).

### The fix

The parity extension holds every `ha-marquee-text` at 0 from the moment it connects (`holdMarquee` in `parity-extension/content.js`). It wraps `Element.prototype.attachShadow`, which Lit calls when the element connects: after the constructor gave the element its own `_animate`, before Lit's first update runs `_setupAnimation`. The polyfill's own `attachShadow` calls through to it. For a marquee, the wrapper replaces `_animate` with a function that does nothing. HA's setup still runs as HA wrote it: it measures the overflow, puts the text at 0 and cancels anything pending. Then the step it calls does nothing, so no frame or pause is ever scheduled, and a touch's end, which calls the step too, does nothing either. That's the place Vitro's `DateLine` holds and the probe's `freeze` puts it. It applies on HA's page and in Vitro's island pages alike. The gate is unchanged. In desktop Firefox all four widths' marquees now stand at 0 from the first paint, and the 150 px one still measures 139 px (**verified**, 2026-12-04). This is a capture artifact under the triage rule: on a wall the same marquee moves, and the run captures it at its start on both sides.

### What it rules out

- A minute or day boundary between the two captures, for this case: both read 10:08 on 12 November, and the digits match.
- The French time format (24-hour, separator, narrow spaces) and the date's text: they're the same characters, in the same boxes.
- Vitro: its capture is identical across runs.

### How to reproduce

```sh
gh run download 47327904776 -R GlassworksHQ/glassworks -n vitro-parity-9 -D fail9      # failing, w324 −0.50
gh run download 47303335908 -R GlassworksHQ/glassworks -n vitro-parity-9 -D pass9      # passing reference
# web against web, per text box of b021/web.json: the best shift and what's left after it (--side vitro: Vitro's)
python3 -I tools/vitro-parity/debug/web_shift.py pass9/build/vitro-parity-device/b021 fail9/build/vitro-parity-device/b021
# HA's marquees in desktop Firefox with the extension, from the first paint, then after the run's freeze
node tools/vitro-parity/debug/firefox-marquee.mjs --cases locale-fr-clock [--freeze-probe]
```

`web_shift.py` (numpy, Pillow) crops each text box of the second run's dump from both runs' captures, shifts the first run's crop across by −1.5 to 1.5 device px, and prints the shift with the least mean difference. The table above is its output, verified 2026-12-04.

### Tests

`node --test tools/vitro-parity/test/parity-extension.test.mjs` runs HA's marquee as it steps over a stub `Element`. Without the hold, a text that overflows by a px moves to −0.5 px within three steps (the control). With the hold, on HA's page and in an island's, it stays at 0 through frames, pauses and a touch's end, with nothing left pending. HA's setup still measures 139 px, and every other element's shadow root is left as it was. The hold test fails on the extension before this change.

## An island that kept its first frame: a page left inactive while on screen (2026-12-04)

### Question

`w498/x-sections-island-plain-light` failed the push run of `exp/vitro` at `0652cc9a4` (run 47380116517, shard 2,
screen `b158`: ink 96.9%, SSIM 0.00) and passed on `b8d0395f9` (run 47358357019). Nothing that draws changed between
those heads (`git diff b8d0395f9 0652cc9a4` touches line ends in `WebIslandPage` and visibility modifiers only). Vitro's
Mushroom lock island drew its green badge and its button with no icon in either; GeckoView's page drew both. It's the
same case batch 6 left "not explained" above, which is why the island report gained its `icons` list.

### How we got here

The hypotheses going in were all on the page's side: (a) the probe's `iconsPending` counts only `ha-icon`s with an
icon set, so an `ha-state-icon` not resolved yet (`__vitroStateIcons`) would look done; (b) the shim's icon fetch
swallows a failure and never retries, and later elements with the same name skip it; (c) the card's first snapshot
leaves the icon empty until another push.

The failing shard's `b158/islands.json`, the last report of each of the screen's eight island pages, rules all three out
(**verified** 2026-12-04, read from the artifact `vitro-parity-2`). Every page, the failing one included (only one of the
eight islands drew no icons), reports both icons with their path, 24 and 21 px, `display: inline-flex`, visible,
opacity 1, filled `rgb(76, 175, 80)` and `rgb(20, 20, 20)`, `settled`, `iconsPending` 0. The island server answered
`GET /__vitro/icon/lock` and `lock-open` with 200, and the wait logged `8 of 8 drawn, 8 of 8 pages done after 6921 ms:
in and still; all drawn at 1495 ms, all pages done at 1495 ms`. So the page had its icons from 1.5 s on, and the screen
never showed them: the page's paints stopped reaching the screen after its card's first frame.

What stops an island page from painting, read from GeckoView 159 (`geckoview-x86_64-159.0.20261102144711.aar`'s
`classes.jar` with `javap`, and `geckoview-omni`'s `omni.ja`) (**read**):

- `GeckoSession.setActive(b)` sends `GeckoView:SetActive`, with no check of the value it had. `GeckoViewContent.sys.mjs`
  sets `browser.docShellIsActive = b`. In `browser-custom-element.mjs`, that setter returns at once when the browser
  has no `browsingContext`, and sets `remoteTab.renderLayers` only when `frameLoader.remoteTab` exists.
- `geckoview.js` calls `browser.preserveLayers(true)`: an inactive browser's last frame stays on screen.
- Two writers set a session active. `GeckoView$Display.onSurfaceChanged` calls `setActive(true)` on the first surface
  after none (`mValid` false), and `onSurfaceDestroyed` calls `setActive(false)`. Vitro's `WebIslandCardView.setShown`
  calls `Page.setActive`, but only when its own `pageActive` changes, and `pageActive` starts true.
- `GeckoEngine`'s `GeckoPage.start()` opens every session with `setActive(false)`, and its surface makes it active.
  For an island, that request reaches Gecko while the page is still loading its loopback address, and that load can
  move the page to another content process (the run's logcat starts a `sandboxed_tab` process during `b158`).

So an island page can be left inactive while it's on screen: the surface's request dropped while the page loaded, and
Vitro never repeats it, since its `pageActive` already says true. The page then runs its script (its reports kept
coming) and keeps its DOM up to date, but paints nothing after the frame it had, here its card before the icons'
fetches came back. Which exact path left this page inactive is **untested**: there's no record of the page's
`visibilityState` in that run. The partly composited islands of #1442, drawn down to a line and black below after
their island grew, fit the same cause, a page that stopped painting before its new size, and are **untested** too.

### The fix

- **Engine** (`WebIslandCardView.showPageAgain`). The island card asks its page to be active again when the card shows
  it (`pageActive`) and it's on screen (`isShown`). It asks once when the page's bridge connects (the document runs, so
  the load is over), and whenever the page says it is hidden (`island-bridge.js`, `vitroReportVisibility`, on
  `visibilitychange` and when the bridge opens). It retries every 500 ms while the page stays hidden, 5 times at most,
  and logs a warning each time. A page that a hidden view or card paused stays paused. Asking an active page changes
  nothing (`renderLayers` set to the value it has).
- **Probe.** The island report says whether the page is hidden (`hidden`, `parity-extension/content.js`), and
  `DeviceParityRun.islandDone` doesn't count a hidden page as done. `VitroDump` names only islands on screen in a slot's
  `islandIds`, so the run never waits on a page that a condition hides on purpose.

What it doesn't cover: a page whose browsing context is active but whose remote tab has `renderLayers` false reads as
visible to its own document. The ask when the bridge connects covers that case at load. A later one would show up in
`islands.json` as a page that's done, not hidden, with its icons' paths, as this one did.

### Tests

- `IslandSessionsTest`: a page hidden while its island is on screen is asked to show at once, then 5 times in all while
  it stays hidden, and no more once it says it's visible or the card hands it off. A page that's off screen, or paused
  by its view, isn't asked. A page is asked once its document runs, unless its view paused it.
- `island-hass.test.mjs` (`IslandHassContractTest`): a page says `visibility: hidden` when its bridge opens hidden, and
  on each change; a visible page says nothing when its bridge opens.

### How to reproduce

The race needs the emulator under load and wasn't reproduced. On CI, the device parity job's island log line and the
screen's `islands.json` now say whether an island page was hidden (`hidden true` in the "waiting on" part of the log
line). Logcat has `VitroIsland: Island …: its page stayed hidden on screen after it was asked to show; asked again`
(a warning) when a page was still hidden half a second after Vitro asked it to show: the dropped request this section
is about. The first ask is only a debug line, `…: its page was hidden while on screen; asked to show again`, because a
card moved between masonry columns hides its page for a moment too (its surface goes and comes back) and needs nothing.

## Islands not drawn at the capture: couldn't be compared, after a second draw (#1442, 2026-12-04)

### Question

The section above on islands composited only down to a line (#1442, 2026-12-03) stopped such islands from being judged
as regressions: they went into `undrawnIslands`, and the report called their cards unsettled. That still mixed two
different things under one word. An island whose page is done and draws nothing (a Mushroom card with an empty entity, a
Bubble Card's empty pill) shows its page's own background, and that is its look. An island that wasn't drawn at the
capture (black below a line, a page that never finished within the 40 s wait, or one that drew and then lost its
surface) says nothing about how Vitro draws the card. Its card is like a side that never became ready or a capture that
stayed blank: those are drawn once more and then reported as couldn't be compared. #1442 asked for the same: not
judged, and retried.

### How we got here

- **What the run knows per island.** `waitForIslands` already decides, per island, whether it is in. An island is in
  when it shows more than a flat fill and isn't partly composited, or when its page has been done for 5 s
  (`ISLAND_EMPTY_MS`) while it stays one flat fill: a card that draws nothing. The log's `N of M drawn` counts the first
  kind only. So the wait is where "draws nothing" and "wasn't drawn" part, and the capture's `undrawnIslands` lost that
  (**read**, `DeviceParityRun.kt`).
- **Why not make every undrawn island an error.** The earlier sections show 2 unsettled island cards in every run, the
  pages that draw nothing ("Islands captured before their icons", Result). As errors, they would fail every run. So
  only the islands the wait can't account for count.
- **Why a page that drew once never counts as drawing nothing.** The first version of this change took every page done
  for 5 s as one that draws nothing. An in-house review caught that this includes #1486's failure: an island that drew,
  then lost its surface while its page stayed done. Such a card would have stayed unsettled, never redrawn. A page
  draws nothing only when its island never drew in any pass, was one flat fill (not partly composited) on the wait's last
  pass, and had been done for 5 s by that pass.
- **Why a partly composited island is always missed.** HA never draws opaque `#000000` (`IslandComposite`), so a band
  of it to the island's bottom is a surface not composited, whatever its page reports. In the issue's log
  (`10 of 12 drawn, 12 of 12 pages done … in and still`) the two undrawn apexcharts islands had pages that said done.
- **Where the run already retries.** `device.mjs` draws a blank screen once more before its result is kept. A screen
  with a missed island now gets the same one redraw (at most one a screen, for either reason). It comes after the
  overflow, unframed and frontend splits, since those make new screens anyway. On CI about 17 screens a full run had
  undrawn islands (the issue's count, 12 shards), so the redraws cost about a minute and a half a shard.

### The change

- **Run** (`DeviceParityRun`, `IslandPasses`). The island wait's bookkeeping, pass by pass, is `IslandPasses` (in
  `src/deviceParity`): when each page was first done and when its island first drew. At its end the wait hands over
  what it knew (`IslandMiss.WaitFacts`): the pages that draw nothing, by the rule above, the pages done, the pages ever
  drawn, and whether any page reported. After the capture, the undrawn island slots skip a slot whose islands a
  condition all hides (`islandsShown` 0, as the wait does since #1486). Of those, `IslandMiss.missed` keeps the ones that
  were missed: partly composited, or flat without a page that draws nothing (a slot with no island page included). The
  result carries `missedIslands`, `missedWhy` (`IslandMiss.why`, one reason each), and the wait's `islands` count.
  Logcat gets a warning naming the slots and their reasons.
- **Driver** (`device.mjs`, `lib/redraw.mjs`). `vitroStep` decides what happens to Vitro's result, in this order: a
  blank capture is drawn once more; an overflow, an unframed screen or a hand-over to HA's frontend is split; a missed
  island draws the screen once more; else the result is kept. `batch.json` records `redrawn` (`blank` or `islands`).
- **Report** (`DeviceParityReportTest`, `IslandMiss.outcome`). A card with a missed island is an error, for example
  "couldn't be compared: an island of it wasn't drawn at the capture (one flat fill, its page not done); the screen's
  islands: 10 of 12 drawn when the 40 s wait ended, out of time, on the screen's second draw too". Its side-by-side
  image is kept. Like every error, it fails the run, and it leaves its `device-known.json` entry as it was. A card whose
  undrawn island shows what HA's card shows (the same flat fill, or the same black band) is judged, as before. One whose
  island draws nothing where HA's card shows more stays unsettled, now with the reason "its island drew nothing where
  HA's card shows more".

### An emulator miss or a Vitro bug

The capture can't tell why an island wasn't drawn, so the wording says what was seen, not who's to blame. `missedWhy`
narrows it:

| Reason | Most likely |
|---|---|
| Composited only down to a line, black below it | GeckoView on a busy emulator: the page was done |
| One flat fill after it had drawn | The page lost its surface after drawing (#1486's inactive page) |
| One flat fill, its page not done | A page that never finished: the emulator's load, or a Vitro island bug |
| One flat fill, with no island page | A slot whose island server never served it |
| One flat fill, and no island page reported anything | The parity extension can't reach the run's control server: every island on the screen fails this way |

An emulator miss comes and goes: it seldom survives the second draw, and the same card draws on other runs and shards.
A Vitro bug repeats. The card is missed on both draws, run after run, with the same reason, and the screen's
`islands.json` holds its page's last report (`card false`, `settled false`, an icon still pending). `device-known.json`
can't hold such a card, since couldn't-compare is an error and not a check. It fails the run until the island's bug is
fixed, as a card whose side never becomes ready does. That's on purpose: an island page that never finishes is a real
Vitro bug, and hiding it as unsettled would let it go unjudged for good. The last row is a broken harness, not a card,
and failing the whole run is what it should do.

### Tests

- `IslandMissTest` drives a screen of six island cards through the wait's own bookkeeping (`IslandPasses`, a pass
  every 500 ms) and the report's own pixel test (`drewLikeHa`, real pixels). One drew. One is partly composited though
  its page is done. One draws nothing. One never finished but shows HA's same flat fill. One drew and then went flat
  while its page stayed done. One has no island page. Only the one that draws nothing counts as such, and only from
  the pass where its page has been done 5 s. The partly composited one, the one that lost its surface and the one with
  no page couldn't be compared. The one that draws nothing stays unsettled, and the drawn one and the one like HA's are
  judged. A black band on both sides is judged too, and a missed slot outweighs a card's other slots. The error gives each
  island's reason and counts a second draw for any reason.
- `test/redraw.test.mjs`: `redrawReason` redraws a screen once at most, blank first, and not when it never became
  ready. `vitroStep` keeps device.mjs's order: blank before everything, the splits before an island redraw, an island
  redraw once the unframed splits are spent or a lone card can't be split.

### What's left

Whether the redraw draws every island on CI is **untested** until the next device run. A card still missed after it
fails the run, which is what #1442 asked for: a capture that isn't the card's look is reported, never judged. Why
GeckoView leaves some surfaces uncomposited under CI's load is still open. The section above names one possible path, a
page left inactive while on screen (**untested**).

## A screen of twelve chart islands: its island surface, not its island count (2026-12-05)

### Question

Since #1489, a card whose island wasn't drawn at the capture is drawn once more and then fails the run as "couldn't be
compared". Shard 8 kept failing on one screen, `b140`: six `x-census-apexcharts-card-*` cases at 150 and 498 px, twelve
islands. The push run of `exp/vitro` at `510ec30ea` (run 47477087687) lost 8 of its cards: "1 of 12 drawn when the 57 s
wait ended, out of time, on the screen's second draw too". PR #1491's first run lost 11 ("0 of 12 drawn"), and a plain
rerun passed. A screen that fails this often makes the whole job unreliable. Was it GeckoView not compositing under
load, Vitro's island budget, island pages queued behind each other, or the harness packing too much onto one screen?

### How we got here

**It never drew in time, even on green runs** (**verified** 2026-12-05, each shard's logcat and `vitro.json`, read
with `debug/island_waits.py`). The island wait's line for `b140` on 15 runs of `exp/vitro` (2026-12-03 to 12-05, from
`b8d1656da` to `510ec30ea`, plus this branch's first run) was "out of time" every time, 17 draws in all: 0 to 9 of 12
islands drawn after 55 to 61 s, every page done (from 17 s to 61 s in). The runs that passed did so because the capture
that follows the wait, half a minute later, happened to find the islands drawn. The screen beside it in shard 7, `b139`
(then `b139b` after an overflow split), holds five apexcharts cases, ten islands, and drew all of them on every one of
its draws, in 5.4 to 35.6 s. So this was never a regression that came and went. The screen sat on a cliff, and #1489
only made falling off it fail the run.

**What it isn't** (each **read** from the artifacts, unless marked):

- *A held clock stopping apexcharts' animations.* The island pages' `Date` stops 999 ms past the screen's instant
  (`island-held-clock.js`), and an animation timed by `Date` would never end. apexcharts-card 2.2.3 bundles svg.js 3,
  whose timeline reads `(window.performance || window.Date).now()` (`apexcharts-card.js`, `const pn = {… timer: () =>
  ei.window.performance || ei.window.Date …}`), and the run never holds `performance.now()`.
- *Pages re-rendering on state pushes.* `b140` follows every entity (its native auto-entities case does), and
  apexcharts-card fetches its history again whenever one of its entities' state objects changes. The island server
  answered 16 `/api/` requests on each draw of `b140` and 16 on `b139b`: one fetch per series, none repeated.
- *Vitro's island budget or a queue.* `IslandBudget.LARGE` is 12, so the view stays native. All twelve pages start
  at once, and every page reported done, while seven or more islands still showed black below a line.
- *Memory* (**verified**, this branch's diagnostic run 47486397404). Across all 196 Vitro draws of all twelve shards,
  swap stayed at 13 MB at most, at least 938 MB stayed available, and memory stalls stayed at 0.2% or less. `b140` itself: 1,068 MB available at worst,
  memory stalled 0.1% of the time.
- *CPU alone* (**verified**, the same run). `b140`'s CPU stall share (some task waiting on the CPU) was 51%, which is
  ordinary on this emulator: 14% to 66% on the screens with islands, and up to 75% on screens with none.
- *Vitro's surface recovery* (`SurfaceRecovery`, #1318). It fires on `b140` in most runs, after HWUI's `dequeueBuffer`
  times out ("The window drew nothing for 3 traversals in a row"), but run 47423945735 lost `b140` with no such event.
  It's another sign of the same starved compositor, not the cause.

**What sets `b140` apart: how much island it shows** (**verified**, `vitro.json` slots of run 47486397404, island width
× height in device px):

| Screen | Islands | Island surface | Wait |
|---|---|---|---|
| `b140`, 6 apexcharts cases | 12 | 3.21 Mpx | out of time, 5 of 12 drawn after 56.5 s |
| `b139b`, 5 apexcharts cases | 10 | 2.73 Mpx | 11.0 s (5.4 to 35.6 s over 15 runs) |
| `b151`, mini-media-player, mini-graph-card | 12 | 1.26 Mpx | 12.2 s |
| `b102`, Mushroom number | 12 | 1.14 Mpx | 21.1 s |
| Every other island screen | up to 12 | 1.05 Mpx or less | 1 to 25 s |

CI's emulator draws with `-gpu swangle_indirect`: every GeckoView surface, every frame of the 1620 × 8100 window and
every screenshot is drawn in software on the runner's CPU. The island wait's own screenshots show what that costs
(the log line's new `passes` part): on `b140` its 15 screenshots took 27.0 s of the 56.5 s, the longest 2.4 s, against
5.2 s of 11.0 s on `b139b` and 0.2 to 1.4 s each on small-island screens. Gecko ran every screen's pages in at most 3
content processes (`tabsMax` 3 throughout), so twelve chart pages share three main threads too.

Island count was the only island limit the harness had (`MAX_ISLANDS`, 12, Vitro's own budget so a screen stays native),
and twelve small Mushroom islands cost a fraction of what twelve 545 px tall charts do. With the island pages all done
at 20 s on the diagnostic run, seven of `b140`'s islands were still not composited 36 s later.

Confidence: the outcomes, sizes, memory and stall numbers are **verified** from the artifacts named. That the island
surface is what the emulator's software compositing pays for is **inferred**: the only two screens past 2 Mpx are the
two apexcharts screens, so surface and "apexcharts pages" are confounded in this corpus, and the run can't tell them
apart. The fix below covers both: it caps the surface, and with it the number of chart pages a screen holds.

**Where "the line" is** (**verified**, `vitro.png` of runs 47477087687 and 47461621738, read with
`debug/island_black_line.py`). In every island composited only down to a line, the black starts exactly 240 device px
(160 CSS px) below the island's top: slots 18, 20 and 30 to 34 of `b140`, at y 3841, 4553 and 6664, each its slot's top
plus 240. Slot 17 is black from its inset down. 160 CSS px is the island's first height, before its card reported its
own size, and every one of these slots was laid out at its card's full height.

What follows from that is **inferred**, not seen: that GeckoView's surface was resized to the slot, and that Gecko never
handed SurfaceFlinger a frame at the new size within the wait. Logcat has no GeckoView surface lines to show it. It fits
everything the run saw: the pages were all done, nothing on the page side was waiting, and one GPU process renders every
island page's frames in software WebRender on this emulator, so the more island surface (and the more chart pages) a
screen holds, the longer each resized frame would wait.

**Telling this from #1514's hand-off race.** Both end with an island that isn't drawn at the capture, but they look
different in the artifacts:

| | Too much island for the emulator (this note) | A card error lost in a page hand-off (#1514) |
|---|---|---|
| The island wait's line | "out of time", every page done, few islands drawn | can end "in and still": the page reported nothing more to wait on |
| The slot | laid out at the card's full height | stays at the default 160 CSS px (240 device px) |
| The capture | black from 240 px under the slot's top to its bottom | one flat fill, the island's page background |
| Across draws | the same screen, every run, whichever cards miss | the same card, the one whose error went unheard |

`debug/island_black_line.py` prints each island slot's height and where its black starts.

### The fix

`lib/batches.mjs` packs a screen by its island surface as well as its island count. `islandArea` is a case's planned
card height times each width it's drawn at (for a case Vitro draws in islands; 0 for a native one), and `planBatches`
keeps each screen's sum under `MAX_ISLAND_AREA`, 600,000 CSS px² (`--max-island-area` on `device.mjs`). The planned
heights run about a third over what the device draws (they're the estimates the screen heights use: `b140` planned 4.41
million device px and drew 3.21), so 600,000 planned is about a million device px drawn.

The first try was 1.2 million (about 2 million drawn, under `b139b`'s 2.73). This pull request's first run (47493934651,
2026-12-05) split the two apexcharts screens into four, and none missed an island, but the margin was thin
(**verified**):

| Screen | apexcharts cases | Island surface | Wait |
|---|---|---|---|
| `b149a` | 2 | 1.91 Mpx | 9.3 s |
| `b148a` | 3 | 2.03 Mpx | 32.9 s |
| `b139` | 4 | 1.88 Mpx | out of time at 55.6 s: pages done at 9 s, all drawn at 55 s |

So surface alone doesn't predict the time; the number of chart pages counts too, and the two can't be told apart on
this corpus. 600,000 stays inside the range where the island screens of the diagnostic run (47486397404) drew within
25 s (1.26 Mpx drawn and less), and holds at most two apexcharts cases (four islands) a screen. That range rests on that
one run for every screen but `b139` and `b140`, whose 15 runs are above. On the corpus as it stands (dry plan,
2026-12-05, `plan-screens.mjs`) that's 170 screens where there were 162: the apexcharts screens, plus the heaviest
twelve-island Mushroom screens split in two. That's about half a minute more per shard.

A new packing moves more than the screens it splits. First fit places every later case differently, so 442 of the 1,892
cases get new screen-mates and 160 draw in another shard (**verified**, both plans compared case by case, 2026-12-05).
A case whose card depends on its screen-mates' entities can then draw differently, as the next section shows.

It doesn't raise a timeout, add a known check or change what counts as drawn. Every island still has to be drawn at
the capture, and a card whose island isn't is still drawn once more and then fails the run. The size alone isn't what
sets the emulator apart: the S1's whole screen (1440 × 720, about a million px) is the new limit, and a 2560 × 1600 tablet
could show about 3 Mpx of chart islands at once. What's different is how it's drawn. The canvas puts every card of a
1620 × 8100 px view on screen at once and composites it in software, where a panel composites with its GPU and stops
drawing islands scrolled off screen. Whether a tablet composites 3 Mpx of chart islands in time is **untested**, and
nothing here says Vitro's budget of 12 is wrong there.

The run also keeps the diagnosis that found this. `lib/load.mjs` reads the emulator's `/proc` every 2 s while Vitro draws
a screen (memory, swap, the kernel's pressure stall totals, and the GeckoView content processes with their resident
size, read-only as the run's root adbd). `batch.json` keeps it as `load`, one per draw, and `device.mjs` prints it in
the job's log (its own output, not logcat) as `b140 vitro load over 84 s: stalled on CPU 51%, …`. The island wait's
logcat line and `vitro.json`'s `islands` add how many passes the wait took and what its screenshots cost.

### What a new packing shows: a glob case's card depends on its neighbors

Any change to the packing moves cases onto new screens, and one case's card depends on who it shares a screen with.
`x-census-auto-entities-glob-titled` lists every `sensor.*` the screen's merged fixture holds. On the first run's packing
it shared `b148a` with `x-census-apexcharts-card-minimal-stacked-areas`, so its card also listed that case's "House
Download Speed 275.5 Mbit/s" and "House Upload Speed 27.6 Mbit/s". At 150 px, HA wraps the state over two lines
("27.6 Mbit/" and "s"), and Vitro keeps it on one line and cuts it: a regression at `w150` only (ink 75.3%; 324 to
672 px match). That's a real difference in how Vitro draws an entity row's state at a narrow width, which no case had
reached before (**verified**, run 47493934651 shard 4's strip). It isn't this change's to fix or to list as known:
it's #1536. The final packing puts the case beside short power states only, which fit, so push runs won't show it until
a case or a packing brings a long state onto its screen again.

### Tests

- `batches.test.mjs`: six chart cases (twelve island pages, within `MAX_ISLANDS`) planned 360 px tall split two a
  screen by their surface, where six short ones share a screen; a native case adds no surface; a whole view counts at the
  canvas's width; a case past the budget alone still gets its screen, and native cases still join it.
- `batches.test.mjs` also refuses a limit that isn't a number above 0 (`--max-island-area abc` would have planned with
  NaN, which no limit ever compares past), as `device.mjs` refuses it on its command line.
- `load.test.mjs`: a sample's memory, swap, pressure totals and content processes; a kernel without PSI reads null;
  a screen's stall shares come from the first and last totals, and a total that went down (the emulator restarted)
  gives no share; the sampler skips a failed read and samples once more when it stops.
- The pull request's own device run: the whole corpus in 12 shards, with the chart screens split.

### How to reproduce

```sh
# The plan, no device: each screen's shard, island pages and planned island surface, heaviest first
node tools/vitro-parity/plan-screens.mjs --top 15
node tools/vitro-parity/plan-screens.mjs --cases 'x-census-apexcharts-*'          # where the chart cases land
node tools/vitro-parity/plan-screens.mjs --max-island-area 1200000                # the first try's plan
# A run's screens with islands: the wait, the surface drawn, what was missed, the load (vitro.json, batch.json's load)
gh run download <run> --repo GlassworksHQ/glassworks -n vitro-parity-8 -D /tmp/run/s8
python3 -I tools/vitro-parity/debug/island_waits.py /tmp/run/s*
# One screen's island slots: their height and where pure black starts under each slot's top
python3 -I tools/vitro-parity/debug/island_black_line.py /tmp/run/s8/build/vitro-parity-device/b140
# The island wait's lines (logcat), and the load lines (the job's own log: device.mjs prints them)
grep 'islands: ' /tmp/run/s8/build/vitro-parity-device/logcat-*.txt
gh run view <run> --repo GlassworksHQ/glassworks --log | grep 'vitro load over'
```

## w150 mini-media-player islands that never went still (2026-12-09)

### Question

After #1730 (the island re-wait) and #1726 (the island report), `w150/s-mini-media-player-*` cards still failed on
several PRs: `background-empty` and `collapse-true` (shard 6, run 48225899747), `sound_mode-full` and
`speaker_group-expanded-false` (shard 8, run 48226792651), `collapse-false` (shard 6, run 48227557534). Was it the card's
own layout (#1721's first guess: its narrow `break` layout, the strip, fonts), the screen's load, or the island?

### How we got here

**The island report showed a page laid out at 150 px** (**verified**, `islands.json` of the three runs). Every
failing 150 px island reported what the passing ones beside it did: `w` 150, info 12.7 px, the strip's one 48 px
button, power at x 85, `break` true, card height 233, Roboto in, nothing pending, the same held clock. The one
exception, `sound_mode-full` on run 2, reported `w` 165.3: the card at the page view's whole width.

**The captures showed the card at another width** (**verified**, the report's crops). Run 1: the island's card about
133 CSS px wide in its 150 px slot, no title, the power button further left. Run 3: about 165 px, the wide layout
("Eve ning Tide -" wrapping). Three widths, 150 minus, at and plus about 15 px: the volume slider's run past the card.

**Two runs starved, one didn't** (**verified**, `vitro.json` and the logcat). On runs 1 and 2 the shard's
mini-media-player island screen (`b138`, ten islands; `b140`, twelve) ended its island wait "out of time" (0 of 10
pages done after 53.9 s; 2 of 12 after 59.8 s), with 13 and 9 HWUI dequeue timeouts and as many lost window surfaces.
On run 3 the same `b138` had none: every island drawn and done in 18.5 s, then "in, still changing after 5000 ms". The
islands never went still.

**Why they don't** (**read**, `island-bridge.js` `wireResize`, `island-overflow.js`, `WebIslandCardView.applyOverflow`).
A card that runs past its island's end (#1296) is pinned at its width while the page reports the overflow; the panel
widens the page's view by that much and answers at once, and the page sets the card to `calc(100% - end)`. The answer
goes over the bridge, the view's new width through Android's layout and GeckoView's resize: when the answer landed
first, the card took the old viewport less the new reach (135 px), or, as the overflow went, the old wider viewport
whole (165). mini-media-player switches its layout with its width (its ResizeObserver), its
overflow changes with the layout, the page reports it, and the loop goes round. HA's page has no second channel.

### Answer

Proposed, not yet shown on a device: the overflow answer names the view's width it's for (`view`, CSS px), and the
page keeps its card's pinned width until its viewport has it (a `resize` event, within a CSS px), or a second has
passed. Tests: `island-overflow-answer.test.mjs` (the page's functions, and the bridge's `overflow` message) and
`IslandOverflowTest` (the answer's `view`). The first CI run of it (48236101809) had the `view` dropped by the bridge,
so it showed nothing about the fix; #1760's reruns decide.

Provisional, alongside: `MAX_ISLAND_AREA` 600,000 to 450,000, which splits both screens (six more over the corpus).
The flipping islands repaint continuously, which may be most of what starved runs 1 and 2; raise the cap again if the
screens settle at 600,000 with the fix.

## The island width loop on a loaded panel: the card takes the island's width (#1721, 2026-12-09)

### Question

After #1760, w150 mini-media-player islands still failed now and then on CI, three times on 2026-12-09
(`background-false`, `info-scroll`, `collapse-true`), each passing on its rerun. #1822's diagnostics showed the page
reporting HA's layout while the capture showed the card laid out at its page view's whole 165 px. Why, and is it only
CI?

### How we got here

**The capture is a real relayout at the view's width** (**verified**, the failing first attempts' artifacts,
16353382959 and 16340995602, from the issue's forensics). The card's left edge is exact, it fills the island and its
reach (225 + 23 device px), and its info column rewraps: not an offset, not a stretched frame.

**Two paths answer `end 0` while the viewport is still the wider view** (**read**, `island-overflow.js`,
`WebIslandCardView.applyOverflow`, `IslandGeometry.roomPastEnd`):

- #1760's wait for the viewport gave up after a second (`vitroMountWait`) and applied the answer to whatever viewport
  the page had. On a loaded panel the view's new width takes longer than that to reach the page.
- `applyOverflow` runs on every global layout. While the island was out of its window or had no width,
  `roomPastEnd()` read 0, so the view shrank to the island and the page heard `end 0` with no width to wait for.

Either way the card took `100%` of a 165 px viewport. At 165 px mini-media-player's slider fits, so the page reported
no overflow, the panel shrank the view, the card came back to 150, the slider ran 15 px past again, and so on. That's
the screens' "in, still changing after 5000 ms".

**A loop in a test** (**verified**, `island-width-loop.test.mjs`). The page's own `island-overflow.js` and bridge, a
page that reports its overflow as `wireResize` does, a panel that widens the view as `applyOverflow` does, and a card
whose overflow follows its width (30 px past a card of 140 px or less, 15 px past one under 160, none at 160 and over).
On main, with the viewport 1.5 s or 3 s late, the card's widths cycle 150, 135, 150, 165, … for the whole 20 s; with
it 0 or 0.3 s late it settles. `IslandOverflowTest`'s three zero-width and out-of-window tests fail on main with the
stray `{"type":"overflow","end":0}`.

**Dead end: waiting for the viewport.** #1760 kept the card pinned until the viewport matched the answer's `view`, with a
1 s fallback so a view that never came didn't hold the card for good. Any timeout puts the viewport back in charge of
the card's width, and a loaded panel is exactly when the viewport is late.

### Answer

The card's width doesn't come from the viewport any more:

- The overflow answer carries `card`, the island's inside width in CSS px (`WebIslandBridge.overflowMessage`), and the
  page sets `#mount` to it in px, less a sections cell's trim (`vitroMountWidth`). `vitroMountView`, the page's
  `resize` listener and the 1 s fallback are gone. An answer without `card` (a full-screen island's, or one sent before
  the island was laid out) still sizes the card from the viewport, as before.
- `applyOverflow` returns early while the island isn't attached or has no width. A pin it owes is answered on the
  island's next layout (`answerOwed`).
- Once told a width, a page is kept told (`cardToldPx`): `layoutWatch` sends the island's new width when it changes,
  a page that connects again hears it first, and a new build of the card that adopts the page carries it
  (`Island.cardPx`).
- Harness: a screen whose island wait ended still changing or out of time is drawn once more (`redraw.mjs`,
  `unsettled`), and the parity extension counts each island's mount width changes, which a failing island card's line
  shows ("its width changed N times").

### Proof

- **Host, red on main and green with the fix** (**verified**, WSL Ubuntu 24.04, 2026-12-09):
  - `island-width-loop.test.mjs` fails 2 of its 4 cases on main (the viewport 1.5 s and 3 s late) and passes 4 of 4 with the fix.
  - `IslandOverflowTest`'s zero-width, out-of-window and owed-answer tests fail on main, each on the stray `end 0`.
  - The hand-off test (`anAnswerOwedWhenThePageIsHandedOnIsSentByTheNextBuild`) fails without `Island.answerOwed`, 1 of 29.
  - At `16d359aeb`, the `*Island*`, `*WebIsland*` and `*Ratchet*` tests pass: 347 tests in 48 classes, 0 failed.
  - At `caef5939b`, host parity for all 268 `islands: true` cases with `GW_VITRO_ISLAND_E2E=1` is 268 of 268 match.
- **Mutants** (**verified**): 5 of 5 JS mutants and 6 of 6 Kotlin mutants killed. They covered: the card ignores `card`; the bridge passes `view`; no unsettled redraw; `device.mjs` ignores it; no width count; no attached-or-width guard; no `card` in the message; `layoutWatch` forgets a told width; a hand-over drops it; no owed answer; the failure line drops the count.
- **Device, under load** (**verified**, 2026-12-09, METIS slot A, the API 29 `gw_devparity_api29` AVD, the APK built from `caef5939b`):
  - **Setup.** Two busy shell loops ran inside the emulator only while the run's own `device.sh` held the slot. The run's island reports confirm the fix's page script: w150 mounts at `150px`, with width counts.
  - **Cases.** Each run drew 10 cases, at the 150 and 498 px island widths, on 4 screens: `s-mini-media-player-background-false`, `-info-scroll`, `-collapse-true`, `-sound_mode-full`, `-sound_mode-icon`, `-sound_mode-default`, `-speaker_group-entities`, `-adaptive_color-true`, `-adaptive_color-false`, `-artwork-material`.
  - **Results.** 15 runs (`run1`, `run3` to `run16` in the lane's local `dev/` output, each with `report.json`, `islands.json` and `batch.json` per screen):
    - 300 of 300 cards match, with no redraws.
    - 60 of 60 island waits ended "in and still", in 3.1–5.5 s.
    - The share of time tasks stalled on the CPU during the draws was 8–60% (`batch.json`'s `load`).
    - All 150 w150 islands report **0 mount width changes**. Each 498 px island changes once, taking its sections trim (`calc(100% - 0.2px)`).
  - **Excluded.** `run2` is left out: another lane had installed its own APK on the slot between runs, so its pages ran main's script (`calc(100% - 15.33px)`, no width count). It matched 20 of 20 anyway.
  - **Lighter load than CI.** The CI runner that failed waited 22.9 s on one of these screens. This load is lighter than that, so it doesn't stand in for that runner. The loop is reproduced and killed on the host whatever the load.
- **Untested on the device:** `16d359aeb`'s hand-off carry. It changes only the case where a page is handed on while its pin is owed, and the host test covers that.

### How to reproduce

```sh
node --test tools/vitro-parity/test/island-width-loop.test.mjs            # fails on main at 1500 and 3000 ms
./gradlew :engine-vitro:testDebugUnitTest --tests '*IslandOverflowTest'    # 3 fail on main with end 0
# On the device, under load: two busy loops in the emulator while it draws (remove them after)
adb -s emulator-5584 shell 'echo "while :; do :; done" > /data/local/tmp/hog.sh; for i in 1 2; do nohup sh /data/local/tmp/hog.sh >/dev/null 2>&1 & done'
c=s-mini-media-player-background-false,s-mini-media-player-info-scroll,s-mini-media-player-collapse-true
c=$c,s-mini-media-player-sound_mode-full,s-mini-media-player-sound_mode-icon,s-mini-media-player-sound_mode-default
c=$c,s-mini-media-player-speaker_group-entities,s-mini-media-player-adaptive_color-true
c=$c,s-mini-media-player-adaptive_color-false,s-mini-media-player-artwork-material
tools/vitro-parity/device.sh --serial emulator-5584 --cases "$c" --out ~/mmp-run
adb -s emulator-5584 shell 'pkill -f hog.sh; rm -f /data/local/tmp/hog.sh'
```

## A card's score and its place on the screen: Gecko picture tiles, and a painted color (2026-12-05)

### Question

A bundle of eight pull requests into exp/vitro (CI run 47549894283), none touching the logbook or `device-known.json`,
failed `w150/t-logbook-unavailable-to-available` on its shape: `shape SSIM 0.28`, where exp/vitro's own run at
202b9df26 (47540872414, shard 9) matched it at 0.858. A re-run gave the same 0.28. The same bundle failed
`w150/t-feature-target-temperature-state-heat-to-heat-cool` on the weight of "24.0", +13.9%, with Vitro's drawing
unchanged. Were these Vitro differences, or the harness scoring a card by where its screen put it? #1481 had already
seen a spilling w150 card's weight hang on its batch neighbor.

### How we got here

**The first hypothesis: a fractional offset.** The bundle adds corpus cases, so `lib/batches.mjs` packs the cards onto
other screens: the logbook went from `b141`, section 18, to `b144`, section 21. HA's card in GeckoView might then land
at a fractional CSS offset and antialias its text differently, where Vitro snaps to whole pixels. The dumps rule that
out. HA's slot sat at 45, 4905.333 CSS px in one run and 552, 4788.667 in the other. At 1.5 px a CSS px that's 7358.0
and 7183.0 device px (and 294,320 and 287,320 app units, both whole multiples of the 40 a device px holds), so the card
starts on a whole device pixel in both (**verified**, `web.json`).

**Nor a neighbor.** The w150 grid leaves 24 CSS px between cards, and every changed pixel lies inside the card's own
rect, so no neighbor's spill reached the crop. #1481 is a different cause: a card whose own text runs past its slot.

**What changed.** The report's crop for the card (`img/w150/…png`, HA | Vitro | diff) has Vitro's third pixel-identical
in both runs. HA's third differs in 606 pixels, almost all by one level (a text line a shade lighter or darker), plus
one run of 17 pixels by up to 120 levels. A port of `worstSsim`, as `debug/slot_ssim.py` ports it, reproduced both
scores to the digit, 0.8581125558119 and 0.2796494871211769, and put the failing square at crop (210, 534), the
card's bottom-right corner. It wasn't on the "mb" of "November 11": the magenta box in the report's diff is the pixel
diff's worst region, not the shape gate's square. In that square HA's luma variance was 0.0 and Vitro's 150. The flat
guard skips a square only when both sides are flat (variance under 64), so a square with nothing on one side and a thin
line on the other scored 0.28.

**The 120-level run is a clipped row.** A w150 logbook cuts its fourth entry at the card's bottom edge. One device row
of that entry's time, the tops of its glyphs, shows below the clip line. Crop row 550 holds it. In exp/vitro's run HA
drew that row across the card. In the bundle's run HA drew it up to crop x 207 and dropped it from crop x 208 on.
Crop x 208 there is screen x 828 − 12 + 208 = **1024**. And the card's right-hand edge column (screen x 1053) changed by
one level from screen y **7680 = 15 × 512** down. Those are WebRender's default picture tile seams (1024 × 512 px,
`TILE_SIZE_DEFAULT`). GeckoView rasterizes each tile on its own, and the tile to the right of x 1024 dropped a row the
tile to its left drew (**verified**, `debug/crop_drift.py` on both artifacts). The mechanism inside WebRender (a clip
rounded per tile, or a tile left from an earlier frame) is **untested**, but the seams are where the difference starts.

**The rest is GeckoView's run-to-run drift.** Of the 26 card-widths both downloaded shards drew, HA's crop changed in
every one, from 2 to 3,169 pixels, even where the card sat at the very same screen position (w324 logbook at 1089, 36:
145 pixels), while Vitro's crop changed in one. Only the logbook's score moved: the others' drift is a level here and
there that no gate reads.

**Dead end: bigger tiles.** `gfx.webrender.picture-tile-width` and `-height` exist (StaticPrefList.yaml), but
WebRender clamps a tile to 4096 px (`renderer/init.rs`: `min(4096)`), so an 8100 px canvas always keeps a seam across
it, and the run-to-run drift stays. A Gecko pref can't make a card's score independent of its place.

**Dead end: a sliver rule in the shape gate.** Scoring only squares whose ink spans one CSS px down and across on
either side fixed the bundle's 0.28 (0.986), but it also moved exp/vitro's own run from 0.858 to 0.986: that run's worst
square was the logbook's timeline, a 1 px line both engines draw, which the shape gate must keep judging. A hairline
Vitro forgot would have gone unseen.

**The fix that fits the gates' own rule.** The shape and ink gates already leave every text box to the text gates,
because a glyph's subpixel placement differs between the engines by design. The clipped row is text, but it is in no
run: the probe (`lib/devicepage.mjs`) keeps a character only when its middle is inside every clip, and every character of
that line has its middle below the clip. So the probe now reports what the clip lets show of the characters it drops
(`textMasks`: each run's box of those parts, inside the clip), and `DeviceParityReportTest` leaves those boxes out of the
ink and shape gates as it leaves out the runs. With the mask where the probe puts it (the fourth entry's time line,
inside the clip), both runs score 0.8581 on the same square, the timeline (**verified**, the port on both artifacts; the
probe's box itself is **untested** on the device until this pull request's run).

**The weight: a reported color brighter than the painted one.** `inkProfile` weighs a run's ink as shares of its peak,
at most the contrast of the text color its dump reports. In `b137`, slot 59 (the tile's target temperature buttons at
w150), HA's dump reports the value's CSS color, rgb(225, 225, 225), and Vitro's the #c2c2c2 (194) it paints. In both
screenshots the glyphs' fully covered pixels are 194 (120 and 105 pixels of the box), and the − and + icons over the
value's ends are 225 (66 pixels in each side's box) (**verified**, the boxes' histograms). The icons lifted HA's peak to
its reported color: against 225, HA's glyph pixels counted 0.84 each, against 194 Vitro's counted 1.0, and "24.0" read
+13.9% and "19.0" +12.7% over the same pixels. Weighed against 194 on both sides, they're −0.7% and −1.4%. At w324 and
wider, HA has "24.0" and "°C" as two runs and Vitro one, so the gate never paired them; at w150 the unit is dropped and
both sides show "24.0".

**Why HA paints 194.** The pinned frontend's `ha-control-number-buttons` (20261125.1, read from its built
`frontend_latest/35352.*.js`) styles `.value{position:relative;z-index:0;…}` and
`.value:before{content:"";position:absolute;top:0;left:0;width:100%;height:100%;background-color:var(--control-number-buttons-background-color);opacity:var(--control-number-buttons-background-opacity)}`,
with the opacity at .2. A positioned pseudo-element paints above its element's in-flow content, so the fill lies over the
text: 225 × 0.8 + 70 × 0.2 = 194, a #464646 fill (**read**; the fill's value is the arithmetic's, not read from the
theme). Vitro draws the value in 194 on purpose and reports what it paints.

**Dead end: the painted color from the pixels.** The first fix took each run's peak from its pixels: the most common
exact color among its ink at half the reported contrast or more, when it held a quarter of them, never above the reported
color. It weighed the tile's value right (−0.7%), but replayed over exp/vitro's whole run (47540872414, 6,882 cards) it
changed 49 card-widths and failed 28 that had matched, all calendars: a 14 px "11" or "+1" has few fully covered pixels
(Vitro's "11": 4 pixels at its #e1e1e1, 24 at #d4d4d4), so the most common color was an edge shade on one side and
not the other ("11" −8% → −23%, "+1 more" −9% → +17%). Pixels can't tell a glyph's color on text that small.

**The fix: the probe reports the painted color.** For each text the probe now looks at the `::before` and `::after` of
the text's element and its ancestors up to the first positioned one (or the card): a positioned one, not under the
content (z-index auto or 0 and up), with a translucent background over the text's middle blends its color into the
text's, and the probe reports the result (`paintedColor` in `lib/devicepage.mjs`). HA's value then reports rgb(194, 194,
194), as Vitro does. The gate itself doesn't change, and a text with no such overlay reports its CSS color as before.

**The first device run: a stacking context (PR run 47578794367, 2026-12-05).** The probe's first `paintedColor`
stopped climbing only at a positioned element, and nine shards failed on one family: the More Info cover dialog's
"Open", "Stop" and "Close" at weight −8.3% to −9.5%. HA's `ha-control-button` lays the same 20% fill over its label
(`.button:before`), but `.button ::slotted(*)` gives the label `opacity: .95`, which makes it a stacking context of its
own, painted after the fill in tree order, so above it: the labels paint 216 (225 at .95 over the dialog's 36), and the
probe read 194. Across the whole run the new probe changed the reported color of 1,140 texts against exp/vitro's run.
Against each box's most common strong color in the screenshot, 1,112 match it exactly (the number buttons' 194, and
error and warning cards' tinted fills, `rgb(224, 206, 205)` and `rgb(229, 218, 198)`, which the probe had missed), and
the 28 that don't are all those cover dialog labels (**verified**, `debug/text_colors.py` over the run's 12 shards). The climb
now stops at the first element that forms a stacking context of any kind (position, opacity under 1, a transform, a
filter, isolation, a z-index on a flex or grid item, …): past one, an ancestor's overlay paints under the text.

**The review: masks under an ellipsis, and a probe that doesn't guess (2026-12-05).** A review of the probe at
adc5929d6 raised ten cases. One was a real gap in the masks: `peek` took the characters the clip drops on any line,
and on a line an ellipsis cuts, the characters past the "…" are dropped too, but GeckoView draws none of them. So a
mask covered the strip from the "…" to the clip, where a side that drew text the other cut would go unjudged. In the PR
run's own dumps, 578 of its 812 masks lay on an ellipsized line (569 distinct texts and places), most of them a
couple of px over the "…" (**verified**, the run's 12 shards). `peek` now takes only the characters the clip drops on a
line no ellipsis or line clamp cuts.

The other nine were places where `paintedColor` didn't follow CSS painting: an overlay anchored right or bottom, one
whose owner is static (its containing block is further up), a relative pseudo-element, a transformed owner, a text
faded by `opacity`, a translucent text color, two overlays whose order is unclear, and fills past a positioned box or a
container query box. Emulating all of CSS painting isn't worth it for one weight gate, and a guessed color is worse than
the old one. So the probe now models one shape: a single translucent `::before` or `::after`, absolutely positioned,
filling the whole padding box of its own positioned, untransformed element in one color, on the text's element or an
ancestor short of the first stacking context, over opaque text that no element fades. That's HA's number buttons, and the
same fill over the alarm panel's keys and the More Info cover dialog's position presets, whose blends the PR run's
screenshots paint. There the text reports the blend and `paint: "blended"`. Where anything else may lie over the text, it reports its CSS color, as
every text reported before, and `paint: "unknown: <why>"`. A fill that surely misses the text's box isn't an overlay of
it, and a hidden one (`visibility: hidden`) paints nothing.

`debug/text_paint.mjs` runs the probe on every screen of the run's plan in headless Chromium on the parity fake
(193 screens, the transitions pushed, each screen in its own light or dark mode). It reads computed styles and boxes,
which Chromium and GeckoView agree on; the painted colors are the device's. Of 24,405 texts, 22,180 have no overlay ("css"), 1,267 blend, 511 are "unknown:
opacity" (faded with an element: the cover dialog's labels, mini-graph-card's state, the clock card's ticks, Bubble
Card's sensor states, …), and 447 "unknown: past a stacking context" (alert cards' badges, the alarm panel's state
badge, …). The other seven reasons (a translucent text color, several overlays, a partial fill, a static owner, a
relative pseudo-element, a transform, past a container query box) hold no text in the corpus (**verified**, 2026-12-05).

`text_colors.py --paint` checks it against the PR run's pixels: of the 1,112 texts whose new color the run's screenshots
paint, 1,110 still blend to that same color, and two, More Info's "Press" buttons, are
"unknown: opacity" and report their CSS color, as they did when those cards matched. The 28 labels the previous probe
read wrong report their CSS color again ("unknown: opacity") (**verified**).

**A second review (2026-12-06).** It found three more ways a blend could be wrong, and two more ways a mask could
hide a difference. The blend: a hidden fill is now skipped, a fill with a filter or blend mode is "unknown: a filter", and
a text that runs past its fill (a nowrap label wider than its button) is "unknown: text past its fill", since the fill
must now cover the text's box as well as its element's, to within a CSS px. The masks: an ellipsized line the clip shows
only a sliver of (no character's middle inside it, so the run doesn't read it) is still cut by its ellipsis, so its
characters past the "…" leave the mask too. And the mask is one box per line, so a text cut at both its top and its
bottom no longer gets one box over the line between. Over the corpus again (193 screens, 24,446 texts): 22,224 "css",
1,267 "blended", 508 "unknown: opacity", 447 "unknown: past a stacking context", the two new reasons none. Of the 1,112
texts whose blend the PR run's screenshots paint, the same 1,110 still blend to that color (**verified**). The PR run's
dumps can't count the two mask cases (42 of its 812 masks span more than one line, all narrow columns of one-letter
lines). `debug/probe_mutants.py` now names its reporters (spec for the tests' names, TAP for Node's own totals) and stops
when the two disagree: on Node 22 piped output gets TAP by default, and the spec-only reading would have counted nothing.

**A third review: clips, masks and corners (2026-12-06).** A fill can hide part of itself, or all of it, without its box
showing it: `clip-path: inset(100%)` on the number buttons' fill left the text #e1e1e1 and the probe still read #c2c2c2.
A fill with `clip`, `clip-path`, a mask image or a mask border is now "unknown: a clip or mask". Rounded corners leave a
fill's corners out too, but HA's buttons are rounded, so a rounded fill still blends text that lies clear of its
corners (inside its box inset by its largest radius, across or down), and text in a corner is "unknown: a rounded
corner". Over the corpus again (193 screens, 24,474 texts; a few faded states come and go between runs): 22,241 "css",
1,267 "blended", 519 "unknown: opacity", 447 "unknown: past a stacking context", the two new reasons none, and the same
1,110 of the PR run's 1,112 painted blends still blend to that color (**verified**).

### The fix

- `lib/devicepage.mjs`: `read` collects `peek`, the part inside the clip of every character the clip drops (not the ones
  an ellipsis or a line clamp cuts, on any line), one box a line, and the probe returns them as `textMasks` (`{slot,
  box}`, CSS px in the viewport).
- `DeviceParityReportTest.textMasks`: a slot's masks in screen px, widened to whole pixels; the report adds them to the
  boxes the ink and shape gates leave out.
- `lib/devicepage.mjs`: `paintedColor`, a text's color under the one overlay shape the probe models, with `paint`
  "blended"; where an overlay it doesn't model may lie over the text, the CSS color and `paint: "unknown: <why>"`.

### What it rules out

- A fractional CSS offset, and a neighbor's spill, for this card: both slots sat on whole device pixels, and every
  changed pixel was inside the card.
- A Gecko pref as the fix: tiles are at most 4096 px, and GeckoView's raster drifts run to run at the same place.
- Changing Vitro's reported color: it reports what it paints. HA's report is the one the pixels contradict.
- Reading a run's color from its pixels: it fails on short calendar texts, whose glyphs have too few fully covered pixels.

### Tests

- `ClippedSliverTest`: a clipped row one side drops fails the shape gate with the runs alone masked (the old
  behavior), and scores the same, and passes, with the probe's mask, wherever the screen put the card; a 1 px line Vitro
  doesn't draw still fails it. `textMasks` maps a slot's masks to whole pixels and ignores other slots'.
- `devicepage.e2e.test.mjs` (Chromium, `GW_VITRO_DEVICEPAGE_E2E=1`): a list cut 3 px into its second entry reads
  "Off" alone and reports one mask, from the cut line's top to the clip, across its glyphs; a value under the number
  buttons' 20% overlay reports rgb(194, 194, 194), and one whose overlay is under the content (z-index −1) or beside
  the text, and plain text, report their CSS color. Both fail on the probe before this change (no `textMasks`; "rgb(225,
  225, 225)"). A label that is its own stacking context (opacity .95, a transform, isolation) over a button's fill
  reports its CSS color, and a plain one in the same button the blend; it failed on the first `paintedColor` ("rgb(194,
  194, 194)"). An ellipsized name in a padded box and a clamped block report no mask; it failed on adc5929d6 (a 0.64 px
  mask at the padding edge). One case each for the overlays the probe doesn't model (a faded text or ancestor, a
  translucent text color, two fills, a partial fill, a static owner, a relative pseudo-element, a transformed owner, a
  fill past a positioned box, a fill past a container query box): `paint` names it, the color stays the CSS one, and a
  plain box with the modeled fill still blends. `debug/probe_mutants.py` takes each condition out in turn: every
  mutant fails its case but one, opacity in `stacks`, which can't change a result, since a faded text is already unknown.
- `DeviceParityReportTest` replayed over two whole CI runs, every shard's folder merged into one (2026-12-05): exp/vitro's
  47540872414 (6,882 cards) and the bundle's 47549894283 (7,090). Their dumps hold no `textMasks` and the old colors,
  and the new report gives the old one's output in every field of every card (**verified**). The bundle's two failing
  screens again, with what the new probe adds to HA's dump: the logbook's mask (the fourth entry's time, placed by the
  dump's own entry spacing and cut at the row under the sliver) and the value's color as the probe's Chromium test
  computes it. `w150/t-logbook-unavailable-to-available` goes from shape 0.28 to 0.86 (ink 2.4% to 1.2%), what
  exp/vitro's run scored at its other place (0.858, 1.17%), and the tile's "24.0" from +13.9% to +1.5%: 100 of 100 cards
  match (**simulated**: only the device run reads what the probe reports).
- The pull request's own device run: the whole corpus in 12 shards (the probe is the device harness).

### How to reproduce

```sh
gh run download 47540872414 --repo GlassworksHQ/glassworks -n vitro-parity-9 -D /tmp/a
gh run download 47549894283 --repo GlassworksHQ/glassworks -n vitro-parity-0 -D /tmp/b
# Which side's crop changed, and where on the screen: HA's row 550 from the x 1024 seam on
python3 -I tools/vitro-parity/debug/crop_drift.py /tmp/a/build/vitro-parity-device /tmp/b/build/vitro-parity-device \
  t-logbook-unavailable-to-available 150
# The shape gate's worst squares in each (b141 section 18, b144 section 21): 0.86, and 0.32 on the corner square
# (the port reads within a few hundredths of the report; it leaves out the run's textMasks, as the report does now)
python3 -I tools/vitro-parity/debug/slot_ssim.py /tmp/a/build/vitro-parity-device/b141 18
python3 -I tools/vitro-parity/debug/slot_ssim.py /tmp/b/build/vitro-parity-device/b144 21
# The weight, one text at a time (run 47549894283, shard 5)
gh run download 47549894283 --repo GlassworksHQ/glassworks -n vitro-parity-5 -D /tmp/c
python3 -I tools/vitro-parity/debug/text_weight.py /tmp/c/build/vitro-parity-device/b137 \
  t-feature-target-temperature-state-heat-to-heat-cool 150 '\d+\.\d'
# The report replayed over a whole run (every shard's build/vitro-parity-device merged into one folder)
./gradlew :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' -PvitroDeviceParity=<merged> \
  -PvitroDeviceParityReport=<out>
```

## Sensor graphs captured with 149 px points: the sections view widened after the settle loop (2026-12-06)

### Question

`w672/sensor-graph-no-state-class` (ink 27.9%, shape SSIM 0.42) and `w672/sensor-graph-quiet` (ink 37.4–37.5%) failed on
unrelated pull requests with near-identical numbers (PR #1544's run 47587930131 shard 5, the bundle #1584's run 47621362163
shard 6), and `s-sensor-limits-min-1000-max-1030` (ink 43.6% at w672, 29.3% at w498) on PR #1580's run 47620370192 shard
7, while `exp/vitro`'s push runs (47600010453, 47609154331 and later) passed them. Which side differs, and is it the
time of day (the `hours_to_show` window, history bucketing, "now")?

### How we got here

**Which side.** HA's. Both strips show the same line, a px or two apart. The web dump's `graphs` (the capture probe's
read of every `hui-graph-base`) says why (**verified** from the artifacts, 2026-12-06):

| Run, screen | Footers | Points laid out for | viewBox | Settle loop's `ms` |
|---|---|---|---|---|
| 47587930131 shard 5, b137 (fails) | 9 of 12 at 323–671 px | 149 px | 149 x 30 | 19,225 |
| 47621362163 shard 6, b138 (fails) | 9 of 12 at 323–671 px | 149 px | 149 x 30 | 18,655 |
| 47620370192 shard 7, b127b (fails) | 6 of 8 at 323–671 px | 149 px | 149 x 30 | 25,546 |
| 47620370192 shard 7, b127 and b175 (pass) | 8 and 8 | their own width | `w x w/5` | 31,407 and 35,044 |
| 47609154331 shard 5, b137 (passes, `exp/vitro`) | 12 | their own width | `w x w/5` | 33,433 |

Every wide footer on a failing screen holds the 150 px card's points and viewBox, stretched over its card
(`preserveAspectRatio="none"`): the same line at another scale, rounded to 149 px of x and 30 px of y, so it lands a px
or two off Vitro's. `#1580`'s limits case is the same class (its screen b127b, the one drawn again in halves). Vitro's side
is the same picture in the passing and the failing runs.

**Not the clock.** Both sides' `Date` is held at the fake's instant on every screen, the fake's history is relative to
it, and the footers' points span 0 to the footer's width either way: the x axis doesn't move with the time of day. The
failing screens were the fast ones (18–26 s against 31–47 s), not the ones drawn at a particular hour.

**Why 149 px.** HA's sections view (frontend 20261125.1, **read**) gets its column count from a ResizeObserver
(`_columnsController`) and renders `this._columnsController.value ?? 1` until it first reports: one column, every section
150 px wide. `hui-graph-header-footer` lays its points out in its own `clientWidth` when its history arrives (and every
minute after), and the base measures its viewBox in the same moment. A footer whose history arrives before the view's
first resize report keeps 149 px points until its next minute's redraw, which a screen never waits for.

**Why the settle loop didn't fix it.** `graphSettle` lays out a footer's points again when their width isn't the
footer's, but only on the settle loop's probes: a capture's probe (`freeze`) only read. While the view was still one
column, every footer *was* 149 px wide, with 149 px points, so the loop found nothing to do and the screen was ready;
the view widened after its last probe, and the capture read the stale points (`reset: false`, `points: 149`, `width:
671`). Why the emulator's first resize report came that late isn't known (**untested**: no emulator here); the fix
doesn't depend on it.

**Reproduced in desktop Firefox** with HA's own frontend (`debug/firefox-graph-footer-race.mjs`, failing screen b137's
`batch.json`, **verified**): with every ResizeObserver callback held for 3 s, the 12 footers take 149 px points at 0.8 s,
and at 3.0 s the view widens to `[671, 149, "149x30"]` for each wide footer, the failing dump's values exactly. Without
the delay, every footer lays out at its own width.

### Fix

`graphSettle` (`lib/devicepage.mjs`): a capture's probe now lays out a footer whose points were laid out for another
width again, by HA's own `_computeCoordinates`, and measures its base as a fresh mount does, the same steps as the settle
loop's. A footer whose only fault is its height (a px or two) it still leaves to the settle loop. The capture keeps a
screenshot only once later ones agree, so a footer drawn again by the probe before a screenshot is captured as it stands
afterwards (the same rule `align` relies on).

It can't hide a real difference: it only puts HA's page where HA puts it itself on a page that loaded in order. In
Firefox (above), the footers' paths and viewBoxes after the capture probe repaired the delayed page hash the same as a page
loaded without the delay (`a79937532179afb4`, all 12 footers); the old probe leaves `f65ebff119bb3c20`.

### Tests

- `graphsettle.e2e.test.mjs`, "a capture lays out points from another width again too" (`GW_VITRO_DEVICEPAGE_E2E=1`,
  Chromium; **verified** 2026-12-06): a footer with 149 px points and a 149 x 30 viewBox in a 670 px card. The capture
  probe lays them out at 670 and measures 670 x 134; the next capture probe does nothing. Fails on the old `graphSettle`
  (`graphsReset` 0). Mutants: without `_computeCoordinates`, this test and the settle loop's fail; a capture probe that
  also measures a height-only footer fails "a capture only reads".

### How to reproduce

```sh
gh run download 47587930131 --repo GlassworksHQ/glassworks -n vitro-parity-5 -D /tmp/f
# The web dump's footers: width, points' width, viewBox
python3 -c "import json;[print(g) for g in json.load(open('/tmp/f/build/vitro-parity-device/b137/web.json'))['dump']['graphs']]"
# HA's page with the view's first resize report held 3 s, then a capture's probe
node tools/vitro-parity/debug/firefox-graph-footer-race.mjs /tmp/f/build/vitro-parity-device/b137/batch.json --ro-delay 3000
node tools/vitro-parity/debug/firefox-graph-footer-race.mjs /tmp/f/build/vitro-parity-device/b137/batch.json
```

## HA's sections view at one column: the apexcharts donut at 498 px (2026-12-06)

### Question

`w498/x-census-apexcharts-card-donut-title` failed on unrelated PRs with the same numbers every time: size Δ162.7 px, ink
87.7% and region Δ0.40 (#1580's runs 47600060702 and 47620370192, shard 5, screen b173), ink 90.2% and region Δ0.39
(#1573's run 47624490255, shard 0, b180). `exp/vitro`'s runs pass it (47609154331, shard 4, b172). Which side differs,
what is the 162.7 px, and is it apexcharts' own layout racing the capture, or island compositing (#1442)?

### How we got here

**Which side.** HA's. The card's slots, CSS px (**verified** from the dumps, 2026-12-06):

| Run, screen | Web w498 | Web w150 | Vitro w498 |
|---|---|---|---|
| 47600060702 s5 b173 (fails) | 497.8 x **287.9** | 150 x 287.9 | 498 x 450.7 |
| 47620370192 s5 b173 (fails) | 497.8 x **287.9** | 150 x 287.9 | 498 x 450.7 |
| 47624490255 s0 b180 (fails) | 497.8 x **287.9** | 150 x 287.9 | 498 x 450.7 |
| 47609154331 s4 b172 (passes) | 497.8 x 450.9 | 150 x 287.9 | 498 x 450.7 |

Vitro's card is the same in every run. On a failing screen HA's 498 px card is exactly as tall as its 150 px one: the
chart was laid out for a 150 px card (its svg 300 x 248, the narrow card's) and its legend wraps in two lines at the
left, as in a narrow card, inside a card that is 498 px wide. The 162.7 px is Vitro's 450.7 less the web's 287.9.

**Not island compositing.** Vitro draws apexcharts-card in an island, and #1584's run had islands composited only down
to a line (#1442), but here Vitro's side is the same picture in the passing and the failing runs, and the web dump
reports no undrawn or missed islands. The difference is in HA's own page, which has no islands.

**Why 150 px: the same state as the sensor graphs' (#1587).** HA's sections view renders `_columnsController.value ?? 1`
columns until its ResizeObserver first reports (frontend 20261125.1, **read**): every section one 150 px column. In
desktop Firefox with HA's own frontend (`debug/firefox-sections-columns.mjs`, b173's `batch.json`, the view's
ResizeObserver held 3 s), the 498 px donut is 150 x 288 while the view is one column, then 498 x 288 once it widens
(**verified**).

**Why it stayed.** apexcharts 5 (bundled in apexcharts-card 2.2.3, **read**) draws a chart of width '100%' at its
element's width and draws it again when its parent resizes, but only once `animationEnded`
(`_parentResizeCallback`): a resize that comes during the opening animation is dropped for good. In desktop Firefox the
donut redraws at 498 x 451 within 150 ms of the widening (its zero-valued series ends its animation at once), so the
device's dropped resize is **untested** there. The state it leaves is reproduced by hand on HA's real page (a donut
redrawn at 300 px, its parent's resize then dropped): the card 498 x 288 with a 300 px svg, the failing dump's height
(**verified**).

**Three cards, one start.** The sensor graph's footer (#1587), this donut, and the media control card that the parity
extension already attaches again all sized themselves in the view's one-column moment.

### A first fix that changed HA's reference: `sectionColumns()` (rejected)

#1590's first commits gave HA's sections view its real column count on its first update (a parity-extension hook that
asked HA's own column callback for the view's width). It fixed the donut and the footers, but #1590's device run
(47630108122) then failed 18 media player playback cards: `s-feature-media-player-playback-{base,
hide_disabled_controls-false, hide_disabled_controls-true}` at 324, 498 and 672 px (shard 5, ink ~69%) and
`t-feature-media-player-playback-{available-to-unavailable, state-playing-to-paused, unavailable-to-available}` (shard 3,
ink 43–69%). HA's side changed: four buttons (power, previous, pause, next) where `exp/vitro`'s run (47622633210, the
first with #1531's cases) drew two, as Vitro does.

HA's playback feature measures its card once, on its first update (`willUpdate(){ this.hasUpdated ||
this._measureCard() }`), and under 200 px drops previous and next (`_filterNarrow`, frontend 20261125.1, **read**). That
first update runs in the same task as the view's first render, always before the view's ResizeObserver reports, so on
every panel's first load the feature is narrow at every width. In Firefox, without the hook, every playback feature on
#1590's screen b101 measured `_narrow: true` (two loads, all 16 cards); with the hook, the ones at 324 px and up were
wide, with four buttons (**verified**). Vitro draws the narrow one on purpose (#1531, "decided once, on the feature's
first render"). So the hook didn't settle a race; it changed what HA shows, and it was removed.

**Corrected on 2026-12-24 (#4287).** What HA shows there is its own bug, and Vitro no longer copies it. The feature is
the only one of HA's cards, features and rows with a narrow form that measures itself once and never again (**read**,
20260930.5, 20261028.8 and 20261125.6): a wide tile loses previous and next because it was measured before the view had
its columns. In Chromium the same page shows all four (**verified**, the host references). Vitro goes by the row's real
width now, and these cases compare with an HA that measures again (`oracle-patches/4287.json`), a change to this one
feature and not to the view's columns.

### Fix

`lib/devicepage.mjs` (`apexSettle`, in the device probe): an apexcharts-card chart whose drawn width
(`w.globals.svgWidth`) differs from its element's (clientWidth less padding) by more than 1 px is drawn again by
apexcharts' own resize path (`_windowResize`, what a window resize calls: a redraw 150 ms later at the element's width),
once per width. It counts in `chartsPending` until it has, so the settle loop waits for it, and a capture's probe does the
same (the view can widen after the settle loop's last probe, as with #1587's footers). A chart with its own width in its
config is left alone, and so are HA's ECharts charts. The web dump records each chart (`apexcharts`: its element's
`width`, the width it was `drawn` at, whether it was `resized`).

It can't hide a real difference: on a normal load in Firefox it does nothing (both of b173's charts drawn at their
element's width), and on the stuck donut it gives the 498 x 451 that apexcharts draws once it handles the resize, the
passing run's card. HA's sections view and every card that measures on its first update are left as HA has them.

### Tests

`GW_VITRO_DEVICEPAGE_E2E=1 node --test tools/vitro-parity/test/apexsettle.e2e.test.mjs` (Chromium, a stand-in chart
with apexcharts' `w.globals.svgWidth`, `el` and `_windowResize`; **verified** 2026-12-06): a chart at its element's
width is left alone; one drawn at 300 in a 496 px element is redrawn once (a second probe meanwhile asks for no second
redraw), the screen waits (`chartsPending` 1) until it is 496; a capture's probe redraws one too; a chart with a fixed
width is left alone. All three failed before `apexSettle` (no `apexcharts` in the dump). Mutants: without
`_windowResize()` two tests fail; without counting it in `chartsPending`, one; a capture probe that skips, one; a fixed
width not skipped, one.

### How to reproduce

```sh
gh run download 47600060702 --repo GlassworksHQ/glassworks -n vitro-parity-5 -D /tmp/d
# 150 x 288 until the view's report, then 498 (Firefox catches up; the emulator didn't)
node tools/vitro-parity/debug/firefox-sections-columns.mjs /tmp/d/build/vitro-parity-device/b173/batch.json \
  --ro-delay 3000 --ro-only hui-sections-view
```

## A neighbour's spill in a card's score: the batch packing, not the code (2026-12-06)

### Question

Pull requests with no code in common failed w150 cards on the device run that `exp/vitro`'s push runs passed, and a
rerun of each failed the same cards with identical numbers:

| Pull request, run | Card | Failure |
|---|---|---|
| #1582, 47628374440 shard 8 | `w150/x-layout-card-tile-plain-light` | weight +159.2% ("Patio Heater"), width +29.4% ("On") |
| #1582, 47628374440 shard 8 | `w150/x-sections-tile-cardmod-light` | ink 57.0%, SSIM 0.00, weight +46.5% ("Kitchen Pe…") |
| #1582, 47628374440 shard 10 | `w150/x-layout-card-island-plain-glass` | ink 20.2%, SSIM −0.04, region color Δ0.56 |
| #1584, 47627937607 shard 11 | `w150/s-layout-layout-padding-4px-0px-4px-0px` | weight −24.7%, width +32.9% ("Reading Lamp Reading") |
| #1573, 47631562302 shard 11 | `w150/s-mushroom-title-alignment-empty` | ink 28.3% |

Is it one cause, and is it any of the pull requests' code? #1481 had already named the class (2026-12-04): a w150 card
that spills past its slot is scored against whichever card the batch puts next to it.

### How we got here

**Not timing.** Identical numbers on every rerun, and the screens settled (`stable`) on both sides.

**The packing.** A pull request's device run draws only the cases `affected.py` selects and packs those
(`lib/batches.mjs`), so its screens differ from a push run's whole-corpus screens. Each dump says where each slot sits and
which slot each text belongs to (**verified** from the artifacts, 2026-12-06). In every failing card, a w150 layout-card's
second tile runs past its 150 px section into the next one: its grid puts that tile in a column at its min-content width.

- #1582 shard 8, b008: `x-layout-card-tile-plain-light` sits mid-row (x 567) with `x-sections-tile-cardmod-light`
  next to it (x 828): its tile's "Patio Heater" lies at x 930 in Vitro, on the sections card. On `exp/vitro`'s run
  47629302937 the layout-card case is the last of its row (x 1350), its tile at x 1713 past the 1620 px canvas, and the
  sections case starts the next row. Two more cases on #1582's screen moved them.
- #1582 shard 10, b190: the cardmod layout-card's tile runs 142 px into the plain one's island, which on this screen is
  the last of its row. `exp/vitro`'s run 47609154331 packed the same pair the same way mid-row and Vitro drew the spill
  there; here it didn't. Why the island's spill didn't show at the row's end isn't known (**untested**: no emulator here).
- #1584 and #1573: the bundle's screens, drawn on `exp/vitro`'s code on a local emulator, failed the same way, and the
  same card alone matched at every width. `device.sh --compare-only` scores #1573's captures 28.3% on `exp/vitro`'s code
  too. In both, a w150 layout-card's grid text runs into the failing card's crop.

**What the engines do with a spill.** They stack it differently: HA paints the later section over it, while Vitro paints
an earlier card's spill into an island's page under the island's card (`IslandSpill`) or draws it under a transparent
card. And a spilling card's own text is weighed from the screen's pixels in its box, where they hold the neighbour's too
(+159% for "Patio Heater" over the sections card's text).

**Packing alone can't keep spills apart.** The three 150 px slots of a trio share a row, and a spiller's spill only falls
off the canvas in the row's last column. The layout-card sweep cases (`s-layout-*`) sort together and fill whole screens
of spillers, more than a screen has row ends. And a packing change can't be proven on the captures we have: only a new
draw shows it.

### Fix

`NeighbourSpill`, next to `DeviceParityReportTest`, scores a card without another card's content:

- Only on a packed screen, and only another section's slots (`NeighbourSpill.packedNeighbours`): on a whole view or a
  More Info screen, and between one case's own cards in its section, the neighbours are the dashboard under test, and a
  spill there is a layout result to judge, not to mask. Whole views keep every pixel.
- Where another section's text reaches into the card's crop (its cell and 8 CSS px), that slot's row band, from the
  crop's edge on its side to 12 CSS px past its text (a tile's padding), is left out of the pixels, ink and shape on both
  sides, as a case's own masks are. Above or below, its text's box and 12 px round it.
- A run of the card's own text that lies on another section's cell, or whose box touches such a band on either side
  (`NeighbourSpill.underBand`: inside its own cell, its weight would still be read over the neighbour's same-colored
  text), isn't weighed (its weight and width); it's still checked as text, for missing, extra and cut characters.
- Weight and width a capture left unmeasured are neither a pass nor a fail (`Gates.unmeasured`, a note "weight and
  width not measured: on or under a neighbour's spill"): a check a run did measure still fails, but neither passes by a
  clear margin, so a known `weight` or `width` entry is never stale on such a capture, and neither `--prune-known` nor
  `--update-known` drops it until a capture weighs every run. Without it, a card whose only run was left out counted
  its missing weight as a clear pass (Greptile on #1594). Other gates are unchanged.

A card that stays in its section never reaches another's crop (sections are 24 CSS px apart), so it keeps every pixel.

**A band can cover most of a card.** It runs the neighbour's whole row from the crop's edge, and at 150 px one spilled
tile can take most of the crop. The gates score what's left as if it were the card (ink share and shape are means over
the pixels they keep), so a card 89% covered "matched" on the 11% left, and a regression under the band would never
show on a run that packs it that way. So the report records each card's covered share (`NeighbourSpill.coveredShare`:
the union of both sides' bands, each pixel once, the worst of the card's slots), in a note and as `covered` in
`report.json`. **Past half its crop, the card isn't judged** (`NeighbourSpill.unjudged`): it's *unsettled*, "another
card's content covers 89% of its crop, past the 50% a card is judged with", with a `::warning`, and its
`device-known.json` entry stays as it is (an unsettled card is never stale). On a push and on a pull request alike, the
run warns and doesn't fail (`DeviceKnown.unjudgedFailing`), even for a case the pull request can affect, where one whose
halvings ran out fails it: such a card had only ever been scored with its neighbour's pixels in it, so not judging it
loses nothing a run could see, and any run's packing, `device-full` included, puts the same spill there (#1597 is the
packing that would judge them again).

Why half: past it, the part left out is larger than the part judged, so the verdict says more about what wasn't looked
at than what was. It is a judgement call, not a measured edge (**read**): on these captures the shares fall in three
groups, 8.9–33%, 48–57% and 82–89%, and four cards sit just under half (48.2–48.8%), so 40% would also leave out
the layout-card margin and max-cols cases and the Mushroom title.

- The card's own text that lies on another slot's cell isn't weighed, but its overflow is still judged: the text gates
  (`ParityGates.matchTexts`: `text-cut` when one side cuts it with an ellipsis and the other runs it out of its box,
  `text-chars` when other characters show), the `size` gate when its box differs, and ink and shape on its own pixels,
  since only other slots' text masks anything.

### Tests

- `NeighbourSpillTest` (**verified** 2026-12-06, WSL): synthetic crops at density 1.5, a left neighbour's tile (fill,
  icon, text) on Vitro's side only. With the card's own text masked alone, the shape gate fails; with `masks`, it passes,
  and the band is the crop's edge to 12 CSS px past the neighbour's text, in its row. The card's own icon beside the band
  is still judged (Vitro without it fails); a neighbour inside its own cell masks nothing; a right neighbour is masked
  from the right edge; a run ending on the next cell isn't weighed, one in the gap is. With `NeighbourSpill` stubbed
  (`masks` empty, `onAnotherCard` false: `exp/vitro`'s scoring), three of its five tests fail.
- Packed screens only, and a run under a band (**verified** 2026-12-06, WSL): a whole view whose slot spills over a
  card masks nothing, counts no run as on another card, and the card still fails its shape; on a packed screen a slot of
  the card's own section masks nothing, another section's does. A run in the card's own cell that touches the band isn't
  weighed; one clear of it is. With `packedNeighbours` counting every other slot and `underBand` false, both tests fail
  (`expected:<[]> but was:<[[288, 100, 86, 90]]>`); with `packedNeighbours` mutated to count slots on a whole view, the
  first fails again. Re-scoring the three sets and `exp/vitro`'s whole-corpus run 47639969699 (7,148 card-widths, at
  `1eb7803a1`) on the previous head and this one: no verdict and no covered share changed; 8, 7, 10 and 31 cards' notes
  name more runs left unweighed (runs under a band).
- Unmeasured weight (**verified** 2026-12-06, WSL): `DeviceKnownTest.aWeightNoRunMeasuredIsNeitherStaleNorPruned`, a
  card with a known `weight` entry whose only run went unweighed, isn't stale, keeps its entry through a prune and a
  rewrite, and a card weighed clean still is stale. With staleness and the rewrite ignoring the flag it fails
  (`expected:<[]> but was:<[weight]>`); with the rewrite alone ignoring it, it fails again (the entry is gone).
  Re-scoring the four sets on 8be1b1db0 and on this change: no verdict and no stale list changed; 8, 7, 10 and 31 cards
  carry the flag.
- The threshold (**verified** 2026-12-06, WSL): a neighbour's text 140 px into the crop makes a band of 198 of its 249
  px, 63%, and the card is unjudged with that number; the 27% band is judged; 50% exactly is judged, just past it isn't;
  two bands over the same pixels count them once. With `coveredShare` and `unjudged` stubbed, both new tests fail
  (`expected 0.2727 but was 0.0`); with `MAX_COVERED` at 1.0, the threshold test fails (`expected "another card's
  content covers 63% …" but was null`).
- The real captures, re-scored with `--compare-only` (`DeviceParityReportTest`, `-PvitroDeviceParity`):

| Captures | With the helper stubbed | With the fix |
|---|---|---|
| #1573, 47631562302 shard 0 | 1 regression (`s-layout-layout-padding-4px…`), 1 open (#1481), 719 match | 721 match |
| #1573, 47631562302 shard 11 | 1 regression (`s-mushroom-title-alignment-empty`, ink 28.3%), 827 match | 828 match |
| #1584, 47627937607 shard 11 | 1 regression (`s-layout-layout-padding-4px…`), 1 open (#1481), 618 match | 620 match |

  On #1584's shard, 12 of 620 cards got a band or an unweighed run, all at 150 px and next to a layout-card.

  With the threshold, each card's covered share (push semantics: no regression, every set passes; the unjudged cards
  are unsettled, and on #1573's shard 11 three more cards are unsettled because they moved on the web side):

| Captures | Past half: unsettled | Under half: judged, match |
|---|---|---|
| #1573, shard 0 | `s-layout-layout-padding-4px-0px-4px-0px` 56.8%, `s-light-name-empty` 55.1% | `s-layout-layout-max-cols-1` 48.8%, `s-layout-layout-margin-0px-4px-0px-4px` 48.6%, `s-layout-layout-card-margin-16px-4px` 29.1%, `x-census-entities-ids-titled-no-header-toggle` 26.5%, `x-census-button-card-states-size` (w498) 11.9% |
| #1573, shard 11 | `s-light-entity-unset` 88.9% | `s-mushroom-title-alignment-empty` 48.2%, `t-light-available-to-unavailable` 32.9%, `t-layout-available-to-unavailable` 32.4%, `t-layout-removed-to-added` 32.3%, `t-layout-unavailable-to-available` 32.3%, `m-bubble-state-fan-on-speed` 8.9% |
| #1584, shard 11 | `x-sections-tile-cardmod-dark` 88.9%, `x-layout-card-tile-plain-dark` 82.5%, `s-layout-layout-padding-4px-0px-4px-0px` 56.8%, `s-light-name-empty` 55.1% | `s-layout-layout-max-cols-1` 48.8%, `s-layout-layout-margin-0px-4px-0px-4px` 48.6%, `s-layout-layout-card-margin-16px-4px` 29.1%, `m-bubble-state-cover-open-position` 8.9% |

  All at w150 unless named. The Mushroom title that failed #1573 (ink 28.3%) is 48.2% covered: just under half, so it
  is judged on the rest, and matches. The only `device-known.json` entry the fix turns stale is #1481's (`w150/s-layout-layout-padding-16px-0px-16px-0px`, weight),
  removed. #1582's own captures were replaced when its jobs were rerun with the `device-full` label, so they couldn't be
  re-scored.
- **On `exp/vitro`'s own whole-corpus packing** (run 47639969699), 13 card-widths are covered past half and unsettled:
  `x-sections-island-*` (four, 93–94%), `x-layout-card-island-plain-glass` and `-light` (87–89%),
  `x-layout-card-tile-plain-*` (three, 82–85%), `x-sections-tile-cardmod-dark` (89%),
  `s-layout-layout-margin-0px-16px-0px-16px` (90%), `s-layout-layout-padding-4px-0px-4px-0px` (57%) and
  `layout-card-horizontal` (51%). A `device-full` run packs them the same way. A first version failed a pull request
  that could affect such a case; since they had only ever been scored with their neighbour's pixels in them, the run
  now warns instead (**verified**, `DeviceKnownTest.aPullRequestWarnsOnASpillCoveredCaseAndFailsOnAHalvedOne`; with the
  spill filter dropped from `unjudgedFailing` it fails; #1584's shard 11 scored as a pull request that can affect its
  four covered cases passes and warns: "4 of them this pull request's own case(s), reported, not failed"). Packing them
  away from the spill is #1597, next section.

## Packing a spiller at a row's end, so the card after it is judged again (2026-12-06)

### Question

#1594 leaves a neighbour's spill out of a card's score, and past half its crop leaves the card unjudged. On the whole
corpus's own packing (run 47639969699) 13 card-widths were past half, so no run judged them (#1597). Can the packing
keep a spill off every scored card, without more screens?

### How we got here

**Who spills, and onto whom** (**verified** from run 47639969699's dumps, every packed screen: a text of one section's
slot whose box lies on another section's cell). 25 cases at 150 px, every spill to the right but two clock ones a few
characters to the left. The spills that covered a card past half all came from layout-card grids: `layout-card`,
`s-layout-base`, `s-layout-layout-grid-template-columns-1fr-1fr`, `-margin-0px-4px-0px-4px`,
`-padding-16px-0px-16px-0px`, the four `t-layout-*`, and the `x-layout-card-island-*` and `x-layout-card-tile-*` cases.
Each is `custom:layout-card` with `layout_type: custom:grid-layout` and two or more cards, whose later column takes its
min-content width, wider than a 150 px section. The grids that didn't spill in that run (`x-layout-card-tile-plain-light`,
`s-layout-layout-padding-4px-0px-4px-0px`) sat at their row's end, where the spill runs off the canvas. Masonry,
horizontal and vertical layout-cards, and a grid of one card, don't spill. The alarm panels' and clocks' spills are a
word that overruns its tile, well under half a crop, and stay masked as before.

**Where a section lands.** HA's sections view and Vitro's `HaGridLayout` both place sections by CSS's sparse
auto-placement: a section goes after the one before it when it fits in that row, else to the next row's start, never
back into an earlier row's gap (**read**: `HaCssGrid.place`). So a section ends its row when the next one is wider than
the room left after it, or when its row is full.

### Fix

`lib/batches.mjs`:
- `spillsRight(case, width)`: a layout-card grid of two or more cards, anywhere in the card, at 150 px.
- `sectionOrder`: each spilling section gets a row of its own, filled from the other sections to the six columns where
  they allow (exactly when they can; of fills as wide, the widest sections), the spiller last. Those rows come first,
  full ones before ones with room left; the rest pack first fit, widest first, as before. A fill takes every section that
  fits, so the first plain row after a spill row with room starts wider than that room. Two spill rows with room in a
  row could still meet (a spiller with nothing left to fill its row, after one with room), so the order is checked by
  `flowRows`, and a spiller it leaves with a neighbour goes last on the screen; the corpus has none.
- `flowRows(order)`: the rows a section order lays out in, for the tests.

### Tests

- `test/batches.test.mjs` (**verified** 2026-12-06):
  - `spillsRight`: a grid of two cards at 150 px, also inside a stack; not at 324 px, not masonry, not one card.
  - Three grids and a tile: no spilling section has a section after it in its row, every section once, in no more rows
    than first fit's. Three island grids too. A screen without a spiller keeps first fit's order.
  - The whole corpus, planned as `device.mjs` plans it: no spilling section has a case after it in its row.
  - With `sectionOrder` back to first fit alone, the rule and corpus tests fail.
- Re-packing the whole corpus (1999 cases, 198 screens, 134 of them packed sections): `exp/vitro`'s order left 19
  spilling sections with a case after them in their row; this one leaves none. Rows: 3013 before and after; no screen
  grows, and the screen count doesn't depend on the order.
- The device run of the pull request draws the whole corpus (it changes the harness); see the pull request for its
  numbers.

### How to reproduce

```sh
gh run download 47631562302 --repo GlassworksHQ/glassworks -n vitro-parity-11 -D /tmp/c
./gradlew --max-workers=2 --no-daemon :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' \
  -PvitroDeviceParity=/tmp/c/build/vitro-parity-device
# A card's slot and the slot each text belongs to: who spills where
b=$(grep -l s-mushroom-title-alignment-empty /tmp/c/build/vitro-parity-device/b*/batch.json | head -1 | xargs dirname)
python3 -c "import json,sys;d=json.load(open(sys.argv[1]))['dump'];print(d['slots'][:3]);print(d['texts'][:3])" "$b/vitro.json"
```

## The lists' checkboxes after an availability change: a stale `:has()`, matched again (#1796, 2026-12-09)

### Question

`t-todo-list-available-to-unavailable` and `-unavailable-to-available` passed on some runs and failed on others, at
every width, with no change to the to-do list (#1796): run 48296171466's shard 4 named their 8 `device-known.json`
entries as passing by a clear margin, and run 48303838747's shard 4, with the entries pruned, failed all 8 (ink
58.5–64.2%, region Δ0.19–0.23). Which side is nondeterministic, and can the capture wait for the settled state?

### How we got here

- **Which side moves** (**verified**, the strips). In the failing CI capture GeckoView's checkboxes are at the opacity
  they had before the change (bright after going unavailable, dimmed after coming back), and Vitro's at the end state's.
  In a passing capture both sides are at the end state's, which is also what the host harness's headless Chromium
  reference has. So Vitro draws the same every time, and the reference doesn't: this is the Gecko quirk of "The
  checkboxes: GeckoView's bug" above, which only *sometimes* shows.
- **It reproduces on METIS** (**verified**, slot A, emulator API 29, the cases of CI's screen `b208` alone, which
  `device.mjs` plans as one screen exactly as the whole corpus's shard 4 does: the two cases, `t-todo-list-removed-to-added`
  and seven toggle-group and vertical-stack transitions). Main (45d213cef), 10 runs: 7 pass, 3 fail (runs 4, 5 and 7),
  each time all 8 card-widths together, the failures with CI's numbers (`w324 …-unavailable-to-available`: ink 58.5%).
- **Nothing the harness waits on tells the two apart.** The web dumps of a passing and a failing capture have the same
  flags (every `*Pending` 0, `loaded`, `stable`) and similar timings (26.4 s and 28.0 s to settle).
- **What the page holds** (**verified**, a temporary probe, not committed, that read each `ha-checkbox`'s input
  `disabled` and its `[part~=base]` opacity before every settle probe, and tagged each element to see whether HA made a
  new one). Before the change the screen has 48 checkboxes (two lists at four widths), 24 disabled. After it there are
  72 (the removed-to-added list appears), the 48 old ones the same elements as before: HA's keyed `repeat` flips
  `disabled` in place, as read on 2026-12-02. On main, 5 more runs: on 3 the first probe after the change finds all 48
  stale (the 24 that went unavailable still at 1, the 24 that came back still at 0.5), and they stay stale through
  every later probe and the capture, which fails; on the other 2 none is ever stale, and the capture passes. So it
  isn't a matter of waiting: on each run Gecko either matches the rule again when `disabled` flips or never does, and
  no later probe, frame or redraw brings it back. Over the 15 runs on main, 6 failed.
- **Gecko is still wrong on its own** (**verified**, desktop Firefox 161 headless, a page with no HA): a shadow root with
  `:host [part~=base]:has(input:disabled){opacity:.5}` keeps the label's first opacity when the input's `disabled`
  flips, whether the rule comes from a `<style>` or an adopted sheet.

### What makes Gecko match it again

Each variant flipped `disabled` after the label's first style, then read its opacity (desktop Firefox 161, **verified**):

| After the flip | Opacity | Notes |
|---|---|---|
| nothing | stale | also two animation frames later |
| the shadow root's `adoptedStyleSheets` assigned the same sheets again | right for adopted sheets, stale for a `<style>` | |
| an empty `<style>` added to the shadow root and removed | right | changes the DOM |
| the host `display: none` and back | right | lays the card out again |
| the label's `part` set to the same value | stale | |
| **one more, empty, sheet adopted, then the root's own again** | **right**, both kinds | no layout, no DOM change |

A change to a shadow root's sheets makes Gecko match every element in it again.

### Fix

`lib/devicepage.mjs` (`hasSettle`, in the device probe, before the page is read, on the settle loop's probes and the
capture's): each shadow root whose sheets (adopted, `<style>` or `<link rel=stylesheet>`, a rule inside `@media` too) have a selector with both
`:host` and `:has(` adopts one more, empty, sheet and then a copy of its own again (`adoptedStyleSheets` is a live array,
which the first write would otherwise grow). Each sheet is read once a probe, so one changed since (`insertRule`, `replaceSync`) is read again. The web dump's `hasRestyled` counts the roots.
On `b208` that's 77 every probe: 72 `ha-checkbox`, 4 `ha-button` and `hui-root`. It changes nothing an engine already
matches again (Chromium), and nothing HA sees: no DOM, layout or state change.

### Tests

- `GW_VITRO_DEVICEPAGE_E2E=1 node --test tools/vitro-parity/test/hassettle.e2e.test.mjs` (Chromium, stand-in
  checkboxes styled as Web Awesome's, one through an adopted sheet with the rule in `@media`, one through a `<style>`,
  next to a root without the rule; **verified**): every probe restyles the two roots with the rule (two writes each) and
  not the third; the page keeps its own sheets, and the checkboxes read the state they're in. A sheet changed after a probe
  (`insertRule`, then `replaceSync` keeping the rule count) is read again on the next, and a `<link rel=stylesheet>`
  in a shadow root counts; both failed with the first version's page-long memo and `<style>`-only lookup. Both failed before
  `hasSettle` (`hasRestyled` undefined). Mutants, each killed: no call in the probe; no copy of the live array; adopted
  sheets only; no `@media`; every root; the root's own sheets not put back.
- The same `hasSettle` in desktop Firefox 161 (**verified**): two stale checkboxes of each kind read the end state after
  it, a root without the rule isn't touched, and five probes leave every root's sheets as they were.
- **On the device** (**verified**, METIS slot A, `b208`, the 8 entries gone from `device-known.json`): 10 runs, 10 pass
  at every width. With the temporary probe on as well, 5 more: the probe after the change found 48 stale checkboxes on
  two of them, and the next one, after `hasSettle`, none; every capture passed. 15 of 15 with the fix, against 9 of 15
  on main. The shopping list's two cases, same
  cause (screens `b205` and `b206`), 3 runs each with the fix: 6 of 6 pass by a clear margin at every width, so their 8
  entries go too.

### What changed

- `device-known.json`: the 16 `t-todo-list-*` and `t-shopping-list-*` availability entries under #1425 are gone. The
  six thermostat and humidifier dial entries stay with it: they're HA's bug, waiting for the frontend pin to move.
- No Vitro change: Vitro already drew the end state.

### How to reproduce

```sh
# The screen CI draws the to-do cases on (shard 4 of the whole corpus), on one emulator; run it a few times
c=t-todo-list-available-to-unavailable,t-todo-list-removed-to-added,t-todo-list-unavailable-to-available
c=$c,t-toggle-group-removed-to-added,t-toggle-group-state-on-dimmed-to-off,t-toggle-group-state-on-dimmed-to-on-low
c=$c,t-toggle-group-unavailable-to-available,t-vertical-stack-added-to-removed
c=$c,t-vertical-stack-available-to-unavailable,t-vertical-stack-removed-to-added
tools/vitro-parity/device.sh --serial emulator-5584 --cases "$c" --out /tmp/b208
python3 -c "import json,sys;print(json.load(open(sys.argv[1]))['dump']['hasRestyled'])" /tmp/b208/b000/web.json
```

## A Windows emulator against the showcase fake in WSL (2026-12-17, #2867)

### Question

On a Windows host that builds in WSL, T3's device tools start the Android emulator from Windows (its own adb), while the showcase fake HA (`tools/vitro/showcase_ha.py`) runs in WSL. How does the app on that emulator reach the fake? The devparity runner's own emulator (started in WSL) isn't affected.

### What we tried (#2833's and #2893's device checks, 2026-12-16 and 12-17)

- **The emulator's host alias** (10.0.2.2), pointed at the fake's WSL port: no connection. The alias reaches Windows' loopback, and wslrelay forwards that to WSL. But the app's client half-closes the connection after its request, and wslrelay drops a half-closed connection before the reply. **Verified.**
- **`adb reverse`** from Windows' adb: doesn't reach WSL either. **Verified.**
- **A Windows-native listener** on the same port: works. **Verified.**
- **A TCP relay on Windows' loopback that never passes the client's half-close upstream**, in front of wslrelay: works. It carried every page, the websocket and the camera streams. **Verified.**

### Result

The relay is now committed as `tools/vitro/tcp_relay.py` (standard library only, loopback addresses only). `showcase_ha.py --avd-relay PORT` starts it on the Windows side and stops it with the fake (Ctrl-C, SIGTERM, or the fake dying: the relay ends when its stdin pipe does):

    python3 tools/vitro/showcase_ha.py --port 8091 --avd-relay 8093
    # in the app on the emulator: http://10.0.2.2:8093

It needs a Windows `python.exe` on WSL's PATH (or `GW_WINDOWS_PYTHON`). Checked live on the build host (2026-12-17): the manifest came through the relay. After a SIGTERM, and again after a SIGKILL of the fake, the relay's port was closed. **Verified.**

Two more things the app needs from the fake on such a run:
- **A manifest named like HA's:** #2901.
- **The settings extras** (`vitro`, `hide_header`, `hide_sidebar`) count only on an explicit `dev.glassworks.MainActivity` start, not through the launcher alias. **Verified** on #2893's run.

## The screen can be seconds behind HA's page (#3504, 2026-12-22)

### Question

HA's camera dialog was sometimes captured with its "Live" badge and fullscreen button, although the probe had hidden both and read their opacity as 0. Three screenshots a second apart agreed. Is the probe wrong, or the screenshot?

### What we tried

All on the local parity emulator (API 29, `swangle_indirect`, the full 1620 x 8100 px canvas), held to four CPUs while other builds ran on the host. In one open dialog, a scratch copy of the run showed HA's controls, hid them with the capture's own frozen probe and took a screenshot, over and over.

- **As it was:** in 10 of 20 screenshots taken straight after the probe, the controls were still there. In 3 of the 8 followed up they still were a second and another probe later, with their computed opacity 0, no animation left on them and animation frames arriving within a millisecond. **Verified.**
- **Hiding them with `visibility: hidden` too, and waiting two animation frames:** no better. 13 of 20, and 7 of 13 a second later. So this isn't a repaint Gecko forgets, and the page's own frames don't say what's on the screen. **Verified.**
- **A mark the page draws, looked for on the screenshots:** it took 6 to 12 s and 2 to 5 screenshots to appear (a screenshot takes one to two seconds of that itself), and about 2 s to go. The controls were still there before it in 3 of 9 rounds, and after it in none. **Verified.**

### Result

The screenshot is old, not the probe wrong: on a loaded emulator, what the screen shows can be seconds behind the page. Screenshots that agree only say that the screen held still.

Before a camera dialog's capture, HA's page now puts a magenta mark over the middle of the dialog (`frameMark` in `tools/vitro-parity/lib/devicepage.mjs`), and the run waits until a screenshot shows it (`FrameMark.kt`). Then the page takes it away, and the run waits until it's gone. The controls were hidden before the mark came, so the frame without the mark is without them too. A screen that doesn't get there in 40 s fails the case with that reason, and nothing is compared. The picture that's kept is searched for the mark as well: one that still has it fails the same way.

With the real run, held to four CPUs, both flaky cases at all four screen sizes: 16 pictures, none with the controls or the mark. The wait took 1.2 to 13.3 s a screen, 2.6 s in the middle, with 3 to 6 screenshots. **Verified.** Each result has it as `frameMark`.

Only camera dialogs wait for it: no other screen has shown this so far. The same call would work for any dialog.

## A screen of Bubble Card pages runs out of time (#3564, 2026-12-22)

### Question

A screen with 8 to 12 Bubble Card web cards kept missing CI's 57 s wait, on pull requests that had nothing to do with it (#3546, #3581, #3613). How many web cards can a screen hold with room to spare?

### What we tried

The times of every screen of six CI runs (51200252468, 51200278051, 51204294061, 51218782980, 51218786155 and what 51233269845 had drawn by then), read from their artifacts: 5723 screens, 538 of them with web cards. **Verified.**

| Screen's web cards | Pages | Screens | Wait until all had drawn: middle, longest | Out of time |
|---|---|---|---|---|
| Bubble Card | 8 | 6 | 52 s, 57 s | 3 |
| Bubble Card | 12 | 20 | 33 s, 58 s | 4 |
| Bubble Card | 2 to 4 | 6 | 3 s, 13 s | 0 |
| mini-media-player | 6 to 8 | 27 | 11 s, 51 s | 0 |
| mini-media-player | 2 to 4 | 10 | 5 s, 16 s | 0 |
| Mushroom cards, without run 51204294061 (below) | 12 | 64 | 8 s, 37 s | 0 |

- On the Bubble screens that ran out, the CPU was stalled for 26 to 83% of the time. **Verified.**
- The number of pages doesn't tell. Twelve Mushroom pages are quick, and eight Bubble pages aren't. That a page's cost is its card's script, which each page runs whole, fits this and is **inferred**.
- Nine Mushroom screens of one run (51204294061) also missed two pages each, with the CPU stalled far less (9 to 43%). That's something else: no other run had one, and this limit doesn't touch it.

### Result

`MAX_ISLAND_LOAD` in `lib/batches.mjs` caps a screen's island work at twelve ordinary pages, and a Bubble Card or mini-media-player page counts for three. That leaves four of either on a screen. The whole corpus takes 9 more screens (1056 instead of 1047), about 380 s more in all by the planner's own weights, and still 31 shards. A flat limit of four pages would have taken 65 more screens and two more shards.

## Small text a third of a pixel over scored as a wrong shape (#3729, 2026-12-23)

### Question

`w498/gas-flow-sankey` and `w498/rtl-he-gas-flow-sankey` failed the shape check (SSIM 0.41 and 0.42, the limit is 0.50), with everything else about them right. The other 170 water and gas pictures matched. What differs?

### What we tried

From the pictures of umbra's device run of `5ff140f663` (API 29 emulator, GeckoView, density 1.5):

- **The letters.** Each letter's middle, in "Ground floor", "Kitchen", "Fireplace" and "Untracked consumption", 7 to 10 CSS px tall: most are within 0.02 device px, and some sit 0.25 to 0.45 px further right in Home Assistant. It comes in steps of about a quarter px and doesn't add up along a word. **Verified.** Why is **not known** (below).
- **Drawing the names with exact advances** (`SUBPIXEL_TEXT_FLAG` and `LINEAR_TEXT_FLAG`): all 172 pictures scored the same to the last digit. A dead end.
- **Drawing them letter by letter**, each letter's advance rounded to 1/60 CSS px as Gecko does in its layout: `w498/gas-flow-sankey` went from 0.41 to 0.66, but `w498/energy-sankey` from 0.77 to 0.63 and `w498/water-sankey` from 0.73 to 0.65, and the Hebrew one stayed at 0.42. So that isn't the rule, or not all of it, and it would cost every panel a draw call a letter. A dead end.
- **The square that failed.** One in the whole picture: it holds the band behind the text, flat, and the tail of the last letter at its very edge. The check lets Vitro's square sit up to 2 CSS px away, in whole CSS px. The word is between two of those places.

- **A finer check.** Trying a square that fails at half CSS px too brought the crop from 0.47 to 0.63, and kept a missing (0.10), another (0.17), a backwards (0.22 to 0.36) and a misplaced label (0.14 to 0.23) red. But it let through what #3628's tests hold as wrong: with half steps over the whole 2 px, a chart line 2 px off or 3 px short passed, and a label with other last letters came to 0.503. With half a px sideways only, a line 3 px short still passed (measured with a Python port of the check). Not used.
- **Another height.** One grid row taller (`grid_options: rows: 7`), where the names are a little larger: the two pictures at 498 px scored 0.45 and 0.41. Still red.

### Result

The check stays as it is. Only the numbers under the names (`show_values`) make the names small enough to fall between two steps, so `gas-flow-sankey` draws without them now. `rtl-he-gas-flow-sankey` is left out. The two would have checked the live gas flow's numbers beside its meters, at 498 px in English and at four widths in Hebrew. What holds that instead:

- `gas-flow-sankey-no-meter` draws the numbers of a live gas flow at all four widths, and the live water flow draws them with its meters, through the same code.
- `theGasOfNowIsInItsMetersUnit` holds the unit, and `EnergyOracleTest` compares the nodes, the bands and the numbers with what Home Assistant's own card gives for a home with gas meters.
- `rtl-he-water-sankey` is the mirrored flow in Hebrew, over a period. A live flow in Hebrew has no picture case.

**Not checked:** why Gecko places those letters where it does.
