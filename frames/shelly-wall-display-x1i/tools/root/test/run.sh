#!/usr/bin/env bash
# Off-device POSIX shell tests for the Shelly Wall Display X1i root scripts and shared frame-agent/glassworks_shelly_stargate_lib.sh.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
REPO="$(cd "$ROOT/../../../.." && pwd)"
FRAME_AGENT="$REPO/frame-agent"
if [ -n "${GW_TEST_SCRIPTS:-}" ]; then
  ROOT="$GW_TEST_SCRIPTS"
  FRAME_AGENT="$GW_TEST_SCRIPTS"
fi
if [ -z "${SH:-}" ]; then
  for s in mksh dash sh; do if command -v "$s" >/dev/null; then SH=$(command -v "$s"); break; fi; done
fi
echo "Running X1i root tests under $SH"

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
for s in "$FRAME_AGENT/glassworks_shelly_stargate_lib.sh" "$ROOT/glassworks_frame.sh" "$ROOT/glassworks_agent.sh"; do
  check "syntax $(basename "$s")" "$SH" -n "$s"
done

# 2. Verify frame_boot clears Stargate owner XML, preserves Glassworks owner XML, and masks /system/etc/stargate
SYS="$T/sys"; ETC="$T/stargate-etc"; RUN="$T/run"; STATE="$T/state"; BIN="$T/bin"
mkdir -p "$SYS" "$ETC" "$RUN" "$STATE" "$BIN"
cat > "$SYS/device_owner_2.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<root><device-owner package="cloud.shelly.stargate" /></root>
XML
cat > "$SYS/device_admins.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<admins><admin name="cloud.shelly.stargate/x" /></admins>
XML
cp "$SYS/device_owner_2.xml" "$ETC/device_owner_2.xml"
cp "$SYS/device_admins.xml" "$ETC/device_admins.xml"
echo "keep" > "$ETC/other.txt"
printf '#!/system/bin/sh\necho dpm "$@"\n' > "$T/dpm"

# Mock mount/umount/chown/chmod/restorecon/chcon
cat > "$BIN/mount" <<'EOF'
#!/bin/sh
echo "mount $*" >> "$MOCK_LOG"
exit 0
EOF
cat > "$BIN/umount" <<'EOF'
#!/bin/sh
exit 1
EOF
for c in chown chmod restorecon chcon; do
  printf '#!/bin/sh\nexit 0\n' > "$BIN/$c"
