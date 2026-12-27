---
topic: boot
evidence: read
---

# Frame agent shutdown: releasing Glassworks `/data` mounts and `magiskd` on `SIGTERM`

**Status (2026-12-27): partly working (first real-XL pass verified; matched XL and S1 series underway).**
The shared `frame-agent` shutdown handler stops confirmed `magiskd` processes with `SIGKILL` and unmounts Glassworks' own bind mounts from `/data` (plain `umount` first, `umount -l` fallback) on full reboot/shutdown across all seven Magisk frames while protecting active radio firmware uploads on Aqara S1 Plus and SONOFF NSPanel Pro 120 / Gen 2. The first real-XL developer-override restart (`v3dev1`) dropped shutdown time from 6.79 s to 2.54 s with zero failed `/data` or `/cache` unmounts and zero ext4 recoveries on the next boot; the full matched XL series and S1 run remain in progress before merge.

Device: all seven Magisk-rooted frames (Aqara S1 Plus, lululemon Studio Mirror 1.1, Shelly Wall Display X1i / X2i / XL, SONOFF NSPanel Pro 120 / Gen 2), Android 8.1 / 10 / 11, Magisk v31.1. Tools: `dash`, `mksh` R59c, AOSP `system/core/init` source (`android-8.1.0_r1`, `android-10.0.0_r1`, `android-11.0.0_r1`).

## Question

