#!/usr/bin/env bash
# Shared off-device tests for frame-agent/ under a POSIX/mksh shell.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
FA_DIR="$(cd "$HERE/.." && pwd)"
SH=${SH:-sh}
PASS=0; FAIL=0

ok() { PASS=$((PASS + 1)); echo "ok   $*"; }
no() { FAIL=$((FAIL + 1)); echo "FAIL $*"; }
eq() { if [ "$2" = "$3" ]; then ok "$1"; else no "$1: expected '$3', got '$2'"; fi; }
has() { case "$2" in *"$3"*) ok "$1" ;; *) no "$1: '$2' lacks '$3'" ;; esac; }

prop() { cat "$T/props/$1" 2>/dev/null || true; }
setp() { printf '%s' "$2" > "$T/props/$1"; }
mock() { printf '#!/bin/sh\n%s\n' "$2" > "$T/bin/$1"; chmod +x "$T/bin/$1"; }

fresh() {
  T=$(mktemp -d); export T
  mkdir -p "$T/bin" "$T/props" "$T/pm" "$T/mods" "$T/bundle" "$T/pub" "$T/agent" "$T/boot" "$T/net" "$T/run"
  mock getprop 'cat "$T/props/$1" 2>/dev/null; exit 0'
  mock setprop 'printf "%s" "$2" > "$T/props/$1"; printf "%s=%s\n" "$1" "$2" >> "$T/setprop.log"'
  mock log ':'
  mock chown ':'
  mock chcon ':'
  mock restorecon ':'
  mock am ':'
  mock mount 'echo "$*" >> "$T/mounts"'
  mock svc 'echo "$*" >> "$T/svc.log"'
  mock timeout 'shift; exec "$@"'
  mock pidof 'case "$1" in system_server) echo 100 ;; hostapd) [ -f "$T/hostapd" ] && echo 200 || exit 1 ;; *) exit 1 ;; esac'
  mock ip 'cat "$T/ip.out" 2>/dev/null; exit 0'
  mock iptables 'echo "v4 $*" >> "$T/ipt.log"'
  mock ip6tables 'echo "v6 $*" >> "$T/ipt.log"'
  mock iptables-save 'cat "$T/ipt4.nat" 2>/dev/null || printf "*nat\n:PREROUTING ACCEPT [0:0]\nCOMMIT\n"'
  mock ip6tables-save 'if [ -f "$T/no-ip6-nat" ]; then exit 1; fi; cat "$T/ipt6.nat" 2>/dev/null || printf "*nat\n:PREROUTING ACCEPT [0:0]\nCOMMIT\n"'
  mock iptables-restore 'cat > "$T/ipt4.last"'
  mock ip6tables-restore 'if [ -f "$T/no-ip6-nat" ]; then exit 1; fi; cat > "$T/ipt6.last"'
  mock resetprop 'printf "%s" "$2" > "$T/props/$1"; printf "%s=%s\n" "$1" "$2" >> "$T/resetprop.log"'
  mock cmd 'cat "$T/overlay-list" 2>/dev/null; exit 0'
  mock logcat 'cat "$T/logcat" 2>/dev/null; sleep 1'
  mock dumpsys 'exit 0'
  mock pkill ':'
  mock settings 'printf "%s\n" "$*" >> "$T/settings.log"; case "$1 $2 $3" in
    "get secure bluetooth_address") cat "$T/bt" 2>/dev/null ;;
    "get global auto_time_zone") echo 0 ;;
    "get global wifi_on") cat "$T/wifi_on" 2>/dev/null || echo 0 ;;
    "get global adb_allowed_connection_time") cat "$T/adb-timeout" 2>/dev/null || echo 604800000 ;;
    "put global adb_allowed_connection_time") printf "%s" "$4" > "$T/adb-timeout" ;;
    put*) : ;;
  esac'
  mock service 'case "$2" in
    alarm) z=$5; [ "$z" = Bad/Zone ] || printf "%s" "$z" > "$T/props/persist.sys.timezone" ;;
    adb) printf "%s %s %s\n" "$3" "$5" "$7" >> "$T/adb-calls" ;;
  esac'
  # stat -c supporting both root (0) for $T/root-owned/* and app uid (10999) for everything else
  mock stat 'f=$2; p=$3; python3 -c "import os,sys
