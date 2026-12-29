---
topic: hardware
evidence: read
---

# LinknLink Display iSG (iSG Display / iSG Display Max): Phase 0 pre-hardware bring-up research

**Status (2026-12-28): untested.** Pre-hardware public reconnaissance from LinknLink product pages and
knowledge base (`kb.linknlink.com`), distributor/FCC listings (`CPF1056`, FCC ID `BXBI10261303`, LinknLink
grantee `2A9BE`), and Home Assistant community threads (`community.home-assistant.io`, `hacf.fr`,
`smarthomejunkie.net`). No LinknLink Display iSG unit has been examined on a Glassworks bench yet.

Public documentation points to an **Allwinner-based 64-bit Android** 10.1" (1280×800) always-on touchscreen
panel with **4 GB RAM**, **32 GB storage**, a **Micro-USB** (standard *iSG Display*) or **USB-C** (*iSG
Display Max*) ADB port, an **SD card slot**, official Allwinner **PhoenixCard** (`PhoenixCard_V4.2.9`) 64-bit
`.img` SD-card recovery images, an ambient brightness sensor, a built-in speaker, **no camera and no
microphone**, and **Zigbee 3.0** (external USB dongle on early *iSG Display* units; built-in radio on *iSG
Display Max*). Because LinknLink ships an **Allwinner A523** (`sun55i`, 8-core 1.8 GHz) on the *iSG Display
Max* — while older *iSG Display* sheets list a 1.5 GHz quad-core Allwinner and the separate headless *iSG Box
SE* uses a Rockchip RK3528 — Day-1 bench recon must first verify the exact SoC, Android API level, verified
boot / FEL posture, and built-in Zigbee chip and bus before deciding between a `full` frame (rooted boot
patch + FEL/fastboot Kiln install) and a `device` frame (unrooted `generic-android` + Kiln USB install).

Device: LinknLink Display iSG family — **iSG Display** (Gen 1, Micro-USB) and **iSG Display Max** (model
`CPF1056`, FCC ID `BXBI10261303`, USB-C). Bench tools ready to run:
[`tools/linknlink-isg/recon.sh`](../../tools/linknlink-isg/recon.sh),
[`tools/linknlink-isg/recon.ps1`](../../tools/linknlink-isg/recon.ps1), `adb`, `fastboot`, `sunxi-fel`.

## Question

Which exact hardware and Android platform power the LinknLink Display iSG (`iSG Display` vs. `iSG Display
Max`), how well does it fit [Glassworks principles](../principles.md), should it target a rooted `full` frame
or an unrooted `device` frame, and what is the safest read-only Day-1 bench sequence to capture its identity,
security posture, radio hardware, and byte-exact stock backup?

## How we got here

LinknLink markets three distinct "iSG" (Intelligent Super Gateway) form factors that community posts
frequently conflate. Separating them before touching hardware avoids applying the wrong flasher or SoC
assumptions:

1. **iSG Box / iSG Box SE (headless TV-box gateway — out of scope for Display bring-up):** Rockchip
   **RK3528** (quad-core Cortex-A53, 4 GB RAM, 64 GB eMMC), flashed over USB-A↔USB-A with Rockchip
   `FactoryTool` and a paperclip reset button inside the `AV` jack.
