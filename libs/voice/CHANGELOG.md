# Changelog: voice

What changed in each release of `dev.glassworks:voice` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/voice/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **Two wake words at once, each with its own assistant.** Set `VoiceConfig.maxActiveWords` to 2 and give `VoiceEngine` a list
  of words: Home Assistant's second wake word and assistant selects then work. The second model is loaded only while a
  word is picked there and uses its own threshold (`WakeWord.defaultThreshold`). Two microWakeWord models share one feature
  front end. A follow-up question goes to the assistant that asked. `WakeWordCatalog.maxActive` tells Home Assistant how many a
  catalog of your own takes. Store both places as the callback gives them, also when they are the same word, and pass a pick
  made in your app to `VoiceInput.setWords`. The default is one word. An app with one works as before, but
  for one case under Changed.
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
- **An app can play the assistant's replies somewhere else,** such as on a speaker in the room. `UrlPlayer.playReply` gets them
  apart from announcements and says how each ended: `ReplyEnd.UNSURE` when the sound may still go on. The microphone then
  stays closed, and after a question the new `VoiceEvent.Question` comes in place of `Idle`:
  `VoiceAssistantController.answerQuestion` listens for the answer, for 30 seconds. `UrlPlayer.streamsReplies` set to false
  waits for the whole reply. Without them everything works as before.
- **An app can listen for the answer without a tap.** `VoiceAssistantController.answerByItself` does so while a `Question` waits,
  for an app that knows some other way that the speaker is quiet. Mute wins over it, and so does a wake word, also one that Home
  Assistant turns down. If the microphone hears the end of the reply itself after all, the app can say so and the question waits
  again. `listensByItself` tells such a run from one that a person began.
- **An app can end the conversation.** `VoiceAssistantController.newConversation` is for when somebody else has the device: the
  next run sends no conversation id, and a question that waits for its answer is over.

### Changed
- **`VoiceEvent` has one more kind, `Question`.** A `when` over all of them needs a branch for it, also in an app that never gets
  one.
- **`VoiceConfig` has one more constructor parameter, `maxActiveWords`, at the end.** Kotlin code compiles as before, and has
  to be compiled again. Java code, and code that names every parameter, passes 1 for one word.
- **`WakeWordCatalog.setActive` can get two ids on a device that takes one.** Home Assistant has two selects on every device.
  A catalog of your own keeps the one it wants. They used to be cut to the first.
- **With one word, a pick in Home Assistant's second select stays there if the first is empty,** and the second assistant
  answers. It used to move to the first. After such a pick, pass a word picked in your app to `VoiceInput.setWords`, not
  `setActive`, or Home Assistant's selects show no wake word until somebody picks one there.
- **A detection of an openWakeWord word is sent under the name in Home Assistant's select,** for example `Hey Mycroft
  (openWakeWord)`, so the assistant picked for it answers.
- **`onTimerFinished` gives you the whole timer.** `VoiceAssistantController` calls it with a `Timer` instead of only the
  name, so an app can tell two timers with the same name apart. Use `it.name` where you used the name.
- **Another client that takes over the voice subscription ends the run of the one before it.** The run used to go on, with
  its audio going to the new client. A client that unsubscribes and subscribes again on the same connection within a second,
  as Home Assistant does to change its flags, keeps its run.
- **`setMuted(true)` throws away the sound that wasn't sent yet.** A run that sent none ends with `Idle`, also one Home
  Assistant hasn't answered yet. One that did goes on with what Home Assistant has. While muted, a reply or an
  announcement that asks for a follow-up ends with `Idle` too.

### Fixed
- **A download stopped before it has a connection ends once it has one.** `AddressDownload.stop()`, and an `add` or `remove`
  while `CustomWords` was downloading, did nothing in that moment. The download then went on in the background until it was done or
  timed out after 30 s, though its result was thrown away.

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
