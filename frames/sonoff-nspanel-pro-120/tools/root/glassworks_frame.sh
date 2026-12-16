# Frame configuration for the SONOFF NSPanel Pro 120, sourced by the shared frame-agent scripts
# (glassworks_loader.sh, glassworks_update.sh, glassworks_firstboot.sh).
# shellcheck disable=SC2034  # every variable here is read by the scripts that source this file
FRAME_ID=sonoff-nspanel-pro-120
# 0.5.0 includes the radio hosts and both application images. SONOFF's rollback GBL stays on the panel.
BOOT_FRAME_VERSION=0.5.0
PKG=dev.glassworks.nspanel_pro_120
ACTIVITY=$PKG/dev.glassworks.nspanel120.Launcher
ANIM_DEFAULT=/oem/media/bootanimation.zip
LONG_SLOTS=agent
ONESHOT_SLOTS="firstboot update"
# Stock 3.7.0 sets ro.adb.secure=0: seed the installer's key and enforce ro.adb.secure=1 at boot.
LOADER_ADB_SECURE=1
