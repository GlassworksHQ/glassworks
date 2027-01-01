# The cases for test/radio.sh, run by the shell Android uses (mksh, or dash/sh on a computer) with the mocks
# radio.sh puts on PATH. Not run by itself.
# shellcheck shell=sh disable=SC1090,SC1091
set -u
. "$T/glassworks_agent_lib.sh"
. "$T/glassworks_radio.sh"
ZR_EVERY=1

n=0
check() { # description command...
  T_desc=$1; shift
  if "$@"; then n=$((n+1)); else echo "FAIL $T_desc"; echo "  status: $(prop sys.glassworks.radio.status)"; [ -n "${RADIO_DEBUG:-}" ] && { ls -R "$GWR_PROC"; cat "$T/state/bridge.starts"; ps -A -o pid= -o stat= -o args= | grep "$T"; tail -20 "$T/state/log"; }; exit 1; fi
}
prop() { cat "$T/state/$1" 2>/dev/null; }
mode() { setprop persist.glassworks.radio_mode "$1"; }
running() { [ -n "$(zr_find "$1")" ]; }
paused() { for T_p in $(zr_find guard_process.sh); do case "$(ps -o stat= -p "$T_p")" in *T*) return 0 ;; esac; done; return 1; }
status_is() { [ "$(prop sys.glassworks.radio.status)" = "$1" ]; }
# The test's own variables start with T_: the scripts under test use globals ending in _.
until_true() { # tenths command...: polls, without zr_check
  T_max=$1; shift; T_i=0; while ! "$@" && [ $T_i -lt "$T_max" ]; do sleep 0.1; T_i=$((T_i+1)); done; "$@"
}
check_until() { # description tenths command...: zr_check until the command holds
  T_d=$1; T_max=$2; shift 2; T_i=0
  while ! "$@" && [ $T_i -lt "$T_max" ]; do zr_check; sleep 0.1; T_i=$((T_i+1)); done
  check "$T_d" "$@"
}
filter() { cat "$T/ipt/$1-filter" 2>/dev/null; }
has_rule() { filter "$1" | grep -qxF -- "$2"; }
jumps() { filter "$1" | grep -c -- '-j GWRADIO$' || true; }
bridge_alive() { alive "$ZR_BRIDGE_PID"; }
args_have() { grep -q -- "$1" "$T/state/bridge.args"; }
args_lack() { ! grep -q -- "$1" "$T/state/bridge.args"; }
no_ipt() { [ ! -e "$T/ipt/calls" ]; }
host_copies() { ls "$GWR_DIR/zigbee-backup" 2>/dev/null | grep -c '^host-' || true; }
eq() { [ "$1" = "$2" ]; }

mkdir -p "$GWR_PROC/424242/fd"; ln -s /dev/ttyS5 "$GWR_PROC/424242/fd/7"
ln -s /dev/ttyS5 "$GWR_PROC/424242/fd/8"
mkdir -p "$GWR_PROC/424243/fd"; ln -s /dev/ttyS50 "$GWR_PROC/424243/fd/9"
check "exact UART target, once per owner" eq "$(zr_tty_owners)" 424242
check "exclude our bridge" eq "$(ZR_BRIDGE_PID=424242 zr_tty_owners)" ""
rm -rf "${GWR_PROC:?}/424243"
check "single process without a directory header" eq "$(zr_tty_owners)" 424242
rm -rf "${GWR_PROC:?}/424242"

sh "$T/bin/guard_process.sh" &
echo $! > "$T/pids/guard"
until_true 30 running zgateway
check "SONOFF's stack (mock) runs: guard and zgateway" running guard_process.sh

echo "--- off by default: nothing touched"
zr_check
check "no mode set: ok off" status_is "ok off"
check "...zgateway still runs" running zgateway
check "...the guard isn't paused" eval '! paused'
check "...no iptables call at all" no_ipt
check "...no bridge" eval '[ ! -e "$T/state/bridge.args" ]'
check "...nothing recorded as stopped" eval '[ ! -e "$GWR_RUN/vendor-stopped" ]'

echo "--- a mode this panel doesn't have"
mode thread
zr_check
check "thread: an error, with what is offered" status_is "error thread: not offered on this panel (off or zigbee_tcp)"
check "...SONOFF's stack untouched" running zgateway
check "...no iptables call" no_ipt

echo "--- zigbee_tcp: the serial settings"
zr_conf
check "no radio.conf: what zgateway sets on the first unit, 115200 with XON/XOFF" eq "$ZIGBEE_BAUD $ZIGBEE_FLOW" "115200 xonxoff"
mode zigbee_tcp
mkdir -p "$GWR_DIR"
printf 'ZIGBEE_BAUD=12345\nZIGBEE_FLOW=rtscts\n' > "$GWR_DIR/radio.conf"
zr_check
check "a baud in radio.conf the bridge doesn't take: an error, not the default" status_is \
  "error zigbee_tcp: radio.conf: ZIGBEE_BAUD has a value the bridge doesn't take"
check "...SONOFF's stack untouched" running zgateway
printf 'ZIGBEE_BAUD=115200\nZIGBEE_FLOW=hardware\n' > "$GWR_DIR/radio.conf"
zr_check
check "...and a flow control it doesn't take" status_is \
  "error zigbee_tcp: radio.conf: ZIGBEE_FLOW has a value the bridge doesn't take"
printf 'ZIGBEE_BAUD="115200"\nZIGBEE_FLOW=rtscts\nSOMETHING=$(reboot)\n' > "$GWR_DIR/radio.conf"

