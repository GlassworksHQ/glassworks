# Shared Shelly WallDisplayV2 (Stargate) root helper, sourced by Shelly frames' glassworks_frame.sh and
# glassworks_agent.sh (e.g. frames/shelly-wall-display-x1i and frames/shelly-wall-display-x2i).
#
# Caller must set:
#   PKG       Glassworks app package name (e.g. dev.glassworks.shelly_x1i or dev.glassworks.shelly_x2i)
#   DIR       Agent state directory (used by stargate_owner_cleanup; defaults to ${GWA_DIR:-/data/glassworks/agent})
#
# Handles Shelly Stargate 2.7.1+/2.8.5+ Device Owner persistence on Android 11 WallDisplayV2 panels:
#   - stargate_mask_templates: masks /system/etc/stargate owner XML templates on this boot so stargate.rc's
#     `copy` at post-fs-data cannot overwrite /data/system/device_owner_2.xml.
#   - stargate_owner_clear / stargate_owner_pin / stargate_unpin: clears Stargate owner/policy XML (never
#     touching Glassworks or unrelated admins) and pins empty placeholders RO on pre-install boots so
#     Stargate's `!exists || length==0` guard cannot reboot-loop the panel before firstboot disables it.
#   - stargate_dpm_guard: bind-mounts a wrapper over /system/bin/dpm refusing cloud.shelly.stargate.
#   - frame_boot / frame_boot_late / frame_firstboot_pre_adb: standard frame-agent hooks.
#   - stargate_owner_cleanup: agent-side self-heal after boot_completed.
#
# POSIX sh / mksh only (runs under Android's /system/bin/sh).

stargate_named() { [ -f "$1" ] && grep -q 'cloud\.shelly\.stargate' "$1" 2>/dev/null; }
glassworks_named() { [ -n "${PKG:-}" ] && [ -f "$1" ] && grep -Fq "$PKG" "$1" 2>/dev/null; }

stargate_only_admin() {
  stargate_named "$1" || return 1
  glassworks_named "$1" && return 1
  ! grep '<admin ' "$1" 2>/dev/null | grep -qv 'cloud\.shelly\.stargate'
}

stargate_preinstall() { [ ! -d "${GW_APP_DATA:-/data/data/$PKG}" ]; }

stargate_has_other_owner_backup() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  for _ob in device_owner_2.xml.bak device_owner.xml device_owner.xml.bak; do
    if { [ -e "$_sys/$_ob" ] || [ -L "$_sys/$_ob" ]; } && ! stargate_named "$_sys/$_ob"; then
      return 0
    fi
  done
  return 1
}

stargate_is_mounted() { grep -Fq " $1 " "${GW_MOUNTS:-/proc/mounts}" 2>/dev/null; }

stargate_unmount_all() {
  _ua_n=0
  while [ "$_ua_n" -lt 8 ]; do
    umount "$1" 2>/dev/null || break
    _ua_n=$((_ua_n + 1))
  done
  if stargate_is_mounted "$1"; then
    umount -l "$1" 2>/dev/null || true
  fi
  ! stargate_is_mounted "$1"
}

stargate_unlock_path() {
  stargate_unmount_all "$1" || true
  if command -v chattr >/dev/null 2>&1; then chattr -i "$1" 2>/dev/null || true
  elif [ -x "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" ]; then
    "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" chattr -i "$1" 2>/dev/null || true
  fi
  rm -f "$1" 2>/dev/null || true
}

stargate_placeholder() {
  stargate_unlock_path "$1"
  printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n%s\n" "$2" > "$1" 2>/dev/null || return 1
  chown 1000:1000 "$1" 2>/dev/null
  chmod 0600 "$1" 2>/dev/null
  restorecon "$1" 2>/dev/null
  ! stargate_named "$1"
}

