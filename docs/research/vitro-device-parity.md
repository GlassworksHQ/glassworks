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
with 8 px gaps, so a span-5 section needs 472 px of gaps alone, and its card overflowed under its neighbours. And
Vitro's compat rule hands any view with `max_columns` over 6 to HA's frontend ("Vitro clamps to 1-6 whole columns"),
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

## Open questions

- More Info cases, cases with their own stylesheets and `route: frontend` cases aren't drawn on the device yet, so
  nothing judges how they look since the host stopped judging pixels (#1012's Mirror More Info centering, for one).
- The calendar card's desktop toolbar (870 px and up) is out of the widths' reach: a fifth width would need a
  section wider than Vitro lays out.
- Text width and weight across card types: answered in [vitro-device-typesetting.md](vitro-device-typesetting.md).
