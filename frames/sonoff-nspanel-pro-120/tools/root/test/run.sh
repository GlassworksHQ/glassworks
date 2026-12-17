#!/usr/bin/env bash
# Exercise the real loader and time-zone library with mock Android commands.
set -euo pipefail
# GW_TEST_SCRIPTS=<dir>: take the scripts under test from Kiln's assembled boot overlay (overlay.d/sbin, written by
# kiln/apps/kiln/test/frame-updates-contract.test.ts with GW_BOOT_OVERLAY_OUT) instead of the source tree, as CI's root
# job does: a script the boot image lacks then fails here, as it would on a fresh install.
here=$(cd "$(dirname "$0")/.." && pwd)
repo=$(cd "$here/../../../.." && pwd)
scripts=${GW_TEST_SCRIPTS:-$here} shared=${GW_TEST_SCRIPTS:-$repo/frame-agent}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export GW_SH=${SH:-$(command -v mksh || command -v dash || command -v sh)}
export GW_ROOT="$tmp/root" GW_RUN="$tmp/run" GW_PUB="$tmp/pub" GW_KMSG="$tmp/kmsg"
export GWA_ONCE=1 STATE="$tmp/state" GWA_DIR="$tmp/root/agent" GWA_PUB="$tmp/pub"
export GWA_MODULES="$tmp/mods" GWA_MAGISK_BB="$tmp/busybox" GWA_OV_LIVE="$tmp/live" GWA_HN_LIVE_LIST="$tmp/overlays.list"
mkdir "$STATE" "$GWA_MODULES" "$GWA_OV_LIVE"
cp "$shared"/glassworks_{loader,agent_lib}.sh "$scripts"/glassworks_{frame,agent,radio,firstboot}.sh "$tmp/"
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
printf '%s\n' "$*" >> "$STATE/settings.log"
case "$*" in
  'get global adb_enabled') getprop test.enabled ;;
  'put global adb_enabled 1') echo enabled >> "$STATE/actions"; setprop test.enabled 1 ;;
  'get global auto_time_zone') echo 0 ;;
  'get secure bluetooth_address') cat "$STATE/bt" 2>/dev/null || true ;;
  put*) exit 0 ;;
  *) exit 1 ;;
esac
MOCK
cat > "$tmp/service" <<'MOCK'
#!/bin/sh
case "$2" in
  alarm)
    [ "$1 $2 $3 $4" = "call alarm 3 s16" ] || exit 1
    echo "$5" >> "$STATE/requests"
    setprop persist.sys.timezone "$5" ;;
  usb)
    printf '%s %s %s\n' "$3" "$5" "$7" >> "$STATE/usb-adb-calls" ;;
  *) exit 1 ;;
esac
MOCK
printf '#!/bin/sh\nexit 0\n' > "$tmp/log"
printf '#!/bin/sh\nexit 0\n' > "$tmp/chown"
printf '#!/bin/sh\nexit 0\n' > "$tmp/chcon"
printf '#!/bin/sh\nexit 0\n' > "$tmp/restorecon"
printf '#!/bin/sh\nshift; exec "$@"\n' > "$tmp/timeout"
printf '#!/bin/sh\n[ "$1" = system_server ] && echo 100 || exit 1\n' > "$tmp/pidof"
cat > "$tmp/stat" <<'MOCK'
#!/bin/sh
f=$2; p=$3
python3 -c 'import os,sys
s=os.lstat(sys.argv[2]); u=10999 if s.st_uid==os.getuid() else s.st_uid
m={"%u":u,"%s":s.st_size,"%h":s.st_nlink,"%Y":int(s.st_mtime),"%Y:%s:%i":f"{int(s.st_mtime)}:{s.st_size}:{s.st_ino}","%u:%g":f"{u}:{s.st_gid}","%a":oct(s.st_mode&0o777)[2:]}
print(m[sys.argv[1]])' "$f" "$p"
MOCK
cat > "$tmp/logcat" <<'MOCK'
#!/bin/sh
printf '%s\n' "$*" >> "$STATE/logcat.args"
cat "$STATE/logcat" 2>/dev/null || true
sleep 1
MOCK
cat > "$tmp/dumpsys" <<'MOCK'
#!/bin/sh
case "$1" in
  power) echo "  mWakefulness=Awake" ;;
  window) cat "$STATE/focus" 2>/dev/null || true ;;
