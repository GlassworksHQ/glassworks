#!/system/bin/sh
# glassworks_agent: the lululemon Studio Mirror 1.1's frame agent (docs/frame-agent.md, frame-agent/README.md).
# Thin frame configuration and main loop over the shared frame-agent/glassworks_agent_lib.sh core:
# time-zone, bluetooth-address, hotspot-portal (IPv4-only: Mirror 1.1's Linux 5.4.47 kernel omits
# CONFIG_IP6_NF_NAT, verified live 2026-12-12), /product RRO overlay (hotspot name + boot strings in one
# Android 10 framework-res RRO), /vendor/priv-app/co.mirror.elevator Magisk whiteout, and USB/TCP ADB
# key management.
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

DEBLOAT_MOD_ID=glassworks_mirror11_debloat
DEBLOAT_REL=system/vendor/priv-app/co.mirror.elevator/.replace
DEBLOAT_DONE=""

# Stock co.mirror.elevator (/vendor/priv-app/co.mirror.elevator/) is declared android:persistent="true".
# On Android 10, disabling it with `pm disable-user --user 0` leaves ActivityManager starting the
# persistent process while PackageManager withholds FirebaseInitProvider, crash-looping ~13-14x/sec
# (verified live on Mirror 1.1, research/stock-android.md). A Magisk .replace whiteout hides the
# directory systemlessly at post-fs-data without touching vendor or dm-verity (100% reversible on Undo).
mirror11_debloat_apply() {
  mod_="$OV_MODS/$DEBLOAT_MOD_ID"
  stage_="$DIR/debloat-module.new"
  rm -rf "$stage_"
  if [ -e "$stage_" ]; then say "debloat: error: could not clear an earlier run's stage"; return 1; fi

  if [ "$(getprop persist.glassworks.mirror_elevator 2>/dev/null)" = keep ]; then
    if [ -e "$mod_" ] || [ -L "$mod_" ]; then
      if ! rm -rf "$mod_" || [ -e "$mod_" ] || [ -L "$mod_" ]; then
        say "debloat: error: could not remove the module"
        return 1
      fi
      say "debloat: co.mirror.elevator whiteout removed (from the next restart)"
    fi
    DEBLOAT_DONE=1
    return 0
  fi

  if [ -d "$mod_" ] && [ ! -L "$mod_" ] && [ -f "$mod_/module.prop" ] \
      && [ -f "$mod_/$DEBLOAT_REL" ] && [ ! -L "$mod_/$DEBLOAT_REL" ] && [ ! -s "$mod_/$DEBLOAT_REL" ]; then
    DEBLOAT_DONE=1
    return 0
  fi

  [ -d "$OV_MODS" ] || return 1
  if ! { mkdir -p "$stage_/${DEBLOAT_REL%/*}" &&
      printf '%s\n' \
        "id=$DEBLOAT_MOD_ID" \
        "name=Glassworks Mirror 1.1 debloat" \
        "version=1" \
        "versionCode=1" \
        "author=Glassworks" \
        "description=Systemlessly hides stock persistent co.mirror.elevator so it does not crash-loop while disabled (installed by the frame agent)" \
        > "$stage_/module.prop" &&
      : > "$stage_/$DEBLOAT_REL" &&
      { [ ! -e "$mod_/disable" ] || : > "$stage_/disable"; } &&
      chown -R root:root "$stage_" &&
      find "$stage_" -type d -exec chmod 755 {} + &&
      find "$stage_" -type f -exec chmod 644 {} +; }; then
    rm -rf "$stage_"
    say "debloat: error: could not write the module"
    return 1
  fi
  if ! chcon -R u:object_r:system_file:s0 "$stage_" 2>/dev/null; then
    if [ "$(getenforce 2>/dev/null)" = Enforcing ]; then
      rm -rf "$stage_"
      say "debloat: error: could not label the module"
      return 1
    fi
  fi
  if { { [ -e "$mod_" ] || [ -L "$mod_" ]; } && ! rm -rf "$mod_"; } \
      || [ -e "$mod_" ] || [ -L "$mod_" ] || ! mv "$stage_" "$mod_"; then
    rm -rf "$stage_"
    say "debloat: error: could not put the module in place"
    return 1
  fi
  say "debloat: co.mirror.elevator whiteout in place (from the next restart)"
  DEBLOAT_DONE=1
  return 0
}

tz_start
portal_start
ov_apply
mirror11_debloat_apply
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

# File-based app -> agent request bridge for SELinux Enforcing user builds:
# Stock Mirror 1.1 (verified live 2026-12-12) denies unprivileged setprop on persist.glassworks.* (0x18)
# and ctl.start (0x20). The app writes 1-line request files in $APP_DATA/files/agent/ (app-owned), and
# glassworks_agent (u:r:magisk:s0) validates regular non-symlink files, relays them, and unlinks them.
mirror11_req_read() {
  _f="$APP_DATA/files/agent/$1"
  [ -f "$_f" ] && [ ! -L "$_f" ] || return 1
  _v=$(head -n 1 "$_f" 2>/dev/null | tr -d '\r\n')
  rm -f "$_f" 2>/dev/null
  printf '%s' "$_v"
}

mirror11_poll_requests() {
  [ -d "$APP_DATA/files/agent" ] || return 0
  if _tz=$(mirror11_req_read timezone); then
    [ -n "$_tz" ] && setprop persist.glassworks.timezone "$_tz"
  fi
  if _hn=$(mirror11_req_read hotspot-name); then
    case "$_hn" in
      glassworks|android) setprop persist.glassworks.hotspot_name "$_hn"; ov_apply ;;
    esac
  fi
  if _upd=$(mirror11_req_read update); then
    if [ "$_upd" = "requested" ]; then
      setprop sys.glassworks.update.status requested
      setprop ctl.start glassworks_update
    fi
  fi
  if _bnd=$(mirror11_req_read bundle); then
    if [ "$_bnd" = "requested" ]; then
      setprop sys.glassworks.bundle.status requested
      setprop ctl.start glassworks_bundle
    fi
  fi
  if _reb=$(mirror11_req_read reboot); then
    if [ "$_reb" = "glassworks-frame-update" ]; then
      setprop sys.powerctl reboot,glassworks-frame-update
    fi
  fi
}

[ -n "$GWA_ONCE" ] && LOOPS=$GWA_ONCE   # tests: run this many loops, then exit
while true; do
  [ -n "$DEBLOAT_DONE" ] || mirror11_debloat_apply
  mirror11_poll_requests
  adb_harden
  adb_request
  mirror11_adb_revoke_sync
  adb_dialog_close
  adb_list
  bt_publish
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { loops_stop; exit 0; }; fi
  adb_sleep ${GWA_SLEEP:-5}
done