echo "--- zigbee_tcp: SONOFF's stack stops, loopback only until the radio's network is backed up"
zr_check
check "zgateway is gone" eval '! running zgateway'
check "...the guard is paused, not ended" paused
check "...it stays gone (the guard can't restart it)" eval 'sleep 0.5; ! running zgateway'
check "...recorded as stopped (RAM)" eval '[ -e "$GWR_RUN/vendor-stopped" ] && [ -s "$GWR_RUN/guards" ]'
check "...zgateway's files copied, root-only" eval '[ "$(host_copies)" = 1 ]'
check "...the copy is complete" zr_same_tree "$GWR_VENDOR_DATA" "$GWR_DIR/zigbee-backup/$(ls "$GWR_DIR/zigbee-backup" | grep '^host-')"
check "...the bridge runs" bridge_alive
check "...on loopback only" args_have "--bind 127.0.0.1"
check "...with the UART and the settings from radio.conf" args_have "--device /dev/ttyS5 --baud 115200 --flow rtscts --port 6638"
check "...status says what it waits for" \
  status_is "applying zigbee_tcp: waiting for a backup of SONOFF's Zigbee network (loopback only)"
check "...firewall: loopback, then DROP" eval 'has_rule 4 "-A GWRADIO -i lo -j RETURN" && has_rule 4 "-A GWRADIO -j DROP"'
check "...one jump in INPUT, IPv4" eval '[ "$(jumps 4)" = 1 ] && has_rule 4 "-A INPUT -p tcp -m tcp --dport 6638 -j GWRADIO"'
check "...and IPv6" eval '[ "$(jumps 6)" = 1 ] && has_rule 6 "-A GWRADIO -j DROP"'
check "...nobody allowed yet" eq "$(prop sys.glassworks.radio.allowed)" "app none"
check "...radio.conf is read, never run" eval '! grep -q reboot "$T/state/log" 2>/dev/null; [ -z "${SOMETHING:-}" ]'
b1=$ZR_BRIDGE_PID
zr_check
check "a second pass changes nothing" eval '[ "$ZR_BRIDGE_PID" = "$b1" ] && [ "$(host_copies)" = 1 ] && [ "$(jumps 4)" = 1 ]'

echo "--- the app hands over the backup"
printf 'not a backup\n' > "$T/app/files/radio/zigbee-backup.json"
zr_check
check "something that isn't a backup is refused" eval '! ls "$GWR_DIR/zigbee-backup" | grep -q "^radio-"'
check "...and taken away" eval '[ ! -e "$T/app/files/radio/zigbee-backup.json" ]'
check "...still loopback only" args_have "--bind 127.0.0.1"
ln -s /etc/hosts "$T/app/files/radio/zigbee-backup.json"
zr_check
check "a symlink is refused" eval '! ls "$GWR_DIR/zigbee-backup" | grep -q "^radio-"'
rm -f "$T/app/files/radio/zigbee-backup.json"
printf '{"metadata":{"format":"zigpy/open-coordinator-backup"}}\n' > "$T/app/files/radio/zigbee-backup.json"
zr_check
check "a backup is taken, root-only" eval 'f=$(ls "$GWR_DIR/zigbee-backup" | grep "^radio-.*json$"); [ -n "$f" ] && [ "$(ls -l "$GWR_DIR/zigbee-backup/$f" | cut -c1-10)" = "-rw-------" ]'
check "...moved out of the app's files" eval '[ ! -e "$T/app/files/radio/zigbee-backup.json" ]'
check "...the bridge restarts on every address" eval 'bridge_alive && [ "$ZR_BRIDGE_PID" != "$b1" ] && args_lack "--bind"'
check "...ok" status_is "ok zigbee_tcp: EZSP on tcp:6638"
check "...the old bridge is gone" eval '! alive "$b1"'

echo "--- firewall: only Home Assistant"
setprop persist.glassworks.radio_allow "192.0.2.10, 2001:db8::5 not-an-address!"
zr_check
check "Home Assistant's IPv4 address may connect" has_rule 4 "-A GWRADIO -s 192.0.2.10 -j RETURN"
check "...its IPv6 address in the IPv6 table" has_rule 6 "-A GWRADIO -s 2001:db8::5 -j RETURN"
check "...nothing else" eval '[ "$(filter 4 | grep -c "^-A GWRADIO ")" = 3 ] && [ "$(filter 6 | grep -c "^-A GWRADIO ")" = 3 ]'
check "...said in the allowed status" eq "$(prop sys.glassworks.radio.allowed)" "app 192.0.2.10 2001:db8::5"
check "...the bad token noted in the log" grep -q "ignoring 'not-an-address!'" "$T/state/log"
grep -v -- '-j GWRADIO$' "$T/ipt/4-filter" > "$T/ipt/x" && mv "$T/ipt/x" "$T/ipt/4-filter"
printf '%s\n' '-A INPUT -p tcp -m tcp --dport 6638 -j GWRADIO' '-A INPUT -p tcp -m tcp --dport 6638 -j GWRADIO' >> "$T/ipt/6-filter"
zr_check
check "a lost jump and a duplicate are repaired: one jump each" eval '[ "$(jumps 4)" = 1 ] && [ "$(jumps 6)" = 1 ]'
setprop persist.glassworks.radio_allow any
zr_check
check "any: no rules at all" eval '! filter 4 | grep -q GWRADIO && ! filter 6 | grep -q GWRADIO'
check "...said" eq "$(prop sys.glassworks.radio.allowed)" "app any"
printf 'ZIGBEE_BAUD=115200\nZIGBEE_FLOW=rtscts\nRADIO_ALLOW=198.51.100.0/24\n' > "$GWR_DIR/radio.conf"
zr_check
check "RADIO_ALLOW in radio.conf wins over the app" has_rule 4 "-A GWRADIO -s 198.51.100.0/24 -j RETURN"
check "...said" eq "$(prop sys.glassworks.radio.allowed)" "conf 198.51.100.0/24"
printf 'ZIGBEE_BAUD=115200\nZIGBEE_FLOW=rtscts\n' > "$GWR_DIR/radio.conf"
setprop persist.glassworks.radio_allow 192.0.2.10
zr_check
check "back to the app's list" eq "$(prop sys.glassworks.radio.allowed)" "app 192.0.2.10"
check "...the bridge kept running through every list change" eval '[ "$(wc -l < "$T/state/bridge.starts")" -eq 2 ]'

