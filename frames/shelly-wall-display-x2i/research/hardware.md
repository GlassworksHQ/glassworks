---
topic: hardware
evidence: verified
---

# Shelly Wall Display X2i: Day-1 bring-up research and bench log

**Status (2026-12-27): stable.** Full Day-1 read-only ADB & RockUSB Loader recon,
byte-exact stock backup (`uboot` ×2, `vbmeta`, `boot` ×2, `recovery`, `misc`, `dtbo`, `baseparameter`), and
bit-for-bit stock U-Boot restore completed on a real Shelly Wall Display X2i (`SAWD-5A1XX10EU0`, codename
**Jenna**, `vJenna.7e9d5e6`, stock Stargate `2.7.4-b7b6bc07`).

Key hardware findings:
- **No external Loader button on the chassis:** pinhole `G` on the bottom edge is wired directly to hardware
  `nRESET` (dead end for RockUSB Loader), and the front glass is glued with no exterior screws.
- **Non-invasive RockUSB Loader (`2207:330d`) entry paths (both verified on real hardware):**
  1. **USB ADB (`adb reboot loader` / `reboot:loader`, verified on shipping `2.7.4`):** works out of the box on
     shipping `2.7.4` (`ro.adb.secure=0`, `adb_enabled=1`); `2.8.4`–`2.8.5` with USB debugging enabled are
     reported/untested on X2i. Note: `adb reboot bootloader` enters **locked U-Boot Fastboot** (`18d1:d00d`,
     `unlocked:no`), *not* RockUSB Loader — Kiln's Undo uses `Panel.rebootToLoader()` (`reboot:loader`) explicitly.
  2. **Cold hardware `DOWN` pin on the 12-pin rear connector (`J1`, `SARADC CH1`, verified 2026-12-27):**
     disassembling stock `uboot.img` (`rockchip_dnl_key_pressed` @ `0x20308c`) revealed a custom X2i check on
     `saradc` channel 1 that prints `"st download key pressed\n"` when `DOWN` sits between **1420 mV and
     1520 mV** (raw ADC `808`–`864`). With USB-C VBUS present (`rockchip_u2phy_vbus_detect > 0`), U-Boot executes
     `download` → `rockusb 0 mmc 0` (the exact same RockUSB Loader `2207:330d`, completely independent of Android,
     ADB, `Jenna-Security`, and Shelly `2.8.6+`). Two-resistor live ADC calibration measured an internal ~53 kΩ
     pull-up on `DOWN`, predicting ~220–270 kΩ to `GND` (`240 kΩ` nominal). On 2026-12-27, cold-booting with a
     standard **220 kΩ** resistor bridged between `DOWN` and `GND` (predicted ~1451 mV / ADC ~824) entered
     RockUSB Loader (`2207:330d`) immediately and completed a full end-to-end production Kiln WebUSB install.
- **Unsigned legacy `LOADER  ` U-Boot + 32 MiB read wall:** identical dual-copy 2 MiB format and GPT partition
  map to the Shelly Wall Display X1i (`Cally`). `@glassworks/rockusb`'s `patchLoaderReadLimit(copyA, { autoLoader: true })`
  lifted the 32 MiB `0xCC` wall on Copy A and auto-re-entered RockUSB Loader on `rkdeveloptool rd` in 1 s with
  zero code changes.
- **2 GB RAM + 1 GB active `zram0` swap** (twice X1i's 1 GB RAM), **6.95" 1440×720** display with real
  `gs_msa311` accelerometer (auto-rotate supported), active-high dual relays (`/sys/class/strelay/relay1`,
  `relay2`), inverted STK3A5x proximity sensor, and four 720×720 orientation logos (`logo.bmp`, `logo90.bmp`,
  `logo180.bmp`, `logo270.bmp`) in `boot.img`'s `RSCE` container.

Device: Shelly Wall Display X2i (`SAWD-5A1XX10EU0`, codename **Jenna**, RK3326-S).

## Question

Can the Shelly Wall Display X2i become a `full` Glassworks frame — cleanly backed up, rooted via an unsigned
boot path with zero exploits, and reversible back to stock — and how do you enter RockUSB Loader without
opening the glued glass?

## Bench log (2026-12-25)

All raw dumps stay off-repo in local scratch. Serial numbers, MAC addresses, hostnames, and vendor cloud tokens
are redacted throughout.

### 1. External housing & pinhole `G` probe (2026-12-25, verified dead end for Loader)

- Shelly's official user guide lists `E` = USB Type-C with OTG support (requires a **USB-A to USB-C** data
  cable; USB-C to USB-C cables fail to enumerate) and `G` = Reset pinhole on the bottom edge.
