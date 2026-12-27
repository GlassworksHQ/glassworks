# glassworks_radio.sh: the NSPanel Pro 120's radio-mode and radio-firewall (docs/frame-agent.md), for the frame
# agent. Sourced by glassworks_agent.sh after frame-agent/glassworks_agent_lib.sh (say, setp, alive, ipt,
# take_app_file, hex_ip4, hex_ip6, DIR, BOOT, RBUNDLE, DEV). UNTESTED ON A PANEL: radio changes need a
# real-panel run before merge (AGENTS.md rule 4).
#
# Modes (persist.glassworks.radio_mode):
#   off (default)  SONOFF's Zigbee stack is left alone. If this agent stopped it earlier in this boot, it lets it
#                  run again (SIGCONT to guard_process.sh, which restarts zgateway) and waits for zgateway.
#   zigbee_tcp     Stops SONOFF's Zigbee children (never rootservice, which clears the five-boot counter):
#                  guard_process.sh is paused (SIGSTOP), zgateway is ended (SIGTERM, then SIGKILL). On 4.x, which has
#                  no zgateway, SONOFF's app is force-stopped instead (its Zigbee stack runs inside it). Copies
#                  zgateway's own files, checks nobody holds the UART, then runs glassworks_serial_bridge on it.
#                  Until a backup of the radio's network exists the bridge listens on loopback only, so the app
#                  (or a computer through `adb forward`) can take one; then on every address, behind the firewall.
# The agent also sources glassworks_modes.sh for thread, thread_router and zigbee_router.
#
# The serial settings are what SONOFF's zgateway sets on ttyS5, read on the first unit (research/hardware.md,
# "Radio probe"): 115200 8N1 with XON/XOFF, not RTS/CTS. ZIGBEE_BAUD and ZIGBEE_FLOW in $ZR_DIR/radio.conf
# (root-only) override them (4.x defaults to no flow); a value there the bridge doesn't take is an error, never a silent default.
#
# Status (S1 contract 5 names): sys.glassworks.radio.status "<applying|ok|error> <mode>[: detail]",
# sys.glassworks.radio.allowed "<app|conf> <any|none|addresses>", sys.glassworks.radio.peer "none" |
# "<address> <epoch>" (EZSP client, never logged).

ZR_MODE_PROP=persist.glassworks.radio_mode
ZR_ALLOW_PROP=persist.glassworks.radio_allow
ZR_STATUS=sys.glassworks.radio.status
ZR_ALLOWED=sys.glassworks.radio.allowed
ZR_PEER=sys.glassworks.radio.peer
ZR_PORT=6638
ZR_CHAIN=GWRADIO
ZR_EVERY=${GWR_EVERY:-3}
ZR_DIR=${GWR_DIR:-$DIR/radio}
ZR_RUN=${GWR_RUN:-${GW_RUN:-/dev/glassworks}/radio}        # RAM: gone after a restart, as SONOFF's stack's state is
ZR_PROC=${GWR_PROC:-/proc}
ZR_TTY=${GWR_TTY:-/dev/ttyS5}
ZR_HOST_NAME=${GWR_HOST_NAME:-zgateway}
ZR_GUARD_NAME=${GWR_GUARD_NAME:-guard_process.sh}
# Stock 4.x has no zgateway: SONOFF's app runs the Zigbee stack itself (com.coolkit.zigbee.ZigbeeService, EZSP v14 /
# EmberZNet 8.0.2 on the radio, read 2026-12-15). Then "SONOFF's stack" is that app: zigbee_tcp force-stops it, and
# the frame agent keeps it stopped while zigbee_tcp holds the UART (glassworks_agent.sh, va_wanted).
ZR_HOST_BIN=${GWR_HOST_BIN:-/vendor/bin/siliconlabs_host/zgateway}
ZR_APP=${GWR_APP:-com.eWeLinkControlPanel}
ZR_TERMUX=${GWR_TERMUX:-/data/data/com.termux}
ZR_SV_DIR=$ZR_TERMUX/files/usr/var/service
ZR_CUBE_READY=""
ZR_VENDOR_DATA=${GWR_VENDOR_DATA:-}                          # zgateway's own files; set once the bench finds them
ZR_RESTORE_WAIT=${GWR_RESTORE_WAIT:-60}                      # seconds for zgateway to come back after Off
ZR_BACKUP_MAX=262144
ZR_BRIDGE_TRIES=5                                            # bridge exits in a row before giving up
ZR_RESPAWNS=5                                                # zgateway kills in one session before giving up

