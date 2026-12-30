#!/usr/bin/env bash
# Off-device POSIX shell tests for the Dahua VTH5341G-W root scripts.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
if [ -n "${GW_TEST_SCRIPTS:-}" ]; then
  ROOT="$GW_TEST_SCRIPTS"
fi
if [ -z "${SH:-}" ]; then
  for s in mksh dash sh; do if command -v "$s" >/dev/null; then SH=$(command -v "$s"); break; fi; done
fi
echo "Running Dahua VTH5341G-W root tests under $SH"

T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
pass=0
assert_eq() {
  if [ "$1" = "$2" ]; then
    pass=$((pass + 1))
    echo "  PASS: $3"
  else
    fail=$((fail + 1))
    echo "  FAIL: $3 (got '$1', want '$2')" >&2
  fi
}

check() {
  desc="$1"; shift
  if "$@"; then
    pass=$((pass + 1))
    echo "  PASS: $desc"
  else
    fail=$((fail + 1))
    echo "  FAIL: $desc" >&2
  fi
}

# 1. Syntax check all scripts under POSIX shell
for s in "$ROOT/glassworks_frame.sh" "$ROOT/glassworks_agent.sh"; do
  check "syntax $(basename "$s")" "$SH" -n "$s"
done

# 2. Verify frame_boot creates the reversible Magisk .replace module + B5 ART heap system.prop, GPIOs, and perf tuning
MOD="$T/debloat"
SYS="$T/sys"
GPIO="$SYS/class/gpio"
BIN="$T/bin"
TAMPER="$SYS/bus/iio/devices/iio:device0/in_voltage1_raw"
mkdir -p "$GPIO" "$BIN" "$(dirname "$TAMPER")" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/interactive" \
  "$SYS/class/devfreq/ff400000.gpu" \
  "$SYS/devices/platform/ff400000.gpu" \
  "$SYS/class/devfreq/dmc" \
  "$SYS/module/8189es/parameters" \
  "$SYS/power"
: > "$SYS/power/wake_lock"
echo "1023" > "$TAMPER"
for f in \
  "$SYS/devices/system/cpu/cpu0/cpufreq/scaling_governor" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/scaling_min_freq" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/scaling_max_freq" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/go_hispeed_load" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/hispeed_freq" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/target_loads" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/timer_rate" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/above_hispeed_delay" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/min_sample_time" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/boostpulse_duration" \
  "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/io_is_busy" \
  "$SYS/class/devfreq/ff400000.gpu/governor" \
  "$SYS/class/devfreq/ff400000.gpu/min_freq" \
  "$SYS/class/devfreq/ff400000.gpu/max_freq" \
  "$SYS/class/devfreq/ff400000.gpu/polling_interval" \
  "$SYS/devices/platform/ff400000.gpu/power_policy" \
  "$SYS/class/devfreq/dmc/governor" \
  "$SYS/module/8189es/parameters/rtw_power_mgnt" \
  "$SYS/module/8189es/parameters/rtw_ips_mode" \
  "$SYS/module/8189es/parameters/rtw_smart_ps"; do
  : > "$f"
done
for g in 13 17 99 101 103 104 105 108 110 111; do
  mkdir -p "$GPIO/gpio$g"
  : > "$GPIO/gpio$g/direction"
  echo 0 > "$GPIO/gpio$g/value"
done
cat > "$BIN/rmmod" <<'EOF'
#!/bin/sh
echo "rmmod $* held=$(cat "$GW_SYS_ROOT/power/wake_lock" 2>/dev/null)" >> "$MOCK_LOG"
exit 0
EOF
chmod +x "$BIN/rmmod"

# shellcheck disable=SC2016
MOCK_LOG="$T/mock.log" PATH="$BIN:$PATH" \
  GW_DAHUA_DEBLOAT_MOD="$MOD" GW_SYS_ROOT="$SYS" \
  "$SH" -c '
    . "$1"
    say() { :; }
    frame_boot
    frame_boot_late
    echo "FRAME_ID=$FRAME_ID BOOT_FRAME_VERSION=$BOOT_FRAME_VERSION PKG=$PKG"
  ' _ "$ROOT/glassworks_frame.sh" > "$T/out.txt"