done
chmod +x "$BIN"/*

MOCK_LOG="$T/mock.log" PATH="$BIN:$PATH" \
  GW_SHELLY_LIB="$FRAME_AGENT/glassworks_shelly_stargate_lib.sh" \
  GW_SYSTEM_DIR="$SYS" GW_STARGATE_ETC="$ETC" GW_RUN="$RUN" GWA_DIR="$STATE" \
  GW_DPM="$T/dpm" GW_APP_DATA="$T/nonexistent-app-data" GW_MOUNTS="$T/empty-mounts" \
  "$SH" -c '
    . "$1"
    say() { :; }
    frame_boot
    echo "FRAME_ID=$FRAME_ID PKG=$PKG"
  ' _ "$ROOT/glassworks_frame.sh" > "$T/out.txt"

assert_eq "$(cat "$T/out.txt")" "FRAME_ID=shelly-wall-display-x1i PKG=dev.glassworks.shelly_x1i" "frame config loaded"
check "stargate device_owner_2.xml cleared to placeholder" grep -qx '<root />' "$SYS/device_owner_2.xml"
check "stargate device_admins.xml cleared to placeholder" grep -qx '<admins />' "$SYS/device_admins.xml"
check "stargate templates masked while keeping unrelated files" test -f "$RUN/stargate-etc/other.txt" -a ! -e "$RUN/stargate-etc/device_owner_2.xml"
check "dpm wrapper guards against cloud.shelly.stargate" grep -q 'cloud.shelly.stargate' "$RUN/dpm"

# 3. Verify Glassworks' own device_owner_2.xml and mixed device_admins.xml are NEVER clobbered
cat > "$SYS/device_owner_2.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<root><device-owner package="dev.glassworks.shelly_x1i" /></root>
XML
cat > "$SYS/device_admins.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<admins>
<admin name="cloud.shelly.stargate/x" />
<admin name="com.example.other/Admin" />
</admins>
XML
mkdir -p "$T/app-data"
MOCK_LOG="$T/mock.log" PATH="$BIN:$PATH" \
  GW_SHELLY_LIB="$FRAME_AGENT/glassworks_shelly_stargate_lib.sh" \
  GW_SYSTEM_DIR="$SYS" GW_RUN="$RUN" GWA_DIR="$STATE" \
  GW_APP_DATA="$T/app-data" GW_MOUNTS="$T/empty-mounts" \
  "$SH" -c '. "$1"; say() { :; }; frame_boot_late' _ "$ROOT/glassworks_frame.sh"
check "Glassworks device_owner_2.xml preserved" grep -q 'dev.glassworks.shelly_x1i' "$SYS/device_owner_2.xml"
check "mixed device_admins.xml preserves unrelated admin" grep -q 'com.example.other/Admin' "$SYS/device_admins.xml"

# 4. Verify x1i_zram_tune resizes a 484 MiB zram0 to 1024 MiB and leaves an already-sized zram0 untouched
ZSYS="$T/zram-sys"; mkdir -p "$ZSYS"
echo "507310080" > "$ZSYS/disksize"
echo "lzo [lz4]" > "$ZSYS/comp_algorithm"
: > "$ZSYS/reset"
for c in swapoff mkswap swapon log; do
  cat > "$BIN/$c" <<EOF
#!/bin/sh
echo "$c \$*" >> "$T/zram.log"
exit 0
EOF
done
chmod +x "$BIN"/*
cat > "$T/agent_stub.sh" <<'EOF'
gw_prepare_dir() { :; }
gw_announce_agent() { :; }
tz_start() { :; }
portal_start() { :; }
ov_apply() { :; }
adb_harden() { :; }
adb_restore() { :; }
adb_start() { :; }
adb_request() { :; }
adb_dialog_close() { :; }
adb_list() { :; }
bt_publish() { :; }
loops_stop() { :; }
adb_sleep() { :; }
EOF
cat > "$T/sg_stub.sh" <<'EOF'
stargate_owner_cleanup() { :; }
EOF
PATH="$BIN:$PATH" GW_AGENT_LIB="$T/agent_stub.sh" GW_SHELLY_LIB="$T/sg_stub.sh" \
  GW_ZRAM_DEV="$T/zram0" GW_ZRAM_SYS="$ZSYS" GWA_ONCE=1 \
  "$SH" "$ROOT/glassworks_agent.sh"
assert_eq "$(cat "$ZSYS/disksize")" "1073741824" "zram0 resized from 484 MiB to 1024 MiB"
check "zram0 swapoff/mkswap/swapon ran" grep -q "swapon $T/zram0" "$T/zram.log"
: > "$T/zram.log"
PATH="$BIN:$PATH" GW_AGENT_LIB="$T/agent_stub.sh" GW_SHELLY_LIB="$T/sg_stub.sh" \
  GW_ZRAM_DEV="$T/zram0" GW_ZRAM_SYS="$ZSYS" GWA_ONCE=1 \
  "$SH" "$ROOT/glassworks_agent.sh"
assert_eq "$(cat "$T/zram.log")" "" "already-1024 MiB zram0 skipped without swapoff"
echo 0 > "$ZSYS/disksize"
: > "$T/zram.log"
PATH="$BIN:$PATH" GW_AGENT_LIB="$T/agent_stub.sh" GW_SHELLY_LIB="$T/sg_stub.sh" \
  GW_ZRAM_DEV="$T/zram0" GW_ZRAM_SYS="$ZSYS" GWA_ONCE=1 \
  "$SH" "$ROOT/glassworks_agent.sh"
assert_eq "$(cat "$ZSYS/disksize")" "1073741824" "uninitialized 0-byte zram0 sized to 1024 MiB without swapoff"
check "uninitialized zram0 skipped swapoff" sh -c '! grep -q "^swapoff " "'"$T/zram.log"'"'

echo "X1i root tests: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
