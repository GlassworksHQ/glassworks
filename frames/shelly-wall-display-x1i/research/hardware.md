---
topic: hardware
evidence: verified
---

# Shelly Wall Display X1i: Day-1 bring-up research and bench log

**Status (2026-12-20): working.** Full Day-1 bench recon, byte-exact stock backup, and stock U-Boot restore
completed on a real Shelly Wall Display X1i (`Cally`, `vCally.8f774e3`, stock Stargate `2.7.1-857d7175`).
Holding the rear pinhole button while plugging in a USB-A→USB-C cable enters Rockchip RockUSB Loader
(`2207:330d`) with no disassembly. Stock `uboot.img` is an unsigned dual-copy legacy `LOADER  ` image with
the same 32 MiB `0xCC` read wall as the XL and NSPanel Pro 120; `@glassworks/rockusb`'s `loader.ts` lifted
the guard on Copy A with zero code changes, archived full `boot` (2×), `recovery`, `baseparameter`, and
`super` (3.1 GiB), and restored stock Copy A byte-for-byte. Stock Android boots with `ro.adb.secure=0`,
`verifiedbootstate=orange`, `flash.locked=0`, `vbmeta` verification disabled, and SELinux `Permissive`.
Nothing remains modified on the unit.

Device: Shelly Wall Display X1i (`SAWD-6A1XX10EU0`, codename **Cally**, Bluetooth ID `0x3006`, FCC grantee
`2BDC6`). Bench tools ready to reuse: [`tools/shelly-xl/recon.sh`](../../../tools/shelly-xl/recon.sh),
[`inspect-boot.py`](../../../tools/shelly-xl/inspect-boot.py),
[`super-extract.py`](../../../tools/shelly-xl/super-extract.py), `adb`, `fastboot`, `rkdeveloptool`, and
[`@glassworks/rockusb`](../../../kiln/packages/rockusb/src/index.ts).

## Question

Can the Shelly Wall Display X1i become a `full` Glassworks frame — cleanly backed up, rooted via an unsigned
boot path with zero exploits, and reversible back to stock — and what should we probe first when the unit
arrives?

## How we got here

The X1i (`Cally`, announced July 2026) sits on Shelly's modern **`WallDisplayV2`** Android 11 (`arm64-v8a`)
OTA track alongside the Wall Display XL (`Blake`, RK3566, already a stable Glassworks frame) and Wall Display
X2i (`Jenna`, RK3326-S). Unlike the legacy MediaTek/Unisoc Shelly Wall Display and X2, the X1i uses a Rockchip
**RK3326-S** SoC — the same processor family we already support in the SONOFF NSPanel Pro 120 — paired with
Shelly's Android 11 stack from the XL.

Two findings from public sources shape the entire bring-up plan:

1. **1 GB RAM on 64-bit Android 11.** Shelly's official Knowledge Base lists **1 GB RAM** and 8 GB flash — half
   the RAM of the Wall Display XL, Aqara S1 Plus, and NSPanel Pro 120. On 64-bit Android 11, GeckoView + a
   full Home Assistant web dashboard will hit severe `lowmemorykiller` pressure (similar to what we measured on
   the 1.5 GB lululemon Studio Mirror in
   [mirror-memory.md](../../lululemon-mirror/research/mirror-memory.md)). **Vitro** is likely essential
   on this panel and should be benchmarked on Day 2 as a potential default engine candidate.