assert_eq "$(cat "$T/out.txt")" "FRAME_ID=dahua-vth5341g BOOT_FRAME_VERSION=1.0.1 PKG=dev.glassworks.dahua_vth5341g" "frame config loaded"
check "debloat module.prop written" grep -q '^id=glassworks_dahua_debloat$' "$MOD/module.prop"
check "debloat system.prop sets heapstartsize=32m" grep -qx 'dalvik.vm.heapstartsize=32m' "$MOD/system.prop"
check "debloat system.prop sets heapminfree=8m" grep -qx 'dalvik.vm.heapminfree=8m' "$MOD/system.prop"
check "debloat system.prop sets heapmaxfree=32m" grep -qx 'dalvik.vm.heapmaxfree=32m' "$MOD/system.prop"
check "debloat system.prop sets heaptargetutilization=0.5" grep -qx 'dalvik.vm.heaptargetutilization=0.5' "$MOD/system.prop"
check "debloat system.prop sets heapgrowthlimit=256m" grep -qx 'dalvik.vm.heapgrowthlimit=256m' "$MOD/system.prop"
assert_eq "$(cat "$SYS/devices/system/cpu/cpu0/cpufreq/scaling_min_freq")" "600000" "CPU min freq raised to 600 MHz"
assert_eq "$(cat "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/go_hispeed_load")" "65" "CPU interactive go_hispeed_load=65"
assert_eq "$(cat "$SYS/devices/system/cpu/cpu0/cpufreq/interactive/boostpulse_duration")" "500000" "CPU touch boostpulse extended to 500 ms"
assert_eq "$(cat "$SYS/class/devfreq/ff400000.gpu/min_freq")" "300000000" "GPU min freq raised to 300 MHz"
assert_eq "$(cat "$SYS/class/devfreq/ff400000.gpu/polling_interval")" "20" "GPU polling interval shortened to 20 ms"
assert_eq "$(cat "$SYS/devices/platform/ff400000.gpu/power_policy")" "coarse_demand" "GPU power_policy set to coarse_demand"
assert_eq "$(cat "$SYS/class/devfreq/dmc/governor")" "performance" "DMC governor set to performance (666 MHz)"
assert_eq "$(cat "$SYS/module/8189es/parameters/rtw_power_mgnt")" "0" "Wi-Fi 8189es rtw_power_mgnt disabled"
assert_eq "$(cat "$SYS/module/8189es/parameters/rtw_ips_mode")" "0" "Wi-Fi 8189es rtw_ips_mode disabled"
assert_eq "$(cat "$SYS/module/8189es/parameters/rtw_smart_ps")" "0" "Wi-Fi 8189es rtw_smart_ps disabled"
assert_eq "$(find "$MOD/system/app" -name .replace | wc -l | tr -d ' ')" "4" "4 /system/app .replace markers"
assert_eq "$(find "$MOD/system/priv-app" -name .replace | wc -l | tr -d ' ')" "18" "18 /system/priv-app .replace markers"
check "CustomerSettings kept unmasked" test ! -e "$MOD/system/priv-app/CustomerSettings"
check "lamydriver unloaded via rmmod, with the wake lock already held" grep -qx 'rmmod lamydriver held=glassworks_frame' "$T/mock.log"
assert_eq "$(cat "$GPIO/gpio13/direction")" "out" "gpio13 configured as output"
assert_eq "$(cat "$GPIO/gpio17/direction")" "out" "gpio17 configured as output"
assert_eq "$(cat "$GPIO/gpio99/direction")" "in" "gpio99 configured as input"
assert_eq "$(cat "$GPIO/gpio111/direction")" "in" "gpio111 configured as input"
# Outputs must be 0600 (never world-writable 0666)
perm13=$(ls -ld "$GPIO/gpio13/value" | awk '{print substr($1, 1, 10)}')
assert_eq "$perm13" "-rw-------" "gpio13/value is mode 0600 (not world-writable)"
# Re-running dahua_export_gpios when gpio13 is already 'out' must not rewrite direction (which would reset value low)
chmod 0444 "$GPIO/gpio13/direction"
MOCK_LOG="$T/mock.log" PATH="$BIN:$PATH" \
  GW_DAHUA_DEBLOAT_MOD="$MOD" GW_SYS_ROOT="$SYS" \
  "$SH" -c '. "$1"; dahua_export_gpios' _ "$ROOT/glassworks_frame.sh"
