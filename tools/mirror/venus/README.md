# Venus firmware transplant for the lululemon Mirror

**Experimental. The patch and restore have passed off-device tests. A real Mirror still needs to boot, accept the firmware and decode H.264 with it.** A failed write to `system` can prevent Android from starting.

The community image registers Qualcomm's AVC decoder. A Mirror kernel log recorded
`venus: Invalid firmware metadata` followed by `Failed to load video firmware`. A
[Clarity run](../../../frames/lululemon-mirror/clarity/report.json) recorded the Google software
decoder. This tool tests whether the stock 1.24.0 firmware resolves that failure. The log alone
cannot establish whether the firmware, kernel and media libraries will work together.

## Before you start

- Use a Glass Panes Mirror with authorized USB ADB and read access to the whole `system` block
  device. Ordinary shell access may be insufficient. If the read fails, stop.
- Keep power stable and confirm you can get back to fastboot with the hardware button even if
  Android fails to start. LK cannot read back this partition. Recovery depends on fastboot remaining accessible.
- Use Python 3.10+, Android platform tools, e2fsprogs (`brew install e2fsprogs` on macOS), Chrome
  or Edge, and at least 6 GiB of free disk space.
- If you have already extracted the seven stock files, use `--stock-dir <folder>`. On macOS,
  `Start Here.command` looks for them in a sibling `firmware/` folder.
  Choose 1 to prepare the backup, 2 to reopen the flasher, 3 to check the installation or
  4 to check a rollback. The launcher never reboots or flashes the Mirror.
- Otherwise supply the private stock 1.24.0 image with `--stock-image`, or use the surgical backup zip from
  [glassworks-private-bins](https://github.com/GlassworksHQ/glassworks-private-bins).
  The builder searches `~/Downloads/mirror-surgical-adb-*.zip` or accepts `--stock-zip`.
  Keep all backups, firmware, hashes and manifests private.

## Build from the target Mirror

With only that Mirror connected, run this from the repository root.

```sh
python3 tools/mirror/venus/make-patch.py --from-device
```

[The builder](make-patch.py) makes two read-only ADB reads of the 1,288,491,008-byte system
partition. It checks that their SHA-256 hashes agree and compares the seven visible files
with the backup. It builds the patch on a copy, checks the changed blocks, compares the
stock hashes and SELinux labels, runs `e2fsck -fn` and checks every patch and restore payload
against the corresponding raw blocks. It writes the manifest last.

Keep the entire `tools/mirror/venus/out/` directory, especially `device-system.raw`,
`backup.sha256`, `venus-manifest.json` and both sparse files. Each build requires an empty
directory. To choose a different one, pass the same `--out` to the build and verification commands.

**Never reuse an old build after changing or reinstalling the system.** The bootloader can
identify the panel but cannot confirm that its filesystem is unchanged since backup.

## Install or roll back

1. After the backup succeeds, run `adb reboot bootloader`. Keep the micro-USB cable connected.
2. Open [flash.html](flash.html) locally in Chrome or Edge and connect to fastboot. The page
   checks the product, partition size, download limit and a salted match between the ADB boot
   identity and fastboot. Missing or inconsistent answers stop the write.
3. Select `venus-manifest.json`, `venus-patch.sparse` and `venus-restore.sparse` together.
   Use only files you just built yourself. The page checks both hashes and block lists.
4. Select the install action and type `FLASH`. For recovery, select **Restore the original blocks**
   and type `RESTORE`. Review the selected file and ranges before pressing the write button.
5. Wait for fastboot to acknowledge the write. If it fails, keep the Mirror in fastboot and
   reconnect to restore the original blocks from this same backup. The restore covers only
   the changed blocks. It cannot undo an erase of the entire partition.
6. After a successful write, reboot from the page. Once Android and ADB are back, read the
   partition back with the appropriate command.

```sh
python3 tools/mirror/venus/make-patch.py --verify
# After rollback instead
python3 tools/mirror/venus/make-patch.py --verify-restore
```

A successful read-back confirms the full partition hash and all seven files. Play a known
H.264 stream and check that frames are displayed and the active decoder is
`OMX.qcom.video.decoder.avc`. Use a fresh Clarity camera run or the active codec diagnostics
during playback. A decoder listed in XML, a kernel line saying `loading from`, or silence in
the kernel log does not prove successful playback. Run `--verify` again after playback to
check for known firmware failures when the kernel log is available.

## Off-device evidence from December 12, 2026

The [experiment notes](../../../frames/lululemon-mirror/research/venus-transplant.md) give the offsets and failure logs.
The original Glass Panes image (build 11041605) and Kiln's pinned release (12010416) both
carry the same seven Venus files. Four changed in place. Two grew by 6,560 bytes each
(`venus.b02` and `venus.mbn`), requiring ext4 allocation changes. `venus.b04` was identical.
Each patch changed 497 blocks (1.94 MiB), including an inode table and six allocator blocks.
The older patch had 12 ranges and the newer one had 11. Applying the older patch to a disposable
copy of the newer image caused `e2fsck` to report multiply claimed blocks. **File hashes alone
cannot establish a safe layout.** Offline builds are for rehearsal only.

To repeat the tests, provide a Glass Panes image and the private stock archive. The second
command needs Node.js 22+ and uses simulated ADB and WebUSB with a disposable partition copy.

```sh
python3 tools/mirror/venus/make-patch.py --no-adb --base ~/mirror-flash/images/system.img --out /tmp/venus-rehearsal
python3 tools/mirror/venus/test-transplant.py /tmp/venus-rehearsal/base.raw /tmp/venus-rehearsal/stock-system.raw
```

Both original release images showed an inode bitmap padding warning before patching.
Both patched copies passed `e2fsck -fn`. Replaying the matching restore returned the exact
original bytes, including that pre-existing padding. The simulated bootloader preserves
skipped blocks, as required for the [Mirror surgical flash](../../../frames/lululemon-mirror/research/stock-firmware-probe.md).
The test cannot validate USB behavior on a real bootloader, Android boot or firmware acceptance.