esac
MOCK
cat > "$tmp/input" <<'MOCK'
#!/bin/sh
printf '%s\n' "$*" >> "$STATE/input.log"
MOCK
printf '#!/bin/sh\nprintf "*nat\\n:PREROUTING ACCEPT [0:0]\\nCOMMIT\\n"\n' > "$tmp/iptables-save"
cp "$tmp/iptables-save" "$tmp/ip6tables-save"
printf '#!/bin/sh\ncat >/dev/null\n' > "$tmp/iptables-restore"
cp "$tmp/iptables-restore" "$tmp/ip6tables-restore"
for noop in pkill ip iptables ip6tables; do cp "$tmp/log" "$tmp/$noop"; done
chmod +x "$tmp"/{log,chown,chcon,restorecon,timeout,pidof,stat,getprop,setprop,service,settings,logcat,dumpsys,input,iptables-save,ip6tables-save,iptables-restore,ip6tables-restore,pkill,ip,iptables,ip6tables}
export PATH="$tmp:$PATH"
loader() { "$GW_SH" "$tmp/glassworks_loader.sh" "$@"; }
agent() { loader run agent; }
if agent; then echo 'ran without the frame stamp'; exit 1; fi
if loader run bogus; then echo 'ran a slot the frame config does not declare'; exit 1; fi
# the update slot is declared (glassworks_frame.sh ONESHOT_SLOTS), so the loader no longer refuses it as unknown
grep -qx 'ONESHOT_SLOTS="firstboot update"' "$tmp/glassworks_frame.sh"
# ...and the real loader runs it: a stand-in update script records how the loader started it
printf '#!/bin/sh\necho "$GW_SOURCE" > "$STATE/update-ran"\n' > "$tmp/glassworks_update.sh"
loader run update
test "$(cat "$STATE/update-ran")" = boot
rm "$tmp/glassworks_update.sh"
# the config the loader and the shared scripts source: frame 0.5.1 (verifier and keyring), the slots, ADB enforced
( . "$tmp/glassworks_frame.sh"
  test "$FRAME_ID $BOOT_FRAME_VERSION" = 'sonoff-nspanel-pro-120 0.5.1'
  test "$LONG_SLOTS|$ONESHOT_SLOTS|$LOADER_ADB_SECURE" = 'agent|firstboot update|1' )
