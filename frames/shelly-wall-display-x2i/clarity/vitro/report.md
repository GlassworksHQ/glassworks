# Clarity report: shelly-wall-display-x2i

Shelly Jenna, Android 11 (API 30), arm64-v8a, 4 cores, 1974 MB RAM, app 1.3.0-beta.2, measured on Vitro (Settings → Home Assistant & dashboard).

Graded as installed (--no-compile): speed-profile (unknown, arm64, arm64-v8a, compiled code 41.5 MB).

**shelly-wall-display-x2i: Clarity A+, premium. Every task holds 60 fps on large dashboards.**

Heavy dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick, and scrolling is smooth. Memory isn't the limit (380 of 987 MB).

Clarity sampled Android frame history every second to capture live updates. The test computer was doing other work as well; its CPU use averaged 16.6%, 21.3% and 15.1% during grading.

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | premium | 64 ms (48 to 64, n=3), good | 59.0 fps (58.3 to 59.2, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 258 ms (167 to 264, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 33.3, n=3) | 190 ms (158 to 241, n=3), good | 0 ms (0 to 0, n=3), good (usable at 190 ms (158 to 241, n=3)) | none | settled in 244 ms (221 to 254, n=3), premium |  |
| typical-nocam (50 cards) | good | 56 ms (56 to 64, n=3), good | 58.7 fps (58.2 to 58.8, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 260 ms (196 to 262, n=3) to show (p95), good; pacing p95 33.3 ms (16.7 to 33.3, n=3) | 242 ms (214 to 265, n=3), good | 0.0 ms (0.0 to 16.6, n=3), good (usable at 242 ms (232 to 416, n=3)) | none | settled in 227 ms (227 to 245, n=3), premium | updates |
| typical (50 cards) | good | 64 ms (56 to 64, n=3), good | 58.9 fps (58.6 to 58.9, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 120 ms (84 to 130, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 33.3, n=3) | 245 ms (169 to 248, n=3), good | 0.1 ms (0.0 to 33.2, n=3), good (usable at 330 ms (262 to 859, n=3)) | first frame 676 ms (585 to 767, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 240 ms (230 to 243, n=3), good | dialog |
| heavy (120 cards) | premium | 80 ms (72 to 80, n=3), good | 58.8 fps (58.4 to 59.4, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 68.7 ms (67.5 to 71.2, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 33.3, n=3) | 346 ms (295 to 356, n=3), good | 332 ms (316 to 333, n=3), needs-improvement (usable at 1349 ms (1267 to 1399, n=3)) | first frame 1316 ms (1290 to 1319, n=3), 99.8 % (99.8 to 99.8, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 238 ms (218 to 257, n=3), premium |  |

Restart, app process to a usable reference dashboard: 2134 ms (2089 to 2406, n=3) (good; app-restart; first page vitro). Engine ready 596 ms (577 to 598, n=3), not graded. Android's TTID n/a: the first frame of the kiosk's loading screen; not graded. app-restart: Android ignored the force-stop (the app is protected as the Device Owner), so the app was restarted with its own restart, which ends its process and starts a new one; the restart is timed from that new process's start, as with a force-stop.
Viewport (CSS px, device pixel ratio): ((960, 480), 1.5); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1512 MHz (1248 to 1512); typical-nocam 1512 MHz (1200 to 1512); typical 1512 MHz (1512 to 1512); heavy 1512 MHz (1512 to 1512); the CPU's top clock is 1512 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
typical cameras on Vitro: over WebRTC, 1 of 1 camera in each of 3 runs.
heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in each of 3 runs.
The test computer's network (wired): to its gateway p95 0.8 ms, max 0.9 ms; to the panel p95 4.8 ms, max 42.8 ms. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 2 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 3 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 1 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 2 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 3 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2447 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2512 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2390 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2703 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2617 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2605 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 77.7 ms (71.4 to 77.9, n=3) after the tile's event, closed in 163 ms (160 to 179, n=3); their open animations missed 2 refresh(es) in all, the longest frame of an open 78 ms; shown as bottom-sheet.
typical-nocam: more-info dialogs (detail): the first frame of the open 60.9 ms (60.4 to 78.1, n=3) after the tile's event, closed in 176 ms (162 to 186, n=3); their open animations missed 4 refresh(es) in all, the longest frame of an open 78 ms; shown as bottom-sheet.
typical: more-info dialogs (detail): the first frame of the open 77.7 ms (76.9 to 90.7, n=3) after the tile's event, closed in 175 ms (168 to 175, n=3); their open animations missed 9 refresh(es) in all, the longest frame of an open 91 ms; shown as bottom-sheet.
heavy: more-info dialogs (detail): the first frame of the open 71.3 ms (55.9 to 74.2, n=3) after the tile's event, closed in 175 ms (163 to 180, n=3); their open animations missed 1 refresh(es) in all, the longest frame of an open 74 ms; shown as bottom-sheet.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 58 fps (premium), updates p95 167 ms (good), opens in 241 ms |  | scroll 59 fps (premium), updates p95 264 ms (premium), opens in 190 ms | scroll 59 fps (premium), updates p95 258 ms (premium), opens in 158 ms |
| typical-nocam | scroll 59 fps (premium), updates p95 196 ms (good), opens in 265 ms | scroll 58 fps (premium), updates p95 260 ms (premium), opens in 242 ms |  | scroll 59 fps (premium), updates p95 262 ms (good), opens in 214 ms |
| typical | scroll 59 fps (premium), updates p95 84 ms (good), opens in 245 ms | scroll 59 fps (premium), updates p95 120 ms (premium), opens in 248 ms | scroll 59 fps (premium), updates p95 130 ms (premium), opens in 169 ms |  |
| heavy |  | scroll 59 fps (premium), updates p95 71 ms (premium), opens in 346 ms | scroll 59 fps (premium), updates p95 68 ms (good), opens in 356 ms | scroll 58 fps (premium), updates p95 69 ms (premium), opens in 295 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 705 ms | 2 (1) | waiting for the main thread 52 ms, command issue 19 ms, swap buffers 12 ms, sync 2 ms | first pass 0 ms, 0 chunks: make 0 ms, place 0 ms; measure 1 ms, layout 0 ms; tile 54 ms, clock 19 ms, entities 18 ms |
| typical-nocam | 811 ms | 6 (3) | waiting for the main thread 153 ms, draw 55 ms, command issue 54 ms, layout and measure 43 ms | first pass 7 ms, 1 chunks: make 6 ms, place 4 ms; measure 20 ms, layout 26 ms; entities 56 ms, tile 54 ms, glance 29 ms |
| typical | 906 ms | 14 (6) | waiting for the main thread 259 ms, command issue 132 ms, draw 76 ms, swap buffers 68 ms | first pass 12 ms, 1 chunks: make 7 ms, place 5 ms; measure 21 ms, layout 32 ms; entities 100 ms, tile 77 ms, glance 34 ms |
| heavy | 1909 ms | 44 (17) | waiting for the main thread 1124 ms, command issue 383 ms, layout and measure 356 ms, draw 203 ms | first pass 25 ms, 12 chunks: make 155 ms, place 76 ms; measure 129 ms, layout 177 ms; entities 128 ms, tile 64 ms, history-graph 52 ms |
Vitro run 2, restart at 2229 ms. Longest wait 108.8 ms, longest good streak 500.9 ms, wait counts (≤8/16/50/100/>100 ms) 54/5/12/3/1, last draw 2203 ms, last probe 2227 ms, live/open streams 1/1 at 2227 ms. GPU Mali-G31, buffer age no, swap with damage yes.


## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 48.6 MB (48.4 to 48.6, n=3) | 49 MB |
| main | 248 MB (248 to 249, n=3) | 296 MB |
| media | 35.4 MB (35.4 to 35.4, n=3) | 35 MB |
| app, all processes | 332 MB (332 to 333, n=3) | 380 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 750 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 380 MB against 987 MB: ok
- device_available_min: 1027 MB against 296 MB: ok
