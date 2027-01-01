# Clarity report: shelly-wall-display-xl

Shelly Blake, Android 11 (API 30), arm64-v8a, 4 cores, 1957 MB RAM, app 1.3.0-beta.2, GeckoView 159.0.

Graded as installed (--no-compile): speed-profile (unknown, arm64, arm64-v8a, compiled code 41.5 MB).

**shelly-wall-display-xl: Clarity D, a good wall panel for light dashboards. Held back by typical dashboards without a camera: scrolling averages 31.5 fps (p95 83 ms); the main thread is blocked for 2.5 s after the view is drawn.**

Light dashboards feel good: taps and opening a view are quick, scrolling is smooth, and live updates and more-info dialogs are fluid. Bigger dashboards slow down: typical without a camera blocks for 2.5 s after it is drawn, and heavy takes 440 ms to show a switch and doesn't open a more-info dialog fully. The likely limit is the browser's main thread: it stays busy (84% of a core on typical with a camera playing), and the page draws too few frames. Memory is a limit: the app peaks at 1017 MB, over its 979 MB budget.

The panel used USB for control and WebRTC over the local network. Host CPU use averaged 15.8%, 11.9% and 11.8% including idle time. Brief peaks up to 32.7% in round three may have affected timing.

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | fluid | 96 ms (80 to 104, n=3), good | 52.7 fps (52.6 to 53.6, n=3), p95 33.3 ms (33.3 to 33.3, n=3), good | 142 ms (136 to 146, n=3) to show (p95), fluid; pacing p95 83 ms (83 to 100, n=3) | 2269 ms (1356 to 2479, n=3), good | 0.0 ms (0.0 to 66.8, n=3), good (usable at 2269 ms (1356 to 2567, n=3)) | none | settled in 1028 ms (959 to 1055, n=3), fluid | updates, dialog |
| typical-nocam (50 cards) | neither | 120 ms (112 to 128, n=3), good | 31.5 fps (29.8 to 32.9, n=3), p95 83.3 ms (66.7 to 83.3, n=3), slow | 171 ms (156 to 216, n=3) to show (p95), fluid; pacing p95 66.7 ms (66.7 to 83.3, n=3) | 2297 ms (1858 to 2509, n=3), good | 2535 ms (2369 to 2603, n=3), poor (usable at 5791 ms (5649 to 6274, n=3)) | none | settled in 1303 ms (1252 to 1338, n=3), fluid | scroll, blocking |
| typical (50 cards) | neither | 208 ms (208 to 224, n=3), needs-improvement | 24.9 fps (24.8 to 26.4, n=3), p95 100 ms (100 to 117, n=3), slow | 146 ms (140 to 169, n=3) to show (p95), fluid; pacing p95 83 ms (67 to 100, n=3) | 2418 ms (2157 to 2613, n=3), good | 3286 ms (3236 to 3653, n=3), poor (usable at 6421 ms (6264 to 7798, n=3)) | first frame 4287 ms (3342 to 5081, n=3), 99.3 % (99.0 to 99.7, n=3) shown, stalls 457 ms (233 to 751, n=3), slow | settled in 1344 ms (1325 to 1493, n=3), fluid | tap, scroll, camera, blocking |
| heavy (120 cards) | neither | 400 ms (304 to 416, n=3), needs-improvement | 4.8 fps (4.3 to 5.3, n=3), p95 317 ms (283 to 383, n=3), slow | 591 ms (476 to 660, n=3) to show (p95), slow; pacing p95 300 ms (217 to 383, n=3) | 1447 ms (1425 to 1447, n=3), good | 27939 ms (27539 to 28422, n=3), poor (usable at 33757 ms (33546 to 34006, n=3)) | first frame 5882 ms (5694 to 7323, n=3), 99.5 % (99.4 to 99.8, n=3) shown, stalls n/a, slow | settled in 15262 ms (15262 to 15262, n=1), slow, 2 of 3 run(s) had one that didn't open fully | tap, scroll, updates, camera, blocking, dialog |

