# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
echo "=== backlight ==="
ls -la /sys/class/backlight/
for b in /sys/class/backlight/*; do
  [ -d "$b" ] && printf "%s: brightness=%s max=%s\n" "$b" "$(cat "$b/brightness")" "$(cat "$b/max_brightness")"
done
echo "=== leds / gpio / switches / relays ==="
ls -la /sys/class/leds /sys/class/gpio /sys/class/switch 2>/dev/null
find /sys/devices/platform -maxdepth 2 \( -iname "*relay*" -o -iname "*switch*" \) 2>/dev/null | head -n 40
echo "=== i2c clients ==="
for d in /sys/bus/i2c/devices/*; do
  [ -e "$d/name" ] && printf "%s: %s\n" "${d##*/}" "$(cat "$d/name")"
done
echo "=== temp / humidity nodes ==="
find /sys/devices/ \( -name "*temp*_input" -o -name "*humidity*" \) 2>/dev/null | head -n 40
for z in /sys/class/thermal/thermal_zone*; do
  [ -d "$z" ] && printf "%s: type=%s temp=%s\n" "$z" "$(cat "$z/type")" "$(cat "$z/temp")"
done
echo "=== UART / tty (Zigbee is reportedly ttyS5) ==="
ls -la /dev/ttyS* /dev/ttyFIQ* /dev/ttyACM* /dev/ttyUSB* 2>/dev/null
echo "=== input devices ==="
cat /proc/bus/input/devices
echo "=== getevent -lp ==="
getevent -lp
echo "=== USB gadget / OTG ==="
ls -la /sys/class/android_usb/android0 2>/dev/null && cat /sys/class/android_usb/android0/functions
ls /config/usb_gadget 2>/dev/null
