---
topic: boot
evidence: verified
---

# Frame agent shutdown: releasing Glassworks `/data` mounts and `magiskd` on `SIGTERM`

**Status (2026-12-27): XL measured (5 of 5 + final-commit restart verified); S1 verified (one handler restart between two ordinary restarts).**
The shared `frame-agent` shutdown handler stops confirmed `magiskd` processes with `SIGKILL` and unmounts Glassworks' own bind mounts from `/data` (plain `umount` first, re-verified `umount -l` fallback) on full reboot/shutdown across all seven Magisk frames. On a Shelly Wall Display XL (two ordinary restarts vs. five trial restarts on one panel, plus one final-commit restart), median shutdown dropped from 6.79 s to 2.51 s, total restart-to-ready dropped from 42.1 s to 37.4 s, and both `/data` and `/cache` unmounted on the first try with zero next-boot ext4 recoveries. On an Aqara S1 Plus (three restarts, one with the handler), the handler ran (`killed=1 gone=1 skipped=0 plain=2 lazy=0 elapsed_ms=570`) and the next kernel started at 10.9 s from the host request against 13.5 s and 13.4 s in the ordinary restarts before and after; `/cache` and `/data` unmount and recovery are not visible on the S1.

Device: all seven Magisk-rooted frames (Aqara S1 Plus, lululemon Studio Mirror 1.1, Shelly Wall Display X1i / X2i / XL, SONOFF NSPanel Pro 120 / Gen 2), Android 8.1 / 10 / 11, Magisk v31.1. Tools: `dash`, `mksh` R59c, AOSP `system/core/init` source (`android-8.1.0_r1`, `android-10.0.0_r1`, `android-11.0.0_r1`), Magisk `v31.1` source.

## Question

