#!/system/bin/sh
# glassworks_agent: the lululemon Studio Mirror 1.1's frame agent (docs/frame-agent.md, frame-agent/README.md).
# Thin frame configuration and main loop over the shared frame-agent/glassworks_agent_lib.sh core:
# time-zone, bluetooth-address, hotspot-portal (IPv4-only: Mirror 1.1's Linux 5.4.47 kernel omits
# CONFIG_IP6_NF_NAT, verified live 2026-12-12), /product RRO overlay (hotspot name + boot strings in one
# Android 10 framework-res RRO), and USB ADB key management.
#
# Runs in the glassworks_agent slot (frames/lululemon-mirror-1.1/tools/root/glassworks.rc: root,
# u:r:magisk:s0, started at boot_completed, never exits).
CONTRACT=1
BOOT=${GW_BOOT:-${0%/*}}
DIR=${GWA_DIR:-/data/glassworks/agent}
PUB_DIR=${GWA_PUB:-/data/glassworks-pub}
APP_DATA=${GWA_APP_DATA:-/data/data/dev.glassworks.generic_android}

# Single static /product RRO targeting android (framework-res.apk): on Android 10 both the boot strings
# ("Mirror is starting…" / "Mirror is updating…") and wifi_localhotspot_configure_ssid_default ("AndroidShare")
# live in /system/framework/framework-res.apk (read from super.img, 2026-12-12, research/stock-android.md).
OV_MOD_ID=glassworks_mirror11_overlays
OV_MOD_NAME="Glassworks overlays"
OV_MOD_DESC="The setup hotspot's name and the boot screen's words on the lululemon Studio Mirror 1.1 (installed by the frame agent)"
OV_PART_DIR=system/product/overlay
OV_ENTRIES="hotspot-name.apk:GlassworksHotspotName"
OV_ALLOW_BOOT=1
HN_PKG=dev.glassworks.mirror11.overlay.framework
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
mirror11_adb_revoke_sync() {
  if [ -f "$DIR/adb-revoked" ] || [ "$(getprop persist.glassworks.adb_auth 2>/dev/null)" = off ]; then
    if grep -q ' /adb_keys ' /proc/mounts 2>/dev/null; then
      umount /adb_keys 2>/dev/null && setprop ctl.restart adbd 2>/dev/null
    fi
  fi
}

[ -n "$GWA_ONCE" ] && LOOPS=$GWA_ONCE   # tests: run this many loops, then exit
while true; do
  adb_harden
  adb_request
  mirror11_adb_revoke_sync
  adb_dialog_close
  adb_list
  bt_publish
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { loops_stop; exit 0; }; fi
  sleep ${GWA_SLEEP:-5}
done