stargate_seed_missing_placeholders() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _ss_what=""
  if [ ! -s "$_sys/device_owner_2.xml" ] && [ ! -L "$_sys/device_owner_2.xml" ] && ! stargate_has_other_owner_backup; then
    stargate_placeholder "$_sys/device_owner_2.xml" '<root />' && _ss_what="$_ss_what device_owner_2.xml"
  fi
  if [ ! -s "$_sys/device_admins.xml" ] && [ ! -L "$_sys/device_admins.xml" ] && [ ! -e "$_sys/device_admins.xml.bak" ]; then
    stargate_placeholder "$_sys/device_admins.xml" '<admins />' && _ss_what="$_ss_what device_admins.xml"
  fi
  _ss_what=${_ss_what# }
  [ -n "$_ss_what" ]
}

stargate_owner_clear() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _sc_what=""
  _sc_fail=""
  if stargate_named "$_sys/device_owner_2.xml"; then
    if stargate_placeholder "$_sys/device_owner_2.xml" '<root />'; then _sc_what="$_sc_what device_owner_2.xml"
    else _sc_fail="$_sc_fail device_owner_2.xml"; fi
  fi
  if stargate_only_admin "$_sys/device_admins.xml"; then
    if stargate_placeholder "$_sys/device_admins.xml" '<admins />'; then _sc_what="$_sc_what device_admins.xml"
    else _sc_fail="$_sc_fail device_admins.xml"; fi
  fi
  for _sc_f in device_owner_2.xml.bak device_owner.xml device_owner.xml.bak; do
    if stargate_named "$_sys/$_sc_f"; then
      stargate_unlock_path "$_sys/$_sc_f"
      if [ ! -e "$_sys/$_sc_f" ] && [ ! -L "$_sys/$_sc_f" ]; then _sc_what="$_sc_what $_sc_f"
      else _sc_fail="$_sc_fail $_sc_f"; fi
    fi
  done
  for _sc_p in "$_sys"/users/*/profile_owner.xml "$_sys"/users/*/profile_owner.xml.bak; do
    [ -e "$_sc_p" ] || [ -L "$_sc_p" ] || continue
    if stargate_named "$_sc_p"; then
      _sc_f=${_sc_p#"$_sys"/}
      stargate_unlock_path "$_sc_p"
      if [ ! -e "$_sc_p" ] && [ ! -L "$_sc_p" ]; then _sc_what="$_sc_what $_sc_f"
      else _sc_fail="$_sc_fail $_sc_f"; fi
    fi
  done
  for _sc_f in users/0/device_policies.xml users/0/device_policies.xml.tmp \
    device_policies.xml device_policies.xml.tmp device_policies.xml.bak; do
    if stargate_only_admin "$_sys/$_sc_f"; then
      stargate_unlock_path "$_sys/$_sc_f"
      if [ ! -e "$_sys/$_sc_f" ] && [ ! -L "$_sys/$_sc_f" ]; then _sc_what="$_sc_what $_sc_f"
      else _sc_fail="$_sc_fail $_sc_f"; fi
    fi
  done
  _sc_what=${_sc_what# }
  _sc_fail=${_sc_fail# }
  if [ -n "$_sc_what" ]; then
    stargate_seed_missing_placeholders
  fi
  [ -n "$_sc_what" ]
}

stargate_can_unpin() {
  _act=${GW_RUN:-/dev/glassworks}/active
  [ ! -f "$_act" ] && return 0
  read -r _bdir _ < "$_act" 2>/dev/null || return 1
  grep -q 'stargate_unpin' "$_bdir/services/frame.sh" "$_bdir/services/shelly_stargate_lib.sh" 2>/dev/null
}

stargate_pin_file() {
  _run=${GW_RUN:-/dev/glassworks}
  _dst=$1; _src=$_run/$2; _tag=$3
  [ -f "$_dst" ] && grep -qx "$_tag" "$_dst" 2>/dev/null || return 1
  stargate_is_mounted "$_dst" && return 0
  mkdir -p "$_run" 2>/dev/null || return 1
  printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n%s\n" "$_tag" > "$_src" 2>/dev/null || return 1
  chown 1000:1000 "$_src" 2>/dev/null
  chmod 0600 "$_src" 2>/dev/null
  chcon u:object_r:system_data_file:s0 "$_src" 2>/dev/null
  mount -o bind "$_src" "$_dst" 2>/dev/null || return 1
  if mount -o remount,ro,bind "$_dst" 2>/dev/null \
    || { [ -x "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" ] && "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" mount -o remount,ro,bind "$_dst" 2>/dev/null; }; then
    return 0
  fi
  stargate_unmount_all "$_dst" || true
  return 1
}

stargate_owner_pin() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  stargate_preinstall || return 2
  stargate_can_unpin || return 2
  _sp_what=""
  if ! stargate_has_other_owner_backup && stargate_pin_file "$_sys/device_owner_2.xml" device_owner_2.xml '<root />'; then
    _sp_what="$_sp_what device_owner_2.xml"
  fi
  if [ ! -e "$_sys/device_admins.xml.bak" ] && stargate_pin_file "$_sys/device_admins.xml" device_admins.xml '<admins />'; then
    _sp_what="$_sp_what device_admins.xml"
  fi
  _sp_what=${_sp_what# }
  [ -n "$_sp_what" ]
}

stargate_unpin() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _su_ok=0
  stargate_unmount_all "$_sys/device_owner_2.xml" || _su_ok=1
  stargate_unmount_all "$_sys/device_admins.xml" || _su_ok=1
  return "$_su_ok"
}

stargate_dpm_guard() {
  _dpm=${GW_DPM:-/system/bin/dpm}
  _wrap=${GW_RUN:-/dev/glassworks}/dpm
  [ -f "$_dpm" ] || return 2
  grep -q 'cloud\.shelly\.stargate' "$_dpm" 2>/dev/null && return 0
  IFS= read -r _first < "$_dpm" || return 1
  case "$_first" in '#!'*) ;; *) return 1 ;; esac
  {
    printf '%s\n' "$_first"
    printf '%s\n' '# Glassworks (Shelly WallDisplayV2): Shelly'"'"'s launcher may not make itself device owner.' \
      'case " $* " in *cloud.shelly.stargate*) echo "Error: Glassworks keeps cloud.shelly.stargate from becoming device owner"; exit 1 ;; esac'
    sed '1d' "$_dpm"
  } > "$_wrap" || return 1
  chmod 0755 "$_wrap" 2>/dev/null
  chown 0:2000 "$_wrap" 2>/dev/null
  chcon u:object_r:system_file:s0 "$_wrap" 2>/dev/null
  mount -o bind "$_wrap" "$_dpm" || return 1
}

