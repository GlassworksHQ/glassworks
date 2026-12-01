#!/usr/bin/env bash
# The cases behind run.sh. Each case gets a fresh temp root with mocked commands on PATH; properties are files in
# $T/props (getprop/setprop), PackageManager's state is in $T/pm.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$HERE/.." && pwd)"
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
  # settings: "get secure bluetooth_address" from a file; "get global auto_time_zone" 0; puts are kept
  mock settings 'case "$1 $2 $3" in
    "get secure bluetooth_address") cat "$T/bt" 2>/dev/null ;;
    "get global auto_time_zone") echo 0 ;;
    put*) : ;;
  esac'
  # AlarmManager.setTimeZone: Android takes any id but "Bad/Zone"
  mock service 'z=$5; [ "$z" = Bad/Zone ] || printf "%s" "$z" > "$T/props/persist.sys.timezone"'
  mock cmd 'cat "$T/overlay-list" 2>/dev/null; exit 0'
  # stat -c %u|%s|%h <path> (BSD stat has no -c). The test's own files are the app's: uid 10999.
  mock stat 'f=$2; p=$3; python3 -c "import os,sys
s=os.lstat(sys.argv[2]); u=10999 if s.st_uid==os.getuid() else s.st_uid
print({\"%u\":u,\"%s\":s.st_size,\"%h\":s.st_nlink}[sys.argv[1]])" "$f" "$p"'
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
  GWA_APP_DATA="$T/data" GWA_PROC_NET="$T/net" GWA_ONCE=1 GWA_SLEEP=0 GWA_PORTAL_SLEEP=1 GWA_TZ_SLEEP=1 \
  GW_BUNDLE="${BUNDLE-}" GW_SOURCE="${SOURCE:-boot}" "$SH" "$ROOT_DIR/glassworks_agent.sh" >/dev/null 2>&1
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
eq "bluetooth: nothing published before Android knows the address" "$(ls "$T/pub")" ""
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
eq "bluetooth: a placeholder is never published" "$(ls "$T/pub")" ""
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
cp "$ROOT_DIR/glassworks_agent.sh" "$T/bootbin/glassworks_agent.sh"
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

# --- the update service ------------------------------------------------------------------------------------------
PKG=dev.glassworks.shelly_xl
update() {
  GWU_DATA="$T/data" GWU_STAGE="$T/stage/update" GWU_RESTART_WAIT=0 GW_BOOT="$T/none" "$SH" "$ROOT_DIR/glassworks_update.sh" >/dev/null 2>&1
  echo $?
}
fresh_update() {
  fresh
  mkdir -p "$T/data/files/update" "$T/stage"
  echo 10000 > "$T/pm/$PKG"; echo 10999 > "$T/pm-uid.$PKG"
  echo 1 > "$T/pm/com.example.other"
  printf 'apk bytes' > "$T/data/files/update/pending.apk"
}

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

# The service installs one package only: no input names another.
eq "update: the package is fixed in the script" "$(grep -c '^PKG=dev.glassworks.shelly_xl$' "$ROOT_DIR/glassworks_update.sh")" 1

echo "# $PASS passed, $FAIL failed"
[ "$FAIL" = 0 ]
