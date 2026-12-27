# The boot overlay is flat. Signed updates keep hosts in bin/ and images in radio/.
# Each upload uses a fresh digest-checked snapshot in root-only RAM. No app-supplied path or hash.
ZR_OEM=${GWR_OEM:-/oem/firmware}
ZR_ROLLBACK=$ZR_DIR/rollback
ZR_RCP_SHA=366863af322badb52d5735638491d940aa07b6859eaba57031cadbe561cf94fe
ZR_ROUTER_SHA=5e7d1c8f614517c4a8031e623205e754cca6054383f99e2bf29891364542ce77
[ -n "${GWR_RCP_SHA:-}" ] && ZR_RCP_SHA=$GWR_RCP_SHA
[ -n "${GWR_ROUTER_SHA:-}" ] && ZR_ROUTER_SHA=$GWR_ROUTER_SHA
ZR_NCP_PIN=${GWR_NCP_SHA:-}
ZR_VALIDATE=${GWR_VALIDATE:-validate-gbl}
if [ -n "$RBUNDLE" ]; then
  ZR_BIN=$RBUNDLE/bin
  ZR_IMAGES=$RBUNDLE/radio
else
  ZR_BIN=$BOOT
  ZR_IMAGES=$BOOT
fi
ZR_ACTIVE="" ZR_FAILED="" ZR_PENDING="" ZR_CMD="" OTBR_PID="" JOINED="" JFAILS=0 TSTORED="" DS_FAILED=""
ZR_CLEANUP="" OT_RETRIES=0 OT_RETRY_AT=0 OT_STARTED=0
ZR_MARK=$ZR_DIR/nonstock
ZR_UPLOADING=$ZR_RUN/uploading
ZR_TERM_PENDING=""
ZR_V6=$ZR_PROC/sys/net/ipv6/conf
ZR_TUN=/dev/tun

zr_upload_begin() { mkdir -p "$ZR_RUN" 2>/dev/null; : > "$ZR_UPLOADING"; }
zr_upload_end() {
  rm -f "$ZR_UPLOADING"
  [ -z "$ZR_TERM_PENDING" ] || exit 0
}

zr_tool() { "$ZR_BIN/radio-tool" "$ZR_TTY" "$1"; }

zr_digest() {
  digest_=$(sha256sum "$1") || return 1
  [ "${digest_%% *}" = "$2" ]
}

# Resolve only the OEM path, or the original snapshot once published. Never
# silently replace a damaged snapshot or guess between multiple OEM releases.
zr_ncp_source() {
  if [ -n "$ZR_NCP_PIN" ]; then
    ZR_NCP=$ZR_IMAGES/ncp.gbl
    WHY="Zigbee rollback firmware missing. Router and Thread need it to switch back"
    [ -f "$ZR_NCP" ] && [ ! -L "$ZR_NCP" ]
    return
  fi
  if [ -d "$ZR_ROLLBACK" ]; then
    ZR_NCP=$ZR_ROLLBACK/ncp.gbl
  else
    [ ! -e "$ZR_MARK" ] || { WHY="original SONOFF rollback copy missing"; return 1; }
    set -- "$ZR_OEM"/ncp-uart-hw_nspanelpro86-120_*.gbl
    [ "$#" = 1 ] || { WHY="multiple SONOFF radio images, cannot choose rollback"; return 1; }
    ZR_NCP=$1
  fi
  WHY="SONOFF radio firmware missing. Router and Thread need it to switch back"
  [ -f "$ZR_NCP" ] && [ ! -L "$ZR_NCP" ]
}

zr_prepare_ncp() {
  zr_ncp_source || return 1
  if [ -n "$ZR_NCP_PIN" ]; then
    WHY="invalid Zigbee rollback image"
    ZR_NCP_SHA=$ZR_NCP_PIN
    zr_image ncp
    return
  fi
  WHY="invalid SONOFF rollback image"
  if [ ! -d "$ZR_ROLLBACK" ]; then
    stage_=$ZR_ROLLBACK.tmp
    mkdir -p "$stage_" && chmod 700 "$stage_" &&
      cp "$ZR_NCP" "$stage_/ncp.gbl" &&
      "$ZR_BIN/radio-tool" "$ZR_VALIDATE" < "$stage_/ncp.gbl" || return 1
    hash_=$(sha256sum "$ZR_NCP") || return 1
    hash_=${hash_%% *}
    [ "${#hash_}" = 64 ] && zr_digest "$stage_/ncp.gbl" "$hash_" &&
      echo "$hash_" > "$stage_/sha256" && mv "$stage_" "$ZR_ROLLBACK" && sync || return 1
  fi
  ZR_NCP=$ZR_ROLLBACK/ncp.gbl
  ZR_NCP_SHA=$(cat "$ZR_ROLLBACK/sha256") || return 1
  zr_image ncp
}

