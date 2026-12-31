---
topic: hardware
evidence: read
---

# Can the Skylight D156 (Calendar 15 & Photo Frame 15) become a full frame?

**Status (2026-12-31): untested.** A full frame looks possible on some RK3566 D156 boards.
One owner booted a modified Android image and verified the write. A complete return to
stock after that change is still unproven. The [device frame](../README.md) only installs
an Android app and covers original D156 units (Calendar 15 `150-CAL` and 15.6-inch photo
frame `150-FRM`) on stock Android 12. No Glassworks hardware test, partition read or write
took place here.

We studied original 15-inch / 15.6-inch Skylight D156 hardware (`150-CAL` Calendar 15 and
`150-FRM` photo frame) running stock Android 12. Sources include `D156.V0.10`, `D156.V1.3`
(both a Calendar Linux report and a TECHO5 Panel photo frame report), a March 2025
production build, and the original `2AABK-150` FCC filings. We compared published owner
records with the Android 12 package-manager source and tested the Glassworks USB simulator
with Node.js and Vitest.

## Question

Can we put a Home Assistant dashboard on D156 Skylight Calendars (`150-CAL`) and 15.6-inch
photo frames (`150-FRM`), keep the existing Home app as a fallback, fail closed on later
non-D156 hardware revisions (`AY7222A` / `RK3562`), and eventually ship a
[full frame](../../README.md#three-kinds-of-device) with a boot patch, root frame agent
and silent updates?

## How we got here

A [D156 owner](https://www.reddit.com/r/homeassistant/comments/1york8f/smart_home_hub_on_skylight/) set Home Assistant Companion as Home and reported that the
choice survived a reboot. That establishes a useful Android feature on one build.
The [Calendar Max guide](https://github.com/dinewby88/SkylightMaxCalendarADB/tree/9d4acbbc2dbda3a64677f200eb19f7518e78bda8)
the owner credited concerns different hardware. Separately, the original `2AABK-150` FCC
filing links the `150-CAL` Calendar and `150-FRM` 15.6-inch photo frame, and a
[TECHO5 Panel owner](https://github.com/HuskerMinion/techo5-panel/issues/10) reported a
`D156.V1.3` 15.6-inch photo frame running stock Android 12 on RK3566. Neither account
tested Glassworks on a stock D156. We looked for separate evidence of working USB access,
a fallback launcher, board discrimination against later `AY7222A` / `RK3562` units, and a
way to recover a broken boot without relying on Android.

## What we tried

### 1. Separate the 15-inch / 15.6-inch models and hardware revisions (2026-12-31, read)

[Skylight's comparison](https://myskylight.com/pages/compare-calendars) lists the original
Calendar separately from Calendar 2 and Max. The original Calendar has 2 GB of RAM, 16 GB
of storage and a 1920 × 1080 screen; its listed dimensions convert to about
390 × 238 × 32 mm. The render estimates the active screen, bezel, corner radii and finish.

The original 2022 **FCC ID `2AABK-150`** filing (Shenzhen Chuangwei / Skyworth) covers
both the **15.6-inch WiFi Digital Photo Calendar (`150-CAL`)** and the **15.6-inch WiFi
Digital Photo Frame (`150-FRM`)**, with model documentation in the
[2AABK-150 filing](https://fcc.report/FCC-ID/2AABK-150/6074281.pdf#page=4), the
[150-CAL user manual](https://fccid.io/2AABK-150/User-Manual/User-Manual-CAL-6074303.pdf),
and the [150-FRM user manual](https://fccid.io/2AABK-150/User-Manual/User-Manual-FRM-6074304).
(In 2024, Glimpse filed a Change-in-ID under `2BF8S-150` alongside a separate `2BF8S-150-1`
family.)

**Retail SKU alone does not identify compatible hardware.** Later `150-CAL` and `150-FRM`
production units include different **`AY7222A` / Rockchip RK3562** hardware (see the
[RK3562 report below](https://github.com/wesbos/photo-frame-dashboard/issues/222), sold as
`150-CAL` with firmware `skylightOS-rk3562_15_inch-...`). Those units are out of scope and
must be rejected before any write.

A [board photo and device-tree analysis](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/hardware-research.md#L7-L47)
show a `D156-MB-D6-V02` marking in the `2AABK-150` filing and an RK3566 g10 board in an
owner's backup. The board revision of that backup is unknown. An
[independent owner](https://www.reddit.com/r/skylightcalendar/comments/1i52pfd/)
also reports RK3566, `rk30board` and `arm64-v8a`.

Observed peripherals differ across reports and are not promised uniformly:
- On the [TECHO5 Calendar unit](https://github.com/HuskerMinion/techo5/blob/81925b6ebd19fd11ac984002b5f74dfc9cf3f7a4/docs/install-skylight.md#L19-L30)
  (`150-CAL`, `D156.V1.3`), touch, speaker, Bluetooth and Wi-Fi work under Linux, and the
  author explicitly reports **no microphone**.
- On the [TECHO5 Panel photo frame unit](https://github.com/HuskerMinion/techo5-panel/issues/10)
  (reported as a 15.6-inch photo frame sold as "Skylight Plus"; **sticker SKU not confirmed**),
  Android 12 (`D156.V1.3`, API 32, RK3566, `rk356x`, 2 GB RAM, `arm64-v8a`, 1920 × 1080 at
  240 dpi, kernel `4.19.232`) advertised microphone, audio output and Wi-Fi support, and
  **did not advertise Bluetooth LE**. Its log showed `echod` opening speaker playback
  (48 kHz) and microphone capture (`capture source vr`, 16 kHz, platform AEC/AGC/NS all
  `false`), but did not verify physical microphone pickup quality, enclosure/USB port details,
  or stock `com.skylight` / `skylight.watchdog` launcher behavior.

| Report | Observations | Consequence for Kiln |
|---|---|---|
| [D156.V0.10 (Calendar)](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-d156.md#L12-L37) | Android 12, API 32, `userdebug`, `rk30board`, `rk356x`, Micro-USB debugging already on, `com.skylight`, `skylight.watchdog`, `skylight.keyboard` | Accept [Android 12 and 12L](https://developer.android.com/about/versions/12/12L/summary) (API 31 and 32) on `rk30board` + `rk356x`. Never depend on elevated ADB permissions. |
| [D156.V1.3 (Calendar, TECHO5)](https://github.com/HuskerMinion/techo5/blob/81925b6ebd19fd11ac984002b5f74dfc9cf3f7a4/docs/install-skylight.md#L27-L51) | `150-CAL`, `userdebug`, ADB available without a prompt on the reported unit; speaker/Wi-Fi/Bluetooth working under Linux, no microphone reported | Use a trusted computer. Confirm the board, platform and launcher independently. Do not promise a built-in microphone. |
| [D156.V1.3 (Photo frame, TECHO5 Panel #10)](https://github.com/HuskerMinion/techo5-panel/issues/10) | Reported 15.6" photo frame ("Skylight Plus", sticker SKU unconfirmed), `D156`, `rk356x`, RK3566, 2 GB RAM, Android 12 (API 32), `arm64-v8a`, 1080p; Android advertised mic/audio/Wi-Fi, no BLE advertised | Supports reusing the same D156 Android 12 device frame and installer. Keep Assist and Bluetooth proxy `unknown`; keep stock launcher checks fail-closed because photo frame `com.skylight` Home and watchdog behavior remain unverified. |
| [March 2025 production build (Calendar)](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-150cal-ddr-v126.md#L16-L36) | `150-CAL`, `user`, USB `2207:0007` named `D156`, initially only file transfer. [Authorized debugging later worked as shell. No separate watchdog.](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-150cal-ddr-v126.md#L104-L127) | USB suggests instructions only. An absent watchdog is valid. A disabled one stops the recipe. |
| [Later 15-inch RK3562 / AY7222A units](https://github.com/wesbos/photo-frame-dashboard/issues/222) and [Reddit RK3562 report](https://www.reddit.com/r/homeassistant/comments/1xbbvlt/skylight_calendar_15_rk3562_as_a_ha_dashboard/) | Sold under `150-CAL` / `150-FRM` SKUs with different RK3562 (`skylightOS-rk3562_15_inch-...`) / `AY7222A` hardware and firmware | Out of scope. Reject via `ro.board.platform=rk356x` and `rockchip/D156/D156:12/AndroidS/` checks before writing anything. Never apply RK3566 assumptions here. |

### 2. Look for a way back from a Home change (2026-12-31, read)

On the [Companion owner's D156](https://www.reddit.com/r/homeassistant/comments/1york8f/smart_home_hub_on_skylight/) the individual app's Home setting worked
when the combined Default apps list did not. Disabling the vendor app and watchdog left
Android stuck during startup. The owner restored both for user 0 over ADB. On another
unit, disabling the vendor app [removed its Wi-Fi networks](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-d156.md#L62-L68).
The March build's owner [saw a delay before a new Home alias was ready](https://github.com/wesbos/photo-frame-dashboard/blob/346b712b8f3c42e7407baae3c620116ebae9c85e/docs/skylight-150cal-ddr-v126.md#L123-L127).

The [recipe](../installer/src/index.ts) checks `ro.hardware=rk30board`,
`ro.board.platform=rk356x`, the `rockchip/D156/D156:12/AndroidS/` fingerprint prefix, API 31
or 32, `arm64-v8a`, owner profile (`0`), watchdog disabled state, and queries **available**
Home activities in `com.skylight` before install, update and Undo. Checking only the current
default would reject an update once Glassworks was Home. Android 12's
[package manager](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/services/core/java/com/android/server/pm/PackageManagerShellCommand.java#L1182-L1207)
can print matching components. If `com.skylight` exposes none — including on any photo
frame firmware that might use a different stock launcher package — we stop without changing
anything. The [Android installer](../../generic-android/installer/src/recipe.ts) reads back
the selected Home app, waits for a manual choice if needed, and never disables the stock
launcher.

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
24 MiB here. Neither another frame's layout nor one unit's backup is portable.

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

### 5. Exercise only the app path (2026-12-31, verified in simulation)

```sh
npm test -w @glassworks/skylight-calendar-installer
npm test -w @glassworks/kiln-app -- test/skylight-calendar.test.tsx test/picker.test.tsx
```

The [simulated Android tests](../installer/test/kiln.test.ts) passed for install, update,
manual Home selection, missing and disabled vendor packages, `D156.V1.3` photo frame and
March 2025 Calendar builds, `RK3562` / `AY7222A` negative cases, wrong builds, failed reads
and repeated Undo. Refused runs issued no writes. The
[screen tests](../../../kiln/apps/kiln/test/skylight-calendar.test.tsx) checked the
SKU/board warning, access instructions and unconfirmed Home path. The simulated
`com.skylight/.Home` is a fixture. The real component name on both `150-CAL` and `150-FRM`
stock builds is still unverified on physical hardware.

## Result

**The app-only device frame is an unverified alpha covering both original `150-CAL`
Calendar 15 and `150-FRM` 15.6-inch photo frame units on the RK3566 D156 board.** The
strongest evidence favors testing RK3566 D156 units first, while failing closed on later
`AY7222A` / `RK3562` units that reuse the same retail SKUs. The reports cover separate
units and firmware builds. No single record establishes a working Glassworks install,
agent, silent updates or verified stock restore on the same device.

## How to reproduce

On an owner's D156 (Calendar 15 or 15.6-inch photo frame) with
[USB debugging already authorized](https://developer.android.com/tools/adb), connect only
that Skylight. These commands are read-only. Nothing needs undoing. Keep the output local
and share only redacted results. Never post a complete property dump.

```sh
adb get-state
adb shell getprop ro.hardware
adb shell getprop ro.board.platform
adb shell getprop ro.build.fingerprint
adb shell getprop ro.build.version.sdk
adb shell getprop ro.product.cpu.abilist
adb shell am get-current-user
adb shell cmd package query-activities --components --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME -c android.intent.category.DEFAULT -p com.skylight
adb shell pm list packages -d --user 0 skylight.watchdog
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
```

Expect `device`, `rk30board`, `rk356x`, a fingerprint starting with
`rockchip/D156/D156:12/AndroidS/`, API 31 or 32, `arm64-v8a` in the ABI list and user 0.
The Home query must list a `com.skylight/` component. The disabled-package query should
succeed with no output. The last command reports the current choice. It may be a chooser.
If a check fails, stop. No installation or reboot is required to collect this evidence.

For an approved app test, close the ADB client and release the USB interface before
opening Kiln. [Install and Undo](../README.md#install) change app storage, grants and
Home selection. Check the default and Wi-Fi after each restart. Undo removes Glassworks
and its data. Choose Skylight again if prompted.

## Open questions

1. Which stock `150-CAL` and `150-FRM` D156 builds pass the `com.skylight` Home query?
   Does `150-FRM` photo frame firmware use the same `com.skylight` package and optional
   `skylight.watchdog`, or a different launcher package? Does the watchdog ever reclaim
   Home after startup or an update? Test install, restart, app update, Undo and another
   restart on both a Calendar and a photo frame. Check Wi-Fi, touch, audio, microphone
   presence/pickup, WebView latency, Bluetooth LE and the physical USB connector on photo
   frame units.
2. Which sticker SKUs and FCC IDs (`2AABK-150`, `2BF8S-150`) appear on `D156.V1.3` photo
   frames in the field? The TECHO5 Panel #10 owner did not confirm a sticker SKU.
3. Can a user reach a recovery path independently of Android on that exact board? Following
   the [bring-up guide](../../../docs/research/bringup.md), first test read-only recovery
   and prefer RAM-only experiments. Require a matching partition table, two complete
   non-filler reads and private, hashed stock backups before any persistent test.
4. Does the device permit a minimal boot change under its existing verification policy?
   Stop on an incompatible or locked build. Verify every write by full read-back, including
   restoration of the unit's own original bytes. Demonstrate stock startup and normal
   Skylight operation after restore. Keep firmware and device-specific data out of the repo.
5. Can a [frame agent](../../../docs/frame-agent.md) start reliably and complete a silent
   update? A full-frame PR needs real-panel results for installation, failure recovery,
   reboot, update and Undo. The device frame supplies no loader or partition writer.
