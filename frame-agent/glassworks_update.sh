#!/system/bin/sh
# glassworks_update: shared root install service for app updates of a frame's Glassworks app (contract v1;
# threat model in frames/aqara-s1-plus/research/root.md). It installs nothing but an update of the one package
# declared in the frame's boot-baked or signed-bundle config (glassworks_frame.sh / services/frame.sh).
# Runs as a disabled one-shot init service (the glassworks_update slot in glassworks.rc: root, u:r:su:s0). The
# app downloads a release, checks its SHA-256, package name and signing certificate, writes it to $SRC and starts
# this service with `setprop ctl.start glassworks_update`.
#
# Other apps may be able to start init services too (SELinux is permissive on supported rooted frames), and to
# set properties. The only other entry is the agent's root-only optimize ticket (below). For installs it checks:
#   1. the kiosk's uid, from PackageManager and from its data dir owner (they must agree);
#   2. $SRC and its directories are not symlinks, are owned by that uid (only the kiosk can write
#      its private dir), and $SRC is a single-link regular file of sane size;
#   3. it installs a root-only copy (the original can't change under pm) with `pm install -r` and no
#      -d: Android refuses another signing key for the same package, and downgrades. The copy is made
#      by glassworks_verify --copy (boot images with it): an openat(O_NOFOLLOW) walk, the file opened
#      O_NONBLOCK and checked on the fd, exactly its size copied, so a path swapped for a symlink, a
#      FIFO or /dev/zero between the checks above and the copy can't redirect or hang it;
#   4. afterwards the kiosk's versionCode must have gone up and no other package may have changed;
#      a package that appeared is uninstalled again.
#      If pm fails because the framework restarted mid-install (system_server's pid changed, #248),
#      it waits for PackageManager and applies the same checks: the update counts only if they pass.
# Status for the app: sys.glassworks.update.status = "<running|ok|error>: <detail>".
#
# After an update that went in, this script compiles the kiosk's start path ahead of time
# (docs/research/art-start-path.md): pm install on Android 10 compiles nothing without a profile, and
# the background optimizer that would wants an idle device, which a wall panel rarely is. It never
# delays the status above: it starts after it, waits GWU_COMPILE_DELAY (60 s) for the kiosk's first
# start, writes the APK's baseline profile where the compile reads it, then runs
# `cmd package compile -m speed-profile -f` with installd's dex2oat niced (and in the background
# cgroups where the kernel has them; the S1's has none). It takes no input; it waits (then gives up)
# while memory is low or another update runs.
# The profile: on Android 10 and 11 (API 29-30), where the APK's baseline profile (format 010) is ART's own,
# profman copies it from the installed APK straight into the reference profile, and the compile reads that
# one alone (--check-prof false), as Clarity does (tools/perf/perfrun.py). Anywhere else, or when profman is
# missing or fails, ProfileInstaller's broadcast writes the current profile instead. That one ART's
# ProfileSaver reads, merges and rewrites without a lock that excludes it, and a merge with an update's
# leftover reference can leave both bad and empty: the compile then kept 564 KB of code (AOSP read and an S1
# measurement, 2026-12-03). The baseline's copy is a file of this service's own, in $STAGE_DIR.
# It runs in the foreground, so the service lasts until it ends (up to about 13 min): init kills a
# oneshot service's whole process group when the service exits (Android 10's init, verified on the S1),
# so a job left behind would die with it. While the service runs, init ignores the app's next
# `ctl.start`; so the compile checks every second for the "requested" the app sets first, stops (its
# `cmd` too) and runs this script again from the top for the new update.
# Off: setprop persist.glassworks.compile_after_update off (anything else, unset too, is on), or a frame whose
# glassworks_frame.sh sets COMPILE_AFTER_UPDATE=0 (none does: the S1's Android 10 and the Shelly XL's Android 11 both
# compile).
# Status: sys.glassworks.compile.status = "<off|waiting|running|skipped|ok|error>: <detail>", empty while
# an update installs.
BOOT=${GW_BOOT:-${0%/*}}
say() { log -t glassworks_update "$*" 2>/dev/null; }
# A property value holds at most 91 bytes (setprop refuses more), so the status is cut; the log has it all.
status() { setprop sys.glassworks.update.status "$(printf %s "$1" | cut -c 1-91)"; say "$1"; }

# The one package this service installs, from the root-only boot image or signed frame bundle. Fixed: nothing
# an untrusted caller sets changes it (init starts the service with no environment; GW_FRAME_CONF, GWU_DATA,
# GWU_STAGE and GWU_RESTART_WAIT are for off-device tests only).
PKG=""; ACTIVITY=""
if [ -n "${GW_FRAME_CONF:-}" ] && [ -f "$GW_FRAME_CONF" ]; then
  # shellcheck disable=SC1090
  . "$GW_FRAME_CONF"
elif [ -n "${GW_DEV:-}" ] && [ -f "${0%/*}/glassworks_frame.sh" ]; then
  # shellcheck disable=SC1090
  . "${0%/*}/glassworks_frame.sh"
elif [ -n "${GW_BUNDLE:-}" ] && [ -f "$GW_BUNDLE/services/frame.sh" ]; then
  # shellcheck disable=SC1090
  . "$GW_BUNDLE/services/frame.sh"
elif [ -f "$BOOT/glassworks_frame.sh" ]; then
  # shellcheck disable=SC1090
  . "$BOOT/glassworks_frame.sh"
else
  status "error: missing frame config"; exit 1
fi
[ -n "$PKG" ] && [ -n "$ACTIVITY" ] || { status "error: incomplete frame config"; exit 1; }

DATA=${GWU_DATA:-/data/data/$PKG}
SRC_DIR=$DATA/files/update
SRC=$SRC_DIR/pending.apk
STAGE_DIR=${GWU_STAGE:-/data/glassworks/update}   # root 0700
STAGE=$STAGE_DIR/pending.apk
MAX_BYTES=268435456                      # 256 MiB, as the app's own limit
# s to wait for PackageManager after a framework restart. The .rc sets no environment, so it is 300
# on a panel; GWU_RESTART_WAIT is for the off-device tests, and anything else is logged below.
RESTART_WAIT=${GWU_RESTART_WAIT:-300}
VERIFY=$BOOT/glassworks_verify           # the boot image's, also when this script comes from a bundle
# The compile after an update. The GWU_COMPILE_* and GWU_MEMINFO/CGROUPS/PROFILES/PROFMAN knobs are for the off-device
# tests (the .rc sets no environment); a panel runs the defaults, and anything else is logged below.
COMPILE_OFF=persist.glassworks.compile_after_update
COMPILE_STATUS=sys.glassworks.compile.status
COMPILE_NEWER="skipped: a newer update was requested"
COMPILE_DELAY=${GWU_COMPILE_DELAY:-60}    # s after the update before anything: the kiosk's first start
COMPILE_RETRY=${GWU_COMPILE_RETRY:-60}    # s between checks while memory is low or an update runs
COMPILE_TRIES=${GWU_COMPILE_TRIES:-10}    # checks before giving up for this update
COMPILE_MIN_MB=${GWU_COMPILE_MIN_MB:-300} # MemAvailable needed to start dex2oat
MEMINFO=${GWU_MEMINFO:-/proc/meminfo}
CGROUPS=${GWU_CGROUPS:-/dev/cpuset/background /dev/stune/background}
PROFILES=${GWU_PROFILES:-/data/misc/profiles}
# profman: in the ART APEX (Android 11) or the runtime APEX (Android 10). Used on API 29-30 only: the baseline
# profile's format (010) is ART's on Android 9 to 11 (12 reads 015), and the copy was verified on Android 10.
PROFMAN_BINS=${GWU_PROFMAN:-/apex/com.android.art/bin/profman /apex/com.android.runtime/bin/profman}
# Seconds per profile tool. A slow compile itself can run to completion.
PROFILE_TIMEOUT=60
SELF=$0                                   # this script, to run again for a newer update (as the loader ran it)

# Only our own files: $SRC belongs to the app (it clears files/update/ itself), and a root rm
# through a path the app controls could be redirected.
cleanup() { rm -f "$STAGE" "$STAGE_DIR/before.txt" "$STAGE_DIR/after.txt"; }
# A newer update that stopped the last one's compile and is refused itself: no compile follows, so its status says that.
# Only then: a refused request (any app may start this service) mustn't wipe the result of a compile that ran.
fail() {
  [ "$(getprop "$COMPILE_STATUS")" = "$COMPILE_NEWER" ] && cstatus "skipped: the newer update was refused"
  status "error: $*"; cleanup; exit 1
}

# "package:<name> versionCode:<n> uid:<n>" for exactly $PKG (pm's filter is a substring match).
pkg_line() {
  pm list packages -U --show-versioncode "$PKG" 2>/dev/null | while IFS= read -r l; do
    case "$l" in "package:$PKG "*) echo "$l" ;; esac
  done
}
field() { echo "$1" | tr ' ' '\n' | sed -n "s/^$2://p"; }
# Every other package with its versionCode, sorted.
snapshot() { pm list packages --show-versioncode 2>/dev/null | grep -v "^package:$PKG " | sort > "$1"; }
num() { case "$1" in ''|*[!0-9]*) return 1 ;; esac; return 0; }
uptime_s() { u_=0; read -r u_ x_ < /proc/uptime; echo "${u_%%.*}"; } 2>/dev/null   # monotonic, unlike date (0 off-device without /proc)

# --- 5. the compile after an update (in the foreground; see the header) --------------------------
cstatus() {
  # Keep the installed version and the origin even in a truncated failure or low-memory wait.
  if [ "$manual" = 1 ]; then
    detail_=${1#*: }
    detail_=${detail_#"speed-profile, versionCode $v_, "}
    set -- "${1%%:*}: manual, versionCode $v_, job $$, $detail_"
  fi
  setprop "$COMPILE_STATUS" "$(printf %s "$1" | cut -c 1-91)"; say "compile: $1"
}
# The app set "requested" for a newer update. Its ctl.start found this service still running, so init
# ignored it: nothing else will take the update.
requested() { [ -f "$SRC" ] && [ "$(getprop sys.glassworks.update.status)" = requested ]; }
# FrameInstaller unpacks before waiting for this service. A job that races its check sees
# the manifest, the live loader or the published staged version before it can start cmd.
bundle_busy() {
  [ -f "$DATA/files/frame/bundle-in/manifest" ] || [ "$(getprop init.svc.glassworks_bundle)" = running ] ||
    [ -n "$(getprop sys.glassworks.bundle.staged)" ] || return 1
  cstatus "skipped: frame update"
  return 0
}
# Run this script again from the top for it: the same process, so init still tracks the service, with
# the loader's GW_* environment. Never returns.
again() { # <when>
  say "a newer update was requested $1; running the update service again for it"
  [ -r "$SELF" ] || fail "cannot run $SELF again for the newer update"
  exec /system/bin/sh "$SELF"
}
newer() { cstatus "$COMPILE_NEWER"; again "$1"; } # <when>, from the compile
# <s>: sleeps a second at a time and stops early for a newer update (status 1).
nap() { n_=0; while [ "$n_" -lt "$1" ]; do requested && return 1; sleep 1; n_=$((n_ + 1)); done; ! requested; }
mem_mb() { m_=$(sed -n 's/^MemAvailable: *\([0-9]*\) kB.*/\1/p' "$MEMINFO" 2>/dev/null | head -n 1); num "$m_" && echo $((m_ / 1024)); }
# installd forks dex2oat itself, so cmd's own priority doesn't reach it: move each of its threads (dex2oat
# names the APK's path, so the kiosk's) to the background cgroups, at nice 19 and the lowest best-effort
# I/O level, once per thread ($seen). Builtins only for the scan, as it runs every second. The S1's kernel
# mounts neither cgroup (empty /dev/cpuset and /dev/stune, verified 2026-11-30): the tasks check skips them
# there, and only the nice and I/O levels apply. Kept for kernels that have them.
bg_dex2oat() {
  for d_ in /proc/[0-9]*; do
    c_=""; read -r c_ < "$d_/comm" 2>/dev/null
    case "$c_" in dex2oat*) ;; *) continue ;; esac
    case "$(tr '\0' ' ' < "$d_/cmdline" 2>/dev/null)" in *"/$PKG-"*) ;; *) continue ;; esac
    for t_ in "$d_"/task/[0-9]*; do
      t_=${t_##*/}
      case "$seen" in *" $t_ "*) continue ;; esac
      seen="$seen$t_ "
      for g_ in $CGROUPS; do [ -f "$g_/tasks" ] && echo "$t_" > "$g_/tasks" 2>/dev/null; done
      renice -n 19 -p "$t_" >/dev/null 2>&1
      ionice -c 2 -n 7 -p "$t_" >/dev/null 2>&1
    done
  done
}
# Watch the actual child (no timeout wrapper left holding it) so every step yields to an APK.
wait_step() { # pid, scratch file, profman|broadcast|cmd
  elapsed_=0
  while kill -0 "$1" 2>/dev/null; do
    if requested; then
      kill -9 "$1" 2>/dev/null; wait "$1" 2>/dev/null; rm -f "$2"
      newer "while compiling ($3 stopped after $elapsed_ s)"
    fi
    if [ "$3" = cmd ]; then bg_dex2oat
    elif [ "$elapsed_" -ge "$PROFILE_TIMEOUT" ]; then
      kill -9 "$1" 2>/dev/null; wait "$1" 2>/dev/null
      return 124
    fi
    sleep 1
    elapsed_=$((elapsed_ + 1))
  done
  wait "$1"
}
# Something else installed over $v_ since the last check (an adb install, the script run by hand): its
# code isn't this update's, so this job stops.
replaced() {
  vc_=$(field "$(pkg_line)" versionCode)
  [ -n "$vc_" ] && [ "$vc_" != "$v_" ] && cstatus "skipped: versionCode $v_ was replaced by $vc_ $1"
}
odex_mb() { # the compiled code's size, for the status
  a_=$(pm path "$PKG" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
  for f_ in "${a_%/*}"/oat/*/base.odex; do [ -f "$f_" ] && echo $(( $(stat -c %s "$f_") / 1048576 )) && return; done
}
# As root: the APK's baseline profile (assets/dexopt/baseline.prof) written into the reference profile by
# profman, the profile `cmd package compile` reads. 0 when profman wrote it; otherwise 1, with why in $pwhy_.
# The copy unzip makes is this service's own file in $STAGE_DIR (root 0700), removed before and after; a copy an
# earlier run left (the service stopped between the two) goes too.
profman_ref() {
  pwhy_=""; api_=$(getprop ro.build.version.sdk)
  case "$api_" in 29|30) ;; *) pwhy_="not on API ${api_:-unknown}"; return 1 ;; esac
  pb_=""; for b_ in $PROFMAN_BINS; do [ -x "$b_" ] && { pb_=$b_; break; }; done
  [ -n "$pb_" ] || { pwhy_="no profman"; return 1; }
  pa_=$(pm path "$PKG" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
  [ -n "$pa_" ] || { pwhy_="no APK path"; return 1; }
  # installd makes the package's reference profile directory at install; never one of ours.
  [ -d "$PROFILES/ref/$PKG" ] || { pwhy_="no $PROFILES/ref/$PKG"; return 1; }
  pt_=$STAGE_DIR/baseline-$$.prof
  rm -f "$STAGE_DIR"/baseline-*.prof
  unzip -p "$pa_" assets/dexopt/baseline.prof > "$pt_" 2>/dev/null; pe_=$?
  if [ ! -s "$pt_" ]; then rm -f "$pt_"; pwhy_="no baseline profile in the APK (unzip exit $pe_)"; return 1; fi
  "$pb_" --copy-and-update-profile-key --profile-file="$pt_" --reference-profile-file="$PROFILES/ref/$PKG/primary.prof" \
    --apk="$pa_" --dex-location="$pa_" >/dev/null 2>&1 &
  wait_step "$!" "$pt_" profman; pe_=$?
  rm -f "$pt_"
  [ "$pe_" = 124 ] && { pwhy_="profman timed out after $PROFILE_TIMEOUT s"; return 1; }
  [ "$pe_" = 0 ] || { pwhy_="profman exit $pe_"; return 1; }
  [ -s "$PROFILES/ref/$PKG/primary.prof" ] || { pwhy_="profman left no reference profile"; return 1; }
  say "compile: profman ($pb_) wrote the reference profile from the APK's baseline profile"
}
compile_app() { # <installed versionCode> [manual]
  v_=$1
  manual=$2
  [ "${COMPILE_AFTER_UPDATE:-1}" = 0 ] && { cstatus "off: not on this frame (COMPILE_AFTER_UPDATE=0)"; return; }
  [ "$(getprop "$COMPILE_OFF")" = off ] && { cstatus "off: $COMPILE_OFF"; return; }
  if [ "$manual" = 1 ]; then
    cstatus "waiting: checking memory"
  else
    cstatus "waiting: versionCode $v_, the kiosk's first start"
    nap "$COMPILE_DELAY" || newer "during the compile's wait"
  fi
  i_=0
  while :; do
    bundle_busy && return
    [ "$(getprop "$COMPILE_OFF")" = off ] && { cstatus "off: $COMPILE_OFF"; return; }
    replaced "during the wait" && return   # (sets vc_: empty while PackageManager is away)
    m_=$(mem_mb)
    if [ -z "$vc_" ]; then why_="PackageManager isn't answering"   # a framework restart (#248)
    else
      case "$manual:$(getprop sys.glassworks.update.status)" in
        :running*) why_="another update is running" ;;
        *) if num "$m_" && [ "$m_" -lt "$COMPILE_MIN_MB" ]; then why_="low memory, ${m_} MB available"; else break; fi ;;
      esac
    fi
    i_=$((i_ + 1))
    [ "$i_" -ge "$COMPILE_TRIES" ] && { cstatus "skipped: $why_"; return; }
    cstatus "waiting: $why_"
    nap "$COMPILE_RETRY" || newer "during the compile's wait"
  done
  # The baseline profile in the APK, written where the compile reads it. profman first (API 29-30; see the
  # header). Else ProfileInstaller's broadcast, as the app's own first start does (which an install that
  # restarts the kiosk midway can lose); its receiver writes synchronously.
  requested && newer "before preparing the profile"
  o_=$STAGE_DIR/compile-$$.out
  if profman_ref; then
    how_=profman; chk_="--check-prof false"   # compile from profman's reference alone: no merge of the current
  else
    say "compile: no profman profile ($pwhy_); ProfileInstaller's broadcast instead"
    how_=ProfileInstaller; chk_=""
    requested && newer "before the broadcast"
    am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n "$PKG/androidx.profileinstaller.ProfileInstallReceiver" > "$o_" 2>&1 &
    wait_step "$!" "$o_" broadcast
    r_=$(sed -n 's/.*Broadcast completed: result=\([0-9-]*\).*/\1/p' "$o_" | tail -n 1)
    rm -f "$o_"
    say "compile: ProfileInstaller result=${r_:-none}"
    [ -s "$PROFILES/cur/0/$PKG/primary.prof" ] || [ -s "$PROFILES/ref/$PKG/primary.prof" ] ||
      { cstatus "skipped: no profile (ProfileInstaller result=${r_:-none})"; return; }
  fi
  replaced "before compiling" && return
  requested && newer "before compiling"
  bundle_busy && return
  cstatus "running: speed-profile, versionCode $v_, ${m_:-?} MB available, $how_"
  t0_=$(uptime_s); seen=" "
  # shellcheck disable=SC2086  # $chk_ is two words or none
  cmd package compile -m speed-profile -f $chk_ "$PKG" > "$o_" 2>&1 &
  wait_step "$!" "$o_" cmd
  out_=$(cat "$o_" 2>/dev/null); rm -f "$o_"
  t_=$(( $(uptime_s) - t0_ ))
  replaced "while compiling" && return
  case "$out_" in
    *Success*) mb_=$(odex_mb); cstatus "ok: speed-profile, versionCode $v_, ${t_} s${mb_:+, odex $mb_ MB}, $how_" ;;
    *) cstatus "error: after ${t_} s: $(echo "$out_" | grep -v '^$' | tail -n 1 | cut -c 1-60)" ;;
  esac
}

