---
topic: perf
evidence: verified
---

# ART and the start path: why the S1 interpreted and re-verified the app at every cold start

**Status (2026-11-30): the app side verified on the S1 (run 26); the compile after an update verified on the S1 through
the update service (run 2), a newer update during its wait included. Still untested on the panel: the off switch
through the service, and a voice reply during a compile.** The app's classes now verify when Android installs it (136 classes verified again at
every start before, 0 on the start path now), and the release APK ships a baseline profile of the start path that
ProfileInstaller hands to Android. On the S1, a compiled start path brings the heavy dashboard's first full frame to
1.76–1.80 s, but nothing compiles it in the field, so the root update service now compiles it after every update
([The compile after an update](#the-compile-after-an-update)). **Since 2026-12-04 the service writes the profile it
compiles from with profman on Android 10 and 11, as Clarity does, with ProfileInstaller as the fallback. The compile
through the update service was verified on a real panel by the maintainer (reported 2026-12-07)
([profman before the compile](#profman-before-the-compile-2026-12-04)).**

## Question

A cold start of the S1 test build of exp/vitro (6e7f5b74e, Vitro on) took about 3.3 s from force-stop to the first full
dashboard frame, measured on 2026-11-28 with simpleperf and atrace over three starts. Almost all of it was serial
main-thread work:

- None of the main thread's samples were in ahead-of-time compiled app code. 16 % were in ART's interpreter, 12 % in
  class lookup, linking, verification and string interning. The JIT threads used 22 % of the app's CPU (2.2 s of CPU in
  the first 4 s). `dumpsys package` said `speed-profile`.
- ART verified 102 classes on every start: 274–297 ms of main thread, 200 ms of it inside `activityStart`. The largest
  were `MainActivity` (63–66 ms), `AppManage`, `VitroEngine$VitroPage` and `S1Panes`.
- `activityStart` took 646–730 ms (CPU-bound), `KioskService.onCreate` 465–523 ms, and each first frame 812–904 ms.

Why was nothing compiled, why did those classes verify at run time, and can the app fix both without root?

## How we got here

Two different things showed up in the trace, and they have different causes.

**Nothing compiled.** `speed-profile` only compiles what a profile lists. The status line doesn't say whether there was
a profile, and a profile-guided filter with an empty profile compiles nothing. So the first questions were whether the
APK ships a profile, and whether anything on the S1 ever compiles one. The release build has no R8 (`isMinifyEnabled =
false`) and the app had no `baseline-prof.txt`. ProfileInstaller was already in the APK, though, pulled in by
androidx.lifecycle (GeckoView's dependency), with a 381-byte profile from AndroidX's own libraries. So the machinery
was there with nothing of ours in it.

**Verification at run time on every start** usually means the class *soft-failed* verification when it was installed:
the verifier met something it couldn't resolve against Android 10's framework, gave up on that class without rejecting
it, and left it for the runtime. The textbook cause is a newer API behind an SDK check, inlined into a big class. The
code has those (`MainActivity.hideSystemUi` calls Android 11's `WindowInsetsController` behind
`Platform.hasWindowInsetsController`), but one guarded call in `MainActivity` doesn't explain `S1Panes`, `AppManage`
or `VitroPage`, which call nothing new.

Rather than read bytecode, we asked Android 10's own verifier. The emulator's `dex2oat` takes a pushed APK, and
`-verbose:verifier` logs every soft failure with its reason, while `oatdump` prints each class's status in the result.
That gave the whole list, with reasons, in three seconds. It turned out to be mostly something else:

1. **Kotlin's interface-default bridges.** Kotlin 2.x's default `-jvm-default=enable` gives every interface with a
   default body a static `access$<name>$jd` method that invoke-supers the interface itself, for code compiled against
   the old `DefaultImpls`. Android 10's verifier soft-fails each one: `Cannot invoke-super on self as interface`.
   That puts the interface (`Frame`, `Glassworks`, `AppParts`, `Pane`, `PaneDefinition`, `Engine`, `Page`, `PageHost`,
   `OverlayHost`, `HaDashboardClient.Listener`, …) at `RetryVerificationAtRuntime`. ART also marks a class for run-time
   verification when its superclass or one of its default-method interfaces is marked, so it spreads: `MainActivity`
   implements `PageHost` and `OverlayHost` through its helpers, `VitroPage` implements `Page`, `S1Panes` implements
   `AppParts`, `AqaraS1Plus` implements `Frame`, and so on.
2. **Newer APIs inside big classes**, as expected, in seven places. The worst is `PlatformApi`: every class asks
   `Platform` something at start, and four of its methods called Android 11, 13 and 14 APIs directly.

Both fixes are mechanical. The app's modules can drop the bridges (`NO_COMPATIBILITY`), since nothing outside this repo
compiles against them. The libraries published to Maven never had any: they build at `languageVersion` 2.1, which means
Kotlin 2.1's `DISABLE` mode, with default bodies only in `DefaultImpls` and no `$jd`. Apps built against those
`DefaultImpls` call them, so the libraries now set `DISABLE` explicitly, and stay there whatever `languageVersion`
becomes (`@JvmDefaultWithoutCompatibility` would break those apps too). Each newer call moves into a small nested `object ApiNN` that only its query's branch reaches, so the class that fails
verification is a holder that never loads on Android 10.

For compiling, the open question was what actually happens on the S1. Updates install through the root update service
(`pm install -r -S <size>` from stdin, `frame-agent/glassworks_update.sh`, at `frames/aqara-s1-plus/tools/root/` before the frame-agent move), and test builds through
`adb install -r`. Neither passes a profile. Android 10's install-time `speed-profile` then compiles nothing, and the
profile ProfileInstaller writes at first start is only compiled by the background optimizer, a job that waits for an
idle, charging device. A wall panel whose screen is always on may rarely or never count as idle. The emulator answers
the mechanism; the S1 has to answer whether its background job runs.

## What we tried

1. **Which classes Android 10 leaves to run time** (2026-11-28, verified). The release APK of exp/vitro 117d1026c,
   signed with the debug key, on the API 29 emulator:
   ```
   $ adb push base.apk /data/local/tmp/base.apk
   $ adb shell dex2oat --dex-file=/data/local/tmp/base.apk --dex-location=/data/app/sh.edm.s1kiosk-1/base.apk \
       --oat-file=/data/local/tmp/out.odex --instruction-set=arm64 --compiler-filter=verify \
       --runtime-arg -verbose:verifier
   $ adb logcat -d -s dex2oat | grep -c "Soft verification failures in"
   599
   $ adb shell oatdump --oat-file=/data/local/tmp/out.odex --no-disassemble --class-filter=dev.glassworks \
       | grep -E '^[0-9]+: L' | awk '{print $NF, $(NF-1)}' | sort | uniq -c
   6356 (OatClassNoneCompiled) (Verified)
    136 (OatClassNoneCompiled) (RetryVerificationAtRuntime)
   ```
   The 136 include `MainActivity`, `GlassworksRuntime`, `KioskPrefs`, `AppManage`, `VitroEngine`,
   `VitroEngine$VitroPage`, `S1Panes`, `AqaraS1Plus`, `Platform`, `PlatformApi` and every pane's definition and pane.
   The reasons, from the same log:
   ```
   dev.glassworks.frame.Frame.access$getAgent$jd(...): [0x0] Cannot invoke-super on self as interface
   void dev.glassworks.MainActivity.hideSystemUi(): [0xD] couldn't find method android.view.Window.setDecorFitsSystemWindows (Z)V
   android.os.Bundle dev.glassworks.platform.PlatformApi.backgroundStartOptions(): [0xB] couldn't find method android.app.ActivityOptions.setPendingIntentCreatorBackgroundActivityStartMode (I)...
   java.lang.Integer dev.glassworks.platform.PlatformApi.lastExitReason(...): [0x3C] (possibly) illegal class access: ... -> 'Unresolved Reference: android.app.ApplicationExitInfo'
   ```
   The other direct calls: `PlatformApi.intentExtra` and `processExit`, `AdjustableAccess.onInitialize`
   (`setStateDescription`), `WifiLocalOnlyAp.network` (`SoftApConfiguration`), `UpdateManager.sessionParams`
   (`setRequireUserAction`) and `ImprovBleServer.pump` (Android 13's `notifyCharacteristicChanged`). Every other soft
   failure in our code was a `$jd` bridge. 102 of the 136 being loaded in a start matches the S1's trace.

2. **No compatibility bridges in the app's modules** (2026-11-28, verified). `build-logic/glassworks.android` sets
   `jvmDefault = NO_COMPATIBILITY` on every Kotlin compile of a module that doesn't apply the Maven publishing plugin.
   The seven direct calls moved into nested `ApiNN` objects in the same files, so `api23-baseline.txt`'s keys don't
   change. Rebuilt and verified again the same way (with `tools/perf/runtime-verify.sh`, below):
   ```
   runtime-verify: API 29, 6464 of the app's classes, 8 left to run-time verification
     dev/glassworks/MainActivity$Api30
     dev/glassworks/platform/PlatformApi$Api34
     dev/glassworks/engine/vitro/ui/AdjustableAccess$Api30
     dev/glassworks/improv/ImprovBleServer$Api33
     dev/glassworks/platform/PlatformApi$Api30
     dev/glassworks/platform/PlatformApi$Api33
     dev/glassworks/platform/WifiLocalOnlyAp$Api30
     dev/glassworks/update/UpdateManager$Companion$Api31
   ```
   The eight left are the holders, each reached only on the Android that has its API. Dropping `DefaultImpls` also
   removed 34 classes from the dex.

3. **What installd's own compile does** (2026-11-28, verified). On an install, the emulator gave the state the S1
   showed:
   ```
   $ adb install -r app.apk
   $ adb shell dumpsys package dexopt | grep -A2 '\[sh.edm.s1kiosk\]'
         arm64: [status=speed-profile] [reason=install]
   $ adb shell ls -la /data/misc/profiles/cur/0/sh.edm.s1kiosk/
   -rw------- 1 u0_a144 u0_a144    0 ... primary.prof
   (oat/arm64: base.odex 510,616 bytes, base.art 86,016 bytes: verified, nothing compiled)
   ```
   installd's dex2oat line (`--compiler-filter=speed-profile --profile-file-fd=… --class-loader-context=PCL[]`, with
   `-Xbootclasspath` the public framework) makes hidden methods unresolvable that a plain `dex2oat` on the device
   resolves. `WifiProvisioner`'s Android 11 `setSecurityParams` is hidden on Android 10, so its holder
   `WifiProvisioner$Api30` is marked for run time there and nowhere else. That's why `StartPathVerifyTest` checks calls
   against the SDK's API levels rather than what a device happens to resolve.

4. **The baseline profile, merged** (2026-11-28, verified). Each module's `src/main/baseline-prof.txt` (below) ends up
   in `build/intermediates/merged_art_profile/release/…/baseline-prof.txt`, and the APK's
   `assets/dexopt/baseline.prof` grows from 381 to 8,684 bytes (the format stores method indices as compressed deltas).
   `profman` reads it against the APK:
   ```
   $ adb shell profman --dump-only --profile-file=baseline.prof --apk=base.apk --dex-location=base.apk
   classes.dex  hot methods 5585   classes 1100
   classes2.dex hot methods 25569  classes 4508
   classes3.dex hot methods 7003   classes 1437
   ```

5. **ProfileInstaller, then a compile** (2026-11-28, verified). The broadcast Macrobenchmark uses stands in for the
   first start (the startup initializer does the same 1–2 s after the first frame; read from ProfileInstaller 1.4.0):
   ```
   $ adb shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE \
       -n sh.edm.s1kiosk/androidx.profileinstaller.ProfileInstallReceiver
   D ProfileInstaller: Installing profile for sh.edm.s1kiosk
   D ProfileInstaller: RESULT_INSTALL_SUCCESS
   (cur/0/sh.edm.s1kiosk/primary.prof: 8,696 bytes)
   $ adb shell cmd package compile -m speed-profile sh.edm.s1kiosk
   I dex2oat : dex2oat took 2.722s (5.611s cpu) (threads: 4)
   (oat/arm64: base.odex 18,093,816 bytes, base.art 2,134,016 bytes)
   ```
   After it, `oatdump` shows the start path compiled and initialized in the app image: `S1Panes` and
   `VitroEngine$VitroPage` `(Initialized) (OatClassAllCompiled)`, `MainActivity`, `KioskService`, `AppManage`,
   `Platform`, `HaDashboardClient` and `EntitiesCardView` `(SuperclassValidated) (OatClassSomeCompiled)`. The packages
   left out (settings, Clarity's harness, ONVIF) are `OatClassNoneCompiled`. That's 2.7 s with four fast cores; the
   A133 will take far longer, which matters only for the background job or an install's wait.

6. **A `.dm` beside the APK** (2026-11-28, verified). A dex metadata file is a zip holding the profile as
   `primary.prof`; AGP's `baseline.prof` (version `010`, what Android 9 to 11 read) works as is, since installd's
   profman rekeys it to the installed APK by checksum. `tools/perf/apk-dm.sh` writes one from an APK:
   ```
   $ tools/perf/apk-dm.sh app.apk
   apk-dm: wrote app.dm (8684 byte profile)
   $ adb install-multiple app.apk app.dm
   $ adb shell dumpsys package dexopt | grep -A2 '\[sh.edm.s1kiosk\]'
         arm64: [status=speed-profile] [reason=install-dm]
   (oat/arm64: base.odex 18,093,816 bytes, base.art 2,134,016 bytes, at install)
   ```
   That compiles the start path during the install, with no first start and no background job.

## Result

| | Before | After (API 29 emulator) |
|---|---|---|
| Glassworks classes left to run-time verification | 136 (102 loaded in an S1 start) | 8 `ApiNN` holders, none on Android 10's path |
| Start path in the baseline profile | none (381-byte AndroidX profile) | 38,157 methods, 7,045 classes |
| Compiled after `adb install -r` / `pm install` | nothing | nothing (the same: no profile at install) |
| After the first start (ProfileInstaller) | AndroidX's few methods queued | the start path queued for the next background optimization |
| With a `.dm` at install | – | the start path compiled at install (`install-dm`) |

How a panel gets the compiled code:

| Install path | Profile at install | Compiled when | In this change |
|---|---|---|---|
| S1 in-app update (root `pm install`) | no | about a minute after the update, by the update service ([below](#the-compile-after-an-update)); without the new frame bundle, the background optimizer once ProfileInstaller wrote the profile | yes |
| Kiln and the S1's `install.sh` (a new install, any frame on Android 7 or later) | no | about 20 s after the app starts, by a job the installer leaves running on the device ([below](#the-compile-after-a-new-install-2026-12-22)) | – |
| `adb install -r` (test builds) | no | not by the root side (the update service compiles only what it installed itself); the background optimizer, once ProfileInstaller has written the profile at the first start | the baseline profile; no root compile |
| `adb install-multiple -r app.apk app.dm` | yes | at install | `tools/perf/apk-dm.sh` |
| Root: `cmd package compile -m speed-profile -f sh.edm.s1kiosk` after an update | – | about a minute after the update | the update service, from the frame bundle ([below](#the-compile-after-an-update)) |
| Root update service with a `.dm` (`pm install-create`/`install-write`/`install-commit`) | yes | at install | not done: [why](#why-not-a-dm) |
| PackageInstaller fallback (generic Android, an S1 without the update service) | possible on Android 9–11 | at install | not done: changes the update path |

What keeps it that way:

- `StartPathVerifyTest` (the S1 app's unit tests) reads every compiled class the APK ships and the SDK's
  `api-versions.xml`. It fails on a call, field or type above API 29 outside an `ApiNN` holder, and on any `$jd` bridge.
  It follows a call named on an app or library class (`stateDescription = …` inside a View subclass) up to the platform
  class that declares it, and counts a newer type wherever it appears: an argument or result, a field, a supertype, a
  lambda's interface.
- `tools/perf/runtime-verify.sh` asks a real Android 10 the same question on a built APK.
- The baseline profile is per module, by package: each `baseline-prof.txt` lists the packages of that module that run
  at every start, and leaves out those that only run when someone opens them (settings, setup screens, Improv
  provisioning, the ONVIF server, the radio's views, Clarity's harness, GeckoView's media). A new package on the start
  path needs a line there; one that isn't listed is still JIT-compiled and picked up by the background optimizer's own
  profile, as before.

**What we expect on the S1** (untested): the 274–297 ms of run-time verification should go, 200 ms of it from
`activityStart`, as soon as the build is installed. Once the start path is compiled, the interpreter's 16 % and most of
the JIT threads' 2.2 s of CPU should go too, and the app image should cut class lookup and linking (12 %). Our guess is
a further 0.5–1 s off the 3.3 s, but the S1's main thread also waits on Gecko and on HA, so only the run says how much.

## How to reproduce

1. Build the release APK: `./gradlew --max-workers=2 :kiosk:assembleRelease` (writes build outputs only).
2. Start an API 29 `google_apis` emulator and run `tools/perf/runtime-verify.sh <apk> <serial>`. It pushes a copy to
   `/data/local/tmp` and deletes it after, installs nothing, refuses a real device, and uses its own adb server with
   USB and mDNS off.
3. For the compile: `adb install -r` the signed APK on the emulator, send the ProfileInstaller broadcast above, then
   `adb shell cmd package compile -m speed-profile sh.edm.s1kiosk`; or install with a `.dm` from
   `tools/perf/apk-dm.sh`. Undo: `adb uninstall sh.edm.s1kiosk` on the emulator.

### The S1 run this change needs

On the shared dev panel, following AGENTS.md's rule 7: note the installed version and radio mode first, and put them back.

1. Install the test build with `adb install -r` (keeps the app's data). Do three cold starts (force-stop, start) with
   simpleperf and atrace as on 2026-11-28. Expected: no `VerifyClass` for `dev.glassworks` classes on the main thread,
   and `activityStart` about 200 ms shorter. Nothing is compiled yet.
2. After the first start, check that ProfileInstaller wrote the profile: `ls -la /data/misc/profiles/cur/0/sh.edm.s1kiosk/`
   (about 8.7 KB) and `logcat -s ProfileInstaller`.
3. Compile, timing it: `adb shell cmd package compile -m speed-profile sh.edm.s1kiosk` (root), or install again with
   `adb install-multiple -r app.apk app.dm`. Record the compile or install time, `dumpsys package dexopt`, and the sizes
   of `oat/arm/base.odex` and `base.art`.
4. Three more cold starts, on Vitro and on GeckoView: the first full frame, `activityStart`, `KioskService.onCreate`, the
   first frames, the interpreter's share and the JIT threads' CPU. Also the app's PSS after start: the app image adds
   about 2 MB.
5. Whether the S1 ever compiles on its own: `dumpsys jobscheduler | grep -A20 BackgroundDexOptService` (are idle and
   charging ever satisfied?) and, after a night, `dumpsys package dexopt` (`reason=bg-dexopt`). If it never runs, the
   root update service should install a `.dm` or compile after an update. That's a root-side change, with its own
   panel run.

## Open questions

- ~~Does the S1's background optimizer ever run?~~ Rarely: run 26 found its idle job needs about 71 min of screen off.
  The root side compiles instead ([below](#the-compile-after-an-update)).
- How long a `speed-profile` compile of 38,000 methods takes on the A133, and the 32-bit sizes (Thumb-2 code is smaller
  than the emulator's arm64).
- In the first compile after an install (reusing the install's vdex), `improv/RefreshRetry` came out
  `RetryVerificationAtRuntime`; a forced compile (`-f`) and every manual `dex2oat` verified it. It's off the start
  path. Watch for it in the S1's trace.
- Android 12 and newer read a newer profile format, so `apk-dm.sh`'s `.dm` is for Android 9 to 11. ProfileInstaller
  covers the rest.

## The compile after an update

### What the S1 showed (run 26, 2026-11-29, verified)

The S1 run of this note's changes (METIS, the root session) measured the heavy dashboard's cold start, from
force-stop to its first full frame:

| | First full frame | Usable |
|---|---|---|
| Before the verification fix and the baseline profile | 3.2–3.4 s | 7.6 s |
| With them, nothing compiled (as installed) | 2.3–2.6 s | 4.1 s once compiled |
| After `cmd package compile -m speed-profile` | 1.76–1.80 s | |

Compiled, the JIT threads' share of the app's CPU fell from 22 % to 1.5 %, and the app's PSS rose 10–12 MB (the
app image and the mapped odex). The compile took 54.5 s on the A133.

The same run found that nothing compiles that code on a panel in the field:

- `pm install -r` (the update service) and `adb install -r` on API 29 compile nothing: no profile at install.
- ProfileInstaller's own write at the first start was lost when the kiosk, which is HOME, was relaunched in the middle
  of the install. Sending its `INSTALL_PROFILE` broadcast afterwards wrote the profile.
- BackgroundDexOptService's idle job needs about 71 minutes of screen off, which a wall panel rarely gets.

### How we got here

Run 26 settled the open question above: the S1 doesn't compile by itself, so the 0.5–0.8 s that compiling buys reaches
nobody unless something on the panel does it. The app can't (`cmd package compile` needs shell or root), so it has to
be the root side, and the one root service that knows when a new APK went in is the update service
(`frame-agent/glassworks_update.sh`, at `frames/aqara-s1-plus/tools/root/` before the frame-agent move). Two ways were on the table: compile after the install, or
install with a `.dm` so that Android compiles during the install.

#### Why not a `.dm`

A `.dm` makes installd compile the start path as part of `pm install`, which `tools/perf/apk-dm.sh` showed on the
emulator. On the S1 it loses on every count that matters here:

- **It delays the update.** The compile would run inside the install, so the 54.5 s land between "installing" and the
  update's `ok`. The kiosk is stopped for the install, and as HOME it can't come back until the install ends, so the
  panel would show no dashboard for about a minute longer, at full priority.
- **It changes the install path.** `pm install -r -S <size>` from stdin would become a session
  (`install-create`, `install-write` twice, `install-commit`), and the framework restart handling (#248) was proven
  against the first.
- **It needs a new input.** The app would have to download and stage a `.dm` next to `pending.apk`, and the root side
  would take a second kiosk-owned file. The APK's signature doesn't cover a `.dm` on Android 10, so it's a file the
  service would have to trust on other grounds. It also needs a release change to publish the `.dm`.
- **It's Android 9–11 only** (the profile format), which is fine for the S1 but buys nothing elsewhere.

Compiling after the install has none of these. It needs no new input (it reads the APK Android already installed), it
leaves the install exactly as it was, it runs after the update's `ok`, and it can wait for a quiet moment, give up, or
be turned off.

#### Which priority dex2oat runs at

`cmd package compile` only asks PackageManager; installd forks dex2oat itself, so niceing `cmd` does nothing.

**Corrected 2026-12-22.** This section used to say that installd runs a compile asked over the shell at full priority. It
doesn't: `runCompile` passes `bootComplete=true`, `performDexOptMode` turns that into `DEXOPT_BOOT_COMPLETE`, and
installd's `SetDex2OatScheduling` then starts dex2oat in the background scheduling group at nice 10 (read, AOSP 8.1, 9, 10,
11 and 13). On the XL, dex2oat ran at nice 10 for the whole compile, with all four cores allowed (**verified**
2026-12-22). The service goes further: it finds the kiosk's
dex2oat (its `comm` starts with `dex2oat` and its command line names the APK's path, `/data/app/sh.edm.s1kiosk-…`)
every second while the compile runs, and sets each of its threads to nice 19 and the lowest best-effort I/O level
(`renice -n 19`, `ionice -c 2 -n 7`). It also moves them into the `background` cpuset and schedtune groups where the
kernel has them, but **the S1's kernel has neither** (verified 2026-11-30): `/dev/cpuset` and `/dev/stune` are empty
directories, and `/dev/cpuctl` holds only the root group. The service checks for each group's `tasks` file and skips a
group that isn't there, so on the S1 only the nice and I/O levels apply; both were checked on every dex2oat thread of
the compiles below. The cgroup code stays for kernels that mount them. With every core available at nice 19, the
compile took 67–71 s, a little longer than the 54.5 s of the compile run by hand.

#### Voice and camera sessions

The root side can't tell a voice session from the panel's always-on wake word: both hold the microphone. A camera
on the dashboard is a video stream the app decodes, which looks the same to root as any other playback. So the service
doesn't try to detect them. It waits a minute after the update (the kiosk's first start, the dashboard's first load),
and the compile runs at nice 19. Verified 2026-11-30: four WebRTC cameras held 15 fps with no dropped frames through
two compiles ([below](#the-job-on-the-s1-2026-11-30)).

#### Memory

dex2oat needs memory for the whole start path (38,000 methods). The service checks `MemAvailable` before it starts,
and waits while it's under 300 MB, checking every minute, ten times, then gives up for this update (`skipped: low
memory`). 300 MB is a first guess with plenty of room: on 2026-11-30 `MemAvailable` never went under 1.2 GB during
a compile (verified).

#### A restart in the middle

Read from AOSP 10's installd (untested on the S1): installd writes the new odex in place of the old one (it unlinks
and recreates the output), and deletes its outputs when dex2oat fails. A power cut can leave no odex, or a partial
one. ART checks an oat file before it uses it and falls back to the APK's dex code when it can't, so the app starts
as it did right after the update, uncompiled, and works. The job doesn't resume after a restart; the next update
compiles again. The panel run checks a restart in the middle of a compile.

### The job on the S1 (2026-11-30)

The first version of the service started the compile as a detached job and exited, on the belief that init leaves a
oneshot service's process group alone when the service exits. The S1 (Android 10, the frame-loader image, METIS, the
root session) showed otherwise. 3.3 s after the update's `ok`, `dmesg` had (pids left out):

```
init: Service 'glassworks_update' (pid …) exited with status 0
init: Sending signal 9 to service 'glassworks_update' (pid …) process group...
init: Killed 2 additional processes from a oneshot process group for service 'glassworks_update'. This is new behavior, previously child processes would not be killed in this case.
```

So Android 10's init kills a oneshot service's whole process group when it exits (verified 2026-11-30). The job died
before its first line: no `compile:` line was logged, and `sys.glassworks.compile.status` stayed as the update before
had left it. After an update with the compile off, it still read `ok … versionCode 901` from an earlier compile.

Run by hand from an adb root shell, the job's own code worked (verified 2026-11-30):

| | Result |
|---|---|
| Statuses | `waiting` → ProfileInstaller `result=1` → `running` → `ok: speed-profile, versionCode 901, 71 s, odex 16 MB` |
| A second build | compiled in 67 s |
| Cold start, heavy dashboard, first full frame | 1.87–1.89 s compiled; 2.28–2.45 s uncompiled |
| JIT CPU in the first 4 s | about 0.63 s compiled; about 2.0 s uncompiled |
| `MemAvailable` during the compiles | never under 1.2 GB |
| Four WebRTC cameras during both compiles | 15 fps, no dropped frames |
| dex2oat's threads | nice 19 and best-effort I/O level 7 on every thread; no cpuset or schedtune to move them to |
| The off switch | works |

`pm install`'s own dex2oat (no profile, so a quick verify) still runs at normal priority for about 28 s of the
43 s update. That's unchanged.

Three ways out were weighed. The loader's spare slots (`glassworks_svc1`, `svc2`) are long-running slots: the loader
restarts a bundle script whenever it exits and marks the slot bad after quick exits, so a finished job would run
again, and changing that needs a new boot image. Escaping init's kill through `/acct` cgroups is a hack, untested under
`u:r:su:s0`. The one left is to run the compile in the update service's foreground, after the `ok`. The service then
lasts until the compile ends, and while it runs init ignores a new `ctl.start glassworks_update`. The app sets
`sys.glassworks.update.status` to `requested` before its `ctl.start`, so the compile watches for that every second,
and when it sees it, it stops (its `cmd` too) and runs the update script again from the top for the new update.

**The service path, verified on the S1 (2026-11-30, run 2, script 4701e54ff):** three release-signed test builds,
0.9.2 → 0.9.3 → 0.9.4, through `ctl.start glassworks_update`, with Vitro's heavy dashboard and its four WebRTC cameras
on screen.

| Step | What happened (device monotonic seconds) |
|---|---|
| 0.9.2 → 0.9.3 | `ok` 45.8 s after `ctl.start` (41.8 s of install); the service itself logged `compile: waiting: versionCode 903` 3.7 s later |
| A newer update during the wait | 0.9.4 requested 41.5 s into 903's wait: init logged `Received control message 'start'` and ignored it; the job logged `skipped: a newer update was requested` 0.4 s later and ran the script again from the top |
| 0.9.3 → 0.9.4 | `ok` 46.5 s after the request; 903 was never compiled |
| 904's compile | `waiting` → ProfileInstaller `result=1` (65.7 s after the `ok`) → `running` (1,333 MB available) → `ok: speed-profile, versionCode 904, 73 s, odex 16 MB` |
| The service's exit | 0.08 s after the job's `ok`, the only exit in `dmesg`, with no `Sending signal 9` and no `Killed … oneshot process group` line at any point |

- `init.svc.glassworks_update` read `running` in every one-second sample from the start to the exit, re-exec included.
- `sys.glassworks.compile.status` was empty during both installs, so the reset at the install's start works.
- dex2oat ran at nice 19 and best-effort I/O 7 on every thread from the job's first one-second pass on. The very first sample still had nice 10, before that pass ran.
- `MemAvailable` never went below 1,243 MB.
- The cameras held 14.98 fps mean (14.70 min) with 0 of 4,316 frames dropped during the compile.
- dexopt afterwards: `speed-profile`, reason `unknown`; `base.odex` 17,041,908 bytes, `base.art` 2,031,616.
- Three compiled cold starts of the heavy dashboard on 0.9.4: first full frame 1,995 / 2,001 / 1,979 ms (JIT CPU 640 / 0 / 617 ms in the first 4 s). That's about 0.1 s slower than run 1's hand-compiled 1.87–1.89 s, with the same method and profile; the cause isn't known.
- Not run on the panel: the off switch through the service (it rests on run 1's hand check and the shell tests) and a voice reply during a compile (it needs someone speaking).

### What the service does

After an update's `ok: sh.edm.s1kiosk <old> -> <new>`, and after its usual check that the kiosk is running, the update
service compiles in its own foreground, so it lasts up to about 13 minutes after the update. The app needs only the
`ok`: it never waits for the service to stop. While the update installs, the service clears
`sys.glassworks.compile.status`, so it never shows an earlier update's result. Then:

1. it stops if `persist.glassworks.compile_after_update` is `off`;
2. it waits 60 s;
3. it checks again: off; installed over outside the service (an `adb install`; the installed versionCode isn't this
   update's, `skipped: versionCode <n> was replaced by <m> …`); PackageManager not answering (a framework restart);
   another update running (`sys.glassworks.update.status` is `running…`, the script run by hand); memory under 300 MB.
   It waits a minute and checks again, ten times at most, then gives up;
4. on Android 10 and 11 (`ro.build.version.sdk` 29 or 30), with profman at one of its APEX paths, copies the APK's
   baseline profile into the reference profile with profman
   ([profman before the compile](#profman-before-the-compile-2026-12-04)). Anywhere else, or when that fails, it
   sends ProfileInstaller's `INSTALL_PROFILE` broadcast to
   `sh.edm.s1kiosk/androidx.profileinstaller.ProfileInstallReceiver`, which writes the APK's baseline profile
   synchronously, and logs its result code;
5. after the broadcast, gives up if there is no profile at all (`/data/misc/profiles/cur/0/sh.edm.s1kiosk/primary.prof`
   and the reference profile both empty);
6. runs `cmd package compile -m speed-profile -f sh.edm.s1kiosk` (with `--check-prof false` after profman), moving
   dex2oat to the background groups as above;
7. reports `ok` with the time it took, the odex's size and which wrote the profile, or `error` with `cmd`'s last line.

Every second of its waits and of the compile, it reads `sys.glassworks.update.status`. `requested` means the app
staged a newer update and its `ctl.start` found the service still running. The job then stops: it kills `cmd` if a
compile is running (installd's dex2oat may still finish; the new update compiles again anyway), reports `skipped: a
newer update was requested`, logs why, and runs the update script again from the top in the same process, with the
loader's environment. init still sees the same service, and the new update installs and compiles as usual. The
script checks once more before it exits, for a request that came after the job's last check or while the compile was
off.

Its status is `sys.glassworks.compile.status`, listed on the Manage page's diagnostics under "Root side":

| Status | Meaning |
|---|---|
| `off: persist.glassworks.compile_after_update` | Turned off |
| `waiting: versionCode <n>, the kiosk's first start` | The minute after the update |
| (empty) | An update is installing |
| `waiting: low memory, <n> MB available` / `waiting: another update is running` / `waiting: PackageManager isn't answering` | Waiting for a quiet moment |
| `skipped: low memory, <n> MB available` / `skipped: another update is running` | Gave up for this update |
| `skipped: a newer update was requested` | Stopped for the next update, whose own compile follows |
| `skipped: the newer update was refused` | Stopped for a newer update that was then refused, so nothing compiles until the next one ([#1201](https://github.com/GlassworksHQ/glassworks/issues/1201); not run on a panel yet) |
| `skipped: versionCode <n> was replaced by <m> during the wait` (or `before compiling`, `while compiling`) | Something else installed over this update |
| `skipped: no profile (ProfileInstaller result=<n>)` | Nothing to compile from |
| `running: speed-profile, versionCode <n>, <m> MB available, <profman\|ProfileInstaller>` | dex2oat is running, from the profile that one wrote |
| `ok: speed-profile, versionCode <n>, <s> s, odex <m> MB, <profman\|ProfileInstaller>` | Compiled |
| `error: after <s> s: <cmd's last line>` | The compile failed; the app runs as installed |

Every step is logged under `glassworks_update` (`logcat -s glassworks_update`).

**Turning it off:** `setprop persist.glassworks.compile_after_update off` (any other value, or none, is on). It
survives restarts, and a job still waiting stops at its next check. A compile already running finishes. Verified on
2026-11-30 with the job's code run by hand. To put the
app's code back as installed: `cmd package compile --reset sh.edm.s1kiosk` (untested on the S1).

**How it ships:** the update service is the loader's `update` slot, so this comes with the frame bundle
(`services/update.sh`). A panel on the boot image's own copy, or on a 0.4.3 image, doesn't compile. Nothing in the
boot image or the `.rc` changes. The diagnostics line comes with the app.

### Off-device tests

`frames/aqara-s1-plus/tools/radio/test/run.sh` (mksh in a 32-bit ARM container, 2026-11-29) runs the job against
mocks of `am`, `cmd` (with a fake dex2oat child that names the APK's path), `pm path`, `renice`, `ionice`, a fake
`/proc/meminfo` and fake cgroup files. The cases (2026-11-30): the update's `ok` is set and logged before the job's
first line, and the script returns only once the compile is done; the compile status is cleared while an update
installs; the broadcast, then one forced `speed-profile` compile; dex2oat in both background groups and niced, and
niced alone with no groups (as on the S1); off before and during the wait; low memory throughout (skipped) and freed
during the waits (compiles); installed over during the wait and while compiling; a newer update requested during the
wait, while compiling (cmd stopped) and just after the `ok` with the compile off: each is installed by the same
service, whose new job compiles it; PackageManager away for a check (waits, then compiles); another update running; no
profile; a failing compile; every status within a property's 91 bytes. The mocks can't show what init does: the
panel run does.

The profile's two paths have their own cases in `frame-agent/test/shell-tests.sh` (`frame-agent/test/run.sh`, dash or
mksh on the host, no container; 2026-12-04, 72 checks, all passing on macOS's dash): profman on API 29 (the runtime
APEX's) and API 30 (the ART APEX's, first when both are there), with its exact arguments, the APK's baseline as its
input through a file in the service's staging dir, no broadcast, and `--check-prof false` on the compile; the
broadcast and the old compile on API 28, 31 and with no API level; the broadcast when profman is missing, not
executable, fails, exits 0 but writes nothing, when the APK has no baseline profile, and when the package has no
reference profile directory; the `no profile` skip after the broadcast; the copy gone from the staging dir after every
one of them; and the longest statuses (a 10-digit versionCode, `ProfileInstaller`) whole within 91 bytes. Fakes:
`getprop`, `unzip`, `profman` (at test paths, through `GWU_PROFMAN` and `GWU_PROFILES`), `am` and `cmd`. The S1's
container cases above have no API level set, so they take the broadcast path as before.

### profman before the compile (2026-12-04)

**Status: the compile through the update service was verified on a real panel by the maintainer (reported
2026-12-07).**

#### How we got here

Clarity grades the app compiled, the way an update leaves it, so it repeats the service's two steps before a run. On
the S1 on 2026-12-04 those two steps (the ProfileInstaller broadcast, then `cmd package compile -m speed-profile -f`)
left a 564 KB `base.odex` where a good compile leaves about 17 MB (**verified**, Clarity's `device.json`). The
compile had run, and dexopt read `speed-profile`, but the profile it compiled from named almost nothing: the merge
had combined the 5,982-byte current profile with an 854-byte reference profile left over from the build before.

Read from AOSP 10 (**read**; `installd/dexopt.cpp`, `analyze_primary_profiles`, and ART's `ProfileSaver`):
ProfileInstaller writes the app's *current* profile, `cur/0/<pkg>/primary.prof`. ART's ProfileSaver, inside the
running app, reads, merges and rewrites that same file, and nothing locks one out while the other writes. With
`--check-prof` on (the default for `speed-profile`), the compile first has profman merge the current profile into
the reference one, and when profman finds a profile bad, installd clears both. A race or a stale reference profile
can therefore leave a compile with next to no profile, and it still reports `Success`. That fits the S1's 564 KB.

Three ways were weighed:

- **Keep the broadcast and retry until the odex is big enough.** That adds a size threshold per frame and per build,
  and every retry is another dex2oat run on a panel that's in use. It treats the symptom.
- **A `.dm` at install.** Already turned down above: it delays the update and changes the install path.
- **profman straight into the reference profile.** As root, `profman --copy-and-update-profile-key` copies the APK's
  `assets/dexopt/baseline.prof` into `ref/<pkg>/primary.prof`, rekeyed to the installed APK's checksums. The compile
  then reads that profile alone (`--check-prof false`), so nothing merges with the current profile and the
  ProfileSaver race can't reach it. Clarity adopted this in `tools/perf/perfrun.py` (`profman_profile`,
  `compile_root`) and got 17.4 MB of compiled code on every S1 run (**verified**, 2026-12-04).

The update service already runs as root and already compiles, so it takes the third path with Clarity's recipe.
The baseline profile format in the APK (`010`) is ART's own on Android 9 to 11 only (Android 12 reads `015`, and 7
and 8 an older one), and the copy was verified on Android 10, so the service uses profman only on API 29 and 30.
Elsewhere, and whenever profman can't write the profile, it sends the broadcast as before, so no frame is worse off
than it was.

#### What the service runs

On API 29 or 30 (`getprop ro.build.version.sdk`), with profman executable at `/apex/com.android.art/bin/profman`
(Android 11) or `/apex/com.android.runtime/bin/profman` (Android 10), checked in that order, and the package's
reference profile directory present (installd makes it at install; the service never creates it):

```
rm -f /data/glassworks/update/baseline-<pid>.prof
unzip -p <apk> assets/dexopt/baseline.prof > /data/glassworks/update/baseline-<pid>.prof
<profman> --copy-and-update-profile-key --profile-file=/data/glassworks/update/baseline-<pid>.prof \
  --reference-profile-file=/data/misc/profiles/ref/<pkg>/primary.prof --apk=<apk> --dex-location=<apk>
rm -f /data/glassworks/update/baseline-<pid>.prof
cmd package compile -m speed-profile -f --check-prof false <pkg>
```

`<apk>` is `pm path`'s answer for the installed package. The copy goes in the service's own staging dir (root,
0700), not `/data/local/tmp` as Clarity's does: adb's shell can write there, and this service takes no input it
doesn't own. It counts as profman's only when profman exits 0 and the reference profile isn't empty afterwards.
Otherwise the log says why (`no profman`, `not on API <n>`, `no baseline profile in the APK (unzip exit <n>)`,
`profman exit <n>`, `profman left no reference profile`, or the missing directory), and the broadcast runs with the
compile exactly as before. The `running` and `ok` statuses end with `profman` or `ProfileInstaller`.

Read from ART 10 and 11. The compile through the service was verified on a real panel by the maintainer (reported
2026-12-07); the report gave no details on the profile file itself. profman saves into the existing reference
profile in place (it opens it without `O_CREAT`), so the file keeps installd's owner, mode and label and needs no
`chown`. A missing file makes the save fail, and the broadcast runs instead. (The compile itself opens the reference
read-only and wouldn't fix an owner.) profman runs under toybox's `timeout` at 60 s, as Clarity bounds each root
step; past it, the broadcast runs. A copy of the baseline an earlier run left in the staging dir (the service
stopped mid-step) is removed at the next run. Clarity's runs
compiled from it on the S1 without one (**verified**, 2026-12-04, as adb root).

#### The panel run

The compile through the update service was verified on a real panel by the maintainer (reported 2026-12-07). The
report gave no panel model, date or figures, so the checks below have no recorded results. They stay as the steps for
repeating the run. The same frame bundle path as the compile itself: `services/update.sh` in a frame bundle, nothing
in the boot image or the `.rc`. On each frame, with the bundle carrying this script installed and a release-signed
test build staged as an update, as in run 2 above:

1. Before: `getprop ro.build.version.sdk` (29 on the S1, 30 on the XL), `ls -l /apex/*/bin/profman`, and
   `stat -c '%s %U' /data/misc/profiles/ref/<pkg>/primary.prof`.
2. Start the update from the app, then `logcat -s glassworks_update` until the compile's `ok`: expect
   `compile: profman (/apex/…/profman) wrote the reference profile …`, then
   `running: …, profman` and `ok: speed-profile, versionCode <n>, <s> s, odex <m> MB, profman`.
3. After: `ls /data/glassworks/update/` has no `baseline-*.prof`; `base.odex` is in the 16–17 MB range (S1), not
   hundreds of KB; `dumpsys package dexopt` reads `speed-profile`; the reference profile's size and owner.
4. One cold start of the heavy dashboard, against run 2's 1.98–2.00 s first full frame (S1).

The fallback isn't part of these runs: a panel has no switch that takes profman away (`/apex` is read-only and the
service reads no environment), and the broadcast path it falls back to is run 2's, unchanged. Which path runs when is
covered by the off-device cases.

On the XL, also time the compile through the service with a camera dashboard on screen (the open item from
[the XL section](#on-the-shelly-wall-display-xl-android-11-2026-12-03)).

### What is still untested on the S1

Run 2 (2026-11-30) took the service path through two updates on the S1: the compile logged from the service, lived as
long as it and ended `ok`, and an update requested during its wait ran the script again, installed, and its own
compile took over ([above](#the-job-on-the-s1-2026-11-30)). Two things were not run on the panel:

- **The off switch through the service.** It rests on run 1's hand check of the job's code and the shell tests.
- **A voice reply during a compile.** It needs someone speaking. The cameras were checked; voice wasn't.

[profman before the compile](#profman-before-the-compile-2026-12-04) (2026-12-04) was verified through the service on
a real panel by the maintainer (reported 2026-12-07).

Two edges were known and left out of this change, which stays what the panel proved:

- A request that lands after the script's last check, just before the service exits, finds init ignoring its
  `ctl.start`. The app recovers it: while the status still reads `requested`, it sends the start again every 4 s
  within its 30 s limit (`RootUpdateInstaller`).
- A newer update that was refused before its install started left the compile status at `skipped: a newer update was
  requested` until the next update (diagnostics only, #1201). Now the refusal changes it to `skipped: the newer update
  was refused`. Only that text is replaced: a refused request doesn't wipe the result of a compile that ran. Covered by
  the shell tests, not run on a panel yet.

### On the Shelly Wall Display XL (Android 11, 2026-12-03)

The XL first shipped without the compile (`COMPILE_AFTER_UPDATE=0`) because the compile had only run on the S1's
Android 10. That changed once Clarity showed how much an uncompiled app costs: on 2026-12-03 an uncompiled S1 build drew
heavy in 539 ms where a compiled one took 281. So the steps were run by hand on an XL, over adb shell, to see whether
Android 11 behaves the same. Root wasn't available: the XL's `su` is Magisk's, with no grant for the shell.

| What | Result (2026-12-03, **verified** unless noted) |
|---|---|
| The ProfileInstaller broadcast | `Broadcast completed: result=1` (installed) |
| `cmd package compile -m speed-profile -f dev.glassworks.shelly_xl` | `Success` in 29–33 s, at full priority on all cores, with the app in front throughout; dexopt then reads `arm64: speed-profile` |
| `bg_dex2oat`'s scan, run without the root-only writes | found installd's `dex2oat32` (2 threads) in 28 of 29 one-second scans. Android 11's APK paths (`/data/app/~~…==/dev.glassworks.shelly_xl-…==/base.apk`) still match `*"/$PKG-"*`, and the `dex2oat*` name check covers `dex2oat32` |
| Background groups | present, unlike on the S1: `/dev/cpuset/background/cpus` is `0-2` (3 of the 4 A55 cores; `foreground` and `top-app` are `0-3`), `/dev/stune/background/schedtune.boost` is `0` |
| Memory | 1.19 GB available of 2.0 GB, well over the 300 MB the service waits for |
| The root-only writes (cgroup `tasks`, `renice`, `ionice`) and a full update through the service | **untested** on 2026-12-03: they need root, or a frame bundle carrying the service. The compile through the update service was later verified on a real panel by the maintainer (reported 2026-12-07, panel not named) |

On the XL, the service therefore moves dex2oat onto 3 cores at nice 19, where the S1 only nices it. Expect the compile
to take longer than the 29–33 s above while a dashboard is busy. Before an XL frame bundle with the compile ships, time
one compile through the service with a camera dashboard on screen. `cmd package compile` holds PackageManager's install
lock for the whole compile (read from AOSP, untested on the XL), so a starved compile would also hold up the next
install.

## The compile after a new install (2026-12-22)

**Question.** A person's freshly installed Shelly XL took 5.1 s to restart, where our XL takes 2.0 s in Clarity. Was that a
regression?

**How we got here.** Clarity on our XL gave 2.0 s for the current release and for the next one, the same as the old
baseline, so the app wasn't slower. What differed was the install. Clarity compiles the app before it measures, and the
update service compiles it after an update, but nothing did after a new install: Kiln runs `pm install`, which compiles
nothing without a profile ([what we tried](#what-we-tried)), and then leaves the panel to the background optimizer
that a wall panel rarely gets to.

**Measured** on the XL (Android 11, the panel's own dashboard, from the app's process start to its first built view, three
restarts each unless noted, **verified** 2026-12-22):

| State | Restart |
|---|---|
| Right after `pm install -r` | 7.73, 7.14, 7.45 s |
| After Kiln's compile job | 2.80, 2.79, 2.72 s |
| After a reboot, compiled (two reboots) | 6.23, 6.04 s, with the process starting 26 s after boot |

`dumpsys package dexopt` says `speed-profile` in both of the first two rows. Only the reason differs: `install` with
nothing compiled, `unknown` after the job. How the person measured 5.1 s isn't known, so this is the likely cause, not a
proven one.

**What Kiln does.** `compileInBackground` (`kiln/packages/app-adb`) is the last step of every frame's install on Android 7
and later, and of the S1's `install.sh`. It leaves one detached shell job on the device:

1. wait 20 s for the app's first start, then until 300 MB is available (ten tries, 20 s apart, then it gives up;
   `install.sh` skips this check);
2. ProfileInstaller's broadcast, which writes the APK's baseline profile;
3. `cmd package compile -m speed-profile -f <package>`.

The result is in logcat, tag `Kiln`. On the XL the shell returned at once and the job finished in 67 and 68 s, the 20 s wait
included.

**Why not the update service?** It would have the better profile (profman) and nice 19, but it only runs for an update the
app staged, generic Android has no such service, and a change to it needs a frame bundle and a run on every panel. The
broadcast's weakness, a write lost when the app restarts in the middle, is why the job waits and sends it again itself.

**Android 6** (the Mirror) compiles the whole app when it installs it, so it is skipped there.

**Untested:** every frame but the XL, and what a panel does when it loses power during the compile. Nothing should be left
half-written, and the panel stays uncompiled until its next update.

### Did it work? What Kiln reads back (2026-12-31)

**Question.** `Success` and `speed-profile` can stand over next to no compiled code ([above](#profman-before-the-compile-2026-12-04)). How does
Kiln tell, without a number kept by hand for every release (#4769)?

**What it compares.** The APK's baseline profile lists the methods to compile. Kiln holds that APK, so it adds up the size of
their code and compares it with the size of `base.odex` once the job is through (`kiln/packages/app-adb/src/fastStart.ts`). All
reads go over plain `adb shell`: `dumpsys package`, `pm path`, `stat`, `dumpsys package dexopt`, and the job's process. Android 8.1
cuts that dexopt dump at 120 columns, inside a word if a long package name puts it there, so Kiln reads it without spaces and line
breaks. A job's process that Android doesn't let it read isn't taken for one that ended.

| Panel | Android, app | Release | Listed code | `base.odex` | Times |
|---|---|---|---|---|---|
| SONOFF NSPanel Pro 120 | 8.1, 64-bit | 0.5.1 | 3,516,646 B (51,172 methods) | 26.7 MB | **7.6** |
| Aqara S1 Plus | 10, 32-bit | 1.3.0-beta.2 | 6,924,946 B (102,215 methods) | 44,044,448 B | **6.4** |
| Shelly Wall Display XL | 11, 64-bit | 1.3.0-beta.2 | 6,707,968 B (98,444 methods) | 41,547,160 B | **6.2** |
| Aqara S1 Plus, a test build | 10, 32-bit | nearest: 1.0.9 | about 3.1 MB | 17.0–17.4 MB | about 5.6 |
| Aqara S1 Plus, a bad merge | 10, 32-bit | nearest: 1.0.9 | about 3.1 MB | 564 KB | about 0.2 |
| SONOFF NSPanel Pro 120, never compiled | 8.1, 64-bit | 0.5.1 | 3,516,646 B | 5.8 MB | 1.6 |

The listed code is computed from the public APKs. The compiled sizes are **verified** on the panels: the two of 1.3.0-beta.2 on
2026-12-31, the others in the sections above and in
[interpreted-libraries.md](../../frames/sonoff-nspanel-pro-120/research/interpreted-libraries.md). On the SONOFF, the profile on
the panel held the same 51,172 methods as the APK's list. The XL's size was read by adb's shell without root.

**The rule.** At 4 times or more, with a filter that compiles, the app is prepared. At 2 times or less it isn't, if the job
ended and the app is still the APK Kiln installed, by its size and version. Everything else is "couldn't check". On an Android version or
processor type without a measured good value Kiln doesn't look, and its last page has no line about it.

**Why no fixed size:** the S1's list grew from 3.1 MB in 1.0.9 to 6.9 MB in 1.3.0-beta.2, so "about 17 MB" for a good compile was
wrong within a month.

**Tried on real panels** (2026-12-31, read-only): each of these reads on a Shelly Wall Display XL (Android 11) and an Aqara S1 Plus
(Android 10). Both gave the sizes in the table and `speed-profile`, and the job's process was there while it ran and gone after.

**Untested:** Kiln's own run of the check on a real panel, and a bad compile of a current release.
