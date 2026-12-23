# Clarity report: google-pixel-tablet

Google Pixel Tablet, Android 17 (API 37), arm64-v8a, 8 cores, 7441 MB RAM, app 1.0.0-33a683a, measured on Vitro (Settings → Home Assistant & dashboard).

Graded compiled: speed-profile (cmdline, arm64, arm64-v8a). Clarity compiled the app before the runs, as an update does, from verify (install).

**google-pixel-tablet: Clarity A+, premium. Every task holds 60 fps on large dashboards.**

Heavy dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick, and scrolling is smooth. Memory isn't the limit (488 of 3721 MB).

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | premium | 40 ms (32 to 48, n=3), good | 59.5 fps (53.1 to 59.5, n=3), p95 16.7 ms (16.7 to 33.3, n=3), premium | 54.5 ms (54.2 to 54.9, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 102 ms (100 to 113, n=3), good | 0 ms (0 to 0, n=3), good (usable at 104 ms (101 to 113, n=3)) | none | settled in 262 ms (248 to 266, n=3), premium |  |
| typical-nocam (50 cards) | premium | 40 ms (32 to 40, n=3), good | 59.2 fps (53.5 to 59.5, n=3), p95 16.7 ms (16.7 to 33.3, n=3), premium | 61.3 ms (57.3 to 68.3, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 142 ms (101 to 172, n=3), good | 0 ms (0 to 0, n=3), good (usable at 172 ms (139 to 173, n=3)) | none | settled in 262 ms (245 to 265, n=3), premium |  |
| typical (50 cards) | premium | 40 ms (32 to 40, n=3), good | 59.8 fps (59.4 to 59.8, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 46.6 ms (40.2 to 54.8, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 138 ms (113 to 176, n=3), good | 0 ms (0 to 0, n=3), good (usable at 157 ms (135 to 176, n=3)) | first frame 339 ms (316 to 361, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 266 ms (265 to 277, n=3), premium |  |
| heavy (120 cards) | premium | 40 ms (32 to 48, n=3), good | 59.6 fps (55.3 to 59.7, n=3), p95 16.7 ms (16.7 to 33.3, n=3), premium | 59.0 ms (50.9 to 67.2, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 122 ms (117 to 129, n=3), good | 0 ms (0 to 0, n=3), good (usable at 217 ms (217 to 228, n=3)) | first frame 440 ms (424 to 496, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 263 ms (248 to 263, n=3), premium |  |

Restart, app process to a usable reference dashboard: 389 ms (386 to 454, n=3) (good; relaunched-by-system; first page vitro). Engine ready 141 ms (131 to 142, n=3), not graded. Android's TTID n/a: the first frame of the kiosk's loading screen; not graded.
Viewport (CSS px, device pixel ratio): ((1280, 800), 2); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light cpu0 1197, cpu1 1098, cpu2 1197, cpu3 1098, cpu4 1197, cpu5 1024, cpu6 851, cpu7 984 MHz (medians); typical-nocam cpu0 1328, cpu1 1098, cpu2 1098, cpu3 930, cpu4 1024, cpu5 1328, cpu6 984, cpu7 851 MHz (medians); typical cpu0 1197, cpu1 1098, cpu2 1098, cpu3 1098, cpu4 1328, cpu5 1197, cpu6 984, cpu7 984 MHz (medians); heavy cpu0 1401, cpu1 1364, cpu2 1328, cpu3 1262, cpu4 1197, cpu5 1328, cpu6 1106, cpu7 1106 MHz (medians); the CPU's top clock is 2850 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
typical cameras on Vitro: over WebRTC, 1 of 1 camera in each of 3 runs.
heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in each of 3 runs.
The test computer's network (wired): to its gateway p95 2.3 ms, max 2.9 ms; to the panel p95 7.7 ms, max 10.3 ms. It carried the live updates and the camera video.
typical cameras, run 1 (detail): decoders 2 (c2.exynos.h264.decoder), 0 flushes, 0 drains.
typical cameras, run 2 (detail): decoders 2 (c2.exynos.h264.decoder), 0 flushes, 0 drains.
typical cameras, run 3 (detail): decoders 2 (c2.exynos.h264.decoder), 0 flushes, 0 drains.
heavy cameras, run 1 (detail): decoders 8 (c2.exynos.h264.decoder), 0 flushes, 0 drains.
heavy cameras, run 2 (detail): decoders 8 (c2.exynos.h264.decoder), 0 flushes, 0 drains.
heavy cameras, run 3 (detail): decoders 8 (c2.exynos.h264.decoder), 0 flushes, 0 drains.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2362 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2370 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2347 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2327 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2328 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2349 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 33.6 ms (15.1 to 33.7, n=3) after the tile's event, closed in 228 ms (197 to 229, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 34 ms; shown as dialog.
typical-nocam: more-info dialogs (detail): the first frame of the open 32.5 ms (14.3 to 43.3, n=3) after the tile's event, closed in 213 ms (197 to 213, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 43 ms; shown as dialog.
typical: more-info dialogs (detail): the first frame of the open 32.7 ms (32.0 to 44.6, n=3) after the tile's event, closed in 213 ms (213 to 213, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 45 ms; shown as dialog.
heavy: more-info dialogs (detail): the first frame of the open 30.9 ms (14.9 to 32.4, n=3) after the tile's event, closed in 228 ms (196 to 228, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 32 ms; shown as dialog.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 53 fps (good), updates p95 54 ms (premium), opens in 102 ms |  | scroll 59 fps (premium), updates p95 54 ms (premium), opens in 100 ms | scroll 59 fps (premium), updates p95 55 ms (premium), opens in 113 ms |
| typical-nocam | scroll 54 fps (good), updates p95 57 ms (premium), opens in 142 ms | scroll 59 fps (premium), updates p95 68 ms (premium), opens in 101 ms |  | scroll 59 fps (premium), updates p95 61 ms (premium), opens in 172 ms |
| typical | scroll 59 fps (premium), updates p95 47 ms (premium), opens in 138 ms | scroll 60 fps (premium), updates p95 55 ms (premium), opens in 113 ms | scroll 60 fps (premium), updates p95 40 ms (premium), opens in 176 ms |  |
| heavy |  | scroll 60 fps (premium), updates p95 67 ms (premium), opens in 122 ms | scroll 60 fps (premium), updates p95 59 ms (premium), opens in 129 ms | scroll 55 fps (good), updates p95 51 ms (premium), opens in 117 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 502 ms | 2 (0) | command issue 6 ms, waiting for the main thread 1 ms, sync 1 ms, swap buffers 1 ms | first pass 27 ms, 0 chunks: make 0 ms, place 0 ms; measure 10 ms, layout 2 ms; tile 10 ms, entities 6 ms, clock 3 ms |
| typical-nocam | 703 ms | 4 (1) | waiting for the main thread 48 ms, command issue 22 ms, layout and measure 22 ms, draw 9 ms | first pass 36 ms, 2 chunks: make 18 ms, place 2 ms; measure 22 ms, layout 9 ms; tile 20 ms, entities 14 ms, glance 4 ms |
| typical | 702 ms | 14 (1) | waiting for the main thread 72 ms, command issue 29 ms, layout and measure 24 ms, draw 13 ms | first pass 38 ms, 2 chunks: make 23 ms, place 2 ms; measure 20 ms, layout 9 ms; tile 22 ms, entities 16 ms, glance 5 ms |
| heavy | 702 ms | 29 (1) | waiting for the main thread 93 ms, layout and measure 78 ms, command issue 53 ms, draw 42 ms | first pass 41 ms, 14 chunks: make 62 ms, place 8 ms; measure 46 ms, layout 25 ms; entities 34 ms, tile 28 ms, sensor 6 ms |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| main | 441 MB (436 to 452, n=3) | 488 MB |
| app, all processes | 441 MB (436 to 452, n=3) | 488 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 619 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 488 MB against 3721 MB: ok
- device_available_min: 3073 MB against 1116 MB: ok

Not measured on their own: bluetooth-proxy (it scans only while Home Assistant listens, and Clarity's reference run has no Home Assistant listening, so on by itself it would measure an idle pane; measured by hand with HA listening (#121)); notifications (it only waits for a notify call; Clarity's pane fixtures (tools/perf, #205) don't switch it yet); timers (it comes only with the voice assistant and has no switch of its own, so it is inside assist's share); video (off by default, and idle it only waits for a play call; Clarity's pane fixtures (tools/perf) don't switch it).