ZR_SHOWN=-; ZR_ALLOWED_SHOWN=-; ZR_PEER_SHOWN=-; ZR_PEER_KEY=""; ZR_PEER_VALUE=""
ZR_BRIDGE_PID=""; ZR_BRIDGE_BIND=-; ZR_BRIDGE_FAILS=0; ZR_KILLS=0
ZR_FW_STATE=""; ZR_FW_EFF=""; ZR_FW_SRC=""; ZR_FW_LIST=""; ZR_FW_BAD=""; ZR_FW_BAD_SAID=""
ZR_RESTORE_SINCE=""; ZR_PID=""; ZR_GAVE_UP=""; ZR_LAST_MODE=-

zr_say() { # state mode [detail]: only writes when it changed
  v_="$1 $2${3:+: $3}"
  [ "$v_" = "$ZR_SHOWN" ] && return 0
  ZR_SHOWN=$v_; setp $ZR_STATUS "$v_"; say "radio: $v_"
}

# --- configuration ---------------------------------------------------------------------------------
# radio.conf: KEY=value lines, read (never sourced). Only these keys; anything else is ignored.
ZR_DEFAULT_BAUD=115200
ZR_DEFAULT_FLOW=xonxoff
zr_conf() {
  ZIGBEE_BAUD=$ZR_DEFAULT_BAUD; ZIGBEE_FLOW=$ZR_DEFAULT_FLOW; RADIO_ALLOW=""; ZR_CONF_BAD=""
  zr_in_app && ZIGBEE_FLOW=none
  f_=$ZR_DIR/radio.conf
  [ -f "$f_" ] && [ ! -L "$f_" ] || return 0
  while IFS='=' read -r k_ v_; do
    v_=${v_%\"}; v_=${v_#\"}; v_=${v_%\'}; v_=${v_#\'}
    case "$k_" in
      ZIGBEE_BAUD) case "$v_" in 9600|19200|38400|57600|115200|230400|460800|921600) ZIGBEE_BAUD=$v_ ;; *) ZR_CONF_BAD=ZIGBEE_BAUD ;; esac ;;
      ZIGBEE_FLOW) case "$v_" in none|rtscts|xonxoff) ZIGBEE_FLOW=$v_ ;; *) ZR_CONF_BAD=ZIGBEE_FLOW ;; esac ;;
      RADIO_ALLOW) RADIO_ALLOW=$v_ ;;
    esac
  done < "$f_"
}

zr_bridge_bin() {
  [ -n "$GWR_BRIDGE" ] && { echo "$GWR_BRIDGE"; return; }
  for b_ in ${DEV:+"$DEV/glassworks_serial_bridge"} ${RBUNDLE:+"$RBUNDLE/bin/glassworks_serial_bridge"} \
      "$BOOT/glassworks_serial_bridge"; do
    [ -x "$b_" ] && { echo "$b_"; return; }
  done
}

# --- SONOFF's Zigbee stack -------------------------------------------------------------------------
# "pid name" for every process whose program is $1: the first word of its command line, or the second when the
# first is a shell (guard_process.sh runs as `sh guard_process.sh`).
zr_find() {
  ps -A -o pid= -o args= 2>/dev/null | while read -r p_ a_ b_ rest_; do
    w_=${a_##*/}
    case "$w_" in sh|mksh|bash|dash) w_=${b_##*/} ;; esac
    [ "$w_" = "$1" ] && [ "$p_" != "$$" ] && echo "$p_"
  done
}

zr_gone() { # pid: exited, or a zombie its paused parent hasn't reaped yet
  alive "$1" || return 0
  case "$(ps -o stat= -p "$1" 2>/dev/null)" in *Z*) return 0 ;; esac
  return 1
}
zr_wait_gone() { # pid tenths
  i_=0; while ! zr_gone "$1" && [ $i_ -lt "$2" ]; do sleep 0.1; i_=$((i_+1)); done
  zr_gone "$1"
}

# Only the radio loop controls runit, so HOME handoff cannot resume cube mid-upload.
# Drop all supplementary groups and switch to the package owner before running
# anything from Termux. sv -w waits for runsv to confirm the process state.
zr_sv() {
  sv_uid_=$(stat -c %u "$ZR_TERMUX") || return 1
  case "$sv_uid_" in 1[0-9][0-9][0-9][0-9]) ;; *) return 1 ;; esac
  "$OV_MAGISK_BB" timeout 6 "$OV_MAGISK_BB" setuidgid "$sv_uid_:$sv_uid_" \
    "$ZR_TERMUX/files/usr/bin/sv" -w 3 "$1" "$ZR_SV_DIR/$2" </dev/null >/dev/null 2>&1
}

