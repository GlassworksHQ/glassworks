# Clarity report: google-pixel-tablet

Google Pixel Tablet, Android 17 (API 37), arm64-v8a, 8 cores, 7441 MB RAM, app 1.0.0-33a683a, GeckoView 159.0.

Graded compiled: speed-profile (cmdline, arm64, arm64-v8a). Clarity compiled the app before the runs, as an update does, from speed-profile (cmdline).

**google-pixel-tablet: Clarity B, a good wall panel for typical dashboards, with a camera. Held back by large dashboards: a camera takes 1.1 s to show its first frame and shows 100% of its frames; its stalls weren't measured in 3 of 3 run(s); the main thread is blocked for 0.9 s after the view is drawn. Cameras on heavy weren't measured fully, but that can't change the letter: heavy already falls short on blocking.**

Typical with a camera dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick, and scrolling is smooth. Bigger dashboards slow down: heavy blocks for 0.9 s after it is drawn. Memory isn't the limit (1301 of 3721 MB).

Not measured, and it can't change the letter (not a reason for provisional):

- heavy: 3 camera run(s) whose receiver counts left up to 1.0 s of the window out (getStats answered late): stalls n/a, not measured

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | good | 32 ms (32 to 40, n=3), good | 59.6 fps (59.4 to 59.6, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 78.8 ms (76.3 to 84.0, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 232 ms (192 to 264, n=3), good | 0 ms (0 to 0, n=3), good (usable at 232 ms (195 to 264, n=3)) | none | settled in 307 ms (286 to 314, n=3), good | dialog |
| typical-nocam (50 cards) | good | 32 ms (32 to 48, n=3), good | 59.3 fps (58.8 to 59.4, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 83.3 ms (79.9 to 84.8, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 534 ms (465 to 544, n=3), good | 0 ms (0 to 0, n=3), good (usable at 544 ms (465 to 617, n=3)) | none | settled in 312 ms (277 to 321, n=3), good | dialog |
| typical (50 cards) | good | 40 ms (32 to 40, n=3), good | 59.1 fps (59.0 to 59.1, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 86 ms (66 to 100, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 524 ms (455 to 568, n=3), good | 50 ms (0 to 116, n=3), good (usable at 669 ms (656 to 951, n=3)) | first frame 867 ms (707 to 1968, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 327 ms (324 to 361, n=3), good | dialog |
| heavy (120 cards) | neither | 40 ms (32 to 40, n=3), good | 59.1 fps (58.9 to 59.1, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 77.7 ms (55.0 to 93.7, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 33.3, n=3) | 481 ms (426 to 627, n=3), good | 864 ms (863 to 963, n=3), poor (usable at 2240 ms (2237 to 2507, n=3)) | first frame 1112 ms (1075 to 1890, n=3), 99.5 % (98.2 to 99.8, n=3) shown, stalls n/a, n/a | settled in 444 ms (437 to 463, n=3), good | camera, blocking |

Restart, app process to a usable reference dashboard: 1734 ms (1720 to 1783, n=3) (good; relaunched-by-system; first page about:blank). Engine ready 495 ms (488 to 507, n=3), not graded. Android's TTID n/a: the first frame of the kiosk's loading screen; not graded.
Viewport (CSS px, device pixel ratio): ((1280, 800), 2); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light cpu0 1262, cpu1 1197, cpu2 1098, cpu3 1098, cpu4 1491, cpu5 1491, cpu6 1277, cpu7 1277 MHz (medians); typical-nocam cpu0 1364, cpu1 1328, cpu2 1098, cpu3 1098, cpu4 1663, cpu5 1410, cpu6 1277, cpu7 1277 MHz (medians); typical cpu0 1328, cpu1 1197, cpu2 1328, cpu3 1328, cpu4 2130, cpu5 1999, cpu6 1745, cpu7 1745 MHz (medians); heavy cpu0 1401, cpu1 1328, cpu2 1401, cpu3 1328, cpu4 1999, cpu5 1999, cpu6 1826, cpu7 1745 MHz (medians); the CPU's top clock is 2850 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
The test computer's network (wired): to its gateway p95 2.3 ms, max 2.5 ms; to the panel p95 6.6 ms, max 9.3 ms. It carried the live updates and the camera video.
typical cameras, run 1 (detail): decoders 2 (c2.exynos.h264.decoder), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 2 (detail): decoders 2 (c2.exynos.h264.decoder), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 3 (detail): decoders 2 (c2.exynos.h264.decoder), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 1 (detail): decoders 8 (c2.exynos.h264.decoder), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 2 (detail): decoders 8 (c2.exynos.h264.decoder), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 3 (detail): decoders 8 (c2.exynos.h264.decoder), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras over WebRTC, run 1 (detail): decoder not reported, 450 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 450 for 450 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 2 (detail): decoder not reported, 449 frames decoded, 1 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 449 for 449 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 3 (detail): decoder not reported, 450 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 450 for 450 frames, stalls by them up to 0.0 s.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2405 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2374 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2421 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over WebRTC, run 1 (detail): decoder not reported, 1752 frames decoded, 3 dropped, freezes n/a (the receiver's counts cover 29.0 s of the window's 30.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 1797 for 1752 frames, stalls by them up to 0.0 s.
heavy cameras over WebRTC, run 2 (detail): decoder not reported, 1742 frames decoded, 16 dropped, freezes n/a (the receiver's counts cover 29.1 s of the window's 30.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 1783 for 1742 frames, stalls by them up to 0.0 s.
heavy cameras over WebRTC, run 3 (detail): decoder not reported, 1754 frames decoded, 1 dropped, freezes n/a (the receiver's counts cover 29.0 s of the window's 30.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 1799 for 1754 frames, stalls by them up to 0.0 s.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2659 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2584 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2673 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 91 ms (75 to 181, n=3) after the tile's event, closed in 225 ms (217 to 228, n=3); their open animations missed 22 refresh(es) in all, the longest frame of an open 181 ms; shown as dialog.
typical-nocam: more-info dialogs (detail): the first frame of the open 104 ms (96 to 245, n=3) after the tile's event, closed in 229 ms (228 to 230, n=3); their open animations missed 28 refresh(es) in all, the longest frame of an open 245 ms; shown as dialog.
typical: more-info dialogs (detail): the first frame of the open 112 ms (108 to 146, n=3) after the tile's event, closed in 229 ms (229 to 230, n=3); their open animations missed 42 refresh(es) in all, the longest frame of an open 167 ms; shown as dialog.
heavy: more-info dialogs (detail): the first frame of the open 246 ms (222 to 332, n=3) after the tile's event, closed in 229 ms (228 to 230, n=3); their open animations missed 56 refresh(es) in all, the longest frame of an open 332 ms; shown as dialog.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 60 fps (premium), updates p95 76 ms (premium), opens in 192 ms |  | scroll 60 fps (premium), updates p95 84 ms (premium), opens in 264 ms | scroll 59 fps (premium), updates p95 79 ms (premium), opens in 232 ms |
| typical-nocam | scroll 59 fps (premium), updates p95 85 ms (premium), opens in 534 ms | scroll 59 fps (premium), updates p95 80 ms (premium), opens in 544 ms |  | scroll 59 fps (premium), updates p95 83 ms (premium), opens in 465 ms |
| typical | scroll 59 fps (premium), updates p95 86 ms (premium), opens in 455 ms | scroll 59 fps (premium), updates p95 100 ms (premium), opens in 524 ms | scroll 59 fps (premium), updates p95 66 ms (premium), opens in 568 ms |  |
| heavy |  | scroll 59 fps (premium), updates p95 78 ms (premium), opens in 627 ms | scroll 59 fps (premium), updates p95 94 ms (premium), opens in 426 ms | scroll 59 fps (premium), updates p95 55 ms (good), opens in 481 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 502 ms | 0 (0) | no frame over its budget |  |
| typical-nocam | 502 ms | 0 (0) | no frame over its budget |  |
| typical | 502 ms | 0 (0) | no frame over its budget |  |
| heavy | 502 ms | 0 (0) | no frame over its budget |  |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 6.5 MB (6.4 to 6.7, n=3) | 7 MB |
| gpu | 424 MB (423 to 428, n=3) | 586 MB |
| main | 344 MB (338 to 345, n=3) | 307 MB |
| media | 23.5 MB (23.4 to 23.7, n=3) | 24 MB |
| tab | 532 MB (516 to 540, n=3) | 392 MB |
| utility | 17.5 MB (17.3 to 17.9, n=3) | 0 MB |
| app, all processes | 1352 MB (1326 to 1354, n=3) | 1301 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 2297 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 1301 MB against 3721 MB: ok
- device_available_min: 2455 MB against 1116 MB: ok

Not measured on their own: bluetooth-proxy (it scans only while Home Assistant listens, and Clarity's reference run has no Home Assistant listening, so on by itself it would measure an idle pane; measured by hand with HA listening (#121)); notifications (it only waits for a notify call; Clarity's pane fixtures (tools/perf, #205) don't switch it yet); timers (it comes only with the voice assistant and has no switch of its own, so it is inside assist's share); video (off by default, and idle it only waits for a play call; Clarity's pane fixtures (tools/perf) don't switch it).

## Detail: animations it can handle (test page, not graded)

Largest element count before the first step that missed the target (median of runs). A + means it held at the ladder's last step.

| Family | 60 fps | 30 fps |
|---|---|---|
| css-transform | 1024+ (1024 to 1024, n=3) | 1024+ (1024 to 1024, n=3) |
| css-opacity | 512 (512 to 1024, n=3) | 1024+ (1024 to 1024, n=3) |
| svg | 16 (2 to 16, n=3) | 512 (256 to 1024, n=3) |
| canvas2d | 512 (512 to 512, n=3) | 1024+ (1024 to 1024, n=3) |
| ha-cards | 1024 (32 to 1024, n=3) | 1024+ (1024 to 1024, n=3) |

Scroll p95 33.3 ms (33.3 to 33.3, n=3). JS state burst 4 ms (4 to 5, n=3) (band good, checksum ok). Test page LCP 69 ms (44 to 83, n=3).

## Real use on this dashboard (not graded)

Your own dashboard and panes. These numbers change with your Home Assistant, so they are not in the grade.

App process start to dashboard load 560 ms (536 to 567, n=3) (relaunched-by-system). Dashboard load 3012 ms (2875 to 3460, n=3) (quiet-gap); its load event 1382 ms (555 to 1422, n=3); force-stop to a settled dashboard 3687 ms (3561 to 4165, n=3).
Idle: app PSS 838 MB (828 to 843, n=3), device RAM in use 60.7 % (60.0 to 60.7, n=3), app CPU 18.2 % of a core (18.1 to 18.7, n=3), device busy 31.8 % (31.1 to 32.3, n=3), 0.1 frames/s (0.1 to 0.1, n=3) presented.

| Process | PSS at idle |
|---|---|
| crashhelper | 6.7 MB (6.7 to 6.7, n=3) |
| gpu | 218 MB (217 to 220, n=3) |
| main | 291 MB (291 to 291, n=3) |
| tab | 321 MB (313 to 329, n=3) |

## Memory budget (real use, not graded)

- app_pss_peak: 1052 MB against 3721 MB: ok
- device_available_min: 2732 MB against 1116 MB: ok

## Panes (real use, not graded)

| Pane | Method | PSS | CPU |
|---|---|---|---|
| radio | process | 0.0 MB | 0.0 % |
