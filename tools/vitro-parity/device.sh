#!/usr/bin/env bash
# Vitro's device parity run, start to finish (MIT): builds engine-vitro's androidTest APK for the emulator's ABI, draws
# every selected corpus card in GeckoView and in Vitro on that emulator (device.mjs), at a spread of card widths on one
# canvas, and compares them (DeviceParityReportTest), failing on a difference its known list (device-known.json)
# doesn't hold. README.md, "On the device".
#
# What it touches: the emulator chosen by --serial, DEVPARITY_SLOTS, or ANDROID_SERIAL (device.mjs refuses a real
# device; see its header for what it changes there and puts back), the fake HA and a control server on 127.0.0.1,
# the build output, --out, and (when slot locking is active) per-slot lock/meta/bad files under DEVPARITY_LOCK_DIR.
# It runs adb as ADB names it, through the server its environment names: on a computer with panels on USB, start your
# own first, with USB and mDNS off, e.g.
#   export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=5081
#
#   tools/vitro-parity/device.sh [--cases 'tile-*,m-entities-*'] [--cases-file FILE] [--shard 0/4] [--out DIR] [--apk PATH]
#                                [--serial SERIAL] [--no-install] [--compare-only] [--no-compare]
#                                [--update-known | --prune-known] [--affected FILE]
#
# Environment:
#   ADB: adb binary (default: adb). ANDROID_SERIAL: target emulator serial (when --serial and DEVPARITY_SLOTS are unset).
#   DEVPARITY_SLOTS: comma-separated emulator serials (e.g. emulator-5584,emulator-5586); picks whichever healthy slot is
#     free first using kernel fd-based flock under DEVPARITY_LOCK_DIR (default /tmp). Never wrap device.sh in an outer
#     emulator lock: device.sh builds the APK under GRADLE_LOCK first, releases it, then acquires an emulator slot.
#   GRADLE_LOCK: optional lockfile path for `flock` around Gradle invocations only (never held while device.mjs draws).
#   GRADLE_NO_DAEMON=1: pass --no-daemon to Gradle (recommended on shared machines).
#   DEVPARITY_TIMEOUT_BASE / _PER_CASE / _MAX: draw timeout formula (default 180 + 60*cases, capped at 1800 s).
#   DEVPARITY_IDLE_TIMEOUT: no-progress watchdog seconds (default 300 s).
#   DEVPARITY_HEALTH_TIMEOUT: adb boot_completed health check timeout on draw timeout (default 15 s).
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
serial_override=""
cases_arg=""
cases_file=""
known=0 prune=0 affected=""
compare=1 draw=1
pass=()
while [ $# -gt 0 ]; do
  case "$1" in
    --out) out=$2; shift 2 ;;
    --apk) apk=$2; shift 2 ;;
    --serial) serial_override=$2; shift 2 ;;
    --update-known) known=1; shift ;;
    --prune-known) prune=1; shift ;;
    --affected) affected=$2; shift 2 ;;
    --compare-only) draw=0; shift ;;
    --no-compare) compare=0; shift ;;
    --no-install) pass+=("$1"); shift ;;
    --cases) cases_arg=$2; pass+=("$1" "$2"); shift 2 ;;
    --cases-file) cases_file=$2; pass+=("$1" "$2"); shift 2 ;;
    --shard|--max-cards|--max-islands|--max-island-area|--timeout) pass+=("$1" "$2"); shift 2 ;;
    -h|--help) sed -n '2,36p' "$0"; exit 0 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
if [ "$known" = 1 ] && [ "$prune" = 1 ]; then echo "--update-known and --prune-known: one or the other" >&2; exit 2; fi
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac

ADB=${ADB:-adb}
LOCK_DIR=${DEVPARITY_LOCK_DIR:-/tmp}
TIMEOUT_BASE=${DEVPARITY_TIMEOUT_BASE:-180}
TIMEOUT_PER_CASE=${DEVPARITY_TIMEOUT_PER_CASE:-60}
TIMEOUT_MAX=${DEVPARITY_TIMEOUT_MAX:-1800}
IDLE_TIMEOUT=${DEVPARITY_IDLE_TIMEOUT:-300}
HEALTH_TIMEOUT=${DEVPARITY_HEALTH_TIMEOUT:-15}
WATCH_INTERVAL=${DEVPARITY_WATCH_INTERVAL:-5}
POLL_INTERVAL=${DEVPARITY_POLL_INTERVAL:-1}

gradle=("$repo/gradlew" --max-workers=2)
if [ "${GRADLE_NO_DAEMON:-0}" = 1 ]; then gradle+=(--no-daemon); fi
if [ -n "${GRADLE_LOCK:-}" ]; then gradle=(flock "$GRADLE_LOCK" "${gradle[@]}"); fi

slot_key() {
  local s=$1
  s=${s#emulator-}
  printf '%s' "$s" | tr -c 'A-Za-z0-9._-' '_'
}

slot_avd_name() {
  case "$1" in
    5584) echo "gw_devparity_api29" ;;
    5586) echo "gw_devparity_api29_b" ;;
    *) echo "<avd>" ;;
  esac
}

slot_reboot_hint() {
  local s=$1 key avd bad
  key=$(slot_key "$s")
  avd=$(slot_avd_name "$key")
  bad="$LOCK_DIR/gw-devparity-${key}.bad"
  cat <<EOF
To reboot slot $s and clear its bad marker:
  "\$ADB" -s $s emu kill </dev/null || true
  setsid -f "\$ANDROID_HOME/emulator/emulator" -avd $avd -port $key -cores 3 -no-window -gpu swangle_indirect -no-snapshot -noaudio -no-boot-anim -skin 1620x8100 -timezone America/Chicago </dev/null >/tmp/gw-devparity-emu-${key}.log 2>&1
  "\$ADB" -s $s wait-for-device </dev/null
  rm -f "$bad"
EOF
}

run_with_timeout_cmd() {
  local secs=$1; shift
  if command -v timeout >/dev/null 2>&1; then
    timeout "$secs" "$@"
  else
    "$@"
  fi
}

count_selected_cases() {
  if [ -n "$cases_file" ] && [ -f "$cases_file" ]; then
    local n
    n=$(grep -cvE '^[[:space:]]*(#|$)' "$cases_file" || true)
    echo "${n:-1}"
    return
  fi
  if [ -n "$cases_arg" ] && command -v python3 >/dev/null 2>&1; then
    python3 - "$repo/engines/engine-vitro/src/test/parity/corpus" "$cases_arg" <<'PY'
import fnmatch, os, sys
corpus_dir, spec = sys.argv[1], sys.argv[2]
pats = [p.strip() for p in spec.split(",") if p.strip()]
ids = []
if os.path.isdir(corpus_dir):
    ids = [f[:-5] for f in os.listdir(corpus_dir) if f.endswith(".json")]
matched = [cid for cid in ids if any(fnmatch.fnmatchcase(cid, p) for p in pats)]
print(len(matched) if matched else max(1, len(pats)))
PY
    return
  fi
  if [ -d "$repo/engines/engine-vitro/src/test/parity/corpus" ]; then
    local total
    total=$(find "$repo/engines/engine-vitro/src/test/parity/corpus" -maxdepth 1 -name '*.json' 2>/dev/null | wc -l | tr -d ' ')
    echo "${total:-100}"
    return
  fi
  echo 100
}

current_branch() {
  local b=""
  if command -v git >/dev/null 2>&1; then
    b=$(git -C "$repo" rev-parse --abbrev-ref HEAD 2>/dev/null || true)
  fi
  if [ -z "$b" ] || [ "$b" = "HEAD" ]; then
    b=$(basename "$repo")
  fi
  printf '%s' "$b"
}

# Build slot list when slot management is active (DEVPARITY_SLOTS set, --serial passed, or ANDROID_SERIAL's slot lock exists).
use_slots=0
slots=()
if [ -n "$serial_override" ]; then
  use_slots=1
  slots=("$serial_override")
