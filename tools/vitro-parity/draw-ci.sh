#!/usr/bin/env bash
# CI only. Own the emulator through shutdown so no action waits on its pipes or repeats emu kill (#2355).
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$ANDROID_SERIAL" == "emulator-$EMULATOR_PORT" ]]
[[ "$EMULATOR_PORT" =~ ^[1-9][0-9]{2}[02468]$ ]]
(( EMULATOR_PORT >= 5554 && EMULATOR_PORT <= 5682 ))

boot_timeout=${EMULATOR_BOOT_TIMEOUT:-600}
[[ "$boot_timeout" =~ ^[1-9][0-9]{0,2}$ ]]
(( boot_timeout <= 600 ))

image='system-images;android-29;default;x86_64'
image_dir="$ANDROID_HOME/${image//;//}"
# Whether each package sdk-pins.txt lists is on the machine at its revision: a runner's own copy may not be (#4113).
pinned() {
  local pkg revision
  while read -r pkg revision _; do
    if [[ -z "$pkg" || "$pkg" == '#'* ]]; then continue; fi
    grep -qE "^Pkg\.Revision *= *${revision//./\\.} *$" "$ANDROID_HOME/${pkg//;//}/source.properties" || return 1
  done < "${SDK_PINS:-tools/vitro-parity/sdk-pins.txt}"
}
if [[ -f "$ANDROID_HOME/emulator/package.xml" && -f "$image_dir/package.xml" ]] && pinned; then
  echo "Emulator and $image are already here, at their pinned revisions."
else
  # A truncated download is tried again, a bounded number of times; nothing after it is (#2836).
  bash tools/vitro-parity/sdk-install.sh emulator "$image"
fi
sed -s -n 's/^Pkg\.Revision/Installed revision of the emulator, then its image/p' "$ANDROID_HOME/emulator/source.properties" "$image_dir/source.properties" || true
ANDROID_AVD_HOME=$(mktemp -d "$RUNNER_TEMP/parity-avd.XXXXXXXX")
export ANDROID_AVD_HOME
echo "Creating AVD. Cold boot, no AVD cache, snapshots disabled."
avdmanager create avd --force -n test --package "$image" <<< no

# Replace the profile defaults. The driver also checks Runtime.maxMemory() on every app start (#2014).
config="$ANDROID_AVD_HOME/test.avd/config.ini"
sed -Ei '/^[[:space:]]*(hw[.]cpu[.]ncore|hw[.]ramSize|disk[.]dataPartition[.]size|vm[.]heapSize)[[:space:]]*=/d' "$config"
cat >> "$config" <<'EOF'
hw.cpu.ncore=2
hw.ramSize=4096M
disk.dataPartition.size=4096M
vm.heapSize=576
EOF
grep -qx 'vm[.]heapSize=576' "$config"

# One launch command for boot and device.mjs recovery. The 1.5x canvas fits a full batch.
# swiftshader_indirect wedged the GPU on Bubble Card screens (#1064).
emulator=("$ANDROID_HOME/emulator/emulator" -port "$EMULATOR_PORT" -avd test -no-window
          -gpu swangle_indirect -no-snapshot -noaudio -no-boot-anim -skin 1620x8100 -timezone America/Chicago)
printf -v EMULATOR_CMD '%q ' "${emulator[@]}"
export EMULATOR_CMD

# Keep raw SDK output in runner temp. Upload the filtered copy with the shard even on failure.
out=build/vitro-parity-device
mkdir -p "$out"
booted=false
finish() {
  timeout -k 5s 45s python3 tools/vitro-parity/stop_ci_emulator.py || echo "::warning::Parity emulator cleanup failed."
  # QEMU can print the adb public key, authentication details and local network addresses.
  sed -E '/(key|token|password|secret|serial|auth|([0-9]{1,3}\.){3}[0-9]{1,3}|([[:xdigit:]]{0,4}:){3})/Id' \
    "$RUNNER_TEMP/parity-emulator.log" > "$out/parity-emulator.log" || echo "::warning::Could not save emulator log."
  if [[ "$booted" == false ]]; then
    tail -n 100 "$out/parity-emulator.log" || echo "::warning::No emulator log available."
  fi
}
trap finish EXIT
echo "Starting emulator."
"${emulator[@]}" </dev/null >"$RUNNER_TEMP/parity-emulator.log" 2>&1 &
pid=$!
start=$SECONDS
adb_shell() {
  timeout -k 2s 15s adb -s "$ANDROID_SERIAL" shell "$@"
}
until [[ "$(adb_shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; do
  if ! kill -0 "$pid" 2>/dev/null || (( SECONDS - start >= boot_timeout )); then
    echo "::error::Parity emulator exited or did not boot within $boot_timeout seconds."
    exit 1
  fi
  sleep 2
done
booted=true
echo "Emulator booted. Cold boot took $((SECONDS - start)) seconds."
adb_shell input keyevent 82
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb_shell settings put global "$scale" 0.0
done

args=(--shard "$1/$SHARDS" --out "$out")
if [[ -n "${DEVICE_CASES_FILE:-}" ]]; then
  args+=(--cases-file "$DEVICE_CASES_FILE")
fi
if [[ -n "${WEB_CACHE_DIR:-}" ]]; then
  args+=(--web-cache "$WEB_CACHE_DIR" --web-cache-mode "${WEB_CACHE_MODE:-read}")
  # The run that stored the set.
  if [[ "${WEB_CACHE_FROM:-}" =~ ^[0-9]+$ ]]; then args+=(--web-cache-from "$WEB_CACHE_FROM"); fi
  if [[ -n "${WEB_CACHE_KEY:-}" ]]; then args+=(--web-cache-key "$WEB_CACHE_KEY"); fi
  if [[ "${WEB_CACHE_PROVE:-}" == true ]]; then args+=(--web-cache-prove true); fi
fi
node tools/vitro-parity/device.mjs \
  --apk engines/engine-vitro/build/outputs/apk/androidTest/debug/engine-vitro-debug-androidTest.apk \
  "${args[@]}"