setprop ro.glassworks.frame.id sonoff-nspanel-pro-120
agent
test "$(getprop sys.glassworks.agent.version)" = 2
test "$(getprop sys.glassworks.agent.source)" = boot
test "$(getprop sys.glassworks.timezone.status)" = 'none: no time zone chosen'
test "$(getprop sys.glassworks.radio.status)" = 'ok off'
test "$(getprop sys.glassworks.adb.auth)" = 'on after a restart'
setprop service.adb.tcp.port 5555
agent
test "$(getprop service.adb.tcp.port)" = -1
test "$(getprop ctl.restart)" = adbd
setprop service.adb.tcp.port ''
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
cat > "$tmp/pm" <<'MOCK'
#!/bin/sh
[ "$1 $2" = "list packages" ] || exit 1
getprop test.packages
MOCK
chmod +x "$tmp/pm"
export GWF_ADB_KEYS="$STATE/approved"
setprop ro.product.version NSPanel120P_3.7.0
setprop sys.boot_completed 1
setprop ro.secure 1
setprop ro.adb.secure 1
setprop service.adb.tcp.port -1
setprop test.enabled 0
refused() { if loader run firstboot; then echo "unexpected firstboot success"; exit 1; fi; }
refused
echo simulated-installer > "$tmp/glassworks_adb_keys"
echo unrelated > "$GWF_ADB_KEYS"
refused
cat "$tmp/glassworks_adb_keys" >> "$GWF_ADB_KEYS"
setprop ro.adb.secure 0
refused
setprop ro.adb.secure 1
setprop service.adb.tcp.port 5555
refused
setprop service.adb.tcp.port -1
mkdir -p "$GW_ROOT/agent"
touch "$GW_ROOT/agent/adb-revoked"
refused
rm "$GW_ROOT/agent/adb-revoked"
test ! -e "$STATE/actions"
printf '#!/bin/sh\nexit 0\n' > "$tmp/sleep"
chmod +x "$tmp/sleep"
setprop sys.usb.state mtp
refused
setprop sys.usb.state mtp,adb
refused
setprop init.svc.adbd running
# No firmware revision is pinned: any 120 revision passes, the 86 does not (as the app checks).
setprop ro.product.version NSPanel120P_4.2.0
loader run firstboot
setprop ro.product.version NSPanel86P_3.7.0
refused
setprop ro.product.version NSPanel120P_3.7.0
loader run firstboot
loader run firstboot
setprop test.packages package:dev.glassworks.nspanel_pro_120
setprop test.enabled 0
loader run firstboot
test "$(getprop test.enabled)" = 0
test "$(cat "$STATE/actions")" = enabled
test "$(wc -l < "$GWF_ADB_KEYS")" -eq 2
# hotspot-name: the boot image's overlay goes flat into the module's system/vendor/overlay (Android 8.1's idmap scan
# reads only that level), and zygote's overlays.list says whether it's on
printf '#!/bin/sh\nexit 0\n' > "$tmp/chown"; cp "$tmp/chown" "$tmp/chcon"; chmod +x "$tmp/chown" "$tmp/chcon"
: > "$GWA_MAGISK_BB"
test "$(getprop sys.glassworks.hotspot_name.status)" = android
printf 'HN' > "$tmp/hotspot-name.apk"
agent
mod="$GWA_MODULES/glassworks_nspanel_overlays"
test "$(ls -A "$mod/system/vendor/overlay")" = GlassworksHotspotName.apk
test "$(cat "$mod/system/vendor/overlay/GlassworksHotspotName.apk")" = HN
grep -qx 'id=glassworks_nspanel_overlays' "$mod/module.prop"
test "$(getprop sys.glassworks.hotspot_name.status)" = 'glassworks after a restart'
# mounted but not applied (no overlays.list line): still off
cp "$tmp/hotspot-name.apk" "$GWA_OV_LIVE/GlassworksHotspotName.apk"
agent
test "$(getprop sys.glassworks.hotspot_name.status)" = 'glassworks after a restart'
printf '%s\n' "$GWA_OV_LIVE/framework-res__auto_generated_rro.apk /data/resource-cache/vendor@overlay@framework-res__auto_generated_rro.apk@idmap" \
  "$GWA_OV_LIVE/GlassworksHotspotName.apk /data/resource-cache/vendor@overlay@GlassworksHotspotName.apk@idmap" > "$GWA_HN_LIVE_LIST"