optimize_installed() {
  [ -n "$ticket_boot" ] && [ "$ticket_boot" = "$(cat "${GWU_BOOT_ID:-/proc/sys/kernel/random/boot_id}" 2>/dev/null)" ] || return 1
  now=$(date +%s)
  num "$ticket_uid" && num "$mtime" && num "$now" || return 1
  age=$((now - mtime))
  [ "$age" -ge 0 ] && [ "$age" -le 120 ] || return 1
  line=$(pkg_line)
  uid=$(field "$line" uid)
  installed=$(field "$line" versionCode)
  [ "$uid" = "$ticket_uid" ] && [ "$uid" -ge 10000 ] && num "$installed" || return 1
  [ "$(stat -c %u "$DATA" 2>/dev/null)" = "$uid" ] || return 1
  if ! requested; then compile_app "$installed" 1; fi
}

num "$RESTART_WAIT" || RESTART_WAIT=300
[ "$RESTART_WAIT" = 300 ] || say "RESTART_WAIT is ${RESTART_WAIT}s (GWU_RESTART_WAIT), not 300"
num "$COMPILE_DELAY" || COMPILE_DELAY=60
num "$COMPILE_RETRY" || COMPILE_RETRY=60
num "$COMPILE_TRIES" || COMPILE_TRIES=10
num "$COMPILE_MIN_MB" || COMPILE_MIN_MB=300
[ "$COMPILE_DELAY $COMPILE_RETRY $COMPILE_TRIES $COMPILE_MIN_MB" = "60 60 10 300" ] && [ -z "${GWU_MEMINFO}${GWU_CGROUPS}${GWU_PROFILES}${GWU_PROFMAN}" ] ||
  say "compile test knobs: delay $COMPILE_DELAY retry $COMPILE_RETRY tries $COMPILE_TRIES min $COMPILE_MIN_MB MB, meminfo ${GWU_MEMINFO:-default}, cgroups ${GWU_CGROUPS:-default}, profiles ${GWU_PROFILES:-default}, profman ${GWU_PROFMAN:-default}"
