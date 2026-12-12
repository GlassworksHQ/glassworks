# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
cat /proc/cpuinfo
echo "=== cpufreq ==="
cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_available_frequencies
cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor
echo "=== meminfo ==="
cat /proc/meminfo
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