agent
test "$(getprop sys.glassworks.hotspot_name.status)" = glassworks
# a changed overlay is swapped in place
printf 'HN2' > "$tmp/hotspot-name.apk"
agent
test "$(cat "$mod/system/vendor/overlay/GlassworksHotspotName.apk")" = HN2
# the undo: the module goes, Android's own name from the next restart
setprop persist.glassworks.hotspot_name android
agent
test ! -e "$mod"
test "$(getprop sys.glassworks.hotspot_name.status)" = 'android after a restart'
# Android 8.1 ADB key approval (UsbDebuggingManager + IUsbManager tx 17) & Network ADB (port 5556)
rm -f "$tmp/sleep" "$STATE/usb-adb-calls" "$STATE/logcat.args" "$STATE/input.log" "$STATE/settings.log"
mkdir -p "$tmp/appdata/files/adb" "$tmp/adb"
export GWA_APP_DATA="$tmp/appdata" GWA_ADB_KEYS="$tmp/adb/adb_keys" GWA_ADB_SETTLE=0 GWA_ADB_RETRY=1
K0="$(python3 -c 'import base64; print(base64.b64encode(b"\x40\x00\x00\x00" + bytes((i+3)%256 for i in range(512)) + b"\x01\x02\x03\x04\x05\x06\x07\x08").decode())') kiln@nspanel"
K1="$(python3 -c 'import base64; print(base64.b64encode(b"\x40\x00\x00\x00" + bytes(range(256))*2 + b"\x01\x02\x03\x04\x05\x06\x07\x08").decode())') laptop@nspanel"
K2="$(python3 -c 'import base64; print(base64.b64encode(b"\x40\x00\x00\x00" + bytes((i+1)%256 for i in range(512)) + b"\x01\x02\x03\x04\x05\x06\x07\x08").decode())') guest@nspanel"
F0="$(python3 -c 'import base64,hashlib,sys; h=hashlib.md5(base64.b64decode(sys.argv[1])).hexdigest().upper(); print(":".join(h[i:i+2] for i in range(0,32,2)))' "${K0%% *}")"
F1="$(python3 -c 'import base64,hashlib,sys; h=hashlib.md5(base64.b64decode(sys.argv[1])).hexdigest().upper(); print(":".join(h[i:i+2] for i in range(0,32,2)))' "${K1%% *}")"
F2="$(python3 -c 'import base64,hashlib,sys; h=hashlib.md5(base64.b64decode(sys.argv[1])).hexdigest().upper(); print(":".join(h[i:i+2] for i in range(0,32,2)))' "${K2%% *}")"
printf '%s\n' "$K0" > "$tmp/glassworks_adb_keys"
setprop ro.adb.secure 1
# Run real agent loop (adb_start): watches UsbDebuggingManager:D, skips adb_allowed_connection_time, restores installer key
NOW=$(date +%s)
printf '%s.123   100   101 D UsbDebuggingManager: Received public key: %s\n' "$NOW" "$K1" > "$STATE/logcat"
GWA_ONCE="" GWA_LOOPS=2 GWA_SLEEP=1 GWA_UPTIME=100 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800000000 agent
test "$(getprop sys.glassworks.adb.status)" = ok
grep -q -- '-s UsbDebuggingManager:D' "$STATE/logcat.args"
! grep -q 'adb_allowed_connection_time' "$STATE/settings.log" 2>/dev/null
grep -qxF "$K0" "$GWA_ADB_KEYS"
grep -qF "installer $F0 $K0" "$GWA_PUB/adb-keys"
grep -q "$F1 $K1" "$GWA_PUB/adb-asking"
# Allow always: IUsbManager.allowUsbDebugging (tx 17, always=1), writes adb_keys, dismisses UsbDebuggingActivity
printf '  mCurrentFocus=Window{1234 u0 com.android.systemui/com.android.systemui.usb.UsbDebuggingActivity}\n' > "$STATE/focus"
printf 'ns1 allow %s\n' "$F1" > "$GWA_APP_DATA/files/adb/request"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800000000 agent
test "$(cat "$GWA_PUB/adb-result")" = "ns1 ok allowed"
grep -qxF "17 1 $K1" "$STATE/usb-adb-calls"
grep -qxF "$K1" "$GWA_ADB_KEYS"
grep -qxF 'keyevent 4' "$STATE/input.log"
# Allow once: IUsbManager.allowUsbDebugging (tx 17, always=0), does not write adb_keys, dismisses dialog
: > "$STATE/usb-adb-calls"; : > "$STATE/input.log"
printf '%s.456   100   101 D UsbDebuggingManager: Received public key: %s\n' "$NOW" "$K2" > "$STATE/logcat"
GWA_ONCE="" GWA_LOOPS=2 GWA_SLEEP=1 GWA_UPTIME=100 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800000000 agent
grep -q "$F2 $K2" "$GWA_PUB/adb-asking"
printf 'ns1b once %s\n' "$F2" > "$GWA_APP_DATA/files/adb/request"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800000000 agent
test "$(cat "$GWA_PUB/adb-result")" = "ns1b ok once"
grep -qxF "17 0 $K2" "$STATE/usb-adb-calls"
! grep -qxF "$K2" "$GWA_ADB_KEYS"
grep -qxF 'keyevent 4' "$STATE/input.log"
# Remove installer key: removed from adb_keys and stays revoked across adb_restore
printf 'ns1c remove %s\n' "$F0" > "$GWA_APP_DATA/files/adb/request"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800000000 agent
test "$(cat "$GWA_PUB/adb-result")" = "ns1c ok removed"
! grep -qxF "$K0" "$GWA_ADB_KEYS"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800000000 agent
! grep -qxF "$K0" "$GWA_ADB_KEYS"
# Network ADB enable (30m) -> port 5556 -> expiry -> disable
printf 'ns2 net-on 1800\n' > "$GWA_APP_DATA/files/adb/request"
GWA_UPTIME=100 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800000000 agent
test "$(cat "$GWA_PUB/adb-result")" = "ns2 ok enabled 5556 1800"
test "$(getprop service.adb.tcp.port)" = 5556
GWA_UPTIME=1900 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800001800 agent
test "$(getprop service.adb.tcp.port)" = -1
# Network ADB forever -> explicit net-off
printf 'ns2b net-on 0\n' > "$GWA_APP_DATA/files/adb/request"
GWA_UPTIME=1950 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800001850 agent
test "$(cat "$GWA_PUB/adb-result")" = "ns2b ok enabled 5556 0"
test "$(getprop service.adb.tcp.port)" = 5556
printf 'ns2c net-off\n' > "$GWA_APP_DATA/files/adb/request"
GWA_UPTIME=1960 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800001860 agent
test "$(cat "$GWA_PUB/adb-result")" = "ns2c ok disabled"
test "$(getprop service.adb.tcp.port)" = -1
# Refused when ro.adb.secure=0
setprop ro.adb.secure 0
printf 'ns3 net-on 1800\n' > "$GWA_APP_DATA/files/adb/request"
GWA_UPTIME=2000 GWA_BOOT_ID_VAL=ns-1 GWA_NET_NOW=1800001900 agent
case "$(cat "$GWA_PUB/adb-result")" in "ns3 error insecure:"*) ;; *) echo "expected insecure refusal, got: $(cat "$GWA_PUB/adb-result")"; exit 1 ;; esac
test "$(getprop service.adb.tcp.port)" = -1
# SONOFF's app: kept stopped while Glassworks is HOME (it downloads SONOFF's firmware updates by itself), its
# downloaded update packages removed; left alone when Glassworks isn't HOME or persist.glassworks.vendor_app=running.
# daemonsu (unprompted root for any app on stock) ends once init's rootservice is done.
cat > "$tmp/cmd" <<'MOCK'
#!/bin/sh
case "$*" in
  *" -p dev.glassworks.nspanel_pro_120") cat "$STATE/installed" 2>/dev/null; exit ;;
  "package set-home-activity "*)
    echo "$3" >> "$STATE/attempts"
    [ -e "$STATE/refuse" ] || echo "$3" > "$STATE/home"
    exit 0 ;;
