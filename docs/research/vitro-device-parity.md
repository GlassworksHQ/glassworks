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

## Open questions

- The whole corpus: CI's `vitro-parity` shards run it on every PR. Its triage goes into issues and `open.json`,
  and the host-only artefacts (text weight) into the host harness's gates.
- The tablet and Mirror sizes: the driver takes `--frames tablet`. The Mirror runs Android 6 and the legacy Gecko,
  so it needs an API 23 image to be like for like.
