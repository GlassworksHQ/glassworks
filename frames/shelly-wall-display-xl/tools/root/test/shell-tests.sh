#!/usr/bin/env bash
# The cases behind run.sh. Each case gets a fresh temp root with mocked commands on PATH; properties are files in
# $T/props (getprop/setprop), PackageManager's state is in $T/pm.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
# GW_TEST_SCRIPTS=<dir>: take the scripts under test from Kiln's assembled boot overlay (overlay.d/sbin, written by
# kiln/apps/kiln/test/frame-updates-contract.test.ts with GW_BOOT_OVERLAY_OUT) instead of the source tree, as CI's root
# job does: a script the boot image lacks then fails here, as it would on a fresh install.
ROOT_DIR="$(cd "$HERE/.." && pwd)"
FRAME_AGENT_DIR="$(cd "$ROOT_DIR/../../../.." && pwd)/frame-agent"
if [ -n "${GW_TEST_SCRIPTS:-}" ]; then ROOT_DIR=$GW_TEST_SCRIPTS FRAME_AGENT_DIR=$GW_TEST_SCRIPTS; fi
SH=${SH:-sh}
PASS=0; FAIL=0

ok() { PASS=$((PASS + 1)); echo "ok   $*"; }
no() { FAIL=$((FAIL + 1)); echo "FAIL $*"; }
eq() { if [ "$2" = "$3" ]; then ok "$1"; else no "$1: expected '$3', got '$2'"; fi; }
has() { case "$2" in *"$3"*) ok "$1" ;; *) no "$1: '$2' lacks '$3'" ;; esac; }

prop() { cat "$T/props/$1" 2>/dev/null || true; }
setp() { printf '%s' "$2" > "$T/props/$1"; }

mock() { # name body: a mock command on PATH
  printf '#!/bin/sh\n%s\n' "$2" > "$T/bin/$1"; chmod +x "$T/bin/$1"
}

fresh() {
  T=$(mktemp -d); export T
  mkdir -p "$T/bin" "$T/props" "$T/pm" "$T/mods" "$T/bundle" "$T/pub" "$T/agent"
  mock getprop 'cat "$T/props/$1" 2>/dev/null; exit 0'
  mock setprop 'printf "%s" "$2" > "$T/props/$1"'
  mock log ':'
  mock chown ':'
  mock chcon ':'
  mock restorecon ':'
  mock mount ':'
  mock umount ':'
  mock am ':'
  mock timeout 'shift; exec "$@"'
  mock pidof 'case "$1" in system_server) echo 100 ;; *) exit 1 ;; esac'
  mock ip ':'
  mock iptables ':'
  mock ip6tables ':'
  mock iptables-save 'printf "*nat\n:PREROUTING ACCEPT [0:0]\nCOMMIT\n"'
  mock ip6tables-save 'printf "*nat\n:PREROUTING ACCEPT [0:0]\nCOMMIT\n"'
  mock iptables-restore 'cat >/dev/null'
  mock ip6tables-restore 'cat >/dev/null'
  # settings: "get secure bluetooth_address" from a file; "get global auto_time_zone" 0; puts are kept. The agent asks for the
  # address last in its first loop, so there $AWAIT, a file its background log reader writes, holds the loop (at most 20 s).
  mock settings 'case "$1 $2 $3" in
    "get secure bluetooth_address")
      n=0; while [ -n "$AWAIT" ] && [ ! -s "$AWAIT" ] && [ $n -lt 200 ]; do sleep 0.1; n=$((n + 1)); done
      cat "$T/bt" 2>/dev/null ;;
    "get global auto_time_zone") echo 0 ;;
    "get global adb_allowed_connection_time") cat "$T/adb-timeout" 2>/dev/null || echo 604800000 ;;
    "put global adb_allowed_connection_time") printf "%s" "$4" > "$T/adb-timeout" ;;
    put*) : ;;
  esac'
  # AlarmManager.setTimeZone & IAdbManager.allowDebugging
  mock service 'case "$2" in
    alarm) z=$5; [ "$z" = Bad/Zone ] || printf "%s" "$z" > "$T/props/persist.sys.timezone" ;;
    adb) printf "%s %s %s\n" "$3" "$5" "$7" >> "$T/adb-calls" ;;
  esac'
  mock logcat 'cat "$T/logcat" 2>/dev/null; sleep 1'
  mock dumpsys 'exit 0'
  mock pkill ':'
  mock resetprop 'printf "%s" "$2" > "$T/props/$1"'
  mock cmd 'cat "$T/overlay-list" 2>/dev/null; exit 0'
  # stat -c %u|%s|%h|%Y|%Y:%s:%i|%u:%g|%a <path> (BSD stat has no -c). The test's own files are uid 10999.
  mock stat 'f=$2; p=$3; python3 -c "import os,sys
s=os.lstat(sys.argv[2]); u=10999 if s.st_uid==os.getuid() else s.st_uid
m={\"%u\":u,\"%s\":s.st_size,\"%h\":s.st_nlink,\"%Y\":int(s.st_mtime),\"%Y:%s:%i\":f\"{int(s.st_mtime)}:{s.st_size}:{s.st_ino}\",\"%u:%g\":f\"{u}:{s.st_gid}\",\"%a\":oct(s.st_mode&0o777)[2:]}
print(m[sys.argv[1]])" "$f" "$p"'
  # pm: list packages [-U] [--show-versioncode] [pkg]; install -r -S <size> (stdin); uninstall <pkg>
  mock pm 'case "$1" in
    list) want=""; for a in "$@"; do case "$a" in list|packages|-U|--show-versioncode) ;; *) want=$a ;; esac; done
          for f in "$T/pm"/*; do [ -f "$f" ] || continue; n=${f##*/}
            case "$n" in *"$want"*) echo "package:$n versionCode:$(cat "$f") uid:$(cat "$T/pm-uid.$n" 2>/dev/null || echo 10999)" ;; esac; done ;;
    install) cat > "$T/installed.apk"; if [ -f "$T/pm-fail" ]; then echo "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]"; exit 1; fi
             v=$(cat "$T/pm/dev.glassworks.shelly_xl"); echo $((v + ${PM_BUMP:-1})) > "$T/pm/dev.glassworks.shelly_xl"
             [ -f "$T/pm-sneak" ] && echo 1 > "$T/pm/com.example.sneak"; echo Success ;;
    uninstall) rm -f "$T/pm/$2"; echo Success ;;
  esac'
  export PATH="$T/bin:$PATH"
}

agent() { # runs the agent for one loop
  GWA_DIR="$T/agent" GWA_PUB="$T/pub" GWA_MODULES="$T/mods" GWA_MAGISK_BB="$T/busybox" GWA_OV_LIVE="$T/live" \
  GWA_APP_DATA="$T/data" GWA_PROC_NET="$T/net" GWA_ADB_KEYS="$T/adb/adb_keys" GWA_ADB_SETTLE=0 GWA_ADB_RETRY=1 \
  GWA_ONCE="${GWA_ONCE:-1}" GWA_SLEEP=0 GWA_PORTAL_SLEEP=1 GWA_TZ_SLEEP=1 \
  GW_AGENT_LIB="$FRAME_AGENT_DIR/glassworks_agent_lib.sh" \
  GW_BOOT="${GW_BOOT:-$T/boot}" GW_BUNDLE="${BUNDLE-}" GW_SOURCE="${SOURCE:-boot}" "$SH" "$ROOT_DIR/glassworks_agent.sh" >/dev/null 2>&1
}

echo "# shell: $SH"

# --- the agent ---------------------------------------------------------------------------------------------------
fresh
agent
eq "agent: reports its contract version" "$(prop sys.glassworks.agent.version)" 1
eq "agent: reports where it came from" "$(prop sys.glassworks.agent.source)" boot
eq "time zone: nothing chosen" "$(prop sys.glassworks.timezone.status)" "none: no time zone chosen"
eq "portal: off without a hotspot" "$(prop sys.glassworks.portal.status)" off
eq "overlays: no bundle, no module" "$(ls "$T/mods")" ""
eq "hotspot name: Android's without the bundle's overlay" "$(prop sys.glassworks.hotspot_name.status)" android
eq "bluetooth: nothing published before Android knows the address" "$(ls "$T/pub/bluetooth-address" 2>/dev/null || true)" ""
rm -rf "$T"

fresh
setp persist.sys.timezone UTC; setp persist.glassworks.timezone Europe/Madrid
agent
eq "time zone: applied" "$(prop persist.sys.timezone)" Europe/Madrid
eq "time zone: status ok" "$(prop sys.glassworks.timezone.status)" "ok Europe/Madrid"
setp persist.glassworks.timezone 'x;rm -rf /'
agent
has "time zone: a non-id is refused" "$(prop sys.glassworks.timezone.status)" "error: "
eq "time zone: the refused one isn't applied" "$(prop persist.sys.timezone)" Europe/Madrid
setp persist.glassworks.timezone Bad/Zone
agent
eq "time zone: Android's refusal is reported" "$(prop sys.glassworks.timezone.status)" "error Bad/Zone: Android did not accept it (now Europe/Madrid)"
setp persist.glassworks.timezone '(off)'
agent
eq "time zone: off" "$(prop sys.glassworks.timezone.status)" "none: off"
rm -rf "$T"