esac
if [ -e "$STATE/cycle" ]; then
  echo pass >> "$STATE/cycle"
  case $(wc -l < "$STATE/cycle" | tr -d ' ') in
    3) test ! -e "$GWA_VA_OTA/retry.tmp" && touch "$STATE/retried"; setprop persist.glassworks.vendor_app running; touch "$GWA_VA_OTA/new.zip" ;;
    4) setprop persist.glassworks.vendor_app '' ;;
  esac
fi
cat "$STATE/home" 2>/dev/null
MOCK
cat > "$tmp/am" <<'MOCK'
#!/bin/sh
echo "$*" >> "$STATE/am.log"
[ "$1" = start ] && exit 0
[ "$1" = force-stop ] || exit 1
[ -f "$STATE/app.pid" ] && kill "$(cat "$STATE/app.pid")" 2>/dev/null
exit 0
MOCK
printf '#!/bin/sh\necho $$ > "$STATE/app.pid"\nwhile :; do sleep 1; done\n' > "$tmp/com.eWeLinkControlPanel"
printf '#!/bin/sh\necho $$ > "$STATE/su.pid"\nwhile :; do sleep 1; done\n' > "$tmp/daemonsu"
chmod +x "$tmp/cmd" "$tmp/am" "$tmp/com.eWeLinkControlPanel" "$tmp/daemonsu"
export GWA_VA_OTA="$tmp/ota" GWR_HOST_BIN="$tmp/no-zgateway"
mkdir -p "$GWA_VA_OTA"; : > "$GWA_VA_OTA/app_4.11.0.apk"; : > "$GWA_VA_OTA/rom_4.10.0.zip"; : > "$GWA_VA_OTA/keep.json"
app_up() { sh "$tmp/com.eWeLinkControlPanel" & for _ in 1 2 3 4 5 6 7 8 9 10; do [ -s "$STATE/app.pid" ] && return 0; sleep 0.1; done; }
app_alive() { kill -0 "$(cat "$STATE/app.pid")" 2>/dev/null; }
rm -f "$STATE/app.pid"; app_up
echo 'com.eWeLinkControlPanel/com.coolkit.nspanelpro.ui.activity.MainActivity' > "$STATE/home"
agent
test "$(getprop sys.glassworks.vendor_app.status)" = "running: Glassworks isn't the home screen"
app_alive
test ! -e "$STATE/am.log"
test -e "$GWA_VA_OTA/app_4.11.0.apk"
test ! -e "$STATE/attempts"
export GWA_HOME_HOLD="$STATE/hold"
echo 'dev.glassworks.nspanel_pro_120/dev.glassworks.nspanel120.Launcher' > "$STATE/installed"
touch "$GWA_HOME_HOLD"
agent
app_alive
test ! -e "$STATE/attempts"
rm "$GWA_HOME_HOLD"
# A silently refused change must never stop the only working launcher.
touch "$STATE/refuse"
agent
test -s "$STATE/attempts"
test ! -e "$STATE/am.log"
app_alive
rm "$STATE/refuse"
echo android/com.android.internal.app.ResolverActivity > "$STATE/home"
echo "  mCurrentFocus=Window{1234 u0 $(cat "$STATE/installed")}" > "$STATE/focus"
agent
cmp "$STATE/home" "$STATE/installed"
grep -qx 'start -a android.intent.action.MAIN -c android.intent.category.HOME' "$STATE/am.log"
test "$(getprop sys.glassworks.vendor_app.status)" = stopped
grep -qx 'force-stop com.eWeLinkControlPanel' "$STATE/am.log"
sleep 0.3; ! app_alive
test ! -e "$GWA_VA_OTA/app_4.11.0.apk"; test ! -e "$GWA_VA_OTA/rom_4.10.0.zip"; test -e "$GWA_VA_OTA/keep.json"
# On 4.x a second stop can leave a finishing SONOFF activity above the resumed launcher.
rm -f "$STATE/app.pid" "$STATE/am.log"
cat > "$STATE/focus" <<'MOCK'
  mCurrentFocus=null
  mFocusedApp=AppWindowToken{ActivityRecord{u0 com.eWeLinkControlPanel/.MainActivity STOPPING finishing=true visible=true}}
