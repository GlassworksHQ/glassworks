# Agent guide: S1 FEL, U-Boot, root & radio (`frames/aqara-s1-plus/tools`)

Read [`../../../docs/research/bringup.md`](../../../docs/research/bringup.md) before changing the boot path.

## Root side

- **Threat model:** SELinux is permissive, so any app can set properties or start init services. Root services must take input only from kiosk-uid-owned files, refuse symlinks (`glassworks_verify --copy`), and report via `sys.glassworks.*.status`. See [`../research/root.md`](../research/root.md).
- **Delivery:** Frame-agent fixes ship in signed frame bundles (and `s1kiosk_radio.sh` for 0.4.3 images), not boot reflashes. `.rc` and init service changes require a real panel.

## FEL & fastboot gotchas

- Hold the PCB button ~10 s while plugging USB-C (`sunxi-fel ver` → SoC `0x1855`). Unplug/replug without button to return to Android.
- Boot via `NO_BL31=1 fel/fel-boot.sh <dir>`; **never `sunxi-fel uboot`** (hits 408 MHz 10 s USB timeout).
- **`unset ANDROID_SERIAL`** before `fastboot` (U-Boot serial ≠ adb serial).
- Fastboot buffer is 512 MiB (`super` can't read in one go). eMMC is `mmc 1` in our U-Boot vs `mmc 2` in stock BSP. `ENV_IS_NOWHERE` is intentional so `saveenv` never writes Android `env`. Build U-Boot in arm64 Ubuntu (`build-uboot.sh`).
- For **stock U-Boot fastboot** (`adb reboot bootloader`), use `fel/fastboot-usb.py`, not the `fastboot` CLI (macOS bulk-pipe toggle bug).
- Keep first-install backups + `SHA256SUMS` outside the repo; revoke temporary dev root grants before handoff.
