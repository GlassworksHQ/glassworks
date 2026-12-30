#!/usr/bin/env bash
# Runs the Timers in every room blueprint (panes/assist/blueprints/timers-in-every-room.yaml, #5424) in a scratch Home
# Assistant with five stand-in panels (fake_panels/): Home Assistant's own timer lists, triggers and actions, and
# stand-ins that keep the badges, notes and done screens the real panels would. Prints one line per check.
#
# Read-only: it writes only a temporary folder, deleted at the end, and talks to no device or network.
# Ten parts, each in a Home Assistant of its own, at the same time: about 80 s, as two of them wait for a real minute.
# Needs a Python with Home Assistant core, as ha-check.sh does:
#   tools/blueprints/timers-run.sh /tmp/ha/bin/python
set -euo pipefail
PY=${1:-${HA_PYTHON:-}}
[ -n "$PY" ] || { echo "usage: $0 <python with homeassistant installed>" >&2; exit 2; }
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

# part <name> <port>: one part of fake_panels in a config folder of its own.
part() {
  local cfg=$TMP/$1 bad
  mkdir -p "$cfg/blueprints/automation/GlassworksHQ" "$cfg/custom_components"
  cp "$ROOT/panes/assist/blueprints/timers-in-every-room.yaml" "$cfg/blueprints/automation/GlassworksHQ/"
  cp -r "$ROOT/tools/blueprints/fake_panels" "$cfg/custom_components/"
  echo '[]' > "$cfg/automations.yaml"
  cat > "$cfg/configuration.yaml" <<YAML
homeassistant:
  name: Timers run
  time_zone: UTC
automation: !include automations.yaml
persistent_notification:
fake_panels: {part: $1}
# This computer only.
http: {server_host: 127.0.0.1, server_port: $2}
logger:
  default: warning
YAML
  (cd "$cfg" && timeout 110 "$PY" -I -m homeassistant -c "$cfg" > "$cfg/out.log" 2>&1) || true
  [ -f "$cfg/result.txt" ] || { tail -40 "$cfg/out.log"; return 1; }
  cat "$cfg/result.txt"
  # A template that fails, or an action that doesn't exist. What a scene breaks on purpose isn't one: a panel that is
  # gone, in the part "wrong" a notify action with a typo, and in "odd" two automations that both take a stopped timer off
  # its list: the second one finds it gone.
  bad=$(grep -E 'ERROR|WARNING' "$cfg/out.log" |
    grep -v -E 'custom integration fake_panels|aiohttp_fast_zlib|is not connected|Timeout waiting for a response' || true)
  [ "$1" != wrong ] || bad=$(echo "$bad" | grep -v -E 'esphome.typo_a1b2c3_notify|ServiceNotFound exception in shielded future' || true)
  [ "$1" != odd ] || bad=$(echo "$bad" | grep -v -E 'automation\.(one|two)\].*Unable to find timer with id' || true)
  [ -z "$bad" ] || { echo "$bad" | head -20; return 1; }
  grep -q '^ALL DONE' "$cfg/result.txt"
}

parts=(running away loud silent dead odd wrong edited edited_late minute)
pids=()
# A free port for each, all held until the last is known, so no two are the same.
ports=($("$PY" -I -c 'import socket
s = [socket.create_server(("127.0.0.1", 0)) for _ in range(10)]
print(*(x.getsockname()[1] for x in s))'))
for i in "${!parts[@]}"; do part "${parts[$i]}" "${ports[$i]}" > "$TMP/${parts[$i]}.txt" 2>&1 & pids+=($!); done
failed=0
for i in "${!parts[@]}"; do wait "${pids[$i]}" || failed=1; cat "$TMP/${parts[$i]}.txt"; done
[ "$failed" = 0 ] || exit 1
echo "ok: Timers in every room in Home Assistant $("$PY" -I -c 'import homeassistant.const as c; print(c.__version__)')"
