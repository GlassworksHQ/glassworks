---
topic: hardware
evidence: read
---

# Can the NXP Mirror run Glassworks on stock Android 10?

**Status (2026-12-12): boot image inspected, hardware untested.** The Mirror 1.1 advertises
the Android version and CPU architecture required by the modern Generic Android app.
We still need to establish whether an owner can install it, choose it as Home and undo the change
on a screen without touch input.

We inspected one owner-supplied `boot_a.img.zip` offline. The vendor software version and the
state of the other slot are unknown. We never connected to a Mirror, reset it or wrote storage.
The original [Qualcomm frame](../../lululemon-mirror/README.md) uses a different board and Android release.

## What the boot image establishes

**Verified offline, 2026-12-12.** The ZIP passed the CRC check. It contained one 64 MiB Android
boot image and a macOS metadata entry. The version 1 header specifies 2,048-byte pages, a
31,797,760-byte kernel and a 7,134,106-byte compressed ramdisk. The ramdisk contains 431 entries
and zero APKs. This archive contains only slot A's boot partition. It cannot establish which applications
ship in the system image or serve as a backup of the whole device.

**Read from the image, 2026-12-12.** Line numbers refer to the files inside this ramdisk.

| Question | Finding | Evidence |
|---|---|---|
| Which board family? | `mirror_v1_1`, manufacturer `freescale`, platform `imx` | `prop.default` lines 64–65 and `ro.board.platform` |
| Which Android? | Android 10, API 29, first API 29, tablet build | `prop.default` lines 74, 79, 180 and 228 |
| Which kernel and patch level? | Linux 5.4.47, Android security patch 2020-08-05 | Kernel version string and `prop.default` line 80 |
| Which APK? | `arm64-v8a` first, then `armeabi-v7a` and `armeabi` | `prop.default` line 94 |
| How are updates laid out? | A/B updates and dynamic partitions enabled | `prop.default` lines 90 and 122 |
| What happens to user data? | Recovery lists ext4 for `/data` and `/metadata`. Both are formattable. `/data` requests file-based encryption. | `system/etc/recovery.fstab`, including line 7 |

