# Clarity report: Aqara S1 Plus

Allwinner QUAD-CORE R818 EVB2, Android 10 (API 29), armeabi-v7a, 4 cores, 1976 MB RAM, app 1.0.1-33a683a, GeckoView 159.0.

Graded compiled: speed-profile (unknown, arm, armeabi-v7a). Clarity compiled the app before the runs, as an update does, from speed-profile (unknown).

**Aqara S1 Plus: Clarity D, a good wall panel for light dashboards. Held back by typical dashboards without a camera: the main thread is blocked for 2.8 s after the view is drawn.**

Light dashboards feel good: taps, live updates and opening a view are quick, and scrolling and more-info dialogs are fluid. Bigger dashboards slow down: typical without a camera blocks for 2.8 s after it is drawn, and heavy takes 1.2 s to show a change and doesn't open a more-info dialog fully. The likely limit is the browser's main thread: it stays busy (76% of a core on typical with a camera playing), and the page draws too few frames. Memory is a limit: the app peaks at 1002 MB, over its 988 MB budget.

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | fluid | 96 ms (64 to 120, n=3), good | 42.5 fps (40.7 to 42.7, n=3), p95 66.7 ms (50.0 to 66.7, n=3), fluid | 94.1 ms (93.9 to 96.2, n=3) to show (p95), good; pacing p95 50.0 ms (50.0 to 66.7, n=3) | 916 ms (909 to 1339, n=3), good | 133 ms (116 to 183, n=3), good (usable at 1183 ms (1155 to 1655, n=3)) | none | settled in 1039 ms (1025 to 1064, n=3), fluid | scroll, dialog |
| typical-nocam (50 cards) | neither | 120 ms (104 to 144, n=3), good | 36.5 fps (34.3 to 38.4, n=3), p95 66.7 ms (66.7 to 83.3, n=3), fluid | 106 ms (102 to 111, n=3) to show (p95), good; pacing p95 83 ms (50 to 133, n=3) | 1048 ms (800 to 1990, n=3), good | 2762 ms (2679 to 3062, n=3), poor (usable at 4559 ms (4226 to 5833, n=3)) | none | settled in 1405 ms (1249 to 1840, n=3), fluid | blocking |
| typical (50 cards) | neither | 144 ms (120 to 200, n=3), good | 23.6 fps (21.9 to 28.1, n=3), p95 117 ms (100 to 133, n=3), slow | 104 ms (101 to 141, n=3) to show (p95), good; pacing p95 100 ms (83 to 100, n=3) | 1172 ms (1059 to 1425, n=3), good | 3861 ms (3545 to 4277, n=3), poor (usable at 6017 ms (5640 to 6753, n=3)) | first frame 4457 ms (4387 to 4972, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), slow | settled in 1747 ms (1649 to 1937, n=3), fluid | scroll, camera, blocking |
| heavy (120 cards) | neither | 472 ms (448 to 584, n=3), needs-improvement | 3.6 fps (3.3 to 4.5, n=3), p95 483 ms (383 to 533, n=3), slow | 1221 ms (729 to 1472, n=3) to show (p95), slow; pacing p95 300 ms (217 to 700, n=3) | 1416 ms (1226 to 1480, n=3), good | 36219 ms (32174 to 39964, n=3), poor (usable at 41876 ms (38169 to 46582, n=3)) | first frame 6510 ms (5141 to 8148, n=3), 100 % (100 to 100, n=3) shown, stalls n/a, slow | never settled, slow, 3 of 3 run(s) had one that didn't open fully | tap, scroll, updates, camera, blocking, dialog |

