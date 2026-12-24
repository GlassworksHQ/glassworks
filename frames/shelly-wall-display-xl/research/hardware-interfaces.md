---
topic: hardware
evidence: read
---

# Hardware interfaces: what a kiosk app can reach on the Shelly Wall Display XL, read from its firmware

**Status (2026-11-30): untested on the panel.** Every interface below is read from the stock
firmware (`super.img`, `Stargate.apk`, the kernel device tree, `boot.img`, `vbmeta.img`) and
cross-checked against one live `adb` capture. That already settles which nodes exist, who owns
them and what Shelly's own app writes to them. It does not settle polarity or presence for the
relay, the button LEDs, `fb0/blank` or the temperature sensor: nothing was toggled on a panel, so
those stay marked **untested**.

Device: Shelly Wall Display XL (`SAWD-3A1XE10EU2`), codename **Blake**, Rockchip RK3566, stock
Android 11 (`Shelly/Blake/Blake:11/RD2A.211001.002/vBlake.7a04f24:user/release-keys`), stock
software 2.5.0. Tools: `jadx` 1.5.6, `dtc`, `adb`, and three read-only scripts,
[`recon.sh`](../../../tools/shelly-xl/recon.sh),
[`super-extract.py`](../../../tools/shelly-xl/super-extract.py) and
[`inspect-boot.py`](../../../tools/shelly-xl/inspect-boot.py). Companion to
[hardware.md](hardware.md), which covers the day-1 bring-up and the RockUSB Loader.

## Question

A Glassworks frame needs a short list of facts about its device: which sysfs and input nodes drive
the mains relay, the backlight, the buttons, the presence radar, the light sensor and the speakers,
who may write to them, and which ones Shelly's launcher (`cloud.shelly.stargate`, "Stargate")
expects to find. The Wall Display XL is the first frame with a real latching mains relay and a
physical SW input, so getting these facts wrong could switch a load the wrong way. What does the
stock firmware say about every one of them, and what is the boot image like underneath?

## How we got here

[hardware.md](hardware.md) got us into the panel: `adb` works with no prompt, and we hold a
byte-exact backup of every partition. That answers "can we run code", not "what can the code
touch". The obvious shortcut is to poke at `/sys` over `adb` and see what changes, but on this
panel one of those nodes switches a mains relay (Hard rule 1: read first, write second), so
guessing is out. The firmware is the better source, because Shelly's own app has to drive each
node and therefore spells out the paths, values and permissions.

That gave three sources, each covering the others' blind spots:

- **Init scripts and `ueventd.rc`** (in `super.img`) say what the system itself prepares at boot:
  which nodes get `chmod 0666`, which GPIOs are exported, which amplifier registers are written.
- **`Stargate.apk`** (decompiled with `jadx`) says what the app does with those nodes, including
  the relay polarity, which a sysfs listing cannot tell you.
- **The kernel device tree** (inside `boot.img`) says what the board really has: which chips,
  which addresses, which GPIO pins. Vendor init scripts are copied from other Rockchip products,
  so they often name hardware this panel doesn't have. A device-tree node or a live `dmesg` line
  that confirms a script's claim is worth far more than the script alone.

The same lesson came up three times. `rootcmd.sh` pokes an amplifier at I²C address `0x36`, but the
device tree and the live kernel log put the amplifiers at `0x34` and `0x35`. Stargate reads the
temperature from an `sht3x-user` node the panel doesn't have, while the board carries a
`CHT8305`. The device tree wires one `gpio-keys` button but the live input device advertises two
keys. So every claim below carries the file it came from, and a claim only one source makes is
marked as such.

## What we tried

1. **Split `super.img` into its logical partitions** (2026-11-30, read)
   ```
   $ python3 -I tools/shelly-xl/super-extract.py super.img parts/
   system.img  1204318208 bytes
   system_ext.img  114827264 bytes
   vendor.img  321544192 bytes
   product.img  58384384 bytes
   odm.img  43098112 bytes
   ```
   Android's dynamic-partition metadata sits in `super` at byte 4096 (geometry) and 12288 (the
   metadata header); each logical partition is a list of extents. `vendor`'s `fstab.rk30board`
   mounts `system`, `vendor`, `odm`, `product` and `system_ext` as logical ext4 (`wait,logical,
   first_stage_mount`), which matches. The five images were then read with a normal ext4 reader.
   Read-only on `super.img`. The extracted tree stays outside the repo (Hard rule 3).

