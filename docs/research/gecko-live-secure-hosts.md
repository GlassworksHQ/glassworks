---
topic: perf
evidence: verified
---

# Gecko's secure hosts at runtime: does a new Home Assistant address need a restart?

**Status (2026-12-25): working on an emulator; not tried on a panel.** Gecko goes by a new
`dom.securecontext.allowlist` a few milliseconds after `GeckoPreferenceController.setGeckoPref`, for every page
that loads after it, in all three ways it can spread its processes. It must be set on the **default** branch: on the
user branch it is saved in Gecko's profile and counts for more than the app's prefs file at every later start.

Device: Android 10 emulator (x86_64, API 29). GeckoView 159.0.20261102144711, in a small app of its own, not in
Glassworks.

## Question

Home Assistant is usually plain http on the home's network, so its host has to be a secure context for the microphone,
AudioWorklet and service workers. The app wrote that list into the file Gecko reads at its start, and restarted itself
whenever the dashboard's address changed: in setup, the moment it found Home Assistant. Can Gecko take a new list while
it runs, also once its content processes are up?

## How we got here

- GeckoView has had `GeckoPreferenceController` for a while, but the pref is read in content processes too, which a
  change in the parent process has to reach. Reading the source doesn't say whether a process that has already read it
  asks again. So the pages had to say it themselves.
- A document is or isn't a secure context from the moment it's made. So a change can only count from the next load, and
  the question is which loads: the same session, a session that had another host, a new session.
- The trial had to run in every arrangement of processes a panel can have: GeckoView's default, with Fission, and with
  one content process and no GPU process, as the app sets it on devices with little memory.

## What we tried

Two made-up homes, `http://maple-home.test:8123` and `http://other-home.test:8123`, both served by one small server on
the computer through `adb reverse` and a hosts file bound over the emulator's. Their page reports `isSecureContext`,
`getUserMedia`, `audioWorklet.addModule` with a node, and `serviceWorker.register`. The app opened two sessions, one on
each, and changed the list between loads:

```kotlin
GeckoPreferenceController.setGeckoPref("dom.securecontext.allowlist", "maple-home.test", branch)
```

1. **On the user branch** (2026-12-25, verified). Each change took effect within 5 ms, read back with `getGeckoPref`.
   But in the next mode's run, a new process whose own prefs file had an empty list, the other home was a secure
   context before anything was set:
   ```
   default-1-other-before  isSecureContext: false
   fission-1-other-before  isSecureContext: true
   lowram-1-other-before   isSecureContext: true
   ```
   The last value set in the process before it (`other-home.test`) was in Gecko's profile. This is the dead end: a host
   the app has left would stay a secure context for good, whatever the app writes into its file.
2. **On the default branch** (2026-12-25, verified). The same steps, 1 to 6 ms a change, the same in all three modes:

   | Load | Default | Fission | One process |
   |---|---|---|---|
   | Before any change, both homes | not secure | not secure | not secure |
   | The same page reloaded after its host was set | secure | secure | secure |
   | The same session, another page | secure | secure | secure |
   | The other home, not on the list | not secure | not secure | not secure |
   | A session that had the other home before | secure | secure | secure |
   | A new session | secure | secure | secure |
   | The other home after it was added | secure | secure | secure |
   | The first home after it was taken off | not secure | not secure | not secure |

   "Secure" is all of it: the microphone opens, an AudioWorklet runs and a service worker registers. A frame inside the
   page had the same answer as the page. And the next process started with nothing on its list.
3. **Without the list, with the insecure-media prefs** (2026-12-25, verified). `media.devices.insecure.enabled` and
   `media.getusermedia.insecure.enabled` alone open the microphone on a page that isn't a secure context, but AudioWorklet
   and service workers stay off. So the list is needed.

## Result

`GeckoEngine.readdress` sets the default value, reads it back, and only then says the dashboard may load. A user value
is cleared if there is one (`about:config` could leave one); the stand-in for Gecko in the tests fails on a call that
sets one. If Gecko refuses, or hasn't answered in 2 seconds, the app restarts as it always did.

The legacy engine (GeckoView 144) doesn't get it: it holds every page to the origin it started with.

## How to reproduce

An activity with one `GeckoRuntime` (prefs file through `configFilePath`, `fissionEnabled(true)` for Fission, and
`dom.ipc.processCount: 1`, `fission.autostart: false`, `layers.gpu-process.enabled: false` for one process), two
`GeckoSession`s that grant every permission, and the call above between loads. Everything happens in the trial app's own
data; uninstalling it undoes it.

## Open questions

- How long Gecko takes on an S1, above all when the change comes right after a cold start. If it's more than 2 seconds
  there, the app restarts, as before.
- Pages that stay open don't change. The app loads the dashboard again anyway.