In [#4546 (A1)](https://github.com/GlassworksHQ/glassworks/issues/4546), Sopsy reported a ~5 s shutdown unmount stall and filesystem recovery on the next boot on two Shelly Wall Display XL panels because `magiskd` and Glassworks bind mounts from `/data` stayed active while Android `init` tried to unmount `/data`. Can the shared `glassworks_agent` service release our own `/data` binds and stop `magiskd` safely on `SIGTERM` across all seven Magisk frames — including panels already in the field with the older `glassworks_loader.sh` in their boot image — without risking foreign mounts, other processes, active radio flashes, or bricking a panel?

## How we got here

- **Init shutdown timing (read, AOSP 8.1 / 10 / 11):** In `init/reboot.cpp`, `init/property_service.cpp`, and `init/service.cpp`, `sys.powerctl` is published before services are notified, and `StopServicesAndLogcat()` sends `SIGTERM` to service process groups with half of the 6 s default shutdown timeout (3 s; shorter on thermal shutdown) before `SIGKILL`. Userspace reboot (`reboot,userspace`) must be ignored, and a `sys.powerctl` value left latched by an aborted reboot must not trigger cleanup on a later ordinary agent restart.
- **No boot-image write required for the agent:** Every rooted frame runs `glassworks_agent` as a long-running init service delivered by signed frame bundles (`frame-agent/glassworks_agent_lib.sh`). Putting the handler in the shared library reaches all seven frames via a normal bundle update, leaving boot images untouched until a panel run validates the change.
- **Installed loader vs. new loader:** Panels already in the field run the pre-change `glassworks_loader.sh`, which starts the bundle agent as a foreground command. Under Android's `mksh`, a shell waiting on a foreground command defers `SIGTERM` until the child exits; in our synthetic group-`SIGTERM` test with the exact pre-change loader blob, `mksh` survived until slow detaches finished (whereas `dash` exited early). Under leader-only `SIGTERM`, the old `mksh` loader defers `SIGTERM` without forwarding it until `init`'s `SIGKILL`. New boot images use an updated loader that forwards `SIGTERM` to the agent and bounds its wait to 2.5 s so a stuck child never stalls shutdown.
- **Real-panel XL findings (verified on XL, 2026-12-27):**
  - Stock XL baseline (`base1`–`base5`, five ordinary USB restarts on `vBlake.7a04f24`, Glassworks 1.2.0): median `sys.powerctl` → `Restarting system` **6.792 s** (unmount messages spanned **5.059 s**), kernel → screen **22.661 s**, dashboard ready **32.580 s**, with `EXT4-fs` recovery messages on every boot and no I/O errors.
  - First XL `a1.sh` probe stopped safely before any signal or unmount (`cannot confirm daemon`) because `pidof magiskd` returned **two** `magiskd` processes (`ppid=1`, `uid=0`, `comm=magiskd`, `exe=/debug_ramdisk/magisk`, `ctx=u:r:magisk:s0`): the main daemon holding `/data/adb/magisk.db` and `/cache/magisk.log`, plus a second `magiskd` worker belonging to the open `su` session.
  - XL mounts confirmed: `/glassworks/bundle/current/bootanimation.zip` → `/odm/media/bootanimation.zip` and both `glassworks_xl_overlays` APKs → `/product/overlay/...` on `/data`'s block device (`179:15`), plus `/glassworks/dpm` → `/system/bin/dpm` on tmpfs (`0:17`, which does not hold `/data` and is left alone).
  - **Earlier `SIGTERM`-only trial (`dev1`–`dev3`) and root cause (verified on XL + Magisk `v31.1` source):** Sending `SIGTERM` to `magiskd` left `daemon=signaled` with 38–40 failed `/data` and `/cache` unmounts (~6.73–6.80 s) because Magisk `v31.1` calls `SigSet::all().thread_set_mask()` in `native/src/core/daemon.rs:279-280` (blocking all catchable signals) while holding `/cache/magisk.log` (`logging.rs:241-244`) and `/data/adb/magisk.db` (`db.rs:175-180`) open. `magisk --stop` is avoided because `revert_unmount()` (`mount.rs:228-267`) unmounts every Magisk module indiscriminately.
  - **First `SIGKILL` + plain-then-lazy trial (`v3dev1`, verified on XL, 2026-12-27):** `glassworks_agent: shutdown killed=1 gone=1 skipped=0 plain=2 lazy=1 umount_err=0 ... elapsed_ms=760`. Shutdown dropped to **2.54 s** (unmount span **0.294 s** vs. 5.059 s stock), kernel came back at **4.49 s**, `/data` and `/cache` each recorded `failed=0 ok=1 last=ok`, and the next boot mounted both `mmcblk2p10` (`/cache`) and `mmcblk2p15` (`/data`) with **0** ext4 recoveries (`ext4_recoveries=0`, `recovery_required=0`, `io_errors=0`). Matched series (four more override + two ordinary restarts) is underway.
- **Per-frame differences discovered by code review (read):**
  - **SONOFF NSPanel Pro 120:** `glassworks_agent` starts from `/dev/glassworks_boot`, not `${MAGISKTMP}`, so `gw_magisk_path` resolves `${MAGISKTMP}` from `$RUN/magisktmp` (new boot images) or `magisk --path` at agent startup, falling back to `$BOOT`. Its overlays use `OV_FLAT=1` under `system/vendor/overlay`.
  - **Replaced/deleted overlays (`ov_apply`):** Updating or removing the overlay module before restart unlinks the mounted APK (`//deleted` in `/proc/self/mountinfo` or a new inode at `/data$src`). Matching by `/data`'s device, exact configured module root, unstacked target, non-symlink check, and target `stat %d` keeps those mounts detachable.
  - **Active radio flashing:** S1's `fw_protect` and NSPanel Pro 120 / Gen 2's `$ZR_RUN/uploading` defer `TERM` exit and skip shutdown cleanup during radio firmware writes, keeping the durable recovery markers (`$FW_DIR/in-progress`, `$ZR_MARK`) intact.
  - **S1 `glassworks_adbd_auth`:** Deliberately untouched. When enabled, Magisk bind-mounts `/system/bin/adbd` and `/system/lib/libadbd.so` `ro` from `/data`. Killing `magiskd` still frees `/cache` and `/data`'s `vfsmount` so `init` unmounts both immediately (giving the ~4 s shutdown speedup and clean `/cache`), while AOSP `FindPartitionsToUmount()` (`hasmntopt(mentry, "rw")`) skips those two `ro` binds, leaving `/data`'s superblock `s_active > 0` until power-off (so `/data` still replays its journal on next boot). Leaving them untouched avoids exposing Aqara's stock unauthenticated `adbd` if a reboot were ever aborted after `sys.powerctl` changed and `adbd` restarted.

## What we tried

1. **AOSP 8.1 / 10 / 11 shutdown source audit** (2026-12-27, read)
   Checked `init/reboot.cpp`, `init/property_service.cpp`, and `init/service.cpp` at `android-8.1.0_r1`, `android-10.0.0_r1`, and `android-11.0.0_r1`. Confirmed `sys.powerctl` visibility before `SIGTERM`, default 3 s `SIGTERM` window, `reboot,userspace` exclusion, and `Service::Reap()` immediate `SIGKILL` of surviving group members on leader exit.
2. **Stock XL baseline and read-only daemon/mount inventory** (2026-12-27, verified on XL)
   5 ordinary USB restarts gave median 6.792 s shutdown (5.059 s unmount span). Read-only `su -mm` probe revealed two `ppid=1` root `magiskd` processes (`/debug_ramdisk/magisk`) when `su` is open, main daemon FDs `/data/adb/magisk.db` and `/cache/magisk.log`, and three `/data` binds plus one tmpfs `/system/bin/dpm` bind.
3. **Shared `gw_shutdown` + loader + radio-flash guards** (2026-12-27, verified off-device in `dash` and `mksh`)
   Sends `SIGKILL` independently to each confirmed `ppid=1` root `magiskd` from this boot's Magisk path (Magisk `v31.1` `daemon_entry()` calls `SigSet::all().thread_set_mask()`, blocking `SIGTERM`; `magisk --stop` is avoided because `revert_unmount()` unmounts all modules), waits up to 0.5 s until gone, then runs plain `umount` first (falling back to `umount -l` only on failure) on verified owned binds deepest-first within a 2 s total / 1 s per-mount `timeout -s KILL`, and writes one redacted summary line (`killed`, `gone`, `skipped`, `plain`, `lazy`, `elapsed_ms`) to `/dev/kmsg`.

## Result

| Item | Behavior | Evidence |
|---|---|---|
| Shutdown trigger | Acts only on full `reboot`/`shutdown` in `sys.powerctl`, ignoring `reboot,userspace` and values already latched before agent start | Read (`init/reboot.cpp`), off-device `dash`/`mksh` suite |
| Order | `SIGKILL` confirmed `magiskd` first (and wait until gone), then plain `umount` (with `umount -l` fallback on `EBUSY`) of verified owned `/data` binds | Read (`Magisk v31.1` `daemon.rs:279-280`, `logging.rs:241-244`, `db.rs:175-180`; `init/reboot.cpp:249-256`), off-device `dash`/`mksh` suite |
| Mount safety | Requires init mount namespace, `/data` device match, exact configured bootanimation or `$OV_MOD_ID` overlay root (including `//deleted` and in-place `ov_apply` replacements), single unstacked mount with no children, non-symlink ends, and target on `/data` `stat %d` | Off-device guard-mutation tests (`dash`/`mksh`) |
| Process safety | Checks each `pidof magiskd` candidate independently (`pid > 1`, `comm=magiskd`, `PPid=1`, `Uid=0 0 0 0`, exact `exe` in boot's Magisk path); skips unconfirmed/foreign processes without blocking unmounts | Verified XL two-`magiskd` fixture + blocked-`SIGTERM` off-device test (`dash`/`mksh`) |
| Radio safety | Defers exit and skips shutdown cleanup during S1 (`fw_protect`, including try-2 `TERM`) and NSPanel Pro 120 / Gen 2 (`$ZR_RUN/uploading`) firmware writes | Off-device `dash`/`mksh` suite |
| Real-panel timing impact | First XL `v3dev1` restart: 2.54 s shutdown (vs. 6.79 s stock median), `/data` & `/cache` `failed=0 ok=1`, 0 ext4 recoveries; full matched XL series and S1 run underway | Verified (1 XL restart); series & S1 pending |

## How to reproduce

Off-device (RAM / temp dirs only, no hardware):
```sh
SH=dash frame-agent/test/run.sh
SH=mksh frame-agent/test/run.sh
frames/sonoff-nspanel-pro-120/tools/root/test/radio.sh
```
On-panel validation uses a one-shot developer override under `/data/glassworks/dev` (no boot image write, no persistent settings; remove `/data/glassworks/dev` and reboot to return to the signed bundle).

## Open questions

- Matched ordinary vs. agent-override shutdown duration, `console-ramoops-0` `glassworks_agent: shutdown ...` confirmation, and next-boot ext4/f2fs recovery counts on real XL, S1 (with steady active radio mode), and NSPanel hardware.
- Behavior on an installed boot image with the pre-change loader and a signed frame bundle (as opposed to direct `dev/override` `exec`).