zr_pause_service() {
  [ -d "$ZR_SV_DIR/$1" ] || return 0
  # Record intent first. Even a timed-out down request may reach runsv.
  if [ ! -f "$ZR_RUN/$1.paused" ] && [ ! -f "$ZR_RUN/$1.pending" ]; then
    mkdir -p "$ZR_RUN" && chmod 700 "$ZR_RUN" && : > "$ZR_RUN/$1.pending" || return 1
  fi
  zr_sv down "$1" || return 1
  if [ -f "$ZR_RUN/$1.pending" ]; then
    mv "$ZR_RUN/$1.pending" "$ZR_RUN/$1.paused" || return 1
    say "SONOFF's $1 service: paused"
  fi
}

zr_resume_services() {
  for sv_ in mosquitto cube; do
    [ -f "$ZR_RUN/$sv_.paused" ] || [ -f "$ZR_RUN/$sv_.pending" ] || continue
    if zr_sv up "$sv_"; then
      rm -f "$ZR_RUN/$sv_.paused" "$ZR_RUN/$sv_.pending"
      say "SONOFF's $sv_ service: resumed"
    fi
  done
}

zr_cube_down() {
  zr_in_app && [ -d "$ZR_SV_DIR/cube" ] || return 0
  [ "$ZR_CUBE_READY" = yes ]
}

# Every pid with $ZR_TTY open, other than our bridge.
zr_tty_owners() {
  zr_cube_down || { echo cube; return 1; }
  # Pass directories, not thousands of fd paths. ls omits the header for a single directory.
  set -- "$ZR_PROC"/[0-9]*/fd/
  p_=${1#"$ZR_PROC"/}; p_=${p_%%/*}
  # shellcheck disable=SC2012  # Android ls lists numeric proc entries and their symlink targets in one pass.
  ls -ln "$@" 2>/dev/null | while IFS= read -r line_; do
    case "$line_" in
      "$ZR_PROC"/*/fd:|"$ZR_PROC"/*/fd/:) p_=${line_#"$ZR_PROC"/}; p_=${p_%%/*} ;;
      l*" -> $ZR_TTY") [ "$p_" = "$ZR_BRIDGE_PID" ] || echo "$p_" ;;
    esac
  done | sort -u
}

zr_in_app() { [ ! -e "$ZR_HOST_BIN" ]; } # 0 on 4.x, where SONOFF's Zigbee stack is its app

# 3.x: pauses every guard (recorded, so Off can resume exactly those) and ends zgateway. 0 when zgateway is gone.
# 4.x: force-stops SONOFF's app. 0 when it is gone.
zr_vendor_stop() {
  mkdir -p "$ZR_RUN" && chmod 700 "$ZR_RUN"
  if zr_in_app; then
    va_home_ok || return 1
    : >> "$ZR_RUN/vendor-stopped"
    [ -z "$(zr_find "$ZR_APP")" ] && return 0
    ZR_KILLS=$((ZR_KILLS+1))
    am force-stop "$ZR_APP" >/dev/null 2>&1 && va_after_stop
    i_=0; while [ -n "$(zr_find "$ZR_APP")" ] && [ $i_ -lt 30 ]; do sleep 0.1; i_=$((i_+1)); done
    say "radio: stopped SONOFF's app (its Zigbee stack)"
    [ -z "$(zr_find "$ZR_APP")" ]
    return
  fi
  for p_ in $(zr_find "$ZR_GUARD_NAME"); do
    grep -qx "$p_" "$ZR_RUN/guards" 2>/dev/null && continue
    kill -STOP "$p_" 2>/dev/null && echo "$p_" >> "$ZR_RUN/guards" && say "radio: paused $ZR_GUARD_NAME"
  done
  : >> "$ZR_RUN/vendor-stopped"
  hosts_=$(zr_find "$ZR_HOST_NAME")
  [ -z "$hosts_" ] && return 0
  ZR_KILLS=$((ZR_KILLS+1))
  for p_ in $hosts_; do kill -TERM "$p_" 2>/dev/null; done
  for p_ in $hosts_; do
    zr_wait_gone "$p_" 50 || { kill -KILL "$p_" 2>/dev/null; zr_wait_gone "$p_" 20; }
  done
  say "radio: stopped $ZR_HOST_NAME"
  [ -z "$(zr_find "$ZR_HOST_NAME")" ]
}

