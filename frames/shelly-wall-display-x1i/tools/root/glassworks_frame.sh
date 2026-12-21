# Frame configuration and hooks for Shelly Wall Display X1i (Cally), sourced by frame-agent scripts.
FRAME_ID=shelly-wall-display-x1i
BOOT_FRAME_VERSION=0.1.0
PKG=dev.glassworks.shelly_x1i
ACTIVITY=$PKG/dev.glassworks.shellyx1i.Launcher
# Stock X1i keeps its boot animation on /odm (verified from stock odm.img, 2026-12-20).
ANIM_DEFAULT=/odm/media/bootanimation.zip
LONG_SLOTS="agent"
ONESHOT_SLOTS="firstboot update"
# Stock Cally vendor/build.prop sets ro.adb.secure=0: seed the installer's key and enforce ro.adb.secure=1 at boot.
LOADER_ADB_SECURE=1
FIRSTBOOT_REAUTH_ADB=1
FIRSTBOOT_REPLACE_MTP=1
FIRSTBOOT_USB_BOUNCE=1

_x1i_here=${0%/*}
if [ -n "${GW_SHELLY_LIB:-}" ] && [ -f "$GW_SHELLY_LIB" ]; then
  # shellcheck disable=SC1090
  . "$GW_SHELLY_LIB"
elif [ -n "${GW_BUNDLE:-}" ] && [ -f "$GW_BUNDLE/services/shelly_stargate_lib.sh" ]; then
  # shellcheck disable=SC1090
  . "$GW_BUNDLE/services/shelly_stargate_lib.sh"
elif [ -n "${GW_BOOT:-}" ] && [ -f "$GW_BOOT/glassworks_shelly_stargate_lib.sh" ]; then
  # shellcheck disable=SC1090
  . "$GW_BOOT/glassworks_shelly_stargate_lib.sh"
elif [ -f "$_x1i_here/glassworks_shelly_stargate_lib.sh" ]; then
  # shellcheck disable=SC1090
  . "$_x1i_here/glassworks_shelly_stargate_lib.sh"
elif [ -n "${HERE:-}" ] && [ -f "$HERE/glassworks_shelly_stargate_lib.sh" ]; then
  # shellcheck disable=SC1090
  . "$HERE/glassworks_shelly_stargate_lib.sh"
fi

if [ "${1:-}" = "boot-late" ]; then
  say() { echo "glassworks_frame: $*" >> "${GW_KMSG:-/dev/kmsg}" 2>/dev/null; }
  frame_boot_late
fi