fresh
echo "02:00:00:00:00:00" > "$T/bt"
agent
eq "bluetooth: a placeholder is never published" "$(ls "$T/pub/bluetooth-address" 2>/dev/null || true)" ""
echo "00:00:5e:00:53:01" > "$T/bt"
agent
eq "bluetooth: the real address, upper case, root 0644" "$(cat "$T/pub/bluetooth-address")" "00:00:5E:00:53:01"
eq "bluetooth: app-readable" "$(python3 -c "import os,sys;print(oct(os.stat(sys.argv[1]).st_mode & 0o777))" "$T/pub/bluetooth-address")" 0o644
rm -rf "$T"

# overlays from the bundle
fresh
printf 'HN' > "$T/bundle/hotspot-name.apk"; printf 'BS' > "$T/bundle/boot-strings.apk"
M="$T/mods/glassworks_xl_overlays"
BUNDLE="$T/bundle" SOURCE="bundle 0.1.0" agent
eq "overlays: the hotspot overlay in the module" "$(cat "$M/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk")" HN
eq "overlays: the boot-strings overlay in the module" "$(cat "$M/system/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk")" BS
has "overlays: module.prop names the module" "$(cat "$M/module.prop")" "id=glassworks_xl_overlays"
eq "overlays: nothing staged left behind" "$(ls "$T/agent")" ""
has "hotspot name: Magisk without its setup loads no module" "$(prop sys.glassworks.hotspot_name.status)" "android: Magisk loads no modules here (no "
: > "$T/busybox"
BUNDLE="$T/bundle" agent
eq "hotspot name: from the next restart" "$(prop sys.glassworks.hotspot_name.status)" "glassworks after a restart"
mkdir -p "$T/live/GlassworksHotspotName"; : > "$T/live/GlassworksHotspotName/GlassworksHotspotName.apk"
echo "com.android.wifi.resources" > "$T/overlay-list"; echo "[x] dev.glassworks.shelly_xl.overlay.hotspotname" >> "$T/overlay-list"
BUNDLE="$T/bundle" agent
eq "hotspot name: live after the restart" "$(prop sys.glassworks.hotspot_name.status)" glassworks
setp persist.glassworks.hotspot_name android
BUNDLE="$T/bundle" agent
eq "hotspot name undo: the hotspot overlay leaves the module" "$(ls "$M/system/product/overlay")" GlassworksBootStrings
eq "hotspot name undo: Android's from the next restart" "$(prop sys.glassworks.hotspot_name.status)" "android after a restart"
: > "$M/disable"
setp persist.glassworks.hotspot_name ""
BUNDLE="$T/bundle" agent
eq "overlays: the operator's disable in Magisk stays" "$(ls "$M/disable" 2>/dev/null)" "$M/disable"
eq "hotspot name: disabled in Magisk is said so" "$(prop sys.glassworks.hotspot_name.status)" "android after a restart"
rm -f "$M/disable"
BUNDLE="" agent
eq "overlays: a bundle without overlays removes the module" "$(ls "$T/mods")" ""
rm -rf "$T"

# overlays baked into the boot image (before any frame bundle is installed)
fresh
mkdir -p "$T/bootbin"
cp "$ROOT_DIR/glassworks_agent.sh" "$FRAME_AGENT_DIR/glassworks_agent_lib.sh" "$T/bootbin/"
printf 'HN-BOOT' > "$T/bootbin/hotspot-name.apk"; printf 'BS-BOOT' > "$T/bootbin/boot-strings.apk"
M="$T/mods/glassworks_xl_overlays"
PATH="$T/bin:/usr/bin:/bin" GWA_DIR="$T/agent" GWA_PUB="$T/pub" GWA_MODULES="$T/mods" \
  GWA_MAGISK_BB="$T/busybox" GWA_OV_LIVE="$T/live" GWA_APP_DATA="$T/appdata" GWA_OV_TIMEOUT=5 \
  GW_BUNDLE="" GW_SOURCE="boot" GW_DEV="" GWA_ONCE=1 \
  "$SH" "$T/bootbin/glassworks_agent.sh" >/dev/null 2>&1 || true
eq "overlays (boot): hotspot overlay from boot image" "$(cat "$M/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk")" HN-BOOT
eq "overlays (boot): boot-strings overlay from boot image" "$(cat "$M/system/product/overlay/GlassworksBootStrings/GlassworksBootStrings.apk")" BS-BOOT
rm -rf "$T"

# kernel without IPv6 NAT (CONFIG_IP6_NF_NAT not set, as on the XL's RK3566 kernel)
fresh
printf '#!/bin/sh\nexit 1\n' > "$T/bin/ip6tables-save"; chmod +x "$T/bin/ip6tables-save"
GWA_IP6_NAT=0 agent
eq "portal (no ip6 nat): off without error" "$(prop sys.glassworks.portal.status)" off
rm -rf "$T"

# ADB hardening + USB computer management
fresh
mkdir -p "$T/boot" "$T/adb" "$T/data/files/adb"
K1="$(python3 -c 'import base64; print(base64.b64encode(b"\x40\x00\x00\x00" + bytes(range(256))*2 + b"\x01\x02\x03\x04\x05\x06\x07\x08").decode())') kiln@test"
K2="$(python3 -c 'import base64; print(base64.b64encode(b"\x40\x00\x00\x00" + bytes((i+1)%256 for i in range(512)) + b"\x01\x02\x03\x04\x05\x06\x07\x08").decode())') laptop@test"
F1="$(python3 -c 'import base64,hashlib,sys; h=hashlib.md5(base64.b64decode(sys.argv[1])).hexdigest().upper(); print(":".join(h[i:i+2] for i in range(0,32,2)))' "${K1%% *}")"
F2="$(python3 -c 'import base64,hashlib,sys; h=hashlib.md5(base64.b64decode(sys.argv[1])).hexdigest().upper(); print(":".join(h[i:i+2] for i in range(0,32,2)))' "${K2%% *}")"
printf '%s\n' "$K1" > "$T/boot/glassworks_adb_keys"
setp ro.adb.secure 0
setp service.adb.tcp.port 5555
AWAIT="$T/adb-timeout" agent
eq "adb harden: closes tcp:5555" "$(prop service.adb.tcp.port)" -1
eq "adb harden: enforces ro.adb.secure=1" "$(prop ro.adb.secure)" 1
eq "adb harden: restarts adbd" "$(prop ctl.restart)" adbd
eq "adb harden: reports auth on" "$(prop sys.glassworks.adb.auth)" on
eq "adb restore: seeds installer key into adb_keys" "$(grep -cxF "$K1" "$T/adb/adb_keys")" 1
has "adb list: publishes installer key" "$(cat "$T/pub/adb-keys")" "installer $F1 $K1"
eq "adb timeout: 7-day timeout disabled" "$(cat "$T/adb-timeout")" 0

# asking computer -> allow -> remove
NOW=$(date +%s)
printf '%s.123   100   101 D AdbDebuggingManager: Received public key: %s\n' "$NOW" "$K2" > "$T/logcat"
AWAIT="$T/pub/adb-asking" agent
has "adb asking: published from system_server log" "$(cat "$T/pub/adb-asking")" "$F2 $K2"
printf 'req1 allow %s\n' "$F2" > "$T/data/files/adb/request"
: > "$T/logcat"
agent
eq "adb allow: answered ok allowed" "$(cat "$T/pub/adb-result")" "req1 ok allowed"
eq "adb allow: wrote key to adb_keys" "$(grep -cxF "$K2" "$T/adb/adb_keys")" 1
has "adb allow: called IAdbManager.allowDebugging(true)" "$(cat "$T/adb-calls")" "1 1 $K2"
has "adb list: added key appears" "$(cat "$T/pub/adb-keys")" "added $F2 $K2"
printf 'req2 remove %s\n' "$F1" > "$T/data/files/adb/request"
agent
eq "adb remove: installer key removed" "$(cat "$T/pub/adb-result")" "req2 ok removed"
eq "adb remove: installer key gone from adb_keys" "$(grep -cxF "$K1" "$T/adb/adb_keys" || true)" 0
agent
eq "adb remove: revoked installer key does not return on restart" "$(grep -cxF "$K1" "$T/adb/adb_keys" || true)" 0
setp persist.glassworks.adb_auth off
agent
eq "adb auth off: reports off after a restart while live is 1" "$(prop sys.glassworks.adb.auth)" "off after a restart"
rm -rf "$T"

# Network ADB: port 5556 opt-in, port 5555 blocked, ro.adb.secure=1 & auth=on enforced, monotonic + reboot lease semantics
fresh
mkdir -p "$T/boot" "$T/adb" "$T/data/files/adb"
setp ro.adb.secure 1
setp service.adb.tcp.port 5555
GWA_UPTIME=100 GWA_BOOT_ID_VAL=boot-1 GWA_NET_NOW=1800000000 agent
eq "net adb: off by default and closes port 5555" "$(prop service.adb.tcp.port)" -1
eq "net adb: publishes off state" "$(cat "$T/pub/adb-net")" "off 0 none 0 0"
eq "net adb: sets network status prop off" "$(prop sys.glassworks.adb.network)" off