In [#4546 (A1)](https://github.com/GlassworksHQ/glassworks/issues/4546), `@Sopsy` reported a ~5 s shutdown unmount stall and filesystem recovery on the next boot on two Shelly Wall Display XL panels because `magiskd` and Glassworks bind mounts from `/data` stayed active while Android `init` tried to unmount `/data`. Can the shared `glassworks_agent` service release our own `/data` binds and stop `magiskd` safely on `SIGTERM` across all seven Magisk frames — without modifying `glassworks_loader.sh`, radio flashing code, or any boot image — while leaving foreign mounts, other processes, and active radio flashes untouched?

## How we got here

- **Init shutdown timing (read, AOSP 8.1 / 10 / 11):** In `init/reboot.cpp`, `init/property_service.cpp`, and `init/service.cpp`, `sys.powerctl` is published before services are notified, and `StopServicesAndLogcat()` sends `SIGTERM` to service process groups with half of the 6 s default shutdown timeout (3 s; shorter on thermal shutdown) before `SIGKILL`. Userspace reboot (`reboot,userspace`) is ignored, and a `sys.powerctl` value already latched before agent start is ignored. Residual edge case: on Android 11, `init` publishes `sys.powerctl` before validating a bootloader message, so a reboot that aborts after startup leaves `sys.powerctl` set; a later non-shutdown `SIGTERM` would then kill `magiskd` (losing `su` until the next reboot; ordinary `ctl.restart` uses `SIGKILL` and bypasses `TERM`).
- **No loader or boot-image change:** Every rooted frame runs `glassworks_agent` as a long-running init service delivered by signed frame bundles (`frame-agent/glassworks_agent_lib.sh`). `glassworks_loader.sh` stays unchanged. At shutdown, AOSP `init` sends `SIGTERM` to every PID in the service's process group (`s->Terminate()` → `KillProcessGroup(SIGTERM)` → `killProcessGroupOnce(...)`: `android-8.1.0_r1` `reboot.cpp:402` / `service.cpp:238,895`; `android-10.0.0_r1` `reboot.cpp:437` / `service.cpp:274,1182`; `android-11.0.0_r1` `reboot.cpp:517,673,805` / `service.cpp:199,653`). For signed bundles, the installed loader waits on the agent as a foreground command; real-panel `/system/bin/sh` probes confirmed that `mksh` keeps the parent alive through group `SIGTERM` until a 1 s child `TERM` trap completes (then exits `rc=143`), while leader-only `SIGTERM` leaves the parent waiting:
  - **Aqara S1 Plus (`sdk=29`, `MIRBSD KSH R57 2019/03/01 Android`, verified 2026-12-27):** `child_term_done` at +1.12 s after group `TERM`, `parent_reaped rc=143` at +1.17 s; leader-only stayed alive past 2.5 s.
  - **SONOFF NSPanel Pro 120 (`sdk=27`, `MIRBSD KSH R55 2017/04/12`, verified 2026-12-27):** `child_term_done` at +1.17 s after group `TERM`, `parent_reaped rc=143` at +1.23 s; leader-only stayed alive past 2.5 s.
  - **Shelly Wall Display XL (`sdk=30`, `MIRBSD KSH R57`):** not verified by the probe (both the `setsid` and `set -m` probes were invalid on the XL; same `mksh` R57 shell version as the verified S1). Open check for the release candidate: restart an XL and an S1 running a signed bundle and verify the `glassworks_agent: shutdown ...` line in the previous kernel log.
- **Real-panel XL findings (verified on XL, `vBlake.7a04f24`, Glassworks 1.2.0, 2026-12-27):**
  - Stock XL baseline (`base1`–`base5`, five ordinary USB restarts): median `sys.powerctl` → `Restarting system` **6.792 s** (unmount span **5.059 s**), with `EXT4-fs` recovery on every boot.
  - Read-only `su -mm` probe revealed **two** `magiskd` processes (`ppid=1`, `uid=0`, `comm=magiskd`, `exe=/debug_ramdisk/magisk`, `ctx=u:r:magisk:s0`) when `su` is open: the main daemon holding `/data/adb/magisk.db` and `/cache/magisk.log`, plus a `su` session worker. Mounts confirmed on `/data` (`179:15`): `/glassworks/bundle/current/bootanimation.zip` → `/odm/media/bootanimation.zip` (`rw`) and both `glassworks_xl_overlays` APKs → `/product/overlay/...` (`ro`), plus `/glassworks/dpm` → `/system/bin/dpm` on tmpfs (`0:17`, left alone).
  - Earlier `SIGTERM`-only trial (`dev1`–`dev3`) left `daemon=signaled` with 38–40 failed `/data` and `/cache` unmounts (~6.73–6.80 s) because Magisk `v31.1` calls `SigSet::all().thread_set_mask()` in `native/src/core/daemon.rs:279-280` (blocking all catchable signals) while holding `/cache/magisk.log` (`logging.rs:241-244`) and `/data/adb/magisk.db` (`db.rs:175-180`) open. `magisk --stop` is avoided because `revert_unmount()` (`mount.rs:228-267`) unmounts every Magisk module indiscriminately.
  - **`SIGKILL` + plain-then-lazy trial (`v3dev1`–`v3dev5` vs. interleaved `v3stock1`–`v3stock2`, two ordinary, five new; one panel):** Shutdown median dropped **6.79 s** (6.72–6.86 s) → **2.51 s** (2.49–2.56 s), kernel offset **8.72 → 4.49 s**, total restart-to-ready **42.1 → 37.4 s**. All **5/5** trial restarts unmounted both `/data` and `/cache` on the first try (`0 / 1 / ok`) with **0** ext4 recoveries on the next boot (vs. stock 47–49 failed `/data` unmounts and 1–2 recoveries) and identical handler counts (`killed=1 gone=1 skipped=0 plain=2 lazy=1 umount_err=0`, 730–860 ms). One `lazy=1` is expected: an `ro` overlay APK still mapped by an exiting app returns `EBUSY` to plain `umount`, and detaching it lets `/data`'s superblock close cleanly once the app exits (AOSP `FindPartitionsToUmount` skips `ro` mounts).
  - **Final commit XL verification (`v5dev1`, one restart with the final production agent, verified 2026-12-27):** Shutdown **2.505 s**, kernel start **4.437 s**, ready **36.203 s**, handler `killed=1 gone=1 skipped=0 plain=2 lazy=1 elapsed_ms=860`, both `/data` and `/cache` `0 / 1 / ok`, **0** ext4 recoveries; signed agent and stock state verified after restart.
- **Real-panel S1 findings (verified on Aqara S1 Plus, Glassworks 1.2.0, signed bundle 1.1.5, 2026-12-27):**
  - **Final commit S1 verification (`C1 / V1 / C2`, three restarts, one with the handler):** Live handler output on `V1` was `killed=1 gone=1 skipped=0 plain=2 lazy=0 elapsed_ms=570` (two plain unmounts of Glassworks' own bind mounts). Time from the host restart request to the new kernel start (not shutdown duration) was **10.9 s** (`10.94 ± 0.06 s`) on `V1` against **13.5 s** (`13.54 ± 0.06 s`) on `C1` and **13.4 s** (`13.41 ± 0.22 s`) on `C2` (`C2` had a host transport timeout on the initial uptime check, so its kernel start is estimated from the saved request wall time and a later uptime sample on that boot). Total request-to-ready was `51.0 / 48.1 / 50.1 s`.
  - `/cache` and `/data` unmount and recovery results are **not visible on the S1** (persistent console size 0, no prior kernel log in `pstore`/`last_kmsg`, no `/dev/fscklogs/log`, retained kernel log starts after early mounts). This short series confirms the handler ran and returned the panel cleanly (`thread_router` radio mode, `sys.glassworks.adb.auth` on, dashboard, signed bundle, no dev files left), without establishing repeatable timing gain or storage unmount status on S1.
- **Per-frame details (read):**
  - **SONOFF NSPanel Pro 120:** `glassworks_agent` starts from `/dev/glassworks_boot`, not `${MAGISKTMP}`, so `gw_magisk_path` asks `magisk --path` once at startup (bounded to 1 s) and falls back to `$BOOT`. Overlays use `OV_FLAT=1` under `system/vendor/overlay`.
  - **NSPanel Pro 120 & Gen 2 traps:** Radio scripts (`glassworks_modes.sh`, `glassworks_radio.sh`) are unchanged; both agents keep their existing `TERM`/`INT` cleanup (`zr_stop; loops_stop`) and append `gw_shutdown` at the end of the `TERM` trap only.
  - **Aqara S1 Plus radio firmware & `glassworks_adbd_auth`:** `fw_do` and `fw_recover` wrap execution in `trap - TERM` / `trap gw_agent_term TERM` so `SIGTERM` during a flash keeps `main`'s exact default-signal behavior and durable recovery marker rules. (The existing error give-up `exec sleep 2147483647` paths replace the shell and have no `TERM` trap.) `glassworks_adbd_auth`'s two `ro` binds (`/system/bin/adbd` and `/system/lib/libadbd.so`) are left untouched so ADB key enforcement cannot drop on an aborted reboot; we expect those binds to keep `/data` busy when ADB protection is on, though neither `/cache` nor `/data` unmount or recovery is visible in S1 logs.
  - **Replaced/deleted overlays (`ov_apply`):** Matching by `/data`'s device, exact configured module root (stripping `//deleted`), unstacked target, non-symlink ends, and target `stat %d` handles overlays replaced or removed before restart.
  - **Bounds honesty:** `gw_is_shutdown` (`getprop sys.powerctl`) and any active foreground command before `TERM` arrives (e.g. `settings`, `pm`, or NSPanel `zr_stop`) precede the outer timeout; `gw_magisk_path` runs once at startup (up to four 1 s probes). Inside `timeout -s KILL 2`, `magiskd` exit wait is capped at 0.5 s of `/proc/uptime` clock (and 10 polls) with one final look afterwards, and each `umount` is bounded to 1 s. `gw_sleep` / `adb_sleep` keep idle waits interruptible. If a confirmed `magiskd` lingers past 0.5 s, `gw_shutdown` logs `gone < killed` and proceeds to unmount owned binds.

## What we tried

1. **AOSP 8.1 / 10 / 11 & Magisk v31.1 source audit** (2026-12-27, read)
   Confirmed `sys.powerctl` timing, 3 s default `SIGTERM` window, `FindPartitionsToUmount` skipping `ro` binds, `magiskd` open FDs (`/cache/magisk.log`, `/data/adb/magisk.db`), and `SigSet::all()` blocking `SIGTERM`.
2. **Stock XL baseline and `SIGTERM`-only `dev1`–`dev3`** (2026-12-27, verified on XL)
   5 stock restarts gave 6.792 s median shutdown. `SIGTERM` failed to exit `magiskd` (`daemon=signaled`, 38–40 failed unmounts).
3. **XL `SIGKILL` + plain-then-lazy `v3dev1`–`v3dev5` vs. `v3stock1`–`v3stock2`** (2026-12-27, verified on XL)
   5/5 clean shutdowns: 6.79 s → 2.51 s median shutdown, 42.1 s → 37.4 s restart-to-ready, 0 failed unmounts and 0 ext4 recoveries on `/data` and `/cache`.
4. **Minimal shared handler + frame-agent integration** (2026-12-27, verified off-device in `dash` and `mksh`)
   Ordinary `TERM` on frames without a `TERM` trap restores `SIG_DFL` and re-raises `SIGTERM` (no `loops_stop`, no `exit 0`). Re-verifies mount ownership right before both plain `umount` and `umount -l`.

## Result

| Item | Behavior | Evidence |
|---|---|---|
| Shutdown trigger | Full `reboot`/`shutdown` in `sys.powerctl` only; ignores `reboot,userspace` and pre-start latched values; ordinary `TERM` re-raises default `SIGTERM` on frames without a `TERM` trap | Read (`init/reboot.cpp`), off-device `dash`/`mksh` suite |
| Order & bounds | `SIGKILL` confirmed `magiskd` first (0.5 s `/proc/uptime` cap + final look; logs `gone < killed` and continues if still alive), then re-verified plain `umount` and re-verified `umount -l` fallback inside `timeout -s KILL 2` (1 s per `umount`; `getprop` and foreground commands precede it) | Read (Magisk `v31.1` + AOSP 11), verified 5/5 on XL, off-device `dash`/`mksh` suite |
| Mount & process safety | Init mount ns, `/data` dev match, exact bundle `bootanimation.zip` on this frame's `ANIM_DST` or `$OV_MOD_ID` overlay (incl. `//deleted`, in-place `ov_apply`, `OV_FLAT=1`), unstacked, no children, non-symlink ends, re-checked before lazy fallback; `pid > 1`, `comm=magiskd`, `PPid=1`, `Uid=0`, exact `exe` in `GW_MAGISK_PATH` | Verified XL two-`magiskd` fixture + negative guard-mutation tests (`dash`/`mksh`) |
| Radio safety | NSPanel radio scripts untouched (2-line trap edit only); S1 wraps `fw_do`/`fw_recover` in `trap - TERM` so `SIGTERM` matches `main` | Off-device `dash`/`mksh` suite |
| Real-panel XL impact | Two ordinary vs. five new on one XL: shutdown **6.79 → 2.51 s**, total ready **42.1 → 37.4 s**, 5/5 `/data` & `/cache` `0 / 1 / ok`, 0 recoveries | Verified on XL (`vBlake.7a04f24`, 2026-12-27) |
| Real-panel S1 & installed loader | Three restarts (`C1 / V1 / C2`), one with the handler: `killed=1 gone=1 skipped=0 plain=2 lazy=0 elapsed_ms=570`; request to new kernel `10.9 s` vs. `13.5 s` and `13.4 s` (not shutdown time); `/cache` and `/data` unmount/recovery not visible on the S1; `thread_router`, `adb.auth`, dashboard & signed bundle intact. `/system/bin/sh` group-`SIGTERM` probe verified on S1 (`mksh` R57) and NSPanel 120 (`mksh` R55), not verified on XL (same `mksh` R57 as S1) | Verified on S1 & NSPanel 120 (2026-12-27); RC signed-bundle check pending |

## How to reproduce

Off-device (RAM / temp dirs only, no hardware):
```sh
SH=dash frame-agent/test/run.sh
SH=mksh frame-agent/test/run.sh
frames/sonoff-nspanel-pro-120/tools/root/test/radio.sh
```
On-panel validation uses a one-shot developer override under `/data/glassworks/dev` (no boot image write, no persistent settings; remove `/data/glassworks/dev` and reboot to return to the signed bundle).

## Open questions

- Release candidate check: restart an XL and an S1 running the signed bundle (without developer override) and confirm `glassworks_agent: shutdown ...` appears in the previous kernel log (XL) or live shutdown trace (S1).
- SONOFF NSPanel Pro 120 was not restarted with the shutdown handler (group-`SIGTERM` shell probe verified on `mksh` R55).