# Lets the paused guards run again. Off then waits (across loops) for zgateway to come back.
zr_vendor_resume() {
  g_=$(cat "$ZR_RUN/guards" 2>/dev/null)
  for p_ in $g_; do kill -CONT "$p_" 2>/dev/null; done
  rm -f "$ZR_RUN/guards" "$ZR_RUN/vendor-stopped"
  [ -n "$g_" ] && say "radio: resumed $ZR_GUARD_NAME"
  return 0
}

# A copy of zgateway's own files (its device list), made while it is stopped, once per change. The last 3 are
# kept, root-only. 0 when the newest copy matches; 1 with WHY when no complete copy could be made.
zr_backup_host() {
  [ -n "$ZR_VENDOR_DATA" ] && [ -d "$ZR_VENDOR_DATA" ] || return 0
  b_=$ZR_DIR/zigbee-backup
  { mkdir -p "$b_" && chmod 700 "$b_"; } || { WHY="cannot create zigbee-backup/"; return 1; }
  last_=$(ls "$b_" 2>/dev/null | grep '^host-' | tail -1)
  [ -n "$last_" ] && zr_same_tree "$ZR_VENDOR_DATA" "$b_/$last_" && return 0
  n_=$b_/host-$(date +%Y%m%d-%H%M%S)
  rm -rf "$n_.tmp"
  if ! { ( umask 077; cp -Rp "$ZR_VENDOR_DATA" "$n_.tmp" ) && zr_same_tree "$ZR_VENDOR_DATA" "$n_.tmp" && mv "$n_.tmp" "$n_"; }; then
    rm -rf "$n_.tmp"; WHY="no complete copy of $ZR_HOST_NAME's files (/data full?)"; return 1
  fi
  set -- $(ls "$b_" | grep '^host-' | grep -v '\.tmp$'); while [ $# -gt 3 ]; do rm -rf "${b_:?}/$1"; shift; done
  say "radio: copied $ZR_HOST_NAME's files"
}

zr_same_tree() { # a b: every regular file of a is in b with the same bytes, and b has no others
  ( cd "$1" && find . -type f ) | sort > "$ZR_RUN/tree.a" || return 1
  ( cd "$2" && find . -type f ) | sort > "$ZR_RUN/tree.b" || return 1
  cmp -s "$ZR_RUN/tree.a" "$ZR_RUN/tree.b" || return 1
  while read -r f_; do cmp -s "$1/$f_" "$2/$f_" || return 1; done < "$ZR_RUN/tree.a"
}

# The radio's own network (keys, PAN, frame counters live on the EFR32, not on Android) must be backed up before
# anyone but loopback may reach the radio. The app takes it over loopback and hands it over as
# files/radio/zigbee-backup.json; a bench can put one in $ZR_DIR/zigbee-backup/ as root. 0 = a backup exists.
zr_backup_radio() {
  b_=$ZR_DIR/zigbee-backup
  if command -v take_app_file >/dev/null 2>&1 && [ -n "$APP_DATA" ]; then
    { mkdir -p "$b_" && chmod 700 "$b_"; } 2>/dev/null
    t_=$b_/incoming.tmp
    take_app_file radio/zigbee-backup.json max:$ZR_BACKUP_MAX "$t_" move; r_=$?
    if [ $r_ = 0 ]; then
      l_=""; IFS= read -r l_ < "$t_"
      if [ "${l_%"${l_#?}"}" = "{" ]; then
        chmod 600 "$t_"; mv "$t_" "$b_/radio-$(date +%Y%m%d-%H%M%S).json"; say "radio: took a backup of the radio's network"
      else
        rm -f "$t_"; say "radio: refused zigbee-backup.json (not a backup)"
      fi
    elif [ $r_ = 2 ]; then
      say "radio: $WHY"
    fi
  fi
  ls "$b_" 2>/dev/null | grep -q '^radio-.*\.json$'
}

# --- the bridge ------------------------------------------------------------------------------------
zr_bridge_stop() {
  if ! zr_gone "$ZR_BRIDGE_PID"; then
    kill -TERM "$ZR_BRIDGE_PID" 2>/dev/null
    zr_wait_gone "$ZR_BRIDGE_PID" 30 || kill -KILL "$ZR_BRIDGE_PID" 2>/dev/null
  fi
  [ -n "$ZR_BRIDGE_PID" ] && wait "$ZR_BRIDGE_PID" 2>/dev/null || true
  ZR_BRIDGE_PID=""; ZR_BRIDGE_BIND=-; rm -f "$ZR_RUN/bridge.pid"
}

zr_bridge_start() { # bind ("" = every address)
  mkdir -p "$ZR_RUN"
  "$ZR_BRIDGE_BIN" --device "$ZR_TTY" --baud "$ZIGBEE_BAUD" --flow "$ZIGBEE_FLOW" --port $ZR_PORT \
    ${1:+--bind "$1"} </dev/null 2>"$ZR_RUN/bridge.log" &
  ZR_BRIDGE_PID=$!; ZR_BRIDGE_BIND=$1
  echo "$ZR_BRIDGE_PID" > "$ZR_RUN/bridge.pid"
}

# Once per agent start: a bridge an earlier agent left running (it died, the bridge didn't) still holds the
# UART. It is ours (its pid is recorded and it runs glassworks_serial_bridge), so it goes; the mode starts afresh.
zr_orphan() {
  p_=$(cat "$ZR_RUN/bridge.pid" 2>/dev/null); rm -f "$ZR_RUN/bridge.pid"
  case "$p_" in ''|*[!0-9]*) return 0 ;; esac
  case "$(ps -o args= -p "$p_" 2>/dev/null)" in
    *glassworks_serial_bridge*) kill -TERM "$p_" 2>/dev/null; zr_wait_gone "$p_" 30 || kill -KILL "$p_" 2>/dev/null
      say "radio: stopped the bridge an earlier agent left running" ;;
  esac
}

zr_bridge_why() { sed -n 's/^glassworks_serial_bridge: //p' "$ZR_RUN/bridge.log" 2>/dev/null | grep -v '^listening\|^client\|at [0-9]* baud' | tail -1; }

# --- firewall (as the S1's, frames/aqara-s1-plus/docs/radio.md#firewall-only-home-assistant-by-default) -----
zr_save() { if [ "$1" = 6 ]; then ip6tables-save -t filter; else iptables-save -t filter; fi; }
zr_restore() { if [ "$1" = 6 ]; then ip6tables-restore -w 5 --noflush; else iptables-restore -w 5 --noflush; fi; }

zr_fw_wanted() {
  if [ -n "$RADIO_ALLOW" ]; then ZR_FW_SRC=conf; v_=$RADIO_ALLOW
  else ZR_FW_SRC=app; v_=$(getprop $ZR_ALLOW_PROP); fi
  ZR_FW_LIST=""; ZR_FW_BAD=""
  set -f
  for t_ in $(echo "$v_" | tr ',' ' '); do
    case "$t_" in
      any|ANY) ZR_FW_LIST=any; break ;;
      none|NONE) ;;
      *:*) case "$t_" in *[!0-9a-fA-F:./]*) ZR_FW_BAD="$ZR_FW_BAD $t_" ;; *) ZR_FW_LIST="$ZR_FW_LIST $t_" ;; esac ;;
      *.*) case "$t_" in *[!0-9./]*) ZR_FW_BAD="$ZR_FW_BAD $t_" ;; *) ZR_FW_LIST="$ZR_FW_LIST $t_" ;; esac ;;
      *) ZR_FW_BAD="$ZR_FW_BAD $t_" ;;
    esac
  done
  set +f
  ZR_FW_LIST=${ZR_FW_LIST# }; ZR_FW_BAD=${ZR_FW_BAD# }
}

