# Changelog: voice

What changed in each release of `dev.glassworks:voice` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/voice/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **An app can use a wake word for something of its own.** `VoiceAssistantController.wakeWordTaken` is asked before a
  wake word starts a run. Return true, for example after stopping a ringing timer, and no run starts and nothing is
  sent to Home Assistant.
- **Home Assistant can check a wake word a second time** (Next-generation voice in its Labs, from 2026.12). With
  `VoiceFeature.WAKE_WORD_AUDIO` in the device's flags and `server.voice = controller`, `VoiceEngine` keeps the last 1.5
  seconds of sound in memory while Home Assistant asks for it, and sends them ahead of the command after an official wake
  word. `VoiceAssistantController` emits nothing until Home Assistant accepts the word, then `Listening` without
  `WakeDetected`. A rejected word, or no answer in 6 seconds, ends without an event. Custom and openWakeWord words
  skip the check, and without the flag nothing changes.
  `startListening()` and `VoiceEngine.yieldMicrophone()` end a check that is still running: nothing shows it, and nobody
  may have said the word. The new run emits `Listening` at once, and nothing Home Assistant still sends about the
  stopped one reaches it.

### Changed
- **`onTimerFinished` gives you the whole timer.** `VoiceAssistantController` calls it with a `Timer` instead of only the
  name, so an app can tell two timers with the same name apart. Use `it.name` where you used the name.
- **Another client that takes over the voice subscription ends the run of the one before it.** The run used to go on, with
  its audio going to the new client. A client that unsubscribes and subscribes again on the same connection within a second,
  as Home Assistant does to change its flags, keeps its run.
- **`setMuted(true)` throws away the sound that wasn't sent yet.** A run that sent none ends with `Idle`, also one Home
  Assistant hasn't answered yet. One that did goes on with what Home Assistant has. While muted, a reply or an
  announcement that asks for a follow-up ends with `Idle` too.

## [0.3.0] - 2026-12-27

### Added
- **A custom microWakeWord word from a manifest URL.** `CustomWords.add(url)` reads an ESPHome `micro_wake_word` manifest
  (`version: 2`), downloads the model it names in the background, checks it loads, and only then replaces the word it had;
  `progress`, `problem` and `onChanged` report where it is and why a try failed. The model's SHA-256 is taken at the download
  and the engine loads the file only while it matches. Pass it as `VoiceConfig.customWords`: `VoiceEngine` offers the word
  after the official ones (`WakeWord.Custom`, `WakeWords.parse(id, custom)`).
- **`AddressDownload`: one file from an address a person typed**, under the same rules as a custom word's (no passwords or
  exposed tokens, redirects checked, a size limit), with the same `CustomFailure` when it fails.

### Changed
- **The licence texts moved to a folder of their own.** The AAR's Apache-2.0 and BSD-3-Clause texts and its NOTICE
  are now in `META-INF/dev.glassworks/voice/` instead of at the top of `META-INF/`, as every Glassworks library's are,
  so an app can use it beside another library that carries the same licence without a duplicate-file error.

### Fixed
- **Stopping the engine while the microphone opens closes it.** `stop()` on one thread while the engine's own thread
  was opening the microphone (just after `setMuted(false)`) could miss it, and that microphone kept recording after
  `stop()`, with nothing left that could close it. A read that outlives `stop()` no longer delivers its audio either.

## [0.2.0] - 2026-11-26

### Changed
- **LiteRT 1.4.1 replaces TensorFlow Lite 2.16.1 for the wake word.** LiteRT is TensorFlow Lite under its new
  name, with the same `org.tensorflow.lite` API, and its native library is 16 KB page aligned, so the wake word
  loads on devices that use 16 KB memory pages (#962). LiteRT is on Google's Maven repository, not on Maven
  Central, so add `google()` to your repositories. Both libraries ship the same `org.tensorflow.lite` classes:
  if your app declares an `org.tensorflow:tensorflow-lite*` artifact, move it to the matching
  `com.google.ai.edge.litert` one, or the build fails on duplicate classes.

## [0.1.0] - 2026-11-22

### Added
- **First release on Maven Central.** An on-device wake word (microWakeWord, with openWakeWord models as
  a fallback) and a Home Assistant Assist client over the ESPHome native API, for Android 6 (API 23) and
  newer. It is the voice assistant the Glassworks S1 panel runs, split out of its pane (#152).
- **The API.** `VoiceAssistantController` (the Assist client), `VoiceEngine` and `VoiceInput` (the
  microphone and wake word), `VoiceConfig`, `VoiceEvent`, `UrlPlayer`, and the wake word catalogue
  (`WakeWords`, `WakeWord`, `MicroModel`, `WakeWordCatalog`).
- **`VoiceInput.readiness`.** Whether the wake word can listen, and if not why (`VoiceReadiness`: the
  model's download failed and why (`ModelFailure`), the engine didn't start, the microphone isn't allowed or
  doesn't work), with `onReadiness` for changes and `retryNow()`. `VoiceEngine` retries a failed load after
  30 s, then 1, 2, 5 and every 10 minutes (#458).
