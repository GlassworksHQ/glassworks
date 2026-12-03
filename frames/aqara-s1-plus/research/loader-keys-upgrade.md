---
topic: boot
evidence: read
---

# S1 loader keys upgrade: moving a loader panel's boot image to hybrid signatures over the air

**Status (2026-12-03): built and tested off the panel; not yet run on a panel.** The boot writer's new keys mode adds the
hybrid verifier, the keyring and the loader that requires both signatures to a loader image, and leaves every other
byte as it was. PROOF_STATUS The hard rule 5 run on the dev S1 is still owed.

Device: Aqara S1 Plus, firmware 4.5.80, a frame loader boot image (frame 1.0.0). Tools: Magisk v31.1 (`magiskboot`,
arm64 on the host, armeabi-v7a on the panel), `frame-agent/verify/build.sh --pq` (the hybrid verifier, sha256
`3f94b6aa…3ce1`), the repo's `patch-boot-magisk.sh` and `patch-ramdisk.sh`.

## Question

#1430 step 4: every S1 that runs the frame loader trusts one Ed25519 key, baked into its boot image. For the
post-quantum signature to protect a panel, its boot image needs three new files: the hybrid verifier, the keyring
(`frame-agent/glassworks_bundle.keys`) and a loader that calls `glassworks_verify --hybrid`. Can a signed frame bundle
put them there over the air, as the boot writer put the loader into 0.4.3 images (`docs/research/s1-boot-writer.md`),
without disturbing anything else in the image? And what does the panel need so that the bundle it already runs keeps
loading after the switch?

## How we got here

The boot writer already does the dangerous part safely: two matching exports, a backup, refusing images it doesn't
know, a write that is read back, the backup written back on a mismatch, one restart, and the agent's check after it.
So the question was what changes between "0.4.3 image to loader image" and "loader image to hybrid loader image".

1. **Full re-patch or a three-file swap.** The 0.4.3 route reruns Magisk's `boot_patch.sh` and the FEL install's
   overlay. For a loader image only three overlay files change, so adding them with `magiskboot cpio add` touches the
   least and needs no `boot_patch.sh` on a live panel. That only works if the result equals what a fresh install
   would write, so a later Kiln reinstall or the CLI agrees with the panel. The proof below answers that.
2. **The loaded bundle would stop loading.** The first dual-signed frame release (step 3) reaches a loader panel
   through today's loader, which copies only `manifest`, `manifest.sig` and the listed files. So
   `/data/glassworks/bundle/current` has no `manifest.pqsig`. After the boot rewrite, the new loader would refuse
   that bundle ("bad signature") and run the boot image's own copies: the frame version would drop to the boot
   image's, and the next update would need another restart. The signature can't travel inside the bundle (the
   manifest would have to list a file holding its own signature). The app has it, though: the zip it staged held
   `manifest.pqsig`.
3. **Where the app keeps it.** `FrameInstaller` deletes the staging dir right before it restarts the panel, so the
   writer can't take the file from `files/frame/bundle-in/` later. The app now copies the staged `manifest.pqsig` to
   `files/frame/manifest.pqsig` first, and deletes it when a bundle has none, so a kept signature always belongs to
   the bundle staged last. The writer takes it only with `glassworks_verify --copy` (kiosk-owned, no symlinks, one
   link, at most 16 KiB), checks it with the new verifier against the keyring and the loaded manifest, and only then
   puts it into the loaded bundle, before the write. Without a signature that checks, it refuses and writes nothing.
   Any app could plant a file there, but only a signature made with the release key passes.
