# Clarity report: Aqara S1 Plus

Allwinner QUAD-CORE R818 EVB2, Android 10 (API 29), armeabi-v7a, 4 cores, 1976 MB RAM, app 1.0.1-33a683a, measured on Vitro (Settings → Home Assistant & dashboard).

Graded compiled: speed-profile (unknown, arm, armeabi-v7a). Clarity compiled the app before the runs, as an update does, from speed-profile (install).

**Aqara S1 Plus: Clarity A+, premium. Every task holds 60 fps on large dashboards.**

Heavy dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick, and scrolling is smooth. Memory isn't the limit (274 of 988 MB).

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | premium | 48 ms (40 to 64, n=3), good | 58.8 fps (58.5 to 58.9, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 55.3 ms (51.9 to 64.3, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 195 ms (188 to 251, n=3), good | 0 ms (0 to 0, n=3), good (usable at 224 ms (218 to 289, n=3)) | none | settled in 320 ms (297 to 324, n=3), premium |  |
| typical-nocam (50 cards) | premium | 40 ms (40 to 56, n=3), good | 59.9 fps (59.9 to 60.1, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 57.9 ms (49.2 to 65.9, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 241 ms (200 to 265, n=3), good | 16.6 ms (0.0 to 16.6, n=3), good (usable at 539 ms (528 to 599, n=3)) | none | settled in 310 ms (296 to 312, n=3), premium |  |
| typical (50 cards) | premium | 48 ms (48 to 64, n=3), good | 59.7 fps (59.7 to 59.9, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 59.4 ms (59.2 to 67.1, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 199 ms (194 to 258, n=3), good | 49.8 ms (33.2 to 99.8, n=3), good (usable at 560 ms (546 to 774, n=3)) | first frame 610 ms (605 to 791, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 312 ms (309 to 342, n=3), premium |  |
| heavy (120 cards) | premium | 56 ms (56 to 56, n=3), good | 57.9 fps (57.1 to 59.0, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 50.3 ms (45.7 to 67.1, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 287 ms (270 to 297, n=3), good | 283 ms (199 to 316, n=3), needs-improvement (usable at 2400 ms (2313 to 2519, n=3)) | first frame 1321 ms (1127 to 1323, n=3), 98.0 % (97.8 to 98.2, n=3) shown, stalls 825 ms (760 to 1065, n=3), good | settled in 312 ms (303 to 325, n=3), premium |  |

Restart, app process to a usable reference dashboard: 2769 ms (2684 to 3035, n=3) (needs-improvement; relaunched-by-system; first page vitro). Engine ready 904 ms (836 to 915, n=3), not graded. Android's TTID 1508 ms (1413 to 1588, n=3): the first frame of the kiosk's loading screen; not graded.
Viewport (CSS px, device pixel ratio): ((960, 480), 1.5); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1512 MHz (1512 to 1512); typical-nocam 1512 MHz (1512 to 1512); typical 1512 MHz (1512 to 1512); heavy 1512 MHz (1200 to 1512); the CPU's top clock is 1608 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
typical cameras on Vitro: over WebRTC, 1 of 1 camera in each of 3 runs.
heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in each of 3 runs.
The test computer's network (link unknown): to its gateway no answer; to the panel no answer. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.allwinner.video.decoder.avc), 0 flushes, 0 drains.
typical cameras, run 2 (detail): decoders 1 (OMX.allwinner.video.decoder.avc), 0 flushes, 0 drains.
typical cameras, run 3 (detail): decoders 1 (OMX.allwinner.video.decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 1 (detail): decoders 4 (OMX.allwinner.video.decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 2 (detail): decoders 4 (OMX.allwinner.video.decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 3 (detail): decoders 4 (OMX.allwinner.video.decoder.avc), 0 flushes, 0 drains.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2432 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2414 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2468 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2716 ms, 99 % shown, stalls 0 ms, fluid; run 2: first frame 2689 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2710 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 54.1 ms (30.6 to 57.3, n=3) after the tile's event, closed in 214 ms (214 to 214, n=3); their open animations missed 1 refresh(es) in all, the longest frame of an open 57 ms; shown as bottom-sheet.
typical-nocam: more-info dialogs (detail): the first frame of the open 43.6 ms (29.5 to 45.1, n=3) after the tile's event, closed in 214 ms (214 to 214, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 45 ms; shown as bottom-sheet.
typical: more-info dialogs (detail): the first frame of the open 45.5 ms (42.9 to 75.7, n=3) after the tile's event, closed in 214 ms (212 to 214, n=3); their open animations missed 1 refresh(es) in all, the longest frame of an open 76 ms; shown as bottom-sheet.
heavy: more-info dialogs (detail): the first frame of the open 45.3 ms (36.9 to 58.2, n=3) after the tile's event, closed in 213 ms (212 to 292, n=3); their open animations missed 4 refresh(es) in all, the longest frame of an open 58 ms; shown as bottom-sheet.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 58 fps (premium), updates p95 64 ms (premium), opens in 188 ms |  | scroll 59 fps (premium), updates p95 52 ms (premium), opens in 251 ms | scroll 59 fps (premium), updates p95 55 ms (premium), opens in 195 ms |
| typical-nocam | scroll 60 fps (premium), updates p95 49 ms (premium), opens in 241 ms | scroll 60 fps (premium), updates p95 66 ms (premium), opens in 265 ms |  | scroll 60 fps (premium), updates p95 58 ms (premium), opens in 200 ms |
| typical | scroll 60 fps (premium), updates p95 59 ms (premium), opens in 258 ms | scroll 60 fps (premium), updates p95 67 ms (premium), opens in 199 ms | scroll 60 fps (premium), updates p95 59 ms (premium), opens in 194 ms |  |
| heavy |  | scroll 57 fps (premium), updates p95 50 ms (premium), opens in 270 ms | scroll 59 fps (premium), updates p95 67 ms (premium), opens in 287 ms | scroll 58 fps (premium), updates p95 46 ms (premium), opens in 297 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 802 ms | 5 (3) | waiting for the main thread 107 ms, command issue 46 ms, layout and measure 26 ms, draw 15 ms | first pass 49 ms, 3 chunks: make 43 ms, place 3 ms; measure 31 ms, layout 6 ms; tile 36 ms, entities 20 ms, glance 13 ms |
| typical-nocam | 1104 ms | 11 (9) | waiting for the main thread 398 ms, command issue 123 ms, layout and measure 123 ms, draw 60 ms | first pass 55 ms, 9 chunks: make 168 ms, place 13 ms; measure 85 ms, layout 32 ms; entities 80 ms, tile 75 ms, glance 23 ms |
| typical | 1109 ms | 20 (9) | waiting for the main thread 402 ms, command issue 163 ms, layout and measure 130 ms, draw 93 ms | first pass 48 ms, 10 chunks: make 168 ms, place 16 ms; measure 68 ms, layout 36 ms; entities 78 ms, tile 72 ms, glance 24 ms |
| heavy | 3020 ms | 65 (41) | waiting for the main thread 1862 ms, layout and measure 721 ms, command issue 556 ms, draw 383 ms | first pass 91 ms, 40 chunks: make 683 ms, place 61 ms; measure 285 ms, layout 134 ms; entities 347 ms, tile 178 ms, glance 62 ms |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| main | 269 MB (267 to 270, n=3) | 274 MB |
| app, all processes | 269 MB (267 to 270, n=3) | 274 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 222 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 274 MB against 988 MB: ok
- device_available_min: 1285 MB against 296 MB: ok

Not measured on their own: bluetooth-proxy (it scans only while Home Assistant listens, and Clarity's reference run has no Home Assistant listening, so on by itself it would measure an idle pane; measured by hand with HA listening (#121)); camera (the S1 has no camera, so the pane can't run here); notifications (it only waits for a notify call; Clarity's pane fixtures (tools/perf, #205) don't switch it yet); radio (its on/off is the radio mode, which Clarity leaves as it is so the panel's Zigbee or Thread network stays up); timers (it comes only with the voice assistant and has no switch of its own, so it is inside assist's share); video (off by default, and idle it only waits for a play call; Clarity's pane fixtures (tools/perf) don't switch it).
