# Runs ON the panel, sent by recon.sh / recon.ps1 as `adb shell sh` on stdin. Read-only: no writes, no setprop.
exec 2>&1
echo "=== listeners (check 8022 Termux ssh, 8123 HA, 1883 mqtt, 5555 adb, remotectl) ==="
ss -tlnp 2>/dev/null || netstat -tlnp 2>/dev/null || netstat -tln
echo "=== iptables tables (ip6 nat support) ==="
cat /proc/net/ip_tables_names /proc/net/ip6_tables_names 2>/dev/null
