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
#   DEVPARITY_SLOTS: comma-separated emulator serials (e.g. emulator-5584,emulator-5586); picks whichever healthy attached
#     slot is free first using kernel fd-based flock under DEVPARITY_LOCK_DIR (default /tmp). Never wrap device.sh in an
#     outer emulator lock: device.sh builds the APK under GRADLE_LOCK first, releases it, then acquires an emulator slot.
#   GRADLE_LOCK: optional lockfile path for `flock` around Gradle invocations only (never held while device.mjs draws).
#   GRADLE_NO_DAEMON=1: pass --no-daemon to Gradle (recommended on shared machines).
#   DEVPARITY_TIMEOUT_BASE / _PER_CASE / _MAX: draw timeout formula (default 360 + 60*cases, capped at 1800 s).
#   DEVPARITY_TIMEOUT_PER_SCREEN: once device.mjs names the screens it plans, the budget grows to 360 + 60*screens
#     (capped the same) when that's more: a More Info case is drawn as ~4-5 screens, so cases alone undercount (#2945).
#   DEVPARITY_IDLE_TIMEOUT: no-progress watchdog seconds (default 300 s).
#   DEVPARITY_HEALTH_TIMEOUT: per-command adb timeout during health checks (default 15 s).
#   DEVPARITY_HEALTH_WAIT: max seconds to poll wait-for-device/boot_completed on any non-zero draw exit before marking a slot bad (default 180 s).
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
out_explicit=0
apk=""
serial_override=""
cases_arg=""
cases_file=""
shard_arg=""
known=0 prune=0 affected=""
compare=1 draw=1
pass=()
while [ $# -gt 0 ]; do
  case "$1" in
    --out) out=$2; out_explicit=1; shift 2 ;;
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
    --shard) shard_arg=$2; pass+=("$1" "$2"); shift 2 ;;
    --max-cards|--max-islands|--max-island-area|--timeout) pass+=("$1" "$2"); shift 2 ;;
    -h|--help) sed -n '2,/^set -euo/{/^set -euo/!p}' "$0"; exit 0 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
if [ "$known" = 1 ] && [ "$prune" = 1 ]; then echo "--update-known and --prune-known: one or the other" >&2; exit 2; fi
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac

ADB=${ADB:-adb}
LOCK_DIR=${DEVPARITY_LOCK_DIR:-/tmp}
TIMEOUT_BASE=${DEVPARITY_TIMEOUT_BASE:-360}
TIMEOUT_PER_CASE=${DEVPARITY_TIMEOUT_PER_CASE:-60}
TIMEOUT_MAX=${DEVPARITY_TIMEOUT_MAX:-1800}
TIMEOUT_PER_SCREEN=${DEVPARITY_TIMEOUT_PER_SCREEN:-60}
IDLE_TIMEOUT=${DEVPARITY_IDLE_TIMEOUT:-300}
HEALTH_TIMEOUT=${DEVPARITY_HEALTH_TIMEOUT:-15}
HEALTH_WAIT=${DEVPARITY_HEALTH_WAIT:-180}
HEALTH_POLL=${DEVPARITY_HEALTH_POLL:-5}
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
To boot/reboot slot $s and clear any bad marker:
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
    python3 - "$secs" "$@" <<'PY'
import subprocess, sys
secs = float(sys.argv[1])
try:
    p = subprocess.run(sys.argv[2:], timeout=secs)
    sys.exit(p.returncode)
except subprocess.TimeoutExpired:
    sys.exit(124)
PY
  fi
}

attached_devices() {
  run_with_timeout_cmd "$HEALTH_TIMEOUT" "$ADB" devices </dev/null 2>/dev/null 8>&- 9>&- |
    awk 'NR > 1 && $2 == "device" { print $1 }' || true
}

is_slot_attached() {
  local target=$1 dev_list=$2
  # No pipe: grep stops at the match, printf's write then fails, and with pipefail so did the check.
  grep -qxF "$target" <<< "$dev_list"
}