zr_image() {
  case "$1" in
    ncp) src_=$ZR_NCP; sha_=$ZR_NCP_SHA ;;
    rcp) src_=$ZR_IMAGES/rcp.gbl; sha_=$ZR_RCP_SHA ;;
    router) src_=$ZR_IMAGES/router.gbl; sha_=$ZR_ROUTER_SHA ;;
    *) return 1 ;;
  esac
  # shellcheck disable=SC2153  # ZR_RUN is the private RAM directory from glassworks_radio.sh.
  [ "${#sha_}" = 64 ] && [ -f "$src_" ] && [ ! -L "$src_" ] &&
    cp "$src_" "$ZR_RUN/$1.gbl" && zr_digest "$ZR_RUN/$1.gbl" "$sha_" &&
    "$ZR_BIN/radio-tool" "$ZR_VALIDATE" < "$ZR_RUN/$1.gbl"
}

zr_enter() {
  case "$1" in
    gecko) ;;
    rcp|ncp|router) zr_tool "enter-$1" || return $?; sleep 1 ;;
    *) return 1 ;;
  esac
  zr_tool menu
}

zr_upload() {
  case "$1" in
    ncp) sha_=$ZR_NCP_SHA ;;
    rcp) sha_=$ZR_RCP_SHA ;;
    router) sha_=$ZR_ROUTER_SHA ;;
    *) return 1 ;;
  esac
  zr_digest "$ZR_RUN/$1.gbl" "$sha_" || return 1
  zr_say applying "$ZR_LAST_MODE" "uploading $1, keep power connected"
  upload_started_=yes
  zr_tool upload < "$ZR_RUN/$1.gbl" && zr_tool menu && zr_tool run || return 1
  sleep 2
  zr_say applying "$ZR_LAST_MODE" "checking $1"
  [ "$(zr_tool probe)" = "$1" ]
}

zr_recover() {
  if [ "$upload_started_" = no ]; then
    zr_say applying "$ZR_LAST_MODE" "checking previous radio firmware"
    # run checks the Gecko 2.x menu before sending the boot command.
    if zr_tool run; then sleep 2; fi
  else
    # An interrupted XMODEM receiver may still need cancellation.
    zr_tool cancel >/dev/null 2>&1
  fi
  current_=$(zr_tool probe) || return 1
  if [ "$upload_started_" = no ]; then
    case "$current_" in
      ncp|gecko) ;;
      "$before_")
        # Still on nonstock firmware. Keep the marker so Off will restore stock.
        WHY="switch failed, previous radio firmware running"
        return 0 ;;
      *) return 1 ;;
    esac
  fi
  if [ "$current_" != ncp ]; then
    [ -z "$ZR_TERM_PENDING" ] || { rm -f "$ZR_UPLOADING"; exit 0; }
    zr_say applying "$ZR_LAST_MODE" "recovering SONOFF firmware"
    zr_upload_begin
    if ! { zr_enter "$current_" && zr_upload ncp; }; then
      zr_upload_end
      return 1
    fi
  fi
  rm -f "$ZR_MARK"
  zr_upload_end
}

