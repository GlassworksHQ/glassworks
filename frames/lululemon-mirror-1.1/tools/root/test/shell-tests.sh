#!/usr/bin/env bash
# Off-device shell tests for frames/lululemon-mirror-1.1/tools/root/.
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

mock() {
  printf '#!/bin/sh\n%s\n' "$2" > "$T/bin/$1"; chmod +x "$T/bin/$1"
}

fresh() {
  T=$(mktemp -d); export T
  mkdir -p "$T/bin" "$T/props" "$T/pm" "$T/mods" "$T/bundle" "$T/pub" "$T/agent" "$T/net" "$T/adb" "$T/boot"
  # Match Mirror 1.1's real Linux 5.4.47 kernel tables: ip_tables has nat, ip6_tables omits nat.
  printf 'security\nraw\nnat\nmangle\nfilter\n' > "$T/net/ip_tables_names"
  printf 'raw\nmangle\nfilter\n' > "$T/net/ip6_tables_names"

  mock getprop 'cat "$T/props/$1" 2>/dev/null; exit 0'
  mock setprop 'printf "%s" "$2" > "$T/props/$1"'
  mock log ':'
  mock chown ':'
  mock chcon ':'
  mock restorecon ':'
  mock am 'echo "$*" >> "$T/am-calls"'
  mock timeout 'shift; exec "$@"'
  mock pidof 'case "$1" in system_server) echo 100 ;; *) exit 1 ;; esac'
  mock ip ':'
  mock iptables ':'
  mock ip6tables 'echo "UNEXPECTED ip6tables $*" >> "$T/ip6-calls"; exit 1'
  mock iptables-save 'printf "*nat\n:PREROUTING ACCEPT [0:0]\nCOMMIT\n"'
  mock ip6tables-save 'echo "UNEXPECTED ip6tables-save" >> "$T/ip6-calls"; exit 1'
  mock iptables-restore 'cat >/dev/null'
  mock ip6tables-restore 'echo "UNEXPECTED ip6tables-restore" >> "$T/ip6-calls"; exit 1'
  mock settings 'case "$1 $2 $3" in
    "get secure bluetooth_address") cat "$T/bt" 2>/dev/null ;;
    "get global auto_time_zone") echo 0 ;;
    "get global adb_allowed_connection_time") cat "$T/adb-timeout" 2>/dev/null || echo 604800000 ;;
    "put global adb_allowed_connection_time") printf "%s" "$4" > "$T/adb-timeout" ;;
    put*) : ;;
  esac'
  mock service 'case "$2" in
    alarm) z=$5; [ "$z" = Bad/Zone ] || printf "%s" "$z" > "$T/props/persist.sys.timezone" ;;
    adb) printf "%s %s %s\n" "$3" "$5" "$7" >> "$T/adb-calls" ;;
  esac'
  mock logcat 'cat "$T/logcat" 2>/dev/null; sleep 1'
  mock dumpsys 'exit 0'
  mock pkill ':'
  mock resetprop 'printf "%s" "$2" > "$T/props/$1"'
  mock cmd 'cat "$T/overlay-list" 2>/dev/null; exit 0'
  mock stat 'f=$2; p=$3; python3 -c "import os,sys
s=os.lstat(sys.argv[2]); u=10999 if s.st_uid==os.getuid() else s.st_uid
m={\"%u\":u,\"%s\":s.st_size,\"%h\":s.st_nlink,\"%Y\":int(s.st_mtime),\"%Y:%s:%i\":f\"{int(s.st_mtime)}:{s.st_size}:{s.st_ino}\",\"%u:%g\":f\"{u}:{s.st_gid}\",\"%a\":oct(s.st_mode&0o777)[2:]}
print(m[sys.argv[1]])" "$f" "$p"'
  mock pm 'case "$1" in
    disable-user) echo "$4" >> "$T/pm-disabled"; echo "Package $4 new state: disabled-user" ;;
    list) want=""; for a in "$@"; do case "$a" in list|packages|-U|--show-versioncode) ;; *) want=$a ;; esac; done
          for f in "$T/pm"/*; do [ -f "$f" ] || continue; n=${f##*/}
            case "$n" in *"$want"*) echo "package:$n versionCode:$(cat "$f") uid:$(cat "$T/pm-uid.$n" 2>/dev/null || echo 10999)" ;; esac; done ;;
    *) echo "pm $*" >> "$T/pm-other" ;;
  esac'
  export PATH="$T/bin:$PATH"
}