4. **Why the bundle's own verifier proves it.** The check runs the verifier binary that goes into the image, with
   the keyring that goes into the image, on the bundle the new loader will load. If any of the three is wrong (a
   classic verifier without `--hybrid`, a keyring the release key isn't in, a signature of another bundle), the
   writer refuses before Magisk or boot are touched.
5. **Who starts it.** On a loader panel the frame agent runs from the loaded bundle (`GW_BUNDLE`, `GW_SOURCE=bundle
   <version>`). When that bundle carries `bootwriter/` and the boot image has no keyring, the agent starts the
   writer in keys mode in the background, with its own state dir (`/data/s1kiosk/radio/boot-upgrade`), so the 0.4.3
   route's backup and state stay apart. The boot copy of the agent and a developer override never start it.

## What we tried

1. **The swap against a fresh patch** (2026-12-03, PROOF_TAG). `/tmp/gw1430b/proof/proof.sh` (host only, writes
   nothing to a device; the stock image and Magisk APK stay outside the repo). In `arm64v8/ubuntu:22.04` with Magisk
   v31.1's arm64 `magiskboot`, from the stock `boot-4.5.80.img`:

   | Image | How | sha256 (first 16) |
   |---|---|---|
   PROOF_TABLE

   PROOF_RESULT

2. **The writer, off the panel** (2026-12-03, verified in the armhf shell tests, `frames/aqara-s1-plus/tools/radio/test/run.sh`).
   A pinned Alpine 3.22 container (OpenSSL 3.5) signs two throwaway frame bundles both ways; the stand-in Magisk APK
   and toy image format of the 0.4.3 writer's tests do the rest, with the real hybrid armhf verifier. SUITE_RESULT

## Result

| Step | What the keys mode does | Evidence |
|---|---|---|
| Trigger | The frame agent of a loaded bundle that carries `bootwriter/`, while the boot image has no keyring. Never the boot copy or a developer override | shell tests |
| Signature | Takes `files/frame/manifest.pqsig` with `verify --copy` and checks it with the new verifier and keyring against the loaded manifest, before Magisk or boot. Refuses a missing, symlinked, foreign or mismatched one | shell tests, `FrameInstallerTest` |
| Image | Magisk-patched, with the loader, its verifier and `glassworks.rc`, and no keyring. One that has it already is left alone | shell tests |
| Patch | `magiskboot cpio add` of the three files (0700, 0700, 0644, as `patch-boot-magisk.sh`), repacked. Refused unless the ramdisk read back is the old one plus exactly those three, and kernel, dtb and header are the panel's | shell tests; the byte-for-byte proof above |
| Carry | `manifest.pqsig` into the loaded bundle (root 0600) just before the write. Today's loader ignores it, so a restored backup still loads the bundle | shell tests |
| Write | The writer's own: backup, readback, restore on a mismatch, forced-mismatch switch, one restart | shell tests |
| After | The agent checks the loader ran, the services are up, boot holds the image written, the radio mode kept, and the keyring is in the boot image. Its record goes to Manage's *Frame loader* row | shell tests |

Shipping: `bootwriter-files.sh <dir> <hybrid verifier>` stages the writer, the loader and the boot image's files,
plus the hybrid verifier and the keyring, both or neither (a verifier without `--hybrid` is refused).
`frame-bundle.sh` adds `bootwriter/` when the release input holds the hybrid verifier, and `release.yml` puts the
pinned `verify` asset there only when it is the hybrid build. A 0.4.3 panel's writer then writes the hybrid loader
directly (the keyring line follows the `.pub` line, as in `patch-boot-magisk.sh`).

## How to reproduce

- The byte-for-byte check: `bash /tmp/gw1430b/proof/proof.sh <repo> <stock boot.img> <Magisk-v31.1.apk> <out dir>`
  (the script's header says what it touches; copy it from this note's PR if `/tmp` is gone). It needs the hybrid
  armhf verifier (`frame-agent/verify/build.sh --pq --arch armhf`) and `build-verify.sh`'s output.
- The off-device tests: `frames/aqara-s1-plus/tools/root/build-verify.sh && frame-agent/verify/build.sh --pq --arch armhf
  && frames/aqara-s1-plus/tools/radio/test/run.sh` (CI's `root` job).
- On the dev S1 (hard rule 5, owed): install a dual-signed frame bundle with `bootwriter/` through the app, check
  `/data/glassworks-pub/boot-writer` and `/data/s1kiosk/radio/boot-upgrade/state` through `need-magisk`, `checking`
  and `restarting`, the forced mismatch first (`touch /data/s1kiosk/radio/boot-upgrade/force-readback-mismatch` as
  root), then the real write, the restart, `ro.glassworks.frame.version` unchanged, `sys.glassworks.bundle.state`
  `ok`, and the agent's `ok`. The undo writes `backup.img` back the same way and reads it back.

## Open questions

- The panel run (above). Until it passes, nothing here is verified on hardware.
- A panel that installed the first dual-signed release with an app from before this change has no kept signature:
  the writer refuses, and the next frame update (installed by the new app) brings the upgrade again.
- The 0.4.3 route's hybrid output equals a fresh `patch-boot-magisk.sh` patch only once part A's script adds the
  keyring line; the proof above uses that list.
