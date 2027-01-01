# Clarity report: shelly-wall-display-xl

Shelly Blake, Android 11 (API 30), arm64-v8a, 4 cores, 1957 MB RAM, app 1.3.0-beta.2, measured on Vitro (Settings → Home Assistant & dashboard).

Graded as installed (--no-compile): speed-profile (unknown, arm64, arm64-v8a, compiled code 41.5 MB).

**shelly-wall-display-xl: Clarity A+, premium. Every task holds 60 fps on large dashboards.**

Heavy dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick, and scrolling is smooth. Memory isn't the limit (361 of 979 MB).

The panel used USB for control and WebRTC over the local network. Host CPU use averaged 16.1%, 13.5% and 16.9% across the three rounds, including idle time.

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | good | 48 ms (48 to 80, n=3), good | 59.1 fps (59.1 to 59.2, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 260 ms (161 to 297, n=3) to show (p95), good; pacing p95 33.3 ms (16.7 to 33.3, n=3) | 161 ms (134 to 186, n=3), good | 0 ms (0 to 0, n=3), good (usable at 161 ms (139 to 186, n=3)) | none | settled in 174 ms (169 to 189, n=3), premium | updates |
| typical-nocam (50 cards) | good | 48 ms (48 to 56, n=3), good | 58.5 fps (58.5 to 58.6, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 256 ms (142 to 310, n=3) to show (p95), good; pacing p95 33.3 ms (16.7 to 33.3, n=3) | 175 ms (139 to 241, n=3), good | 0.0 ms (0.0 to 17.2, n=3), good (usable at 196 ms (149 to 612, n=3)) | none | settled in 177 ms (171 to 182, n=3), good | updates, dialog |
| typical (50 cards) | good | 48 ms (48 to 48, n=3), good | 58.7 fps (58.6 to 58.8, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 103 ms (82 to 104, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 33.3, n=3) | 192 ms (189 to 518, n=3), good | 0.0 ms (0.0 to 33.6, n=3), good (usable at 261 ms (233 to 698, n=3)) | first frame 562 ms (477 to 841, n=3), 98.2 % (97.3 to 99.8, n=3) shown, stalls 601 ms (238 to 736, n=3), good | settled in 176 ms (175 to 178, n=3), good | dialog |
| heavy (120 cards) | premium | 64 ms (56 to 72, n=3), good | 58.9 fps (58.8 to 59.0, n=3), p95 16.7 ms (16.7 to 16.7, n=3), premium | 72.2 ms (68.1 to 80.8, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 346 ms (316 to 392, n=3), good | 334 ms (267 to 417, n=3), needs-improvement (usable at 1356 ms (1294 to 1411, n=3)) | first frame 1221 ms (1021 to 1327, n=3), 98.4 % (98.0 to 99.1, n=3) shown, stalls 300 ms (250 to 554, n=3), good | settled in 169 ms (164 to 175, n=3), premium |  |

Restart, app process to a usable reference dashboard: 1746 ms (1711 to 1932, n=3) (good; app-restart; first page vitro). Engine ready 438 ms (438 to 536, n=3), not graded. Android's TTID 1046 ms (1012 to 1218, n=3): the first frame of the kiosk's loading screen; not graded. app-restart: Android ignored the force-stop (the app is protected as the Device Owner), so the app was restarted with its own restart, which ends its process and starts a new one; the restart is timed from that new process's start, as with a force-stop.
Viewport (CSS px, device pixel ratio): ((1280, 800), 1); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1800 MHz (1416 to 1800); typical-nocam 1800 MHz (1608 to 1800); typical 1800 MHz (1608 to 1800); heavy 1800 MHz (1416 to 1800); the CPU's top clock is 1800 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
typical cameras on Vitro: over WebRTC, 1 of 1 camera in each of 3 runs.
heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in each of 3 runs.
The test computer's network (link unknown): to its gateway p95 1.0 ms, max 1.0 ms; to the panel p95 52.0 ms, max 64.0 ms. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 2 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 3 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 1 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 2 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 3 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2480 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2300 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2494 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2585 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2543 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2572 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 68.0 ms (67.4 to 73.7, n=3) after the tile's event, closed in 130 ms (116 to 130, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 74 ms; shown as dialog.
typical-nocam: more-info dialogs (detail): the first frame of the open 65.3 ms (57.9 to 73.1, n=3) after the tile's event, closed in 116 ms (115 to 133, n=3); their open animations missed 3 refresh(es) in all, the longest frame of an open 73 ms; shown as dialog.
typical: more-info dialogs (detail): the first frame of the open 75.0 ms (59.2 to 77.8, n=3) after the tile's event, closed in 116 ms (114 to 130, n=3); their open animations missed 3 refresh(es) in all, the longest frame of an open 78 ms; shown as dialog.
heavy: more-info dialogs (detail): the first frame of the open 58.0 ms (57.6 to 58.3, n=3) after the tile's event, closed in 116 ms (116 to 131, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 58 ms; shown as dialog.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 59 fps (premium), updates p95 161 ms (good), opens in 134 ms |  | scroll 59 fps (premium), updates p95 260 ms (premium), opens in 161 ms | scroll 59 fps (premium), updates p95 297 ms (fluid), opens in 186 ms |
| typical-nocam | scroll 58 fps (premium), updates p95 142 ms (good), opens in 241 ms | scroll 59 fps (premium), updates p95 310 ms (fluid), opens in 175 ms |  | scroll 58 fps (premium), updates p95 256 ms (good), opens in 139 ms |
| typical | scroll 59 fps (premium), updates p95 104 ms (good), opens in 518 ms | scroll 59 fps (premium), updates p95 103 ms (premium), opens in 192 ms | scroll 59 fps (premium), updates p95 82 ms (premium), opens in 189 ms |  |
| heavy |  | scroll 59 fps (premium), updates p95 81 ms (premium), opens in 346 ms | scroll 59 fps (premium), updates p95 68 ms (premium), opens in 392 ms | scroll 59 fps (premium), updates p95 72 ms (premium), opens in 316 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 505 ms | 2 (0) | command issue 32 ms, swap buffers 6 ms, sync 4 ms, waiting for the main thread 3 ms | first pass 0 ms, 0 chunks: make 0 ms, place 0 ms; measure 1 ms, layout 0 ms; tile 52 ms, entities 25 ms, clock 19 ms |
| typical-nocam | 805 ms | 6 (3) | waiting for the main thread 124 ms, command issue 61 ms, layout and measure 41 ms, draw 28 ms | first pass 6 ms, 1 chunks: make 4 ms, place 5 ms; measure 20 ms, layout 21 ms; tile 48 ms, glance 44 ms, entities 33 ms |
| typical | 804 ms | 12 (3) | waiting for the main thread 190 ms, command issue 105 ms, draw 53 ms, layout and measure 41 ms | first pass 10 ms, 0 chunks: make 0 ms, place 0 ms; measure 16 ms, layout 24 ms; tile 82 ms, entities 58 ms, glance 31 ms |
| heavy | 1914 ms | 36 (16) | waiting for the main thread 1111 ms, command issue 396 ms, layout and measure 338 ms, draw 220 ms | first pass 27 ms, 12 chunks: make 189 ms, place 70 ms; measure 124 ms, layout 138 ms; entities 167 ms, tile 56 ms, history-graph 44 ms |
Vitro run 3, heavy at 1919 ms. Longest wait 202.8 ms, longest good streak 507 ms, wait counts (≤8/16/50/100/>100 ms) 58/10/11/8/2, last draw 1915 ms, last probe 1918 ms, live/open streams 4/4 at 1918 ms. GPU Mali-G52, buffer age no, swap with damage yes.


## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 32.4 MB (31.1 to 32.4, n=3) | 32 MB |
| main | 272 MB (269 to 299, n=3) | 329 MB |
| app, all processes | 304 MB (301 to 330, n=3) | 361 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 665 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 361 MB against 979 MB: ok
- device_available_min: 786 MB against 294 MB: ok