agent() {
  GWA_DIR="$T/agent" GWA_PUB="$T/pub" GWA_MODULES="$T/mods" GWA_MAGISK_BB="$T/busybox" GWA_OV_LIVE="$T/live" \
  GWA_ELEVATOR_APK="${GWA_ELEVATOR_APK:-$T/vendor/priv-app/co.mirror.elevator/co.mirror.elevator.apk}" \
  GWA_APP_DATA="$T/data" GWA_PROC_NET="$T/net" GWA_ADB_KEYS="$T/adb/adb_keys" GWA_ADB_SETTLE=0 GWA_ADB_RETRY=1 \
  GWA_ONCE="${GWA_ONCE:-1}" GWA_SLEEP="${GWA_SLEEP:-0}" GWA_PORTAL_SLEEP=1 GWA_TZ_SLEEP=1 \
  GW_AGENT_LIB="$FRAME_AGENT_DIR/glassworks_agent_lib.sh" \
  GW_BOOT="${GW_BOOT:-$T/boot}" GW_BUNDLE="${BUNDLE-}" GW_SOURCE="${SOURCE:-boot}" "$SH" "$ROOT_DIR/glassworks_agent.sh" >/dev/null 2>&1
}

echo "# shell: $SH"

# 1. Baseline agent contract & IPv6-no-NAT safety
fresh
agent
eq "agent: reports contract version 1" "$(prop sys.glassworks.agent.version)" 1
eq "agent: reports boot source" "$(prop sys.glassworks.agent.source)" boot
eq "time zone: nothing chosen" "$(prop sys.glassworks.timezone.status)" "none: no time zone chosen"
eq "portal: off without hotspot" "$(prop sys.glassworks.portal.status)" off
eq "portal: never touches ip6tables when ip6_tables_names omits nat" "$(cat "$T/ip6-calls" 2>/dev/null || true)" ""
eq "overlays: no APK, no overlay module" "$(ls "$T/mods/glassworks_mirror11_overlays" 2>/dev/null || true)" ""
eq "hotspot name: android without overlay APK" "$(prop sys.glassworks.hotspot_name.status)" android
rm -rf "$T"

# 2. Time zone validation & rejection
fresh
setp persist.sys.timezone UTC; setp persist.glassworks.timezone America/Los_Angeles
agent
eq "time zone: applied" "$(prop persist.sys.timezone)" America/Los_Angeles
eq "time zone: status ok" "$(prop sys.glassworks.timezone.status)" "ok America/Los_Angeles"
setp persist.glassworks.timezone 'x;rm -rf /'
agent
has "time zone: injection refused" "$(prop sys.glassworks.timezone.status)" "error: "
eq "time zone: refused value not applied" "$(prop persist.sys.timezone)" America/Los_Angeles
rm -rf "$T"

# 3. Bluetooth placeholder guard
fresh
echo "02:00:00:00:00:00" > "$T/bt"
agent
eq "bluetooth: placeholder MAC never published" "$(ls "$T/pub/bluetooth-address" 2>/dev/null || true)" ""
rm -rf "$T"

# 4. Combined /product/overlay RRO staging from boot & undo
fresh
: > "$T/busybox"
printf 'FAKE_RRO_APK' > "$T/boot/hotspot-name.apk"
agent
eq "overlays: stages Magisk module under system/product/overlay" "$(cat "$T/mods/glassworks_mirror11_overlays/system/product/overlay/GlassworksHotspotName/GlassworksHotspotName.apk" 2>/dev/null || true)" "FAKE_RRO_APK"
has "overlays: reports staged pending restart" "$(prop sys.glassworks.hotspot_name.status)" "glassworks after a restart"
setp persist.glassworks.hotspot_name android
agent
eq "overlays: undo removes overlay module only" "$(ls "$T/mods/glassworks_mirror11_overlays" 2>/dev/null || true)" ""
eq "debloat: survives hotspot_name undo" "$([ -f "$T/mods/glassworks_mirror11_debloat/system/vendor/priv-app/co.mirror.elevator/.replace" ] && echo yes || echo no)" yes
rm -rf "$T"