2. **Read the init scripts** (2026-11-30, read). The files below are paths on the panel.

   | File | What it says |
   |---|---|
   | `/system/etc/init/stargate.rc` (lines 16-26) | `late-fs`: `chmod 0664 /dev/input/event0..6`, so every input node is group-readable |
   | `/system/etc/init/stargate.rc` (lines 64-77) | `post-fs-data`: `chown 1000:1000` then `chmod 0666` on `/sys/class/strelay/relay1`, `relay2` and `/sys/class/st_lsensor/lsensor_disabled`; symlinks `/stargate` to the app's data dir |
   | `/system/etc/init/stargate.rc` (lines 92-98) | property `cloud.shelly.blake.relay=1` writes `1` to `/sys/class/strelay/relay1`, `=0` writes `0`; either also stores `persist.stargate.relay` |
   | `/system/etc/init/stargate.rc` (lines 59-60, 81-89) | `cloud.shelly.update_arrived` runs `check_stargate_update.sh`; the Stargate WebUI (port 8021) is redirected from port 80 with `iptables` |
   | `/system/bin/check_stargate_update.sh` | Shelly's OTA installer (below) |
   | `/system/bin/rootcmd.sh` | Boot-time hardware setup, started as root by `rootcmdservice` (`/vendor/etc/init/hw/init.rockchip.rc`, lines 19-21 and 131-137) |
   | `/vendor/etc/init/hw/init.rk356x.rc` (lines 37-44) | exports GPIO 113 as an output set to `1` (commented `#add 485 control`), and `chmod 0777` on `/sys/class/graphics/fb0/blank` and `/sys/class/backlight/backlight/brightness` |
   | `/vendor/ueventd.rc` | `ttyS0`, `ttyS5`, `ttyS6`, `ttyS7`, `ttyS9` are `0666 system`; `ttyS1` and `ttyS2` are `0660 bluetooth net_bt` |
   | `/system/etc/init/blank_screen.rc` | a `blank_screen` service (`user system`, `oneshot`, `shutdown critical`) runs `/system/bin/blank_screen` |

   `rootcmd.sh` is the most useful one. In order, it:
   - starts `clean_vendor_storage` and `chmod 777 dev/snd/pcmC1D0c` (the microphone capture node),
     then runs `tinymix 1 1`;
   - exports GPIO 126 as an output at `0` (commented `#zigbee reset`);
   - exports GPIO 147, 148, 149 and 150 as outputs at `0` and makes each `value` `0666`
     (commented `#add led`);
   - exports GPIO 153 as an output at `1` and makes `value` `0666` (commented `#add radar`);
   - writes `0x04 0x6467` to the `reg` file of the amplifiers at `1-0034` and `1-0036` after a
     `chmod 777` on both;
   - copies `/odm/frp` to `/data/local/tmp/frp` and `chmod -R 777`s it, opens `/data/logs`, adds an
     `ip rule`, and sleeps 60 s.

   Commented out there: a relay on GPIO 144 and an input on GPIO 18. Both matter below.

   `check_stargate_update.sh` is a signed-OTA installer, not a hardware interface, but it decides
   how updates land and so what Glassworks must leave alone:
   - It compares the zip's `META-INF/com/android/otacert` against `/etc/security/otacerts.zip`,
     then asks Stargate (`CHECK_FILE_SIGNATURE` broadcast) to verify the whole file.
   - It refuses anything whose `manifest.json` `name` is not `WallDisplayV2`.
   - It then either sources an `updater-script` or checks `md5.txt` and runs `pm install -r` on each
     APK under `system/priv-app/`.

   A Shelly OTA can either install `priv-app` APKs or source a Shelly-signed `updater-script`. This
   note does not record what an `updater-script` writes, so whether a future Shelly OTA leaves a
   Glassworks-patched `boot` partition intact is **untested**.