count_selected_cases() {
  local corpus_dir="$repo/engines/engine-vitro/src/test/parity/corpus"
  if command -v python3 >/dev/null 2>&1; then
    python3 - "$corpus_dir" "$cases_arg" "$cases_file" <<'PY'
import fnmatch, os, sys
corpus_dir, cases_arg, cases_file = sys.argv[1], sys.argv[2], sys.argv[3]
pats = []
if cases_arg:
    pats.extend(p.strip() for p in cases_arg.split(",") if p.strip())
if cases_file and os.path.isfile(cases_file):
    with open(cases_file, encoding="utf-8") as fh:
        for line in fh:
            s = line.strip()
            if s and not s.startswith("#"):
                pats.append(s)
ids = []
if os.path.isdir(corpus_dir):
    ids = [f[:-5] for f in os.listdir(corpus_dir) if f.endswith(".json")]
if pats:
    matched = [cid for cid in ids if any(fnmatch.fnmatchcase(cid, p) for p in pats)]
    print(len(matched) if matched else max(1, len(pats)))
else:
    print(len(ids) if ids else 100)
PY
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
  if [ -n "${ADB_SERVER_SOCKET:-}" ]; then
    case "$ADB_SERVER_SOCKET" in
      "tcp:${ANDROID_ADB_SERVER_PORT}"|"tcp:127.0.0.1:${ANDROID_ADB_SERVER_PORT}"|"tcp:localhost:${ANDROID_ADB_SERVER_PORT}") ;;
      *)
        echo "device parity: refusing slot-mode run with ADB_SERVER_SOCKET=$ADB_SERVER_SOCKET (must match ANDROID_ADB_SERVER_PORT=$ANDROID_ADB_SERVER_PORT)" >&2
        exit 2
        ;;
    esac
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

