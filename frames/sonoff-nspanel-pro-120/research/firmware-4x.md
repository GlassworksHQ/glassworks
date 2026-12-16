---
topic: android
evidence: verified
---

# Stock 4.5.3 and the 4.10.0 update: what changed under Glassworks, and what SONOFF's app does by itself

**Status (2026-12-15): working.** Kiln's install holds on 4.5.3, and the 4.10.0 update can't install over it. SONOFF's
app downloads updates by itself, and the frame agent now keeps that app stopped while Glassworks is HOME. On 4.x
SONOFF's Zigbee stack lives inside that app. The radio speaks EZSP v14 (EmberZNet 8.0.2), which ZHA supports, and the
stock radio firmware is on the `oem` partition, unencrypted. Thread is possible on this radio but not tried.

Device: NSPanel Pro 120, board V1.2, Samsung 7296 MB eMMC, stock 4.5.3 then Kiln-installed (frame 0.3.0 boot image).
Tools: `rkdeveloptool` 1.32, adb (key-authenticated, Kiln's key), Magisk 31.1 `su` for adb (granted on the panel for
this session), `bspatch`, `debugfs` 1.47, radare2, Python 3.

## Question

A second 120 arrived on stock 4.5.3 and boot-looped on the bench. Before and after a Kiln install we wanted to know
why, whether SONOFF's next update can break or undo a Glassworks install, whether the Zigbee coordinator mode still
works on 4.x, and whether the radio can do Thread.

## How we got here

The panel reset every 1 to 5 minutes with no crash record at all: no tombstone, no `system_server` death, no kernel
panic, and every ext4 partition "not cleanly shutdown" on the next boot. That's a hard reset (power or a hardware
watchdog), not Android crashing. The live log then showed SONOFF's app downloading two packages (315 MB) at the same
time, so the investigation turned to the update path. The update check is signed by the device, but the download
links are plain CDN URLs, so the packages could be fetched and taken apart on a computer. To see what the update
patches in `system`, `vendor` and `oem`, the 4.5.3 partitions were read as root and the update applied to them
offline.

The Zigbee question hit a surprise: no `zgateway` on 4.5.3. Its start line in `rootsudaemon.sh` is commented out, and
SONOFF's app runs the stack itself. With the app force-stopped, `/dev/ttyS5` was free, so the radio could be asked
for its version directly. Looking for where the radio's 8.0.2 firmware came from led to `/oem/firmware`, and from
there to its UART pins.

## What we tried

1. **The resets** (2026-12-15, verified). Boots at 17:24:53, 17:27:28, 17:32:02 and 17:35:29 in `dumpsys dropbox`
   (only `SYSTEM_BOOT`, no crash entries). SONOFF keeps per-boot logs in `/data/logs/<boot>/{android,kernel}`
   (mode 777, readable over adb). Every earlier boot's kernel log stops mid-line with no panic, oops, watchdog message
   or shutdown. The earliest boots died 30 to 75 s in, while Wi-Fi was joining or scanning; a later one died during
   the two downloads. After both downloads finished (17:39:42) the panel ran for more than 20 minutes without a
   reset. Not proven: power draw on the internal micro-USB (through a hub) is the leading suspect, with the hardware
   watchdog the other candidate. The kernel also counts each boot toward SONOFF's five-quick-boots recovery
   (`user_reboot_count write 1`, cleared by `clean_vendor_storage` after boot), which is how the panel reached
   recovery earlier.

2. **SONOFF's update check** (verified, from the app's own log). At start the app calls
   `GET https://us-apia.coolkit.cc/v2/d/ota/nspanel-pro?apkVersion=4.5.3&romVersion=4.5.3&zigbeeModuleVersion=20211216V1.0.0`
   with headers `X-CK-Deviceid`, `X-CK-Nonce`, a timestamp and a 64-hex-character signature made from the device's
   secret, so it can't be repeated without a panel. The answer for 4.5.3:

   | Package | URL | MD5 (as sent) | SHA-256 |
   |---|---|---|---|
   | App 4.11.0 (`internalVersion` 82) | `https://global-otadl2bsy.coolkit.cc/nspanel-pro-ver120/apk/82/228V4.11.0.apk` | `8b5c2ad4a755ff81c56a1bbefc07d3dc` | `4cd06e63cfb2e744bbc081bf059e95ed25c980b170f02e9fe8c3c3225ef1182d` |
   | ROM 4.5.3 to 4.10.0 diff (`internalVersion` 32) | `https://global-otadl2bsy.coolkit.cc/nspanel-pro-ver120/rom-diff/32/CK_4.5.3_4.10.0V228-diff.zip` | `de8613fca68791a00adb09ab86af519c` | `1e10b27e5b3062dc17156ce822dfe0a4719bb835f7fac02b5f03eb9e21abdec9` |
   | `cube` (Zigbee host package, below) | none offered | | |

   The download URLs need no authentication. Both downloaded with plain `curl` and matched their MD5s. The app saved
   both to `files/ota/` (`app_4.11.0.apk`, `rom_4.10.0.zip`), set its OTA state to `READY` and showed "New version,
   install now." It also registers for remote installs from SONOFF's cloud. It didn't install anything on its own
   while we watched.