p=sys.argv[2]; s=os.lstat(p)
u=0 if p.startswith(os.environ[\"T\"]+\"/root-owned\") else (10999 if s.st_uid==os.getuid() else s.st_uid)
m={\"%u\":u,\"%s\":s.st_size,\"%h\":s.st_nlink,\"%Y\":int(s.st_mtime),\"%Y:%s:%i\":f\"{int(s.st_mtime)}:{s.st_size}:{s.st_ino}\",\"%u:%g\":f\"{u}:{s.st_gid}\",\"%a\":oct(s.st_mode&0o777)[2:]}
print(m[sys.argv[1]])" "$f" "$p"'
  mock pm 'case "$1" in
    path) [ -f "$T/pm/$2" ] && echo "package:/data/app/$2/base.apk" || exit 1 ;;
    list) want=""; for a in "$@"; do case "$a" in list|packages|-U|--show-versioncode) ;; *) want=$a ;; esac; done
          for f in "$T/pm"/*; do [ -f "$f" ] || continue; n=${f##*/}
            case "$n" in *"$want"*) echo "package:$n versionCode:$(cat "$f") uid:$(cat "$T/pm-uid.$n" 2>/dev/null || echo 10999)" ;; esac; done ;;
    install) cat > "$T/installed.apk"; if [ -f "$T/pm-fail" ]; then echo "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]"; exit 1; fi
             v=$(cat "$T/pm/com.example.panel"); echo $((v + ${PM_BUMP:-1})) > "$T/pm/com.example.panel"
             [ -f "$T/pm-sneak" ] && echo 1 > "$T/pm/com.example.sneak"; echo Success ;;
    uninstall) rm -f "$T/pm/$2"; echo Success ;;
  esac'
  export PATH="$T/bin:$PATH"
}

write_frame_conf() {
  cat > "$T/boot/glassworks_frame.sh" <<EOF
FRAME_ID=test-frame
BOOT_FRAME_VERSION=0.2.0
PKG=com.example.panel
ACTIVITY=\$PKG/.MainActivity
ANIM_DEFAULT=$T/stock-anim.zip
LONG_SLOTS="agent extra"
ONESHOT_SLOTS="firstboot update"
LOADER_ADB_SECURE=${1:-0}
FIRSTBOOT_OLD_MARK=${2:-}
FIRSTBOOT_REAUTH_ADB=${3:-0}
FIRSTBOOT_USB_BOUNCE=${4:-0}
FIRSTBOOT_REPLACE_MTP=${5:-0}
EOF
}

echo "# shell: $SH"

# --- 1. glassworks_loader.sh ---------------------------------------------------------------------
fresh
cp "$FA_DIR/glassworks_loader.sh" "$T/boot/"
GW_KMSG="$T/kmsg" "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
eq "loader: exits 2 without glassworks_frame.sh" "$?" 2

write_frame_conf 1
printf 'stock' > "$T/stock-anim.zip"
printf 'boot-anim' > "$T/boot/glassworks_bootanimation.zip"
printf 'QAAAAtestkey1 installer@host\n' > "$T/boot/glassworks_adb_keys"
GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_PUB="$T/root-owned/pub" \
  GW_ADB_KEYS="$T/adb/adb_keys" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
eq "loader boot: sets ro.glassworks.frame.id" "$(prop ro.glassworks.frame.id)" test-frame
eq "loader boot: sets ro.glassworks.frame.version" "$(prop ro.glassworks.frame.version)" 0.2.0
eq "loader boot: publishes frame-bundle state" "$(cat "$T/root-owned/pub/frame-bundle")" "none - 0 -"
has "loader boot: mounts boot animation over ANIM_DEFAULT" "$(cat "$T/mounts")" "$T/boot/glassworks_bootanimation.zip $T/stock-anim.zip"
eq "loader boot: LOADER_ADB_SECURE=1 seeds installer key" "$(cat "$T/adb/adb_keys")" "QAAAAtestkey1 installer@host"
eq "loader boot: LOADER_ADB_SECURE=1 enforces ro.adb.secure=1" "$(prop ro.adb.secure)" 1

# LOADER_ADB_SECURE respects persist.glassworks.adb_auth=off
rm -f "$T/props/ro.adb.secure" "$T/adb/adb_keys"
setp persist.glassworks.adb_auth off
GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_PUB="$T/root-owned/pub" \
  GW_ADB_KEYS="$T/adb/adb_keys" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
eq "loader boot: adb_auth=off skips resetprop" "$(prop ro.adb.secure)" ""

