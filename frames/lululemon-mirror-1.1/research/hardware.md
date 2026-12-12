---
topic: hardware
evidence: verified
---

# lululemon Studio Mirror 1.1: hardware, UART access, and boot chain

**Status (2026-12-12): stock UART U-Boot entry and full eMMC backups verified on a real unit; `boot_a.img` and `super.img` inspected offline; Glassworks not yet booted on hardware.**

On a stock Mirror 1.1 (`mirror_v1_1`, NXP i.MX8M Mini, Android 10), interrupting autoboot over the 1.8 V `A53_UART` header drops directly to the stock `u-boot=>` prompt — no PROG1, SDP, JTAG, or bootloader exploit required. Stock U-Boot exposes `ums 0 mmc 2` (USB mass storage) and `mmc read` / `md`, which let us capture and independently SHA-256-verify the full 15.68 GB eMMC user area plus both 4 MiB hardware boot partitions (`boot0` and `boot1`). Factory Android remains untouched on the unit.

The original [Qualcomm frame](../../lululemon-mirror/README.md) uses a different board (MSM8916) and Android 6.0.1; never flash its images on this hardware.

## Hardware checklist

Fills in the [bring-up checklist](../../../docs/research/bringup.md#checklist-for-a-new-device-frame). Items marked *read* come from the unit's own `boot_a.img` and `super.img`; items marked *untested* still need live silicon checks.

| Question | lululemon Studio Mirror 1.1 | Confidence |
|---|---|---|
| SoC, RAM, storage | NXP i.MX8M Mini (`imx`, `mirror_v1_1`), 2 GiB RAM, 15.68 GB eMMC + 4 MiB `boot0` / `boot1` | `verified` (eMMC + UART) / `read` (`boot_a.img`, community reports) |
| Recovery / console entry | Open `A53_UART` (1.8 V TTL, 115200 8N1, case opened) interrupts autoboot to `u-boot=>`; stock `ums 0 mmc 2` exposes full eMMC over USB | `verified` (2026-12-12) |
| Secure boot / AVB | `boot0` (SPL + U-Boot + ATF + OP-TEE) is HAB-signed (never overwrite `boot0`/`boot1`). `boot_a`, `system_a`, `vendor_a`, `product_a` carry unsigned `AVBf`/`AVB0` descriptors (`alg=0`) chained to `vbmeta_a`; `product_b` has no `AVBf` footer. `vbmeta_a` and `dtbo_a` inspection pending. | `read` (`boot_a.img`, `super.img`, LemonadeMirror) |
| Bootloader quirk / backup path | Full user area backed up and hash-verified via `ums 0 mmc 2`; `boot0` and `boot1` double-read and SHA-256-verified via U-Boot `mmc read`/`md` over UART. Stock U-Boot reads a 4 KiB saved env at user-area offset `0x400000` (untested on our unit; documented by LemonadeMirror and jmurzy). | `verified` (backup) / `read` (saved env) |
| Root method & ABI | Candidate: stock kernel + Magisk (`arm64-v8a` — `/init` is 64-bit AArch64 ELF) booted via U-Boot while leaving `boot0`, `boot_a`, `vbmeta_a`, and `super` untouched | `untested` |
| Android version, `build.type`, SELinux | Android 10 (API 29, patch `2020-08-05`, Linux 5.4.47), `user` / `release-keys`, `vendor.mirror.version=5.1.0`, SELinux Enforcing | `read` (`boot_a.img`, `super.img`) |
| Display size, orientation, backlight | 1080×1920 portrait (`imx-drm` + TI `sn65dsi84` DSI-to-LVDS bridge, `persist.panel.orientation=270`, `lcd_density=240`), no touchscreen (`scrcpy --otg` mouse works). PWM backlight at `/sys/class/backlight/backlight/brightness` (`0660 system:system`). | `verified` (OTG mouse) / `read` (`super.img`) |
| Early splash & boot animation | Stock animation at `/product/media/bootanimation.zip` (`1080×1920`, `Stored`, single frame). `libbootanimation.so` checks `/product/media/bootanimation.zip` before `/system/media/`. Early U-Boot splash TBD. | `read` (`super.img`) |
| Branding RROs | Zero `/vendor/overlay` APKs. Both `"Mirror is starting…"` / `"Mirror is updating…"` and hotspot SSID `"AndroidShare"` live in `/system/framework/framework-res.apk`, so one static `/product/overlay/` RRO targeting `android` can override both. | `read` (`super.img`) |
| Radios (chip, bus) | Murata 1MW (`BCM43455` / `BCM4345C0`): SDIO Wi-Fi (`brcmfmac.ko`, concurrent `wlan0` + `wlan1` + `p2p0`), Bluetooth over `/dev/ttymxc0` + `rfkill0` | `read` (`super.img`) |
| Camera, audio, mic | Front 5 MP `ov5640` MIPI-CSI (`mx6s-csi`, `orientation=90`; NXP HAL also declares a dummy `back` entry on the same node). TI `tas5806` smart amp (`AUDIO_CHANNEL_OUT_QUAD`) + `fsl-micfil` PDM mic (`pcmC1D1c` → `pcmC1D0c` symlink). | `read` (`super.img`) |
| Sensors & thermal | **No `android.hardware.sensors` HAL** (no ALS/proximity). CPU thermal via `thermal@2.0-service.imx` (`cpu-thermal`, 85 °C / 95 °C thresholds). | `read` (`super.img`) |
| Buttons | Kernel includes `gpio-keys` and `snvs-pwrkey`; no custom vendor `.kl` files. Exact GPIO/keycodes pending `dtbo_a` + `getevent -p`. | `read` (`boot_a.img`, `super.img`) |
| Vendor daemons that fight a kiosk | `co.mirror.elevator` (`persistent=true`) keeps `com.mirror.services` and `com.mirror.watchdog` alive; `com.mirror.services` (`KioskController`) re-enables and lock-tasks `com.mirror.launcher` when Device Owner. See [stock-android.md](stock-android.md). | `read` (`super.img`) |
| Stock ADB posture | `persist.sys.usb.config=adb` enabled by default (`ro.adb.secure=1`, `ro.debuggable=0`, no LAN `tcp:5555`). Unmodified AOSP `adbd` + `AdbDebuggingManager` + `IAdbManager$Stub` (transactions `1/2/3`); stock `/adb_keys` carries one pre-baked vendor key. Normal boot shows `unauthorized` with no on-screen approval prompt. | `verified` (normal boot) / `read` (`super.img`) |
| Undo path | Keep `boot0`, `boot1`, `boot_a`, `vbmeta_a`, and `super` untouched; if persistent boot uses `boot_b` + 4 KiB U-Boot env at `0x400000`, clearing `0x400000` (and restoring `boot_b`) returns to factory Android. Full eMMC restore remains untested. | `untested` |

## Real-hardware checks (2026-12-12)

**Verified on one untouched stock Mirror 1.1** (device left in factory Android state):

- **Normal Android USB behavior:** Windows enumerates the device as Mirror v1.1 and `adb devices` reports `unauthorized`. No on-screen USB debugging dialog appears. `scrcpy --otg` works for mouse input; keyboard shortcuts produced no visible response.
- **UART U-Boot access:** Connected a **1.8 V** USB-to-TTL adapter to the `A53_UART` pads at 115200 8N1 (never apply 3.3 V or 5 V to these pads). Interrupting autoboot drops directly into the stock `u-boot=>` prompt without PROG1, SDP, or JTAG.
- **Verified full backups:**
  - **User area (15.68 GB):** Exposed over USB via `ums 0 mmc 2` at `u-boot=>`, read and independently verified against the source disk.
  - **`boot0` and `boot1` (4 MiB each):** Read twice via U-Boot `mmc read` + `md` over UART and confirmed matching SHA-256 hashes on the host.
  - All three backups are archived outside the repository in two locations.

## Offline `boot_a.img` and AVB / `fstab` analysis

**Verified offline, 2026-12-12** on the unit's `boot_a.img` (64 MiB, Android header v1, 2,048-byte pages, 31,797,760-byte ARM64 Linux 5.4.47 `Image`, 7,134,106-byte gzip cpio ramdisk, 431 entries, zero APKs):

- **`/init` ABI:** `/init -> /system/bin/init` is a 64-bit AArch64 ELF (`arm64-v8a`), matching `ro.product.cpu.abilist=arm64-v8a,armeabi-v7a,armeabi` and `ro.zygote=zygote64_32`. Any Magisk boot patch must use `arm64-v8a` binaries.
- **Kernel command line (`boot_a.img` offset `0x40`):**
  `init=/init androidboot.console=ttymxc1 androidboot.hardware=freescale firmware_class.path=/vendor/firmware loop.max_part=7 transparent_hugepage=never androidboot.lcd_density=240 androidboot.primary_display=imx-drm androidboot.wificountrycode=US cma=800M@0x400M-0xb80M buildvariant=user`
- **`fstab.freescale` (identical in ramdisk `system/etc/recovery.fstab` and `vendor:/etc/fstab.freescale`):**
  - `/data`: `ext4`, `latemount,wait,formattable,quota,fileencryption=software,reservedsize=128M,checkpoint=block`
  - `/metadata`: `ext4`, `wait,formattable,first_stage_mount`
  - `/misc`: `emmc`
  - `system`, `vendor`, and `product` are **not** listed in `fstab.freescale` — Android 10 two-stage `init` mounts them from the device tree (`/proc/device-tree/firmware/android/fstab` supplied by `dtbo_a`/U-Boot).
- **AVB footers (`AVBf` v1.0):** `boot_a.img`, `system_a`/`system_b`, `vendor_a`/`vendor_b`, and `product_a` all carry unsigned `AVB0` descriptors (`alg=0`, `flags=0`, `avbtool 1.1.0`) chained to `vbmeta_a`. `product_b` has its final 64 bytes zeroed (no `AVBf` footer), which explains the 64-byte slot difference noted in [stock-android.md](stock-android.md) and confirms slot `_a` is the intact verified Android slot.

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

## Next checks (read-only)

1. **Extract `dtbo_a.img` and `vbmeta_a.img`** from the existing 15.68 GB eMMC user-area backup to read `/firmware/android/fstab` (DT mount/AVB flags, button GPIOs) and `vbmeta_a` flags/keys.
2. **Capture `printenv` and `mmc part` from `u-boot=>`** over `A53_UART` (read-only, no `saveenv`, serial/MAC redacted) to record exact stock `bootcmd`, `bootargs`, load addresses, and `androidboot.keystore` / slot arguments.
3. **Run the first RAM-only Magisk boot test** once `dtbo_a`, `vbmeta_a`, and `printenv` confirm how stock U-Boot launches Android.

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