3. **What the 4.10.0 diff does** (read, from `META-INF/com/google/android/updater-script`). Block-based Android OTA,
   source fingerprint `rockchip/px30_evb/px30_evb:8.1.0/OPM8.190605.003/102648:userdebug/test-keys` (4.5.3), target
   `.../095938:...` (4.10.0). In order: device and fingerprint checks; `apply_patch_check` that `boot`'s first
   24,614,912 bytes have SHA-1 `886f5644…` (stock 4.5.3) or `c6ad13af…` (4.10.0); then it patches `system`,
   `vendor`, `oem` and `boot`, and finally writes `uboot.img` to `uboot` **with no check**.
   - **Over a Kiln install it stops at `apply_patch_check`** (E3005), before any write: the Magisk ramdisk and the
     splash change `boot` inside the checked range. Stock 4.5.3 `boot` from Kiln's pre-install backup passes it
     (SHA-1 `886f5644…`, verified).
   - **4.10.0's U-Boot** (`U-Boot 2017.09 (Nov 11 2026 - 09:57:23 +0800)`, file SHA-256 `b21874bb…`, header SHA-256
     `ba03a397…`): unsigned (`signTag` 0), seal reproduces, both copies identical, 32 MiB read guard at the same offset
     (`0xf1b4`), BOOT_LOADER branch at `0x3188`. Kiln's `patchLoaderReadLimit` patches it in exactly the same five
     ranges as 4.5.3's (`0x18–0x1b`, `0x20–0x3f`, `0x3188–0x318b`, `0xf1b4–0xf1b5`, `0xf1b7`), run offline with the
     repo's `kiln/packages/rockusb/src/loader.ts`.
   - **4.10.0's `boot`** (rebuilt from stock 4.5.3 with the diff's `patch/boot.img.p`, SHA-1 matches the target
     `c6ad13af…`): same header v0 layout and sizes; only the kernel build stamp changes (`#969 ... Jun 22` to
     `#986 ... Nov 11 2026`). Ramdisk and RSCE second stage are unchanged, so the boot patch applies as on 4.5.3.
   - **`oem`**: the radio firmware (below) is byte-identical in 4.10.0. 4.10.0 removes `frp/` (an `frpc`
     reverse-tunnel client set up to forward SSH, copied to `/data/local/tmp/frp` by `rootsudaemon.sh`, not running
     on this unit) and `ovbSN`, and adds `web/web.zip` and `web/web-zigbee-map.zip`.
   - Rebuilding `system`, `vendor` and `oem` offline: every `move`, `stash` and file-data `bsdiff` verified its
     SHA-1. One `bsdiff` per partition missed, each covering only ext4 metadata (inode tables and bitmaps with no
     file behind them; `debugfs icheck`), which the kernel rewrites when it replays the journal after a hard reset.

4. **Who runs Zigbee on 4.5.3** (verified). No `zgateway`, no `/vendor/bin/siliconlabs_host`, no `guard_process.sh`.
   `/system/bin/rootsudaemon.sh` has `# sh /vendor/bin/siliconlabs_host/run.sh &` commented out, and
   `chmod 0777 /oem/ember-host/bin/*` points at a directory that doesn't exist. The app logs `启动 Zigbee 服务`
   ("starting the Zigbee service") and binds `com.coolkit.zigbee.ZigbeeService`; its code talks MQTT topics such as
   `zigbee/device/+/firmware-updating`. Its other path, "Cube" (a zigbee2mqtt-based `bridge-cube` run by pm2 inside
   the preinstalled Termux, installed from `/sdcard/cube.tar.gz`), isn't installed on this unit: the app logs `当前cube的版本: null`
   (Cube version: none) and `有无 termux 环境 false` (Termux environment: no). `/dev/ttyS5` is `crw-rw-rw- gps gps` on 4.5.3,
   so any app can open the radio's UART.

