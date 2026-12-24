#!/usr/bin/env bash
# Off-device tests of glassworks_radio.sh (the NSPanel Pro 120's radio-mode and radio-firewall) with the shared
# agent library. Mocks: properties, a fake iptables that keeps its tables in files, SONOFF's guard_process.sh
# (restarts zgateway while it runs) and zgateway, the serial bridge, and a fake /proc for who holds the UART and
# who is connected. Real processes are paused, ended and resumed. Nothing here talks to a panel or a radio.
#
#   frames/sonoff-nspanel-pro-120/tools/root/test/radio.sh
set -euo pipefail
# GW_TEST_SCRIPTS=<dir>: take the scripts under test from Kiln's assembled boot overlay (overlay.d/sbin, written by
# kiln/apps/kiln/test/frame-updates-contract.test.ts with GW_BOOT_OVERLAY_OUT) instead of the source tree, as CI's root
# job does: a script the boot image lacks then fails here, as it would on a fresh install.
here=$(cd "$(dirname "$0")/.." && pwd)
repo=$(cd "$here/../../../.." && pwd)
scripts=${GW_TEST_SCRIPTS:-$here} shared=${GW_TEST_SCRIPTS:-$repo/frame-agent}
T=$(mktemp -d)
export T GW_SH=${SH:-$(command -v mksh || command -v dash || command -v sh)}
cleanup() {
  for f in "$T"/pids/*; do [ -e "$f" ] || continue; p=$(cat "$f"); kill -CONT "$p" 2>/dev/null || true; kill -KILL "$p" 2>/dev/null || true; done
  pkill -KILL -f "$T/" 2>/dev/null || true
  rm -rf "$T"
}
trap cleanup EXIT
mkdir -p "$T"/{bin,state,ipt,pids,proc/net,run,data,app/files/radio,vendor-data/db}
cp "$shared/glassworks_agent_lib.sh" "$scripts/glassworks_radio.sh" "$T/"

cp "$scripts/glassworks_modes.sh" "$T/"
# Android's property and log commands.
cat > "$T/bin/getprop" <<'MOCK'
#!/bin/sh
[ -f "$T/state/$1" ] && cat "$T/state/$1"; exit 0
MOCK
cat > "$T/bin/setprop" <<'MOCK'
#!/bin/sh
printf '%s' "$2" > "$T/state/$1"; echo "$1=$2" >> "$T/state/setprop.log"
MOCK
cat > "$T/bin/log" <<'MOCK'
#!/bin/sh
shift 2; echo "$*" >> "$T/state/log"
MOCK
# stat -c as toybox prints it, for take_app_file's checks without glassworks_verify. The tester's own files count
# as the app's (uid 10050).
cat > "$T/bin/stat" <<'MOCK'
#!/usr/bin/env python3
import os, sys
fmt, path = sys.argv[2], sys.argv[3]
try: st = os.lstat(path)
except OSError: sys.exit(1)
uid = 10050 if st.st_uid == os.getuid() else st.st_uid
print({'%a': format(st.st_mode & 0o777,'o'), '%u': uid, '%s': st.st_size, '%h': st.st_nlink, '%Y': int(st.st_mtime)}[fmt])
MOCK
# iptables, ip6tables and their -save/-restore, on files in $T/ipt (filter table only). Calls are logged.
cat > "$T/ipt.py" <<'PY'
import os, sys
T = os.environ['T']
name = sys.argv[1]; fam = '6' if name.startswith('ip6') else '4'
args = [a for a in sys.argv[2:]]
while '-w' in args: i = args.index('-w'); del args[i:i + 2]
while '-t' in args: i = args.index('-t'); del args[i:i + 2]
if '--noflush' in args: args.remove('--noflush')
open(T + '/ipt/calls', 'a').write(name + ' ' + ' '.join(args) + '\n')
path = '%s/ipt/%s-filter' % (T, fam)
def load():
    chains, rules = [], []
    if os.path.exists(path):
        for l in open(path).read().splitlines():
            if l.startswith(':'): chains.append(l[1:])
            elif l: rules.append(l)
    return chains, rules
def store(chains, rules):
    open(path, 'w').write(''.join(':%s\n' % c for c in chains) + ''.join(r + '\n' for r in rules))
chains, rules = load()
if name.endswith('-save'):
    print('*filter'); print(':INPUT ACCEPT [0:0]')
    for c in chains: print(':%s - [0:0]' % c)
    for r in rules: print(r)
    print('COMMIT'); sys.exit(0)
if name.endswith('-restore'):
    if os.path.exists(T + '/ipt-refuse'): sys.exit(1)
    for l in sys.stdin.read().splitlines():
        if l.startswith(':'):
            c = l[1:].split()[0]
            if c not in chains: chains.append(c)
            rules = [r for r in rules if r.split()[1] != c]
        elif l.startswith('-A '): rules.append(l)
        elif l == 'COMMIT': store(chains, rules)
    sys.exit(0)
op, c, rest = args[0], args[1], ' '.join(args[2:])
if op == '-I':
    parts = args[2:]
    if parts and parts[0].isdigit(): parts = parts[1:]
    if c != 'INPUT' and c not in chains: sys.exit(1)
    idx = [k for k, r in enumerate(rules) if r.split()[1] == c]
    rules.insert(idx[0] if idx else len(rules), '-A %s %s' % (c, ' '.join(parts)))
elif op == '-D':
    r = '-A %s %s' % (c, rest)
    if r not in rules: sys.exit(1)
    rules.remove(r)
elif op == '-F':
    if c not in chains: sys.exit(1)
    rules = [r for r in rules if r.split()[1] != c]
elif op == '-X':
    if c not in chains or any(r.split()[1] == c or r.endswith('-j ' + c) for r in rules): sys.exit(1)
    chains.remove(c)
store(chains, rules)
PY
for b in iptables ip6tables iptables-save ip6tables-save iptables-restore ip6tables-restore; do
  printf '#!/bin/sh\nexec python3 "$T/ipt.py" %s "$@"\n' "$b" > "$T/bin/$b"
done

# SONOFF's stack: guard_process.sh starts zgateway whenever it isn't running. zgateway holds the UART (a fake
# /proc fd link) until it ends.
cat > "$T/bin/zgateway" <<'MOCK'
#!/bin/sh
trap 'rm -rf "$GWR_PROC/$$" "$T/pids/zgateway.$$"; exit 0' TERM
mkdir -p "$GWR_PROC/$$/fd"; ln -s "$GWR_TTY" "$GWR_PROC/$$/fd/3"
echo $$ > "$T/pids/zgateway.$$"; echo $$ >> "$T/state/zgateway.starts"
while :; do sleep 0.1; done
MOCK
cat > "$T/bin/guard_process.sh" <<'MOCK'
#!/bin/sh
z=""
while :; do
  if [ -z "$z" ] || ! kill -0 "$z" 2>/dev/null || [ ! -e "$T/pids/zgateway.$z" ]; then
    wait 2>/dev/null; "$T/bin/zgateway" & z=$!
  fi
  sleep 0.1
done
MOCK
# The bridge: records its arguments, holds the UART until it ends; exits at once with a reason while
# $T/state/bridge.fail exists.
cat > "$T/bin/glassworks_serial_bridge" <<'MOCK'
#!/bin/sh
trap 'rm -rf "$GWR_PROC/$$" "$T/pids/bridge.$$"; exit 0' TERM
echo "$*" > "$T/state/bridge.args"; echo $$ >> "$T/state/bridge.starts"
if [ -e "$T/state/bridge.fail" ]; then echo "glassworks_serial_bridge: $(cat "$T/state/bridge.fail")" >&2; exit 1; fi
echo "glassworks_serial_bridge: listening on :: port 6638" >&2
mkdir -p "$GWR_PROC/$$/fd"; ln -s "$GWR_TTY" "$GWR_PROC/$$/fd/3"
echo $$ > "$T/pids/bridge.$$"
while :; do sleep 0.1; done
MOCK
# Stock 4.x: SONOFF's app runs the Zigbee stack and holds the UART; `am force-stop` ends it.
cat > "$T/bin/com.eWeLinkControlPanel" <<'MOCK'
#!/bin/sh
trap 'rm -rf "$GWR_PROC/$$" "$T/pids/app.$$"; exit 0' TERM
mkdir -p "$GWR_PROC/$$/fd"; ln -s "$GWR_TTY" "$GWR_PROC/$$/fd/3"
echo $$ > "$T/pids/app.$$"; echo $$ >> "$T/state/app.starts"
while :; do sleep 0.1; done
MOCK
cat > "$T/bin/am" <<'MOCK'
#!/bin/sh
echo "$*" >> "$T/state/am.log"
[ "$1" = force-stop ] || exit 1
for f in "$T"/pids/app.*; do [ -e "$f" ] && kill -TERM "$(cat "$f")" 2>/dev/null; done
exit 0
MOCK
chmod +x "$T"/bin/*
printf 'one device\n' > "$T/vendor-data/db/devices"
printf 'coordinator\n' > "$T/vendor-data/state"

export PATH="$T/bin:$PATH"
export GWR_TERMUX="$T/termux" GWA_MAGISK_BB="$T/bin/busybox"
cat > "$GWA_MAGISK_BB" <<'MOCK'
#!/bin/sh
[ "$1 $2 $3 $4 $5" = "timeout 6 $GWA_MAGISK_BB setuidgid 10050:10050" ] || exit 1
shift 5
exec "$@"
MOCK
chmod +x "$GWA_MAGISK_BB"
export GWR_PROC="$T/proc" GWR_TTY=/dev/ttyS5 GWR_RUN="$T/run/radio" GWR_DIR="$T/data/radio"
export GWR_BRIDGE="$T/bin/glassworks_serial_bridge" GWR_VENDOR_DATA="$T/vendor-data" GWR_RESTORE_WAIT=2
# 3.x (zgateway) unless a case says otherwise: the 4.x cases point this at a path that doesn't exist
export GWR_HOST_BIN="$T/bin/zgateway"
export GWA_DIR="$T/data/agent" GWA_APP_DATA="$T/app" GWA_VERIFY="$T/no-verify" GWA_PROC_NET="$T/proc/net"
python3 "$here/../radio/test-tool.py"
"$GW_SH" "$here/test/radio-cases.sh"
