#!/system/bin/sh
# shellcheck disable=SC2034
# glassworks_agent: the Dahua VTH5341G-W's frame agent (docs/frame-agent.md).
# Thin frame configuration and main loop over frame-agent/glassworks_agent_lib.sh.
CONTRACT=1
BOOT=${GW_BOOT:-${0%/*}}
DIR=${GWA_DIR:-/data/glassworks/agent}
PUB_DIR=${GWA_PUB:-/data/glassworks-pub}
PKG=dev.glassworks.dahua_vth5341g
APP_DATA=${GWA_APP_DATA:-/data/data/$PKG}

# Static Android 8.1 framework-res RROs (tools/root/overlays): "Glassworks is starting…" / "Glassworks is updating…"
# boot strings and "Glassworks_NNNN" setup hotspot name. Android 8.1 scans /vendor/overlay top-level only (OV_FLAT=1).
OV_MOD_ID=glassworks_dahua_overlays
OV_MOD_NAME="Glassworks overlays"
OV_MOD_DESC="Boot screen strings and setup hotspot name on the Dahua VTH5341G-W (installed by the frame agent)"
OV_PART_DIR=system/vendor/overlay
OV_FLAT=1
OV_ENTRIES="hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings"
OV_ALLOW_BOOT=1
HN_PKG=dev.glassworks.overlay.dahua_vth5341g.hotspotname
HN_OVERLAY_NAME=GlassworksHotspotName
HN_LIVE_LIST=${GWA_HN_LIVE_LIST:-/data/resource-cache/overlays.list}
export ANIM_DST=/system/media/bootanimation.zip
# Android 8.1 ADB framework: UsbDebuggingManager log tag, IUsbManager.allowUsbDebugging (tx 17), no 7-day timeout.
ADB_LOG_TAG=UsbDebuggingManager
ADB_SVC=usb
ADB_ALLOW_TX=17
ADB_HAS_TIMEOUT=0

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
_src_lib "${GW_FRAME_SH:-}" frame.sh glassworks_frame.sh

gw_prepare_dir
gw_announce_agent

dahua_export_gpios
dahua_tune_perf
# Stock Dahua ships auto_time=0 (its own stopped daemon synced NTP); turn on Android's native NTP so clock stays synced.
[ "$(settings get global auto_time 2>/dev/null)" = 1 ] || settings put global auto_time 1 2>/dev/null || true

# Tests: one pass of each check, then exit (no background loops, no iptables).
if [ -n "${GWA_ONCE:-}" ]; then
  dahua_chown_outputs
  ov_apply
  adb_harden
  adb_restore
  optimize_request
  adb_request
  adb_dialog_close
  adb_list
  loops_stop
  exit 0
fi

trap 'loops_stop; exit 0' INT
trap 'loops_stop; gw_shutdown; exit 0' TERM
tz_start
portal_start
ov_apply
adb_harden
adb_restore
adb_start
LOOPS=${GWA_LOOPS:-}
while true; do
  dahua_chown_outputs
  adb_harden
  optimize_request
  adb_request
  adb_dialog_close
  adb_list
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { loops_stop; exit 0; }; fi
  adb_sleep "${GWA_SLEEP:-5}"
done
