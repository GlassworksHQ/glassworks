# Frame configuration and hooks for Shelly Wall Display XL, sourced by frame-agent scripts
# (glassworks_loader.sh, glassworks_update.sh, glassworks_firstboot.sh).
FRAME_ID=shelly-wall-display-xl
# 0.2.0: first XL boot image shipping glassworks_verify and glassworks_bundle.keys (#1432).
# 0.2.1: frame_boot clears every Stargate owner file Owners reads and guards dpm (#2291).
# 1.1.5: never below the newest released frame bundle (FRAME-CHANGELOG.md). Kiln builds this boot image from main,
# which is at least as new as that bundle, so a lower stamp made the app offer the older bundle as an update.
# ShellyXlFrame.MIN_OTA_FRAME_VERSION treats earlier 0.1.0 boot stamps as needing a fresh Kiln boot patch.
BOOT_FRAME_VERSION=1.1.5
PKG=dev.glassworks.shelly_xl
ACTIVITY=$PKG/dev.glassworks.shellyxl.Launcher
# The XL keeps its boot animation on /odm (read from the stock odm image, 2026-11-30).
ANIM_DEFAULT=/odm/media/bootanimation.zip
LONG_SLOTS="agent"
ONESHOT_SLOTS="firstboot update"
# Stock Blake build.prop sets ro.adb.secure=0: seed the installer's key and enforce ro.adb.secure=1 at boot.
LOADER_ADB_SECURE=1
FIRSTBOOT_REAUTH_ADB=1
FIRSTBOOT_REPLACE_MTP=1
FIRSTBOOT_USB_BOUNCE=1

