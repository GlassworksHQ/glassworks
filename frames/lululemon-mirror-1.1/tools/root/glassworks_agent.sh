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
export ANIM_DST=/product/media/bootanimation.zip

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
DEBLOAT_APK=${GWA_ELEVATOR_APK:-/vendor/priv-app/co.mirror.elevator/co.mirror.elevator.apk}
DEBLOAT_STATUS=sys.glassworks.debloat.status
DEBLOAT_MODE=""

debloat_say() { setp "$DEBLOAT_STATUS" "$1"; say "debloat: $1"; }

# Stock co.mirror.elevator (/vendor/priv-app/co.mirror.elevator/) is declared android:persistent="true".
# On Android 10, disabling it with `pm disable-user --user 0` leaves ActivityManager starting the
# persistent process while PackageManager withholds FirebaseInitProvider, crash-looping ~13-14x/sec
# (verified live on Mirror 1.1, research/stock-android.md). A Magisk .replace whiteout hides the
# directory systemlessly at post-fs-data without touching vendor or dm-verity (100% reversible on Undo).
mirror11_debloat_apply() {
  mod_="$OV_MODS/$DEBLOAT_MOD_ID"
  stage_="$DIR/debloat-module.new"
  if ! rm -rf "$stage_" || [ -e "$stage_" ] || [ -L "$stage_" ]; then
    debloat_say "error: could not clear an earlier run's stage"
    return 1
  fi

  if [ "$(getprop persist.glassworks.mirror_elevator 2>/dev/null)" = keep ]; then
    if [ -e "$mod_" ] || [ -L "$mod_" ]; then
      if ! rm -rf "$mod_" || [ -e "$mod_" ] || [ -L "$mod_" ]; then
        debloat_say "error: could not remove the module"
        return 1
      fi
    fi
    if [ -f "$DEBLOAT_APK" ]; then debloat_say "off"; else debloat_say "off after a restart"; fi
    DEBLOAT_MODE=keep
    return 0
  fi

  if ! { [ -d "$mod_" ] && [ ! -L "$mod_" ] && [ -f "$mod_/module.prop" ] \
      && [ -f "$mod_/$DEBLOAT_REL" ] && [ ! -L "$mod_/$DEBLOAT_REL" ] && [ ! -s "$mod_/$DEBLOAT_REL" ]; }; then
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
      debloat_say "error: could not write the module"
      return 1
    fi
    if ! chcon -R u:object_r:system_file:s0 "$stage_" 2>/dev/null; then
      if [ "$(getenforce 2>/dev/null)" = Enforcing ]; then
        rm -rf "$stage_"
        debloat_say "error: could not label the module"
        return 1
      fi
    fi
    if { { [ -e "$mod_" ] || [ -L "$mod_" ]; } && ! rm -rf "$mod_"; } \
        || [ -e "$mod_" ] || [ -L "$mod_" ] || ! mv "$stage_" "$mod_"; then
      rm -rf "$stage_"
      debloat_say "error: could not put the module in place"
      return 1
    fi
  fi

  live_=hidden
  [ -f "$DEBLOAT_APK" ] && live_=present
  if [ -e "$mod_/disable" ]; then
    if [ "$live_" = present ]; then debloat_say "off: the module is disabled in Magisk"
    else debloat_say "off after a restart"; fi
  elif [ ! -f "$OV_MAGISK_BB" ]; then
    debloat_say "off: Magisk loads no modules here (no $OV_MAGISK_BB)"
  elif [ "$live_" = hidden ]; then
    debloat_say "hidden"
  else
    debloat_say "hidden after a restart"
  fi
  DEBLOAT_MODE=hide
  return 0
}

# The computers allowed over ADB, in /adb_keys too. The Mirror 1.1's libadbd.so doesn't know $ADB_KEYS (2026-12-30,
# research/stock-android.md): adbd refuses computers that are only in there. frame_boot (glassworks_frame.sh) mounts
# $BOOT/gw_adb_keys, a file in RAM, over /adb_keys, and adbd reads that at each connection. So the agent keeps that file
# equal to the installer's key plus $ADB_KEYS, minus what was removed on Manage. Nothing is written to a partition.
#   - Mounted whenever adbd checks keys, empty too: the stock /adb_keys under it holds the maker's own key, which must
#     not count. Only persist.glassworks.adb_auth=off takes the mount away.
#   - Rewritten in place: a new file moved over it would leave the mount on the old one. Emptied first, so a write cut
#     short leaves fewer keys, never a removed one, and the next pass (or the next agent) writes it again.
#   - $ADB_GONE keeps the fingerprints removed on Manage ($ADB_REVOKED the installer's): Android remembers keys itself
#     and can write one back. Such a key is taken out of $ADB_KEYS again, so it stays out under any agent. Allowing that
#     computer again takes Manage, not Android's own dialog.
#   - Keys allowed once are never in $ADB_KEYS, so never here.
# `true >`, not `: >`: a redirection that fails on `:`, a special builtin, would end this script.
ADB_ROOT=${GWA_ADB_ROOT:-/adb_keys}
ADB_RAM=$BOOT/gw_adb_keys
ADB_GONE=$DIR/adb-removed
ADB_SYNCED=""; ADB_SYNC_SAID=""; ADB_KICK=""; ADB_BACK=""

