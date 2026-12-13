# Frame configuration and hooks for Shelly Wall Display XL, sourced by frame-agent scripts
# (glassworks_loader.sh, glassworks_update.sh, glassworks_firstboot.sh).
FRAME_ID=shelly-wall-display-xl
# 0.2.0: first XL boot image shipping glassworks_verify and glassworks_bundle.keys (#1432).
# 0.2.1: frame_boot clears every Stargate owner file Owners reads and guards dpm (#2291).
# ShellyXlFrame.MIN_OTA_FRAME_VERSION treats earlier 0.1.0 boot stamps as needing a fresh Kiln boot patch.
BOOT_FRAME_VERSION=0.2.1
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
# device owner. User 0's device_policies.xml also lives directly under /data/system on Android 11.
# Each of them goes when it names Stargate (never touching Glassworks' own owner or policies).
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
  for _sc_f in device_owner_2.xml.bak device_owner.xml device_owner.xml.bak users/0/device_policies.xml; do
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
  # Android 11 keeps user 0's device_policies.xml directly under /data/system. Only clear when it names Stargate
  # and not Glassworks (DPMS re-reads USER_SETUP_COMPLETE on boot via updateUserSetupCompleteAndPaired).
  for _sc_f in device_policies.xml device_policies.xml.bak; do
    if stargate_named "$_sys/$_sc_f" && ! glassworks_named "$_sys/$_sc_f"; then
      stargate_unlock_path "$_sys/$_sc_f"
      if [ ! -e "$_sys/$_sc_f" ] && [ ! -L "$_sys/$_sc_f" ]; then _sc_what="$_sc_what $_sc_f"
      else _sc_fail="$_sc_fail $_sc_f"; fi
    fi
  done
  _sc_what=${_sc_what# }
  _sc_fail=${_sc_fail# }
  # When clearing legacy/backup/profile-only Stargate files, also seed nonempty placeholders if the primary files
  # are missing (never overwriting another owner), so Stargate's `!exists || length==0` guard cannot trigger a reboot.
  if [ -n "$_sc_what" ]; then
    [ ! -e "$_sys/device_owner_2.xml" ] && [ ! -L "$_sys/device_owner_2.xml" ] && stargate_placeholder "$_sys/device_owner_2.xml" '<root />'
    [ ! -e "$_sys/device_admins.xml" ] && [ ! -L "$_sys/device_admins.xml" ] && stargate_placeholder "$_sys/device_admins.xml" '<admins />'
  fi
  [ -n "$_sc_what" ]
}
stargate_named() { [ -f "$1" ] && grep -q 'cloud\.shelly\.stargate' "$1" 2>/dev/null; }
glassworks_named() { [ -f "$1" ] && grep -q 'dev\.glassworks\.shelly_xl' "$1" 2>/dev/null; }
stargate_preinstall() { [ ! -d "${GW_APP_DATA:-/data/data/dev.glassworks.shelly_xl}" ]; }
# Remove any bind mount, immutable flag, or symlink at $1 before replacing or deleting it.
stargate_unlock_path() {
  umount "$1" 2>/dev/null || true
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
# $1 already holds our empty placeholder; frame_firstboot_pre_adb unmounts it once Stargate is disabled.
stargate_pin_file() {
  _run=${GW_RUN:-/dev/glassworks}
  _dst=$1; _src=$_run/$2; _tag=$3
  [ -f "$_dst" ] && grep -qx "$_tag" "$_dst" 2>/dev/null || return 1
  mkdir -p "$_run" 2>/dev/null || return 1
  printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n%s\n" "$_tag" > "$_src" 2>/dev/null || return 1
  chown 1000:1000 "$_src" 2>/dev/null
  chmod 0600 "$_src" 2>/dev/null
  chcon u:object_r:system_data_file:s0 "$_src" 2>/dev/null
  umount "$_dst" 2>/dev/null || true
  mount -o bind "$_src" "$_dst" 2>/dev/null || return 1
  mount -o remount,ro,bind "$_dst" 2>/dev/null \
    || { [ -x "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" ] && "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" mount -o remount,ro,bind "$_dst" 2>/dev/null; } \
    || true
  return 0
}

stargate_owner_pin() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  stargate_preinstall || return 2
  stargate_can_unpin || return 2
  _sp_what=""
  if stargate_pin_file "$_sys/device_owner_2.xml" device_owner_2.xml '<root />'; then
    _sp_what="$_sp_what device_owner_2.xml"
  fi
  if stargate_pin_file "$_sys/device_admins.xml" device_admins.xml '<admins />'; then
    _sp_what="$_sp_what device_admins.xml"
  fi
  _sp_what=${_sp_what# }
  [ -n "$_sp_what" ]
}

stargate_unpin() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  umount "$_sys/device_owner_2.xml" 2>/dev/null || true
  umount "$_sys/device_admins.xml" 2>/dev/null || true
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

frame_boot() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _state=${GWA_DIR:-/data/glassworks/agent}
  if stargate_owner_clear; then
    mkdir -p "$_state" 2>/dev/null && : > "$_state/stargate_owner_pending" 2>/dev/null
    say "boot: cleared Shelly Stargate device owner ($_sc_what)"
  fi
  if [ -n "$_sc_fail" ]; then
    say "boot: FAILED to clear Shelly Stargate device owner ($_sc_fail)"
  fi
  # On a pre-install boot with no owner file on disk yet (e.g. after a factory reset), seed empty placeholders
  # so Stargate's `!exists || length==0` guard cannot write owner files and reboot before firstboot.
  if [ -d "$_sys" ] && stargate_preinstall \
    && [ ! -e "$_sys/device_owner_2.xml" ] && [ ! -L "$_sys/device_owner_2.xml" ] \
    && [ ! -e "$_sys/device_owner.xml" ] && [ ! -L "$_sys/device_owner.xml" ]; then
    stargate_placeholder "$_sys/device_owner_2.xml" '<root />'
    [ ! -e "$_sys/device_admins.xml" ] && [ ! -L "$_sys/device_admins.xml" ] && stargate_placeholder "$_sys/device_admins.xml" '<admins />'
    say "boot: seeded empty Stargate owner placeholders for pre-install boot"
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

# Runs at init `on boot`, after /system, /vendor and /odm `on post-fs-data` actions have finished and before
# zygote starts system_server. Catches any vendor post-fs-data hook that restored a Stargate owner file (#2291).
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
    stargate_unpin
    [ -f "$_sys/device_owner_2.xml" ] && grep -qx '<root />' "$_sys/device_owner_2.xml" 2>/dev/null && rm -f "$_sys/device_owner_2.xml"
    [ -f "$_sys/device_admins.xml" ] && grep -qx '<admins />' "$_sys/device_admins.xml" 2>/dev/null && rm -f "$_sys/device_admins.xml"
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

# Stops zygote (and system_server + Stargate) before clearing owner files so nothing writes back during teardown,
# then starts zygote again and waits for a new system_server with DevicePolicyManager and PackageManager up.
stargate_framework_restart() {
  _old=$(pidof system_server 2>/dev/null)
  setprop ctl.stop zygote
  _s=0
  while [ "$_s" -lt "${GW_STOP_WAIT:-10}" ]; do
    _cur=$(pidof system_server 2>/dev/null)
    [ -z "$_cur" ] && break
    sleep 1; _s=$((_s + 1))
  done
  if stargate_owner_clear; then
    log "cleared $_sc_what while framework was stopped"
  else
    log "nothing to clear on disk while framework was stopped"
  fi
  [ -n "$_sc_fail" ] && log "FAILED to clear $_sc_fail while framework was stopped"
  if stargate_owner_pin; then
    log "pinned $_sp_what read-only before framework start"
  fi
  if [ -n "$(pidof system_server 2>/dev/null)" ]; then
    setprop ctl.restart zygote
  else
    setprop ctl.start zygote
  fi
  _i=0
  while [ "$_i" -lt "${GW_RESTART_WAIT:-120}" ]; do
    sleep 1; _i=$((_i + 1))
    _new=$(pidof system_server 2>/dev/null)
    { [ -n "$_new" ] && [ "$_new" != "$_old" ]; } || continue
    service check device_policy 2>/dev/null | grep -q ': found' || continue
    pm path android >/dev/null 2>&1 && return 0
  done
  log "the framework did not come back within ${GW_RESTART_WAIT:-120} s"
  return 1
}

if [ "${1:-}" = "boot-late" ]; then
  say() { echo "glassworks_frame: $*" > "${GW_KMSG:-/dev/kmsg}" 2>/dev/null; }
  frame_boot_late
fi
