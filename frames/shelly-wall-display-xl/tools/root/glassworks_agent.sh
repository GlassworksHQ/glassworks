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
export ANIM_DST=/odm/media/bootanimation.zip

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

stargate_agent_unmount() {
  _au_n=0
  while [ "$_au_n" -lt 8 ]; do
    umount "$1" 2>/dev/null || break
    _au_n=$((_au_n + 1))
  done
  if grep -Fq " $1 " "${GW_MOUNTS:-/proc/mounts}" 2>/dev/null; then
    umount -l "$1" 2>/dev/null || true
  fi
}

stargate_agent_unlock() {
  stargate_agent_unmount "$1"
  if command -v chattr >/dev/null 2>&1; then chattr -i "$1" 2>/dev/null || true
  elif [ -x "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" ]; then
    "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" chattr -i "$1" 2>/dev/null || true
  fi
  rm -f "$1" 2>/dev/null || true
}

stargate_agent_only_admin() {
  [ -f "$1" ] || return 1
  grep -q 'cloud\.shelly\.stargate' "$1" 2>/dev/null || return 1
  grep -q 'dev\.glassworks\.shelly_xl' "$1" 2>/dev/null && return 1
  ! grep '<admin ' "$1" 2>/dev/null | grep -qv 'cloud\.shelly\.stargate'
}