- Holding pinhole `G` while plugging in USB-A→USB-C kept the board completely dark until release, at which
  point Android cold-booted normally (never enumerated `2207:330d`).
- Pressing `G` while listening over ADB (`getevent -lt /dev/input/event0 /dev/input/event6 /dev/input/event7`
  plus 200 ms polling on `SARADC ch0–ch3`) produced **zero** key or ADC events and dropped ADB immediately
  (`exit 255`), hard-rebooting the board.
- Probing every visible hole in the rear power-base recess and side edges over a 46 s capture likewise produced
  zero `event0`/`event6`/`event7` or `SARADC` changes. The display housing has no external screws; the front
  glass appears glued.
- **Conclusion (`verified`):** External pinhole `G` is hardware `nRESET`. No external physical `VOL+` button
  exists on the X2i chassis.

### 2. Live read-only ADB inventory on shipping stock `2.7.4` (2026-12-25, verified)

Connected via USB-A to USB-C (`2207:0006`, `Shelly` / `Jenna`). Stock Android enumerated `adb` immediately
with no authorization prompt (`ro.adb.secure=0`, `settings get global adb_enabled` = `1`).

| Property / Interface | Verified Value |
|---|---|
| `ro.product.model` / `device` / `name` | `Jenna` (`ro.product.brand = Shelly`) |
| `ro.hardware` | `rk30board` |
| `ro.build.fingerprint` | `Shelly/Jenna/Jenna:11/RD2A.211001.002/vJenna.7e9d5e6:user/release-keys` |
| `ro.product.version` | `shelly_x2_1.0.0` |
| Android / Kernel / ABI | Android 11 (API 30), `4.19.232 aarch64`, `arm64-v8a` |
| Security posture | `getenforce = Permissive`, `ro.adb.secure = 0`, `ro.boot.verifiedbootstate = orange`, `ro.boot.flash.locked = 0`, TCP ADB `service.adb.tcp.port = 5555` open on `0.0.0.0:5555` |
| Stock launcher | `cloud.shelly.stargate` `2.7.4-b7b6bc07` (active Android Device Owner; `/system/etc/init/stargate.rc` copies `/system/etc/stargate/{device_owner_2.xml,device_admins.xml}` on every `post-fs-data`) |
| RAM & swap | `MemTotal = 2,021,436 kB` (~2 GB), `MemAvailable = 1,220,176 kB`, `/dev/block/zram0` = `1,010,712 kB` already active |
| Storage | Samsung 8 GB eMMC (`7456 MiB`, `15,269,888` sectors); `/data` = `3.0 GB` (`2.7 GB` free), ext4 FBE (`fileencryption=software`) |
| Display & rotation | `Physical size: 1440x720`, `Physical density: 240`, `ro.surface_flinger.primary_display_orientation = ORIENTATION_90`, `ro.input.hwrotation = 90` |
| Touch & sensors | `goodix-ts` (`1-0014`, native 720×1440 rotated 90°), `gsensor` (`gs_msa311`, `1-0062`, real accelerometer), `lightsensor-level` + `proximity` (`stk3a5x`, `2-0046`), `es7202` PDM mic ADC (`2-0032`), `rk809-codec` audio. `aht20@38` temp/humidity is `disabled` in DTS (not populated) |
| Relays & inputs | `/sys/class/strelay/relay1` & `relay2` (`0666 system:system`, both `0`, **active-high** `1`=ON/`0`=OFF per `Stargate.apk` `Constants.java`), `/dev/input/event7` `"relay detect"` (`KEY_F11`, `KEY_F12`) |
| Backlight & UART | `/sys/class/backlight/backlight/brightness` (`0644 system:system`, `70`/`255` — use `Settings.System.SCREEN_BRIGHTNESS`), `/dev/ttyS5` (`0666 root:root`) |
| Thermal zones | `soc-thermal`, `gpu-thermal`, `test_battery` |
| Wi-Fi / BT | `sys.wifi.chip = AIC8800` (Wi-Fi 6 dual-band + BLE 5.0; no Zigbee/Thread radio) |

