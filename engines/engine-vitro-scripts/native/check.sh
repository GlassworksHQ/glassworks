#!/usr/bin/env bash
# The engine under sanitizers, and as a 32-bit program when there's an NDK (test/check.c). On x86 Linux. Ends with 1 if anything is wrong.
#   native/check.sh [ROUNDS]      broken scripts for each of four seeds, 6,000 unless said
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROUNDS=${1:-6000}
OUT=$(mktemp -d); trap 'rm -rf "$OUT"' EXIT
kinds=(check); [ -z "${ANDROID_NDK_HOME:-}" ] || kinds+=(check32)
builds=()
for k in "${kinds[@]}"; do "$HERE/build.sh" "$k" "$OUT" & builds+=($!); done
for b in "${builds[@]}"; do wait "$b"; done
# Android's 32-bit C library doesn't start as a process numbered above 65535, so that program gets numbers of its own.
numbered=()
for how in "unshare --user --map-root-user --pid --fork --kill-child" "sudo -n unshare --pid --fork --kill-child"; do
  # shellcheck disable=SC2086 # a command and its options
  if $how true 2>/dev/null; then read -ra numbered <<< "$how"; break; fi
done
bad=0 jobs=() names=()
for k in "${kinds[@]}"; do
  with=(); [ "$k" = check ] || with=("${numbered[@]}")
  for part in answers apart stack regexp memory "broken 1 $ROUNDS" "broken 2 $ROUNDS" "broken 3 $ROUNDS" "broken 4 $ROUNDS"; do
    # shellcheck disable=SC2086 # a part and its numbers
    "${with[@]}" timeout 120 "$OUT/$k" "$HERE/../src/main/resources/dev/glassworks/scripts/sandbox.js" "$HERE/test/scripts.txt" $part > "$OUT/log-${#jobs[@]}" 2>&1 &
    jobs+=($!); names+=("$k $part")
  done
done
for i in "${!jobs[@]}"; do
  if wait "${jobs[$i]}"; then tail -n 2 "$OUT/log-$i" | sed "s/^/${names[$i]}: /"; else bad=1; echo "${names[$i]}: FAILED"; head -n 60 "$OUT/log-$i"; fi
done
exit $bad