# invalid duration refused
printf 'n1 net-on 999\n' > "$T/data/files/adb/request"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=boot-1 GWA_NET_NOW=1800000000 agent
eq "net adb: invalid duration refused" "$(cat "$T/pub/adb-result")" "n1 error invalid duration"
eq "net adb: port stays closed after invalid duration" "$(prop service.adb.tcp.port)" -1

# refuse enabling when ro.adb.secure=0 (resetprop unavailable)
setp ro.adb.secure 0
rm -f "$T/bin/resetprop"
printf 'n2 net-on 1800\n' > "$T/data/files/adb/request"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=boot-1 GWA_NET_NOW=1800000000 agent
has "net adb: refused when ro.adb.secure=0" "$(cat "$T/pub/adb-result")" "n2 error insecure:"
eq "net adb: port stays closed when insecure" "$(prop service.adb.tcp.port)" -1
has "net adb: publishes blocked state when insecure" "$(cat "$T/pub/adb-net")" "blocked 0 none 0 0 "

# refuse enabling when persist.glassworks.adb_auth=off even if ro.adb.secure=1
setp ro.adb.secure 1
setp persist.glassworks.adb_auth off
printf 'n3 net-on 1800\n' > "$T/data/files/adb/request"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=boot-1 GWA_NET_NOW=1800000000 agent
has "net adb: refused when adb_auth=off" "$(cat "$T/pub/adb-result")" "n3 error insecure:"
eq "net adb: port stays closed when adb_auth=off" "$(prop service.adb.tcp.port)" -1

# enable timed lease (30 mins = 1800s)
setp persist.glassworks.adb_auth ""
setp ctl.restart ""
printf 'n4 net-on 1800\n' > "$T/data/files/adb/request"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=boot-1 GWA_NET_NOW=1800000000 agent
eq "net adb: enables 30m lease on port 5556" "$(cat "$T/pub/adb-result")" "n4 ok enabled 5556 1800"
eq "net adb: opens service.adb.tcp.port=5556" "$(prop service.adb.tcp.port)" 5556
eq "net adb: restarts adbd on open" "$(prop ctl.restart)" adbd
eq "net adb: publishes timed deadline" "$(cat "$T/pub/adb-net")" "on 5556 timed 1900 1800001800"
eq "net adb: sets network status prop until epoch" "$(prop sys.glassworks.adb.network)" "on 5556 until 1800001800"

# port 5555 override is never left open even while Network ADB is enabled
setp service.adb.tcp.port 5555
GWA_UPTIME=200 GWA_BOOT_ID_VAL=boot-1 GWA_NET_NOW=1800000100 agent
eq "net adb: restores port 5556 if something set 5555" "$(prop service.adb.tcp.port)" 5556

# monotonic lease expiry on same boot (even if wall clock stood still!)
setp ctl.restart ""
GWA_UPTIME=1900 GWA_BOOT_ID_VAL=boot-1 GWA_NET_NOW=1800000100 agent
eq "net adb: timed lease expires monotonically" "$(prop service.adb.tcp.port)" -1
eq "net adb: restarts adbd on expiry" "$(prop ctl.restart)" adbd
eq "net adb: publishes off after expiry" "$(cat "$T/pub/adb-net")" "off 0 none 0 0"

# reboot semantics for timed lease: valid RTC preserves remaining time; expired or reset RTC closes
printf 'n5 net-on 3600\n' > "$T/data/files/adb/request"
GWA_UPTIME=500 GWA_BOOT_ID_VAL=boot-A GWA_NET_NOW=1800000000 agent
eq "net adb: 1h lease enabled" "$(cat "$T/pub/adb-result")" "n5 ok enabled 5556 3600"
setp service.adb.tcp.port -1
GWA_UPTIME=20 GWA_BOOT_ID_VAL=boot-B GWA_NET_NOW=1800000600 agent
eq "net adb: timed lease survives reboot with remaining time" "$(prop service.adb.tcp.port)" 5556
eq "net adb: re-anchors monotonic deadline after reboot (20 + 3000 = 3020)" "$(cat "$T/pub/adb-net")" "on 5556 timed 3020 1800003600"
# reboot with expired wall clock closes it
setp service.adb.tcp.port 5556
GWA_UPTIME=15 GWA_BOOT_ID_VAL=boot-C GWA_NET_NOW=1800004000 agent
eq "net adb: timed lease expired across reboot closes port" "$(prop service.adb.tcp.port)" -1
eq "net adb: publishes off after reboot expiry" "$(cat "$T/pub/adb-net")" "off 0 none 0 0"
# reboot with broken/reset RTC (1970) fails closed
printf 'n6 net-on 28800\n' > "$T/data/files/adb/request"
GWA_UPTIME=50 GWA_BOOT_ID_VAL=boot-D GWA_NET_NOW=1800000000 agent
eq "net adb: 8h lease enabled" "$(cat "$T/pub/adb-result")" "n6 ok enabled 5556 28800"
setp service.adb.tcp.port 5556
GWA_UPTIME=10 GWA_BOOT_ID_VAL=boot-E GWA_NET_NOW=100 agent
eq "net adb: timed lease fails closed on reset RTC across reboot" "$(prop service.adb.tcp.port)" -1

# all remaining durations: 1 day (86400) and Until disabled (0)
printf 'n7 net-on 86400\n' > "$T/data/files/adb/request"
GWA_UPTIME=10 GWA_BOOT_ID_VAL=boot-E GWA_NET_NOW=1800000000 agent
eq "net adb: 1d lease enabled" "$(cat "$T/pub/adb-result")" "n7 ok enabled 5556 86400"
printf 'n8 net-on 0\n' > "$T/data/files/adb/request"
GWA_UPTIME=20 GWA_BOOT_ID_VAL=boot-E GWA_NET_NOW=1800000010 agent
eq "net adb: until-disabled enabled" "$(cat "$T/pub/adb-result")" "n8 ok enabled 5556 0"
eq "net adb: publishes forever state" "$(cat "$T/pub/adb-net")" "on 5556 forever 0 0"
eq "net adb: sets network status prop forever" "$(prop sys.glassworks.adb.network)" "on 5556 forever"
# persists across reboot even with reset RTC
setp service.adb.tcp.port -1
GWA_UPTIME=5 GWA_BOOT_ID_VAL=boot-F GWA_NET_NOW=100 agent
eq "net adb: until-disabled persists across reboot" "$(prop service.adb.tcp.port)" 5556
# explicit disable closes immediately
setp ctl.restart ""
printf 'n9 net-off\n' > "$T/data/files/adb/request"
GWA_UPTIME=10 GWA_BOOT_ID_VAL=boot-F GWA_NET_NOW=105 agent
eq "net adb: explicit disable answered ok disabled" "$(cat "$T/pub/adb-result")" "n9 ok disabled"
eq "net adb: explicit disable closes port" "$(prop service.adb.tcp.port)" -1
eq "net adb: explicit disable restarts adbd" "$(prop ctl.restart)" adbd
eq "net adb: publishes off after disable" "$(cat "$T/pub/adb-net")" "off 0 none 0 0"
# malformed or tampered lease state fails closed and is deleted
printf 'forever 5555 - 0 1800000000 0 0\n' > "$T/agent/adb-net"
GWA_UPTIME=20 GWA_BOOT_ID_VAL=boot-F GWA_NET_NOW=1800000000 agent
eq "net adb: tampered port 5555 lease fails closed" "$(prop service.adb.tcp.port)" -1
eq "net adb: tampered lease file deleted" "$(test -e "$T/agent/adb-net" && echo exists || echo gone)" gone
eq "net adb: publishes off after tampered lease" "$(cat "$T/pub/adb-net")" "off 0 none 0 0"
printf 'timed 5556 boot-F notanumber 1800000000 1800001800 1800\n' > "$T/agent/adb-net"
GWA_UPTIME=20 GWA_BOOT_ID_VAL=boot-F GWA_NET_NOW=1800000000 agent
eq "net adb: malformed timed lease fails closed" "$(prop service.adb.tcp.port)" -1
eq "net adb: malformed lease file deleted" "$(test -e "$T/agent/adb-net" && echo exists || echo gone)" gone
# losing auth while a lease is stored clears the lease so it never reopens when auth returns
printf 'n10 net-on 0\n' > "$T/data/files/adb/request"
GWA_UPTIME=30 GWA_BOOT_ID_VAL=boot-F GWA_NET_NOW=1800000010 agent
eq "net adb: forever enabled before auth loss" "$(prop service.adb.tcp.port)" 5556
setp persist.glassworks.adb_auth off
GWA_UPTIME=35 GWA_BOOT_ID_VAL=boot-F GWA_NET_NOW=1800000015 agent
eq "net adb: closes port when auth turns off" "$(prop service.adb.tcp.port)" -1
eq "net adb: clears stored lease when blocked" "$(test -e "$T/agent/adb-net" && echo exists || echo gone)" gone
setp persist.glassworks.adb_auth ""
GWA_UPTIME=40 GWA_BOOT_ID_VAL=boot-F GWA_NET_NOW=1800000020 agent
eq "net adb: stays off when auth returns after block" "$(prop service.adb.tcp.port)" -1
eq "net adb: publishes off after auth returns" "$(cat "$T/pub/adb-net")" "off 0 none 0 0"
rm -rf "$T"

