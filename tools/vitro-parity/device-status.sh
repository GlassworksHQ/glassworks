#!/usr/bin/env bash
# Queue and health visibility for local device parity runs (MIT).
# Prints each emulator slot (FREE/BUSY/BAD/DOWN, holder PID, lane/branch, case count, elapsed time, last output time),
# the shared Gradle lock (with a warning past the 45 min ceiling), waiting lanes, and orphan fakeha/perf
# server candidates (parent PID 1, older than 60 min).
#
#   tools/vitro-parity/device-status.sh
set -euo pipefail

LOCK_DIR=${DEVPARITY_LOCK_DIR:-/tmp}
SLOTS_SPEC=${DEVPARITY_SLOTS:-emulator-5584,emulator-5586}
# Preserve an explicitly empty DEVPARITY_LEGACY_LOCK="" as disabling legacy coordination (matching device.sh).
LEGACY_LOCK=${DEVPARITY_LEGACY_LOCK-$LOCK_DIR/gw-devparity.lock}
HEAVY_LOCK=${GRADLE_LOCK:-$LOCK_DIR/gw-heavy.lock}
HEAVY_WARN_SEC=${DEVPARITY_HEAVY_WARN_SEC:-2700}
ORPHAN_WARN_SEC=${DEVPARITY_ORPHAN_WARN_SEC:-3600}
ADB=${ADB:-adb}

now=$(date +%s)