zr_switch() {
  # zr_prepare_ncp validated the snapshot before we claimed the UART.
  WHY="incorrect SONOFF rollback snapshot"
  zr_digest "$ZR_RUN/ncp.gbl" "$ZR_NCP_SHA" || return 1
  WHY="missing or incorrect $1 image"
  case "$1" in
    ncp) ;;
    rcp) zr_digest "$ZR_RUN/rcp.gbl" "$ZR_RCP_SHA" || return 1 ;;
    router) zr_digest "$ZR_RUN/router.gbl" "$ZR_ROUTER_SHA" || return 1 ;;
    *) return 1 ;;
  esac
  WHY="SONOFF cube service did not stop, no write"
  zr_cube_down || return 1
  if [ -d "$ZR_SV_DIR/cube" ]; then zr_sv down cube || return 1; fi
  zr_say applying "$ZR_LAST_MODE" "checking radio firmware"
  WHY="unrecognized radio, no write"
  before_=$(zr_tool probe) || return 1
  if [ "$before_" = "$1" ]; then
    if [ "$1" = ncp ]; then rm -f "$ZR_MARK"; else : > "$ZR_MARK" || return 1; fi
    return 0
  fi
  # A previous interrupted switch may already have written flash.
  upload_started_=no
  if [ "$before_" = gecko ]; then
    upload_started_=yes
    # Never start a new nonstock switch from an unknown bootloader state.
    [ -f "$ZR_MARK" ] || return 1
    if [ "$1" != ncp ]; then
      WHY="interrupted switch, recovery failed"
      if zr_recover; then WHY="interrupted switch, SONOFF restored"; fi
      return 1
    fi
  elif [ "$before_" = ncp ] && [ "$ZR_CMD" != backup ] && ! zr_tool empty; then
    ZR_PENDING=$(date +%s)
    zr_say applying "$ZR_LAST_MODE" "confirm ZHA/Z2M backup in Settings"
    return 2
  fi
  WHY="mode changed before writing"
  wanted_=$(getprop "$ZR_MODE_PROP")
  [ "${wanted_:-off}" = "$ZR_LAST_MODE" ] || return 1
  WHY="could not record recovery state"
  : > "$ZR_MARK" && sync || return 1
  [ -z "$ZR_TERM_PENDING" ] || exit 0
  zr_upload_begin
  zr_say applying "$ZR_LAST_MODE" "entering Gecko"
  if zr_enter "$before_"; then
    if zr_upload "$1"; then
      [ "$1" = ncp ] && rm -f "$ZR_MARK"
      zr_upload_end
      return 0
    fi
  elif [ "$?" = 3 ]; then
    # The tool refused before requesting a reboot. Leave the running app alone.
    [ "$before_" = ncp ] && rm -f "$ZR_MARK"
    zr_upload_end
    WHY="could not confirm Gecko 2.x bootloader, no write"
    return 1
  fi
  # Never start recovery flashing after TERM; keep $ZR_MARK on disk for next boot.
  zr_upload_end
  WHY="switch failed, SONOFF firmware restored"
  if ! zr_recover; then WHY="recovery failed, keep power connected and check Gecko"; fi
  return 1
}

zr_command() {
  ZR_CMD=""
  take_app_file radio/mode-command max:64 "$ZR_RUN/command" move || return 0
  cmd_=$(cat "$ZR_RUN/command"); rm -f "$ZR_RUN/command"
  age_=$(( $(date +%s) - TAKE_MTIME ))
  [ "$age_" -ge 0 ] && [ "$age_" -le 120 ] || return 0
  case "$cmd_" in
    "$ZR_LAST_MODE backup") [ -n "$ZR_PENDING" ] && [ "$TAKE_MTIME" -ge "$ZR_PENDING" ] && ZR_CMD=backup ;;
    "zigbee_router join"|"zigbee_router leave") [ "$ZR_ACTIVE" = router ] && ZR_CMD=${cmd_#* } ;;
  esac
}

# ot-ctl can exit successfully on a CLI Error. Require the command's acknowledgement.
zr_ot_done() {
  response_=$(zr_ot "$@") || return 1
  printf '%s\n' "$response_" | tr -d '\r' | grep -Eq '^(> )?Done$'
}

zr_ot_stop() {
  if ! zr_gone "$OTBR_PID"; then
    # Keep the publisher, backbone and firewall alive until withdrawal succeeds.
    if ! zr_ot_done srp server disable || ! zr_ot_done br disable ||
       ! zr_ot_done thread stop || ! zr_ot_done ifconfig down; then
      WHY="OpenThread shutdown not confirmed, retrying"
      ZR_CLEANUP=1
      return 1
    fi
    kill "$OTBR_PID" 2>/dev/null
    zr_wait_gone "$OTBR_PID" 40 || kill -KILL "$OTBR_PID" 2>/dev/null
    wait "$OTBR_PID" 2>/dev/null || true
  fi
  OTBR_PID=""; JOINED=""; rm -f "$ZR_RUN/ot.pid"
}

