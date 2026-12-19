---
topic: perf
evidence: verified
---

# Transparent-region walks: which SurfaceView made every layout walk the whole view tree on the NSPanel Pro 120

**Status (2026-12-18): partly working.** The SurfaceView behind the walks is the video overlay's own, hidden and never
used. The fix (#2800, fix 1) makes it only when something plays. The "before" profile below was taken on the panel;
the "after" profile still needs a release-signed test build of the fix.

Device: SONOFF NSPanel Pro 120 (PX30, Android 8.1.0 userdebug, Magisk su), Glassworks 0.5.1 (versionCode 501, the
published release APK), compiled speed-profile, SONOFF's `cube` and `mosquitto` paused by the radio supervisor.
Tools: Windows platform-tools adb (its own server port), `tools/perf/profile.sh`, the panel's `/system/xbin/simpleperf`.

## Question

Issue #2800's profile put about a quarter of the main thread's samples in `ViewGroup.gatherTransparentRegion` while
the heavy reference dashboard opens. That walk only runs once a SurfaceView has asked for transparent regions. Which
SurfaceView is it, and can it go?

## How we got here

The suspects from the code were GeckoView's warm Home Assistant page kept under Vitro for the hand-off, GeckoView
islands, and the camera cards' WebRTC players. Vitro's WebRTC players are TextureViews on every Android version
(`VitroWebRtc.kt`), and the heavy view has no islands, so the view tree had to say. It showed one SurfaceView, GONE
and 0×0, inside `dev.glassworks.video.VideoOverlay`, and no SurfaceView layer in SurfaceFlinger.

Android 8.1's source explains why a hidden SurfaceView is enough:
- `SurfaceView.onAttachedToWindow` calls `mParent.requestTransparentRegion(this)` whatever its visibility
  (`core/java/android/view/SurfaceView.java`, android-8.1.0_r1, line 234).
- `ViewGroup.requestTransparentRegion` sets `PFLAG_REQUEST_TRANSPARENT_REGIONS` on every ancestor up to the
  DecorView (`ViewGroup.java` line 6918). Nothing in the framework ever clears it.
- With the flag on the DecorView, `ViewRootImpl.performTraversals` calls `host.gatherTransparentRegion` after every
  layout (`ViewRootImpl.java` line 2217). That walks every visible view and calls `getLocationInWindow` on each one
  that draws (`View.java` line 22486), which itself walks up to the root.

The overlay added its SurfaceView in its constructor, so every Glassworks window carried the flag from start, with
nothing playing. Vitro builds the heavy view in chunks (62–72 here), each followed by a layout, so the walk repeats
over a growing tree.

The walk also bought nothing: `MainActivity` gives the DecorView an opaque color background once the first frame is
drawn. The DecorView therefore takes its own bounds out of the region first, so the region was always empty. The
window's format is RGBA_8888 by the app's own `setFormat`, with or without the flag.

## What we tried

1. **Which SurfaceView, with heavy open** (2026-12-18, verified). Read-only dumps 14 s into a profile.sh open:
   ```
   $ adb shell dumpsys activity top
   VitroView{… V.E...... ........ 0,0-750,1334}
   …
   dev.glassworks.video.VideoOverlay{… G.E...... ......I. 0,0-0,0}
     android.view.SurfaceView{… G.E...... ......I. 0,0-0,0}
   $ adb shell dumpsys SurfaceFlinger --list
   com.android.systemui.ImageWallpaper#0
   animation background stackId=0#0
   dev.glassworks.nspanel_pro_120/dev.glassworks.nspanel120.Launcher#0
   StatusBar#0
   $ adb shell dumpsys window windows
   mAttrs=WM.LayoutParams{(0,0)(fillxfill) … fmt=1 …}
   ```
   The only SurfaceView in the window is the video overlay's. No GeckoView is in the tree, and the camera cards
   use a TextureView.

2. **The "before" timings: profile.sh, three opens** (2026-12-18, verified).
   ```
   $ tools/perf/profile.sh --view heavy --engine vitro --simpleperf --frame sonoff-nspanel-pro-120 --out …
   Open: drawn 438 ms, usable 5743 ms, blocking 1625 ms (71 long frames)
   Open: drawn 459 ms, usable 7385 ms, blocking 3287 ms (71 long frames)
   Open: drawn 381 ms, usable 7408 ms, blocking 3102 ms (70 long frames)
   ```
   The first run compiled the app speed-profile again (`compile --if-needed`): Android 8.1's dexopt dump is in a
   form Clarity doesn't read, so it couldn't tell the app was compiled already. The later runs used `--no-compile`.

3. **The walk's share: a call-graph profile** (2026-12-18, verified). profile.sh records a flat profile; a scratch
   copy recorded with a call graph.
   - `simpleperf record -g -f 1000` kept 256 samples in 15 s: a dead end.
   - `--call-graph dwarf,16384 -m 2048 -f 400` kept 17,917, 1,997 of them on the main thread (2 failed callchains).
     Dwarf unwinding slows the open itself (usable 14.9 s), so this run's timings don't count.
   ```
   $ simpleperf report -i … --children --sort symbol --tids <main> -n
   10.51%  0.18%  android.view.ViewRootImpl.performTraversals
    5.44%  0.05%  com.android.internal.policy.DecorView.gatherTransparentRegion
    5.39%  0.74%  android.view.ViewGroup.gatherTransparentRegion
    2.49%  0.05%  android.view.View.getLocationInWindow
    2.44%  1.06%  android.view.View.transformFromViewToWindowSpace
    1.21%  0.78%  android.view.ViewGroup.dispatchCollectViewAttributes
   ```
   The walk is 52% of `performTraversals` (5.44 of 10.51). Only 24.8% of main-thread samples unwind to
   `Looper.loop`, so the shares of the whole thread read low; the share within `performTraversals` is the one to
   compare.

4. **Dead ends on the host side** (2026-12-18, verified).
   - Git Bash rewrites device paths (`/data/app/…`) in adb arguments. `MSYS2_ARG_CONV_EXCL="/data;/sdcard;/system;/proc;/dev"`
     keeps them, and still lets Windows Python get the script paths.
   - After the dwarf run, the kernel lowered `perf_event_max_sample_rate` below 2000. profile.sh's `-f 2000` record
     then fails ("Sample frequency 2000 is out of range [1, 1800]") until the panel restarts.

## Result

| On the NSPanel Pro 120, heavy on Vitro | Before (0.5.1) | After (fix 1) |
|---|---|---|
| Main thread blocked after the first draw | 1625 / 3287 / 3102 ms (median 3102) | to measure |
| Usable | 5743 / 7385 / 7408 ms (median 7385) | to measure |
| `gatherTransparentRegion`, share of `performTraversals` | 52% | to measure |

The SurfaceView is the video overlay's (step 1); the framework source above says why a hidden one is enough.

## How to reproduce

From Git Bash on the computer the panel is plugged into, with a server on a port of its own:
1. `adb -P <port> start-server`, `ANDROID_ADB_SERVER_PORT=<port>`, `ANDROID_SERIAL` from `adb devices` (never print it).
2. Record what to put back (read-only): `dumpsys package dev.glassworks.nspanel_pro_120` (version), `pm path` and
   `sha256sum` (APK), `dumpsys package dexopt` (compile filter), and as root, the `cube` and `mosquitto` runit
   `supervise/stat` and the radio supervisor's `/dev/glassworks/radio/*.paused`.
3. `tools/perf/profile.sh --view heavy --engine vitro --simpleperf --frame sonoff-nspanel-pro-120 --out <dir>`.
   It holds the app for the test, points it at its fake Home Assistant, and puts both back on exit. It may compile
   the app speed-profile, as an update does.
4. During a long open (`--capture-s 40`), the dumps in step 1 of "What we tried". All read-only.
5. Check step 2's values again, then `adb -P <port> kill-server`.

## Open questions

- The after numbers: they need a release-signed NSPanel test build of the fix, installed in place over 0.5.1 and
  profiled the same way. For a fair A/B, main without the fix needs the same treatment.
- After something plays, the flag stays on the window until the activity is recreated. A GeckoView island or the
  hand-off's warm page brings the walk back too, because GeckoView draws into a SurfaceView. Overriding
  `gatherTransparentRegion` in Vitro's root view would keep its subtree out of the walk then.