# Shelly Stargate 2.8.5+ (20261108-215335) writes /data/system/device_owner_2.xml and
# /data/system/device_admins.xml on first launch to claim Android Device Owner. Once system_server
# loads that file, Android marks cloud.shelly.stargate a protected package and rejects
# `pm disable-user` (even as root), so Stargate stays up, kills USB ADB, and blocks
# `dpm set-device-owner` for Glassworks. Replace Shelly's owner files at post-fs-data (only when
# they name cloud.shelly.stargate, never touching Glassworks' own owner) with valid empty XML so
# system_server boots with no Shelly device owner and Stargate's `!exists || length==0` guard does
# not trigger a reboot loop if it launches before firstboot disables it.
#
# Owners.load() reads more than device_owner_2.xml (services.jar and framework.jar from a Blake panel,
# read 2026-12-13, #2291): a legacy device_owner.xml wins over it, android.util.AtomicFile (used for both) puts a
# leftover .bak back over the file it backs up, and a profile owner protects a package just like a
# device owner. User 0's device_policies.xml also lives directly under /data/system on Android 11 and uses
# JournaledFile (.tmp recovery). Each goes when it names only Stargate (never touching Glassworks or another admin).
# Sets _sc_what (cleared) and _sc_fail (could not clear) in the caller's shell; returns 0 if anything cleared.
stargate_owner_clear() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _sc_what=""
  _sc_fail=""
  if stargate_named "$_sys/device_owner_2.xml"; then
    if stargate_placeholder "$_sys/device_owner_2.xml" '<root />'; then _sc_what="$_sc_what device_owner_2.xml"
    else _sc_fail="$_sc_fail device_owner_2.xml"; fi
  fi
  if stargate_named "$_sys/device_admins.xml"; then
    if stargate_placeholder "$_sys/device_admins.xml" '<admins />'; then _sc_what="$_sc_what device_admins.xml"
    else _sc_fail="$_sc_fail device_admins.xml"; fi
  fi
  for _sc_f in device_owner_2.xml.bak device_owner.xml device_owner.xml.bak; do
    if stargate_named "$_sys/$_sc_f"; then
      stargate_unlock_path "$_sys/$_sc_f"
      if [ ! -e "$_sys/$_sc_f" ] && [ ! -L "$_sys/$_sc_f" ]; then _sc_what="$_sc_what $_sc_f"
      else _sc_fail="$_sc_fail $_sc_f"; fi
    fi
  done
  for _sc_p in "$_sys"/users/*/profile_owner.xml "$_sys"/users/*/profile_owner.xml.bak; do
    [ -e "$_sc_p" ] || [ -L "$_sc_p" ] || continue
    if stargate_named "$_sc_p"; then
      _sc_f=${_sc_p#"$_sys"/}
      stargate_unlock_path "$_sc_p"
      if [ ! -e "$_sc_p" ] && [ ! -L "$_sc_p" ]; then _sc_what="$_sc_what $_sc_f"
      else _sc_fail="$_sc_fail $_sc_f"; fi
    fi
  done
  # Android 11 keeps user 0's device_policies.xml directly under /data/system (JournaledFile: primary + .tmp).
  # Only remove a policy file when Stargate is its sole admin (preserving Glassworks and any unrelated admin).
  for _sc_f in users/0/device_policies.xml users/0/device_policies.xml.tmp \
    device_policies.xml device_policies.xml.tmp device_policies.xml.bak; do
    if stargate_only_admin "$_sys/$_sc_f"; then
      stargate_unlock_path "$_sys/$_sc_f"
      if [ ! -e "$_sys/$_sc_f" ] && [ ! -L "$_sys/$_sc_f" ]; then _sc_what="$_sc_what $_sc_f"
      else _sc_fail="$_sc_fail $_sc_f"; fi
    fi
  done
  _sc_what=${_sc_what# }
  _sc_fail=${_sc_fail# }
  # When clearing legacy/backup/profile-only Stargate files, also seed nonempty placeholders if the primary files
  # are missing or empty (never overwriting another owner or blocking a recoverable non-Stargate owner backup).
  if [ -n "$_sc_what" ]; then
    stargate_seed_missing_placeholders
  fi
  [ -n "$_sc_what" ]
}
stargate_named() { [ -f "$1" ] && grep -q 'cloud\.shelly\.stargate' "$1" 2>/dev/null; }
glassworks_named() { [ -f "$1" ] && grep -q 'dev\.glassworks\.shelly_xl' "$1" 2>/dev/null; }
stargate_only_admin() {
  stargate_named "$1" || return 1
  glassworks_named "$1" && return 1
  ! grep '<admin ' "$1" 2>/dev/null | grep -qv 'cloud\.shelly\.stargate'
}
stargate_preinstall() { [ ! -d "${GW_APP_DATA:-/data/data/dev.glassworks.shelly_xl}" ]; }
stargate_has_other_owner_backup() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  for _ob in device_owner_2.xml.bak device_owner.xml device_owner.xml.bak; do
    if { [ -e "$_sys/$_ob" ] || [ -L "$_sys/$_ob" ]; } && ! stargate_named "$_sys/$_ob"; then
      return 0
    fi
  done
  return 1
}
stargate_is_mounted() { grep -Fq " $1 " "${GW_MOUNTS:-/proc/mounts}" 2>/dev/null; }
stargate_unmount_all() {
  _ua_n=0
  while [ "$_ua_n" -lt 8 ]; do
    umount "$1" 2>/dev/null || break
    _ua_n=$((_ua_n + 1))
  done
  if stargate_is_mounted "$1"; then
    umount -l "$1" 2>/dev/null || true
  fi
  ! stargate_is_mounted "$1"
}
# Remove any bind mount, immutable flag, or symlink at $1 before replacing or deleting it.
stargate_unlock_path() {
  stargate_unmount_all "$1" || true
  if command -v chattr >/dev/null 2>&1; then chattr -i "$1" 2>/dev/null || true
  elif [ -x "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" ]; then
    "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" chattr -i "$1" 2>/dev/null || true
  fi
  rm -f "$1" 2>/dev/null || true
}
stargate_placeholder() {
  stargate_unlock_path "$1"
  printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n%s\n" "$2" > "$1" 2>/dev/null || return 1
  chown 1000:1000 "$1" 2>/dev/null
  chmod 0600 "$1" 2>/dev/null
  restorecon "$1" 2>/dev/null
  ! stargate_named "$1"
}
# Seed each placeholder independently when missing or empty, without overwriting another owner or blocking recovery
# of a non-Stargate backup. Sets _ss_what and returns 0 if at least one placeholder was written.
stargate_seed_missing_placeholders() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _ss_what=""
  if [ ! -s "$_sys/device_owner_2.xml" ] && [ ! -L "$_sys/device_owner_2.xml" ] && ! stargate_has_other_owner_backup; then
    stargate_placeholder "$_sys/device_owner_2.xml" '<root />' && _ss_what="$_ss_what device_owner_2.xml"
  fi
  if [ ! -s "$_sys/device_admins.xml" ] && [ ! -L "$_sys/device_admins.xml" ] && [ ! -e "$_sys/device_admins.xml.bak" ]; then
    stargate_placeholder "$_sys/device_admins.xml" '<admins />' && _ss_what="$_ss_what device_admins.xml"
  fi
  _ss_what=${_ss_what# }
  [ -n "$_ss_what" ]
}

# True when the firstboot script that will run knows how to unmount our RO bind-mounts (no active frame bundle,
# or an active bundle whose services/frame.sh defines stargate_unpin).
stargate_can_unpin() {
  _act=${GW_RUN:-/dev/glassworks}/active
  [ ! -f "$_act" ] && return 0
  read -r _bdir _ < "$_act" 2>/dev/null || return 1
  [ -f "$_bdir/services/frame.sh" ] && grep -q 'stargate_unpin' "$_bdir/services/frame.sh" 2>/dev/null
}

# Pin an empty placeholder read-only over $1 so no later init action, vendor script, or daemon can overwrite,
# unlink, or rename over it before system_server loads Owners (#2291). Only called on a pre-install boot when
# $1 already holds our empty placeholder; skips if already mounted (no stacking) and unmounts if ro remount fails
# so a writable bind is never left behind. frame_firstboot_pre_adb unmounts it once Stargate is disabled.
stargate_pin_file() {
  _run=${GW_RUN:-/dev/glassworks}
  _dst=$1; _src=$_run/$2; _tag=$3
  [ -f "$_dst" ] && grep -qx "$_tag" "$_dst" 2>/dev/null || return 1
  stargate_is_mounted "$_dst" && return 0
  mkdir -p "$_run" 2>/dev/null || return 1
  printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n%s\n" "$_tag" > "$_src" 2>/dev/null || return 1
  chown 1000:1000 "$_src" 2>/dev/null
  chmod 0600 "$_src" 2>/dev/null
  chcon u:object_r:system_data_file:s0 "$_src" 2>/dev/null
  mount -o bind "$_src" "$_dst" 2>/dev/null || return 1
  if mount -o remount,ro,bind "$_dst" 2>/dev/null \
    || { [ -x "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" ] && "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" mount -o remount,ro,bind "$_dst" 2>/dev/null; }; then
    return 0
  fi
  stargate_unmount_all "$_dst" || true
  return 1
}

stargate_owner_pin() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  stargate_preinstall || return 2
  stargate_can_unpin || return 2
  _sp_what=""
  if ! stargate_has_other_owner_backup && stargate_pin_file "$_sys/device_owner_2.xml" device_owner_2.xml '<root />'; then
    _sp_what="$_sp_what device_owner_2.xml"
  fi
  if [ ! -e "$_sys/device_admins.xml.bak" ] && stargate_pin_file "$_sys/device_admins.xml" device_admins.xml '<admins />'; then
    _sp_what="$_sp_what device_admins.xml"
  fi
  _sp_what=${_sp_what# }
  [ -n "$_sp_what" ]
}

stargate_unpin() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _su_ok=0
  stargate_unmount_all "$_sys/device_owner_2.xml" || _su_ok=1
  stargate_unmount_all "$_sys/device_admins.xml" || _su_ok=1
  return "$_su_ok"
}