# --- the update service ------------------------------------------------------------------------------------------
PKG=dev.glassworks.shelly_xl
update() {
  GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/none" \
  GW_FRAME_CONF="$ROOT_DIR/glassworks_frame.sh" "$SH" "$FRAME_AGENT_DIR/glassworks_update.sh" >/dev/null 2>&1
  echo $?
}
fresh_update() {
  fresh
  mkdir -p "$T/data/files/update" "$T/stage"
  echo 10000 > "$T/pm/$PKG"; echo 10999 > "$T/pm-uid.$PKG"
  echo 1 > "$T/pm/com.example.other"
  printf 'apk bytes' > "$T/data/files/update/pending.apk"
  # The compile after an update is off here: its own cases are the S1's (frames/aqara-s1-plus/tools/radio/test).
  setp persist.glassworks.compile_after_update off
}

# Since 2026-12-03 the XL compiles after an update too (checked on its Android 11: the ProfileInstaller broadcast, the
# speed-profile compile, and bg_dex2oat finding installd's dex2oat): its frame config doesn't turn it off.
eq "update: the XL's frame config leaves the compile after an update on" \
  "$(unset COMPILE_AFTER_UPDATE; . "$ROOT_DIR/glassworks_frame.sh" >/dev/null 2>&1; echo "${COMPILE_AFTER_UPDATE:-1}")" 1

fresh_update
eq "update: installs the staged APK" "$(update)" 0
has "update: says ok with the versions" "$(prop sys.glassworks.update.status)" "ok: $PKG 10000 -> 10001"
eq "update: pm got the staged bytes" "$(cat "$T/installed.apk")" "apk bytes"
eq "update: the root copy is cleaned up" "$(ls "$T/stage/update")" ""
rm -rf "$T"

fresh_update
rm "$T/pm/$PKG"
eq "update: refused without the app" "$(update)" 1
eq "update: says why" "$(prop sys.glassworks.update.status)" "error: $PKG is not installed"
rm -rf "$T"

fresh_update
echo 10123 > "$T/pm-uid.$PKG"
update >/dev/null
has "update: refused when the data dir isn't the app's" "$(prop sys.glassworks.update.status)" "data is not owned by"
rm -rf "$T"

fresh_update
rm "$T/data/files/update/pending.apk"; ln -s /etc/hosts "$T/data/files/update/pending.apk"
update >/dev/null
eq "update: a symlink is refused" "$(prop sys.glassworks.update.status)" "error: files/update/pending.apk is a symlink"
rm -rf "$T"

fresh_update
touch "$T/pm-sneak"
update >/dev/null
eq "update: another package changing is refused" "$(prop sys.glassworks.update.status)" "error: refused: other packages changed: com.example.sneak"
eq "update: and it is uninstalled again" "$(ls "$T/pm/com.example.sneak" 2>/dev/null)" ""
rm -rf "$T"

fresh_update
PM_BUMP=0 update >/dev/null
has "update: a version that didn't go up is an error" "$(prop sys.glassworks.update.status)" "the kiosk was not updated"
rm -rf "$T"

fresh_update
touch "$T/pm-fail"
update >/dev/null
eq "update: pm's refusal is reported" "$(prop sys.glassworks.update.status)" "error: pm install: Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]"
rm -rf "$T"

# The service installs one package only: fixed in glassworks_frame.sh, no input names another.
eq "update: the package is fixed in the frame config" "$(grep -c '^PKG=dev.glassworks.shelly_xl$' "$ROOT_DIR/glassworks_frame.sh")" 1

# frame_boot clears Shelly 2.8.5+ device owner (frame_boot + frame_firstboot_pre_adb) ---------------------------------
fresh
mkdir -p "$T/sys/users/0" "$T/run" "$T/app"
printf '<root><device-owner package="cloud.shelly.stargate" component="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></root>\n' > "$T/sys/device_owner_2.xml"
printf '<admins><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></admins>\n' > "$T/sys/device_admins.xml"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/users/0/device_policies.xml"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
has "frame_boot: replaces Shelly device_owner_2.xml with empty root" "$(cat "$T/sys/device_owner_2.xml")" "<root />"
eq "frame_boot: removes cloud.shelly.stargate from device_owner_2.xml" "$(grep -c 'cloud.shelly.stargate' "$T/sys/device_owner_2.xml" || true)" 0
has "frame_boot: replaces Shelly device_admins.xml with empty admins" "$(cat "$T/sys/device_admins.xml")" "<admins />"
eq "frame_boot: removes Shelly device_policies.xml" "$([ -e "$T/sys/users/0/device_policies.xml" ] && echo yes || echo no)" no
has "frame_boot: logs clearing Shelly device owner" "$(cat "$T/say")" "cleared Shelly Stargate device owner"

# frame_firstboot_pre_adb disables both Stargate and placeholder, unmounts pins, and cleans up empty placeholders
mock pm 'printf "%s\n" "$*" >> "$T/pm-calls"; echo "Package $4 new state: disabled-user"'
mock am 'printf "%s\n" "$*" >> "$T/am-calls"'
mock umount 'printf "%s\n" "$*" >> "$T/umount-calls"'
"$SH" -c "log() { printf '%s\n' \"\$*\" >> '$T/fb-log'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_SYSTEM_DIR='$T/sys' frame_firstboot_pre_adb"
has "firstboot pre_adb: disables cloud.shelly.stargate" "$(cat "$T/pm-calls")" "disable-user --user 0 cloud.shelly.stargate"
has "firstboot pre_adb: disables cloud.shelly.placeholder" "$(cat "$T/pm-calls")" "disable-user --user 0 cloud.shelly.placeholder"
has "firstboot pre_adb: force-stops cloud.shelly.stargate" "$(cat "$T/am-calls")" "force-stop cloud.shelly.stargate"
has "firstboot pre_adb: unmounts device_owner_2.xml pin before cleanup" "$(cat "$T/umount-calls")" "$T/sys/device_owner_2.xml"
eq "firstboot pre_adb: cleans up empty device_owner_2.xml placeholder" "$([ -e "$T/sys/device_owner_2.xml" ] && echo yes || echo no)" no
eq "firstboot pre_adb: cleans up empty device_admins.xml placeholder" "$([ -e "$T/sys/device_admins.xml" ] && echo yes || echo no)" no
rm -rf "$T"

# frame_firstboot_pre_adb keeps placeholders if disabling Stargate fails even after stop timeout / failed restart (avoids reboot loop)
fresh
mkdir -p "$T/sys" "$T/run"
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<root />\n" > "$T/sys/device_owner_2.xml"
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<admins />\n" > "$T/sys/device_admins.xml"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/device_policies.xml"
mock pm 'echo "SecurityException: Cannot disable a protected package: $4" >&2; exit 255'
mock am 'printf "%s\n" "$*" >> "$T/am-calls"'
"$SH" -c "log() { printf '%s\n' \"\$*\" >> '$T/fb-log'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_RUN='$T/run' GW_STOP_WAIT=0 GW_RESTART_WAIT=1 GW_SYSTEM_DIR='$T/sys' frame_firstboot_pre_adb"
has "firstboot pre_adb (stop timeout): logs failure" "$(cat "$T/fb-log")" "disable cloud.shelly.stargate failed:"
has "firstboot pre_adb (stop timeout): logs owner file diagnostics" "$(cat "$T/fb-log")" "diag owner files:"
has "firstboot pre_adb (stop timeout): reports stop timeout instead of claiming stopped clear" "$(cat "$T/fb-log")" "framework did not stop within 0 s"
eq "firstboot pre_adb (stop timeout): ensures zygote is started again" "$(prop ctl.start)" zygote
eq "firstboot pre_adb (stop timeout): leaves live policy files untouched" "$([ -f "$T/sys/device_policies.xml" ] && echo yes || echo no)" yes
eq "firstboot pre_adb (stop timeout): keeps device_owner_2.xml placeholder" "$([ -f "$T/sys/device_owner_2.xml" ] && echo yes || echo no)" yes
eq "firstboot pre_adb (stop timeout): keeps device_admins.xml placeholder" "$([ -f "$T/sys/device_admins.xml" ] && echo yes || echo no)" yes
rm -rf "$T"

