# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
echo "=== vendor scripts ==="
ls -la /system/bin/*.sh /vendor/bin/*.sh /odm/bin/*.sh 2>/dev/null
echo "=== init rules naming linknlink, isg, termux, zigbee, remotectl, adb, usb, ota ==="
grep -rnE "linknlink|broadlink|isg|termux|zigbee|remotectl|ssh|adb|usb|ota|fel|sunxi" \
  /init*.rc /system/etc/init /vendor/etc/init /odm/etc/init /product/etc/init 2>/dev/null
echo "=== overlays ==="
cmd overlay list
ls -la /vendor/overlay /system/vendor/overlay /product/overlay /odm/overlay 2>/dev/null
echo "=== boot animation + media ==="
ls -la /system/media /product/media /vendor/media /odm/media /oem/media 2>/dev/null
echo "=== ServiceWifiResources (hotspot name overlayable check) ==="
ls -la /apex/com.android.wifi/priv-app/ServiceWifiResources* /apex/com.android.wifi*/priv-app/ServiceWifiResources* 2>/dev/null
