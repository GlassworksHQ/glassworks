---
topic: android
evidence: verified
---

# Can two Glass Panes builds share a Venus firmware patch?

**Status (2026-12-12): partly working.** The patch and rollback work on disposable image copies.
Only a real Mirror can establish whether this fixes hardware H.264 decoding.

Device under study is the lululemon Studio Mirror, Android 6.0.1. Tests used Glass Panes
builds 11041605 and 12010416, stock 1.24.0 firmware, Python 3.11, e2fsprogs 1.47.4 and Node 24.

## Question

Can we replace the community image's Venus firmware using the small sparse writes already used
for the [stock ADB experiment](stock-firmware-probe.md)? Which checks tell us that a patch
belongs to the filesystem on the panel?

## What we tried

1. **Read the existing Mirror log (2026-11-15 capture, read).** A video instance opened,
   the kernel tried to load Venus, then the load failed. A separate [Clarity run](../clarity/report.json)
   recorded the Google H.264 software decoder.

   ```
   $ grep -E 'venus: Invalid firmware metadata|Failed to load video firmware' dmesg.txt | head -2
   subsys-pil-tz 1de0000.qcom,venus: venus: Invalid firmware metadata
   msm_vidc:  err: Failed to load video firmware
   ```

2. **Compare the same files in two releases (2026-12-12, verified off-device).** All seven
   hashes agreed between the two community releases. The firmware file locations differed.

   ```
   $ debugfs -R 'stat /etc/firmware/venus.b02' old/base.raw
   Inode: 599
   (0-238):32518-32756
   $ debugfs -R 'stat /etc/firmware/venus.b02' new/base.raw
   Inode: 514
   (0-238):23382-23620
   ```

3. **Try a cross-build patch on a disposable copy (2026-12-12, verified off-device).**
   Replayed the older sparse file's RAW chunks at their block offsets in a copy of the newer
   image, skipping DONT_CARE. It corrupted that copy. The builder therefore permits only a
   rehearsal when given an image file. The browser requires a build from a live backup.

   ```
   $ e2fsck -fn cross-build-copy.raw
   Running additional passes to resolve blocks claimed by more than one inode...
   Multiply-claimed block(s) in inode 593: 32499--32502
   ```

4. **Match the patch and restore to the same backup (2026-12-12, verified off-device).**
   Each patched filesystem passed `e2fsck -fn`. Replaying the matching restore returned the
   original bytes, including an existing inode bitmap padding warning. Simulated USB transfers
   exercised the flasher with a partition-sized copy, including a nonzero tail beyond the
   community image. The full partition hashes matched after install and after restore.

## How to reproduce

Use the [offline rehearsal and integration test](../../../tools/mirror/venus/README.md#off-device-evidence-from-december-12-2026).
These write only to local files. The test simulates ADB and fastboot. Never try the cross-build
experiment on hardware.

## Open questions

**Untested on a panel.** Does ADB allow a complete partition read? Does fastboot report a
matching device identity and preserve skipped blocks? Does the patched system boot and show
decoded frames using `OMX.qcom.video.decoder.avc`? The [runbook](../../../tools/mirror/venus/README.md)
covers a live backup, the separate write to `system`, partition read-back and rollback.
