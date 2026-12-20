---
topic: hardware
evidence: read
---

# SONOFF NSPanel Pro 86: Phase 0 pre-hardware bring-up research

**Status (2026-12-17): untested.** Pre-hardware public reconnaissance from FCC filing `2APN5NSPANELPRO`,
`panel-assistant.io`, `seaky/nspanel_pro_tools_apk`, `gangsto.org`, and our verified sibling frame
[`sonoff-nspanel-pro-120`](../../frames/sonoff-nspanel-pro-120/research/hardware.md). No 86-type unit has been
examined on the bench yet. Because the 86P shares almost the entire software stack, Rockchip Loader flow, and
EFR32MG21 Zigbee radio with the already-verified NSPanel Pro 120, viability is very high; the main Day-1
checks are the square PCB's pad layout, exact U-Boot header/read-guard offsets, and the 86P's ranged proximity
sensor behavior.

Device: SONOFF NSPanel Pro 86 (`NSPanel86PW` white, `NSPanel86PB` dim gray; FCC ID `2APN5NSPANELPRO`).
Bench tools ready to reuse: [`tools/nspanel-pro/recon.sh`](../../tools/nspanel-pro/recon.sh),
[`recon.ps1`](../../tools/nspanel-pro/recon.ps1),
[`tools/nspanel-pro/rockusb-backup`](../../tools/nspanel-pro/rockusb-backup), `adb`, `fastboot`,
`rkdeveloptool`.

## Question

How much of our existing SONOFF NSPanel Pro 120 (`full` frame, beta) carries over directly to the original
square 86-type NSPanel Pro, what differs in hardware and firmware, and what is the exact Day-1 bench sequence
to get a byte-exact stock backup while preserving the ability to return to stock and take SONOFF updates?

## How we got here

The NSPanel Pro 86 (`NSPanel86PW`/`NSPanel86PB`, released September 2022) is the original square sibling of the
portrait NSPanel Pro 120 (`sonoff-nspanel-pro-120`), which already runs Glassworks in beta. In fact, much of
the community documentation we relied on during the 120's Phase 0 recon was originally captured on an 86P.

Cross-checking the 86P against what we verified on real 120 hardware
([120 hardware.md](../../frames/sonoff-nspanel-pro-120/research/hardware.md),
[firmware-4x.md](../../frames/sonoff-nspanel-pro-120/research/firmware-4x.md),
[thread-rcp.md](../../frames/sonoff-nspanel-pro-120/research/thread-rcp.md)) shows they are near-twins with
four concrete differences that code and Kiln must handle explicitly:

1. **Display geometry:** 480×480 square (160 dpi, portrait-only) vs. the 120's 750×1334 portrait screen.
2. **Board & SoC revision:** The 86P launched on Rockchip **PX30** (`ro.board.platform=rk3326`, device tree
   `rockchip,px30`; later batches may carry RK3326-S). Both 86P and 120P report the same generic
   `ro.product.model=px30_evb` and `ro.product.device=px30_evb`, so model matching must check
   `ro.product.version` (`NSPanel86P_x.y.z` or `s6_android_x.y.z`) and display metrics (`480×480`). Our 120
   installer (`frames/sonoff-nspanel-pro-120/installer/src/app.ts`) already rejects `NSPanel86P_*` for this
   reason.
3. **Separate OTA channel & kernel divergence:** The 86P uses CDN channel `nspanel-pro` (diffs named
   `CK_<from>_<to>-diff.zip`) rather than `nspanel-pro-ver120`. Notably, SONOFF's 86P kernel restored
   **ranged** proximity readings on firmware `4.0.12`, whereas the 120P remained binary on 4.x.
4. **Square PCB physical layout:** The internal micro-USB socket and `UBOOT`/`RST`/`GND`/UART pads sit on a
   different square board layout (`SN-RKPX30-NSP-01` / 86 PCB) than the 120's `NSPANEL PRO 120-V1.2`, so Kiln's
   recovery drawing (`recovery.json`) and bench pad verification must be captured from the real 86 unit.

The same update-preservation policy from the 120 applies here: **do not accept the eWeLink developer-mode ADB
agreement**, which the community reports is irreversible and permanently ends official SONOFF OTA updates. Enter
through the internal micro-USB + RockUSB Loader (`UBOOT` pad) instead so Undo restores stock byte-for-byte.

## What the sources say