MOCK
# A second pass with no new stop must not start HOME again, even if focus is still null.
GWA_ONCE="" GWA_LOOPS=2 GWA_SLEEP=1 agent
test "$(cat "$STATE/am.log")" = "$(printf '%s\n' 'force-stop com.eWeLinkControlPanel' 'start -a android.intent.action.MAIN -c android.intent.category.HOME')"
touch "$GWA_HOME_HOLD"
: > "$STATE/am.log"
agent
test "$(cat "$STATE/am.log")" = 'force-stop com.eWeLinkControlPanel'
rm "$GWA_HOME_HOLD"
echo '  mCurrentFocus=Window{1234 u0 com.eWeLinkControlPanel/.MainActivity EXITING}' > "$STATE/focus"
: > "$STATE/am.log"
agent
test "$(cat "$STATE/am.log")" = "$(printf '%s\n' 'force-stop com.eWeLinkControlPanel' 'start -a android.intent.action.MAIN -c android.intent.category.HOME')"
echo '  mCurrentFocus=Window{1234 u0 com.android.settings/.Settings}' > "$STATE/focus"
: > "$STATE/am.log"
agent
test "$(cat "$STATE/am.log")" = 'force-stop com.eWeLinkControlPanel'
echo "  mCurrentFocus=Window{1234 u0 $(cat "$STATE/installed")}" > "$STATE/focus"
: > "$STATE/am.log"
agent
test "$(cat "$STATE/am.log")" = 'force-stop com.eWeLinkControlPanel'
# No visible process. Fail one removal and retry it on the next pass without another force-stop.
rm "$STATE/am.log"
touch "$GWA_VA_OTA/retry.tmp"
cat > "$tmp/rm" <<'MOCK'
#!/bin/sh
if [ "$2" = "$GWA_VA_OTA/retry.tmp" ] && mkdir "$STATE/failed-once" 2>/dev/null; then exit 1; fi
exec /bin/rm "$@"
MOCK
chmod +x "$tmp/rm"
touch "$STATE/cycle"
GWA_ONCE="" GWA_LOOPS=4 GWA_SLEEP=1 agent
test -d "$STATE/failed-once"
test -e "$STATE/retried"
test ! -e "$GWA_VA_OTA/retry.tmp"
test ! -e "$GWA_VA_OTA/new.zip"
test "$(grep -cx 'force-stop com.eWeLinkControlPanel' "$STATE/am.log")" = 2
rm "$tmp/rm" "$STATE/cycle"
setprop persist.glassworks.vendor_app running
rm -f "$STATE/app.pid" "$STATE/am.log"; app_up
agent
test "$(getprop sys.glassworks.vendor_app.status)" = running
app_alive
test ! -e "$STATE/am.log"
# ...except while Zigbee over TCP needs the UART on 4.x, where SONOFF's Zigbee stack is the app
setprop persist.glassworks.radio_mode zigbee_tcp
agent
test "$(getprop sys.glassworks.vendor_app.status)" = stopped
sleep 0.3; ! app_alive
for role in thread thread_router zigbee_router; do
  setprop persist.glassworks.radio_mode "$role"
  agent
  test "$(getprop sys.glassworks.vendor_app.status)" = stopped
