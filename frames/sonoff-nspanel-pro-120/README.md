<h1 align="center">SONOFF NSPanel Pro 120</h1>

<p align="center">
  <b>A 4.7-inch portrait wall panel with a built-in Zigbee radio</b><br>
  Under development: researched and backed up on a real unit, not installable yet.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-under-development-on-dark.svg">
    <img alt="Status: under development" src="https://www.glassworks.dev/brand/badge-status-under-development-on-light.svg" height="30">
  </picture>
</p>

The NSPanel Pro 120 is SONOFF's larger NSPanel Pro: a Rockchip RK3326-S with 2 GB of RAM and 8 GB of eMMC,
a 750 × 1334 portrait screen, a Silicon Labs EFR32MG21 Zigbee module, and Android 8.1 built as `userdebug`
with test keys. Its boot chain is unsigned, which is what makes a reversible Glassworks install possible.

**Bench development only.** The Android app builds locally. Kiln has no public install flow for this panel.

## Status

| Layer | State |
|---|---|
| Hardware research and bench backup | Done on one unit (2026-12-11): Loader through the board's `UBOOT` pad, U-Boot's 32 MiB read guard patched in one copy, the whole eMMC read |
| Frame design (this folder) | `frame.json`, render; measurements from the manual and FCC photos, not yet a unit |
| Boot splash and animation | [Preview](../../branding/sonoff-nspanel-pro-120/preview.webp) and [offline fit check](research/hardware.md#offline-branding-test-2026-12-11) complete. Live boot pending. |
| App, panes, frame agent | ARM64 development APK and time-zone agent tested offline. Panel verification pending. |
| Kiln install | [Read-only preflight](installer/src/index.ts) and two-partition backup checks. No install or restore writes. |

## Hardware

[See the V1.2 board photo and connector locations](research/hardware.md#bench-photo).

| | |
|---|---|
| SoC | Rockchip RK3326-S, 4× Cortex-A35, Mali-G31 |
| Memory | 2 GB RAM, Samsung 8 GB eMMC 5.1 |
| Screen | 4.7-inch, 750 × 1334, portrait |
| Radios | Zigbee (SONOFF lists Zigbee 3.0; [SM-044 module on UART5, host protocol unverified](research/hardware.md#radio-support)), Wi-Fi and Bluetooth LE (RTL8723DS in the FCC photos, AIC8800 in the device tree: to confirm on the unit) |
| Sensors | Light and proximity (STK3A5x) |
| Audio | 1 W speaker, two microphones |
| USB | Internal micro-USB only, on the main board's edge |
| Recovery | RockUSB Loader: bridge the `UBOOT` pad to `GND` while plugging in USB (case open) |
| Android | 8.1, `userdebug`, test keys, stock software 3.7.0 |

## Build and test locally

```sh
./gradlew -Ps1Abi=arm64-v8a :nspanel-pro-120:assembleDebug :nspanel-pro-120:testDebugUnitTest
frames/sonoff-nspanel-pro-120/tools/root/test/run.sh
```

The app uses the shared panel panes. Sensor reporting and wake still need a bench test.
The [frame agent](tools/root) handles time-zone requests only. The APK alone doesn't install it.

## Check a panel or backup in Kiln

The [installer library](installer) has no public route. On authorized USB, `checkAndroid` checks the
model and firmware, reports the selected HOME and classifies device ownership. An unknown owner
or an unexpected HOME needs investigation before setup. No settings change.

`checkStock` validates the storage layout and reads the stock partitions twice. If the Loader masks
the boot image it returns `boot-unreadable` without producing a backup. For the existing bench
captures, `importStockCaptures` uses the original 32 MiB read for stock U-Boot and the full raw
capture for boot. It checks that both partition tables match. `verifyStockBackup` checks each
image against the known 3.7.0 hashes.

The resulting ZIP covers **only U-Boot and boot**. Keep the full backup private and separate.
The ZIP cannot restore other partitions such as `resource` or `oem`.

```sh
npm run typecheck -w @glassworks/sonoff-nspanel-pro-120-installer
npm test -w @glassworks/sonoff-nspanel-pro-120-installer
```

## How it will install

The plan, from the [research](research/hardware.md), keeps the panel returnable to stock with SONOFF's updates:

1. Open the case and connect the internal micro-USB. Enter Loader with the `UBOOT` pad.
2. Patch one of U-Boot's two copies so RockUSB can read past 32 MiB, back up the whole eMMC, and put the
   stock copy back.
3. Patch `boot` with Magisk and the frame agent, and install the app.

Before changing HOME, record the current launcher and check for a device owner. Plan to request
active admin for screen lock only. Keep eWeLink enabled and leave SONOFF's boot service alone.
On the bench, verify Glassworks starts, locks and wakes across two cold boots, then switch HOME
back and confirm the original launcher works. [Five restarts aren't a rollback plan](research/hardware.md#launcher-and-boot-accounting-2026-12-11).

Undo must also restore every written partition from the backup. Nothing in this plan uses the eWeLink developer
agreement, which SONOFF's users report ends official updates for good.

## Tools

- [`tools/nspanel-pro/recon.sh`](../../tools/nspanel-pro/recon.sh) and [`recon.ps1`](../../tools/nspanel-pro/recon.ps1): read-only
  inventory over `adb`.
- [`tools/nspanel-pro/rockusb-backup/`](../../tools/nspanel-pro/rockusb-backup/): browser pages on Kiln's
  `@glassworks/rockusb` for the eMMC backup and the U-Boot read-guard patch.

## Research notes

| Note | What's in it |
|---|---|
| [hardware.md](research/hardware.md) | What the panel is, the entry points ranked to keep SONOFF's updates, and the bench log: Loader through the `UBOOT` pad, the 32 MiB read wall, the legacy `LOADER` U-Boot read offline, and the Copy-A-only patch, verified on the unit |
