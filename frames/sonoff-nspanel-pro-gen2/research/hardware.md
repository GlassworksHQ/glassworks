---
topic: hardware
evidence: verified
---

# SONOFF NSPanel Pro (Gen 2) — Day-1 Hardware Bring-Up

**Status (2026-12-21): verified on real hardware.** Bench bring-up of a retail SONOFF NSPanel Pro (Gen 2) running
stock `4.7.0` (`ro.product.version=ns_relay_4.7.0`, Android 11).

## Hardware summary

| Field | Value | Confidence |
| --- | --- | --- |
| SoC | Rockchip PX30-S (`rk3326`, 4× Cortex-A35, Mali-G31 Bifrost, `arm64-v8a`) | verified |
| RAM / Swap | 2 GB (`MemTotal: 2020760 kB`) + 1 GB `zram0` (`zramsize=50%`) | verified |
| Storage | 32 GB Samsung eMMC (`61,079,552` sectors, `29,824 MB`; `userdata` 23.3 GiB) | verified |
| OS / Kernel | Android 11 (`API 30`), Linux `4.19.232` (`aarch64`, `userdebug`, `SELinux Permissive`) | verified |
| Fingerprint | `rockchip/PX30_Android11/PX30_Android11:11/RD2A.211001.002/eng.huangs.20260716.100603:userdebug/release-keys` | verified |
| Stock identity | `ro.build.display.id=4.7.0`, `ro.product.version=ns_relay_4.7.0` | verified |
| Display | 480 × 480 MIPI-DSI (`simple-panel-dsi`), `160 dpi` (`480 × 480 dp`) | verified |
| Touch | `chsc5xxx@2e` (`chipsemi,chsc_cap_touch`) + `smatek@3C` on `i2c1` | verified |
| Sensors | Sensortek STK3A5x proximity (`wakeUp`, `/sys/class/st_psensor/psensor_value`) + ambient light on `i2c2` (`0x48`), plus accelerometer | verified |
| Audio | RK809 PMIC + codec (`rockchip,rk809-codec`) | verified |
| Wi-Fi / BT | AIC8800 (`wifi_chip_type=AIC8800`, BT on `/dev/ttyS0` / `/dev/ttyS1`) | verified |
| Zigbee / Thread | Silicon Labs **EFR32MG24A420F1536IM48** (+20 dBm PA, 1536 KiB flash, 256 KiB SRAM, QFN48, `DEVINFO->PART=0x011801a4`, `devicenum=420`, `nodePlat=4`, `nodeMicro=24/0x18`, `nodePhy=15/0x0f`) on `/dev/ttyS5` (`0xff178000`, `PC1` TX / `PC2` RX, `115200 8N1`, `flow=none`, `38.4 MHz` HFXO, Buck DC-DC enabled) | verified |
| Radio firmware | Gecko Bootloader `v2.05.02` (`0x2502`, `0x08000000..0x08005FFF`, app base `0x08006000`, NVM3 `0x08176000..0x0817E000`), EmberZNet `8.0.2.0 build 397 GA` (EZSP v14). Note: `/odm/firmware/ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl` (SHA-256 `0ee98695...`) is a leftover **MG21** (`0x00004000`) file; Glassworks bundles a reproducible `8.0.2.0` MG24 `ncp.gbl` rollback image | verified |
| Radio GPIOs | `gpio100` (`GPIO3_A4`, active-low reset) and `gpio62` (`GPIO1_D6`, wired to MG24 `PC0` active-low bootloader activation), both exported `0666` by `/system/bin/rootcmd.sh` | verified |
| Relays | Two built-in mains relays: `/sys/class/st_relay/relay1` and `/sys/class/st_relay/relay2` (active-high `1`/`0`, `0644 root:root`), plus `/sys/class/st_relay/mode` (`0,0`); DTB node `/st-relay-timer` (`px30-timer-ch2`) | verified |
| Boot splash | RSCE `logo.bmp` & `logo_kernel.bmp` inside `boot` `second` stage: 480 × 480, 8-bit paletted BMP (`comp=0`); `ns_relay_4.10.0` has `logo.bmp` only | verified (4.10.0: read) |
| Boot animation | `/odm/media/bootanimation.zip` (`480 480 12`) | verified |

