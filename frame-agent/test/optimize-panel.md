# S1 Plus · manual optimization of the installed app

**Plan only.** Only the maintainer can schedule this session. This check and picture review are required before merge. Use the assigned S1 session exclusively. Allow **10–15 minutes normally**. Reserve 25 minutes in case the updater waits for memory. Never cut an active compile short to fit the slot. This run tests the root services only. Check Manage later on the release candidate.

The installed APK stays in place throughout. The agent verifies the fixed command and writes only the verified UID, the file timestamp and this boot's identifier to its private ticket. Do not print the ticket. No install, force-stop, app restart, profile reset, module change, radio switch, partition write or routine reboot. Compilation can change the reference profile and compiled code. Leave Android's resulting code in place.

## 1. Read first · 2 minutes

Use the existing Manage diagnostics grant or request one first via the [Glassworks panel guide](../../.agents/skills/glassworks-panel/SKILL.md). Read health and radio settings privately. Use the authorized local connection only for what the API cannot provide. In the host Bash examples, `s1adb` denotes the coordinator's already bound command with its server guard and target selection. Do not start a new server. Run from the repository root. Keep original readings private. Record only redacted results.

```sh
curl -fsS -H @"$AUTH/token" "$PANEL/manage/api/health"
```

**Stop here if an app or frame update is waiting or in progress.** Read both `update` and `frameUpdate` in the health response. Proceed only if both have an empty `version` and `installing` is `false` for each. If either result is missing or unclear, stop and tell the coordinator. Leave any offer untouched. This is a read of the current offers, so do not trigger a check or an install.

```sh
curl -fsS -H @"$AUTH/token" "$PANEL/manage/api/settings?section=radio"
s1root() { s1adb shell -T "su -c 'sh -s'"; }
s1read() {
  s1root <<'READ'
set -eu
pkg=sh.edm.s1kiosk
pm list packages --show-versioncode "$pkg" | grep "^package:$pkg "
pid=$(pidof "$pkg")
test -r "/proc/$pid/stat"
awk '{print "pid/start_ticks", $1, $22}' "/proc/$pid/stat"
dumpsys activity processes "$pkg" | grep -m1 'Process LRU list'
for key in ro.glassworks.frame.version sys.glassworks.agent.source init.svc.glassworks_agent \
  persist.glassworks.radio_mode sys.glassworks.radio.status sys.glassworks.optimize.version \
  init.svc.glassworks_update sys.glassworks.update.status sys.glassworks.compile.status \
  persist.glassworks.compile_after_update init.svc.glassworks_bundle sys.glassworks.bundle.status sys.glassworks.bundle.staged
do printf '%s = %s\n' "$key" "$(getprop "$key")"; done
apk=$(pm path "$pkg" | sed -n 's/^package:\(.*\/base\.apk\)$/\1/p')
test -f "$apk"
stat -c 'arm base.odex bytes %s, mtime %Y' "${apk%/*}/oat/arm/base.odex"
dumpsys package dexopt | grep -F -A2 "[$pkg]" | grep -F 'status=' || :
for z in /sys/class/thermal/thermal_zone*; do
  printf '%s %s mC\n' "$(cat "$z/type")" "$(cat "$z/temp")"
done
grep '^MemAvailable:' /proc/meminfo
READ
}
s1read
s1root <<'CHECK'
set -eu
f=/data/data/sh.edm.s1kiosk/files
test -d "$f" && test ! -L "$f" || exit 1
for p in /data/glassworks/dev /data/glassworks/bundle/next /data/glassworks/update/optimize \
  "$f/optimize" "$f/optimize.tmp" "$f/optimize.test-target" "$f/update/pending.apk" "$f/frame/bundle-in/manifest"
do
  if [ -e "$p" ] || [ -L "$p" ]; then echo "occupied: $p"; exit 1; fi
done
echo 'paths clear'
CHECK
```

Stop before staging the override if either update status says `requested` or `running`, if `sys.glassworks.bundle.staged` is nonempty, or if the path check did not say `paths clear`. Leave existing files and properties alone.

Require a working signed source (`bundle …`), healthy radio in its original mode, one live kiosk process, idle updater and bundle service, no pending work, no compile opt-out and clear paths. Record versionCode **N**, frame version, source, PID and start ticks, ARM ODEX bytes and mtime, compile and update status, initial capability and temperatures. Divide valid millidegree values by 1,000. Do not interpret a sentinel as a temperature. Follow the session's thermal limits. Prefer at least 300 MiB available so the job can start immediately.

**Force-stop margin must be at least 12 before writing anything.** In the LRU header take the smaller of `total − non-act at` and `total − non-svc at`. For example, 23 total with both boundaries at 9 gives 14. Stop if missing, ambiguous or below 12. Never use a force-stop to test the margin. If any preflight condition fails, leave the panel untouched.

## 2. Load the four scripts · 2 minutes

Use the coordinator-approved test revision. Set `S1_REV` to its exact commit SHA. Run the block once. If any transfer or comparison fails, skip to recovery. Never overwrite an existing developer directory.