# optional frame_boot() hook runs at post-fs-data
printf 'frame_boot() { setprop test.frame_boot ran; }\n' >> "$T/boot/glassworks_frame.sh"
GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_PUB="$T/root-owned/pub" \
  GW_ADB_KEYS="$T/adb/adb_keys" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" boot >/dev/null 2>&1
eq "loader boot: runs frame_boot hook" "$(prop test.frame_boot)" ran

# slot validation
printf '#!/bin/sh\nsetprop test.slot "${GW_SOURCE}|${GW_BOOT}"\n' > "$T/boot/glassworks_extra.sh"
GW_SH="$SH" GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" run extra >/dev/null 2>&1
eq "loader run: dispatches custom LONG_SLOTS entry" "$(prop test.slot)" "boot|$T/boot"
GW_SH="$SH" GW_ROOT="$T/root-owned/gw" GW_RUN="$T/root-owned/run" GW_KMSG="$T/kmsg" \
  "$SH" "$T/boot/glassworks_loader.sh" run bogus >/dev/null 2>&1
eq "loader run: rejects unknown slot" "$?" 2
rm -rf "$T"

# --- 2. glassworks_update.sh ---------------------------------------------------------------------
fresh
write_frame_conf
mkdir -p "$T/data/files/update" "$T/stage"
echo 100 > "$T/pm/com.example.panel"; echo 10999 > "$T/pm-uid.com.example.panel"
printf 'apk-payload' > "$T/data/files/update/pending.apk"

GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/boot" \
  "$SH" "$FA_DIR/glassworks_update.sh" >/dev/null 2>&1
eq "update: installs using boot glassworks_frame.sh" "$?" 0
eq "update: status reports updated versionCode" "$(prop sys.glassworks.update.status)" "ok: com.example.panel 100 -> 101"

# Works from signed bundle's services/frame.sh even when boot dir lacks glassworks_frame.sh (existing boot images)
mkdir -p "$T/signed-bundle/services"
cp "$T/boot/glassworks_frame.sh" "$T/signed-bundle/services/frame.sh"
GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/empty-boot" GW_BUNDLE="$T/signed-bundle" \
  "$SH" "$FA_DIR/glassworks_update.sh" >/dev/null 2>&1
eq "update: reads services/frame.sh from signed bundle" "$?" 0
eq "update: versionCode bumped via bundle config" "$(prop sys.glassworks.update.status)" "ok: com.example.panel 101 -> 102"

# Refuses when no frame config exists
GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/empty-boot" \
  "$SH" "$FA_DIR/glassworks_update.sh" >/dev/null 2>&1
eq "update: fails closed without frame config" "$?" 1
eq "update: reports missing frame config" "$(prop sys.glassworks.update.status)" "error: missing frame config"

# GW_DEV=1 prefers sibling glassworks_frame.sh over bundle and boot configs
mkdir -p "$T/dev-dir"
cp "$FA_DIR/glassworks_update.sh" "$T/dev-dir/update.sh"
cat > "$T/dev-dir/glassworks_frame.sh" <<'EOF'
PKG=com.example.devpanel
ACTIVITY=$PKG/.MainActivity
EOF
GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_DEV=1 GW_BOOT="$T/boot" GW_BUNDLE="$T/signed-bundle" \
  "$SH" "$T/dev-dir/update.sh" >/dev/null 2>&1
eq "update (GW_DEV=1): prefers sibling glassworks_frame.sh over bundle/boot" "$(prop sys.glassworks.update.status)" "error: com.example.devpanel is not installed"
rm -rf "$T"

# --- 3. glassworks_firstboot.sh ------------------------------------------------------------------
fresh
write_frame_conf 0 "$T/old/.firstboot-done" 0 0
printf 'QAAAAfirstbootkey host@test\n' > "$T/boot/glassworks_adb_keys"
mkdir -p "$T/old"; touch "$T/old/.firstboot-done"
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot: skips when FIRSTBOOT_OLD_MARK exists" "$(cat "$T/settings.log" 2>/dev/null || true)" ""

rm -f "$T/old/.firstboot-done"
setp persist.sys.usb.config mtp
cat >> "$T/boot/glassworks_frame.sh" <<'EOF'
frame_firstboot_pre_adb() { echo "hook-reauth0" > "$T/pre-adb-hook"; }
EOF
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot: authorizes installer key" "$(cat "$T/adb/adb_keys")" "QAAAAfirstbootkey host@test"
eq "firstboot (replace_mtp=0): preserves mtp as mtp,adb" "$(prop persist.sys.usb.config)" "mtp,adb"
eq "firstboot (reauth=0): runs frame_firstboot_pre_adb on first boot when app missing" "$(cat "$T/pre-adb-hook")" hook-reauth0
has "firstboot: enables adb_enabled" "$(cat "$T/settings.log")" "put global adb_enabled 1"
has "firstboot: turns Wi-Fi on" "$(cat "$T/svc.log")" "wifi enable"
eq "firstboot: writes .firstboot-done" "$(test -f "$T/fb/.firstboot-done" && echo yes)" yes

