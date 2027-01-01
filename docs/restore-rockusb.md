# Restore a Rockchip panel by hand

Use this guide to restore stock boot software on a Rockchip (RockUSB) panel with `rkdeveloptool` when [Kiln](https://kiln.glassworks.dev) cannot help.

> [!IMPORTANT]
> **Nobody has run this full manual restore sequence end to end by hand.** Individual commands below are marked **`verified`**, **`read`**, or **`untested`** (using the definitions in [the research template](research/TEMPLATE.md)):
> - **`verified`** — ran on that panel, with `rkdeveloptool`, on its **stock** Loader, with a log line in this repository.
> - **`read`** — confirmed from disassembled U-Boot or source in this repository, not run directly under the stock Loader.
> - **`untested`** — matches the addresses and protocol in our code, or ran only under Kiln's temporary loader / WebUSB rather than `rkdeveloptool` with the stock Loader.
>
> Take your time and double-check every address against your panel's section before running a write command. If anything looks wrong or a step fails, stop and [open an issue](https://github.com/GlassworksHQ/glassworks/issues)—your backup stays safe.

## When to use this instead of Undo in Kiln

Try **Undo** in [Kiln](https://kiln.glassworks.dev) (Chrome or Edge) first. Kiln checks your backup automatically, temporarily lifts the 32 MiB read wall so it can verify every byte of `boot` after writing, restores the stock loader, and works even when Android will not start (click **Panel won't start? Skip this** on the *Remove Glassworks* step).

Use this manual guide when:

- Kiln cannot run on your computer (for example, no Chrome or Edge, or WebUSB is blocked).
- An install or Undo stopped partway and you want to restore the saved images directly with `rkdeveloptool`.

> [!WARNING]
> **If Kiln refused your backup file, do not write it by hand.** Kiln refuses backups that are damaged, already patched, incomplete, or from another panel. Look for the backup `.zip` taken before Glassworks was installed on the firmware the panel runs now (usually your first), or [open an issue](https://github.com/GlassworksHQ/glassworks/issues).

## Jump to your panel

Each panel has its own section with only its own addresses and commands, so you do not have to pick a row out of a multi-panel table:

- [Shelly Wall Display XL](#shelly-wall-display-xl)
- [Shelly Wall Display X1i](#shelly-wall-display-x1i)
- [Shelly Wall Display X2i](#shelly-wall-display-x2i)
- [SONOFF NSPanel Pro 120](#sonoff-nspanel-pro-120)
- [SONOFF NSPanel Pro (Gen 2)](#sonoff-nspanel-pro-gen2)
- [Dahua VTH5341G-W](#dahua-vth5341g)

## What you need

- **Your stock backup `.zip`** — taken before Glassworks was installed on the firmware the panel runs now (usually your first; `"bootWasPatched": false` in `backup.json`).
- **A reliable USB data cable** plugged directly into your computer (for the Shelly panels, a **USB-C to USB-A** data cable—USB-C to USB-C cables do not connect).
- **`rkdeveloptool`** installed on your computer:

| Operating system | `rkdeveloptool` and USB setup |
|---|---|
| **macOS** | Install `rkdeveloptool` (for example with Homebrew or from `rockchip-linux/rkdeveloptool`). No extra driver is needed. Run `adb kill-server` first so nothing else holds the USB device. |
| **Linux** | Install `rkdeveloptool` from your distribution or build it from `rockchip-linux/rkdeveloptool`. Add the one-time udev rule linked in your panel's section, reload udev, and run `adb kill-server`. |
| **Windows** | Use a `libusb` build of `rkdeveloptool.exe` (for example from MSYS2) with **WinUSB** bound to your panel's Loader USB ID in [Zadig](https://zadig.akeo.ie/)—the same WinUSB driver Kiln uses (see the Zadig steps in your panel's README). Switching to WinUSB stops Rockchip's `RKDevTool` GUI from seeing the panel until you roll the driver back in Device Manager. |

## What to never write

> [!CAUTION]
> Write **only** the partition(s) listed in your panel's section below, at those exact addresses:
>
> - **Never write `idbloader` (LBA `64`) or the partition table (`gpt.img` at LBA `0`).**
> - **Never write U-Boot Copy B (LBA `20480` / `0x5000`).** Copy B stays untouched as the bootloader's stock fallback.
> - **Never write the 4 MiB `uboot.img` file over Copy A (LBA `16384`).** That overwrites both copies at once. Write only the 2 MiB `uboot_a.img` file, and only on the five panels whose section lists `uboot_a`—never on the Dahua VTH5341G-W.
> - **Never write `trust`, `vbmeta`, `misc`, `recovery`, `resource`, `kernel`, `dtbo`, `super`, `userdata`, or unit-unique partitions (`security`, `frp`, `keypart`, `STSN`, `stback`, `smatek`, `dhstorage`, `baseparameter`).**
> - **Never run `rkdeveloptool rd 3` (warm MaskROM).** It wedged USB on the Shelly Wall Display XL (and was not attempted on the other Shelly or SONOFF panels), and on the Dahua VTH5341G-W it leaves DRAM initialized so a second MaskROM load hangs.

## Step 1 · Unpack and check your backup

Do these checks on your computer before touching the panel. Run one command at a time.

### 1. Unpack the backup `.zip`

**macOS / Linux** (`untested`):

```sh
unzip <your-backup>.zip
cd <your-backup-folder>
```

**Windows (PowerShell)** (`untested`):

```powershell
Expand-Archive -Path <your-backup>.zip -DestinationPath .
Set-Location <your-backup-folder>
```

### 2. Verify `SHA256SUMS`

Kiln backups contain `SHA256SUMS` and the saved `.img` files; newer backups also include `backup.json`. Verify every hash before continuing:

**macOS** (`untested`):

```sh
shasum -a 256 -c SHA256SUMS
```

**Linux** (`untested`):

```sh
sha256sum -c SHA256SUMS
```

**Windows (PowerShell)** (`untested` on a real panel backup; tested locally on a synthetic `SHA256SUMS`):

```powershell
Get-Content SHA256SUMS | Where-Object { $_ -match '\S' } | ForEach-Object {
  $want, $file = $_ -split '\s+', 2
  $got = (Get-FileHash -Algorithm SHA256 -LiteralPath $file).Hash.ToLowerInvariant()
  if ($got -ne $want.ToLowerInvariant()) { throw "MISMATCH: $file" }
  Write-Output "${file}: OK"
}
```

**Stop here if any file reports a mismatch or is missing.** A damaged image must never be written to flash.

### 3. Confirm the backup belongs to this panel

Check four things before connecting the panel:

1. **Folder name:** It must start with your panel's backup prefix (listed in your panel's section below, such as `shelly-xl-backup-` or `nspanel-pro-120-backup-`). Never use a diagnostic archive (`-diagnostic-`) or a backup from a different model—some panels share the same chip and partition layout, so a wrong backup can silently replace the wrong device's boot image.
2. **Original software (`backup.json`):** Open `backup.json` and check that `"bootWasPatched"` is `false`. If it is `true`, find the backup taken before Glassworks was installed on the firmware the panel runs now (usually your first). Older backups have no `backup.json`: without it you cannot tell by hand whether `boot` was already patched, so use Kiln's Undo or [open an issue](https://github.com/GlassworksHQ/glassworks/issues) instead.
3. **File sizes:** Confirm the exact byte size of each file you plan to write against the table in your panel's section below.
4. **Same firmware version:** If the maker's firmware was updated after this backup was taken, do not write it—use a later backup taken on the firmware the panel runs now with `"bootWasPatched": false`. If there is not one or you cannot tell, stop and [open an issue](https://github.com/GlassworksHQ/glassworks/issues).

## Step 2 · Enter Loader and confirm the panel

Close any open Kiln browser tabs and stop `adb` (`adb kill-server`) so nothing else holds the USB connection. Then enter RockUSB Loader using the instructions in your panel's section below.

Once the panel is connected in Loader (screen dark), run these **read-only** checks before writing anything:

```sh
rkdeveloptool ld
rkdeveloptool rci
rkdeveloptool ppt
```

Confirm all three before you write a single byte:

1. **`rkdeveloptool ld`** lists one device in **`Loader`** mode (not `Maskrom`) with your panel's USB ID.
2. **`rkdeveloptool rci`** prints 16 raw hex bytes, not a chip name—its **first four bytes** are the chip ID in reverse ASCII order (for example, `36 32 33 33` decodes backwards from ASCII `6`, `2`, `3`, `3` to `3326`). Check the first four bytes against your panel's section. Where `rci` has not been logged with `rkdeveloptool` on that panel, `ppt` is the deciding check; if `rci` prints something unexpected, stop and ask before writing.
3. **`rkdeveloptool ppt`** prints each partition's start LBA as **eight hexadecimal digits without `0x`** (for example, `01  00004000  uboot`). Check `boot`, the next partition (`recovery`, which confirms `boot` has the expected size), and `uboot` (on the five two-copy panels) against the exact 8-digit hex addresses listed in your panel's section.

**If `ld` does not show `Loader`, `ppt` disagrees, or `rci` looks unexpected, stop immediately.** Nothing has been written.

## About the 32 MiB read wall (`0xCC` filler)

On five of these panels (**Shelly Wall Display XL, X1i, X2i** and **SONOFF NSPanel Pro 120 and Gen 2**), the **stock** U-Boot Loader caps RockUSB reads at **LBA `65536` (`0x10000`, 32 MiB)**. Any read at or past 32 MiB succeeds with no error, **but returns repeating `0xCC` filler bytes instead of what is on flash.**

Before writing `boot.img`, you can check read-only whether the stock read wall is active right now:

```sh
rkdeveloptool rl 65536 16 probe_over32m.bin
```

Inspect the first 64 bytes:

- **macOS / Linux:** `xxd -l 64 probe_over32m.bin`
- **Windows (PowerShell):** `Format-Hex -LiteralPath probe_over32m.bin | Select-Object -First 4`

What the bytes tell you:

- **Not all `cc` (real code/data):** Kiln's temporary loader is still running in U-Boot Copy A (for example, because an earlier Kiln run stopped before restoring Copy A). Write `boot.img` **first**, read all of `boot` back and confirm its full SHA-256 matches `SHA256SUMS`, and **only then** write `uboot_a.img` to restore the stock loader.
- **All `cc` (`cc cc cc cc …`):** The stock loader is running.
  - On **Shelly XL, X1i, X2i, and SONOFF NSPanel Pro (Gen 2)**, `boot` starts at 25 MiB (LBA `51200`) and spans 40 MiB, so only its **first 7 MiB** (`14336` sectors, `7,340,032` bytes) sits below 32 MiB. You can read back and verify those first 7 MiB, which confirms the `ANDROID!` header and the start of the kernel landed at the right address, **but there is no proven way to read back the remaining 33 MiB of `boot` with `rkdeveloptool` under the stock loader alone.** Do not try to patch U-Boot by hand just to read `boot` back; if you want a full byte-for-byte read-back of `boot`, use **Kiln's Undo** instead.
  - On **SONOFF NSPanel Pro 120**, `boot` starts at 68 MiB (LBA `139264`), completely past the 32 MiB wall. **There is no proven way to read back any part of `boot` with `rkdeveloptool` under the stock loader alone.** Use **Kiln's Undo** whenever possible so `boot` is read back whole; if you must flash by hand under the stock loader, check that the `boot.img` write exits with status `0` and verify `uboot_a` and Copy B read back byte-for-byte.
- **Dahua VTH5341G-W** is different: its stock U-Boot Loader has **no 32 MiB read wall**, so reading back all 32 MiB of `boot` works directly in stock Loader.

U-Boot Copy A (LBA `16384`, 8–10 MiB) and Copy B (LBA `20480`, 10–12 MiB) always sit well below 32 MiB, so reading back and checking both U-Boot copies always works.

## Comparing read-back files

Use the command for your operating system wherever a panel section asks you to compare a read-back file against the backup file:

- **macOS / Linux (whole file):**
  ```sh
  cmp -s uboot_a.img check_uboot_a.img && echo "MATCH" || echo "MISMATCH"
  ```
- **Windows (PowerShell, whole file):**
  ```powershell
  (Get-FileHash -Algorithm SHA256 -LiteralPath uboot_a.img).Hash -eq (Get-FileHash -Algorithm SHA256 -LiteralPath check_uboot_a.img).Hash
  ```
  (Must print `True`.)
- **macOS (first 7 MiB of `boot.img` below the 32 MiB wall):**
  ```sh
  head -c 7340032 boot.img | shasum -a 256
  shasum -a 256 check_boot_head.img
  ```
- **Linux (first 7 MiB of `boot.img` below the 32 MiB wall):**
  ```sh
  head -c 7340032 boot.img | sha256sum
  sha256sum check_boot_head.img
  ```
- **Windows (PowerShell, first 7 MiB of `boot.img` below the 32 MiB wall):**
  ```powershell
  $fs = [System.IO.File]::OpenRead((Resolve-Path boot.img).Path)
  $br = New-Object System.IO.BinaryReader($fs)
  $head = $br.ReadBytes(7340032)
  $br.Close()
  $want = [System.BitConverter]::ToString([System.Security.Cryptography.SHA256]::Create().ComputeHash($head)).Replace('-', '').ToLowerInvariant()
  $got = (Get-FileHash -Algorithm SHA256 -LiteralPath check_boot_head.img).Hash.ToLowerInvariant()
  $want -eq $got
  ```
  (Must print `True`.)

## If a step fails

- **Do not restart the panel** (`rkdeveloptool rd`) and do not unplug it while a write is running.
- If a write fails or a read-back does not match, leave the panel in Loader (or re-enter Loader if USB disconnected), switch to a direct USB-A port or a different data cable, and run that single write command again. On the five panels with a two-copy U-Boot, Copy B (LBA `20480`) is never written and remains stock as the bootloader's fallback.
- **Keep your backup `.zip` untouched**, copy the terminal output (removing any device serial numbers or MAC addresses), and [open an issue](https://github.com/GlassworksHQ/glassworks/issues).

## After restoring

Writing `boot.img` (and `uboot_a.img`) restores the panel's boot software without touching `/data` (your apps and settings). Once the panel starts stock Android again:

- If you restored directly in Loader without running *Remove Glassworks* first, Glassworks may still be installed or set as the home screen. Removing Glassworks cleanly—re-enabling the stock launcher, and on **SONOFF NSPanel Pro 120 / Gen 2** switching the Zigbee radio back to stock NCP firmware if Thread or Zigbee router had been active—needs **Undo** in Kiln on another computer with Chrome or Edge. There is no rush: the panel can wait until you have access to a computer that can run Kiln.
- **Shelly Wall Display XL, X1i, and X2i:** Never factory-reset through Android Recovery (`misc`). Wiping `/data` outside Shelly's settings deletes `shellyCloudDeviceKey` and leaves Shelly's launcher stuck on its factory provisioning prompt. To start fresh, use **Factory reset** inside Shelly's own settings instead.

---

<a id="shelly-wall-display-xl"></a>
## Shelly Wall Display XL

- **Backup folder prefix:** `shelly-xl-backup-`
- **USB Loader ID (`ld`):** `2207:350a` (`Loader`)
- **Chip bytes (`rci`):** expected first four bytes `36 36 35 33` (`3566`) or `38 36 35 33` (`3568`) — **derived** from `readChipInfo` (not logged with `rkdeveloptool` on this panel); `ppt` is the deciding check, and an unexpected `rci` means stop and ask
- **Partition table (`ppt`):** look for `00004000` (`uboot`), `0000c800` (`boot`), and `00020800` (`recovery`)
- **Enter Loader:** Detach the panel from its wall base, unplug USB-C, hold the **top end of the upper bezel button** (by the top LED) while plugging in a **USB-C to USB-A** data cable, and let go after ~2 seconds (screen stays dark). Full setup, Zadig/udev rules, and troubleshooting: [Shelly Wall Display XL README](../frames/shelly-wall-display-xl/README.md#one-time-setup-for-your-computer).

Complete [Step 1](#step-1--unpack-and-check-your-backup) and [Step 2](#step-2--enter-loader-and-confirm-the-panel) first (`ld` and `ppt` are **`verified`** on stock Loader; `rci` is **`untested`**). Then write **only** these two parts, in this order:

| Part | File | Start LBA | Sectors | Size |
|---|---|---|---:|---:|
| `boot` | `boot.img` | `51200` (`0xc800`) | `81920` | 40 MiB (`41,943,040` bytes) |
| `uboot_a` | `uboot_a.img` | `16384` (`0x4000`) | `4096` | 2 MiB (`2,097,152` bytes) |

Run one command at a time:

1. **Read U-Boot Copy B and confirm your backup matches this panel** (`verified` on stock Loader):
   ```sh
   rkdeveloptool rl 20480 4096 check_uboot_b_before.img
   ```
   Compare `check_uboot_b_before.img` against `uboot_a.img` (whole file; see [Comparing read-back files](#comparing-read-back-files)). **If they differ, stop immediately—nothing has been written.** Your backup's loader does not match the stock Copy B on this panel.
2. **Check whether the 32 MiB read wall is active** (`verified` on stock Loader):
   ```sh
   rkdeveloptool rl 65536 16 probe_over32m.bin
   ```
3. **Write `boot.img`** (`read` on stock Loader — U-Boot disassembly confirms no write limit at `blk_dwrite`; `wl 51200` itself ran under Kiln's unlocked loader):
   ```sh
   rkdeveloptool wl 51200 boot.img
   ```
4. **Read back `boot` and compare:**
   - **If `probe_over32m.bin` was NOT all `0xCC` (temporary loader still active)** (`untested` on stock Loader; ran in the unlocked loader):
     ```sh
     rkdeveloptool rl 51200 81920 check_boot.img
     ```
     Compare `check_boot.img` against `boot.img` (whole file).
   - **If `probe_over32m.bin` WAS all `0xCC` (stock loader active)** (`verified` on stock Loader):
     ```sh
     rkdeveloptool rl 51200 14336 check_boot_head.img
     ```
     Compare `check_boot_head.img` against the first `7,340,032` bytes of `boot.img` (see [Comparing read-back files](#comparing-read-back-files)). Remember this checks only the first 7 MiB of `boot`; see [About the 32 MiB read wall](#about-the-32-mib-read-wall-0xcc-filler).
5. **Read U-Boot Copy A and check whether it needs writing at all** (`verified` on stock Loader):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a_before.img
   ```
   Compare `check_uboot_a_before.img` against `uboot_a.img` (whole file). **If they match, Copy A is already the stock loader: skip steps 6 and 7 and go on to step 8.** If they differ, continue with step 6.
6. **Write `uboot_a.img` (Copy A only — never `uboot.img`)** (`verified` on stock Loader with another image; writing the stock copy back ran under the temporary loader):
   ```sh
   rkdeveloptool wl 16384 uboot_a.img
   ```
7. **Read back both U-Boot copies and compare both against `uboot_a.img`** (`verified` on stock Loader):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a.img
   rkdeveloptool rl 20480 4096 check_uboot_b.img
   ```
   Both `check_uboot_a.img` and `check_uboot_b.img` must match `uboot_a.img` byte-for-byte. If either differs, stop—see [If a step fails](#if-a-step-fails).
8. **Restart into stock Android** (`untested` on stock Loader; ran in unlocked loader):
   ```sh
   rkdeveloptool rd
   ```
   *(If the panel restarts as soon as the 10.1-inch screen lights up, put it on its powered wall base and leave USB-C connected. A powered 5 V / 3 A USB hub works too.)*

---

<a id="shelly-wall-display-x1i"></a>
## Shelly Wall Display X1i

- **Backup folder prefix:** `shelly-x1i-backup-`
- **USB Loader ID (`ld`):** `2207:330d` (`Loader`)
- **Chip bytes (`rci`):** first four bytes `36 32 33 33` (reverse ASCII `3326` = RK3326-S; **`verified`** on stock Loader)
- **Partition table (`ppt`):** look for `00004000` (`uboot`), `0000c800` (`boot`), and `00020800` (`recovery`)
- **Enter Loader:** Detach the display from its power base, unplug USB-C, hold the **rear pinhole button** (just above the crossed-out bin icon) while plugging in a **USB-C to USB-A** data cable, and let go after ~2 seconds (screen stays dark). Full setup, Zadig/udev rules, and troubleshooting: [Shelly Wall Display X1i README](../frames/shelly-wall-display-x1i/README.md#one-time-setup-for-your-computer).

Complete [Step 1](#step-1--unpack-and-check-your-backup) and [Step 2](#step-2--enter-loader-and-confirm-the-panel) first (`rci` and `ppt` are **`verified`** on stock Loader; `ld` is **`untested`**). Then write **only** these two parts, in this order:

| Part | File | Start LBA | Sectors | Size |
|---|---|---|---:|---:|
| `boot` | `boot.img` | `51200` (`0xc800`) | `81920` | 40 MiB (`41,943,040` bytes) |
| `uboot_a` | `uboot_a.img` | `16384` (`0x4000`) | `4096` | 2 MiB (`2,097,152` bytes) |

Run one command at a time:

1. **Read U-Boot Copy B and confirm your backup matches this panel** (`untested` as a 2 MiB read on X1i; full 4 MiB `uboot` read ran on stock Loader):
   ```sh
   rkdeveloptool rl 20480 4096 check_uboot_b_before.img
   ```
   Compare `check_uboot_b_before.img` against `uboot_a.img` (whole file; see [Comparing read-back files](#comparing-read-back-files)). **If they differ, stop immediately—nothing has been written.**
2. **Check whether the 32 MiB read wall is active** (`untested` via `rkdeveloptool` on stock Loader; LBA 65536 probe ran on X1i without a logged `rkdeveloptool` command):
   ```sh
   rkdeveloptool rl 65536 16 probe_over32m.bin
   ```
3. **Write `boot.img`** (`untested` on stock Loader; ran in Kiln's unlocked loader):
   ```sh
   rkdeveloptool wl 51200 boot.img
   ```
4. **Read back `boot` and compare:**
   - **If `probe_over32m.bin` was NOT all `0xCC` (temporary loader still active)** (`untested` on stock Loader; ran in unlocked loader):
     ```sh
     rkdeveloptool rl 51200 81920 check_boot.img
     ```
     Compare `check_boot.img` against `boot.img` (whole file).
   - **If `probe_over32m.bin` WAS all `0xCC` (stock loader active)** (`untested` on X1i stock Loader):
     ```sh
     rkdeveloptool rl 51200 14336 check_boot_head.img
     ```
     Compare `check_boot_head.img` against the first `7,340,032` bytes of `boot.img` (checks only the first 7 MiB; see [About the 32 MiB read wall](#about-the-32-mib-read-wall-0xcc-filler)).
5. **Read U-Boot Copy A and check whether it needs writing at all** (`untested` as a 2 MiB `rkdeveloptool rl` call on stock Loader; full 4 MiB `uboot` read-back ran on stock Loader):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a_before.img
   ```
   Compare `check_uboot_a_before.img` against `uboot_a.img` (whole file). **If they match, Copy A is already the stock loader: skip steps 6 and 7 and go on to step 8.** If they differ, continue with step 6.
6. **Write `uboot_a.img` (Copy A only — never `uboot.img`)** (`verified` on stock Loader with another image; writing the stock copy back ran under the temporary loader):
   ```sh
   rkdeveloptool wl 16384 uboot_a.img
   ```
7. **Read back both U-Boot copies and compare both against `uboot_a.img`** (`untested` as two 2 MiB `rkdeveloptool rl` calls on stock Loader; full 4 MiB `uboot` read-back ran on stock Loader):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a.img
   rkdeveloptool rl 20480 4096 check_uboot_b.img
   ```
   Both `check_uboot_a.img` and `check_uboot_b.img` must match `uboot_a.img` byte-for-byte.
8. **Restart into stock Android** (`untested` on stock Loader; ran in unlocked loader):
   ```sh
   rkdeveloptool rd
   ```

---

<a id="shelly-wall-display-x2i"></a>
## Shelly Wall Display X2i

- **Backup folder prefix:** `shelly-x2i-backup-`
- **USB Loader ID (`ld`):** `2207:330d` (`Loader`)
- **Chip bytes (`rci`):** first four bytes `36 32 33 33` (reverse ASCII `3326` = RK3326-S; **`verified`** on stock Loader)
- **Partition table (`ppt`):** look for `00004000` (`uboot`), `0000c800` (`boot`), and `00020800` (`recovery`)
- **Enter Loader:** Do **not** use the bottom pinhole (`G`)—it is a hardware reset only. Detach the display from its power base and use a **USB-C to USB-A** data cable:
  - If Android still runs and ADB is reachable: `adb reboot loader` (not `adb reboot bootloader`, which enters locked Fastboot).
  - If Android will not start (or on Shelly 2.8.6+): hold a **220 kΩ resistor** (220–270 kΩ) between the **`DOWN`** and **`GND`** pins on the rear 12-pin power-base connector while plugging in USB-C to USB-A, wait ~2 seconds, then remove the resistor.
  - Full details, Zadig/udev rules, and troubleshooting: [Shelly Wall Display X2i README](../frames/shelly-wall-display-x2i/README.md#entering-rockusb-loader-no-disassembly).

Complete [Step 1](#step-1--unpack-and-check-your-backup) and [Step 2](#step-2--enter-loader-and-confirm-the-panel) first (`rci` is **`verified`** on stock Loader; `ld` and `ppt` via `rkdeveloptool` are **`untested`** on X2i, as GPT was read via `@glassworks/rockusb`). Then write **only** these two parts, in this order:

| Part | File | Start LBA | Sectors | Size |
|---|---|---|---:|---:|
| `boot` | `boot.img` | `51200` (`0xc800`) | `81920` | 40 MiB (`41,943,040` bytes) |
| `uboot_a` | `uboot_a.img` | `16384` (`0x4000`) | `4096` | 2 MiB (`2,097,152` bytes) |

Run one command at a time:

1. **Read U-Boot Copy B and confirm your backup matches this panel** (`untested` as a 2 MiB read on X2i; full 4 MiB `uboot` read ran on stock Loader):
   ```sh
   rkdeveloptool rl 20480 4096 check_uboot_b_before.img
   ```
   Compare `check_uboot_b_before.img` against `uboot_a.img` (whole file; see [Comparing read-back files](#comparing-read-back-files)). **If they differ, stop immediately—nothing has been written.**
2. **Check whether the 32 MiB read wall is active** (`untested` via `rkdeveloptool` on stock Loader; LBA 65536 probe ran on X2i without a logged `rkdeveloptool` command):
   ```sh
   rkdeveloptool rl 65536 16 probe_over32m.bin
   ```
3. **Write `boot.img`** (`untested` on stock Loader; ran in Kiln's unlocked loader):
   ```sh
   rkdeveloptool wl 51200 boot.img
   ```
4. **Read back `boot` and compare:**
   - **If `probe_over32m.bin` was NOT all `0xCC` (temporary loader still active)** (`untested` on stock Loader; ran in unlocked loader):
     ```sh
     rkdeveloptool rl 51200 81920 check_boot.img
     ```
     Compare `check_boot.img` against `boot.img` (whole file).
   - **If `probe_over32m.bin` WAS all `0xCC` (stock loader active)** (`untested` on X2i stock Loader):
     ```sh
     rkdeveloptool rl 51200 14336 check_boot_head.img
     ```
     Compare `check_boot_head.img` against the first `7,340,032` bytes of `boot.img` (checks only the first 7 MiB; see [About the 32 MiB read wall](#about-the-32-mib-read-wall-0xcc-filler)).
5. **Read U-Boot Copy A and check whether it needs writing at all** (`untested` as a 2 MiB `rkdeveloptool rl` call on stock Loader; full 4 MiB `uboot` read-back ran on stock Loader):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a_before.img
   ```
   Compare `check_uboot_a_before.img` against `uboot_a.img` (whole file). **If they match, Copy A is already the stock loader: skip steps 6 and 7 and go on to step 8.** If they differ, continue with step 6.
6. **Write `uboot_a.img` (Copy A only — never `uboot.img`)** (`verified` on stock Loader with another image; writing the stock copy back ran under the temporary loader):
   ```sh
   rkdeveloptool wl 16384 uboot_a.img
   ```
7. **Read back both U-Boot copies and compare both against `uboot_a.img`** (`untested` as two 2 MiB `rkdeveloptool rl` calls on stock Loader; full 4 MiB `uboot` read-back ran on stock Loader):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a.img
   rkdeveloptool rl 20480 4096 check_uboot_b.img
   ```
   Both `check_uboot_a.img` and `check_uboot_b.img` must match `uboot_a.img` byte-for-byte.
8. **Restart into stock Android** (`untested` on stock Loader; ran in unlocked loader):
   ```sh
   rkdeveloptool rd
   ```

---

<a id="sonoff-nspanel-pro-120"></a>
## SONOFF NSPanel Pro 120

> [!WARNING]
> **Keep mains power disconnected while the case is open.** Detach the rear mains power box before removing the back cover, and power the open board only through the internal micro-USB cable from your computer.

- **Backup folder prefix:** `nspanel-pro-120-backup-`
- **USB Loader ID (`ld`):** `2207:330d` (`Loader`)
- **Chip bytes (`rci`):** expected first four bytes `36 32 33 33` (reverse ASCII `3326` = RK3326-S; **not logged with `rkdeveloptool`** on this panel)—`ppt` is the deciding check, and an unexpected `rci` means stop and ask
- **Partition table (`ppt`):** look for `00004000` (`uboot`), `00022000` (`boot`), and `00032000` (`recovery`)
- **Enter Loader:**
  - If Android still runs with ADB authorized: `adb reboot bootloader`.
  - Cold entry (works even if Android will not start): disconnect all power and detach the rear mains power box, open the back cover (4 screws + clips), bridge the **`UBOOT`** and **`GND`** pads at lower left (leaving **`RST`** in the middle untouched) while plugging a **micro-USB to USB-A** data cable into the internal socket, and remove the bridge after 3–5 seconds (screen stays dark). Full setup, Zadig/udev rules, and troubleshooting: [SONOFF NSPanel Pro 120 README](../frames/sonoff-nspanel-pro-120/README.md#one-time-setup-for-your-computer).

Complete [Step 1](#step-1--unpack-and-check-your-backup) and [Step 2](#step-2--enter-loader-and-confirm-the-panel) first (`ppt` is **`verified`** on stock Loader via `rkdeveloptool`; `ld` and `rci` are **`untested`** via `rkdeveloptool` directly). Then write **only** these two parts, in this order:

| Part | File | Start LBA | Sectors | Size |
|---|---|---|---:|---:|
| `boot` | `boot.img` | `139264` (`0x22000`) | `65536` | 32 MiB (`33,554,432` bytes) |
| `uboot_a` | `uboot_a.img` | `16384` (`0x4000`) | `4096` | 2 MiB (`2,097,152` bytes) |

> [!NOTE]
> **Older 2-file bench backup:** Standard Kiln backups include `uboot_a.img` (`2,097,152` bytes). If you have an older 2-file bench archive that contains only `boot.img` and `uboot.img` (`4,194,304` bytes), prefer **Kiln's Undo**, which verifies and splits `uboot.img` automatically. If you must extract `uboot_a.img` by hand, confirm both 2 MiB halves of `uboot.img` have identical SHA-256 hashes before taking the first `2,097,152` bytes as `uboot_a.img`.

Run one command at a time:

1. **Read U-Boot Copy B and confirm your backup matches this panel** (`untested` as a 2 MiB read; full 4 MiB `rkdeveloptool rl 0x4000 0x2000` is `verified` on stock Loader):
   ```sh
   rkdeveloptool rl 20480 4096 check_uboot_b_before.img
   ```
   Compare `check_uboot_b_before.img` against `uboot_a.img` (whole file; see [Comparing read-back files](#comparing-read-back-files)). **If they differ, stop immediately—nothing has been written.**
2. **Check whether the 32 MiB read wall is active** (`untested` via `rkdeveloptool` on stock Loader; ran via WebUSB):
   ```sh
   rkdeveloptool rl 65536 16 probe_over32m.bin
   ```
3. **Write `boot.img`** (`untested` on stock Loader; ran in Kiln's unlocked loader):
   ```sh
   rkdeveloptool wl 139264 boot.img
   ```
4. **Read back `boot` and compare:**
   - **If `probe_over32m.bin` was NOT all `0xCC` (temporary loader still active)** (`untested` via `rkdeveloptool`; ran via Kiln in unlocked loader):
     ```sh
     rkdeveloptool rl 139264 65536 check_boot.img
     ```
     Compare `check_boot.img` against `boot.img` (whole file).
   - **If `probe_over32m.bin` WAS all `0xCC` (stock loader active):** On the NSPanel Pro 120, `boot` starts at 68 MiB (`139264`), completely past the 32 MiB wall, so **there is no proven way to read back `boot` with `rkdeveloptool` under the stock loader.** Check that the `boot.img` write above exited cleanly with status `0` (and use Kiln's Undo whenever possible for full read-back verification).
5. **Read U-Boot Copy A and check whether it needs writing at all** (`untested` as a separate 2 MiB read; full 4 MiB `rkdeveloptool rl 0x4000 0x2000` is `verified` on stock Loader):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a_before.img
   ```
   Compare `check_uboot_a_before.img` against `uboot_a.img` (whole file). **If they match, Copy A is already the stock loader: skip steps 6 and 7 and go on to step 8.** If they differ, continue with step 6.
6. **Write `uboot_a.img` (Copy A only — never `uboot.img`)** (`untested` via `rkdeveloptool` on stock Loader; ran via WebUSB):
   ```sh
   rkdeveloptool wl 16384 uboot_a.img
   ```
7. **Read back both U-Boot copies and compare both against `uboot_a.img`** (`untested` as two separate 2 MiB reads; full 4 MiB `rkdeveloptool rl 0x4000 0x2000` is `verified` on stock Loader):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a.img
   rkdeveloptool rl 20480 4096 check_uboot_b.img
   ```
   Both `check_uboot_a.img` and `check_uboot_b.img` must match `uboot_a.img` byte-for-byte.
8. **Restart into stock Android** (`untested` via `rkdeveloptool` on stock Loader; `reset(0)` ran via Kiln):
   ```sh
   rkdeveloptool rd
   ```
   *(If the SONOFF boot logo stays on screen for more than two minutes after restoring, unplug the micro-USB cable and plug it back in.)*

---

<a id="sonoff-nspanel-pro-gen2"></a>
## SONOFF NSPanel Pro (Gen 2)

> [!WARNING]
> **Keep mains power disconnected while the case is open.** Detach the display from its rear mains relay base before opening the cover, and power the open board only through the internal USB-C cable from your computer.

- **Backup folder prefix:** `sonoff-gen2-backup-`
- **USB Loader ID (`ld`):** `2207:330d` (`Loader`)
- **Chip bytes (`rci`):** expected first four bytes `36 32 33 33` (reverse ASCII `3326` = PX30-S; **not logged with `rkdeveloptool`** on this panel)—`ppt` is the deciding check, and an unexpected `rci` means stop and ask
- **Partition table (`ppt`):** look for `00004000` (`uboot`), `0000c800` (`boot`), and `00020800` (`recovery`)
- **Enter Loader:** Detach the display from the rear relay base, remove the 4 corner screws and back plate, loosen the 4 top board screws and unclip the two side clips to tilt the board slightly for the lower-right USB-C port, hold the internal **`UBOOT`** tactile button (lower of the two switches next to the Zigbee chip, below `RST`) while plugging in a **USB-C data cable**, and let go after ~2 seconds (screen stays dark). Full setup, Zadig/udev rules, and troubleshooting: [SONOFF NSPanel Pro (Gen 2) README](../frames/sonoff-nspanel-pro-gen2/README.md#one-time-setup-for-your-computer).

Complete [Step 1](#step-1--unpack-and-check-your-backup) and [Step 2](#step-2--enter-loader-and-confirm-the-panel) first (`ppt` is **`verified`** on stock Loader; `ld` and `rci` via `rkdeveloptool` are **`untested`**). Then write **only** these two parts, in this order:

| Part | File | Start LBA | Sectors | Size |
|---|---|---|---:|---:|
| `boot` | `boot.img` | `51200` (`0xc800`) | `81920` | 40 MiB (`41,943,040` bytes) |
| `uboot_a` | `uboot_a.img` | `16384` (`0x4000`) | `4096` | 2 MiB (`2,097,152` bytes) |

Run one command at a time:

1. **Read U-Boot Copy B and confirm your backup matches this panel** (`untested` via `rkdeveloptool` on stock Loader; ran via `@glassworks/rockusb`):
   ```sh
   rkdeveloptool rl 20480 4096 check_uboot_b_before.img
   ```
   Compare `check_uboot_b_before.img` against `uboot_a.img` (whole file; see [Comparing read-back files](#comparing-read-back-files)). **If they differ, stop immediately—nothing has been written.**
2. **Check whether the 32 MiB read wall is active** (`untested` via `rkdeveloptool` on stock Loader; ran via `@glassworks/rockusb`):
   ```sh
   rkdeveloptool rl 65536 16 probe_over32m.bin
   ```
3. **Write `boot.img`** (`untested` on stock Loader; ran in Kiln's unlocked loader):
   ```sh
   rkdeveloptool wl 51200 boot.img
   ```
4. **Read back `boot` and compare:**
   - **If `probe_over32m.bin` was NOT all `0xCC` (temporary loader still active)** (`untested` via `rkdeveloptool`; ran via Kiln in unlocked loader):
     ```sh
     rkdeveloptool rl 51200 81920 check_boot.img
     ```
     Compare `check_boot.img` against `boot.img` (whole file).
   - **If `probe_over32m.bin` WAS all `0xCC` (stock loader active)** (`untested` on Gen 2 stock Loader):
     ```sh
     rkdeveloptool rl 51200 14336 check_boot_head.img
     ```
     Compare `check_boot_head.img` against the first `7,340,032` bytes of `boot.img` (checks only the first 7 MiB; see [About the 32 MiB read wall](#about-the-32-mib-read-wall-0xcc-filler)).
5. **Read U-Boot Copy A and check whether it needs writing at all** (`untested` via `rkdeveloptool` on stock Loader; ran via `@glassworks/rockusb`):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a_before.img
   ```
   Compare `check_uboot_a_before.img` against `uboot_a.img` (whole file). **If they match, Copy A is already the stock loader: skip steps 6 and 7 and go on to step 8.** If they differ, continue with step 6.
6. **Write `uboot_a.img` (Copy A only — never `uboot.img`)** (`untested` via `rkdeveloptool` on stock Loader; ran via `@glassworks/rockusb`):
   ```sh
   rkdeveloptool wl 16384 uboot_a.img
   ```
7. **Read back both U-Boot copies and compare both against `uboot_a.img`** (`untested` via `rkdeveloptool` on stock Loader; ran via `@glassworks/rockusb`):
   ```sh
   rkdeveloptool rl 16384 4096 check_uboot_a.img
   rkdeveloptool rl 20480 4096 check_uboot_b.img
   ```
   Both `check_uboot_a.img` and `check_uboot_b.img` must match `uboot_a.img` byte-for-byte.
8. **Restart into stock Android** (`untested` via `rkdeveloptool` on stock Loader; `reset(0)` ran via Kiln):
   ```sh
   rkdeveloptool rd
   ```

---

<a id="dahua-vth5341g"></a>
## Dahua VTH5341G-W

> [!NOTE]
> Kiln **never modifies U-Boot** on the Dahua VTH5341G-W, and its stock U-Boot Loader has **no 32 MiB read wall**. You write **only `boot.img`** and can read all 32 MiB back to verify every byte. **Do not write `uboot.img`.**

- **Backup folder prefix:** `dahua-vth5341g-backup-`
- **USB Loader ID (`ld`):** `2207:330d` (`Loader`)
- **Chip bytes (`rci`):** expected first four bytes `30 33 58 50` (`PX30`) or `36 32 33 33` (`3326`) — **derived** from `readChipInfo` (not logged with `rkdeveloptool` on this panel); `ppt` is the deciding check, and an unexpected `rci` means stop and ask
- **Partition table (`ppt`):** look for `00022000` (`boot`) and `00032000` (`recovery`)
- **Enter stock U-Boot Loader:**
  - **If the panel still runs Glassworks and trusts this computer over ADB (no cover removal needed):** connect Micro-USB (`J2`) and run `adb reboot loader` (stock Dahua `adbd` closes shell connections, so this only works while Glassworks is running). The panel restarts straight into stock U-Boot RockUSB `Loader` (`2207:330d`).
  - **If Android will not start:** There is no external Loader button on this board; cold recovery goes through PX30 **MaskROM** (`TP1`–`TP2` bridged for ~2 s during PoE or 12 V DC cold boot, then **remove the bridge** before talking over USB—see [How it installs](../frames/dahua-vth5341g/README.md#how-it-installs)). Note that stock `px30_usbplug_v1.42.bin` in MaskROM has a 32 MiB read wall, and handing off from MaskROM into stock U-Boot Loader (`ResetDevice(6)`) using `rkdeveloptool` alone is **`untested`** in this repository. If Android will not start, prefer **Kiln's Undo** in Chrome or Edge first—Kiln loads unmodified `px30_ddr_333MHz_v2.12.bin` and `px30_usbplug_v1.42.bin` into RAM and hands off cleanly into stock U-Boot Loader without writing flash.

Complete [Step 1](#step-1--unpack-and-check-your-backup) and [Step 2](#step-2--enter-loader-and-confirm-the-panel) first (`ld`, `rci`, and `ppt` via `rkdeveloptool` are **`untested`** on this panel; confirm `ld` shows **`Loader`**, not `Maskrom`). Then write **only** `boot`:

| Part | File | Start LBA | Sectors | Size |
|---|---|---|---:|---:|
| `boot` | `boot.img` | `139264` (`0x22000`) | `65536` | 32 MiB (`33,554,432` bytes) |

Run one command at a time:

1. **Confirm stock U-Boot Loader is running (not RAM `usbplug`)** (`untested` with `rkdeveloptool`; Kiln runs the same read before touching flash):
   ```sh
   rkdeveloptool rl 0x22000 16 probe_boot.bin
   ```
   Check the first 64 bytes (`xxd -l 64 probe_boot.bin` on macOS/Linux, `Format-Hex -LiteralPath probe_boot.bin | Select-Object -First 4` in PowerShell). They must **not** be all `cc` (all `cc` means RAM `usbplug` is running instead of stock U-Boot Loader). If they are all `cc`, stop—nothing has been written.
2. **Write `boot.img`** (`verified` on stock U-Boot Loader):
   ```sh
   rkdeveloptool wl 0x22000 boot.img
   ```
   *(Decimal `139264` is the same LBA as `0x22000`.)*
3. **Read back all 32 MiB of `boot` and compare against `boot.img`** (`verified` on stock U-Boot Loader):
   ```sh
   rkdeveloptool rl 0x22000 0x10000 check_boot.img
   ```
   Compare `check_boot.img` against `boot.img` (whole file; see [Comparing read-back files](#comparing-read-back-files)). If they do not match, stop—see [If a step fails](#if-a-step-fails).
4. **Restart into stock Android** (`verified` on stock U-Boot Loader):
   ```sh
   rkdeveloptool rd
   ```
   Stock Dahua Android takes about 35 seconds to start.
