#!/system/bin/sh
# shellcheck disable=SC2034
# glassworks_agent: the Shelly Wall Display X2i's frame agent (docs/frame-agent.md).
# Thin frame configuration and main loop over frame-agent/glassworks_agent_lib.sh and
# frame-agent/glassworks_shelly_stargate_lib.sh.
CONTRACT=1
BOOT=${GW_BOOT:-${0%/*}}
DIR=${GWA_DIR:-/data/glassworks/agent}
PUB_DIR=${GWA_PUB:-/data/glassworks-pub}
PKG=dev.glassworks.shelly_x2i
APP_DATA=${GWA_APP_DATA:-/data/data/$PKG}

OV_MOD_ID=glassworks_x2i_overlays
OV_MOD_NAME="Glassworks overlays"
OV_MOD_DESC="The setup hotspot's name and the boot screen's words on the Shelly Wall Display X2i (installed by the frame agent)"
OV_PART_DIR=system/product/overlay
OV_ENTRIES="hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings"
OV_ALLOW_BOOT=1
# Android 11 Shelly WallDisplayV2 panels (XL, X1i, X2i) share the same static RRO APKs
# (targetPackage=com.android.wifi.resources / android; no XL-specific strings or code).
HN_PKG=dev.glassworks.shelly_xl.overlay.hotspotname
HN_OVERLAY_NAME=GlassworksHotspotName
export ANIM_DST=/odm/media/bootanimation.zip

_src_lib() {
  _env=$1; _bundle=$2; _name=$3
  if [ -n "$_env" ] && [ -f "$_env" ]; then
    # shellcheck disable=SC1090
    . "$_env"
  elif [ -n "${GW_DEV:-}" ] && [ -f "${0%/*}/$_name" ]; then
    # shellcheck disable=SC1090
    . "${0%/*}/$_name"
  elif [ -n "${GW_BUNDLE:-}" ] && [ -f "$GW_BUNDLE/services/$_bundle" ]; then
    # shellcheck disable=SC1090
    . "$GW_BUNDLE/services/$_bundle"
  elif [ -f "$BOOT/$_name" ]; then
    # shellcheck disable=SC1090
    . "$BOOT/$_name"
  elif [ -f "${0%/*}/$_name" ]; then
    # shellcheck disable=SC1090
    . "${0%/*}/$_name"
  else
    log -t glassworks_agent "missing $_name" 2>/dev/null
    exit 1
  fi
}

_src_lib "${GW_AGENT_LIB:-}" agent_lib.sh glassworks_agent_lib.sh
_src_lib "${GW_SHELLY_LIB:-}" shelly_stargate_lib.sh glassworks_shelly_stargate_lib.sh

gw_prepare_dir
gw_announce_agent

stargate_owner_cleanup
tz_start
portal_start
ov_apply
adb_harden
adb_restore
adb_start
[ -n "$GWA_ONCE" ] && LOOPS=$GWA_ONCE
while true; do
  adb_harden
  optimize_request
  adb_request
  adb_dialog_close
  adb_list
  bt_publish
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { loops_stop; exit 0; }; fi
  adb_sleep "${GWA_SLEEP:-5}"
done