assert_eq "$(cat "$GPIO/gpio13/direction")" "out" "gpio13 direction skipped when already out"
chmod 0644 "$GPIO/gpio13/direction"

# 3. Verify agent runs a full single-iteration loop cleanly with stub lib
cat > "$T/agent_stub.sh" <<'EOF'
gw_prepare_dir() { echo "prepare" >> "$AGENT_LOG"; }
gw_announce_agent() { echo "announce" >> "$AGENT_LOG"; }
tz_start() { :; }
portal_start() { :; }
ov_apply() { echo "ov_apply" >> "$AGENT_LOG"; }
adb_harden() { :; }
adb_restore() { :; }
adb_start() { :; }
adb_request() { :; }
adb_dialog_close() { :; }
adb_list() { :; }
loops_stop() { echo "stopped" >> "$AGENT_LOG"; }
adb_sleep() { :; }
EOF
: > "$SYS/power/wake_lock"
AGENT_LOG="$T/agent.log" MOCK_LOG="$T/mock.log" PATH="$BIN:$PATH" \
  GW_AGENT_LIB="$T/agent_stub.sh" GW_FRAME_SH="$ROOT/glassworks_frame.sh" \
  GW_DAHUA_DEBLOAT_MOD="$MOD" GW_SYS_ROOT="$SYS" GWA_ONCE=1 \
  "$SH" "$ROOT/glassworks_agent.sh"
check "agent announced itself" grep -q "announce" "$T/agent.log"
assert_eq "$(cat "$SYS/power/wake_lock")" "glassworks_frame" "agent holds the wake lock"
check "agent applied overlays" grep -q "ov_apply" "$T/agent.log"
check "agent exited cleanly after GWA_ONCE=1" grep -q "stopped" "$T/agent.log"

# 4. Verify clean shutdown unmounts userdata-backed Magisk mounts deepest-first without touching /data
cat > "$T/mounts" <<'EOF'
/dev/block/mmcblk0p13 /data ext4 rw 0 0
/dev/block/mmcblk0p13 /system/app/DHPalBridge ext4 rw 0 0
/dev/block/mmcblk0p13 /vendor/overlay/GlassworksBootStrings.apk ext4 rw 0 0
/dev/block/mmcblk0p10 /system ext4 ro 0 0
EOF
cat > "$BIN/umount" <<'EOF'
#!/bin/sh
echo "umount $*" >> "$UMOUNT_LOG"
exit 0
EOF
cat > "$BIN/killall" <<'EOF'
#!/bin/sh
echo "killall $*" >> "$UMOUNT_LOG"
exit 0
EOF
chmod +x "$BIN/umount" "$BIN/killall"
UMOUNT_LOG="$T/umount.log" PATH="$BIN:$PATH" GW_MOUNTS="$T/mounts" \
  "$SH" "$ROOT/glassworks_frame.sh" shutdown
check "shutdown stopped magiskd" grep -qx 'killall magiskd' "$T/umount.log"
check "shutdown unmounted vendor overlay" grep -qx 'umount -l /vendor/overlay/GlassworksBootStrings.apk' "$T/umount.log"
check "shutdown unmounted system app mask" grep -qx 'umount -l /system/app/DHPalBridge' "$T/umount.log"
check "shutdown did not unmount /data directly" sh -c '! grep -q " /data$" "$1"' _ "$T/umount.log"