# frame_boot never touches Glassworks' own Device Owner or policies, and preserves unrelated admins in device_policies.xml
fresh
mkdir -p "$T/sys/users/0" "$T/app" "$T/run"
GW_OWNER='<root><device-owner package="dev.glassworks.shelly_xl" component="dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver" /></root>'
printf '%s\n' "$GW_OWNER" > "$T/sys/device_owner_2.xml"
printf '<policies>\n  <admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" />\n  <admin name="com.other.mdm/.AdminReceiver" />\n</policies>\n' > "$T/sys/device_policies.xml"
printf '<policies>\n  <admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" />\n  <admin name="dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver" />\n</policies>\n' > "$T/sys/users/0/device_policies.xml"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "frame_boot: preserves Glassworks device_owner_2.xml" "$(cat "$T/sys/device_owner_2.xml")" "$GW_OWNER"
eq "frame_boot: preserves users/0/device_policies.xml naming Glassworks + Stargate" "$([ -f "$T/sys/users/0/device_policies.xml" ] && echo yes || echo no)" yes
eq "frame_boot: preserves /data/system/device_policies.xml when another admin is present" "$([ -f "$T/sys/device_policies.xml" ] && echo yes || echo no)" yes
rm -rf "$T"

# frame_boot clears stray Stargate device_admins.xml / device_policies.xml (+ JournaledFile .tmp) even if device_owner_2.xml is gone
fresh
mkdir -p "$T/sys/users/0" "$T/agent" "$T/app" "$T/run"
printf '<admins><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></admins>\n' > "$T/sys/device_admins.xml"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/users/0/device_policies.xml"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/device_policies.xml"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/device_policies.xml.tmp"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/device_policies.xml.bak"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_RUN='$T/run' GWA_DIR='$T/agent' GW_SYSTEM_DIR='$T/sys' frame_boot"
has "frame_boot (stray admins): replaces device_admins.xml" "$(cat "$T/sys/device_admins.xml")" "<admins />"
has "frame_boot (stray admins): seeds missing device_owner_2.xml placeholder" "$(cat "$T/sys/device_owner_2.xml")" "<root />"
eq "frame_boot (stray admins): removes users/0/device_policies.xml" "$([ -e "$T/sys/users/0/device_policies.xml" ] && echo yes || echo no)" no
eq "frame_boot (stray admins): removes /data/system/device_policies.xml" "$([ -e "$T/sys/device_policies.xml" ] && echo yes || echo no)" no
eq "frame_boot (stray admins): removes /data/system/device_policies.xml.tmp" "$([ -e "$T/sys/device_policies.xml.tmp" ] && echo yes || echo no)" no
eq "frame_boot (stray admins): removes /data/system/device_policies.xml.bak" "$([ -e "$T/sys/device_policies.xml.bak" ] && echo yes || echo no)" no
eq "frame_boot (stray admins): writes pending recovery marker" "$([ -f "$T/agent/stargate_owner_pending" ] && echo yes || echo no)" yes
rm -rf "$T"

# frame_boot policy-only: even when only users/0/device_policies.xml remains, leaves recovery marker for agent
fresh
mkdir -p "$T/sys/users/0" "$T/agent" "$T/app" "$T/run"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/users/0/device_policies.xml"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_RUN='$T/run' GWA_DIR='$T/agent' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "frame_boot (policy-only): removes device_policies.xml" "$([ -e "$T/sys/users/0/device_policies.xml" ] && echo yes || echo no)" no
eq "frame_boot (policy-only): writes pending recovery marker" "$([ -f "$T/agent/stargate_owner_pending" ] && echo yes || echo no)" yes
rm -rf "$T"

# frame_boot clears every file Owners.load() reads that names Stargate (#2291): the legacy device_owner.xml, AtomicFile's
# leftover .bak and the profile owner, but leaves one that names Glassworks
fresh
mkdir -p "$T/sys/users/0" "$T/app" "$T/run"
SG='<root><device-owner package="cloud.shelly.stargate" /></root>'
printf '%s\n' "$SG" > "$T/sys/device_owner.xml"
printf '%s\n' "$SG" > "$T/sys/device_owner_2.xml.bak"
printf '%s\n' "$SG" > "$T/sys/device_owner.xml.bak"
printf '<root><profile-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/users/0/profile_owner.xml"
printf '<root><profile-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/users/0/profile_owner.xml.bak"
printf '<root><device-owner package="dev.glassworks.shelly_xl" /></root>\n' > "$T/sys/device_owner_2.xml"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_RUN='$T/run' GWA_DIR='$T/agent' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "frame_boot: removes Stargate's legacy device_owner.xml" "$([ -e "$T/sys/device_owner.xml" ] && echo yes || echo no)" no
eq "frame_boot: removes Stargate's device_owner.xml.bak" "$([ -e "$T/sys/device_owner.xml.bak" ] && echo yes || echo no)" no
eq "frame_boot: removes Stargate's device_owner_2.xml.bak" "$([ -e "$T/sys/device_owner_2.xml.bak" ] && echo yes || echo no)" no
eq "frame_boot: removes Stargate's profile_owner.xml" "$([ -e "$T/sys/users/0/profile_owner.xml" ] && echo yes || echo no)" no
eq "frame_boot: removes Stargate's profile_owner.xml.bak" "$([ -e "$T/sys/users/0/profile_owner.xml.bak" ] && echo yes || echo no)" no
has "frame_boot: keeps Glassworks' device_owner_2.xml" "$(cat "$T/sys/device_owner_2.xml")" "dev.glassworks.shelly_xl"
has "frame_boot: says which files it cleared" "$(cat "$T/say")" "(device_owner_2.xml.bak device_owner.xml device_owner.xml.bak users/0/profile_owner.xml users/0/profile_owner.xml.bak)"
rm -rf "$T"

# frame_boot: symlink to read-only target is unlinked & replaced; backup-only clear seeds placeholders; failed clear logs loudly (even as root)
fresh
mkdir -p "$T/sys/users/0" "$T/ro" "$T/app" "$T/run"
printf '<root><device-owner package="cloud.shelly.stargate" /></root>\n' > "$T/ro/template.xml"
chmod 0444 "$T/ro/template.xml"
ln -s "$T/ro/template.xml" "$T/sys/device_owner_2.xml"
mock chattr 'printf "%s\n" "$*" >> "$T/chattr-calls"'
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_RUN='$T/run' GWA_DIR='$T/agent' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "frame_boot (symlink): replaces symlink with regular file" "$([ ! -L "$T/sys/device_owner_2.xml" ] && [ -f "$T/sys/device_owner_2.xml" ] && echo yes || echo no)" yes
has "frame_boot (symlink): writes empty root placeholder" "$(cat "$T/sys/device_owner_2.xml")" "<root />"
has "frame_boot (symlink): leaves read-only target untouched" "$(cat "$T/ro/template.xml")" "cloud.shelly.stargate"
has "frame_boot (symlink): tried chattr -i before replacing" "$(cat "$T/chattr-calls")" "-i $T/sys/device_owner_2.xml"
has "frame_boot (symlink): seeds missing device_admins.xml placeholder" "$(cat "$T/sys/device_admins.xml")" "<admins />"
# Backup-only clear without existing primary file seeds both placeholders
rm -f "$T/sys/device_owner_2.xml" "$T/sys/device_admins.xml"
printf '<root><device-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/device_owner_2.xml.bak"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say2'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_RUN='$T/run' GWA_DIR='$T/agent' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "frame_boot (backup-only): removes device_owner_2.xml.bak" "$([ -e "$T/sys/device_owner_2.xml.bak" ] && echo yes || echo no)" no
has "frame_boot (backup-only): seeds device_owner_2.xml placeholder" "$(cat "$T/sys/device_owner_2.xml")" "<root />"
has "frame_boot (backup-only): seeds device_admins.xml placeholder" "$(cat "$T/sys/device_admins.xml")" "<admins />"
# Deterministic unlink failure (independent of CAP_DAC_OVERRIDE): logs explicit failure instead of claiming cleared
mkdir -p "$T/faildir"
printf '<root><device-owner package="cloud.shelly.stargate" /></root>\n' > "$T/faildir/device_owner_2.xml.bak"
mock rm 'exit 1'
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say-fail'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_RUN='$T/run' GWA_DIR='$T/agent' GW_SYSTEM_DIR='$T/faildir' frame_boot"
/bin/rm -f "$T/bin/rm"
has "frame_boot (unremovable): logs explicit failure" "$(cat "$T/say-fail")" "FAILED to clear Shelly Stargate device owner (device_owner_2.xml.bak)"
eq "frame_boot (unremovable): does not claim cleared" "$(grep -c 'boot: cleared' "$T/say-fail" || true)" 0
rm -rf "$T"

