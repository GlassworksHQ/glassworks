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
# No compile after an update (frame-agent/glassworks_update.sh): it was built and measured on the S1's Android 10 and
# hasn't run on the XL's Android 11 yet, so the XL keeps installing updates as it did before it.
COMPILE_AFTER_UPDATE=0

# Shelly's stock launcher (cloud.shelly.stargate) calls Settings.Global.putInt("adb_enabled", 0) on
# startup unless its debug flag is on, tearing down USB ADB (switching to MTP 2207:0007) right as Kiln
# connects. Disable and stop it before enabling ADB while Glassworks is not yet installed; Kiln's
# provision step disables it anyway, and Undo re-enables it.
frame_firstboot_pre_adb() {
  pm disable-user --user 0 cloud.shelly.stargate >/dev/null 2>&1
  am force-stop cloud.shelly.stargate >/dev/null 2>&1
}