zr_fw_count() { # family list
  n_=0
  for t_ in $2; do case "$t_" in *:*) [ "$1" = 6 ] && n_=$((n_+1)) ;; *) [ "$1" = 4 ] && n_=$((n_+1)) ;; esac; done
  echo $n_
}

zr_fw_jump() { echo "-A INPUT -p tcp -m tcp --dport $ZR_PORT -j $ZR_CHAIN"; }

zr_fw_ok() { # family list: lo + one RETURN per address + DROP, and exactly one jump in INPUT
  s_=$(zr_save $1) || return 1
  [ "$(printf '%s\n' "$s_" | grep -c "^-A $ZR_CHAIN ")" = $(( $(zr_fw_count $1 "$2") + 2 )) ] || return 1
  printf '%s\n' "$s_" | grep -q "^-A $ZR_CHAIN -j DROP\$" || return 1
  [ "$(printf '%s\n' "$s_" | grep "^-A INPUT .*-j $ZR_CHAIN\$")" = "$(zr_fw_jump)" ]
}

zr_fw_del_jumps() {
  zr_save $1 | sed -n "s/^-A INPUT \(.*-j $ZR_CHAIN\)\$/-D INPUT \1/p" | while read -r l_; do
    # shellcheck disable=SC2086
    ipt $1 $l_
  done
}

