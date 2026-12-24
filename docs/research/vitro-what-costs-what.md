---
topic: perf
evidence: verified
---

# What costs what: where does Vitro spend a wall panel's time today?

**Status (2026-12-23): measured on main at `c069081127`.** Scrolling and More Info have nothing left to fix on either panel. What costs the most is drawing a frame, whatever changed in it, and on the Shelly XL a frame costs about three times as much as on the S1 Plus. Measure again after the next release and compare.

Devices: Aqara Panel Hub S1 Plus (Android 10) and Shelly Wall Display XL (Android 11). A test app with Vitro alone and made-up homes, screen on and dim. No web cards and no live cameras. Three runs each unless it says otherwise.

## Question

Where do CPU, time and memory go now, and is anything left that would be worth a fix?

## How we got here

Vitro's speed had been worked on one page and one symptom at a time. This is one set of measurements of everything a person notices, taken on the same day and the same code, so that the next piece of work is picked by its size and the next release has something to be compared with.

## What we tried

**1. Everyday use** (2026-12-23, verified)

| | S1 Plus | Shelly XL |
|---|---:|---:|
| Heavy page: first screen there, first time | 0.18–0.22 s | 0.26–0.29 s |
| Heavy page: all of it, first time | 1.30–1.54 s | 1.46–1.50 s |
| Heavy page: all of it, built again | 1.16–1.35 s | 1.34–1.42 s |
| Typical page: all of it, first time | 0.54–0.55 s | 0.53–0.60 s |
| Back to a view that was kept | 0.08–0.14 s | 0.10–0.19 s |
| Scrolling, any page: frames over 25 ms | none | none |
| More Info fully open | 0.35–0.40 s | 0.16–0.21 s |
| Standing still, clock with seconds: app CPU, share of a core | 1.2–1.3% | 4.8–5.0% |
| Ten changes a second: app CPU, share of a core | 12.2–12.9% | 25% |
| Memory at the start | 114–117 MB | 102–110 MB |
| Memory after ten switches between views | 177–197 MB | 174–178 MB |

While the heavy page is being built, the main thread is never busy for more than 67 ms in one go. More Info's difference is probably Android's own animation speed, which is full length on the S1 and half on the XL (read, not tested).

**2. What one frame costs** (2026-12-23, verified, one run). A small number changes over what is behind it. CPU time of the whole app for each frame:

| Behind the number | S1, 1 a second | S1, 10 a second | XL, 1 a second | XL, 10 a second |
|---|---:|---:|---:|---:|
| Nothing | 6.0 ms | 4.2 ms | 21 ms | 12 ms |
| Dashboard without its cards | 6.2 ms | 4.6 ms | 25 ms | 13 ms |
| Half of the cards | 7.0 ms | 5.1 ms | 40 ms | 25 ms |
| Typical dashboard (measured twice) | 8.0 / 6.0 ms | 5.6 / 5.7 ms | 45 / 52 ms | 30 / 35 ms |

- The S1 draws only the changed part again. The XL draws the whole window every time, because its maker switched partial redraws off (`debug.hwui.use_partial_updates` is `false`). An app can't change that, and we leave the panel's setting alone.
- No single thing stands out in what the XL's render thread does: icons and other shapes 9%, rounded edges 8%, plain rectangles 12%, text 6%, walking the views 13%, handing the frame over 7%. These groups overlap.
- Layers for single cards, which Vitro already uses, help the XL: without them a frame went from 45 to 52 ms and from 30 to 34 ms.
- The XL runs at about 750 of its 1,800 MHz while a frame a second is all there is to do, so part of its time per frame is a slow clock.

**3. The whole dashboard as one picture** (2026-12-23, verified, two rounds on each panel for ten changes a second). A hardware layer round the dashboard, so that a panel that redraws everything only copies it. **Don't build this.** With the number lying on top, a frame on the XL fell from 45 to 25 ms. With the changes inside the dashboard, which is what happens in a home, almost nothing is left:

| App CPU, share of a core | S1, as now | S1, one picture | XL, as now | XL, one picture |
|---|---:|---:|---:|---:|
| Ten changes a second | 11.5 / 11.8% | 11.8 / 11.6% | 23.4 / 23.3% | 20.9 / 21.3% |
| Clock with seconds | 0.9 / 0.9% | 1.6 / 1.4% | 4.6% | 4.4% |