2. **iSG Display (Gen 1 touchscreen):** 10.1" 1280×800 IPS display on a digital-photo-frame-derived chassis,
   **Micro-USB** port on the side (used for ADB in LinknLink's log-collection guide), USB-A port, SD card
   slot, DC power input, and a bundled external USB Zigbee dongle. Distributor sheets cite a **quad-core
   1.5 GHz** CPU with 4 GB RAM / 32 GB storage; LinknLink's recovery guide uses **Allwinner `PhoenixCard`
   (`PhoenixCard_V4.2.9`)** with a 64-bit `.img` file, confirming an Allwinner 64-bit SoC (exact chip —
   likely A133/A133P or H616/H618 — to confirm on Day 1).
3. **iSG Display Max (model `CPF1056`, FCC ID `BXBI10261303`):** 10.1" 1280×800 IPS display
   (`257 × 180 × 26 mm`), **Allwinner A523** (`sun55i` / `sun55iw3`, octa-core Cortex-A55 up to 1.8 GHz,
   Mali-G57 MC1), **4 GB RAM**, **32 GB eMMC**, **USB-C** port (5 V / 2–3 A power + ADB + optional Ethernet
   adapter), **USB-A** port, **SD card slot**, built-in **Zigbee 3.0** radio, built-in speaker, ambient
   brightness sensor, desktop magnetic stand + wall hanging plate, and **no camera or microphone** (positioned
   as privacy-first). Also recovers via Allwinner `PhoenixCard_V4.2.9` + 64-bit `.img`.

Note that model code `CPF1056` (originally an OEM 10.1" Wi-Fi digital photo frame chassis, also sold under
eco4life/SonicGrace branding) appears on both quad-core and octa-core distributor listings — another reason
to read live `getprop`, `/proc/cpuinfo`, and `/proc/device-tree/compatible` on the actual bench unit rather
than trusting retail sheets.

### Fit with Glassworks principles

Out of the box, LinknLink ships an Android launcher paired with a **Termux** backend running a local Home
Assistant container, Zigbee2MQTT / ZHA, and vendor management services (`remotectl`, Termux SSH on TCP port
`8022`). Under [docs/principles.md](../principles.md), Glassworks is **not** a Home Assistant server:

- **Home Assistant stays the brain** on the user's own HA host; Glassworks turns the Display iSG into a clean,
  local-only, always-on 10.1" wall/desk ESPHome dashboard panel.
- **No vendor remote shells or cloud bridges:** Stock iSG firmware drew community scrutiny in late 2025 for
  running Termux `sshd` on port `8022` (with default credentials in early builds) and a `remotectl` WebShell
  daemon. On a rooted `full` frame, the frame agent must stop/disable those services and lock down ADB; on an
  unrooted `device` frame, Kiln must document or reversibly disable the vendor launcher and Termux background
  services where Android permits.
- **Built-in Zigbee radio (Display Max):** LinknLink documents two firmware modes for the internal Zigbee
  radio (*iSG Version* vs. one-way *ZHA Version*). **Do not trigger LinknLink's one-way ZHA flash on Day 1**
  before identifying the radio chip (Silicon Labs EFR32 vs. Telink TLSR8258 vs. other) and serial bus
  (`/dev/ttyS*` vs. internal USB `/dev/ttyUSB*`/`ttyACM*`). If it is an EFR32 on UART/USB, Glassworks'
  existing Silicon Labs radio pane (`radio-mode`, `serial-bridge`, Zigbee/Thread) may apply cleanly; if it is
  a non-Silicon-Labs chip, leave it untouched until evaluated.
- **Recovery safety net:** Official Allwinner `PhoenixCard` 64-bit `.img` SD-card recovery packages mean two
  huge advantages for Phase 0/1: (1) we can inspect an official stock `.img` offline before touching flash,
  and (2) if the board boots SD before eMMC (standard Allwinner BROM order), SD-card recovery gives an extra
  physical way back — though Glassworks still requires byte-exact stock eMMC backups before any write.

## What the sources say

| Fact | Value | Source | Confidence |
|---|---|---|---|
| Variants & model codes | **iSG Display** (Gen 1, Micro-USB side port) and **iSG Display Max** (USB-C, model `CPF1056`, FCC ID `BXBI10261303`; LinknLink FCC grantee code `2A9BE`) | `linknlink.com`; `kb.linknlink.com`; distributor specs | read |
| SoC | **iSG Display Max:** Allwinner **A523** (`sun55i` / `sun55iw3`, 8× Cortex-A55 @ 1.8 GHz, Mali-G57 MC1). **iSG Display (Gen 1):** Quad-Core 1.5 GHz Allwinner (64-bit, exact SoC unverified). *(Note: headless iSG Box SE is Rockchip RK3528 — different platform.)* | `linknlink.com`; `kb.linknlink.com`; distributor specs | read |
| RAM / storage | **4 GB RAM**, **32 GB internal storage**, external SD/TF card slot | `linknlink.com`; `kb.linknlink.com` | read |
| Android & ABI | Android (exact version abstracted in public specs — likely Android 11–14 on A523; 64-bit `.img` confirmed by PhoenixCard guide; `arm64-v8a` expected). Standard Android Settings reachable via `iSG Settings → System Settings` and sideloading supported | `kb.linknlink.com`; `linknlink.com` | read (version untested) |
| Display | 10.1" IPS capacitive touchscreen, **1280 × 800** landscape (check native panel orientation & density on Day 1) | `linknlink.com`; `kb.linknlink.com` | read |
| Dimensions & mount | **257 × 180 × 26 mm** (`iSG Display Max`); magnetic desktop stand + wall-mount hanging plate | `linknlink.com`; `kb.linknlink.com` | read |
| Power & battery | Corded DC power (**no internal battery**; ~5 W active idle). Check exact power connector on bench unit: DC barrel jack vs. USB-C 5 V / 2–3 A | `linknlink.com`; `hacf.fr` | read |
| Ports | **iSG Display:** Micro-USB (side, ADB), USB-A, SD card slot, DC-in. **iSG Display Max:** USB-C (power/ADB/Ethernet adapter), USB-A, SD card slot | `kb.linknlink.com`; `smarthomejunkie.net` | read |
| Audio & camera | Built-in **speaker**; **no camera** and **no microphone** (privacy-first positioning — confirm via `dumpsys media.camera` & `audio_flinger` on Day 1) | `linknlink.com` | read |
| Sensors | Built-in **ambient brightness sensor**; check accelerometer / G-sensor and proximity sensor on Day 1 | `linknlink.com`; `ozsmartthings.com.au` | read |
| Wireless & Zigbee | Dual-band Wi-Fi (2.4 / 5 GHz), Bluetooth, Matter; **Zigbee 3.0** (external USB dongle on Gen 1; built-in radio on Display Max with *iSG* vs. one-way *ZHA* firmware — exact chip & serial port unverified) | `linknlink.com`; `kb.linknlink.com` | read |
| Vendor software & open ports | Android iSG launcher + **Termux** (`com.termux`) hosting Home Assistant / Z2M containers; community security audits documented Termux **SSH on TCP port `8022`** and a **`remotectl`** WebShell binary | `kb.linknlink.com`; `community.home-assistant.io` | read |
| Official USB ADB | Documented in LinknLink's KB for pulling `logcat` over USB (Micro-USB on iSG Display, USB-C on Display Max, enumerating as Android Composite ADB Interface) | `kb.linknlink.com` | read |
| Official OS recovery | Allwinner **`PhoenixCard_V4.2.9`** burning a 64-bit `.img` onto a >5 GB SD card (`iSG Display (64-bit)` / `iSG Display Max (64-bit)`) | `kb.linknlink.com` | read |
| Bootloader / AVB / FEL | **Unverified.** Check `ro.boot.verifiedbootstate`, `ro.boot.flash.locked`, `ro.build.type`, `ro.adb.secure`, `getenforce`, `vbmeta` flags, and whether Allwinner FEL (`1f3a:efe8`) is reachable via external button/pinhole or PCB pad without secure boot fuses | — | untested |

## Viability

Against [bringup.md Phase 0](bringup.md#phase-0--pre-hardware-viability-and-public-recon-before-buying-or-plugging-in):

| Signal | Reading |
|---|---|
| Allwinner Android 8+, ≥ 2 GB RAM | **Yes** — 4 GB RAM, 32 GB storage, 64-bit Android on Allwinner (`A523` on Max; quad-core Allwinner on Gen 1). Plenty of headroom for both GeckoView Web and Vitro dashboards |
| Open `adb` / sideloading | **High likelihood** — LinknLink's own KB documents USB ADB log collection and Android System Settings / APK sideloading |
| External-button USB loader (FEL) | **Unverified** — PhoenixCard confirms Allwinner BROM/SD boot order; FEL (`1f3a:efe8`) entry button/pinhole vs. internal PCB pad and secure-boot fuse state must be checked on Day 1 |
| Known secure boot | **None reported**, but Android 13/14 Allwinner A523 BSPs often ship with AVB 2.0 / `vbmeta` enabled or disabled per vendor config — must verify on live unit before attempting any `boot` patch |

**Call: High (`device` frame at minimum; strong `full` frame candidate if bootloader/AVB is unsigned and
FEL/fastboot is open).**

Two clean paths depending on Day-1 bench results:

- **Path A — `full` frame (if `verifiedbootstate=orange` / AVB disabled or unlocked, no ROTPK fused, and clean
  FEL / fastboot / root backup path):**
  - Persistent Magisk (`arm64-v8a`) on `boot` (or `init_boot` on Android 13+ GKI — verify partition layout on
    Day 1!), leaving `super` untouched.
  - Frame agent disables Termux/HA containers, port `8022` SSH, `remotectl`, and open TCP ADB (`5555`), locks
    down USB ADB with `ro.adb.secure=1` + `glassworks_adb_keys`, and exposes the built-in Zigbee radio (if
    Silicon Labs EFR32) and ambient light sensor cleanly.
  - Note for Kiln: `@glassworks/fel` currently implements the **Allwinner A133 (`0x1855`)** memory map only
    (`kiln/packages/fel/README.md`). If Display Max is **A523 (`sun55i`)** and needs FEL in Kiln, extending
    `@glassworks/fel` + building an A523 RAM U-Boot (or using unlocked stock fastboot / `adb` if available)
    will be the key Phase 2/5 engineering item.
- **Path B — `device` frame on `generic-android` (if AVB/secure boot is enforced or signed):**
  - Per [bringup.md](bringup.md#purpose-scope-and-safety-boundaries), do **not** bypass signed boot or locked
    bootloaders. Ship an unrooted `device` frame on `dev.glassworks.generic_android` (`arm64-v8a`) with
    `mayHaveBattery = false`, Kiln USB ADB install (reversibly disabling the stock iSG launcher and Termux
    services via `pm disable-user --user 0` and setting Glassworks as `HOME` / Device Owner), and on-device
    APK install fallback.

## Entry points, ranked for Day 1

All Day-1 steps below are strictly **read-only** on the panel until a verified backup exists.

1. **USB `adb` (sealed enclosure, read-only first).** Power the 10.1" display from its own DC supply (or a
   5 V / 3 A-capable powered USB chain — do not power a 10.1" screen off a 0.5 A laptop port alone) and
   connect a **USB-A to USB-C** (Display Max) or **USB-A to Micro-USB** (iSG Display) data cable. Run
   `tools/linknlink-isg/recon.ps1 usb` (Windows) or `tools/linknlink-isg/recon.sh usb` (macOS/Linux). If
   `adb` does not enumerate out of the box, check `iSG Settings → System Settings → Developer Options → USB
   debugging` (do not sign into any cloud account).
2. **Stock `fastboot` single-variable probe (read-only).** Only if `adb` works (or via external key combo),
   check `adb reboot bootloader` and query individual variables with `recon.{ps1,sh} fastboot` (**never** run
   `fastboot getvar all` blindly). Check `unlocked`, `secure`, `is-userspace`, `slot-count`, and whether
   `boot` vs. `init_boot` exists.
3. **Allwinner FEL mode (`1f3a:efe8`, read-only `sunxi-fel version` / `sid`).** Test external buttons /
   reset pinhole held at cold power-on with USB data cable attached (check whether `1f3a:efe8` enumerates).
   Read SoC ID and SID only — do not run arbitrary SPLs before verifying the exact SoC and DRAM config.
4. **Offline stock PhoenixCard `.img` inspection (zero risk to hardware).** If LinknLink's public support
   page offers the official `PhoenixCard` `.img` for this exact SKU, unpack it offline in `dumps/` (never
   commit vendor binaries) to read `boot0` DRAM timings, U-Boot secure-boot / fastboot strings, `vbmeta`
   flags, partition table (`sys_partition.fex`), `build.prop`, `init.*.rc`, and the Zigbee daemon/firmware
   before writing a single byte to the panel.
5. **Debug UART (only if USB and FEL fail).** Open the rear housing only after ruling out sealed-case USB
   access; verify 3.3 V idle level on `TX` before connecting an adapter (`115200 8N1` typical on Allwinner).
6. **Not attempted on Day 1:**
   - Do **not** trigger LinknLink's one-way *ZHA Version* Zigbee firmware upgrade until the stock radio chip,
     port, and firmware are documented.
   - Do **not** run `PhoenixCard` burn or write any partition before capturing and SHA-256-verifying the
     panel's stock partitions.

## Day-1 runbook

Steps 1–6 are strictly read-only on the panel.

1. **Unbox and record (no power):**
   - Exact product name on box & rear label (*iSG Display* vs. *iSG Display Max*), model code (`CPF1056` or
     other), FCC ID, rated voltage/current, and physical dimensions (measure W × H × D and bezel widths in mm
     for a future `design/frame.json`).
   - Photograph front, back, ports, buttons, and any reset pinhole (redact serial numbers and MAC addresses).
   - Confirm power supply type (DC barrel vs. USB-C) and included accessories (desk stand, wall plate, USB
     Zigbee dongle, Ethernet adapter).
2. **First boot, sealed and offline:**
   - Power on without joining Wi-Fi or linking a LinknLink cloud account.
   - Open `iSG Settings → System Settings → About` and note the Android version, build number, iSG software
     version, and whether Developer Options / USB Debugging is already enabled.
3. **USB & ADB recon (`tools/linknlink-isg/recon.ps1` or `recon.sh`):**
   - Connect USB-A→USB-C (or USB-A→Micro-USB) data cable (keep the panel's power supply connected if it uses a
     separate DC jack, or use a 5 V / 3 A powered USB path).
   - Run `recon usb` — record exact USB `VID:PID`, manufacturer/product strings, and whether `adb` enumerates
     unauthenticated (`ro.adb.secure=0`) or prompts for RSA authorization.
   - Run `recon adb` to capture all 10 read-only inventory files under `dumps/linknlink-isg-<timestamp>/adb/`.
4. **Review the captured inventory for the key go / no-go decisions:**
   - **Identity & SoC (`01-identity.txt`, `03-cpu-mem-storage.txt`):** `ro.product.*`, `ro.board.platform`,
     `ro.hardware`, `ro.build.fingerprint`, `ro.build.version.release`/`sdk`, `ro.product.cpu.abilist`,
     `/proc/cpuinfo`, `/proc/device-tree/compatible`, RAM (`MemTotal`), `zram`, eMMC partitions (`by-name`,
     dynamic `super`, `boot` vs. `init_boot`, `boot_a`/`boot_b` A/B slots, `bootlogo`/`bootloader`).
   - **Security & root posture (`01-identity.txt`, `02-getprop.txt`, `08-init-and-scripts.txt`):**
     `ro.build.type` (`user` vs. `userdebug`), `ro.debuggable`, `ro.adb.secure`, `service.adb.tcp.port`,
     `getenforce`, `ro.boot.verifiedbootstate`, `ro.boot.flash.locked`, `ro.boot.vbmeta.device_state`,
     `ro.oem_unlock_supported`, `su` presence, `dumpsys device_policy` (any Device Owner?).
   - **Display, sensors & audio (`01-identity.txt`, `06-hardware-nodes.txt`, `07-sensors-audio-radios.txt`):**
     `wm size` / `wm density`, native rotation (`ro.surface_flinger.primary_display_orientation` /
     `ro.sf.hwrotation`), `/sys/class/backlight/*`, ambient light sensor (`dumpsys sensorservice` + I²C
     driver), accelerometer, proximity sensor, thermal zones (`soc-thermal`), `dumpsys media.camera`
     (confirm zero cameras and check whether `FEATURE_CAMERA_ANY` is erroneously set), speaker/mic HALs.
   - **Zigbee radio & USB host (`06-hardware-nodes.txt`, `07-sensors-audio-radios.txt`, `10-processes-dmesg.txt`):**
     `/dev/ttyS*`, `/dev/ttyUSB*`, `/dev/ttyACM*`, `/sys/bus/usb/devices/*` (VID:PID of any internal USB
     Zigbee bridge such as CP210x / CH340 / EFR32), and Zigbee firmware/daemon paths.
   - **Vendor daemons & open network ports (`05-packages-and-home.txt`, `08-init-and-scripts.txt`,
     `09-network.txt`, `10-processes-dmesg.txt`):** exact LinknLink package names, `HOME` activities,
     `com.termux`, listening ports (`5555`, `8022`, `8123`, `1883`), `remotectl`, `/vendor/overlay`,
     `bootanimation.zip` locations.
   - **Sleep & unprivileged node check:** verify whether `/sys/class/backlight/*` and thermal/light nodes are
     readable by unprivileged apps and whether `dumpsys battery` confirms no battery.
5. **Check bootloader & FEL entry (read-only):**
   - If `adb` is root-capable (`userdebug` + `adb root`, run manually and logged), run `recon backup` to
     capture and SHA-256-verify all non-userdata partitions (with double-read of the boot chain) before
     rebooting into any bootloader mode.
   - Test `adb reboot bootloader` → `recon fastboot` (single-var only) and record `unlocked`, `secure`,
     `slot-count`, and partition sizes.
   - Test cold FEL entry (`1f3a:efe8`) via external button / pinhole + `recon fel` (`sunxi-fel version`).
6. **Decide frame kind and record findings:**
   - Move verified bench findings into `frames/linknlink-display-isg/research/hardware.md` (or the exact
     chosen frame id once the SKU is confirmed) using the checklist below, redact all serials/MACs/tokens,
     and archive dumps outside the repo before starting Phase 2/3.

## Hardware checklist (to fill in on Day 1)

| Question | LinknLink Display iSG (bench-verified values go here) |
|---|---|
| Exact SKU, model code, FCC ID | *(record from box/label — e.g. iSG Display vs. iSG Display Max `CPF1056` / `BXBI10261303`)* |
| SoC, RAM, storage, PMIC | *(verify A523 `sun55i` vs. quad-core Allwinner, 4 GB RAM, 32 GB eMMC, AXP PMIC)* |
| Recovery mode & how to enter it | *(verify FEL `1f3a:efe8` button/pad, stock fastboot, PhoenixCard SD boot)* |
| Console / case opened? | *(aim for sealed case via USB ADB + external button/SD; record UART if opened)* |
| Secure boot / AVB enforced? | *(verify `verifiedbootstate`, `flash.locked`, `vbmeta` flags, eFuse / ROTPK)* |
| Bootloader quirk / read path | *(verify `adb root`, fastboot `get_staged`/read-back, or FEL RAM U-Boot)* |
| Root method & ABI | *(verify `arm64-v8a`, `boot` vs. `init_boot` header version, A/B vs. A-only, `preinitDevice`)* |
| Android version, `build.type`, SELinux | *(verify API level, `user`/`userdebug`, `test-keys`/`release-keys`, Enforcing/Permissive)* |
| Display size, orientation | *(verify 1280×800, density, native panel orientation, `boot.rotate` if any)* |
| Early splash & boot animation | *(verify `bootlogo` / `bootloader` partition vs. `boot.img`; `bootanimation.zip` path)* |
| Branding RROs | *(verify `/vendor/overlay` & `ServiceWifiResources` overlayable name)* |
| Radios (chip, bus) | *(verify Wi-Fi/BT chip and internal Zigbee chip + `/dev/tty*` or USB VID:PID)* |
| Sensors | *(verify ambient light sensor, G-sensor, proximity, `soc-thermal`, no battery)* |
| Audio & camera | *(verify speaker, confirm no mic / no camera, check `FEATURE_CAMERA_ANY`)* |
| Vendor daemons that fight a kiosk | *(verify LinknLink launcher, `com.termux`, HA/Z2M, `remotectl`, port `8022` SSH)* |
| Stock ADB posture & hardening | *(verify `ro.adb.secure`, `tcp:5555`, `adbd` key check, `AdbDebuggingManager`)* |
| Undo path | *(restore stock `boot`/`vbmeta` from verified backup + re-enable vendor packages, or PhoenixCard stock `.img`)* |

## Open questions

- **Which exact SKU is on the bench?** Gen 1 *iSG Display* (Micro-USB, quad-core 1.5 GHz, external USB Zigbee)
  or *iSG Display Max* (`CPF1056`, USB-C, Allwinner A523 8-core 1.8 GHz, built-in Zigbee)?
- **What Android version and partition layout does it ship?** Android 11/12 (`boot` ramdisk) vs. Android 13/14
  GKI (`init_boot` ramdisk + A/B slots), and is `ro.build.type` `user` or `userdebug`?
- **Is secure boot / AVB enforced?** If `vbmeta` verification is disabled and no ROTPK is fused, a `full`
  frame with persistent Magisk on `boot`/`init_boot` is viable; if AVB/secure boot is enforced, it becomes an
  unrooted `device` frame on `generic-android`.
- **Is FEL (`1f3a:efe8`) reachable without opening the case?** And if the SoC is Allwinner A523 (`sun55i`),
  does stock U-Boot already expose unlocked fastboot, or would Kiln need A523 support in `@glassworks/fel`?
- **What chip drives the built-in Zigbee 3.0 radio on the Display Max?** Silicon Labs EFR32 (reusable with our
  existing radio stack) or Telink/other, and is it on a SoC UART (`/dev/ttyS*`) or an internal USB bridge?
- **Does Device Admin `lockNow` cleanly power off the 10.1" backlight** without display wake artifacts, and
  does the ambient light sensor stream reliably to unprivileged apps?