The [generic APK selector](../../generic-android/installer/src/app.ts) chooses the modern build
at API 26 and above. The first candidate here is `dev.glassworks.generic_android` for ARM64.
The boot image alone cannot establish that the app starts or that the display, camera and audio
work. In particular, the [original Mirror's camera rotation and backlight behavior](../../../core/src/main/java/dev/glassworks/frame/DeviceFrame.kt)
are specific to its Qualcomm hardware.

## What other owners established

**Read from public reports, 2026-12-12.** [LemonadeMirror](https://github.com/ikiiftekhar2/lemonademirror)
identifies the i.MX8M Mini, 2 GiB RAM, 16 GiB eMMC and 1920 × 1080 panel mounted in portrait.
These are community observations. Our boot image names the i.MX family and Mirror model.

| Project | Result | What remains open |
|---|---|---|
| [John Aselton's observations](https://github.com/jaselton/mirror-imx8-research/blob/main/evidence/observations.json) | Independent reads verified the eMMC user area and both hardware boot areas. A host rendered the dashboard and the Mirror acknowledged framebuffer writes. | The owner saw stock setup after a temporary RAM experiment. No backup was restored, and the dashboard never cold-booted independently. |
| [Aselton's Android trials](https://github.com/jaselton/mirror-imx8-research/blob/main/docs/findings.md) | App startup failed with temporary data and altered service startup. A later storage-selection trial never reached the expected bootloader interface despite successful host transfers. | The failure stage was undetermined. Neither experiment tested an ordinary app install on a normally booted Mirror. |
| [jmurzy's Mirror 1.1](https://github.com/jmurzy/mirror1.1) | PROG1 USB access, a verified user-area backup and a working Debian kiosk without JTAG. | That backup excludes the eMMC hardware boot areas and RPMB. End-to-end restoration remains untested. |
| [LemonadeMirror's hardware tests](https://github.com/ikiiftekhar2/lemonademirror/blob/main/docs/06-flash-image.md#what-has-been-tested) | A second unit booted Linux and passed 20 hardware checks. The installation replaces `boot_b` and `userdata` while retaining `boot_a` and `super`. | Stock Android loses its user state. The project describes a restore procedure and lists restoration among the untested steps. |

The later projects demonstrated persistent Linux operation. They leave two separate questions for
Glassworks. Can Android authorize an ordinary installation? Can the owner return to a working stock
Mirror if anything goes wrong?

## Would fresh userdata be enough?

**Untested on this firmware.** Keeping stock Android and starting with empty user data would discard
accounts, pairing and settings. The recovery configuration says Android can format the filesystem.
It says nothing about which apps first boot will accept.

- [Android's file-based encryption documentation](https://source.android.com/docs/security/features/encryption/file-based#storage-classes)
  places installed apps and system state in device-encrypted storage. Aselton also observed encryption
  on the portion of user data he examined.
- [Android 10's package manager](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-10.0.0_r1/services/core/java/com/android/server/pm/PackageManagerService.java#L2714)
  checks user apps against its [installation records](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-10.0.0_r1/services/core/java/com/android/server/pm/PackageManagerService.java#L11127-L11154).
  An APK file alone does not establish a valid installation. The vendor's framework still needs inspection.
- The [original Mirror's full image](../../lululemon-mirror/research/image-patch.md) installs Glassworks
  in the Android system image. Its fresh user data alone never provided that installation.

## Extraction checks

**Verified with synthetic data, 2026-12-12.** The [reader and test commands](../tools/README.md)
cover Android's permission checks and local backup parsing. A synthetic 15 GiB disk image produced
a 256 MiB `super.img` matching an independent hash of that range. A second attempt with the same
destination refused to overwrite it. Chrome opened the offline page, recognized the test layout
and rejected a truncated transfer. No owner data went into these tests.

**Untested on hardware.** The browser needs normal ADB authorization and separate read permission
for the chosen partition. The Mac helper needs an already exposed USB disk. The tools cannot turn
an unauthorized connection into a disk. Neither route establishes that a backup can be restored.

## Next checks

1. **Read the matching stock `super.img` offline.** [Android dynamic partitions](https://source.android.com/docs/core/ota/dynamic_partitions/implement)
   can bundle system, product and vendor files there. Inventory Settings, Package Installer,
   Setup Wizard, Managed Provisioning and the stock Home apps. Record which components exist and
   which the owner can actually reach. Keep the images and any personal data outside the repository.
2. **Check an untouched unit.** Record the software version and whether normal Android setup offers
   an owner-authorized installation or USB debugging prompt that can be accepted without touch.
   A factory reset risks losing the existing setup and has no demonstrated benefit yet.
3. **If installation is available**, test the generic ARM64 app, portrait setup, Wi-Fi, Home selection,
   cold boots, sleep and wake, and removal back to the stock launcher. Check the camera, microphone,
   speakers and Bluetooth separately before claiming pane support.
4. **Keep firmware writes out of the app trial.** A firmware installer would need independent
   backup checks, read-back verification and a tested return to stock under the
   [bring-up rules](../../../docs/research/bringup.md). The Qualcomm restore exception does not apply.

## Reproduce the boot image check

Read-only, run on 2026-12-12 with Python 3.11.3 and bsdtar 3.5.3. Run from the folder containing
the private ZIP. The check reads the version 1 image in memory and prints selected fields.
It never extracts files to disk. The expected sizes and properties are listed above.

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
        "ro.product.cpu.abilist", "ro.build.characteristics"
    }:
        print(line)
for line in read_archive("-xOf", "-", "system/etc/recovery.fstab"):
    fields = line.split()
    if len(fields) >= 5 and fields[1] in ("/data", "/metadata"):
        print(fields[1], fields[2], [s.partition("=")[0] for s in fields[4].split(",")
                                   if s.partition("=")[0] in ("formattable", "fileencryption")])
PY
```
