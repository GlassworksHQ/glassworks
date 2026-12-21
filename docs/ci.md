# CI

The repo has two workflows. Neither needs a secret, so both run the same on forks.

## Build

`.github/workflows/pr.yml` ("Build") runs on every pull request, on every push to `slim` and by hand. Its one job, `build`, sets up Temurin 21, Gradle and Android SDK platform 37.2, runs `./gradlew :generic-android:assembleDebug -Ps1Abi=arm64-v8a`, and keeps the debug APK for 7 days as the `slimpanel-debug-arm64` artifact. It builds the APK and runs no tests. Run the unit tests yourself with `./gradlew testDebugUnitTest`.

## Emulator tests

`.github/workflows/core-emulators.yml` holds every test that boots an Android emulator. It never runs on pull requests. It runs on a push to `slim` when Android code or the workflow changes, once a night at 03:17 UTC, and by hand (Actions, Emulator tests, Run workflow, or `gh workflow run core-emulators.yml --ref <branch>`).

| Job | What |
|---|---|
| `conformance (API 29, 34)` | The core's conformance test (`core/src/androidTest`). On API 34 the same emulator then runs the [engine contract](engine-contract.md) (`engines/conformance`) |
| `libs-api23` | `esphome-api-android` androidTest on Android 6 |
| `Vitro cameras on API 29` (`vitro-camera`) | Vitro's camera end-to-end test ([tools/vitro-camera-e2e](../tools/vitro-camera-e2e/README.md)): a live camera card over HLS and MJPEG against Clarity's fake Home Assistant on the runner, checked on screen |
| `report` | Opens, updates or closes the red-`slim` issue |

A red run on `slim` (push, nightly or manual) opens one issue, **Emulator tests fail on slim**, labelled `area: ci`, with a link to the run. Each later red run adds a comment to it. The next green run on `slim`'s newest commit closes it. A cancelled run, or a manual run on another branch, reports nothing.

A failed `conformance` job keeps two artifacts: the test report (`core-conformance-api<N>`) and each test's logcat (`core-conformance-api<N>-logcat`). When a conformance test fails it also logs what the main thread was doing: its stack, sampled five times, and the main looper's queue. Find it with `grep MainThreadReport`.

## Cancelled runs

A new push to `slim` cancels the older push run of `core-emulators.yml` (`concurrency` with the branch's ref). The nightly run, a manual run and a rerun each get a group of their own, so nothing cancels or holds them.

## Caches

Every Gradle job restores Gradle's home through `gradle/actions/setup-gradle`. `core-emulators.yml` also ends each Gradle job with a step that runs only on failure and deletes `~/.gradle/caches/modules-2/metadata-*`, so a failed run can't save a remembered "missing" artifact into the cache. It sets Gradle to try a repository 7 times, 2 s apart and twice as long each time, when it answers 429 or 5xx (`GRADLE_OPTS` at the top of the file).

Builds ask Google's mirror of Maven Central, `https://maven-central.storage-download.googleapis.com/maven2/`, before Central itself (the `repositories` blocks in `settings.gradle.kts`).

`.github/actions/apt-install` installs Ubuntu packages (`ffmpeg` in `vitro-camera`) from a cache of the `.deb` files.