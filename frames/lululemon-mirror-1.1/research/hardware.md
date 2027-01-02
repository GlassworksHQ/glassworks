---
topic: hardware
evidence: verified
---

# lululemon Studio Mirror 1.1: hardware, UART access, and boot chain

**Status (2026-12-12): live RAM-only stock Android 10 + Magisk v31.1 (`arm64-v8a`) + authorized WebUSB ADB + live ARM64 Glassworks (`:generic-android`, `KioskService`, BLE Improv advertising, 1080×1920 portrait UI `screencap`) verified on real silicon (`sys.boot_completed=1`, SELinux Enforcing, zero crashes, zero eMMC writes — `userdata` `mmcblk2p9` untouched via `/dev/block/ram0`). `@glassworks/bootpatch` now supports Android boot header v1.**

On a stock Mirror 1.1 (`mirror_v1_1`, NXP i.MX8M Mini, Android 10), interrupting autoboot over the 1.8 V `A53_UART` header drops directly to the stock `u-boot=>` prompt — no PROG1, SDP, JTAG, or bootloader exploit required. Stock U-Boot exposes `ums 0 mmc 2` (USB mass storage) and `mmc read` / `md`, which let us capture and independently SHA-256-verify the full 15.68 GB eMMC user area plus both 4 MiB hardware boot partitions (`boot0` and `boot1`). Factory Android remains untouched on the unit.

The original [Qualcomm frame](../../lululemon-mirror/README.md) uses a different board (MSM8916) and Android 6.0.1; never flash its images on this hardware.

## Hardware checklist