### 3. RockUSB Loader recon, Copy-A unlock, backup, and stock restore (2026-12-25, verified)

- `adb reboot loader` entered Rockchip RockUSB Loader (`2207:330d`, `rci` = `36 32 33 33` = `RK3326`).
- GPT partition layout (`gpt-0-34.bin`, parsed by `@glassworks/rockusb` `parseGpt`) is identical to X1i:

  | Partition | Start LBA | Sectors | Size |
  |---|---|---|---|
  | `security` | `0x002000` (`8192`) | `8192` | 4 MiB |
  | `uboot` | `0x004000` (`16384`) | `8192` | 4 MiB |
  | `trust` | `0x006000` (`24576`) | `8192` | 4 MiB |
  | `misc` | `0x008000` (`32768`) | `8192` | 4 MiB |
  | `dtbo` | `0x00a000` (`40960`) | `8192` | 4 MiB |
  | `vbmeta` | `0x00c000` (`49152`) | `2048` | 1 MiB |
  | `boot` | `0x00c800` (`51200`) | `81920` | 40 MiB |
  | `recovery` | `0x020800` (`133120`) | `196608` | 96 MiB |
  | `backup` | `0x050800` (`329728`) | `786432` | 384 MiB |
  | `cache` | `0x110800` (`1116160`) | `786432` | 384 MiB |
  | `metadata` | `0x1d0800` (`1902592`) | `32768` | 16 MiB |
  | `stback` | `0x1d8800` (`1935360`) | `262144` | 128 MiB |
  | `baseparameter` | `0x218800` (`2197504`) | `2048` | 1 MiB |
  | `super` | `0x219000` (`2199552`) | `6373376` | 3112 MiB |
  | `userdata` | `0x82d000` (`8572928`) | `6696896` | 3270 MiB |

- Probe at `LBA 65536` (32 MiB): returned all `0xCC` filler (`status=0`) — same 32 MiB read wall as XL and X1i.
- `vbmeta.img`: `AVB 1.0`, `algorithm 0`, `flags 0x2` (`verification disabled`).
- `uboot.img` (read twice, identical SHA-256 `1906d1f1426d9308a8b30e10462474febf3910ea728b49d03c36e032a07eca49`):
  unsigned legacy `LOADER  ` format (`signTag = 0`, `loadAddr = 0x200000`, `size = 1,037,272` B), two
  byte-identical 2 MiB copies (Copy A == Copy B), stock seal hash
  `1e7accedf3d4299ee90f92089af2347da8ac55fb8b79114955e7c4a49a10c907`.
- `@glassworks/rockusb`'s `patchLoaderReadLimit(copyA, { autoLoader: true })` matched the unique 32 MiB read
  guard at `0x107b0` (`b.ls #40` → `b #40`) and `BOOT_LOADER` (`0x5242c301`) compare at `0x2ff8` (`b.ne` → `nop`)
  with zero code changes.
- Flashed Copy A only (`rkdeveloptool wl 16384`), read back all 4 MiB verifying Copy A == patched and Copy B ==
  untouched stock. `rkdeveloptool rd` auto-re-entered unlocked RockUSB Loader in 1 s; `LBA 65536` returned live
  ARM64 kernel code.
- Backed up `boot.img` twice (identical SHA-256 `e519a0e32b6beb562025f8da9e7dc2a7b40a50beba56b6f29203e1ee1c88412c`),
  `recovery.img`, `misc.img`, `dtbo.img`, and `baseparameter.img`.
