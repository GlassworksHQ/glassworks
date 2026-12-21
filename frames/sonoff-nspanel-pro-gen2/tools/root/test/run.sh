#!/usr/bin/env bash
# Off-device POSIX shell tests for the SONOFF NSPanel Pro (Gen 2) root scripts.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
if [ -n "${GW_TEST_SCRIPTS:-}" ]; then
  ROOT="$GW_TEST_SCRIPTS"
fi
if [ -z "${SH:-}" ]; then
  for s in mksh dash sh; do if command -v "$s" >/dev/null; then SH=$(command -v "$s"); break; fi; done
fi
echo "Running NSPanel Pro (Gen 2) root tests under $SH"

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

# 1. Syntax check scripts under POSIX shell
for s in "$ROOT/glassworks_frame.sh" "$ROOT/glassworks_agent.sh"; do
  check "syntax $(basename "$s")" "$SH" -n "$s"
done

# 2. Verify glassworks_frame.sh exports the expected Gen 2 config
# shellcheck disable=SC2016
OUT=$("$SH" -c '. "$1"; echo "FRAME_ID=$FRAME_ID BOOT_FRAME_VERSION=$BOOT_FRAME_VERSION PKG=$PKG ANIM_DEFAULT=$ANIM_DEFAULT LOADER_ADB_SECURE=$LOADER_ADB_SECURE"' _ "$ROOT/glassworks_frame.sh")
assert_eq "$OUT" "FRAME_ID=sonoff-nspanel-pro-gen2 BOOT_FRAME_VERSION=0.1.0 PKG=dev.glassworks.nspanel_pro_gen2 ANIM_DEFAULT=/odm/media/bootanimation.zip LOADER_ADB_SECURE=1" "frame config loaded"

# 3. Verify glassworks.rc stops watchdog_script and closes TCP ADB
check "rc stops watchdog_script" grep -q 'stop watchdog_script' "$ROOT/glassworks.rc"
check "rc closes TCP ADB" grep -q 'setprop service.adb.tcp.port -1' "$ROOT/glassworks.rc"
check "rc declares glassworks_bundle install service" grep -q 'glassworks_loader.sh install' "$ROOT/glassworks.rc"

# 4. Verify glassworks_agent.sh runs GWA_ONCE cleanly: restricts relay sysfs permissions to 0660 root:<app_uid>,
# loads radio lib (CONTRACT=2), stops watchdog_script if running, and stops com.eWeLinkControlPanel.
BIN="$T/bin"; RELAYS="$T/relays"; OTA="$T/ota"; APPDATA="$T/app_data"; mkdir -p "$BIN" "$RELAYS" "$OTA" "$APPDATA"
echo 0 > "$RELAYS/relay1"; chmod 0644 "$RELAYS/relay1"
echo 0 > "$RELAYS/relay2"; chmod 0644 "$RELAYS/relay2"
touch "$OTA/update.zip"

cat > "$BIN/stat" <<'EOF'
#!/bin/sh
echo "10118"
EOF
cat > "$BIN/chown" <<EOF
#!/bin/sh
echo "chown \$*" >> "$T/actions.log"
EOF

cat > "$BIN/getprop" <<'EOF'
#!/bin/sh
case "$1" in
  ro.glassworks.frame.id) echo "sonoff-nspanel-pro-gen2" ;;
  init.svc.watchdog_script) echo "running" ;;
  persist.glassworks.vendor_app) echo "" ;;
  persist.glassworks.radio_mode) echo "off" ;;
  *) echo "" ;;
esac
EOF
cat > "$BIN/stop" <<EOF
#!/bin/sh
echo "stop \$*" >> "$T/actions.log"
EOF
cat > "$BIN/cmd" <<'EOF'
#!/bin/sh
if [ "$1" = "package" ] && [ "$2" = "resolve-activity" ]; then
  echo "dev.glassworks.nspanel_pro_gen2/dev.glassworks.nspanelgen2.Launcher"
  exit 0