# Stargate 2.8.6 (DeviceAdminBridge.lockLauncher, read from the APK 2026-12-13) runs `dpm set-device-owner` for
# itself whenever it isn't owner and its owner files exist and aren't empty, which frame_boot's placeholders are.
# Android turns a system app down once Android setup is complete, but where setup never completed the grant goes
# through, and Stargate is owner again before firstboot can disable it (#2291). For this boot only, a copy of the
# stock dpm script with one guard added, bind-mounted over it, refuses any call that names cloud.shelly.stargate;
# every other call runs the stock script unchanged. The stock boot image brings the plain dpm back.
# Returns 0 when dpm is guarded, 1 when it can't be, 2 when there is no dpm script to guard.
stargate_dpm_guard() {
  _dpm=${GW_DPM:-/system/bin/dpm}
  _wrap=${GW_RUN:-/dev/glassworks}/dpm
  [ -f "$_dpm" ] || return 2
  grep -q 'cloud\.shelly\.stargate' "$_dpm" 2>/dev/null && return 0
  IFS= read -r _first < "$_dpm" || return 1
  case "$_first" in '#!'*) ;; *) return 1 ;; esac
  {
    printf '%s\n' "$_first"
    printf '%s\n' '# Glassworks (Shelly Wall Display XL, #2291): Shelly'"'"'s launcher may not make itself device owner.' \
      'case " $* " in *cloud.shelly.stargate*) echo "Error: Glassworks keeps cloud.shelly.stargate from becoming device owner"; exit 1 ;; esac'
    sed '1d' "$_dpm"
  } > "$_wrap" || return 1
  chmod 0755 "$_wrap" 2>/dev/null
  chown 0:2000 "$_wrap" 2>/dev/null
  chcon u:object_r:system_file:s0 "$_wrap" 2>/dev/null
  mount -o bind "$_wrap" "$_dpm" || return 1
}

