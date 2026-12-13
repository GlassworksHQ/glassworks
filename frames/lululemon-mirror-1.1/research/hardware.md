---
topic: hardware
evidence: verified
---

# lululemon Studio Mirror 1.1: hardware, UART access, and boot chain

**Status (2026-12-12): stock UART U-Boot `booti` control tests verified on real hardware (Linux 5.4.47, `imx-drm`/`sn65dsi84` display, `dm-verity` `super` mount, and `trusty_ipc` all pass under `orange`/`unlocked`; existing `/data` FBE rejected by `trusty_keymaster` without `boota`, while stock `vendor_a` ships `vendor.keymaster-3-0-software`). Bare Magisk + `keystore=software` boot pending.**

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
| Root method & ABI | Candidate: stock kernel + Magisk v31.1 (`arm64-v8a`, `PREINITDEVICE=metadata` — no `cache` partition) + `androidboot.force_normal_boot=1 androidboot.keystore=software` booted via U-Boot `booti` while leaving `boot0`, `boot_a`, `vbmeta_a`, and `super` untouched. Offline dry-run confirmed `boot_a.img` ramdisk patches cleanly (`7,134,106` → `7,350,867` B), and `@glassworks/bootpatch` needs Android boot header v1 support (currently v2-only). | `read` (offline dry-run) / `untested` (live) |
| Android version, `build.type`, SELinux | Android 10 (API 29, patch `2020-08-05`, Linux 5.4.47), `user` / `release-keys`, `vendor.mirror.version=5.1.0`, SELinux Enforcing | `read` (`boot_a.img`, `super.img`) |
| Display size, orientation, backlight | BOE `DV430FHM-NN5` 1080×1920 portrait (`imx-drm` + TI `sn65dsi84@2c` + `tn,dsi2lvds-panel`, 498×885 mm, `persist.panel.orientation=270`, `lcd_density=240`), no touchscreen (`scrcpy --otg` mouse works). `pwm-backlight` (levels `0..100`, default `80`, `power-supply = regulator_blpwr`), `/sys/class/backlight/backlight/brightness`, plus `DISP_BLE_EN` GPIO LED (`default-state="on"`). | `verified` (OTG mouse, `dtbo_a`) / `read` (`super.img`) |
| Early splash & boot animation | Stock animation at `/product/media/bootanimation.zip` (`1080×1920`, `Stored`, single frame). `libbootanimation.so` checks `/product/media/bootanimation.zip` before `/system/media/`. Early U-Boot splash TBD. | `read` (`super.img`) |
| Branding RROs | Zero `/vendor/overlay` APKs. Both `"Mirror is starting…"` / `"Mirror is updating…"` and hotspot SSID `"AndroidShare"` live in `/system/framework/framework-res.apk`, so one static `/product/overlay/` RRO targeting `android` can override both. | `read` (`super.img`) |
| Radios (chip, bus) | Murata 1MW (`BCM43455` / `BCM4345C0`): SDIO Wi-Fi (`brcmfmac.ko`, concurrent `wlan0` + `wlan1` + `p2p0`), Bluetooth over `/dev/ttymxc0` + `rfkill0` | `read` (`super.img`, `dtbo_a`) |
| Camera, audio, mic | Front 5 MP `ov5640@3c` MIPI-CSI (`mx6s-csi`, `orientation=90`; NXP HAL also declares a dummy `back` entry on the same node). Dual TI `tas5806` smart amps (`@2c`, `@2f`, `AUDIO_CHANNEL_OUT_QUAD`) + `fsl-micfil` PDM mic (`pcmC1D1c` → `pcmC1D0c` symlink). | `read` (`super.img`, `dtbo_a`) |
| Sensors & thermal | **No `android.hardware.sensors` HAL** (no ALS/proximity). CPU thermal via `thermal@2.0-service.imx` (`cpu-thermal`, 85 °C / 95 °C thresholds). `gpio-ir-receiver` node is present in DT. | `read` (`super.img`, `dtbo_a`) |
| Buttons | NXP `pca9450@25` PMIC carries `button_status` GPIO; `snvs-powerkey` maps `KEY_POWER` (`0x74`). No custom vendor `.kl` files; live keycodes still need `getevent -p`. | `read` (`dtbo_a`, `super.img`) |
| Vendor daemons that fight a kiosk | `co.mirror.elevator` (`persistent=true`) keeps `com.mirror.services` and `com.mirror.watchdog` alive; `com.mirror.services` (`KioskController`) re-enables and lock-tasks `com.mirror.launcher` when Device Owner. See [stock-android.md](stock-android.md). | `read` (`super.img`) |
| Stock ADB posture | `persist.sys.usb.config=adb` enabled by default (`ro.adb.secure=1`, `ro.debuggable=0`, no LAN `tcp:5555`). Unmodified AOSP `adbd` + `AdbDebuggingManager` + `IAdbManager$Stub` (transactions `1/2/3`); stock `/adb_keys` carries one pre-baked vendor key. Normal boot shows `unauthorized` with no on-screen approval prompt. | `verified` (normal boot) / `read` (`super.img`) |
| Undo path | Keep `boot0`, `boot1`, `boot_a`, `vbmeta_a`, and `super` untouched; if persistent boot uses `boot_b` + 4 KiB U-Boot env at `0x400000`, clearing `0x400000` (and restoring `boot_b`) returns to factory Android. Full eMMC restore remains untested. | `untested` |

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
  - **WebSerial finding:** Chrome/Edge WebSerial drove `u-boot=>` at 115200 baud with 4 ms character pacing and verified 938-byte `bootargs` byte-for-byte with zero drops — confirming a future Kiln installer can automate the U-Boot steps directly from the browser.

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
- **Trusty handoff note:** The stock Dec 8 UART boot log shows `boota` initializing Trusty AVB and Keymaster clients before launching Linux. Because NXP's `/vendor/etc/init/` ships both `keymaster@3.0-trusty` and `keymaster@3.0-imx` (switched via `ro.boot.keystore`), the `booti` control test will establish whether `androidboot.keystore=trusty` works without `boota` or whether `androidboot.keystore=software` is needed.

