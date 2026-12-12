#!/system/bin/sh
# glassworks_agent: the NSPanel Pro 120's frame agent (docs/frame-agent.md, frame-agent/README.md), over the shared
# frame-agent/glassworks_agent_lib.sh core: time-zone, bluetooth-address, hotspot-portal and USB ADB hardening (TCP ADB
# closed, ro.adb.secure=1: stock 3.7.0 opens network ADB on 5555 and doesn't ask for keys). It never changes HOME,
# device policy or the radio (SONOFF's Zigbee service keeps it until the 120's protocol is verified).
#
# Not here, on purpose: hotspot-name (the Wall Display XL's is an Android 11 overlay on com.android.wifi.resources,
# which Android 8.1 doesn't have) and Manage's "allow this computer" (the library follows AdbDebuggingManager and
# IAdbManager, Android 11; 8.1 has UsbDebuggingManager), so the app doesn't wire AgentAdbComputers on this frame.
#
# Runs in the glassworks_agent slot (glassworks.rc: root, u:r:su:s0, started at boot_completed, never exits).
# glassworks_loader.sh runs this file from the signed frame bundle (services/agent.sh) or the boot image's copy,
# passing GW_BOOT, GW_BUNDLE, GW_SOURCE, GW_DEV.
# shellcheck disable=SC2034  # CONTRACT, DIR, PUB_DIR and APP_DATA are read by glassworks_agent_lib.sh, sourced below
CONTRACT=1
BOOT=${GW_BOOT:-${0%/*}}
DIR=${GWA_DIR:-/data/glassworks/agent}
PUB_DIR=${GWA_PUB:-/data/glassworks-pub}
APP_DATA=${GWA_APP_DATA:-/data/data/dev.glassworks.nspanel_pro_120}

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

[ "$(getprop ro.glassworks.frame.id)" = sonoff-nspanel-pro-120 ] || exit 1
gw_prepare_dir
gw_announce_agent

# tests: one pass of each check, then exit (no background loops, no iptables)
if [ -n "$GWA_ONCE" ]; then
  tz_check
  adb_harden
  bt_publish
  exit 0
fi

tz_start
portal_start
adb_harden
while true; do
  adb_harden
  bt_publish
  sleep ${GWA_SLEEP:-5}
done
