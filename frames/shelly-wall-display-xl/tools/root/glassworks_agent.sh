#!/system/bin/sh
# glassworks_agent: the Shelly Wall Display XL's frame agent (docs/frame-agent.md, frame-agent/README.md).
# Thin frame configuration and main loop over the shared frame-agent/glassworks_agent_lib.sh core:
# time-zone, bluetooth-address, hotspot-portal, /product RRO overlays (hotspot-name + boot-strings),
# USB ADB hardening and Manage's Security page.
#
# Runs in the glassworks_agent slot (frames/shelly-wall-display-xl/tools/root/glassworks.rc: root,
# u:r:su:s0, started at boot_completed, never exits). glassworks_loader.sh runs this file from the signed
# frame bundle (services/agent.sh) or the boot image's copy, passing GW_BOOT, GW_BUNDLE, GW_SOURCE, GW_DEV.
CONTRACT=1
BOOT=${GW_BOOT:-${0%/*}}
DIR=${GWA_DIR:-/data/glassworks/agent}
PUB_DIR=${GWA_PUB:-/data/glassworks-pub}
APP_DATA=${GWA_APP_DATA:-/data/data/dev.glassworks.shelly_xl}

# Runtime resource overlays on /product (frames/shelly-wall-display-xl/tools/root/overlays):
#   hotspot-name.apk  com.android.wifi.resources -> "Glassworks" (Glassworks_NNNN)
#   boot-strings.apk  framework-res -> "Glassworks is starting…" / "Glassworks is updating…"
OV_MOD_ID=glassworks_xl_overlays
OV_MOD_NAME="Glassworks overlays"
OV_MOD_DESC="The setup hotspot's name and the boot screen's words on the Shelly Wall Display XL (installed by the frame agent)"
OV_PART_DIR=system/product/overlay
OV_ENTRIES="hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings"
OV_ALLOW_BOOT=1
HN_PKG=dev.glassworks.shelly_xl.overlay.hotspotname
HN_OVERLAY_NAME=GlassworksHotspotName

if [ -n "${GW_AGENT_LIB:-}" ] && [ -f "$GW_AGENT_LIB" ]; then
  # shellcheck disable=SC1090
  . "$GW_AGENT_LIB"
elif [ -n "${GW_DEV:-}" ] && [ -f "${0%/*}/glassworks_agent_lib.sh" ]; then
  # shellcheck disable=SC1090
  . "${0%/*}/glassworks_agent_lib.sh"
elif [ -n "${GW_BUNDLE:-}" ] && [ -f "$GW_BUNDLE/services/agent_lib.sh" ]; then
  # shellcheck disable=SC1090
  . "$GW_BUNDLE/services/agent_lib.sh"
elif [ -f "$BOOT/glassworks_agent_lib.sh" ]; then
  # shellcheck disable=SC1090
  . "$BOOT/glassworks_agent_lib.sh"
elif [ -f "${0%/*}/glassworks_agent_lib.sh" ]; then
  # shellcheck disable=SC1090
  . "${0%/*}/glassworks_agent_lib.sh"
else
  log -t glassworks_agent "missing glassworks_agent_lib.sh" 2>/dev/null
  exit 1
fi

gw_prepare_dir
gw_announce_agent

tz_start
portal_start
ov_apply
adb_harden
adb_restore
adb_start
[ -n "$GWA_ONCE" ] && LOOPS=$GWA_ONCE   # tests: run this many loops, then exit
while true; do
  adb_harden
  adb_request
  adb_dialog_close
  adb_list
  bt_publish
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { loops_stop; exit 0; }; fi
  sleep ${GWA_SLEEP:-5}
done
