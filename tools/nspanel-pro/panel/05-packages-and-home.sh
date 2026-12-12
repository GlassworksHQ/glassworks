# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
echo "=== HOME activities ==="
cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME
cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
echo "=== eWeLink / Sonoff / Rockchip packages ==="
pm list packages -f | grep -iE "ewelink|sonoff|itead|coolkit|rockchip|launcher|matter|zigbee|mqtt"
for pkg in com.eWeLinkNSPro.dev com.eWeLinkControlPanel; do
  echo "=== dumpsys package $pkg (versions + perms) ==="
  dumpsys package "$pkg" | grep -E "versionName|versionCode|codePath|flags=|enabled=|android.permission" | head -n 80
done
echo "=== device policy ==="
dumpsys device_policy
echo "=== accounts (count only) ==="
dumpsys account | grep -E "Accounts:"
echo "=== webview ==="
dumpsys webviewupdate
echo "=== features ==="
pm list features
echo "=== pm list packages -f ==="
pm list packages -f
