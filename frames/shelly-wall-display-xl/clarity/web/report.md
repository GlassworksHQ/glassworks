# Clarity report: shelly-wall-display-xl

Shelly Blake, Android 11 (API 30), arm64-v8a, 4 cores, 1957 MB RAM, app 0.2.0-33a683a, GeckoView 159.0.

Graded compiled: speed-profile (unknown, arm64, arm64-v8a). Clarity compiled the app before the runs, as an update does, from speed-profile (unknown).

**shelly-wall-display-xl: Clarity D, a good wall panel for light dashboards. Held back by typical dashboards without a camera: scrolling averages 31.7 fps (p95 83 ms); the main thread is blocked for 2.3 s after the view is drawn.**

Light dashboards feel good: taps, live updates and opening a view are quick, scrolling is smooth, and more-info dialogs are fluid. Bigger dashboards slow down: typical without a camera blocks for 2.3 s after it is drawn, and heavy takes 0.5 s to show a change and doesn't open a more-info dialog fully. The likely limit is the browser's main thread: it stays busy (87% of a core on typical with a camera playing), and the page draws too few frames. Memory isn't the limit (932 of 979 MB).

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | fluid | 96 ms (72 to 120, n=3), good | 53.7 fps (53.0 to 54.1, n=3), p95 33.3 ms (33.3 to 33.3, n=3), good | 139 ms (119 to 140, n=3) to show (p95), good; pacing p95 66.7 ms (66.7 to 83.3, n=3) | 1822 ms (1354 to 2334, n=3), good | 0.0 ms (0.0 to 16.8, n=3), good (usable at 1823 ms (1354 to 2385, n=3)) | none | settled in 1067 ms (997 to 1095, n=3), fluid | dialog |
| typical-nocam (50 cards) | neither | 136 ms (104 to 144, n=3), good | 31.7 fps (30.9 to 33.6, n=3), p95 83.3 ms (66.7 to 83.3, n=3), slow | 172 ms (163 to 180, n=3) to show (p95), fluid; pacing p95 100 ms (100 to 100, n=3) | 2144 ms (1704 to 2666, n=3), good | 2319 ms (2168 to 2435, n=3), poor (usable at 5384 ms (4935 to 6215, n=3)) | none | settled in 1222 ms (1155 to 1359, n=3), fluid | scroll, blocking |
| typical (50 cards) | neither | 152 ms (128 to 296, n=3), good | 25.9 fps (23.8 to 26.6, n=3), p95 117 ms (100 to 117, n=3), slow | 139 ms (135 to 139, n=3) to show (p95), good; pacing p95 83 ms (67 to 100, n=3) | 2164 ms (2081 to 2405, n=3), good | 3237 ms (3236 to 3520, n=3), poor (usable at 6500 ms (6256 to 6842, n=3)) | first frame 3435 ms (3199 to 4774, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), fluid | settled in 1259 ms (1130 to 1359, n=3), fluid | scroll, blocking |
| heavy (120 cards) | neither | 312 ms (304 to 345, n=3), needs-improvement | 4.7 fps (4.6 to 5.0, n=3), p95 300 ms (283 to 317, n=3), slow | 506 ms (469 to 912, n=3) to show (p95), slow; pacing p95 200 ms (167 to 217, n=3) | 1300 ms (1288 to 1380, n=3), good | 26504 ms (26504 to 28055, n=3), poor (usable at 32358 ms (31821 to 33942, n=3)) | first frame 5453 ms (5444 to 6622, n=3), 100 % (100 to 100, n=3) shown, stalls n/a, slow | never settled, slow, 3 of 3 run(s) had one that didn't open fully | tap, scroll, updates, camera, blocking, dialog |

