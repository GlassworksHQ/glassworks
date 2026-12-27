#!/system/bin/sh
# glassworks_agent: the SONOFF NSPanel Pro (Gen 2)'s frame agent (docs/frame-agent.md).
# Thin frame configuration and main loop over frame-agent/glassworks_agent_lib.sh and
# frames/sonoff-nspanel-pro-120/tools/root/glassworks_radio.sh + glassworks_modes.sh (CONTRACT=3).
# shellcheck disable=SC2034  # CONTRACT, DIR, PUB_DIR, APP_DATA, RBUNDLE, DEV, OV_*, HN_* and GWR_* are read by sourced libs
CONTRACT=1
HAS_RADIO=0
BOOT=${GW_BOOT:-${0%/*}}
RBUNDLE=${GW_BUNDLE:-}
DEV=${GW_DEV:+${0%/*}}
DIR=${GWA_DIR:-/data/glassworks/agent}
PUB_DIR=${GWA_PUB:-/data/glassworks-pub}
PKG=dev.glassworks.nspanel_pro_gen2
APP_DATA=${GWA_APP_DATA:-/data/data/$PKG}

# EFR32MG24A420F1536IM48 pinned radio application images (frames/sonoff-nspanel-pro-gen2/tools/radio/build.sh).
GEN2_NCP_SHA=5d85b7f6f353936466dcb593537b562a0eb7da0b7d1a44e7cdaab13420830500
GEN2_RCP_SHA=b51cda4873478a0b7dc647fd2211fed08601822138cbaa951e399fde7e57e58f
GEN2_ROUTER_SHA=1e06a750c82b2baa18f08e762a3025a5349d1a8f261fec29dfb97d167b3ec072
GWR_NCP_SHA=${GWR_NCP_SHA:-$GEN2_NCP_SHA}
GWR_RCP_SHA=${GWR_RCP_SHA:-$GEN2_RCP_SHA}
GWR_ROUTER_SHA=${GWR_ROUTER_SHA:-$GEN2_ROUTER_SHA}
GWR_VALIDATE=${GWR_VALIDATE:-validate-gbl-mg24}

OV_MOD_ID=glassworks_nspanel_gen2_overlays
OV_MOD_NAME="Glassworks overlays"
OV_MOD_DESC="The setup hotspot's name and the boot screen's words on the SONOFF NSPanel Pro (Gen 2) (installed by the frame agent)"
OV_PART_DIR=system/product/overlay
OV_ENTRIES="hotspot-name.apk:GlassworksHotspotName boot-strings.apk:GlassworksBootStrings"
OV_ALLOW_BOOT=1
# Android 11 panels share the same static /product/overlay RRO APKs
# (targetPackage=com.android.wifi.resources / android; no Shelly-specific strings or code).
HN_PKG=dev.glassworks.shelly_xl.overlay.hotspotname
HN_OVERLAY_NAME=GlassworksHotspotName

_src_lib() {
  _env=$1; _bundle=$2; _name=$3
  if [ -n "$_env" ] && [ -f "$_env" ]; then
    # shellcheck disable=SC1090
    . "$_env"
    return 0
  elif [ -n "$DEV" ] && [ -f "$DEV/$_name" ]; then
    # shellcheck disable=SC1090
    . "$DEV/$_name"
    return 0
  elif [ -n "$RBUNDLE" ] && [ -f "$RBUNDLE/services/$_bundle" ]; then
    # shellcheck disable=SC1090
    . "$RBUNDLE/services/$_bundle"
    return 0
  elif [ -f "$BOOT/$_name" ]; then
    # shellcheck disable=SC1090
    . "$BOOT/$_name"
    return 0
  elif [ -f "${0%/*}/$_name" ]; then
    # shellcheck disable=SC1090
    . "${0%/*}/$_name"
    return 0
  fi
  return 1
}

if ! _src_lib "${GW_AGENT_LIB:-}" agent_lib.sh glassworks_agent_lib.sh; then
  log -t glassworks_agent "missing glassworks_agent_lib.sh" 2>/dev/null
  exit 1
fi

# Load glassworks_radio.sh (CONTRACT=2: Off + Zigbee TCP coordinator on /dev/ttyS5 port 6638)
# and glassworks_modes.sh (CONTRACT=3: all 5 single-protocol Zigbee + Thread roles with MG24 firmware).
# If absent, stay at CONTRACT=1 so TZ/BT/hotspot/ADB/relays/updates still work.
modes=
if [ -n "${GW_RADIO_LIB:-}" ] && [ -f "$GW_RADIO_LIB" ]; then
  # shellcheck disable=SC1090
  . "$GW_RADIO_LIB"
  HAS_RADIO=1; CONTRACT=2
  modes=${GW_MODES_LIB:-}
elif [ -n "$DEV" ] && [ -f "$DEV/glassworks_radio.sh" ]; then
  # shellcheck disable=SC1090,SC1091
  . "$DEV/glassworks_radio.sh"
  HAS_RADIO=1; CONTRACT=2
  modes=${GW_MODES_LIB:-$DEV/glassworks_modes.sh}
elif [ -n "$RBUNDLE" ] && [ -f "$RBUNDLE/services/radio.sh" ]; then
  # shellcheck disable=SC1090,SC1091
  . "$RBUNDLE/services/radio.sh"
  HAS_RADIO=1; CONTRACT=2
  modes=$RBUNDLE/services/modes.sh
elif [ -f "$BOOT/glassworks_radio.sh" ]; then
  # shellcheck disable=SC1090,SC1091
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

# Stock Gen 2 exposes its two mains relays at /sys/class/st_relay/relay1 and relay2 with 0644 root:root
# at boot. Restrict write access to root and the installed Glassworks app UID (0660 root:<uid>) so the
# unprivileged Glassworks app can toggle both relays while unrelated app UIDs remain denied.
GEN2_RELAY_UID=""
gen2_relay_perms() {
  _rdir=${GW_RELAY_DIR:-/sys/class/st_relay}
  [ -d "$APP_DATA" ] || return 0
  _uid=$(stat -c %u "$APP_DATA" 2>/dev/null || true)
  case "$_uid" in ''|*[!0-9]*|0) return 0 ;; esac
  [ "$_uid" = "$GEN2_RELAY_UID" ] && return 0
  _ok=1
  for _rn in relay1 relay2; do
    _rf="$_rdir/$_rn"
    [ -e "$_rf" ] && [ ! -L "$_rf" ] || continue
    if ! chown "0:$_uid" "$_rf" 2>/dev/null || ! chmod 0660 "$_rf" 2>/dev/null; then
      say "relay: chown/chmod 0660 $_rf (uid $_uid) failed"
      _ok=0
    fi
  done
  [ "$_ok" = 1 ] && GEN2_RELAY_UID=$_uid
}

# --- SONOFF's app and launcher watchdog -----------------------------------------------------------
# Keep com.eWeLinkControlPanel stopped while Glassworks is HOME (it disables USB ADB and holds the
# Zigbee UART on 4.x) and ensure init's watchdog_script stays stopped. Never while Glassworks isn't
# HOME (so Undo can hand HOME back to eWeLink cleanly).
VA_PKG=${GWA_VA_PKG:-com.eWeLinkControlPanel}
VA_PROP=persist.glassworks.vendor_app
VA_STATUS=sys.glassworks.vendor_app.status
VA_OTA=${GWA_VA_OTA:-/data/data/$VA_PKG/files/ota}
VA_APP=$PKG
VA_HOME=$VA_APP/dev.glassworks.nspanelgen2.Launcher
VA_HOLD=${GWA_HOME_HOLD:-/data/local/tmp/glassworks-home-hold}
VA_SHOWN=-; VA_STOPS=0; VA_ACTIVE=""; VA_OTA_DONE=""

gw_find() {
  ps -A -o pid= -o args= 2>/dev/null | while read -r p_ a_ b_ rest_; do
    w_=${a_##*/}
    case "$w_" in sh|mksh|bash|dash) w_=${b_##*/} ;; esac
    # shellcheck disable=SC2254
    case "$w_" in $1) [ "$p_" != "$$" ] && echo "$p_" ;; esac
  done
}