# Newer Blake builds (vBlake.7d50f31, #2291) added `copy /system/etc/stargate/device_owner_2.xml` and
# `copy /system/etc/stargate/device_admins.xml` to /system/etc/init/stargate.rc `on post-fs-data`, which runs
# AFTER frame_boot on EVERY boot (clobbering both first-install clears AND Glassworks' own device_owner_2.xml on
# later reboots). For this boot only, copy any unrelated entries from /system/etc/stargate into tmpfs, omit the
# Stargate owner templates, and bind-mount that dir over /system/etc/stargate so init's `copy` gets ENOENT and
# leaves /data/system untouched. Stock boot.img brings /system/etc/stargate back unchanged.
# Returns 0 when masked (sets _sm_what), 1 on error, 2 when no Stargate templates exist to mask.
stargate_mask_templates() {
  _tpl=${GW_STARGATE_ETC:-/system/etc/stargate}
  _stage=${GW_RUN:-/dev/glassworks}/stargate-etc
  [ -d "$_tpl" ] || return 2
  stargate_is_mounted "$_tpl" && return 2
  _sm_what=""
  for _f in device_owner_2.xml device_owner.xml device_admins.xml profile_owner.xml; do
    if stargate_named "$_tpl/$_f"; then
      _sm_what="$_sm_what $_f"
    fi
  done
  _sm_what=${_sm_what# }
  [ -n "$_sm_what" ] || return 2
  rm -rf "$_stage" 2>/dev/null || return 1
  mkdir -p "$_stage" 2>/dev/null || return 1
  chmod 0755 "$_stage" 2>/dev/null
  chown 0:0 "$_stage" 2>/dev/null
  chcon u:object_r:system_file:s0 "$_stage" 2>/dev/null
  for _e in "$_tpl"/* "$_tpl"/.[!.]* "$_tpl"/..?*; do
    [ -e "$_e" ] || [ -L "$_e" ] || continue
    _b=${_e##*/}
    case " $_sm_what " in
      *" $_b "*) continue ;;
    esac
    cp -a "$_e" "$_stage/$_b" 2>/dev/null || { rm -rf "$_stage" 2>/dev/null; return 1; }
  done
  mount -o bind "$_stage" "$_tpl" 2>/dev/null || { rm -rf "$_stage" 2>/dev/null; return 1; }
  mount -o remount,ro,bind "$_tpl" 2>/dev/null \
    || { [ -x "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" ] && "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" mount -o remount,ro,bind "$_tpl" 2>/dev/null; } \
    || true
  return 0
}

frame_boot() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _state=${GWA_DIR:-/data/glassworks/agent}
  stargate_mask_templates
  case $? in
    0) say "boot: masked Shelly Stargate templates ($_sm_what)" ;;
    1) say "boot: cannot mask Shelly Stargate templates; stargate.rc may restore Stargate owner" ;;
  esac
  if stargate_owner_clear; then
    mkdir -p "$_state" 2>/dev/null && : > "$_state/stargate_owner_pending" 2>/dev/null
    say "boot: cleared Shelly Stargate device owner ($_sc_what)"
  fi
  if [ -n "$_sc_fail" ]; then
    say "boot: FAILED to clear Shelly Stargate device owner ($_sc_fail)"
  fi
  # On a pre-install boot, seed each missing or empty placeholder independently (never overwriting another owner
  # or blocking recovery of a non-Stargate backup) so Stargate's `!exists || length==0` guard cannot trigger a reboot.
  if [ -d "$_sys" ] && stargate_preinstall && stargate_seed_missing_placeholders; then
    say "boot: seeded empty Stargate owner placeholders for pre-install boot ($_ss_what)"
  fi
  if stargate_owner_pin; then
    say "boot: pinned empty owner placeholders read-only ($_sp_what)"
  fi
  stargate_dpm_guard
  case $? in
    0) say "boot: dpm refuses cloud.shelly.stargate" ;;
    1) say "boot: cannot guard dpm; Stargate can still make itself device owner" ;;
  esac
}