echo "--- who is connected"
check "nobody: none" eq "$(prop sys.glassworks.radio.peer)" "none"
{ echo "  sl  local_address rem_address   st"
  echo "   0: 00000000:19EE 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 1"
  echo "   1: 0100007F:19EE 0A0200C0:D431 01 00000000:00000000 00:00000000 00000000     0        0 2"; } > "$T/proc/net/tcp"
logged=$(wc -l < "$T/state/log")
zr_check
check "an established client on :6638 is shown with when it came" eval 'case "$(prop sys.glassworks.radio.peer)" in "192.0.2.10 "[0-9]*) true ;; *) false ;; esac'
check "...never logged" eval '[ "$(wc -l < "$T/state/log")" = "$logged" ]'
: > "$T/proc/net/tcp"

echo "--- the bridge exits by itself"
kill -TERM "$ZR_BRIDGE_PID"; until_true 20 eval '! bridge_alive'
zr_check
check "it is started again" bridge_alive
check "...status stays ok" status_is "ok zigbee_tcp: EZSP on tcp:6638"
echo "cannot open /dev/ttyS5: Permission denied" > "$T/state/bridge.fail"
kill -TERM "$ZR_BRIDGE_PID"
check_until "after five quick exits it gives up, with the bridge's reason" 60 status_is \
  "error zigbee_tcp: bridge: cannot open /dev/ttyS5: Permission denied; stock Zigbee restored"
check "...SONOFF's stack runs again" until_true 30 running zgateway
check "...the guard isn't paused" eval '! paused'
check "...no firewall left" eval '! filter 4 | grep -q GWRADIO && ! filter 6 | grep -q GWRADIO'
check "...nothing recorded as stopped" eval '[ ! -e "$GWR_RUN/vendor-stopped" ]'
s=$(wc -l < "$T/state/bridge.starts")
zr_check; zr_check
check "...and it doesn't retry until the mode changes" eval '[ "$(wc -l < "$T/state/bridge.starts")" = "$s" ] && running zgateway'
rm -f "$T/state/bridge.fail"

echo "--- off after giving up"
mode off
zr_check
check "ok off at once (nothing was stopped)" status_is "ok off"

echo "--- someone else holds the UART"
mode zigbee_tcp
mkdir -p "$GWR_PROC/424242/fd"; ln -s /dev/ttyS5 "$GWR_PROC/424242/fd/7"
zr_check
check "the mode gives up and names the process" status_is \
  "error zigbee_tcp: ttyS5 is held by another process (424242); stock Zigbee restored"
check "...no bridge" eval '! bridge_alive'
check "...SONOFF's stack runs again" until_true 30 running zgateway
rm -rf "${GWR_PROC:?}/424242"
mode off; zr_check

echo "--- zgateway keeps coming back"
mode zigbee_tcp
ZR_RESPAWNS=2
zr_check
check "ok at once: the backup taken earlier still counts" status_is "ok zigbee_tcp: EZSP on tcp:6638"
"$T/bin/zgateway" & until_true 30 running zgateway
zr_check
check "a zgateway something else started is ended" eval '! running zgateway'
"$T/bin/zgateway" & until_true 30 running zgateway
zr_check
check "the second time: it gives up" status_is "error zigbee_tcp: SONOFF's Zigbee stack keeps restarting; stock Zigbee restored"
check "...the guard runs again" eval '! paused'
pkill -f "$T/bin/zgateway" 2>/dev/null || true
ZR_RESPAWNS=5
mode off; zr_check
until_true 30 running zgateway

echo "--- off brings SONOFF's stack back"
mode zigbee_tcp
zr_check
check "zigbee_tcp: ok" status_is "ok zigbee_tcp: EZSP on tcp:6638"
check "...one host copy, as zgateway's files didn't change" eval '[ "$(host_copies)" = 1 ]'
b=$ZR_BRIDGE_PID
mode off
zr_check
check "the bridge is stopped" eval '! alive "$b" && [ -z "$ZR_BRIDGE_PID" ]'
check "...the firewall is gone" eval '! filter 4 | grep -q GWRADIO && ! filter 6 | grep -q GWRADIO'
check "...allowed and peer cleared" eval '[ -z "$(prop sys.glassworks.radio.allowed)" ] && [ -z "$(prop sys.glassworks.radio.peer)" ]'
check "...the guard runs again" eval '! paused'
check_until "...ok off once zgateway is back" 30 status_is "ok off"
check "...zgateway runs" running zgateway

echo "--- zgateway's files change: a new copy, three kept"
for i in 1 2 3; do
  echo "device $i" >> "$T/vendor-data/db/devices"
  mode zigbee_tcp; zr_check
  sleep 1 # the copies are named by the second
  mode off; check_until "back to off ($i)" 30 status_is "ok off"
done
check "three copies kept" eval '[ "$(host_copies)" = 3 ]'
check "...the newest is the files as they are" zr_same_tree "$GWR_VENDOR_DATA" "$GWR_DIR/zigbee-backup/$(ls "$GWR_DIR/zigbee-backup" | grep '^host-' | tail -1)"

