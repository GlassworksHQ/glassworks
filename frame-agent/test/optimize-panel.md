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
test "$(awk 'BEGIN {print 6*7}')" = 42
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
s1clear() {
s1root <<'CHECK'
set -eu
f=/data/data/sh.edm.s1kiosk/files
r=/data/s1kiosk/radio
b=/data/glassworks/bundle/current
test -d "$f" && test ! -L "$f" || exit 1
absent() { for p do [ ! -e "$p" ] && [ ! -L "$p" ] || { echo "occupied: $p"; exit 1; }; done; }
absent /data/glassworks/dev/override /data/glassworks/bundle/next /data/glassworks/update/optimize \
  /data/glassworks/update/optimize.tmp "$r/optimize" "$r/apk-starts" "$f/optimize" "$f/optimize.tmp" "$f/optimize.queued" \
  "$f/optimize.test-target" "$f/update/pending.apk" "$f/frame/bundle-in/manifest" "$f/radio/fw-request" \
  "$r/fw/request" "$r/fw/in-progress" "$r/fw/in-progress.tmp" "$r/fw/restore-tries" \
  "$r/otbr-agent" "$r/ot-ctl" "$r/hotspot-name.apk" "$r/hotspot-name-module.new" \
  "$r/hotspot-name.apk.new" "$r/adbd-auth-module.new" "$r/adbd-auth-failed"
case "$(getprop sys.glassworks.radio.fw)" in "idle "*|"ok "*) ;; *) exit 1 ;; esac
case "$(getprop sys.s1kiosk.bootwriter.status)" in ""|ok|installed) ;; *) exit 1 ;; esac
for d in "$r/boot-writer" "$r/boot-upgrade"; do
  absent "$d/run.lock" "$d/state.tmp"
  if [ -e "$d/state" ]; then test "$(cat "$d/state")" = "checked ok"; fi
done
if pgrep -f '[g]lassworks_bootwriter.sh' >/dev/null; then exit 1; else test "$?" = 1; fi
test "$(cat /dev/glassworks/active)" = "$b $(getprop ro.glassworks.frame.version)"
boot=$(magisk --path)
test -x "$boot/glassworks_verify"
if [ -f "$b/bootwriter/glassworks_bootwriter.sh" ]; then test -s "$boot/glassworks_bundle.keys"; fi

m=/data/adb/modules
a=$m/glassworks_adbd_auth
h=$m/s1kiosk_hotspot_name
for mod in "$a" "$h"; do absent "$mod/disable" "$mod/remove" "$mod/update"; done
if [ "$(getprop persist.glassworks.adb_auth)" = off ]; then
  absent "$a"
  test "$(getprop sys.glassworks.adb.auth)" = off
else
  test "$(getprop sys.glassworks.adb.auth)" = on
  test -f "$a/module.prop"
  for file in system/bin/adbd system/lib/libadbd.so; do
    cmp -s "$a/$file" "/$file"
    sha256sum "$a/$file"
  done
fi
ov=product/overlay/S1HotspotName/S1HotspotName.apk
if [ "$(getprop persist.glassworks.hotspot_name)" = android ]; then
  absent "$h" "/$ov"
  test "$(getprop sys.glassworks.hotspot_name.status)" = android
else
  test "$(getprop sys.glassworks.hotspot_name.status)" = glassworks
  test -f "$h/module.prop"
  test "$(ls -A "$h/system/product/overlay")" = S1HotspotName
  cmp -s "$b/hotspot-name.apk" "$h/system/$ov"
  cmp -s "$b/hotspot-name.apk" "/$ov"
  cmd overlay list sh.edm.s1kiosk.overlay.hotspotname | grep -qF '[x] sh.edm.s1kiosk.overlay.hotspotname'
fi
echo 'paths clear'
CHECK
}
s1read && s1clear && s1root <<'EMPTY'
test ! -e /data/glassworks/dev && test ! -L /data/glassworks/dev
EMPTY
```

**Stop on any failed command or unclear reading.** Require `paths clear` and an absent developer directory. Compare the two enabled adbd module hashes privately with `AA_FIXED` and `AA_LFIXED` in the approved S1 agent. Stop on drift, any pending or interrupted firmware or boot work, a missing keyring when the signed bundle carries the writer, either update status `requested` or `running`, or a nonempty `sys.glassworks.bundle.staged`. Leave existing files and properties alone.

Require a working signed source (`bundle …`), healthy radio in its original mode, one live kiosk process, idle updater and bundle service, no pending work, no compile opt-out and clear paths. Record versionCode **N**, frame version, source, PID and start ticks, ARM ODEX bytes and mtime, compile and update status, initial capability and temperatures. Divide valid millidegree values by 1,000. Do not interpret a sentinel as a temperature. Follow the session's thermal limits. Prefer at least 300 MiB available so the job can start immediately.

**Force-stop margin must be at least 12 before writing anything.** In the LRU header take the smaller of `total − non-act at` and `total − non-svc at`. For example, 23 total with both boundaries at 9 gives 14. Stop if missing, ambiguous or below 12. Never use a force-stop to test the margin. If any preflight condition fails, leave the panel untouched.

## 2. Load the four scripts · 2 minutes

Start this read-only monitor in a second authorized terminal **before activation**. Keep it running through the final signed-agent restart and restoration checks. Record all transitions, the highest valid temperature, and any gaps. The kiosk PID and start ticks must stay the same.

```sh
s1adb shell -T "su -c 'sh -s'" <<'WATCH'
while :; do
  date +%T
  p=$(pidof sh.edm.s1kiosk)
  awk '{print "pid/start_ticks", $1, $22}' "/proc/$p/stat" || exit 1
  for k in init.svc.glassworks_agent init.svc.glassworks_update sys.glassworks.compile.status sys.glassworks.update.status
  do printf '%s = %s\n' "$k" "$(getprop "$k")"; done
  for z in /sys/class/thermal/thermal_zone*; do
    printf '%s %s mC\n' "$(cat "$z/type")" "$(cat "$z/temp")"
  done
  sleep 1
