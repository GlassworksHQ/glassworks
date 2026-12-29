# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
cat /proc/cpuinfo
echo "=== cpufreq ==="
for c in /sys/devices/system/cpu/cpu*/cpufreq; do
  [ -d "$c" ] || continue
  printf "%s: gov=%s avail=%s\n" "$c" "$(cat "$c/scaling_governor" 2>/dev/null)" "$(cat "$c/scaling_available_frequencies" 2>/dev/null)"
done
echo "=== meminfo ==="
cat /proc/meminfo
echo "=== swapon / zram ==="
cat /proc/swaps 2>/dev/null
echo "=== df -h ==="
df -h
echo "=== mount ==="
mount
echo "=== by-name ==="
ls -la /dev/block/by-name /dev/block/platform/*/by-name 2>/dev/null
echo "=== /proc/partitions ==="
cat /proc/partitions
echo "=== partition start/size (512-byte sectors) ==="
for p in /sys/block/mmcblk*/mmcblk*p*; do
  [ -d "$p" ] && printf "%s start=%s size=%s %s\n" "${p##*/}" "$(cat "$p/start")" "$(cat "$p/size")" "$(grep PARTNAME "$p/uevent" 2>/dev/null)"
done
echo "=== /proc/cmdline (redact serials before sharing) ==="
cat /proc/cmdline
echo "=== fstab ==="
cat /fstab.* /vendor/etc/fstab.* 2>/dev/null
echo "=== sunxi_dump / sys_info (Allwinner) ==="
ls -la /sys/class/sunxi_info /sys/class/sunxi_dump 2>/dev/null
cat /sys/class/sunxi_info/sys_info 2>/dev/null | grep -viE "serial|chipid" || true