- Restored stock Copy A (`rkdeveloptool wl 16384`), read back full 4 MiB `uboot` verifying exact original
  SHA-256 `1906d1f1426d9308a8b30e10462474febf3910ea728b49d03c36e032a07eca49`, and rebooted cleanly to stock Android.

### 4. Offline `boot.img`, `RSCE`, `Stargate.apk`, and OTA audit (2026-12-25, read)

- **`boot.img` (header v2, `page_size = 2048`):**
  - Uncompressed ARM64 kernel (`31,379,464` B), gzip ramdisk (`775,386` B, 7 entries), `second` `RSCE`
    (`6,401,024` B), `dtb` (`107,838` B). Partition = `40.00 MiB`, used = `36.78 MiB`, free = `3.22 MiB`.
  - **`RSCE` logo layout differs from X1i/XL:** there is **no `logo_kernel.bmp`**. Instead, `RSCE` carries four
    orientation logos selected by U-Boot from the accelerometer (`shellyRotation=0/90/180/270`):
    - `logo.bmp` (`720×720` 8bpp RLE8, `16,462` B)
    - `logo90.bmp`, `logo180.bmp`, `logo270.bmp` (`720×-720` uncompressed 24bpp, `2,073,654` B each)
    - Replacing all four entries with our 8bpp RLE8 `bootlogo.bmp` via `replaceBootRsceEntries` eliminates stock
      Shelly splashes in every orientation and frees ~6.1 MiB of `boot.img` headroom.
- **`rk-kernel.dts`:**
  - `reboot-mode`: even though `rk-kernel.dts` defines both `mode-bootloader` and `mode-loader` as `0x5242c301`
    (`BOOT_LOADER`), live bench testing proved `adb reboot bootloader` writes `bootonce-bootloader` and enters
    **locked U-Boot Fastboot** (`18d1:d00d`, `unlocked:no`). Only `adb reboot loader` (`reboot:loader`, Kiln's
    `Panel.rebootToLoader()`) enters RockUSB Loader (`2207:330d`).
  - `st-keep-relay`: `compatible = "smatek-keep-relay"`, `relay1-gpio_set = <0x66 0x12 0>`, `relay2-gpio_set = <0x66 0x13 0>`, `detect-gpio = <0x66 0x14 0x08>` (identical GPIOs to X1i).
  - `gsensor@62`: `gs_msa311`, `status = "okay"`, `layout = <0x06>`.
  - `gt9xx@14`: `goodix,gt9xx`, `max-x = 720`, `max-y = 1440`.
  - `ls_stk3a5x` / `ps_stk3a5x` (`2-0046`): `status = "okay"`. `aht20@38` (`gpio_i2c@3`): `status = "disabled"`.
- **`Stargate.apk` (`2.7.4-b7b6bc07`):**
  - `MODEL_NAME__JENNA__ = "SAWD-5A1XX10EU0"`, `MARKETING_NAMES = "X2i"`.
  - `HAS_ACCELEROMETER[JENNA] = true`, `INVERT_PROXIMITY_VALUE[JENNA] = true`, `SCREEN_BRIGHTNESS_MIN[JENNA] = 3`.
  - `GPIO_FILE_VALUES_FOR_RELAY_ON[JENNA] = "1"`, `OFF = "0"` (active-high).
  - `INPUT_MONITOR_DEVICE_FILES[JENNA] = ["/dev/input/event7"]`.
  - `SplashActivity.doPerformReset()` preserves `shellyCloudDeviceKey` in `Preferences.KEEP_THESE_PREFERENCES_ON_RESET`;
    wiping `/data` via Android recovery would delete `shellyCloudDeviceKey` (same as XL/X1i — never wipe `misc`).