# Runs at init `on load_persist_props_action`, after /system, /vendor and /odm `on post-fs-data` actions have
# finished (including stargate.rc) and before `on zygote-start` launches zygote and system_server (#2291).
frame_boot_late() {
  if stargate_owner_clear; then
    _state=${GWA_DIR:-/data/glassworks/agent}
    mkdir -p "$_state" 2>/dev/null && : > "$_state/stargate_owner_pending" 2>/dev/null
    say "boot-late: cleared Shelly Stargate device owner ($_sc_what)"
    if stargate_owner_pin; then
      say "boot-late: pinned empty owner placeholders read-only ($_sp_what)"
    fi
  fi
  if [ -n "$_sc_fail" ]; then
    say "boot-late: FAILED to clear Shelly Stargate device owner ($_sc_fail)"
  fi
}

# Shelly's stock launcher (cloud.shelly.stargate) calls Settings.Global.putInt("adb_enabled", 0) on
# startup unless its debug flag is on, tearing down USB ADB (switching to MTP 2207:0007) right as Kiln
# connects. Disable and stop it before enabling ADB while Glassworks is not yet installed; Kiln's
# provision step disables it anyway, and Undo re-enables it.
#
# If Android refuses because Stargate is protected after all (#2291: the owner came back after
# frame_boot, or Stargate made itself owner before the dpm guard), stop zygote before clearing its
# files so nothing writes back during teardown, start the framework once, then try again. A marker
# in tmpfs keeps it to one restart per boot.
frame_firstboot_pre_adb() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  stargate_disable
  if [ "$_stargate_disabled" != 1 ] && { [ "$_stargate_protected" = 1 ] || stargate_owner_loaded; }; then
    _once=${GW_RUN:-/dev/glassworks}/stargate-restarted
    _setup=$(settings get secure user_setup_complete 2>/dev/null)
    if [ -e "$_once" ]; then
      log "Stargate is still protected after a framework restart (Android setup complete: ${_setup:-?}); giving up"
      stargate_diag_log
    else
      : > "$_once"
      log "Stargate is protected after boot (Android setup complete: ${_setup:-?}); stopping framework to clear owner and restart once"
      stargate_diag_log
      stargate_framework_restart && stargate_disable
      if [ "$_stargate_disabled" != 1 ]; then
        log "Stargate is still protected after framework restart (Android setup complete: ${_setup:-?})"
        stargate_diag_log
      fi
    fi
  fi
  # Unmount any RO bind-mount and remove the empty placeholder XML written by frame_boot only after Stargate
  # is disabled so /data/system is clean for `dpm set-device-owner` and Undo (keeping them on failure prevents
  # Stargate's `!exists || length==0` guard from triggering a reboot loop if HOME relaunches it).
  if [ "$_stargate_disabled" = 1 ]; then
    stargate_unpin || log "warning: could not unmount pinned placeholder(s)"
    for _pf in device_owner_2.xml:'<root />' device_admins.xml:'<admins />'; do
      _p=${_pf%%:*}; _tag=${_pf#*:}
      if [ -f "$_sys/$_p" ] && grep -qx "$_tag" "$_sys/$_p" 2>/dev/null; then
        rm -f "$_sys/$_p" 2>/dev/null || true
        [ -e "$_sys/$_p" ] && log "warning: could not remove placeholder $_p"
      fi
    done
    rm -f "${GWA_DIR:-/data/glassworks/agent}/stargate_owner_pending" 2>/dev/null
  fi
}

