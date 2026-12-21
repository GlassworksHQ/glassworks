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
| Zigbee / Thread | Silicon Labs **EFR32MG21** (`nodePlat=4`, `nodeMicro=24/0x18`, `nodePhy=15/0x0f`) on `/dev/ttyS5` (`0xff178000`) | verified |
| Radio firmware | Gecko Bootloader `v2.05.02` (`0x2502`), EmberZNet `8.0.2.0 build 397 GA` (EZSP v14); `/odm/firmware/ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl` (SHA-256 `0ee98695d91a824e36a68d29153fe592fffa081af9c7177a6f30a7bb8d00388e`, identical to NSPanel Pro 120) | verified |
| Radio GPIOs | `gpio100` (`GPIO3_A4`, active-low reset) and `gpio62` (`GPIO1_D6`, active-low bootloader), both exported `0666` by `/system/bin/rootcmd.sh` | verified |
| Relays | Two built-in mains relays: `/sys/class/st_relay/relay1` and `/sys/class/st_relay/relay2` (active-high `1`/`0`, `0644 root:root`), plus `/sys/class/st_relay/mode` (`0,0`); DTB node `/st-relay-timer` (`px30-timer-ch2`) | verified |
| Boot splash | RSCE `logo.bmp` & `logo_kernel.bmp` inside `boot` `second` stage: 480 × 480, 8-bit paletted BMP (`comp=0`) | verified |
| Boot animation | `/odm/media/bootanimation.zip` (`480 480 12`) | verified |

## Bootloader & partition layout

Entering RockUSB Loader (`2207:330d`): detach from the rear relay base, unclip the back cover to expose the internal
USB-C port, and hold the rear pinhole button while plugging in USB-C.

GPT (`rkdeveloptool ppt` + `rl 0x0 0x40`):

| Partition | Start LBA | Size | Notes |
| --- | --- | --- | --- |
| `security` | `0x00002000` | 4 MiB | untouched |
| `uboot` | `0x00004000` | 4 MiB | two identical 2 MiB unsigned (`signTag=0`) legacy `LOADER` copies (`Copy A == Copy B`, SHA-256 `33e32f4d...`) |
| `trust` | `0x00006000` | 4 MiB | untouched |
| `misc` | `0x00008000` | 4 MiB | backed up |
| `dtbo` | `0x0000a000` | 4 MiB | backed up |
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
try, allowing full read-back verified backup of `boot`, `recovery`, `misc`, and `dtbo` and verified restoration of
stock Copy A.

## Silicon verification of the EFR32MG21 radio

Despite online specs frequently listing an EFR32MG24 for Gen 2, direct probes on `/dev/ttyS5` confirm an
**EFR32MG21**:

1. **Gecko Bootloader hardware entry (`gpio62=0`, `gpio100=0->1`):** responds at `115200 8N1` with
   `Gecko Bootloader v2.05.02` (`1. upload gbl / 2. run / 3. ebl info / BL >`).
2. **Live EZSP queries over `/dev/ttyS5`:**
   - `version(14)` -> `protocol=14, stackType=2, stackVersion=0x8020`
   - `getValue(VERSION_INFO)` -> `build=397, version=8.0.2.0, type=0xaa (GA)`
   - `getStandaloneBootloaderVersionPlatMicroPhy (0x91)` -> `bootloader=0x2502`, `nodePlat=4 (EFR32)`,
     `nodeMicro=24 (0x18, EFR32MG21)`, `nodePhy=15 (0x0f)`
3. **Stock GBL `/odm/firmware/ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl`:** SHA-256 `0ee98695...` (byte-identical to
   NSPanel Pro 120), GBL3 `ERASEPROG` address `0x00004000`, `init_sp=0x20001000` (MG21 flash base `0x00000000`; MG24
   starts at `0x08000000`).
4. **Reset latency finding (`dead end` / follow-up):** `ASH RST` (`1a c0 38 bc 7e`) software reset takes ~1.3–1.5 s
   before `RSTACK` (`1a c1 02 0b 0a 52 7e`) arrives on `/dev/ttyS5`, which exceeds the `1200 ms` `next()` timeout in
   `blobs/nspanel-radio/v1.1.0/radio-tool`. `zigbee_tcp` coordinator mode (`glassworks_serial_bridge`) is unaffected
   because ZHA/Zigbee2MQTT wait >2 s; `CONTRACT=3` (Thread/router firmware switching via `radio-tool`) will follow once
   `radio-tool`'s timeout is bumped to 2500 ms.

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
