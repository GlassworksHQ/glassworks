# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
echo "=== vendor scripts ==="
ls -la /system/bin/*.sh /vendor/bin/*.sh /vendor/bin/siliconlabs_host 2>/dev/null
for f in /system/bin/guard_process.sh /vendor/bin/guard_process.sh; do
  [ -r "$f" ] && { echo "----- $f -----"; cat "$f"; }
done
echo "=== init rules naming Sonoff, zigbee, adb, usb, mqtt, guard, ota ==="
grep -rnE "ewelink|sonoff|zgateway|zigbee|siliconlabs|mosquitto|mqtt|guard|adb|usb|ota|loader" \
  /init*.rc /system/etc/init /vendor/etc/init /odm/etc/init 2>/dev/null
echo "=== overlays ==="
cmd overlay list
ls -la /vendor/overlay /system/vendor/overlay 2>/dev/null
echo "=== boot animation + media ==="
ls -la /system/media /oem/media /vendor/media 2>/dev/null
