# Clarity report: Aqara S1 Plus

Allwinner QUAD-CORE R818 EVB2, Android 10 (API 29), armeabi-v7a, 4 cores, 1976 MB RAM, app 1.0.0-46587b0, GeckoView 159.0.

**Aqara S1 Plus: Clarity D, a good wall panel for light dashboards. Held back by typical dashboards without a camera: the main thread is blocked for 2.9 s after the view is drawn.**

Light dashboards feel good: taps, live updates and opening a view are quick, and scrolling and more-info dialogs are fluid. Bigger dashboards slow down: typical without a camera blocks for 2.9 s after it is drawn, and heavy takes 1.9 s to show a change and doesn't open a more-info dialog fully. The likely limit is the browser's main thread: it stays busy (104% of a core on typical with a camera playing), and the page draws too few frames. Memory isn't the limit (938 of 988 MB).

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms, taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | fluid | 128 ms (112 to 184, n=3), good | 42.9 fps (42.7 to 44.6, n=3), p95 50.0 ms (50.0 to 66.7, n=3), fluid | 101 ms (88 to 106, n=3) to show (p95), good; pacing p95 50.0 ms (50.0 to 66.7, n=3) | 963 ms (947 to 1092, n=3), good | 116 ms (100 to 183, n=3), good (usable at 1271 ms (1119 to 1416, n=3)) | none | settled in 1208 ms (1194 to 1285, n=3), fluid | scroll, dialog |
| typical-nocam (50 cards) | neither | 96 ms (88 to 144, n=3), good | 37.0 fps (35.2 to 37.5, n=3), p95 66.7 ms (66.7 to 83.3, n=3), fluid | 106 ms (101 to 108, n=3) to show (p95), good; pacing p95 83 ms (67 to 100, n=3) | 1249 ms (1067 to 1631, n=3), good | 2929 ms (2447 to 3095, n=3), poor (usable at 4778 ms (4776 to 5081, n=3)) | none | settled in 1234 ms (1216 to 1391, n=3), fluid | blocking |
| typical (50 cards) | neither | 200 ms (184 to 224, n=3), good | 23.6 fps (23.3 to 24.1, n=3), p95 117 ms (117 to 117, n=3), slow | 117 ms (109 to 119, n=3) to show (p95), good; pacing p95 117 ms (117 to 117, n=3) | 1338 ms (801 to 1709, n=3), good | 3811 ms (3611 to 4527, n=3), poor (usable at 6823 ms (6316 to 7128, n=3)) | first frame 4651 ms (4479 to 5981, n=3), 100 % (100 to 100, n=3) shown, stalls 0 ms (0 to 0, n=3), slow | settled in 1629 ms (1254 to 1820, n=3), fluid | scroll, camera, blocking |
| heavy (120 cards) | neither | 440 ms (368 to 504, n=3), needs-improvement | 3.5 fps (3.0 to 4.0, n=3), p95 550 ms (500 to 650, n=3), slow | 1945 ms (1238 to 1990, n=3) to show (p95), slow; pacing p95 450 ms (383 to 467, n=3) | 1415 ms (1183 to 1711, n=3), good | 36269 ms (20954 to 36635, n=3), poor (usable at 42272 ms (26483 to 42754, n=3)) | first frame 5763 ms (5264 to 6572, n=3), 100 % (99 to 100, n=3) shown, stalls n/a, slow | never settled, slow, 3 of 3 run(s) had one that didn't open fully | tap, scroll, updates, camera, blocking, dialog |

