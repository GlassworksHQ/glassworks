# shellcheck shell=sh
# shellcheck disable=SC2034
# Frame configuration for SONOFF NSPanel Pro (Gen 2), sourced by frame-agent scripts.
FRAME_ID=sonoff-nspanel-pro-gen2
BOOT_FRAME_VERSION=0.1.0
PKG=dev.glassworks.nspanel_pro_gen2
ACTIVITY=$PKG/dev.glassworks.nspanelgen2.Launcher
# Stock Gen 2 keeps its boot animation on /odm (verified on stock 4.7.0 / ns_relay_4.7.0, 2026-12-21).
ANIM_DEFAULT=/odm/media/bootanimation.zip
LONG_SLOTS="agent"
ONESHOT_SLOTS="firstboot update"
# Stock 4.7.0 is userdebug with ro.adb.secure=0: seed the installer's key and enforce ro.adb.secure=1 at boot.
LOADER_ADB_SECURE=1
FIRSTBOOT_REAUTH_ADB=1
FIRSTBOOT_REPLACE_MTP=1
FIRSTBOOT_USB_BOUNCE=1
