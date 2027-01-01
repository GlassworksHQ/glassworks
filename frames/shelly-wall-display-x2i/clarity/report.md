# Clarity report: shelly-wall-display-x2i

Shelly Jenna, Android 11 (API 30), arm64-v8a, 4 cores, 1974 MB RAM, app 1.3.0-beta.2, GeckoView 159.0.

Graded as installed (--no-compile): speed-profile (unknown, arm64, arm64-v8a, compiled code 41.5 MB).

**shelly-wall-display-x2i: Clarity D, a good wall panel for light dashboards. Held back by typical dashboards without a camera: the main thread is blocked for 3.5 s after the view is drawn.**

Light dashboards feel good: taps and opening a view are quick, and scrolling, live updates and more-info dialogs are fluid. Bigger dashboards slow down: typical without a camera blocks for 3.5 s after it is drawn, and heavy takes 430 ms to show a switch and doesn't open a more-info dialog fully. The likely limit is the browser's main thread: it stays busy (74% of a core on typical with a camera playing), and the page draws too few frames. Memory is a limit: the app peaks at 1030 MB, over its 987 MB budget.

Clarity sampled Android frame history every second. The test computer was doing other work as well; its CPU use averaged 22.5%, 20.5% and 27.0% during grading.

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | fluid | 128 ms (88 to 136, n=3), good | 47.1 fps (43.2 to 47.8, n=3), p95 50.0 ms (33.3 to 50.0, n=3), fluid | 156 ms (132 to 162, n=3) to show (p95), fluid; pacing p95 66.7 ms (50.0 to 83.3, n=3) | 1616 ms (1052 to 1665, n=3), good | 266 ms (200 to 332, n=3), needs-improvement (usable at 1933 ms (1442 to 2194, n=3)) | none | settled in 1056 ms (665 to 1207, n=3), fluid | scroll, updates, dialog |
| typical-nocam (50 cards) | neither | 104 ms (80 to 104, n=3), good | 38.8 fps (36.8 to 39.4, n=3), p95 66.7 ms (50.0 to 66.7, n=3), fluid | 166 ms (158 to 169, n=3) to show (p95), fluid; pacing p95 83.3 ms (66.7 to 83.3, n=3) | 1016 ms (892 to 1319, n=3), good | 3543 ms (2944 to 3726, n=3), poor (usable at 5820 ms (4560 to 5924, n=3)) | none | settled in 1459 ms (1058 to 1517, n=3), fluid | blocking |
| typical (50 cards) | neither | 160 ms (152 to 176, n=3), good | 31.1 fps (29.1 to 31.4, n=3), p95 83.3 ms (83.3 to 83.3, n=3), slow | 138 ms (114 to 141, n=3) to show (p95), good; pacing p95 83 ms (67 to 100, n=3) | 1286 ms (1194 to 1358, n=3), good | 4591 ms (3959 to 4774, n=3), poor (usable at 6865 ms (6234 to 7122, n=3)) | first frame 5130 ms (3521 to 5421, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=2), slow, stalls n/a in 1 of 3 run(s) | settled in 1356 ms (1225 to 1383, n=3), fluid | scroll, camera, blocking |
| heavy (120 cards) | neither | 328 ms (296 to 488, n=3), needs-improvement | 5.3 fps (5.0 to 5.5, n=3), p95 300 ms (300 to 350, n=3), slow | 610 ms (443 to 661, n=3) to show (p95), slow; pacing p95 183 ms (183 to 183, n=3) | 1313 ms (1252 to 1376, n=3), good | 28865 ms (26302 to 30013, n=3), poor (usable at 35597 ms (32083 to 35703, n=3)) | first frame 5814 ms (4881 to 7214, n=3), 99.5 % (99.3 to 99.9, n=3) shown, stalls n/a, slow | settled in 20971 ms (20971 to 20971, n=1), slow, 2 of 3 run(s) had one that didn't open fully | tap, scroll, updates, camera, blocking, dialog |