# Only undo the exact rules we added. netd can replace either interface on reconnect.
zr_rule_off() {
  [ -s "$ZR_RUN/rule.$1" ] || return 0
  old_table_=$(cat "$ZR_RUN/rule.$1") || return 1
  if ! ip -6 rule del pref "$1" iif "$2" lookup "$old_table_" 2>/dev/null; then
    # netd may already have removed it. A failed listing is not evidence of absence.
    rules_=$(ip -6 rule show 2>/dev/null) || return 1
    if printf '%s\n' "$rules_" | grep -q "^$1:"; then return 1; fi
  fi
  rm -f "$ZR_RUN/rule.$1"
}
zr_rule() {
  routes_=$(ip -6 route show table all dev "$3" 2>/dev/null) || return 1
  # An up wpan0 also gets a main-table link-local route before adoption.
  # Keep explicit nonlocal tables and let unknown routes fail below.
  routes_=$(printf '%s\n' "$routes_" | sed -e '/ table local /d' -e '/ table /b' -e '/^fe80::\/64 dev wpan0 /d') || return 1
  if [ "$3" = wpan0 ] && [ -z "$routes_" ]; then
    ZR_WAIT_WPAN=1
    return 1
  fi
  table_=$(printf '%s\n' "$routes_" | sed -n 's/.* table \([0-9A-Za-z_]*\) .*/\1/p' | head -1)
  [ -n "$table_" ] || return 1
  if [ "$(cat "$ZR_RUN/rule.$1" 2>/dev/null)" = "$table_" ] && ip -6 rule show | grep -q "^$1:"; then return 0; fi
  zr_rule_off "$1" "$2" || return 1
  ip -6 rule show | grep -q "^$1:" && return 1
  echo "$table_" > "$ZR_RUN/rule.$1" && ip -6 rule add pref "$1" iif "$2" lookup "$table_"
}
zr_note_adoption() {
  [ -e "$ZR_RUN/thread-adopted" ] || touch "$ZR_RUN/thread-adopted"
}
zr_net_on() {
  ZR_WAIT_WPAN=""
  for key_ in wlan0/accept_ra all/forwarding; do
    save_=$ZR_RUN/${key_#*/}
    [ -s "$save_" ] || cat "$ZR_V6/$key_" > "$save_" || return 1
  done
  echo 2 > "$ZR_V6/wlan0/accept_ra" && echo 1 > "$ZR_V6/all/forwarding" &&
    zr_rule 14500 wlan0 wpan0 && zr_note_adoption && zr_rule 14501 wpan0 wlan0
}
zr_net_off() {
  # Also called during OTBR retries. Only leaving border-router mode resets adoption.
  [ "$ZR_LAST_MODE" = thread ] || rm -f "$ZR_RUN/thread-adopted"
  if ! zr_rule_off 14500 wlan0 || ! zr_rule_off 14501 wpan0; then
    WHY="IPv6 rule cleanup failed, retrying"
    ZR_CLEANUP=1
    return 1
  fi
  for key_ in all/forwarding wlan0/accept_ra; do
    save_=$ZR_RUN/${key_#*/}
    [ -s "$save_" ] && cat "$save_" > "$ZR_V6/$key_" && rm -f "$save_"
  done
  return 0
}
zr_services_stop() {
  zr_bridge_stop
  zr_ot_stop || return 1
  zr_net_off || return 1
  zr_fw_off; zr_peer_show ""
  OT_RETRIES=0; OT_RETRY_AT=0; ZR_CLEANUP=""
  ZR_PORT=6638; ZR_ACTIVE=""; ZR_PENDING=""; ZR_FAILED=""
}

zr_ot() { timeout 6 "$ZR_BIN/ot-ctl" "$@" 2>/dev/null; }

zr_thread() {
  if [ "$ZR_LAST_MODE" = thread ]; then
    # shellcheck disable=SC2034  # read by the shared firewall
    ZR_PORT=8081; zr_conf
    if ! zr_fw_apply; then
      zr_ot_stop && zr_net_off
      zr_say error thread "$WHY"; return 1
    fi
    set -- -B wlan0 --rest-listen-address 0.0.0.0 --rest-listen-port 8081
  else
    take_app_dataset || { zr_say error "$ZR_LAST_MODE" "$WHY"; return 1; }
    if [ ! -s "$ZR_DIR/thread-dataset" ]; then
      zr_say ok thread_router "waiting for a Thread dataset"; return
    fi
    set -- --auto-attach=0 --rest-listen-address 127.0.0.1 --rest-listen-port 8081
  fi
  now_=$(adb_uptime) || now_=$(date +%s)
  if zr_gone "$OTBR_PID"; then
    if [ -n "$OTBR_PID" ]; then
      wait "$OTBR_PID" 2>/dev/null || true
      OTBR_PID=""; JOINED=""; rm -f "$ZR_RUN/ot.pid"
      zr_net_off || { zr_say error "$ZR_LAST_MODE" "$WHY"; return 1; }
      case "$OT_RETRIES" in
        0) delay_=5 ;;
        1) delay_=15 ;;
        2) delay_=60 ;;
        *) ZR_FAILED="otbr-agent exited after 3 retries"; zr_say error "$ZR_LAST_MODE" "$ZR_FAILED"; return 1 ;;
      esac
      OT_RETRIES=$((OT_RETRIES + 1)); OT_RETRY_AT=$((now_ + delay_))
    fi
    if [ "$now_" -lt "$OT_RETRY_AT" ]; then
      zr_say applying "$ZR_LAST_MODE" "otbr-agent exited, waiting for retry $OT_RETRIES of 3"; return 0
    fi
    mkdir -p "$ZR_DIR/run" "$ZR_DIR/$ZR_LAST_MODE" || { zr_say error "$ZR_LAST_MODE" "cannot create Thread storage"; return; }
    "$ZR_BIN/otbr-agent" -s -I wpan0 "$@" --data-path "$ZR_DIR/$ZR_LAST_MODE" \
      "spinel+hdlc+uart://$ZR_TTY?uart-baudrate=115200" </dev/null >/dev/null 2>&1 &
    OTBR_PID=$!; OT_STARTED=$now_; echo "$OTBR_PID" > "$ZR_RUN/ot.pid"
    zr_say applying "$ZR_LAST_MODE" "starting OpenThread"; return
  fi
  role_=$(zr_ot state | tr -d '\r' | head -1)
  case "$role_" in child|router|leader|detached|disabled) ;; *) zr_say error "$ZR_LAST_MODE" "ot-ctl not ready"; return ;; esac
  # Replenish the budget only after a healthy minute, never on launch alone.
  if [ $((now_ - OT_STARTED)) -ge 60 ]; then OT_RETRIES=0; fi
  if [ "$ZR_LAST_MODE" = thread ]; then
    # Attachment and the mesh route can arrive in either order.
    case "$role_" in child|router|leader) zr_note_adoption ;; esac
    if zr_net_on; then
      zr_say ok thread "REST :8081 ($role_)"
    elif [ -n "$ZR_WAIT_WPAN" ] && [ ! -e "$ZR_RUN/thread-adopted" ] &&
         { [ "$role_" = disabled ] || [ "$role_" = detached ]; }; then
      zr_say ok thread "REST :8081, waiting for Home Assistant to add this border router"
    else
      zr_say error thread "REST :8081 ($role_), IPv6 forwarding not ready"
    fi
  elif thread_router_join; then
    zr_say ok thread_router "Thread router on wpan0 ($role_)"
  fi
}