It would save about 2 points on one panel, cost more on the other, and need special handling for web cards and live cameras: a layer draws the hole their picture shows through as pixels of its own.

**4. Stalls while a page opens** (2026-12-23, verified, three rounds). The longest time the main thread didn't answer:

| | S1 Plus | Shelly XL |
|---|---:|---:|
| Energy view with the last 7 days, first time ([#3601](https://github.com/GlassworksHQ/glassworks/issues/3601)) | 313 ms | 254 ms |
| The same view opened again | 176 and 183 ms | 141 and 124 ms |
| A tap on the power chart's legend | 53–98 ms | 43–67 ms |
| Sections view with about 120 cards ([#1549](https://github.com/GlassworksHQ/glassworks/issues/1549)) | 102–107 ms | 224–247 ms |

The energy home had six power sources with 2,016 points each. On the S1, over a third of the main thread's time went into the charts: adding up the sources, making their lines and drawing them. The sections view goes on in steps of about 50 ms after its first one, for about a second. We leave that as it is: smaller steps would make scrolling smoother in that second, and the view complete later.

**5. What a kept view takes** (2026-12-23, verified, one run). Vitro keeps up to three views built, so that a tab comes back at once. One that isn't on screen takes:

| | S1 Plus | Shelly XL |
|---|---:|---:|
| Heavy page | 45 MB (16 of them graphics memory) | 37 MB |
| Typical page | 21 MB | 13 MB |
| Energy view | 17 MB | 7 MB |

Android reports no graphics memory for apps on the XL, so its numbers may be too low. Android's low-memory signal (`RUNNING_LOW`) freed nothing in this test: only the picture cache listens to it (read from the code).

**6. Giving that memory back** (2026-12-23, verified, one run on each panel). Vitro keeps the home view, the one on screen and the one visited last. Any other goes half an hour after it left the screen. When Android runs low on memory, all go at once but the home view and the one on screen. In this run the heavy page was the one to go: five views opened, then the home view and nobody there.

| Memory of the app | S1 Plus | Shelly XL |
|---|---:|---:|
| Right after | 180 MB | 178 MB |
| After 20 minutes | 185 MB | 181 MB |
| After 35 minutes | 164 MB | 156 MB |
| **That one view gives back** | **17 to 22 MB** | **21 to 25 MB** |

- **When memory runs low**, both kept views go: from 179 to 148 MB on the S1, from 177 to 147 on the XL.
- **Coming back** to a dropped view takes 0.6 s for the typical page and 1.3 to 1.5 s for the heavy one, instead of about 0.05 s. Its first screen is there after a quarter of a second. It's scrolled to where it was, with the text somebody hadn't sent.
- **Taking a heavy view off the page** in one go held the XL up for 137 ms. A few cards at a time, no wait is longer than 25 ms on either panel.
- We first dropped views after 10 minutes and the last visited one after 30. That saved a little more, but a tab somebody uses by day became slow for memory nobody sees.
- The S1's graphics memory stays at about 70 MB even then: Android keeps it for the app's next drawing. So freeing only a hidden view's layers, which was the next idea, can't win much, and we didn't build it.

## Result

- **Fewer frames is the only thing that saves much** while values change. Sensors' numbers already wait up to 250 ms for each other ([vitro-numbers-together.md](vitro-numbers-together.md)), and that stays.
- **A clock with seconds costs one frame a second.** Behind photos it stops ([#3942](https://github.com/GlassworksHQ/glassworks/issues/3942)); in view there is no cheap way to save it.
- **Worth a fix:** the memory of kept views (done, see 6), and the energy chart's stall.
- **Not worth one:** opening the heavy page (its first screen is there in a quarter of a second), scrolling, More Info, and the one-picture dashboard.

## How to reproduce

The measurements used a test app and scripts that aren't in the repo. Any build can be checked by hand, read-only: open a page, wait for it to settle, and read the process's CPU time over a minute with `adb shell cat /proc/<pid>/stat` and its frames with `adb shell dumpsys gfxinfo <package>`. Memory is `adb shell dumpsys meminfo <package>`.

## Open questions

- Whether memory grows over hours of use. In 45 minutes on the XL it went from 112 to 114 MB after the first five minutes, and that run was too short to say more.
- Web cards and live cameras aren't in any of these numbers.
