# Dahua `DHI-VTH5341G-W` hardware bring-up

- **Device:** Dahua `DHI-VTH5341G-W` (10" PoE + Wi-Fi indoor video intercom monitor)
- **Tested firmware:** `OPM8.190505.001/V4.400.0000003.0.R.20210721:userdebug/test-keys` (Android 8.1.0, API 27, Linux `4.4.138 aarch64`)
- **Date:** 2026-12-26
- **Confidence:** `verified` (all findings below were probed and confirmed on real hardware unless explicitly marked `read` or `untested`)

---

## 1. Hardware identification (`verified`)

| Subsystem | Observed value |
|---|---|
| SoC | Rockchip PX30 (`ro.board.platform=rk3326`, `ro.hardware=rk30board`, 4× Cortex-A35, Mali-G31) |
| RAM | 2 GB (`1963 MiB` usable + `979 MiB` zram) |
| Storage | 8 GB eMMC 5.1 (Toshiba `THGBMJG6C1LBAIL`, `15,269,888` sectors / `7456 MiB`) |
| Identity props | `ro.lamy.hwid=DHI-VTH5341G-W`, `ro.lamy.product.subtype=DHI-VTH5341G-W`, `ro.product.model=px30_evb`, `ro.product.device=px30_evb`, `ro.product.dahua.model=Snj` |
| DTB | `px30-snj2.dtb` (`Rockchip PX30 AD R35 MB board v2`, `rockchip,px30-ad-r35-mb`) |
| Display | 10-inch `1024 × 600` (`160 dpi`) RGB24 (`simple-panel`), PWM backlight (`/sys/class/backlight/backlight`, `0..255`) |
| Touch | FocalTech `fts_ts` (`i2c1@0x38`, `/dev/input/event1`, 5-point `1024 × 600`) |
| PMIC + Audio | Rockchip `RK809` (`i2c0@0x20`, `rockchip,rk809-codec`, `Playback Path`, `Capture MIC Path: Main Mic`) |
| Ethernet + PoE | PX30 GMAC RMII 100 Mbps (`eth0`) + 802.3af PoE; managed natively by AOSP `EthernetService` |
| Wi-Fi / BT | Realtek `RTL8189ES` SDIO 2.4 GHz Wi-Fi (`wlan0`); Bluetooth disabled in DTB |
| Internal ports | Micro-USB OTG (`J2`), microSD (`J3`), 4-pin UART (`J1`, `1=3.3V, 2=RX, 3=TX, 4=GND`, `1500000` baud), unpopulated tact switch (`K3`), MaskROM pads (`TP1`/`TP2`) |

---

## 2. Security posture & ADB gate (`verified`)

- `sys.secureboot=false`, `ro.boot.selinux=permissive`, `ro.build.type=userdebug`, `ro.debuggable=1`, `ro.adb.secure=0`.
- Stock `uboot.img` (4 MiB, 4× identical 1 MiB `LOADER  ` copies, `U-Boot 2017.09-00014-g7ee395c`) is **unsigned** (`signTag = 0`).
- Stock `boot.img` (`19.64 MiB` inside 32 MiB `boot` partition, Android header v0, `page_size = 2048`, `second` = `RSCE` with 6 DTBs + 3 `1024 × 600 × 8` BMPs) is **unsigned** (`AVBf: -1`, `AVB0: -1`).
- dm-verity protects only `/system` (`dm-0`) and `/vendor` (`dm-1`), which Glassworks never writes.
- **Why stock `adbd` returns `FAIL closed`:** `/system/bin/adbd` gates shell/sync behind `lamy.debug.adbshell.enable` / Dahua's `lamy.debug.adbpwd` challenge. Inside stock `boot.img`'s `init.lamy.rc`, Dahua literally left:
  ```rc
  #setprop lamy.debug.adbshell.enable 1
  #setprop lamy.root.always.enable 1
  ```
  Setting `lamy.debug.adbshell.enable 1` and `lamy.root.always.enable 1` from Magisk `overlay.d/glassworks.rc` unlocks stock `adbd` cleanly with zero `/system` edits (which `glassworks_agent` then locks down with `ro.adb.secure=1` + Kiln's authorized key).

---

## 3. Recovery entry & dead ends (`verified`)

### Dead ends documented
1. **Unpopulated switch `K3` (`SARADC CH2`):** Live polling confirmed `K3` pulls `in_voltage2_raw` from `1023` → `0`, and U-Boot contains `download key pressed` strings, **but** the stock DTB sets `adc-keys { status = "disabled"; }` (only `rockchip-key` `default-key` at `adc_value=0x66` is enabled). Cold booting with `K3` shorted boots straight into Android.
2. **UART `J1` at 115200:** `J1` runs at `1,500,000` baud (`baudrate=1500000`, `bootdelay=0` in `uboot.img`); classic CP2102 USB-TTL adapters cap at 921600 baud and read garbled bytes.
3. **`px30_usbplug_wo_ftl_v1.42.bin`:** Boots into RAM (`Test Device OK`, `Chip Info: PX30`), but fails `ChangeStorage(1)` (`Storage 1 is not available`) because Rockchip's `wo_ftl` build compiles out `hw_SDController.c` (eMMC driver) entirely.
4. **Warm MaskROM reset (`ResetDevice(3)`):** `px30_usbplug_v1.42.bin` supports `rd 3` (`0xef08a53c` → `PMUGRF_OS_REG0` + `CRU_GLB_SRST_SND`), returning cleanly to BootROM MaskROM, **but** sending `px30_ddr_333MHz_v2.12.bin` a second time after a warm reset hangs DDR init because DRAM was already initialized. Always load `ddr` + `usbplug` on a cold boot.

### Working recovery path (`verified`)
1. **First install (MaskROM → Stock U-Boot Loader, zero flash writes):**
   - Bridge **`TP1` ↔ `TP2`** near the eMMC chip while plugging in PoE Ethernet, hold ~2 s, then **remove the bridge** (leaving it shorted blocks eMMC init).
   - Host sees `2207:330d` (`bcdUSB = 0x0200`, PX30 MaskROM).
   - Send unmodified `px30_ddr_333MHz_v2.12.bin` (`0x0471`, 2048-aligned + Rockchip `P_RC4` + CRC-CCITT) and unmodified `px30_usbplug_v1.42.bin` (`0x0472`, 2048-aligned + `P_RC4` + CRC-CCITT) into RAM.
   - Send **`ResetDevice(6)`** (`0xFF`, subcode `6`). Unmodified `px30_usbplug_v1.42.bin` writes `0x5242c301` (`BOOT_LOADER`) to `PMUGRF_OS_REG0` (`0xff010200`) and soft-resets straight into **stock U-Boot RockUSB `Loader`** (`2207:330d`, `bcdUSB = 0x0201`).
   - **Key finding:** Stock `px30_usbplug_v1.42.bin` has a 32 MiB (`LBA 0x10000`) `0xCC` read wall, **but stock `uboot.img` RockUSB `Loader` has NO 32 MiB read wall!** It reads `boot.img` at `LBA 0x22000` (68 MiB) cleanly as `ANDROID!` with zero `uboot` patches.
   - **After the RAM stage the host needs a new USB connection ([#5751](https://github.com/GlassworksHQ/glassworks/issues/5751), a panel with 2020 firmware):**
     - `verified` by its owner: with the panel left on after Kiln's connection had failed, a new connection to `2207:330d` (still `bcdUSB = 0x0200`) answered `TestUnitReady` and `ReadChipInfo` (`PX30`), and `ResetDevice(6)` brought up the stock Loader (`0x0201`).
     - Assumed, without a USB trace: usbplug starts USB of its own, so the panel leaves the bus and comes back as a new device. That fits the error, `transferOut`: "The device was disconnected". When exactly it leaves isn't known.
     - Assumed: a RAM loader that already runs refuses `0x0471` with a stall. Kiln sends it nothing more then and asks for a start from power off, as DRAM must not be initialized twice (dead end 4).
     - `verified` by its owner (2020 firmware, Edge on macOS, [#5752](https://github.com/GlassworksHQ/glassworks/pull/5752)): Kiln's way through it. The person picks the panel twice. The list shows it first as `USB-MSC` (the RAM loader, back after about 0.8 s), then as `USB download gadget` (the stock Loader, after about 1.1 s).
2. **Updates & Undo (software-only, zero tweezers):**
   - `svc power reboot loader` (via `syscon-reboot-mode` `mode-loader = 0x5242c301`) enters stock U-Boot RockUSB `Loader` cleanly.

---

## 4. Partition table (`verified`, 18 GPT entries, 512 B sectors)

| # | Name | Start LBA | Sectors | Size |
|---|---|---|---|---|
| 1 | `uboot` | `0x00004000` | `8192` | 4 MiB |
| 2 | `trust` | `0x00006000` | `8192` | 4 MiB |
| 3 | `misc` | `0x00008000` | `8192` | 4 MiB |
| 4 | `resource` | `0x0000a000` | `32768` | 16 MiB |
| 5 | `kernel` | `0x00012000` | `65536` | 32 MiB |
| 6 | `boot` | `0x00022000` | `65536` | 32 MiB |
| 7 | `recovery` | `0x00032000` | `131072` | 64 MiB |
| 8 | `backup` | `0x00052000` | `229376` | 112 MiB |
| 9 | `security` | `0x0008a000` | `8192` | 4 MiB |
| 10 | `cache` | `0x0008c000` | `131072` | 64 MiB |
| 11 | `system` | `0x000ac000` | `2375680` | 1160 MiB |
| 12 | `metadata` | `0x002f0000` | `32768` | 16 MiB |
| 13 | `vendor` | `0x002f8000` | `327680` | 160 MiB |
| 14 | `oem` | `0x00348000` | `65536` | 32 MiB |
| 15 | `logo` | `0x00358000` | `16384` | 8 MiB |
| 16 | `dhstorage` | `0x0035c000` | `16384` | 8 MiB |
| 17 | `frp` | `0x00360000` | `1024` | 0.5 MiB |
| 18 | `userdata` | `0x00360400` | `11729887` | ~5727 MiB |

### Second table: firmware `V4.400.0000000.6.R.20200616` (`read`, from its owner's GPT in [#5751](https://github.com/GlassworksHQ/glassworks/issues/5751))

`uboot` to `security` are the same. From `cache` on the sizes differ: `cache` 786432 sectors, `system` `0x14c000` 3145728, `metadata` `0x44c000`, `vendor` `0x454000` 786432, `oem` `0x514000` 262144, `logo` `0x554000`, `dhstorage` `0x558000`, `frp` `0x55c000`, `userdata` `0x55c400` 9649119. Kiln refuses it. Its owner installed with a Kiln they changed themselves: the panel then restarted about every 30 s on the Glassworks logo and never showed up on USB, and the stock boot image brought it back. Their `boot` also had 1,024 bytes after its last block (`0x12db000`). The owner read Dahua's 2026 update package: it writes `system`, `vendor`, `oem`, `boot` and `trust`, and holds no partition table.

**The table up to `vendor` is also the SONOFF NSPanel Pro 120's** (`frames/sonoff-nspanel-pro-120/installer/src/stock.ts`), which has the same USB ID and a chip id (`3326`) this frame accepts. Only `oem` and what follows it tell the two apart, so a check that merely allows a larger `cache` would take a SONOFF for a Dahua.

---

## 5. Wired I/O & Magisk debloat (`verified`)

### Wired GPIOs & Tamper
Stock `init.lamy.rc` loads `/vendor/lib/modules/lamydriver.ko` (unstripped), which claims 10 GPIOs from `px30-snj2.dtb`'s `dhgpio` `gpio-status-export` table and exposes `/dev/dhgpioext` (`_IOW('O', 1)` set / `_IOW('O', 2)` get), `/dev/dhadc` (`_IOW('M', 1..4)` — ADS7830 `ch 0..7` returns `ENXIO` unpopulated, `ch 8` reads `SARADC CH1` tamper), and `/sys/devices/platform/alarm/tamper_value`.

Unloading `lamydriver.ko` (`rmmod lamydriver`, `rc=0`) releases all 10 pins cleanly to standard Linux `/sys/class/gpio`:
- **8 alarm inputs** (`dir=in`, active-low dry contacts, read `1` open): `gpio99` (`GPIO3_A3`), `gpio101` (`GPIO3_A5`), `gpio103` (`GPIO3_A7`), `gpio104` (`GPIO3_B0`), `gpio105` (`GPIO3_B1`), `gpio108` (`GPIO3_B4`), `gpio110` (`GPIO3_B6`), `gpio111` (`GPIO3_B7`).
- **2 digital outputs** (`dir=out`, initial `0`, verified `0 → 1 → 0` read-back): `gpio13` (`GPIO0_B5`) and `gpio17` (`GPIO0_C1`). Note: exact silkscreen correspondence between `gpio13` and `gpio17` for `ALARM_OUT` vs aux output was not electrically probed (`untested` — both outputs are exposed as `relay_1` and `relay_2`).
- **Tamper switch:** `/sys/bus/iio/devices/iio:device0/in_voltage1_raw` (`1023` open, `< 512` pressed).
- **Suspend panics once `lamydriver` is unloaded (`verified`, 2026-12-30, #5415):** the module's exit leaves its PM notifier registered, so the next suspend calls freed code and the kernel panics (`/sys/fs/pstore/console-ramoops-0`: `PM: suspend entry`, `Unable to handle kernel paging request`, `[last unloaded: lamydriver]`, `__pm_notifier_call_chain` from `pm_suspend`), then reboots after 5 s. Hit by installing an app update with the screen off: stopping the app drops its wake lock. `glassworks_frame.sh` therefore writes `glassworks_frame` to `/sys/power/wake_lock` before `rmmod`. With it held, the screen off and the app force-stopped 6 times, it was the only wake lock left in 47 of 48 samples (`mHalAutoSuspendModeEnabled=true`), with 0 `PM: suspend entry` lines and no reboot.

### Reversible Dahua debloat
Stock firmware launches 8 native daemons (`lamysonia`, `lamy_base`, `dvrchannel`, `dumplog`, `lamykeystore`, `lamypropserver`, `lrcserver`, `lamykillprocess`) and 22 Android packages (14 marked `android:persistent="true"`, which ignore `pm disable-user` across reboots), consuming ~1.1 GB RAM.
- Stopping the 8 native daemons via `overlay.d/glassworks.rc` and masking all 22 APK directories (`DHPalBridge`, `LamyDvrServer`, `LamyExNetwork`, `LamyProxyServer` in `/system/app`; `Alarm`, `AndroidMonitor`, `DHFactoryTest`, `DHRpcServer`, `HomeLauncher`, `Infomation`, `LamyAlarmServer`, `LamyAudioServer`, `LamyConfigManager`, `LamyCoreServer`, `LamyEncoderProxy`, `LamyEthernet`, `LamyLogServer`, `LamyTalkServer`, `LamyUserManagerService`, `ProjectSettings`, `VTHProvisionN`, `VideoIntercom` in `/system/priv-app`, keeping `CustomerSettings` = AOSP Settings) via a Magisk `.replace` module (`/data/adb/modules/glassworks_dahua_debloat`) leaves **0** Dahua/Lamy/VTH processes running while keeping `eth0`, audio, backlight, touch, and `/system` dm-verity 100% intact.

---

## 6. End-to-end Glassworks verification (`verified`, 2026-12-27)

- **Android 8.1 non-SAR `/sbin` tmpfs pitfall:** On the first full boot with `overlay.d/glassworks.rc`, Magisk v31.1 mounted a fresh tmpfs over `/sbin` after `post-fs-data`, hiding `overlay.d/sbin/*` from post-boot services (`glassworks_agent` restarted every 5 s). Copying all scripts and `glassworks_verify` into `/dev/glassworks_boot` during `on post-fs-data` (matching `sonoff-nspanel-pro-120`) resolved it cleanly.
- **Full boot image (`vthRecipe().patchBoot` with `branding: true`):** Patched stock `boot.img` (`headerVersion: 0`, `preinitDevice: 'cache'`, Magisk v31.1, `1024×600` RSCE splash, `1024×600` boot animation, `glassworks_agent`), flashed over software `adb reboot loader`, verified 65,536-sector SHA-256 read-back, and booted cleanly:
  - `ro.glassworks.frame.id=dahua-vth5341g`, `ro.glassworks.frame.version=0.1.0`, `sys.glassworks.agent.version=1`, `sys.glassworks.update.version=1`, `ro.adb.secure=1`, `init.svc.glassworks_agent=running`, TCP ADB 5555 closed.
  - `lamydriver` unloaded (`lsmod`), all 10 GPIOs exported under `/sys/class/gpio` (`0600` owned by the Glassworks app UID on `gpio13`/`gpio17`, `0444` on `gpio99`–`gpio111`), tamper readable at `in_voltage1_raw=1022`.
  - `dev.glassworks.dahua_vth5341g` installed (`arm64-v8a` release, `ProfileInstaller` + `cmd package compile -m speed-profile -f`), granted Device Owner and HOME launcher (`dev.glassworks.dahuavth.Launcher`), detected `DahuaVthFrame`, started `DahuaVthIoPane` (`Pane relay on`), and accepted Home Assistant `aioesphomeapi` discovery on port 6053.
  - **Android 8.1 static RRO overlays (`verified`):** `boot-strings.apk` (`"Glassworks is starting…"` / `"Glassworks is updating…"`) and `hotspot-name.apk` (`"Glassworks"`) staged flat (`OV_FLAT=1`) into `/data/adb/modules/glassworks_dahua_overlays/system/vendor/overlay/` on boot 1, mounted under `/vendor/overlay` on boot 2, and active in both `cmd overlay list` (`[x] dev.glassworks.overlay.dahua_vth5341g.bootstrings`, `[x] dev.glassworks.overlay.dahua_vth5341g.hotspotname`) and `/data/resource-cache/overlays.list`.
  - **Clean Magisk shutdown (`verified`):** `on shutdown` hook (`glassworks_frame.sh shutdown`) stops `magiskd` and lazy-unmounts userdata-backed bind mounts under `/system`, `/vendor`, and `/oem`; clean reboot verified with `fsck.f2fs` reporting `0` errors on `/data`.
  - **Display pipeline & performance probes (`verified`):**
    - True 8 bpc / 24-bit RGB888 panel (`bus-format = 0x100a`, `rockchip,data-width = 24`, VOP `AB24`/`XB24`, SurfaceFlinger `RGBA_8888`, ~62.8 Hz vsync).
    - **Dead ends (kept at stock):** Locking CPU (`1512 MHz`), DDR (`666 MHz`), and Mali-G31 GPU (`480 MHz`, `always_on`) continuously to `performance` improved cool bursts (`55–66 °C`), but sustained scrolling pushed `soc-thermal` straight to its `70.0 °C` `power_allocator` passive trip point (`trip_point_0: 70000`), triggering thermal throttling that erased the gain (`71.4%` janky, `p50=20 ms`). Enabling HWUI scissor optimization (`ro.hwui.disable_scissor_opt=false`) regressed Mali-G31 setup animations (`p50 38 → 53 ms`, `p90 53 → 93 ms`). Both stay at stock defaults.
- **Network ADB & Android 8.1 key approval (2026-12-27, verified):**
  - Stock `/system/bin/adbd` supports `service.adb.tcp.port` and `ro.adb.secure=1` alongside `lamy.debug.adbshell.enable=1`.
  - Setting `net-on 1800` through `glassworks_agent` opens `:::5556` (`sys.glassworks.adb.network=on 5556 until ...`) while keeping `ro.adb.secure=1`. Authorized RSA keys authenticate over Ethernet (`uid=0`), and unknown RSA keys are rejected (`unauthorized`) and logged to `logcat -b system` under tag `UsbDebuggingManager` (`Received public key: ...`).
  - Verified in `/system/framework/arm64/boot-framework.oat` (`IUsbManager$Stub$Proxy.allowUsbDebugging`): Binder service `usb` transaction `17` (`const/16 v3, #+17`), matching Android 8.1 AOSP (`ADB_LOG_TAG=UsbDebuggingManager`, `ADB_SVC=usb`, `ADB_ALLOW_TX=17`, `ADB_HAS_TIMEOUT=0`). Port `5555` stays closed by `glassworks.rc`.

### Performance, Clocks, Thermals & ART Heap (2026-12-27, verified)
- **Stock residency bottlenecks (`verified`):**
  - **DMC (`/sys/class/devfreq/dmc`):** `dmc_ondemand` supports `194 / 328 / 450 / 528 / 666 MHz`, but stayed pinned at `528 MHz` for 100% of uptime (`0` transitions across >4 hours).
  - **GPU (`/sys/class/devfreq/ff400000.gpu`):** Mali-G31 (`200 / 300 / 400 / 480 MHz`) with `simple_ondemand` and `polling_interval=100` ms spent `98.6%` of uptime at `200 MHz`.
  - **CPU (`/sys/devices/system/cpu/cpu0/cpufreq`):** 4× Cortex-A35 (`408–1512 MHz`), stock `interactive` (`go_hispeed_load=99`, `target_loads=90`, `timer_rate=20000`, `above_hispeed_delay=20000`, `min_sample_time=40000`, `boostpulse_duration=40000`, `io_is_busy=0`).
  - **ART heap:** Stock `dalvik.vm.heapstartsize=16m`, `heapminfree=512k`, `heapmaxfree=8m`, `heaptargetutilization=0.75`, `heapgrowthlimit=192m`.
  - **Wi-Fi (`8189es`):** Stock `rtw_power_mgnt=2`, `rtw_ips_mode=1`, `rtw_smart_ps=2` (all runtime-writable under `/sys/module/8189es/parameters/`).
- **Thermal envelope (`verified`):** `soc-thermal` / `gpu-thermal` use `power_allocator` with passive throttle trips at `70 °C` and `85 °C` (critical `115 °C`).
- **Tuned profile shipped in `glassworks_frame.sh` + Magisk `system.prop` (`verified` on `arm64-v8a` `speed-profile`):**
  - DMC `performance` (`666 MHz`, +26% DRAM bandwidth), GPU `simple_ondemand` `300–480 MHz` + `polling_interval=20` ms + `power_policy=coarse_demand`, CPU `interactive` `600–1512 MHz` (`65 / 65 / 10ms / 0 / 80ms / 500ms boostpulse / io_is_busy=1`), Wi-Fi power-save `0/0/0`, and ART heap `32m / 8m / 32m / 0.5 / 256m` (removed automatically with `glassworks_dahua_debloat` on Undo).
  - Measured gains vs. stock on the same `arm64-v8a` release APK: cold start `3,082–3,256 ms → 2,500–2,779 ms` (cold-start GCs halved from `3–5` to `1–2`), live dashboard scroll p50/p90/p99 `55.6 / 72.2 / 96.7 ms → 44.5 / 64.1 / 87.7 ms`, setup moves `52.1 → 57.3 fps` (`tile` `62.6 fps`, UI p50 `14.6 → 5.5 ms`).
  - Steady-state idle thermals after 60 s soak: `51.2–52.1 °C` SoC / `50.8 °C` GPU vs. `53.8 °C` stock (~18 °C below the first passive trip point). Pinned `max_clocks` (`1512 / 480 always_on / 666`) was skipped because it scored slightly slower on dashboard scroll (`45.4` vs `44.5 ms`) while running ~2 °C warmer at idle.

### Full software Undo verification (2026-12-27, verified)
- Verified end-to-end against live hardware from `vth-boot-patched-v4.img` (`glassworks_dahua_debloat` + `glassworks_dahua_overlays` + `dev.glassworks.dahua_vth5341g` Device Owner):
  1. Verified stock `boot.img` backup (`33,554,432` bytes, SHA-256 `c4851be736e00072bd875da68e52c011b6a1b2fdfdac55d9f8b1b5c281a3d1f5`).
  2. Ran `unprovision(panel, ..., { rebootToLoader: true })`: dropped Device Owner, uninstalled `dev.glassworks.dahua_vth5341g` (`app: "removed"`), removed `/data/adb/modules/glassworks_dahua_debloat` (including its `system.prop`) and `/data/adb/modules/glassworks_dahua_overlays`, and queued `svc power reboot loader` (`inRecovery: true`).
  3. Panel entered stock U-Boot RockUSB `Loader` (`2207:330d`) with zero tweezers/cover removal.
  4. Flashed stock `boot.img` to `0x22000` (`rkdeveloptool wl 0x22000`), read back all `65,536` sectors (`0x10000`) and verified exact SHA-256 match (`c4851be7...`), then reset (`rkdeveloptool rd`).
  5. Stock Dahua Android booted cleanly within 35 s (`product:px30_evb`, stock `adbd` gate restored returning `error: closed`).