# pm prints "Package <pkg> new state: disabled-user" when it worked; a protected package gets a SecurityException.
stargate_disable() {
  _stargate_disabled=0
  _stargate_protected=0
  for _pkg in cloud.shelly.stargate cloud.shelly.placeholder; do
    _out=$(pm disable-user --user 0 "$_pkg" 2>&1)
    case "$_out" in
      *"new state: disabled"*) [ "$_pkg" = cloud.shelly.stargate ] && _stargate_disabled=1 ;;
      *"protected package"*)
        [ "$_pkg" = cloud.shelly.stargate ] && _stargate_protected=1
        log "disable $_pkg failed: $_out" ;;
      *) log "disable $_pkg failed: $_out" ;;
    esac
    am force-stop "$_pkg" >/dev/null 2>&1
  done
}

stargate_owner_loaded() { dumpsys device_policy 2>/dev/null | grep -q 'cloud\.shelly\.stargate'; }

# Log concise, redacted-safe diagnostics to dmesg when Stargate cannot be disabled, so `dmesg | grep glassworks`
# distinguishes an on-disk file, symlink/bind-mount, profile owner, or in-memory services.jar patch (#2291).
stargate_diag_log() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _dp=$(dumpsys device_policy 2>/dev/null | grep -E 'Device Owner|Profile Owner|cloud\.shelly\.stargate|User ID:' | tr '\n' ';' | cut -c1-300)
  [ -n "$_dp" ] && log "diag device_policy: $_dp"
  # shellcheck disable=SC2012
  _ls=$(ls -la "$_sys"/*owner* "$_sys"/users/*/profile_owner* 2>/dev/null | tr '\n' ';' | cut -c1-300)
  log "diag owner files: ${_ls:-none}"
  _mt=$(mount 2>/dev/null | grep -E 'device_owner|device_admins|profile_owner|/system/bin/dpm' | tr '\n' ';' | cut -c1-300)
  [ -n "$_mt" ] && log "diag mounts: $_mt"
}

stargate_ensure_zygote() {
  if [ "$(getprop init.svc.zygote 2>/dev/null)" != running ]; then
    setprop ctl.start zygote
  fi
}

# Stops zygote (and system_server + Stargate) before clearing owner files so nothing writes back during teardown,
# then starts zygote again and waits for a new system_server with DevicePolicyManager and PackageManager up.
# An EXIT trap and running-state re-checks guarantee zygote cannot be left stopped.
stargate_framework_restart() {
  _old=$(pidof system_server 2>/dev/null)
  trap 'stargate_ensure_zygote' EXIT
  setprop ctl.stop zygote
  _s=0
  while [ "$_s" -lt "${GW_STOP_WAIT:-10}" ]; do
    _cur=$(pidof system_server 2>/dev/null)
    [ -z "$_cur" ] && break
    sleep 1; _s=$((_s + 1))
  done
  if [ -n "$(pidof system_server 2>/dev/null)" ]; then
    log "framework did not stop within ${GW_STOP_WAIT:-10} s; leaving policy files untouched and ensuring zygote is running"
    stargate_ensure_zygote
    trap - EXIT
    return 1
  fi
  if stargate_owner_clear; then
    log "cleared $_sc_what while framework was stopped"
  else
    log "nothing to clear on disk while framework was stopped"
  fi
  [ -n "$_sc_fail" ] && log "FAILED to clear $_sc_fail while framework was stopped"
  if stargate_owner_pin; then
    log "pinned $_sp_what read-only before framework start"
  fi
  setprop ctl.start zygote
  _i=0
  while [ "$_i" -lt "${GW_RESTART_WAIT:-120}" ]; do
    sleep 1; _i=$((_i + 1))
    if [ "$_i" -eq 3 ] || [ "$_i" -eq 10 ]; then
      stargate_ensure_zygote
    fi
    _new=$(pidof system_server 2>/dev/null)
    { [ -n "$_new" ] && [ "$_new" != "$_old" ]; } || continue
    service check device_policy 2>/dev/null | grep -q ': found' || continue
    if pm path android >/dev/null 2>&1; then
      trap - EXIT
      return 0
    fi
  done
  stargate_ensure_zygote
  trap - EXIT
  log "the framework did not come back within ${GW_RESTART_WAIT:-120} s"
  return 1
}

if [ "${1:-}" = "boot-late" ]; then
  say() { echo "glassworks_frame: $*" >> "${GW_KMSG:-/dev/kmsg}" 2>/dev/null; }
  frame_boot_late
fi
