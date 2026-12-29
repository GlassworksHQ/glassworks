---
topic: hardware
evidence: read
---

# SONOFF NSPanel Pro Gen2: Phase 0 pre-hardware bring-up research

**Bench update.** The [hardware report](../../frames/sonoff-nspanel-pro-gen2/research/hardware.md) identifies the Gen 2 as a Rockchip **PX30-S**. Android reports the platform as `rk3326`. This corrects the earlier identification as RK3326-S.

**Status (2026-12-17): untested.** Pre-hardware public reconnaissance from SONOFF product specs,
`panel-assistant.io`, and live two-unit owner diagnostics (`panel-assistant/android` issues `#215`, `#227`,
`#231`). No unit has been examined on the bench yet. Live owner dumps already establish that the Gen2 ships
an **Android 11 `userdebug` build with `su`, SELinux permissive, `verifiedbootstate=orange`, and an unlocked
bootloader**, plus 2 GB RAM, 32 GB eMMC, dual physical relays (`/sys/class/st_relay`), dual-band Wi-Fi, and
a Silicon Labs **EFR32MG24** radio. The main Day-1 unknowns are the physical USB port / recovery pads inside
the enclosure, the Android 11 partition & U-Boot layout (FIT vs. legacy `LOADER`), relay polarity, and the
EFR32MG24 serial/firmware layout.

Device: SONOFF NSPanel Pro Gen2 (`NSPanel86PB-Relay` dim gray, `NSPanel86PW-Relay` white; FCC grantee `2APN5`,
exact Gen2 FCC ID to record from the unit on Day 1). Bench tools ready to reuse:
[`tools/nspanel-pro/recon.sh`](../../tools/nspanel-pro/recon.sh) /
[`recon.ps1`](../../tools/nspanel-pro/recon.ps1),
[`tools/shelly-xl/inspect-boot.py`](../../tools/shelly-xl/inspect-boot.py),
[`tools/shelly-xl/super-extract.py`](../../tools/shelly-xl/super-extract.py), `adb`, `fastboot`,
`rkdeveloptool`.

## Question

What actually changed in hardware and Android between the Gen1 NSPanel Pro (86P / 120P, Android 8.1) and the
NSPanel Pro Gen2 (`NSPanel86PB-Relay` / `NSPanel86PW-Relay`, Android 11), how well does it fit Glassworks as
a `full` frame, and what should we verify first on Day 1?

## How we got here

Retail listings sometimes conflate the Gen2's SoC (some blogs guess RK3566), so we checked live diagnostics
captured from two real retail Gen2 86 units (`ns_relay_4.6.0` and `ns_relay_4.7.0`, reported in
`panel-assistant/android` `#215`, `#227`, and `#231`). Those dumps settle almost every software question before
the panel even reaches the desk:

- **Same CPU core family, major system upgrade:** It runs a Rockchip **PX30-S** (4× Cortex-A35, Mali-G31,
  `board=rk30sdk`, `hardware=rk30board`, `product=PX30_Android11`). It increases storage fourfold to
  **32 GB eMMC**, moves from Android 8.1 to **Android 11 (API 30)**, adds **dual-band Wi-Fi** (2.4 + 5 GHz),
  upgrades the Zigbee/802.15.4 radio from EFR32MG21 to **EFR32MG24**, and adds **two physical 5 A mains relays**
  designed to replace a 2-gang wall switch.
- **Wide open out of the box:** Both real units report `userdebug`, `debuggable=yes`, `su` available, SELinux
  `permissive`, `verifiedbootstate=orange`, and `flash=unlocked` (`ro.boot.flash.locked=0`).
- **Clean identity separation from Gen1:** Unlike Gen1 86P and 120P (which both report `px30_evb`), Gen2
  reports `ro.product.model/device/name = PX30_Android11` and `ro.product.version = ns_relay_4.x.y`.
- **Subtle hardware changes from Gen1:** Different touch controller (`chsc_cap_touch` at `1-002e`), different
  Sensortek ambient/proximity sensor (`ls_stk3acx` / `ps_stk3acx` at `2-0048` with a world-readable raw ranged
  node at `/sys/class/st_psensor/psensor_value`), and dual relays under `/sys/class/st_relay`.

Because it pairs **Rockchip PX30-S + Android 11** with **SONOFF's 4.x firmware stack**, bring-up sits right
at the intersection of our two existing Rockchip frames: the **Shelly Wall Display XL** (Android 11, dynamic
`super`, header v2 `boot.img`, FIT `uboot.img`, mains relay) and the **SONOFF NSPanel Pro 120** (RK3326-S,
internal USB + `UBOOT` pad, SONOFF 4.x quirks, Silicon Labs Zigbee/Thread radio).

## What the sources say

