# lululemon Studio Mirror 1.1

**Research only. There is no Glassworks installer for the NXP Mirror yet.** The
[original Mirror installer](../lululemon-mirror/README.md) targets Qualcomm MSM8916 hardware.
Using its images on this board could leave the Mirror unable to boot.

We're bringing up the NXP i.MX8M Mini Mirror 1.1 (`mirror_v1_1`) on its **stock Android 10** OS
without touching `boot0` or `super`, aiming for a standard ARM64 Glassworks frame with a clean,
reversible undo path.

## What we've verified so far

- **Open stock UART U-Boot & full backups (2026-12-12, verified on hardware):** Interrupting autoboot
  over the 1.8 V `A53_UART` header drops directly into `u-boot=>` (no PROG1, SDP, or JTAG needed).
  Stock `ums 0 mmc 2` exposed the full 15.68 GB eMMC user area, and U-Boot `mmc read`/`md` backed up
  both 4 MiB hardware boot partitions (`boot0` and `boot1`) with independent SHA-256 verification.
  Factory Android remains intact; normal boot shows ADB `unauthorized` (no on-screen prompt) and
  `scrcpy --otg` mouse works.
- **Stock Android 10 offline recon (2026-12-12, read from `boot_a.img` and `super.img`):**
  ARM64 Android 10 (`arm64-v8a` `/init`, Linux 5.4.47, `user/release-keys`, SELinux Enforcing) with
  unmodified AOSP `adbd` and `AdbDebuggingManager`, `persist.sys.usb.config=adb`, no LAN ADB backdoor,
  and clean branding targets (`/product/media/bootanimation.zip` + `framework-res.apk` boot strings
  and hotspot SSID).
- **Kiosk chain mapped:** `com.mirror.launcher` has no Settings or debug UI; `co.mirror.elevator`
  (`persistent=true`) keeps `com.mirror.services` (`KioskController`, Device Owner) and
  `com.mirror.watchdog` alive, and `com.mirror.services` re-enables and lock-tasks the launcher.
- **RAM-only U-Boot `booti` verified on silicon (2026-12-12):** Booting untouched `boot_a` + `dtbo_a`
  via Chrome WebSerial (`orange`/`unlocked` + `androidboot.force_normal_boot=1`) mounts `system_a`,
  `vendor_a`, and `product_a` over `dm-verity` (`sha1-ce`) with zero errors and brings up display,
  camera, audio, Wi-Fi, and Trusty IPC. Existing stock `/data` FBE fails `trusty_keymaster` OCB tag
  validation without `boota`, while stock `vendor_a` already ships `vendor.keymaster-3-0-software`
  (`androidboot.keystore=software`) for fresh `/data`.
- **Next step:** Test bare Magisk v31.1 (`arm64-v8a`, `PREINITDEVICE=metadata`) +
  `androidboot.keystore=software` + seeded ADB key on fresh (or RAM-backed) `/data`, and add Android
  boot header v1 support to `@glassworks/bootpatch`.

Screen size and Studio branding alone [can't identify the board](../lululemon-mirror/research/revisions.md).

## Extraction tools

The [experimental extractor](tools/README.md) splits `boot_a.img` and `super.img` from a raw eMMC
user-area backup (or an already authorized ADB session / unmounted USB disk) with SHA-256 verification.

## Credits

- [John Aselton](https://github.com/jaselton/mirror-imx8-research) documented the i.MX8MM hardware identity, encrypted `userdata`, and backup verification.
- [jmurzy](https://github.com/jmurzy/mirror1.1) documented stock U-Boot's 4 KiB saved env (`0x400000`) and persistent `boot_b` booting.
- [LemonadeMirror by ikiiftekhar2](https://github.com/ikiiftekhar2/lemonademirror) documented `A53_UART` 1.8 V U-Boot access, `boot0` HAB anatomy, and hardware verification on Linux.

## Research notes

- [Hardware, UART access, and boot chain](research/hardware.md) covers the verified `A53_UART` U-Boot backup path, hardware checklist, `boot_a.img` / AVB / `fstab` analysis, hardware quirks, and candidate stock-Android + Magisk architecture.
- [Stock Android 10: kiosk stack, ADB, and branding](research/stock-android.md) covers `super.img` slot parity, decompiled `co.mirror.elevator` / `com.mirror.services` / `com.mirror.watchdog` / `com.mirror.launcher`, `adbd` auth, and boot animation / RRO targets.