slot_key() {
  local s=$1
  s=${s#emulator-}
  printf '%s' "$s" | tr -c 'A-Za-z0-9._-' '_'
}

fmt_dur() {
  local s=$1
  if [ "$s" -lt 0 ]; then s=0; fi
  if [ "$s" -ge 3600 ]; then
    printf '%dh%02dm%02ds' $((s / 3600)) $(((s % 3600) / 60)) $((s % 60))
  elif [ "$s" -ge 60 ]; then
    printf '%dm%02ds' $((s / 60)) $((s % 60))
  else
    printf '%ds' "$s"
  fi
}

read_meta_val() {
  local file=$1 key=$2
  [ -f "$file" ] || return 0
  awk -F= -v k="$key" '$1 == k { sub(/^[^=]*=/, ""); print; exit }' "$file" 2>/dev/null || true
}

is_file_locked() {
  local f=$1
  [ -e "$f" ] || return 1
  if flock -n "$f" true 2>/dev/null; then
    return 1
  fi
  return 0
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

# Check which emulator serials are currently attached on the isolated adb port (default 5081, USB/mDNS off so
# device-status.sh never touches a USB panel on 5037 or Clarity on 5071).
adb_checked=0
attached_devs=""
if command -v "$ADB" >/dev/null 2>&1 || [ -x "$ADB" ]; then
  adb_port=${ANDROID_ADB_SERVER_PORT:-5081}
  if [ "$adb_port" != "5037" ] && [ "$adb_port" != "5071" ]; then
    adb_out=$(ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT="$adb_port" \
      run_with_timeout_cmd 5 "$ADB" devices </dev/null 2>/dev/null || true)
    if printf '%s\n' "$adb_out" | grep -q "List of devices attached"; then
      adb_checked=1
      attached_devs=$(printf '%s\n' "$adb_out" | awk 'NR > 1 && $2 == "device" { print $1 }')
    fi
  fi
fi

has_lslocks=0
lslocks_out=""
if command -v lslocks >/dev/null 2>&1; then
  if lslocks_out=$(lslocks --output PID,MODE,PATH --noheadings --raw 2>/dev/null); then
    has_lslocks=1
  fi
fi

lock_holder_pids() {
  local path=$1
  [ "$has_lslocks" = 1 ] || return 0
  printf '%s\n' "$lslocks_out" | awk -v p="$path" '$3 == p && $2 !~ /\*$/ { print $1 }'
}

lock_waiter_pids() {
  local path=$1
  [ "$has_lslocks" = 1 ] || return 0
  printf '%s\n' "$lslocks_out" | awk -v p="$path" '$3 == p && $2 ~ /\*$/ { print $1 }'
}

slots=()
IFS=',' read -r -a raw_slots <<< "$SLOTS_SPEC"
for s in "${raw_slots[@]}"; do
  s=$(printf '%s' "$s" | tr -d '[:space:]')
  [ -n "$s" ] && slots+=("$s")
done

echo "Emulator slots ($LOCK_DIR):"
for s in ${slots[@]+"${slots[@]}"}; do
  key=$(slot_key "$s")
  lock_file="$LOCK_DIR/gw-devparity-${key}.lock"
  meta_file="$LOCK_DIR/gw-devparity-${key}.meta"
  bad_file="$LOCK_DIR/gw-devparity-${key}.bad"

  if [ -f "$bad_file" ]; then
    reason=$(read_meta_val "$bad_file" reason)
    marked=$(read_meta_val "$bad_file" marked_at)
    [ -z "$reason" ] && reason=$(tr '\n' ' ' < "$bad_file" | sed 's/ *$//')
    echo "  $s  BAD  marked=${marked:-unknown}  reason=${reason}"
    continue
  fi

  attached=1
  if [ "$adb_checked" = 1 ]; then
    if ! printf '%s\n' "$attached_devs" | grep -qxF "$s"; then
      attached=0
    fi
  fi

  busy=0
  legacy_busy=0
  if is_file_locked "$lock_file"; then
    busy=1
  elif [ -n "$LEGACY_LOCK" ] && [ "$key" = "5584" ] && is_file_locked "$LEGACY_LOCK"; then
    busy=1
    legacy_busy=1
  fi

  if [ "$attached" = 0 ] && [ "$busy" = 0 ]; then
    echo "  $s  DOWN  (not attached on adb port ${ANDROID_ADB_SERVER_PORT:-5081})"
    continue
  fi

  if [ "$busy" = 1 ]; then
    down_note=""
    [ "$attached" = 0 ] && down_note="  [emulator DOWN!]"
    if [ "$legacy_busy" = 1 ]; then
      hpids=$(lock_holder_pids "$LEGACY_LOCK" | tr '\n' ' ' | sed 's/ *$//')
      echo "  $s  BUSY (legacy $LEGACY_LOCK)  pid=${hpids:-unknown}${down_note}"
    else
      pid=$(read_meta_val "$meta_file" pid)
      branch=$(read_meta_val "$meta_file" branch)
      cases=$(read_meta_val "$meta_file" case_count)
      started=$(read_meta_val "$meta_file" started_at)
      log_file=$(read_meta_val "$meta_file" log_file)
      elapsed="unknown"
      if [[ "${started:-}" =~ ^[0-9]+$ ]]; then
        elapsed=$(fmt_dur $((now - started)))
      fi
      last_out="unknown"
      if [ -n "$log_file" ] && [ -f "$log_file" ]; then
        mtime=$(stat -c %Y "$log_file" 2>/dev/null || stat -f %m "$log_file" 2>/dev/null || echo "")
        if [[ "$mtime" =~ ^[0-9]+$ ]]; then
          last_out="$(fmt_dur $((now - mtime))) ago"
        fi
      fi
      echo "  $s  BUSY  pid=${pid:-unknown}  branch=${branch:-unknown}  cases=${cases:-?}  elapsed=${elapsed}  last_output=${last_out}${down_note}"
    fi
  else
    echo "  $s  FREE"
  fi
done

echo ""
echo "Gradle lock ($HEAVY_LOCK, ceiling $(fmt_dur "$HEAVY_WARN_SEC")):"
# Derive busy state and holder PID from one lslocks snapshot when available; fall back to flock probe without PID.
if [ "$has_lslocks" = 1 ]; then
  holders=$(lock_holder_pids "$HEAVY_LOCK")
  if [ -n "$holders" ]; then
    while IFS= read -r hpid; do
      [ -n "$hpid" ] || continue
      pinfo=$(ps -o pid=,etimes=,args= -p "$hpid" 2>/dev/null | sed 's/^[[:space:]]*//' || true)
      if [ -n "$pinfo" ]; then
        hetimes=$(printf '%s\n' "$pinfo" | awk '{print $2}')
        hcmd=$(printf '%s\n' "$pinfo" | awk '{$1=""; $2=""; sub(/^[[:space:]]+/, ""); print}')
        echo "  BUSY  pid=$hpid  proc_age=$(fmt_dur "${hetimes:-0}")  cmd=$hcmd"
        if [[ "${hetimes:-}" =~ ^[0-9]+$ ]] && [ "$hetimes" -gt "$HEAVY_WARN_SEC" ]; then
          echo "  WARNING: $HEAVY_LOCK holder pid=$hpid proc_age=$(fmt_dur "$hetimes") (> $(fmt_dur "$HEAVY_WARN_SEC") ceiling): $hcmd"
        fi
      else
        echo "  BUSY  pid=$hpid"
      fi
    done <<< "$holders"
    hwaiters=$(lock_waiter_pids "$HEAVY_LOCK")
    if [ -n "$hwaiters" ]; then
      echo "  Waiting on $HEAVY_LOCK: $(printf '%s' "$hwaiters" | tr '\n' ' ' | sed 's/ *$//')"
    fi
  elif is_file_locked "$HEAVY_LOCK"; then
    echo "  BUSY  (holder pid unavailable in lslocks snapshot)"
  else
    echo "  FREE"
  fi
elif is_file_locked "$HEAVY_LOCK"; then
  echo "  BUSY  (holder pid unavailable; lslocks not installed)"
else
  echo "  FREE"
fi

echo ""
echo "Waiters:"
waiter_found=0
shopt -s nullglob
wait_files=("$LOCK_DIR"/gw-devparity-wait.*.meta)
shopt -u nullglob
for wf in ${wait_files[@]+"${wait_files[@]}"}; do
  wpid=$(read_meta_val "$wf" pid)
  if [[ "${wpid:-}" =~ ^[0-9]+$ ]] && kill -0 "$wpid" 2>/dev/null; then
    wbranch=$(read_meta_val "$wf" branch)
    wcases=$(read_meta_val "$wf" case_count)
    wstart=$(read_meta_val "$wf" started_at)
    welapsed="unknown"
    if [[ "${wstart:-}" =~ ^[0-9]+$ ]]; then
      welapsed=$(fmt_dur $((now - wstart)))
    fi
    echo "  pid=$wpid  branch=${wbranch:-unknown}  cases=${wcases:-?}  waiting=${welapsed}"
    waiter_found=1
  fi
done
if [ -n "$LEGACY_LOCK" ] && [ -e "$LEGACY_LOCK" ]; then
  lwaiters=$(lock_waiter_pids "$LEGACY_LOCK")
  if [ -n "$lwaiters" ]; then
    while IFS= read -r lpid; do
      [ -n "$lpid" ] || continue
      lcmd=$(ps -o args= -p "$lpid" 2>/dev/null | sed 's/^[[:space:]]*//' || true)
      echo "  pid=$lpid  (legacy $LEGACY_LOCK)  cmd=${lcmd:-unknown}"
      waiter_found=1
    done <<< "$lwaiters"
  fi
fi
if [ "$waiter_found" = 0 ]; then
  echo "  (none)"
fi

echo ""
echo "Orphan candidates (fakeha|tools/perf, PPID=1, age > $(fmt_dur "$ORPHAN_WARN_SEC")):"
orphan_lines=$(ps -eo pid=,ppid=,etimes=,args= 2>/dev/null | awk -v min="$ORPHAN_WARN_SEC" '
  $2 == 1 && $3 ~ /^[0-9]+$/ && ($3 + 0) > min {
    pid=$1; age=$3; $1=""; $2=""; $3=""; sub(/^[[:space:]]+/, "");
    if ($0 ~ /(fakeha|tools\/perf)/ && $0 !~ /device-status\.sh/) {
      printf "  pid=%s  ppid=1  age=%ss  cmd=%s\n", pid, age, $0
    }
  }
' || true)
if [ -n "$orphan_lines" ]; then
  printf '%s\n' "$orphan_lines"
else
  echo "  (none)"
fi