elif [ -n "${DEVPARITY_SLOTS:-}" ]; then
  use_slots=1
  IFS=',' read -r -a raw_slots <<< "$DEVPARITY_SLOTS"
  for s in "${raw_slots[@]}"; do
    s=$(printf '%s' "$s" | tr -d '[:space:]')
    [ -n "$s" ] && slots+=("$s")
  done
elif [ -n "${ANDROID_SERIAL:-}" ]; then
  serial_key=$(slot_key "$ANDROID_SERIAL")
  if [ -e "$LOCK_DIR/gw-devparity-${serial_key}.lock" ]; then
    use_slots=1
    slots=("$ANDROID_SERIAL")
  fi
fi

# In slot mode on shared hosts, refuse unsafe adb configurations that could see a USB panel (5037) or Clarity (5071).
if [ "$use_slots" = 1 ]; then
  case "${ANDROID_ADB_SERVER_PORT:-}" in
    ""|5037|5071)
      echo "device parity: refusing slot-mode run with ANDROID_ADB_SERVER_PORT=${ANDROID_ADB_SERVER_PORT:-unset} (5037 is USB/S1, 5071 is Clarity; use e.g. 5081)" >&2
      exit 2
      ;;
  esac
  if [ "${ADB_USB:-}" != "0" ]; then
    echo "device parity: refusing slot-mode run without ADB_USB=0 (ADB_USB=${ADB_USB:-unset}; USB panel safety)" >&2
    exit 2
  fi
fi

legacy_lock=""
if [ "$use_slots" = 1 ]; then
  if [ -n "${DEVPARITY_LEGACY_LOCK+x}" ]; then
    legacy_lock=$DEVPARITY_LEGACY_LOCK
  else
    legacy_lock="$LOCK_DIR/gw-devparity.lock"
  fi
fi

# Determine a healthy serial to probe ABI (read-only) before taking any emulator lock.
probe_abi() {
  if [ -n "${VITRO_DEVICE_ABI:-}" ]; then
    printf '%s' "$VITRO_DEVICE_ABI"
    return 0
  fi
  local candidates=()
  if [ "$use_slots" = 1 ]; then
    for s in ${slots[@]+"${slots[@]}"}; do
      local key
      key=$(slot_key "$s")
      [ -f "$LOCK_DIR/gw-devparity-${key}.bad" ] && continue
      candidates+=("$s")
    done
    if [ "${#candidates[@]}" -eq 0 ]; then
      candidates=(${slots[@]+"${slots[@]}"})
    fi
  elif [ -n "${ANDROID_SERIAL:-}" ]; then
    candidates=("$ANDROID_SERIAL")
  else
    candidates=("")
  fi
  for s in ${candidates[@]+"${candidates[@]}"}; do
    local cmd=("$ADB")
    [ -n "$s" ] && cmd+=(-s "$s")
    local abi
    abi=$(run_with_timeout_cmd "$HEALTH_TIMEOUT" "${cmd[@]}" shell getprop ro.product.cpu.abi </dev/null 2>/dev/null 8>&- 9>&- | tr -d '\r' || true)
    if [ -n "$abi" ]; then
      printf '%s' "$abi"
      return 0
    fi
  done
  return 1
}

# Phase 1: Build APK FIRST under GRADLE_LOCK only — never while holding an emulator slot lock.
if [ "$draw" = 1 ] && [ -z "$apk" ]; then
  abi=$(probe_abi || true)
  [ -n "$abi" ] || { echo "no emulator answers (ANDROID_SERIAL=${ANDROID_SERIAL:-unset}, DEVPARITY_SLOTS=${DEVPARITY_SLOTS:-unset})" >&2; exit 2; }
  "${gradle[@]}" -q :engine-vitro:assembleDebugAndroidTest "-PvitroDeviceAbi=$abi"
  apk="$repo/engines/engine-vitro/build/outputs/apk/androidTest/debug/engine-vitro-debug-androidTest.apk"
fi