# frame_boot: pre-install boot seeds missing/empty placeholders independently, pins RO only when remount succeeds,
# skips pinning over recoverable non-Stargate owner backups, and skips pinning with older active bundles
fresh
mkdir -p "$T/sys" "$T/run"
: > "$T/sys/device_owner_2.xml"   # 0-byte empty file must still be seeded
mock mount 'printf "%s\n" "$*" >> "$T/mount-calls"'
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_MOUNTS='$T/mounts' GW_APP_DATA='$T/no-app' GW_DPM='$T/none' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
has "frame_boot (pre-install empty): seeds device_owner_2.xml placeholder" "$(cat "$T/sys/device_owner_2.xml")" "<root />"
has "frame_boot (pre-install empty): seeds device_admins.xml placeholder" "$(cat "$T/sys/device_admins.xml")" "<admins />"
has "frame_boot (pre-install): bind-mounts device_owner_2.xml" "$(cat "$T/mount-calls")" "-o bind $T/run/device_owner_2.xml $T/sys/device_owner_2.xml"
has "frame_boot (pre-install): remounts device_owner_2.xml read-only" "$(cat "$T/mount-calls")" "-o remount,ro,bind $T/sys/device_owner_2.xml"
has "frame_boot (pre-install): logs pinning" "$(cat "$T/say")" "boot: pinned empty owner placeholders read-only (device_owner_2.xml device_admins.xml)"
# Independent seeding: <root /> present, device_admins.xml missing -> seeds device_admins.xml
rm -f "$T/sys/device_admins.xml"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say-ind'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_MOUNTS='$T/mounts' GW_APP_DATA='$T/no-app' GW_DPM='$T/none' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
has "frame_boot (independent seed): seeds missing device_admins.xml" "$(cat "$T/sys/device_admins.xml")" "<admins />"
# Failed ro remount unmounts the bind and never reports read-only pin
: > "$T/mount-calls"; : > "$T/umount-calls"; : > "$T/say-rofail"
mock mount 'printf "%s\n" "$*" >> "$T/mount-calls"; case "$*" in *remount,ro,bind*) exit 1 ;; esac; exit 0'
mock umount 'printf "%s\n" "$*" >> "$T/umount-calls"; exit 1'
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say-rofail'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_MOUNTS='$T/mounts' GW_APP_DATA='$T/no-app' GW_DPM='$T/none' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
has "frame_boot (ro remount fails): unmounts writable bind" "$(cat "$T/umount-calls")" "$T/sys/device_owner_2.xml"
eq "frame_boot (ro remount fails): does not claim pinned read-only" "$(grep -c 'pinned empty owner placeholders read-only' "$T/say-rofail" || true)" 0
# Non-Stargate device_owner_2.xml.bak prevents pinning device_owner_2.xml so AtomicFile can recover it
mock mount 'printf "%s\n" "$*" >> "$T/mount-calls"'
mock umount ':'
: > "$T/mount-calls"
printf '<root><device-owner package="com.other.mdm" /></root>\n' > "$T/sys/device_owner_2.xml.bak"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say-bak'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_MOUNTS='$T/mounts' GW_APP_DATA='$T/no-app' GW_DPM='$T/none' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "frame_boot (non-Stargate .bak): skips pinning device_owner_2.xml" "$(grep -c 'device_owner_2.xml' "$T/mount-calls" || true)" 0
rm -f "$T/sys/device_owner_2.xml.bak"
# With an older active bundle lacking stargate_unpin, pinning is skipped so the old firstboot never hits EBUSY
mkdir -p "$T/oldbundle/services"
printf 'frame_firstboot_pre_adb() { :; }\n' > "$T/oldbundle/services/frame.sh"
printf '%s 1.1.0\n' "$T/oldbundle" > "$T/run/active"
: > "$T/mount-calls"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say-old'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_MOUNTS='$T/mounts' GW_APP_DATA='$T/no-app' GW_DPM='$T/none' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "frame_boot (old bundle): skips RO pin when active bundle lacks stargate_unpin" "$(cat "$T/mount-calls")" ""
rm -rf "$T"

# frame_boot_late (`glassworks_frame.sh boot-late` at `on load_persist_props_action`): clears restored files without stacking mounts
fresh
mkdir -p "$T/sys/users/0" "$T/run" "$T/app"
mock mount 'printf "%s\n" "$*" >> "$T/mount-calls"'
GW_MOUNTS="$T/mounts" GW_KMSG="$T/kmsg" GW_APP_DATA="$T/app" GW_RUN="$T/run" GW_SYSTEM_DIR="$T/sys" "$SH" "$ROOT_DIR/glassworks_frame.sh" boot-late
eq "boot-late (clean): says nothing when no Stargate file reappeared" "$(cat "$T/kmsg" 2>/dev/null)" ""
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<root />\n" > "$T/sys/device_owner_2.xml"
printf 'tmpfs %s/device_owner_2.xml tmpfs ro 0 0\n' "$T/sys" > "$T/mounts"
printf '<root><profile-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/users/0/profile_owner.xml"
GW_MOUNTS="$T/mounts" GW_KMSG="$T/kmsg" GW_APP_DATA="$T/no-app" GW_RUN="$T/run" GWA_DIR="$T/agent" GW_SYSTEM_DIR="$T/sys" \
  "$SH" "$ROOT_DIR/glassworks_frame.sh" boot-late
eq "boot-late: removes restored profile_owner.xml" "$([ -e "$T/sys/users/0/profile_owner.xml" ] && echo yes || echo no)" no
has "boot-late: logs late clear to kmsg" "$(cat "$T/kmsg")" "boot-late: cleared Shelly Stargate device owner (users/0/profile_owner.xml)"
eq "boot-late: does not stack a second bind mount over already-mounted device_owner_2.xml" "$(grep -c 'device_owner_2.xml' "$T/mount-calls" || true)" 0
# stargate_unpin loops to remove stacked mounts
printf '2\n' > "$T/stack-count"
mock umount 'c=$(cat "$T/stack-count"); if [ "$c" -gt 0 ]; then echo $((c - 1)) > "$T/stack-count"; printf "%s\n" "$*" >> "$T/unpin-calls"; exit 0; fi; exit 1'
"$SH" -c ". '$ROOT_DIR/glassworks_frame.sh'; GW_MOUNTS='$T/none' GW_SYSTEM_DIR='$T/sys' stargate_unpin"
eq "stargate_unpin: unmounts stacked mounts in a loop" "$(grep -c "$T/sys/device_owner_2.xml" "$T/unpin-calls" || true)" 2
rm -rf "$T"

# stargate_mask_templates: masks /system/etc/stargate owner templates (vBlake.7d50f31 stargate.rc copy) while keeping
# unrelated files and dotfiles, and skips when no Stargate templates exist or already mounted (#2291)
fresh
mkdir -p "$T/sys" "$T/run" "$T/app" "$T/etc-sg"
printf '<root><device-owner package="cloud.shelly.stargate" /></root>\n' > "$T/etc-sg/device_owner_2.xml"
printf '<admins><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></admins>\n' > "$T/etc-sg/device_admins.xml"
printf 'keep-me\n' > "$T/etc-sg/other.conf"
printf 'keep-dot\n' > "$T/etc-sg/.hidden"
mock mount 'printf "%s\n" "$*" >> "$T/mount-calls"'
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_MOUNTS='$T/mounts' GW_STARGATE_ETC='$T/etc-sg' GW_APP_DATA='$T/app' GW_DPM='$T/none' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
has "template mask: bind-mounts staged dir over /system/etc/stargate" "$(cat "$T/mount-calls")" "-o bind $T/run/stargate-etc $T/etc-sg"
has "template mask: logs masked template names" "$(cat "$T/say")" "boot: masked Shelly Stargate templates (device_owner_2.xml device_admins.xml)"
eq "template mask: omits device_owner_2.xml from staged dir" "$([ -e "$T/run/stargate-etc/device_owner_2.xml" ] && echo yes || echo no)" no
eq "template mask: omits device_admins.xml from staged dir" "$([ -e "$T/run/stargate-etc/device_admins.xml" ] && echo yes || echo no)" no
eq "template mask: preserves unrelated files" "$(cat "$T/run/stargate-etc/other.conf" 2>/dev/null)" "keep-me"
eq "template mask: preserves dotfiles" "$(cat "$T/run/stargate-etc/.hidden" 2>/dev/null)" "keep-dot"
# Already mounted -> skipped (no stacking)
printf 'tmpfs %s tmpfs ro 0 0\n' "$T/etc-sg" > "$T/mounts"
: > "$T/mount-calls"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say2'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_MOUNTS='$T/mounts' GW_STARGATE_ETC='$T/etc-sg' GW_APP_DATA='$T/app' GW_DPM='$T/none' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "template mask (already mounted): does not mount twice" "$(cat "$T/mount-calls")" ""
# Missing dir -> silent no-op (older Blake builds like vBlake.7a04f24)
: > "$T/say3"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say3'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_MOUNTS='$T/none' GW_STARGATE_ETC='$T/missing' GW_APP_DATA='$T/app' GW_DPM='$T/none' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "template mask (absent dir): says nothing" "$(cat "$T/say3")" ""
rm -rf "$T"

