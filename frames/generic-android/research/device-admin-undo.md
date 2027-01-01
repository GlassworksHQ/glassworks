---
topic: install
evidence: verified
---

# Undo and the device admin: who can turn it off on Android 6 to 16?

**Status (2027-01-01): working.** The app drops its own device admin when adb asks it, but up to 1.3.0-beta.2 only when it was
already running. Kiln now asks again until it's done. Only an app that can't start needs someone to tap in Settings.

Device: Android emulators, API 23 and 26 (`system-images;android-23|26;default;x86_64`), with the legacy APK built for x86_64
and signed with a throwaway key. Starting state: fresh data, the APK installed, its device admin turned on with
`dpm set-active-admin`, the app not running. Android 7 and 9 to 16 were read in AOSP's source, not run.

## Question

Kiln's Undo stopped with `Failure [DELETE_FAILED_DEVICE_POLICY_MANAGER]`, and a second Undo stopped the same way. Android
refuses to uninstall an active device admin, so Undo first asks the app to drop it. Why didn't the app, and what else can?

## How we got here

`dpm` was the obvious way out, and it's closed on every version (below). That leaves the app, which may always drop its own
admin. `MainActivity` has an extra for it, `remove_admin`, and the package and receiver names Kiln sends are right. But the
activity read the extra in `onCreate` before the screen policy had started, and `ScreenPolicy.removeAdmin()` did nothing until
then. A request that starts the app was lost; one that reaches a running app worked. Undo then ran `am force-stop`, so the
next Undo found the app stopped again.

## What we tried

`P` is `dev.glassworks.generic_android.legacy`. Each result is the same on Android 6.0 and 8.0 unless it says otherwise.

1. **Ask an app that isn't running, once** (2027-01-01, verified): lost.
   ```
   $ adb shell am start -n $P/dev.glassworks.MainActivity --ez remove_admin true
   $ adb shell dumpsys device_policy | grep $P/     # still listed after 20 s
   $ adb shell pm uninstall $P
   Failure [DELETE_FAILED_DEVICE_POLICY_MANAGER]
   ```
   After `am force-stop` and one more request: still listed after 20 s.
2. **Ask the running app a second time** (2027-01-01, verified): the admin is gone within about a second.
3. **`dpm remove-active-admin`** (2027-01-01, verified): dead end. Android 6.0's `dpm` doesn't have the command and prints its
   usage. Android 8.0 answers `SecurityException: Attempt to remove non-test admin`.
4. **The same in AOSP's source, 6.0.1 to 16** (2027-01-01, read): `dpm` has the command from 7.0 on, and
   `DevicePolicyManagerService.forceRemoveActiveAdmin` takes only an admin whose app is `android:testOnly`. Ours isn't.
5. **Open the list in Settings** (2027-01-01, verified):
   ```
   $ adb shell am start -n com.android.settings/.DeviceAdminSettings
   ```
   It shows Glassworks with a checkmark. The alias is exported in the manifests of 6.0.1 to 16 (read). The app's own page,
   `DeviceAdminAdd`, closes itself when it's started as a new task, and `am start` always does that (read).
6. **Kiln's Undo itself** (2027-01-01, verified), with `frames/generic-android/installer/run-node.ts --undo` and an app that
   wasn't running. Before the fix it stopped with the error above, twice in a row. With it, Undo removed the same app in 12 s
   on Android 6.0 and 8 s on 8.0.
7. **An app that can't start** (2027-01-01, verified), made with `pm disable` on its activity. Undo asked for 30 s, opened the
   list and waited. After a tap on Glassworks and then Deactivate, it went on and removed the app.
8. **The fixed app, not running, asked once** (2027-01-01, verified): the admin is gone after about 2 s.
9. **Another app on the device asks** (2027-01-01, verified), as an ordinary app's uid on a rooted emulator:
   ```
   $ adb shell su 10099 am start --user 0 -n $P/dev.glassworks.MainActivity --ez remove_admin true
   SecurityException: Permission Denial: ... requires android.permission.WRITE_SECURE_SETTINGS
   ```
   The admin stays on, whether the app is running or not. The same uid may open Settings' start page, so it's our permission
   that stops it. Leave out `--user 0` and Android refuses for another reason, which proves nothing.

## Result

| Who | Can turn the admin off? | Evidence |
|---|---|---|
| The app, asked while it runs | yes | 2 |
| The app, started by the request | up to 1.3.0-beta.2 no, with the fix yes | 1, 8 |
| adb's `dpm` | no, on any version | 3, 4 |
| Another app, through our activity | no | 9 |
| Someone in Settings | yes | 7 |

So `dropAdmin` in `kiln/packages/app-adb` repeats the request every 4 s for up to 30 s, which also works with the versions
already installed. `adminByHand` opens Settings' list when that isn't enough and waits up to ten minutes.

## How to reproduce

Use an emulator. Install the legacy APK, turn its admin on with `dpm set-active-admin $P/dev.glassworks.AdminReceiver`, run
`am force-stop $P`, then the commands above. They change only the app and its device admin; uninstalling the app undoes it.

## Recovery and handback

Nothing to hand back: the emulators were thrown away. No real device was used.

## Open questions

- Whether makers' own Settings, such as Fire OS, open the list under the same name. If they don't, Kiln opens Settings'
  Security page. Untested.
- A real device with Android 6 or 7 is untested.
