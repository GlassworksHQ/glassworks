# Clarity report: lululemon-mirror

unknown mirror, Android 6.0.1 (API 23), arm64-v8a, 4 cores, 930 MB RAM, app 1.0.0-33a683a, measured on Vitro (Settings → Home Assistant & dashboard).

Compile state: Android didn't say (no dexopt state Clarity reads; Android 6 compiles an app in full when it installs).

**lululemon-mirror: Clarity B, a good wall panel for typical dashboards, with a camera. Held back by large dashboards: a camera takes 2.1 s to show its first frame and shows 93% of its frames; the main thread is blocked for 3.0 s after the view is drawn. Provisional: typical: the live changes' send times rest on a clock tie looser than ±20 ms in some run.**

Typical with a camera dashboards feel good: taps, live updates, opening a view, more-info dialogs and the cameras are quick. Bigger dashboards slow down: heavy blocks for 3.0 s after it is drawn. The app's memory peaks at 230 of 465 MB.

Scrolling: not applicable, this frame has no touch.

The grade comes only from the reference dashboards this test ships (light, typical without and with a camera, heavy), so it doesn't depend on your Home Assistant. Background load (panes, the radio, heat) still reaches it.

Each page's tasks (median of runs; scroll and live-update levels are the median of each run's level). A page is good when scrolling averages at least 50 fps (p95 at most 50 ms), 95% of live changes show within 150 ms (a sensor's number within 300 ms), taps within 200 ms, the view is drawn within 4 s and its main thread blocks for at most 600 ms after that, and HA's more-info dialogs (a light's, a thermostat's and a sensor's with its history graph) settle within 1 s (the slowest of them, from the tile's event); fluid at 30 fps (scroll p95 at most 67 ms), changes within 250 ms (numbers 400 ms) and dialogs within 2 s; premium when scrolling, the live changes and the dialogs' open animation also hold 60 fps (A+ on heavy). Live-update pacing is detail, not graded.

| Page | Level | Tap (INP) | Scroll | Live updates | Open the view (drawn) | Blocking after it | Cameras | More-info dialog | Holds it back |
|---|---|---|---|---|---|---|---|---|---|
| light (20 cards) | good | 48 ms (48 to 56, n=3), good | n/a (no touch) | 120 ms (91 to 122, n=3) to show (p95), premium; pacing p95 16.7 ms (16.7 to 16.7, n=3) | 631 ms (491 to 634, n=3), good | 16.7 ms (0.0 to 33.3, n=3), good (usable at 631 ms (491 to 634, n=3)) | none | settled in 447 ms (422 to 488, n=3), good | dialog |
| typical-nocam (50 cards) | good | 48 ms (48 to 48, n=3), good | n/a (no touch) | 126 ms (104 to 128, n=3) to show (p95), good; pacing p95 66.7 ms (33.3 to 66.7, n=3) | 507 ms (472 to 520, n=3), good | 200 ms (167 to 233, n=3), needs-improvement (usable at 1231 ms (1218 to 1310, n=3)) | none | settled in 419 ms (417 to 500, n=3), good | updates, dialog |
| typical (50 cards) | good | 64 ms (56 to 88, n=3), good | n/a (no touch) | 128 ms (124 to 158, n=3) to show (p95), good; pacing p95 83.3 ms (33.3 to 83.3, n=3) | 502 ms (475 to 531, n=3), good | 350 ms (267 to 367, n=3), needs-improvement (usable at 1635 ms (1550 to 1642, n=3)) | first frame 1405 ms (1175 to 1480, n=3), 99.6 % (99.3 to 99.8, n=3) shown, stalls 0 ms (0 to 0, n=3), good | settled in 481 ms (454 to 491, n=3), good | updates, dialog |
| heavy (120 cards) | neither | 120 ms (88 to 152, n=3), good | n/a (no touch) | 106 ms (104 to 186, n=3) to show (p95), good; pacing p95 33.3 ms (33.3 to 50.0, n=3) | 802 ms (750 to 810, n=3), good | 3034 ms (2901 to 3050, n=3), poor (usable at 8095 ms (7301 to 8248, n=3)) | first frame 2059 ms (1998 to 2099, n=3), 93.3 % (92.7 to 93.6, n=3) shown, stalls 0 ms (0 to 227, n=3), fluid | settled in 512 ms (494 to 569, n=3), good | blocking |

Restart, app process to a usable reference dashboard: 4511 ms (4226 to 4836, n=3) (needs-improvement; relaunched-by-system; first page vitro). Engine ready 1677 ms (1519 to 1754, n=3), not graded. Android's TTID 2755 ms (2718 to 2924, n=3): the first frame of the kiosk's loading screen; not graded.
Viewport (CSS px, device pixel ratio): ((720, 1280), 1.5); zoom check: ok.
CPU clock while each view was open (detail, every core, every 5 s): light 1210 MHz (1210 to 1210); typical-nocam 1210 MHz (1210 to 1210); typical 1210 MHz (1210 to 1210); heavy 1210 MHz (1210 to 1210); the CPU's top clock is 1210 MHz.
**Home Assistant over the LAN:** the fake Home Assistant reached the panel over this computer's network, not through adb reverse (with --ha-transport lan: set with --ha-transport lan). Its pages and live updates crossed that network, as a real Home Assistant's do; the network check below counts them.
Camera video over the LAN (TCP, through the test's relay): UDP from the panel didn't arrive (or it has no toybox nc to send it), and adb reverse isn't used: the relay over TCP on the LAN, as the fake Home Assistant's pages go.
typical cameras on Vitro: over WebRTC, 1 of 1 camera in each of 3 runs.
heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in each of 3 runs.
The test computer's network (wired): to its gateway p95 2.6 ms, max 8.9 ms; to the panel p95 59.8 ms, max 124.7 ms. It carried the live updates and the camera video.
typical cameras, run 1 (detail): decoders 1 (OMX.qcom.video.decoder.avc), 0 flushes, 0 drains.
typical cameras, run 2 (detail): decoders 1 (OMX.qcom.video.decoder.avc), 0 flushes, 0 drains.
typical cameras, run 3 (detail): decoders 1 (OMX.qcom.video.decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 1 (detail): decoders 4 (OMX.qcom.video.decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 2 (detail): decoders 4 (OMX.qcom.video.decoder.avc), 0 flushes, 0 drains.
heavy cameras, run 3 (detail): decoders 4 (OMX.qcom.video.decoder.avc), 0 flushes, 0 drains.
typical cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 3081 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 2970 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 2901 ms, 100 % shown, stalls 0 ms, fluid.
heavy cameras over HLS, the fallback (detail, not graded; fluid by the camera bars): run 1: first frame 3335 ms, 100 % shown, stalls 0 ms, fluid; run 2: first frame 3158 ms, 100 % shown, stalls 0 ms, fluid; run 3: first frame 3313 ms, 100 % shown, stalls 0 ms, fluid.
light: more-info dialogs (detail): the first frame of the open 147 ms (106 to 154, n=3) after the tile's event, closed in 264 ms (262 to 278, n=3); their open animations missed 100 refresh(es) in all, the longest frame of an open 154 ms; shown as bottom-sheet.
typical-nocam: more-info dialogs (detail): the first frame of the open 106 ms (102 to 150, n=3) after the tile's event, closed in 280 ms (259 to 347, n=3); their open animations missed 104 refresh(es) in all, the longest frame of an open 150 ms; shown as bottom-sheet.
typical: more-info dialogs (detail): the first frame of the open 137 ms (121 to 148, n=3) after the tile's event, closed in 277 ms (260 to 281, n=3); their open animations missed 117 refresh(es) in all, the longest frame of an open 148 ms; shown as bottom-sheet.
heavy: more-info dialogs (detail): the first frame of the open 154 ms (152 to 178, n=3) after the tile's event, closed in 314 ms (289 to 330, n=3); their open animations missed 123 refresh(es) in all, the longest frame of an open 178 ms; shown as bottom-sheet.

Order of the pages (it turns each run): light, typical-nocam, typical, heavy; typical-nocam, typical, heavy, light; typical, heavy, light, typical-nocam.

| Page | 1st | 2nd | 3rd | 4th |
|---|---|---|---|---|
| light | scroll n/a, updates p95 91 ms (premium), opens in 491 ms |  | scroll n/a, updates p95 120 ms (premium), opens in 631 ms | scroll n/a, updates p95 122 ms (premium), opens in 634 ms |
| typical-nocam | scroll n/a, updates p95 104 ms (good), opens in 520 ms | scroll n/a, updates p95 128 ms (good), opens in 472 ms |  | scroll n/a, updates p95 126 ms (good), opens in 507 ms |
| typical | scroll n/a, updates p95 124 ms (good), opens in 531 ms | scroll n/a, updates p95 158 ms (fluid), opens in 502 ms | scroll n/a, updates p95 128 ms (good), opens in 475 ms |  |
| heavy |  | scroll n/a, updates p95 106 ms (good), opens in 750 ms | scroll n/a, updates p95 186 ms (fluid), opens in 810 ms | scroll n/a, updates p95 104 ms (good), opens in 802 ms |

## Detail: where each view's open went (not graded)

From the kiosk's own frames while each view opened, until its main thread was free (median of runs). With the web engine, Home Assistant's own work runs in GeckoView's content process and isn't in it. The main thread's work between frames, which Android's frame metrics don't see, is profile.sh's: a graded run doesn't record it.

| Page | Window | Frames (over 50 ms) | Where the frames' time went | Vitro build |
|---|---|---|---|---|
| light |  |  |  | first pass 197 ms, 0 chunks: make 0 ms, place 0 ms; measure 40 ms, layout 11 ms; tile 86 ms, entities 42 ms, glance 18 ms |
| typical-nocam |  |  |  | first pass 144 ms, 15 chunks: make 315 ms, place 29 ms; measure 182 ms, layout 80 ms; tile 152 ms, entities 144 ms, glance 58 ms |
| typical |  |  |  | first pass 144 ms, 18 chunks: make 398 ms, place 33 ms; measure 168 ms, layout 83 ms; tile 178 ms, entities 167 ms, glance 62 ms |
| heavy |  |  |  | first pass 269 ms, 75 chunks: make 1781 ms, place 195 ms; measure 707 ms, layout 425 ms; entities 878 ms, tile 555 ms, glance 171 ms |

## RAM on the reference dashboards (not graded)

PSS per process, from `dumpsys meminfo`: at idle on the typical reference dashboard after each graded run, and between the graded pages. The peak is the largest of the between-page samples only (the idle samples aren't in it, so the idle median can be above it). They are taken between tasks, not inside them (a dumpsys would disturb what a task measures), so a short peak inside a task can be missed. The VmHWM line below is each process's peak RSS since it started, so it includes such a peak, but RSS counts shared pages in full: it bounds the PSS peak from above and doesn't measure it. It covers only the processes still running, with a readable VmHWM, when it is read: one that exited earlier isn't in it.

| Process | Idle (median of runs) | Peak, sampled between the graded pages |
|---|---|---|
| main | 236 MB (236 to 241, n=3) | 230 MB |
| app, all processes | 236 MB (236 to 241, n=3) | 230 MB |

Peak RSS of the app's processes since they started (VmHWM, summed): 203 MB, from 12 sample(s) between pages.

Budgets (frames/<id>/budgets.json):
- app_pss_peak (sampled between pages): 230 MB against 465 MB: ok
- device_available_min: n/a against 139 MB: n/a