echo "--- off when SONOFF's stack doesn't come back"
mode zigbee_tcp; zr_check
g=$(cat "$T/pids/guard"); kill -CONT "$g"; kill -KILL "$g"; wait "$g" 2>/dev/null
mode off
zr_check
check "waiting first" status_is "applying off: waiting for SONOFF's Zigbee stack"
check_until "then an error that says what to do" 40 status_is "error off: SONOFF's Zigbee stack did not come back; restart the panel"
sh "$T/bin/guard_process.sh" & echo $! > "$T/pids/guard"
until_true 30 running zgateway

echo "--- an agent restart with a bridge left behind"
mode zigbee_tcp
"$GW_SH" -c '. "$T/glassworks_agent_lib.sh"; . "$T/glassworks_radio.sh"; zr_check'
old=$(cat "$GWR_RUN/bridge.pid")
check "an agent ran zigbee_tcp and died, its bridge still runs" alive "$old"
"$GW_SH" -c '. "$T/glassworks_agent_lib.sh"; . "$T/glassworks_radio.sh"; zr_check'
check "the next agent stops the old bridge instead of giving up" eval '! alive "$old"'
check "...and runs its own" eval 'alive "$(cat "$GWR_RUN/bridge.pid")"'
check "...ok" status_is "ok zigbee_tcp: EZSP on tcp:6638"
mode off
"$GW_SH" -c '. "$T/glassworks_agent_lib.sh"; . "$T/glassworks_radio.sh"; zr_orphan; zr_check; i=0; while [ $i -lt 30 ]; do zr_check; [ "$(getprop sys.glassworks.radio.status)" = "ok off" ] && break; sleep 0.1; i=$((i+1)); done'
check "...and a later agent in off brings SONOFF's stack back from the RAM record" status_is "ok off"
check "...zgateway runs" running zgateway

echo "--- the background loop"
mode zigbee_tcp
zr_start
check "zr_start applies the mode and keeps checking" until_true 40 status_is "ok zigbee_tcp: EZSP on tcp:6638"
mode off
check "...and follows a change within its interval" until_true 40 status_is "ok off"
zr_stop

echo "--- stock 4.x: no zgateway, SONOFF's app runs the Zigbee stack"
mode off; zr_check
g=$(cat "$T/pids/guard"); kill -CONT "$g"; kill -KILL "$g"; wait "$g" 2>/dev/null
for f in "$T"/pids/zgateway.*; do [ -e "$f" ] && kill -TERM "$(cat "$f")" 2>/dev/null; done
until_true 30 eval '! running zgateway'
va_home_ok() { [ ! -e "$T/vendor-home" ]; }
va_after_stop() { echo check >> "$T/state/focus-checks"; }
# shellcheck disable=SC2034  # The sourced radio script uses this to detect stock 4.x.
ZR_HOST_BIN="$T/no-zgateway-on-4x"
mkdir -p "$GWR_TERMUX/files/usr/bin"
for T_service in cube mosquitto ssh-agent sshd; do
  mkdir -p "$ZR_SV_DIR/$T_service/supervise"
  echo up > "$ZR_SV_DIR/$T_service/supervise/stat"
done
cat > "$GWR_TERMUX/files/usr/bin/sv" <<'MOCK'
#!/bin/sh
[ "$1 $2" = "-w 3" ] || exit 1
echo "$3 ${4##*/}" >> "$T/state/sv"
[ ! -e "$4/fail" ] || exit 1
echo "$3" > "$4/supervise/stat"
MOCK
chmod +x "$GWR_TERMUX/files/usr/bin/sv"
services_are() {
  [ "$(cat "$ZR_SV_DIR/cube/supervise/stat")" = "$1" ] &&
    [ "$(cat "$ZR_SV_DIR/mosquitto/supervise/stat")" = "$1" ]
}
sh "$T/bin/com.eWeLinkControlPanel" &
until_true 30 running com.eWeLinkControlPanel
zr_check
check "pause both Termux services even in Off" services_are down
zr_check
check "one pause log per transition" eq "$(grep -c 'cube service: paused' "$T/state/log")" 1
setprop persist.glassworks.vendor_app running
zr_check
check "opt-out resumes services" services_are up
setprop persist.glassworks.vendor_app ""
touch "$ZR_SV_DIR/cube/fail"
zr_check
check "unconfirmed cube blocks UART" eq "$(zr_tty_owners)" cube
rm "$ZR_SV_DIR/cube/fail"
zr_check
check "retry after runsv starts" services_are down
check "4.x off: ok off, SONOFF's app left alone" status_is "ok off"
check "...it still runs" running com.eWeLinkControlPanel
check "...no force-stop" eval '[ ! -e "$T/state/am.log" ]'
mode zigbee_tcp
zr_check
check "4.x zigbee_tcp: SONOFF's app force-stopped" eval 'grep -qx "force-stop com.eWeLinkControlPanel" "$T/state/am.log"'
check "...it's gone" eval '! running com.eWeLinkControlPanel'
check "...the bridge holds the UART" status_is "ok zigbee_tcp: EZSP on tcp:6638"
sh "$T/bin/com.eWeLinkControlPanel" &
until_true 30 running com.eWeLinkControlPanel
zr_check
check "4.x: SONOFF's app started again is stopped again" eval '! running com.eWeLinkControlPanel'
check "each radio stop checks HOME focus" eq "$(grep -cx check "$T/state/focus-checks")" 2
check "...still ok" status_is "ok zigbee_tcp: EZSP on tcp:6638"
touch "$T/vendor-home"
sh "$T/bin/com.eWeLinkControlPanel" &
until_true 30 running com.eWeLinkControlPanel
zr_check; zr_check
check "Undo resumes both services" services_are up
check "never control SSH services" eq "$(grep -c ssh "$T/state/sv")" 0
check "4.x: restoring SONOFF HOME releases the bridge" eval '[ -z "$ZR_BRIDGE_PID" ]'
check "...persisted zigbee_tcp leaves the launcher running" running com.eWeLinkControlPanel
rm "$T/vendor-home"
zr_check
check "...Glassworks HOME reclaims the bridge" status_is "ok zigbee_tcp: EZSP on tcp:6638"
mode off
zr_check
check "4.x off: ok off at once, no wait for a zgateway that doesn't exist" status_is "ok off"
check "...the bridge is stopped" eval '[ -z "$ZR_BRIDGE_PID" ]'
check "...nothing left recorded as stopped" eval '[ ! -e "$GWR_RUN/vendor-stopped" ]'