# Both requests use this one init slot. Discard the ticket on an update, never let a bad or
# expired ticket fall through to installing a leftover APK, and leave update.status alone.
if [ -f "$STAGE_DIR/optimize" ]; then
  read -r ticket_uid mtime ticket_boot < "$STAGE_DIR/optimize"
  rm -f "$STAGE_DIR/optimize" || exit 1
  if ! requested; then
    optimize_installed || say "optimize: expired request or kiosk changed"
    requested && again "after manual optimization"
    exit 0
  fi
fi
status "running: checking the request"

# 1. the kiosk's uid
line=$(pkg_line)
uid=$(field "$line" uid)
before=$(field "$line" versionCode)
num "$uid" && [ "$uid" -ge 10000 ] || fail "$PKG is not installed"
num "$before" || fail "cannot read the installed versionCode"
[ "$(stat -c %u "$DATA" 2>/dev/null)" = "$uid" ] || fail "$DATA is not owned by the kiosk (uid $uid)"

# 2. the fixed path
for p in "$DATA/files" "$SRC_DIR" "$SRC"; do
  [ -L "$p" ] && fail "${p#"$DATA"/} is a symlink"
  [ -e "$p" ] || fail "${p#"$DATA"/} does not exist"
  owner=$(stat -c %u "$p" 2>/dev/null)
  [ "$owner" = "$uid" ] || fail "${p#"$DATA"/} is not owned by the kiosk (uid ${owner:-?})"