# Self-heal Shelly Stargate 2.8.5+ Device Owner on panels where Glassworks is already installed
# (a boot-patch-only re-flash or an OTA frame bundle update from before #1593). Only runs when
# Stargate's XML or frame_boot's empty placeholder is present and Glassworks is installed; never
# touches Glassworks' own Device Owner or interferes with Undo.
stargate_owner_cleanup() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _marker="$DIR/stargate_owner_pending"
  _admin="dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver"
  _has_sg=0
  for _f in "$_sys/device_owner_2.xml" "$_sys/device_admins.xml" "$_sys/device_owner_2.xml.bak" \
    "$_sys/device_owner.xml" "$_sys/device_owner.xml.bak" \
    "$_sys"/users/*/profile_owner.xml "$_sys"/users/*/profile_owner.xml.bak; do
    [ -f "$_f" ] && grep -q 'cloud\.shelly\.stargate' "$_f" 2>/dev/null && _has_sg=1
  done
  for _f in "$_sys/users/0/device_policies.xml" "$_sys/users/0/device_policies.xml.tmp" \
    "$_sys/device_policies.xml" "$_sys/device_policies.xml.tmp" "$_sys/device_policies.xml.bak"; do
    stargate_agent_only_admin "$_f" && _has_sg=1
  done
  if [ -f "$_marker" ] || [ "$_has_sg" = 1 ] \
    || grep -qx '<root />' "$_sys/device_owner_2.xml" 2>/dev/null \
    || grep -qx '<admins />' "$_sys/device_admins.xml" 2>/dev/null; then
    :
  else
    return 0
  fi
  # Only recover when Glassworks is installed AND enabled for user 0 (not disabled by Undo's fallback);
  # exact-line match avoids matching dev.glassworks.shelly_xl.overlay.* RRO packages.
  pm list packages -e --user 0 dev.glassworks.shelly_xl 2>/dev/null | grep -Fxq 'package:dev.glassworks.shelly_xl' || return 0
  _cleared=0
  _failed=0
  if [ -f "$_sys/device_owner_2.xml" ] && grep -q 'cloud\.shelly\.stargate' "$_sys/device_owner_2.xml" 2>/dev/null; then
    stargate_agent_unlock "$_sys/device_owner_2.xml"
    if printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<root />\n" > "$_sys/device_owner_2.xml" 2>/dev/null \
      && ! grep -q 'cloud\.shelly\.stargate' "$_sys/device_owner_2.xml" 2>/dev/null; then
      chown 1000:1000 "$_sys/device_owner_2.xml" 2>/dev/null
      chmod 0600 "$_sys/device_owner_2.xml" 2>/dev/null
      restorecon "$_sys/device_owner_2.xml" 2>/dev/null
      _cleared=1
    else
      _failed=1
    fi
  fi
  if [ -f "$_sys/device_admins.xml" ] && grep -q 'cloud\.shelly\.stargate' "$_sys/device_admins.xml" 2>/dev/null; then
    stargate_agent_unlock "$_sys/device_admins.xml"
    if printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<admins />\n" > "$_sys/device_admins.xml" 2>/dev/null \
      && ! grep -q 'cloud\.shelly\.stargate' "$_sys/device_admins.xml" 2>/dev/null; then
      chown 1000:1000 "$_sys/device_admins.xml" 2>/dev/null
      chmod 0600 "$_sys/device_admins.xml" 2>/dev/null
      restorecon "$_sys/device_admins.xml" 2>/dev/null
      _cleared=1
    else
      _failed=1
    fi
  fi
  for _f in "$_sys/device_owner_2.xml.bak" "$_sys/device_owner.xml" "$_sys/device_owner.xml.bak" \
    "$_sys"/users/*/profile_owner.xml "$_sys"/users/*/profile_owner.xml.bak; do
    if [ -f "$_f" ] && grep -q 'cloud\.shelly\.stargate' "$_f" 2>/dev/null; then
      stargate_agent_unlock "$_f"
      if [ ! -e "$_f" ] && [ ! -L "$_f" ]; then _cleared=1; else _failed=1; fi
    fi
  done
  for _f in "$_sys/users/0/device_policies.xml" "$_sys/users/0/device_policies.xml.tmp" \
    "$_sys/device_policies.xml" "$_sys/device_policies.xml.tmp" "$_sys/device_policies.xml.bak"; do
    if stargate_agent_only_admin "$_f"; then
      stargate_agent_unlock "$_f"
      if [ ! -e "$_f" ] && [ ! -L "$_f" ]; then _cleared=1; else _failed=1; fi
    fi
  done
  if [ "$_failed" = 1 ]; then
    log -t glassworks_agent "failed to clear one or more Shelly Stargate owner files" 2>/dev/null
  fi
  if [ "$_cleared" = 1 ]; then
    _has_other_bak=0
    for _ob in "$_sys/device_owner_2.xml.bak" "$_sys/device_owner.xml" "$_sys/device_owner.xml.bak"; do
      if { [ -e "$_ob" ] || [ -L "$_ob" ]; } && ! grep -q 'cloud\.shelly\.stargate' "$_ob" 2>/dev/null; then
        _has_other_bak=1
      fi
    done
    if [ "$_has_other_bak" = 0 ] && [ ! -s "$_sys/device_owner_2.xml" ] && [ ! -L "$_sys/device_owner_2.xml" ]; then
      printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<root />\n" > "$_sys/device_owner_2.xml" 2>/dev/null
      chown 1000:1000 "$_sys/device_owner_2.xml" 2>/dev/null; chmod 0600 "$_sys/device_owner_2.xml" 2>/dev/null
      restorecon "$_sys/device_owner_2.xml" 2>/dev/null
    fi
    if [ ! -s "$_sys/device_admins.xml" ] && [ ! -L "$_sys/device_admins.xml" ] && [ ! -e "$_sys/device_admins.xml.bak" ]; then
      printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<admins />\n" > "$_sys/device_admins.xml" 2>/dev/null
      chown 1000:1000 "$_sys/device_admins.xml" 2>/dev/null; chmod 0600 "$_sys/device_admins.xml" 2>/dev/null
      restorecon "$_sys/device_admins.xml" 2>/dev/null
    fi
    mkdir -p "$DIR" 2>/dev/null && : > "$_marker" 2>/dev/null
    log -t glassworks_agent "cleared Shelly Stargate device owner XML; restart panel to finish handoff" 2>/dev/null
    return 0
  fi
  [ "$_failed" = 1 ] && return 0
  # Persist the recovery marker before removing empty placeholders so a failed grant retries on the next startup.
  mkdir -p "$DIR" 2>/dev/null && : > "$_marker" 2>/dev/null
  _stargate_disabled=0
  for _pkg in cloud.shelly.stargate cloud.shelly.placeholder; do
    if pm disable-user --user 0 "$_pkg" >/dev/null 2>&1; then
      [ "$_pkg" = cloud.shelly.stargate ] && _stargate_disabled=1
    fi
    am force-stop "$_pkg" >/dev/null 2>&1
  done
  if [ "$_stargate_disabled" = 1 ]; then
    stargate_agent_unmount "$_sys/device_owner_2.xml"
    stargate_agent_unmount "$_sys/device_admins.xml"
    [ -f "$_sys/device_owner_2.xml" ] && grep -qx '<root />' "$_sys/device_owner_2.xml" 2>/dev/null && rm -f "$_sys/device_owner_2.xml"
    [ -f "$_sys/device_admins.xml" ] && grep -qx '<admins />' "$_sys/device_admins.xml" 2>/dev/null && rm -f "$_sys/device_admins.xml"
  fi
  _granted=0
  if dumpsys device_policy 2>/dev/null | grep -Fq "admin=ComponentInfo{$_admin}"; then
    _granted=1
  elif dpm set-device-owner "$_admin" >/dev/null 2>&1; then
    log -t glassworks_agent "granted Device Owner to $_admin" 2>/dev/null
    _granted=1
  elif dpm set-active-admin "$_admin" >/dev/null 2>&1; then
    log -t glassworks_agent "set-device-owner failed; granted active admin to $_admin" 2>/dev/null
    _granted=1
  else
    log -t glassworks_agent "failed to grant Device Owner or active admin to $_admin" 2>/dev/null
  fi
  [ "$_granted" = 1 ] && [ "$_stargate_disabled" = 1 ] && rm -f "$_marker" 2>/dev/null
}

gw_prepare_dir
gw_announce_agent

stargate_owner_cleanup
tz_start
portal_start
ov_apply
adb_harden
adb_restore
adb_start
[ -n "$GWA_ONCE" ] && LOOPS=$GWA_ONCE   # tests: run this many loops, then exit
while true; do
  adb_harden
  optimize_request
  adb_request
  adb_dialog_close
  adb_list
  bt_publish
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { loops_stop; exit 0; }; fi
  adb_sleep ${GWA_SLEEP:-5}
done