# 5. Verify Android 8.1 ADB (UsbDebuggingManager, IUsbManager tx 17, no 7-day timeout) & Network ADB (port 5556)
REPO_ROOT="$(cd "$HERE/../../../../.." && pwd)"
AGENT_LIB="$REPO_ROOT/frame-agent/glassworks_agent_lib.sh"
check "shared glassworks_agent_lib.sh found" test -f "$AGENT_LIB"
if [ -f "$AGENT_LIB" ]; then
  ADB_T="$T/adb_test"
  mkdir -p "$ADB_T/bin" "$ADB_T/state" "$ADB_T/boot" "$ADB_T/dir" "$ADB_T/pub" "$ADB_T/misc" "$ADB_T/appdata/files/adb"
  # 524-byte valid ADB public keys (700 base64 chars)
  K0="$(python3 -c 'import base64; print(base64.b64encode(b"A"*524).decode() + " installer@host")')"
  K1="$(python3 -c 'import base64; print(base64.b64encode(b"B"*524).decode() + " dev@host")')"
  F0="$(python3 -c 'import hashlib; h=hashlib.md5(b"A"*524).hexdigest().upper(); print(":".join(h[i:i+2] for i in range(0,32,2)))')"
  F1="$(python3 -c 'import hashlib; h=hashlib.md5(b"B"*524).hexdigest().upper(); print(":".join(h[i:i+2] for i in range(0,32,2)))')"
  printf '%s\n' "$K0" > "$ADB_T/boot/glassworks_adb_keys"
  printf '%s\n' "$K0" > "$ADB_T/misc/adb_keys"

  cat > "$ADB_T/bin/getprop" <<'EOF'
#!/bin/sh
f="$ADB_STATE/prop.$1"
[ -f "$f" ] && cat "$f"
EOF
  cat > "$ADB_T/bin/setprop" <<'EOF'
#!/bin/sh
printf '%s' "$2" > "$ADB_STATE/prop.$1"
EOF
  cat > "$ADB_T/bin/resetprop" <<'EOF'
#!/bin/sh
printf '%s' "$2" > "$ADB_STATE/prop.$1"
EOF
  cat > "$ADB_T/bin/log" <<'EOF'
#!/bin/sh
exit 0
EOF
  cat > "$ADB_T/bin/settings" <<'EOF'
#!/bin/sh
echo "$*" >> "$ADB_STATE/settings.log"
[ "$1" = get ] && [ "$3" = auto_time ] && echo 1
exit 0
EOF
  cat > "$ADB_T/bin/logcat" <<'EOF'
#!/bin/sh
echo "$*" >> "$ADB_STATE/logcat.args"
[ -f "$ADB_STATE/logcat" ] && cat "$ADB_STATE/logcat"
sleep 1
EOF
  cat > "$ADB_T/bin/pidof" <<'EOF'
#!/bin/sh
[ "$1" = system_server ] && echo 100
EOF
  cat > "$ADB_T/bin/service" <<'EOF'
#!/bin/sh
[ "$1" = call ] && [ "$2" = usb ] && echo "$3 $5 $7" >> "$ADB_STATE/usb-calls"
exit 0
EOF
  cat > "$ADB_T/bin/timeout" <<'EOF'
#!/bin/sh
shift
exec "$@"
EOF
  cat > "$ADB_T/bin/stat" <<'EOF'
#!/bin/sh
if [ "$1" = "-c" ]; then
  fmt="$2"; shift 2
  case "$fmt" in
    %u) echo 10042 ;;
    %u:%g) echo "1000:2000" ;;
    %a) echo 640 ;;
    %h) echo 1 ;;
    %s) wc -c < "$1" | tr -d ' ' ;;
    %Y) date +%s ;;
    %Y:%s:%i) echo "$(date +%s):$(wc -c < "$1" | tr -d ' '):1" ;;
    *) /usr/bin/stat "$@" ;;
  esac
else
  exec /usr/bin/stat "$@"
