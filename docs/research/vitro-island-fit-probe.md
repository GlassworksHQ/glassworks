---
topic: display
evidence: verified
---

# Vitro islands in a panel view: why a viewport-fit card's clock digits were cut on the Mirror

**Status (2026-12-04): fixed in current `exp/vitro`, cause not isolated.** On the real Mirror, the build it ran
(a legacy test build of `exp/vitro` at `0c9d7a0b3`, 2026-11-28) cut the clock's digits flat at one row. A legacy test
build of `exp/vitro` at `b8d0395f9` (2026-12-04) draws the same dashboard whole on the same Mirror. On emulators, a
made-up card with the same mechanism drew whole on API 29 (GeckoView 159) and API 23 (GeckoView 144, the legacy engine
the Mirror runs), and none of the four suspects in Vitro's island showed up. Which of the 655 commits between the two
builds fixed it wasn't bisected: that would take a reinstall on the Mirror per step, for a bug current code no longer has.

Device: Android emulators only (`gw_devparity_api29`, Android 10, arm64; `vlf_api23`, Android 6, arm64), both on
`swiftshader_indirect`. Tools: `IslandFitProbe` (engine-vitro's androidTest), Clarity's fake Home Assistant
(`tools/perf/fakeha.py`) with a throwaway home module, desktop Firefox for a first check. Vitro at `exp/vitro`
`ae451e27f`.

## Question

The maintainer sent a photo of the Mirror showing the clock digits' tops cut. It's a dashboard with one `type: panel`
view holding one custom card, which Vitro draws in a web island. The round tops of the big digits looked sliced flat
at one height, roughly the top of a "1", while the small label above them was whole. HA's own frontend in GeckoView
draws the same dashboard whole on the same Mirror. A cut-off clock is plainly visible, so under the parity triage
rule it's a real bug, if Vitro causes it.

## How we got here

The card is private, so everything here uses a **synthetic card with the same mechanism**:

- `:host { display: block; height: 100vh; overflow: hidden }`, black background;
- a 1080 × 1920 px stage, absolutely positioned, `transform-origin: 0 0`;
- `_fit()`, run on start, on `resize` and from a ResizeObserver on the host: `top = max(0, getBoundingClientRect().top +
  scrollY)`, `H = max(200, innerHeight - top)`, the host's inline height set to `H` px, then the stage scaled by
  `s = min(W / 1080, H / 1920)` and centered with `translate((W - 1080s) / 2, (H - 1920s) / 2) scale(s)`;
- in the stage, a 22 px uppercase label (weight 600, `letter-spacing: .14em`), then a 164 px clock (weight 300,
  `letter-spacing: -.045em`, `line-height: .95`, `margin-top: 14px`, `font-variant-numeric: tabular-nums`) with a
  46 px "PM" after it;
- the font stack `"Google Sans", "Product Sans", Inter, system-ui, sans-serif`. Android has neither of the first two;
- `getGridOptions()` answers `{columns: "full", rows: "auto"}` and `getCardSize()` answers 12.

At the Mirror's 1080 × 1920 px and density 1.5 (720 × 1280 CSS px), the stage scales by 0.667, so the clock draws at
109 CSS px, 164 device px.

The four suspects in Vitro's island, and how each could cut the clock:

- **(a)** The island page's viewport (`innerHeight`, `100vh`) differs from the slot Vitro gives the panel card, so
  `_fit` centers or scales against the wrong height.
- **(b)** The island's capture or clip starts below the card's top: a scroll offset, or a `top` that isn't 0 in the
  island page.
- **(c)** A line-box or glyph-overflow clip at the island's edge: with `line-height: .95`, ink can paint above the line box.
- **(d)** The island takes the card's height from what it measured, which feeds back into `innerHeight`.

Reading the code first narrowed them. A panel view builds its one card with `fillViewport = true`
(`ui/VitroView.kt`, `buildViewTree`). The island's GeckoView then takes `MATCH_PARENT` of the view. The island page sets
`html, body` and `#mount` to `100vh` with `overflow: hidden`, and the panel ignores the page's `resize` reports for
a full-screen island (`cards/WebIslandCardView.kt`, `handleIslandMessage`), so (d) has no loop to run (**read**). That
left a picture to take: the card on a device, in an island and in HA's page.

A crop of the photo gave one more clue. The clock's colon has its lower dot on the baseline. That is Roboto's colon.
The bundled Inter raises the colon between digits (its contextual alternates), and it does so in an island. Every Inter
island in the runs below shows the raised colon. So the Mirror's island most likely drew the clock in Roboto. That
points to a build from before 2026-12-02, when island pages got the bundled Inter, or to Inter failing to load there.
It also means the font alone can't be the difference from HA's page, which draws Roboto too.

## What we tried

1. **Desktop Firefox, the card alone** (2026-12-04, verified). The card on a bare page with the island's
   `@font-face` for the bundled Inter, and the same page without it, at 540 × 960:
   ```
   $ firefox --headless --profile <throwaway> --window-size=540,960 --screenshot ff-inter.png file:///…/inter.html
   ```
   Both drew the digits whole. Desktop Gecko on macOS rasterizes with CoreText, so this only rules out the card's
   CSS on its own.

2. **API 29, GeckoView 159** (2026-12-04, verified). `gw_devparity_api29` at `wm size 1080x1920`, `wm density 240`,
   on an adb server of its own (`ADB_USB=0 ADB_MDNS=0`, its own port). The fake HA served one panel view with the
   synthetic card as a Lovelace module resource, reached through `adb reverse`. The androidTest APK was built at
   `ae451e27f`.
   ```
   $ ./gradlew --max-workers=2 --no-daemon :engine-vitro:assembleDebugAndroidTest -PvitroDeviceAbi=arm64-v8a
   $ adb shell am instrument -w -e fitUrl <page> -e fitEngine web|vitro -e fitHold 100 \
       -e class dev.glassworks.engine.vitro.device.IslandFitProbe dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner
   $ adb exec-out screencap -p > <case>.png
   ```
   | Case | What drew | Digits |
   |---|---|---|
   | GeckoView alone, the card page with Inter | Inter | whole |
   | GeckoView alone, without Inter | Roboto | whole |
   | HA's frontend in GeckoView, the panel view | Roboto | whole |
   | Vitro, the panel view (island) | Inter | whole |

   In the island, the label's left edge sat at 63 device px. The stage at `s = 720 / 1080 = 0.667` puts it at
   (56 + 6) × 0.667 × 1.5 = 62. So the card fit to the full 720 × 1280 slot, and nothing sat above it: that rules out (a)
   and (b) here. Nothing cut the digits' ink, so (c) didn't show either.

   HA's page in this probe fit its card to 1224 of 1280 CSS px, leaving HA's background in the bottom 84 device px.
   The card measured its `top` before the test extension hid HA's header, and nothing resized it after. That comes
   from the harness, not from anything a panel does.

3. **API 23, GeckoView 144, the legacy engine** (2026-12-04, verified). `vlf_api23` turned to portrait
   (`settings put system user_rotation 1`: its 1920 × 1080 display at 240 dpi becomes 1080 × 1920). `wm size` alone
   left the page in landscape. The APK was built against `:engine-gecko-legacy` with core library desugaring, as the
   probe's KDoc describes. Vitro logged `fallback=GeckoView 144.0.2 (legacy, Home Assistant only)`. Three snags,
   each fixed before the runs that count:
   - `adb reverse` didn't work on this emulator (`more than one device/emulator` by its tcp serial, connection
     refused by the emulator serial), so the pages came from `http://10.0.2.2:<port>`, QEMU's alias for the host.
   - The legacy lockdown refused the island server (`127.0.0.1:<port> isn't the Home Assistant address the panel
     started with`) until the probe passed it `localOrigin`, as `GenericApp.geckoSettings` does.
   - Without desugaring, the island bridge failed (`Failed resolution of: Ljava/util/Base64;`, then
     `Connection lost. Reconnecting…`). With it, the bridge answered `101`.

   | Case | What drew | Digits |
   |---|---|---|
   | GeckoView alone, the card page with Inter | Inter | whole |
   | HA's frontend in GeckoView, the panel view | Roboto | whole (HA's header showed: the test extension's header hiding doesn't take on 144) |
   | Vitro, the panel view (island) | Inter | whole |