## Hardware quirks to verify on live silicon

Read from `super.img` (`vendor` init scripts, HAL configs, and decompiled Mirror services):

1. **Backlight sleep (`screen_brightness=1` vs `0`):** `framework-res` sets `config_screenBrightnessSettingMinimum=10`, and `com.mirror.services` (`MirrorV1_1_DeviceInit`) never calls `PowerManager.goToSleep()`. Instead it writes `screen_brightness=1` (`MIN=3`, `MAX=255`) plus a full-screen black overlay, with a `BrightnessObserver` calling `DisplayManager.setTemporaryBrightness`. Test writing `0`, `1`, and `3` to `/sys/class/backlight/backlight/brightness` on hardware to confirm whether `0` turns the LED driver off cleanly without breaking `sn65dsi84` wake.
2. **Dual-declared camera HAL:** `vendor:/etc/configs/camera_config_imx8mm.json` declares both `front` and a dummy `back` camera pointing to `mx6s-csi` (`ov5640_camera_mipi_v2`, `orientation=90`), noting that the NXP HAL requires a `back` entry. Verify which camera ID Glassworks selects and check portrait rotation.
3. **Bluetooth MAC placeholder and volume:** `vendor:/etc/init/hw/init.freescale.rc:121` sets a static BSP placeholder for `persist.service.bdroid.bdaddr` (`TODO` comment), and `MirrorV1_1_DeviceInit` sets `persist.bluetooth.disableabsvol=true`. Check live Bluetooth MAC and BLE Improv advertising on hardware.
4. **CPU governor:** `init.freescale.imx8mm.rc` sets the CPU governor to `performance` by default; check thermals under dashboard load via `cpu-thermal`.

## What other community projects established

**Read from public reports, 2026-12-12.**