| Fact | Value | Source | Confidence |
|---|---|---|---|
| Model codes | `NSPanel86PB-Relay` (dim gray), `NSPanel86PW-Relay` (white); grantee prefix `2APN5` | SONOFF specs; `panel-assistant.io` | read |
| SoC | Rockchip **PX30-S** (`rk3326`, 4× Cortex-A35, Mali-G31) | [Bench report](../../frames/sonoff-nspanel-pro-gen2/research/hardware.md) | verified |
| Identity props | `product=PX30_Android11`, `ro.product.version=ns_relay_4.6.0` / `ns_relay_4.7.0`, fingerprint `rockchip/PX30_Android11/PX30_Android11:11/RD2A.211001.002/eng.huangs....:userdebug/release-keys` | Live dumps (`#227`, `#231`) | read |
| RAM / storage | **2 GB RAM** (~1.9 GB usable), **32 GB eMMC** (31.3 GB total, ~21.4 GB free in `/data`) | SONOFF specs; live dump (`#231`) | read |
| Android / ABI | **Android 11** (API 30), `arm64-v8a,armeabi-v7a,armeabi`, **`userdebug`**, `su` present, SELinux **permissive**, `verified=orange`, `flash=unlocked` | Live dumps (`#227`, `#231`) | read |
| Display & touch | 3.95" square, **480×480**, 160 dpi (~172 physical ppi); touch `1-002e: chsc_cap_touch` (`1-003c: tp`) | SONOFF specs; live dumps (`#227`, `#231`) | read |
| Dimensions / weight | 86 × 86 × 39.5 mm, ~190 g (EU/UK 86-type wall box) | SONOFF specs | read |
| Physical relays | **2 channels** (`L Out 1`, `L Out 2`), 100–240 V~ 50/60 Hz, max **5 A per gang / 10 A total** resistive (150 W @ 240 V LED per gang). Controlled via sysfs **`/sys/class/st_relay`** | SONOFF specs; owner report (`#215`) | read |
| Radios | Dual-band Wi-Fi (2.4 GHz & 5 GHz, 802.11 b/g/n/ac/ax advertised), Bluetooth LE, **Silicon Labs EFR32MG24** (Zigbee 3.0 / Matter bridge) | SONOFF specs; `panel-assistant.io` | read |
| Sensors | Sensortek **`2-0048: ls_stk3acx` / `ps_stk3acx`**. Android proximity emits binary `0`/`1` on change; **`/sys/class/st_psensor/psensor_value`** is **world-readable** and provides ranged raw counts (baseline drifts over days, e.g. ~2000–5800 empty; +70–155 at 100 cm, +300–540 at 60 cm, +1300–3900 at 30 cm, 11k–42k at 10 cm; stable under artificial LED up to ~27k lx) | Controlled owner measurements (`#227`) | read |
| Audio | 1.5 W (8 Ω) speaker, dual digital silicon microphones | SONOFF specs | read |
| Brightness quirk | Writing both `Settings.System.SCREEN_BRIGHTNESS` and the direct backlight sysfs node causes visible flicker (Android's fade fights the immediate sysfs jump). Let Android `SCREEN_BRIGHTNESS` handle level changes; only write backlight directly for screen-off/wake if needed | Owner report + fix confirmed (`#231`) | read |
| Vendor apps & services | `com.eWeLinkControlPanel` clears `enabled_accessibility_services` on startup; Termux runs `cube` and `mosquitto` under `/data/data/com.termux/files/usr/var/service/`; bundles F-Droid on 4.x | Owner reports (`#215`, `#227`) | read |
| USB & PCB layout | **Unverified.** Expect internal USB socket (micro-USB or USB-C) and `UBOOT`/`RST`/UART pads behind the rear relay/power board — verify on Day 1 | — | untested |

## Viability

Against [bringup.md Phase 0](bringup.md#phase-0--pre-hardware-viability-and-public-recon-before-buying-or-plugging-in):

| Signal | Reading |
|---|---|
| Rockchip, Android 8+, ≥ 2 GB RAM | Yes (PX30-S, Android 11, 2 GB RAM, 32 GB eMMC) |
| Open `adb` | `userdebug` with `su` confirmed on `4.6.0`/`4.7.0`; check Day 1 whether internal USB exposes `adb` directly without touching eWeLink |
| External-button USB loader | Unlikely — expect internal USB + PCB pad (case open, like Gen1 86/120), to verify on Day 1 |
| Known secure boot | None — real units report `verifiedbootstate=orange`, `flash=unlocked`, `userdebug`, SELinux permissive |

**Call: very high (`full` frame — strongest 86 mm square panel candidate).**
With 2 GB RAM, 32 GB eMMC, Android 11, dual-band Wi-Fi, 2 physical relays, ranged raw proximity, and an
EFR32MG24 radio on an unlocked `userdebug` Rockchip build, this is the most capable small-format wall panel
we have evaluated.

**Reuse from earlier frames:**
- **From Shelly Wall Display XL (Android 11 Rockchip):** `arm64-v8a` Android 11 Magisk `boot` patch, `super`
  extraction (`super-extract.py`), `inspect-boot.py`, FIT U-Boot read-guard patcher (`@glassworks/rockusb/fit.ts`
  if Android 11 uses FIT, or `loader.ts` if legacy `LOADER`), Android 11 RRO branding/hotspot overlays, and
  relay pane architecture (adapted for 2 channels on `/sys/class/st_relay`).
- **From SONOFF NSPanel Pro 120 (RK3326-S + SONOFF 4.x):** `tools/nspanel-pro/recon.{sh,ps1}`, keeping SONOFF's
  updates intact (no eWeLink developer agreement), stopping `com.eWeLinkControlPanel` / Termux `cube` / stock
  `sshd`, and Silicon Labs EZSP/OTBR radio tooling (extended from EFR32MG21 to **EFR32MG24**, which has enough
  flash/RAM for modern EmberZNet or OpenThread RCP builds!).

## Entry points, ranked for Day 1

1. **Internal USB `adb` (case open, rear relay/power board disconnected, read-only first).** Power from a 5 V
   current-limited USB port and check whether `adbd` answers without touching eWeLink. Because the build is
   `userdebug`, `adb root` then gives immediate read-only `dd` backups of every partition.
2. **Cold RockUSB Loader via `UBOOT` pad (`2207:330d`).** Locate `UBOOT`/`RST`/`GND` pads on the Gen2 main PCB
   and verify cold Loader entry before any write, matching the NSPanel Pro 120's Kiln safety net.
3. **Warm RockUSB Loader via `adb reboot loader`** (if `adb` works). Verify `ld`/`rid`/`rfi`/`ppt`, check for
   the 32 MiB `0xCC` read wall, and confirm clean `rkdeveloptool rd` reboot twice.
4. **Debug UART** (watch-only, 3.3 V, expected 1500000 baud) only if USB fails to enumerate.
5. **Not attempted:** accepting the eWeLink ADB developer agreement (preserve stock OTA eligibility), cold eMMC
   CLK shorting, or warm MaskROM (`rkdeveloptool rd 3`).

## Day-1 runbook

Steps 1–7 are strictly read-only on the panel. Step 8 temporarily writes Copy A only if a 32 MiB read wall must be
lifted after verifying the stock loader offline, and immediately restores and read-back verifies stock Copy A.

1. **Unbox and record** (no power): exact SKU (`NSPanel86PB-Relay` / `NSPanel86PW-Relay`), FCC ID from label,
   hardware revision, and relay terminal labels (`L In`, `N In`, `L Out 1`, `L Out 2`). Redact serials and MACs.
2. **First boot, sealed and offline**, on a fused bench mains lead in an enclosure. Do not join Wi-Fi or
   eWeLink. Record shipping firmware version in Settings, then power off and **disconnect mains**.
3. **Open the case** and photograph both sides of the main board and the rear relay/power board. Disconnect the
   mains relay board completely for all bench USB work. Document:
   - screws/clips and board-to-board connector (for `recovery.json`),
   - internal USB connector type (micro-USB vs. USB-C) and location,
   - `UBOOT`, `RST`, `GND`, and `UART` pad locations,
   - SoC (`PX30-S`), 32 GB eMMC part number, dual-band Wi-Fi/BT module, and **EFR32MG24** radio module
     (including any `D0`/SWD/reset pads beside it).
4. **Power from the internal USB socket alone** (5 V / 2–3 A supply). Confirm it boots cleanly without the rear
   relay board attached. Run `tools/nspanel-pro/recon.sh usb`.
5. **If `adb` answers:** run `tools/nspanel-pro/recon.sh adb` and record:
   - `ro.product.model` (`PX30_Android11`), `ro.product.version` (`ns_relay_*`), `ro.build.fingerprint`,
     `ro.adb.secure`, `getenforce`, `ro.boot.verifiedbootstate`, `ro.boot.flash.locked`.
   - Partition layout (`/dev/block/by-name`): confirm dynamic `super` vs. flat partitions, `vbmeta` flags, and
     `boot` header version (v2 vs. v0).
   - Relay sysfs tree: `ls -la /sys/class/st_relay/` (exact filenames, permissions, default values — **do not
     write yet**).
   - Proximity & light nodes: confirm `2-0048` (`ls_stk3acx`/`ps_stk3acx`) and `/sys/class/st_psensor/psensor_value`.
   - Backlight node path and permissions (and remember `#231`'s smooth `SCREEN_BRIGHTNESS` finding).
   - Radio discovery: UART device (`/dev/ttyS5`?), permissions, `/oem/firmware/*` GBLs for EFR32MG24, and
     whether Zigbee is run by `com.eWeLinkControlPanel`, Termux `cube`, or a native daemon.
   - Listeners and stock daemons: check `sshd` (port 22), `mosquitto`, Termux services, and `rootsudaemon.sh`.
6. **Prove RockUSB Loader (`2207:330d`)** via `adb reboot loader` and via the cold `UBOOT` pad. Probe the
   32 MiB (`LBA 65536`) read wall with `recon.sh rockusb`, dump and SHA-256 hash the stock low-32-MiB partitions
   (`gpt`, `uboot`, and `trust`/`vbmeta` if below LBA 65536) **before any write**, and confirm `rkdeveloptool rd`
   returns to Android twice.
7. **Offline loader verification (read-only, mandatory before any Copy-A write):**
   - Check the saved stock `uboot.img` with `@glassworks/rockusb` (`fit.ts` vs. `loader.ts`) to confirm signature
     status, identical dual copies (Copy A == Copy B), and exact read-guard offset. Stop unless the loader format,
     copies, and proposed patch are verified for this device.
8. **Full stock backup (off-repo, writes flash temporarily if read-walled):**
   - Preserve the unmodified stock `uboot.img` saved in step 6 separately (never overwrite it with a dump captured
     while Copy A is patched).
   - Capture and SHA-256 hash all GPT partitions (`gpt`, `uboot` from step 6, `trust`, `vbmeta`, `boot`,
     `recovery`, `misc`, `dtbo`, `backup`, `security`, `oem`, `super`, and any other reported partitions; read
     `boot` twice) — or capture a full raw eMMC image alongside the unmodified stock `uboot.img`. If using RockUSB
     over a 32 MiB read wall, lift the guard on Copy A only, capture the high partitions, and immediately restore +
     read-back verify stock Copy A.
   - Unpack `boot.img` (`inspect-boot.py`) and `super.img` (`super-extract.py`) outside the repo; inspect
     `init.*.rc`, DTB (relay GPIOs, EFR32MG24 UART + reset/bootload GPIOs, `ps_stk3acx`, `chsc_cap_touch`),
     `RSCE` logo format, and `com.eWeLinkControlPanel` relay/radio handling.
9. **Bench relay & radio checks (Day 2, after backup):**
   - On an enclosed, fused mains bench rig, verify `/sys/class/st_relay/*` channel mapping (`L Out 1` vs.
     `L Out 2`) and polarity (`0`/`1`), plus safe power-on default state.
   - With SONOFF's app/Termux stopped, query the EFR32MG24 over UART (ASH `RST` → EZSP version, bootloader
     version, `/oem` GBL SHA-256 and pinout) before touching any radio firmware.

## Open questions

- What is the Gen2's exact FCC ID, internal USB connector type (micro-USB vs. USB-C), and `UBOOT`/`RST`/UART
  pad layout?
- Does Android 11 on the Gen2 use a dual-copy **FIT** `uboot.img` (like Shelly XL) or legacy `LOADER` (like
  NSPanel Pro 120), and does it enforce the 32 MiB `0xCC` RockUSB read wall?
- What are the exact filenames, permissions, and on/off values under `/sys/class/st_relay/`, and are the
  relays latching or non-latching?
- Which UART, baud rate, flow control, GPIO reset/bootloader pins, and stock GBL firmware does the **EFR32MG24**
  use — and can we support both Zigbee coordinator (ZHA/Z2M) and OpenThread RCP cleanly with verified stock
  recovery?
- Does the Gen2 ship SONOFF's `sshd` / `rootsudaemon.sh` / five-reboot recovery counter from Gen1 4.x?

## Sources

- [panel-assistant.io: Sonoff NSPanel Pro Gen2 86](https://panel-assistant.io/hardware/panels/sonoff/nspanel-pro-gen2-86/)
- `panel-assistant/android` owner reports and diagnostics:
  [issue #215 (Gen2 relays & Termux services)](https://github.com/panel-assistant/android/issues/215),
  [issue #227 (two-unit hardware dump & `ps_stk3acx` measurements)](https://github.com/panel-assistant/android/issues/227),
  [issue #231 (full diagnostics & brightness flicker fix)](https://github.com/panel-assistant/android/issues/231)
- Glassworks sibling notes:
  [SONOFF NSPanel Pro 120 hardware.md](../../frames/sonoff-nspanel-pro-120/research/hardware.md),
  [firmware-4x.md](../../frames/sonoff-nspanel-pro-120/research/firmware-4x.md), and
  [Shelly Wall Display XL hardware.md](../../frames/shelly-wall-display-xl/research/hardware.md)