fi
EOF
  for cmd in chown chmod restorecon chcon dumpsys input iptables ip6tables iptables-save ip6tables-save; do
    printf '#!/bin/sh\nexit 0\n' > "$ADB_T/bin/$cmd"
  done
  chmod +x "$ADB_T/bin/"*

  printf '1' > "$ADB_T/state/prop.ro.adb.secure"
  NOW=$(date +%s)
  printf '%s.123   100   101 D UsbDebuggingManager: Received public key: %s\n' "$NOW" "$K1" > "$ADB_T/state/logcat"

  run_vth_agent() {
    PATH="$ADB_T/bin:$PATH" ADB_STATE="$ADB_T/state" \
      GW_AGENT_LIB="$AGENT_LIB" GW_FRAME_SH="$ROOT/glassworks_frame.sh" GW_BOOT="$ADB_T/boot" \
      GWA_DIR="$ADB_T/dir" GWA_PUB="$ADB_T/pub" GWA_APP_DATA="$ADB_T/appdata" \
      GWA_ADB_KEYS="$ADB_T/misc/adb_keys" GWA_RESETPROP="$ADB_T/bin/resetprop" \
      GWA_ADB_SETTLE=0 GWA_ADB_RETRY=1 GWA_TZ_SLEEP=60 GWA_PORTAL_SLEEP=60 \
      GW_SYS_ROOT="$SYS" \
      "$@" "$SH" "$ROOT/glassworks_agent.sh"
  }

  run_vth_agent env GWA_LOOPS=2 GWA_SLEEP=1 GWA_UPTIME=100 GWA_BOOT_ID_VAL=vth-1 GWA_NET_NOW=1800000000
  check "agent watches UsbDebuggingManager:D" grep -q -- '-s UsbDebuggingManager:D' "$ADB_T/state/logcat.args"
  # shellcheck disable=SC2016
  check "agent skips Android 10+ adb_allowed_connection_time" sh -c '! grep -q adb_allowed_connection_time "$1" 2>/dev/null' _ "$ADB_T/state/settings.log"
  check "agent publishes installer key in adb-keys" grep -qF "installer $F0 $K0" "$ADB_T/pub/adb-keys"
  check "agent publishes asking key from UsbDebuggingManager" grep -q "$F1 $K1" "$ADB_T/pub/adb-asking"

  # Allow asking key -> calls IUsbManager tx 17 (always=1) and writes adb_keys
  printf 'v1 allow %s\n' "$F1" > "$ADB_T/appdata/files/adb/request"
  run_vth_agent env GWA_ONCE=1 GWA_UPTIME=100 GWA_BOOT_ID_VAL=vth-1 GWA_NET_NOW=1800000000
  assert_eq "$(cat "$ADB_T/pub/adb-result")" "v1 ok allowed" "allow asking key succeeded"
  check "allow called service call usb 17" grep -qxF "17 1 $K1" "$ADB_T/state/usb-calls"
  check "allowed key written to adb_keys" grep -qxF "$K1" "$ADB_T/misc/adb_keys"

  # Network ADB enable (30m) -> port 5556 -> expiry -> forever -> disable
  printf 'v2 net-on 1800\n' > "$ADB_T/appdata/files/adb/request"
  run_vth_agent env GWA_ONCE=1 GWA_UPTIME=100 GWA_BOOT_ID_VAL=vth-1 GWA_NET_NOW=1800000000
  assert_eq "$(cat "$ADB_T/pub/adb-result")" "v2 ok enabled 5556 1800" "net-on 1800 succeeded"
  assert_eq "$(cat "$ADB_T/state/prop.service.adb.tcp.port")" "5556" "service.adb.tcp.port opened on 5556"
  run_vth_agent env GWA_ONCE=1 GWA_UPTIME=1900 GWA_BOOT_ID_VAL=vth-1 GWA_NET_NOW=1800001800
  assert_eq "$(cat "$ADB_T/state/prop.service.adb.tcp.port")" "-1" "timed network ADB expired to -1"
  printf 'v3 net-on 0\n' > "$ADB_T/appdata/files/adb/request"
  run_vth_agent env GWA_ONCE=1 GWA_UPTIME=1950 GWA_BOOT_ID_VAL=vth-1 GWA_NET_NOW=1800001850
  assert_eq "$(cat "$ADB_T/pub/adb-result")" "v3 ok enabled 5556 0" "net-on 0 (forever) succeeded"
  assert_eq "$(cat "$ADB_T/state/prop.service.adb.tcp.port")" "5556" "forever network ADB opened on 5556"
  printf 'v4 net-off\n' > "$ADB_T/appdata/files/adb/request"
  run_vth_agent env GWA_ONCE=1 GWA_UPTIME=1960 GWA_BOOT_ID_VAL=vth-1 GWA_NET_NOW=1800001860
  assert_eq "$(cat "$ADB_T/pub/adb-result")" "v4 ok disabled" "net-off succeeded"
  assert_eq "$(cat "$ADB_T/state/prop.service.adb.tcp.port")" "-1" "net-off closed port to -1"
fi

echo "Dahua VTH5341G-W root tests: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
