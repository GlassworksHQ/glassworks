---
topic: hardware
evidence: verified
---

# lululemon Studio Mirror 1.1: hardware, UART access, and boot chain

**Status (2026-12-12): stock UART U-Boot entry, lock/HAB state, full eMMC backups, `boot_a.img`, `dtbo_a.img`, `vbmeta_a.img`, and `super.img` verified/inspected; RAM-only `booti` control test pending.**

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
| Root method & ABI | Candidate: stock kernel + Magisk (`arm64-v8a` — `/init` is 64-bit AArch64 ELF) booted via U-Boot while leaving `boot0`, `boot_a`, `vbmeta_a`, and `super` untouched | `untested` |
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

Instead of replacing Android with Linux or patching `super`, the cleanest path aligned with [bringup.md](../../../docs/research/bringup.md) is **stock Android 10 + Magisk (`arm64-v8a`) on `boot`**, leaving `boot0`, `boot1`, `boot_a`, `vbmeta_a`, and `super` byte-exact stock:

1. **RAM-only proof first (zero persistent writes):** From `u-boot=>`, boot the stock Android 10 kernel + Magisk-patched ramdisk (seeding a Glassworks ADB key + `resetprop ro.adb.secure=1`) with `androidboot.slot_suffix=_a` and `androidboot.verifiedbootstate=orange` so untouched `system_a`/`vendor_a`/`product_a` mount cleanly against `vbmeta_a` and `adbd` accepts the seeded key.
2. **Verify live Android 10 + hardware:** Confirm Trusty/FBE, `dumpsys device_policy` (whether `com.mirror.services` is Device Owner), disabling the Mirror kiosk chain cleanly, backlight sleep, OV5640 camera, audio/mic, Murata 1MW Wi-Fi/BLE Improv, and physical button keycodes.
3. **Persistent boot + reversible undo (only after RAM-only passes):** Place the patched boot image on `boot_b` (64 MiB) and set a short `bootcmd` in the 4 KiB U-Boot env at `0x400000` (`saveenv`). Clearing `0x400000` and restoring `boot_b` returns the Mirror to factory stock Android.

## Next checks

1. **Inspect the Dec 8 `boota` → Trusty AVB/Keymaster log lines** to see exactly what `boota` initializes in secure world before launching Linux.
2. **Run the U-Boot `booti` control test** (loading unmodified stock `boot_a` kernel/ramdisk + `dtbo_a` into RAM with `fdt resize 0x4000`, zero `saveenv`/firmware writes) to establish whether stock Android 10 + `dm-verity` + Trusty/Keymaster/`/data` FBE boots cleanly via `booti`, or whether `androidboot.keystore=software` (`keymaster@3.0-imx`) is needed.
3. **Run the RAM-only Magisk (`arm64-v8a`) boot test** once `booti` is proven, get an authorized ADB + root shell, inspect `dumpsys device_policy`, and test the hardware quirks (backlight, OV5640 camera, BT MAC, buttons).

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