: > "$T/settings.log"; rm -f "$T/pre-adb-hook"
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot (reauth=0): runs only once" "$(cat "$T/settings.log")" ""
eq "firstboot (reauth=0): does not re-run hook on subsequent boots" "$(test -e "$T/pre-adb-hook" && echo yes || echo no)" no
rm -rf "$T"

# Re-auth mode with frame_firstboot_pre_adb hook, FIRSTBOOT_REPLACE_MTP=1, and USB bounce
fresh
write_frame_conf 0 "" 1 1 1
cat >> "$T/boot/glassworks_frame.sh" <<'EOF'
frame_firstboot_pre_adb() { echo "hook-ran" > "$T/pre-adb-hook"; }
EOF
printf 'QAAAAkeyA host@test\n' > "$T/boot/glassworks_adb_keys"
setp persist.sys.usb.config mtp
setp sys.usb.config mtp
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot (reauth=1): calls frame_firstboot_pre_adb when app missing" "$(cat "$T/pre-adb-hook")" hook-ran
eq "firstboot (reauth=1): replaces mtp with adb" "$(prop persist.sys.usb.config)" adb
has "firstboot (usb bounce): bounces sys.usb.config through none" "$(cat "$T/setprop.log")" "sys.usb.config=none"
eq "firstboot (usb bounce): sets sys.usb.config to adb" "$(prop sys.usb.config)" adb

# Once app is installed and key hash matches, subsequent boots leave adb_enabled alone
echo 1 > "$T/pm/com.example.panel"
: > "$T/settings.log"; rm -f "$T/pre-adb-hook"
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
eq "firstboot (reauth=1): skips when app installed and key unchanged" "$(cat "$T/settings.log")" ""
eq "firstboot (reauth=1): does not run pre_adb hook when app installed" "$(test -e "$T/pre-adb-hook" && echo yes || echo no)" no

# New installer key in boot image triggers re-authorization
printf 'QAAAAkeyB other@test\n' > "$T/boot/glassworks_adb_keys"
GW_BOOT="$T/boot" GWF_ROOT="$T/fb" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$FA_DIR/glassworks_firstboot.sh" >/dev/null 2>&1
has "firstboot (reauth=1): new boot key is added" "$(cat "$T/adb/adb_keys")" "QAAAAkeyB other@test"

# GW_DEV=1 prefers sibling glassworks_frame.sh over bundle/boot
mkdir -p "$T/dev-fb" "$T/signed-bundle/services"
cp "$FA_DIR/glassworks_firstboot.sh" "$T/dev-fb/firstboot.sh"
cp "$T/boot/glassworks_frame.sh" "$T/signed-bundle/services/frame.sh"
cat > "$T/dev-fb/glassworks_frame.sh" <<EOF
FIRSTBOOT_OLD_MARK=$T/dev-old-mark
EOF
touch "$T/dev-old-mark"
: > "$T/settings.log"
GW_DEV=1 GW_BOOT="$T/boot" GW_BUNDLE="$T/signed-bundle" GWF_ROOT="$T/fb2" GWF_ADB_KEYS="$T/adb/adb_keys" GWF_KMSG="$T/kmsg" \
  "$SH" "$T/dev-fb/firstboot.sh" >/dev/null 2>&1
eq "firstboot (GW_DEV=1): prefers sibling glassworks_frame.sh over bundle/boot" "$(cat "$T/settings.log")" ""
rm -rf "$T"

# --- 4. glassworks_agent_lib.sh ------------------------------------------------------------------
# 4a. Common helpers, time zone (adopt + off modes), Bluetooth address
fresh
"$SH" -c '
  CONTRACT=3; SOURCE="bundle 1.2.3"; DIR="$T/agent"; PUB_DIR="$T/pub"; APP_DATA="$T/data"; BOOT="$T/boot"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  gw_prepare_dir
  gw_announce_agent
  setp test.long "$(printf "%0100d" 0)"
  echo "ip4=$(hex_ip4 012BA8C0) net=$(ip4_net 192.168.43.1 24) ip6=$(ip6_canon 2001:db8::1)" > "$T/helpers.out"