3. **Decompile `Stargate.apk`** (2026-11-30, read)
   ```
   $ jadx -d jadx_out Stargate.apk          # 7591 classes
   ```
   The app is a platform app: `AndroidManifest.xml` has `android:sharedUserId="android.uid.system"`
   and `package="cloud.shelly.stargate"`, and no device-admin receiver. It serves several Shelly
   products, picked by model string. `Constants.java:433` defines the XL's string,
   `MODEL_NAME__BLAKE__ = "SAWD-3A1XE10EU2"`. What it does for **Blake**:

   | Item | Source | Value |
   |---|---|---|
   | Relay files, in order | `Constants.java:643-647` (`RELAY_FILES`), `getRelayFile` at 1079 | `/sys/devices/platform/leds/red_enable` or `/sys/class/strelay/relay1`, first that exists; `green_enable` or `relay2` for a second relay |
   | Relay written through a property | `Constants.java:758-760` (`RELAY_CONTROL_VIA_INIT_SCRIPT`) | `cloud.shelly.blake.relay`, which `stargate.rc` forwards to `relay1` |
   | **Relay "on" value** | `Constants.java:799` (`GPIO_FILE_VALUES_FOR_RELAY_ON`) | `"0"` |
   | **Relay "off" value** | `Constants.java:810` (`GPIO_FILE_VALUES_FOR_RELAY_OFF`) | `"1"` |
   | Relay count | `DeviceSettings.java:166` | `relayCount = 1` |
   | Backlight | `ScreenBrightnessHelper.java:164-165` | `Settings.System` `screen_brightness_mode = 0` and `screen_brightness`; none of the three `DISPLAY_BRIGHTNESS_FILE` paths (`Constants.java:706-712`) is `/sys/class/backlight/backlight/brightness` |
   | Screen off | `MainActivity.screenOffLayoutVisible`, `ScreenBrightnessHelper.ScreenOffRunnable` | a full-screen black layout, not a framebuffer or `bl_power` write |
   | Temperature / humidity | `Constants.java:608`, `DeviceSettings.java:1325-1345` | reads `/sys/devices/platform/sht3x-user/sht3x_access`, a `humidity:temperature` pair of 16-bit raw values, offsets `-1.2` and `+10.0` (`Constants.java:1013`, `1021`) |
   | UART | `Constants.java:616`, `827-833`, `1047-1057` | `UART_ENABLED = false`; `UART_FILE_MAP` has `vGY` to `/dev/ttyS1`, `vXD` to `/dev/ttyMT1`, `vJenna` to `/dev/ttyS5`, and **no `Blake`** |
   | Input | `DeviceSettings.java:80`, `Constants.java:816-824` | declares `/dev/input/event4` but never reads it in the decompile; input actions are `toggle_on`, `toggle_off`, `single_push`, `double_push`, `triple_push`, `long_push`, `very_long_push` |

   The same file also embeds a per-model bearer token for Shelly's cloud (`Constants.java`, near
   line 844). It is not copied here and must never be (Hard rule 2).

   What this rules out. The relay is controlled by a plain file write, and the value `0` closes it
   (**on**) while `1` opens it (**off**): inverted compared with the S1's `0 = off`. Blake has no
   UART peripheral at all in the app, so there is no dimmer, no metering and no wall-base protocol
   to port. `ttyS5` exists and is world-writable (`ueventd.rc`), but that is a Rockchip template
   line, and the app maps it to a different model.