# 5. ADB lockdown (ro.adb.secure=1, tcp:5555 closed, zero-expiry key timeout) & opt-in Network ADB (port 5556)
fresh
mkdir -p "$T/data/files/adb"
setp ro.adb.secure 0
setp service.adb.tcp.port 5555
GWA_UPTIME=100 GWA_BOOT_ID_VAL=m11-boot-1 GWA_NET_NOW=1800000000 agent
eq "adb: enforces ro.adb.secure=1" "$(prop ro.adb.secure)" 1
eq "adb: closes tcp:5555" "$(prop service.adb.tcp.port)" -1
eq "adb: disables 7-day key expiry" "$(cat "$T/adb-timeout" 2>/dev/null || true)" 0
eq "net adb: off by default on Mirror 1.1" "$(cat "$T/pub/adb-net")" "off 0 none 0 0"
printf 'm1 net-on 1800\n' > "$T/data/files/adb/request"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=m11-boot-1 GWA_NET_NOW=1800000000 agent
eq "net adb: Mirror 1.1 opens port 5556" "$(prop service.adb.tcp.port)" 5556
eq "net adb: Mirror 1.1 answered ok enabled" "$(cat "$T/pub/adb-result")" "m1 ok enabled 5556 1800"
GWA_UPTIME=1900 GWA_BOOT_ID_VAL=m11-boot-1 GWA_NET_NOW=1800001800 agent
eq "net adb: Mirror 1.1 expires lease and closes port" "$(prop service.adb.tcp.port)" -1
rm -rf "$T"

# 6. Mirror 1.1 init.rc uses u:r:magisk:s0 (not u:r:su:s0), disables RescueParty, and frame_firstboot_pre_adb
# disables background Mirror packages without killing com.mirror.launcher / co.mirror.elevator before Glassworks installs.
fresh
if grep -Ev '^[[:space:]]*#' "$ROOT_DIR/glassworks.rc" | grep -q 'u:r:su:s0'; then
  no "glassworks.rc: must use u:r:magisk:s0 (buildvariant=user refuses u:r:su:s0)"
else
  ok "glassworks.rc: uses u:r:magisk:s0 (no u:r:su:s0)"
fi
has "glassworks.rc: disables RescueParty" "$(cat "$ROOT_DIR/glassworks.rc")" "persist.sys.disable_rescue true"
"$SH" -c ". \"$ROOT_DIR/glassworks_frame.sh\"; log() { :; }; frame_firstboot_pre_adb"
eq "firstboot: disables 5 background Mirror packages" "$(wc -l < "$T/pm-disabled" | tr -d ' ')" 5
has "firstboot: disables com.mirror.watchdog" "$(cat "$T/pm-disabled")" "com.mirror.watchdog"
has "firstboot: disables co.mirror.otaupdater" "$(cat "$T/pm-disabled")" "co.mirror.otaupdater"
eq "firstboot: force-stops 5 background Mirror packages" "$(wc -l < "$T/am-calls" | tr -d ' ')" 5
rm -rf "$T"

# 7. SELinux Enforcing file-based request bridge ($APP_DATA/files/agent/*)
fresh
mkdir -p "$T/data/files/agent"
printf 'America/New_York\n' > "$T/data/files/agent/timezone"
printf 'requested\n' > "$T/data/files/agent/update"
printf 'requested\n' > "$T/data/files/agent/bundle"
ln -s /etc/passwd "$T/data/files/agent/reboot"
agent
eq "enforcing bridge: relays timezone request file" "$(prop persist.glassworks.timezone)" "America/New_York"
eq "enforcing bridge: relays app update request file" "$(prop sys.glassworks.update.status)" "requested"
eq "enforcing bridge: relays bundle request file" "$(prop sys.glassworks.bundle.status)" "requested"
eq "enforcing bridge: triggers ctl.start" "$(prop ctl.start)" "glassworks_bundle"
eq "enforcing bridge: refuses symlink request" "$(prop sys.powerctl)" ""
eq "enforcing bridge: unlinks processed timezone file" "$(ls "$T/data/files/agent/timezone" 2>/dev/null || true)" ""
rm -rf "$T"

