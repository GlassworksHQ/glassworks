---
topic: hardware
evidence: read
---

# SONOFF NSPanel Pro 120 hardware and bench log

**Bench status (2026-12-11).** One unit entered Loader over internal micro-USB. Two full
eMMC reads matched, and the owner confirmed that U-Boot Copy A was restored. The full
capture predates that restore. Keep the original stock capture with it. The earlier
[bring-up plan](../../../docs/research/bringup.md) and public research below give context
for the [bench log](#bench-log).

Device: SONOFF NSPanel Pro 120 (`NSPanel120PW` white, `NSPanel120PB` dark grey; FCC ID
`2APN5PANELPRO120`, IC `29127-PANELPRO120`). Tools for the bench:
[`tools/nspanel-pro/recon.sh`](../../../tools/nspanel-pro/recon.sh) (macOS, Linux) or
[`recon.ps1`](../../../tools/nspanel-pro/recon.ps1) (Windows PowerShell 5.1+, same modes and output; both send
the same [`panel/*.sh`](../../../tools/nspanel-pro/panel) commands), `adb`, `fastboot`, `rkdeveloptool`.

## Bench photo

[![NSPanel Pro 120 V1.2 board with the internal USB cable at bottom center, six pads at lower left and three pads beside the shield](board-v1-2.webp)](board-v1-2.webp)

*Owner-supplied photo, identifying marks redacted. Directions follow the photo with USB at the bottom.*

The board reads `NSPANEL PRO 120-V1.2`, dated 2024-09-27. The FCC sample below is V1.1.
On V1.2 the six pads at lower left are visible with the board seated. The row nearest
the bottom edge reads `UBOOT`, `RST`, `GND` from left to right. The three pads to the
right of the shield are labeled `TX2`, `RX2` and `GND`. The labels are visible in the
photo. Signal order, voltage and console output remain untested.

The owner's marked-up photo also circles **four back-cover screws** aligned with the brass inserts (2026-12-11).
The [recovery drawing](../design/recovery.json) uses them, then the case's clips, before the pads and the
internal micro-USB.

## Question

Can the NSPanel Pro 120 run Glassworks, and which kind of frame should it be? What do we check first
when it arrives, in what order, so the first session ends with a byte-exact backup and a known way
back before anything is written?

## How we got here

The 120 is the larger sibling of the 86-type NSPanel Pro (PX30, 480×480). Most community work targets
the 86, so each 86 fact below is a lead for the 120, not a fact about it. Two sources separate the
models: Sonoff's manual and a community hardware page that has read both over `adb`.

The finding that shapes the whole plan: the community page reports the stock image as a **`userdebug`
build with test keys** (`ro.debuggable=1`), where `adb root` works with no exploit. If that holds on the
120, the backup needs no recovery mode at all (`dd` from `/dev/block/by-name` as root, read-only on the
panel), and a persistent Magisk `boot` can be written and read back from Android. The Rockchip Loader
then becomes the safety net, proven *before* the first write, rather than the way in.

The catch is how `adb` gets switched on. On the firmware Sonoff ships now, the documented way is the
eWeLink app (tap *Device ID* repeatedly) and an agreement that, per the community, **can't be reverted
and ends official updates**. If that flag lives in Sonoff's cloud, restoring every partition wouldn't
bring the updates back. The maintainer wants this panel returnable to stock *with* Sonoff's updates
(2026-12-11), so the plan avoids that unlock and goes in through the internal micro-USB instead (see
[Keeping Sonoff's updates](#keeping-sonoffs-updates)).

## What the sources say

| Fact | Value | Source | Confidence |
|---|---|---|---|
| SoC | Rockchip **RK3326-S**, 4× Cortex-A35 (408 MHz idle, 1.512 GHz max), Mali-G31 MP2 | Manual; panel-assistant.io | read |
| Platform props | `ro.board.platform=rk3326`, device tree `rockchip,px30`; `ro.product.model/device/name = px30_evb` on **both** 86 and 120 | panel-assistant.io | read |
| RAM / storage | 2 GB DDR3 (~1960 MB usable), 8 GB eMMC 5.1, `/data` ~3.5 GB | panel-assistant.io; seaky #137 | read |
| Android | 8.1 (API 27), `arm64-v8a`, `userdebug`, test keys, `ro.debuggable=1` | panel-assistant.io | read |
| Display | 4.7″ 750×1334, **native portrait**, 240 dpi (override 250); firmware offers landscape | Manual; panel-assistant.io | read |
| Firmware strings | `ro.product.version` = `NSPanel120P_x.y.z`; OTA channel `nspanel-pro-ver120`; full ROM `SN_3326S_750X1334_…` | panel-assistant.io | read |
| Zigbee | EFR32MG21, EZSP v8 (NCP, not the S1's multi-PAN RCP), on UART `/dev/ttyS5`; host `/vendor/bin/siliconlabs_host/zgateway`, kept alive by `guard_process.sh`; anonymous mosquitto on `127.0.0.1:1883` | panel-assistant.io (86 data) | read, 86 only |
| Sensors | Sensortek STK3A5x light + proximity at I²C `2-0046` (alt. STK3x3x at `2-0047`), accelerometer; proximity is **binary** on the 120 through 4.0.12; no temperature or humidity | panel-assistant.io; manual | read |
| Audio | 1 W speaker, two digital mics | Manual | read |
| Radios | Wi-Fi 2.4 GHz b/g/n, Bluetooth, Zigbee 3.0; Matter bridge/controller in recent firmware | Manual; retailers | read |
| PMIC / touch | RK809 at `0-0020` (a Rockchip `RK809-5` is on the board); CST226/CST226SE touch | panel-assistant.io; FCC photos | read |
| Main board | Silkscreen `NSPANEL PRO 120-V1.1`. SoC marked `RK3326-S` under the shield, one CXMT DRAM package (`CXDB4CBAM-MK-A`), Samsung eMMC `KLM8G1GETF-B041` (8 GB, eMMC 5.1) on the back | FCC photos | read |
| Wi-Fi / BT | Realtek `RTL8723DS` module (SDIO Wi-Fi, UART Bluetooth), on-board antenna | FCC photos | read |
| Zigbee module | `SM-044 V1.1` module with an EFR32**MG21**, its own antenna; `D0`/`GND` pads beside it | FCC photos | read |
| USB | **Internal only:** a micro-USB socket (`USB`) on the main board's edge, with `DM`/`VCC` pads next to it. Nothing reaches the outside of the case | FCC photos | read |
| Board pads | Back of the main board (the side facing the display): **`UBOOT`, `RST`, `GND`**, plus `VCC`/`GND`, `RL1`–`RL4`, `TE`. No pads labelled TX/RX in the photos | FCC photos | read |
| Power and relays | Mains goes to a separate power board, `YX-02 T5 3CH POWER V1.0.1`, with `L`, `N` and `CH1`–`CH3` tabs and a 2×4 connector to the main board. Its relay footprints `K1`–`K3` are **empty** in the FCC sample and `CH3` is bare: a board shared with a relay model. The main board still routes `RL1`–`RL4` | FCC photos | read |
| WebView | `com.android.webview` 107 on 86 firmware 3.5.1 (too old for HA; irrelevant to us, the app ships GeckoView) | panel-assistant.io | read |
| Geekbench 4 | CPU 396 / 1058, GPU 954 (86P: 452 / 1306, 1005) | seaky #137 | read |
| Vendor launcher | `com.eWeLinkNSPro.dev`, `com.eWeLinkControlPanel` | panel-assistant.io | read |
| Kiosk trap | "If the factory application is not running, the device may enter deep sleep"; AOSP build "does not support wake functionality" | seaky README | read |

### Turning `adb` on, by firmware

| Firmware | Route (community-reported) |
|---|---|
| < 1.3.2 | Case open, internal OTG USB port |
| 1.3.2+ | eWeLink app → *Device Settings* → tap **Device ID** about eight times → accept the ADB agreement (irreversible; ends official OTA) |
| 1.4+ (developer menu gone) | Power-cycle five times during the Sonoff boot animation to open a recovery window, `adb install` a small launcher, set it as home, then *Build number* × 7 → USB debugging |

Which route the shipping 4.x firmware takes on a 120 is the first open question. Note the version on
the box and on first boot before connecting it to Wi-Fi (an OTA may land during setup).

### Firmware to know about

- **3.8.0 (120P):** a watchdog bug (recursive `LD_LIBRARY_PATH`) pins a core and kills `zgateway`.
- **4.0.12:** the community's conservative full-ROM pin.
- **4.5.1 / 4.5.2:** restart loops every 10–60 min reported.
- **4.6.0:** adds a local web portal (`nspanelpro.local`).

## Viability

Against the playbook's [Phase 0 table](../../../docs/research/bringup.md#phase-0--pre-hardware-viability-and-public-recon-before-buying-or-plugging-in):

| Signal | Reading |
|---|---|
| Rockchip, Android 8+, 2 GB RAM | yes (RK3326-S, 8.1, 2 GB) |
| Open `adb` | yes, behind the eWeLink unlock; `userdebug` + `adb root` reported |
| External-button USB loader | no: the only USB is the internal micro-USB, so Loader means opening the case. `UBOOT`/`RST`/`GND` pads are the likely cold route; `adb reboot loader` the likely warm one |
| Known secure boot | none reported; a `userdebug` test-keys build makes enforced AVB unlikely, to verify |

**Call: high, `full` frame.** Fallback if the boot chain turns out signed: a `device` frame on the
generic app (Android 8.1 runs standard Glassworks, not the legacy build).

**The install route.** With no outside USB port, a Kiln install over WebUSB means opening the case,
as the S1's FEL does. The no-disassembly alternative, network `adb` after the eWeLink unlock, is
reported to end Sonoff's updates for good, which the maintainer wants to avoid, and WebUSB can't reach
it from a browser anyway. So case-open USB is the default route unless day 1 finds a better one.

**Performance caveat.** Four A35 cores (Geekbench 4 single-core ~400) and 2 GB, which the community names as the binding limit. Expect a
low Clarity grade on the web engine; Vitro is where this panel earns its place. The roadmap already
files it as a "light dashboards" device.

**Reuse from earlier frames.** Rockchip RockUSB transport (`kiln/packages/rockusb`), arm64 Magisk patch
(`abi: 'arm64-v8a'`), RSCE splash support in `@glassworks/bootpatch`, the Shelly XL's ADB hardening,
and potentially the S1's coordinator interface. See [radio support](#radio-support).

## Radio support

**Read on the 120.** The [V1.2 photo](#bench-photo) shows an SM-044 V1.1 module. The FCC
sample identifies an EFR32MG21. The 3.7.0 device tree and `zgateway` point to UART5
(`/dev/ttyS5`). Whether the labeled TX2/RX2 pads connect to UART5 is untested. The EZSP v8 report
above is for the 86. Neither the module marking nor the serial path identifies the
protocol running on this unit.

**Next stock check.** Record only the serial owner, baud rate, flow control, protocol
and version from stock startup diagnostics if available. Leave Sonoff's root service
and reboot-counter handling intact. Keep network identifiers and raw logs private.

**First candidate, untested.** If the 120 reports a compatible EZSP network coprocessor,
start with the Zigbee coordinator role for ZHA. Before ZHA forms or takes over a network on the radio, back up
SONOFF's network from the radio itself (it lives on the EFR32, not in the eMMC backup) and prove it restores; until
then, only read-only diagnostics. Verify exclusive serial ownership, recovery after a disconnect and a return to the
stock service across a reboot.
The [S1 radio](../../aqara-s1-plus/docs/radio.md) uses a different transport. Its
stack selector and router mode assume specific host software and protocol versions.
Limit setup, Home Assistant options and stored mode requests to roles verified on this frame.

**Stock 4.x (2026-12-15):** no `zgateway`; SONOFF's app runs the Zigbee stack, and the radio reports EZSP v14 /
EmberZNet 8.0.2. The radio firmware, its UART pins and what Thread would take are in [firmware-4x.md](firmware-4x.md).

**Thread was unverified at this point; it has since been tested on a panel, forwarding included
([radio.md](../docs/radio.md)).** A Matter bridge alone says nothing about the radio's
Thread interface. Require evidence of compatible firmware and host transport before
offering either Thread role. The Android eMMC capture does not establish a recovery
path for the radio's own firmware or network state. No radio writes were performed.

## Keeping Sonoff's updates

Everything on day 1 has to leave the panel able to take Sonoff's next update. That rules some things
out and orders the rest:

- **Don't accept the eWeLink developer agreement.** It's the one step reported as permanent, and it
  may be recorded server-side, where no restore reaches it. Network `adb` through it is the last
  resort, and only with the owner's go-ahead.
- **Read before anything else.** USB `adb`, `adb root` (a runtime switch a reboot clears) and
  RockUSB reads change nothing on the panel. They come first, and the full backup is the gate for
  everything after.
- **Install Glassworks only onto a backed-up panel, and restore before taking an update.** Undo is
  the stock `boot` (and anything else written) from the backup, verified by read-back, and every
  partition compared with the backup's SHA-256. Then Sonoff's OTA sees the image it shipped. A patched
  `boot` won't take a Sonoff update cleanly, so Glassworks and Sonoff updates are either/or at any
  one time, never both.
- **Keep Sonoff's cloud out of it.** First boot offline; don't add the panel to an eWeLink account
  until the backup exists. Joining eWeLink later, to take updates, is then the owner's choice.
- **Watch for updates closing doors.** If a Sonoff update turns off USB `adb` or adds signed boot, the
  backup from day 1 still restores the old firmware, but newer firmware may not be patchable. Record
  each firmware version's posture when it changes.

## Entry points, ranked for day 1

1. **USB `adb` through the internal micro-USB** (case open, read-only first). The community's route
   on firmware before 1.3.2, and the one that doesn't touch eWeLink. A `userdebug` build may well
   start `adbd` on USB by default; if `adb devices` shows it, `adb root` gives identity, every node,
   and a full partition backup with `dd`. Check first whether that socket alone powers the board,
   with the mains disconnected.
2. **Rockchip Loader via `adb reboot loader`** (warm, RAM-only, untested), over the same cable.
   Expected USB id `2207:330d` (RK3326/PX30 Loader and MaskROM share it; `rkdeveloptool` tells them
   apart). Prove `ld`/`rid`/`rfi`/`ppt` and a plain `rkdeveloptool rd` back to Android *before* any
   write. Probe the 32 MiB `0xCC` read wall Shelly's U-Boot had; this U-Boot may not have it.
3. **The `UBOOT` pad** (cold; enters Loader, verified 2026-12-11), if USB `adb` doesn't answer. On Rockchip boards a pad like
   this is usually the recovery key: held to `GND` while the board powers up, U-Boot enters Loader,
   and RockUSB can then read the whole eMMC with nothing running from it. See the [V1.2 board photo](#bench-photo) for the pad location. A full backup over Loader needs a read
   loop beyond `recon.sh rockusb` (which reads only the first sectors and the 32 MiB probe).
4. **Debug UART** (watch-only). The [V1.2 board](#bench-photo) has UART labels absent from the FCC photos.
   The device tree selects UART2 at **1500000** baud. Confirm the signal voltage independently.
5. **Network `adb` after the eWeLink unlock** (last resort, owner's call). Reported to end Sonoff's
   updates permanently. If it's ever used: an isolated bench network only, since it's a root shell
   open to the whole LAN on port 5555.
6. **Not attempted:** a cold MaskROM short on the eMMC clock (rule 1), warm MaskROM (`rkdeveloptool rd 3`,
   which wedged USB on the RK3566), and anything touching the vendor cloud.

## Day-1 runbook

Each step says what it touches. Stop at the first surprise and write it down. Steps 1–9 change nothing
on the panel.

1. **Unbox and record** (no power): box firmware sticker, model, revision. Photos of the back and
   terminals: `L`/`N` only, or `CH` outputs too (the FCC sample had no relays fitted)? Redact the
   serial and MAC labels in any photo you keep.
2. **First boot, sealed and offline**, on mains through its own power board (a fused bench lead and an
   enclosure, never live terminals on an open desk). Don't join Wi-Fi or eWeLink. Note the firmware
   version in its settings, then power off and **unplug the mains**.
3. **Open the case** (spudgers; the back cover clips off, the main board sits behind it). Photograph
   the board before touching anything. The power board stays disconnected from now on.
4. **Power from the micro-USB alone**, from a current-limited 5 V port or supply. If it doesn't boot
   without the mains board, stop: a low-voltage feed into the 2×4 connector needs measuring first,
   and nothing gets done on an open board with live mains attached.
5. **`tools/nspanel-pro/recon.sh usb`** (or `recon.ps1 usb`; read-only). Does it enumerate as `adb`
   (Google `18d1`), as a Rockchip device (`2207`), or not at all?
6. **If `adb` answers: `recon.sh adb`** (read-only). Then answer, in this order:
   - `ro.build.type`, `ro.debuggable`, `ro.adb.secure`, SELinux, `ro.boot.verifiedbootstate`,
     `ro.boot.flash.locked`, `ro.build.system_root_image`, `ro.treble.enabled`.
   - The partition list: is it Rockchip's Android 8.1 layout (`uboot`, `trust`, `misc`, `resource`,
     `kernel`, `boot`, `recovery`, `backup`, `security`, `system`, `vendor`, `oem`, …) with the kernel
     outside `boot`? That decides how Magisk patches it, and where the splash lives (`resource`).
   - `ro.product.version` and display metrics (the frame match: `Build.DEVICE` is `px30_evb`, shared
     with other RK3326 boards, so it can't identify the panel alone).
   - Listeners: `5555` (network adb), `1883` (mosquitto), anything on `0.0.0.0`.
   - Zigbee tty and its owner, `zgateway` and `guard_process.sh`; relays or GPIO switches.
7. **`adb root`, then `recon.sh backup`** (read-only on the panel, writes the host). Every partition
   but `userdata` and `cache`, SHA-256 on host and panel, the boot chain read twice. Copy it to the
   off-repo archive before anything else happens. This backup is what "undo" restores, every time.
8. **Offline, on the host:** unpack `boot` (header version, kernel inside or not, ramdisk ABI, single-
   or two-stage init), `vbmeta` flags if present, `resource` (RSCE logos), `uboot` DTB keys (is
   `UBOOT` the recovery key?), the eWeLink APKs' `AndroidManifest`s (jadx, local only). Nothing
   extracted is committed.
9. **Prove the way back:** `adb reboot loader` → `recon.sh rockusb` → `rkdeveloptool rd` → Android
   boots. Only once that round trip works twice does any write get planned.
10. **If `adb` didn't answer in step 5:** Loader through the `UBOOT` pad instead (entry point 3), a
    read-only backup over RockUSB, and the same offline reading. Network `adb` stays off the table
    unless the owner decides otherwise.
11. **Leave the panel** on stock, never added to eWeLink, case closed. Record its state in this note.

What day 1 doesn't do: write `boot`, remount `system`, push `su`, disable eWeLink packages (the
community warns the panel may deep-sleep without the factory app; that's a day-2 experiment, with a
kiosk running), or accept the eWeLink developer agreement.

## Decisions before the unit arrives

- **Keep Sonoff's updates possible** (maintainer, 2026-12-11): no eWeLink developer agreement; the
  internal micro-USB and Loader are the way in; restore to the byte-exact backup before any Sonoff
  update. For Kiln, that points at a case-open USB install (like the S1's FEL) as the default route.
- **Firmware pin.** Keep whatever ships (and record it). Taking Sonoff's update before day 1 is fine
  too, as long as the version is written down first; just know a newer version may close USB `adb`.
- **Frame id:** `sonoff-nspanel-pro-120` (ids never change once Kiln routes use them).

## Bench kit

- A micro-USB to USB-A data cable (the board's only USB socket is internal micro-USB) and a powered hub.
- Mains: a fused bench lead and an enclosure for a wall panel on the desk. A current-limited 5 V
  supply, to test whether the micro-USB alone powers the board.
- Plastic spudgers for the case; the main board's back (pads, eMMC) faces the display.
- `adb`, `fastboot`, `rkdeveloptool` (1.3, as used for the Shelly XL), `jadx`, `dtc`, `xxd`.
- On Windows: platform-tools on `PATH`; for Loader, a libusb build of `rkdeveloptool` with WinUSB bound to
  `2207:330d` through Zadig (that replaces Rockchip's driver, so RKDevTool stops seeing the panel until it's rolled
  back). `recon.ps1 usb` prints which driver each interface has.
- ESP32-S3 UART bridge at 1500000 baud and fine probes, only if USB and Loader both fail.
- Spare storage for the backup (~8 GB eMMC minus `userdata`, likely under 4 GB).

## Bench log

### 2026-12-11: first unit, Windows host, case open, powered from the internal micro-USB

1. **Normal boot, USB: file transfer only** (verified). Windows saw one interface, `2207:0001`
   `px30_evb`, on the MTP driver (`WUDFWpdMtp`). No `adb` interface, `adb devices` empty.
2. **Five power cycles during the boot animation** (verified, with a caution). The panel came up in
   recovery with `adb` (`2207:0011`, `MI_00` ADB on WinUSB, `MI_01` MTP), then showed *Installing
   system update*, and rebooted by itself. Community reports call this Sonoff's **Update Firmware
   Protect Mechanism**: it factory-resets the panel and reinstalls the firmware kept in the
   `recovery`/`backup` partitions ([eWeLink forum](https://forum.ewelink.cc/t/bricked-my-nspanel-pro/16886),
   users, not Sonoff). So each pass is a factory reset plus a reinstall we can't watch: **not a probe
   to repeat.** Normal Android afterwards still had no `adb`.
3. **What recovery's `adb` gives** (verified, read with shell built-ins):
   - `uid=2000` (shell), not root; `sys.rkadb.root=0`. Reading `/dev/block/mmcblk1p1` and
     `/tmp/recovery.log`: *Permission denied*. So no backup from recovery as it stands.
   - Tools: `/system/bin/sh` and `/system/bin/busybox` only (no toybox `ls`, `id`, `mount`).
   - Props: `ro.product.version=NSPanel120P_3.7.0` (the firmware the protect mechanism installs, built
     2024-12-09), `ro.build.type=userdebug`, `ro.build.tags=test-keys`, `ro.debuggable=1`,
     `ro.secure=1`, `ro.adb.secure=0`, `persist.sys.usb.config=adb`, `ro.treble.enabled=true`,
     `ro.board.platform=rk3326`, device `px30_evb`, `service.adb.tcp.port=5555` (network `adb`
     wherever `adbd` runs), `persist.sys.timezone=Asia/Shanghai`.
   - eMMC `mmcblk1` (`ff390000.dwmmc`), 7,634,944 KiB, 20 GPT partitions: `uboot` 4M, `trust` 4M,
     `misc` 4M, `resource` 16M, `kernel` 32M, `boot` 32M, `recovery` 64M, `backup` 112M, `security`
     4M, `cache` 384M, `system` 1.5G, `metadata` 16M, `vendor` 384M, `oem` 256M, `frp` 512K,
     `smatek` 16M, `keypart` 256K, `STSN` 256K, `stback` 1G, `userdata` 3.5G. The same names as a
     published dump of an NSPanel Pro (86) ([gangsto.org](https://www.gangsto.org/posts/sonoff-nspanel-pro/)),
     a Smatek board. `keypart`, `STSN`, `stback`, `smatek`, `security` and `frp` are likely unit-unique:
     local only.
   - The kernel sits in its own `kernel` partition, outside `boot` (Rockchip's Android 8.1 layout).

**What this changes.** Without root in recovery and without `adb` in Android, Loader is the way to the
backup. Public reports support it: on the 86, holding the board's **BOOT** key while plugging in USB
gives `2207:330d` Loader through the vendor U-Boot, and `rkdeveloptool rl` read the whole eMMC at
12.6 MiB/s with no read cap ([gangsto.org](https://www.gangsto.org/posts/sonoff-nspanel-pro/)). The
BOOT key is a SARADC input idling near full scale (1018–1020 of 1023) that U-Boot treats as pressed
at ≤ 100 ([wallview #133](https://github.com/bzumik1/wallview/issues/133)). The 120's `UBOOT` pad is very
likely the same key without a button fitted.

4. **The `UBOOT` pad enters Loader on the 120** (verified 2026-12-11). Main
   board out, powered only from the micro-USB, `UBOOT` bridged to the neighbouring `GND` with
   tweezers while plugging in, held 3–5 s: Windows saw `2207:330d` *USB download gadget* (the vendor
   U-Boot's RockUSB), screen black. Unplugging returns to normal boot. Nothing was written. The pad
   wasn't measured first (no meter to hand).
5. **Backup over Loader** uses [`tools/nspanel-pro/rockusb-backup`](../../../tools/nspanel-pro/rockusb-backup/rockusb-backup.html):
   one page built on Kiln's `@glassworks/rockusb`, opened from disk in Chrome or Edge, that streams
   the whole eMMC to a file with read commands only (checked against the simulated Loader:
   `node --experimental-transform-types tools/nspanel-pro/rockusb-backup/backup.test.ts`). On Windows
   it needs WinUSB bound to `2207:330d` (Zadig), not Rockchip's driver.
6. **Sonoff's U-Boot answers `TEST_UNIT_READY` (`0x00`) with a nonzero CSW residue** (verified
   2026-12-11: `0x06000000`), which `@glassworks/rockusb` rejects as an error. Shelly's U-Boot sends 0.
   The backup page skips that command. A Kiln recipe for this frame will need the library to accept a
   residue on `TEST_UNIT_READY`, after checking what Rockchip's tools do with it (read as progress?).
7. **Loader facts over WebUSB** (verified 2026-12-11): chip `3326`, 15,269,888 sectors (7,456 MiB),
   GPT read cleanly and matches step 3. **Reads past 32 MiB come back as all `0xCC`**: the same read
   wall as Shelly's U-Boot. A 2023 dump of an 86 read the whole chip with no wall, so Sonoff's
   U-Boot most likely added it later (read, inferred). Next: read everything below the wall, then
   study `uboot` offline for a Copy-A-only patch like the Shelly's, or a RAM-only route.
8. **Everything below the wall, read twice, identical** (verified 2026-12-11, 32 MiB, kept off-repo).
   Read offline from that dump:
   - **Boot chain:** Rockchip's legacy one, not SPL + FIT. LBA 64 holds an RC4-scrambled IDB
     (`RK28` at LBA 65: DDR init + miniloader); `trust` is a `BL3X` image; `resource` is `RSCE`.
   - **`uboot` holds two `LOADER  ` (second-loader) images**, Copy A at LBA 16384 and Copy B at LBA
     20480, byte-identical: U-Boot 2017.09 built 2024-12-09, 949,408 bytes, load address `0x200000`.
   - **Unsigned:** `signTag = 0`, no RSA. Integrity only: `hash_len = 32`, the hash is **SHA-256 of
     the payload followed by `load_addr`, `load_size`, `hash_len` (LE u32 each)**, and `crc32` is
     **Rockchip's CRC-32: polynomial `0x04C10DB7`, MSB-first, init 0, no final XOR**. Both reproduce
     the stored values exactly, and re-sealing the stock copy gives the stock copy byte for byte.
   - **The 32 MiB guard is the Shelly's exact pattern, once:** payload offset `0xe9b4` (59828):
     `cmp x4, #16, lsl #12` / `b.ls #40` / `mov w1, #0xcc` (fill). `b.ls #40` (`0x54000149`) →
     `b #40` (`0x1400000a`) always takes the real read. The `BOOT_LOADER` (`0x5242c301`) compare is
     also there (payload `0x297c`), not needed while the `UBOOT` pad works.
   - **A patched Copy A built offline** (re-sealed with the new SHA-256 and CRC) differs from stock in
     exactly three places: header `0x18`–`0x1b` (CRC), `0x20`–`0x3f` (SHA-256), and the one
     instruction at `0xf1b4`. Checked with `llvm-mc` before and after. Not written to the panel.

   **Plan, pending the maintainer's OK to write:** write the patched Copy A only (Copy B untouched,
   the stock copy kept from the dump), verify by read-back, re-enter Loader with the `UBOOT` pad, read
   the whole eMMC twice, then write stock Copy A back and verify it, so the panel ends byte-identical
   to stock. Open question for the risk: this miniloader's fallback to Copy B on a bad hash is
   Rockchip's design (why `uboot.img` carries copies) but untested here; a U-Boot that passes its
   checks and then misbehaves wouldn't fall back, and the one-instruction change is what keeps that
   risk small.
9. **The patch page** ([`uboot-patch.html`](../../../tools/nspanel-pro/rockusb-backup/uboot-patch.html),
   logic in `uboot.ts`): refuses unless both copies parse, their seals verify, the payload's header
   SHA-256 is the pinned stock one above, and the guard occurs once; writes only the changed sectors
   of Copy A (sector 120, then the header, sector 0, last), each read back, then re-reads all of Copy
   A; restore rebuilds Copy A from Copy B. Checked off-device (`uboot.test.ts`, 11 checks, synthetic
   U-Boot) and against the real dump in the simulator: the page's patched Copy A equals the one built
   independently in step 8, and restore returns the first 32 MiB byte-identical to the dump.
   `serve.ps1` serves both pages on `http://localhost:8123` for the full backup's save dialog.
10. **Patched Copy A on the panel, then Loader again: the read wall is gone** (verified 2026-12-11).
    The page patched Copy A (two sectors, read back); after unplugging and re-entering Loader with
    the `UBOOT` pad, the backup page reported real data past 32 MiB. So the miniloader accepted the
    re-sealed Copy A (SHA-256 + Rockchip CRC-32 as computed here) and booted it. Copy B was not
    written.
11. **The whole eMMC read twice (identical), then Copy A restored to stock** (2026-12-11; restore
    confirmed by the owner). The panel is back to byte-identical stock U-Boot.

### 2026-12-11: the whole eMMC, read offline

The full image (7,818,182,656 bytes, read over RockUSB with Copy A patched, twice, identical) was
read offline, read-only, and kept off-repo. No sector anywhere is all `0xCC`. Primary and backup GPT
both pass their CRCs. Unit-unique partitions (`keypart`, `STSN`, `stback`, `smatek`, `security`,
`frp`, vendor storage below LBA 16384) were only checked for being blank. Evidence is per item:
*verified* (in the bytes) or *read* (from a file or string).

- **U-Boot copies** (verified): Copy A patched, Copy B stock, differing in exactly the 39 bytes
  expected (CRC, SHA-256, the one instruction).
- **IDB** (verified): five copies (LBA 64, 1088, 2112, 3136, 4160); header RC4-scrambled with
  Rockchip's public key, blobs in clear. DDR init `V2.07 20220531` (10,240 B), miniloader `1.35`
  (163,840 B, 2022-01-17).
- **`trust`** (verified): `BL3X`, unsigned (RSA fields zero, SHA-256 per component), two 2 MiB copies.
  BL31 `v2.3-380-g244acd212` (2022-06-08), OP-TEE `3.3.0-146` (2022-01-08).
- **`boot`** (verified): `ANDROID!` header v0, page 2048, carrying the kernel (identical to the
  `kernel` partition's payload), a gzip ramdisk, and the whole `RSCE` resource as its second stage.
  cmdline `buildvariant=userdebug`. Stock `boot` SHA-256 starts `15e40ac06857f911` (the image's first
  24,616,960 bytes are data, the rest zero). The header `id` isn't a plain SHA-1 of the parts and
  nothing in U-Boot checks it (read).
- **Ramdisk** (verified): a classic 8.1 rootfs, not system-as-root, single-stage arm64 `/init`,
  split SELinux policy on `/system` and `/vendor`. The kernel has `CONFIG_RD_GZIP` and not `RD_LZ4`,
  so a patched ramdisk stays gzip. `fstab.rk30board` and the device tree's early-mount fstab carry no
  `verify`, `avb`, `forceencrypt` or `fileencryption`; `/data` is unencrypted ext4.
- **No verified boot** (verified): no `AVBf` footer, no `AVB0`, no vbmeta partition. The cmdline
  says `androidboot.veritymode=enforcing` and the kernel has dm-verity, but no partition asks for it.
- **SELinux permissive** (verified): `androidboot.selinux=permissive` in the device tree's bootargs
  and added by U-Boot; kernel `SECURITY_SELINUX_DEVELOP=y`.
- **Kernel** (verified): Linux 4.4.138 (2024-12-09), arm64; modules unsigned; no overlayfs.
- **`resource`** (verified): `RSCE` with `rk-kernel.dtb`, `logo.bmp` (750×1334, 8 bpp, BI_RGB,
  uncompressed, bottom-up), `logo1/2/3.bmp`, and seven 220×110 RLE8 battery images. No
  `logo_kernel.bmp`. U-Boot's splash is `logo.bmp`, `logo,mode = "center"`. Unlike the Shelly XL's
  (RLE8), this one is uncompressed.
- **Device tree** (verified): `rockchip,px30-evb-ddr3-v10`; DSI panel 750×1334, no rotation
  (`ro.sf.hwrotation=0`, density 240). `adc-keys` on SARADC channel 2, 1.8 V idle: `vol-up` at
  17 mV, i.e. a short to ground, which is what bridging `UBOOT` to `GND` does (read). Debug console:
  `fiq-debugger` on UART2 (`0xff160000`) at 1,500,000 baud. Zigbee on uart5 (`ttyS5`, `zgateway`
  opens it, verified string). Bluetooth on uart1, described for an **AIC8800** Wi-Fi/BT combo, where
  the FCC photos show an RTL8723DS module: the unit's own chip is still to confirm (`dmesg`). RK809
  PMIC and codec. USB `dwc2`, `dr_mode = "otg"`.
- **`recovery`** (verified): `ANDROID!` v0, same kernel and second stage, its own ramdisk with
  `ro.adb.secure=0`, `ro.debuggable=1`, and `adbd` running as root. Its `recovery.fstab` mounts
  `stback` as ext4 at `/smatekback`.
- **Sonoff's "Update Firmware Protect"** (read, from strings in U-Boot, `/sbin/recovery` and
  `/system`): U-Boot counts reboots in Rockchip vendor storage and passes `smatekrepair=<n>` on the
  cmdline; recovery then installs **`/smatekback/update.zip`** from `stback`, through Rockchip's
  `rkupdate`, which can also rewrite the IDB, the loader and `uboot`. Android clears the counter on
  a normal boot (`rootsudaemon.sh` runs `clean_vendor_storage`). Five boots that never reach
  Sonoff's `rootservice` can trigger a reinstall, consistent with the bench log. `backup` (112 MiB) is all
  zeros. A second path (`storage_detection.sh`) writes `--wipe_data` if `/data` has under 100 MB free
  and boot hasn't completed after 180 s.
- **`install-recovery.sh`** (verified): rebuilds `recovery` from stock `boot` plus
  `/system/recovery-from-boot.p` when `recovery` doesn't match. With a patched `boot` the source check
  fails and recovery is left alone.
- **Stock is already rooted, and remote-reachable** (verified unless noted):
  - `rootservice` runs `rootsudaemon.sh` as root: a SuperSU `daemonsu --auto-daemon`
    (`/system/xbin/su`, 32-bit), the Zigbee enable pin, Sonoff's Zigbee stack (`mosquitto` on
    `127.0.0.1:1883`, anonymous, as root; `zgateway`; `guard_process.sh` with an MQTT password that
    is the same on every unit, not reproduced here).
  - `sshd` starts at boot-completed, host keys in `/data/ssh`, seeding `authorized_keys` from
    `/system/etc/security/authorized_keys.default` if present.
  - `/oem/frp/` holds `frpc`, a reverse-proxy client (fatedier/frp) with two configs; nothing on
    `system` or `vendor` launches it, so what does is unknown.
  - Network `adb` on 5555 follows `persist.internet.adb.enable`.
  - `init.rk3326.rc` makes the `keypart` and `STSN` block devices world-writable (`0666`).
  These matter for the frame agent's egress and hardening work, as Aqara's did for the S1.
- **Boot animation** (verified): `/oem/media/bootanimation.zip`, 2,823,514 B, every entry STORED,
  `desc.txt` `750 1334 12`, a 48-frame part played once then a 1-frame loop. `/system/media` has none.
- **OTA** (read): no `update_engine`; updates go through recovery (`/cache/recovery/command`,
  `update.zip`, `uncrypt` present). Which app starts them (eWeLink's CoolKit or `kz_app`) is unknown.

**For the boot patch.** Patch `boot` only, keep header v0 and a gzip ramdisk (magiskboot keeps the
kernel and the RSCE second stage), put Glassworks' hooks in Magisk's `overlay.d`/`service.d`, and
leave Sonoff's `rootservice` running so the reboot counter keeps clearing. Stop a looping test immediately.
Recovery can replace more than the patched image, and late failures may never trigger recovery. Never write `stback`. Branding touches two files outside the ramdisk: `logo.bmp` in the
RSCE (in `boot`'s second stage and in `resource`, 8 bpp uncompressed) and `/oem/media/bootanimation.zip`.

## Launcher and boot accounting (2026-12-11)

**Read from stock 3.7.0.** In the extracted ramdisk and system image, check the startup order
and the HOME intent filter. Keep the output local.

```sh
grep -nE '^on boot|start rootservice|^service rootservice' boot/ramdisk/init.rk3326.rc
grep -n clean_vendor_storage system/bin/rootsudaemon.sh
aapt2 dump xmltree --file AndroidManifest.xml system/app/kz_app/kz_app.apk
dtc -I dtb -O dts resource/rk-kernel.dtb | grep -E 'soc-thermal|stk3a5x'
```

Android init starts `rootservice` during `on boot`. That script calls `clean_vendor_storage`
independently of eWeLink. The stock HOME candidate is `com.eWeLinkControlPanel/.MainActivity`.
A broken launcher can fail after the counter has already cleared. Glassworks leaves that counter
alone. We haven't established what else the vendor helper changes.

**Untested on hardware.** Confirm the resolved HOME and admin state over authorized USB before
setup. Keep the original launcher available for undo. Verify lock, wake, light and proximity
events and the SoC temperature reading. The device tree names the sensors and thermal zone
but doesn't tell us which readings Android exposes to the app.

## Offline boot test (2026-12-11)

**Verified offline on 3.7.0.** With the stock 32 MiB boot partition and the SHA-256-pinned
Magisk 31.1 APK from the Kiln lockfile, call `patchBoot` with `headerVersion: 0`,
`abi: 'arm64-v8a'` and `overlay: []`. The initial v2-only reader rejected the header.
The first v0 attempt failed at `gunzip` because the header includes two zero bytes after
the gzip stream. Decoding the exact stream passed its integrity checks.

The gzip ramdisk grew from 1,478,952 to 1,516,113 bytes. The output reopened as Magisk
and kept the partition size, kernel and second stage byte-identical. Only the ramdisk size
and ID changed in the header. The replacement ID follows the standard three-block SHA-1
layout. The original vendor ID remains unexplained.

**Untested on hardware.** A real bare boot and a verified return to stock are required
before merge. Preserve the original boot image for undo. Repacking cannot reproduce the
vendor ID reliably.

## Offline branding test (2026-12-11)

**Verified offline on 3.7.0.** Run the [boot generator](../../../branding/boot/README.md)
with the pinned dependencies and the frame's native portrait dimensions.

```sh
python3 branding/boot/generate.py --frame sonoff-nspanel-pro-120 --out branding/sonoff-nspanel-pro-120
```

The uncompressed 8-bit BMP matches all 54 stock header bytes. Each bottom-up row
has 750 palette indices and two padding bytes. A final two bytes align the complete
file to 1,004,248 bytes. Use `replaceBootRsceEntries` for `logo.bmp` alone. This
container has no `logo_kernel.bmp`. All 11 other entries matched after replacement
and every recorded digest checked out. Putting the original logo back reproduced
every byte after the header page.

With the 3,952,306-byte animation in the ramdisk overlay and the new logo in the
second stage, the image used 28,135,424 bytes including page alignment. Both assets
read back exactly, leaving 5,419,008 bytes before adding the frame agent.

**Untested on hardware.** Confirm which resource copy the panel displays and check
the transition into Android. The offline test left the separate `resource` partition
and stock OEM animation untouched.

## Kiln RockUSB install and app handoff (2026-12-11)

**Read.** The extracted 3.7.0 vendor defaults set `ro.adb.secure=0`. The Android USB init files include an
`mtp,adb` configuration. Seeing MTP alone on the bench did not establish whether Android would enable that
configuration after a change in Developer options.

**Verified offline.** The installer (`installer/src/recipe.ts`) starts in the RockUSB Loader and follows the
bench log: read the chip, the GPT and both U-Boot copies; pin the stock U-Boot header SHA-256
(`38b96a1b…5f539`); write the read-guard-lifted loader to Copy A only and read both copies back; read boot
twice and store the backup (GPT, U-Boot, Copy A, boot, recovery, misc); patch boot at header v0 for arm64
with the frame agent, the RSCE `logo.bmp` and the boot animation; write boot whole and read it back; put
stock Copy A back and read both copies again; restart into Android. Undo runs the same loader step, gives
eWeLink the home screen back over ADB, then restores boot and Copy A from the backup. Copy B and the
unit-unique partitions (`keypart`, `STSN`, `stback`, `smatek`, `security`, `frp`) are never written.

The browser tests use a throwaway Kiln key pair and check that only its public half reaches the overlay; a
second browser key does not match. The boot image reopens as Magisk with the kernel and RSCE second stage
byte-identical. The recovery drawing (`design/recovery.json`) uses the case's clips, the `UBOOT`/`RST`/`GND`
row and the internal micro-USB; its annotated photo is `research/board-recovery.webp`.

```sh
frames/sonoff-nspanel-pro-120/tools/root/test/run.sh
NSPANEL_BOOT_INPUTS="$private_dir" NSPANEL_APK="$debug_apk" npm test -w @glassworks/sonoff-nspanel-pro-120-installer
npm test -w @glassworks/kiln-app -- test/contract
```

**Untested.** The stock-to-development boot, live USB re-enumeration after the temporary loader, Android's
key authentication, the splash and animation on the display, screen lock, sensor wake and a full Undo back to
stock all need a panel. Passing simulation is not a flash test.

## Firmware identity and handoff checks (2026-12-12)

**Read offline.** The stock 3.7.0 vendor image contains the 120 model and revision. The system image
identifies a board shared with other panels. The normal Android property values and their availability
during startup remain **untested**. In the extracted image, filter the output to these fields only.

```sh
grep '^ro.product.version=' vendor/build.prop
# ro.product.version=NSPanel120P_3.7.0
grep -E '^ro.(product.device|build.version.sdk)=' system/build.prop
# ro.product.device=px30_evb
# ro.build.version.sdk=27
```

**Verified offline.** The app checks the same 120 model pattern as the Android frame. The boot scripts no
longer pin a firmware revision either: `glassworks.rc` runs on every boot, and the first-boot script accepts
any `NSPanel120P_x.y.z`, the same rule the app uses. The 3.7.0 archive hashes only establish the provenance
of the early two-image backup, not a live install gate. A second firmware revision has not been tested. The
loader snapshot is verified separately before the first write. Browser storage failure and a corrupt saved
copy both stopped the simulator before any write or reset.

**Verified offline with the stock release files.** Recreating the two-image ZIP in memory from the
private 3.7.0 boot and U-Boot artifacts passed the wizard's restore checks. The recovered Copy A and
boot matched the originals byte for byte. No device was connected or written.

```sh
NSPANEL_STOCK_INPUTS="$private_release_dir" npm test -w @glassworks/sonoff-nspanel-pro-120-installer -- test/stock-undo.test.ts
```

**Staging mismatch resolved offline.** The original build selected the shared `firstboot-sh`.
It differed from the frame's tested script and assumed Android paths in the host test harness.
The recipe now selects `ns-firstboot-sh`. All seven source mappings and all seven staged files
passed verification against the manifest and offline test inputs. The frame's shell tests also
passed. These checks cover local assets. First boot on hardware remains unverified.

```sh
npm run check:staged -w @glassworks/sonoff-nspanel-pro-120-installer
```

## Loader again after a reset (2026-12-12)

**Question.** The Wall Display XL's temporary loader comes back to Loader after every reset, so its install
needs the button once. Can the NSPanel's do the same, so the person bridges `UBOOT` once instead of twice?

**Read** (in the stock 3.7.0 U-Boot bytes, from the release artifact and both copies of the whole-eMMC dump;
AArch64, load address `0x200000`, disassembled with `llvm-objdump` after wrapping the payload in an ELF):

- **RockUSB's reset command** (`0xff`, CDB[1] = subcode) writes one of two flags to the reboot-mode register
  (`PMU_GRF` `0xff010200`) and resets: subcode 3 writes `0xef08a53c` (BootROM download, Maskrom); anything else
  writes `0x5242c300` (normal). There is no subcode for Loader, so Kiln's reset can't ask for it.
- **The boot-mode read** (`0x20296c`) loads that register and compares it against `0x5242c301` (BOOT_LOADER)
  first: `movz w0, #0xc301; movk w0, #0x5242, lsl #16; cmp w20, w0; b.ne` at `0x202988`. On a match it logs
  `boot mode: loader`, sets mode 3, writes `0x5242c300` back, and the dispatcher runs
  `rockusb 0 ${devtype} ${devnum}; rbrom` (`enter Rockusb!`). The pattern occurs once in the payload, the same
  four words as the Wall Display XL's FIT U-Boot. rockusb's `findAutoLoaderBranches` finds it in both formats.
- **The kernel's `syscon-reboot-mode`** (the `resource` partition's DTB) maps both `loader` and `bootloader` to
  `0x5242c301` at offset `0x200`, the same register. So `adb reboot loader` from our Android should land in
  RockUSB with no pad. This is the warm route for starting an Undo.
- **A reboot counter** (Sonoff's, vendor storage item 15, `user_reboot_count`): U-Boot adds one and sets bit 31
  only when bit 31 is clear, and at a count of 5 takes the update-protect path (bench log step 2). Resets that
  stay in U-Boot don't clear bit 31, so a chain of Loader resets counts once at most; presumably Android
  clears it, but that part is **untested**.
- **No USB cable:** `rockusb` exits with `USB cable not detected` and the `rbrom` after it restarts into
  Maskrom. A panel left with the temporary loader and no USB host waits in Maskrom (screen black). Plugging
  the cable in and power-cycling brings it back to Loader.

**Changed.** The temporary loader now nops that `b.ne` as well as lifting the read wall
(`patchLoaderReadLimit(stock, { autoLoader: true })`), so after the unlock write every reset, a power cycle
included, comes back to RockUSB until Kiln puts stock Copy A back. The install bridges `UBOOT` once; Kiln
waits 15 s for the Loader to return before asking, and the ask keeps the pad steps as the fallback. Copy B
stays stock and untouched, the patch changes two instruction words plus the seal (checked byte by byte), and
the restore and its final reset into Android are unchanged.

**Verified on a panel (2026-12-12, first unit):**
- **`adb reboot bootloader` (Undo warm route) enters RockUSB with no pad.** Undo ran `unprovision`, called `rebootToBootloader`, and Kiln went straight into RockUSB Loader without bridging `UBOOT`.
- **The temporary loader (`autoLoader: true`) returns to Loader after unlock** and lets Undo and Install complete with a single `UBOOT` pad bridge.
- **After Undo's final `reset(0)`,** stock SONOFF booted through its 48-frame boot animation and paused on its 1-frame static loop (normal for stock `/oem/media/bootanimation.zip`, ~1–2 min total). One power cycle during that loop booted stock Android cleanly and cleared the reboot counter.

### Does a black screen mean Loader? (2026-12-31)

**Read, no new hardware probe.** Both modes can show a black screen and `2207:330d`. The 120 bench
log above verifies Loader through `UBOOT` and `GND` for 3–5 seconds on USB power. The wizard’s
four seconds fit that window. There’s no evidence that holding it longer selects MaskROM.
[Independent testing on the 120](https://robolegion.com/sonoff-nspanel-pro-120-loader-and-maskrom-mode-2/)
reports a different pad, D0, for forcing MaskROM. Its connection to eMMC DAT0 is unconfirmed.
Don’t try other pads.

- [Rockchip’s download command](https://github.com/rockchip-linux/u-boot/blob/next-dev/cmd/download.c)
  falls back to the ROM when RockUSB exits. That agrees with the no-host path above. A poor data
  connection at startup is plausible. A charge-only cable alone cannot carry the later USB exchange.
- [An unreadable first loader](https://rockchip.wikidot.com/how-to-enter-rockusb-maskrom-mode)
  can leave the ROM waiting on every cold start. SONOFF’s update recovery can rewrite that area.
  Kiln leaves it alone. An interrupted Kiln unlock can leave a partial **second-stage** Copy A.
  Copy B stays intact, but fallback after a torn write remains untested on this panel.
- [rkdeveloptool](https://github.com/rockchip-linux/rkdeveloptool/blob/master/RKScan.cpp)
  checks bit 0 of `bcdUSB`. [Chromium](https://github.com/chromium/chromium/blob/main/services/device/usb/usb_descriptors.cc)
  exposes that bit in `usbVersionSubminor`. [Rockchip’s gadget](https://github.com/rockchip-linux/u-boot/blob/next-dev/drivers/usb/gadget/f_rockusb.c)
  uses `0x0201` for Loader and can use `0x0200` for a USBPlug build.
  [rkbin’s PX30 recipe](https://github.com/rockchip-linux/rkbin/blob/master/RKBOOT/PX30MINIALL.ini)
  names separate RAM stages. It doesn’t tell us which descriptor SONOFF shipped.
  The [Dahua PX30 log](../../dahua-vth5341g/research/hardware.md) records both values.
  Our 120 log records working chip and storage reads but no `bcdUSB` value.

**Verified in simulation** with `npm test -w @glassworks/kiln-core -- test/rockusb.test.ts` and
`npm test -w @glassworks/kiln-app -- test/loader-stops.test.tsx`. A valid chip reply rules out
the ROM for later read failures. Without a reply, a timeout or USB loss plus the descriptor is
only a hint. Neither proves a damaged loader.

## Setup hotspot name (2026-12-12)

**Question.** The setup hotspot shows up as `AndroidShare_NNNN`. Can it be `Glassworks_NNNN`, as on the S1
and the Wall Display XL, on Android 8.1?

**Read** (stock 3.7.0 `system` and `vendor` from the whole-eMMC dump, `debugfs` and `aapt2 dump`; AOSP
`oreo-mr1-release` source):

- The app's setup hotspot is `startLocalOnlyHotspot`. 8.1 names it from
  `string/wifi_localhotspot_configure_ssid_default` in `framework-res.apk` plus `_<1000..9999>`. Stock value
  `"AndroidShare"`. That is the same string the S1's overlay changes on Android 10.
- Zygote applies framework overlays from `idmap --scan /vendor/overlay android ...`
  (`core/jni/android_util_AssetManager.cpp`, `verifySystemIdmaps`). `cmds/idmap/scan.cpp` reads **only
  regular files at the top level** of that dir (no recursion; the S1's and XL's `<Name>/<Name>.apk` layout
  wouldn't be seen), takes those with `isStatic="true"` targeting `android`, and writes the ones it applied
  to `/data/resource-cache/overlays.list` (`<apk> <idmap>` per line) on every zygote start.
- Stock `vendor` already has `/overlay/framework-res__auto_generated_rro.apk` (Rockchip's: static, target
  `android`, priority 0, Wi-Fi and tethering config only, not the hotspot name) beside a `SysuiDarkTheme/`
  dir. So a static framework overlay as a plain file in `/vendor/overlay` is how this build already works.
  `/system/vendor` is a symlink to the separate `vendor` partition.

**Changed.** `tools/root/overlays/hotspot-name` (one string, `"Glassworks"`, priority 1, minSdk 27,
package `dev.glassworks.overlay.nspanel_pro_120.hotspotname` so `pm list packages` for the app still matches
one line). The boot image carries it (`overlay.d/sbin/hotspot-name.apk`, copied to `/dev/glassworks_boot` at
post-fs-data); frame bundles carry it too. The agent puts it in a Magisk module at
`system/vendor/overlay/GlassworksHotspotName.apk`, flat (the shared library's new `OV_FLAT=1`), and reports
`sys.glassworks.hotspot_name.status` from `overlays.list` (`HN_LIVE_LIST`) rather than `cmd overlay`.
`persist.glassworks.hotspot_name=android` removes the module, as on the other frames. The name changes from
the restart after the module first lands: on a fresh install, the first restart after it.

**Verified on a panel (2026-12-12, first unit, second boot after fresh install):**
- Magisk 31 mounted `GlassworksHotspotName.apk` onto `/vendor/overlay`.
- `/data/resource-cache/overlays.list` lists `/vendor/overlay/GlassworksHotspotName.apk /data/resource-cache/vendor@overlay@GlassworksHotspotName.apk@idmap`.
- `sys.glassworks.hotspot_name.status` reports `glassworks`. (Visual SSID check of `Glassworks_NNNN` on a phone remains optional.)

## Fresh install verification (2026-12-12, first unit)

After Undo and a fresh Kiln install with the signed arm64 app (`0.2.0` boot image), rebooted once and checked over USB `adb` (`getprop`, `netstat`, `settings`, `dumpsys package`, `overlays.list`):

- **Frame agent (`verified`):** `ro.glassworks.frame.id=sonoff-nspanel-pro-120`, `ro.glassworks.frame.version=0.2.0`, `init.svc.glassworks_agent=running`, `sys.glassworks.agent.source=boot`, `sys.glassworks.agent.version=1`, `sys.glassworks.update.version=1`, `init.svc.glassworks_firstboot=stopped`.
- **SSH closed (`verified`):** SONOFF started `sshd` at 29.3 s (`ro.boottime.sshd`), and `glassworks.rc`'s `on property:init.svc.sshd=running` trigger stopped it (`init.svc.sshd=stopped`, nothing listening on `:22`).
- **ADB hardening (`verified`):** `ro.adb.secure=1`, `service.adb.tcp.port=-1`, `sys.glassworks.adb.auth=on`.
- **Permissions and Location (`verified`):** `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, and `RECORD_AUDIO` all `granted=true`. `location_providers_allowed` was already `gps`, so Kiln left it untouched and wrote no `/data/local/tmp/glassworks-location` note.
- **Bluetooth address and proxy (`verified`):** `/data/glassworks-pub/bluetooth-address` present and non-empty; Bluetooth proxy (scanning and reporting advertisements), touch, device-admin screen off (`lockNow`), and ambient light sensor all confirmed working on the panel.
- **Proximity sensor STK3A5x (`verified`, fixed):** Reports an **inverted** binary presence flag — `0.0` (far / resting) and `1.0` (near / hand detected) — while its Rockchip HAL declares `maximumRange > 1.0` cm. On 0.1.0, Android's 5 cm threshold treated both `0.0` and `1.0` as `near`; on 0.2.0–0.3.0, `nearBelowCm = 0.5f` without inversion woke the screen on the resting `0.0` reading and kept it awake indefinitely (verified on 2026-12-14 panel diagnostics: idle sat at `raw = 0.0` for 14+ min while hand waves pulsed `raw = 1.0` for 3–7 s before returning to `0.0`). Fixed by setting `nearBelowCm = 0.5f, inverted = true` on `NsPanelFrame.presence`.
- **Stale ADB handle on Settings screen (found & fixed):** On the first run after flashing, `connectAdb` returned as soon as `sys.boot_completed=1`, while `glassworks_agent`'s `adb_harden` restarted `adbd` (closing stock `service.adb.tcp.port=5555`). Clicking *Install Glassworks* then hung inside `provision.ts`'s unbounded `p.run()` until `#/resume` opened a fresh ADB session. Fixed in Kiln (`standard/session.ts` probes and transparently reconnects via `knownAdb`, and `wizard/session.ts` bounds `p.run()`).

## Radio probe (read-only, for the bench)

**Status (2026-12-12): run once** on the first unit (3.7.0, stock Zigbee stack running), results below. [`tools/radio-probe.sh`](../tools/radio-probe.sh) runs on the panel as root over stdin without writing to storage and redacts sensitive fields before output.

### Results (2026-12-12, first unit)

The tester ran the probe as root (`adb root`) on stock 3.7.0 after several boots. Nothing below is unit-unique.

| Fact | Value | Confidence |
|---|---|---|
| UART owner | `zgateway` (pid 690), the only process with `/dev/ttyS5` open (two fds, `O_RDWR\|O_NOCTTY\|O_NONBLOCK`). `ttyS5` is `uart5` at `0xff178000`, a 16550A, `dw-apb-uart` | verified |
| Who starts it | init's `rootservice` (`/init.rk3326.rc`, `disabled oneshot`) runs `rootsudaemon.sh`, which runs `run.sh &`. `run.sh` starts mosquitto, `zgateway` and `guard_process.sh` in the background and exits, so all three are init's children (ppid 1) and `rootservice` shows `stopped` once `rootsudaemon.sh` ends | verified |
| How the guard restarts `zgateway` | every 5 s: unless exactly one process named `zgateway` shows in `ps -A`, it logs to `zgatewayStatus`, kills any `zgateway`, waits 3 s, starts a new one and sleeps 60 s. With one running, it reads mosquitto's `zigbee/system/availability` and restarts `zgateway` on a keep-alive timeout | read (script); no restart logged on this unit (`zgatewayStatus` absent) |
| Serial settings | **115200 8N1, XON/XOFF, no RTS/CTS**: `/system/bin/busybox stty -F /dev/ttyS5 -a` (BusyBox 1.22.1; toybox has no `stty`) while `zgateway` held the port: `speed 115200`, `cs8 -parenb -cstopb`, `ixon ixoff`, `-crtscts`, raw (`-icanon -isig -echo -opost`), start `^Q`, stop `^S`. `uart5`'s `cts`/`rts` pin groups are muxed but unused; the radio runs software flow control | verified |
| Protocol, stack version | EZSP, EmberZNet **6.10.1 build 216**, read from the radio by `zgateway` at each start (`"software":"6.10.1-216"`); host `zgateway` 2.7.2, SONOFF lib 2.7.0 (2024-12-02) | verified |
| Firmware images on the panel | none: no `*.gbl`/`*.ebl`/`*.s37`/`*ncp*` anywhere, `ota-files` empty, `zgateway` logs `ncp not in ota mode` | verified |
| Enable or reset GPIO | `gpio100` (`gpio3-4`, between `uart5`'s CTS and RTS pins): `rootsudaemon.sh` exports it as "zigbee en" and holds it at 0. `zgateway` also names `gpio58`, not exported during the run | verified (`gpio100`), read (`gpio58`) |
| `zgateway`'s data | `/data/vendor/siliconlabs_host`: `version`, `zgateway.log`, `ota-files/`; device and network files were not read | verified |
| Listeners | mosquitto on `127.0.0.1:1883` only; stock `sshd` listened on `0.0.0.0:22` and `[::]:22` (now stopped by `glassworks.rc`) | verified |
| Also in the device tree | `relay1`–`relay4` pins (`gpio114`–`117`, out, low) and three GPIO keys (`gpio102`–`104`), on a unit with no relays fitted | verified (pins), unknown (fitted) |

## Stock 4.5.3 and smaller Samsung eMMC (2026-12-14, #2410)

A second `NSPANEL PRO 120 V1.2` unit running stock **4.5.3** (`V 4.5 - 453 - 453 - 1160`, Android 8.1.0, kernel `4.4.138 ... Mon Jun 22 10:20:07 CST 2026`) was probed read-only in RockUSB Loader (`rkdeveloptool rfi`, `ppt`, `rl 0x4000 0x2000 uboot-4.5.3.img`) with nothing written:

| Fact | Value | Confidence |
|---|---|---|
| eMMC capacity | Samsung (`value=00`), **7296 MB / `14,942,208` sectors** — 327,680 sectors (~160 MiB) smaller than the first unit's `15,269,888` sectors | verified |
| Partition layout (`ppt`) | Exact same 20 partitions (`uboot` through `userdata`), identical start LBAs, **no `vbmeta`**. Only trailing `userdata` at `0x79c800` is shorter (`6,961,119` sectors vs `7,288,768`) to fill the smaller die | verified |
| Stock 4.5.3 U-Boot (`uboot`) | `U-Boot 2017.09 (Jun 22 2026 - 10:26:39 +0800)`, unsigned legacy `LOADER  ` (`ver=0`, `load=0x200000`, `size=950568`, `signTag=0`), Copy A == Copy B, full-partition SHA-256 `208a2767…`, header SHA-256 `d2871ef6f3d506bbac788074ed2e7c2d6ccd78b3f4630a41f16d6c58ad98accc` | verified |
| Patcher offline check | Offline check against Copy A confirmed `crc_ok=True`, `hash_ok=True`, 1 read guard at `0xf1b4`, 1 `BOOT_LOADER` branch at `0x3188` — identical offsets to 3.7.0 | verified (offline) |
| Temporary loader unlock & rollback on 4.5.3 | Live run on the 4.5.3 unit verified Copy A temporary-loader flash, auto-Loader reconnect without a second pad bridge, read-wall lift, and clean stock Copy A restore + boot back to stock 4.5.3 (stopped before writing `boot` due to `recipe.ts` `checkLayout` missing `minSectors`) | verified |
| Live Kiln install & post-boot on 4.5.3 | Fixed `recipe.ts` `checkLayout` to honor `minSectors`. The full `boot` patch, Setup, presence wake, and app and frame updates then worked on the reporting unit ([#2410](https://github.com/GlassworksHQ/glassworks/issues/2410), 2026-12-15), and the radio roles on the dev panel ([#2835](https://github.com/GlassworksHQ/glassworks/pull/2835), 2026-12-16) | verified |

## Screen mode on stock 4.5.3 with Glassworks 0.4.0

**Verified on the reporting unit.** The [follow-up on #2410](https://github.com/GlassworksHQ/glassworks/issues/2410#issuecomment-7720859352)
confirmed that the frame update from 0.2.0 to 0.3.0 kept HOME, the dashboard and the time zone after restart.
Presence mode still slept after 120 seconds. Changing to Always in Home Assistant left an already sleeping
NSPanel asleep, as it did on the Shelly Wall Display XL. After wake, the NSPanel turned off after about
five minutes. The Shelly remained on for over ten minutes.

The tester checked the Android settings on the NSPanel.

```text
settings get system screen_off_timeout       300000
settings get global stay_on_while_plugged_in  0
```

With a longer system timeout the screen stayed lit for the full 6 minutes 40 seconds observed.
The earlier observation just past the 120-second idle time was too short to test the Android timeout.

**Hardware retest pending.** Keep the original system timeout. From idle sleep, switch to Always,
then watch the screen light entity for over ten minutes without touching the panel. Repeat after
a system wake. Check that explicit Off stays off on approach and that switching back to presence
restores the configured idle timeout. Tracked in [#2470](https://github.com/GlassworksHQ/glassworks/issues/2470)
and [#2471](https://github.com/GlassworksHQ/glassworks/issues/2471).

## Open questions

- Does `userdebug` / `adb root` hold on current 120 firmware, or did 4.x move to `user`?
- Do the V1.2 UART pads carry the boot console, and at what voltage?
- Relays: the FCC sample had none fitted, but the main board routes `RL1`–`RL4`. Does a relay model
  exist, and does the firmware expose `switch_1`/`switch_2` (as on the 86) on a unit without them?
- Does USB `adb` answer on the internal micro-USB without the eWeLink unlock, on current firmware?
- Is the eWeLink developer flag local (a property or file a restore undoes) or in Sonoff's cloud?
- Does a panel restored to its byte-exact backup take Sonoff's next update normally?
- Does the panel deep-sleep with eWeLink disabled while our kiosk holds a wake lock?
- Native portrait: which way should the frame run (portrait 750×1334, or turned landscape), and does
  the boot animation need `boot.rotate`?

## Sources

- [SONOFF NSPanel Pro 120 manual (ManualsLib)](https://www.manualslib.com/manual/3695242/Sonoff-Nspanel-Pro-120.html)
- [ITEAD product page](https://itead.cc/product/sonoff-nspanel-pro-smart-home-control-panel-120-type/) (FCC and IC ids)
- [panel-assistant.io: Sonoff NSPanel Pro](https://panel-assistant.io/hardware/panels/sonoff/) (platform props, `adb` routes, Zigbee, sensors, firmware notes)
- [seaky/nspanel_pro_tools_apk](https://github.com/seaky/nspanel_pro_tools_apk) and [discussion #137](https://github.com/seaky/nspanel_pro_tools_apk/discussions/137) (86 vs 120, Geekbench, unlock agreement)
- FCC ID `2APN5PANELPRO120` internal photos (CTC Laboratories exhibit, 6 pages; read 2026-12-11): main
  board, power board, module and pad markings
- [fccid.io: NSPanel Pro 86 internal photos](https://fccid.io/2APN5NSPANELPRO/Internal-Photos/Internal-photos-6568167) (sibling board, for orientation only)

<!--
Before committing: no serials, MACs, EUI64s, keys, PAN IDs, tokens or Wi-Fi details. No vendor firmware
or binaries. Day-1 results replace the "read" rows above with "verified (date)".
-->
