# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
echo "=== backlight ==="
ls -la /sys/class/backlight/
for b in /sys/class/backlight/*; do
  [ -d "$b" ] && printf "%s: brightness=%s max=%s\n" "$b" "$(cat "$b/brightness" 2>/dev/null)" "$(cat "$b/max_brightness" 2>/dev/null)"
done
echo "=== leds / gpio / switches / power_supply ==="
ls -la /sys/class/leds /sys/class/gpio /sys/class/switch /sys/class/power_supply 2>/dev/null
echo "=== i2c clients ==="
for d in /sys/bus/i2c/devices/*; do
  [ -e "$d/name" ] && printf "%s: %s\n" "${d##*/}" "$(cat "$d/name")"
done
echo "=== thermal / light / temp / humidity nodes ==="
find /sys/devices/ \( -name "*temp*_input" -o -name "*humidity*" -o -name "*lux*" -o -name "*als*" -o -name "*light*" \) 2>/dev/null | head -n 50
for z in /sys/class/thermal/thermal_zone*; do
  [ -d "$z" ] && printf "%s: type=%s temp=%s\n" "$z" "$(cat "$z/type" 2>/dev/null)" "$(cat "$z/temp" 2>/dev/null)"
done
echo "=== UART / tty (internal or USB Zigbee radio) ==="
ls -la /dev/ttyS* /dev/ttyAS* /dev/ttyACM* /dev/ttyUSB* 2>/dev/null
echo "=== USB host devices (VID:PID + product; redact serials before sharing) ==="
for u in /sys/bus/usb/devices/*; do
  [ -r "$u/idVendor" ] || continue
  printf "%s %s:%s %s / %s\n" "${u##*/}" "$(cat "$u/idVendor")" "$(cat "$u/idProduct")" \
    "$(cat "$u/manufacturer" 2>/dev/null)" "$(cat "$u/product" 2>/dev/null)"
done
echo "=== input devices ==="
cat /proc/bus/input/devices
echo "=== getevent -lp ==="
getevent -lp
echo "=== USB gadget / OTG ==="
ls -la /sys/class/android_usb/android0 2>/dev/null && cat /sys/class/android_usb/android0/functions 2>/dev/null
ls -la /config/usb_gadget 2>/dev/null
