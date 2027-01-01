#!/usr/bin/env bash
# profile.sh: why one reference view opens slowly, in about a minute (MIT). Docs: docs/perf.md, "Why a view opens
# slowly". Not a grade: it opens one view once and says where its open went.
#
# What it touches on the device, as run.sh's graded part does for one view:
#   - The kiosk's test hold (`--ez test_hold true`), ended on exit, and the fake Home Assistant's reference dashboard
#     as its test dashboard (`--es test_dashboard`), ended on exit. Its dashboard setting and sign-in don't change.
#   - Unless the app is compiled already, or with --no-compile: the app compiled as an update compiles it, as run.sh
#     does (frame-agent/glassworks_update.sh): the ProfileInstaller broadcast to the app (its baseline profile), then
#     `cmd package compile -m speed-profile -f`, as adb's shell; on Android 10 and 11 with adb root, profman writes the
#     baseline profile instead (through /data/local/tmp, removed after). A test install (`adb install -r`) skips both.
#     Its compiled code changes, as an update would leave it; no setting does.
#   - One restart of the app (force-stop, then `am start`; the app's own restart where Android ignores the force-stop),
#     back to the reference dashboard's start view, then the view opened once through the fake (no taps, swipes or
#     dialogs). Android's wake key before the restart.
#   - With --engine vitro|web: Settings → Labs → Vitro for the run (`--ez vitro`, which restarts the app), put back on
#     exit.
#   - With --simpleperf, as root (adb root, or su): `simpleperf record` of the app's process into /data/local/tmp,
#     its report, then the file removed. With --trace: a Perfetto config in /data/local/tmp and a trace in
#     /data/misc/perfetto-traces, pulled into --out and removed.
#   - One `adb reverse` (--port), removed on exit.
#   Read-only otherwise: getprop, /proc, dumpsys (package, dexopt, SurfaceFlinger, activity recents), logcat.
# adb as run.sh runs it: ADB names the binary, --serial (or ANDROID_SERIAL) the device, ANDROID_ADB_SERVER_PORT the
# server. It never starts or stops a server itself beyond what an adb command does.
# On this computer: the fake Home Assistant on 127.0.0.1:--port for the run (plain python3: no WebRTC peer and no
# camera video, so a view's cameras show no picture), and --out.
#
# Usage: tools/perf/profile.sh --view heavy [--frame aqara-s1-plus] [--engine vitro|web] [--no-compile] [--simpleperf]
#          [--trace] [--out DIR] [--serial S] [--package P] [--activity A] [--port 8089] [--capture-s 15]
# The app: --package, else the frame's (its frame data, the first one installed), else sh.edm.s1kiosk.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ADB="${ADB:-adb}"
VIEW="" FRAME="" ENGINE="" OUT="" PORT=8089 PACKAGE="" ACTIVITY="" CAPTURE_S=15 COMPILE=1
CAPTURES=()
SWITCH_SETTLE="${GW_PERF_SWITCH_SETTLE:-10}"

while [ $# -gt 0 ]; do
  case "$1" in
    --view) VIEW="$2"; shift 2 ;;
    --frame) FRAME="$2"; shift 2 ;;
    --engine) ENGINE="$2"; shift 2 ;;
    --no-compile) COMPILE=0; shift ;;
    --simpleperf) CAPTURES+=(--simpleperf); shift ;;
    --trace) CAPTURES+=(--trace); shift ;;
    --capture-s) CAPTURE_S="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --serial) export ANDROID_SERIAL="$2"; shift 2 ;;
    --package) PACKAGE="$2"; shift 2 ;;
    --activity) ACTIVITY="$2"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    -h|--help) sed -n '2,/^set -e/p' "$0" | grep '^#' | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done
