# Clarity report: Aqara S1 Plus

Allwinner QUAD-CORE R818 EVB2, Android 10 (API 29), armeabi-v7a, 4 cores, 1976 MB RAM, app 1.0.1-f4d4c16, measured on Vitro (Settings → Labs).

Graded compiled: speed-profile (unknown, arm, armeabi-v7a). Clarity compiled the app before the runs, as an update does, from speed-profile (install), its baseline profile written by profman as root, as an update's broadcast should leave it.

**Aqara S1 Plus: Clarity A+, premium. Every task holds 60 fps on large dashboards.**

Heavy dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick, and scrolling is smooth. Memory isn't the limit (276 of 988 MB).

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms, taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | premium | 48 ms (40 to 48, n=3), good | 59.0 fps (58.3 to 59.0, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 61.3 ms (53.8 to 64.4, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 207 ms (194 to 221, n=3), good | 0 ms (0 to 0, n=3), good (usable at 242 ms (235 to 253, n=3)) | none | settled in 312 ms (311 to 314, n=3), premium |  |
| typical-nocam (50 cards) | premium | 48 ms (40 to 48, n=3), good | 59.9 fps (59.7 to 59.9, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 55.6 ms (54.4 to 66.6, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 239 ms (190 to 304, n=3), good | 16.6 ms (16.6 to 16.6, n=3), good (usable at 476 ms (421 to 536, n=3)) | none | settled in 316 ms (311 to 328, n=3), premium |  |
| typical (50 cards) | premium | 48 ms (40 to 56, n=3), good | 59.5 fps (59.3 to 59.7, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 56.0 ms (49.4 to 67.8, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 185 ms (173 to 219, n=3), good | 49.8 ms (33.2 to 49.8, n=3), good (usable at 527 ms (520 to 732, n=3)) | first frame 651 ms (612 to 772, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 312 ms (311 to 313, n=3), premium |  |
| heavy (120 cards) | premium | 56 ms (56 to 64, n=3), good | 58.6 fps (58.5 to 59.0, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 49 ms (45 to 112, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 278 ms (270 to 311, n=3), good | 233 ms (200 to 383, n=3), needs-improvement (usable at 2277 ms (2110 to 2317, n=3)) | first frame 1291 ms (1180 to 1318, n=3), 98.2 % (97.8 to 98.7, n=3) shown, stalls 775 ms (386 to 801, n=3), good | settled in 324 ms (310 to 340, n=3), premium |  |

Restart, app process to a usable reference dashboard: 2591 ms (2410 to 2993, n=3) (needs-improvement; relaunched-by-system; first page vitro). Engine ready 658 ms (604 to 680, n=3), not graded. Android's TTID 1338 ms (1106 to 1415, n=3): the first frame of the kiosk's loading screen; not graded.
Viewport (CSS px, device pixel ratio): ((960, 480), 1.5); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1512 MHz (1416 to 1512); typical-nocam 1512 MHz (1008 to 1512); typical 1512 MHz (1512 to 1512); heavy 1512 MHz (1200 to 1512); the CPU's top clock is 1608 MHz.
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
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2522 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2469 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2490 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2677 ms, 99 % shown, stalls 0 ms, fluid; run 2: first frame 2955 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2600 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 45.3 ms (44.2 to 64.2, n=3) after the tile's event, closed in 214 ms (214 to 214, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 64 ms; shown as bottom-sheet.
typical-nocam: more-info dialogs (detail): the first frame of the open 50.1 ms (44.2 to 61.2, n=3) after the tile's event, closed in 214 ms (214 to 214, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 61 ms; shown as bottom-sheet.
typical: more-info dialogs (detail): the first frame of the open 45.2 ms (45.1 to 46.4, n=3) after the tile's event, closed in 214 ms (212 to 225, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 46 ms; shown as bottom-sheet.
heavy: more-info dialogs (detail): the first frame of the open 57.3 ms (43.6 to 74.0, n=3) after the tile's event, closed in 212 ms (212 to 213, n=3); their open animations missed 2 refresh(es) in all, the longest frame of an open 74 ms; shown as bottom-sheet.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 58 fps (premium), updates p95 54 ms (premium), opens in 207 ms |  | scroll 59 fps (premium), updates p95 64 ms (premium), opens in 194 ms | scroll 59 fps (premium), updates p95 61 ms (premium), opens in 221 ms |
| typical-nocam | scroll 60 fps (premium), updates p95 67 ms (premium), opens in 304 ms | scroll 60 fps (premium), updates p95 54 ms (premium), opens in 190 ms |  | scroll 60 fps (premium), updates p95 56 ms (premium), opens in 239 ms |
| typical | scroll 59 fps (premium), updates p95 56 ms (premium), opens in 219 ms | scroll 59 fps (premium), updates p95 68 ms (premium), opens in 173 ms | scroll 60 fps (premium), updates p95 49 ms (premium), opens in 185 ms |  |
| heavy |  | scroll 59 fps (premium), updates p95 112 ms (premium), opens in 278 ms | scroll 58 fps (premium), updates p95 45 ms (premium), opens in 311 ms | scroll 59 fps (premium), updates p95 49 ms (premium), opens in 270 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 802 ms | 5 (3) | waiting for the main thread 113 ms, command issue 46 ms, layout and measure 23 ms, draw 12 ms | first pass 59 ms, 3 chunks: make 36 ms, place 2 ms; measure 32 ms, layout 6 ms; tile 37 ms, entities 19 ms, glance 10 ms |
| typical-nocam | 1002 ms | 9 (7) | waiting for the main thread 319 ms, command issue 99 ms, layout and measure 88 ms, draw 52 ms | first pass 55 ms, 8 chunks: make 145 ms, place 11 ms; measure 71 ms, layout 28 ms; entities 69 ms, tile 66 ms, glance 17 ms |
| typical | 1108 ms | 22 (10) | waiting for the main thread 463 ms, command issue 177 ms, layout and measure 125 ms, draw 101 ms | first pass 49 ms, 10 chunks: make 191 ms, place 14 ms; measure 86 ms, layout 41 ms; tile 85 ms, entities 80 ms, sensor 22 ms |
| heavy | 2836 ms | 67 (36) | waiting for the main thread 1765 ms, command issue 509 ms, layout and measure 456 ms, draw 407 ms | first pass 106 ms, 37 chunks: make 727 ms, place 62 ms; measure 274 ms, layout 136 ms; entities 397 ms, tile 189 ms, sensor 62 ms |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| main | 264 MB (260 to 266, n=3) | 276 MB |
| app, all processes | 264 MB (260 to 266, n=3) | 276 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 220 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 276 MB against 988 MB: ok
- device_available_min: 1319 MB against 296 MB: ok

Not measured on their own: bluetooth-proxy (it scans only while Home Assistant listens, and Clarity's reference run has no Home Assistant listening, so on by itself it would measure an idle pane; measured by hand with HA listening (#121)); camera (the S1 has no camera, so the pane can't run here); notifications (it only waits for a notify call; Clarity's pane fixtures (tools/perf, #205) don't switch it yet); radio (its on/off is the radio mode, which Clarity leaves as it is so the panel's Zigbee or Thread network stays up); timers (it comes only with the voice assistant and has no switch of its own, so it is inside assist's share).