echo "--- signed modes: only approved images, explicit backup or NO_NETWORK, one fallback"
RBUNDLE=$T/bundle
mkdir -p "$RBUNDLE/radio" "$RBUNDLE/bin"
. "$T/glassworks_modes.sh"
ZR_TTY=$T/mock-uart
touch "$ZR_TTY"
ZR_OEM=$T/oem
mkdir -p "$ZR_OEM" "$ZR_DIR"
T_stock=$ZR_OEM/ncp-uart-hw_nspanelpro86-120_other.gbl
# Native tests exercise the real GBL parser. Use the symbolic image understood by the mock UART.
cat > "$ZR_BIN/radio-tool" <<'MOCK'
#!/bin/sh
[ "$1" = validate-gbl ] || exit 1
case "$(cat)" in ncp|rcp|router) exit 0 ;; *) exit 1 ;; esac
MOCK
chmod +x "$ZR_BIN/radio-tool"
printf rcp > "$RBUNDLE/radio/rcp.gbl"
# shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
ZR_RCP_SHA=$(shasum -a 256 "$RBUNDLE/radio/rcp.gbl" | cut -d' ' -f1)
sha256sum() { shasum -a 256 "$1"; }
T_flash=$T/state/flash
T_app=ncp T_empty=yes T_fail=none
zr_tool() {
  echo "$1" >> "$T_flash"
  case "$1" in
    probe) [ "$T_app" != silent ] && echo "$T_app" ;;
    empty) [ "$T_empty" = yes ] ;;
    enter-*)
      [ "${1#enter-}" = "$T_app" ] || return 1
      [ "$T_fail" != unsupported ] || return 3
      T_image=$T_app; T_app=gecko
      [ "$T_fail" != stuck ] ;;
    menu)
      if [ "$T_fail" = menu ]; then T_fail=none; return 1; fi
      [ "$T_app" = gecko ] ;;
    upload)
      [ "$T_app" = gecko ] || return 1
      T_image=$(cat)
      echo "bytes $T_image" >> "$T_flash"
      [ "$T_fail" != "$T_image" ] ;;
    run) if [ "$T_fail" = stuck ]; then T_fail=none; return 1; fi
      T_app=$T_image; if [ "$T_fail" = silent ] && [ "$T_image" = rcp ]; then T_app=silent; fi ;;
    cancel|join|leave) return 0 ;;
    state) echo "not joined" ;;
    *) return 1 ;;
  esac
}
sleep() { :; }
# shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
ZR_LAST_MODE=thread; mode thread
: > "$T_flash"
check "no OEM firmware blocks switching" eval '! zr_prepare_ncp'
check "missing firmware explains rollback" eq "$WHY" "SONOFF radio firmware missing. Router and Thread need it to switch back"
printf altered > "$T_stock"
check "bad rollback blocks even a good target" eval '! zr_prepare_ncp'
check "no probe or write" test ! -s "$T_flash"
printf ncp > "$T_stock"
check "valid OEM image is frozen" zr_prepare_ncp
printf altered > "$RBUNDLE/radio/rcp.gbl"
check "bad destination blocked" eval '! zr_image rcp'
check "nothing touched" test ! -s "$T_flash"
printf rcp > "$RBUNDLE/radio/rcp.gbl"
check "stage validated RCP" zr_image rcp
touch "$ZR_SV_DIR/cube/fail"
check "cube must still be down before a switch" eval '! zr_switch rcp'
check "no UART operation when runsv fails" test ! -s "$T_flash"
rm "$ZR_SV_DIR/cube/fail"
# The same digest and validator must work with the boot image's flat, root-only directory.
(
  BOOT=$T/boot
  mkdir "$BOOT"
  cp "$ZR_BIN/radio-tool" "$BOOT/"
  cp "$RBUNDLE/radio/rcp.gbl" "$BOOT/"
  RBUNDLE=
  . "$T/glassworks_modes.sh"
  ZR_RCP_SHA=$(shasum -a 256 "$BOOT/rcp.gbl" | cut -d' ' -f1)
  zr_image rcp
) || { echo "FAIL boot overlay cannot validate its RCP"; exit 1; }
T_empty=no
zr_switch rcp; T_result=$?
check "network present or unknown requires confirmation" eq "$T_result" 2
check "loopback backup alone never authorizes" eval '! grep -q enter "$T_flash"'
echo 'thread_router backup' > "$T/app/files/radio/mode-command"
zr_command
check "confirmation for another mode is ignored" eq "$ZR_CMD" ""
echo 'thread backup' > "$T/app/files/radio/mode-command"
zr_command
check "fresh confirmation for pending mode" eq "$ZR_CMD" backup
: > "$T_flash"
T_fail=unsupported
check "unsupported bootloader blocks the switch" eval '! zr_switch rcp'
check "no recovery commands or writes on refusal" eq "$(paste -sd ' ' - < "$T_flash")" "probe enter-ncp"
check "refusal leaves the NCP running" eq "$T_app" ncp
check "refusal clears the stock marker" test ! -e "$ZR_MARK"
check "refusal explains the version gate" eq "$WHY" "could not confirm Gecko 2.x bootloader, no write"
: > "$T_flash"
T_fail=menu
check "missed entry menu fails the switch" eval '! zr_switch rcp'
check "run and verify the original NCP without writing" eq "$(paste -sd ' ' - < "$T_flash")" "probe enter-ncp menu run probe"
check "verified NCP clears the marker" test ! -e "$ZR_MARK"
: > "$T_flash"
check "confirmed NCP to RCP" zr_switch rcp
check "checked Gecko before and after XMODEM and probed after run" eq "$(paste -sd ' ' - < "$T_flash")" "probe enter-ncp menu upload bytes rcp menu run probe"
check "persistent recovery marker" test -e "$ZR_MARK"
# shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
ZR_CMD="" ZR_PENDING=""
: > "$T_flash"
check "RCP to RCP needs no flash" zr_switch rcp
check "only probe" eq "$(cat "$T_flash")" probe
rm "$T_stock" "$ZR_RUN/ncp.gbl"
check "rollback survives OEM removal and loss of RAM" zr_prepare_ncp
printf altered > "$ZR_RUN/ncp.gbl"
check "upload refuses changed RAM" eval '! zr_upload ncp'
check "restore original frozen bytes" zr_prepare_ncp
T_fail=menu
: > "$T_flash"
check "missed menu on return to stock" eval '! zr_switch ncp'
check "resume RCP without writing" eq "$(paste -sd ' ' - < "$T_flash")" "probe enter-rcp menu run probe"
check "nonstock app keeps recovery marker" test -e "$ZR_MARK"
check "report previous app accurately" eq "$WHY" "switch failed, previous radio firmware running"
T_fail=stuck
: > "$T_flash"
check "Gecko still present after run" eval '! zr_switch ncp'
check "verify Gecko before stock fallback" eq "$(paste -sd ' ' - < "$T_flash")" "probe enter-rcp run probe menu upload bytes ncp menu run probe"
check "back to NCP" zr_switch ncp
check "rollback verified" test ! -e "$ZR_MARK"
T_empty=yes T_fail=rcp
: > "$T_flash"
check "failed upload is an error" eval '! zr_switch rcp'
check "recovery writes only stock" eq "$(grep '^bytes' "$T_flash" | paste -sd ' ' -)" "bytes rcp bytes ncp"
check "reports verified rollback" eq "$WHY" "switch failed, SONOFF firmware restored"
check "no stale marker" test ! -e "$ZR_MARK"
T_fail=silent
: > "$T_flash"
check "silent app never reports success" eval '! zr_switch rcp'
check "never uploads blind" eq "$(grep -c '^upload' "$T_flash")" 1
check "keep recovery marker" test -e "$ZR_MARK"
check "manual recovery status" eq "$WHY" "recovery failed, keep power connected and check Gecko"
T_app=gecko
check "interrupted switch in Gecko returns to stock" zr_switch ncp
check "stock verified" eq "$T_app" ncp