zr_fw_set() { # family list: the chain's contents in one commit, then one jump at the top of INPUT
  mkdir -p "$ZR_RUN"; : > "$ZR_RUN/firewall"  # rules live in RAM too: a later agent this boot clears them
  {
    echo "*filter"
    echo ":$ZR_CHAIN - [0:0]"
    echo "-A $ZR_CHAIN -i lo -j RETURN"
    for t_ in $2; do
      case "$t_" in *:*) [ "$1" = 6 ] ;; *) [ "$1" = 4 ] ;; esac && echo "-A $ZR_CHAIN -s $t_ -j RETURN"
    done
    echo "-A $ZR_CHAIN -j DROP"
    echo "COMMIT"
  } | zr_restore $1 || return 1
  if [ "$(zr_save $1 | grep "^-A INPUT .*-j $ZR_CHAIN\$")" != "$(zr_fw_jump)" ]; then
    zr_fw_del_jumps $1
    ipt $1 -I INPUT 1 -p tcp -m tcp --dport $ZR_PORT -j $ZR_CHAIN || return 1
  fi
}

zr_fw_clear() {
  for f_ in 4 6; do
    zr_save $f_ 2>/dev/null | grep -q -- "-j $ZR_CHAIN\$\|^:$ZR_CHAIN " || continue
    zr_fw_del_jumps $f_
    ipt $f_ -F $ZR_CHAIN 2>/dev/null; ipt $f_ -X $ZR_CHAIN 2>/dev/null
  done
  return 0
}