stargate_mask_templates() {
  _tpl=${GW_STARGATE_ETC:-/system/etc/stargate}
  _stage=${GW_RUN:-/dev/glassworks}/stargate-etc
  [ -d "$_tpl" ] || return 2
  stargate_is_mounted "$_tpl" && return 2
  _sm_what=""
  for _f in device_owner_2.xml device_owner.xml device_admins.xml profile_owner.xml; do
    if stargate_named "$_tpl/$_f"; then
      _sm_what="$_sm_what $_f"
    fi
  done
  _sm_what=${_sm_what# }
  [ -n "$_sm_what" ] || return 2
  rm -rf "$_stage" 2>/dev/null || return 1
  mkdir -p "$_stage" 2>/dev/null || return 1
  chmod 0755 "$_stage" 2>/dev/null
  chown 0:0 "$_stage" 2>/dev/null
  chcon u:object_r:system_file:s0 "$_stage" 2>/dev/null
  for _e in "$_tpl"/* "$_tpl"/.[!.]* "$_tpl"/..?*; do
    [ -e "$_e" ] || [ -L "$_e" ] || continue
    _b=${_e##*/}
    case " $_sm_what " in
      *" $_b "*) continue ;;
    esac
    cp -a "$_e" "$_stage/$_b" 2>/dev/null || { rm -rf "$_stage" 2>/dev/null; return 1; }
  done
  mount -o bind "$_stage" "$_tpl" 2>/dev/null || { rm -rf "$_stage" 2>/dev/null; return 1; }
  mount -o remount,ro,bind "$_tpl" 2>/dev/null \
    || { [ -x "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" ] && "${GWA_MAGISK_BB:-/data/adb/magisk/busybox}" mount -o remount,ro,bind "$_tpl" 2>/dev/null; } \
    || true
  return 0
}