Restart, app process to a usable reference dashboard: 15170 ms (15097 to 15814, n=3) (poor; relaunched-by-system; first page about:blank). Engine ready 3665 ms (3528 to 3793, n=3), not graded. Android's TTID 1495 ms (1375 to 1636, n=3): the first frame of the kiosk's loading screen; not graded.
Viewport (CSS px, device pixel ratio): ((960, 480), 1.5); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1512 MHz (1512 to 1512); typical-nocam 1512 MHz (1512 to 1512); typical 1512 MHz (1512 to 1512); heavy 1512 MHz (1512 to 1512); the CPU's top clock is 1608 MHz.
Camera video over the LAN (UDP), as in a real home: the panel reached this computer over UDP on the LAN, as a real setup's video goes.
The test computer's network (link unknown): to its gateway no answer; to the panel no answer. It carried the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.allwinner.video.decoder.avc), 0 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 2 (detail): decoders 2 (OMX.allwinner.video.decoder.avc), 1 flushes, 0 drains; 7 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras, run 3 (detail): decoders 1 (OMX.allwinner.video.decoder.avc), 1 flushes, 0 drains; 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 1 (detail): decoders 5 (OMX.allwinner.video.decoder.avc), 5 flushes, 0 drains; 1329 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 2 (detail): decoders 5 (OMX.allwinner.video.decoder.avc), 5 flushes, 0 drains; 1081 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
heavy cameras, run 3 (detail): decoders 5 (OMX.allwinner.video.decoder.avc), 5 flushes, 0 drains; 1290 frames presented inside the stalls (the callbacks', not the stream's); 0 segments, fetch p95 n/a (queued p95 n/a), longest gap between a stream's segments n/a.
typical cameras over WebRTC, run 1 (detail): decoder not reported, 449 frames decoded, 1 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 365 for 449 frames, stalls by them up to 0.0 s.
typical cameras over WebRTC, run 2 (detail): decoder not reported, 450 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 329 for 450 frames, stalls by them up to 0.5 s.
typical cameras over WebRTC, run 3 (detail): decoder not reported, 451 frames decoded, 0 dropped, 0 freezes (0.0 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 362 for 451 frames, stalls by them up to 0.0 s.
typical cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 5149 ms, 100 % shown, stalls 0 ms, slow; run 2: first frame 4450 ms, 100 % shown, stalls 0 ms, slow; run 3: first frame 5056 ms, 100 % shown, stalls 0 ms, slow.
heavy cameras over WebRTC, run 1 (detail): decoder not reported, 253 frames decoded, 0 dropped, freezes n/a (the receiver's counts cover 4.1 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 159 for 253 frames, stalls by them up to 24.6 s.
heavy cameras over WebRTC, run 2 (detail): decoder not reported, 155 frames decoded, 0 dropped, freezes n/a (the receiver's counts cover 2.6 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 211 for 155 frames, stalls by them up to 23.2 s.
heavy cameras over WebRTC, run 3 (detail): decoder not reported, 305 frames decoded, 0 dropped, freezes n/a (the receiver's counts cover 5.1 s of the window's 30.1 s), candidate host/None; the page's frame callbacks (detail, how busy the page was): 160 for 305 frames, stalls by them up to 24.9 s.
heavy cameras over HLS, the fallback (detail, not graded; slow by the camera bars): run 1: first frame 7330 ms, 29 % shown, stalls 26811 ms, slow; run 2: first frame 6433 ms, 34 % shown, stalls 24375 ms, slow; run 3: first frame 6746 ms, 82 % shown, stalls 7631 ms, slow.
light: more-info dialogs (detail): the first frame of the open 299 ms (276 to 354, n=3) after the tile's event, closed in 563 ms (507 to 642, n=3); their open animations missed 302 refresh(es) in all, the longest frame of an open 1066 ms; shown as bottom-sheet.
typical-nocam: more-info dialogs (detail): the first frame of the open 592 ms (567 to 718, n=3) after the tile's event, closed in 616 ms (594 to 641, n=3); their open animations missed 226 refresh(es) in all, the longest frame of an open 949 ms; shown as bottom-sheet.
typical: more-info dialogs (detail): the first frame of the open 974 ms (775 to 976, n=3) after the tile's event, closed in 584 ms (504 to 610, n=3); their open animations missed 127 refresh(es) in all, the longest frame of an open 976 ms; shown as bottom-sheet.
heavy: more-info dialogs (detail): the first frame of the open 5729 ms (4940 to 5970, n=3) after the tile's event, closed in 304 ms (191 to 455, n=3); their open animations missed 0 refresh(es) in all, the longest frame of an open 5970 ms; shown as bottom-sheet.
heavy: more-info dialogs that didn't open fully or weren't measured: climate: it never opened within 20 s; sensor: it never opened within 20 s.
heavy: HA still held climate.clarity_0, sensor.clarity_10 after the view's own wait in 3 of 3 run(s), so the page moved to the start view, untimed, where they came and were closed; the next view opened from wherever HA was then. What the dialogs did within their wait is this view's result.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll 43 fps (fluid), updates p95 101 ms (good), opens in 1092 ms |  | scroll 43 fps (fluid), updates p95 106 ms (good), opens in 947 ms | scroll 45 fps (fluid), updates p95 88 ms (good), opens in 963 ms |
| typical-nocam | scroll 37 fps (fluid), updates p95 106 ms (good), opens in 1249 ms | scroll 35 fps (fluid), updates p95 108 ms (good), opens in 1631 ms |  | scroll 37 fps (slow), updates p95 101 ms (good), opens in 1067 ms |
| typical | scroll 24 fps (slow), updates p95 109 ms (good), opens in 1709 ms | scroll 24 fps (slow), updates p95 119 ms (good), opens in 801 ms | scroll 23 fps (slow), updates p95 117 ms (good), opens in 1338 ms |  |
| heavy |  | scroll 4 fps (slow), updates p95 1238 ms (slow), opens in 1415 ms | scroll 3 fps (slow), updates p95 1945 ms (slow), opens in 1183 ms | scroll 4 fps (slow), updates p95 1990 ms (slow), opens in 1711 ms |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| crashhelper | 7.8 MB (7.6 to 8.8, n=3) | 9 MB |
| gpu | 269 MB (261 to 284, n=3) | 279 MB |
| main | 202 MB (199 to 203, n=3) | 204 MB |
| media | 28.0 MB (24.9 to 47.0, n=3) | 24 MB |
| tab | 434 MB (428 to 444, n=3) | 445 MB |
| utility | 15.9 MB (15.7 to 16.1, n=3) | 16 MB |
| app, all processes | 956 MB (954 to 984, n=3) | 938 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 1442 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 938 MB against 988 MB: ok
- device_available_min: 584 MB against 296 MB: ok

Not measured on their own: bluetooth-proxy (it scans only while Home Assistant listens, and Clarity's reference run has no Home Assistant listening, so on by itself it would measure an idle pane; measured by hand with HA listening (#121)); camera (the S1 has no camera, so the pane can't run here); notifications (it only waits for a notify call; Clarity's pane fixtures (tools/perf, #205) don't switch it yet); radio (its on/off is the radio mode, which Clarity leaves as it is so the panel's Zigbee or Thread network stays up); timers (it comes only with the voice assistant and has no switch of its own, so it is inside assist's share).

## Detail: animations it can handle (test page, not graded)

Largest element count before the first step that missed the target (median of runs). A + means it held at the ladder's last step.

| Family | 60 fps | 30 fps |
|---|---|---|
| css-transform | 2 (2 to 2, n=3) | 64 (64 to 64, n=3) |
| css-opacity | 0 (0 to 0, n=3) | 2 (2 to 2, n=3) |
| svg | 2 (1 to 2, n=3) | 4 (4 to 8, n=3) |
| canvas2d | 8 (0 to 8, n=3) | 256 (256 to 256, n=3) |
| ha-cards | 0 (0 to 0, n=3) | 16 (16 to 16, n=3) |

Scroll p95 33.3 ms (33.3 to 33.3, n=3). JS state burst 31 ms (31 to 34, n=3) (band needs-improvement, checksum ok). Test page LCP 152 ms (145 to 155, n=3).

## Real use on this dashboard (not graded)

Your own dashboard and panes. These numbers change with your Home Assistant, so they are not in the grade.

App process start to dashboard load 4105 ms (3977 to 4301, n=3) (relaunched-by-system). Dashboard load 8516 ms (7927 to 8825, n=3) (quiet-gap); its load event 4369 ms (4178 to 8322, n=3); force-stop to a settled dashboard 12673 ms (12431 to 13166, n=3).
Idle: app PSS 670 MB (666 to 672, n=3), device RAM in use 57.7 % (57.6 to 57.9, n=3), app CPU 17.6 % of a core (16.7 to 17.7, n=3), device busy 21.3 % (20.6 to 22.5, n=3), 0.2 frames/s (0.2 to 0.2, n=3) presented.

| Process | PSS at idle |
|---|---|
| crashhelper | 8.2 MB (8.1 to 8.2, n=3) |
| gpu | 189 MB (186 to 191, n=3) |
| main | 184 MB (178 to 189, n=3) |
| tab | 287 MB (286 to 294, n=3) |

## Memory budget (real use, not graded)

- app_pss_peak: 672 MB against 988 MB: ok
- device_available_min: 832 MB against 296 MB: ok

## Panes (real use, not graded)

| Pane | Method | PSS | CPU |
|---|---|---|---|
| radio | process | 3.3 MB | 0.2 % |
