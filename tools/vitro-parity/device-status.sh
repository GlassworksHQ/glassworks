#!/usr/bin/env bash
# Queue and health visibility for local device parity runs (MIT).
# Prints each emulator slot (FREE/BUSY/BAD, holder PID, lane/branch, case count, elapsed time, last output time),
# the shared Gradle lock (with a warning past the 45 min hold ceiling), waiting lanes, and orphan fakeha/perf
# server candidates (parent PID 1, older than 60 min).
#
#   tools/vitro-parity/device-status.sh
set -euo pipefail

LOCK_DIR=${DEVPARITY_LOCK_DIR:-/tmp}
SLOTS_SPEC=${DEVPARITY_SLOTS:-emulator-5584,emulator-5586}
LEGACY_LOCK=${DEVPARITY_LEGACY_LOCK:-$LOCK_DIR/gw-devparity.lock}
HEAVY_LOCK=${GRADLE_LOCK:-$LOCK_DIR/gw-heavy.lock}
HEAVY_WARN_SEC=${DEVPARITY_HEAVY_WARN_SEC:-2700}
ORPHAN_WARN_SEC=${DEVPARITY_ORPHAN_WARN_SEC:-3600}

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

lslocks_out=""
if command -v lslocks >/dev/null 2>&1; then
  lslocks_out=$(lslocks --output PID,MODE,PATH --noheadings --raw 2>/dev/null || true)
fi

lock_holder_pids() {
  local path=$1
  [ -n "$lslocks_out" ] || return 0
  printf '%s\n' "$lslocks_out" | awk -v p="$path" '$3 == p && $2 !~ /\*$/ { print $1 }'
}

lock_waiter_pids() {
  local path=$1
  [ -n "$lslocks_out" ] || return 0
  printf '%s\n' "$lslocks_out" | awk -v p="$path" '$3 == p && $2 ~ /\*$/ { print $1 }'
}

slots=()
IFS=',' read -r -a raw_slots <<< "$SLOTS_SPEC"
for s in "${raw_slots[@]}"; do
  s=$(printf '%s' "$s" | tr -d '[:space:]')
  [ -n "$s" ] && slots+=("$s")
done

echo "Emulator slots ($LOCK_DIR):"
first_slot="${slots[0]:-}"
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

  busy=0
  legacy_busy=0
  if is_file_locked "$lock_file"; then
    busy=1
  elif [ -n "$LEGACY_LOCK" ] && { [ "$key" = "5584" ] || [ "$s" = "$first_slot" ]; } && is_file_locked "$LEGACY_LOCK"; then
    busy=1
    legacy_busy=1
  fi

  if [ "$busy" = 1 ]; then
    if [ "$legacy_busy" = 1 ]; then
      hpids=$(lock_holder_pids "$LEGACY_LOCK" | tr '\n' ' ' | sed 's/ *$//')
      echo "  $s  BUSY (legacy $LEGACY_LOCK)  pid=${hpids:-unknown}"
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
      echo "  $s  BUSY  pid=${pid:-unknown}  branch=${branch:-unknown}  cases=${cases:-?}  elapsed=${elapsed}  last_output=${last_out}"
    fi
  else
    echo "  $s  FREE"
  fi
done

echo ""
echo "Gradle lock ($HEAVY_LOCK, ceiling $(fmt_dur "$HEAVY_WARN_SEC")):"
if is_file_locked "$HEAVY_LOCK"; then
  holders=$(lock_holder_pids "$HEAVY_LOCK")
  if [ -n "$holders" ]; then
    while IFS= read -r hpid; do
      [ -n "$hpid" ] || continue
      pinfo=$(ps -o pid=,etimes=,args= -p "$hpid" 2>/dev/null | sed 's/^[[:space:]]*//' || true)
      if [ -n "$pinfo" ]; then
        hetimes=$(printf '%s\n' "$pinfo" | awk '{print $2}')
        hcmd=$(printf '%s\n' "$pinfo" | awk '{$1=""; $2=""; sub(/^[[:space:]]+/, ""); print}')
        echo "  BUSY  pid=$hpid  elapsed=$(fmt_dur "${hetimes:-0}")  cmd=$hcmd"
        if [[ "${hetimes:-}" =~ ^[0-9]+$ ]] && [ "$hetimes" -gt "$HEAVY_WARN_SEC" ]; then
          echo "  WARNING: $HEAVY_LOCK held for $(fmt_dur "$hetimes") (> $(fmt_dur "$HEAVY_WARN_SEC") ceiling) by pid=$hpid: $hcmd"
        fi
      else
        echo "  BUSY  pid=$hpid"
      fi
    done <<< "$holders"
  else
    echo "  BUSY  (holder pid unavailable; lslocks not installed or different namespace)"
  fi
  hwaiters=$(lock_waiter_pids "$HEAVY_LOCK")
  if [ -n "$hwaiters" ]; then
    echo "  Waiting on $HEAVY_LOCK: $(printf '%s' "$hwaiters" | tr '\n' ' ' | sed 's/ *$//')"
  fi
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
