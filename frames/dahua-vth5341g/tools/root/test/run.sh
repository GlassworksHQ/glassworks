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

# 2. Verify frame_boot creates the reversible Magisk .replace module for all 22 stock Dahua APKs
MOD="$T/debloat"
GPIO="$T/gpio"
BIN="$T/bin"
TAMPER="$T/in_voltage1_raw"
mkdir -p "$GPIO" "$BIN"
echo "1023" > "$TAMPER"
for g in 13 17 99 101 103 104 105 108 110 111; do
  mkdir -p "$GPIO/gpio$g"
  : > "$GPIO/gpio$g/direction"
  echo 0 > "$GPIO/gpio$g/value"
done
cat > "$BIN/rmmod" <<'EOF'
#!/bin/sh
echo "rmmod $*" >> "$MOCK_LOG"
exit 0
EOF
chmod +x "$BIN/rmmod"

# shellcheck disable=SC2016
MOCK_LOG="$T/mock.log" PATH="$BIN:$PATH" \
  GW_DAHUA_DEBLOAT_MOD="$MOD" GW_GPIO_ROOT="$GPIO" GW_IIO_TAMPER="$TAMPER" \
  "$SH" -c '
    . "$1"
    say() { :; }
    frame_boot
    frame_boot_late
    echo "FRAME_ID=$FRAME_ID PKG=$PKG"
  ' _ "$ROOT/glassworks_frame.sh" > "$T/out.txt"

assert_eq "$(cat "$T/out.txt")" "FRAME_ID=dahua-vth5341g PKG=dev.glassworks.dahua_vth5341g" "frame config loaded"
check "debloat module.prop written" grep -q '^id=glassworks_dahua_debloat$' "$MOD/module.prop"
assert_eq "$(find "$MOD/system/app" -name .replace | wc -l | tr -d ' ')" "4" "4 /system/app .replace markers"
assert_eq "$(find "$MOD/system/priv-app" -name .replace | wc -l | tr -d ' ')" "18" "18 /system/priv-app .replace markers"
check "CustomerSettings kept unmasked" test ! -e "$MOD/system/priv-app/CustomerSettings"
check "lamydriver unloaded via rmmod" grep -qx 'rmmod lamydriver' "$T/mock.log"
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
  GW_DAHUA_DEBLOAT_MOD="$MOD" GW_GPIO_ROOT="$GPIO" GW_IIO_TAMPER="$TAMPER" \
  "$SH" -c '. "$1"; dahua_export_gpios' _ "$ROOT/glassworks_frame.sh"
assert_eq "$(cat "$GPIO/gpio13/direction")" "out" "gpio13 direction skipped when already out"
chmod 0644 "$GPIO/gpio13/direction"

# 3. Verify agent runs a full single-iteration loop cleanly with stub lib
cat > "$T/agent_stub.sh" <<'EOF'
gw_prepare_dir() { echo "prepare" >> "$AGENT_LOG"; }
gw_announce_agent() { echo "announce" >> "$AGENT_LOG"; }
tz_start() { :; }
portal_start() { :; }
adb_harden() { :; }
adb_restore() { :; }
adb_start() { :; }
adb_request() { :; }
adb_dialog_close() { :; }
adb_list() { :; }
loops_stop() { echo "stopped" >> "$AGENT_LOG"; }
adb_sleep() { :; }
EOF
AGENT_LOG="$T/agent.log" MOCK_LOG="$T/mock.log" PATH="$BIN:$PATH" \
  GW_AGENT_LIB="$T/agent_stub.sh" GW_FRAME_SH="$ROOT/glassworks_frame.sh" \
  GW_DAHUA_DEBLOAT_MOD="$MOD" GW_GPIO_ROOT="$GPIO" GW_IIO_TAMPER="$TAMPER" GWA_ONCE=1 \
  "$SH" "$ROOT/glassworks_agent.sh"
check "agent announced itself" grep -q "announce" "$T/agent.log"
check "agent exited cleanly after GWA_ONCE=1" grep -q "stopped" "$T/agent.log"

echo "Dahua VTH5341G-W root tests: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
