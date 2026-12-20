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
  if [ "$1" = "$2" ]; then pass=$((pass+1)); echo "  PASS: $3"
  else fail=$((fail+1)); echo "  FAIL: $3 (got '$1', want '$2')" >&2; fi
}

# 1. Syntax check all scripts under POSIX shell
for s in "$FRAME_AGENT/glassworks_shelly_stargate_lib.sh" "$ROOT/glassworks_frame.sh" "$ROOT/glassworks_agent.sh"; do
  "$SH" -n "$s" && { pass=$((pass+1)); echo "  PASS: syntax $(basename "$s")"; } || { fail=$((fail+1)); echo "  FAIL: syntax $s" >&2; }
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
grep -qx '<root />' "$SYS/device_owner_2.xml" && { pass=$((pass+1)); echo "  PASS: stargate device_owner_2.xml cleared to placeholder"; } || { fail=$((fail+1)); echo "  FAIL: device_owner_2.xml not cleared" >&2; }
grep -qx '<admins />' "$SYS/device_admins.xml" && { pass=$((pass+1)); echo "  PASS: stargate device_admins.xml cleared to placeholder"; } || { fail=$((fail+1)); echo "  FAIL: device_admins.xml not cleared" >&2; }
[ -f "$RUN/stargate-etc/other.txt" ] && [ ! -e "$RUN/stargate-etc/device_owner_2.xml" ] && { pass=$((pass+1)); echo "  PASS: stargate templates masked while keeping unrelated files"; } || { fail=$((fail+1)); echo "  FAIL: stargate template mask" >&2; }
grep -q 'cloud.shelly.stargate' "$RUN/dpm" && { pass=$((pass+1)); echo "  PASS: dpm wrapper guards against cloud.shelly.stargate"; } || { fail=$((fail+1)); echo "  FAIL: dpm wrapper" >&2; }

# 3. Verify Glassworks' own device_owner_2.xml is NEVER cleared
cat > "$SYS/device_owner_2.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<root><device-owner package="dev.glassworks.shelly_x1i" /></root>
XML
mkdir -p "$T/app-data"
MOCK_LOG="$T/mock.log" PATH="$BIN:$PATH" \
  GW_SHELLY_LIB="$FRAME_AGENT/glassworks_shelly_stargate_lib.sh" \
  GW_SYSTEM_DIR="$SYS" GW_RUN="$RUN" GWA_DIR="$STATE" \
  GW_APP_DATA="$T/app-data" GW_MOUNTS="$T/empty-mounts" \
  "$SH" -c '. "$1"; say() { :; }; frame_boot_late' _ "$ROOT/glassworks_frame.sh"
grep -q 'dev.glassworks.shelly_x1i' "$SYS/device_owner_2.xml" && { pass=$((pass+1)); echo "  PASS: Glassworks device_owner_2.xml preserved"; } || { fail=$((fail+1)); echo "  FAIL: Glassworks owner clobbered" >&2; }

echo "X1i root tests: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
