# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
zcat /proc/config.gz 2>/dev/null || echo "(no /proc/config.gz)"
