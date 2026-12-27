#!/system/bin/sh
# glassworks_agent: the NSPanel Pro 120's frame agent (docs/frame-agent.md, frame-agent/README.md), over the shared
# frame-agent/glassworks_agent_lib.sh core: time-zone, bluetooth-address, hotspot-portal, hotspot-name, USB ADB
# hardening (TCP ADB closed, ro.adb.secure=1: stock 3.7.0 opens network ADB on 5555 and doesn't ask for keys), and
# radio modes (glassworks_radio.sh and glassworks_modes.sh, signed or from the boot image). It restores Glassworks HOME
# after a crash and leaves device policy alone. While Glassworks is HOME it keeps SONOFF's app stopped (it downloads SONOFF's
# firmware updates by itself) and
# ends SONOFF's daemonsu (unprompted root for any app); see va_check and vs_check below. With radio_mode off it leaves
# SONOFF's 3.x Zigbee stack (zgateway) alone; on 4.x that stack lives in SONOFF's app.
#
# Manages USB & Network ADB keys for Manage's Security page using Android 8.1's UsbDebuggingManager
# and IUsbManager.allowUsbDebugging (service call usb 17; no 7-day key timeout on Android 8.1).
#
# Runs in the glassworks_agent slot (glassworks.rc: root, u:r:su:s0, started at boot_completed, never exits).
# glassworks_loader.sh runs this file from the signed frame bundle (services/agent.sh) or the boot image's copy,
# passing GW_BOOT, GW_BUNDLE, GW_SOURCE, GW_DEV.
# shellcheck disable=SC2034  # CONTRACT, DIR, PUB_DIR, APP_DATA, RBUNDLE, DEV and ZR_VENDOR_DATA are read by sourced libs
# Contract v1 without radio, v2 with coordinator, v3 with mode firmware and a SONOFF rollback image.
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

# Load glassworks_radio.sh from dev, the active signed frame bundle, or the boot image. If absent, stay at CONTRACT=1
# so TZ/BT/hotspot/ADB/updates still work instead of crash-looping.
modes=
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
  modes=$RBUNDLE/services/modes.sh
elif [ -f "$BOOT/glassworks_radio.sh" ]; then
  # shellcheck disable=SC1090
  . "$BOOT/glassworks_radio.sh"
  HAS_RADIO=1; CONTRACT=2
  RBUNDLE=""  # Never mix boot helpers with hosts from a partial bundle.
  modes=$BOOT/glassworks_modes.sh
fi
if [ -n "$modes" ] && [ -f "$modes" ]; then
  # shellcheck disable=SC1090
  . "$modes"
  if zr_in_app && zr_ncp_source; then CONTRACT=3; fi
fi

# --- SONOFF's app and daemonsu (research/hardware.md, "Stock 4.5.3 and the 4.10.0 update") -------------------------
# SONOFF's app (com.eWeLinkControlPanel) downloads SONOFF's firmware updates by itself (about 315 MB for 4.5.3 ->
# 4.10.0) and offers to install them. An update that installs over a Glassworks panel would at best fail on the
# patched boot, and on stock 4.x the app also runs SONOFF's Zigbee stack. So while Glassworks is HOME, the agent keeps
# the app stopped (am force-stop, which also drops its alarms and jobs) and clears update packages it downloaded
# earlier. persist.glassworks.vendor_app=running leaves it alone, except while a radio role or recovery needs the UART on 4.x.
# Never while Glassworks isn't HOME: then SONOFF's app is the only launcher, and Undo hands HOME back to it before
# restoring the stock boot. Nothing here survives Undo: the stock boot has no agent, and the app starts with HOME.
VA_PKG=${GWA_VA_PKG:-com.eWeLinkControlPanel}
VA_PROP=persist.glassworks.vendor_app
VA_STATUS=sys.glassworks.vendor_app.status
VA_OTA=${GWA_VA_OTA:-/data/data/$VA_PKG/files/ota}
VA_ZGATEWAY=${GWR_HOST_BIN:-/vendor/bin/siliconlabs_host/zgateway}   # 3.x's Zigbee host; 4.x moved it into the app
VA_APP=dev.glassworks.nspanel_pro_120
VA_HOME=$VA_APP/dev.glassworks.nspanel120.Launcher
VA_HOLD=${GWA_HOME_HOLD:-/data/local/tmp/glassworks-home-hold}
VA_SHOWN=-; VA_STOPS=0; VA_ACTIVE=""; VA_OTA_DONE=""
# Stock firmware runs SONOFF's SuperSU-style daemonsu as root, and /system/xbin/su then gives any app root without
# asking (read on stock 4.5.3, 2026-12-15). rootsudaemon.sh (init's rootservice) starts it and also clears the
# five-boot counter, so the agent leaves rootservice alone and ends daemonsu once rootservice is done.
VS_STATUS=sys.glassworks.vendor_su.status
VS_SHOWN=-

gw_find() { # pattern: pids whose program (or script, when run by a shell) matches the shell pattern
  ps -A -o pid= -o args= 2>/dev/null | while read -r p_ a_ b_ rest_; do
    w_=${a_##*/}
    case "$w_" in sh|mksh|bash|dash) w_=${b_##*/} ;; esac
    # shellcheck disable=SC2254  # $1 is a pattern on purpose
    case "$w_" in $1) [ "$p_" != "$$" ] && echo "$p_" ;; esac
  done
}

