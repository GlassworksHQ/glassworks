# Frame configuration and hooks for lululemon Studio Mirror 1.1, sourced by frame-agent scripts
# (glassworks_loader.sh, glassworks_update.sh, glassworks_firstboot.sh).
FRAME_ID=lululemon-mirror-1.1
BOOT_FRAME_VERSION=0.1.0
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

# All 8 stock Mirror packages: co.mirror.elevator (persistent=true) keeps com.mirror.services and
# com.mirror.watchdog alive, and com.mirror.services lock-tasks com.mirror.launcher when Device Owner.
# Disabling all 8 with pm disable-user (never uninstall) frees RAM and stops Mirror's SoftAP/setup ports
# while keeping factory Undo reversible (verified live in RAM, 2026-12-12).
MIRROR_PACKAGES="com.mirror.launcher co.mirror.elevator com.mirror.services com.mirror.watchdog co.mirror.mirrorAp com.mirror.mirrorupdater co.mirror.datacap co.mirror.otaupdater"

frame_firstboot_pre_adb() {
  for _pkg in $MIRROR_PACKAGES; do
    if ! _out=$(pm disable-user --user 0 "$_pkg" 2>&1); then
      log "disable $_pkg failed: $_out"
    fi
    am force-stop "$_pkg" >/dev/null 2>&1
  done
}