frame_boot() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _state=${GWA_DIR:-/data/glassworks/agent}
  stargate_mask_templates
  case $? in
    0) say "boot: masked Shelly Stargate templates ($_sm_what)" ;;
    1) say "boot: cannot mask Shelly Stargate templates; stargate.rc may restore Stargate owner" ;;
  esac
  if stargate_owner_clear; then
    mkdir -p "$_state" 2>/dev/null && : > "$_state/stargate_owner_pending" 2>/dev/null
    say "boot: cleared Shelly Stargate device owner ($_sc_what)"
  fi
  if [ -n "$_sc_fail" ]; then
    say "boot: FAILED to clear Shelly Stargate device owner ($_sc_fail)"
  fi
  if [ -d "$_sys" ] && stargate_preinstall && stargate_seed_missing_placeholders; then
    say "boot: seeded empty Stargate owner placeholders for pre-install boot ($_ss_what)"
  fi
  if stargate_owner_pin; then
    say "boot: pinned empty owner placeholders read-only ($_sp_what)"
  fi
  stargate_dpm_guard
  case $? in
    0) say "boot: dpm refuses cloud.shelly.stargate" ;;
    1) say "boot: cannot guard dpm; Stargate can still make itself device owner" ;;
  esac
}

frame_boot_late() {
  if stargate_owner_clear; then
    _state=${GWA_DIR:-/data/glassworks/agent}
    mkdir -p "$_state" 2>/dev/null && : > "$_state/stargate_owner_pending" 2>/dev/null
    say "boot-late: cleared Shelly Stargate device owner ($_sc_what)"
    if stargate_owner_pin; then
      say "boot-late: pinned empty owner placeholders read-only ($_sp_what)"
    fi
  fi
  if [ -n "$_sc_fail" ]; then
    say "boot-late: FAILED to clear Shelly Stargate device owner ($_sc_fail)"
  fi
}

frame_firstboot_pre_adb() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  stargate_disable
  if [ "$_stargate_disabled" != 1 ] && { [ "$_stargate_protected" = 1 ] || stargate_owner_loaded; }; then
    _once=${GW_RUN:-/dev/glassworks}/stargate-restarted
    _setup=$(settings get secure user_setup_complete 2>/dev/null)
    if [ -e "$_once" ]; then
      log "Stargate is still protected after a framework restart (Android setup complete: ${_setup:-?}); giving up"
      stargate_diag_log
    else
      : > "$_once"
      log "Stargate is protected after boot (Android setup complete: ${_setup:-?}); stopping framework to clear owner and restart once"
      stargate_diag_log
      stargate_framework_restart && stargate_disable
      if [ "$_stargate_disabled" != 1 ]; then
        log "Stargate is still protected after framework restart (Android setup complete: ${_setup:-?})"
        stargate_diag_log
      fi
    fi
  fi
  if [ "$_stargate_disabled" = 1 ]; then
    stargate_unpin || log "warning: could not unmount pinned placeholder(s)"
    for _pf in device_owner_2.xml:'<root />' device_admins.xml:'<admins />'; do
      _p=${_pf%%:*}; _tag=${_pf#*:}
      if [ -f "$_sys/$_p" ] && grep -qx "$_tag" "$_sys/$_p" 2>/dev/null; then
        rm -f "$_sys/$_p" 2>/dev/null || true
        [ -e "$_sys/$_p" ] && log "warning: could not remove placeholder $_p"
      fi
    done
    rm -f "${GWA_DIR:-/data/glassworks/agent}/stargate_owner_pending" 2>/dev/null
  fi
}