# The reference views but the start view, which each profile opens from (dashboards.VIEWS: the graded ones, then the
# HLS copies).
VIEWS=$(python3 -c 'import json,sys; t = json.load(open(sys.argv[1])); print(" ".join(t["ORDER"] + list(t.get("FALLBACK", {}))))' "$HERE/page/tiers.json")
[ -n "$VIEW" ] || { echo "--view is required: one of $VIEWS" >&2; exit 2; }
[[ " $VIEWS " == *" $VIEW "* ]] || { echo "--view $VIEW isn't a reference view: one of $VIEWS" >&2; exit 2; }
[ -z "$ENGINE" ] || [ "$ENGINE" = web ] || [ "$ENGINE" = vitro ] || { echo "--engine is web or vitro" >&2; exit 2; }
OUT="${OUT:-profile-$VIEW-$(date +%Y%m%d-%H%M%S)}"
mkdir -p "$OUT"
export ADB

run() { python3 "$HERE/perfrun.py" "$@" --package "$PACKAGE" ${ACTIVITY:+--activity "$ACTIVITY"} --frame "${FRAME:-unknown}" --out "$OUT"; }
log() { echo "[$(date +%H:%M:%S)] $*" >&2; }
installed() { [[ $("$ADB" shell pm path "$1" | tr -d '\r') == *package:* ]]; }