Restart, app process to a usable reference dashboard: 15519 ms (15120 to 18412, n=3) (poor; relaunched-by-system; first page about:blank). Engine ready 3433 ms (3397 to 3537, n=3), not graded. Android's TTID 1585 ms (1571 to 1643, n=3): the first frame of the kiosk's loading screen; not graded.
Viewport (CSS px, device pixel ratio): ((960, 480), 1.5); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1512 MHz (1512 to 1512); typical-nocam 1512 MHz (1512 to 1512); typical 1512 MHz (1512 to 1512); heavy 1512 MHz (1512 to 1512); the CPU's top clock is 1608 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
The test computer's network (link unknown): to its gateway no answer; to the panel no answer. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.allwinner.video.decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 2 (detail): decoders 1 (OMX.allwinner.video.decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 3 (detail): decoders 2 (OMX.allwinner.video.decoder.avc), 1 flushes, 0 drains; 7 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 1 (detail): decoders 5 (OMX.allwinner.video.decoder.avc), 5 flushes, 0 drains; 1417 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 2 (detail): decoders 5 (OMX.allwinner.video.decoder.avc), 5 flushes, 0 drains; 1151 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 3 (detail): decoders 5 (OMX.allwinner.video.decoder.avc), 5 flushes, 0 drains; 1381 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras over WebRTC, run 1 (detail): decoder not reported, 445 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 372 for 445 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 2 (detail): decoder not reported, 450 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 356 for 450 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 3 (detail): decoder not reported, 450 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 356 for 450 frames, stalls by them up to 0.5 s.
typical cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 4919 ms, 100 % shown, stalls 0 ms, slow; run 2: first frame 4834 ms, 100 % shown, stalls 0 ms, slow; run 3: first frame 4622 ms, 100 % shown, stalls 0 ms, slow.
heavy cameras over WebRTC, run 1 (detail): decoder not reported, 280 frames decoded, 0 dropped, freezes n/a (the receiver's counts cover 4.7 s of the window's 30.5 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 135 for 280 frames, stalls by them up to 27.3 s.
heavy cameras over WebRTC, run 2 (detail): decoder not reported, 646 frames decoded, 0 dropped, freezes n/a (the receiver's counts cover 6.5 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 157 for 646 frames, stalls by them up to 25.2 s.
heavy cameras over WebRTC, run 3 (detail): decoder not reported, 434 frames decoded, 0 dropped, freezes n/a (the receiver's counts cover 7.2 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 159 for 434 frames, stalls by them up to 25.5 s.
heavy cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 8149 ms, 38 % shown, stalls 24155 ms, slow; run 2: first frame 8180 ms, 31 % shown, stalls 25275 ms, slow; run 3: first frame 6418 ms, 26 % shown, stalls 26982 ms, slow.
light: more-info dialogs (detail): the first frame of the open 314 ms (303 to 338, n=3) after the tile's event, closed in 532 ms (469 to 571, n=3); their open animations missed 245 refresh(es) in all, the longest frame of an open 932 ms; shown as bottom-sheet.
typical-nocam: more-info dialogs (detail): the first frame of the open 541 ms (502 to 743, n=3) after the tile's event, closed in 654 ms (492 to 698, n=3); their open animations missed 213 refresh(es) in all, the longest frame of an open 966 ms; shown as bottom-sheet.
typical: more-info dialogs (detail): the first frame of the open 964 ms (634 to 1000, n=3) after the tile's event, closed in 626 ms (576 to 888, n=3); their open animations missed 223 refresh(es) in all, the longest frame of an open 1000 ms; shown as bottom-sheet.
heavy: more-info dialogs (detail): the first frame of the open 5301 ms (4470 to 5925, n=3) after the tile's event, closed in 445 ms (344 to 508, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 5925 ms; shown as bottom-sheet.
heavy: more-info dialogs that didn't open fully or weren't measured: climate: it never opened within 20 s; sensor: it never opened within 20 s.
heavy: HA still held climate.clarity_0, sensor.clarity_10 after the view's own wait in 3 of 3 run(s), so the page moved to the start view, untimed, where not all of them came; the next view opened from wherever HA was then (heavy: HA's late history.back() took it back). What the dialogs did within their wait is this view's result.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 42 fps (fluid), updates p95 94 ms (good), opens in 1339 ms |  | scroll 41 fps (fluid), updates p95 94 ms (good), opens in 916 ms | scroll 43 fps (fluid), updates p95 96 ms (good), opens in 909 ms |
| typical-nocam | scroll 38 fps (fluid), updates p95 106 ms (good), opens in 1990 ms | scroll 36 fps (fluid), updates p95 111 ms (good), opens in 1048 ms |  | scroll 34 fps (slow), updates p95 102 ms (good), opens in 800 ms |
| typical | scroll 22 fps (slow), updates p95 141 ms (good), opens in 1425 ms | scroll 24 fps (slow), updates p95 101 ms (good), opens in 1172 ms | scroll 28 fps (slow), updates p95 104 ms (good), opens in 1059 ms |  |
| heavy |  | scroll 5 fps (slow), updates p95 1472 ms (slow), opens in 1226 ms | scroll 4 fps (slow), updates p95 729 ms (slow), opens in 1480 ms | scroll 3 fps (slow), updates p95 1221 ms (slow), opens in 1416 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light | 503 ms | 0 (0) | no frame over its budget |  |
| typical-nocam | 504 ms | 0 (0) | no frame over its budget |  |
| typical | 504 ms | 0 (0) | no frame over its budget |  |
| heavy | 502 ms | 0 (0) | no frame over its budget |  |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 13.2 MB (13.1 to 14.2, n=3) | 14 MB |
| gpu | 288 MB (275 to 292, n=3) | 276 MB |
| main | 216 MB (215 to 218, n=3) | 207 MB |
| media | 51.0 MB (38.7 to 52.5, n=3) | 30 MB |
| tab | 449 MB (446 to 458, n=3) | 479 MB |
| utility | 21.6 MB (21.5 to 21.7, n=3) | 22 MB |
| app, all processes | 1039 MB (1021 to 1044, n=3) | 1002 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 1521 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 1002 MB against 988 MB: over
- device_available_min: 561 MB against 296 MB: ok

Not measured on their own: bluetooth-proxy (it scans only while Home Assistant listens, and Clarity's reference run has no Home Assistant listening, so on by itself it would measure an idle pane; measured by hand with HA listening (#121)); camera (the S1 has no camera, so the pane can't run here); notifications (it only waits for a notify call; Clarity's pane fixtures (tools/perf, #205) don't switch it yet); radio (its on/off is the radio mode, which Clarity leaves as it is so the panel's Zigbee or Thread network stays up); timers (it comes only with the voice assistant and has no switch of its own, so it is inside assist's share); video (off by default, and idle it only waits for a play call; Clarity's pane fixtures (tools/perf) don't switch it).

## Detail: animations it can handle (test page, not graded)

Largest element count before the first step that missed the target (median of runs). A + means it held at the ladder's last step.

| Family | 60 fps | 30 fps |
|---|---|---|
| css-transform | 2 (2 to 2, n=3) | 64 (64 to 64, n=3) |
| css-opacity | 0 (0 to 0, n=3) | 2 (2 to 2, n=3) |
| svg | 2 (2 to 2, n=3) | 4 (4 to 4, n=3) |
| canvas2d | 8 (8 to 8, n=3) | 256 (256 to 256, n=3) |
| ha-cards | 0 (0 to 0, n=3) | 16 (0 to 16, n=3) |

Scroll p95 33.3 ms (33.3 to 33.3, n=3). JS state burst 30 ms (29 to 31, n=3) (band needs-improvement, checksum ok). Test page LCP 180 ms (162 to 230, n=3).

## Real use on this dashboard (not graded)

Your own dashboard and panes. These numbers change with your Home Assistant, so they are not in the grade.

App process start to dashboard load 4019 ms (3810 to 4576, n=3) (relaunched-by-system). Dashboard load 8474 ms (8395 to 8593, n=3) (quiet-gap); its load event 4695 ms (4339 to 7509, n=3); force-stop to a settled dashboard 12658 ms (12644 to 13133, n=3).
Idle: app PSS 722 MB (721 to 723, n=3), device RAM in use 57.9 % (57.5 to 58.1, n=3), app CPU 24.5 % of a core (17.5 to 45.4, n=3), device busy 22.2 % (20.0 to 27.8, n=3), 0.1 frames/s (0.1 to 0.3, n=3) presented.

| Process | PSS at idle |
|---|---|
| crashhelper | 13.5 MB (13.4 to 13.5, n=3) |
| gpu | 177 MB (176 to 181, n=3) |
| main | 202 MB (199 to 205, n=3) |
| tab | 328 MB (326 to 331, n=3) |

## Memory budget (real use, not graded)

- app_pss_peak: 791 MB against 988 MB: ok
- device_available_min: 779 MB against 296 MB: ok

## Panes (real use, not graded)

| Pane | Method | PSS | CPU |
|---|---|---|---|
| radio | process | 1.7 MB | 0.2 % |