done
[ -f "$SRC" ] || fail "pending.apk is not a regular file"
[ "$(stat -c %h "$SRC")" = 1 ] || fail "pending.apk has extra hard links"
size=$(stat -c %s "$SRC")
num "$size" && [ "$size" -gt 0 ] && [ "$size" -le "$MAX_BYTES" ] || fail "pending.apk has a bad size (${size:-?})"

# 3. install a root-only copy
[ -d "$STAGE_DIR" ] || mkdir -p "$STAGE_DIR"
chown root:root "${STAGE_DIR%/*}" "$STAGE_DIR" && chmod 700 "${STAGE_DIR%/*}" "$STAGE_DIR" || fail "cannot prepare $STAGE_DIR"
rm -f "$STAGE"
if [ -x "$VERIFY" ]; then
  # An update can reach init before the agent's next pass. Consume a still-queued tap so the
  # new app doesn't get a second compile when the agent wakes up after installation.
  if [ -f "$DATA/files/optimize" ]; then
    cancel=$STAGE_DIR/cancel-optimize
    rm -f "$cancel"
    "$VERIFY" --move "$DATA" files/optimize "$uid" 8 "$cancel" >/dev/null 2>&1
    rm -f "$cancel"
  fi
  out=$("$VERIFY" --copy "$DATA" files/update/pending.apk "$uid" "$size" "$STAGE" 2>&1 >/dev/null) ||
    fail "pending.apk: ${out#*_verify: }"
