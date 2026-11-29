#!/usr/bin/env bash
# Vitro's device parity run, start to finish (MIT): builds engine-vitro's androidTest APK for the emulator's ABI, draws
# every selected corpus card in GeckoView and in Vitro on that emulator (device.mjs), and compares them
# (DeviceParityReportTest). README.md, "On the device".
#
# What it touches: the one emulator ANDROID_SERIAL names (device.mjs refuses a real device; see its header for what
# it changes there and puts back), the fake HA and a control server on 127.0.0.1, the build output and --out.
# It runs adb as ADB names it, through the server its environment names: on a computer with panels on USB, start your
# own first, with USB and mDNS off, e.g.
#   export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=5099
#
#   tools/vitro-parity/device.sh [--frames s1] [--cases 'tile-*,m-entities-*'] [--shard 0/4] [--out DIR]
#                                [--apk PATH] [--host-report DIR] [--compare-only] [--no-compare]
#
# --host-report: the host harness's report directory for the same cases (run.sh's, default
# engines/engine-vitro/build/reports/vitro-parity), so the report sorts each difference into device, host or both.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
out="$repo/build/vitro-parity-device"
apk=""
host=""
compare=1 draw=1
pass=()
while [ $# -gt 0 ]; do
  case "$1" in
    --out) out=$2; shift 2 ;;
    --apk) apk=$2; shift 2 ;;
    --host-report) host=$2; shift 2 ;;
    --compare-only) draw=0; shift ;;
    --no-compare) compare=0; shift ;;
    --frames|--cases|--shard|--max-cards|--timeout) pass+=("$1" "$2"); shift 2 ;;
    -h|--help) sed -n '2,18p' "$0"; exit 0 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac
ADB=${ADB:-adb}
adb=("$ADB")
if [ -n "${ANDROID_SERIAL:-}" ]; then adb+=(-s "$ANDROID_SERIAL"); fi
gradle=("$repo/gradlew" --max-workers=2)

if [ "$draw" = 1 ]; then
  if [ -z "$apk" ]; then
    abi=$("${adb[@]}" shell getprop ro.product.cpu.abi < /dev/null | tr -d '\r')
    [ -n "$abi" ] || { echo "no emulator answers (ANDROID_SERIAL=${ANDROID_SERIAL:-unset})" >&2; exit 2; }
    "${gradle[@]}" -q :engine-vitro:assembleDebugAndroidTest "-PvitroDeviceAbi=$abi"
    apk="$repo/engines/engine-vitro/build/outputs/apk/androidTest/debug/engine-vitro-debug-androidTest.apk"
  fi
  node "$here/device.mjs" --apk "$apk" --out "$out" "${pass[@]}" < /dev/null
fi

if [ "$compare" = 1 ]; then
  props=("-PvitroDeviceParity=$out")
  [ -n "$host" ] && props+=("-PvitroDeviceParityHost=$(cd "$host" && pwd)")
  "${gradle[@]}" :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' "${props[@]}"
fi