fi
exit 0
EOF
cat > "$BIN/am" <<EOF
#!/bin/sh
echo "am \$*" >> "$T/actions.log"
exit 0
EOF
cat > "$BIN/ps" <<'EOF'
#!/bin/sh
echo "1234 com.eWeLinkControlPanel"
EOF
cat > "$BIN/log" <<'EOF'
#!/bin/sh
exit 0
EOF
chmod +x "$BIN"/*

cat > "$T/agent_stub.sh" <<EOF
say() { :; }
setp() { echo "setp \$1=\$2" >> "$T/props.log"; }
gw_prepare_dir() { :; }
gw_announce_agent() { echo "CONTRACT=\$CONTRACT HAS_RADIO=\$HAS_RADIO" >> "$T/props.log"; }
tz_check() { :; }
ov_apply() { :; }
adb_harden() { :; }
adb_restore() { :; }
adb_request() { :; }
adb_dialog_close() { :; }
adb_list() { :; }
adb_focus() { echo "mCurrentFocus=Window{123 u0 dev.glassworks.nspanel_pro_gen2/dev.glassworks.MainActivity}"; }
bt_publish() { :; }
loops_stop() { :; }
adb_sleep() { :; }
EOF
cat > "$T/radio_stub.sh" <<EOF
zr_check() { echo "zr_check" >> "$T/actions.log"; }
EOF

PATH="$BIN:$PATH" GW_AGENT_LIB="$T/agent_stub.sh" GW_RADIO_LIB="$T/radio_stub.sh" \
  GWA_APP_DATA="$APPDATA" GW_RELAY_DIR="$RELAYS" GWA_VA_OTA="$OTA" GWA_ONCE=1 \
  "$SH" "$ROOT/glassworks_agent.sh"

check "CONTRACT=2 announced with radio lib" grep -q '^CONTRACT=2 HAS_RADIO=1$' "$T/props.log"
check "zr_check invoked in GWA_ONCE" grep -q '^zr_check$' "$T/actions.log"
check "watchdog_script stopped" grep -q '^stop watchdog_script$' "$T/actions.log"
check "com.eWeLinkControlPanel force-stopped" grep -q '^am force-stop com.eWeLinkControlPanel$' "$T/actions.log"
check "vendor OTA zip removed" test ! -e "$OTA/update.zip"
check "relay1 chowned to root:10118" grep -q "^chown 0:10118 $RELAYS/relay1$" "$T/actions.log"
check "relay2 chowned to root:10118" grep -q "^chown 0:10118 $RELAYS/relay2$" "$T/actions.log"
P1=$(python3 -c "import os,stat; print(oct(stat.S_IMODE(os.stat('$RELAYS/relay1').st_mode)))")
P2=$(python3 -c "import os,stat; print(oct(stat.S_IMODE(os.stat('$RELAYS/relay2').st_mode)))")
assert_eq "$P1" "0o660" "relay1 chmod 0660"
assert_eq "$P2" "0o660" "relay2 chmod 0660"

# 4b. Verify CONTRACT=3 announced when modes lib and bundled ncp.gbl are present (with MG24 GBL validator)
: > "$T/props.log"
MODES_BOOT="$T/modes_boot"; mkdir -p "$MODES_BOOT"
cp "$ROOT/glassworks_agent.sh" "$MODES_BOOT/glassworks_agent.sh"
printf 'gbl' > "$MODES_BOOT/ncp.gbl"
cat > "$T/modes_stub.sh" <<EOF
zr_in_app() { return 0; }
zr_ncp_source() { [ -f "\$BOOT/ncp.gbl" ]; }
EOF
cat > "$T/agent_stub_c3.sh" <<EOF
say() { :; }
setp() { echo "setp \$1=\$2" >> "$T/props.log"; }
gw_prepare_dir() { :; }
gw_announce_agent() { echo "CONTRACT=\$CONTRACT HAS_RADIO=\$HAS_RADIO VALIDATE=\$GWR_VALIDATE NCP_PIN=\${#GWR_NCP_SHA}" >> "$T/props.log"; }
tz_check() { :; }
ov_apply() { :; }
adb_harden() { :; }
adb_restore() { :; }
adb_request() { :; }
adb_dialog_close() { :; }
adb_list() { :; }
adb_focus() { echo "mCurrentFocus=Window{123 u0 dev.glassworks.nspanel_pro_gen2/dev.glassworks.MainActivity}"; }
bt_publish() { :; }
loops_stop() { :; }
adb_sleep() { :; }
EOF
PATH="$BIN:$PATH" GW_BOOT="$MODES_BOOT" GW_AGENT_LIB="$T/agent_stub_c3.sh" \
  GW_RADIO_LIB="$T/radio_stub.sh" GW_MODES_LIB="$T/modes_stub.sh" \
  GWA_APP_DATA="$APPDATA" GW_RELAY_DIR="$RELAYS" GWA_VA_OTA="$OTA" GWA_ONCE=1 \
  "$SH" "$MODES_BOOT/glassworks_agent.sh"
check "CONTRACT=3 announced with modes lib and ncp.gbl" grep -q '^CONTRACT=3 HAS_RADIO=1 VALIDATE=validate-gbl-mg24 NCP_PIN=64$' "$T/props.log"

# 4c. Verify graceful fallback to CONTRACT=1 when radio lib is absent (run from an isolated dir
# so ${0%/*}/glassworks_radio.sh is also absent even when GW_TEST_SCRIPTS points to a full overlay)
: > "$T/props.log"
EMPTY_BOOT="$T/empty_boot"; mkdir -p "$EMPTY_BOOT"
cp "$ROOT/glassworks_agent.sh" "$EMPTY_BOOT/glassworks_agent.sh"
PATH="$BIN:$PATH" GW_BOOT="$EMPTY_BOOT" GW_AGENT_LIB="$T/agent_stub.sh" \
  GWA_APP_DATA="$APPDATA" GW_RELAY_DIR="$RELAYS" GWA_VA_OTA="$OTA" GWA_ONCE=1 \
  "$SH" "$EMPTY_BOOT/glassworks_agent.sh"
check "CONTRACT=1 announced when radio lib absent" grep -q '^CONTRACT=1 HAS_RADIO=0$' "$T/props.log"

# 5. Verify agent refuses to run on a mismatched frame id
cat > "$BIN/getprop" <<'EOF'
#!/bin/sh
case "$1" in
  ro.glassworks.frame.id) echo "other-frame" ;;
  *) echo "" ;;
esac
EOF
chmod +x "$BIN/getprop"
if PATH="$BIN:$PATH" GW_AGENT_LIB="$T/agent_stub.sh" GW_RADIO_LIB="$T/radio_stub.sh" GWA_ONCE=1 "$SH" "$ROOT/glassworks_agent.sh"; then
  fail=$((fail + 1))
  echo "  FAIL: mismatched frame id should exit non-zero" >&2
else
  pass=$((pass + 1))
  echo "  PASS: mismatched frame id exits non-zero"
fi

echo "NSPanel Pro (Gen 2) root tests: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