```sh
(
  set -euo pipefail
  rev=${S1_REV:?Set S1_REV to the approved full commit SHA}
  dev=/data/glassworks/dev
  s1adb shell "su -c 'mkdir -m 700 $dev'"
  stage_s1_service() {
    expected=$(git show "$rev:$1" | sha256sum | cut -d' ' -f1)
    git show "$rev:$1" | s1adb shell -T "su -c 'umask 077 && cat > $dev/$2'"
    actual=$(s1adb shell "su -c 'sha256sum $dev/$2'" | cut -d' ' -f1)
    test -n "$expected" && test "$actual" = "$expected" || exit 1
    printf '%s verified\n' "$2"
  }
  stage_s1_service frames/aqara-s1-plus/tools/radio/glassworks_agent.sh agent.sh
  stage_s1_service frame-agent/glassworks_agent_lib.sh glassworks_agent_lib.sh
  stage_s1_service frame-agent/glassworks_update.sh update.sh
  stage_s1_service frames/aqara-s1-plus/tools/root/glassworks_frame.sh glassworks_frame.sh
  s1adb shell "su -c 'touch $dev/override && setprop ctl.restart glassworks_agent'"
)
s1read
```

Wait for the single agent restart to finish. Require source `dev`, capability `1:dev`, agent `running`, original radio mode and healthy status, unchanged kiosk PID/start ticks and margin at least 12. Stop and recover on any mismatch. Do not restart the app.

## 3. Observe one job from two requests · 2–5 minutes

In a second authorized terminal start the following read-only monitor before posting anything. Keep it through the refusal cases. Record each transition, the time, temperatures before and after the job and the highest valid reading. Stop the monitor with Ctrl+C when done. The same PID **and** start ticks must persist throughout both agent restarts and all tests.

```sh
s1adb shell -T "su -c 'sh -s'" <<'WATCH'
while :; do
  date +%T
  p=$(pidof sh.edm.s1kiosk)
  awk '{print "pid/start_ticks", $1, $22}' "/proc/$p/stat" || exit 1
  for k in init.svc.glassworks_update sys.glassworks.compile.status sys.glassworks.update.status
  do printf '%s = %s\n' "$k" "$(getprop "$k")"; done
  for z in /sys/class/thermal/thermal_zone*; do
    printf '%s %s mC\n' "$(cat "$z/type")" "$(cat "$z/temp")"
  done
  sleep 1
done
WATCH
```

In the first terminal define the test writer below. It creates a private temporary file alongside the destination, checks the data-directory owner against PackageManager, sets the app's UID and group and mode 0600, then renames it atomically. The valid content is exactly eight bytes without a newline. Use only these test paths. Never set a request property, start the updater directly or write a root ticket.

```sh
s1probe() {
  case "$1" in pair|owner|nine|link|old) ;; *) return 2 ;; esac
  s1adb shell -T "su -c 'sh -s $1'" <<'PROBE'
set -eu
pkg=sh.edm.s1kiosk
data=/data/data/$pkg
cd "$data/files"
owner=$(stat -c %u:%g "$data")
uid=$(pm list packages -U "$pkg" | sed -n 's/^package:sh\.edm\.s1kiosk uid:\([0-9]*\)$/\1/p')
test "$uid" = "${owner%:*}"
test "$uid" -ge 10000
test "$(stat -c %u .)" = "$uid"
test "$(getprop sys.glassworks.agent.source)" = dev
test "$(getprop sys.glassworks.optimize.version)" = 1:dev
case "$(getprop init.svc.glassworks_update)" in ""|stopped) ;; *) exit 1 ;; esac
case "$(getprop sys.glassworks.update.status)" in requested*|running*) exit 1 ;; esac
umask 077
absent() { [ ! -e "$1" ] && [ ! -L "$1" ]; }
write_one() {
  absent optimize || exit 1
  absent optimize.tmp || exit 1
  absent optimize.test-target || exit 1
  case "$1" in
    link)
      (set -C; printf %s optimize > optimize.test-target)
      chmod 600 optimize.test-target
      chown "$owner" optimize.test-target
      ln -s optimize.test-target optimize.tmp
      chown -h "$owner" optimize.tmp
      ;;
    *)
      (set -C; if [ "$1" = nine ]; then printf 'optimize\n'; else printf %s optimize; fi > optimize.tmp)
      chmod 600 optimize.tmp
      if [ "$1" = old ]; then
        touch -t 200001010000.00 optimize.tmp
        test "$(( $(date +%s) - $(stat -c %Y optimize.tmp) ))" -gt 120
      fi
      if [ "$1" = owner ]; then chown 0:0 optimize.tmp; else chown "$owner" optimize.tmp; fi
      if [ "$1" = valid ]; then
        test "$(stat -c %u:%g:%a:%s:%h optimize.tmp)" = "$owner:600:8:1"
      fi
      ;;
  esac
  mv optimize.tmp optimize
}
if [ "$1" = pair ]; then
  write_one valid
  # Publish the second immediately after pickup so the first file cannot just be overwritten.
  n=0
  while ! absent optimize && [ "$n" -lt 50 ]; do sleep 0.2; n=$((n+1)); done
  absent optimize || exit 1
  write_one valid
else
  write_one "$1"
fi
PROBE
}
s1since=$(s1adb shell date +%s | tr -d '\r')
s1probe pair
```