# frame_boot guards dpm: a copy of the stock script that refuses cloud.shelly.stargate is bind-mounted over it (#2291)
fresh
mkdir -p "$T/sys" "$T/run" "$T/app"
STOCK_DPM='#!/system/bin/sh
# Script to start "dpm" on the device
#
base=/system
export CLASSPATH=$base/framework/dpm.jar
exec app_process $base/bin com.android.commands.dpm.Dpm "$@"'
printf '%s\n' "$STOCK_DPM" > "$T/dpm"
mock mount 'printf "%s\n" "$*" >> "$T/mount-calls"; [ "$1 $2" = "-o bind" ] && cp "$3" "$4"'
mock app_process 'echo "app_process $CLASSPATH $*"'
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_DPM='$T/dpm' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "dpm guard: bind-mounts the wrapper over dpm" "$(cat "$T/mount-calls")" "-o bind $T/run/dpm $T/dpm"
has "dpm guard: logs it" "$(cat "$T/say")" "boot: dpm refuses cloud.shelly.stargate"
eq "dpm guard: keeps the stock shebang" "$(head -n 1 "$T/dpm")" "#!/system/bin/sh"
has "dpm guard: keeps the stock script" "$(cat "$T/dpm")" 'exec app_process $base/bin com.android.commands.dpm.Dpm "$@"'
out=$("$SH" "$T/dpm" set-device-owner cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver); rc=$?
eq "dpm guard: refuses set-device-owner for Stargate" "$rc" 1
has "dpm guard: Stargate sees no success" "$out" "Error: Glassworks keeps cloud.shelly.stargate"
eq "dpm guard: never starts dpm for Stargate" "$(case "$out" in *app_process*) echo ran ;; *) echo no ;; esac)" no
"$SH" "$T/dpm" set-active-admin cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver >/dev/null; rc=$?
eq "dpm guard: refuses set-active-admin for Stargate" "$rc" 1
eq "dpm guard: passes Glassworks' set-device-owner to the stock dpm" \
  "$(PATH="$T/bin:$PATH" "$SH" "$T/dpm" set-device-owner dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver)" \
  "app_process /system/framework/dpm.jar /system/bin com.android.commands.dpm.Dpm set-device-owner dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver"
: > "$T/mount-calls"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say2'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_DPM='$T/dpm' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "dpm guard: a guarded dpm isn't wrapped twice" "$(cat "$T/mount-calls")" ""
rm -rf "$T"

# dpm guard: no dpm script, nothing said; a dpm that isn't a script isn't touched
fresh
mkdir -p "$T/sys" "$T/run" "$T/app"
mock mount 'printf "%s\n" "$*" >> "$T/mount-calls"'
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_DPM='$T/none' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "dpm guard (no dpm): says nothing" "$(cat "$T/say" 2>/dev/null)" ""
printf '\177ELF binary' > "$T/dpm"
"$SH" -c "say() { printf '%s\n' \"\$*\" >> '$T/say'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/app' GW_DPM='$T/dpm' GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_boot"
eq "dpm guard (not a script): mounts nothing" "$(cat "$T/mount-calls" 2>/dev/null)" ""
has "dpm guard (not a script): says Stargate can still take over" "$(cat "$T/say")" "cannot guard dpm"
rm -rf "$T"

# frame_firstboot_pre_adb: Stargate is protected after all, so it stops zygote before clearing files, starts the
# framework once, and disables Stargate on the new system_server (#2291)
fresh
mkdir -p "$T/sys" "$T/run"
printf '<root><device-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/device_owner_2.xml"
mock setprop 'printf "%s" "$2" > "$T/props/$1"; printf "%s=%s\n" "$1" "$2" >> "$T/prop-seq"
  [ "$1" = ctl.stop ] && [ "$2" = zygote ] && [ -f "$T/sys/device_owner_2.xml" ] && grep -q cloud.shelly.stargate "$T/sys/device_owner_2.xml" && echo before-clear > "$T/stop-order"
  [ "$1" = ctl.start ] && [ "$2" = zygote ] && [ -f "$T/sys/device_owner_2.xml" ] && grep -qx "<root />" "$T/sys/device_owner_2.xml" && echo after-clear > "$T/start-order"
  exit 0'
mock mount 'printf "%s\n" "$*" >> "$T/mount-calls"'
mock pm 'case "$1" in
  disable-user) printf "%s\n" "$*" >> "$T/pm-calls"
    if [ "$4" = cloud.shelly.stargate ] && [ ! -e "$T/props/ctl.start" ]; then
      echo "java.lang.SecurityException: Cannot disable a protected package: $4"; exit 255; fi
    echo "Package $4 new state: disabled-user" ;;
  path) echo "package:/system/framework/framework-res.apk" ;;
esac'
mock dumpsys '[ -e "$T/props/ctl.start" ] || printf "  Profile Owner (User 0):\n    package=cloud.shelly.stargate\n"'
mock pidof 'if [ -e "$T/props/ctl.start" ]; then echo 200; elif [ -e "$T/props/ctl.stop" ]; then exit 1; else echo 100; fi'
mock service '[ "$1 $2" = "check device_policy" ] && echo "Service device_policy: found"'
mock settings 'echo 0'
mock am ':'
"$SH" -c "log() { printf '%s\n' \"\$*\" >> '$T/fb-log'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_APP_DATA='$T/no-app' GW_RUN='$T/run' GWA_DIR='$T/agent' GW_SYSTEM_DIR='$T/sys' frame_firstboot_pre_adb"
eq "firstboot restart: stops zygote before clearing owner files" "$(cat "$T/stop-order" 2>/dev/null)" before-clear
eq "firstboot restart: starts zygote after clearing owner files" "$(cat "$T/start-order" 2>/dev/null)" after-clear
has "firstboot restart: says why, with Android's setup state" "$(cat "$T/fb-log")" "Stargate is protected after boot (Android setup complete: 0); stopping framework to clear owner and restart once"
has "firstboot restart: logs cleared files while stopped" "$(cat "$T/fb-log")" "cleared device_owner_2.xml while framework was stopped"
has "firstboot restart: logs device_policy diagnostics" "$(cat "$T/fb-log")" "diag device_policy:"
has "firstboot restart: re-pins placeholder before framework start" "$(cat "$T/mount-calls")" "-o bind $T/run/device_owner_2.xml $T/sys/device_owner_2.xml"
eq "firstboot restart: disables Stargate again after the restart" "$(grep -c 'disable-user --user 0 cloud.shelly.stargate' "$T/pm-calls")" 2
eq "firstboot restart: leaves a once-per-boot marker" "$([ -e "$T/run/stargate-restarted" ] && echo yes || echo no)" yes
eq "firstboot restart: then removes the placeholder" "$([ -e "$T/sys/device_owner_2.xml" ] && echo yes || echo no)" no
rm -rf "$T"

# frame_firstboot_pre_adb: only one framework restart per boot
fresh
mkdir -p "$T/sys" "$T/run"
: > "$T/run/stargate-restarted"
mock pm 'echo "java.lang.SecurityException: Cannot disable a protected package: $4"; exit 255'
mock dumpsys 'printf "    admin=ComponentInfo{cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver}\n"'
mock settings 'echo 0'
"$SH" -c "log() { printf '%s\n' \"\$*\" >> '$T/fb-log'; }; . '$ROOT_DIR/glassworks_frame.sh'; GW_RUN='$T/run' GW_SYSTEM_DIR='$T/sys' frame_firstboot_pre_adb"
eq "firstboot restart (again): doesn't stop/restart twice" "$(prop ctl.stop)$(prop ctl.restart)" ""
has "firstboot restart (again): says it gives up" "$(cat "$T/fb-log")" "still protected after a framework restart"
rm -rf "$T"

# --- agent self-healing Stargate Device Owner recovery (boot-patch-only re-flash & OTA bundle) ------------------
# Helper: run agent once with GW_SYSTEM_DIR pointed at $T/sys
run_agent_sys() {
  PATH="$T/bin:$PATH" GW_SYSTEM_DIR="$T/sys" GWA_DIR="$T/agent" GWA_PUB="$T/pub" GWA_APP_DATA="$T/app" \
    GWA_PROPS="$T/props" GWA_MODS="$T/mods" GWA_ADB_KEYS="$T/adb/adb_keys" GWA_ADB_ASK="$T/ask" \
    GWA_ONCE=1 GWA_SLEEP=0 GW_BOOT="$T/boot" GW_AGENT_LIB="$FRAME_AGENT_DIR/glassworks_agent_lib.sh" \
    "$SH" "$ROOT_DIR/glassworks_agent.sh" >/dev/null 2>&1
}