| Project | Result | Relevance to Glassworks |
|---|---|---|
| [John Aselton (`mirror-imx8-research`)](https://github.com/jaselton/mirror-imx8-research/blob/main/docs/findings.md) | Verified eMMC user-area and `boot0`/`boot1` backups; documented i.MX8MM (`1fc9:0134`), encrypted `userdata`, and stock fastboot behavior in RAM. | Confirmed A/B dynamic partitions and FBE; his altered temporary Android trials never tested a normal stock boot with Magisk. |
| [jmurzy (`mirror1.1`)](https://github.com/jmurzy/mirror1.1) | Documented stock U-Boot's 4 KiB CRC-checked saved env at user-area offset `0x400000` (`bootcmd`), persistent `boot_b` booting, and OV5645/OV5640 hardware checks. | Shows stock signed `boot0` can remain untouched while U-Boot `bootcmd` boots an alternate payload from `boot_b`. |
| [LemonadeMirror (`ikiiftekhar2/lemonademirror`)](https://github.com/ikiiftekhar2/lemonademirror/blob/main/docs/06-flash-image.md) | Documented `A53_UART` 1.8 V U-Boot prompt + `ums 0 mmc 2`, HAB-signed `boot0` anatomy, and persistent Debian boot on `boot_b` + `userdata`. | Confirmed `boot0` must never be written and validated the display, audio, mic, camera, Wi-Fi, BT, and bottom button on Linux. |

## Candidate Glassworks architecture

Instead of replacing Android with Linux or patching `super`, the cleanest path aligned with [bringup.md](../../../docs/research/bringup.md) is **stock Android 10 + Magisk (`arm64-v8a`, `PREINITDEVICE=metadata`) on `boot_b`**, leaving `boot0`, `boot1`, `boot_a`, `dtbo_a`, `vbmeta_a`, and `super` byte-exact stock:

1. **Boot chain & keystore (verified up to `/data` FBE):** Boot via stock U-Boot `booti` with `androidboot.slot_suffix=_a androidboot.verifiedbootstate=orange androidboot.flash.locked=0 androidboot.vbmeta.device_state=unlocked androidboot.force_normal_boot=1 androidboot.keystore=software`. Untouched `system_a`/`vendor_a`/`product_a` mount verified over `dm-verity`, while `vendor.keymaster-3-0-software` wraps fresh `/data` FBE keys without needing `boota`'s Trusty RoT handoff.
2. **Magisk dry-run (verified offline, 2026-12-12):** Patching `boot_a.img`'s 431-entry gzip CPIO ramdisk (symlinked `/init -> /system/bin/init`) with Magisk v31.1 `arm64-v8a` + `PREINITDEVICE=metadata` increases the ramdisk from `7,134,106` to `7,350,867` bytes (`+216,761` B; kernel + ramdisk = `37.34 MiB`, fitting easily inside 64 MiB `boot_b`). Note: `@glassworks/bootpatch` currently accepts Android boot header v2 only and will need header v1 support before Kiln patches `boot_a.img` directly.
3. **Verify live Android 10 + hardware:** Boot bare Magisk + seeded ADB key (either with a RAM-backed `/dev/block/ram0` via kernel's built-in `brd` driver to leave an existing `userdata` untouched, or on a fresh `mmcblk2p9` `userdata`), then check `dumpsys device_policy`, disable the 8-app Mirror kiosk chain, and verify backlight `0` vs `1` wake, OV5640 camera, dual TAS5806 audio + PDM mic, Murata 1MW Wi-Fi/BLE Improv, and button `getevent -p` keycodes.
4. **Persistent boot + reversible undo (only after bare Magisk passes):** Store the patched kernel/ramdisk + `boot.scr` in `boot_b` and save a short `bootcmd` in the 4 KiB U-Boot env at `0x400000`. Undo clears `0x400000` and restores `boot_b` + backed-up `userdata` for a byte-exact factory Mirror.

## Next checks

1. **Test bare Magisk (`arm64-v8a`, `PREINITDEVICE=metadata`) + `androidboot.keystore=software` + seeded ADB key** on fresh `/data` (or RAM-backed `brd` `/dev/block/ram0` for a non-destructive trial) to reach `sys.boot_completed=1` with root + authorized USB ADB.
2. **Add Android boot header v1 support to `@glassworks/bootpatch`** (currently v2-only) once bare Magisk is proven on silicon.
3. **Run live hardware & kiosk checks over ADB:** `dumpsys device_policy`, disabling the 8-app Mirror suite, installing modern ARM64 `generic-android` as HOME, and checking backlight, OV5640 camera, audio/mic, Wi-Fi/SoftAP/BLE Improv, and physical button keycodes.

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