- **Shelly OTA endpoints (`updates.shelly.cloud/update/*`, authenticated with Stargate's bundled CA `res/J_`):**
  - `WallDisplayV2`: `2.8.7` (`20261215-133330/2.8.7-ae4f77ca9`, app-only `/data/app/` update).
  - `Jenna-Security`: `2026-11-07-vJenna.add3b5b` (`7.56 MiB`, patches **only** `/odm`, sets `ro.adb.secure=1`
    and bind-mounts hardened `/odm/bin/check_stargate_update.sh`; does **not** touch `uboot`, `boot`, `recovery`,
    `vbmeta`, `system`, or `vendor`).

### 5. Cold RockUSB Loader discovery & 220 kΩ verification on the rear 12-pin connector (`DOWN` / `SARADC CH1`) (2026-12-25 / 2026-12-27, verified)

- Teardown photographs of `X2i Power R V1.1` (by thgoebel on `shelly-forum.com`) show a 2×6 pinout on the rear
  display connector `J1`: `+5V ×2`, `GND ×2`, `NC ×4`, `ZERO`, `IO1`, `IO2`, and **`DOWN`**.
- **Live ADC calibration on X2i (detached from mains base, USB-powered only):**
  - Idle `SARADC`: `ch0 = 583`, `ch1 = 1021–1023`, `ch2 = 1018–1019`, `ch3–5 = 0`.
  - Shorting `DOWN` to `GND` dropped `ch1` from `1022` → `0` (`ch2` unchanged); two 1 kΩ resistors in series
    (`2 kΩ`) between `DOWN` and `GND` held `ch1` stably at `37` across 50 samples, implying an internal ~53 kΩ
    pull-up to 1.8 V.
- **Stock X2i `uboot.img` disassembly (`llvm-objdump` on `uboot-payload.elf`, `loadAddr = 0x200000`):**
  - Unlike X1i's U-Boot (which only checks `SARADC CH2` `vol-up-key`), X2i's `rockchip_dnl_key_pressed()`
    (`0x20308c`) first reads `adc_channel_single_shot("saradc", 1, &val)`, computes `mv = (val * 1800) / 1023`,
    and tests `sub w0, w0, #0x58c; cmp w0, #0x64; b.hi ...` — an exact window of **`1420`–`1520 mV`** (raw ADC
    **`808`–`864`**, corresponding to **`~220–270 kΩ`** to `GND`, nominal **`240 kΩ`**).
  - Inside that window, U-Boot prints `"st download key pressed\n"` and returns `1` to `rockchip_dnl_mode_check()`
    (`0x203110`).
  - `rockchip_dnl_mode_check()` checks USB VBUS (`0x238dac`):
    - **`vbus > 0` (USB-C plugged into a computer):** prints `"entering download mode...\n"` and runs
      `run_command("download", 0)` → `do_download()` (`0x20b0c0`) → **`rockusb 0 ${devtype} ${devnum}`**
      (`rockusb 0 mmc 0`, RockUSB Loader `2207:330d`, with `rbrom` fallback on error).
    - **`vbus <= 0` (no USB host):** prints `"entering recovery mode!\n"` and sets `reboot_mode=recovery-key`.
  - **Cold-boot bench verification (2026-12-27, verified):**
    - Holding a standard E12 **220 kΩ** resistor (predicted ~1451 mV / raw ADC ~824 across the ~53 kΩ internal
      pull-up, comfortably inside the 1420–1520 mV U-Boot window) between `DOWN` (bottom-left) and `GND`
      (top-right) on the rear 12-pin connector while plugging in a USB-A→USB-C data cable entered RockUSB Loader
      (`2207:330d`) directly from cold power-on with no ADB or Android involvement.
    - Completed a full production Kiln WebUSB install from that cold-boot Loader session. Post-install read-only
      ADB check verified: `ro.glassworks.frame.id = shelly-wall-display-x2i`, `ro.glassworks.frame.version = 0.1.0`,
      `init.svc.glassworks_agent = running`, `ro.adb.secure = 1`, `service.adb.tcp.port = -1`,
      `dev.glassworks.shelly_x2i` `0.1.0` (`versionCode=100`, `arm64-v8a`, prod-signed, `speed-profile`),
      Device Owner (`AdminReceiver`), HOME (`Launcher` resumed), `cloud.shelly.stargate` and
      `cloud.shelly.placeholder` disabled, `dev.glassworks.shelly_xl.overlay.hotspotname` enabled
      (`sys.glassworks.hotspot_name.status = glassworks`), `/odm/media/bootanimation.zip` bind-mounted,
      `ORIENTATION_270`, `relay1`/`relay2` readable (`0`), and idle `SARADC CH1` back at `1022`.
  - **Confidence:** `verified` (disassembly, live 2 kΩ ADC calibration, and full cold-boot 220 kΩ → RockUSB
    Loader → Kiln install all confirmed on real hardware).

### 6. Patched boot, 4-orientation splash, app provisioning, reboot persistence, and full end-to-end Undo verification (2026-12-25, verified)

- **Offline dry-run + live flash (`x2iRecipe().patchBoot()`):**
  - Patched real stock `boot-1.img` (`41,943,040` B, header v2) with Magisk v31.1 (`arm64-v8a`, `preinitDevice=cache`),
    15 `overlay.d` files (including `glassworks_adb_keys`), and all 4 `RSCE` orientation logos replaced by our
    8bpp RLE8 `720×1440` `bootlogo.bmp` (`rsceHashMismatches = []`, `second` shrunk from `6,401,024` B to `239,616` B;
    `ramdisk` `775,386` → `6,122,619` B).
  - Unlocked Copy A (Copy B untouched and read-back verified), flashed `boot-patched.img` to `boot` (`LBA 51200`),
    read back all 40 MiB verifying SHA-256 bit-for-bit, restored stock Copy A (`uboot` full 4 MiB verified
    bit-for-bit against `1906d1f1...`), and booted cleanly.
- **First boot & app provisioning (`verified`):**
  - USB ADB came up hardened (`ro.adb.secure=1`, `service.adb.tcp.port=-1`, port `5555` closed, host key
    auto-authorized via `glassworks_adb_keys`).
  - `ro.glassworks.frame.id = shelly-wall-display-x2i`, `ro.glassworks.frame.version = 0.1.0`,
    `init.svc.glassworks_agent = running`, `magisk` bind-mounted `/odm/media/bootanimation.zip`, and Stargate
    Device Owner XML was cleared to placeholders before `system_server`.
  - Installed `:shelly-x2i` debug APK, disabled `cloud.shelly.stargate` and `cloud.shelly.placeholder`, set
    `dev.glassworks.shelly_x2i/dev.glassworks.AdminReceiver` as Device Owner and
    `dev.glassworks.shelly_x2i/dev.glassworks.shellyx2i.Launcher` as HOME.
  - Captured crisp `1440×720` Setup UI via `screencap`; verified proximity (`max=1.0`), light (`max=10240.0`),
    accelerometer (`gs_msa311`), microphone (`source=6`), `/dev/input/event7` wall switch listener, and both
    active-high relays (`/sys/class/strelay/relay1` & `relay2`: `0 → 1 → 0`).
- **Reboot persistence (`verified`):**
  - `adb reboot` returned with Glassworks still Device Owner, HOME, running in foreground, `glassworks_agent`
    running, `ro.adb.secure=1`, port `5555` closed, `sys.glassworks.hotspot_name.status = glassworks`, and both
    RRO overlays (`dev.glassworks.shelly_xl.overlay.hotspotname` enabled + `bootstrings` installed).
- **4-orientation `RSCE` splash verification (`verified`):**
  - Initial bench reboot booted with `ro.surface_flinger.primary_display_orientation = ORIENTATION_270`
    (`ro.input.hwrotation = 270`), revealing that writing the same 90° CW `bootlogo.bmp` into all four `RSCE`
    slots left the U-Boot splash 180° opposite Android's `bootanimation.zip` and UI in `ORIENTATION_270`.
  - Updated `replaceX2iRsceLogos` (`installer/src/splash.ts`) to derive all four RLE8 BMPs directly from
    `bootlogo.bmp`: `logo90.bmp` (720×1440, 90° CW), `logo270.bmp` (720×1440, 180° flip = 90° CCW), `logo.bmp`
    (center 720×720 rotated 90° CCW, 0° upright), and `logo180.bmp` (center 720×720 rotated 90° CW, 180°).
  - Flashed `boot-patched-4way.img` (`c2207810...`, 40 MiB read-back verified) and restored stock Copy A;
    visually confirmed aligned U-Boot splash → boot animation → Glassworks UI on real X2i in `ORIENTATION_270`.
- **Full end-to-end Undo verification & `PackageManagerService` flush catch (`verified`):**
  - First real-hardware Undo run caught a critical Android 11 persistence bug: calling immediate `adb reboot
    loader` (`reboot:loader`, bypassing `ShutdownThread`) right after `pm enable cloud.shelly.stargate`
    rebooted before `PackageManagerService`'s 10 s debounce (`WRITE_SETTINGS_DELAY_MILLIS`) flushed
    `/data/system/users/0/package-restrictions.xml`. Stock `boot.img` then booted with `stargate.rc` restoring
    `cloud.shelly.stargate` as Device Owner while still `DISABLED_USER`, causing Android to reject `pm enable`
    (`SecurityException: Cannot disable a protected package`) and hang on `FallbackHome`.
  - Verified on Jenna that `svc power reboot loader` works as unprivileged `uid=2000 (shell)`, goes through
    `ShutdownThread` (flushing `package-restrictions.xml` synchronously), and lands straight in RockUSB Loader
    (`2207:330d`). Updated `unprovision(..., { rebootToLoader: true })` to chain a detached
    `nohup sh -c 'sleep 1; <dpmVendor>; sync; svc power reboot loader || reboot loader'` atomically with
    `pm enable cloud.shelly.stargate` so it both flushes `package-restrictions.xml` and survives Stargate
    disabling USB ADB on `2.8.6+`.
  - Completed full Undo on Jenna: `pm enable` flushed, `app_process dpm set-device-owner` succeeded,
    `adb reboot loader` entered `2207:330d`, stock `boot-1.img` (`e519a0e3...`, 40 MiB read-back verified) and
    stock Copy A (`1906d1f1...`, 4 MiB read-back verified) restored cleanly, and stock Shelly Stargate booted
    directly to `cloud.shelly.stargate/.activities.MainActivity` as Device Owner with `shellyCloudDeviceKey`
    intact (no `ShellyProvisioning` prompt) and zero Glassworks packages remaining.

### 7. Boot orientation persistence via Rockchip Vendor Storage ID `18` (2026-12-27, verified)

- Disassembling stock X2i `uboot.img` (`0x25ae38` → `0x20311c`) revealed that U-Boot does not read `gs_msa311`
  directly at boot; instead it reads **Rockchip Vendor Storage ID `18` (`0x12`)** (`vendor_storage_read(18, buf, 64)`),
  matches ASCII `"0"`, `"90"`, `"180"`, or `"270"` (defaulting to `"90"` if unreadable/unset), selects the
  corresponding `RSCE` splash (`logo.bmp`, `logo90.bmp`, `logo180.bmp`, `logo270.bmp`), and appends
  `shellyRotation=<0|90|180|270>` to `bootargs`.
- Android's OS persists `gs_msa311` accelerometer rotations to Vendor Storage ID `18` at runtime, and Android `init`
  maps `shellyRotation` into `ro.surface_flinger.primary_display_orientation` and `ro.input.hwrotation` on the next
  boot.
- **Verified live on Jenna (2026-12-27):** booted in `ORIENTATION_270` (`ro.input.hwrotation=270`, `mRotation=0`,
  `gs_msa311` `y = +5.25`), physically rotated 180° (`y = -6.67`, Android auto-rotated to `mRotation=2`), and
  rebooted once → panel booted directly into `ORIENTATION_90` (`ro.input.hwrotation=90`, `mRotation=0`) with U-Boot
  splash, boot animation, touch coordinates, and Glassworks UI all aligned upright.