# Case 2 (after frame_boot cleared Stargate on a panel with Glassworks installed): disables Stargate, removes
# placeholders, and grants Device Owner to Glassworks automatically.
fresh
mkdir -p "$T/sys" "$T/agent" "$T/pub" "$T/app" "$T/props" "$T/mods" "$T/adb" "$T/boot"
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<root />\n" > "$T/sys/device_owner_2.xml"
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<admins />\n" > "$T/sys/device_admins.xml"
mock pm 'printf "%s\n" "$*" >> "$T/pm-calls"; case "$1" in list) echo "package:dev.glassworks.shelly_xl.overlay.hotspotname"; echo "package:dev.glassworks.shelly_xl" ;; esac'
mock am 'printf "%s\n" "$*" >> "$T/am-calls"'
mock dpm 'printf "%s\n" "$*" >> "$T/dpm-calls"'
mock dumpsys 'printf "Current Device Policy Manager state:\n  Enabled Device Admins (User 0, provisioningState: 0):\n    dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver:\n"'
run_agent_sys
has "agent owner recovery: disables Stargate" "$(cat "$T/pm-calls")" "disable-user --user 0 cloud.shelly.stargate"
eq "agent owner recovery: removes device_owner_2.xml placeholder" "$([ -e "$T/sys/device_owner_2.xml" ] && echo yes || echo no)" no
eq "agent owner recovery: removes device_admins.xml placeholder" "$([ -e "$T/sys/device_admins.xml" ] && echo yes || echo no)" no
has "agent owner recovery: upgrades active-admin-only panel to Device Owner" "$(cat "$T/dpm-calls")" "set-device-owner dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver"
rm -rf "$T"

# Case 2 fallback: when set-device-owner fails, agent falls back to set-active-admin
fresh
mkdir -p "$T/sys" "$T/agent" "$T/pub" "$T/app" "$T/props" "$T/mods" "$T/adb" "$T/boot"
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<root />\n" > "$T/sys/device_owner_2.xml"
mock pm 'case "$1" in list) echo "package:dev.glassworks.shelly_xl" ;; esac'
mock am ':'
mock dpm 'printf "%s\n" "$*" >> "$T/dpm-calls"; [ "$1" = set-device-owner ] && exit 1; exit 0'
mock dumpsys 'echo "Current Device Policy Manager state:"'
run_agent_sys
has "agent owner fallback: tried set-device-owner" "$(cat "$T/dpm-calls")" "set-device-owner dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver"
has "agent owner fallback: fell back to set-active-admin" "$(cat "$T/dpm-calls")" "set-active-admin dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver"
rm -rf "$T"

# Case 1 (OTA bundle on pre-#1593 boot image): clears Stargate XML to empty placeholders for next reboot
fresh
mkdir -p "$T/sys/users/0" "$T/agent" "$T/pub" "$T/app" "$T/props" "$T/mods" "$T/adb" "$T/boot"
printf '<root><device-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/device_owner_2.xml"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/users/0/device_policies.xml"
mock pm 'case "$1" in list) echo "package:dev.glassworks.shelly_xl" ;; esac'
mock dpm 'printf "%s\n" "$*" >> "$T/dpm-calls"'
run_agent_sys
has "agent OTA owner clear: replaces device_owner_2.xml with empty root" "$(cat "$T/sys/device_owner_2.xml")" "<root />"
eq "agent OTA owner clear: removes device_policies.xml" "$([ -e "$T/sys/users/0/device_policies.xml" ] && echo yes || echo no)" no
eq "agent OTA owner clear: waits for next boot before running dpm" "$([ -f "$T/dpm-calls" ] && echo yes || echo no)" no
rm -rf "$T"

# Guard: agent never touches Stargate XML or runs dpm when Glassworks is absent or disabled (Undo fallback / overlays only)
fresh
mkdir -p "$T/sys" "$T/agent" "$T/pub" "$T/app" "$T/props" "$T/mods" "$T/adb" "$T/boot"
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<root />\n" > "$T/sys/device_owner_2.xml"
mock pm 'case "$1" in list) echo "package:dev.glassworks.shelly_xl.overlay.hotspotname" ;; esac'
mock dpm 'printf "%s\n" "$*" >> "$T/dpm-calls"'
run_agent_sys
eq "agent owner guard: leaves placeholder when Glassworks absent or disabled" "$([ -f "$T/sys/device_owner_2.xml" ] && echo yes || echo no)" yes
eq "agent owner guard: skips dpm when Glassworks absent or disabled" "$([ -f "$T/dpm-calls" ] && echo yes || echo no)" no
rm -rf "$T"

# Policy-only OTA + retry on failed dpm: marker persists across policy-only clear and failed grants until grant succeeds
fresh
mkdir -p "$T/sys/users/0" "$T/agent" "$T/pub" "$T/app" "$T/props" "$T/mods" "$T/adb" "$T/boot"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/users/0/device_policies.xml"
mock pm 'case "$1" in list) echo "package:dev.glassworks.shelly_xl" ;; esac'
mock am ':'
mock dpm 'printf "%s\n" "$*" >> "$T/dpm-calls"; exit 1'
mock dumpsys 'echo "Current Device Policy Manager state:"'
run_agent_sys
eq "agent policy-only OTA: removes device_policies.xml" "$([ -e "$T/sys/users/0/device_policies.xml" ] && echo yes || echo no)" no
eq "agent policy-only OTA: writes pending marker for next boot" "$([ -f "$T/agent/stargate_owner_pending" ] && echo yes || echo no)" yes
# Next boot: both dpm calls fail -> marker stays so a later boot retries
run_agent_sys
has "agent failed grant: attempted dpm recovery from marker" "$(cat "$T/dpm-calls")" "set-active-admin dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver"
eq "agent failed grant: keeps pending marker for retry" "$([ -f "$T/agent/stargate_owner_pending" ] && echo yes || echo no)" yes
# Subsequent boot: dpm succeeds -> marker cleared
rm -f "$T/dpm-calls"
mock dpm 'printf "%s\n" "$*" >> "$T/dpm-calls"; exit 0'
run_agent_sys
has "agent retry: grants Device Owner on next boot" "$(cat "$T/dpm-calls")" "set-device-owner dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver"
eq "agent retry: clears pending marker after grant succeeds" "$([ -e "$T/agent/stargate_owner_pending" ] && echo yes || echo no)" no
rm -rf "$T"

# Agent self-heal covers legacy/backup/profile owner files, JournaledFile .tmp, chattr/umount, unrelated admin preservation, and failed-delete handling
fresh
mkdir -p "$T/sys/users/0" "$T/agent" "$T/pub" "$T/app" "$T/props" "$T/mods" "$T/adb" "$T/boot"
printf '<root><device-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/device_owner.xml"
printf '<root><device-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/device_owner_2.xml.bak"
printf '<root><profile-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/users/0/profile_owner.xml"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/device_policies.xml"
printf '<policies><admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" /></policies>\n' > "$T/sys/device_policies.xml.tmp"
printf '<policies>\n  <admin name="cloud.shelly.stargate/.helpers.ShellyDeviceAdminReceiver" />\n  <admin name="com.other.mdm/.AdminReceiver" />\n</policies>\n' > "$T/sys/users/0/device_policies.xml"
mock pm 'case "$1" in list) echo "package:dev.glassworks.shelly_xl" ;; esac'
mock chattr 'printf "%s\n" "$*" >> "$T/chattr-calls"'
mock umount 'printf "%s\n" "$*" >> "$T/umount-calls"; exit 1'
run_agent_sys
eq "agent expanded OTA: removes device_owner.xml" "$([ -e "$T/sys/device_owner.xml" ] && echo yes || echo no)" no
eq "agent expanded OTA: removes device_owner_2.xml.bak" "$([ -e "$T/sys/device_owner_2.xml.bak" ] && echo yes || echo no)" no
eq "agent expanded OTA: removes profile_owner.xml" "$([ -e "$T/sys/users/0/profile_owner.xml" ] && echo yes || echo no)" no
eq "agent expanded OTA: removes Stargate /data/system/device_policies.xml" "$([ -e "$T/sys/device_policies.xml" ] && echo yes || echo no)" no
eq "agent expanded OTA: removes Stargate /data/system/device_policies.xml.tmp" "$([ -e "$T/sys/device_policies.xml.tmp" ] && echo yes || echo no)" no
eq "agent expanded OTA: preserves users/0/device_policies.xml with unrelated admin" "$([ -f "$T/sys/users/0/device_policies.xml" ] && echo yes || echo no)" yes
has "agent expanded OTA: calls chattr -i before removing" "$(cat "$T/chattr-calls")" "-i $T/sys/device_owner.xml"
has "agent expanded OTA: calls umount before removing" "$(cat "$T/umount-calls")" "$T/sys/device_owner.xml"
has "agent expanded OTA: seeds device_owner_2.xml placeholder" "$(cat "$T/sys/device_owner_2.xml")" "<root />"
# When removal fails, agent does NOT log cleared or write the pending marker
rm -f "$T/agent/stargate_owner_pending" "$T/sys/device_owner_2.xml" "$T/sys/device_admins.xml"
printf '<root><profile-owner package="cloud.shelly.stargate" /></root>\n' > "$T/sys/users/0/profile_owner.xml"
mock rm 'exit 1'
mock log 'printf "%s\n" "$*" >> "$T/agent-log"'
run_agent_sys
/bin/rm -f "$T/bin/rm"
has "agent failed clear: logs failure" "$(cat "$T/agent-log")" "failed to clear one or more Shelly Stargate owner files"
eq "agent failed clear: does not write pending marker" "$([ -e "$T/agent/stargate_owner_pending" ] && echo yes || echo no)" no
rm -rf "$T"

echo "# $PASS passed, $FAIL failed"
[ "$FAIL" = 0 ]
