<h1 align="center">lululemon Studio Mirror 1.1</h1>

<p align="center">
  <b>NXP i.MX8M Mini Mirror on stock Android 10</b><br>
  Beta. Requires 1.8 V A53_UART access alongside USB.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-beta-on-dark.svg">
    <img alt="Status: beta" src="https://www.glassworks.dev/brand/badge-status-beta-on-light.svg" height="30">
  </picture>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/frames/lululemon-mirror-1.1">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/lululemon-mirror-1.1">Install with Kiln (beta)</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

**Status: beta (requires 1.8 V `A53_UART` access).** The
[original Mirror installer](../lululemon-mirror/README.md) targets Qualcomm MSM8916 hardware.
Using its images on this board could leave the Mirror unable to boot.

[Kiln](https://kiln.glassworks.dev/lululemon-mirror-1.1) installs Glassworks on the NXP i.MX8M Mini Mirror 1.1
(`mirror_v1_1`) and keeps its **stock Android 10**, without touching `boot0` or `super`. No Raspberry Pi is
needed—Glassworks reuses the Mirror's built-in Android board. The display has **no touchscreen**, so you control
dashboards through Home Assistant, voice, or automations. The full browser install is verified on a real Mirror
1.1, from Wi-Fi and Home Assistant sign-in to a cold restart back into the dashboard.

**Undo was run on a real Mirror 1.1 on 2026-12-30 and worked.** It erases the Mirror's app storage before it restores the
original start-up software, because the Mirror's own system can't open storage that Glassworks set up. The
Mirror's apps then start fresh, without your Wi-Fi or settings. If Undo stops partway, the Mirror may show its own launcher
again without being finished: only Kiln's last page says that it is, so run Undo again. A power cut during Undo has been
tried only on a simulated Mirror ([how it works, and what is still untested](research/undo.md)).
If Kiln can't run on any computer you have, there are [steps to restore by hand](../../docs/restore-mirror-1.1.md), which nobody
has tried on a real Mirror.

If Kiln stops and says to ask for help, or anything looks unexpected, [open an issue](https://github.com/GlassworksHQ/glassworks/issues)
with Kiln's technical log. Leave out serial numbers, Wi-Fi names and addresses.

## Which Mirror do I have?

Screen size (40" vs 43"), purchase year, and "Studio" branding [cannot identify the board](../lululemon-mirror/research/revisions.md):

- **Mirror 1.1 (this page, beta):** NXP i.MX8M Mini board on stock Android 10 (stock firmware `5.x`, FCC ID `VPYLBEE5HY1MW`). Look for the `A53_UART` and
  `M4_UART` 4-pin headers next to the NXP chip (shown below).
- **[Original Mirror](../lululemon-mirror/README.md) (stable):** Qualcomm MSM8916 board on Android 6.0.1 (stock firmware `1.x`, FCC ID `2AOSD-RLSYM1R0`).

![Close-up of the lululemon Studio Mirror 1.1 NXP board showing the 1.8 V A53_UART header next to M4_UART, with GND, RX, TX, and the unused square 1.8 V pad labeled](research/board-recovery.webp)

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
- **Live RAM-only stock Android 10 + Magisk v31.1 + WebUSB ADB verified on silicon (2026-12-12):**
  Staging a Magisk v31.1 (`arm64-v8a`) ramdisk to U-Boot DRAM (`0x44800000`) via `fastboot usb 0`
  (works even while `unlocked: no`, ~8 MiB in ~1 s) and booting untouched stock `boot_a` + `dtbo_a`
  via `booti` (`orange`/`unlocked`, `androidboot.force_normal_boot=1`, `androidboot.keystore=software`)
  with a `/dev/block/ram0` `/data` RAM disk reached **`sys.boot_completed=1`** (SELinux Enforcing)
  with **zero eMMC writes** (`mmcblk2p9` `userdata` never mounted or touched):
  - `system_a`, `vendor_a`, and `product_a` mounted verified over `dm-verity` (`sha1-ce`).
  - Stock `vendor.keymaster-3-0-software` unlocked fresh FBE `/data` cleanly (`vdc enablefilecrypto` exit 0).
  - `magiskd` + authorized WebUSB `adbd` came up cleanly (note: on this `user` build, `init` must
    transition `overlay.d/*.rc` scripts to `u:r:magisk:s0`, not `u:r:su:s0`).
  - Live ADB & root probes verified `1080×1920` portrait at `60 Hz`, `1,944 MiB` RAM + `600 MiB` zram,
    stock `com.android.webview` 74, zero sensors, single `/dev/input/event0` `KEY_POWER` button,
    1 live camera (`/dev/video0`), 4-channel `48 kHz` `tas5806-audio`, `cpu-thermal` (`47 °C`),
    PWM backlight `80/100`, concurrent `wlan0`/`wlan1` + `eth0` + Bluetooth `ON`, `ip_tables` `nat`
    (with `ip6_tables` omitting `nat`), zero Device Admins on fresh `/data`, and no open TCP `:5555`.
- **Live ARM64 Glassworks (`:generic-android`) verified on silicon in RAM (2026-12-12):**
  Booting with `cma=256M` (`1,676 MiB` regular RAM) and `768 MiB` lazy `/dev/block/ram0`, all 8
  Mirror packages disabled cleanly (`pm disable-user --user 0`), ARM64 `dev.glassworks.generic_android`
  installed and became `HOME`, `KioskService` + ESPHome diagnostics + BLE Improv advertising
  (`AdvertisingSet` legacy PDU, `0 dBm`, `legacyApi=true`) ran with zero crashes, and live `screencap`
  verified the 1080×1920 portrait setup UI on the Mirror display.
- **Browser install, boot animation and signed frame updates (2026-12-12 onward):** Kiln's persistent install runs
  end to end on a real Mirror 1.1. Later frame releases fixed SELinux access and a stock app that kept restarting
  ([changelog](FRAME-CHANGELOG.md)).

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
- [Undo: does it bring back a Mirror that starts?](research/undo.md) covers what Undo reads and writes and in which order, what a
  stop at each step leaves, how to clear a waiting request for recovery, and how to test it.