va_say() { [ "$1" = "$VA_SHOWN" ] && return 0; VA_SHOWN=$1; setp $VA_STATUS "$1"; say "SONOFF's app: $1"; }
va_resolve() {
  cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN "$@" 2>/dev/null | tail -1
}
va_home_ok() { [ "$(va_resolve)" = "$VA_HOME" ]; }
va_start_home() {
  am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1
}
va_after_stop() {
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
  [ ! -e "$VA_HOLD" ] || return 1
  [ "$(va_resolve -p "$VA_APP")" = "$VA_HOME" ] || return 1
  [ ! -e "$VA_HOLD" ] || return 1
  cmd package set-home-activity "$VA_HOME" >/dev/null 2>&1 || return 1
  va_home_ok || return 1
  va_start_home
  say "Restored Glassworks as the home screen"
  return 0
}
va_wanted() {
  [ "$(getprop $VA_PROP)" != running ] && return 0
  [ -e "$DIR/radio/nonstock" ] && return 0
  case "$(getprop persist.glassworks.radio_mode)" in
    zigbee_tcp|zigbee_router|thread|thread_router) return 0 ;;
  esac
  return 1
}
va_check() {
  if [ "$(getprop init.svc.watchdog_script)" = running ]; then
    stop watchdog_script >/dev/null 2>&1 || true
  fi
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

[ "$(getprop ro.glassworks.frame.id)" = sonoff-nspanel-pro-gen2 ] || exit 1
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
gen2_relay_perms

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
  gen2_relay_perms
  adb_harden
  adb_request
  adb_dialog_close
  adb_list
  bt_publish
  va_check
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { gw_agent_stop; exit 0; }; fi
  adb_sleep "${GWA_SLEEP:-5}"
done