stargate_disable() {
  _stargate_disabled=0
  _stargate_protected=0
  for _pkg in cloud.shelly.stargate cloud.shelly.placeholder; do
    _out=$(pm disable-user --user 0 "$_pkg" 2>&1)
    case "$_out" in
      *"new state: disabled"*) [ "$_pkg" = cloud.shelly.stargate ] && _stargate_disabled=1 ;;
      *"protected package"*)
        [ "$_pkg" = cloud.shelly.stargate ] && _stargate_protected=1
        log "disable $_pkg failed: $_out" ;;
      *) log "disable $_pkg failed: $_out" ;;
    esac
    am force-stop "$_pkg" >/dev/null 2>&1
  done
}

stargate_owner_loaded() { dumpsys device_policy 2>/dev/null | grep -q 'cloud\.shelly\.stargate'; }

stargate_diag_log() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _dp=$(dumpsys device_policy 2>/dev/null | grep -E 'Device Owner|Profile Owner|cloud\.shelly\.stargate|User ID:' | tr '\n' ';' | cut -c1-300)
  [ -n "$_dp" ] && log "diag device_policy: $_dp"
  # shellcheck disable=SC2012
  _ls=$(ls -la "$_sys"/*owner* "$_sys"/users/*/profile_owner* 2>/dev/null | tr '\n' ';' | cut -c1-300)
  log "diag owner files: ${_ls:-none}"
  _mt=$(mount 2>/dev/null | grep -E 'device_owner|device_admins|profile_owner|/system/bin/dpm' | tr '\n' ';' | cut -c1-300)
  [ -n "$_mt" ] && log "diag mounts: $_mt"
}

stargate_ensure_zygote() {
  if [ "$(getprop init.svc.zygote 2>/dev/null)" != running ]; then
    setprop ctl.start zygote
  fi
}

stargate_framework_restart() {
  _old=$(pidof system_server 2>/dev/null)
  trap 'stargate_ensure_zygote' EXIT
  setprop ctl.stop zygote
  _s=0
  while [ "$_s" -lt "${GW_STOP_WAIT:-10}" ]; do
    _cur=$(pidof system_server 2>/dev/null)
    [ -z "$_cur" ] && break
    sleep 1; _s=$((_s + 1))
  done
  if [ -n "$(pidof system_server 2>/dev/null)" ]; then
    log "framework did not stop within ${GW_STOP_WAIT:-10} s; leaving policy files untouched and ensuring zygote is running"
    stargate_ensure_zygote
    trap - EXIT
    return 1
  fi
  if stargate_owner_clear; then
    log "cleared $_sc_what while framework was stopped"
  else
    log "nothing to clear on disk while framework was stopped"
  fi
  [ -n "$_sc_fail" ] && log "FAILED to clear $_sc_fail while framework was stopped"
  if stargate_owner_pin; then
    log "pinned $_sp_what read-only before framework start"
  fi
  setprop ctl.start zygote
  _i=0
  while [ "$_i" -lt "${GW_RESTART_WAIT:-120}" ]; do
    sleep 1; _i=$((_i + 1))
    if [ "$_i" -eq 3 ] || [ "$_i" -eq 10 ]; then
      stargate_ensure_zygote
    fi
    _new=$(pidof system_server 2>/dev/null)
    { [ -n "$_new" ] && [ "$_new" != "$_old" ]; } || continue
    service check device_policy 2>/dev/null | grep -q ': found' || continue
    if pm path android >/dev/null 2>&1; then
      trap - EXIT
      return 0
    fi
  done
  stargate_ensure_zygote
  trap - EXIT
  log "the framework did not come back within ${GW_RESTART_WAIT:-120} s"
  return 1
}

