#!/system/bin/sh
# Android init starts this slot after boot completes. It never changes HOME or device policy.
BOOT=${GW_BOOT:-${0%/*}}
# shellcheck disable=SC1091
. "$BOOT/glassworks_agent_lib.sh" || exit 1
# Read by gw_announce_agent in the sourced library.
# shellcheck disable=SC2034
CONTRACT=1
[ "$(getprop ro.glassworks.frame.id)" = sonoff-nspanel-pro-120 ] || exit 1
gw_announce_agent
if [ -n "$GWA_ONCE" ]; then
  tz_check
  exit 0
fi
tz_start
wait "$TZ_PID"