# 8. Magisk systemless whiteout for persistent co.mirror.elevator
fresh
: > "$T/busybox"
mkdir -p "$T/vendor/priv-app/co.mirror.elevator"
: > "$T/vendor/priv-app/co.mirror.elevator/co.mirror.elevator.apk"
agent
DEBLOAT_MOD="$T/mods/glassworks_mirror11_debloat"
DEBLOAT_MARK="$DEBLOAT_MOD/system/vendor/priv-app/co.mirror.elevator/.replace"
has "debloat: writes module.prop" "$(cat "$DEBLOAT_MOD/module.prop" 2>/dev/null || true)" "id=glassworks_mirror11_debloat"
eq "debloat: creates 0-byte .replace marker" "$([ -f "$DEBLOAT_MARK" ] && [ ! -s "$DEBLOAT_MARK" ] && echo yes || echo no)" yes
eq "debloat: status reports pending restart while stock APK is still visible" "$(prop sys.glassworks.debloat.status)" "hidden after a restart"
INO1=$(stat -c %Y:%s:%i "$DEBLOAT_MOD")
rm -f "$T/vendor/priv-app/co.mirror.elevator/co.mirror.elevator.apk"
agent
INO2=$(stat -c %Y:%s:%i "$DEBLOAT_MOD")
eq "debloat: idempotent on re-run (same inode)" "$INO2" "$INO1"
eq "debloat: status reports hidden once stock APK is masked" "$(prop sys.glassworks.debloat.status)" "hidden"
# Preserves Magisk's disable mark if a damaged module is re-staged
: > "$DEBLOAT_MOD/disable"
rm -f "$DEBLOAT_MARK"
agent
eq "debloat: repairs missing .replace" "$([ -f "$DEBLOAT_MARK" ] && [ ! -s "$DEBLOAT_MARK" ] && echo yes || echo no)" yes
eq "debloat: preserves Magisk disable marker" "$([ -e "$DEBLOAT_MOD/disable" ] && echo yes || echo no)" yes
eq "debloat: status reports off after a restart when disabled while still mounted" "$(prop sys.glassworks.debloat.status)" "off after a restart"
# Refuses to stage unlabelled module under SELinux Enforcing
rm -rf "$DEBLOAT_MOD"
mock chcon 'exit 1'
mock getenforce 'echo Enforcing'
agent
eq "debloat: aborts when chcon fails under Enforcing" "$([ -e "$DEBLOAT_MOD" ] && echo yes || echo no)" no
has "debloat: status reports label error" "$(prop sys.glassworks.debloat.status)" "error: "
mock chcon ':'
# Escape-hatch opt-out removes the module cleanly (including live while agent is running)
agent
eq "debloat: re-stages once chcon succeeds" "$([ -f "$DEBLOAT_MARK" ] && echo yes || echo no)" yes
# Background loops sleep too, so write the prop by rename: a `>` rewrite truncates it first, and a getprop in between
# reads an empty value and stages the module again.
mock sleep 'printf keep > "$T/props/.mirror_elevator.$$" && mv -f "$T/props/.mirror_elevator.$$" "$T/props/persist.glassworks.mirror_elevator"'
GWA_ONCE=2 GWA_SLEEP=1 agent
eq "debloat: live persist.glassworks.mirror_elevator=keep removes module before reboot" "$([ -e "$DEBLOAT_MOD" ] && echo yes || echo no)" no
eq "debloat: status reports off after a restart on live opt-out" "$(prop sys.glassworks.debloat.status)" "off after a restart"
rm -rf "$T"

# 9. Debloat retries in the main loop when /data/adb/modules is absent at boot_completed
fresh
rmdir "$T/mods"
# Create $T/mods during the first loop's sleep (simulating Magisk finishing boot_complete mkdir)
mock sleep 'mkdir -p "$T/mods"'
GWA_ONCE=2 GWA_SLEEP=1 agent
eq "debloat: retries once /data/adb/modules appears" "$([ -f "$T/mods/glassworks_mirror11_debloat/system/vendor/priv-app/co.mirror.elevator/.replace" ] && echo yes || echo no)" yes
rm -rf "$T"

echo ""
echo "Mirror 1.1 root shell tests: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
