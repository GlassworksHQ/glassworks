#!/usr/bin/env bash
# After a Gradle build that failed on a runner: what its stack trace doesn't say about the machine (#3623, docs/ci.md).
# Free disk and memory, the heap of each Gradle and Kotlin daemon still running, what the daemons' logs say about memory
# or disk, and the end of each JVM's garbage collection log (the packaging jobs' JDK_JAVA_OPTIONS). Only those lines: a daemon's log also holds its environment. Never fails the step.
set -uo pipefail

echo "== Disk"
df -h --output=target,size,used,avail,pcent "${GITHUB_WORKSPACE:-.}" "$HOME" "${RUNNER_TEMP:-/tmp}" /tmp 2>/dev/null | awk '!seen[$0]++'
echo "== Memory (MB)"
free -m
if command -v jcmd > /dev/null; then
  jcmd -l 2>/dev/null | grep -E 'GradleDaemon|KotlinCompileDaemon' | while read -r pid main _; do
    echo "== Heap of ${main##*.}"
    timeout 20 jcmd "$pid" GC.heap_info 2>/dev/null < /dev/null | tail -n +2
  done
fi
echo "== Memory or disk in the daemons' logs"
logs=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/daemon" -name 'daemon-*.out.log' 2>/dev/null)
# shellcheck disable=SC2086 # a list of paths without spaces
{ [ -n "$logs" ] && grep -hoE 'java\.lang\.OutOfMemoryError.*|.*waiting for GCLocker too often.*|.*No space left on device.*|.*insufficient memory.*' $logs | cut -c1-200 | sort | uniq -c | head -20; } || echo "nothing"
# "waiting for GCLocker too often": native code held the collector off until the JVM gave up, whatever was free. A full
# collection ("Pause Full") that leaves the heap full says the opposite: it was too small.
for log in "${GC_LOGS:-/tmp}"/gradle-gc-*.log; do
  [ -f "$log" ] && [ "$(grep -c Pause "$log")" -ge 20 ] || continue   # the daemons', not a short-lived tool's
  echo "== The last collections in $(basename "$log")"
  grep -E 'Pause .*->|too often' "$log" | tail -n 25 | cut -c1-160
  echo "gave up waiting for native code: $(grep -c 'too often' "$log") times; full collections: $(grep -c 'Pause Full.*->' "$log")"
done
exit 0