zr_allowed_value() {
  out_="$ZR_FW_SRC"; n_=0
  [ -n "$ZR_FW_EFF" ] || { echo "$out_ none"; return; }
  for t_ in $ZR_FW_EFF; do
    if [ $n_ -gt 0 ] || [ $(( ${#out_} + ${#t_} + 1 + 4 )) -gt 91 ]; then n_=$((n_+1)); else out_="$out_ $t_"; fi
  done
  [ $n_ -gt 0 ] && out_="$out_ +$n_"
  echo "$out_"
}

zr_allowed_show() { [ "$1" = "$ZR_ALLOWED_SHOWN" ] && return 0; ZR_ALLOWED_SHOWN=$1; setprop $ZR_ALLOWED "$1"; }

# Every loop in zigbee_tcp. 1 (WHY set) when the rules could not be put in place.
zr_fw_apply() {
  zr_fw_wanted
  [ -n "$ZR_FW_BAD" ] && [ "$ZR_FW_BAD" != "$ZR_FW_BAD_SAID" ] && { say "radio firewall: ignoring '$ZR_FW_BAD' (not an address)"; ZR_FW_BAD_SAID=$ZR_FW_BAD; }
  if [ "$ZR_FW_LIST" = any ]; then
    [ "$ZR_FW_STATE" = any ] || { zr_fw_clear; ZR_FW_STATE=any; ZR_FW_EFF=any; say "radio firewall: off (allow any), $ZR_FW_SRC"; }
  else
    sig_="$ZR_FW_LIST"
    if [ "$ZR_FW_STATE" != "|$sig_" ] || ! zr_fw_ok 4 "$ZR_FW_EFF" || ! zr_fw_ok 6 "$ZR_FW_EFF"; then
      ZR_FW_EFF=$ZR_FW_LIST
      if ! zr_fw_set 4 "$ZR_FW_EFF" || ! zr_fw_set 6 "$ZR_FW_EFF"; then
        say "radio firewall: iptables rejected '$ZR_FW_EFF', allowing loopback only"
        ZR_FW_EFF=""
        zr_fw_set 4 "" && zr_fw_set 6 ""
      fi
      if ! zr_fw_ok 4 "$ZR_FW_EFF" || ! zr_fw_ok 6 "$ZR_FW_EFF"; then
        ZR_FW_STATE=unknown; WHY="firewall rules for tcp:$ZR_PORT could not be set"; return 1
      fi
      [ "$ZR_FW_STATE" = "|$sig_" ] || say "radio firewall: tcp:$ZR_PORT from ${ZR_FW_EFF:-loopback only} ($ZR_FW_SRC)"
      ZR_FW_STATE="|$sig_"
    fi
  fi
  zr_allowed_show "$(zr_allowed_value)"
  return 0
}

# Off: removes our rules, if this agent or an earlier one this boot put any in. Otherwise iptables isn't called.
zr_fw_off() {
  [ "$ZR_FW_STATE" = clear ] && return 0
  [ -n "$ZR_FW_STATE" ] || [ -e "$ZR_RUN/firewall" ] && zr_fw_clear
  rm -f "$ZR_RUN/firewall"; ZR_FW_STATE=clear; ZR_FW_EFF=""; zr_allowed_show ""
}

# --- who is connected (never logged) ---------------------------------------------------------------
zr_peer_show() { [ "$1" = "$ZR_PEER_SHOWN" ] && return 0; ZR_PEER_SHOWN=$1; setprop $ZR_PEER "$1"; }
zr_peer() {
  pp_=$(printf '%04X' $ZR_PORT); k_=""
  for f_ in "$ZR_PROC/net/tcp" "$ZR_PROC/net/tcp6"; do
    [ -r "$f_" ] || continue
    while read -r sl_ loc_ rem_ st_ rest_; do
      [ "$st_" = 01 ] && [ "${loc_##*:}" = "$pp_" ] && { k_=$rem_; break; }
    done < "$f_"
    [ -n "$k_" ] && break
  done
  if [ -z "$k_" ]; then ZR_PEER_KEY=""; zr_peer_show none; return 0; fi
  if [ "$k_" != "$ZR_PEER_KEY" ]; then
    ZR_PEER_KEY=$k_; a_=${k_%:*}
    if [ ${#a_} = 32 ]; then a_=$(hex_ip6 "$a_"); else a_=$(hex_ip4 "$a_"); fi
    ZR_PEER_VALUE="$a_ $(date +%s)"
  fi
  zr_peer_show "$ZR_PEER_VALUE"
}

# --- one pass --------------------------------------------------------------------------------------
zr_off() {
  zr_bridge_stop
  if command -v zr_release_tty >/dev/null; then zr_release_tty; fi
  zr_fw_off
  zr_peer_show ""
  ZR_KILLS=0; ZR_BRIDGE_FAILS=0; ZR_GAVE_UP=""
  if [ -e "$ZR_RUN/vendor-stopped" ]; then
    zr_vendor_resume
    # 4.x: nothing to wait for. SONOFF's app starts again with the panel unless the agent keeps it stopped.
    zr_in_app || ZR_RESTORE_SINCE=$(date +%s)
  fi
  if [ -n "$ZR_RESTORE_SINCE" ]; then
    if [ -n "$(zr_find "$ZR_HOST_NAME")" ]; then
      ZR_RESTORE_SINCE=""; say "radio: $ZR_HOST_NAME is back"
    elif [ $(( $(date +%s) - ZR_RESTORE_SINCE )) -lt "$ZR_RESTORE_WAIT" ]; then
      zr_say applying off "waiting for SONOFF's Zigbee stack"; return 0
    else
      zr_say error off "SONOFF's Zigbee stack did not come back; restart the panel"; return 0
    fi
  fi
  zr_say ok off
}

# Stops trying until the mode changes: the bridge goes, SONOFF's stack runs again, the status says why.
zr_give_up() { # why
  zr_bridge_stop; zr_fw_off; zr_peer_show ""
  [ -e "$ZR_RUN/vendor-stopped" ] && zr_vendor_resume
  ZR_GAVE_UP="$1; stock Zigbee restored"
  zr_say error zigbee_tcp "$ZR_GAVE_UP"
}

zr_zigbee_tcp() {
  [ -n "$ZR_GAVE_UP" ] && { zr_say error zigbee_tcp "$ZR_GAVE_UP"; return 0; }
  zr_conf
  ZR_BRIDGE_BIN=$(zr_bridge_bin)
  [ -z "$ZR_CONF_BAD" ] || {
    zr_say error zigbee_tcp "radio.conf: $ZR_CONF_BAD has a value the bridge doesn't take"; return 0; }
  [ -n "$ZR_BRIDGE_BIN" ] || { zr_say error zigbee_tcp "no glassworks_serial_bridge in the boot image"; return 0; }
  ZR_RESTORE_SINCE=""
  if [ ! -e "$ZR_RUN/vendor-stopped" ] || [ -n "$(zr_find "$ZR_HOST_NAME")" ] || [ -n "$(zr_find_unpaused)" ] ||
     { zr_in_app && [ -n "$(zr_find "$ZR_APP")" ]; }; then
    [ "$ZR_KILLS" -ge "$ZR_RESPAWNS" ] && { zr_give_up "SONOFF's Zigbee stack keeps restarting"; return 0; }
    zr_say applying zigbee_tcp "stopping SONOFF's Zigbee stack"
    zr_vendor_stop || { zr_give_up "$ZR_HOST_NAME did not stop"; return 0; }
  fi
  zr_cube_down || { zr_bridge_stop; zr_say error zigbee_tcp "waiting for SONOFF cube to stop"; return 1; }
  zr_backup_host || { zr_give_up "$WHY"; return 0; }
  o_=$(zr_tty_owners | tr '\n' ' '); o_=${o_% }
  [ -z "$o_" ] || { zr_give_up "${ZR_TTY##*/} is held by another process ($o_)"; return 0; }
  zr_fw_apply || { zr_give_up "$WHY"; return 0; }
  bind_=127.0.0.1
  zr_backup_radio && bind_=""
  ! zr_gone "$ZR_BRIDGE_PID" && [ "$bind_" != "$ZR_BRIDGE_BIND" ] && zr_bridge_stop
  if zr_gone "$ZR_BRIDGE_PID"; then
    [ -n "$ZR_BRIDGE_PID" ] && wait "$ZR_BRIDGE_PID" 2>/dev/null || true
    if [ "$ZR_BRIDGE_BIND" != - ]; then # it exited by itself
      ZR_BRIDGE_FAILS=$((ZR_BRIDGE_FAILS+1)); ZR_BRIDGE_BIND=-
      [ "$ZR_BRIDGE_FAILS" -ge "$ZR_BRIDGE_TRIES" ] && { zr_give_up "bridge: $(zr_bridge_why)"; return 0; }
    fi
    zr_bridge_start "$bind_"
  fi
  zr_peer
  if [ -n "$bind_" ]; then
    zr_say applying zigbee_tcp "waiting for a backup of SONOFF's Zigbee network (loopback only)"
  else
    zr_say ok zigbee_tcp "EZSP on tcp:$ZR_PORT"
  fi
}

zr_find_unpaused() { # guards that run and that we haven't paused
  for p_ in $(zr_find "$ZR_GUARD_NAME"); do grep -qx "$p_" "$ZR_RUN/guards" 2>/dev/null || echo "$p_"; done
}

zr_check() {
  ZR_CUBE_READY=""
  if zr_in_app && [ -d "$ZR_SV_DIR" ]; then
    if va_home_ok && [ "$(getprop persist.glassworks.vendor_app)" != running ]; then
      if [ -d "$ZR_SV_DIR/cube" ] && zr_pause_service cube; then ZR_CUBE_READY=yes; fi
      zr_pause_service mosquitto
    else
      zr_apply release; sv_result_=$?
      zr_resume_services
      return "$sv_result_"
    fi
  fi
  zr_apply
}

zr_apply() {
  m_=$(getprop $ZR_MODE_PROP); m_=${m_:-off}
  # Undo can restore SONOFF HOME before clearing the persisted radio mode. Release the UART immediately.
  if [ "${1:-}" = release ] || { [ "$m_" = zigbee_tcp ] && zr_in_app && ! va_home_ok; }; then m_=off; fi
  [ "$ZR_LAST_MODE" = - ] && zr_orphan
  previous_=$ZR_LAST_MODE; change_=same
  [ "$m_" = "$ZR_LAST_MODE" ] || { change_=changed; ZR_LAST_MODE=$m_; ZR_GAVE_UP=""; ZR_KILLS=0; ZR_BRIDGE_FAILS=0; }
  if command -v zr_modes >/dev/null; then zr_modes "$change_" "$previous_"; return; fi
  if [ -e "$ZR_DIR/nonstock" ]; then zr_say error "$m_" "reinstall the radio frame bundle to restore SONOFF"; return; fi
  case "$m_" in
    off) zr_off ;;
    zigbee_tcp) zr_zigbee_tcp ;;
    *) zr_say error "$m_" "not offered on this panel (off or zigbee_tcp)" ;;
  esac
}

# One check now, then the loop, which ends with the agent. Stopping the agent stops the bridge but leaves
# SONOFF's stack paused (an agent restart in zigbee_tcp must not bounce Home Assistant's radio); Off, or a
# restart of the panel, brings it back.
zr_start() {
  mkdir -p "$ZR_RUN" 2>/dev/null; chmod 700 "$ZR_RUN" 2>/dev/null
  rm -f "$ZR_RUN/uploading"
  (
    if command -v zr_modes >/dev/null; then
      umask 077
      ZR_TERM_PENDING=""
      trap 'if [ -f "$ZR_RUN/uploading" ]; then ZR_TERM_PENDING=1; else zr_services_stop; exit 0; fi' TERM INT
    else
      trap 'zr_bridge_stop; exit 0' TERM INT
    fi
    zr_check
    while :; do sleep "$ZR_EVERY"; zr_check; done
  ) &
  ZR_PID=$!
}

zr_stop() { alive "$ZR_PID" && kill "$ZR_PID"; ZR_PID=""; }
