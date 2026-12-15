# Frame configuration for the SONOFF NSPanel Pro 120, sourced by the shared frame-agent scripts
# (glassworks_loader.sh, glassworks_update.sh, glassworks_firstboot.sh).
# shellcheck disable=SC2034  # every variable here is read by the scripts that source this file
FRAME_ID=sonoff-nspanel-pro-120
# 0.3.0: matches the 0.3.0 signed frame bundle (Network ADB, Zigbee coordinator mode over TCP, and hybrid verifier),
# so fresh Kiln installs report 0.3.0 instead of offering a redundant 0.2.0 -> 0.3.0 frame update.
BOOT_FRAME_VERSION=0.3.0
PKG=dev.glassworks.nspanel_pro_120
ACTIVITY=$PKG/dev.glassworks.nspanel120.Launcher
ANIM_DEFAULT=/oem/media/bootanimation.zip
LONG_SLOTS=agent
ONESHOT_SLOTS="firstboot update"
# Stock 3.7.0 sets ro.adb.secure=0: seed the installer's key and enforce ro.adb.secure=1 at boot.
LOADER_ADB_SECURE=1