5. **The radio, asked directly** (verified, with SONOFF's app force-stopped and nothing else on the port). From adb's
   shell, `busybox stty -F /dev/ttyS5 115200 cs8 -parenb -cstopb raw -echo ixon ixoff -crtscts`, then ASH frames
   written with `busybox printf` and the replies read with `cat`, decoded on the computer:
   ```
   -> 1a c0 38 bc 7e                      (ASH RST)
   <- c1 02 0b ...                        RSTACK, reset reason 0x0b (software)
   -> EZSP version (desired 14)
   <- protocolVersion 14, stackType 2, stackVersion 8.0.2.0
   -> getValue(VERSION_INFO)              <- build 397, 8.0.2.0, GA
   -> getStandaloneBootloaderVersion      <- 0x2502 (a Gecko bootloader is installed)
   -> getMfgToken(MFG_STRING, BOARD_NAME) <- empty (all 0xFF)
   -> getValue(TOKEN_STACK_NODE_DATA)     <- PAN 0xFFFF, channel 0: no network stored
   ```
   The radio's address and network identifiers weren't read. 3.7.0's radio was EmberZNet 6.10.1 (EZSP v8); this one
   was reflashed at some point, by the app or at the factory.

6. **SONOFF's radio firmware** (verified). As root: `/oem/firmware/ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl`, 242,064
   bytes, SHA-256 `0ee98695d91a824e36a68d29153fe592fffa081af9c7177a6f30a7bb8d00388e`, the same in 4.10.0. GBL v3,
   unencrypted, unsigned, `APPLICATION` tag then one `ERASEPROG` tag at flash `0x4000` (16 KB bootloader below),
   valid end CRC. Not in either app APK (scanned every entry for the GBL tag), not on `/sdcard`.

7. **The radio's UART pins** (read, from the GBL's code). `sl_iostream_usart_init` at `0x7e14` copies its
   `sl_iostream_usart_config_t` byte by byte and passes each port and pin pair to `GPIO_PinModeSet`. TX and RTS go
   push-pull, RX and CTS go input. The caller at `0x4d3c` builds it from literals at `0x4db0` to `0x4db8`, and the
   `USART_InitAsync_TypeDef` at `0x3a374` sets byte `0x19` (`hwFlowControl`) to 3 (CTS and RTS):

   | | |
   |---|---|
   | Peripheral | USART0 (`0x50058000`), 115200 |
   | TX / RX | PD01 / PD00 |
   | CTS / RTS | PC03 / PC04, hardware flow control |

   The host side still worked with XON/XOFF and `-crtscts` (step 5), so the radio's CTS reads as asserted on this board.

8. **SONOFF's root daemon** (verified). `daemonsu:master` and `daemonsu:mount:master` run as root on 4.5.3 (started by
   `rootsudaemon.sh`), and `/system/xbin/su -c id` from adb's shell answered `uid=0(root)` with no prompt. Magisk's
   `/sbin/su` comes first on `PATH`, so SONOFF's app got `request rejected (10047)` from Magisk at 17:43 under Glassworks.

9. **Keeping SONOFF's app stopped** (verified). `am force-stop com.eWeLinkControlPanel` once, then a check every
   10 s for 15 minutes: the app never came back (Android cancelled its queued service restarts), no resets, the panel
   stayed awake, Glassworks stayed in front. The community report that the panel "may enter deep sleep" without
   SONOFF's app didn't happen here.

## Result

| Question | Answer |
|---|---|
| Can 4.10.0 install over a Kiln install? | No: it stops at its `boot` check before writing anything (step 3). It also can't get root from Magisk (step 8). |
| Can Kiln install on 4.10.0? | Its U-Boot patches exactly like 4.5.3's and its `boot` keeps the same layout (step 3). Untested on a panel. |
| Does Zigbee over TCP work on 4.x? | The radio speaks EZSP v14 / EmberZNet 8.0.2 at 115200 (step 5), which ZHA supports. The radio script now treats SONOFF's app as the 4.x stack. ZHA forming a network through the bridge is untested. |
| Thread? | The radio (EFR32MG21, Gecko bootloader, pins above) can run an OpenThread RCP, and reflashing SONOFF's GBL undoes it. Not tried: needs an RCP built for these pins, a way back into the bootloader from it, and an OK to write the radio. |
| Why the boot loop? | Hard resets, most likely power (step 1). Not proven. |

## How to reproduce

- **Panel side, read-only:** the per-boot logs (`adb pull /data/logs`), `dumpsys dropbox`, the live log. Steps 5 to 7
  need SONOFF's app stopped (`am force-stop com.eWeLinkControlPanel`; opening the app or a restart undoes it) and, for
  `/oem/firmware` and partition reads, root.
- **Computer side, no panel:** fetch the packages from the URLs in step 2 (check the MD5), then apply the block diff
  to the matching source images with any `transfer.list` v4 applier (`new`, `zero`, `move`, `bsdiff`, `stash`,
  `free`; no `imgdiff` in this diff). The maintainers keep the 4.5.3 source images, the rebuilt 4.10.0 images and
  SONOFF's packages privately, never in this repo.
- **Newer releases:** the CDN paths follow `nspanel-pro-ver120/apk/<internalVersion>/228V<version>.apk` and
  `nspanel-pro-ver120/rom-diff/<internalVersion>/CK_<from>_<to>V228-diff.zip`. The next offer only shows up in a
  signed check from a panel on 4.10.0 (the app's log prints the full answer).

## Open questions

- The reset cause: a direct supply instead of the hub, and the hardware watchdog's state, would separate power from
  watchdog.
- The 4.11.0 app: what its HOME activity, update and remote-install paths look like (not opened yet).
- Thread: an RCP image for PD01/PD00/PC03/PC04, whether it supports "reset to bootloader", and whether the board
  wires `uart5`'s CTS/RTS to the radio.
- Whether the app (or the factory) flashed the radio from `/oem/firmware`, and on what condition.
