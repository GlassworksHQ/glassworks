# Shelly Wall Display X2i

Glassworks on the **Shelly Wall Display X2i** (`SAWD-5A1XX10EU0`, codename *Jenna*): a 6.95-inch 1440×720
Rockchip RK3326-S wall panel with 2 GB RAM, 8 GB eMMC, an accelerometer for auto-rotate, an interchangeable
1- or 2-output 5 A mains relay power base, wired wall switch input, proximity & ambient light sensors, and
Wi-Fi 6 / Bluetooth 5.0.

## Status

**Alpha.** Core bring-up, stock backup, patched boot, and full Undo are built from Day-1 bench work on a real
X2i (`vJenna.7e9d5e6`, stock Shelly `2.7.4`).

### Entering RockUSB Loader (no disassembly)

Unlike the Shelly Wall Display X1i (which has a rear pinhole wired to `VOL+`), the X2i's bottom pinhole (`G`)
is hardware `nRESET` and the front glass is glued. Two non-invasive ways enter Rockchip RockUSB Loader
(`2207:330d`):

1. **Over USB ADB (shipping `2.7.4` through `2.8.5`):** Connect a **USB-C to USB-A data cable** (USB-C to
   USB-C cables do not enumerate this panel) and run `adb reboot loader` (note: `adb reboot bootloader` enters
   locked U-Boot Fastboot, not RockUSB Loader). Out of the box on `2.7.4`, USB debugging is already open
   (`ro.adb.secure=0`). On `2.8.4`–`2.8.5`, enable USB debugging in Developer Options first (and allow the RSA
   prompt if `Jenna-Security` is installed). During Undo, Kiln automatically runs `reboot:loader` over ADB.
2. **Cold hardware `DOWN` pin (any firmware, including `2.8.6+` and recovery):** Disassembly of stock U-Boot
   confirmed a factory download trigger on `SARADC CH1` wired to the `DOWN` pin of the rear 12-pin power-base
   connector (`1.42`–`1.52 V`, ~`220`–`270 kΩ` resistor between `DOWN` and `GND` while plugging in USB-A→USB-C).
   Keep the mains power base detached.

### Hardware support

| Area | Status |
|---|---|
| SoC / OS | Rockchip RK3326-S (4× Cortex-A35, Mali-G31), 2 GB RAM (+ 1 GB zram), 8 GB eMMC, Android 11 (`arm64-v8a`) |
| Display & rotation | 6.95-inch 1440×720, real `gs_msa311` accelerometer (landscape & portrait auto-rotate supported) |
| Web & Vitro engines | Full GeckoView web dashboard default; Vitro (beta) available in Settings → Labs |
| Relays & switch input | Active-high `/sys/class/strelay/relay1` & `relay2` (1-output or optional 2-output i-series power base) + wired `SW` input (`/dev/input/event7`, `KEY_F11`/`KEY_F12`) |
| Sensors | Ambient light + inverted proximity (`STK3A5x`). No onboard temperature/humidity sensor |
| Audio & Bluetooth | Speaker + microphone (`rk809` / `es7202`), AIC8800 Wi-Fi 6 & BLE proxy (no Zigbee/Thread radio) |
| Root & Undo | Unsigned legacy `LOADER  ` Copy-A unlock (`autoLoader`), Magisk `boot.img` patch, hardened USB ADB (`ro.adb.secure=1`, port 5555 closed), reversible Undo preserving `shellyCloudDeviceKey` |

## Research notes

- [hardware.md](research/hardware.md): Day-1 bench recon, pinhole `G` = `nRESET` dead end, rear `DOWN` pin
  (`SARADC CH1`) U-Boot disassembly, `RSCE` 4-orientation boot logos, `Jenna-Security` OTA audit, and stock
  backup/restore verification.
