---
topic: method
evidence: verified
---

# Vitro parity on the device: which of the host harness's differences are real

**Status (2026-11-28): working.** The device run draws HA's frontend in GeckoView and Vitro on one API 29 emulator.
On a 60-card slice it confirms that the host harness's heavier text is an artefact of the host. It also finds real
differences that the host had accepted as drift.

Device: Android emulator, API 29 `google_apis` arm64-v8a with SwiftShader (this Mac), 1440×3600 px at 240 dpi (the
S1's 960 CSS px width at 1.5). CI runs the API 29 `default` x86_64 image. Tools: `tools/vitro-parity/device.sh`,
`device.mjs`, `DeviceParityReportTest`.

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

## Open questions

- Text width and weight across card types: answered in [vitro-device-typesetting.md](vitro-device-typesetting.md).

- The whole corpus: CI's `vitro-parity` shards run it on every PR. Its triage goes into issues and `open.json`,
  and the host-only artefacts (text weight) into the host harness's gates.
- The tablet and Mirror sizes: the driver takes `--frames tablet`. The Mirror runs Android 6 and the legacy Gecko,
  so it needs an API 23 image to be like for like.
