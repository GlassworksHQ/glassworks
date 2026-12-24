---
name: glassworks-shard
description: Build, preview, test, check and publish a Glassworks shard, the add-ons that run on Home Assistant wall panels. Use when creating or changing a shard, a .gwp package, or code that uses dev.glassworks.shard (ShardContext, overlays, screensavers, ESPHome entities on a panel).
---

# Glassworks shards

A shard is Kotlin that runs inside Glassworks, on a wall panel that shows a Home Assistant dashboard. Home Assistant sees it as entities, events and actions on the panel's ESPHome device. Nothing gets installed in Home Assistant.

The whole API is in [references/sdk.md](references/sdk.md). Read the types you use there before you write code. Don't guess a signature.

## First, does it belong in a shard?

- **Home Assistant is the brain.** A shard shows things, hears things and reports things. It has no schedules, rules or conditions of its own: fire an event, and let an automation decide.
- **It can't read Home Assistant's states.** There's no token and no state API. What the panel should show comes in as an action's arguments or an entity Home Assistant sets.
- **Notifications, timers, voice, video, music and cameras are built in.** Don't make another one.
- **Local first.** If it needs the internet, declare `network` and say why in the README.

## Start

```sh
npx @glassworks/shard new doorbell --name "Doorbell" --id doorbell --publisher "Ada" --package com.ada.doorbell --template action
```

Templates: `card` (a button that shows a card), `action` (Home Assistant asks, the panel answers), `screensaver`. The `id` can never change.

## See what you made

Run Shard Studio in the background. It's a simulated panel, with no Android device:

```sh
./gradlew shardStudio        # prints its address, http://127.0.0.1:4747 unless that's taken
```

It recompiles and reloads when a file is saved. Drive it over HTTP. Every POST needs the header, and answers with the new state:

```sh
curl -s http://127.0.0.1:4747/state                          # entities, settings, claims, "trouble" when it doesn't compile or start
curl -s http://127.0.0.1:4747/screen.png -o screen.png       # the panel's screen: look at it
curl -s http://127.0.0.1:4747/log
P() { curl -s -H 'X-Shard-Studio: 1' -d "$2" "http://127.0.0.1:4747/$1"; }
P entity '{"id":"shard_doorbell_show"}'                      # press a button; "value" sets a switch, number, select or text
P entity '{"id":"shard_doorbell_ask","args":{"question":"Let them in?"}}'
P setting '{"key":"message","value":"Hi"}'
P tap '{"x":720,"y":400}'                                    # in the screen's pixels
P shape '{"id":"sonoff-nspanel-pro-gen2"}'                   # aqara-s1-plus, sonoff-nspanel-pro-gen2, lululemon-mirror, wide, upright
P screensaver '{"on":true}'
P skip '{"ms":60000}'                                        # move the panel's clock on, for timeouts
P language '{"value":"de"}'
```

After an edit, wait until `/state` has `"building": false` and check `trouble`. Look at the picture on `aqara-s1-plus`, `sonoff-nspanel-pro-gen2` (small and square) and `lululemon-mirror` (tall) before you call a screen done. Studio has no sound and doesn't run native libraries.

## Rules a panel enforces

- **`start` and `stop` run on the main thread.** Return quickly, and do network and disk work on your own thread. `onEvent`, entity getters and setters, and actions come on any thread: make what they share `@Volatile` or lock it.
- **Overlays are shown from the main thread.** Post to `Handler(Looper.getMainLooper())`. Each needs a timeout unless it's `urgent`, and a shard gets six a minute.
- **`stop` undoes everything:** `removeCallbacksAndMessages(null)`, dismiss the overlay, end threads, release every claim.
- **Object ids come from `context.objectId("name")`.** At most five entities without a category. Settings go under `CONFIG`, status under `DIAGNOSTIC`.
- **Call `context.publishStates()`** when a state changes. An entity's getter returns the state. It isn't pushed by itself.
- **Take a claim before you use shared hardware,** check that `take()` returned true, and release it: `speaker`, `microphone`, `camera`. Never open the camera yourself. For the speaker `take()` always says true on a panel, even while a call uses it: remember `ShardEvent.ClaimHeld(SPEAKER, held)`, and don't start a sound while something else holds it.
- **Declare `uses`** in `shard { }`: `network`, `microphone`, `speaker`, `camera`. `checkShard` fails when the code uses one that isn't there.
- **No Android resources.** Build views in code, from `context.theme` (`title`, `body`, `button`). Files go in `src/main/shard/assets`, read with `context.assets`.
- **Every visible word is in `src/main/shard/words/en.json`,** read with `context.words("key", "name" to value)`. Plurals: `{count, plural, one {# photo} other {# photos}}`. Draw the settings again on `ShardEvent.LanguageChanged`.
- **Secrets go in `context.secrets`,** asked for with `Setting.Password` or `Setting.SignIn`. Never in `prefs`, a log or an entity.
- **Keep an `else`** in every `when` over `ShardEvent` and `Setting`.
- **Only `compileOnly("dev.glassworks:shard-sdk")` for the SDK.** Other libraries go in with `implementation` and are packed. Panels start at Android 8 (API 26) and can be slow 32-bit devices: prefer no library to a big one, and draw only when something changed.

## Test and check

```sh
./gradlew testDebugUnitTest checkShard
```

Test with `FakeShardContext` and `runShard` from `shard-sdk-testing`, never a `ShardContext` of your own. `runShard` fails when `stop` leaves something held. Useful: `press(button)`, `settingChanged`, `claimHeld`, `cameraFrame`, `languageChanged`, and `shadowOf(Looper.getMainLooper()).idle()` to run what was posted.

`checkShard` prints what the package uses, what it forgot to declare and which panels it runs on. Fix every `error`. When one is about a library's part this shard never uses, and only then, `shard { accept = listOf("rule") }` with the reason beside it. A `review` line is a fact owners should know: explain it in the README.

## Publish

Raise `version`, tag `v<version>`, and let `.github/workflows/shard.yml` build, sign and release it. Fill in `src/main/shard/listing.json`, then run `npx @glassworks/shard submit`. Creating a release and opening a pull request are public: ask first.

Never print, move or commit the signing key (`~/.gradle/glassworks/shard-signing.key`). Never put a token, a serial number or an address from someone's home in code, words, tests or pictures.
