# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
ps -A
echo "=== dmesg (tail 400) ==="
dmesg | tail -n 400
