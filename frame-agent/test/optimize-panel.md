# Optimize from Manage on a development S1 Plus

**Untested on hardware. A maintainer-arranged real panel run and review of the light, dark and phone pictures are required before merge.** Record the date, public model, Android version, app and frame versions, actual results and any failures in the PR. Keep all credentials, device identifiers and raw diagnostics private.

Manage posts to `/action/optimize` in its signed-in session. The agent advertises `sys.glassworks.optimize.version=1` and takes exactly eight bytes, `optimize`, from the app's `files/optimize` with the boot verifier's `--move`. Only the verified UID and timestamp cross into the root-only updater directory. Both sides check freshness (0–120 seconds). The existing `glassworks_update` one-shot checks the UID against PackageManager and the data directory, reads the installed version and uses the frame's configured package and the APK's profile. An update supersedes a pending job or waits for an active manual compile to finish. A successful command still needs a fresh measurement in About.

## Before changing anything

1. Use a dedicated S1 Plus on Android 10 with a 32-bit Glassworks process, a working signed bundle, a known recovery path and an authorized local connection. Obtain a diagnostics token first using [the panel guide](../../.agents/skills/glassworks-panel/SKILL.md#1-get-access). Ask the maintainer to approve the temporary app and service overrides, the restarts and the use of adb for operations outside the API. Use a private working directory outside the checkout for backups. Set `PANEL` and `AUTH` per the guide. Use the repo root as the working directory for commands below.
2. Read health and radio settings privately. Record the installed version, current radio mode, dashboard and whether it opens normally. Confirm no update is running or staged, no developer override exists, and the off switch is clear. Stop if any prerequisite fails.

```sh
curl -fsS -H @"$AUTH/token" "$PANEL/manage/api/health"
curl -fsS -H @"$AUTH/token" "$PANEL/manage/api/settings?section=radio"
adb shell getprop ro.glassworks.frame.version
adb shell getprop sys.glassworks.agent.source
adb shell getprop init.svc.glassworks_update
adb shell getprop persist.glassworks.compile_after_update
adb shell "su -c 'test ! -e /data/glassworks/dev && test ! -e /data/glassworks/bundle/next'"
```

3. Use only a maintainer-supplied release-like APK with the baseline profile, same package, signing certificate and versionCode as the installed app. This allows `install -r` in both directions without clearing data. Set `CANDIDATE` and `BACKUP` to private host paths. Require one base APK, compare the backup hash with the device's hash and compare the two APKs' signers and versions before installing. Stop on any mismatch. Keep root access available independently of Manage.

```sh
pkg=sh.edm.s1kiosk
base=$(adb shell pm path "$pkg" | tr -d '\r' | sed -n 's/^package://p')
adb pull "$base" "$BACKUP"
adb shell sha256sum "$base"
sha256sum "$BACKUP"
for apk in "$BACKUP" "$CANDIDATE"; do
  apksigner verify --print-certs "$apk"
  aapt dump badging "$apk" | head -1
done
adb install -r "$CANDIDATE"
```

Expect `Success`. Verify the installed APK hash again using its new `pm path`. Let HOME load and sign in to Manage. On the old bundle, About must show no Optimize button. Select a candidate that measures **No** on a fresh install. If it reads **Yes**, **Couldn't check** or never finishes checking, record the outcome and restore. Do not force a result by deleting profiles.

## Activate the two slots temporarily

Only the developer directory changes. No boot image, bundle version, partition or radio setting changes. On a host with a POSIX shell, transfer these files from the exact tested revision without converting line endings. Check each remote hash before creating the override marker. Stop and recover on any error.

```sh
(
  set -eu
  dev=/data/glassworks/dev
  adb shell "su -c 'mkdir -m 700 $dev'"
  stage() {
    adb shell -T "su -c 'cat > $dev/$2'" < "$1"
    actual=$(adb shell "su -c 'sha256sum $dev/$2'" | cut -d' ' -f1)
    test "$actual" = "$(sha256sum "$1" | cut -d' ' -f1)"
  }
  stage frames/aqara-s1-plus/tools/radio/glassworks_agent.sh agent.sh
  stage frame-agent/glassworks_agent_lib.sh glassworks_agent_lib.sh
  stage frame-agent/glassworks_update.sh update.sh
  stage frames/aqara-s1-plus/tools/root/glassworks_frame.sh glassworks_frame.sh
  adb shell "su -c 'touch $dev/override'"
  adb shell "su -c 'setprop ctl.restart glassworks_agent'"
)
adb shell getprop sys.glassworks.agent.source
adb shell getprop sys.glassworks.optimize.version
```

Wait for `dev` and `1`. If the agent fails to start, remove the override immediately using the recovery steps. Confirm the original radio mode and working dashboard.

## Check the result

1. Open Manage → About on desktop and phone. Expect **Optimized** with **No**, one **Optimize** button and the time estimate. Note the current `sys.glassworks.update.status`. Open About in a second signed-in tab.
2. Tap Optimize in both tabs in quick succession. Expect **Optimizing…** and automatic refresh. The button disappears. Read the following while waiting and again after completion.

```sh
adb shell getprop init.svc.glassworks_update
adb shell getprop sys.glassworks.compile.status
adb shell getprop sys.glassworks.update.status
adb shell logcat -d -s glassworks_update | grep 'compile: .*manual, versionCode'
```

3. Expect one job. The log should show `waiting: manual, versionCode N,`, then one `running: manual, versionCode N,` and one `ok: manual, versionCode N,` for the installed version. The updater returns to `stopped`. The APK, app version and update status remain unchanged. Observe responsiveness, warmth and any restarts. The job lowers priority and waits on low memory, but has no dedicated thermal guard.
4. About should settle on **Yes** without a button. If it still measures **No**, expect “Glassworks still isn’t optimized. Try again later.” Leave the page open for another minute and confirm there is no automatic second job. Record any `skipped`, `error` or inconclusive measurement as such. Compare the real result with the mockups before signing off. The update race and failure injections belong in [the off-device tests](shell-tests.sh). No update needs to be installed during this panel run.

## Recovery and handback

Remove the marker first, including if setup failed. Let an active updater finish before removing the staged scripts. Only remove files created by this session. Return to the original signed services with a restart and reinstall the exact saved APK. Never stop the launcher to swap its files.

```sh
adb shell "su -c 'rm -f /data/glassworks/dev/override'"
adb shell getprop init.svc.glassworks_update
# Continue once stopped or never started.
adb shell "su -c 'cd /data/glassworks/dev && rm -f agent.sh glassworks_agent_lib.sh update.sh glassworks_frame.sh'"
adb shell "su -c 'rmdir /data/glassworks/dev'"
adb install -r "$BACKUP"
adb reboot
```

Confirm HOME loads, the APK hash matches the backup, the signed agent source and frame version are back, and health, radio mode and dashboard match the starting state. Android regenerates optimized code and may retain a different compilation state after reinstall. Check the actual answer and record it separately. If the UI fails, keep local access and use the saved APK and original services for recovery. Revoke the temporary token with `curl -fsS -X DELETE -H @"$AUTH/token" "$PANEL/manage/api/clients/self"` and withdraw any temporary root grant.
