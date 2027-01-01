# Scripts from dashboards, in a process without rights

Some dashboards hold JavaScript: button-card's `[[[ ... ]]]`. This module runs it on the panel without a browser page:
[quickjs-ng](https://github.com/quickjs-ng/quickjs) in an Android service with `isolatedProcess`. Nobody here wrote these
scripts, and the engine is C code, so the process has nothing worth taking.

**What the process gets:** the states a script reads, as JSON the app wrote, and the script.
**What it never gets:** the sign-in token, the connection to Home Assistant, a file, the network, or a way to call a service.
Android gives an isolated process a user id of its own without any permission (`IsolatedProcessTest` tries the app's files, its
storage and a socket from inside).

## How it's put together

| Part | Where | What it does |
|---|---|---|
| Engine | `native/src/engine.c` | QuickJS with limits, the `states` object, and a way for a script to leave |
| Sandbox | `sandbox.js` | Runs first. Any name the engine doesn't have ends the script, under `typeof` and in a `try` too |
| Process | `ScriptService.kt` | One engine behind a binder |
| The app's side | `ScriptProcess.kt` | Starts the process with the first unit, runs units again when a state they read changes, replaces the process when it stops |

Nothing in `dev.glassworks.scripts` knows about cards (`ScriptsBoundaryTest`). A user of this module brings a **space**: one script of the app's own, which gets a `host`
and returns an object whose methods run other people's scripts. Each card is a **unit** of its space.

```js
(function (host) {
  // host.states       every state, read as in Home Assistant's frontend; each read is noted for the unit
  // host.entity(id)   one state, without noting it
  // host.guard(what)  an object that has what you put on it, and ends the script when it's asked for anything else
  // host.leave(what)  ends the script: only a browser can run it
  return { run(unit, args) { return 'a text'; }, forget(unit) { } };
})
```

## How a run ends

| Ending | When | Then |
|---|---|---|
| `OK` | It has an answer | It runs again when a state it read changes |
| `LEFT` | It asked for the page, `Intl`, a withheld attribute, or anything else a browser has and this hasn't | The unit is over: show the card in a browser |
| `TIME` | Over 50 ms of processor time | Over |
| `MEMORY` | The engine reached 16 MB | Over. The others run in a new process |
| `CRASHED` | The process stopped or hung (4 s) with it twice, the second time alone, or doesn't start | Over |

With no unit there is no process, and it ends 30 seconds after the last one. An app registers it with `VitroScripts.register()`,
which loads nothing by itself: the setting has to be on, and a card has to have a script. Nothing of a script or a state goes into a log.

## Building and testing

Gradle runs `native/build.sh`, which downloads the engine's source by hash. It needs NDK r27c
(`sdkmanager --install "ndk;27.2.12479018"`), bash and curl; Gradle's build cache spares most builds all of that.

- `./gradlew :engine-vitro-scripts:testDebugUnitTest` runs the real engine, built with this computer's compiler.
- `./gradlew :engine-vitro-scripts:connectedDebugAndroidTest` runs the real process, on an emulator (Android 8 or newer).
- `native/check.sh` runs the engine under the address and undefined behavior sanitizers, and as a 32-bit program: every
  allocation fails once, and 24,000 broken scripts. About half a minute.

**Updating quickjs-ng:** read every [advisory](https://github.com/quickjs-ng/quickjs/security/advisories) since our version,
change `VERSION` and `SHA256` in `native/build.sh` and the version in `THIRD-PARTY-NOTICES.md`, and run all three.

Android 6 and 7 keep the web view: the library is built for Android 8, and the legacy app doesn't carry it.
