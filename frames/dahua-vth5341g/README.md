<p align="center">
  <a href="https://www.glassworks.dev/frames/dahua-vth5341g">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-frame-dahua-vth5341g-on-dark.svg">
      <img alt="Dahua VTH5341G-W, a Glassworks frame" src="https://www.glassworks.dev/brand/banner-frame-dahua-vth5341g-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Dahua VTH5341G-W</h1>

<p align="center">
  <b>A 10-inch 1024×600 PoE and Wi-Fi intercom wall panel with 2 GB RAM, 8 wired alarm inputs, and 2 wired outputs</b><br>
  Installs from your browser with Kiln over USB via MaskROM without touching U-Boot or /system.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://kiln.glassworks.dev/dahua-vth5341g">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-kiln-on-dark.svg">
      <img alt="Glassworks Kiln" src="https://www.glassworks.dev/brand/badge-kiln-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-alpha-on-dark.svg">
    <img alt="Status: alpha" src="https://www.glassworks.dev/brand/badge-status-alpha-on-light.svg" height="30">
  </picture>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/frames/dahua-vth5341g">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/dahua-vth5341g">Install with Kiln (alpha)</a> ·
  <a href="https://www.glassworks.dev/frames">All frames</a>
</p>

Glassworks on the **Dahua VTH5341G-W** (`DHI-VTH5341G-W`): a 10-inch `1024 × 600` PoE + Wi-Fi wall-mounted indoor intercom monitor running 64-bit Android 8.1 (`arm64-v8a`) on a Rockchip PX30 with 2 GB RAM, 8 GB eMMC, 8 wired dry-contact alarm inputs, 2 wired GPIO outputs, and a tamper switch.

## Status

**Alpha** (`kind: full`). Verified on shipping `DHI-VTH5341G-W` firmware `V4.400.0000003.0.R.20210721` (BootROM secure boot off, unsigned `boot.img` and `uboot.img`).

## Hardware

- **SoC:** Rockchip PX30 (4× Cortex-A35, Mali-G31), 2 GB RAM, 8 GB eMMC (Toshiba `THGBMJG6C1LBAIL`)
- **Display:** 10-inch `1024 × 600` RGB24 landscape capacitive touchscreen (FocalTech `fts_ts`, PWM backlight `0..255`)
- **Network:** 100 Mbps RMII Ethernet with 802.3af PoE (`eth0`, native AOSP `EthernetService`) + 2.4 GHz Wi-Fi (`RTL8189ES`, `wlan0`). Bluetooth is disabled in the device tree.
- **Audio:** Rockchip `RK809` codec (built-in speaker + microphone)
- **Wired I/O:**
  - 8 digital alarm inputs (`GPIO3`: Linux GPIOs `99, 101, 103, 104, 105, 108, 110, 111`, active-low dry contacts)
  - 2 digital outputs (`GPIO0`: Linux GPIOs `13` and `17`, active-high)
  - Tamper switch (`SARADC CH1`: `/sys/bus/iio/devices/iio:device0/in_voltage1_raw`)

## How it installs

1. Remove the rear plastic cover (4 screws) and connect Micro-USB (`J2`) to your computer.
2. Disconnect PoE Ethernet and any 12 V DC power supply, briefly bridge **`TP1` ↔ `TP2`** next to the eMMC chip while plugging PoE (or 12 V DC) back in, wait ~2 seconds, and **remove the bridge** so the eMMC bus is free.
3. Kiln downloads unmodified `px30_ddr_333MHz_v2.12.bin` and `px30_usbplug_v1.42.bin` from `rockchip-linux/rkbin` (checked by SHA-256), loads them into RAM, and sends `ResetDevice(6)` (`0x5242c301`) to reboot straight into **stock U-Boot RockUSB Loader** (which has no 32 MiB read wall).
4. Kiln backs up `gpt`, `uboot`, `misc`, `resource`, `boot`, and `recovery`, patches only `boot` with Magisk v31.1 + `glassworks_agent` + a `1024 × 600` splash, and provisions Glassworks while masking all 22 stock Dahua/VTH/Lamy apps in RAM via a reversible Magisk module.
5. **Undo & future updates** reboot into stock U-Boot Loader over ADB (`svc power reboot loader`) with no tools or cover removal required, and restore stock `boot.img`.

## Research notes

- [Hardware bring-up & MaskROM notes](research/hardware.md)