else # a boot image without glassworks_verify
  cp "$SRC" "$STAGE" && chmod 600 "$STAGE" || fail "cannot copy pending.apk"
fi
[ "$(stat -c %s "$STAGE")" = "$size" ] || fail "pending.apk changed while copying"
snapshot "$STAGE_DIR/before.txt"

status "running: installing ($size bytes, from versionCode $before)"
setprop "$COMPILE_STATUS" ""   # the last update's compile; this update's job sets its own after the ok
framework=$(pidof system_server)
# The APK goes in on stdin (-S): pm never opens a path, so nothing depends on who may read $STAGE.
out=$(pm install -r -S "$size" < "$STAGE" 2>&1)
case "$out" in
  *Success*) ;;
  *)
    why="pm install: $(echo "$out" | grep -v '^$' | tail -n 1 | cut -c 1-160)"
    # Android 10 can restart its framework in the middle of an install (#248), after the package is
    # committed. pm then fails though the update went in, so wait for PackageManager to come back
    # and let step 4 decide from the versionCode. Any other failure is final.
    [ -n "$framework" ] && [ "$(pidof system_server)" != "$framework" ] || fail "$why"
    status "running: the framework restarted mid-install; waiting for it"
    i=0
    while [ -z "$(pkg_line)" ] && [ "$i" -lt "$RESTART_WAIT" ]; do sleep 5; i=$((i + 5)); done
    [ -n "$(pkg_line)" ] || fail "framework restarted mid-install, did not come back; $why"
    after=$(field "$(pkg_line)" versionCode)
    num "$after" && [ "$after" -gt "$before" ] || fail "framework restarted mid-install, not updated; $why"
    say "pm install failed while the framework restarted, but versionCode $before -> $after"
    ;;