echo "--- mode loop: 3.x gate, standalone router commands, Off restores NCP"
T_fail=none
printf invalid > "$RBUNDLE/radio/router.gbl"
# shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
ZR_ROUTER_SHA=$(shasum -a 256 "$RBUNDLE/radio/router.gbl" | cut -d' ' -f1)
mode zigbee_router
touch "$ZR_HOST_BIN"
zr_check
check "old firmware cannot be upgraded by accident" status_is "error zigbee_router: router and Thread require stock without zgateway"
rm "$ZR_HOST_BIN"
setprop ro.product.version NSPanel120P_4.2.0
for T_fail_op in mkdir chmod; do
  (
    mkdir() { [ "$T_fail_op" != mkdir ] && command mkdir "$@"; }
    chmod() { [ "$T_fail_op" != chmod ] && command chmod "$@"; }
    ! zr_check
  ) || exit 1
  check "$T_fail_op failure blocks switching" status_is "error zigbee_router: radio storage unavailable"
done
zr_check
check "hash match cannot bypass GBL validation" status_is "error zigbee_router: missing or incorrect router image"
check "bad GBL leaves UART alone" test ! -e "$ZR_RUN/tty.mode"
printf router > "$RBUNDLE/radio/router.gbl"
# shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
ZR_ROUTER_SHA=$(shasum -a 256 "$RBUNDLE/radio/router.gbl" | cut -d' ' -f1)
zr_check
check "router status follows CLI" status_is "ok zigbee_router: not joined"
for T_action in join leave; do
  echo "zigbee_router $T_action" > "$T/app/files/radio/mode-command"
  zr_check
  check "router $T_action handed over" eq "$(tail -1 "$T_flash")" "$T_action"
  zr_check
  check "command consumed once" eq "$(tail -1 "$T_flash")" state
done
mode off; zr_check
check "Off returns to stock before releasing the UART" eq "$T_app" ncp
check "Off status" status_is "ok off"
check "Off releases UART" test ! -e "$ZR_RUN/tty.mode"