Fills in the [bring-up checklist](../../../docs/research/bringup.md#checklist-for-a-new-device-frame). Items marked *read* come from the unit's own `boot_a.img` and `super.img`; items marked *untested* still need live silicon checks.

| Question | lululemon Studio Mirror 1.1 | Confidence |
|---|---|---|
| SoC, RAM, storage | NXP i.MX8M Mini Quad Cortex-A53 (`imx`, `mirror_v1_1`), 2 GiB RAM (`0x40000000`–`0xbfffffff`), 15.68 GB eMMC (12 GPT partitions) + 4 MiB `boot0` / `boot1`, NXP `pca9450@25` PMIC | `verified` (eMMC, UART, `dtbo_a`) |
| Recovery / console entry | Open `A53_UART` (1.8 V TTL, 115200 8N1, case opened) with `bootdelay=2` interrupts stock U-Boot (`2020.04-00004-gfbe316d-dirty`, Apr 2021) to `u-boot=>`; `ums 0 mmc 2`, `booti`, `fdt`, `fastboot`, and `saveenv` compiled in | `verified` (2026-12-12) |
| Secure boot / AVB | `hab_status`: **Secure boot enabled** (`0xcc`/`0x99`, 0 HAB events) — `boot0` is HAB-signed (never write `boot0`/`boot1`). `lock_status`: **`fastboot lock status: locked.`** `vbmeta_a` (3,456 B, `SHA256_RSA4096`, `flags=0`, rollback `0`) verifies `boot`, `dtbo`, `system`, `vendor`, `product`; `bootcmd=boota mmc2` boots `green`/`locked` slot `_a` and initializes Trusty AVB + Keymaster. | `verified` (UART, `vbmeta_a`, `dtbo_a`) |
| Bootloader quirk / backup path | Full user area backed up and hash-verified via `ums 0 mmc 2`; `boot0` and `boot1` double-read and SHA-256-verified via U-Boot `mmc read`/`md` over UART. Stock boot prints `Loading Environment from MMC... *** Warning - bad CRC, using default environment` (confirming blank 4 KiB env slot at `0x400000`). `fdt_high` and `initrd_high` default to `0xffffffffffffffff`, so `booti` requires `fdt resize` in RAM before writing `/chosen/bootargs`. | `verified` (UART, `printenv`) |
| Root method & ABI | **Verified live (RAM-only, 2026-12-12):** stock kernel + Magisk v31.1 (`arm64-v8a`, `PREINITDEVICE=metadata`) + `androidboot.force_normal_boot=1 androidboot.keystore=software` booted via U-Boot `booti` while leaving `boot0`, `boot_a`, `vbmeta_a`, and `super` untouched (`magiskd` running, `sys.boot_completed=1`, SELinux Enforcing, `vendor.keymaster-3-0-software` FBE unlocked cleanly). Because Mirror 1.1 is `buildvariant=user`, `init` cannot transition to `u:r:su:s0` (`avc: denied`); `overlay.d/*.rc` must use **`u:r:magisk:s0`** + `/system/bin/sh`. `@glassworks/bootpatch` now supports Android boot header v1 (`header_size=1648`, 4-block `id`). | `verified` (RAM-only + `@glassworks/bootpatch`, 2026-12-12) |
| Android version, `build.type`, SELinux | Android 10 (API 29, patch `2020-08-05`, Linux 5.4.47), `user` / `release-keys`, `vendor.mirror.version=5.1.0`, `ro.board.platform=imx`, `ro.product.device=mirror_v1_1`, `ro.product.brand=Mirror`, `ro.product.manufacturer=freescale`, SELinux **Enforcing**, `1,944 MiB` total RAM + `600 MiB` zram swap | `verified` (live ADB, 2026-12-12) |
| Display size, orientation, backlight | BOE `DV430FHM-NN5` **1080×1920 native portrait** (`rotation 0`, `60 Hz`, `240 dpi`, `imx-drm` + TI `sn65dsi84@2c`), no touchscreen (`scrcpy --otg` mouse works). `pwm-backlight` at `/sys/class/backlight/backlight` (`screen_brightness` min `10`, default `102`, max `255`), `mStayOn=true`, `mScreenOffTimeoutSetting=-1`. Stock WebView is `com.android.webview` **74.0.3729.186** (Chromium 74), so Glassworks' bundled GeckoView / Vitro engine is needed for modern HA dashboards. | `verified` (live ADB + screencap, 2026-12-12) |
| Early splash & boot animation | Stock animation at `/product/media/bootanimation.zip` (`1080×1920`, `Stored`, single frame). `libbootanimation.so` checks `/product/media/bootanimation.zip` before `/system/media/`. Early U-Boot splash TBD. | `read` (`super.img`) |
| Branding RROs | `cmd overlay list` confirms zero vendor overlays (stock AOSP overlays only). Both `"Mirror is starting…"` / `"Mirror is updating…"` and hotspot SSID `"AndroidShare"` live in `/system/framework/framework-res.apk`, so one static `/product/overlay/` RRO targeting `android` can override both. | `verified` (live `cmd overlay list`) / `read` (`super.img`) |
| Radios (chip, bus) | Murata 1MW (`BCM43455` / `BCM4345C0`): SDIO Wi-Fi (`brcmfmac.ko`, concurrent `wlan0` STA + `wlan1` AP `UP`) + `eth0` interface; Bluetooth `state: ON` (`MaxConnectedAudioDevices: 5`, 0 crashes) over `/dev/ttymxc0` + `rfkill0`. | `verified` (live ADB, 2026-12-12) |
| Camera, audio, mic | Live `dumpsys media.camera` reports **1 camera** (`/dev/video0`, `Facing: Back`, `Orientation: 0`, `ov5640_mipi`). Dual TI `tas5806` smart amps (`AudioOut_D`: `48000 Hz`, `PCM_16_BIT`, 4-channel `0x33` quad speaker output) + `fsl-micfil` PDM mic. | `verified` (live ADB, 2026-12-12) |
| Sensors & thermal | `dumpsys sensorservice` confirms **`No Sensors on the device`** (`devInitCheck: -19`). `/sys/class/thermal/thermal_zone0` & `thermal_zone1` exist (`cpu-thermal`), SELinux-restricted from unprivileged `shell` (root agent required to read). `gpio-ir-receiver` node is present in DT. | `verified` (live ADB, 2026-12-12) |
| Buttons | `getevent -p` confirms a single input device: `/dev/input/event0` (`30370000.snvs:snvs-powerkey`, `KEY_POWER` `0x0074`). | `verified` (live ADB, 2026-12-12) |
| Vendor daemons that fight a kiosk | On fresh RAM `/data`, `dumpsys device_policy` confirms **zero Device Admins / no Device Owner** (`provisioningState: 0`). All 7 Mirror apps (`co.mirror.elevator`, `com.mirror.launcher`, `com.mirror.services`, `com.mirror.watchdog`, `com.mirror.mirrorupdater`, `co.mirror.datacap`, `co.mirror.mirrorAp`) start automatically, opening setup SoftAP DNS + TCP `:7000`/`:8080`, with `HOME` = `com.mirror.launcher/.SplashActivity`. See [stock-android.md](stock-android.md). | `verified` (live ADB, 2026-12-12) |
| Stock ADB posture | `persist.sys.usb.config=adb` enabled by default (`ro.adb.secure=1`, `ro.debuggable=0`). Live `ss -tln` confirms **no TCP `:5555` LAN ADB backdoor**. Under `orange` boot + `magisk resetprop ro.adb.secure 0`, unmodified stock `adbd` accepts WebUSB ADB with no auth dialog. | `verified` (live ADB + `ss -tln`, 2026-12-12) |
| Undo path | Keep `boot0`, `boot1`, `boot_a`, `vbmeta_a`, and `super` untouched; if persistent boot uses `boot_b` + 4 KiB U-Boot env at `0x400000`, emptying the start of `userdata`, clearing `0x400000` and restoring `boot_b`, in that order, returns to the Mirror's own system: Kiln's Undo, run on a real Mirror 1.1 by the maintainer on 2026-12-30, worked. No single step was reported ([undo.md](undo.md)). Full eMMC restore remains untested. | `verified` (Undo, 2026-12-30); `untested` (full eMMC restore) |

## Real-hardware checks (2026-12-12)

**Verified on one untouched stock Mirror 1.1** (device left in factory Android state):

- **Normal Android USB behavior:** Windows enumerates the device as Mirror v1.1 and `adb devices` reports `unauthorized`. No on-screen USB debugging dialog appears. `scrcpy --otg` works for mouse input; keyboard shortcuts produced no visible response.
- **UART U-Boot access & status:** Connected a **1.8 V** USB-to-TTL adapter to the `A53_UART` pads at 115200 8N1 (never apply 3.3 V or 5 V to these pads). Interrupting autoboot (`bootdelay=2`) drops directly into stock U-Boot `2020.04-00004-gfbe316d-dirty` (`Apr 15 2021`) without PROG1, SDP, or JTAG:
  - `printenv`: `bootcmd=boota mmc2`, `bootdelay=2`, `fastboot_dev=mmc2`, `keystore=trusty`, `loadaddr=0x40480000`, `fdt_high=0xffffffffffffffff`, `initrd_high=0xffffffffffffffff`, no `bootargs`.
  - `lock_status`: `fastboot lock status: locked.`
  - `hab_status`: `Secure boot enabled`, `HAB Configuration: 0xcc, HAB State: 0x99`, `No HAB Events Found!`
  - `mmc part`: 12 EFI partitions on `mmc2(part 0)` (`dtbo_a`, `dtbo_b`, `boot_a`, `boot_b`, `misc`, `metadata`, `presistdata`, `super`, `userdata`, `fbmisc`, `vbmeta_a`, `vbmeta_b`), all matching the stored user-area image.
  - `help` confirms `boota`, `booti`, `fdt`, `fastboot`, `ums`, `fatload`, `ext4load`, `loadb`/`loadx`/`loady`, `mmc`, `saveenv`, `lock_status`, and `hab_status` are all compiled in.
- **Verified full backups:**
  - **User area (15,678,308,352 bytes):** Exposed over USB via `ums 0 mmc 2` at `u-boot=>`, read and independently verified against the source disk.
  - **`boot0` and `boot1` (4 MiB each):** Read twice via U-Boot `mmc read` + `md` over UART and confirmed matching SHA-256 hashes on the host.
  - All three backups are archived outside the repository in two locations.
- **RAM-only U-Boot `booti` control tests (2026-12-12, verified on real silicon via Chrome WebSerial at 115200 baud, zero U-Boot/firmware writes):**
  - **Run 1 (without `androidboot.force_normal_boot=1`, honest `orange`/`unlocked`):** Stock `boot_a` kernel (`0x40480000`), `dtbo_a` (`0x43000040`, resized `+0x4000` in place because `fdt_high=0xffffffffffffffff`), and ramdisk (`0x44680000`) booted cleanly. `trusty_ipc virtio0: is online`, `[libfs_avb]Returning avb_handle with status: Success`, and the display lit up to Android Recovery ("No command") on the glass — confirming `imx-drm`, `sn65dsi84`, backlight, `ov5640_mipi` (`Camera is found`), `tas5806-audio`, `pca9450` (`Device ID=0x10`, `gpio_intr=3`), `snvs-powerkey` (`input0`), `mxc_bt_rfkill`, and `mmcblk2` HS400 all probe cleanly via `booti`. First-stage mount was skipped because Mirror 1.1 is recovery-as-boot and `/system/bin/init` requires `androidboot.force_normal_boot=1`.
  - **Run 2 (with `androidboot.force_normal_boot=1`, `orange`/`unlocked`, `androidboot.keystore=trusty`):** Switched root to `/first_stage_ramdisk`, mounted `metadata` (`mmcblk2p6`) and all three untouched `super` partitions (`system_a`/`dm-6`, `vendor_a`/`dm-7`, `product_a`/`dm-8`) over **`dm-verity` (`sha1-ce`) with zero errors**, loaded `/vendor/etc/selinux/precompiled_sepolicy` (Enforcing), started second-stage `init`, `apexd`, and `brcmfmac` Wi-Fi, ran `e2fsck` cleanly on `userdata` (`mmcblk2p9`), and mounted `/data`. At `20.99 s`, decryption of the **existing** stock `/data` FBE key failed with:
    `trusty_keymaster (err): .../ocb_utils.cpp, Line 184: Failed to validate authentication tag during key decryption` (`vdc: Status(-8)`), cleanly rebooting to the Android recovery prompt without modifying `/data`.
  - **Root cause & built-in NXP solution:** Dec 8 factory boot logs confirm Trusty, AVB, Keymaster, and Hardware Crypto clients initialize *before* `bootdelay=2`, while `boota` sends the Root of Trust (`verify OK, boot 'boot_a'`) that `trusty_keymaster` binds into AES-OCB key-blob AAD. Inspecting `vendor_a` confirmed stock firmware **already ships** `vendor.keymaster-3-0-software` (`/vendor/bin/hw/android.hardware.keymaster@3.0-service` in `/vendor/etc/init/android.hardware.keymaster@3.0-service-imx.rc`), selected cleanly by `init.freescale.rc:28-30,71` when passing **`androidboot.keystore=software`** (with fresh `/data`).
  - **WebSerial finding:** Chrome/Edge WebSerial drove `u-boot=>` at 115200 baud with 4–8 ms character pacing and verified 938-byte `bootargs` byte-for-byte with zero drops — confirming a future Kiln installer can automate the U-Boot steps directly from the browser.
  - **What stops autoboot, and how Kiln waits for it (2027-01-01, no Mirror at hand):**
    - `read` ([NXP's U-Boot 2020.04, `common/autoboot.c`](https://github.com/nxp-imx/uboot-imx/blob/lf_v2020.04/common/autoboot.c), `abortboot_single_key`): any key stops it, also one that came in before "Hit any key to stop autoboot", and then it looks every 10 ms for 2 s. Glassworks keeps this U-Boot and sets `bootdelay=2` too, so the prompt and the wait should be the same with Glassworks installed.
    - `read` (same U-Boot, `common/cli_hush.c`, `cmd/mem.c`, `common/console.c`): an Enter at a prompt that was there already runs the last command again, if it may be repeated. `md` may, and a 4 KB dump prints for about 2 s. While it prints, `ctrlc()` takes what comes in and drops it, so at most one repeat follows. Kiln waits for silence before its first command, up to 5 s.
    - `verified` (Chromium, no Mirror): a hidden tab runs a 150 ms timer about once a second. Chrome's documentation says once a minute after 5 minutes. So Kiln no longer counts on its timer: it answers everything it receives with Enter.
    - `untested`: this wait, and telling the causes apart, on a real Mirror. They ran against a simulated serial port only (`installer/test/uart.ts`). Also open: what the stock system prints after "Starting kernel", and whether unpowered lines read as zeros, noise or nothing.
  - **Safe `misc` BCB recovery (verified 2026-12-12):** When Android `init` reboots into recovery after `enablefilecrypto_failed`, it writes `boot-recovery` into `misc` (`LBA 0x48000`, bytes `0x000–0x3FF`), causing subsequent factory `boota mmc2` boots to keep entering recovery. Clearing **only** bytes `0x000–0x3FF` (2 sectors, verified via `cmp.b` read-back) while leaving A/B slot metadata at offset `+0x800` (`LBA 0x48004`) untouched immediately restored clean factory Android boot.
- **Live WebUSB Fastboot RAM staging + Magisk v31.1 RAM-only Android 10 boot (2026-12-12, verified on real silicon, zero eMMC writes):**
  - **Fastboot RAM download works while locked:** Running `fastboot usb 0` at `u-boot=>` exposes U-Boot's fastboot gadget (`product: NXP i.MX`, `max-download-size: 0x19000000` = 400 MiB, `unlocked: no`, `current-slot: a`, buffer at `0x44800000`). Even with `unlocked: no`, `download:` transfers arbitrary payloads straight into DRAM at `0x44800000` over WebUSB (~8 MiB in ~1.0 s), surviving `Ctrl+C` back to `u-boot=>`. (Windows requires binding WinUSB via Zadig on the `USB download gadget` interface once.)
  - **Magisk v31.1 (`arm64-v8a`) + `/dev/block/ram0` `/data` boot:** Staged a SHA-256-verified Magisk v31.1 ramdisk (`8.33 MiB`) to `0x44800000` and booted via `booti 0x40480000 0x44800000:<len> 0x43000040` with `ramdisk_size=393216 androidboot.force_normal_boot=1 androidboot.keystore=software` (`orange`/`unlocked`):
    - **Dead ends recorded:**
      1. Invoking `${MAGISKTMP}/magisk-busybox sh ...` under `u:r:magisk:s0` exited `127` with no AVC denial because BusyBox checks `basename(argv[0]) == "busybox"` before applet dispatch.
      2. Invoking `/system/bin/sh` under `u:r:su:s0` (used on `userdebug` frames like S1 / Shelly XL) failed with `avc: denied { transition } scontext=u:r:init:s0 tcontext=u:r:su:s0 tclass=process permissive=0` because Mirror 1.1 is `buildvariant=user`.
    - **Working configuration:** `exec u:r:magisk:s0 root root -- /system/bin/sh ${MAGISKTMP}/ramtest_prep.sh ${MAGISKTMP}` in `on early-fs` formatted `/dev/block/ram0` (`mke2fs -t ext4 -O encrypt,...`, `rc=0`), copied `/vendor/etc/fstab.freescale`'s SELinux label (`u:object_r:vendor_configs_file:s0`) onto `ramtest.fstab`, and bind-mounted it over `/vendor/etc/fstab.freescale` (`rc=0`).
    - **Verified boot results:** Untouched `system_a`/`vendor_a`/`product_a` mounted over `dm-verity` (`sha1-ce`), `/dev/block/ram0` mounted on `/data` (`mmcblk2p9` `userdata` never mounted or touched), stock `vendor.keymaster-3-0-software` + `vdc --wait cryptfs enablefilecrypto` exited `0` (`Encryption Status: per-user`), `magisk --post-fs-data` and `magisk --service` exited `0` (`magiskd` running), `ro.adb.secure=0` opened unmodified stock `adbd` over WebUSB, and Android reached **`sys.boot_completed=1`** (SELinux Enforcing) with Mirror OS 5.1.0 OOBE rendering live at `1080×1920` portrait (`screencap` verified).
  - **Live ADB hardware recon (read-only over WebUSB ADB):** Confirmed `ro.board.platform=imx`, `ro.product.device=mirror_v1_1`, `ro.product.brand=Mirror`, `ro.product.manufacturer=freescale`, `ro.bootimage.build.fingerprint=Mirror/mirror_v1_1/mirror_v1_1:10/QQ3A.200805.001/larrys06022209:user/release-keys`, `1,944 MiB` total RAM (`441 MiB` free even with `384 MiB` `ram0` + 7 Mirror apps running), `com.android.webview 74.0.3729.186`, `No Sensors on the device`, single input `/dev/input/event0` (`30370000.snvs:snvs-powerkey`, `KEY_POWER`), 1 live camera (`/dev/video0`, `Facing: Back`, `Orientation: 0`), 4-channel `48000 Hz` `AudioOut_D`, concurrent `wlan0`/`wlan1` + `eth0` + Bluetooth `ON`, zero Device Admins on fresh `/data`, zero open TCP `:5555`, and `HOME` = `com.mirror.launcher/.SplashActivity`.
  - **Root-only early-fs probes (`u:r:magisk:s0`, 2026-12-12):** Confirmed `thermal_zone0` = `cpu-thermal` (`47.0 °C`), `thermal_zone1` = `battery` (`35.0 °C` stub), hardware PWM backlight `/sys/class/backlight/backlight` = `80/100` (`bl_power=0`), ALSA cards `0: bt-sco-audio` and `1: tas5806-audio`, and kernel netfilter tables: **`ip_tables` has `nat` (`security,raw,nat,mangle,filter`), while `ip6_tables` omits `nat` (`raw,mangle,filter`)** — so `glassworks_agent.sh` must skip `ip6tables -t nat` when `/proc/net/ip6_tables_names` omits `nat`.
  - **Live ARM64 Glassworks (`:generic-android`) run in RAM (2026-12-12, `cma=256M`, `ramdisk_size=786432`, zero eMMC writes):**
    - Reducing `cma=800M` → `cma=256M` freed `+544 MiB` regular RAM (`1,676 MiB` available) and reached `sys.boot_completed=1` + `magisk --boot-complete` (exit 0) in 59 s.
    - All 8 Mirror packages (`com.mirror.launcher`, `co.mirror.elevator`, `com.mirror.services`, `com.mirror.watchdog`, `co.mirror.mirrorAp`, `com.mirror.mirrorupdater`, `co.mirror.datacap`, `co.mirror.otaupdater`) disabled cleanly with `pm disable-user --user 0`.
    - Installed `117 MiB` ARM64 `dev.glassworks.generic_android` debug APK into `/dev/block/ram0` (freeing the temp copy between `pm install-write` and `pm install-commit`), set `dev.glassworks.generic_android/dev.glassworks.generic.Launcher` as `HOME`, and launched Glassworks with **zero crashes**:
      - `baked backdrop 1080x1920 in 1048 ms`, `KioskService started` (`microphone, location, camera` foreground service types), `ESPHome` diagnostics running (~71 ms CPU).
      - `Glassworks.Improv`: `saw=true legacyApi=true fineLocation=true locationOn=true wifiOn=true sdk=29` (no Device Owner required for legacy Wi-Fi API on Android 10), `authorized by no-touch window (5 min)`, `GATT service added`, **`advertising: AdvertisingSet (legacy PDU), txPower=0 dBm`**.
      - Verified crisp `1080×1920` portrait Glassworks Wi-Fi / BLE Improv setup screen via live `screencap`.

## Offline `boot_a.img`, `dtbo_a.img`, and `vbmeta_a.img` analysis

**Verified offline, 2026-12-12** on the unit's own `boot_a.img`, `dtbo_a.img`, and `vbmeta_a.img`:

- **`boot_a.img`** (64 MiB, Android header v1, 2,048-byte pages, 31,797,760-byte ARM64 Linux 5.4.47 `Image` with `text_offset=0x80000` / `image_size=0x1eeb000`, 7,134,106-byte gzip cpio ramdisk, 431 entries, zero APKs):
  - **`/init` ABI:** `/init -> /system/bin/init` is a 64-bit AArch64 ELF (`arm64-v8a`), matching `ro.product.cpu.abilist=arm64-v8a,armeabi-v7a,armeabi` and `ro.zygote=zygote64_32`. Any Magisk boot patch must use `arm64-v8a` binaries.
  - **Kernel command line (`boot_a.img` offset `0x40`):**
    `init=/init androidboot.console=ttymxc1 androidboot.hardware=freescale firmware_class.path=/vendor/firmware loop.max_part=7 transparent_hugepage=never androidboot.lcd_density=240 androidboot.primary_display=imx-drm androidboot.wificountrycode=US cma=800M@0x400M-0xb80M buildvariant=user`
- **`dtbo_a.img`** (4 MiB partition; DT table v0 with 1 FDT, 47,871 bytes at offset 64, plus embedded unsigned AVB footer):
  - **`/firmware/android/fstab`:** mounts `system`, `vendor`, and `product` (`ext4`, read-only) with `wait,slotselect,avb,logical,first_stage_mount` (`system` also sets `avb_keys=/avb/q-gsi.avbpubkey:/avb/r-gsi.avbpubkey:/avb/s-gsi.avbpubkey`), and `metadata` (`/dev/block/by-name/metadata`, `wait,formattable,first_stage_mount`).
  - **`/firmware/android/vbmeta`:** `parts = "vbmeta,dtbo,boot,system,vendor,product"`.
  - **RAM reservations:** 2 GiB (`0x40000000`–`0xbfffffff`); `ramoops@0xb7f00000` (1 MiB), `rpmsg@0xb8000000` (4 MiB), `pmem@0xb8500000` (64 KiB), and `android,trusty-smc-v1` (Trusty TEE above `0xbe000000`).
- **`vbmeta_a.img`** (1 MiB partition; 3,456-byte `AVB0` structure, `avbtool 1.1.0`, `SHA256_RSA4096`, `flags=0`, rollback index `0`):
  - Covers salted SHA-256 hash descriptors for `boot` and `dtbo`, SHA-1 hashtree descriptors for `system`, `vendor`, and `product`, and 6 property descriptors. Offline signature verification against its embedded public key passed.
- **`fstab.freescale` (identical in ramdisk `system/etc/recovery.fstab` and `vendor:/etc/fstab.freescale`):**
  - `/data`: `ext4`, `latemount,wait,formattable,quota,fileencryption=software,reservedsize=128M,checkpoint=block`
  - `/metadata`: `ext4`, `wait,formattable,first_stage_mount`
  - `/misc`: `emmc`
- **Slot AVB footers:** `boot_a.img`, `dtbo_a.img`, `system_a`/`system_b`, `vendor_a`/`vendor_b`, and `product_a` carry unsigned `AVBf`/`AVB0` descriptors (`alg=0`, chained to `vbmeta_a`). `product_b` has its final 64 bytes zeroed (no `AVBf` footer), confirming slot `_a` is the intact verified Android slot.
- **Trusty handoff note (verified 2026-12-12):** Stock `boota` initializes Trusty AVB and Keymaster clients before launching Linux and binds `/data` FBE keys to that Root of Trust (`trusty_keymaster` rejects existing `/data` under `booti`). Switching to `androidboot.keystore=software` activates stock `vendor.keymaster-3-0-software`, which unlocks fresh FBE `/data` cleanly (`vdc enablefilecrypto` exit 0).

## Hardware quirks to verify on live silicon

Read from `super.img` and checked against live ADB recon:

1. **Backlight sleep (`screen_brightness=1` vs `0` and `KEYCODE_SLEEP`):** `framework-res` sets `config_screenBrightnessSettingMinimum=10`, and `com.mirror.services` (`MirrorV1_1_DeviceInit`) never calls `PowerManager.goToSleep()`, instead writing `screen_brightness=1` (`MIN=3`, `MAX=255`) plus a black overlay. Confirm visual glass behavior on `screen_brightness=0` and `KEYCODE_SLEEP`/`WAKEUP` to decide between `SleepMode.LOCK` and `SleepMode.BACKLIGHT_OFF`.
2. **Camera HAL orientation:** `vendor:/etc/configs/camera_config_imx8mm.json` declares `front` + dummy `back` (`orientation=90`), while live `dumpsys media.camera` exposes **1** camera (`Facing: Back`, `Orientation: 0`). Confirm live camera preview rotation in Glassworks.
3. **Bluetooth MAC placeholder and volume:** Live `dumpsys bluetooth_manager` confirms Bluetooth comes up `ON` with 0 crashes; verify BLE Improv advertising and Wi-Fi onboarding under Glassworks.
4. **CPU governor & SELinux-restricted sysfs:** `init.freescale.imx8mm.rc` sets `performance` governor by default. Live ADB confirmed `/sys/class/thermal/thermal_zone0/temp`, `/sys/class/backlight/backlight/*`, and `/proc/net/ip*_tables_names` are SELinux-blocked from unprivileged `shell` (root agent required to read).

## What other community projects established

**Read from public reports, 2026-12-12.**

| Project | Result | Relevance to Glassworks |
|---|---|---|
| [John Aselton (`mirror-imx8-research`)](https://github.com/jaselton/mirror-imx8-research/blob/main/docs/findings.md) | Verified eMMC user-area and `boot0`/`boot1` backups; documented i.MX8MM (`1fc9:0134`), encrypted `userdata`, and stock fastboot behavior in RAM. | Confirmed A/B dynamic partitions and FBE; his altered temporary Android trials never tested a normal stock boot with Magisk. |
| [jmurzy (`mirror1.1`)](https://github.com/jmurzy/mirror1.1) | Documented stock U-Boot's 4 KiB CRC-checked saved env at user-area offset `0x400000` (`bootcmd`), persistent `boot_b` booting, and OV5645/OV5640 hardware checks. | Shows stock signed `boot0` can remain untouched while U-Boot `bootcmd` boots an alternate payload from `boot_b`. |
| [LemonadeMirror (`ikiiftekhar2/lemonademirror`)](https://github.com/ikiiftekhar2/lemonademirror/blob/main/docs/06-flash-image.md) | Documented `A53_UART` 1.8 V U-Boot prompt + `ums 0 mmc 2`, HAB-signed `boot0` anatomy, and persistent Debian boot on `boot_b` + `userdata`. | Confirmed `boot0` must never be written and validated the display, audio, mic, camera, Wi-Fi, BT, and bottom button on Linux. |

## Candidate Glassworks architecture

Instead of replacing Android with Linux or patching `super`, the cleanest path aligned with [bringup.md](../../../docs/research/bringup.md) is **stock Android 10 + Magisk (`arm64-v8a`, `PREINITDEVICE=metadata`, `u:r:magisk:s0` root services) on `boot_b`**, leaving `boot0`, `boot1`, `boot_a`, `dtbo_a`, `vbmeta_a`, and `super` byte-exact stock:

1. **Boot chain, keystore & Magisk (verified live in RAM, 2026-12-12):** Boot via stock U-Boot `booti` with `androidboot.slot_suffix=_a androidboot.verifiedbootstate=orange androidboot.flash.locked=0 androidboot.vbmeta.device_state=unlocked androidboot.force_normal_boot=1 androidboot.keystore=software`. Untouched `system_a`/`vendor_a`/`product_a` mount verified over `dm-verity`, `vendor.keymaster-3-0-software` unlocks fresh FBE `/data`, and `magiskd` + `adbd` reach `sys.boot_completed=1` under SELinux Enforcing.
2. **Offline Magisk repack & `@glassworks/bootpatch` v1 (verified, 2026-12-12):** `@glassworks/bootpatch` now parses and repacks Android boot header v1 (`header_size=1648`, 4-block `id`, no `dtb` section) alongside v2. Patching the real `boot_a.img` with Magisk v31.1 `arm64-v8a` + `PREINITDEVICE=metadata` produces a valid 64 MiB header-v1 image with updated 4-block SHA-1 `id` and AVB footer (~37.3 MiB payload, fitting easily inside 64 MiB `boot_b`).
3. **App & frame kind (`device` frame on `:generic-android`):** Add `DeviceFrame.LULULEMON_MIRROR_1_1` (`ro.board.platform == "imx" && ro.product.device == "mirror_v1_1"`, `Orientation.PORTRAIT_FIXED`, `mayHaveBattery = false`, `mayAutoRotate = false`) + `frames/lululemon-mirror-1.1/tools/root/` (`u:r:magisk:s0`, `ro.adb.secure=1` + `AgentAdbComputers`, `1080×1920` bootanimation, `/product/overlay/` RRO).
4. **Persistent boot + reversible undo (classified `difficulty: hard`, `opensDevice: true`):** Store the patched kernel/ramdisk in `boot_b` and save a short `bootcmd` in the 4 KiB U-Boot env at `0x400000`. Undo empties the start of `userdata`, clears `0x400000` and restores `boot_b` ([undo.md](undo.md)). `userdata` isn't backed up, so the Mirror's own apps start fresh.
5. **Browser-built RAM helper via concatenated initramfs (zero stock bytes shipped):** Instead of shipping a prebuilt ramdisk containing stock Mirror files, Kiln reads `boot_a`'s 64-byte header dynamically at `u-boot=>`, builds a ~600 KiB second gzip cpio archive in the browser directly from the pinned Magisk v31.1 APK (`init` = `magiskinit`, `.backup/init` symlink to `/system/bin/init`, `.backup/.rmlist`, `.backup/.magisk`, `overlay.d/sbin/{magisk,init-ld}.xz`, and `gw_ramhelper.rc` + `ramhelper_*.sh`), stages it via `fastboot usb 0` at `0x44800000`, loads the Mirror's own stock `boot_a` ramdisk via read-only `mmc read` right before `0x44800000` (4 KiB-aligned, NUL-padded with `mw.b`), and invokes `booti` over the combined range. Linux 5.4 `init/initramfs.c` (`unpack_to_rootfs` + `clean_path`) unpacks both gzip archives into one rootfs, unlinking the stock `/init` symlink when replaced by `magiskinit`, yielding the same merged rootfs as `patchWith()` (`ramhelper.test.ts`).

## Next checks

1. **PR 2 (`DeviceFrame`, root agent & branding):** Wire `DeviceFrame.LULULEMON_MIRROR_1_1`, `frames/lululemon-mirror-1.1/tools/root/` (`u:r:magisk:s0`, skipping `ip6tables -t nat`), `1080×1920` boot animation, and `/product/overlay/` RROs, and verify on real silicon (including camera preview rotation, live Wi-Fi onboarding via Improv, and visual display sleep behavior).
2. **PR 3 (Kiln installer):** WebSerial + WebUSB Fastboot + ADB installer recipe + contract tests + real-silicon end-to-end persistent install and undo verification.

## Extraction tools

The browser and macOS extraction helpers in [tools/README.md](../tools/README.md) remain useful for splitting `boot_a.img` or `super.img` out of a raw eMMC user-area backup (verified with synthetic 15 GiB disk images, SHA-256 checked, and refusing overwrites).

## Reproduce the boot image check

Read-only, run on 2026-12-12 with Python 3.11.3 and bsdtar 3.5.3. Run from the folder containing the private ZIP. The check reads the version 1 image in memory and prints selected fields without extracting files to disk.

```sh
python3 - boot_a.img.zip <<'PY'
import re, struct, subprocess, sys, zipfile

with zipfile.ZipFile(sys.argv[1]) as archive:
    assert archive.testzip() is None
    image = archive.read("boot_a.img")
assert image[:8] == b"ANDROID!"
kernel, ramdisk, page, version = struct.unpack_from("<I4xI16xII", image, 8)
assert version == 1
print("bytes, header, page, kernel, ramdisk:", len(image), version, page, kernel, ramdisk)
print(re.search(rb"Linux version [0-9.]+", image[page:page+kernel])[0].decode())
start = (1 + (kernel + page - 1) // page) * page

def read_archive(*args):
    return subprocess.check_output(["bsdtar", *args], input=image[start:start+ramdisk]).decode().splitlines()

names = read_archive("-tf", "-")
print("entries, APKs:", len(names), sum(n.endswith(".apk") for n in names))
for line in read_archive("-xOf", "-", "prop.default"):
    if line.partition("=")[0] in {
        "ro.product.system.device", "ro.product.system.manufacturer", "ro.board.platform",
        "ro.build.version.release", "ro.build.version.sdk", "ro.build.version.security_patch",
        "ro.product.first_api_level", "ro.build.ab_update", "ro.boot.dynamic_partitions",
        "ro.product.cpu.abilist", "ro.build.characteristics", "ro.build.type", "ro.adb.secure"
    }:
        print(line)
for line in read_archive("-xOf", "-", "system/etc/recovery.fstab"):
    fields = line.split()
    if len(fields) >= 5 and fields[1] in ("/data", "/metadata"):
        print(fields[1], fields[2], [s.partition("=")[0] for s in fields[4].split(",")
                                   if s.partition("=")[0] in ("formattable", "fileencryption")])
PY
```