mirror11_adb_off() { [ "$(getprop "$ADB_AUTH_PROP" 2>/dev/null)" = off ]; }
mirror11_adb_mounted() { grep -q " $ADB_ROOT " "${GWA_MOUNTS:-/proc/mounts}" 2>/dev/null; }
mirror11_adb_ours() { # /adb_keys is $ADB_RAM
  oi_=$(stat -c %d:%i "$ADB_RAM" 2>/dev/null) && [ -n "$oi_" ] && [ "$oi_" = "$(stat -c %d:%i "$ADB_ROOT" 2>/dev/null)" ]
}
mirror11_adb_covered() { # our cover is on top: /dev/null itself, not just any device
  mirror11_adb_mounted && ci_=$(stat -Lc %d:%i /dev/null 2>/dev/null) && [ -n "$ci_" ] &&
    [ "$ci_" = "$(stat -Lc %d:%i "$ADB_ROOT" 2>/dev/null)" ]
}
mirror11_adb_cover() { # nobody gets in: an empty file over whatever /adb_keys shows now
  mirror11_adb_covered && return 0
  if mirror11_adb_mounted; then mount -o bind /dev/null "$ADB_ROOT" 2>/dev/null; return; fi
  # The stock file showed: whoever came in on the maker's key goes.
  mount -o bind /dev/null "$ADB_ROOT" 2>/dev/null && ADB_KICK=1
}
mirror11_adb_show() { # $ADB_RAM, just written, on top. The stock file never shows on the way: 1 leaves things as they were
  # Another mount is right under the cover, ours as a rule: uncovered. So at most three pile up while umount works. If
  # umount fails too, each round of a failed and a good write adds two, until a restart: no limit, or nobody gets in.
  while mirror11_adb_covered && [ "$(grep -c " $ADB_ROOT " "${GWA_MOUNTS:-/proc/mounts}" 2>/dev/null)" -gt 1 ]; do
    umount "$ADB_ROOT" 2>/dev/null || break
  done
  mirror11_adb_ours && return 0
  if mirror11_adb_covered; then   # over the cover, which stays: under it is the stock file
    mount -o bind "$ADB_RAM" "$ADB_ROOT" 2>/dev/null && mirror11_adb_ours && return 0
    sy_="couldn't mount the key file"; return 1
  fi
  if mirror11_adb_mounted; then sy_="something else is mounted there"; return 1; fi
  # The stock file shows: an older boot image doesn't mount once the installer's key is removed, it failed, or adb_auth
  # was off.
  if [ -f "$ADB_ROOT" ] && mount -o bind "$ADB_RAM" "$ADB_ROOT" 2>/dev/null && mirror11_adb_ours; then
    ADB_KICK=1; return 0
  fi
  sy_="couldn't mount the key file"
  mirror11_adb_cover; return 1
}
mirror11_adb_sources() { # changes when the wanted keys may have
  mirror11_adb_off && echo off
  stat -c '%n %d:%i:%s %y %z' "$ADB_KEYS" "$ADB_REVOKED" "$ADB_GONE" 2>/dev/null
}
mirror11_adb_target() { stat -c '%n %d:%i:%s %y' "$ADB_RAM" "$ADB_ROOT" 2>/dev/null; }
mirror11_adb_want() { # the key lines adbd should take, one per computer. ADB_BACK: removed ones that are in $ADB_KEYS
  wn_=" "; ADB_BACK=""
  for wf_ in "$BOOT/glassworks_adb_keys" "$ADB_KEYS"; do
    [ -f "$wf_" ] && [ ! -L "$wf_" ] || continue
    while IFS= read -r wk_ || [ -n "$wk_" ]; do
      adb_line_ok "$wk_" || continue
      wp_=$(adb_fp "$wk_") || continue
      case "$wn_" in *" $wp_ "*) continue ;; esac
      wn_="$wn_$wp_ "
      if grep -qxF "$wp_" "$ADB_GONE" 2>/dev/null; then ADB_BACK="$ADB_BACK $wp_"; continue; fi
      if adb_revoked "$wp_"; then
        # Without the app, firstboot may have put the installer's key back for a new install: left in Android's list.
        [ ! -d "$APP_DATA" ] || ADB_BACK="$ADB_BACK $wp_"
        continue
      fi
      printf '%s\n' "$wk_" || return 1
    done < "$wf_"
  done
}
mirror11_adb_put() { # file: its keys into $ADB_RAM, in place. After a failure $ADB_RAM is empty, or can't be trusted.
  [ ! -L "$ADB_RAM" ] || rm -f "$ADB_RAM"
  cmp -s "$1" "$ADB_RAM" && return 0
  cat "$1" 2>/dev/null > "$ADB_RAM"
  chmod 0644 "$ADB_RAM" 2>/dev/null
  # adbd reads either: at each start Magisk's daemon labels frame_boot's file system_file, and the installer's key works.
  chcon u:object_r:adb_keys_file:s0 "$ADB_RAM" 2>/dev/null || chcon u:object_r:system_file:s0 "$ADB_RAM" 2>/dev/null
  cmp -s "$1" "$ADB_RAM" && return 0
  true 2>/dev/null > "$ADB_RAM"
  return 1
}
mirror11_adb_sync() { # [force]: 0 when adbd's file holds exactly the wanted keys (and is mounted, when it should be)
  ss_=$(mirror11_adb_sources)
  [ -z "$1" ] && [ -n "$ADB_SYNCED" ] && [ "$ADB_SYNCED" = "$ss_|$(mirror11_adb_target)" ] && return 0
  ADB_SYNCED=""; sy_=""; new_=$ADB_RAM.new   # in RAM too: a full /data doesn't lock anyone out
  mirror11_adb_want 2>/dev/null > "$new_" || { true 2>/dev/null > "$new_"; sy_="couldn't list the allowed computers"; }
  put_=1; mirror11_adb_put "$new_" || { put_=""; sy_="couldn't write the key file"; }
  for back_ in $ADB_BACK; do
    adb_has "$back_" || continue
    adb_build "$back_" "" && adb_write "$ADB_KEYS.gw.tmp" || sy_="couldn't take a removed computer out of Android's list"
  done
  if mirror11_adb_off; then :   # mirror11_adb_settle lets /adb_keys go
  elif [ -z "$put_" ]; then
    # $ADB_RAM may still hold a removed key, or not be there: never mounted like that.
    mirror11_adb_cover || sy_="couldn't write the key file, nor cover $ADB_ROOT"
  else mirror11_adb_show
  fi
  rm -f "$new_"
  if [ -n "$sy_" ]; then
    [ "$sy_" = "$ADB_SYNC_SAID" ] || say "adb: $ADB_ROOT: $sy_"
    ADB_SYNC_SAID=$sy_; return 1
  fi
  ADB_SYNC_SAID=""; ADB_SYNCED="$ss_|$(mirror11_adb_target)"
}
mirror11_adb_ram_has() { # fingerprint
  [ -f "$ADB_RAM" ] || return 1
  while IFS= read -r rk_ || [ -n "$rk_" ]; do [ "$(adb_fp "$rk_")" = "$1" ] && return 0; done < "$ADB_RAM"
  return 1
}
mirror11_adb_gone() { # fingerprint add|drop
  if [ "$2" = drop ] && ! grep -qxF "$1" "$ADB_GONE" 2>/dev/null; then return 0; fi
  if { grep -vxF "$1" "$ADB_GONE" 2>/dev/null; [ "$2" != add ] || echo "$1"; } > "$ADB_GONE.tmp" &&
    if [ "$2" = add ]; then grep -qxF "$1" "$ADB_GONE.tmp"; else ! grep -qxF "$1" "$ADB_GONE.tmp"; fi &&
    chmod 600 "$ADB_GONE.tmp" && mv -f "$ADB_GONE.tmp" "$ADB_GONE"; then
    return 0
  fi
  rm -f "$ADB_GONE.tmp"
  return 1
}
adb_changed() { # see glassworks_agent_lib.sh
  case "$1" in
    allow)
      mirror11_adb_gone "$2" drop && mirror11_adb_sync force || return 1
      # adb_auth=off: /adb_keys isn't ours then.
      mirror11_adb_off || mirror11_adb_ram_has "$2" ;;
    remove)
      # The installer's is in $ADB_REVOKED already. As before, its removal ends the connections there are.
      if adb_installer "$2"; then ADB_KICK=1; else mirror11_adb_gone "$2" add || return 1; fi
      # A failed write leaves the file empty: only the key still being in there is a failure.
      mirror11_adb_sync force
      ! mirror11_adb_ram_has "$2" || ! mirror11_adb_ours ;;
  esac
}
mirror11_adb_settle() { # after a pass: adb_auth=off lets /adb_keys go, and adbd restarts when it has to
  # Every layer of ours, down to the stock file or to another program's mount.
  while mirror11_adb_off && { mirror11_adb_covered || { mirror11_adb_mounted && mirror11_adb_ours; }; }; do
    umount "$ADB_ROOT" 2>/dev/null || break
    ADB_KICK=1
  done
  [ -z "$ADB_KICK" ] || { ADB_KICK=""; setprop ctl.restart adbd 2>/dev/null; }
}

tz_start
portal_start
ov_apply
mirror11_debloat_apply
adb_harden
adb_restore
mirror11_adb_sync
adb_start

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
  _dw=hide
  [ "$(getprop persist.glassworks.mirror_elevator 2>/dev/null)" = keep ] && _dw=keep
  [ "$DEBLOAT_MODE" = "$_dw" ] || mirror11_debloat_apply
  mirror11_poll_requests
  adb_harden
  optimize_request
  adb_request
  mirror11_adb_sync
  mirror11_adb_settle
  adb_dialog_close
  adb_list
  bt_publish
  if [ -n "$LOOPS" ]; then LOOPS=$((LOOPS - 1)); [ $LOOPS -le 0 ] && { loops_stop; exit 0; }; fi
  adb_sleep ${GWA_SLEEP:-5}
done
