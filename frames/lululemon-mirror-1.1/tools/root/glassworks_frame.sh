# Frame configuration and hooks for lululemon Studio Mirror 1.1, sourced by frame-agent scripts
# (glassworks_loader.sh, glassworks_update.sh, glassworks_firstboot.sh).
FRAME_ID=lululemon-mirror-1.1
# Never below the newest released frame bundle (FRAME-CHANGELOG.md): Kiln builds this boot image from main, which
# carries the same files as frame 1.1.7, so 0.1.0 made the app offer 1.1.7 to panels that already had it.
BOOT_FRAME_VERSION=1.1.9
PKG=dev.glassworks.generic_android
ACTIVITY=$PKG/dev.glassworks.generic.Launcher
# Mirror 1.1 keeps its 1080x1920 boot animation at /product/media/bootanimation.zip (read from super.img).
ANIM_DEFAULT=/product/media/bootanimation.zip
LONG_SLOTS="agent"
ONESHOT_SLOTS="firstboot update"
# Seed the installer's ADB key before adbd starts and enforce ro.adb.secure=1 (verified on stock adbd under
# orange boot, 2026-12-12, research/stock-android.md).
LOADER_ADB_SECURE=1
FIRSTBOOT_REAUTH_ADB=1
FIRSTBOOT_USB_BOUNCE=1

# Runs inside glassworks_loader.sh boot under u:r:magisk:s0:
# 1. Stage Magisk's own busybox into /data/adb/magisk/busybox (init itself gets avc: denied on adb_data_file
#    under SELinux Enforcing Android 10, verified live 2026-12-12).
# 2. Ensure /data/misc/adb and /data/misc/adb/adb_keys carry exact adb_keys_file labels and 2750/0640
#    system:shell modes so Enforcing adbd loads the baked-in installer key on boot 1.
frame_boot() {
  if [ -f "$HERE/magisk-busybox" ] && [ -d /data/adb ]; then
    mkdir -p /data/adb/magisk 2>/dev/null
    cp -f "$HERE/magisk-busybox" /data/adb/magisk/busybox 2>/dev/null
    chmod 0755 /data/adb/magisk/busybox 2>/dev/null
  fi
  _ak=${GW_ADB_KEYS:-/data/misc/adb/adb_keys}
  _ad=${_ak%/*}
  if [ -d "$_ad" ]; then
    chown 1000:2000 "$_ad" 2>/dev/null
    chmod 2750 "$_ad" 2>/dev/null
    chcon u:object_r:adb_keys_file:s0 "$_ad" 2>/dev/null || restorecon "$_ad" 2>/dev/null
  fi
  if [ -f "$_ak" ]; then
    chown 1000:2000 "$_ak" 2>/dev/null
    chmod 0640 "$_ak" 2>/dev/null
    chcon u:object_r:adb_keys_file:s0 "$_ak" 2>/dev/null || restorecon "$_ak" 2>/dev/null
  fi
  # adbd reads /adb_keys at each connection, before /data/misc/adb/adb_keys. A file in RAM goes over it: the installer's
  # key, so first-boot WebUSB ADB works without an on-screen prompt, or nothing once that key was removed on Manage. Empty
  # too, because the stock file holds the maker's own key. The agent then adds the allowed computers
  # (glassworks_agent.sh). adb_auth=off: left as stock.
  _ar=${GW_ADB_ROOT:-/adb_keys}
  if [ -f "$_ar" ] && [ "$(getprop persist.glassworks.adb_auth 2>/dev/null)" != off ]; then
    # adb-revoked without a line: the key was allowed again.
    if [ -s "${ROOT:-/data/glassworks}/agent/adb-revoked" ]; then true 2>/dev/null > "$HERE/gw_adb_keys"
    else cat "$HERE/glassworks_adb_keys" 2>/dev/null > "$HERE/gw_adb_keys"; fi
    chmod 0644 "$HERE/gw_adb_keys" 2>/dev/null
    chcon u:object_r:adb_keys_file:s0 "$HERE/gw_adb_keys" 2>/dev/null || true
    mount -o bind "$HERE/gw_adb_keys" "$_ar" 2>/dev/null || true
  fi
}

# Pre-app background/updater Mirror packages safe to disable before dev.glassworks.generic_android is installed.
# Leave com.mirror.launcher and persistent co.mirror.elevator/com.mirror.services enabled until Kiln's
# provision step installs Glassworks and sets it as HOME (disabling the sole HOME / persistent app before
# Glassworks is installed triggers Android 10 RescueParty on first boot, verified live 2026-12-12).
MIRROR_PRE_ADB_PACKAGES="com.mirror.watchdog co.mirror.mirrorAp com.mirror.mirrorupdater co.mirror.datacap co.mirror.otaupdater"

frame_firstboot_pre_adb() {
  for _pkg in $MIRROR_PRE_ADB_PACKAGES; do
    if ! _out=$(pm disable-user --user 0 "$_pkg" 2>&1); then
      log "disable $_pkg failed: $_out"
    fi
    am force-stop "$_pkg" >/dev/null 2>&1
  done
  # Ensure adbd reloads /data/misc/adb/adb_keys with adb_keys_file SELinux label on first boot.
  _ak=${GWF_ADB_KEYS:-/data/misc/adb/adb_keys}
  _ad=${_ak%/*}
  if [ -d "$_ad" ]; then
    chown 1000:2000 "$_ad" 2>/dev/null
    chmod 2750 "$_ad" 2>/dev/null
    chcon u:object_r:adb_keys_file:s0 "$_ad" 2>/dev/null || restorecon "$_ad" 2>/dev/null
  fi
  if [ -f "$_ak" ]; then
    chown 1000:2000 "$_ak" 2>/dev/null
    chmod 0640 "$_ak" 2>/dev/null
    chcon u:object_r:adb_keys_file:s0 "$_ak" 2>/dev/null || restorecon "$_ak" 2>/dev/null
  fi
}
