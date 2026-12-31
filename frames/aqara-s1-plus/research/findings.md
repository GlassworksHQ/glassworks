---
topic: boot
evidence: verified
---

# Findings

Everything below is from the stock firmware on a retail unit, via the debug UART console.

## Root

```
console:/ $ su 0 id
uid=0(root) gid=0(root) groups=0(root),1007(log),3009(readproc) context=u:r:su:s0
```

- AOSP `su` ships at `/system/xbin/su`. **Syntax is `su 0 <cmd>`** (not `su -c`).
- `ro.build.type = user`, `ro.secure = 1`, `ro.debuggable = 0` — but `su` is present anyway (engineering/`test-keys` build).

## SELinux

```
console:/ $ cat /sys/fs/selinux/enforce
0        # permissive
```

AVC denials are logged but not blocked. This removes a major obstacle to modifying the running system.

## Secure boot / verified boot

From the boot log:

```
[01.165]secure enable bit: 0
[01.329]tool did not set rotpk burn flag, skip rotpk burn
[01.342]no secure os for keybox operation
```

- **Secure boot disabled**, ROTPK not fused → the BROM/U-Boot will run unsigned bootloaders and images.
- **FEL is unauthenticated** — `sunxi-fel` talks to the BROM with no signature challenge.

### AVB

U-Boot parses `vbmeta` for `boot`, `system`, `vendor` (`magic = AVB0`, `avbtool 1.1.0`, `flag = 0`). AVB is present but, with secure boot off, it is **not hardware-enforced** — it can be disabled via the vbmeta "verification disabled" flag, or the chain re-signed with your own key, and flashed over FEL/fastboot.

## Bootloader

```
U-Boot 2018.05 (Dec 02 2025 ...) Allwinner Technology
```

- `Hit any key to stop autoboot: 0` — interruptible to a U-Boot shell.
- `usb burn from boot` / `do_burn_from_boot usb` — U-Boot probes USB for fastboot/burn mode at boot.
- `device_unlock` and `fastboot_status_flag` live in Allwinner "secure storage" (found empty on this unit).

## Storage / partitions

- eMMC: **MMC 5.1, ~7456 MB, 8-bit, HS400**, on controller **mmc 2** → `/dev/mmcblk0*`.
- `boot` partition: start `0x2a000`, size `0x10000` (512-byte sectors).
- `pstore` → `/dev/mmcblk0p17`.
- `dtbo` partition present (start `0x4c2000`). `userdata` is the usual large final partition.
- `/dev/block/by-name/`: `bootloader` (p1), `env` (p2), `boot` (p3), `super` (p4, dynamic system/vendor/product), `misc` (p5), `recovery` (p6), `cache` (p7), `metadata` (p11), `private` (p12), `frp` (p13), `media_data` (p16), `pstore` (p17), `lumi` (p18), `UDISK` = `/data` (p19); plus `dtbo`, `vbmeta*`, `empty`.

## USB / ADB

