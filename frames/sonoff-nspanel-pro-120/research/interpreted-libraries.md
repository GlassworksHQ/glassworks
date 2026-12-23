---
topic: perf
evidence: verified
---

# Interpreted libraries: why the NSPanel Pro 120 ran Vitro's open in ART's interpreter with Vitro compiled

**Status (2026-12-18): working.** Vitro's own code was compiled all along. What ran in the interpreter was every
library it calls (Kotlin, coroutines, media3, Guava), which no baseline profile listed, and four hot text methods that
Android 8.1's verifier couldn't check. The fix (#3059, #2800 fix 2) adds the libraries' hot classes to engine-vitro's
profile and moves two Android 9 calls into holders.On the panel, the interpreter's share of the heavy open
fell from 16–20% of the main thread to 2–4%, and the open's median time to usable from 12.5 s to 7.3 s, at the cost
of a 3.6 MB larger odex and a 6 s longer compile.

Device: SONOFF NSPanel Pro 120 (PX30, Android 8.1.0 userdebug, Magisk su), Glassworks 0.5.1 (versionCode 501), SONOFF's
`cube` and `mosquitto` paused by the radio supervisor. Tools: Windows platform-tools adb (its own server port),
`tools/perf/profile.sh`, the panel's own `simpleperf`, `oatdump`, `profman` and `dex2oat`.

## Question

Issue #2800's profile of the heavy open on this panel put about 45% of the main thread's samples under ART's
interpreter, and said Vitro had no lines in any `baseline-prof.txt`, with a 5.8 MB `base.odex` for about 30 MB of dex.
Why does the panel run Vitro interpreted, and what makes a compile cover it?

## How we got here

The premise didn't hold. `engines/engine-vitro/src/main/baseline-prof.txt` has listed Vitro's packages since #994
(`docs/research/art-start-path.md`), and on this panel the profile arrives and compiles:

- The reference profile after an update's compile holds 51,172 hot methods, and `oatdump` shows Vitro's profiled
  packages compiled: 24,654 of their 25,313 methods with code have AOT code. The ones without are nearly all
  `<clinit>`s (run once), and the packages the profile leaves out on purpose (More Info panels, Clarity, energy).
- `base.odex` was 26.5 MB, not 5.8 MB. The 12-16 run's app was uncompiled: #2800 notes that an update's dex2oat hit
  the 570 s watchdog once on this panel. A compile at full priority takes about 108 s here.

So the 45% was an uncompiled app. The question became what still runs interpreted once it's compiled, and a profile
answered it: with a call graph, about a fifth of the main thread's samples still had interpreter frames. simpleperf
can't name an interpreted method on Android 8.1, but it names the compiled one that calls it, and the odex's own
method table (oatdump's code offsets) names those. The callers were Vitro's compiled card code (`buildCard`,
`CardRouter.builtChildren`, `HaStateColor.of`, `DrawerShadow.<init>`, `HlsCameraStream.defaultPlayer`), `Handler`
and `Choreographer` callbacks, and JIT-compiled code.

What those call is the libraries. Grouping the odex's methods by package:

| Package | Methods | With AOT code |
|---|---|---|
| dev.glassworks | 52,127 | 80% |
| org.mozilla (GeckoView) | 6,513 | 82% |
| org.webrtc | 2,016 | 78% |
| kotlin (the standard library) | 10,664 | 0% |
| kotlinx.coroutines | 4,745 | 0% |
| androidx.collection, androidx.core | 10,593 | 0% |
| androidx.media3 | 18,591 | 0% |
| com.google.common (Guava, media3's) | 16,096 | 0% |

Every `baseline-prof.txt` lists Glassworks' own packages, and AndroidX's own profiles cover little of what the app
uses. The JIT compiles the hottest library methods eventually, but a compile from the baseline profile has none.

The other threads said the same. Six `ExoPlayer:Playback` threads (the heavy view's HLS cameras) took about 38% of the
app's CPU during the open, and a third of their samples were interpreted: media3 has no AOT code at all.

Android 8.1's own verifier found the rest. `dex2oat --compiler-filter=verify --runtime-arg -verbose:verifier` on the
APK (into `/data/local/tmp`) soft-failed four hot Vitro methods, each on an Android 9 call it can't find. dex2oat
doesn't compile a method that fails verification, so these stayed interpreted however the profile listed them:

```
EntityRowView$RowText.make(...): [0x8B] couldn't find method android.text.StaticLayout$Builder.setUseLineSpacingFromFallbacks
EntityRowView$RowText.cutLine(...): [0x87] couldn't find method android.text.StaticLayout$Builder.setUseLineSpacingFromFallbacks
MarkdownRenderer.textView(...): [0x6F] couldn't find method ...GeckoUnderlineText.setFallbackLineSpacing (Z)V
MarkdownRenderer$Companion.cssLine(...): [0x61] couldn't find method ...CssLineText.setFallbackLineSpacing (Z)V
```

That was the 0.5.1 release. On main, `RowText` already called a top-level `withFallbackSpacing()`, which moved the
soft failure there rather than removing it. The S1's `StartPathVerifyTest` checks for calls above API 29, the S1's
Android, so nothing flagged API 28 calls on an Android 8 panel.

## What we tried

1. **What the panel compiled** (2026-12-18, verified). Read-only, on the installed 0.5.1 release:
   ```
   $ dumpsys package dexopt
     arm64: …/oat/arm64/base.odex[status=kOatUpToDate, compilation_filter=speed-profile]
   $ ls -la …/oat/arm64
   base.art 2,011,136   base.odex 26,526,336   base.vdex 31,000,380
   $ profman --dump-only --profile-file=<ref primary.prof copy> --apk=… --dex-location=…
   base.apk                hot 4,956   classes 963
   base.apk!classes2.dex   hot 39,008  classes 6,902
   base.apk!classes3.dex   hot 7,208   classes 1,478
   $ oatdump --oat-file=…/base.odex --no-disassemble --class-filter=dev.glassworks | (class status, compiled methods)
   ```
   logcat still held the compile: `dex2oat took 107.622s (210.380s cpu) (threads: 4)`.

2. **The interpreter's share, compiled** (2026-12-18, verified). `profile.sh --view heavy --engine vitro
   --simpleperf --no-compile`, with a scratch copy recording at 1000 Hz (this kernel refuses 2000 after a dwarf run):
   the interpreter's own functions were 4.6% of the main thread's self time. Self time undercounts it (an interpreted
   method's callees are compiled framework code), so a second scratch copy recorded a dwarf call graph
   (`--call-graph dwarf,16384 -m 2048 -f 400`) and kept the data:
   ```
   $ simpleperf report --children --sort symbol --tids <main>
   33.04%  android.os.Looper.loop
   22.39%  art_quick_to_interpreter_bridge
   20.87%  art::interpreter::Execute(…)
   16.78%  art::interpreter::ArtInterpreterToInterpreterBridge(…)
   ```
   Only about a third of samples unwind to `Looper.loop`, so these shares are floors. Dwarf unwinding slows the open
   (16–19 s usable), so those runs' timings don't count.

3. **Who calls the interpreter** (2026-12-18, verified). `simpleperf report-sample --show-callchain` of the dwarf run,
   with each `base.odex` address mapped to its method through oatdump's code offsets (ELF `oatdata` at 0x1000):
   ```
   outermost compiled caller of interpreted code, main thread, 293 samples:
     98 JIT-compiled code      67 Handler.dispatchMessage    12 DrawerShadow.<init>
      7 RowText.layOut          7 HlsCameraStream$Companion.defaultPlayer
      5 ThemeResolver.cyclicNames   5 CardRouter.builtChildren   5 buildCard   4 HaStateColor.of …
   by thread: main 19.5% interpreted, ExoPlayer:Playback (x4) 32–33% each, JIT thread pool 12% of all the app's CPU
   ```

4. **What the JIT found hot** (2026-12-18, verified). `profman --dump-classes-and-methods` of the current profile
   (what ART's JIT recorded since the update, over these heavy opens) against the reference profile: 1,451 hot methods
   that the compile didn't have, nearly all in libraries (media3 418, Kotlin ~200, Bouncy Castle 91, Guava). Library
   classes with a hot method: 637 in Kotlin, coroutines, androidx.collection, media3 and Guava.

5. **Android 8.1's verifier** (2026-12-18, verified). On the panel, into `/data/local/tmp` (removed after):
   ```
   $ dex2oat --dex-file=<base.apk> --dex-location=<base.apk> --oat-file=/data/local/tmp/…/out.odex \
       --instruction-set=arm64 --compiler-filter=verify --runtime-arg -verbose:verifier -j2
   $ logcat -d -s dex2oat:V | grep -c 'Soft verification failures in'
   495   (29 in dev.glassworks; the four above are the ones on the open's path)
   ```
   The others in Glassworks are `ApiNN` holders (expected) or off the open's path (setup, Improv, updates, More Info).

6. **Base against fix, release-signed test builds** (2026-12-18, verified). Main at `47dfef64f1` (base) and the fix
   on top (`4b37c4f763`), both 0.5.1 (versionCode 501) from `generic-test-build.yml`, with the release's certificate,
   installed in place. `adb install -r` clears both profiles here (`cur` and `ref` at 0 bytes after it), so each build
   starts the same way. Each build had two rounds, each round: install, six heavy opens (the first one compiling the
   app as an update does, then two back to back, then three after a 90 s rest), one flat simpleperf open at 1000 Hz
   and one dwarf call-graph open. The panel ran at 49–61 °C (trip point 70 °C); the open right after a compile is the
   warmest in every round.
   ```
   usable / main thread blocked, ms (chunks)
   base, round 1: 6416/2161 (71)  13494/7027 (92)  6346/2238 (69)  13510/7947 (85)  13031/7559 (84)  6364/2070 (65)
   base, round 2: 5707/1557 (70)  12523/7393 (87)  6346/2073 (68)  12714/7412 (85)  13467/7747 (91)  12507/6937 (87)
   fix, round 1:  5098/1569 (61)   9323/4096 (76)  7155/3552 (62)   7634/3179 (72)   7091/2964 (65)   7972/3837 (72)
   fix, round 2:  6194/2445 (67)   7555/3422 (71)  8073/3180 (72)   7442/3350 (60)   4890/1199 (66)   4945/1251 (66)
   dex2oat took   base 97.7 s, 95.6 s   fix 103.6 s, 105.3 s   (speed-profile, 4 threads, full priority)
   ```

## Result

| NSPanel Pro 120, heavy on Vitro | Base: main | Fix |
|---|---|---|
| Library methods with AOT code (Kotlin, coroutines, media3, Guava) | none | the 637 hot classes (~8,400 methods) |
| Hot Vitro text methods Android 8.1 soft-fails (`RowText.make`, `cutLine`, `MarkdownRenderer.textView`, `cssLine`) | 4, uncompiled | 0; only `ApiNN` holders fail |
| Interpreter, main thread, samples with an interpreter frame (dwarf; a floor) | 15.6%, 20.4% | **3.5%, 2.2%** |
| Interpreter, all the app's threads (dwarf) | 19.6%, 23.2% | **2.8%, 2.3%** |
| Interpreter, main thread, self time (flat, 1000 Hz) | 5.8%, 6.5% | **1.0%, 1.1%** |
| Twelve opens: median usable, ms | 12,515 | **7,299** (−42%) |
| Twelve opens: median main thread blocked, ms | 6,982 | **3,180** (−54%) |
| Opens over 10 s to usable | 7 of 12 | **0 of 12** |
| Slowest open: usable / blocked, ms | 13,510 / 7,947 | 9,323 / 4,096 |
| Fastest opens: usable / blocked, ms | 5,707–6,416 / 1,557–2,238 | 4,890–5,098 / 1,199–1,569 |
| `base.odex` / `base.art` after the update's compile | 26.7 MB / 2.03 MB | 30.3 MB / 2.25 MB |
| The compile (speed-profile, full priority) | 97.7 s, 95.6 s | 103.6 s, 105.3 s |
| APK (`assets/dexopt/baseline.prof`) | 112,564,278 B (13,143 B) | 112,567,598 B (15,946 B) |

The base opens fall into the same two groups #3057 found: about 6.3 s to usable, or about 12.5–13.5 s with more
chunks. The fix's opens don't: none is slow, and most land at 7–8 s. Its fastest opens are faster than the base's
fastest, but its typical ones are slower than the base's fast group, so a median doesn't tell the whole story. What
the slow group is isn't known; with six camera players busy in an interpreted media3 during it, CPU contention on
four slow cores fits, and the fix cut that.

## How to reproduce

From Git Bash on the computer the panel is plugged into, as in
[transparent-region-walks.md](transparent-region-walks.md#how-to-reproduce): a server on a port of its own,
`ANDROID_ADB_SERVER_PORT`, `ANDROID_SERIAL` and `MSYS2_ARG_CONV_EXCL="/data;/sdcard;/system;/proc;/dev;/sys"`.

1. Record what to put back (read-only): version, `pm path` and `sha256sum`, `dumpsys package dexopt`, the profile
   files' sizes, and the app's `shared_prefs` (copied off the panel).
2. Heavy opens: `tools/perf/profile.sh --view heavy --engine vitro --frame sonoff-nspanel-pro-120 [--simpleperf]`.
   The first compiles the app as an update does; add `--no-compile` to the rest.
3. The library rules, after some opens (read-only on the panel; as root):
   ```
   profman --dump-classes-and-methods --profile-file=/data/misc/profiles/cur/0/<package>/primary.prof \
       --apk=<base.apk> --dex-location=<base.apk> > hot.txt
   oatdump --oat-file=<oat/arm64/base.odex> --no-disassemble --no-dump:vmap | grep -E '^[0-9]+: L|^  [0-9]+: ' > methods.txt
   tools/perf/libprofile.py hot.txt methods.txt --write engines/engine-vitro/src/main/baseline-prof.txt
   ```
   oatdump of the whole odex takes about 8 minutes on the PX30.
4. Put back step 1's build: `adb install -r` the release APK, the ProfileInstaller broadcast (`am broadcast -a
   androidx.profileinstaller.action.INSTALL_PROFILE -n <package>/androidx.profileinstaller.ProfileInstallReceiver`),
   `cmd package compile -m speed-profile -f`, and check step 1's values again.

## Open questions

- Libraries outside Vitro's open are still interpreted: Bouncy Castle (Sendspin), TensorFlow Lite's Java side (the
  wake word), LiveKit's WebRTC (no WebRTC peer in the fake Home Assistant, so not measured), and androidx.lifecycle.
  The same tool can write their modules' rules from a profile that covers them.
- An update's compile on this panel grows with the profile (about 108 s at full priority before this change; see the
  table). The 570 s watchdog that left the 12-16 app uncompiled ran under the update service's nice 19 with the
  dashboard open; how close a field update comes to it is still unmeasured.
- The Shelly Wall Display XL (same chip, Android 11) wasn't measured here.
- What makes an open slow or fast on this panel (#3057's question) is still unknown; the fix removed the slow group in
  these 12 opens, which a longer run should confirm.
- Main's `SurfaceRecovery.registerCommit` and `unregisterCommit` (Vitro) soft-fail on Android 8.1 too, on an Android 10
  call; they aren't on this open's profile path, but they'd want an `Api29` holder.
