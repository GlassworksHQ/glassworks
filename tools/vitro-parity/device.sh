#!/usr/bin/env bash
# Vitro's device parity run, start to finish (MIT): builds engine-vitro's androidTest APK for the emulator's ABI, draws
# every selected corpus card in GeckoView and in Vitro on that emulator (device.mjs), at a spread of card widths on one
# canvas, and compares them (DeviceParityReportTest), failing on a difference its known list (device-known.json)
# doesn't hold. README.md, "On the device".
#
# What it touches: the one emulator ANDROID_SERIAL names (device.mjs refuses a real device; see its header for what
# it changes there and puts back), the fake HA and a control server on 127.0.0.1, the build output and --out.
# It runs adb as ADB names it, through the server its environment names: on a computer with panels on USB, start your
# own first, with USB and mDNS off, e.g.
#   export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=5099
#
#   tools/vitro-parity/device.sh [--cases 'tile-*,m-entities-*'] [--cases-file FILE] [--shard 0/4] [--out DIR] [--apk PATH]
#                                [--no-install] [--compare-only] [--no-compare] [--update-known | --prune-known] [--affected FILE]
#
# Environment:
#   ADB: adb binary (default: adb). ANDROID_SERIAL: target emulator serial.
#   GRADLE_LOCK: optional lockfile path for `flock` around Gradle invocations only (never held while device.mjs draws).
#   GRADLE_NO_DAEMON=1: pass --no-daemon to Gradle (recommended on shared machines).
#
# --update-known: rewrites device-known.json from this run (DeviceParityReportTest, -PvitroDeviceKnownUpdate): keeps
# every entry's issue, drops what matches now, and adds new differences without one, which backfill_known.py then
# numbers from the open issues' markers (the gate fails on a check with none until one is linked: also
# report_issues.py --write-device-known).
# --prune-known: drops only the stale checks from device-known.json, the ones this run passes by a clear margin
# (-PvitroDeviceKnownPrune), and the entries left with none; adds nothing.
# --affected FILE: the cases a pull request can affect, one per line (affected.py's): a stale check of one of them fails
# the run, as on CI (-PvitroDeviceAffected).
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
out="$repo/build/vitro-parity-device"
apk=""
known=0 prune=0 affected=""
compare=1 draw=1
pass=()
while [ $# -gt 0 ]; do
  case "$1" in
    --out) out=$2; shift 2 ;;
    --apk) apk=$2; shift 2 ;;
    --update-known) known=1; shift ;;
    --prune-known) prune=1; shift ;;
    --affected) affected=$2; shift 2 ;;
    --compare-only) draw=0; shift ;;
    --no-compare) compare=0; shift ;;
    --no-install) pass+=("$1"); shift ;;
    --cases|--cases-file|--shard|--max-cards|--max-islands|--max-island-area|--timeout) pass+=("$1" "$2"); shift 2 ;;
    -h|--help) sed -n '2,28p' "$0"; exit 0 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
if [ "$known" = 1 ] && [ "$prune" = 1 ]; then echo "--update-known and --prune-known: one or the other" >&2; exit 2; fi
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac
ADB=${ADB:-adb}
adb=("$ADB")
if [ -n "${ANDROID_SERIAL:-}" ]; then adb+=(-s "$ANDROID_SERIAL"); fi
gradle=("$repo/gradlew" --max-workers=2)
if [ "${GRADLE_NO_DAEMON:-0}" = 1 ]; then gradle+=(--no-daemon); fi
if [ -n "${GRADLE_LOCK:-}" ]; then gradle=(flock "$GRADLE_LOCK" "${gradle[@]}"); fi

if [ "$draw" = 1 ]; then
  if [ -z "$apk" ]; then
    abi=$("${adb[@]}" shell getprop ro.product.cpu.abi < /dev/null | tr -d '\r')
    [ -n "$abi" ] || { echo "no emulator answers (ANDROID_SERIAL=${ANDROID_SERIAL:-unset})" >&2; exit 2; }
    "${gradle[@]}" -q :engine-vitro:assembleDebugAndroidTest "-PvitroDeviceAbi=$abi"
    apk="$repo/engines/engine-vitro/build/outputs/apk/androidTest/debug/engine-vitro-debug-androidTest.apk"
  fi
  node "$here/device.mjs" --apk "$apk" --out "$out" ${pass[@]+"${pass[@]}"} < /dev/null
fi

if [ "$compare" = 1 ]; then
  props=("-PvitroDeviceParity=$out")
  [ "$known" = 1 ] && props+=("-PvitroDeviceKnownUpdate=true")
  [ "$prune" = 1 ] && props+=("-PvitroDeviceKnownPrune=true")
  if [ -n "$affected" ]; then
    case "$affected" in /*) ;; *) affected="$PWD/$affected" ;; esac
    props+=("-PvitroDeviceAffected=$affected")
  fi
  "${gradle[@]}" :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' "${props[@]}"
  if [ "$known" = 1 ]; then
    # The new checks name no issue yet: number them from the open issues' markers (reads GitHub; best effort, so a
    # desk without gh or a network leaves them for report_issues.py --write-device-known).
    python3 "$here/backfill_known.py" --reports "$repo/engines/engine-vitro/build/reports/vitro-parity-device" ||
      echo "device.sh: couldn't number the new checks; run tools/vitro-parity/backfill_known.py later" >&2
  fi
fi
