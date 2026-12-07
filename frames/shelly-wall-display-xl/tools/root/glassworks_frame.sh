# Frame configuration and hooks for Shelly Wall Display XL, sourced by frame-agent scripts
# (glassworks_loader.sh, glassworks_update.sh, glassworks_firstboot.sh).
FRAME_ID=shelly-wall-display-xl
# 0.2.0: first XL boot image shipping glassworks_verify and glassworks_bundle.keys (#1432).
# ShellyXlFrame.MIN_OTA_FRAME_VERSION treats earlier 0.1.0 boot stamps as needing a fresh Kiln boot patch.
BOOT_FRAME_VERSION=0.2.0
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
frame_boot() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _cleared=0
  if [ -f "$_sys/device_owner_2.xml" ] && grep -q 'cloud\.shelly\.stargate' "$_sys/device_owner_2.xml" 2>/dev/null; then
    printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<root />\n" > "$_sys/device_owner_2.xml"
    chown 1000:1000 "$_sys/device_owner_2.xml" 2>/dev/null
    chmod 0600 "$_sys/device_owner_2.xml" 2>/dev/null
    restorecon "$_sys/device_owner_2.xml" 2>/dev/null
    _cleared=1
  fi
  if [ -f "$_sys/device_admins.xml" ] && grep -q 'cloud\.shelly\.stargate' "$_sys/device_admins.xml" 2>/dev/null; then
    printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<admins />\n" > "$_sys/device_admins.xml"
    chown 1000:1000 "$_sys/device_admins.xml" 2>/dev/null
    chmod 0600 "$_sys/device_admins.xml" 2>/dev/null
    restorecon "$_sys/device_admins.xml" 2>/dev/null
    _cleared=1
  fi
  if [ -f "$_sys/users/0/device_policies.xml" ] && grep -q 'cloud\.shelly\.stargate' "$_sys/users/0/device_policies.xml" 2>/dev/null; then
    rm -f "$_sys/users/0/device_policies.xml"
    _cleared=1
  fi
  if [ "$_cleared" = 1 ]; then
    _state=${GWA_DIR:-/data/glassworks/agent}
    mkdir -p "$_state" 2>/dev/null && : > "$_state/stargate_owner_pending" 2>/dev/null
    say "boot: cleared Shelly Stargate device owner"
  fi
}

# Shelly's stock launcher (cloud.shelly.stargate) calls Settings.Global.putInt("adb_enabled", 0) on
# startup unless its debug flag is on, tearing down USB ADB (switching to MTP 2207:0007) right as Kiln
# connects. Disable and stop it before enabling ADB while Glassworks is not yet installed; Kiln's
# provision step disables it anyway, and Undo re-enables it.
frame_firstboot_pre_adb() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _stargate_disabled=0
  for _pkg in cloud.shelly.stargate cloud.shelly.placeholder; do
    if _out=$(pm disable-user --user 0 "$_pkg" 2>&1); then
      [ "$_pkg" = cloud.shelly.stargate ] && _stargate_disabled=1
    else
      log "disable $_pkg failed: $_out"
    fi
    am force-stop "$_pkg" >/dev/null 2>&1
  done
  # Remove the empty placeholder XML written by frame_boot only after Stargate is disabled so
  # /data/system is clean for `dpm set-device-owner` and Undo (keeping it on failure prevents
  # Stargate's `!exists || length==0` guard from triggering a reboot loop if HOME relaunches it).
  if [ "$_stargate_disabled" = 1 ]; then
    [ -f "$_sys/device_owner_2.xml" ] && grep -qx '<root />' "$_sys/device_owner_2.xml" 2>/dev/null && rm -f "$_sys/device_owner_2.xml"
    [ -f "$_sys/device_admins.xml" ] && grep -qx '<admins />' "$_sys/device_admins.xml" 2>/dev/null && rm -f "$_sys/device_admins.xml"
    rm -f "${GWA_DIR:-/data/glassworks/agent}/stargate_owner_pending" 2>/dev/null
  fi
}