done
WATCH
```

In the first terminal save the panel time before the first restart. Keep the init and updater records for the whole window, including short and non-manual runs. Check each updater PID and every init start against the samples. Keep only redacted results. Never clear log buffers.

```sh
s1since=$(s1adb shell date +%s | tr -d '\r')
s1log() {
  s1adb shell 'logcat -b all -d -v epoch -s init glassworks_update' |
    awk -v t="$s1since" '$1+0 >= t && /glassworks_update/ {print}'
}
s1log
```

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
  s1clear
  s1adb shell "su -c 'touch $dev/override && setprop ctl.restart glassworks_agent'"
)
s1read
```

Wait for the single agent restart to finish. Require source `dev`, capability `1:dev`, agent `running`, original radio mode and healthy status, unchanged kiosk PID/start ticks and margin at least 12. Stop and recover on any mismatch. Do not restart the app.

## 3. Observe one job from two requests · 2–5 minutes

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
      stat -c 'target %d:%i:%Y:%u:%g:%a:%s' optimize.test-target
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
  stat -c 'fixture %d:%i:%Y:%u:%g:%a:%s' optimize.tmp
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
s1probe pair
```

Expect one transition into `running` for the update service, one manual compile and a return to `stopped`. The app update status must remain byte-for-byte unchanged. A brief waiting state can pass between samples. Check the log from the saved device timestamp without clearing any buffer.

```sh
s1log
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

With the service stopped, run **one command at a time**, in order. Record the device time just before each request. After each, allow 12 seconds (several normal three-second agent passes). Check the running monitor, `s1log` and the file checks below before moving on. Count every updater start since that case began. Any new updater PID, init start, ticket, compile or update status change, or app restart fails the case. If the logs lack full start coverage, say “no start seen” and note the sampling interval or gap. If anything starts, stop testing and proceed to recovery after it settles.

| Command | Deliberate defect | Expected app file |
|---|---|---|
| `s1probe owner` | Owner and group 0 instead of the app | Regular file remains |
| `s1probe nine` | Valid word plus newline, nine bytes | Regular file remains |
| `s1probe link` | App-owned symlink to a private, valid eight-byte fixture | Link and unchanged target remain |
| `s1probe old` | Verified mtime more than 120 seconds old | Agent consumes it and discards it |

```sh
s1log
s1root <<'OBSERVE'
set -eu
cd /data/data/sh.edm.s1kiosk/files
if [ -L optimize ]; then
  test "$(readlink optimize)" = optimize.test-target
  test ! -L optimize.test-target && test -f optimize.test-target || exit 1
  test "$(stat -c %u:%g:%a:%s:%h optimize.test-target)" = "$(stat -c %u:%g ..):600:8:1"
  test "$(cat optimize.test-target)" = optimize
fi
for p in optimize optimize.tmp optimize.queued optimize.test-target /data/s1kiosk/radio/optimize \
  /data/glassworks/update/optimize /data/glassworks/update/optimize.tmp; do
  if [ -L "$p" ] || [ -e "$p" ]; then stat -c '%n %d:%i:%Y:%u:%g:%a:%s' "$p"
  else echo "$p absent"; fi
done
OBSERVE
```

Compare the private stat readings with those recorded before publication. Between cases, unlink only matching fixtures. For the link, require the same target, content, owner, group and mode, then unlink the symlink first and its target second. Never follow the link to clean it up. Stop if anything differs.

## 5. Restore · 2 minutes

Use this on success and on any failure after creating the developer directory. If a real update has begun, wait for it and consult the coordinator before further changes.

1. **Clear the session's requests first.** Run the observation block. Match each leftover app request, temporary file or target to its recorded device, inode, mtime, owner, mode and contents. Unlink only those exact files one at a time. A queued file is never ours. Allow an in-flight pickup to settle.
2. Check both `/data/glassworks/update/optimize` and its `.tmp` sibling. If present, wait for normal consumption. For a stranded ticket with the service stopped, require a single-link root-owned regular file, the exact app UID and recorded valid request mtime, and the current boot ID. Compare privately without printing the ticket. Unlink only the matching ticket. Never delete an unknown, partial or changing file. Stop and report any uncertainty.
3. Repeat the observation block after another agent pass. Require every path absent, including the agent scratch file `/data/s1kiosk/radio/optimize`. Remove the marker only now. Wait for idle without interrupting any job.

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

Wait for the **original signed source**, agent running, original frame version, original healthy radio mode and working dashboard. Compare PID/start ticks, app version, LRU margin, update status and temperatures with baseline. Verify the override directory, test files and root ticket are absent. An older signed agent may leave the temporary capability published. If the baseline was empty and the restored old agent still reports `1:dev`, clear just that temporary property with `s1adb shell "su -c 'setprop sys.glassworks.optimize.version \"\"'"` and verify the empty value. Leave the real compile result intact. Repeat **all of step 1** including Manage health, radio settings, the empty developer directory and every module, firmware, boot and request check. Run `s1log` once more before stopping the monitor with Ctrl+C. Revoke only access obtained for this session.

No routine reboot. If the original agent or radio does not recover, keep the marker absent and local access open, report the fault and agree on recovery with the coordinator before considering a reboot. Hand back elapsed time, the four refusal outcomes, number of jobs, status sequence and version, whether the process survived, temperatures, ODEX measurements and restoration result. Report unresolved checks explicitly.