wait_meta=""
slot_meta=""
sup_pid=""
cleanup_meta() {
  [ -n "$wait_meta" ] && rm -f "$wait_meta" || true
  [ -n "$slot_meta" ] && rm -f "$slot_meta" || true
}
on_term() {
  if [ -n "$sup_pid" ]; then
    kill -TERM "$sup_pid" 2>/dev/null || true
    wait "$sup_pid" 2>/dev/null || true
  fi
  exit 143
}
trap cleanup_meta EXIT
trap on_term TERM INT HUP

# Phase 2: Acquire a free healthy emulator slot (fd-based flock, kernel-released on exit/SIGKILL), then draw under
# total timeout + no-progress watchdog. Never hold GRADLE_LOCK here.
if [ "$draw" = 1 ]; then
  case_count=$(count_selected_cases)
  raw_timeout=$((TIMEOUT_BASE + TIMEOUT_PER_CASE * case_count))
  draw_timeout=$raw_timeout
  if [ "$draw_timeout" -gt "$TIMEOUT_MAX" ]; then
    draw_timeout=$TIMEOUT_MAX
    echo "device parity: warning: ${case_count} cases hit the ${TIMEOUT_MAX}s draw timeout cap (unclamped ${raw_timeout}s); split large runs with --shard i/n (e.g. --shard 0/2 and --shard 1/2)" >&2
  fi

  target_serial="${ANDROID_SERIAL:-}"
  chosen_key=""
  slot_locked=0
  legacy_locked=0
  branch_name=$(current_branch)

  if [ "$use_slots" = 1 ]; then
    mkdir -p "$LOCK_DIR"
    wait_meta="$LOCK_DIR/gw-devparity-wait.$$.meta"
    (
      umask 077
      {
        echo "pid=$$"
        echo "branch=$branch_name"
        echo "cwd=$repo"
        echo "cases=${cases_arg:-${cases_file:-full}}"
        echo "case_count=$case_count"
        echo "started_at=$(date +%s)"
      } > "$wait_meta"
    )

    while true; do
      healthy=()
      for s in ${slots[@]+"${slots[@]}"}; do
        key=$(slot_key "$s")
        [ -f "$LOCK_DIR/gw-devparity-${key}.bad" ] && continue
        healthy+=("$s")
      done

      if [ "${#healthy[@]}" -eq 0 ]; then
        echo "device parity: all configured emulator slots are marked bad:" >&2
        for s in ${slots[@]+"${slots[@]}"}; do
          key=$(slot_key "$s")
          echo "  --- $s ($LOCK_DIR/gw-devparity-${key}.bad) ---" >&2
          sed 's/^/  /' "$LOCK_DIR/gw-devparity-${key}.bad" >&2 || true
          slot_reboot_hint "$s" >&2
        done
        exit 2
      fi

      acquired=0
      for s in ${healthy[@]+"${healthy[@]}"}; do
        key=$(slot_key "$s")
        lock_file="$LOCK_DIR/gw-devparity-${key}.lock"
        ( umask 077; : >> "$lock_file" )
        exec 8>"$lock_file"
        if flock -n 8; then
          # Re-check .bad after acquiring the lock so a waiter never takes a slot marked bad right before release.
          if [ -f "$LOCK_DIR/gw-devparity-${key}.bad" ]; then
            exec 8>&-
            continue
          fi
          # For slot A (port 5584 only), also take legacy /tmp/gw-devparity.lock if present
          # so queued legacy runs drain safely without colliding with this slot.
          if [ -n "$legacy_lock" ] && [ -e "$legacy_lock" ] && [ "$key" = "5584" ]; then
            exec 9>"$legacy_lock"
            if ! flock -n 9; then
              exec 9>&-
              exec 8>&-
              continue
            fi
            if [ -f "$LOCK_DIR/gw-devparity-${key}.bad" ]; then
              exec 9>&-
              exec 8>&-
              continue
            fi
            legacy_locked=1
          fi
          target_serial="$s"
          chosen_key="$key"
          slot_locked=1
          acquired=1
          break
        fi
        exec 8>&-
      done

      [ "$acquired" = 1 ] && break
      sleep "$POLL_INTERVAL"
    done

    rm -f "$wait_meta"
    wait_meta=""
    export ANDROID_SERIAL="$target_serial"
    mkdir -p "$out"
    run_log="$out/device.log"
    ( umask 077; : > "$run_log" )
    slot_meta="$LOCK_DIR/gw-devparity-${chosen_key}.meta"
    (
      umask 077
      {
        echo "pid=$$"
        echo "serial=$target_serial"
        echo "branch=$branch_name"
        echo "cwd=$repo"
        echo "cases=${cases_arg:-${cases_file:-full}}"
        echo "case_count=$case_count"
        echo "started_at=$(date +%s)"
        echo "timeout_sec=$draw_timeout"
        echo "log_file=$run_log"
      } > "$slot_meta"
    )
    echo "device parity: acquired slot $target_serial (timeout ${draw_timeout}s for ${case_count} case(s), idle watchdog ${IDLE_TIMEOUT}s)"
  else
    mkdir -p "$out"
    run_log="$out/device.log"
    ( umask 077; : > "$run_log" )
  fi

  # Launch the Python supervisor WITH fds 8 and 9 inherited so the slot lock stays held for the exact lifetime of the
  # supervised draw (Popen's close_fds=True keeps fds 8 and 9 away from device.mjs). PR_SET_PDEATHSIG + TERM/INT/HUP
  # handlers + try/finally ensure device.mjs and its children are always killed before the lock is released.
  timeout_reason_file="$out/.timeout-reason"
  rm -f "$timeout_reason_file"
  set +e
  python3 - "$run_log" "$draw_timeout" "$IDLE_TIMEOUT" "$WATCH_INTERVAL" "$timeout_reason_file" "$$" \
    node "$here/device.mjs" --apk "$apk" --out "$out" ${pass[@]+"${pass[@]}"} \
    </dev/null <<'PY' &