4. **Read the kernel device tree** (2026-11-30, read). `boot.img` carries two copies of the device
   tree: one inside the `RSCE` resource image of the `second` section (byte 32585216) and one in the
   header-v2 `dtb` section (byte 32806912). Both are 136601 bytes, and they are byte-identical;
   `ro.boot.dtb_idx` is `0`.
   ```
   $ python3 -I tools/shelly-xl/inspect-boot.py boot.img --dtb-out dtb/
   dtb0.dtb  offset 32585216 in the image  136601 bytes
   dtb1.dtb  offset 32806912 in the image  136601 bytes (header v2 dtb section)
   $ dtc -I dtb -O dts dtb/dtb0.dtb > b0.dts
   ```
   GPIO numbers below are `bank * 32 + pin` (so 147 is GPIO4, pin 19, which is `GPIO4_C3`). The
   `phandle` values in the file name the banks: `0x39` is `gpio0`, `0xb0` `gpio1`, `0x13d` `gpio2`,
   `0x35` `gpio3` and `0x80` `gpio4`.

   | Node (`b0.dts` line) | What it says |
   |---|---|
   | `st-keep-relay`, `smatek-keep-relay` (5828-5840) | **latching** relay: `relay1-gpio_set` `GPIO1_D6`, `relay1-gpio_reset` `GPIO1_D5`, `detect-gpio` `GPIO4_B7`, `clk-gpio` `GPIO0_C6`. Pins muxed by `st_relay_pins` (5457-5463), which also lists `GPIO4_C0` and `GPIO4_C1` (GPIO 144 and 145) |
   | `adc-keys` (5482-5513) | `KEY_F1` to `KEY_F4` (codes `0x3b` to `0x3e`), labelled `vol-up`, `vol-down`, `menu`, `back`, on one ADC channel, 100 ms poll, thresholds 1750, 297500, 980000 and 1305500 µV, key-up at 1800000 µV |
   | `gpio_keys` (5913-5924) | one `button@21`, "GPIO Key 1", code `0x3f` (`KEY_F5`) on `GPIO0_C2` (GPIO 18), `autorepeat` |
   | `backlight` (5535-5541) | `pwm-backlight`, `pwms = <... 0x61a8 ...>` (25000 ns period), 256 levels (`0`, then `20` rising to `255`), `default-brightness-level = <15>`. `dsi0_panel` uses it (2641) |
   | `i2c1` `fe5a0000` (3612-3688) | `aw82194_smartpa@34` and `@36`, and `aw88399_smartpa@34` and `@35`, all `status = "okay"`; the sound card `aw88399_sound` (5650-5656) names `<0x132 0x133>`, the two AW88399 |
   | `i2c5` `fe5e0000` (3875-3890) | `lsensor@46`, `ls_stk3a5x`, `irq-gpio` `GPIO3_D5`, 100 ms poll; its `psensor@46` is `disabled`; `mxc6655xa` accelerometer is `disabled` |
   | `i2c3` `fe5c0000` | `es7202@32`, `ES7202_PDM_ADC_1`, behind `pdm@fe440000` (`pdm-sound-micarray`, 5621) |
   | `i2c_gpio@6` (5895-5911) | software I²C on `GPIO3_A2` (SDA) and `GPIO3_A1` (SCL) with `cht8305@40`, `px30-cht8305`. `twi.1` (`px30-cht_plat`) sits next to it |
   | `wireless-bluetooth` (5809-5822) | `bluetooth-platdata`, reset `GPIO3_C7`, wake `GPIO2_C0`, host-wake `GPIO2_B7`, RTS on `GPIO2_B5` |
   | `uart1` `fe650000`, `uart5` `fe690000` (4010, 4070) | `uart5` is `okay` (this is `ttyS5`); Bluetooth rides on `ttyS1` |

   The device tree lists two amplifier families on the same bus at `0x34`. It is a board file shared
   across variants, and the kernel binds only one of them (next step).

