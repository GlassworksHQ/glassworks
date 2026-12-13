#!/usr/bin/env bash
# Exercise the real loader and time-zone library with mock Android commands.
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
repo=$(cd "$here/../../../.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export GW_SH=${SH:-$(command -v mksh || command -v dash || command -v sh)}
export GW_ROOT="$tmp/root" GW_RUN="$tmp/run" GW_PUB="$tmp/pub" GW_KMSG="$tmp/kmsg"
export GWA_ONCE=1 STATE="$tmp/state" GWA_DIR="$tmp/root/agent" GWA_PUB="$tmp/pub"
export GWA_MODULES="$tmp/mods" GWA_MAGISK_BB="$tmp/busybox" GWA_OV_LIVE="$tmp/live" GWA_HN_LIVE_LIST="$tmp/overlays.list"
mkdir "$STATE" "$GWA_MODULES" "$GWA_OV_LIVE"
cp "$repo"/frame-agent/glassworks_{loader,agent_lib}.sh "$here"/glassworks_{frame,agent,radio,firstboot}.sh "$tmp/"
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
case "$*" in
  'get global adb_enabled') getprop test.enabled ;;
  'put global adb_enabled 1') echo enabled >> "$STATE/actions"; setprop test.enabled 1 ;;
  *) exit 1 ;;
esac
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
if loader run bogus; then echo 'ran a slot the frame config does not declare'; exit 1; fi
# the update slot is declared (glassworks_frame.sh ONESHOT_SLOTS), so the loader no longer refuses it as unknown
grep -qx 'ONESHOT_SLOTS="firstboot update"' "$tmp/glassworks_frame.sh"
# ...and the real loader runs it: a stand-in update script records how the loader started it
printf '#!/bin/sh\necho "$GW_SOURCE" > "$STATE/update-ran"\n' > "$tmp/glassworks_update.sh"
loader run update
test "$(cat "$STATE/update-ran")" = boot
rm "$tmp/glassworks_update.sh"
# the config the loader and the shared scripts source: frame 0.2.0 (verifier and keyring), the slots, ADB enforced
( . "$tmp/glassworks_frame.sh"
  test "$FRAME_ID $BOOT_FRAME_VERSION" = 'sonoff-nspanel-pro-120 0.2.0'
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
echo 'NSPanel Pro 120 agent and first boot tests passed'