| Fact | Value | Source | Confidence |
|---|---|---|---|
| Model / FCC ID | `NSPanel86PW` (white), `NSPanel86PB` (dim gray); FCC ID `2APN5NSPANELPRO` | SONOFF; FCC; `panel-assistant.io` | read |
| SoC | Rockchip **PX30** (4× Cortex-A35, 408 MHz–1.512 GHz, Mali-G31 MP2); `ro.board.platform=rk3326`, DT `rockchip,px30` (verify whether newer units ship RK3326-S) | `panel-assistant.io`; FCC `2APN5NSPANELPRO` | read |
| Identity props | `ro.product.model/device/name = px30_evb` (shared with 120P); `ro.product.version = NSPanel86P_x.y.z` (or `s6_android_x.y.z`) | `panel-assistant.io`; `seaky` | read |
| RAM / storage | 2 GB RAM (~1960 MB usable), 8 GB eMMC 5.1 (Samsung `KLM8G1GETF-B041`, `/data` ~3.5 GB) | `panel-assistant.io`; FCC / teardowns | read |
| Android / ABI | **Android 8.1** (API 27), `arm64-v8a`, **`userdebug`** build with **`test-keys`** (`ro.debuggable=1`) | `panel-assistant.io`; `seaky` | read |
| Display | 3.95"/3.96" square, **480×480** (1:1), 160 dpi, 60 Hz, portrait-only | `panel-assistant.io`; SONOFF specs | read |
| Dimensions / weight | 86 × 86 × 39.5 mm, ~180 g (EU/UK 86-type wall box) | SONOFF specs | read |
| Power / relays | 100–240 V~ 50/60 Hz (`L`/`N` only); **no physical load relays** (Gen1 86 is a display/hub only; Gen2 adds dual relays) | SONOFF specs; `panel-assistant.io` | read |
| Radios | Wi-Fi 2.4 GHz (802.11 b/g/n), Bluetooth, **Zigbee 3.0** (Silicon Labs **EFR32MG21**, `SM-044` module, UART `/dev/ttyS5`) | FCC; `panel-assistant.io`; [120 firmware-4x.md](../../frames/sonoff-nspanel-pro-120/research/firmware-4x.md) | read |
| Radio firmware | 3.x: EZSP v8 (`zgateway` + `guard_process.sh` + local mosquitto on `127.0.0.1:1883`). 4.x: EZSP v14 / EmberZNet 8.0.2 owned by `com.eWeLinkControlPanel`; OEM image literally named `ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl` | `panel-assistant.io`; [120 firmware-4x.md](../../frames/sonoff-nspanel-pro-120/research/firmware-4x.md) | read (filename verified on 120) |
| Sensors | Sensortek STK3A5x ambient light + proximity at I²C `2-0046` (alt. STK3x3x `2-0047`); **ranged proximity restored on 86P 4.0.12**; no temperature/humidity sensor | `panel-assistant.io` | read |
| Audio | 1 W speaker, dual digital microphones | SONOFF specs | read |
| USB & PCB access | **Internal only:** micro-USB OTG socket inside the back housing (behind cover screws/clips); `UBOOT` / `RST` / UART test pads on the main PCB | FCC `2APN5NSPANELPRO`; `gangsto.org`; `blakadder` | read |
| OTA channel & quirks | Channel `nspanel-pro` (`CK_<from>_<to>-diff.zip`). `4.0.12` is full-ROM checkpoint; `4.5.1`/`4.5.2` have restart-loop reports; `4.5.3` is app-only on 86P (ROM diff on 120P); `4.6.0` adds `nspanelpro.local`; `4.8.0` adds auto-update option; `4.9.x` adds BTHome BLE scanner in `com.eWeLinkControlPanel` | `panel-assistant.io` | read |
| Vendor daemons | `com.eWeLinkNSPro.dev`, `com.eWeLinkControlPanel` (disabling/stopping needed so BLE scanner, OTA downloader, and Zigbee host don't conflict); check for stock `sshd` on port 22 as verified on 120 | `panel-assistant.io`; [120 hardware.md](../../frames/sonoff-nspanel-pro-120/research/hardware.md) | read |

### Turning `adb` on (for reference — avoid eWeLink unlock)

Community routes by firmware, recorded for context only:
- `< 1.3.2`: internal micro-USB OTG port exposes `adb` directly.
- `1.3.2+`: eWeLink app → *Device Settings* → tap *Device ID* 8× → accept ADB agreement (**reported irreversible; ends official SONOFF OTA updates — do not use**).
- `1.4+`: 5× power cycles during boot animation opens a recovery window where `adb` answers.

For Glassworks, prefer **internal micro-USB + `UBOOT` pad → RockUSB Loader** (identical to the 120's Kiln flow),
which requires no eWeLink account, no cloud unlock, and leaves stock OTA compatibility intact after Undo.

## Viability

Against [bringup.md Phase 0](bringup.md#phase-0--pre-hardware-viability-and-public-recon-before-buying-or-plugging-in):

| Signal | Reading |
|---|---|
| Rockchip, Android 8+, ≥ 2 GB RAM | Yes (PX30 / RK3326-S, Android 8.1, 2 GB RAM) |
| Open `adb` | Yes on `userdebug` (`adb root`), though hidden behind eWeLink unlock on stock UI; internal USB + Loader bypasses it cleanly |
| External-button USB loader | No — internal micro-USB only (case open, same as S1 Plus and NSPanel Pro 120) |
| Known secure boot | None; `userdebug` + `test-keys` build, sibling 120 verified unsigned legacy `LOADER` U-Boot with no AVB/dm-verity |

**Call: very high (`full` frame — direct sibling to `sonoff-nspanel-pro-120`).**

**Reuse from `sonoff-nspanel-pro-120`:**
- [`@glassworks/rockusb`](../../kiln/packages/rockusb/src/loader.ts): legacy Rockchip `LOADER` Copy-A read-guard
  patcher (check whether the 86P's U-Boot carries the same 32 MiB read wall and same/similar instruction offsets
  as the 120's `3.7.0`/`4.5.3`/`4.10.0`).
- `arm64-v8a` Magisk header-v0 `boot` patch + `rockchip-rsce-rgb8` splash (regenerated at 480×480).
- Android 8.1 flat RRO hotspot-name overlay (`OV_FLAT=1`, `HN_LIVE_LIST`), Location provider grant for BLE/hotspot,
  `sshd` stop in `glassworks.rc`, and stopping `com.eWeLinkControlPanel` while Glassworks is HOME.
- EFR32MG21 Zigbee coordinator (`radio-mode`, `radio-firewall`, `serial-bridge`, `/oem/firmware/ncp-uart-hw_nspanelpro86-120_*.gbl`)
  and Thread RCP research ([thread-rcp.md](../../frames/sonoff-nspanel-pro-120/research/thread-rcp.md)).
- Performance caveat matches the 120: 4× Cortex-A35 + 2 GB RAM means Vitro is the best path for snappy
  dashboards.

## Entry points, ranked for Day 1

1. **Internal micro-USB `adb` (case open, read-only first).** Disconnect the rear mains power board before
   touching anything. Power from a 5 V current-limited USB-A port and check if `adb devices` enumerates.
2. **Cold RockUSB Loader via `UBOOT` pad (`2207:330d`).** Bridge `UBOOT` to `GND` while plugging in the internal
   micro-USB cable, then probe with `tools/nspanel-pro/recon.sh rockusb` and
   `tools/nspanel-pro/rockusb-backup`.
3. **Warm RockUSB Loader via `adb reboot loader`** (if `adb` answers in step 1). Prove `ld`/`rid`/`rfi`/`ppt`
   and `rkdeveloptool rd` back to Android twice before any write.
4. **Debug UART** (watch-only, expected 1500000 baud, verify 3.3 V before connecting) only if USB fails to
   enumerate.
5. **Not attempted:** accepting the eWeLink ADB developer agreement, cold eMMC CLK shorting, or warm MaskROM
   (`rkdeveloptool rd 3`).

## Day-1 runbook

Steps 1–7 are strictly read-only on the panel. Step 8 temporarily writes Copy A only if a 32 MiB read wall must be
lifted after verifying the stock loader offline, and immediately restores and read-back verifies stock Copy A.

1. **Unbox and record** (no power): SKU (`NSPanel86PW`/`NSPanel86PB`), box/label firmware version, hardware
   revision, and confirmation that the rear power board has `L`/`N` terminals only (no relays). Redact serials
   and MACs in photos.
2. **First boot, sealed and offline**, on a fused bench mains lead (never exposed terminals). Do not join Wi-Fi
   or eWeLink. Note the shipping firmware version in Settings, then power off and **disconnect mains**.
3. **Open the case** and photograph both sides of the main board before touching anything. Disconnect the rear
   power board. Document exact locations of:
   - screws/clips (for `recovery.json`),
   - the internal micro-USB port,
   - `UBOOT`, `RST`, `GND`, and any `TX`/`RX` pads,
   - SoC marking (`PX30` vs. `RK3326-S`), eMMC chip, Wi-Fi/BT module, and `SM-044` / `EFR32MG21` module.
4. **Power from internal micro-USB alone** (5 V / 2–3 A supply; watch for brown-out resets during Wi-Fi/flash
   activity as seen on the 120). Run `tools/nspanel-pro/recon.sh usb` (or `recon.ps1 usb`).
5. **If `adb` answers:** run `tools/nspanel-pro/recon.sh adb` and verify:
   - `ro.product.version` (`NSPanel86P_*`), `wm size` (`480x480`), `wm density` (`160`), `ro.board.platform`,
   - `ro.build.type=userdebug`, `ro.debuggable=1`, SELinux, `verifiedbootstate`, `flash.locked`,
   - partition layout (`/dev/block/by-name`),
   - proximity sensor output (ranged vs. binary in `dumpsys sensorservice` and sysfs),
   - Zigbee radio owner (`zgateway` vs. `com.eWeLinkControlPanel`), `/dev/ttyS5` permissions, and `/oem/firmware/*`,
   - listeners (`sshd` on port 22, `mosquitto` on `1883`, `adbd` on `5555`).
6. **Prove RockUSB Loader (`2207:330d`)** via the `UBOOT` pad (and `adb reboot loader` if `adb` works). Test
   `tools/nspanel-pro/recon.sh rockusb`, dump and SHA-256 hash the stock low-32-MiB partitions (`gpt`, `uboot`,
   `trust`, `security`, etc. below LBA 65536) **before any write**, and check whether the 32 MiB (`LBA 65536`)
   `0xCC` read wall is present.
7. **Offline loader verification (read-only, mandatory before any Copy-A write):** inspect the saved stock
   `uboot.img` with `@glassworks/rockusb`'s `loader.ts` (confirm unsigned, identical dual copies Copy A == Copy B,
   seal, and read-guard/BOOT_LOADER offsets). Stop unless the loader format, copies, and proposed patch are
   verified for this device.
8. **Full stock backup and offline firmware analysis (off-repo, writes flash temporarily if read-walled):**
   - Preserve the unmodified stock `uboot.img` saved in step 6 separately (never overwrite it with a dump captured
     while Copy A is patched).
   - Dump and SHA-256 hash every GPT partition (`gpt`, `uboot` from step 6, `trust`, `security`, `backup`, `misc`,
     `resource`, `kernel`, `boot`, `recovery`, `oem`, `system`, `vendor`, and any other reported partitions; read
     `boot` twice) via `adb root` `dd` or via Copy-A-only U-Boot patch + `rockusb-backup`, immediately restoring
     stock Copy A and verifying by read-back.
   - Unpack `boot.img` offline (confirm header v0, arm64 ramdisk, `RSCE` logo format and dimensions).

## Open questions

- Which exact PCB revision and SoC marking (`PX30` vs. `RK3326-S`) ships on current retail 86P stock?
- Where are the exact `UBOOT`, `RST`, `GND`, and `UART` pads on the 86P board, and does `UBOOT`→`GND` enter
  RockUSB Loader cleanly as on the 120?
- Does the 86P's stock U-Boot have the same 32 MiB read wall and legacy `LOADER` format/offsets as the 120
  (allowing direct reuse of `@glassworks/rockusb`'s `patchLoaderReadLimit`)?
- What proximity values does the shipping firmware emit (ranged vs. binary), and what threshold matches the
  120's `0.5 cm` wake/sleep behavior cleanly?
- Can the 86P and 120P share a common Android module/agent library with per-frame `design/` and `installer/`
  wrappers, or are separate frame modules cleaner?

## Sources

- [panel-assistant.io: Sonoff NSPanel Pro 86P](https://panel-assistant.io/hardware/panels/sonoff/nspanel-pro-86p/),
  [Sonoff family overview](https://panel-assistant.io/hardware/panels/sonoff/), and
  [NSPanel Pro firmware & flashing](https://panel-assistant.io/hardware/firmware/nspanel-pro/)
- [seaky/nspanel_pro_tools_apk](https://github.com/seaky/nspanel_pro_tools_apk)
- [gangsto.org: Sonoff NSPanel Pro](https://gangsto.org/posts/sonoff-nspanel-pro/)
- [FCC ID `2APN5NSPANELPRO` internal photos](https://fccid.io/2APN5NSPANELPRO/Internal-Photos/Internal-photos-6568167)
- Glassworks sibling notes:
  [SONOFF NSPanel Pro 120 hardware.md](../../frames/sonoff-nspanel-pro-120/research/hardware.md),
  [firmware-4x.md](../../frames/sonoff-nspanel-pro-120/research/firmware-4x.md), and
  [thread-rcp.md](../../frames/sonoff-nspanel-pro-120/research/thread-rcp.md)
