#!/system/bin/sh
# Development image only. Verify the loader's handoff before asking Android to use USB.
set -eu
[ "$(getprop ro.glassworks.frame.id)" = sonoff-nspanel-pro-120 ] || exit 1
# Any 120 firmware, as the app checks: NSPanel120P_x.y.z. A newer firmware is not refused here.
getprop ro.product.version | grep -Eq '^NSPanel120P_[0-9]+\.[0-9]+\.[0-9]+$' || exit 1
[ "$(getprop sys.boot_completed)" = 1 ] || exit 1
pkg=dev.glassworks.nspanel_pro_120
# Leave the owner's debugging preference alone once setup has finished.
packages=$(pm list packages "$pkg") || exit 1
case "$packages" in
  "package:$pkg") exit 0 ;;
  '') ;;
  *) exit 1 ;;
esac
# Stock firmware can start adbd without authentication. Never opt in on such a build.
[ "$(getprop ro.adb.secure)" = 1 ] || exit 1
[ "$(getprop ro.secure)" = 1 ] || exit 1
for port in service.adb.tcp.port persist.adb.tcp.port; do
  case "$(getprop "$port")" in ''|-1|0) ;; *) exit 1 ;; esac
done
# Never add a host here. Only continue with the key already approved by this build's loader.
boot=${GW_BOOT:-${0%/*}}
keys=${GWF_ADB_KEYS:-/data/misc/adb/adb_keys}
[ ! -e "${GW_ROOT:-/data/glassworks}/agent/adb-revoked" ] || exit 1
[ -s "$boot/glassworks_adb_keys" ] || exit 1
[ "$(wc -l < "$boot/glassworks_adb_keys")" -eq 1 ] || exit 1
IFS= read -r installer < "$boot/glassworks_adb_keys" || exit 1
[ -n "$installer" ] && grep -qxF "$installer" "$keys" || exit 1
# The Android framework controls the USB functions. Keep existing MTP and leave Wi-Fi alone.
if [ "$(settings get global adb_enabled)" != 1 ]; then
  settings put global adb_enabled 1
fi
[ "$(settings get global adb_enabled)" = 1 ] || exit 1
# A setting alone is insufficient. Give Android time to switch USB functions, then stop.
tries=0
while [ "$tries" -lt 15 ]; do
  case ",$(getprop sys.usb.state)," in
    *,adb,*) if [ "$(getprop init.svc.adbd)" = running ]; then exit 0; fi ;;
  esac
  tries=$((tries + 1))
  sleep 1
done
exit 1