import ctypes, os, select, signal, subprocess, sys, time

PR_SET_PDEATHSIG = 1

def _set_pdeathsig(sig, expected_ppid):
    if sys.platform != "linux":
        return
    try:
        libc = ctypes.CDLL("libc.so.6", use_errno=True)
        libc.prctl(PR_SET_PDEATHSIG, sig, 0, 0, 0)
    except Exception:
        return
    if os.getppid() != expected_ppid:
        os.kill(os.getpid(), sig)

run_log, draw_timeout, idle_timeout, watch_interval, reason_file, parent_pid = (
    sys.argv[1], float(sys.argv[2]), float(sys.argv[3]), float(sys.argv[4]), sys.argv[5], int(sys.argv[6]),
)
cmd = sys.argv[7:]

terminated_sig = None
def _on_signal(signum, _frame):
    global terminated_sig
    terminated_sig = signum

for _sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
    signal.signal(_sig, _on_signal)

_set_pdeathsig(signal.SIGTERM, parent_pid)

sup_pid = os.getpid()
def _child_preexec():
    _set_pdeathsig(signal.SIGKILL, sup_pid)

r_fd, w_fd = os.pipe()
proc = subprocess.Popen(
    cmd,
    stdin=subprocess.DEVNULL,
    stdout=w_fd,
    stderr=w_fd,
    close_fds=True,
    start_new_session=True,
    preexec_fn=_child_preexec,
)
os.close(w_fd)
os.set_blocking(r_fd, False)

start = time.monotonic()
last_progress = start
reason = None

def kill_group():
    for sig in (signal.SIGTERM, signal.SIGKILL):
        try:
            os.killpg(proc.pid, sig)
        except ProcessLookupError:
            break
        if sig == signal.SIGTERM:
            deadline = time.monotonic() + 1.0
            while proc.poll() is None and time.monotonic() < deadline:
                time.sleep(0.05)
            if proc.poll() is not None:
                break