zr_modes() {
  if [ "$1" = changed ] || [ -n "$ZR_CLEANUP" ]; then
    if [ "$2" = - ]; then
      opid_=$(cat "$ZR_RUN/ot.pid" 2>/dev/null)
      case "$opid_" in ''|*[!0-9]*) ;; *)
        case "$(ps -o args= -p "$opid_" 2>/dev/null)" in *"/otbr-agent -s -I wpan0 "*) OTBR_PID=$opid_ ;; esac ;;
      esac
    fi
    zr_services_stop || { zr_say error "$ZR_LAST_MODE" "$WHY"; return 1; }
    if [ ! -e "$ZR_MARK" ]; then zr_release_tty; fi
  fi
  if [ -d "$ZR_DIR" ]; then
    thread_leave || { zr_say error "$ZR_LAST_MODE" "$WHY"; return 1; }
    thread_stored
  fi
  case "$ZR_LAST_MODE" in
    off|zigbee_tcp)
      if [ ! -e "$ZR_MARK" ]; then
        if [ "$ZR_LAST_MODE" = off ]; then zr_off; else zr_zigbee_tcp; fi
        return
      fi
      target_=ncp ;;
    thread|thread_router) target_=rcp ;;
    zigbee_router) target_=router ;;
    *) zr_say error "$ZR_LAST_MODE" "unsupported radio mode"; return ;;
  esac
  if [ -n "$ZR_FAILED" ]; then zr_say error "$ZR_LAST_MODE" "$ZR_FAILED"; return; fi
  if ! zr_in_app; then
    zr_say error "$ZR_LAST_MODE" "router and Thread require stock without zgateway"; return
  fi
  if [ "$target_" = rcp ] && { [ ! -c "$ZR_TUN" ] || [ ! -x "$ZR_BIN/otbr-agent" ] || [ ! -x "$ZR_BIN/ot-ctl" ]; }; then
    zr_say error "$ZR_LAST_MODE" "missing TUN or OpenThread tools"; return
  fi
  if ! mkdir -p "$ZR_DIR" || ! chmod 700 "$ZR_DIR"; then
    zr_say error "$ZR_LAST_MODE" "radio storage unavailable"
    return 1
  fi
  zr_command
  if [ -n "$ZR_PENDING" ] && [ "$ZR_CMD" != backup ]; then
    zr_say applying "$ZR_LAST_MODE" "confirm ZHA/Z2M backup in Settings"; return 0
  fi
  if [ -z "$ZR_ACTIVE" ]; then
    if ! zr_prepare_ncp; then zr_say error "$ZR_LAST_MODE" "$WHY"; return; fi
    if [ "$target_" != ncp ] && ! zr_image "$target_"; then
      zr_say error "$ZR_LAST_MODE" "missing or incorrect $target_ image"; return 1
    fi
    if ! zr_cube_down; then zr_say error "$ZR_LAST_MODE" "waiting for SONOFF cube to stop"; return 1; fi
    if ! zr_vendor_stop; then zr_say error "$ZR_LAST_MODE" "SONOFF did not stop"; return; fi
    [ -f "$ZR_RUN/tty.mode" ] || stat -c %a "$ZR_TTY" > "$ZR_RUN/tty.mode"
    if [ ! -s "$ZR_RUN/tty.mode" ] || ! chmod 600 "$ZR_TTY"; then zr_say error "$ZR_LAST_MODE" "cannot reserve UART"; return; fi
    # Reserve first, then check for processes that opened the port before chmod.
    if [ -n "$(zr_tty_owners)" ]; then zr_say error "$ZR_LAST_MODE" "UART busy"; return; fi
    ZR_PENDING=""
    zr_switch "$target_"; result_=$?
    case "$result_" in
      2) return ;;
      0) ZR_ACTIVE=$target_ ;;
      *) ZR_FAILED=$WHY; zr_say error "$ZR_LAST_MODE" "$WHY"; return ;;
    esac
  fi
  requested_=$(getprop "$ZR_MODE_PROP")
  [ "${requested_:-off}" = "$ZR_LAST_MODE" ] || return 0
  case "$ZR_ACTIVE" in
    ncp) if [ "$ZR_LAST_MODE" = off ]; then zr_off; else zr_zigbee_tcp; fi ;;
    rcp) zr_thread ;;
    router)
      if [ -n "$ZR_CMD" ]; then
        if zr_tool "$ZR_CMD"; then zr_say applying zigbee_router "$ZR_CMD requested"
        else zr_say error zigbee_router "$ZR_CMD failed"; fi
      elif state_=$(zr_tool state); then zr_say ok zigbee_router "$state_"
      else zr_say error zigbee_router "router state unavailable"; fi ;;
  esac
}

