# Mirror 1.1 firmware extractor

**Experimental.** This reads firmware from an owner-authorized NXP Mirror or a local backup.
It has no installer, flash, reboot or reset operation. The tools have been tested with synthetic
images. A stock Mirror may deny both USB debugging and raw partition reads.

## Start with the browser

From the repository root, use Node 24 and install the workspace dependencies with `npm ci` if
needed. Build the standalone page with the following command.

```sh
node frames/lululemon-mirror-1.1/tools/build.mjs
```

Open `frames/lululemon-mirror-1.1/tools/build/lululemon-mirror-1.1.html` in desktop Chrome or Edge. The page runs
locally and has no network dependencies. If your browser disallows USB from a local file,
serve **only the generated build directory** on loopback and open
[the local page](http://127.0.0.1:8765/lululemon-mirror-1.1.html). Keep backups outside that directory.

```sh
python3 -m http.server 8765 --bind 127.0.0.1 --directory frames/lululemon-mirror-1.1/tools/build
```

1. Start the Mirror normally. Use a USB data cable and choose **Connect via USB**.
   Select only your Mirror. The chooser lists devices offering Android debugging.
2. Approve the browser's request on the Mirror if prompted. Leave permanent trust unchecked.
   The browser creates a temporary ADB key in memory. An earlier approval of another program
   doesn't authorize this page.
3. The reader checks for `mirror_v1_1` and API 29. It reports only matches for known system
   app names. A match doesn't prove that the owner can launch the app. On the
   [inspected build](../research/stock-android.md), Android Provision completes setup without
   a wizard, and Permission Controller handles Home selection. Android separately
   controls access to each partition. If the device stays unauthorized or neither partition
   is readable, stop. Don't reset the Mirror.
4. Choose **super.img** for the Android system and vendor software or **boot_a.img** for
   slot A's kernel and ramdisk. Choose a new file on your computer. Wait for **Verified**.
   The browser checks the image header and length, then compares the SHA-256 of the incoming
   bytes with a readback of the local file. If you cancel after saving, discard the unverified file.
5. Select **Disconnect** or close the page. Keep images and checksums private.

## Open a raw backup

Choose **Open raw backup** and select a complete uncompressed eMMC user-area image (roughly
15 GiB). A ZIP or a single partition image won't work. The reader expects 512-byte sectors,
a valid primary GPT and a compatible partition layout. It checks the partition boundaries
and exports only the requested image. No personal data partition is offered in the browser.

## If macOS already sees the Mirror as a USB disk

This path requires an **already exported, unmounted USB disk**. Stock ADB and NXP download mode
do not provide a disk by themselves. The helper cannot put a Mirror into disk mode.
If macOS offers to initialize or repair a disk, decline. If you can't identify the source with
certainty, stop. The layout checks can't distinguish identical devices.

Use `diskutil list external physical` locally to identify the whole disk. With Node 24, replace
`diskN` below with its actual name. Use a private, nonsynced destination on a different drive.
The default copies only `super.img`, enough for the [stock Android investigation](../research/hardware.md).

```sh
mkdir -p "$HOME/MirrorBackup"
node frames/lululemon-mirror-1.1/tools/backup.ts /dev/diskN "$HOME/MirrorBackup/super.img"
```

For a raw user-area backup instead, allow at least 17 GiB free. **This option includes personal
data.** Keep the file on encrypted local storage. Never attach it to a bug report.

```sh
node frames/lululemon-mirror-1.1/tools/backup.ts /dev/diskN "$HOME/MirrorBackup/mirror-user-area.img" --whole
```

The helper opens the source read-only, refuses an existing destination, checks the size and
compares SHA-256 across the transfer, the saved file and a second source read. A failed or
interrupted run may leave an incomplete file. Only a successful exit confirms verification.
The user area excludes eMMC hardware boot areas and RPMB. Restoration remains untested.

## Checks

```sh
node_modules/.bin/tsc -p frames/lululemon-mirror-1.1/tools
node_modules/.bin/vitest run frames/lululemon-mirror-1.1/tools/extract.test.ts
npm test -w @glassworks/adb
```
