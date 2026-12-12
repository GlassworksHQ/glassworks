#!/usr/bin/env bash
# Exercise the real loader and time-zone library with mock Android commands.
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
repo=$(cd "$here/../../../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export GW_SH=${SH:-$(command -v mksh || command -v dash || command -v sh)}
export GW_ROOT="$tmp/root" GW_RUN="$tmp/run" GW_PUB="$tmp/pub" GW_KMSG="$tmp/kmsg"
export GWA_ONCE=1 STATE="$tmp/state"
mkdir "$STATE"
cp "$repo"/frame-agent/glassworks_{loader,agent_lib}.sh "$here"/glassworks_{frame,agent}.sh "$tmp/"
cat > "$tmp/getprop" <<'MOCK'
#!/bin/sh
if [ -f "$STATE/$1" ]; then cat "$STATE/$1"; fi
MOCK
cat > "$tmp/setprop" <<'MOCK'
#!/bin/sh
printf '%s' "$2" > "$STATE/$1"
MOCK
cat > "$tmp/settings" <<'MOCK'
#!/bin/sh
echo 0
MOCK
cat > "$tmp/service" <<'MOCK'
#!/bin/sh
[ "$1 $2 $3 $4" = "call alarm 3 s16" ] || exit 1
echo "$5" >> "$STATE/requests"
setprop persist.sys.timezone "$5"
MOCK
printf '#!/bin/sh\nexit 0\n' > "$tmp/log"
chmod +x "$tmp"/{log,getprop,setprop,service,settings}
export PATH="$tmp:$PATH"
loader() { "$GW_SH" "$tmp/glassworks_loader.sh" "$@"; }
agent() { loader run agent; }
if agent; then echo 'ran without the frame stamp'; exit 1; fi
for slot in update firstboot; do
  if loader run "$slot"; then echo "unexpected slot $slot"; exit 1; fi
done
setprop ro.glassworks.frame.id sonoff-nspanel-pro-120
agent
test "$(getprop sys.glassworks.agent.version)" = 1
test "$(getprop sys.glassworks.agent.source)" = boot
test "$(getprop sys.glassworks.timezone.status)" = 'none: no time zone chosen'
test ! -e "$STATE/requests"
setprop persist.glassworks.timezone 'bad zone'
agent
[[ "$(getprop sys.glassworks.timezone.status)" == error:* ]]
test ! -e "$STATE/requests"
setprop persist.glassworks.timezone Etc/UTC
agent
agent
test "$(getprop sys.glassworks.timezone.status)" = 'ok Etc/UTC'
setprop persist.glassworks.timezone '(off)'
agent
test "$(getprop sys.glassworks.timezone.status)" = 'none: off'
test "$(cat "$STATE/requests")" = Etc/UTC
echo 'NSPanel Pro 120 agent tests passed'
