<h1 align="center">SONOFF NSPanel Pro 120</h1>

<p align="center">
  <b>A 4.7-inch portrait wall panel with a built-in Zigbee radio</b><br>
  Under development. The staged files passed offline checks. First boot on a real panel remains unverified.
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

**Bench development only.** Kiln's browser install reaches the panel through its RockUSB Loader over the internal micro-USB: it backs up, writes a temporary loader to U-Boot Copy A, patches boot, and restores U-Boot Copy A before Android starts. Built and tested offline in a simulator; the stock-to-Glassworks boot still needs a real panel.

## Status

| Layer | State |
|---|---|
| Hardware research and bench backup | Done on one unit (2026-12-11): Loader through the board's `UBOOT` pad, U-Boot's 32 MiB read guard patched in one copy, the whole eMMC read |
| Frame design (this folder) | `frame.json`, render; measurements from the manual and FCC photos, not yet a unit |
| Boot splash and animation | [Preview](../../branding/sonoff-nspanel-pro-120/preview.webp) and [offline fit check](research/hardware.md#offline-branding-test-2026-12-11) complete. Live boot pending. |
| App, panes, frame agent | ARM64 development APK and time-zone agent tested offline. Panel verification pending. |
| Kiln install | [RockUSB install and Undo](installer/src/recipe.ts): a temporary loader in U-Boot Copy A, the boot patch (Magisk, the frame agent, splash and animation), and provisioning over ADB. Tested offline against a simulated Loader; a real panel run is pending. |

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

## Try Kiln locally

Run `npm run dev -w @glassworks/kiln-app` and use a desktop Chromium browser.

| Route | What to expect |
|---|---|
| [Simulate the install](http://localhost:5174/sonoff-nspanel-pro-120?demo=run) | A simulated panel in the shared wizard: the RockUSB Loader, the temporary loader, the backup and the boot patch. No physical USB. |
| [Simulate Undo](http://localhost:5174/sonoff-nspanel-pro-120?demo=undo-done) | The result after restoring the stock boot and U-Boot. |

**Verified offline.** Kiln's staged first-boot script matches the one covered by the frame's safety tests.
USB reconnection (including the temporary loader's return to Loader after a reset), first boot and a full Undo still need verification on a real panel.

**Android setup** checks the model, board, Android API, primary user, USB authentication, device ownership,
launcher and running frame agent. It verifies that Glassworks opens before switching HOME. Undo can return
HOME to eWeLink even if the frame agent is down.

## Check a panel or backup in Kiln

In the [installer library](installer), `checkAndroid` checks the
120 model, RK3326 board and Android 8.1 API level, reports the selected HOME and classifies device ownership. An unknown owner
or an unexpected HOME needs investigation before setup. No settings change.

`checkStock` validates the storage layout and reads the stock partitions twice. If the Loader masks
the boot image it returns `boot-unreadable` without producing a backup. For the existing bench
captures, `importStockCaptures` uses the original 32 MiB read for stock U-Boot and the full raw
capture for boot. It checks that both partition tables match. `verifyStockBackup` checks each
image against the known 3.7.0 hashes.

The resulting ZIP covers **only U-Boot and boot**. Keep the full backup private and separate.
The ZIP cannot restore other partitions such as `resource` or `oem`. Undo derives Copy A from this ZIP only after checking both known hashes and comparing both loader copies.

Before the first loader write, Kiln saves both copies as found and verifies the saved bytes in browser
storage. This snapshot is separate from the full Undo backup. Before writing boot, the wizard stores
the full backup, which adds a separate stock Copy A, `recovery`, `misc` and the GPT.

```sh
npm run check:staged -w @glassworks/sonoff-nspanel-pro-120-installer
npm run typecheck -w @glassworks/sonoff-nspanel-pro-120-installer
npm test -w @glassworks/sonoff-nspanel-pro-120-installer
```

## Remaining firmware work

Kiln's install now does the plan from the [research](research/hardware.md), keeping the panel returnable to stock with SONOFF's updates:

1. Open the case, bridge `UBOOT` to `GND`, and plug in the internal micro-USB to enter Loader.
2. Read the chip, the partition table and both U-Boot copies; back up U-Boot, boot, recovery and misc first.
3. Write a temporary loader to U-Boot Copy A only so RockUSB can read past 32 MiB and the panel restarts straight back into Loader (no second pad bridge); Copy B stays stock.
4. Read boot twice, patch it with Magisk and the frame agent (boot header v0, arm64), write it whole and read it back.
5. Put stock U-Boot Copy A back from the backup, verify both copies, and restart into Android.
6. Install the app over authenticated ADB, keep eWeLink, and make Glassworks HOME.

Verified offline: the loader patch and its seal, the boot image's kernel and RSCE second stage preserved, the overlay's files and the baked ADB key, the backup and undo order, Copy B never written, and every write read back. The installer unit tests and Kiln's full forgiveness contract (clean, auth refused, USB drop, reload in every step, stalled download, no touch) pass in simulation.

**Still needs a real panel:** the stock-to-development boot, live USB re-enumeration after the temporary loader, Android's key authentication, the splash on the display, screen lock and wake, and a full Undo back to stock. Five restarts aren't a rollback plan ([why](research/hardware.md#launcher-and-boot-accounting-2026-12-11)); the backup is.

Nothing in this plan uses the eWeLink developer agreement, which SONOFF's users report ends official updates for good.

## Tools

- [`tools/nspanel-pro/recon.sh`](../../tools/nspanel-pro/recon.sh) and [`recon.ps1`](../../tools/nspanel-pro/recon.ps1): read-only
  inventory over `adb`.
- [`tools/nspanel-pro/rockusb-backup/`](../../tools/nspanel-pro/rockusb-backup/): browser pages on Kiln's
  `@glassworks/rockusb` for the eMMC backup and the U-Boot read-guard patch.

## Research notes

| Note | What's in it |
|---|---|
| [hardware.md](research/hardware.md) | What the panel is, the entry points ranked to keep SONOFF's updates, and the bench log: Loader through the `UBOOT` pad, the 32 MiB read wall, the legacy `LOADER` U-Boot read offline, and the Copy-A-only patch, verified on the unit |