2. **Firmware 2.8.4–2.8.7 UI/ADB hardening vs. RockUSB Loader.** Community reports on the sibling XL and X2i
   show Shelly removed the `About Device` tap-unlock for Developer Options in `2.8.4`, enabled ADB key
   authorization in the `2.8.5` security package, and added an unconditional Device Owner persistent-HOME
   watchdog (removing *Uninstall all updates*) in `2.8.6`–`2.8.7`. On the Wall Display XL, Glassworks' Kiln
   flow already works through `2.8.6` (and is expected to work on `2.8.7`, see
   [XL hardware.md](../../shelly-wall-display-xl/research/hardware.md#shelly-287-compatibility))
   because it enters **RockUSB Loader** directly rather than relying on the vendor UI unlock or an Android-side
   privilege escalation. On the sibling X2i (same RK3326-S + Android 11), `panel-assistant.io` confirmed
   `adb reboot loader` enters RockUSB Loader and hits the **exact same 32 MiB (`LBA 65536`) `0xCC` read wall**
   we already solved on the XL and NSPanel Pro 120.

Note on community root scripts: `RapierXbox/ShellyElevate`'s `tools/install.py` documents an Android-side
privilege-escalation path on `WallDisplayV2` `user` builds (abusing permissive SELinux + Rockchip's
`flash_img` `dd` service to forge `/cache/.update_verified` for `check_stargate_update.sh`, noted as verified
on X2i and X1i). Per [bringup.md](../../../docs/research/bringup.md#purpose-scope-and-safety-boundaries), Glassworks does **not** use
OS exploits or forge update gates: we use an unlocked, unsigned RockUSB Loader + byte-exact backup + Magisk
`boot` patch if the bootloader is unsigned, or fall back to an unrooted `device` frame if signed boot is
enforced.

## What the sources say

| Fact | Value | Source | Confidence |
|---|---|---|---|
| Model / codename | `SAWD-6A1XX10EU0`, codename `Cally`, Bluetooth ID `0x3006`, OTA track `WallDisplayV2` | Shelly KB; `ShellyElevate` `DeviceModel.java`; `panel-assistant.io` | read |
| SoC | Rockchip **RK3326-S**, 4× Cortex-A35 up to 1.5 GHz, Mali-G31 | Shelly KB | read |
| RAM / storage | **1 GB RAM**, 8 GB flash | Shelly KB | read |
| Android / ABI | **Android 11** (API 30), `arm64-v8a`, `user` build (X2i/XL sibling) | Shelly KB; `ShellyElevate`; `panel-assistant.io` | read |
| Display | 4-inch square, **720×720**, 5-point capacitive touch | Shelly KB | read |
| Dimensions / weight | 86.5 × 86.5 × 35.7 mm (163 g) with power base; 86.5 × 86.5 × 11 mm (113 g) display only | Shelly KB | read |
| Radios | Wi-Fi 6 dual-band (2.4 GHz & 5 GHz), Bluetooth 5.0; **no Zigbee/Thread radio** | Shelly KB | read |
| Power & USB-C | 100–240 V~ 50/60 Hz via interchangeable power base; **rear USB Type-C** (5 V / 1 A input, 5 V / 0.5 A output, OTG). **Use USB-A to USB-C cable** (X2i sibling rejects C-to-C) | Shelly KB; `panel-assistant.io` (X2i) | read |
| Power base / relays | Interchangeable i-series base: ships with **1-output 5 A relay** + `SW` input; optional **2-output 5 A base**. Relays are inert on USB power (require mains base) | Shelly KB; `panel-assistant.io` (X2i) | read |
| Relay interface leads | Sysfs candidates `/sys/class/strelay/relay1`, `relay2` (or `/sys/devices/platform/leds/red_enable`, `green_enable`); init props `cloud.shelly.cally.relay1`, `relay2`. `invertRelay` is **false** for `Cally` in `ShellyElevate` (unlike XL `Blake`'s `0 = on`); **verify before driving mains** | `ShellyElevate` `DeviceModel.java`, `DeviceHelper.java` | read |
| UART base lead | `Stargate.apk` on XL mapped `vJenna` (X2i) to `/dev/ttyS5`; `ShellyElevate` `UartHelper.java` probes `/dev/ttyS5` at 57600 baud for STES dimmer/metering backplates — check whether X1i wires `ttyS5` | [XL hardware-interfaces.md](../../shelly-wall-display-xl/research/hardware-interfaces.md); `ShellyElevate` | read, sibling lead |
| Sensors | Ambient light (LUX), proximity sensor; **no temperature or humidity sensor** (explicitly documented as absent; requires external paired sensor) | Shelly KB; `ShellyElevate` | read |
| Audio | 1 W speaker, built-in microphone | Shelly KB | read |
| Buttons / input leads | `ShellyElevate` declares `.powerButton()` and `inputEvents("/dev/input/event3", "/dev/input/event5")`, `0` front touch buttons, `1` SW input, `panelMinBacklight(3)` | `ShellyElevate` `DeviceModel.java` | read |
| Backlight caveat | X2i (`Jenna`) denies `/sys/class/backlight/...` with `EACCES` and requires `Settings.System.SCREEN_BRIGHTNESS` + PowerManager sleep; verify whether X1i allows sysfs backlight or matches X2i | `ShellyElevate` `DeviceModel.java`, `DeviceHelper.java` | read, sibling lead |
| SELinux / build posture | Sibling X2i & XL ship `user` builds with SELinux `Permissive`, `verifiedbootstate=orange`, `flash.locked=0`; XL has `ro.adb.secure=0` on 2.5.0 | [XL hardware.md](../../shelly-wall-display-xl/research/hardware.md); `ShellyElevate` | read, sibling lead |
| RockUSB Loader | Sibling X2i enters RockUSB Loader via `adb reboot loader` and exhibits the **32 MiB (`LBA 65536`) `0xCC` read wall** (returns exit 0 with filler bytes past 32 MiB) | `panel-assistant.io` (X2i) | read, sibling lead |
| Vendor launcher | `cloud.shelly.stargate` (platform system app); `2.7.4+` sets Device Owner, `2.8.6+` re-pins persistent HOME on `ACTION_PREFERRED_ACTIVITY_CHANGED` | [XL hardware.md](../../shelly-wall-display-xl/research/hardware.md); `panel-assistant.io` | read |

## Viability

Against [bringup.md Phase 0](../../../docs/research/bringup.md#phase-0--pre-hardware-viability-and-public-recon-before-buying-or-plugging-in):

| Signal | Reading |
|---|---|
| Rockchip, Android 8+ | Yes (RK3326-S, Android 11, `arm64-v8a`) |
| ≥ 2 GB RAM | **No — 1 GB RAM.** Expect tight memory on the web engine; Vitro is critical |
| Open `adb` | Unknown on current shipping firmware (`2.8.4+` removed UI tap-unlock on XL/X2i; check `ro.adb.secure` over USB first) |
| External-button USB loader | **Unverified — top Day-1 check.** Back USB-C is directly accessible once unclipped from the power base (no screws); need to check whether a physical button/pinhole enters RockUSB Loader (`2207:330d`) cold |
| Known secure boot | None reported; sibling XL and X2i have unsigned RockUSB Loader (`orange`, unlocked) with the 32 MiB read wall |

**Call: medium-high (`full` frame candidate, gated on cold Loader entry and 1 GB RAM validation).**
If U-Boot is unsigned and reachable via USB-C without disassembly (just unclipping from the power base), this
reuses almost the entire Shelly Wall Display XL Kiln pipeline. If signed boot is enforced or no cold Loader
button exists and `2.8.4+` blocks ADB, re-evaluate against a `device` frame or unsupported.

**Reuse from earlier frames:**
- [`@glassworks/rockusb`](../../../kiln/packages/rockusb/src/index.ts): already supports both FIT (`fit.ts`, Android 11
  XL) and legacy `LOADER` (`loader.ts`, RK3326-S NSPanel Pro 120) Copy-A-only read-guard lifting.
- [`tools/shelly-xl/`](../../../tools/shelly-xl): `recon.sh`, `inspect-boot.py`, and `super-extract.py` target
  Shelly Android 11 `super` + `boot` v2 + `Stargate.apk`.
- Wall Display XL's `arm64-v8a` Magisk boot patch, `rockchip-rsce` splash (720×720), Device Owner swap, and
  `2.8.6`/`2.8.7` Undo flow.
- Relay + SW input pane architecture from XL, extended to support 1-output vs. 2-output interchangeable bases.

## Entry points, ranked for Day 1

1. **USB-C `adb` out of the box** (unclipped from power base, USB-A to USB-C data cable, read-only). Check
   whether `adbd` enumerates immediately (`ro.adb.secure=0` as on XL 2.5.0) before touching any UI setting.
2. **Cold RockUSB Loader via physical button / pinhole** (no ADB needed, USB-A to USB-C). Unclip the display
   from the power base, inspect every edge and the back for a recessed power/reset button or pinhole, hold it
   while plugging in USB-C, and watch for Rockchip `2207:330d` (RK3326 Loader/MaskROM).
3. **Warm RockUSB Loader via `adb reboot loader`** (if `adb` works, or after enabling USB debugging on ≤2.8.3
   via `Settings → General → About Device` tap sequence `F H F F H F H H`). Proves Loader + partition table +
   32 MiB read-wall behavior before looking for cold hardware triggers.
4. **Debug UART** (watch-only, only if USB gives neither `adb` nor Loader). Open the display shell, locate
   3.3 V UART pads, and capture the boot log (expect 1500000 baud on Rockchip RK3326-S).
5. **Not attempted:** `ShellyElevate`'s `flash_img` / `check_stargate_update.sh` forge exploit (violates
   [bringup.md](../../../docs/research/bringup.md#purpose-scope-and-safety-boundaries)), warm MaskROM (`rkdeveloptool rd 3`, known to
   wedge USB on Shelly XL), cold eMMC CLK shorting, or any cloud probing.

## Day-1 runbook

Steps 1–6 are strictly read-only on the panel. Step 7 temporarily writes Copy A only if a 32 MiB read wall must be
lifted, and immediately restores and read-back verifies stock Copy A before continuing.

1. **Unbox and record** (no power): SKU (`SAWD-6A1XX10EU0`), hardware revision, power-base model, and photos of
   the back of the display module (USB-C port, base connector pin count, any button or pinhole). Redact serial
   and MAC labels.
2. **Power from rear USB-C alone** using a **USB-A to USB-C data cable** (known-good data cable; avoid C-to-C)
   with the mains power base unclipped. **Do not join Wi-Fi or update firmware** yet. Record the shipping
   Shelly firmware version from Settings.
3. **Probe USB enumeration** (`ioreg -p IOUSB -l -w 0` / `lsusb` and `adb devices`). If `adb` answers, run
   `tools/shelly-xl/recon.sh adb` (read-only) and record:
   - `ro.product.model` (`Cally`?), `ro.build.fingerprint`, `ro.build.type`, `ro.adb.secure`, `getenforce`,
     `ro.boot.verifiedbootstate`, `ro.boot.flash.locked`.
   - `MemTotal` from `/proc/meminfo` (confirm 1 GB RAM and zram/swap config).
   - `/dev/block/by-name`, `super` logical partitions, `boot` header version, and `vbmeta` presence.
   - `dumpsys sensorservice`, `getevent -p`, `/sys/class/strelay/*`, `/sys/class/backlight/*` permissions, and
     whether `/dev/ttyS5` exists and is bound.
   - `dumpsys device_policy` (confirm whether `cloud.shelly.stargate` is Device Owner on the shipped build).
4. **Test cold Loader entry** (unplugged, holding any physical button/pinhole while plugging USB-C). Record
   whether `2207:330d` appears and whether `rkdeveloptool ld` reports `Loader` or `Maskrom`.
5. **If cold Loader isn't found and `adb` works:** test `adb reboot loader` → `rkdeveloptool ld`, `rid`, `rfi`,
   `ppt` → `rkdeveloptool rd` (verify clean round-trip back to Android twice).
6. **Probe the 32 MiB read wall** (read-only): read sectors below LBA 65536 (`uboot`, `gpt`, `vbmeta`) and one
   test sector at LBA 65536+. Confirm whether `0xCC` filler appears and inspect `uboot.img` offline with
   `@glassworks/rockusb` (`fit.ts` vs. `loader.ts`) to confirm:
   - unsigned (no RSA `signature/value`, `signTag == 0`),
   - dual-copy (Copy A + Copy B byte-identical),
   - exact read-guard offset.
7. **Full stock backup (off-repo):** once full eMMC reads are verified clean (after Copy-A-only read-guard lift
   if needed, followed by immediate restore + read-back verification of stock Copy A), back up and SHA-256 hash
   `gpt`, `uboot`, `vbmeta`, `boot`, `recovery`, `misc`, `dtbo`, and `super`, reading `boot` twice.
8. **Offline firmware analysis:** run `inspect-boot.py` and `super-extract.py` outside the repo; read
   `stargate.rc`, `rootcmd.sh`, kernel DTB, and `Stargate.apk` (`Cally` relay polarity, power-base detection,
   backlight node, proximity driver, button keycodes, `RSCE` logo format).
9. **Bench mains relay check (Day 2, after backup):** only with the panel properly enclosed on a fused bench
   supply, verify relay 1 (and optional 2-output base) polarity and SW input events against what `Stargate.apk`
   and the DTB declare.

## Bench log (2026-12-20)

All raw dumps stay off-repo under `dumps/shelly-x1i-20261220-182659/` (gitignored). Serial numbers, MAC
addresses, hostnames, and vendor cloud tokens are redacted throughout.

1. **Cold RockUSB Loader entry & low-32 MiB read** (2026-12-20, verified)
   - Unclipping the display from the power base exposes a USB-C port and a recessed **rear pinhole button**.
     Holding the pinhole while plugging in a **USB-A to USB-C data cable** drops straight into Rockchip
     RockUSB Loader (`2207:330d`, `USB download gadget`) — no screws, no disassembly.
   - `rkdeveloptool rci`: `36 32 33 33` (little-endian `3326` = RK3326).
   - `rkdeveloptool rfi`: Samsung eMMC, `7456 MB` (`15,269,888` sectors).
   - `rkdeveloptool ppt` (low LBAs identical to Shelly Wall Display XL):

     | Partition | Start LBA | Sectors | Size |
     |---|---|---|---|
     | `security` | `8192` (`0x2000`) | `8192` | 4 MiB |
     | `uboot` | `16384` (`0x4000`) | `8192` | 4 MiB |
     | `trust` | `24576` (`0x6000`) | `8192` | 4 MiB |
     | `misc` | `32768` (`0x8000`) | `8192` | 4 MiB |
     | `dtbo` | `40960` (`0xa000`) | `8192` | 4 MiB |
     | `vbmeta` | `49152` (`0xc000`) | `2048` | 1 MiB |
     | `boot` | `51200` (`0xc800`) | `81920` | 40 MiB |
     | `recovery` | `133120` (`0x20800`) | `196608` | 96 MiB |
     | `backup` | `329728` (`0x50800`) | `786432` | 384 MiB |
     | `cache` | `1116160` (`0x110800`) | `786432` | 384 MiB |
     | `metadata` | `1902592` (`0x1d0800`) | `32768` | 16 MiB |
     | `stback` | `1935360` (`0x1d8800`) | `262144` | 128 MiB |
     | `baseparameter` | `2197504` (`0x218800`) | `2048` | 1 MiB |
     | `super` | `2199552` (`0x219000`) | `6373376` | 3112 MiB |
     | `userdata` | `8572928` (`0x82d000`) | `6696896` | 3270 MiB |

   - Read probe at `LBA 65536` (`32 MiB`): all `0xCC` filler (`status=0`) — exact same 32 MiB read wall as
     Shelly XL and NSPanel Pro 120.
   - `vbmeta.img`: `AVB0`, `alg=0`, `flags=0x2` (`verification_disabled=True`), `avbtool 1.1.0`.
   - `uboot.img` (read twice, identical SHA-256 `1177e81831f21a3dfda0aac7bfbfa5c6c60ee9bb64aa0c78e6efe9e97330a8a2`):
     legacy Rockchip `LOADER  ` format (`U-Boot 2017.09 (Jun 09 2026 - 17:51:58 +0000)`), **unsigned**
     (`signTag=0`), two byte-identical 2 MiB copies (Copy A == Copy B), payload `1,036,600` bytes, stock seal
     hash `01ec76f819f258bea18547c5b61cb0650237c938b688504583758c49b8f5ad01`. Embedded FDT (`0xfbe70`) exposes
     `adc-keys` / `vol-up-key` on SARADC.

2. **Copy-A-only read-guard lift, full backup, and stock restore** (2026-12-20, verified)
   - [`kiln/packages/rockusb/src/loader.ts`](../../../kiln/packages/rockusb/src/loader.ts) (`inspectLoaderImage`
     + `patchLoaderReadLimit({ autoLoader: true })`) verified the stock seal and matched the unique 32 MiB read
     guard at `0x106d8` (`cmp x4, #0x10000` / `b.ls`) and `BOOT_LOADER` branch at `0x2ff8` (`0x5242c301` /
     `b.ne`) with zero code changes.
   - Flashed Copy A only (`rkdeveloptool wl 16384`, 2 MiB), read back all 4 MiB and verified Copy A == patched
     and Copy B == untouched stock byte-for-byte.
   - `rkdeveloptool rd` rebooted cleanly into patched Loader; `LBA 65536` returned live ARM64 kernel code.
   - Backed up and SHA-256 hashed all partitions (`boot` read twice and matched byte-for-byte, `recovery`
     96 MiB, `baseparameter` 1 MiB, `super` 3112 MiB in 3m09s).
   - Restored stock Copy A (`rkdeveloptool wl 16384`), read back full 4 MiB `uboot`, and verified SHA-256
     `1177e81831f21a3dfda0aac7bfbfa5c6c60ee9bb64aa0c78e6efe9e97330a8a2` byte-for-byte before rebooting into
     stock Android.

3. **Live read-only ADB inventory** (2026-12-20, verified)
   - Booted stock Android enumerated `adb` immediately with no authorization prompt (`ro.adb.secure=0`).
   - `ro.product.model/device/name = Cally`, `ro.product.brand = Shelly`, `ro.board.platform = rk3326`,
     `ro.hardware = rk30board`, `ro.build.fingerprint = Shelly/Cally/Cally:11/RD2A.211001.002/vCally.8f774e3:user/release-keys`,
     `ro.product.version = shelly_x1i_1.0.0`.
   - `getenforce = Permissive`, `ro.boot.verifiedbootstate = orange`, `ro.boot.flash.locked = 0`, kernel
     `4.19.232` (`aarch64`), no TCP ADB listening on port `5555`.
   - Memory: `MemTotal = 990,844 kB` (~968 MiB), `MemAvailable = 480,872 kB`, `SwapTotal = 0 kB` (zram is in
     `fstab` at 50% but inactive on stock). `/data`: 3.0 GB (`2.7 GB` free).
   - Display: `Physical size: 720x720`, `Physical density: 240`.
   - Stock `cloud.shelly.stargate` `2.7.1-857d7175` is active Android **Device Owner**.
   - Live nodes:
     - `/sys/class/strelay/relay1`, `relay2` (`0666 system:system`, both `0`), `remote` (`0444 root:root`, `0`).
     - `/sys/class/backlight/backlight/brightness` (`0644 system:system`, `205`/`255` — not writable by
       unprivileged apps; use `Settings.System.SCREEN_BRIGHTNESS` or frame agent).
     - `/dev/ttyS5` (`0666 root:root`).
     - Input devices (`0664 input:system`): `event0` `rk805 pwrkey`, `event1` `fts_ts` (`1-0038`, 720×720),
       `event2` `lightsensor-level` (`2-0046`), `event3` `proximity` (`2-0046-1`), `event4` `adc-keys`
       (rear pinhole), `event5` `relay detect` (`st-keep-relay`, emits `KEY_F11` and `KEY_F12`).
     - `dumpsys sensorservice`: `Accelerometer sensor`, `Proximity sensor` (on-change, wakeUp), `Light sensor`
       (on-change). No temperature/humidity sensor.

4. **Offline `boot.img`, DTB, `super.img`, and `Stargate.apk` inspection** (2026-12-20, read)
   - `boot.img`: header v2, `page_size=2048`, uncompressed `arm64` kernel (`31,324,168` B), gzip ramdisk
     (`775,386` B, 7 entries), `second` (`194,560` B, `RSCE` with `logo.bmp` & `logo_kernel.bmp` both
     **720×720 8bpp RLE8**), `dtb` (`107,827` B, identical to `rk-kernel.dtb` in `RSCE`).
   - `fstab.rk30board`: dynamic `super` (`system`, `vendor`, `odm`, `product`, `system_ext`, no `dm-verity`),
     `userdata` ext4 with `fileencryption=software` (FBE — unlike XL which had no FBE).
   - Kernel DTB: `AIC8800` Wi-Fi 6 + BT 5.0 (same chip as XL), `RK809` PMIC/codec + `ES7202` PDM mic ADC,
     `STK3A5x` (`2-0046`), `st_keep_relay` (`smatek-keep-relay`, `relay1-gpio_set`, `relay2-gpio_set`,
     `detect-gpio`), `uart5` `status = "okay"`, native `720×720` DSI timing.
   - `super.img`: `/odm/media/bootanimation.zip` (same path as XL), `/vendor/overlay/framework-res__auto_generated_rro_vendor.apk`,
     `/system/etc/stargate/{device_owner_2.xml,device_admins.xml}` copied on every `post-fs-data` by
     `stargate.rc` (handled identically to XL's `glassworks_frame.sh boot-late` sweep). `stargate.rc` wires
     `cloud.shelly.cally.relay1` and `relay2`; `rootcmd.sh` sets `chmod 777` on both `strelay` files.
   - `Stargate.apk` (`Constants.java`, read via `jadx` offline):
     - `MODEL_NAME__CALLY__ = "SAWD-6A1XX10EU0"`, marketing name `"X1i"`.
     - **Relay polarity:** `GPIO_FILE_VALUES_FOR_RELAY_ON = "1"`, `OFF = "0"` (**not inverted**, opposite of
       XL `Blake`'s `"0"` = ON / `"1"` = OFF).
     - **Proximity polarity:** `INVERT_PROXIMITY_VALUE = true` for `Cally` (large = near, 0 = far, matching
       X2i — important catch missed by some third-party lists).
     - **UART & base:** `UART_FILE_MAP["vCally"] = "/dev/ttyS5"`, `POWER_PCB_HAS_OWN_MEMORY = true`,
       `INPUT_MONITOR_DEVICE_FILES = ["/dev/input/event5"]`, `SCREEN_BRIGHTNESS_MIN = 3`,
       `HAS_ACCELEROMETER = false`.

7. **Glassworks alpha bring-up, reboot persistence, and full Undo verified on silicon (2026-12-20, verified):**
   - Patched stock `boot.img` with Magisk v31.1 (`arm64-v8a`), upright 720×720 RSCE splash (`rockchip-rsce-rgb8`),
     720×720 15 fps boot animation, shared `frame-agent/glassworks_shelly_stargate_lib.sh`, X1i root scripts, and
     shared Android 11 static RROs (`hotspot-name.apk`, `boot-strings.apk`); flashed to `boot` (`LBA 51200`),
     read back 40 MiB byte-for-byte, restored stock Copy A (`1177e818...`), and rebooted.
   - Verified across reboot: `ro.glassworks.frame.id=shelly-wall-display-x1i`, `init.svc.glassworks_agent=running`,
     `ro.adb.secure=1` (baked key auth, TCP ADB closed), both static RROs `STATE_ENABLED` (hotspot SSID
     `Glassworks_NNNN`), and `dev.glassworks.shelly_x1i/dev.glassworks.AdminReceiver` retained Android Device Owner
     + HOME across reboot while `stargate.rc`'s template copy was blocked (`Read-only file system`).
   - Verified STK3A5x proximity polarity live by hand wave (`raw=1.0` near, `raw=0.0` far, light `113→7 lx`) and
     confirmed `zram0` swap (`484 MiB`) is active on stock kernel (`~169–213 MiB` PSS on setup screen,
     `233–339 MiB` `MemAvailable`).
   - Verified real `SetupOverlay` layout on the `720×720` (`240 dpi` → `w480dp h408dp land` after system bars)
     screen: switched `< 600 dp` touch screens to the horizontal top step strip with the QR beside credentials in
     the full-width card, and matched `LoadingOverlay` + `launch_backdrop` to `bootanimation.zip`'s `part2` rest
     frame at `scaleFloor = 1.1`.
   - Verified end-to-end **Undo**: `unprovision()` over ADB dropped Glassworks Device Owner, uninstalled
     `dev.glassworks.shelly_x1i`, re-enabled `cloud.shelly.stargate` + `cloud.shelly.placeholder`, and restored
     `cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver` as Device Owner; `adb reboot
     loader` entered RockUSB Loader (`2207:330d`); restored stock `boot.img` (`cb3b0bf0...`, 40 MiB read-back
     verified) and stock `uboot.img` (`1177e818...`, 4 MiB read-back verified); stock Shelly Stargate booted back
     cleanly as Device Owner and HOME with no `ShellyProvisioning` errors.

## Open questions

- **Relays and SW input: answered.** Switching a live load and the wired wall switch both work on a powered base,
  tested by the maintainer (reported 2026-12-24). The 2-output and dimmer bases' telemetry over `/dev/ttyS5` is still
  untested.
- Measure Glassworks Clarity scores and RAM headroom with **Vitro** vs. **GeckoView** on live Home Assistant
  dashboards in **968 MiB RAM**.
- Migrate `frames/shelly-wall-display-xl/tools/root/` onto shared `frame-agent/glassworks_shelly_stargate_lib.sh`
  in a follow-up PR with real-XL verification (Hard Rule 4).

## Sources

- [Shelly Knowledge Base: Shelly Wall Display X1i](https://kb.shelly.cloud/knowledge-base/shelly-wall-display-x1i)
- [RapierXbox/ShellyElevate](https://github.com/RapierXbox/ShellyElevate) (`DeviceModel.java`,
  `DeviceHelper.java`, `UartHelper.java`, `tools/install.py`, issue `#125`)
- [panel-assistant.io: Shelly Wall Display X1i](https://panel-assistant.io/hardware/panels/shelly/wall-display-x1i/),
  [Wall Display X2i](https://panel-assistant.io/hardware/panels/shelly/wall-display-x2i/), and
  [Shelly family overview](https://panel-assistant.io/hardware/panels/shelly/)
- Glassworks sibling notes:
  [Shelly Wall Display XL hardware.md](../../shelly-wall-display-xl/research/hardware.md) and
  [hardware-interfaces.md](../../shelly-wall-display-xl/research/hardware-interfaces.md)