# Determine a healthy attached serial to probe ABI (read-only) before taking any emulator lock.
probe_abi() {
  if [ -n "${VITRO_DEVICE_ABI:-}" ]; then
    printf '%s' "$VITRO_DEVICE_ABI"
    return 0
  fi
  local candidates=()
  if [ "$use_slots" = 1 ]; then
    local attached
    attached=$(attached_devices)
    for s in ${slots[@]+"${slots[@]}"}; do
      local key
      key=$(slot_key "$s")
      [ -f "$LOCK_DIR/gw-devparity-${key}.bad" ] && continue
      is_slot_attached "$s" "$attached" || continue
      candidates+=("$s")
    done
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
built_abi=""
if [ "$draw" = 1 ] && [ -z "$apk" ]; then
  abi=$(probe_abi || true)
  [ -n "$abi" ] || { echo "no emulator answers (ANDROID_SERIAL=${ANDROID_SERIAL:-unset}, DEVPARITY_SLOTS=${DEVPARITY_SLOTS:-unset})" >&2; exit 2; }
  built_abi=$abi
  "${gradle[@]}" -q :engine-vitro:assembleDebugAndroidTest "-PvitroDeviceAbi=$abi"
  apk="$repo/engines/engine-vitro/build/outputs/apk/androidTest/debug/engine-vitro-debug-androidTest.apk"
fi

wait_meta=""
slot_meta=""
sup_tmp=""
sup_pid=""
cleanup_meta() {
  [ -n "$wait_meta" ] && rm -f "$wait_meta" || true
  [ -n "$slot_meta" ] && rm -f "$slot_meta" || true
  [ -n "$sup_tmp" ] && rm -rf "$sup_tmp" || true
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
# Ignore SIGPIPE so a caller closing stdout mid-run never aborts supervisor cleanup or lock release.
trap '' PIPE

# Phase 2: Acquire a free healthy attached emulator slot (fd-based flock, kernel-released on exit/SIGKILL), then draw
# under total timeout + no-progress watchdog. Never hold GRADLE_LOCK here.
if [ "$draw" = 1 ]; then
  case_count=$(count_selected_cases)
  shard_n=1
  if [[ "$shard_arg" =~ ^[0-9]+/([1-9][0-9]*)$ ]]; then
    shard_n=${BASH_REMATCH[1]}
  fi
  effective_cases=$(( (case_count + shard_n - 1) / shard_n ))
  [ "$effective_cases" -lt 1 ] && effective_cases=1
  raw_timeout=$((TIMEOUT_BASE + TIMEOUT_PER_CASE * effective_cases))
  draw_timeout=$raw_timeout
  if [ "$draw_timeout" -gt "$TIMEOUT_MAX" ]; then
    draw_timeout=$TIMEOUT_MAX
    if [ "$shard_n" -gt 1 ]; then
      echo "device parity: warning: ${effective_cases} case(s)/shard (${case_count} across ${shard_n} shards) hit the ${TIMEOUT_MAX}s draw timeout cap (unclamped ${raw_timeout}s); use more shards (e.g. --shard 0/$((shard_n * 2)))" >&2
    else
      echo "device parity: warning: ${case_count} cases hit the ${TIMEOUT_MAX}s draw timeout cap (unclamped ${raw_timeout}s); split large runs with --shard i/n (e.g. --shard 0/2 and --shard 1/2)" >&2
    fi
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
      attached=$(attached_devices)
      healthy=()
      for s in ${slots[@]+"${slots[@]}"}; do
        key=$(slot_key "$s")
        [ -f "$LOCK_DIR/gw-devparity-${key}.bad" ] && continue
        is_slot_attached "$s" "$attached" || continue
        healthy+=("$s")
      done

      if [ "${#healthy[@]}" -eq 0 ]; then
        echo "device parity: no healthy attached emulator slot available:" >&2
        for s in ${slots[@]+"${slots[@]}"}; do
          key=$(slot_key "$s")
          if [ -f "$LOCK_DIR/gw-devparity-${key}.bad" ]; then
            echo "  --- $s BAD ($LOCK_DIR/gw-devparity-${key}.bad) ---" >&2
            sed 's/^/  /' "$LOCK_DIR/gw-devparity-${key}.bad" >&2 || true
          else
            echo "  --- $s DOWN (not attached in adb devices) ---" >&2
          fi
          slot_reboot_hint "$s" >&2
        done
        exit 2
      fi

      acquired=0
      abi_mismatch_count=0
      unready_count=0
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
          # Verify the slot's emulator is attached and booted (with lock fds closed!) before committing to it.
          slot_state=$(run_with_timeout_cmd "$HEALTH_TIMEOUT" "$ADB" -s "$s" get-state </dev/null 2>/dev/null 8>&- 9>&- | tr -d '\r' || true)
          slot_boot=""
          if [ "$slot_state" = "device" ]; then
            slot_boot=$(run_with_timeout_cmd "$HEALTH_TIMEOUT" "$ADB" -s "$s" shell getprop sys.boot_completed </dev/null 2>/dev/null 8>&- 9>&- | tr -d '\r' || true)
          fi
          if [ "$slot_state" != "device" ] || [ "$slot_boot" != "1" ]; then
            unready_count=$((unready_count + 1))
            exec 8>&-
            continue
          fi
          # Verify the slot's ABI matches the built APK (keeps Phase 1 build outside the slot lock).
          if [ -n "$built_abi" ]; then
            slot_abi=$(run_with_timeout_cmd "$HEALTH_TIMEOUT" "$ADB" -s "$s" shell getprop ro.product.cpu.abi </dev/null 2>/dev/null 8>&- 9>&- | tr -d '\r' || true)
            if [ -n "$slot_abi" ] && [ "$slot_abi" != "$built_abi" ]; then
              abi_mismatch_count=$((abi_mismatch_count + 1))
              exec 8>&-
              continue
            fi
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
      if [ $((unready_count + abi_mismatch_count)) -ge "${#healthy[@]}" ]; then
        if [ "$abi_mismatch_count" -gt 0 ]; then
          echo "device parity: no healthy attached slot matches built APK ABI ($built_abi)" >&2
        fi
        if [ "$unready_count" -gt 0 ]; then
          echo "device parity: no attached booted emulator slot available:" >&2
          for s in ${slots[@]+"${slots[@]}"}; do
            slot_reboot_hint "$s" >&2
          done
        fi
        exit 2
      fi
      sleep "$POLL_INTERVAL"
    done

    rm -f "$wait_meta"
    wait_meta=""
    export ANDROID_SERIAL="$target_serial"
    # Isolate default --out per slot when --out and --shard weren't explicitly given so concurrent runs in one
    # checkout cannot overwrite each other's run-0-of-1.json manifest.
    if [ "$out_explicit" = 0 ] && [ -z "$shard_arg" ]; then
      out="$repo/build/vitro-parity-device-${chosen_key}"
    fi
    mkdir -p "$out"
    run_log="$LOCK_DIR/gw-devparity-${chosen_key}.log"
    sup_tmp=$(umask 077; mktemp -d "$LOCK_DIR/gw-devparity-${chosen_key}.tmp.XXXXXX")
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
    acquired_banner="device parity: acquired slot $target_serial (timeout ${draw_timeout}s for ${case_count} case(s), idle watchdog ${IDLE_TIMEOUT}s)"
  else
    mkdir -p "$out"
    run_log="$out/device.log"
    sup_tmp=$(umask 077; mktemp -d "$out/.devparity-sup.XXXXXX")
    ( umask 077; : > "$run_log" )
    acquired_banner=""
  fi

  # Launch the Python supervisor WITH fds 8 and 9 inherited so the slot lock stays held for the exact lifetime of the
  # supervised draw (Popen's close_fds=True keeps fds 8 and 9 away from device.mjs). PR_SET_PDEATHSIG + TERM/INT/HUP
  # handlers + try/finally ensure device.mjs and its entire process group are killed before the lock is released.
  timeout_reason_file="$sup_tmp/timeout"
  stdout_note_file="$sup_tmp/stdout"
  set +e
  DEVPARITY_SCREEN_BUDGET="$TIMEOUT_BASE,$TIMEOUT_PER_SCREEN,$TIMEOUT_MAX" \
  python3 - "$run_log" "$draw_timeout" "$IDLE_TIMEOUT" "$WATCH_INTERVAL" "$timeout_reason_file" "$stdout_note_file" "$$" "$acquired_banner" \
    node "$here/device.mjs" --apk "$apk" --out "$out" ${pass[@]+"${pass[@]}"} \
    </dev/null <<'PY' &
import collections, ctypes, os, select, signal, subprocess, sys, threading, time

PR_SET_PDEATHSIG = 1
READ_CHUNK_BYTES = 65536
MAX_STDOUT_QUEUE_BYTES = max(READ_CHUNK_BYTES, int(os.environ.get("DEVPARITY_STDOUT_QUEUE_BYTES", str(16 * 1024 * 1024))))
WRITER_JOIN_TIMEOUT = max(0.1, float(os.environ.get("DEVPARITY_WRITER_JOIN_TIMEOUT", "5.0")))
_LIBC = None
if sys.platform == "linux":
    try:
        _LIBC = ctypes.CDLL("libc.so.6", use_errno=True)
    except Exception:
        _LIBC = None

def _set_pdeathsig(sig, expected_ppid):
    if _LIBC is None:
        return
    try:
        _LIBC.prctl(PR_SET_PDEATHSIG, sig, 0, 0, 0)
    except Exception:
        return
    if os.getppid() != expected_ppid:
        os.kill(os.getpid(), sig)

run_log, draw_timeout, idle_timeout, watch_interval, reason_file, note_file, parent_pid, acquired_banner = (
    sys.argv[1], float(sys.argv[2]), float(sys.argv[3]), float(sys.argv[4]), sys.argv[5], sys.argv[6], int(sys.argv[7]), sys.argv[8],
)
cmd = sys.argv[9:]

def _write_private_exclusive(path, text):
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0)
    fd = os.open(path, flags, 0o600)
    try:
        f = os.fdopen(fd, "w", encoding="utf-8")
    except Exception:
        os.close(fd)
        raise
    with f:
        f.write(text)

signal.signal(signal.SIGPIPE, signal.SIG_IGN)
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

if terminated_sig is not None:
    sys.exit(128 + terminated_sig)

# Dedicated writer thread with a bounded queue: never modifies fd 1's blocking mode (which is shared with bash,
# Phase 3 Gradle, and the caller), never blocks the watchdog loop, and marks any overflow bytes cleanly.
stdout_cond = threading.Condition()
stdout_queue = collections.deque()
stdout_queued_bytes = 0
stdout_inflight_bytes = 0
stdout_dropped_bytes = 0
stdout_queued_dropped = 0
stdout_inflight_dropped = 0
stdout_eof = False
stdout_broken = False

def _writer_loop():
    global stdout_queued_bytes, stdout_inflight_bytes, stdout_dropped_bytes, stdout_queued_dropped, stdout_inflight_dropped, stdout_broken
    while True:
        with stdout_cond:
            while not stdout_queue and stdout_dropped_bytes == 0 and not stdout_eof:
                stdout_cond.wait(timeout=0.25)
            if stdout_broken:
                stdout_queue.clear()
                stdout_queued_bytes = 0
                stdout_inflight_bytes = 0
                stdout_dropped_bytes = 0
                stdout_queued_dropped = 0
                stdout_inflight_dropped = 0
                return
            if stdout_queue:
                data, dropped_for_item = stdout_queue.popleft()
                stdout_queued_bytes -= len(data)
                stdout_queued_dropped -= dropped_for_item
                stdout_inflight_bytes = len(data)
                stdout_inflight_dropped = dropped_for_item
            elif stdout_dropped_bytes > 0:
                dropped = stdout_dropped_bytes
                stdout_dropped_bytes = 0
                data = f"\n[device parity: dropped {dropped} bytes from stdout; full output in {run_log}]\n".encode("utf-8")
                stdout_inflight_bytes = len(data)
                stdout_inflight_dropped = dropped
            elif stdout_eof:
                return
            else:
                continue
        view = memoryview(data)
        while view:
            try:
                written = os.write(1, view)
                if written <= 0:
                    break
                view = view[written:]
                with stdout_cond:
                    stdout_inflight_bytes = len(view)
            except BlockingIOError:
                try:
                    select.select([], [1], [], 0.25)
                except InterruptedError:
                    pass
                with stdout_cond:
                    if stdout_broken:
                        return
            except (BrokenPipeError, OSError):
                with stdout_cond:
                    stdout_broken = True
                    stdout_queue.clear()
                    stdout_queued_bytes = 0
                    stdout_inflight_bytes = 0
                    stdout_dropped_bytes = 0
                    stdout_queued_dropped = 0
                    stdout_inflight_dropped = 0
                return
        with stdout_cond:
            stdout_inflight_bytes = 0
            stdout_inflight_dropped = 0

def forward_stdout(chunk):
    global stdout_queued_bytes, stdout_dropped_bytes, stdout_queued_dropped
    if not chunk:
        return
    with stdout_cond:
        if stdout_broken:
            return
        if stdout_queued_bytes + len(chunk) > MAX_STDOUT_QUEUE_BYTES:
            stdout_dropped_bytes += len(chunk)
        else:
            if stdout_dropped_bytes > 0:
                dropped = stdout_dropped_bytes
                marker = f"\n[device parity: dropped {dropped} bytes from stdout; full output in {run_log}]\n".encode("utf-8")
                stdout_dropped_bytes = 0
                stdout_queue.append((marker, dropped))
                stdout_queued_bytes += len(marker)
                stdout_queued_dropped += dropped
            stdout_queue.append((chunk, 0))
            stdout_queued_bytes += len(chunk)
        stdout_cond.notify()

# Spawn child BEFORE starting writer_thread so fork()+preexec_fn runs strictly single-threaded (no fork lock deadlock).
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

if acquired_banner:
    forward_stdout((acquired_banner + "\n").encode("utf-8"))

writer_thread = threading.Thread(target=_writer_loop, daemon=True)
writer_thread.start()

start = time.monotonic()
last_progress = start
reason = None

# The screens this run plans, from device.mjs's first line ("shard i/n: M screens"): the budget grows to
# base + per_screen * M (capped) when that's more than the case formula gave (#2945). Read once; a line split across
# chunks is caught by keeping the tail of what came before.
import re as _re
_PLAN = _re.compile(rb"shard \d+/\d+: (\d+) screens")
_budget = os.environ.get("DEVPARITY_SCREEN_BUDGET", "")
_plan_seen = not _budget
_plan_tail = b""

def note_plan(chunk):
    global draw_timeout, _plan_seen, _plan_tail
    if _plan_seen:
        return
    text = _plan_tail + chunk
    m = _PLAN.search(text)
    if not m:
        _plan_tail = text[-256:]
        return
    _plan_seen = True
    base, per_screen, cap = (float(x) for x in _budget.split(","))
    screens = int(m.group(1))
    need = base + per_screen * screens
    budget = min(need, cap)
    if need > cap:
        forward_stdout(f"device parity: warning: {screens} screens planned need {int(need)}s, over the {int(cap)}s cap: split the run with --shard\n".encode("utf-8"))
    if budget > draw_timeout:
        draw_timeout = budget
        forward_stdout(f"device parity: {screens} screens planned: draw budget {int(draw_timeout)}s\n".encode("utf-8"))

def _pgroup_alive(pgid):
    try:
        os.killpg(pgid, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True

def kill_group():
    pgid = proc.pid
    try:
        os.killpg(pgid, signal.SIGTERM)
    except ProcessLookupError:
        return
    deadline = time.monotonic() + 1.0
    while time.monotonic() < deadline:
        proc.poll()
        if not _pgroup_alive(pgid):
            return
        time.sleep(0.05)
    # Escalate to SIGKILL for the entire process group even if the leader exited on SIGTERM (descendants may remain).
    try:
        os.killpg(pgid, signal.SIGKILL)
    except ProcessLookupError:
        pass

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
                    chunk = os.read(r_fd, READ_CHUNK_BYTES)
                except BlockingIOError:
                    chunk = b""
                if chunk:
                    lf.write(chunk)
                    lf.flush()
                    forward_stdout(chunk)
                    note_plan(chunk)
                    last_progress = time.monotonic()
                elif proc.poll() is not None:
                    break
            if proc.poll() is not None:
                while True:
                    try:
                        chunk = os.read(r_fd, READ_CHUNK_BYTES)
                    except BlockingIOError:
                        break
                    if not chunk:
                        break
                    lf.write(chunk)
                    lf.flush()
                    forward_stdout(chunk)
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
    if proc.poll() is None or _pgroup_alive(proc.pid):
        kill_group()
    rc = proc.wait()
    os.close(r_fd)
    with stdout_cond:
        stdout_eof = True
        stdout_cond.notify_all()
    writer_thread.join(timeout=WRITER_JOIN_TIMEOUT)
    if writer_thread.is_alive():
        with stdout_cond:
            undelivered_queued = stdout_queued_bytes + stdout_inflight_bytes
            undelivered_dropped = stdout_dropped_bytes + stdout_queued_dropped + stdout_inflight_dropped
        if undelivered_queued > 0 or undelivered_dropped > 0:
            note = (
                f"[device parity: stdout writer timed out; "
                f"{undelivered_queued} queued and {undelivered_dropped} dropped bytes undelivered; "
                f"full output in {run_log}]\n"
            )
            # Record durably in run_log and hand off via note_file (never write to fd 2 while slot locks are held).
            try:
                with open(run_log, "ab") as lf:
                    lf.write(("\n" + note).encode("utf-8"))
            except OSError:
                pass
            if reason:
                reason = f"{reason}; {note.strip()}"
            else:
                try:
                    _write_private_exclusive(note_file, note)
                except OSError:
                    pass

if terminated_sig is not None:
    sys.exit(128 + terminated_sig)
if reason:
    _write_private_exclusive(reason_file, reason + "\n")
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
  fi
  stdout_note=""
  if [ -f "$stdout_note_file" ]; then
    stdout_note=$(cat "$stdout_note_file")
  fi
  rm -rf "$sup_tmp"
  sup_tmp=""

  fail_notes=""
  [ -n "$stdout_note" ] && fail_notes+="$stdout_note"$'\n'
  if [ -n "$timeout_reason" ] || [ "$draw_rc" -ne 0 ]; then
    fail_reason="${timeout_reason:-device.mjs exited with status $draw_rc}"
    if [ -n "$timeout_reason" ]; then
      fail_notes+="device parity: killed stalled run on ${target_serial:-default emulator}: $timeout_reason"$'\n'
      draw_rc=124
    fi
    # Health check on any non-zero draw exit (timeout or crash/disconnect): poll wait-for-device + boot_completed
    # up to HEALTH_WAIT (default 180 s) with lock fds 8 and 9 closed so a mid-reboot emulator is not falsely marked bad.
    hc_cmd=("$ADB")
    [ -n "$target_serial" ] && hc_cmd+=(-s "$target_serial")
    boot_ok=$(run_with_timeout_cmd "$HEALTH_TIMEOUT" "${hc_cmd[@]}" shell getprop sys.boot_completed </dev/null 2>/dev/null 8>&- 9>&- | tr -d '\r' || true)
    if [ "$boot_ok" != "1" ] && [ "$HEALTH_WAIT" -gt 0 ]; then
      hc_deadline=$(( $(date +%s) + HEALTH_WAIT ))
      while [ "$(date +%s)" -lt "$hc_deadline" ]; do
        rem=$(( hc_deadline - $(date +%s) ))
        [ "$rem" -le 0 ] && break
        step_t=$HEALTH_TIMEOUT
        [ "$rem" -lt "$step_t" ] && step_t=$rem
        run_with_timeout_cmd "$step_t" "${hc_cmd[@]}" wait-for-device </dev/null >/dev/null 2>&1 8>&- 9>&- || true
        boot_ok=$(run_with_timeout_cmd "$step_t" "${hc_cmd[@]}" shell getprop sys.boot_completed </dev/null 2>/dev/null 8>&- 9>&- | tr -d '\r' || true)
        [ "$boot_ok" = "1" ] && break
        sleep "$HEALTH_POLL"
      done
    fi
    if [ "$boot_ok" != "1" ]; then
      if [ -n "$chosen_key" ]; then
        bad_file="$LOCK_DIR/gw-devparity-${chosen_key}.bad"
        (
          umask 077
          {
            echo "marked_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
            echo "serial=$target_serial"
            echo "avd=$(slot_avd_name "$chosen_key")"
            echo "reason=$fail_reason; emulator health check failed (sys.boot_completed != 1 within ${HEALTH_WAIT}s)"
          } > "$bad_file"
        )
        fail_notes+="device parity: marked slot $target_serial bad ($bad_file); next run will use another slot."$'\n'
        reboot_hint=$(slot_reboot_hint "$target_serial" 8>&- 9>&- || true)
        [ -n "$reboot_hint" ] && fail_notes+="$reboot_hint"$'\n'
      else
        fail_notes+="device parity: emulator health check failed (sys.boot_completed != 1 within ${HEALTH_WAIT}s); reboot the emulator."$'\n'
      fi
    elif [ -n "$timeout_reason" ]; then
      fail_notes+="device parity: emulator ${target_serial:-default} passed health check (sys.boot_completed=1); keeping slot healthy and releasing lock."$'\n'
    fi
  fi

  # Release emulator slot locks BEFORE printing failure notes or Phase 3 (Gradle compare), so a full unread stderr
  # pipe can never keep the slot locked.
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

  if [ -n "$fail_notes" ]; then
    printf '%s' "$fail_notes" >&2 || true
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
