# Clarity report: Shelly Wall Display XL

Shelly Blake, Android 11 (API 30), arm64-v8a, 4 cores, 1957 MB RAM, app 0.1.0-ae451e2, measured on Vitro (Settings → Labs).

Graded compiled: speed-profile (unknown, arm64, arm64-v8a). Clarity compiled the app before the runs, as an update does, from speed-profile (install).

**Shelly Wall Display XL: Clarity A, a good wall panel even for large dashboards. Short of A+ on large dashboards: scrolling averages 51.6 fps (p95 33 ms).**

Heavy dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick, and scrolling is smooth. Memory isn't the limit (312 of 979 MB).

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms, taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | good | 48 ms (48 to 80, n=3), good | 58.9 fps (58.9 to 59.0, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 70.2 ms (67.6 to 76.3, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 33.3, n=3) | 360 ms (275 to 379, n=3), good | 0 ms (0 to 0, n=3), good (usable at 364 ms (275 to 379, n=3)) | none | settled in 197 ms (164 to 235, n=3), good | dialog |
| typical-nocam (50 cards) | good | 48 ms (48 to 64, n=3), good | 56.2 fps (56.2 to 56.6, n=3), p95 33.3 ms (33.3 to 33.3, n=3), good | 79.5 ms (78.2 to 81.5, n=3) to show (p95), good; pacing p95 33.3 ms (16.7 to 33.3, n=3) | 387 ms (376 to 413, n=3), good | 16.9 ms (0.5 to 17.1, n=3), good (usable at 555 ms (526 to 693, n=3)) | none | settled in 188 ms (160 to 191, n=3), good | scroll, updates, dialog |
| typical (50 cards) | good | 48 ms (48 to 56, n=3), good | 54.3 fps (54.0 to 54.5, n=3), p95 33.3 ms (33.3 to 33.3, n=3), good | 65.4 ms (64.5 to 69.7, n=3) to show (p95), good; pacing p95 33.3 ms (16.7 to 33.3, n=3) | 508 ms (368 to 510, n=3), good | 66.9 ms (50.1 to 67.0, n=3), good (usable at 742 ms (716 to 937, n=3)) | first frame 800 ms (770 to 956, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 164 ms (160 to 180, n=3), premium | scroll, updates |
| heavy (120 cards) | good | 64 ms (64 to 88, n=3), good | 51.6 fps (51.6 to 52.1, n=3), p95 33.3 ms (33.3 to 33.3, n=3), good | 43.2 ms (41.3 to 66.9, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 494 ms (388 to 504, n=3), good | 301 ms (235 to 318, n=3), needs-improvement (usable at 2651 ms (2514 to 2833, n=3)) | first frame 1266 ms (1232 to 1312, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 163 ms (148 to 163, n=3), premium | scroll |

Restart, app process to a usable reference dashboard: 2089 ms (1985 to 2602, n=3) (good; app-restart; first page vitro). Engine ready 632 ms (600 to 644, n=3), not graded. Android's TTID 1323 ms (1302 to 1411, n=3): the first frame of the kiosk's loading screen; not graded. app-restart: Android ignored the force-stop (the app is protected as the Device Owner), so the app was restarted with its own restart, which ends its process and starts a new one; the restart is timed from that new process's start, as with a force-stop.
Viewport (CSS px, device pixel ratio): ((1280, 800), 1); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1800 MHz (1416 to 1800); typical-nocam 1800 MHz (1800 to 1800); typical 1800 MHz (1608 to 1800); heavy 1800 MHz (1416 to 1800); the CPU's top clock is 1800 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
typical cameras on Vitro: over WebRTC, 1 of 1 camera in each of 3 runs.
heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in each of 3 runs.
The test computer's network (wired): to its gateway p95 2.7 ms, max 3.2 ms; to the panel p95 7.5 ms, max 9.8 ms. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 2 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 3 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 1 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 2 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 3 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2581 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2556 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2528 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2710 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2835 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2667 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 68.5 ms (47.6 to 79.9, n=3) after the tile's event, closed in 142 ms (132 to 149, n=3); their open animations missed 7 refresh(es) in all, the longest frame of an open 80 ms; shown as dialog.
typical-nocam: more-info dialogs (detail): the first frame of the open 71.6 ms (42.9 to 74.6, n=3) after the tile's event, closed in 132 ms (131 to 148, n=3); their open animations missed 5 refresh(es) in all, the longest frame of an open 75 ms; shown as dialog.
typical: more-info dialogs (detail): the first frame of the open 47.5 ms (43.3 to 63.2, n=3) after the tile's event, closed in 132 ms (132 to 133, n=3); their open animations missed 4 refresh(es) in all, the longest frame of an open 63 ms; shown as dialog.
heavy: more-info dialogs (detail): the first frame of the open 45.9 ms (31.3 to 46.5, n=3) after the tile's event, closed in 132 ms (128 to 145, n=3); their open animations missed 2 refresh(es) in all, the longest frame of an open 46 ms; shown as dialog.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 59 fps (premium), updates p95 76 ms (premium), opens in 379 ms |  | scroll 59 fps (premium), updates p95 70 ms (premium), opens in 360 ms | scroll 59 fps (premium), updates p95 68 ms (good), opens in 275 ms |
| typical-nocam | scroll 56 fps (good), updates p95 80 ms (good), opens in 387 ms | scroll 57 fps (good), updates p95 78 ms (premium), opens in 413 ms |  | scroll 56 fps (good), updates p95 82 ms (good), opens in 376 ms |
| typical | scroll 54 fps (good), updates p95 64 ms (good), opens in 508 ms | scroll 54 fps (good), updates p95 70 ms (premium), opens in 368 ms | scroll 55 fps (good), updates p95 65 ms (good), opens in 510 ms |  |
| heavy |  | scroll 52 fps (good), updates p95 43 ms (premium), opens in 504 ms | scroll 52 fps (good), updates p95 41 ms (premium), opens in 494 ms | scroll 52 fps (good), updates p95 67 ms (premium), opens in 388 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 804 ms | 1 (0) | command issue 12 ms, swap buffers 2 ms, sync 1 ms, draw 1 ms | first pass 126 ms, 0 chunks: make 0 ms, place 0 ms; measure 31 ms, layout 5 ms; tile 51 ms, entities 29 ms, glance 16 ms |
| typical-nocam | 1105 ms | 7 (5) | waiting for the main thread 260 ms, command issue 67 ms, layout and measure 62 ms, draw 38 ms | first pass 133 ms, 7 chunks: make 113 ms, place 11 ms; measure 78 ms, layout 30 ms; tile 88 ms, entities 80 ms, sensor 21 ms |
| typical | 1424 ms | 22 (9) | waiting for the main thread 506 ms, command issue 234 ms, draw 114 ms, layout and measure 95 ms | first pass 175 ms, 9 chunks: make 168 ms, place 15 ms; measure 96 ms, layout 39 ms; tile 138 ms, entities 92 ms, glance 28 ms |
| heavy | 3212 ms | 65 (43) | waiting for the main thread 2018 ms, command issue 684 ms, draw 452 ms, layout and measure 423 ms | first pass 183 ms, 42 chunks: make 799 ms, place 84 ms; measure 294 ms, layout 140 ms; entities 408 ms, tile 261 ms, sensor 82 ms |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 24.2 MB (22.9 to 24.2, n=3) | 24 MB |
| main | 266 MB (264 to 275, n=3) | 288 MB |
| app, all processes | 290 MB (287 to 299, n=3) | 312 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 559 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 312 MB against 979 MB: ok
- device_available_min: 869 MB against 294 MB: ok