echo "--- a return to stock that failed: only a restart of the panel tries again (Kiln's Undo says so)"
# As the panel's RAM is after a restart, and the supervisor's variables as its own scripts first set them.
T_restart() {
  eval "$(grep '^ZR_ACTIVE="" ZR_FAILED=""' "$T/glassworks_modes.sh")"
  eval "$(grep '^ZR_RESTORE_SINCE="".*ZR_LAST_MODE=-$' "$T/glassworks_radio.sh")"
  # shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
  ZR_SHOWN="" ZR_CLEANUP=""
  rm -rf "$ZR_RUN"; mkdir -p "$ZR_RUN"; rm -f "$T/state/sys.glassworks.radio.status"
}
# The 120 finds SONOFF's image on the panel; Gen 2 (GWR_NCP_SHA) has it with Glassworks' own.
printf ncp > "$RBUNDLE/radio/ncp.gbl"
for T_pin in "" "$(shasum -a 256 "$RBUNDLE/radio/ncp.gbl" | cut -d' ' -f1)"; do
  ZR_NCP_PIN=$T_pin
  mode zigbee_router; zr_check
  check "router firmware on the radio" eq "$T_app" router
  T_app=silent
  mode off; zr_check
  check "the return to stock fails" status_is "error off: unrecognized radio, no write"
  T_app=router; : > "$T_flash"
  mode off; zr_check; zr_check
  check "Undo's second try (off again) asks the radio nothing" test ! -s "$T_flash"
  check "...and the error stays" status_is "error off: unrecognized radio, no write"
  T_restart; zr_check
  check "a restart with the mode off puts stock back" eq "$T_app" ncp
  zr_check
  check "...and says so" status_is "ok off"
  check "...with nothing left to do" test ! -e "$ZR_MARK"
done
# shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
ZR_NCP_PIN=""

echo "--- stock 3.x: SONOFF's own service doesn't come back, with its firmware on the radio (Kiln says restart)"
(
  T_gone="error off: SONOFF's Zigbee stack did not come back; restart the panel"
  zr_find() { :; } # no zgateway and no guard, however long
  # shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
  ZR_RESTORE_WAIT=0
  touch "$ZR_HOST_BIN"; : > "$ZR_RUN/vendor-stopped"; : > "$T_flash"
  mode off; zr_check; zr_check
  check "the error that says restart" status_is "$T_gone"
  check "...comes without the nonstock marker" test ! -e "$ZR_MARK"
  zr_check; zr_check
  check "...and nothing is asked of the radio, then or later" test ! -s "$T_flash"
  # With the marker, Off goes through the rollback first: this error can't hide one that is still to come.
  : > "$ZR_MARK"; T_restart; : > "$ZR_RUN/vendor-stopped"
  zr_check; zr_check
  check "a rollback that is due doesn't end in it" eval '! status_is "$T_gone"'
  check "...and keeps its marker" test -e "$ZR_MARK"
) || exit 1
rm -f "$ZR_MARK" "$ZR_HOST_BIN"; T_restart; : > "$T_flash"

echo "--- Thread router waits for handoff, Leave forgets only router settings"
# shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
ZR_TUN=/dev/null
touch "$ZR_BIN/otbr-agent" "$ZR_BIN/ot-ctl"
chmod +x "$ZR_BIN/otbr-agent" "$ZR_BIN/ot-ctl"
mode thread_router; zr_check
check "no auto-form" status_is "ok thread_router: waiting for a Thread dataset"
check "no agent without dataset" eq "$OTBR_PID" ""
check "Thread runs RCP" eq "$T_app" rcp
mkdir -p "$ZR_DIR/thread" "$ZR_DIR/thread_router"
echo leave > "$T/app/files/radio/thread-leave"
zr_check
check "router settings removed" test ! -e "$ZR_DIR/thread_router"
check "BR settings untouched" test -d "$ZR_DIR/thread"
check "no stale network" eq "$(prop sys.glassworks.radio.thread_stored)" no
mode off; zr_check
check "Off after Thread" eq "$T_app" ncp
echo "--- ot-ctl takes the dataset only on stdin and withdraws services before exit"
cat > "$ZR_BIN/ot-ctl" <<'MOCK'
#!/bin/sh
if [ "$#" = 0 ]; then
  read -r line
  [ "$line" = "dataset set active placeholder" ] || exit 1
  printf '> %s\r\n' "$(cat "$T/state/reply")"
elif [ "$1" = state ]; then
  cat "$T/state/role"
else
  echo "$*" >> "$T/state/ot-commands"
  if [ "$*" = "$(cat "$T/state/reject" 2>/dev/null)" ]; then echo 'Error 7: InvalidArgs'; else echo Done; fi
fi
MOCK
echo placeholder > "$ZR_DIR/thread-dataset"
echo 'Error 7: InvalidArgs' > "$T/state/reply"
check "dataset rejection is not success" eval '! zr_ot_dataset'
echo Done > "$T/state/reply"
check "interactive Done confirms dataset" zr_ot_dataset
# sleep is mocked for firmware transfers. Use a real child to check termination.
command sleep 60 & OTBR_PID=$!
echo 'ifconfig down' > "$T/state/reject"
check "CLI error with exit code zero blocks termination" eval '! zr_ot_stop'
check "OTBR stays alive until withdrawal is confirmed" alive "$OTBR_PID"
rm "$T/state/reject"
: > "$T/state/ot-commands"
check "retry shutdown on the next pass" zr_check
check "withdraw before shutdown" eq "$(paste -sd ',' - < "$T/state/ot-commands")" "srp server disable,br disable,thread stop,ifconfig down"
check "confirmed shutdown clears PID" eq "$OTBR_PID" ""