5. **Cross-check against the live `adb` capture** (2026-11-30, verified)

   The capture is `tools/shelly-xl/recon.sh adb`, run once on a real unit with the stock system
   running and unrooted (`uid=2000(shell)`), saved under `dumps/` (ignored by git). Four facts:
   ```
   -rw-rw-rw- 1 system system 4096 ... /sys/class/strelay/relay1
   -r--r--r-- 1 root   root   4096 ... /sys/class/strelay/remote
   -rwxrwxrwx 1 system system 4096 ... /sys/devices/platform/backlight/backlight/backlight/brightness
   -rw-r--r-- 1 root   root   4096 ... /sys/devices/platform/backlight/backlight/backlight/bl_power
   ```
   ```
   add device 2: /dev/input/event5   name: "relay detect"        KEY_F11  KEY_F12
   add device 3: /dev/input/event2   name: "lightsensor-level"   ABS_TOOL_WIDTH  ABS_MISC
   add device 4: /dev/input/event3   name: "adc-keys"            KEY_F1 KEY_F2 KEY_F3 KEY_F4
   add device 5: /dev/input/event4   name: "gpio_keys"           KEY_F5  KEY_F6
   add device 6: /dev/input/event0   name: "rk805 pwrkey"        KEY_F10
   ```
   The light sensor's sysfs path in `/proc/bus/input/devices` is `.../fe5e0000.i2c/i2c-5/5-0046/...`,
   which is `i2c5` at `0x46`, as the device tree said. `event1` is the `jadard-touchscreen` (1280 ×
   800, 10 slots). Kernel log lines `[Awinic][1-0034-1]` and `[Awinic][1-0035]` show the two AW88399
   amplifiers bound at `0x34` and `0x35`; **no `1-0036` device appears anywhere in the log**.
   Kernel threads `[cht8305]`, `[relay_detect_wq]` and `irq/111-relay_d` are running. `ls
   /sys/devices/platform/sht3x-user` (the path Stargate reads) printed nothing. The sensor service
   lists three generic AOSP sensors (accelerometer, proximity, light) with Stargate's
   `ShellySensorManager` as the only light-sensor client at a 7000 µs period. Other properties:
   `persist.stargate.relay=1`, `sys.wifi.chip=AIC8800`, `persist.sys.usb.config=adb`,
   `ro.adb.secure=0`. The Bluetooth address, hostname and serial in the same capture are not
   quoted here.

   What this settles. The relay node is writable by any app on the panel today, and the backlight
   node is world-writable as `init.rk356x.rc` promised. `event4` (`gpio_keys`) advertises `KEY_F5`
   **and** `KEY_F6`, while the device tree lists one button, so the second key comes from somewhere
   the device tree doesn't show. And `rootcmd.sh`'s second amplifier write (`1-0036`) points at the
   other amplifier family, which this unit doesn't have.

6. **Read the Bluetooth and Wi-Fi setup** (2026-11-30, read). `/vendor/etc/bluetooth/bt_vendor.conf`
   has `UartPort = /dev/ttyS1`; `/vendor/lib/` and `/vendor/lib64/` carry `libbt-vendor-aic.so`
   next to the Realtek and generic builds; `/vendor/lib/modules/aic8800_fdrv.ko` is the Wi-Fi
   driver, and the live kernel shows `aicwf_*` threads and `sys.wifi.chip=AIC8800`. The Wi-Fi/BLE
   combo is an AIC8800 on an SDIO host with a UART Bluetooth side. The Android
   Bluetooth service runs with state `ON` and 0 BLE apps. Nothing here proves the AIC8800's BLE
   stack supports a GATT proxy's scan volume; the stack is standard Android Bluetooth, so the
   Bluetooth-proxy pane's requirement is met on paper.

7. **Read the audio path** (2026-11-30, read). The microphone HAL config
   `/vendor/etc/aispeech_hal_config.json` opens card 1, device 0 (the node `rootcmd.sh` makes
   world-accessible) as `fe440000.pdm-es7202`: 16 kHz, 16-bit, **8 channels**, and
   `select_channel_order = "234567"` (six of the eight). The speakers are the two AW88399 smart
   amplifiers on `i2c1` (device tree and live log agree). `rootcmd.sh` writes `0x04 0x6467` to each
   amplifier's `reg` file; `tinymix 1 1` sets mixer control 1 to 1 (the control's name isn't in any
   file we read). The AW88399 calibration file `/mnt/vendor/persist/factory/audio/aw_cali.bin` is
   absent (`error=-2` in the live log), which is harmless: the driver falls back to defaults.