Restart, app process to a usable reference dashboard: 15007 ms (14967 to 16945, n=3) (poor; app-restart; first page about:blank). Engine ready 3199 ms (2577 to 3374, n=3), not graded. Android's TTID 1819 ms (1582 to 2171, n=3): the first frame of the kiosk's loading screen; not graded. app-restart: Android ignored the force-stop (the app is protected as the Device Owner), so the app was restarted with its own restart, which ends its process and starts a new one; the restart is timed from that new process's start, as with a force-stop.
Viewport (CSS px, device pixel ratio): ((1280, 800), 1); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1800 MHz (1416 to 1800); typical-nocam 1800 MHz (1608 to 1800); typical 1800 MHz (1800 to 1800); heavy 1800 MHz (1800 to 1800); the CPU's top clock is 1800 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
The test computer's network (wired): to its gateway p95 2.2 ms, max 3.6 ms; to the panel p95 7.1 ms, max 9.3 ms. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 2 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 3 (detail): decoders 1 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 1 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 864 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 2 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 841 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 3 (detail): decoders 4 (OMX.rk.video_decoder.avc), 0 flushes, 0 drains; 1018 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras over WebRTC, run 1 (detail): decoder not reported, 450 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 338 for 450 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 2 (detail): decoder not reported, 451 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 305 for 451 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 3 (detail): decoder not reported, 450 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 356 for 450 frames, stalls by them up to 0.0 s.
typical cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 6187 ms, 100 % shown, stalls 0 ms, slow; run 2: first frame 4640 ms, 100 % shown, stalls 0 ms, slow; run 3: first frame 5379 ms, 100 % shown, stalls 0 ms, slow.
heavy cameras over WebRTC, run 1 (detail): decoder not reported, 1539 frames decoded, 0 dropped, freezes n/a (the receiver's counts cover 15.7 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 323 for 1539 frames, stalls by them up to 16.1 s.
heavy cameras over WebRTC, run 2 (detail): decoder not reported, 1161 frames decoded, 1 dropped, freezes n/a (the receiver's counts cover 19.4 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 316 for 1161 frames, stalls by them up to 15.6 s.
heavy cameras over WebRTC, run 3 (detail): decoder not reported, 1460 frames decoded, 0 dropped, freezes n/a (the receiver's counts cover 24.3 s of the window's 30.3 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 298 for 1460 frames, stalls by them up to 18.5 s.
heavy cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 6972 ms, 50 % shown, stalls 18056 ms, slow; run 2: first frame 7681 ms, 51 % shown, stalls 19213 ms, slow; run 3: first frame 6883 ms, 54 % shown, stalls 19280 ms, slow.
light: more-info dialogs (detail): the first frame of the open 381 ms (361 to 414, n=3) after the tile's event, closed in 268 ms (252 to 271, n=3); their open animations missed 211 refresh(es) in all, the longest frame of an open 884 ms; shown as dialog.
typical-nocam: more-info dialogs (detail): the first frame of the open 661 ms (595 to 676, n=3) after the tile's event, closed in 297 ms (292 to 343, n=3); their open animations missed 210 refresh(es) in all, the longest frame of an open 934 ms; shown as dialog.
typical: more-info dialogs (detail): the first frame of the open 935 ms (905 to 1259, n=3) after the tile's event, closed in 352 ms (317 to 445, n=3); their open animations missed 90 refresh(es) in all, the longest frame of an open 1259 ms; shown as dialog.
heavy: more-info dialogs (detail): the first frame of the open 13810 ms (10696 to 21195, n=3) after the tile's event, closed in 6614 ms (4779 to 7113, n=3); their open animations missed 546 refresh(es) in all, the longest frame of an open 3482 ms; shown as dialog.
heavy: more-info dialogs that didn't open fully or weren't measured: sensor: it didn't finish opening within 20 s; sensor: its history graph wasn't drawn within 20 s.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 54 fps (good), updates p95 140 ms (good), opens in 1354 ms |  | scroll 53 fps (good), updates p95 119 ms (good), opens in 1822 ms | scroll 54 fps (good), updates p95 139 ms (good), opens in 2334 ms |
| typical-nocam | scroll 32 fps (slow), updates p95 180 ms (fluid), opens in 2666 ms | scroll 34 fps (fluid), updates p95 163 ms (fluid), opens in 2144 ms |  | scroll 31 fps (slow), updates p95 172 ms (fluid), opens in 1704 ms |
| typical | scroll 27 fps (slow), updates p95 135 ms (good), opens in 2405 ms | scroll 26 fps (slow), updates p95 139 ms (good), opens in 2164 ms | scroll 24 fps (slow), updates p95 139 ms (good), opens in 2081 ms |  |
| heavy |  | scroll 5 fps (slow), updates p95 469 ms (slow), opens in 1380 ms | scroll 5 fps (slow), updates p95 506 ms (slow), opens in 1288 ms | scroll 5 fps (slow), updates p95 912 ms (slow), opens in 1300 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 503 ms | 0 (0) | no frame over its budget |  |
| typical-nocam | 503 ms | 0 (0) | no frame over its budget |  |
| typical | 503 ms | 0 (0) | no frame over its budget |  |
| heavy | 504 ms | 0 (0) | no frame over its budget |  |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 7.8 MB (7.2 to 8.8, n=3) | 14 MB |
| gpu | 88.5 MB (80.8 to 90.1, n=3) | 98 MB |
| main | 217 MB (210 to 222, n=3) | 298 MB |
| media | 25.6 MB (24.7 to 28.0, n=3) | 37 MB |
| tab | 550 MB (546 to 555, n=3) | 535 MB |
| utility | 29.9 MB (28.0 to 30.2, n=3) | 33 MB |
| app, all processes | 918 MB (901 to 931, n=3) | 932 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 2178 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 932 MB against 979 MB: ok
- device_available_min: 327 MB against 294 MB: ok

## Detail: animations it can handle (test page, not graded)

Largest element count before the first step that missed the target (median of runs). A + means it held at the ladder's last step.

| Family | 60 fps | 30 fps |
|---|---|---|
| css-transform | 128 (128 to 128, n=3) | 256 (256 to 256, n=3) |
| css-opacity | 256 (256 to 256, n=3) | 256 (256 to 256, n=3) |
| svg | 0 (0 to 0, n=3) | 0 (0 to 0, n=3) |
| canvas2d | 32 (32 to 64, n=3) | 512 (512 to 512, n=3) |
| ha-cards | 16 (16 to 16, n=3) | 64 (64 to 64, n=3) |

Scroll p95 33.3 ms (33.3 to 33.3, n=3). JS state burst 24 ms (24 to 25, n=3) (band needs-improvement, checksum ok). Test page LCP 138 ms (126 to 151, n=3).

## Real use on this dashboard (not graded)

Your own dashboard and panes. These numbers change with your Home Assistant, so they are not in the grade.

App process start to dashboard load 2887 ms (2615 to 2895, n=3) (app-restart). Dashboard load 6344 ms (6182 to 6730, n=3) (quiet-gap); its load event 5273 ms (5074 to 5612, n=3); stop (the force-stop, or the app restart where Android ignored it) to a settled dashboard 9427 ms (9323 to 10051, n=3).
Idle: app PSS 726 MB (724 to 726, n=3), device RAM in use 59.2 % (59.0 to 59.7, n=3), app CPU 37.5 % of a core (34.4 to 46.3, n=3), device busy 16.5 % (16.1 to 18.8, n=3), 0 frames/s (0 to 0, n=3) presented.

| Process | PSS at idle |
|---|---|
| crashhelper | 13.3 MB (13.3 to 13.4, n=3) |
| gpu | 67.3 MB (67.2 to 67.6, n=3) |
| main | 303 MB (303 to 307, n=3) |
| tab | 340 MB (338 to 342, n=3) |

## Memory budget (real use, not graded)

- app_pss_peak: 726 MB against 979 MB: ok
- device_available_min: 601 MB against 294 MB: ok

## Panes (real use, not graded)

| Pane | Method | PSS | CPU |
|---|---|---|---|
| radio | process | 0.0 MB | 0.0 % |