'
eq "agent_lib: gw_announce_agent sets version" "$(prop sys.glassworks.agent.version)" 3
eq "agent_lib: gw_announce_agent sets source" "$(prop sys.glassworks.agent.source)" "bundle 1.2.3"
longv=$(prop test.long)
eq "agent_lib: setp truncates >91 bytes with ..." "${#longv}" 91
eq "agent_lib: address helpers" "$(cat "$T/helpers.out")" "ip4=192.168.43.1 net=192.168.43.0 ip6=2001:db8:0:0:0:0:0:1"

# Time zone: adopt mode vs explicit mode
setp persist.sys.timezone Antarctica/Casey
"$SH" -c '
  DIR="$T/agent"; TZ_ADOPT=1; TZ_ADOPT_SKIP=Antarctica/Casey; TZ_OFF_AS_NONE=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  tz_check
'
eq "tz (adopt=1): skips vendor default" "$(prop persist.glassworks.timezone)" ""
eq "tz (adopt=1): reports none" "$(prop sys.glassworks.timezone.status)" "none: no time zone chosen"

setp persist.sys.timezone America/New_York
"$SH" -c '
  DIR="$T/agent"; TZ_ADOPT=1; TZ_ADOPT_SKIP=Antarctica/Casey; TZ_OFF_AS_NONE=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  tz_check
'
eq "tz (adopt=1): adopts real zone" "$(prop persist.glassworks.timezone)" America/New_York
eq "tz (adopt=1): status ok" "$(prop sys.glassworks.timezone.status)" "ok America/New_York"

setp persist.glassworks.timezone "(off)"
"$SH" -c '
  DIR="$T/agent"; TZ_OFF_AS_NONE=1
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  tz_check
'
eq "tz (off_as_none=1): (off) -> none: off" "$(prop sys.glassworks.timezone.status)" "none: off"

"$SH" -c '
  DIR="$T/agent"; TZ_OFF_AS_NONE=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  tz_check
'
eq "tz (off_as_none=0): (off) -> error for legacy S1 contract" "$(prop sys.glassworks.timezone.status)" "error: '(off)' is not a time zone id"
rm -rf "$T"

# 4b. Captive portal: portal_has_nat6 auto-detection via $PROC_NET/ip6_tables_names
fresh
printf 'filter\nmangle\nraw\n' > "$T/net/ip6_tables_names"
touch "$T/no-ip6-nat"
"$SH" -c '
  DIR="$T/agent"; GWA_PROC_NET="$T/net"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  echo "$(portal_families)" > "$T/fam.out"
  portal_check
'
eq "portal: detects missing ip6tables nat from ip6_tables_names" "$(cat "$T/fam.out")" 4
eq "portal (no ip6 nat): portal_check succeeds with off" "$(prop sys.glassworks.portal.status)" off

printf 'filter\nnat\n' > "$T/net/ip6_tables_names"
rm -f "$T/no-ip6-nat"
"$SH" -c '
  DIR="$T/agent"; GWA_PROC_NET="$T/net"
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  echo "$(portal_families)" > "$T/fam.out"
'
eq "portal: includes family 6 when ip6_tables_names lists nat" "$(cat "$T/fam.out")" "4 6"
rm -rf "$T"

# 4c. RRO overlays: custom partition dir (/vendor/overlay), multi-overlay + in-place atomic APK swap
fresh
: > "$T/busybox"
printf 'HN-V1' > "$T/bundle/hotspot-name.apk"
printf 'EX-V1' > "$T/bundle/extra-ui.apk"
"$SH" -c '
  DIR="$T/agent"; RBUNDLE="$T/bundle"; BOOT="$T/boot"
  GWA_MODULES="$T/mods"; GWA_MAGISK_BB="$T/busybox"; GWA_OV_LIVE="$T/live"
  OV_MOD_ID=test_overlays; OV_PART_DIR=system/vendor/overlay
  OV_ENTRIES="hotspot-name.apk:TestHotspot extra-ui.apk:TestExtra"
  HN_PKG=com.example.overlay.hotspot; HN_OVERLAY_NAME=TestHotspot
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  ov_apply
'
M="$T/mods/test_overlays"
eq "overlays: installs hotspot overlay under custom OV_PART_DIR" "$(cat "$M/system/vendor/overlay/TestHotspot/TestHotspot.apk")" HN-V1
eq "overlays: installs extra overlay under custom OV_PART_DIR" "$(cat "$M/system/vendor/overlay/TestExtra/TestExtra.apk")" EX-V1
eq "overlays: reports glassworks after a restart" "$(prop sys.glassworks.hotspot_name.status)" "glassworks after a restart"

