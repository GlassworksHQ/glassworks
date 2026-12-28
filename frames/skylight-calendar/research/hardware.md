---
topic: hardware
evidence: read
---

# Can the Skylight Calendar 15 (D156) become a full frame?

**Status (2026-12-28): untested.** A full frame looks possible on some RK3566 boards.
One owner booted a modified Android image and verified the write. A complete return to
stock after that change is still unproven. The [device frame](../README.md) only installs
an Android app. No Glassworks hardware test, partition read or write took place here.

We studied the original 15-inch Skylight Calendar, 150-CAL / D156, running Android 12.
Sources include D156.V0.10, D156.V1.3 and a March 2025 production build.
We compared published owner records with the Android 12 package-manager source and
tested the Glassworks USB simulator with Node.js 24 and Vitest.

## Question

Can we put a Home Assistant dashboard on the calendar, keep the existing Home app as a
fallback, and eventually ship a [full frame](../../README.md#three-kinds-of-device) with
a boot patch, root frame agent and silent updates?

## How we got here

A [D156 owner](https://www.reddit.com/r/homeassistant/comments/1york8f/smart_home_hub_on_skylight/) set Home Assistant Companion as Home and reported that the
choice survived a reboot. That establishes a useful Android feature on one build.
The [Calendar Max guide](https://github.com/dinewby88/SkylightMaxCalendarADB/tree/9d4acbbc2dbda3a64677f200eb19f7518e78bda8)
the owner credited concerns different hardware. Neither account tested Glassworks on a
stock D156. We looked for separate evidence of working USB access, a fallback launcher,
and a way to recover a broken boot without relying on Android.

## What we tried

### 1. Separate the 15-inch models (2026-12-28, read)

[Skylight's comparison](https://myskylight.com/pages/compare-calendars) lists the original
Calendar separately from Calendar 2 and Max. The original has 2 GB of RAM, 16 GB of storage
and a 1920 × 1080 screen. Its listed dimensions convert to about 390 × 238 × 32 mm. The
render estimates the active screen, bezel, corner radii and finish.

The [150-CAL filing](https://fccid.io/2AABK-150/User-Manual/User-Manual-CAL-6074303.pdf)
identifies the D156 calendar. A
[board photo and device-tree analysis](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/hardware-research.md#L7-L47)
show a D156-MB-D6-V02 marking in the filing and an RK3566 g10 board in an owner's backup.
The board revision of that backup is unknown. An
[independent owner](https://www.reddit.com/r/skylightcalendar/comments/1i52pfd/)
also reports RK3566, `rk30board` and `arm64-v8a`. On the
[TECHO5 unit](https://github.com/HuskerMinion/techo5/blob/81925b6ebd19fd11ac984002b5f74dfc9cf3f7a4/docs/install-skylight.md#L19-L30), touch, sound, Bluetooth and Wi-Fi
work under Linux. The author reports no microphone. Stock Android Bluetooth LE scanning
and audio playback in Glassworks need their own tests.

| Report | Observations | Consequence for Kiln |
|---|---|---|
| [D156.V0.10](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-d156.md#L12-L37) | Android 12, API 32, `userdebug`, `rk30board`, Micro-USB debugging already on, separate watchdog and keyboard | Accept [Android 12 and 12L](https://developer.android.com/about/versions/12/12L/summary) (API 31 and 32). Never depend on elevated ADB permissions. |
| [D156.V1.3](https://github.com/HuskerMinion/techo5/blob/81925b6ebd19fd11ac984002b5f74dfc9cf3f7a4/docs/install-skylight.md#L27-L51) | `userdebug`, ADB available without a prompt on the reported unit | Use a trusted computer. Confirm the board and launcher independently. |
| [March 2025 production build](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-150cal-ddr-v126.md#L16-L36) | `user`, USB `2207:0007` named D156, initially only file transfer. [Authorized debugging later worked as shell. No separate watchdog.](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-150cal-ddr-v126.md#L104-L127) | USB suggests instructions only. An absent watchdog is valid. A disabled one stops the recipe. |
| [Another 15-inch calendar](https://www.reddit.com/r/homeassistant/comments/1xbbvlt/skylight_calendar_15_rk3562_as_a_ha_dashboard/) | Different RK3562 hardware and firmware, file transfer only in the report | Out of scope. Do not apply any RK3566 storage assumptions here. |

### 2. Look for a way back from a Home change (2026-12-28, read)

On the [Companion owner's D156](https://www.reddit.com/r/homeassistant/comments/1york8f/smart_home_hub_on_skylight/) the individual app's Home setting worked
when the combined Default apps list did not. Disabling the vendor app and watchdog left
Android stuck during startup. The owner restored both for user 0 over ADB. On another
unit, disabling the vendor app [removed its Wi-Fi networks](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-d156.md#L62-L68).
The March build's owner [saw a delay before a new Home alias was ready](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-150cal-ddr-v126.md#L123-L127).

The [recipe](../installer/src/index.ts) checks the owner and queries **available** Home
activities in `com.skylight` before install, update and Undo. Checking only the current
default would reject an update once Glassworks was Home. Android 12's
[package manager](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/services/core/java/com/android/server/pm/PackageManagerShellCommand.java#L1182-L1207)
can print matching components. If Skylight exposes none, we stop. The
[Android installer](../../generic-android/installer/src/recipe.ts) reads back the selected
Home app and waits for a manual choice if needed. It never needs to turn off the old one.

### 3. Check whether existing Rockchip support fits (2026-12-28, read)

The [owner's partition table and read log](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/research-log.md#L80-L110) show why
a file of the expected size can still be useless for recovery. On that table, boot starts
at 25 MiB and spans 64 MiB. The stock reader returned filler from 32 MiB onward. Only the
first 7 MiB of boot was real. Recovery was entirely filler.

```text
Published read-only probe, summarized. No device identifiers.
boot start        51200 sectors of 512 bytes
boot length      131072 sectors of 512 bytes
read at LBA 65536, 4096 bytes returned, all 0xCC
read at recovery, 4096 bytes returned, all 0xCC
```

[Subsequent reads with a matched RAM reader](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/research-log.md#L137-L163)
returned repeatable data and a valid recovery header. Another calendar had
[a different DDR revision and eMMC capacity](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-150cal-ddr-v126.md#L21-L38).
Kiln's [RockUSB transport](../../../kiln/packages/rockusb/src/transport.ts) and
[read checks](../../../kiln/packages/kiln-core/src/rockusb.ts) are relevant. The
[Shelly XL layout](../../shelly-wall-display-xl/installer/src/layout.ts) also has a
32 MiB read limit but describes a **40 MiB** boot partition. Reusing it would miss
24 MiB here. Neither another frame's layout nor one calendar's backup is portable.

### 4. Check boot and restore evidence (2026-12-28, read)

- [One backup's boot metadata](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/boot-analysis.md#L37-L69) had unsigned AVB metadata
  with verification disabled. The dump cannot establish hardware fuse state or the policy on other units.
- A [RAM-only fastboot attempt](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/research-log.md#L190-L201) returned success but
  never started recovery. [Earlier persistent fastboot attempts](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/debug-ramdisk-research.md#L54-L58)
  also returned success without the expected Android behavior. Acknowledgment alone is insufficient.
- On one RK3566 unit, an owner [verified an entire stock boot read, a changed boot
  partition and normal Android startup with privileged debugging](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/debug-ramdisk-research.md#L1-L52).
  The report explicitly leaves a post-success restore untested. An earlier return to stock
  after an inconclusive fastboot attempt cannot establish that recovery path.
- [TECHO5 on D156.V1.3](https://github.com/HuskerMinion/techo5/blob/81925b6ebd19fd11ac984002b5f74dfc9cf3f7a4/docs/install-skylight.md#L114-L135) replaces recovery,
  changes the partition table and sets a boot message in `misc`. That demonstrates Linux
  bring-up. Glassworks needs to keep Android and prove it can restore the original boot.

### 5. Exercise only the app path (2026-12-28, verified in simulation)

```sh
npm test -w @glassworks/skylight-calendar-installer
npm test -w @glassworks/kiln-app -- test/skylight-calendar.test.tsx test/picker.test.tsx
```

The [simulated Android tests](../installer/test/kiln.test.ts) passed for install, update,
manual Home selection, missing and disabled vendor packages, wrong builds, failed reads
and repeated Undo. Refused runs issued no writes. The [screen tests](../../../kiln/apps/kiln/test/skylight-calendar.test.tsx)
checked the warning, access instructions and unconfirmed Home path. The simulated
`com.skylight/.Home` is a fixture. The real component name is still unknown.

## Result

**The app-only device frame is an unverified alpha.** The strongest
evidence favors testing the RK3566 D156 first. The reports cover separate units and firmware
builds. No single record establishes a working Glassworks agent, silent updates and a
verified stock restore on the same device.

## How to reproduce

On an owner's D156 with [USB debugging already authorized](https://developer.android.com/tools/adb),
connect only that calendar. These commands are read-only. Nothing needs undoing. Keep
the output local and share only redacted results. Never post a complete property dump.

```sh
adb get-state
adb shell getprop ro.hardware
adb shell getprop ro.build.fingerprint
adb shell getprop ro.build.version.sdk
adb shell getprop ro.product.cpu.abilist
adb shell am get-current-user
adb shell cmd package query-activities --components --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME -c android.intent.category.DEFAULT -p com.skylight
adb shell pm list packages -d --user 0 skylight.watchdog
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
```

Expect `device`, `rk30board`, a fingerprint starting with
`rockchip/D156/D156:12/AndroidS/`, API 31 or 32, `arm64-v8a` in the ABI list and user 0.
The Home query must list a `com.skylight/` component. The disabled-package query should
succeed with no output. The last command reports the current choice. It may be a chooser.
If a check fails, stop. No installation or reboot is required to collect this evidence.

For an approved app test, close the ADB client and release the USB interface before
opening Kiln. [Install and Undo](../README.md#install) change app storage, grants and
Home selection. Check the default and Wi-Fi after each restart. Undo removes Glassworks
and its data. Choose Skylight again if prompted.

## Open questions

1. Which stock builds pass the Home query? Does the watchdog ever reclaim Home after
   startup or an update? Test install, restart, app update, Undo and another restart on
   each candidate. Check Wi-Fi, touch, audio, WebView latency and Bluetooth LE.
2. Can a user reach a recovery path independently of Android on that exact board? Following
   the [bring-up guide](../../../docs/research/bringup.md), first test read-only recovery
   and prefer RAM-only experiments. Require a matching partition table, two complete
   non-filler reads and private, hashed stock backups before any persistent test.
3. Does the device permit a minimal boot change under its existing verification policy?
   Stop on an incompatible or locked build. Verify every write by full read-back, including
   restoration of the unit's own original bytes. Demonstrate stock startup and normal
   calendar operation after restore. Keep firmware and device-specific data out of the repo.
4. Can a [frame agent](../../../docs/frame-agent.md) start reliably and complete a silent
   update? A full-frame PR needs real-panel results for installation, failure recovery,
   reboot, update and Undo. The device frame supplies no loader or partition writer.
