#!/usr/bin/env bash
# One script for android-emulator-runner. Keep the draw status even if cleanup fails.
set -eu
trap 'python3 tools/vitro-parity/stop_ci_emulator.py || echo "::warning::Parity emulator cleanup failed."' EXIT
test "$ANDROID_SERIAL" = "emulator-$EMULATOR_PORT"
grep -Eq '^[[:space:]]*vm[.]heapSize[[:space:]]*=[[:space:]]*576[[:space:]]*$' "$ANDROID_AVD_HOME/test.avd/config.ini"

# If a wedged emulator needs restarting, recover on the runner's own port.
export EMULATOR_CMD="$ANDROID_HOME/emulator/emulator -port $EMULATOR_PORT -avd test -no-window -gpu swangle_indirect -no-snapshot -noaudio -no-boot-anim -skin 1620x8100 -timezone America/Chicago"
args=(--shard "$1/$SHARDS" --out build/vitro-parity-device)
if [[ -n "${DEVICE_CASES_FILE:-}" ]]; then
  args+=(--cases-file "$DEVICE_CASES_FILE")
fi
node tools/vitro-parity/device.mjs \
  --apk engines/engine-vitro/build/outputs/apk/androidTest/debug/engine-vitro-debug-androidTest.apk \
  "${args[@]}"
