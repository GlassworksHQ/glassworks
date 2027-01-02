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
  mock setprop 'printf "%s" "$2" > "$T/props/$1"; echo "$1 $2" >> "$T/setprops"'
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
  mock stat 'l=lstat; case "$1" in *L*) l=stat ;; esac; f=$2; shift 2; exec python3 -c "import os,re,sys
rc=0
for p in sys.argv[2:]:
  try: s=os.$l(p)
  except OSError: rc=1; continue
  u=10999 if s.st_uid==os.getuid() else s.st_uid
  m=dict(n=p,u=u,g=s.st_gid,s=s.st_size,h=s.st_nlink,Y=int(s.st_mtime),i=s.st_ino,d=s.st_dev,a=oct(s.st_mode&0o777)[2:],y=s.st_mtime_ns,z=s.st_ctime_ns)
  print(re.sub(r\"%(.)\",lambda k:str(m[k[1]]),sys.argv[1]))
sys.exit(rc)" "$f" "$@"'
  # A bind mount as a hard link: both names are one file, as adbd and the agent see it. /dev/null as a symlink. $T/mounts
  # has a line per layer, its source first; umount takes the top one off and shows the next, in the end the stock file.
  # "shown" collects what adbd could read right after each mount and umount.
  printf 'STOCK\n' > "$T/stock"; cp "$T/stock" "$T/adb_keys"; : > "$T/mounts"
  mock layer 'rm -f "$2"; case "$1" in /dev/*) ln -s "$1" "$2"; exit ;; esac; ln "$1" "$2"; r=$?; cat "$2" >> "$T/shown"; exit $r'
  mock mount 'layer "$3" "$4" && echo "$3 $4 tmpfs rw 0 0" >> "$T/mounts"'
  mock umount 'grep -q " $1 " "$T/mounts" || exit 1
    sed "\$d" "$T/mounts" > "$T/mounts.new"; mv "$T/mounts.new" "$T/mounts"
    if [ -s "$T/mounts" ]; then read -r src _ <<E
$(tail -n 1 "$T/mounts")
E
    else src=$T/stock; fi; layer "$src" "$1"'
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
  GWA_APP_DATA="$T/data" GWA_PROC_NET="$T/net" GWA_ADB_KEYS="$T/adb/adb_keys" GWA_ADB_ROOT="$T/adb_keys" GWA_MOUNTS="$T/mounts" GWA_ADB_SETTLE=0 GWA_ADB_RETRY=1 \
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

# 10. The computers allowed over ADB are in /adb_keys too, the file adbd is known to read on a real Mirror 1.1
key() { python3 -c 'import base64,sys; print(base64.b64encode(b"\x40\x00\x00\x00" + bytes([int(sys.argv[1])])*520).decode(), sys.argv[2])' "$1" "$2"; }
fp() { "$SH" -c '. "'"$FRAME_AGENT_DIR"'/glassworks_agent_lib.sh"; adb_fp "$1"' x "$1"; }
KI=$(key 1 kiln@installer); KA=$(key 2 laptop@desk); KB=$(key 3 mac@sofa)
FI=$(fp "$KI"); FA=$(fp "$KA"); FB=$(fp "$KB")
root_keys() { sort "$T/adb_keys" 2>/dev/null; }
sorted() { printf '%s\n' "$@" | sort; }
boot_new() { # a start with this frame's own frame_boot, before the agent runs
  : > "$T/mounts"; rm -f "$T/adb_keys" "$T/boot/gw_adb_keys"; printf 'STOCK\n' > "$T/adb_keys"; mkdir -p "$T/root"; ln -sfn "$T/agent" "$T/root/agent"
  HERE="$T/boot" ROOT="$T/root" GW_ADB_KEYS="$T/adb/adb_keys" GW_ADB_ROOT="$T/adb_keys" \
    "$SH" -c '. "'"$ROOT_DIR"'/glassworks_frame.sh"; frame_boot'
}
boot_old() { # a start with the boot images up to 1.1.8: no mount once adb-revoked exists
  : > "$T/mounts"; rm -f "$T/adb_keys" "$T/boot/gw_adb_keys"; printf 'STOCK\n' > "$T/adb_keys"
  [ -f "$T/agent/adb-revoked" ] || { cp "$T/boot/glassworks_adb_keys" "$T/boot/gw_adb_keys"; "$T/bin/mount" -o bind "$T/boot/gw_adb_keys" "$T/adb_keys"; }
}
ask() { printf '%s.000 %s %s\n' "$(date +%s)" "$1" "$2" > "$T/agent/adb-asking"; }
request() { mkdir -p "$T/data/files/adb"; printf 'r1 %s %s\n' "$1" "$2" > "$T/data/files/adb/request"; agent; }
mirror() { fresh; printf '%s\n' "$KI" > "$T/boot/glassworks_adb_keys"; printf '%s\n' "$KI" "$KA" > "$T/adb/adb_keys"; mkdir -p "$T/data"; boot_new; }

mirror
eq "adb keys: after a boot only the installer's key is there" "$(root_keys)" "$KI"
agent
eq "adb keys: the agent adds the computers allowed before" "$(root_keys)" "$(sorted "$KI" "$KA")"
eq "adb keys: still the mounted file" "$(stat -c %i "$T/adb_keys")" "$(stat -c %i "$T/boot/gw_adb_keys")"
# What adbd's file holds at the moment the app gets its answer
mock chmod 'case "$2" in *.adb-result.tmp) sort "$T/adb_keys" > "$T/at-answer" ;; esac; PATH=/usr/bin:/bin exec chmod "$@"'
ask "$FB" "$KB"; request allow "$FB"
eq "adb keys: Allow is answered" "$(cat "$T/pub/adb-result")" "r1 ok allowed"
eq "adb keys: Allow puts the computer there" "$(root_keys)" "$(sorted "$KI" "$KA" "$KB")"
eq "adb keys: ...before it answers" "$(cat "$T/at-answer")" "$(sorted "$KI" "$KA" "$KB")"
request remove "$FA"
eq "adb keys: Remove is answered" "$(cat "$T/pub/adb-result")" "r1 ok removed"
eq "adb keys: Remove takes the computer out" "$(root_keys)" "$(sorted "$KI" "$KB")"
eq "adb keys: ...before it answers" "$(cat "$T/at-answer")" "$(sorted "$KI" "$KB")"
boot_new; agent
eq "adb keys: the same after a restart" "$(root_keys)" "$(sorted "$KI" "$KB")"
# Android keeps its own list and can write a removed key back
printf '%s\n' "$KA" >> "$T/adb/adb_keys"; agent
eq "adb keys: a removed computer Android writes back stays out" "$(root_keys)" "$(sorted "$KI" "$KB")"
eq "adb keys: ...and leaves Android's list, so any agent keeps it out" "$(sort "$T/adb/adb_keys")" "$(sorted "$KI" "$KB")"
ask "$FA" "$KA"; request allow "$FA"
eq "adb keys: allowed again, it's back" "$(root_keys)" "$(sorted "$KI" "$KA" "$KB")"
rm -rf "$T"

# A write that fails
mirror; agent
mock cmp 'exit 1'
request remove "$FA"
eq "adb keys: a failed write leaves no key behind" "$(root_keys)" ""
eq "adb keys: ...and the computer counts as removed" "$(cat "$T/pub/adb-result")" "r1 ok removed"
ask "$FB" "$KB"; request allow "$FB"
eq "adb keys: Allow says so when the key can't be passed on" "$(cat "$T/pub/adb-result")" "r1 error couldn't pass the key on to adb"
rm -f "$T/bin/cmp"; agent
eq "adb keys: the next good pass writes them again" "$(root_keys)" "$(sorted "$KI" "$KB")"
rm -rf "$T"

# A file that can't be emptied, or made: /adb_keys is covered, mounted before or not, until writing works again
stuck() { mock chmod ':'; /bin/chmod 0444 "$T/boot/gw_adb_keys"; }
unstuck() { rm -f "$T/bin/chmod"; /bin/chmod 0644 "$T/boot/gw_adb_keys"; }
if [ "$(id -u)" != 0 ]; then
  mirror; agent; stuck; request remove "$FA"
  eq "adb keys: can't be emptied, mounted: covered" "$(root_keys)" ""
  eq "adb keys: ...and the agent goes on" "$(cat "$T/pub/adb-result")" "r1 ok removed"
  agent; agent
  eq "adb keys: ...one cover, however many passes" "$(wc -l < "$T/mounts" | tr -d ' ')" 2
  unstuck; agent
  eq "adb keys: writing works again: the installer's key is back, the removed one isn't" "$(root_keys)" "$KI"
  eq "adb keys: ...on the mounted file" "$(stat -c %i "$T/adb_keys")" "$(stat -c %i "$T/boot/gw_adb_keys")"
  rm -rf "$T"

  # adb_auth off: not mounted, and the file still holds the key removed meanwhile
  mirror; agent; setp persist.glassworks.adb_auth off; agent; stuck; request remove "$FA"
  has "adb keys: the stale file still has the removed key (test setup)" "$(cat "$T/boot/gw_adb_keys")" "$KA"
  setp persist.glassworks.adb_auth ""; setp ctl.restart ""; : > "$T/shown"; agent
  eq "adb keys: can't be emptied, not mounted: covered" "$(root_keys)" ""
  eq "adb keys: ...from the first moment: the stale file is never mounted" "$(cat "$T/shown")" ""
  eq "adb keys: ...and adbd restarted, for who came in on the maker's key" "$(prop ctl.restart)" adbd
  unstuck; agent
  eq "adb keys: not mounted, writing works again" "$(root_keys)" "$KI"
  stuck; ask "$FB" "$KB"; request allow "$FB"; setp persist.glassworks.adb_auth off; agent
  eq "adb keys: adb_auth=off takes the cover away too" "$(root_keys)|$(cat "$T/mounts")" "STOCK|"
  rm -rf "$T"
fi
# It can't be made at all (a directory in its place), on an older boot image that didn't mount it
mirror; printf '%s\n' "$KA" > "$T/adb/adb_keys"; printf '%s\n' "$FI" > "$T/agent/adb-revoked"; boot_old; mkdir "$T/boot/gw_adb_keys"; agent
eq "adb keys: can't be made: covered, not the maker's" "$(root_keys)" ""
rmdir "$T/boot/gw_adb_keys"; agent
eq "adb keys: can be made again" "$(root_keys)" "$KA"
rm -rf "$T"

# The file is fine but can't be mounted, on an older boot image: one cover, one restart of adbd, and the stock file never
# shows again, however long it lasts
no_mount() { mock mount '[ "$3" = /dev/null ] || exit 1; layer "$3" "$4" && echo "$3 $4 tmpfs rw 0 0" >> "$T/mounts"'; }
mirror; setp ro.adb.secure 1; cp "$T/bin/mount" "$T/mount.good"
printf '%s\n' "$KA" > "$T/adb/adb_keys"; printf '%s\n' "$FI" > "$T/agent/adb-revoked"; boot_old
no_mount; : > "$T/shown"; : > "$T/setprops"
GWA_ONCE=20 agent
eq "adb keys: 20 passes without a mount: covered" "$(root_keys)|$(wc -l < "$T/mounts" | tr -d ' ')" "|1"
eq "adb keys: ...adbd restarted once" "$(grep -c '^ctl.restart adbd$' "$T/setprops")" 1
cp "$T/mount.good" "$T/bin/mount"; agent
eq "adb keys: ...and mounted once it can be" "$(root_keys)" "$KA"
eq "adb keys: ...with no other restart, the stock file never shown" "$(grep -c '^ctl.restart adbd$' "$T/setprops")|$(grep -c STOCK "$T/shown")" "1|0"
rm -rf "$T"

# Writing fails and works again 50 times, in one agent: the functions alone, in one shell
if [ "$(id -u)" != 0 ]; then
  for boot in boot_old boot_new; do
    mirror; printf '%s\n' "$KA" > "$T/adb/adb_keys"; printf '%s\n' "$FI" > "$T/agent/adb-revoked"; $boot; : > "$T/shown"
    sed -n '/^ADB_ROOT=/,/^tz_start$/p' "$ROOT_DIR/glassworks_agent.sh" | sed '$d' > "$T/adb-part.sh"
    /usr/bin/stat -c %i / >/dev/null 2>&1 && rm -f "$T/bin/stat"   # GNU's own is faster than the mock, and enough here
    export KA
    rounds=$(BOOT="$T/boot" DIR="$T/agent" PUB_DIR="$T/pub" APP_DATA="$T/data" GWA_ADB_KEYS="$T/adb/adb_keys" GWA_ADB_ROOT="$T/adb_keys" \
      GWA_MOUNTS="$T/mounts" "$SH" -c '. "$1"; . "$2"
        most=0; good=0; n=0
        while [ $n -lt 50 ]; do
          mkdir "$T/away"; mv "$ADB_RAM" "$T/away/" 2>/dev/null; mkdir "$ADB_RAM"; mirror11_adb_sync force
          l=$(wc -l < "$T/mounts"); [ "$l" -gt $most ] && most=$((l + 0))
          rmdir "$ADB_RAM"; mv "$T/away/gw_adb_keys" "$ADB_RAM" 2>/dev/null; rmdir "$T/away"; mirror11_adb_sync force
          l=$(wc -l < "$T/mounts"); [ "$l" -gt $most ] && most=$((l + 0))
          [ "$(cat "$ADB_ROOT")" = "$KA" ] && good=$((good + 1)); n=$((n + 1))
        done
        echo "$good $most"' x "$FRAME_AGENT_DIR/glassworks_agent_lib.sh" "$T/adb-part.sh" 2>/dev/null)
    eq "adb keys, $boot: right after each of 50 rounds" "${rounds% *}" 50
    eq "adb keys, $boot: ...with 3 layers at the most" "$([ "${rounds#* }" -le 3 ] && echo yes || echo "${rounds#* }")" yes
    eq "adb keys, $boot: ...the stock file never shown" "$(grep -c STOCK "$T/shown")" 0
    rm -rf "$T"
  done
fi

# A name that isn't plain ASCII: the computer gets in all the same, listed by its key alone
mirror; printf '%s José@PC\n' "${KB%% *}" >> "$T/adb/adb_keys"; agent
eq "adb keys: a computer named José@PC is there too" "$(root_keys)" "$(sorted "$KI" "$KA" "${KB%% *}")"
rm -rf "$T"

# Allowed once
mirror; ask "$FB" "$KB"; request once "$FB"
eq "adb keys: Once is answered" "$(cat "$T/pub/adb-result")" "r1 ok once"
eq "adb keys: a computer allowed once isn't there" "$(root_keys)" "$(sorted "$KI" "$KA")"
rm -rf "$T"

# Half-written files, ours and Android's
mirror; agent
printf '%s\n%.300s' "$KI" "$KA" > "$T/boot/gw_adb_keys"; agent
eq "adb keys: a half-written file is written again" "$(root_keys)" "$(sorted "$KI" "$KA")"
printf '%s\n%s\n%.300s' "$KI" "$KA" "$KB" > "$T/adb/adb_keys"; agent
eq "adb keys: half a key in Android's file is left out" "$(root_keys)" "$(sorted "$KI" "$KA")"
rm "$T/adb/adb_keys"; mkdir "$T/adb/adb_keys"; agent
eq "adb keys: Android's file unreadable: the installer's key alone" "$(root_keys)" "$KI"
rm -rf "$T"

# The mount is missing
mirror; "$T/bin/umount" "$T/adb_keys"; rm -f "$T/boot/gw_adb_keys"; agent
eq "adb keys: a missing mount is made" "$(root_keys)" "$(sorted "$KI" "$KA")"
"$T/bin/umount" "$T/adb_keys"; echo OTHER > "$T/other"; "$T/bin/mount" -o bind "$T/other" "$T/adb_keys"; agent
eq "adb keys: another mount there is left alone" "$(root_keys)" "OTHER"
"$T/bin/mount" -o bind "$T/boot/gw_adb_keys" "$T/adb_keys"; "$T/bin/mount" -o bind /dev/null "$T/adb_keys"
setp persist.glassworks.adb_auth off; agent
eq "adb keys: adb_auth=off takes our layers off, down to another mount" "$(root_keys)" "OTHER"
"$T/bin/mount" -o bind /dev/zero "$T/adb_keys"; agent; setp persist.glassworks.adb_auth ""; agent
eq "adb keys: another device there isn't our cover: left alone" "$(tail -n 1 "$T/mounts" | cut -d' ' -f1)" /dev/zero
rm -rf "$T"
fresh; agent
eq "adb keys: no keys: an empty file over the maker's" "$(root_keys)|$(cat "$T/mounts")" "|$T/boot/gw_adb_keys $T/adb_keys tmpfs rw 0 0"
rm -rf "$T"

# The installer's key removed, on boot images before and after this change, with a restart between each step. The stock
# file (STOCK here, the maker's key) must not show at any point once the agent has run.
for boot in boot_old boot_new; do
  # removed before the update
  mirror; printf '%s\n' "$KA" > "$T/adb/adb_keys"; printf '%s\n' "$FI" > "$T/agent/adb-revoked"; $boot
  if [ $boot = boot_new ]; then eq "adb keys, $boot: removed before: empty until the agent runs" "$(root_keys)" ""; fi
  agent
  eq "adb keys, $boot: removed before the update: the others alone" "$(root_keys)" "$KA"
  eq "adb keys, $boot: ...on the mounted file" "$(stat -c %i "$T/adb_keys")" "$(stat -c %i "$T/boot/gw_adb_keys")"
  if [ $boot = boot_old ]; then eq "adb keys, $boot: ...and adbd restarted, for who came in on the maker's key" "$(prop ctl.restart)" adbd; fi
  ask "$FI" "$KI"; request allow "$FI"
  eq "adb keys, $boot: allowed again: back" "$(root_keys)" "$(sorted "$KI" "$KA")"
  $boot; agent
  eq "adb keys, $boot: allowed again: there after a restart" "$(root_keys)" "$(sorted "$KI" "$KA")"
  rm -rf "$T"

  # removed after the update, next to two computers of which one goes
  mirror; $boot; agent; ask "$FB" "$KB"; request allow "$FB"
  $boot; agent
  eq "adb keys, $boot: two computers after a restart" "$(root_keys)" "$(sorted "$KI" "$KA" "$KB")"
  setp ctl.restart ""; request remove "$FI"
  eq "adb keys, $boot: the installer's key goes, the others stay" "$(root_keys)" "$(sorted "$KA" "$KB")"
  eq "adb keys, $boot: ...and its connection ends" "$(prop ctl.restart)" adbd
  $boot; agent
  eq "adb keys, $boot: the same after a restart" "$(root_keys)" "$(sorted "$KA" "$KB")"
  printf '%s\n' "$KI" >> "$T/adb/adb_keys"; agent
  eq "adb keys, $boot: Android writes it back: out of both" "$(root_keys)|$(sort "$T/adb/adb_keys")" "$(sorted "$KA" "$KB")|$(sorted "$KA" "$KB")"
  request remove "$FA"
  eq "adb keys, $boot: one of the two removed" "$(root_keys)" "$KB"
  $boot; agent
  eq "adb keys, $boot: ...after a restart too" "$(root_keys)" "$KB"
  request remove "$FB"
  eq "adb keys, $boot: nobody left: empty, not the maker's" "$(root_keys)" ""
  $boot; agent
  eq "adb keys, $boot: nobody left, after a restart" "$(root_keys)" ""
  ask "$FI" "$KI"; request allow "$FI"; $boot; agent
  eq "adb keys, $boot: the installer's key allowed again" "$(root_keys)" "$KI"
  rm -rf "$T"
done
# firstboot put the removed installer key back for a new install (no app yet): Android's list keeps it
mirror; printf '%s\n' "$FI" > "$T/agent/adb-revoked"; rm -rf "$T/data"; agent
eq "adb keys: no app: a new install's key stays in Android's list" "$(sort "$T/adb/adb_keys")" "$(sorted "$KI" "$KA")"
rm -rf "$T"

mirror; setp persist.glassworks.adb_auth off; agent; agent
eq "adb keys: adb_auth=off: unmounted, and stays so" "$(root_keys)" "STOCK"
boot_new
eq "adb keys: adb_auth=off: not mounted at the next start" "$(root_keys)" "STOCK"
setp persist.glassworks.adb_auth ""; agent
eq "adb keys: adb_auth on again: mounted again" "$(root_keys)" "$(sorted "$KI" "$KA")"
rm -rf "$T"

echo ""
echo "Mirror 1.1 root shell tests: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
