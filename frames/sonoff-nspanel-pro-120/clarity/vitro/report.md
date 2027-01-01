# Clarity report: sonoff-nspanel-pro-120

rockchip px30_evb, Android 8.1.0 (API 27), arm64-v8a, 4 cores, 1960 MB RAM, app 1.3.0-beta.2, measured on Vitro (Settings → Home Assistant & dashboard).

Graded as installed (--no-compile): speed-profile (arm64, arm64-v8a, compiled code 50.9 MB).

**sonoff-nspanel-pro-120: Clarity C, a good wall panel for typical dashboards without a camera. Held back by typical dashboards with a camera: a camera takes 1.2 s to show its first frame and shows 94% of its frames. The restart wasn't measured fully, but that can't change the letter: typical already falls short on cameras.**

Typical with a camera dashboards feel good: taps, live updates, opening a view and more-info dialogs are quick, scrolling is smooth, and the cameras are fluid. Bigger dashboards slow down: heavy scrolls at 30 fps and shows 66% of its camera's frames. The likely limit is the GPU: the screen drops frames the page drew. Memory isn't the limit (227 of 980 MB).

The NSPanel Pro 120 works well for lights, switches and sensor readings. On 1.3.0-beta.2, the single camera on the typical dashboard missed about 6% of its frames. It showed 422, 423 and 423 of 450 frames over local Wi-Fi. The dashboard used USB. One swipe on the heavy dashboard failed to move the page, so we repeated the entire second round after the browser test. Both sets scored C. In the final three rounds, 71 of 72 swipes moved the page, including 17 of 18 on the heavy dashboard. Counting only moving swipes or leaving out the affected heavy view gave the same grade and task ratings. The server checks cover both sets. Android opened the app outside the Home task, so the restart times do not count.

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | premium | 80 ms (72 to 80, n=3), good | 57.7 fps (57.7 to 58.0, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 246 ms (121 to 262, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 33.3, n=3) | 214 ms (168 to 324, n=3), good | 0 ms (0 to 0, n=3), good (usable at 221 ms (168 to 328, n=3)) | none | settled in 396 ms (382 to 418, n=3), premium |  |
| typical-nocam (50 cards) | good | 64 ms (56 to 80, n=3), good | 56.7 fps (56.5 to 57.2, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 251 ms (230 to 271, n=3) to show (p95), good; pacing p95 33.3 ms (16.7 to 33.3, n=3) | 149 ms (146 to 198, n=3), good | 101 ms (0 to 124, n=3), good (usable at 402 ms (324 to 1260, n=3)) | none | settled in 394 ms (390 to 417, n=3), premium | updates |
| typical (50 cards) | fluid | 80 ms (80 to 80, n=3), good | 52.8 fps (51.5 to 54.2, n=3), p95 33.3 ms (33.3 to 33.3, n=3), good | 207 ms (178 to 216, n=3) to show (p95), good; pacing p95 33.3 ms (33.3 to 66.7, n=3) | 185 ms (168 to 204, n=3), good | 34 ms (17 to 139, n=3), good (usable at 359 ms (340 to 1192, n=3)) | first frame 1154 ms (1152 to 1182, n=3), 94.0 % (93.8 to 94.0, n=3) shown, stalls 0 ms (0 to 0, n=3), fluid | settled in 404 ms (395 to 407, n=3), good | camera |
| heavy (120 cards) | neither | 192 ms (152 to 208, n=3), good | 29.5 fps (26.4 to 31.0, n=3), p95 66.7 ms (66.7 to 66.7, n=3), slow | 229 ms (204 to 287, n=3) to show (p95), good; pacing p95 67 ms (67 to 100, n=3) | 417 ms (404 to 510, n=3), good | 443 ms (375 to 526, n=3), needs-improvement (usable at 1628 ms (1357 to 1637, n=3)) | first frame 1821 ms (1741 to 1926, n=3), 66.2 % (65.1 to 67.3, n=3) shown, stalls 538 ms (323 to 568, n=3), slow | settled in 461 ms (430 to 505, n=3), good | scroll, camera |

Restart, app process to a usable reference dashboard: n/a (n/a; am-start; first page vitro). Engine ready 4355 ms (4328 to 4377, n=3), not graded. Android's TTID 2053 ms (1915 to 2077, n=3): the first frame of the kiosk's loading screen; not graded.
Viewport (CSS px, device pixel ratio): [[500, 889], 1.5]; zoom check: ok.
Restart not measured in 3 run(s) (the kiosk resumed outside the home task).
CPU clock while each view was open (detail, every core, every 5 s): light 1512 MHz (816 to 1512); typical-nocam 1512 MHz (1512 to 1512); typical 1512 MHz (1416 to 1512); heavy 1512 MHz (1512 to 1512); the CPU's top clock is 1512 MHz.
Camera video over the LAN (TCP, through the test's relay): UDP from the panel didn't arrive, a TCP connection did: the relay over the LAN.
typical cameras on Vitro: over WebRTC, 1 of 1 camera in each of 3 runs.
heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in each of 3 runs.
The test computer's network (link unknown): to its gateway p95 1.0 ms, max 1.0 ms; to the panel p95 49.0 ms, max 247.0 ms. It carried the camera video.
Narrow-layout camera window (run 1 typical, run 1 heavy, run 1 typical-hls, run 1 heavy-hls, run 2 typical, run 2 heavy, run 2 typical-hls, run 2 heavy-hls, run 3 typical, run 3 heavy, run 3 typical-hls, run 3 heavy-hls). A video was off screen during interactions. Playback was timed separately after taps with live updates running.
typical cameras, run 1 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 2 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 3 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 1 (detail): decoders 7 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 2 (detail): decoders 8 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 3 (detail): decoders 8 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2572 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2573 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2695 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 3091 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 3127 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 3275 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 92.3 ms (64.7 to 98.7, n=3) after the tile's event, closed in 312 ms (308 to 321, n=3); their open animations missed 6 refresh(es) in all, the longest frame of an open 99 ms; shown as bottom-sheet.
typical-nocam: more-info dialogs (detail): the first frame of the open 88.6 ms (86.1 to 97.4, n=3) after the tile's event, closed in 322 ms (321 to 332, n=3); their open animations missed 6 refresh(es) in all, the longest frame of an open 97 ms; shown as bottom-sheet.
typical: more-info dialogs (detail): the first frame of the open 85 ms (72 to 102, n=3) after the tile's event, closed in 327 ms (313 to 336, n=3); their open animations missed 16 refresh(es) in all, the longest frame of an open 102 ms; shown as bottom-sheet.
heavy: more-info dialogs (detail): the first frame of the open 118 ms (95 to 139, n=3) after the tile's event, closed in 337 ms (331 to 346, n=3); their open animations missed 67 refresh(es) in all, the longest frame of an open 139 ms; shown as bottom-sheet.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 58 fps (premium), updates p95 121 ms (good), opens in 168 ms |  | scroll 58 fps (premium), updates p95 246 ms (premium), opens in 324 ms | scroll 58 fps (premium), updates p95 262 ms (premium), opens in 214 ms |
| typical-nocam | scroll 57 fps (premium), updates p95 230 ms (good), opens in 198 ms | scroll 57 fps (premium), updates p95 271 ms (premium), opens in 146 ms |  | scroll 56 fps (premium), updates p95 251 ms (good), opens in 149 ms |
| typical | scroll 53 fps (good), updates p95 207 ms (good), opens in 204 ms | scroll 52 fps (good), updates p95 216 ms (good), opens in 185 ms | scroll 54 fps (good), updates p95 178 ms (good), opens in 168 ms |  |
| heavy |  | scroll 26 fps (slow), updates p95 287 ms (fluid), opens in 510 ms | scroll 31 fps (fluid), updates p95 204 ms (good), opens in 404 ms | scroll 30 fps (slow), updates p95 229 ms (good), opens in 417 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 713 ms | 4 (2) | waiting for the main thread 69 ms, command issue 43 ms, draw 29 ms, swap buffers 20 ms | first pass 0 ms, 0 chunks: make 0 ms, place 0 ms; measure 1 ms, layout 1 ms; tile 72 ms, entities 47 ms, clock 25 ms |
| typical-nocam | 905 ms | 7 (4) | waiting for the main thread 159 ms, layout and measure 144 ms, command issue 63 ms, swap buffers 23 ms | first pass 2 ms, 2 chunks: make 15 ms, place 46 ms; measure 26 ms, layout 109 ms; entities 73 ms, tile 66 ms, glance 55 ms |
| typical | 909 ms | 7 (6) | waiting for the main thread 207 ms, layout and measure 102 ms, command issue 77 ms, swap buffers 22 ms | first pass 8 ms, 2 chunks: make 24 ms, place 50 ms; measure 27 ms, layout 61 ms; tile 78 ms, entities 62 ms, sensor 56 ms |
| heavy | 2298 ms | 17 (16) | waiting for the main thread 1116 ms, layout and measure 434 ms, draw 261 ms, command issue 151 ms | first pass 35 ms, 12 chunks: make 212 ms, place 250 ms; measure 132 ms, layout 219 ms; entities 213 ms, tile 73 ms, history-graph 50 ms |
Vitro run 1, restart at 4079 ms. Longest wait 268.2 ms, longest good streak 524.1 ms, wait counts (≤8/16/50/100/>100 ms) 117/5/10/7/6, last draw 4070 ms, last probe 4020 ms, live/open streams 0/0 at 4020 ms. GPU Mali-G31, buffer age no, swap with damage yes.


## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| main | 208 MB (206 to 213, n=3) | 227 MB |
| app, all processes | 208 MB (206 to 213, n=3) | 227 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 374 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 227 MB against 980 MB: ok
- device_available_min: 1191 MB against 294 MB: ok