esac

# 4. only the kiosk changed, and it went up
after=$(field "$(pkg_line)" versionCode)
snapshot "$STAGE_DIR/after.txt"
changed=$(grep -vxF -f "$STAGE_DIR/before.txt" "$STAGE_DIR/after.txt")
if [ -n "$changed" ]; then
  names=""
  for n in $(echo "$changed" | sed -n 's/^package:\([^ ]*\).*/\1/p'); do
    names="$names $n"
    grep -q "^package:$n " "$STAGE_DIR/before.txt" || pm uninstall "$n" >/dev/null 2>&1
  done
  fail "refused: other packages changed:$names"
fi
num "$after" && [ "$after" -gt "$before" ] || fail "versionCode $before -> ${after:-?}: the kiosk was not updated"

cleanup
status "ok: $PKG $before -> $after"

# pm stopped the old process. The kiosk is HOME and restarts on MY_PACKAGE_REPLACED; make sure.
sleep 3
pidof "$PKG" >/dev/null 2>&1 || am start -n "$ACTIVITY" >/dev/null 2>&1

# 5. compile the start path, after the status above, in the foreground: init kills this service's
# process group when it exits, so a detached job wouldn't outlive it (see the header).
compile_app "$after"
requested && again "after the compile"   # asked for after the job's last check, or with the compile off
exit 0