# Agent-side self-heal: clears Stargate Device Owner XML if a boot-only reflash or OTA update left it
# behind while $PKG is installed and enabled for user 0, then restores Device Owner to $PKG/dev.glassworks.AdminReceiver.
stargate_owner_cleanup() {
  _sys=${GW_SYSTEM_DIR:-/data/system}
  _dir=${DIR:-${GWA_DIR:-/data/glassworks/agent}}
  _marker="$_dir/stargate_owner_pending"
  _admin="$PKG/dev.glassworks.AdminReceiver"
  _has_sg=0
  for _f in "$_sys/device_owner_2.xml" "$_sys/device_owner_2.xml.bak" \
    "$_sys/device_owner.xml" "$_sys/device_owner.xml.bak" \
    "$_sys"/users/*/profile_owner.xml "$_sys"/users/*/profile_owner.xml.bak; do
    stargate_named "$_f" && _has_sg=1
  done
  for _f in "$_sys/device_admins.xml" "$_sys/users/0/device_policies.xml" "$_sys/users/0/device_policies.xml.tmp" \
    "$_sys/device_policies.xml" "$_sys/device_policies.xml.tmp" "$_sys/device_policies.xml.bak"; do
    stargate_only_admin "$_f" && _has_sg=1
  done
  if [ -f "$_marker" ] || [ "$_has_sg" = 1 ] \
    || grep -qx '<root />' "$_sys/device_owner_2.xml" 2>/dev/null \
    || grep -qx '<admins />' "$_sys/device_admins.xml" 2>/dev/null; then
    :
  else
    return 0
  fi
  pm list packages -e --user 0 "$PKG" 2>/dev/null | grep -Fxq "package:$PKG" || return 0
  if stargate_owner_clear; then
    mkdir -p "$_dir" 2>/dev/null && : > "$_marker" 2>/dev/null
    log -t glassworks_agent "cleared Shelly Stargate device owner XML ($_sc_what); restart panel to finish handoff" 2>/dev/null
    return 0
  fi
  if [ -n "$_sc_fail" ]; then
    log -t glassworks_agent "failed to clear one or more Shelly Stargate owner files ($_sc_fail)" 2>/dev/null
    return 0
  fi
  mkdir -p "$_dir" 2>/dev/null && : > "$_marker" 2>/dev/null
  _stargate_disabled=0
  for _pkg in cloud.shelly.stargate cloud.shelly.placeholder; do
    if pm disable-user --user 0 "$_pkg" >/dev/null 2>&1; then
      [ "$_pkg" = cloud.shelly.stargate ] && _stargate_disabled=1
    fi
    am force-stop "$_pkg" >/dev/null 2>&1
  done
  if [ "$_stargate_disabled" = 1 ]; then
    stargate_unpin || true
    [ -f "$_sys/device_owner_2.xml" ] && grep -qx '<root />' "$_sys/device_owner_2.xml" 2>/dev/null && rm -f "$_sys/device_owner_2.xml"
    [ -f "$_sys/device_admins.xml" ] && grep -qx '<admins />' "$_sys/device_admins.xml" 2>/dev/null && rm -f "$_sys/device_admins.xml"
  fi
  _granted=0
  if dumpsys device_policy 2>/dev/null | grep -Fq "admin=ComponentInfo{$_admin}"; then
    _granted=2
  elif dpm set-device-owner "$_admin" >/dev/null 2>&1; then
    log -t glassworks_agent "granted Device Owner to $_admin" 2>/dev/null
    _granted=2
  elif dpm set-active-admin "$_admin" >/dev/null 2>&1; then
    log -t glassworks_agent "set-device-owner failed; granted active admin to $_admin (keeping handoff pending)" 2>/dev/null
    _granted=1
  else
    log -t glassworks_agent "failed to grant Device Owner or active admin to $_admin" 2>/dev/null
  fi
  [ "$_granted" = 2 ] && [ "$_stargate_disabled" = 1 ] && rm -f "$_marker" 2>/dev/null
}
