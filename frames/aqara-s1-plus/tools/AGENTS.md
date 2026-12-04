# Agent guide: FEL, U-Boot, the root side and the radio (`frames/aqara-s1-plus/tools/`)

The repo-wide rules are in [`../../../AGENTS.md`](../../../AGENTS.md). This is the part of the repo
that can brick a panel, so read [`../../../docs/research/bringup.md`](../../../docs/research/bringup.md)
before you change the boot path. The tools every frame shares are in [`tools/`](../../../tools/AGENTS.md).

## Map

| Path | What | Notes |
|---|---|---|
| `fel/` | `build-uboot.sh`, `fel-boot.sh`, the board defconfig and DTS, patches against mainline U-Boot | RAM only: nothing is written to eMMC |
| `fel/fastboot-usb.py` | The stock U-Boot's fastboot (`1f3a:1010`) over pyusb: `getvar`, a RAM `boot` and a plain `reboot`, nothing else (#139) | Refuses flash, erase, oem and the rest. Tests: `fel/test/` |
| `fel/wrap-ram-boot.py` | Host only: wraps the panel's `boot` as a uImage the stock fastboot `boot` can run from RAM (#139, plans D–F: `--canary` spins at the entry, `--stop-os` stops bootm after LOADOS) | Its output holds the panel's command line: keep it with the backup. Tests: `fel/test/` |
| `fel/uboot/patches/0001` | A133 DDR4 controller setup matching boot0 (MR0 is the actual fix) | MR0 was sent upstream on 2026-11-11; drop that hunk once it lands |
| `fel/uboot/patches/0002` | fastboot `upload`, for reading partitions back (`fastboot get_staged`) | |
| `install/` | `fel-install.sh` (FEL → backup → patch → flash → verify), `fb-read-partition.sh`, the `--undo` path; `install-churn.py`: one row per kiosk install or force-stop from a saved logcat (#248) | Has off-device tests in `install/test/`; `install-churn.py` reads a file only |
| `root/` | The S1 frame config (`glassworks_frame.sh`), `glassworks.rc` init slots, `glassworks_netwatch.sh` (Wi-Fi and Android 10's ActivityManager loop from #248), bundle key (`glassworks_bundle.pub`), and `build-verify.sh` wrapper (calling `frame-agent/verify/build.sh` for `armhf` `s1kiosk_verify`). Shared loader, update, firstboot, and verifier sources live in [`frame-agent/`](../../../frame-agent/README.md). `s1kiosk_bundle.sh` is the 0.4.3 images' radio bundle service, kept for one release (#528); `glassworks_bootwriter.sh` (shipped in the radio bundle's `bootwriter/`, staged by `bootwriter-files.sh`) puts the loader into a 0.4.3 panel's own boot image over the air (#139 route 2); its keys mode (shipped in the frame bundle's `bootwriter/`, started by the frame agent) moves a loader image to the hybrid verifier and keyring (#1430, [loader-keys-upgrade.md](../research/loader-keys-upgrade.md)), with `patch-ramdisk.sh`, the patch `patch-boot-magisk.sh` runs too | Runs as root under permissive SELinux. netwatch may kill `system_server` (a framework restart), at most once per 10 min |
| `radio/` | The S1 frame agent `glassworks_agent.sh` (contract v5, built on [`frame-agent/glassworks_agent_lib.sh`](../../../frame-agent/glassworks_agent_lib.sh) with S1 radio modes, firewall, radio firmware, Aqara egress block, and `adbd` key check), the otbr/zigbeed builds, and `frame-bundle.sh` (calling `frame-agent/make-bundle.py`). `s1kiosk_radio.sh` is 0.4.3's helper v4, kept for that old bundle | Tests: `radio/test/run.sh` |
| `install.sh`, `debloat/` | The CLI installer over adb (`--undo` puts the panel back), and the debloat script it runs | Tests: `install/test/install-tests.sh` |
| `bracket/` | The wall base emulator and the proof script | |

## The root side

- Scripts run under **`/system/bin/sh` on Android 10, which is mksh with toybox**, not bash and not
  busybox. No arrays, no `[[ ]]`, no GNU flags. `radio/test/run.sh` runs them under mksh in a 32-bit
  ARM container. Add a case there for every behaviour you change.
- **Threat model:** SELinux is permissive, so any app may set properties or start init services.
  Services take no input except files owned by the kiosk's uid, which they check. They don't follow
  symlinks (`glassworks_verify --copy`), and they report through `sys.glassworks.*.status`. Don't add an
  input path that skips those checks. Read [`../research/root.md`](../research/root.md) first.
- Frame agent fixes reach panels in a **signed bundle**, not by reflashing `boot`. Which bundle depends on
  the panel's boot image: a frame-loader image (S1 frame 1.0.0 on) takes only the **frame bundle**
  (the frame release in `release.yml`); a 0.4.3 image takes only the old **radio bundle** (`s1kiosk_radio.sh`, shipped in the
  APK by `release.yml`), until those images are gone (#528). A fix that 0.4.3 panels need goes into
  `s1kiosk_radio.sh` too. A change that needs a new boot image is a much bigger deal, because every user
  reruns the installer. Say which of these your change needs.
- `.rc` and service changes must be tested on a real panel. Off-device tests can't see init.

## FEL and fastboot gotchas

- FEL: hold the PCB button while plugging in USB-C, and keep holding for about 10 s. The screen
  stays black. Check with `sunxi-fel ver` (SoC `0x1855`).
- Boot with `NO_BL31=1 fel/fel-boot.sh <build-dir>`. **Don't use `sunxi-fel uboot`.** At 408 MHz
  the boot ROM's USB is too slow for large transfers and they hit its 10 s timeout. The
  script uploads in 64 KiB chunks and starts the CPU with `reset64`.
- **`unset ANDROID_SERIAL` before running `fastboot`.** fastboot honours it, and our U-Boot's serial
  is not the panel's adb serial.
- Each `fastboot oem run:<cmd>` must fit in 64 bytes, hence the short env names (`$s`, `$n`).
- The fastboot buffer is 512 MiB at `0x50000000`, so `super` can't be read in one go. eMMC is
  `mmc 1` in our U-Boot, but `mmc 2` / `mmcblk0` in the stock BSP.
- `ENV_IS_NOWHERE` is set on purpose: `saveenv` must never write the panel's Android `env` partition.
- `build-uboot.sh` builds in an arm64 Ubuntu container, because U-Boot's host tools don't build
  cleanly on macOS.
- Unplug and replug without the button to get back to Android.
- **The stock U-Boot's fastboot** (reached with `adb reboot bootloader`) is Allwinner's BSP one, not
  ours: use `fel/fastboot-usb.py`, not the `fastboot` CLI. On macOS the CLI clears the bulk pipes,
  which the stock U-Boot ignores, so the two sides lose data-toggle sync and a `download` can hang.
  Its `product` answer is the panel's serial. Details in
  [`frame-loader.md`](../research/frame-loader.md#what-we-tried).

## Testing on the panel

- Keep backups outside the repo, with a `SHA256SUMS` file. `fel-install.sh --undo` refuses a backup
  whose `boot` is already patched, so always keep the first install's backup.
- Root on a dev panel: either a dev boot image (`DEV_SU_HOURS`), or a time-limited Magisk policy for
  uid 2000 (in `root.md`). Revoke it before the panel goes to anyone else.
- Put the panel back the way you found it (radio mode, app version, dev overrides), or say in the
  PR what you left behind.