echo "--- Thread border router waits for adoption and retries IPv6 forwarding"
printf '#!/bin/sh\nexec sleep 60\n' > "$ZR_BIN/otbr-agent"
mkdir -p "$ZR_V6/wlan0" "$ZR_V6/all"
echo 1 > "$ZR_V6/wlan0/accept_ra"
echo 0 > "$ZR_V6/all/forwarding"
ip() {
  case "$*" in
    "-6 route show table all dev wpan0")
      case "$T_routes" in
        missing) return 0 ;;
        failed) return 1 ;;
      esac
      echo "local fe80::1 dev wpan0 table local proto kernel metric 0"
      echo "fe80::/64 dev wpan0 proto kernel metric 256"
      case "$T_routes" in
        local) return 0 ;;
        unrecognized) echo "2001:db8::/64 dev wpan0 proto kernel metric 256" ;;
        *) echo "2001:db8::/64 dev wpan0 table 42 proto kernel metric 256" ;;
      esac ;;
    "-6 route show table all dev wlan0") echo "default dev wlan0 table 43 proto ra" ;;
    "-6 rule add "*) [ "$T_routes" = ready ] && echo "$*" >> "$T/state/rules" ;;
    "-6 rule show"|"-6 rule del "*) return 0 ;;
    *) return 1 ;;
  esac
}
mode thread; zr_check
T_waiting="ok thread: REST :8081, waiting for Home Assistant to add this border router"
for T_routes in missing local; do
  for T_role in disabled detached; do
    echo "$T_role" > "$T/state/role"
    zr_check
    check "$T_role waits for adoption ($T_routes)" status_is "$T_waiting"
  done
done
echo disabled > "$T/state/role"
for T_routes in failed unrecognized rejected; do
  zr_check
  check "route query or rule failure ($T_routes) remains visible" status_is "error thread: REST :8081 (disabled), IPv6 forwarding not ready"
done
T_routes=missing
for T_role in child router leader disabled; do
  echo "$T_role" > "$T/state/role"
  zr_check
  check "after attachment $T_role needs forwarding" status_is "error thread: REST :8081 ($T_role), IPv6 forwarding not ready"
done
mode off; zr_check
mode thread; zr_check
T_routes=local
zr_check
check "leaving Thread resets adoption" status_is "$T_waiting"
T_routes=ready
echo leader > "$T/state/role"
zr_check
check "forwarding recovers after adoption" status_is "ok thread: REST :8081 (leader)"
check "mesh table selected alongside link-local" grep -qx -- '-6 rule add pref 14500 iif wlan0 lookup 42' "$T/state/rules"
check "backbone rule installed" grep -qx -- '-6 rule add pref 14501 iif wpan0 lookup 43' "$T/state/rules"
T_routes=local
echo detached > "$T/state/role"
zr_check
check "lost mesh after adoption" status_is "error thread: REST :8081 (detached), IPv6 forwarding not ready"
mode off; zr_check
mode thread; zr_check
T_routes=ready
zr_check
check "mesh route before attached role" status_is "ok thread: REST :8081 (detached)"
check "clean up forwarding during an OTBR retry" zr_net_off
T_routes=missing
zr_check
check "route alone established adoption across a retry" status_is "error thread: REST :8081 (detached), IPv6 forwarding not ready"
mode off; zr_check

echo "--- failed rule cleanup blocks Off and retries even without another mode change"
ip() {
  case "$*" in
    "-6 rule del pref 14500 iif wlan0 lookup 42") [ "$T_rule" = remove ] ;;
    "-6 rule show")
      case "$T_rule" in
        present) echo '14500: from all iif wlan0 lookup 42' ;;
        unknown) return 1 ;;
      esac ;;
    *) return 1 ;;
  esac
}
echo 42 > "$ZR_RUN/rule.14500"
T_rule=present
# shellcheck disable=SC2034  # Read by the sourced radio supervisor or shared agent library.
ZR_LAST_MODE=thread
check "failed deletion propagates" eval '! zr_check'
check "failed deletion keeps record" test -s "$ZR_RUN/rule.14500"
check "cleanup failure visible" status_is "error off: IPv6 rule cleanup failed, retrying"
T_rule=unknown
check "failed listing is not absence" eval '! zr_check'
check "record survives failed listing" test -s "$ZR_RUN/rule.14500"
T_rule=remove
zr_check
check "retry deletes record" test ! -e "$ZR_RUN/rule.14500"
check "Off completes after cleanup" status_is "ok off"
echo 42 > "$ZR_RUN/rule.14500"
T_rule=absent
check "already gone counts as success" zr_rule_off 14500 wlan0
check "confirmed absent clears record" test ! -e "$ZR_RUN/rule.14500"

echo "--- OTBR crash retries are bounded and do not block the loop"
printf '#!/bin/sh\nexit 1\n' > "$ZR_BIN/otbr-agent"
GWA_UPTIME=100
mode thread_router; zr_check
for T_delay in 5 15 60; do
  check "started before crash" test -n "$OTBR_PID"
  wait "$OTBR_PID" 2>/dev/null || true
  zr_check
  GWA_UPTIME=$((GWA_UPTIME + T_delay - 1))
  zr_check
  check "no restart before ${T_delay}s" eq "$OTBR_PID" ""
  GWA_UPTIME=$((GWA_UPTIME + 1))
  zr_check
  check "restart at ${T_delay}s" test -n "$OTBR_PID"
done
wait "$OTBR_PID" 2>/dev/null || true
zr_check; zr_check
check "hold after third retry" status_is "error thread_router: otbr-agent exited after 3 retries"
check "no fourth restart" eq "$OTBR_PID" ""
mode off; zr_check
check "mode change resets budget" eq "$OT_RETRIES" 0
echo "NSPanel Pro 120 radio tests passed ($n checks)"