8. **Read the boot image and `vbmeta`** (2026-11-30, verified on the byte-exact backup)
   ```
   $ python3 -I tools/shelly-xl/inspect-boot.py boot.img vbmeta.img
   header_version 2  page_size 2048  os_version 0x1600015a
   kernel 31895560 bytes  ramdisk 678273 bytes  second 226304 bytes
   cmdline console=ttyFIQ0 ... androidboot.veritymode=enforcing ... androidboot.verifiedbootstate=orange
           firmware_class.path=/vendor/etc/firmware init=/init rootwait ro ... androidboot.selinux=enforcing
   kernel: uncompressed ARM64 Image
   ramdisk: gzip, 1484288 bytes unpacked
     debug_ramdisk  dev  fstab.rk30board  init (1480984 bytes)  mnt  proc  sys
     7 entries
   vbmeta: AVB 1.0  algorithm 0  flags 0x2  (bit 1: verification disabled)
   ```
   | Fact | Evidence |
   |---|---|
   | Android boot image **v2** (`ANDROID!`), 2048-byte pages | header above |
   | Kernel is an uncompressed ARM64 `Image` | `ARMd` at offset `0x38` of the kernel section |
   | Ramdisk is gzip with **7 entries** and a 1.4 MB `init` | cpio listing above |
   | A `second` section (226304 bytes) holds the `RSCE` resource image with one device tree; the header-v2 `dtb` section holds the other | step 4 |
   | **No dm-verity** | `vendor/etc/fstab.rk30board` has no `avb` or `verify` flag on `system`, `vendor`, `odm`, `product`, `system_ext` |
   | **No file-based encryption** | the `userdata` line with `fileencryption=` is commented out; the live line is plain ext4 (`/data`, `latemount,wait,formattable,check,quota,...`) |
   | **`vbmeta` has flags `0x02`, verification disabled** | `AVB0` header, 32-bit flags at byte 120 |
   | No Device Owner | not a hardware fact: the Stargate manifest declares no device-admin receiver, and no other package was checked |

   All reads. A Glassworks boot patch therefore has nothing to defeat on the verity or encryption
   side. It needs a v2-header, ARM64 path (arm64 Magisk), which
   [bootpatch-spec.md](../../../docs/research/kiln-cleanroom/bootpatch-spec.md) now describes.

9. **A leftover the firmware ships** (2026-11-30, read). `/odm/frp/` holds a `frpc` binary (a
   reverse-proxy client) with `frpc.ini` and `frpc_full.ini`. The short file maps the panel's
   local `adb` TCP port 5555 to a remote server port, with the server address set to a private-range
   IP (redacted here). `rootcmd.sh` copies the folder to `/data/local/tmp/frp` but nothing we read
   starts `frpc`, and it was not in the process list of the live capture. Treat it as a factory
   debug tool left in the image, not an active tunnel, and keep it out of any frame that inherits
   `/data/local/tmp`.

## Result

What a Glassworks frame for the Wall Display XL can rely on, and how sure each row is.