# Updating bytes with same overlay set swaps APK in place (preserving module dir inode)
ino1=$(python3 -c 'import os,sys; print(os.stat(sys.argv[1]).st_ino)' "$M")
printf 'HN-V2' > "$T/bundle/hotspot-name.apk"
"$SH" -c '
  DIR="$T/agent"; RBUNDLE="$T/bundle"; BOOT="$T/boot"
  GWA_MODULES="$T/mods"; GWA_MAGISK_BB="$T/busybox"; GWA_OV_LIVE="$T/live"
  OV_MOD_ID=test_overlays; OV_PART_DIR=system/vendor/overlay
  OV_ENTRIES="hotspot-name.apk:TestHotspot extra-ui.apk:TestExtra"
  HN_PKG=com.example.overlay.hotspot; HN_OVERLAY_NAME=TestHotspot
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  ov_apply
'
ino2=$(python3 -c 'import os,sys; print(os.stat(sys.argv[1]).st_ino)' "$M")
eq "overlays: in-place update writes new APK" "$(cat "$M/system/vendor/overlay/TestHotspot/TestHotspot.apk")" HN-V2
eq "overlays: in-place update keeps module dir inode" "$ino2" "$ino1"

# OV_ALLOW_BOOT=0 ignores boot-image APKs; OV_ALLOW_BOOT=1 uses them
printf 'HN-BOOT' > "$T/boot/hotspot-name.apk"
"$SH" -c '
  DIR="$T/agent"; RBUNDLE=""; BOOT="$T/boot"
  GWA_MODULES="$T/mods"; GWA_MAGISK_BB="$T/busybox"; GWA_OV_LIVE="$T/live"
  OV_MOD_ID=test_overlays; OV_PART_DIR=system/vendor/overlay
  OV_ENTRIES="hotspot-name.apk:TestHotspot"
  OV_ALLOW_BOOT=0; HN_PKG=com.example.overlay.hotspot; HN_OVERLAY_NAME=TestHotspot
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  ov_apply
'
eq "overlays: OV_ALLOW_BOOT=0 ignores boot APK and removes module" "$(test -e "$M" && echo exists || echo gone)" gone
rm -rf "$T"

# 4d. take_app_file: pure-shell fallback vs APP_FILE_REQUIRE_VERIFY=1
fresh
mkdir -p "$T/data/files/sub"
printf 'hello' > "$T/data/files/sub/req"
"$SH" -c '
  DIR="$T/agent"; APP_DATA="$T/data"; VERIFY="$T/missing_verify"; APP_FILE_REQUIRE_VERIFY=1
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  take_app_file sub/req max:32 "$T/agent/out"; echo "$?|$WHY" > "$T/take.out"
'
eq "take_app_file: APP_FILE_REQUIRE_VERIFY=1 fails without verifier" "$(cat "$T/take.out")" "2|no glassworks_verify in the boot image"

"$SH" -c '
  DIR="$T/agent"; APP_DATA="$T/data"; VERIFY="$T/missing_verify"; APP_FILE_REQUIRE_VERIFY=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  take_app_file sub/req max:32 "$T/agent/out" move; echo "$?" > "$T/take.rc"
'
eq "take_app_file: fallback copies valid app file" "$(cat "$T/take.rc")|$(cat "$T/agent/out")" "0|hello"
eq "take_app_file: fallback move deletes source" "$(test -e "$T/data/files/sub/req" && echo exists || echo gone)" gone

ln -s /etc/hosts "$T/data/files/sub/req"
"$SH" -c '
  DIR="$T/agent"; APP_DATA="$T/data"; VERIFY="$T/missing_verify"; APP_FILE_REQUIRE_VERIFY=0
  . "'"$FA_DIR"'/glassworks_agent_lib.sh"
  take_app_file sub/req max:32 "$T/agent/out"; echo "$?|$WHY" > "$T/take.out"
'
eq "take_app_file: fallback refuses symlink" "$(cat "$T/take.out")" "2|req refused: symlink"
rm -rf "$T"

echo "# $PASS passed, $FAIL failed"
[ "$FAIL" = 0 ]
