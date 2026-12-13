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
# device owner. Each of them goes too when it names Stargate. Prints what it cleared; fails if nothing.
stargate_owner_clear() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _sc_what=""
  if stargate_named "$_sys/device_owner_2.xml"; then
    stargate_placeholder "$_sys/device_owner_2.xml" '<root />'
    _sc_what="$_sc_what device_owner_2.xml"
  fi
  if stargate_named "$_sys/device_admins.xml"; then
    stargate_placeholder "$_sys/device_admins.xml" '<admins />'
    _sc_what="$_sc_what device_admins.xml"
  fi
  for _sc_f in device_owner_2.xml.bak device_owner.xml device_owner.xml.bak users/0/profile_owner.xml users/0/profile_owner.xml.bak \
    users/0/device_policies.xml; do
    if stargate_named "$_sys/$_sc_f"; then rm -f "$_sys/$_sc_f"; _sc_what="$_sc_what $_sc_f"; fi
  done
  [ -n "$_sc_what" ] || return 1
  echo "${_sc_what# }"
}
stargate_named() { [ -f "$1" ] && grep -q 'cloud\.shelly\.stargate' "$1" 2>/dev/null; }
stargate_placeholder() {
  printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n%s\n" "$2" > "$1"
  chown 1000:1000 "$1" 2>/dev/null
  chmod 0600 "$1" 2>/dev/null
  restorecon "$1" 2>/dev/null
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
  if _fb_what=$(stargate_owner_clear); then
    _state=${GWA_DIR:-/data/glassworks/agent}
    mkdir -p "$_state" 2>/dev/null && : > "$_state/stargate_owner_pending" 2>/dev/null
    say "boot: cleared Shelly Stargate device owner ($_fb_what)"
  fi
  stargate_dpm_guard
  case $? in
    0) say "boot: dpm refuses cloud.shelly.stargate" ;;
    1) say "boot: cannot guard dpm; Stargate can still make itself device owner" ;;
  esac
}

# Shelly's stock launcher (cloud.shelly.stargate) calls Settings.Global.putInt("adb_enabled", 0) on
# startup unless its debug flag is on, tearing down USB ADB (switching to MTP 2207:0007) right as Kiln
# connects. Disable and stop it before enabling ADB while Glassworks is not yet installed; Kiln's
# provision step disables it anyway, and Undo re-enables it.
#
# If Android refuses because Stargate is device owner after all (#2291: the owner came back after
# frame_boot, or Stargate made itself owner before the dpm guard), clear its files again and restart
# the framework once (a soft restart, no new post-fs-data), then try again. A marker in tmpfs keeps
# it to one restart per boot.
frame_firstboot_pre_adb() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  stargate_disable
  if [ "$_stargate_disabled" != 1 ] && stargate_owner_loaded; then
    _once=${GW_RUN:-/dev/glassworks}/stargate-restarted
    _setup=$(settings get secure user_setup_complete 2>/dev/null)
    if [ -e "$_once" ]; then
      log "Stargate is still device owner after a framework restart (Android setup complete: ${_setup:-?}); giving up"
    else
      : > "$_once"
      _fp_what=$(stargate_owner_clear) || _fp_what="nothing on disk"
      log "Stargate is device owner after boot (Android setup complete: ${_setup:-?}); cleared $_fp_what, restarting the framework once"
      stargate_framework_restart && stargate_disable
    fi
  fi
  # Remove the empty placeholder XML written by frame_boot only after Stargate is disabled so
  # /data/system is clean for `dpm set-device-owner` and Undo (keeping it on failure prevents
  # Stargate's `!exists || length==0` guard from triggering a reboot loop if HOME relaunches it).
  if [ "$_stargate_disabled" = 1 ]; then
    [ -f "$_sys/device_owner_2.xml" ] && grep -qx '<root />' "$_sys/device_owner_2.xml" 2>/dev/null && rm -f "$_sys/device_owner_2.xml"
    [ -f "$_sys/device_admins.xml" ] && grep -qx '<admins />' "$_sys/device_admins.xml" 2>/dev/null && rm -f "$_sys/device_admins.xml"
    rm -f "${GWA_DIR:-/data/glassworks/agent}/stargate_owner_pending" 2>/dev/null
  fi
}

# pm prints "Package <pkg> new state: disabled-user" when it worked; a protected package gets a SecurityException.
stargate_disable() {
  _stargate_disabled=0
  for _pkg in cloud.shelly.stargate cloud.shelly.placeholder; do
    _out=$(pm disable-user --user 0 "$_pkg" 2>&1)
    case "$_out" in
      *"new state: disabled"*) [ "$_pkg" = cloud.shelly.stargate ] && _stargate_disabled=1 ;;
      *) log "disable $_pkg failed: $_out" ;;
    esac
    am force-stop "$_pkg" >/dev/null 2>&1
  done
}

stargate_owner_loaded() { dumpsys device_policy 2>/dev/null | grep -q 'admin=ComponentInfo{cloud\.shelly\.stargate/'; }

# Restarts zygote, and with it system_server, then waits for a new system_server with DevicePolicyManager and
# PackageManager up. init doesn't run post-fs-data again, so the files cleared above are what it loads.
stargate_framework_restart() {
  _old=$(pidof system_server 2>/dev/null)
  setprop ctl.restart zygote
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