| Interface | Node or path | Access today | Value or note | Confidence |
|---|---|---|---|---|
| Mains relay, latching | `/sys/class/strelay/relay1` (driver `smatek-keep-relay`; a second `relay2` is only chown'd, absent on this unit) | `0666 system` (live) | Stargate writes `0` for **on** and `1` for **off** (inverted). Live bench toggle (`1` → `0` → `1`) read back `0`/`1` and clicked audibly with rear relay module attached. Property route: `cloud.shelly.blake.relay` | verified (live toggle, 2026-11-30) |
| Relay state input | `/dev/input/event5`, "relay detect", `KEY_F11`/`KEY_F12`, `detect-gpio` `GPIO4_B7`, kernel thread `relay_detect_wq` | `0664` (`stargate.rc`) | the two keys are the two levels of the detect line; that this is the external SW terminal is **inferred** from Stargate's `toggle_on`/`toggle_off` events and the product's SW input | read, partly inferred |
| External UART `/dev/ttyS5` | `ttyS5` (`uart5`, `okay`) | `0666 system` | **ruled out for Blake**: `UART_ENABLED = false`, `UART_FILE_MAP` has `vJenna` to `ttyS5` and no Blake. No dimmer, no power metering on the XL | read |
| Backlight | `/sys/class/backlight/backlight/brightness` | `0777 system` (live) | 0 to 255 through a 256-entry PWM table (`20` is the lowest lit step), 25000 ns period, default level 15; `bl_power` is `0644 root` | read, live permissions verified |
| Screen off | Stargate: full-screen black layout. `fb0/blank` is `0777` | | `fb0/blank` and `bl_power` as a clean blanking path | **untested** |
| Bezel buttons | `/dev/input/event3`, `adc-keys`, `KEY_F1` to `KEY_F4` | `0664` | top-to-bottom on right bezel: `KEY_F1` (top), `KEY_F2`, `KEY_F3`, `KEY_F4` (bottom) | verified (live `getevent`, 2026-11-30) |
| Power key | `/dev/input/event0`, `rk805 pwrkey`, `KEY_F10` | `0664` | Side screen button, confirmed with a physical short press | verified (live) |
| Radar presence | `/dev/input/event4`, `gpio_keys`, `KEY_F5`, `KEY_F6`; enable `GPIO4_D1` (gpio **153**) set to `1` by `rootcmd.sh` | `0664`; `value` `0666` after boot | `KEY_F5` (`DOWN`+`UP` pulse) = presence detected / approach; `KEY_F6` (`DOWN`+`UP` pulse ~3 s after leaving) = cleared / away | verified (live `getevent`, 2026-11-30) |
| Button LEDs | gpio **147** to **150** (`GPIO4_C3` to `GPIO4_C6`), exported as outputs at `0` | `value` `0666` after boot (script) | active-high (`1` = on, `0` = off); top-to-bottom order matches buttons 1–4 (`gpio147` top → `gpio150` bottom) | verified (live visual check, 2026-11-30) |
| Zigbee reset | gpio **126** (`GPIO3_D6`), output at `0` | `value` `0666` | no Zigbee radio on the board; template leftover, likely unpopulated | read |
| Ambient light | Sensortek `STK3A5x` on `i2c5` at `0x46`; `/dev/input/event2` `lightsensor-level` and Android `SensorManager` light sensor | read via Android | Stargate reads it at a 7000 µs period; `/sys/class/st_lsensor/lsensor_disabled` is `0666 system` (live) | verified (events live, 2026-11-30) |
| Temperature / humidity | `CHT8305` on software I²C `0x40` (`i2c_gpio@6`), platform companion `twi.1`: `/sys/devices/platform/twi.1/i2c-1/1-0040/temp1_input` and `humidity1_input` | `0664 root`, `u:object_r:sysfs:s0`; readable directly from an `untrusted_app` (`run-as` verified, no root needed) | milli-units: live readings `26085`→`26105` (26.1 °C) and `46509`→`46289` (46.3 % RH). Stargate's `sht3x-user/sht3x_access` path does not exist on XL | verified (live, 2026-11-30) |
| SoC thermal zone | `/sys/class/thermal/thermal_zone0/temp` (`type` = `soc-thermal`) | `0444`, readable by app | millidegrees C (`40625` = 40.6 °C live); `thermal_zone1` is `gpu-thermal` | verified (live, 2026-11-30) |
| Speakers | 2 × Awinic **AW88399** on `i2c1` at `0x34` and `0x35`; card `rockchip,aw88399-codec` | | bound in the live log; `rootcmd.sh` pokes `1-0034` and `1-0036` (`0x36` belongs to the other amplifier family, absent) | verified (log) |
| Microphones | PDM through an `ES7202` ADC, card 1 device 0, `/dev/snd/pcmC1D0c` | `chmod 777` by `rootcmd.sh` | 16 kHz, 16-bit, 8 channels, six used. The "4-microphone array" in `frame.json` is not confirmed from these files | read |
| Wi-Fi and Bluetooth LE | AIC8800 on SDIO; Bluetooth on `/dev/ttyS1`; `libbt-vendor-aic.so`; standard Android Bluetooth | | `libbt-vendor-aic.so` plus a running stack: a Bluetooth proxy is plausible | read, **untested** |
| Boot image | v2 header, uncompressed ARM64 kernel, gzip ramdisk of 7 entries | | no dm-verity, no FBE, `vbmeta` flags `0x02` | verified |

For the frame's `design/frame.json`: the panes list (`radio` and `wall-base` unsupported, the
rest derived from `provides`) matches these rows, and the Presence spec line, "Radar proximity
sensor and light sensor (STK3A5x)", is right as written.

