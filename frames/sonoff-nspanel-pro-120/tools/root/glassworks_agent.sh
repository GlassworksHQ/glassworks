#!/system/bin/sh
# glassworks_agent: the NSPanel Pro 120's frame agent (docs/frame-agent.md, frame-agent/README.md), over the shared
# frame-agent/glassworks_agent_lib.sh core: time-zone, bluetooth-address, hotspot-portal, hotspot-name, USB ADB
# hardening (TCP ADB closed, ro.adb.secure=1: stock 3.7.0 opens network ADB on 5555 and doesn't ask for keys), and
# Zigbee coordinator mode over TCP (glassworks_radio.sh: radio-mode, radio-firewall). It never changes HOME or device
# policy, and leaves SONOFF's Zigbee stack alone while radio_mode is off.
#
# Manages USB & Network ADB keys for Manage's Security page using Android 8.1's UsbDebuggingManager
# and IUsbManager.allowUsbDebugging (service call usb 17; no 7-day key timeout on Android 8.1).
#
# Runs in the glassworks_agent slot (glassworks.rc: root, u:r:su:s0, started at boot_completed, never exits).
# glassworks_loader.sh runs this file from the signed frame bundle (services/agent.sh) or the boot image's copy,
# passing GW_BOOT, GW_BUNDLE, GW_SOURCE, GW_DEV.
# shellcheck disable=SC2034  # CONTRACT, DIR, PUB_DIR, APP_DATA, RBUNDLE, DEV and ZR_VENDOR_DATA are read by sourced libs
# Contract v1 (boot image, no radio bundle yet) or v2 (with glassworks_radio.sh from a signed frame bundle).
CONTRACT=1
HAS_RADIO=0
BOOT=${GW_BOOT:-${0%/*}}
RBUNDLE=${GW_BUNDLE:-}
DEV=${GW_DEV:+${0%/*}}
DIR=${GWA_DIR:-/data/glassworks/agent}
PUB_DIR=${GWA_PUB:-/data/glassworks-pub}
APP_DATA=${GWA_APP_DATA:-/data/data/dev.glassworks.nspanel_pro_120}
GWR_VENDOR_DATA=${GWR_VENDOR_DATA:-/data/vendor/siliconlabs_host}

# hotspot-name (tools/root/overlays): a framework-res overlay, "Glassworks" for Android 8.1's local-only hotspot
# (Glassworks_NNNN, not AndroidShare_NNNN). 8.1 applies framework overlays only from the top level of /vendor/overlay
# (zygote's idmap --scan, which writes the ones it applied to overlays.list each boot), so the module holds
# system/vendor/overlay/GlassworksHotspotName.apk, flat, and the status comes from overlays.list (what zygote applied
# this boot) rather than 8.1's `cmd overlay`. persist.glassworks.hotspot_name=android undoes it.
OV_MOD_ID=glassworks_nspanel_overlays
OV_MOD_NAME="Glassworks overlays"
OV_MOD_DESC="The setup hotspot's name on the SONOFF NSPanel Pro 120 (installed by the frame agent)"
OV_PART_DIR=system/vendor/overlay
OV_FLAT=1
OV_ENTRIES="hotspot-name.apk:GlassworksHotspotName"
OV_ALLOW_BOOT=1
HN_PKG=dev.glassworks.overlay.nspanel_pro_120.hotspotname
HN_OVERLAY_NAME=GlassworksHotspotName
HN_LIVE_LIST=${GWA_HN_LIVE_LIST:-/data/resource-cache/overlays.list}
# Android 8.1 ADB framework: UsbDebuggingManager log tag, IUsbManager.allowUsbDebugging (tx 17), no 7-day timeout.
ADB_LOG_TAG=UsbDebuggingManager
ADB_SVC=usb
ADB_ALLOW_TX=17
ADB_HAS_TIMEOUT=0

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
else
  log -t glassworks_agent "missing glassworks_agent_lib.sh" 2>/dev/null
  exit 1
fi

# glassworks_radio.sh ships in signed frame bundles (alongside bin/glassworks_serial_bridge), not in the Kiln boot
# image. When absent on a fresh install, stay at CONTRACT=1 so TZ/BT/hotspot/ADB work until the first frame bundle lands.
if [ -n "${GW_RADIO_LIB:-}" ] && [ -f "$GW_RADIO_LIB" ]; then
  # shellcheck disable=SC1090
  . "$GW_RADIO_LIB"
  HAS_RADIO=1; CONTRACT=2
elif [ -n "$DEV" ] && [ -f "$DEV/glassworks_radio.sh" ]; then
  # shellcheck disable=SC1090
  . "$DEV/glassworks_radio.sh"
  HAS_RADIO=1; CONTRACT=2
elif [ -n "$RBUNDLE" ] && [ -f "$RBUNDLE/services/radio.sh" ]; then
  # shellcheck disable=SC1090
  . "$RBUNDLE/services/radio.sh"
  HAS_RADIO=1; CONTRACT=2
elif [ -f "$BOOT/glassworks_radio.sh" ]; then
  # shellcheck disable=SC1090
  . "$BOOT/glassworks_radio.sh"
  HAS_RADIO=1; CONTRACT=2
fi

[ "$(getprop ro.glassworks.frame.id)" = sonoff-nspanel-pro-120 ] || exit 1
gw_prepare_dir
gw_announce_agent

# tests: one pass of each check, then exit (no background loops, no iptables)
if [ -n "$GWA_ONCE" ]; then
  tz_check
  if [ "$HAS_RADIO" = 1 ]; then zr_check; fi
  ov_apply
  adb_harden
  adb_restore
  adb_request
  adb_dialog_close
  adb_list
  bt_publish
  exit 0
fi

trap 'if [ "$HAS_RADIO" = 1 ]; then zr_stop; fi; loops_stop; exit 0' TERM INT
tz_start
portal_start
if [ "$HAS_RADIO" = 1 ]; then zr_start; fi
ov_apply
adb_harden
adb_restore
adb_start
LOOPS=${GWA_LOOPS:-}
while true; do
  adb_harden
  adb_request
  adb_dialog_close
  adb_list
  bt_publish
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { if [ "$HAS_RADIO" = 1 ]; then zr_stop; fi; loops_stop; exit 0; }; fi
  adb_sleep ${GWA_SLEEP:-5}
done