4. **The card in the system font in an island** (2026-12-04, not run). A second view asked the card for
   `system-ui, sans-serif`. The fake HA serving the runs was an older copy without that view (the restart failed with
   `Address already in use`), so this case drew the first view again. There is no Roboto island screenshot yet.

5. **The real Mirror, both builds** (2026-12-04, verified). lululemon Mirror, Android 6.0.1, 1080 × 1920 px, the
   generic app's legacy build (GeckoView 144), Vitro on, the maintainer's own dashboard (one `type: panel` view
   holding the card). adb over the network, on an adb server of its own. The old build's commit comes from the
   installed APK's `META-INF/version-control-info.textproto`. Home Assistant's presence automation keeps the Mirror
   dark when no one is in front of it (Glassworks' backlight-off sleep: a black screen over the page), so a
   screencap is black then. The kiosk's own test hold lights it without changing any setting, and ends by itself:
   ```
   $ adb shell am start -n dev.glassworks.generic_android.legacy/dev.glassworks.MainActivity --ez test_hold true --ei test_hold_s 25
   $ adb exec-out screencap -p > hold.png
   $ adb shell am start -n dev.glassworks.generic_android.legacy/dev.glassworks.MainActivity --ez test_hold false
   ```
   The first row of the digits with any lit pixel (luma above 128, across the clock's columns) tells a cut from a
   round top:

   | Build | Digits | First lit row (device px), lit pixels in it | Next rows |
   |---|---|---|---|
   | `0c9d7a0b3` (2026-11-28), screencap at 8:23 AM | cut | 98: 177 | 157, 131, 119 |
   | `b8d0395f9` (2026-12-04), screencap at 9:40 AM during the test hold | whole | 90: 31 | 50, 76, 88 |

   A round or pointed top starts with a few pixels and widens. The old build's first row is its widest, a straight
   edge across every digit, 8 device px below where today's build starts the digits. The rest of the dashboard drew
   the same in both. Both screencaps, like the photos, show the colon's lower dot on the baseline: Roboto, not the
   bundled Inter, though `b8d0395f9`'s island page declares Inter and the Mirror has no Google Sans, Product Sans or
   Inter of its own (`/system/fonts`). The Mirror's logcat says nothing about the font load.

## Result

| Suspect | Emulators (API 29 / GeckoView 159, API 23 / GeckoView 144) |
|---|---|
| (a) viewport differs from the slot | Ruled out: the card fit to the full 720 × 1280 slot, scale 0.667 (**verified**) |
| (b) capture or clip below the card's top | Ruled out: the label and digits drew in full, nothing above them (**verified**) |
| (c) line-box or glyph clip at the island's edge | Not seen on either Gecko: the only edge is the screen's (**verified**) |
| (d) measured height feeds back into `innerHeight` | No loop: the panel ignores a full-screen island's resize reports (**read**, `cards/WebIslandCardView.kt`) |

**On the real Mirror** (step 5): cut on `0c9d7a0b3`, whole on `b8d0395f9`. The cut was a straight edge 8 device px into
the digits, which fits a clip at the clock's line box or at a layer's edge more than a misplaced card, but which
island change between the two builds removed it is unknown.

Vitro's island draws this card whole on both Geckos on an emulator. Whatever cut the Mirror's digits is outside what
these runs reach: the Mirror's real GPU (an Adreno where the emulators render in software), the island code of the build
it runs, or something else on that device.

**Side finding** (2026-12-04, verified on the API 23 emulator). On GeckoView 144 / Android 6, the bundled variable
Inter ignores its weights. The 600 label draws lighter than 600 and the 300 clock heavier than 300, in GeckoView alone
and in Vitro's island alike. GeckoView 159 on Android 10 draws both weights. So islands on the legacy engine draw Inter at
roughly one weight, where HA's page on the same device draws Roboto at the weights asked for. Filed as #1474.

## How to reproduce

Every step is on an emulator and writes only the emulator's app data and screen settings, which you can put back.

1. Write a throwaway home module for `tools/perf/fakeha.py`: one `type: panel` view holding the card, and the card's
   script served as a Lovelace module resource (a home's `HANDLERS["lovelace/resources"]` and `http_get`). Run it on
   127.0.0.1.
2. Take the heavy lock and an emulator of your own with its own adb server (`ADB_USB=0 ADB_MDNS=0`, a port no one
   else uses). Set the screen to 1080 × 1920 at 240 dpi: `wm size` and `wm density` on API 29, a portrait
   `user_rotation` on a landscape API 23 image.
3. Build and install engine-vitro's androidTest APK. For the legacy engine, make the two local changes in
   `IslandFitProbe`'s KDoc.
4. Run `IslandFitProbe` once with `fitEngine web` and once with `vitro`, and take `adb exec-out screencap -p` during
   each hold.
5. Undo: `wm size reset`, `wm density reset`, the rotation back (`user_rotation 0`, `accelerometer_rotation 1`),
   uninstall the test package, stop the emulator and your adb server, release the locks.

## Open questions

- **Which change fixed the cut.** Bisecting `0c9d7a0b3..b8d0395f9` on the Mirror would answer it, one reinstall per
  step. Only worth it if the cut comes back.
- **Why the Mirror's island draws Roboto.** On the API 23 emulator the same island drew the bundled Inter. On the
  Mirror, `b8d0395f9` still shows Roboto's colon. Whether the font request to the island server fails there, or
  GeckoView 144 on the Mirror rejects the face, isn't known. It doesn't hurt parity: HA's page there draws Roboto too.
- **The card in Roboto in an island** (run 4 above), on both Geckos.
- **Whether the legacy engine's Inter weights** (the side finding) can be fixed in the island, for example with
  static faces per weight (#1474).
