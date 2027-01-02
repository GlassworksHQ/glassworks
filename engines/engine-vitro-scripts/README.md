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
  // host.shared(e)    whether the error `e` says that a script tried to change what all of them share: then it should leave
  return { run(unit, args) { return 'a text'; }, forget(unit) { } };
})
```

## How a run ends

| Ending | When | Then |
|---|---|---|
| `OK` | It has an answer | It runs again when a state it read changes |
| `LEFT` | It asked for the page, `Intl`, a withheld attribute, or anything else a browser has and this hasn't | The unit is over: show the card in a browser |
| `TIME` | Over 50 ms of processor time, and then over 400 ms by itself: a slow moment is no fault of the script's | Over |
| `MEMORY` | The engine reached 16 MB with it, and again alone in a new process, or for the third time in 10 minutes | Over. The others run in a new process |
| `CRASHED` | It hung: 0.5 s of processor time past its own, or 15 s by the clock alone. Or the process stopped while it ran alone: twice in a row, or six times in 10 minutes, where a stop while every state goes over counts only for the six. Or the process didn't start six times in a row | Over |

**One script can't get at another.** All of them run in one context, where everything they share is frozen: the built-in objects, the states,
what the space hands them. One that tries to change any of it leaves (`host.shared`), so nothing of a script stays after its run. What `eval`
declares would stay, so `eval` leaves too. A script becomes a function through `host.script`, which freezes it as well: it can name itself. A context for each card would do the same, for 50 to 70 KB and half a millisecond a card.

**A large home fits.** What the engine holds of an ordinary home's states once a script has gone through all of them, of the 16 MB it may have:

| States | 64-bit | 32-bit |
|---|---|---|
| 2,000 | 1.7 MB | 1.2 MB |
| 5,000 | 3.7 MB | 2.6 MB |
| 8,000 | 5.7 MB | 3.9 MB |
| 20,000 | 14.0 MB | 9.6 MB |

States with the same attributes share one shape, and equal short texts are one text (`lasting` in `engine.c`).

**An allocation that fails ends the engine on the spot.** It jumps out of QuickJS, which isn't touched again, and the process is replaced. QuickJS's own
ways out of a full memory have had bug after bug, and a script can choose which allocation fails.

**A hang** is a loop in the engine's own C code, such as `reverse()` of an array of four billion: no time limit reaches it. While a call takes long the app asks
the process which unit it's at and how much processor time that has had, and ends the process for it. The others wait for that and for a new process.

**When the process stops, nobody is over for what happened while they didn't run.** Each card that was in the call runs by itself next, and the one it stops with again is tried
once more at once. Cards that were there three times in 10 minutes though none of them stops it alone go on by themselves for a while. All pages share the
process (`SharedProcess`): its end for one page's card isn't held against another page's, and a card that runs by itself is alone among all pages.

With no unit there is no process, and it ends 30 seconds after the last one. There is one exception: starting it takes seconds on a slow panel, nearly all of it Android's,
so `ScriptCards.prepare` starts it as soon as the dashboard shows that its first page has such a card (`CompatWarmup`), once, while the page is still being built. An app registers it with `VitroScripts.register()`,
which loads nothing by itself: the setting has to be on, and a card has to have a script. Nothing of a script or a state goes into a log.

## Before other people's cards run here

Good enough for button-card behind its Labs switch. Cards that anybody may publish need two more things:

- **Cards that have already answered run first after a restart.** Today they wait in the order they came, behind a card that may hang.
- **A hanging card costs the others less.** Each one costs everyone a new process, once: measured up to 6.6 s on a slow emulator with two in a row.

## Building and testing

Gradle runs `native/build.sh`, which downloads the engine's source by hash. It needs NDK r27c in the Android SDK's own folder
(`sdkmanager --install "ndk;27.2.12479018"`; `ANDROID_NDK_HOME` isn't read), bash and curl; Gradle's build cache spares most builds all of that.

- `./gradlew :engine-vitro-scripts:testDebugUnitTest` runs the real engine, built with this computer's compiler.
- `./gradlew :engine-vitro-scripts:connectedDebugAndroidTest` runs the real process, on an emulator (Android 8 or newer).
- `native/check.sh` runs the engine under the address and undefined behavior sanitizers, and as a 32-bit program: every
  allocation fails once, scripts that go for each other or for the stack, and 24,000 broken ones. About half a minute.

**Updating quickjs-ng:** read every [advisory](https://github.com/quickjs-ng/quickjs/security/advisories) since our version,
change `VERSION` and `SHA256` in `native/build.sh` and the version in `THIRD-PARTY-NOTICES.md`, and run all three.

Android 6 and 7 keep the web view: the library is built for Android 8. The legacy release doesn't carry it, and where an app that does runs on an older Android (the S1's legacy test app), `VitroScripts.register` does nothing.
