<h1 align="center">SONOFF NSPanel Pro 120</h1>

<p align="center">
  <b>A 4.7-inch portrait wall panel with a built-in Zigbee radio</b><br>
  Beta. Install and Undo are verified on stock 3.7.0 and 4.5.3.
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
  <a href="https://www.glassworks.dev/frames/sonoff-nspanel-pro-120">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/sonoff-nspanel-pro-120">Install with Kiln (beta)</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

The NSPanel Pro 120 is SONOFF's larger NSPanel Pro: a Rockchip RK3326-S with 2 GB of RAM and 8 GB of eMMC,
a 750 × 1334 portrait screen, a Silicon Labs EFR32MG21 Zigbee module, and Android 8.1 built as `userdebug`
with test keys. Its boot chain is unsigned, which is what makes a reversible Glassworks install possible.

**Beta in Kiln.** Kiln's browser install reaches the panel through its RockUSB Loader over the internal micro-USB: it backs up, writes a temporary loader to U-Boot Copy A, patches boot, and restores U-Boot Copy A before Android starts. Verified on real units running stock 3.7.0 and 4.5.3. The radio is in beta: Zigbee coordinator mode ships in the boot image, and the signed frame bundle adds the other [radio roles](docs/radio.md) on stock 4.x with SONOFF’s rollback GBL.

## Status

| Layer | State |
|---|---|
| Hardware research and bench backup | Done on one unit (2026-12-11): Loader through the board's `UBOOT` pad, U-Boot's 32 MiB read guard patched in one copy, the whole eMMC read |
| Frame design (this folder) | `frame.json`, render; beta status in Kiln |
| Boot splash and animation | Verified on stock 3.7.0 ([preview](../../branding/sonoff-nspanel-pro-120/preview.webp)) |
| App, panes, frame agent | Verified on stock 3.7.0: signed ARM64 app, frame agent (`0.3.0` boot image with hybrid OTA bundle verifier), SSH closed, ADB hardened, Bluetooth proxy, touch, `Glassworks_NNNN` hotspot overlay. On stock 4.5.3: app, frame agent, presence wake, and app and frame updates from Home Assistant |
| Zigbee coordinator | Beta: Zigbee coordinator mode over TCP for ZHA (EFR32MG21, EZSP v8 on 3.7.0 and v14 on 4.x, 115200 8N1 on `/dev/ttyS5`). On 3.x, Off leaves SONOFF's `zgateway` untouched; on 4.x SONOFF's Zigbee stack runs inside SONOFF's app, which the frame agent keeps stopped |
| Zigbee router | Beta on 4.x. The router joined ZHA and the firmware round trip preserved a test coordinator network. Switching to it from the panel works; joining has only been tested with the firmware on its own. |
| Thread border router and repeater | Beta on 4.x. The repeater joins a Thread network from the panel's own QR page. The border router starts and waits for Home Assistant to add it. Forwarding Thread traffic through the panel works. [Radio roles and recovery](docs/radio.md) |
| Kiln install and Undo | Verified on stock 3.7.0 and 4.5.3: one `UBOOT` pad bridge on install, warm `adb reboot bootloader` on Undo. If the boot logo stays for more than two minutes after Undo, reconnect the micro-USB cable |

## Install