Restart, app process to a usable reference dashboard: 17176 ms (14788 to 17472, n=3) (poor; app-restart; first page about:blank). Engine ready 3033 ms (2928 to 3549, n=3), not graded. Android's TTID n/a: the first frame of the kiosk's loading screen; not graded. app-restart: Android ignored the force-stop (the app is protected as the Device Owner), so the app was restarted with its own restart, which ends its process and starts a new one; the restart is timed from that new process's start, as with a force-stop.
Viewport (CSS px, device pixel ratio): ((960, 480), 1.5); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1512 MHz (1512 to 1512); typical-nocam 1512 MHz (1512 to 1512); typical 1512 MHz (1512 to 1512); heavy 1512 MHz (1512 to 1512); the CPU's top clock is 1512 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
The test computer's network (wired): to its gateway p95 1.1 ms, max 1.3 ms; to the panel p95 3.7 ms, max 8.5 ms. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 2 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 3 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 7 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 1 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 756 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 2 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 1023 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 3 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 765 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras over WebRTC, run 1 (detail): decoder not reported, 451 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 402 for 451 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 2 (detail): decoder not reported, 440 frames decoded, 1 dropped, freezes n/a (the receiver's counts cover 29.4 s of the window's 30.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 377 for 440 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 3 (detail): decoder not reported, 445 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 382 for 445 frames, stalls by them up to 0.6 s.
typical cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 7460 ms, 100 % shown, stalls 0 ms, slow; run 2: first frame 5101 ms, 100 % shown, stalls 0 ms, slow; run 3: first frame 5532 ms, 100 % shown, stalls 0 ms, slow.
heavy cameras over WebRTC, run 1 (detail): decoder not reported, 936 frames decoded, 1 dropped, freezes n/a (the receiver's counts cover 15.6 s of the window's 30.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 372 for 936 frames, stalls by them up to 14.5 s.
heavy cameras over WebRTC, run 2 (detail): decoder not reported, 1537 frames decoded, 0 dropped, freezes n/a (the receiver's counts cover 17.8 s of the window's 30.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 274 for 1537 frames, stalls by them up to 20.7 s.
heavy cameras over WebRTC, run 3 (detail): decoder not reported, 1031 frames decoded, 1 dropped, freezes n/a (the receiver's counts cover 17.2 s of the window's 30.2 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 320 for 1031 frames, stalls by them up to 16.2 s.
heavy cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 7700 ms, 64 % shown, stalls 14844 ms, slow; run 2: first frame 6588 ms, 57 % shown, stalls 15742 ms, slow; run 3: first frame 8016 ms, 48 % shown, stalls 22082 ms, slow.
light: more-info dialogs (detail): the first frame of the open 380 ms (288 to 405, n=3) after the tile's event, closed in 432 ms (375 to 434, n=3); their open animations missed 244 refresh(es) in all, the longest frame of an open 1015 ms; shown as bottom-sheet.
typical-nocam: more-info dialogs (detail): the first frame of the open 608 ms (603 to 809, n=3) after the tile's event, closed in 374 ms (367 to 494, n=3); their open animations missed 209 refresh(es) in all, the longest frame of an open 1098 ms; shown as bottom-sheet.
typical: more-info dialogs (detail): the first frame of the open 879 ms (815 to 1013, n=3) after the tile's event, closed in 528 ms (378 to 540, n=3); their open animations missed 201 refresh(es) in all, the longest frame of an open 1013 ms; shown as bottom-sheet.
heavy: more-info dialogs (detail): the first frame of the open 12512 ms (11120 to 13361, n=3) after the tile's event, closed in 461 ms (399 to 758, n=3); their open animations missed 729 refresh(es) in all, the longest frame of an open 4012 ms; shown as bottom-sheet.
heavy: more-info dialogs that didn't open fully or weren't measured: sensor: its history graph wasn't drawn within 20 s.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 43 fps (fluid), updates p95 162 ms (fluid), opens in 1052 ms |  | scroll 47 fps (fluid), updates p95 132 ms (fluid), opens in 1616 ms | scroll 48 fps (fluid), updates p95 156 ms (fluid), opens in 1665 ms |
| typical-nocam | scroll 39 fps (fluid), updates p95 169 ms (fluid), opens in 1319 ms | scroll 39 fps (fluid), updates p95 166 ms (fluid), opens in 1016 ms |  | scroll 37 fps (fluid), updates p95 158 ms (good), opens in 892 ms |
| typical | scroll 29 fps (slow), updates p95 138 ms (fluid), opens in 1358 ms | scroll 31 fps (slow), updates p95 141 ms (good), opens in 1286 ms | scroll 31 fps (slow), updates p95 114 ms (good), opens in 1194 ms |  |
| heavy |  | scroll 5 fps (slow), updates p95 443 ms (slow), opens in 1313 ms | scroll 5 fps (slow), updates p95 661 ms (slow), opens in 1376 ms | scroll 6 fps (slow), updates p95 610 ms (slow), opens in 1252 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 503 ms | 0 (0) | no frame over its budget |  |
| typical-nocam | 503 ms | 0 (0) | no frame over its budget |  |
| typical | 504 ms | 0 (0) | no frame over its budget |  |
| heavy | 502 ms | 0 (0) | no frame over its budget |  |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 44.9 MB (44.6 to 44.9, n=3) | 49 MB |
| gpu | 94.2 MB (86.8 to 97.5, n=3) | 128 MB |
| main | 222 MB (211 to 229, n=3) | 236 MB |
| media | 34.0 MB (28.1 to 55.3, n=3) | 45 MB |
| tab | 578 MB (574 to 598, n=3) | 589 MB |
| utility | 35.9 MB (34.6 to 36.5, n=3) | 41 MB |
| app, all processes | 1014 MB (1001 to 1034, n=3) | 1030 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 2312 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 1030 MB against 987 MB: over
- device_available_min: 425 MB against 296 MB: ok

## Detail: animations it can handle (test page, not graded)

Largest element count before the first step that missed the target (median of runs). A + means it held at the ladder's last step.

| Family | 60 fps | 30 fps |
|---|---|---|
| css-transform | 64 (64 to 64, n=3) | 128 (128 to 128, n=3) |
| css-opacity | 128 (128 to 128, n=3) | 128 (128 to 128, n=3) |
| svg | 0 (0 to 0, n=3) | 2 (1 to 2, n=3) |
| canvas2d | 0 (0 to 0, n=3) | 256 (256 to 256, n=3) |
| ha-cards | 4 (2 to 8, n=3) | 16 (16 to 16, n=3) |

Scroll p95 33.3 ms (33.3 to 50.0, n=3). JS state burst 35 ms (34 to 35, n=3) (band needs-improvement, checksum ok). Test page LCP 163 ms (162 to 554, n=3).

## Memory budget (real use, not graded)

- app_pss_peak: 638 MB against 987 MB: ok
- device_available_min: 728 MB against 296 MB: ok