Restart, app process to a usable reference dashboard: 15482 ms (15033 to 16369, n=3) (poor; app-restart; first page about:blank). Engine ready 2911 ms (2582 to 3001, n=3), not graded. Android's TTID 2350 ms (1727 to 2527, n=3): the first frame of the kiosk's loading screen; not graded. app-restart: Android ignored the force-stop (the app is protected as the Device Owner), so the app was restarted with its own restart, which ends its process and starts a new one; the restart is timed from that new process's start, as with a force-stop.
Viewport (CSS px, device pixel ratio): ((1280, 800), 1); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1800 MHz (1608 to 1800); typical-nocam 1800 MHz (1800 to 1800); typical 1800 MHz (1800 to 1800); heavy 1800 MHz (1800 to 1800); the CPU's top clock is 1800 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
The test computer's network (link unknown): to its gateway p95 1.0 ms, max 1.0 ms; to the panel p95 91.0 ms, max 97.0 ms. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 2 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 3 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 1 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 919 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 2 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 978 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 3 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 670 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras over WebRTC, run 1 (detail): decoder not reported, 445 frames decoded, 4 dropped, 3 freezes (0.8 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 339 for 445 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 2 (detail): decoder not reported, 447 frames decoded, 4 dropped, 1 freezes (0.2 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 321 for 447 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 3 (detail): decoder not reported, 449 frames decoded, 2 dropped, 2 freezes (0.5 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 309 for 449 frames, stalls by them up to 0.0 s.
typical cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 5673 ms, 100 % shown, stalls 0 ms, slow; run 2: first frame 5674 ms, 100 % shown, stalls 0 ms, slow; run 3: first frame 5410 ms, 100 % shown, stalls 0 ms, slow.
heavy cameras over WebRTC, run 1 (detail): decoder not reported, 1473 frames decoded, 3 dropped, freezes n/a (the receiver's counts cover 24.6 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 299 for 1473 frames, stalls by them up to 17.6 s.
heavy cameras over WebRTC, run 2 (detail): decoder not reported, 1319 frames decoded, 1 dropped, freezes n/a (the receiver's counts cover 22.0 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 285 for 1319 frames, stalls by them up to 19.5 s.
heavy cameras over WebRTC, run 3 (detail): decoder not reported, 976 frames decoded, 2 dropped, freezes n/a (the receiver's counts cover 16.3 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 339 for 976 frames, stalls by them up to 13.2 s.
heavy cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 6406 ms, 52 % shown, stalls 20514 ms, slow; run 2: first frame 7858 ms, 44 % shown, stalls 21632 ms, slow; run 3: first frame 7723 ms, 42 % shown, stalls 21131 ms, slow.
light: more-info dialogs (detail): the first frame of the open 392 ms (379 to 418, n=3) after the tile's event, closed in 297 ms (282 to 309, n=3); their open animations missed 228 refresh(es) in all, the longest frame of an open 884 ms; shown as dialog.
typical-nocam: more-info dialogs (detail): the first frame of the open 730 ms (642 to 744, n=3) after the tile's event, closed in 285 ms (254 to 294, n=3); their open animations missed 212 refresh(es) in all, the longest frame of an open 1034 ms; shown as dialog.
typical: more-info dialogs (detail): the first frame of the open 776 ms (760 to 1325, n=3) after the tile's event, closed in 353 ms (273 to 826, n=3); their open animations missed 239 refresh(es) in all, the longest frame of an open 1325 ms; shown as dialog.
heavy: more-info dialogs (detail): the first frame of the open 9168 ms (8841 to 11152, n=3) after the tile's event, closed in 4427 ms (3035 to 4739, n=3); their open animations missed 598 refresh(es) in all, the longest frame of an open 3582 ms; shown as dialog.
heavy: more-info dialogs that didn't open fully or weren't measured: sensor: it never opened within 20 s; sensor: its history graph wasn't drawn within 20 s.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 54 fps (good), updates p95 146 ms (fluid), opens in 1356 ms |  | scroll 53 fps (good), updates p95 136 ms (fluid), opens in 2269 ms | scroll 53 fps (good), updates p95 142 ms (good), opens in 2479 ms |
| typical-nocam | scroll 32 fps (slow), updates p95 156 ms (good), opens in 2509 ms | scroll 33 fps (fluid), updates p95 216 ms (fluid), opens in 1858 ms |  | scroll 30 fps (slow), updates p95 171 ms (slow), opens in 2297 ms |
| typical | scroll 25 fps (slow), updates p95 169 ms (fluid), opens in 2613 ms | scroll 25 fps (slow), updates p95 146 ms (fluid), opens in 2157 ms | scroll 26 fps (slow), updates p95 140 ms (good), opens in 2418 ms |  |
| heavy |  | scroll 5 fps (slow), updates p95 476 ms (slow), opens in 1447 ms | scroll 5 fps (slow), updates p95 591 ms (slow), opens in 1425 ms | scroll 4 fps (slow), updates p95 660 ms (slow), opens in 1447 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 504 ms | 0 (0) | no frame over its budget |  |
| typical-nocam | 503 ms | 0 (0) | no frame over its budget |  |
| typical | 503 ms | 0 (0) | no frame over its budget |  |
| heavy | 503 ms | 0 (0) | no frame over its budget |  |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 23.3 MB (23.2 to 23.5, n=3) | 28 MB |
| gpu | 89.0 MB (87.0 to 90.4, n=3) | 101 MB |
| main | 219 MB (219 to 222, n=3) | 292 MB |
| media | 32.3 MB (29.3 to 34.3, n=3) | 41 MB |
| tab | 567 MB (564 to 571, n=3) | 560 MB |
| utility | 35.4 MB (35.3 to 35.5, n=3) | 41 MB |
| app, all processes | 968 MB (961 to 971, n=3) | 1017 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 2265 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 1017 MB against 979 MB: over
- device_available_min: 240 MB against 294 MB: over

## Detail: animations it can handle (test page, not graded)

Largest element count before the first step that missed the target (median of runs). A + means it held at the ladder's last step.

| Family | 60 fps | 30 fps |
|---|---|---|
| css-transform | 128 (128 to 128, n=3) | 256 (256 to 256, n=3) |
| css-opacity | 256 (128 to 256, n=3) | 256 (256 to 256, n=3) |
| svg | 0 (0 to 0, n=3) | 0 (0 to 0, n=3) |
| canvas2d | 32 (32 to 32, n=3) | 512 (512 to 512, n=3) |
| ha-cards | 8 (8 to 16, n=3) | 64 (64 to 64, n=3) |

Scroll p95 33.3 ms (33.3 to 33.3, n=3). JS state burst 24 ms (24 to 24, n=3) (band needs-improvement, checksum ok). Test page LCP 150 ms (140 to 208, n=3).

## Memory budget (real use, not graded)

- app_pss_peak: 605 MB against 979 MB: ok
- device_available_min: 616 MB against 294 MB: ok