- `sys.usb.config = mtp`, `persist.sys.usb.config = none` by default (why plain `adb` isn't exposed on USB out of the box).
- `ro.adb.secure = 1`, but adbd doesn't enforce it. Aqara's adbd writes `false` over `auth_required` right after reading the property (`adbd_main` 0x20d0, read), and on 2026-11-28 adbd's own log showed a TCP connection go straight from transport to shell, with no auth step, no request to Android and no dialog ([adb-keys.md](adb-keys.md)). Turning adb on, over USB or TCP (`service.adb.tcp.port`), opens a shell to anyone who can reach it.

## Implications for the project

Because secure boot is off, FEL is open, SELinux is permissive, and root is available, we can:

1. Boot our own DRAM-correct U-Boot entirely in **RAM** via FEL (no eMMC writes).
2. Use that U-Boot's **fastboot** to `fastboot boot` a one-time provisioning image.
3. Provision Home Assistant as the kiosk launcher from that image — persisting in `/data` like a normal install, with nothing permanently reflashed.

> Device-unique values (serial, MAC, SID, vbmeta hash) are intentionally omitted from this repo.

## Bootloader USB entry points (stock U-Boot 2018.05, read from the binary)

The stock boot package (`sunxi-package` at eMMC sector 32800) and `env` partition were dumped read-only
and are backed up outside the repo. Strings in the binary show these USB paths:

- **`usb burn from boot`** runs on every boot (`delay time 0`, then `usb prepare/sof/probe/setup ok`,
  `exit usb burn from boot`, `next work 1` = `SUNXI_UPDATE_NEXT_ACTION_NULL`). Its other exit path is
  `out of usb burn from boot: not need burn key`. It appears to be a **key-burning** hook (PC tool burns
  MAC/serials into secure storage) rather than a general entry point. Protocol strings: `sunxi pburn`,
  `SUNXI_USB_PBURN_EXIT`, `pburn [mode]`.
- **efex** (Allwinner's in-U-Boot USB flashing mode, as used by PhoenixSuit / LiveSuit): reached via the
  `misc` partition (`[boot efex] set misc : boot efex` → `## jump to efex ...` → `run usb efex`), magic
  `AWUSBFEX`. Writing a `boot-efex` bootloader message into `misc` requires root on a running panel.
- **fastboot**: `boot_fastboot=fastboot` in env; `FAIL:secure mode,fastboot limited used` only in secure
  mode (off here).
- Also present: `[boot recovery]`, `[boot factory] ... wipe data`, `[ir sysrecovery]` misc commands.

The environment has no burn-delay or USB-update variable, so `delay time` is set elsewhere
(device-tree / sys_config or secure storage). Under investigation.

### Verdict: no-button USB entry is not practical (source-confirmed)

Allwinner BSP U-Boot 2018.05 source (`LubanCat/u-boot-allwinner` v2018.07, the shared BSP) was read
to settle this:

- The panel opens a USB gadget at every power-on because **`burn_key=1`** is set (vendor enabled
  key-burning) and secure storage has no `key_burned_flag`. VID/PID `1f3a:efe8`, product
  "USB Mass Storage", USB Mass-Storage Bulk-Only transport.
- It is a **key-burning tool**, not a general entry point. Vendor SCSI opcodes `0xf0` (burn/read/erase
  keys to secure storage; sub-9 reboot, sub-10 erase misc → Android recovery), `0xf3` (raw read/write of
  the `private` partition only). **No fastboot, no arbitrary partition flashing.** FEL (`0xf8` sub-2)
  only exists when `auto_fel=1` in the device tree — it is **not** set here.
- The host wait window is **~300 ms to enumerate + ~400 ms for the first command**, and `delay time 0`
  (the burn path) is a compile-time constant, not configurable without rebuilding U-Boot.
- **macOS (and any host without custom software) cannot drive it**: it enumerates the gadget as a USB
  disk and sends only standard SCSI, never the `0xf0` handshake, so U-Boot prints
  `have no handshake` → `exit usb burn from boot` → normal boot (exactly our log).
- **No open-source tool speaks this protocol.** `sunxi-fel`/`xfel` speak BROM-FEL, a different protocol
  reachable only via the FEL button / unbootable media.

Other no-button paths (`reboot efex`, RTC FEL flag, `boot-recovery`/`boot-efex` in `misc`, `auto_fel=1`)
all need **on-device root or a DT reflash first** — which on a sealed panel needs the FEL button anyway.

**Conclusion: the FEL button (hold PCB button + power) stays the entry point for a fresh panel.** No
soldering, no Aqara app/account — but the back cover must be opened once. A button-free USB installer
is not feasible on this firmware without custom host software for a mode that still can't flash the
system.

## `misc` BCB `command` field (2026-12-28)

Checked to decide when a bootloader command is waiting in `misc` before Undo ("Keep your settings")
or Install writes anything (#5189).

- **Allwinner BSP U-Boot (`LubanCat/u-boot-allwinner`, `board/sunxi/board_helper.c` lines 527–624,
  `include/android_misc.h`)** (`read` — matched against the S1 stock binary strings in
  [frame-loader.md](frame-loader.md) lines 100–104 and the serial boot log in
  [boot-log.md](boot-log.md) line 66 printing `misc partition found`):
  - `sunxi_get_bootcmd_from_misc()` reads 2048 bytes (`2048 / 512` = 4 sectors) from offset 0 of
    `misc` into `struct bootloader_message` (`command[32]`, `status[32]`, `recovery[1024]`).
  - **Only `command` (bytes 0–31) chooses `misc_mode`**, via C `strstr()` in this order:
    1. `"efex"` → `SUNXI_EFEX_CMD_FLAG` (`sunxi_board_run_fel()`)
    2. `"sysrecovery"` → `SUNXI_SYS_RECOVERY_FLAG` (`sprite_test` / `run sysrecovery`)
    3. `"recovery"` → `SUNXI_BOOT_RECOVERY_FLAG` (`boot_recovery`, e.g. `"boot-recovery"`)
    4. `"bootloader"` → `SUNXI_FASTBOOT_FLAG` (`boot_fastboot`, e.g. `"bootloader"`, `"bootonce-bootloader"`)
    5. `"uboot"` → `SUNXI_UBOOT_FLAG` (`sunxi_set_uboot_shell(1)`)
    6. Anything else → `misc_mode = 0` (normal boot).
  - Whenever `recovery` does not contain `"update_package"` (which includes `--wipe_data`), lines
    566–572 clear **only** `misc_message->command` to `0x00` and write `misc` back for **every**
    `command` — including unknown or empty ones — not only when U-Boot starts recovery. Leftover
    bytes in `status`, `recovery`, `stage`, or `reserved` do not trigger recovery once `command` is
    empty, and in this U-Boot an unknown command does nothing and is gone after one normal start.
- **Empty / unwritten `command` field (`read`, `untested` on live S1 with all-`0xFF`):**
  - **All `0x00` / NUL-started (`command[0] == 0x00`):** empty C string `""`; every `strstr()` call
    stops at byte 0 and returns `NULL` (`misc_mode = 0`). Confirmed as the resting state on the
    reference S1 Plus `misc` backup ([frame-loader.md](frame-loader.md) line 111: bytes 0–2047 are
    all `0x00`).
  - **All `0xFF` (erased/unwritten flash):** contains none of the ASCII substrings above, so U-Boot
    takes `misc_mode = 0` and starts normally, and Android recovery never runs. (AOSP
    `android-10.0.0_r41` `bootable/recovery/recovery_main.cpp` `get_args` only checks
    `boot.command[0] != 0` and does not treat `0xFF` as empty.)
- **Implication for Kiln (`kiln-core/src/wipe.ts` `assertNoPendingReset`):** only bytes 0–31 decide.
  `command[0] === 0x00` or all 32 bytes equal to `0xFF` count as nothing waiting; any other `command`
  stops Keep and Install before any write or restart (identifying byte-exact `wipeMessage()` as
  Kiln's own waiting factory reset and everything else as an unknown waiting request). Kiln keeps
  stopping on any unrecognized command even though `LubanCat/u-boot-allwinner` ignores and clears it,
  because that repository is a similar Allwinner BSP U-Boot rather than the exact source of Aqara's
  stock U-Boot binary on this panel. Live-panel verification with an interrupted factory reset and
  an all-`0xFF` `misc` is `untested`.
- **A factory reset cut off before recovery takes it (2026-12-31, `read`; nobody has seen it on a panel):** that U-Boot clears
  `command` in the lines above and only then starts recovery (`sunxi_set_bootcmd()`). AOSP's `get_args`
  (`android-10.0.0_r1`, `recovery_main.cpp`) writes `boot-recovery` and its arguments back once it runs. If the power
  goes in between, `command` is empty and `recovery\n--wipe_data\n` is still there: the panel starts normally, without
  the reset. Whether Aqara's own U-Boot keeps this order isn't known.
- **Implication for the factory reset (`wipe.ts` `checkWipe`, #5408):** it overwrites the message, so it asks for more than
  Keep and Install. `command` is all `0x00` or all `0xFF`, and `recovery` is empty, all `0xFF` or exactly Kiln's own text;
  `status`, `stage` and `reserved` don't count. Anything else is refused with nothing written, also someone else's
  `recovery` text without a command: it starts nothing, but it isn't Kiln's to erase. On a real S1: `untested`.