try:
    with open(run_log, "wb") as lf:
        while True:
            if terminated_sig is not None:
                kill_group()
                break
            try:
                ready, _, _ = select.select([r_fd], [], [], min(watch_interval, 0.25))
            except InterruptedError:
                continue
            if ready:
                try:
                    chunk = os.read(r_fd, 65536)
                except BlockingIOError:
                    chunk = b""
                if chunk:
                    lf.write(chunk)
                    lf.flush()
                    sys.stdout.buffer.write(chunk)
                    sys.stdout.buffer.flush()
                    last_progress = time.monotonic()
                elif proc.poll() is not None:
                    break
            if proc.poll() is not None:
                while True:
                    try:
                        chunk = os.read(r_fd, 65536)
                    except BlockingIOError:
                        break
                    if not chunk:
                        break
                    lf.write(chunk)
                    lf.flush()
                    sys.stdout.buffer.write(chunk)
                    sys.stdout.buffer.flush()
                break
            now = time.monotonic()
            if now - start >= draw_timeout:
                reason = f"total draw timeout ({int(draw_timeout)}s exceeded)"
                kill_group()
                break
            if now - last_progress >= idle_timeout:
                reason = f"no progress for {int(idle_timeout)}s"
                kill_group()
                break
finally:
    if proc.poll() is None:
        kill_group()
    rc = proc.wait()
    os.close(r_fd)

if terminated_sig is not None:
    sys.exit(128 + terminated_sig)
if reason:
    with open(reason_file, "w", encoding="utf-8") as rf:
        rf.write(reason + "\n")
    sys.exit(124)
sys.exit(rc)
PY
  sup_pid=$!
  wait "$sup_pid"
  draw_rc=$?
  sup_pid=""
  set -e

  timeout_reason=""
  if [ -f "$timeout_reason_file" ]; then
    timeout_reason=$(cat "$timeout_reason_file")
    rm -f "$timeout_reason_file"
  fi

  if [ -n "$timeout_reason" ]; then
    echo "device parity: killed stalled run on ${target_serial:-default emulator}: $timeout_reason" >&2
    # Health check on timeout: close lock fds 8 and 9 so a newly spawned adb server never inherits them!
    hc_cmd=("$ADB")
    [ -n "$target_serial" ] && hc_cmd+=(-s "$target_serial")
    boot_ok=$(run_with_timeout_cmd "$HEALTH_TIMEOUT" "${hc_cmd[@]}" shell getprop sys.boot_completed </dev/null 2>/dev/null 8>&- 9>&- | tr -d '\r' || true)
    if [ "$boot_ok" != "1" ]; then
      if [ -n "$chosen_key" ]; then
        bad_file="$LOCK_DIR/gw-devparity-${chosen_key}.bad"
        (
          umask 077
          {
            echo "marked_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
            echo "serial=$target_serial"
            echo "avd=$(slot_avd_name "$chosen_key")"
            echo "reason=$timeout_reason; emulator health check failed (sys.boot_completed != 1 within ${HEALTH_TIMEOUT}s)"
          } > "$bad_file"
        )
        echo "device parity: marked slot $target_serial bad ($bad_file); next run will use another slot." >&2
        slot_reboot_hint "$target_serial" >&2
      else
        echo "device parity: emulator health check failed (sys.boot_completed != 1 within ${HEALTH_TIMEOUT}s); reboot the emulator." >&2
      fi
    else
      echo "device parity: emulator ${target_serial:-default} passed health check (sys.boot_completed=1); keeping slot healthy and releasing lock." >&2
    fi
    draw_rc=124
  fi

  # Release emulator slot locks BEFORE Phase 3 (Gradle compare).
  if [ "$slot_locked" = 1 ]; then
    rm -f "$slot_meta"
    slot_meta=""
    exec 8>&-
    slot_locked=0
  fi
  if [ "$legacy_locked" = 1 ]; then
    exec 9>&-
    legacy_locked=0
  fi

  if [ "$draw_rc" -ne 0 ]; then
    exit "$draw_rc"
  fi
fi

# Phase 3: Compare under GRADLE_LOCK only — emulator slot lock is already released.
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