## Bootloader & partition layout

Entering RockUSB Loader (`2207:330d`): detach from the rear relay base, remove the 4 corner screws and back plate,
loosen the 4 top board screws and unclip the two side clips (next to the speaker and lower pogo pin) to tilt the PCB
slightly for the internal bottom-right USB-C port, and hold the internal `UBOOT` tactile button (lower of the two
switches in the upper right, below `RST`, next to the Zigbee chip; see `board-recovery.webp`) while plugging in USB-C.

GPT (`rkdeveloptool ppt` + `rl 0x0 0x40`):

| Partition | Start LBA | Size | Notes |
| --- | --- | --- | --- |
| `security` | `0x00002000` | 4 MiB | untouched |
| `uboot` | `0x00004000` | 4 MiB | two identical 2 MiB unsigned (`signTag=0`) legacy `LOADER` copies (`Copy A == Copy B`, SHA-256 `33e32f4d...`) |
| `trust` | `0x00006000` | 4 MiB | untouched |
| `misc` | `0x00008000` | 4 MiB | backed up |
| `dtbo` | `0x0000a000` | 4 MiB | bench backup only (not in Kiln's backup ZIP) |
| `vbmeta` | `0x0000c000` | 1 MiB | `AVB0`, `flags=2` (verification disabled from factory) |
| `boot` | `0x0000c800` | 40 MiB | Android boot `hdr_ver=2`, `page=2048`, gzip ramdisk, `arm64-v8a` `/init` (`0xb7`), no AVB footer |
| `recovery` | `0x00020800` | 96 MiB | backed up |
| `backup` | `0x00050800` | 384 MiB | untouched |
| `cache` | `0x00110800` | 384 MiB | Magisk `preinitDevice: 'cache'` |
| `metadata` | `0x001d0800` | 16 MiB | untouched |
| `stback` | `0x001d8800` | 1500 MiB | untouched |
| `baseparameter` | `0x004c6800` | 1 MiB | untouched |
| `super` | `0x004c7000` | 4096 MiB | dynamic partitions (`system`, `vendor`, `odm`, `product`, `system_ext`) |
| `userdata` | `0x00cc7000` | 23282 MiB | software FBE |

Stock `uboot` enforces the standard Rockchip 32 MiB (`LBA 0x10000`) `0xCC` read wall. `@glassworks/rockusb`'s
`inspectLoaderImage` and `patchLoaderReadLimit(copyA, { autoLoader: true })` matched and patched Copy A on the first
try, allowing full read-back verified bench backup of `boot`, `recovery`, `misc`, and `dtbo` (Kiln's own backup stores `gpt`, `uboot`, `uboot_a`, `boot`, `recovery`, and `misc`) and verified restoration of
stock Copy A.

**`ns_relay_4.10.0` boot image (verified offline on one owner's dump, 2026-12-28; install untested).** The
owner's 4.10.0 `boot` is a valid header v2 image (page 2048, SHA-1 `id` checks out) ending at `0x02001800`. Past
that, the 0x1E000 bytes are exactly the last 0x1E000 bytes of its own RSCE `second` (part of `logo.bmp`, then
`battery_0.bmp`), then a byte-identical copy of its 106,735-byte DTB at `0x0201F800`, then zeros: an older,
longer image (kernel 0x1E000 bytes bigger, same `second` and DTB) that the update wrote a shorter one over.
`recovery` has similar trailing data. Two Kiln runs read identical dumps. Before the fix, Kiln refused the image
(*data after its last block that a repack would drop*) after the backup and before any `boot` write, then
restored stock Copy A. Kiln now drops copies of the image's own blocks there, and as the first leftover data the
end of one (see `bootpatch-spec.md`, "Leftover block copies").

The 4.10.0 `second` has no `logo_kernel.bmp`: its entries are `rk-kernel.dtb`, `battery_1.bmp` to `battery_5.bmp`,
`battery_fail.bmp`, `logo.bmp` and `battery_0.bmp`. The splash swap replaced both logos and refused this image too, so
Kiln now replaces `logo.bmp` alone when `logo_kernel.bmp` is missing. Offline, the owner's image reads, takes a
480 × 480 splash and patches with stand-in Magisk binaries. Still owed: a real 4.10.0 install, including whether the
kernel keeps U-Boot's logo up without `logo_kernel.bmp`.

### What the Loader calls its chip (read, 2027-01-01; no new probe)

Question: could a real Gen 2 name another chip than the `3326` Kiln asks for?

- **The name comes from the bootloader's build, not from the silicon** (`read`).
  [Rockchip's U-Boot](https://github.com/rockchip-linux/u-boot/blob/next-dev/arch/arm/mach-rockchip/chip_info.c) fills
  it in at compile time: `3326` for a build with `CONFIG_ROCKCHIP_RK3326`, `PX30` for one with only
  `CONFIG_ROCKCHIP_PX30`. The same SoC can name either, so `PX30-S` on this board says nothing about the answer.
- **A Gen 2 on 4.10.0 names `3326`** (`read`, from Kiln's order of work): the two Kiln runs above read that owner's
  `boot`, and Kiln reads no partition before the chip check passes. The reply itself wasn't logged, on 4.10.0 or 4.7.0.
- **The first NSPanel Pro (86) is listed as a PX30 board** ([recon](../../../docs/research/sonoff-nspanel-pro-86-bringup.md),
  `read`). Its front is the same size and shape, and its Loader's answer is `untested`.
- **Not ruled out** (`untested`): a Gen 2 batch or firmware whose U-Boot is a PX30 build. Don't add `PX30` to this
  frame's `chips` without that panel's model name, `ro.product.version` and partition table.

## Silicon verification of the EFR32MG24 radio & `CONTRACT=3` dead end

Direct visual inspection and live UART probes on `/dev/ttyS5` confirm an **EFR32MG24** (not EFR32MG21):

1. **Package silkscreen confirmation (`verified`, 2026-12-21):** Zoomed inspection of the opened PCB
   (`board-recovery.webp`) next to `ZB-VCC/ZB-RST/ZB-TMS/ZB-TCK/GND` shows a **48-pin QFN (`IM48`, 12 pins/side)**
   laser-marked **`MG24`** / **`A410...`** / date code `2530` (EFR32MG24 QFN48, +10 dBm Secure Vault Mid).
2. **Live EZSP queries over `/dev/ttyS5` (`verified`):**
   - `ASH RST` (`1a c0 38 bc 7e`) -> `RSTACK` (`1a c1 02 0b 0a 52 7e`) takes `~1485 ms` (exceeding NSPanel Pro 120
     `radio-tool` v1.1.0's `1200 ms` timeout; subsequent EZSP replies take `7–8 ms`).
   - `version(14)` -> `protocol=14, stackType=2, stackVersion=0x8020`
   - `getValue(VERSION_INFO)` -> `build=397, version=8.0.2.0, type=0xaa (GA)`
   - `getStandaloneBootloaderVersionPlatMicroPhy (0x91)` -> `bootloader=0x2502`, `nodePlat=4 (EFR32)`,
     `nodeMicro=24 (0x18, EFR32MG24)`, `nodePhy=15 (0x0f, RAIL MG24)`
3. **Hardware Gecko Bootloader strap (`verified`):** Holding `gpio62=0` while pulsing `gpio100` (`0` for 100 ms, then
   `1`) deterministically drops the MG24 into `Gecko Bootloader v2.05.02` at `115200 8N1` (`flow=none`), and option
   `2` (`run`) or pulsing `gpio100` with `gpio62=1` cleanly boots back to EmberZNet `8.0.2.0`.
4. **Dead end — NSPanel Pro 120 MG21 blobs cannot flash Gen 2 (`verified`, 2026-12-21):**
   - Uploading NSPanel Pro 120's MG21 `rcp.gbl` or `router.gbl` (or a repacked single-`ERASEPROG`, `ver=99` test GBL)
     via XMODEM-CRC over `/dev/ttyS5` succeeds through all blocks and prints `Serial upload complete`, yet `2. run` and
     hardware `gpio100` resets continue booting stock EmberZNet `8.0.2.0`. (Sending 128 zero bytes immediately aborts
     with `Serial upload aborted / file error 0x4F`, confirming the bootloader parses GBLs on the fly.)
   - **Root cause:** EFR32MG24 main flash starts at **`0x08000000`**, whereas EFR32MG21 main flash starts at
     `0x00000000`. All MG21 GBLs target `0x00004000`, which is out of range on MG24 (`flash_erasePage(0x00004000)`
     fails inside `void bootload_applicationCallback`), so the bootloader silently skips writing flash and leaves
     `0x08000000+` untouched.
   - **Missing stock MG24 rollback image:** A full scan of `/odm`, `/vendor`, `/system`, `/product`, and `/system_ext`
     found only `/odm/firmware/ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl` (SHA-256 `0ee98695...`), which is a leftover
     **MG21** (`0x00004000`) image from the 86/120 BSP and cannot restore an MG24.

## Bare-metal MG24 board dump & `CONTRACT=3` live verification (2026-12-21)

With no SWD probe attached, we built a 1.6 KiB bare-metal EFR32MG24 dumper GBL linked at `0x08006000` (using only
`USART0` on `PC1`/`PC2` inherited from the bootloader), uploaded it via hardware Gecko Bootloader entry (`gpio62=0` +
`gpio100` pulse), and dumped `DEVINFO` (`0x0FE08000`, excluding EUI64), `USERDATA` (`0x0FE00000`), Gecko Bootloader
`btl.bin` (`0x08000000..0x08005FFF`), and the stock NCP image tail (`0x08008000..0x08047FFF`):

1. **Exact silicon & board configuration (`verified`):**
   - `DEVINFO->PART = 0x011801a4` (`family=1`, `familynum=24`, **`devicenum=420`** -> **`EFR32MG24A420F1536IM48`**,
     +20 dBm PA, 1536 KiB flash, 256 KiB SRAM, QFN48).
   - `btl.bin` `mainStageTable` at `0x08002b4c`: Gecko Bootloader `v2.05.02`, **`startOfAppSpace = 0x08006000`**,
     **`endOfAppSpace = 0x08180000`**, unsigned/unencrypted, no rollback protection. Bootloader GPIO activation reads
     **`PC0`** active-low (wired to RK3566/PX30 `gpio62`).
   - `USART0` (`0x5005C000`): **`TX = PC1`**, **`RX = PC2`**, `115200 8N1`, `ROUTEEN = 0x14` (TX/RX only, no CTS/RTS).
   - `sl_device_init_hfxo()` calls `SystemHFXOClockSet(38400000)` -> **`38.4 MHz` HFXO** (fallback `CTUNE = 80`), NOT
     the SDK's MG24 default `39.0 MHz`.
   - `sl_device_init_dcdc()` initializes the Buck DC-DC regulator (`emuDcdcMode_Regulation`).
   - Stock NVM3 resides at `[0x08176000, 0x0817E000)` (32 KiB, leaving the top 8 KiB flash page free).
2. **Dead end — `EFR32MG24A410` (+10 dBm) vs `EFR32MG24A420` (+20 dBm) (`verified`):**
   - Initial builds targeted `EFR32MG24A410F1536IM48` based on an ambiguous reading of the laser-etched package
     marking. Flashing `router.gbl` booted UART cleanly at `115200` on `PC1`/`PC2` and immediately looped
     `[ASSERT:librail.a:83]` (`SL_RAIL_ASSERT_INVALID_SEQUENCER_IMAGE`).
   - Cross-checking `DEVINFO->PART` (`0x011801a4`, `devicenum = 420`) and the stock PA table (`maxPower = 200` =
     `+20.0 dBm`) confirmed the die is **`EFR32MG24A420F1536IM48`** (+20 dBm sequencer image). Switching all three
     manifests to `EFR32MG24A420F1536IM48` eliminated the assert immediately.
3. **All 3 reproducible GBLs & all 5 radio modes live-verified (`verified`):**
   - **`rcp.gbl`** (Simplicity SDK `2026.6.1`, `EUSART1` on `PC1`/`PC2`, `115200`, `flow=none`, `38.4 MHz` HFXO,
     `gen2_no_nvm.patch`): `radio-tool probe -> rcp`; `otbr-agent` + `ot-ctl` confirmed
     `SL-OPENTHREAD/3.1.1.1_GitHub-fb274efe6` and ran a live 2.4 GHz `ot-ctl scan energy 50` across channels 11–26
     (real RF RSSI `-30` to `-85 dBm`), proving accurate RF tuning; software `enter-rcp -> gecko` succeeded.
   - **`router.gbl`** (Simplicity SDK `2026.6.1`, `USART0` on `PC1`/`PC2`, `115200`, `flow=none`, `38.4 MHz` HFXO,
     Basic model `NSPanel Pro Gen 2 router`): `radio-tool probe -> router`, `state -> not joined`, software
     `enter-router -> gecko` succeeded.
   - **`ncp.gbl`** (Simplicity SDK `2024.6.2`, `USART0` on `PC1`/`PC2`, `115200`, `flow=none`, `38.4 MHz` HFXO,
     bit-for-bit reproducible): reports exact **EmberZNet `8.0.2.0 build 397` / EZSP v14** matching factory SONOFF;
     `radio-tool probe -> ncp`, `empty -> yes`, software `enter-ncp -> gecko -> run -> ncp` succeeded.
   - **Full `CONTRACT=3` agent cycle on live hardware:** `off` (`0s`) -> `zigbee_router` (`65s`, `ok zigbee_router: not
     joined`) -> `thread` (`32s`, `ok thread: REST :8081, waiting for Home Assistant to add this border router`) ->
     `thread_router` (`4s`, reuses `rcp.gbl` without reflashing, `ok thread_router: waiting for a Thread dataset`) ->
     `off` (`48s`, reflashes `8.0.2.0` `ncp.gbl`, clears `nonstock` marker, `ok off`) -> `zigbee_tcp` (`4s`, loopback
     `:6638`) -> `off` (`3s`, `ok off`).
   - **Kiln Undo radio rollback:** `unprovision()` now checks `persist.glassworks.radio_mode` and
     `sys.glassworks.radio.status` before dropping admin or re-enabling eWeLink, sets `radio_mode=off`, and waits for
     `ok off` (confirming `ncp.gbl` is restored) before handing the panel back to eWeLink.

## Stock services, watchdog, and ADB

- No Device Owner (`dumpsys device_policy` empty).
- Stock launcher is `com.eWeLinkControlPanel` (`/system/app/kz_app/kz_app.apk`, `system` uid), which executes
  `settings put global adb_enabled 0` shortly after boot.
- `/system/bin/watchdog.sh` (init service `watchdog_script`) polls `ps -A` every 1 s and runs
  `am start com.eWeLinkControlPanel` whenever eWeLink is not running. Glassworks stops `watchdog_script` in
  `glassworks.rc` when `ro.glassworks.frame.id=sonoff-nspanel-pro-gen2`.
- `/vendor/overlay/framework-res__auto_generated_rro_vendor.apk` only overrides `config_ntpServer` and
  `config_packagedKeyboardName` (not boot strings), so Android 11 `/product/overlay` RROs (`hotspot-name.apk` and
  `boot-strings.apk`) apply cleanly.