va_say() { [ "$1" = "$VA_SHOWN" ] && return 0; VA_SHOWN=$1; setp $VA_STATUS "$1"; say "SONOFF's app: $1"; }
va_resolve() {
  cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN "$@" 2>/dev/null | tail -1
}
# Only the main loop changes the HOME preference.
va_home_ok() { [ "$(va_resolve)" = "$VA_HOME" ]; }
va_start_home() {
  am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1
}
va_after_stop() {
  # Android 8.1 can leave a finishing eWeLink activity above the resumed launcher
  # with no focused window. Check once per stop and leave other windows alone.
  [ ! -e "$VA_HOLD" ] || return 0
  sleep 0.5
  case "$(adb_focus)" in
    *mCurrentFocus=null|*"mCurrentFocus=Window{"*" $VA_PKG/"*|*"mCurrentFocus=Window{"*" $VA_PKG}") ;;
    *) return 0 ;;
  esac
  va_home_ok && [ ! -e "$VA_HOLD" ] || return 0
  say "Glassworks lost focus after stopping SONOFF's app, starting HOME"
  va_start_home
}
va_ensure_home() {
  va_home_ok && return 0
  # Kiln holds HOME during install, rollback and Undo, including across an interrupted handover.
  [ ! -e "$VA_HOLD" ] || return 1
  [ "$(va_resolve -p "$VA_APP")" = "$VA_HOME" ] || return 1
  [ ! -e "$VA_HOLD" ] || return 1
  cmd package set-home-activity "$VA_HOME" >/dev/null 2>&1 || return 1
  va_home_ok || return 1
  # A changed preference alone leaves the chooser on screen.
  va_start_home
  say "Restored Glassworks as the home screen"
  return 0
}
va_wanted() { # 0 when the app should stay stopped
  [ "$(getprop $VA_PROP)" != running ] && return 0
  [ ! -e "$VA_ZGATEWAY" ] || return 1
  [ -e "$DIR/radio/nonstock" ] && return 0
  case "$(getprop persist.glassworks.radio_mode)" in
    zigbee_tcp|zigbee_router|thread|thread_router) return 0 ;;
  esac
  return 1
}
va_check() {
  if ! va_ensure_home; then VA_ACTIVE=""; va_say "running: Glassworks isn't the home screen"; return 0; fi
  if ! va_wanted; then VA_ACTIVE=""; va_say running; return 0; fi
  if [ -z "$VA_ACTIVE" ] || [ -n "$(gw_find "$VA_PKG")" ]; then
    if ! am force-stop "$VA_PKG" >/dev/null 2>&1; then va_say "error: force-stop failed"; return 0; fi
    va_after_stop
    VA_ACTIVE=1; VA_OTA_DONE=""
    VA_STOPS=$((VA_STOPS+1))
    [ "$VA_STOPS" = 1 ] || [ $((VA_STOPS % 50)) = 0 ] && say "SONOFF's app: stopped it ($VA_STOPS this boot)"
  fi
  if [ -z "$VA_OTA_DONE" ]; then
    for f_ in "$VA_OTA"/*.apk "$VA_OTA"/*.zip "$VA_OTA"/*.tmp; do
      [ -f "$f_" ] || continue
      rm -f "$f_" || { va_say "error: update cleanup failed"; return 0; }
      say "SONOFF's app: removed downloaded update ${f_##*/}"
    done
    VA_OTA_DONE=1
  fi
  va_say stopped
}

vs_say() { [ "$1" = "$VS_SHOWN" ] && return 0; VS_SHOWN=$1; setp $VS_STATUS "$1"; say "daemonsu: $1"; }
vs_check() {
  [ "$(getprop init.svc.rootservice)" = running ] && { vs_say "waiting for rootservice"; return 0; }
  p_=$(gw_find 'daemonsu*')
  if [ -n "$p_" ]; then
    # shellcheck disable=SC2086  # one pid per word
    kill -KILL $p_ 2>/dev/null
    sleep 0.2
    [ -n "$(gw_find 'daemonsu*')" ] && { vs_say "error: daemonsu still runs"; return 0; }
    say "daemonsu: stopped SONOFF's root daemon"
  fi
  vs_say off
}

[ "$(getprop ro.glassworks.frame.id)" = sonoff-nspanel-pro-120 ] || exit 1
gw_agent_busy() {
  [ "$HAS_RADIO" = 1 ] && [ -f "$ZR_RUN/uploading" ] && alive "$ZR_PID"
}
gw_agent_wait_busy() {
  while [ -f "$ZR_RUN/uploading" ] && alive "$ZR_PID"; do
    sleep 0.1
  done
  loops_stop
}
gw_agent_stop() {
  if [ "$HAS_RADIO" = 1 ]; then zr_stop; fi
  loops_stop
}
trap 'gw_agent_stop; exit 0' INT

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
  va_check
  vs_check
  exit 0
fi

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
  va_check
  vs_check
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { gw_agent_stop; exit 0; }; fi
  adb_sleep ${GWA_SLEEP:-5}
done