"$ADB" get-state >/dev/null || { echo "no device" >&2; exit 1; }
if [ -z "$PACKAGE" ]; then           # as run.sh picks it
  FRAME_PACKAGES=$(python3 -c 'import sys; sys.path.insert(0, sys.argv[1]); import perflib
print(" ".join(perflib.frame_packages(sys.argv[2], sys.argv[3])))' "$HERE" "$HERE/../../frames" "$FRAME")
  for p in $FRAME_PACKAGES sh.edm.s1kiosk; do
    if installed "$p"; then PACKAGE=$p; break; fi
  done
  [ -n "$PACKAGE" ] || read -r PACKAGE _ <<< "$FRAME_PACKAGES sh.edm.s1kiosk"
fi
installed "$PACKAGE" || { echo "$PACKAGE is not installed" >&2; exit 1; }
python3 "$HERE/clock.py" --check || exit 2
if [ -z "$ACTIVITY" ]; then
  COMPONENT=$(run activity) || exit 2
  ACTIVITY=${COMPONENT#*/}
fi


# Check the frontend and port before taking the hold.
python3 "$HERE/hafrontend.py" >/dev/null
HA_URL="http://127.0.0.1:$PORT"
if curl -s -o /dev/null --connect-timeout 1 --max-time 3 "$HA_URL/manifest.json"; then
  echo "port $PORT is already in use (a run.sh or profile.sh fake?); stop it or use --port" >&2
  exit 2
fi

SERVER_PID="" SWITCHED=0 REVERSED=0 ENGINE_WAS="" HELD=0
restore_engine() {
  [ -n "$ENGINE_WAS" ] || return 0
  local want=web k said=""
  [ "$ENGINE_WAS" = true ] && want=vitro
  log "putting Settings → Labs → Vitro back ($ENGINE_WAS; the app restarts)"
  # The app may be starting just now (the exit's own restart) and not answer, or not switch, at once (#1062): three
  # tries, each with the test hold again, which is what it answers to (perfrun.py engine).
  for k in 1 2 3; do
    [ "$k" = 1 ] || sleep "$SWITCH_SETTLE"
    if said=$(run engine --want "$want" --settle "$SWITCH_SETTLE" 2>&1 >/dev/null); then
      ENGINE_WAS=""
      return 0
    fi
    said=${said##*$'\n'}
    [ "$k" = 3 ] || log "Vitro isn't back yet ($k/3): ${said:-no reason given}; trying again"
  done
  log "COULD NOT put Vitro back in 3 tries, the last one: ${said:-no reason given}"
  log "send it yourself: adb shell am start -n $PACKAGE/$ACTIVITY --ez vitro $ENGINE_WAS"
}
cleanup() {
  local status=$?
  if [ "$SWITCHED" = 1 ]; then
    if run testdash --off; then
      SWITCHED=0
    else
      log "COULD NOT end the test dashboard; send it yourself: adb shell am start -n $PACKAGE/$ACTIVITY --es test_dashboard \"''\""
    fi
  fi
  [ -n "$SERVER_PID" ] && kill "$SERVER_PID" 2>/dev/null || true
  [ "$REVERSED" = 1 ] && { "$ADB" reverse --remove "tcp:$PORT" 2>/dev/null || true; }
  restore_engine
  # Only a hold this script started: one that was on already is another run's, and stays as it was.
  [ "$HELD" = 1 ] && { run hold --off >/dev/null 2>&1 || true; }
  [ "$SWITCHED" = 0 ] && [ -z "$ENGINE_WAS" ] || exit 3
  exit "$status"
}
trap cleanup EXIT

HOLD_OUT=$(run hold) || { echo "$PACKAGE didn't take Clarity's test hold (--ez test_hold true): install an app built from main after #240" >&2; exit 2; }
if [[ $HOLD_OUT == *renewed* ]]; then
  log "a test hold was on already (another run's?): it stays on after this one"
else
  HELD=1
fi
SAID_ENGINE=$(python3 -c 'import json,sys; print(json.loads(sys.argv[1]).get("engine") or "")' "$HOLD_OUT")
if [ -n "$ENGINE" ] && [ "$ENGINE" != "${SAID_ENGINE:-web}" ]; then
  ENGINE_WAS=$(python3 -c 'import json,sys; v = json.loads(sys.argv[1]).get("vitro_setting"); print("" if v is None else str(v).lower())' "$HOLD_OUT")
  log "switching the kiosk to $ENGINE (Settings → Labs → Vitro; the app restarts)"
  ENG_OUT=$(run engine --want "$ENGINE" --settle "$SWITCH_SETTLE") || { echo "$PACKAGE didn't switch to $ENGINE" >&2; exit 2; }
  python3 -c 'import json,sys; sys.exit(0 if json.loads(sys.argv[1])["changed"] else 1)' "$ENG_OUT" || ENGINE_WAS=""
fi
ENGINE="${ENGINE:-${SAID_ENGINE:-web}}"
export GW_PERF_ENGINE="$ENGINE"

# device.json, with how ART compiled the app; then, unless --no-compile, the app compiled as an update does when it
# isn't yet (device.json's compile: the state before and after). The restart below starts it on that code.
run device $([ "$COMPILE" = 1 ] || echo --no-compile)
HEAD_LAYOUT=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["head"])' "$OUT/device.json")
python3 "$HERE/fakeha.py" --head "$HEAD_LAYOUT" --port "$PORT" --bind 127.0.0.1 --log "$OUT/fakeha.jsonl" >"$OUT/server.log" 2>&1 &
SERVER_PID=$!
for _ in $(seq 1 60); do curl -s -o /dev/null --connect-timeout 1 --max-time 3 "$HA_URL/manifest.json" && break; sleep 0.5; done
kill -0 "$SERVER_PID" 2>/dev/null || { echo "the fake Home Assistant didn't start; see $OUT/server.log" >&2; exit 2; }

if [ "$COMPILE" = 1 ]; then
  run compile --if-needed
fi
VSYNC=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["display"]["vsync_ms"] or 16.667)' "$OUT/device.json")

reverse_err=$("$ADB" reverse "tcp:$PORT" "tcp:$PORT" 2>&1 >/dev/null) || { echo "adb reverse failed: ${reverse_err:-no reason given}" >&2; exit 2; }
REVERSED=1

# The test dashboard asks the app for the main thread's time between frames too (ClarityFrames.MAIN_THREAD_QUERY):
# Looper's message log, which graded runs leave off. It lasts as long as the test dashboard.
SWITCHED=1
run testdash --url "$HA_URL/clarity-ref/start?clarity_main_thread=1" >/dev/null || {
  echo "$PACKAGE didn't take Clarity's test dashboard (--es test_dashboard): install an app built from main after it came in" >&2
  exit 2
}
log "opening $VIEW once on $ENGINE, from a restart to the start view"
run profile --view "$VIEW" --url "$HA_URL" --vsync "$VSYNC" --capture-s "$CAPTURE_S" ${CAPTURES[@]+"${CAPTURES[@]}"}
log "profile: $OUT/profile.json"