Open **[kiln.glassworks.dev/sonoff-nspanel-pro-120](https://kiln.glassworks.dev/sonoff-nspanel-pro-120)** in Google
Chrome or Microsoft Edge (Firefox and Safari do not support WebUSB) with a **micro-USB to USB-A data cable**.
Leave the rear power box detached while the case is open so the board is powered over USB only.

### One-time setup for your computer

In RockUSB Loader mode, the panel's screen stays dark and Chrome lists it as `Rockchip Loader (2207:330d)`. On a Mac
there is nothing extra to set up. Windows and Linux need a one-time setup before Chrome or Edge can open it:

| Operating system | One-time preparation |
|---|---|
| **macOS** | None. If you have `adb` installed, run `adb kill-server` first so nothing else holds the USB connection. |
| **Windows** | Follow the [Zadig steps below](#windows-winusb-driver-with-zadig) once the panel is in RockUSB Loader (screen dark). |
| **Linux** | Save the udev rules below to `/etc/udev/rules.d/51-nspanel-pro-120.rules`, run `sudo udevadm control --reload`, and stop `adb` if it is running (`adb kill-server`). Then, with the rear power box still disconnected, unplug micro-USB, bridge `UBOOT` and `GND` while plugging micro-USB back in, and remove the bridge after 3–5 seconds. |

```
SUBSYSTEM=="usb", ATTR{idVendor}=="2207", ATTR{idProduct}=="330d", MODE="0660", TAG+="uaccess"
SUBSYSTEM=="usb", ATTR{idVendor}=="2207", ATTR{idProduct}=="0001", MODE="0660", TAG+="uaccess"
```

#### Windows: WinUSB driver with Zadig

Chrome and Edge on Windows can only talk to RockUSB Loader through Microsoft's **WinUSB** driver. Before opening Zadig,
make sure the panel is actually in RockUSB Loader (**screen completely dark**)—if you see the SONOFF logo or an
Android robot ("No command"), see [Troubleshooting](#troubleshooting) first, because Zadig will not list `2207:330d`
in that mode.

1. Download and open **[Zadig](https://zadig.akeo.ie/)**.
2. In the top menu, click **Options** and check **List All Devices**.
3. Open the large device dropdown at the top and select the panel. Look at the **USB ID** boxes right below the
   dropdown to confirm you picked the right device: it must read **`2207`** and **`330D`** (the device name in the
   dropdown varies depending on existing drivers—for example `Rockusb Device`, `Class for rockusb devices`, or
   `Unknown Device`).
4. To the right of the green arrow, make sure the target driver is set to **WinUSB** (use the up/down arrows next to
   the box if another driver is selected).
5. Click **Install Driver** (or **Replace Driver** if a Rockchip driver is already installed) and wait for Zadig to
   finish.
6. Close Zadig. With the rear power box still disconnected, unplug the micro-USB cable, bridge `UBOOT` and `GND` while
   plugging it back in, remove the bridge after 3–5 seconds, and click **Connect** in Kiln.

Replacing Rockchip's driver with WinUSB stops `RKDevTool` from seeing the panel until you roll the driver back in
Device Manager.

### Troubleshooting

| Symptom | What to try |
|---|---|
| **The screen shows the SONOFF logo or an Android robot ("No command") instead of staying dark** | The panel either missed the `UBOOT`–`GND` bridge at power-on or did not detect a USB **data** connection from your computer (a charge-only micro-USB cable or charging-only port). With the rear power box detached, unplug USB, switch to a micro-USB **data** cable plugged directly into your computer, bridge `UBOOT` and `GND` (leaving `RST` untouched) before plugging in, and remove the bridge after 3–5 seconds. While Android or "No command" is showing, Kiln and Zadig will not list `2207:330d`. |
| **Kiln connects but stops reading while the screen stays black** | Unplug USB and leave the rear power box detached. Remove the bridge. Connect a different micro-USB data cable directly to the computer. Bridge only `UBOOT` and `GND` as you plug the cable into the board, leave `RST` clear, and remove the bridge after 3–5 seconds. A black screen and `2207:330d` can also mean MaskROM, where Kiln can’t read this panel. If it stops again, pause and use **See the report** in Kiln to ask for help. Don’t try other pads. |
| **`Rockchip Loader (2207:330d)` does not appear in Chrome/Edge, or won't open** | Confirm the panel's screen stayed dark. On Windows, complete all six [Zadig WinUSB steps](#windows-winusb-driver-with-zadig) for USB ID `2207` `330D` (including re-entering Loader in step 6). On Linux, add the [udev rules](#one-time-setup-for-your-computer) and re-enter Loader with the `UBOOT`–`GND` bridge (rear power box disconnected). Close any other Kiln tab or `adb` (`adb kill-server`). |

## Hardware

[See the V1.2 board photo and connector locations](research/hardware.md#bench-photo).

| | |
|---|---|
| SoC | Rockchip RK3326-S, 4× Cortex-A35, Mali-G31 |
| Memory | 2 GB RAM, Samsung 8 GB eMMC 5.1 |
| Screen | 4.7-inch, 750 × 1334, portrait |
| Radios | Zigbee (SONOFF lists Zigbee 3.0; SM-044 module on UART5, EZSP: [v8 / EmberZNet 6.10.1 on stock 3.7.0](research/hardware.md#radio-probe-read-only-for-the-bench), [v14 / EmberZNet 8.0.2 on stock 4.5.3](research/firmware-4x.md)), Wi-Fi and Bluetooth LE (RTL8723DS in the FCC photos, AIC8800 in the device tree: to confirm on the unit) |
| Sensors | Light and proximity (STK3A5x) |
| Audio | 1 W speaker, two microphones |
| USB | Internal micro-USB only, on the main board's edge |
| Recovery | RockUSB Loader: bridge the `UBOOT` pad to `GND` while plugging in USB (case open) |
| Android | 8.1, `userdebug`, test keys, stock software 3.7.0 and 4.5.3 |

## Build and test locally

```sh
./gradlew -Ps1Abi=arm64-v8a :nspanel-pro-120:assembleDebug :nspanel-pro-120:testDebugUnitTest
frames/sonoff-nspanel-pro-120/tools/root/test/run.sh
```

The app uses the shared panel panes. The light sensor and proximity wake are verified on a panel.
The [frame agent](tools/root) handles the time zone, app and frame updates, the Bluetooth address, the setup hotspot and
the radio. The APK alone doesn't install it.

## Try Kiln locally

Run `npm run dev -w @glassworks/kiln-app` and use a desktop Chromium browser.

| Route | What to expect |
|---|---|
| [Simulate the install](http://localhost:5174/sonoff-nspanel-pro-120?demo=run) | A simulated panel in the shared wizard: the RockUSB Loader, the temporary loader, the backup and the boot patch. No physical USB. |
| [Simulate Undo](http://localhost:5174/sonoff-nspanel-pro-120?demo=undo-done) | The result after restoring the stock boot and U-Boot. |

Kiln's staged first-boot script matches the one covered by the frame's safety tests. USB reconnection (including the
temporary loader's return to Loader after a reset), first boot and a full Undo are verified on a real panel.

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

## What the install does

Kiln's install follows the plan from the [research](research/hardware.md), keeping the panel returnable to stock with SONOFF's updates:

1. Open the case, bridge `UBOOT` to `GND`, and plug in the internal micro-USB to enter Loader.
2. Read the chip, the partition table and both U-Boot copies; back up U-Boot, boot, recovery and misc first.
3. Write a temporary loader to U-Boot Copy A only so RockUSB can read past 32 MiB and the panel restarts straight back into Loader (no second pad bridge); Copy B stays stock.
4. Read boot twice, patch it with Magisk and the frame agent (boot header v0, arm64), write it whole and read it back.
5. Put stock U-Boot Copy A back from the backup, verify both copies, and restart into Android.
6. Install the app over authenticated ADB, keep eWeLink, and make Glassworks HOME.

Verified offline: the loader patch and its seal, the boot image's kernel and RSCE second stage preserved, the overlay's files and the baked ADB key, the backup and undo order, Copy B never written, and every write read back. The installer unit tests and Kiln's full forgiveness contract (clean, auth refused, USB drop, reload in every step, stalled download, no touch) pass in simulation.

**Verified on a real panel:** the first boot from stock, USB coming back after the temporary loader, Android's key authentication, the splash on the display, screen off and wake, and a full Undo back to stock. Five restarts aren't a rollback plan ([why](research/hardware.md#launcher-and-boot-accounting-2026-12-11)); the backup is.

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
| [firmware-4x.md](research/firmware-4x.md) | Stock 4.5.3 and the 4.10.0 update: what SONOFF's app downloads by itself, why the update can't install over Glassworks, Zigbee on 4.x (EZSP v14), the radio firmware and pins, and Thread's preconditions |
| [thread-rcp.md](research/thread-rcp.md) | Can the SM-044 run Thread and return to Zigbee? Stock pinout, two offline OpenThread RCP builds, Android OTBR and an untested recovery plan for 4.5.3 |
| [transparent-region-walks.md](research/transparent-region-walks.md) | Which SurfaceView made every layout walk the whole view tree while the heavy dashboard opened (#2800): the video overlay's hidden one. Dumps, framework source, and base-against-fix profiles |
| [interpreted-libraries.md](research/interpreted-libraries.md) | Why the heavy open ran in ART's interpreter with Vitro compiled (#3059): the libraries no baseline profile listed, and two Android 9 calls Android 8.1 couldn't verify. Odex and verifier dumps, call-graph profiles, base against fix |
