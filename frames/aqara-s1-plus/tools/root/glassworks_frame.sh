# Frame configuration for Aqara Panel Hub S1 Plus, sourced by frame-agent scripts
# (glassworks_loader.sh, glassworks_update.sh, glassworks_firstboot.sh).
FRAME_ID=aqara-s1-plus
BOOT_FRAME_VERSION=1.0.0
PKG=sh.edm.s1kiosk
ACTIVITY=$PKG/.MainActivity
ANIM_DEFAULT=/system/media/bootanimation.zip
LONG_SLOTS="agent netwatch svc1 svc2"
ONESHOT_SLOTS="firstboot update"
LOADER_ADB_SECURE=0
# A panel set up by a 0.4.3 boot image: provisioning ran then. TODO(#528): drop with the old names.
FIRSTBOOT_OLD_MARK=${GWF_OLD:-/data/s1kiosk}/.firstboot-done
FIRSTBOOT_REAUTH_ADB=0
FIRSTBOOT_USB_BOUNCE=0