done
setprop persist.glassworks.radio_mode off
setprop persist.glassworks.vendor_app ''
sh "$tmp/daemonsu" & for _ in 1 2 3 4 5 6 7 8 9 10; do [ -s "$STATE/su.pid" ] && break; sleep 0.1; done
setprop init.svc.rootservice running
agent
test "$(getprop sys.glassworks.vendor_su.status)" = 'waiting for rootservice'
kill -0 "$(cat "$STATE/su.pid")"
setprop init.svc.rootservice stopped
agent
test "$(getprop sys.glassworks.vendor_su.status)" = off
! kill -0 "$(cat "$STATE/su.pid")" 2>/dev/null
unset GWA_VA_OTA GWR_HOST_BIN
# Contract 3 depends on a rollback candidate and no zgateway, independent of version.
mkdir -p "$tmp/modes/services" "$tmp/oem"
cp "$tmp/glassworks_radio.sh" "$tmp/modes/services/radio.sh"
cp "$scripts/glassworks_modes.sh" "$tmp/modes/services/modes.sh"
cp "$scripts/glassworks_modes.sh" "$tmp/"
setprop ro.product.version NSPanel120P_4.2.0
for scenario in missing zgateway available; do
  expected=2
  case $scenario in
    zgateway) touch "$tmp/oem/ncp-uart-hw_nspanelpro86-120_other.gbl" "$tmp/zgateway" ;;
    available) rm "$tmp/zgateway"; expected=3 ;;
  esac
  for bundle in "" "$tmp/modes"; do
    GW_BOOT="$tmp" GW_BUNDLE="$bundle" GWR_HOST_BIN="$tmp/zgateway" GWR_OEM="$tmp/oem" "$GW_SH" "$tmp/glassworks_agent.sh"
    test "$(getprop sys.glassworks.agent.version)" = "$expected"
  done
done
setprop ro.product.version NSPanel120P_3.7.0

# Fresh Kiln boot image without glassworks_radio.sh: agent still starts cleanly at contract v1 (#2410)
rm -f "$tmp/glassworks_radio.sh" "$STATE/sys.glassworks.agent.version" "$STATE/sys.glassworks.radio.status"
setprop ro.adb.secure 1
agent
test "$(getprop sys.glassworks.agent.version)" = 1
test "$(getprop sys.glassworks.agent.source)" = boot
GWA_ONCE="" GWA_LOOPS=1 GWA_SLEEP=1 agent
test "$(getprop sys.glassworks.agent.version)" = 1
echo 'NSPanel Pro 120 agent and first boot tests passed'