Expect one transition into `running` for the update service, one manual compile and a return to `stopped`. The app update status must remain byte-for-byte unchanged. A brief waiting state can pass between samples. Check the log from the saved device timestamp without clearing any buffer.

```sh
s1manual_log() {
  s1adb shell 'logcat -d -v epoch -s glassworks_update' |
    awk -v t="$s1since" '$1+0 >= t && /compile: .*manual, versionCode/ {print}'
}
s1manual_log
s1read
```

Expected sequence for installed version **N** (N is the installed version, J identifies one updater process):

```text
waiting: manual, versionCode N, job J, checking memory
running: manual, versionCode N, job J, … MB available, profman
ok: manual, versionCode N, job J, … s, odex … MB, profman
```

A low-memory wait can add waiting lines. Record any ProfileInstaller fallback. Require exactly one running and one successful terminal line for the pair, no other manual job after an extra 12 seconds, and both app requests and the root ticket gone. If skipped, failed, stalled, restarted or unexpectedly hot, make no more requests. Record the result and recover safely. Never kill the compiler or change thermal settings. Compare the new ARM ODEX byte count and mtime, compiler filter, temperatures, PID/start ticks, version and update status with baseline. A large ODEX may already have been present. Do not claim a speedup or require a size increase.

## 4. Check four refusals · 1–2 minutes

With the service stopped, run **one command at a time**, in order. After each, allow 12 seconds (several normal three-second agent passes). Check the running monitor, `s1manual_log` and the file checks below before moving on. No service start, new manual log entry, ticket, change in compile or update status, or app restart is allowed. If anything starts, stop testing and proceed to recovery after it settles.

| Command | Deliberate defect | Expected app file |
|---|---|---|
| `s1probe owner` | Owner and group 0 instead of the app | Regular file remains |
| `s1probe nine` | Valid word plus newline, nine bytes | Regular file remains |
| `s1probe link` | App-owned symlink to a private, valid eight-byte fixture | Link and unchanged target remain |
| `s1probe old` | Verified mtime more than 120 seconds old | Agent consumes it and discards it |

```sh
s1manual_log
s1root <<'OBSERVE'
set -eu
cd /data/data/sh.edm.s1kiosk/files
for p in optimize optimize.test-target /data/glassworks/update/optimize; do
  if [ -L "$p" ]; then echo "$p symlink"
  elif [ -e "$p" ]; then stat -c '%n %s bytes' "$p"
  else echo "$p absent"; fi
done
OBSERVE
```

Between refusal cases unlink only the just-verified fixture left by that case. For the link case unlink the symlink first and then its target. No wildcard, directory removal or profile cleanup. If ownership of a path is uncertain, stop rather than remove it.

```sh
s1root <<'CLEAN'
cd /data/data/sh.edm.s1kiosk/files || exit 1
rm -f optimize optimize.test-target
CLEAN
```

## 5. Restore · 2 minutes

Use this on success and on any failure after creating the override. **Remove the marker first.** Wait for the updater to stop without interrupting it. On a partially completed test remove only the exact test fixtures left by this session, including `optimize.tmp` if present. If a real update has begun, wait for it and consult the coordinator before further changes.

```sh
s1adb shell "su -c 'rm -f /data/glassworks/dev/override'"
s1adb shell getprop init.svc.glassworks_update
```

After confirming idle, remove the four scripts, then the empty directory. Restart only the agent once. If activation never happened, remove only what was staged and leave the signed agent alone.

```sh
s1root <<'RESTORE'
set -eu
case "$(getprop init.svc.glassworks_update)" in ""|stopped) ;; *) exit 1 ;; esac
cd /data/glassworks/dev
test ! -e override
rm -f agent.sh glassworks_agent_lib.sh update.sh glassworks_frame.sh
cd /data/glassworks
rmdir dev
setprop ctl.restart glassworks_agent
RESTORE
s1read
```

Wait for the **original signed source**, agent running, original frame version, original healthy radio mode and working dashboard. Compare PID/start ticks, app version, LRU margin, update status and temperatures with baseline. Verify the override directory, test files and root ticket are absent. An older signed agent may leave the temporary capability published. If the baseline was empty and the restored old agent still reports `1:dev`, clear just that temporary property with `s1adb shell "su -c 'setprop sys.glassworks.optimize.version \"\"'"` and verify the empty value. Leave the real compile result intact. Recheck Manage health and revoke only access obtained for this session.

No routine reboot. If the original agent or radio does not recover, keep the marker absent and local access open, report the fault and agree on recovery with the coordinator before considering a reboot. Hand back elapsed time, the four refusal outcomes, number of jobs, status sequence and version, whether the process survived, temperatures, ODEX measurements and restoration result. Report unresolved checks explicitly.