zr_release_tty() {
  [ -s "$ZR_RUN/tty.mode" ] || return 0
  chmod "$(cat "$ZR_RUN/tty.mode")" "$ZR_TTY" && rm -f "$ZR_RUN/tty.mode"
}

# Adapted from the S1 agent's dataset handoff and leave ordering. Keep the
# router's settings separate from the border router's persistent network.
num_in() { n_=$(cat "$1" 2>/dev/null); case "$n_" in ''|*[!0-9]*) echo "$2" ;; *) echo "$n_" ;; esac; }
take_app_dataset() {
  if [ ! -e "$ZR_DIR/thread-dataset.in" ]; then
    take_app_file "radio/thread-dataset" max:1024 "$ZR_DIR/thread-dataset.in" move; r_=$?
    [ $r_ = 1 ] && return 0
    [ $r_ = 2 ] && { say "ignoring app dataset hand-off ($WHY)"; return 0; }
    echo "$TAKE_MTIME" > "$ZR_DIR/thread-dataset.in.t"
  fi
  # A time that wasn't recorded (a full /data, or the agent stopped between the move and the write) never gets past
  # a recorded Leave: such a hand-off counts as older than it. With no Leave recorded it is kept.
  if [ "$(num_in "$ZR_DIR/thread-dataset.in.t" 0)" -le "$(num_in "$ZR_DIR/thread-left" -1)" ]; then
    rm -f "$ZR_DIR/thread-dataset.in" "$ZR_DIR/thread-dataset.in.t"
    say "ignoring app dataset hand-off (staged before a Leave)"; return 0
  fi
  d=$(tr -d ' \r\n' < "$ZR_DIR/thread-dataset.in")
  case "$d" in ""|*[!0-9a-fA-F]*) rm -f "$ZR_DIR/thread-dataset.in" "$ZR_DIR/thread-dataset.in.t"; say "ignoring app dataset hand-off (not hex TLVs)"; return 0 ;; esac
  [ $(( ${#d} % 2 )) -eq 0 ] || { rm -f "$ZR_DIR/thread-dataset.in" "$ZR_DIR/thread-dataset.in.t"; say "ignoring app dataset hand-off (odd length)"; return 0; }
  rm -f "$ZR_DIR/thread-dataset.tmp"
  if ! { ( umask 077; echo "$d" > "$ZR_DIR/thread-dataset.tmp" ) && [ "$(cat "$ZR_DIR/thread-dataset.tmp")" = "$d" ] &&
         mv -f "$ZR_DIR/thread-dataset.tmp" "$ZR_DIR/thread-dataset"; }; then
    rm -f "$ZR_DIR/thread-dataset.tmp"
    [ -n "$DS_FAILED" ] || say "cannot store the new Thread dataset (/data full?): keeping the current one, trying again"
    DS_FAILED=1; return 0
  fi
  # stored: anything the app stages from now on is newer than this one, so the Leave's time has done its job
  rm -f "$ZR_DIR/thread-dataset.in" "$ZR_DIR/thread-dataset.in.t" "$ZR_DIR/thread-left"; DS_FAILED=""; JOINED=""; JFAILS=0
  say "new Thread dataset from the app"  # never log the dataset itself
  thread_stored
  # a running agent may be attached elsewhere: restart it, the next pass joins with the new dataset
  zr_ot_stop
}
# "Leave Thread network" (v4, any mode, Off included): the app writes files/radio/thread-leave; the
# agent detaches a running router, then deletes the dataset it was given ($ZR_DIR/thread-dataset, the
# network key) and the router's OpenThread settings ($ZR_DIR/thread_router). The border-router mode's own
# network ($ZR_DIR/thread) is not touched. Result in sys.glassworks.radio.thread_leave = "<ok|error> <epoch>: ...".
thread_leave() {
  take_app_file "radio/thread-leave" max:64 "$ZR_DIR/thread-leave.req" move; r_=$?
  [ $r_ = 1 ] && return 0
  rm -f "$ZR_DIR/thread-leave.req"
  [ $r_ = 2 ] && { setp sys.glassworks.radio.thread_leave "error $(date +%s): $WHY"; return 0; }
  [ $(( $(date +%s) - TAKE_MTIME )) -le 120 ] || { setp sys.glassworks.radio.thread_leave "error $(date +%s): request too old, ignored"; return 0; }
  lt_=$TAKE_MTIME
  if [ "$ZR_LAST_MODE" = thread_router ] && alive "$OTBR_PID"; then
    timeout 10 "$ZR_BIN/ot-ctl" detach >/dev/null 2>&1   # tell the network we're going (best effort)
    if ! zr_ot_stop; then
      setp sys.glassworks.radio.thread_leave "error $(date +%s): shutdown failed, try Leave again"
      return 1
    fi
  fi
  had_=""; [ -e "$ZR_DIR/thread-dataset" ] && had_=1
  rm -f "$ZR_DIR/thread-dataset" "$ZR_DIR/thread-dataset.tmp"
  # A pending hand-off stays only when it is newer than this request (a Join after the Leave); one staged in the
  # app's files is judged by take_app_dataset against thread-left when it is taken.
  [ "$(num_in "$ZR_DIR/thread-dataset.in.t" 0)" -gt "$lt_" ] || rm -f "$ZR_DIR/thread-dataset.in" "$ZR_DIR/thread-dataset.in.t"
  # our own root dir; a symlink there (only root could make one) is removed, never followed
  if [ -L "$ZR_DIR/thread_router" ]; then rm -f "$ZR_DIR/thread_router"; elif [ -e "$ZR_DIR/thread_router" ]; then rm -rf "$ZR_DIR/thread_router"; had_=1; fi
  JOINED=""; JFAILS=0
  if [ -e "$ZR_DIR/thread-dataset" ] || [ -e "$ZR_DIR/thread_router" ]; then
    setp sys.glassworks.radio.thread_leave "error $(date +%s): could not delete the Thread settings"; return 0
  fi
  # what makes a hand-off staged before this request never join (take_app_dataset): no "ok" without it
  if ! { echo "$lt_" > "$ZR_DIR/thread-left.tmp" && mv -f "$ZR_DIR/thread-left.tmp" "$ZR_DIR/thread-left"; }; then
    rm -f "$ZR_DIR/thread-left.tmp"
    setp sys.glassworks.radio.thread_leave "error $(date +%s): could not record the Leave (/data full?)"; return 0
  fi
  if [ -n "$had_" ]; then leave_msg_="Thread dataset and router settings deleted"; else leave_msg_="no Thread network was stored"; fi
  setp sys.glassworks.radio.thread_leave "ok $(date +%s): $leave_msg_"
  say "Thread network left: dataset and router settings deleted"   # never the dataset itself
}
# Failed joins count across loops (JFAILS; the main loop's FAILS restarts with every pass whose processes are up). After 21 in a
# row with one dataset it stops trying that one and says so; a new dataset, Leave or a restart tries again.
JFAILS=0
# Interactive ot-ctl exits on stdin EOF, even with a reply pending. Keep the pipe
# open briefly and require an explicit Done. The validated file ends in a newline.
zr_ot_dataset() {
  { printf 'dataset set active '; cat "$ZR_DIR/thread-dataset"; sleep 1; } |
    zr_ot | tr -d '\r' | grep -Eq '^(> )?Done$'
}

thread_router_join() {
  [ -n "$JOINED" ] && return 0
  [ -s "$ZR_DIR/thread-dataset" ] || return 0
  [ $JFAILS -gt 20 ] && { zr_say error thread_router "joining failed $JFAILS times (dataset rejected?): send a new one"; return 1; }
  if zr_ot_dataset && zr_ot ifconfig up >/dev/null &&
     zr_ot thread start >/dev/null; then
    JOINED=1; JFAILS=0
  else
    JFAILS=$((JFAILS + 1))
    zr_say error thread_router "ot-ctl join steps failed (dataset rejected?)"; return 1
  fi
}
thread_stored() {
  if [ -s "$ZR_DIR/thread-dataset" ] || [ -e "$ZR_DIR/thread_router" ]; then t_=yes; else t_=no; fi
  [ "$t_" = "$TSTORED" ] && return 0
  TSTORED=$t_; setprop sys.glassworks.radio.thread_stored "$t_"
}
TSTORED=""
