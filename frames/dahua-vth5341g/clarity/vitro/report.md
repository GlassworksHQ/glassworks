# Clarity report: dahua-vth5341g

rockchip px30_evb, Android 8.1.0 (API 27), arm64-v8a, 4 cores, 1963 MB RAM, app 1.3.0-beta.2, measured on Vitro (Settings → Home Assistant & dashboard).

Compile state: Android didn't say (no dexopt state Clarity reads; Android 6 compiles an app in full when it installs).

**Warning: Android listed the app's dexopt state in a form Clarity doesn't read (Android 7?): its compile state is unknown.**

**dahua-vth5341g: Clarity A, a good wall panel even for large dashboards. Short of A+ on large dashboards: a more-info dialog settles in 0.3 s, but its open animation misses refreshes (2 missed refreshes, its longest frame 70 ms, frame p95 32 ms).**

Heavy dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick, and scrolling is smooth. Memory isn't the limit (225 of 982 MB).

This 1024 × 600 panel used Ethernet and a local WebRTC relay over TCP. It cooled to 43.2 °C before testing and had the usual idle breaks between rounds. The test computer was doing other work as well; its CPU use averaged 22.5%, 24.6% and 25.0% during grading. A separate check confirmed speed-profile compilation despite the runner’s warning.

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | premium | 48 ms (48 to 48, n=3), good | 61.8 fps (61.4 to 61.9, n=3), p95 15.9 ms (15.9 to 15.9, n=3), premium | 245 ms (147 to 264, n=3) to show (p95), premium; pacing p95 15.9 ms (15.9 to 15.9, n=3) | 183 ms (177 to 198, n=3), good | 0 ms (0 to 0, n=3), good (usable at 183 ms (177 to 198, n=3)) | none | settled in 266 ms (264 to 267, n=3), premium |  |
| typical-nocam (50 cards) | premium | 48 ms (48 to 56, n=3), good | 61.2 fps (61.2 to 61.5, n=3), p95 15.9 ms (15.9 to 15.9, n=3), premium | 242 ms (165 to 253, n=3) to show (p95), premium; pacing p95 15.9 ms (15.9 to 15.9, n=3) | 201 ms (157 to 427, n=3), good | 13.6 ms (0.0 to 43.2, n=3), good (usable at 294 ms (289 to 685, n=3)) | none | settled in 264 ms (262 to 282, n=3), premium |  |
| typical (50 cards) | premium | 56 ms (40 to 56, n=3), good | 61.3 fps (60.8 to 61.6, n=3), p95 15.9 ms (15.9 to 15.9, n=3), premium | 103 ms (87 to 104, n=3) to show (p95), premium; pacing p95 15.9 ms (15.9 to 79.4, n=3) | 217 ms (213 to 322, n=3), good | 0 ms (0 to 130, n=3), good (usable at 254 ms (254 to 990, n=3)) | first frame 666 ms (636 to 980, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 264 ms (264 to 266, n=3), premium |  |
| heavy (120 cards) | good | 128 ms (96 to 152, n=3), good | 60.2 fps (59.2 to 60.9, n=3), p95 15.9 ms (15.9 to 31.8, n=3), premium | 82.6 ms (65.7 to 90.5, n=3) to show (p95), premium; pacing p95 15.9 ms (15.9 to 47.6, n=3) | 440 ms (431 to 448, n=3), good | 593 ms (366 to 657, n=3), needs-improvement (usable at 1780 ms (1761 to 1798, n=3)) | first frame 1677 ms (1614 to 1759, n=3), 97.3 % (97.3 to 97.8, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 293 ms (293 to 297, n=3), good | dialog |

Restart, app process to a usable reference dashboard: 2834 ms (2821 to 2970, n=3) (needs-improvement; relaunched-by-system; first page vitro). Engine ready 798 ms (787 to 908, n=3), not graded. Android's TTID 1550 ms (1512 to 1687, n=3): the first frame of the kiosk's loading screen; not graded.
Viewport (CSS px, device pixel ratio): ((1024, 600), 1); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1512 MHz (1512 to 1512); typical-nocam 1512 MHz (1512 to 1512); typical 1512 MHz (1512 to 1512); heavy 1512 MHz (1512 to 1512); the CPU's top clock is 1512 MHz.
**Home Assistant over the LAN:** the fake Home Assistant reached the panel over this computer's network, not through adb reverse (with --ha-transport lan: set with --ha-transport lan). Its pages and live updates crossed that network, as a real Home Assistant's do; the network check below counts them.
Camera video over the LAN (TCP, through the test's relay): UDP from the panel didn't arrive (or it has no toybox nc to send it), and adb reverse isn't used: the relay over TCP on the LAN, as the fake Home Assistant's pages go.
typical cameras on Vitro: over WebRTC, 1 of 1 camera in each of 3 runs.
heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in each of 3 runs.
The test computer's network (wired): to its gateway p95 0.6 ms, max 0.6 ms; to the panel p95 1.3 ms, max 1.4 ms. It carried the live updates and the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 2 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras, run 3 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 1 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 2 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 3 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 2567 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2517 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2571 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 3000 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 3023 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 3014 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 44.3 ms (42.6 to 57.2, n=3) after the tile's event, closed in 224 ms (224 to 224, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 57 ms; shown as dialog.
typical-nocam: more-info dialogs (detail): the first frame of the open 54.7 ms (47.8 to 59.5, n=3) after the tile's event, closed in 224 ms (223 to 239, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 60 ms; shown as dialog.
typical: more-info dialogs (detail): the first frame of the open 43.1 ms (41.5 to 43.6, n=3) after the tile's event, closed in 224 ms (224 to 225, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 44 ms; shown as dialog.
heavy: more-info dialogs (detail): the first frame of the open 70.0 ms (69.6 to 73.8, n=3) after the tile's event, closed in 224 ms (222 to 236, n=3); their open animations missed 6 refresh(es) in all, the longest frame of an open 74 ms; shown as dialog.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 62 fps (premium), updates p95 147 ms (premium), opens in 177 ms |  | scroll 61 fps (premium), updates p95 264 ms (premium), opens in 183 ms | scroll 62 fps (premium), updates p95 245 ms (premium), opens in 198 ms |
| typical-nocam | scroll 61 fps (premium), updates p95 165 ms (premium), opens in 427 ms | scroll 61 fps (premium), updates p95 242 ms (premium), opens in 157 ms |  | scroll 61 fps (premium), updates p95 253 ms (premium), opens in 201 ms |
| typical | scroll 61 fps (premium), updates p95 103 ms (premium), opens in 322 ms | scroll 61 fps (premium), updates p95 104 ms (premium), opens in 217 ms | scroll 62 fps (premium), updates p95 87 ms (good), opens in 213 ms |  |
| heavy |  | scroll 59 fps (good), updates p95 83 ms (good), opens in 431 ms | scroll 60 fps (premium), updates p95 66 ms (premium), opens in 448 ms | scroll 61 fps (premium), updates p95 90 ms (premium), opens in 440 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 704 ms | 3 (1) | waiting for the main thread 41 ms, command issue 35 ms, swap buffers 11 ms, layout and measure 3 ms | first pass 0 ms, 0 chunks: make 0 ms, place 0 ms; measure 0 ms, layout 0 ms; tile 56 ms, entities 36 ms, glance 13 ms |
| typical-nocam | 905 ms | 7 (5) | waiting for the main thread 178 ms, layout and measure 93 ms, command issue 60 ms, draw 55 ms | first pass 5 ms, 1 chunks: make 7 ms, place 6 ms; measure 22 ms, layout 67 ms; entities 70 ms, tile 47 ms, glance 31 ms |
| typical | 903 ms | 14 (4) | waiting for the main thread 214 ms, command issue 117 ms, draw 92 ms, layout and measure 63 ms | first pass 9 ms, 1 chunks: make 5 ms, place 5 ms; measure 16 ms, layout 39 ms; glance 76 ms, tile 58 ms, entities 49 ms |
| heavy | 2340 ms | 46 (19) | waiting for the main thread 1463 ms, layout and measure 504 ms, command issue 447 ms, draw 303 ms | first pass 43 ms, 12 chunks: make 160 ms, place 71 ms; measure 170 ms, layout 251 ms; entities 149 ms, tile 77 ms, history-graph 54 ms |
Vitro run 2, restart at 2501 ms. Longest wait 108.7 ms, longest good streak 508.8 ms, wait counts (≤8/16/50/100/>100 ms) 81/2/10/3/1, last draw 2489 ms, last probe 2485 ms, live/open streams 1/1 at 2485 ms. GPU Mali-G31, buffer age no, swap with damage yes.


## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| main | 212 MB (212 to 228, n=3) | 225 MB |
| app, all processes | 212 MB (212 to 228, n=3) | 225 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 367 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 225 MB against 982 MB: ok
- device_available_min: 945 MB against 294 MB: ok
