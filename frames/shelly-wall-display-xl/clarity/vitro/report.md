# Clarity report: shelly-wall-display-xl

Shelly Blake, Android 11 (API 30), arm64-v8a, 4 cores, 1957 MB RAM, app 0.2.0-33a683a, measured on Vitro (Settings → Home Assistant & dashboard).

Graded compiled: speed-profile (unknown, arm64, arm64-v8a). Clarity compiled the app before the runs, as an update does, from speed-profile (unknown).

**shelly-wall-display-xl: Clarity A, a good wall panel even for large dashboards. Short of A+ on large dashboards: a more-info dialog settles in 0.2 s, but its open animation misses refreshes (5 missed refreshes, its longest frame 43 ms, frame p95 33 ms).**

Heavy dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick, and scrolling is smooth. Memory isn't the limit (320 of 979 MB).

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | good | 48 ms (48 to 48, n=3), good | 59.3 fps (59.0 to 59.4, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 85.5 ms (74.4 to 88.3, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 33.3, n=3) | 276 ms (234 to 303, n=3), good | 0 ms (0 to 0, n=3), good (usable at 276 ms (234 to 303, n=3)) | none | settled in 186 ms (180 to 204, n=3), good | dialog |
| typical-nocam (50 cards) | good | 48 ms (48 to 48, n=3), good | 58.5 fps (58.3 to 58.5, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 83.6 ms (77.8 to 86.0, n=3) to show (p95), good; pacing p95 33.3 ms (16.7 to 33.3, n=3) | 373 ms (368 to 384, n=3), good | 0.8 ms (0.1 to 16.8, n=3), good (usable at 526 ms (522 to 635, n=3)) | none | settled in 193 ms (162 to 215, n=3), good | updates, dialog |
| typical (50 cards) | good | 56 ms (48 to 56, n=3), good | 58.7 fps (58.5 to 58.7, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 71.5 ms (68.2 to 83.5, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 375 ms (327 to 449, n=3), good | 33.7 ms (17.2 to 83.6, n=3), good (usable at 615 ms (586 to 778, n=3)) | first frame 727 ms (686 to 823, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 188 ms (178 to 199, n=3), good | dialog |
| heavy (120 cards) | good | 64 ms (64 to 72, n=3), good | 59.0 fps (58.9 to 59.5, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 65.3 ms (42.3 to 67.9, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 428 ms (378 to 453, n=3), good | 285 ms (235 to 318, n=3), needs-improvement (usable at 2597 ms (2389 to 2698, n=3)) | first frame 1131 ms (1116 to 1278, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 227, n=3), good | settled in 176 ms (171 to 193, n=3), good | dialog |

Restart, app process to a usable reference dashboard: 1967 ms (1938 to 1977, n=3) (good; app-restart; first page vitro). Engine ready 857 ms (731 to 883, n=3), not graded. Android's TTID 1434 ms (1335 to 1454, n=3): the first frame of the kiosk's loading screen; not graded. app-restart: Android ignored the force-stop (the app is protected as the Device Owner), so the app was restarted with its own restart, which ends its process and starts a new one; the restart is timed from that new process's start, as with a force-stop.
Viewport (CSS px, device pixel ratio): ((1280, 800), 1); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1800 MHz (1608 to 1800); typical-nocam 1800 MHz (1608 to 1800); typical 1800 MHz (1800 to 1800); heavy 1800 MHz (1800 to 1800); the CPU's top clock is 1800 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
typical cameras on Vitro: over WebRTC, 1 of 1 camera in each of 3 runs.
heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in each of 3 runs.
The test computer's network (wired): to its gateway p95 2.3 ms, max 3.4 ms; to the panel p95 5.9 ms, max 7.6 ms. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 2 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 3 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 1 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 2 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 3 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2544 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2562 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2510 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2893 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2776 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2704 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 57.6 ms (54.0 to 63.6, n=3) after the tile's event, closed in 146 ms (142 to 160, n=3); their open animations missed 18 refresh(es) in all, the longest frame of an open 64 ms; shown as dialog.
typical-nocam: more-info dialogs (detail): the first frame of the open 59.0 ms (45.1 to 81.1, n=3) after the tile's event, closed in 149 ms (141 to 157, n=3); their open animations missed 16 refresh(es) in all, the longest frame of an open 81 ms; shown as dialog.
typical: more-info dialogs (detail): the first frame of the open 50.6 ms (38.2 to 59.1, n=3) after the tile's event, closed in 147 ms (136 to 154, n=3); their open animations missed 16 refresh(es) in all, the longest frame of an open 59 ms; shown as dialog.
heavy: more-info dialogs (detail): the first frame of the open 42.6 ms (41.9 to 43.0, n=3) after the tile's event, closed in 152 ms (149 to 153, n=3); their open animations missed 15 refresh(es) in all, the longest frame of an open 43 ms; shown as dialog.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 59 fps (premium), updates p95 86 ms (premium), opens in 276 ms |  | scroll 59 fps (premium), updates p95 74 ms (premium), opens in 303 ms | scroll 59 fps (premium), updates p95 88 ms (good), opens in 234 ms |
| typical-nocam | scroll 58 fps (premium), updates p95 84 ms (good), opens in 368 ms | scroll 58 fps (premium), updates p95 78 ms (good), opens in 384 ms |  | scroll 58 fps (premium), updates p95 86 ms (premium), opens in 373 ms |
| typical | scroll 58 fps (premium), updates p95 68 ms (premium), opens in 375 ms | scroll 59 fps (premium), updates p95 72 ms (premium), opens in 327 ms | scroll 59 fps (premium), updates p95 84 ms (premium), opens in 449 ms |  |
| heavy |  | scroll 60 fps (premium), updates p95 42 ms (premium), opens in 378 ms | scroll 59 fps (premium), updates p95 65 ms (premium), opens in 453 ms | scroll 59 fps (premium), updates p95 68 ms (premium), opens in 428 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 704 ms | 1 (0) | command issue 9 ms, swap buffers 2 ms, sync 1 ms, draw 1 ms | first pass 113 ms, 0 chunks: make 0 ms, place 0 ms; measure 21 ms, layout 4 ms; tile 44 ms, entities 25 ms, glance 14 ms |
| typical-nocam | 1105 ms | 7 (6) | waiting for the main thread 274 ms, command issue 84 ms, layout and measure 79 ms, draw 28 ms | first pass 115 ms, 7 chunks: make 111 ms, place 12 ms; measure 70 ms, layout 30 ms; tile 80 ms, entities 68 ms, glance 21 ms |
| typical | 1306 ms | 20 (9) | waiting for the main thread 449 ms, command issue 270 ms, layout and measure 115 ms, draw 112 ms | first pass 116 ms, 9 chunks: make 151 ms, place 13 ms; measure 76 ms, layout 40 ms; tile 100 ms, entities 80 ms, glance 26 ms |
| heavy | 3116 ms | 61 (40) | waiting for the main thread 2042 ms, command issue 634 ms, layout and measure 630 ms, draw 378 ms | first pass 159 ms, 41 chunks: make 703 ms, place 71 ms; measure 279 ms, layout 140 ms; entities 361 ms, tile 233 ms, sensor 73 ms |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 24.7 MB (24.5 to 24.7, n=3) | 25 MB |
| main | 273 MB (256 to 276, n=3) | 296 MB |
| app, all processes | 298 MB (280 to 301, n=3) | 320 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 553 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 320 MB against 979 MB: ok
- device_available_min: 869 MB against 294 MB: ok