## How to reproduce

All of this is read-only on the panel and on the backup. Nothing writes storage.

1. **Backup first.** `dumps/shelly-xl-20261130-fullbackup/` is the byte-exact image set from
   [hardware.md](hardware.md). The scripts below only read from it.
2. **Live capture** (read-only `adb`): `tools/shelly-xl/recon.sh adb`. It writes one text file per
   area (`06-hardware-nodes.txt`, `07-sensors-audio-bt.txt`, `08-init-and-scripts.txt` and so on)
   under `dumps/shelly-xl-<date>/adb/`.
3. **Split `super.img`** (writes only to the empty output directory):
   `python3 -I tools/shelly-xl/super-extract.py super.img parts/`. It reads the LP geometry (magic
   `0x616c4467` at byte 4096) and metadata header (`0x414C5030` at 12288) and writes one image per
   logical partition. Read each with an ext4 reader, in an empty directory (extracted files are
   untrusted data).
4. **Decompile Stargate.** Take `Stargate.apk` from the extracted `system` or `product` partition and
   run `jadx -d <empty dir> Stargate.apk`. Search `cloud/shelly/stargate/Constants.java` and
   `helpers/DeviceSettings.java`.
5. **Device tree and boot image** (writes only to the empty output directory):
   `python3 -I tools/shelly-xl/inspect-boot.py boot.img vbmeta.img --dtb-out dtb/`, then
   `dtc -I dtb -O dts dtb/dtb0.dtb`. The script prints the header, the kernel type, the ramdisk
   entries and the `vbmeta` flags.

To undo anything: there is nothing to undo, because nothing was written.

## Open questions

- **Wall switch (`event5`) polarity: answered.** Normal polarity, `KEY_F11` closed and `KEY_F12` open, as read
  from Stargate. Confirmed by the maintainer (reported 2026-12-24). The relay click on
  `/sys/class/strelay/relay1` `0`/`1`, radar `KEY_F5`/`KEY_F6`, and button LEDs `gpio147`–`150` active-high
  top-to-bottom were verified live 2026-11-30.
- **A clean blank.** Whether `echo 1 > /sys/class/graphics/fb0/blank` or `bl_power` blanks the
  panel and wakes it again, without Stargate's black overlay.
- **The amplifiers' `reg` write.** What `0x04 0x6467` sets, and whether the second write (to
  `1-0036`) fails harmlessly.
- **Microphones.** How many microphones the six selected channels cover, and what `tinymix 1 1`
  switches.
- **`st_lsensor/lsensor_disabled`.** Exists or not on this unit, and what it does.
- **Device Owner.** `dumpsys device_policy` was not part of the capture.

### Side screen button (verified, 2026-12-11)

With Glassworks 1.1.1 and frame 1.1.0, `adb shell getevent -lt /dev/input/event0` showed
`EV_KEY KEY_F10 DOWN` followed 139 ms later by `EV_KEY KEY_F10 UP` for a short physical
press. The device name was `rk805 pwrkey`. Long holds were not tested.

### Relay output (verified, 2026-12-11)

The panel owner confirmed that the relay's On and Off states matched the physical output in both
directions. This checks the output independently of the external SW input.

### Side button screen toggle (verified, 2026-12-11)

On the signed 1.1.3 test build (`1a66565ec`), the owner briefly pressed the side button twice.
`adb shell logcat -d -v time -s Glassworks.Screen PowerManagerService` showed the first press
put Android to sleep and the second woke it 2.61 seconds later. No approach woke it in between.

```text
20:48:17.710 Glassworks.Screen    sleep (screen button) admin=true
20:48:17.712 PowerManagerService  Going to sleep due to device_admin
20:48:20.320 Glassworks.Screen    wake (screen button)
20:48:20.322 PowerManagerService  Waking up from Asleep … details=glassworks:wake
```

`adb shell dumpsys power` confirmed `Display Power: state=ON` afterward.
