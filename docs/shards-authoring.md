# Writing a shard

> **Beta.** Shards arrived in Glassworks 1.2 ([#940](https://github.com/GlassworksHQ/glassworks/issues/940)),
> and panels install yours from the Manage page. The SDK, plugin, and package format are live on Maven Central (`0.1.0`)
> and still in beta.

**Where shards run.** Use a GitHub or Kiln build with shard support to test or install your own shard.
The Google Play version includes Photos, Intercom, Gestures, Now Playing and MCP Server. Turn them on or off
under **Shards**. That version can’t install community packages.

A **shard** is an add-on a panel owner installs: your code, running inside Glassworks, adding something Glassworks
doesn't have. Think of a SIP intercom, a photo screensaver or a doorbell overlay. The [design](design/shards/README.md)
covers why shards exist and how panels run them. This page is about making one.

**A shard runs with the same access as Glassworks itself.** It isn't sandboxed: it can run native code, use the
network, and claim the microphone and the speaker. Owners install shards from publishers they trust, the way they'd
install an app, so be a publisher worth trusting. Say what your shard uses, and keep your signing key safe.

## Quick start

```sh
npx @glassworks/shard new doorbell   # a new project, from a template
cd doorbell
npx @glassworks/shard dev            # a panel in your browser, which reloads when you save
npx @glassworks/shard check          # what a panel and the marketplace check
```

You need **JDK 17** or later and the Android SDK (Android Studio brings it). You don't need an Android device until you
want to try your shard on a real panel. `npx @glassworks/shard doctor` says what's missing.

> **Testing against an unreleased Glassworks checkout:** run `./gradlew publishToMavenLocal` in the Glassworks checkout
> and pass `--local` to `@glassworks/shard` (or `-Pglassworks.mavenLocal` to Gradle).

There are three templates: `card` (a button in Home Assistant shows a card on the panel), `action` (Home Assistant asks a
question and gets the answer back) and `screensaver`. A new project has tests, a workflow that builds and releases it, and
an [agent skill](../skills/glassworks-shard/SKILL.md) that teaches a coding agent the SDK.

More on each step:

| | |
|---|---|
| [Shard Studio](shards/studio.md) | The panel in your browser |
| [SDK reference](../skills/glassworks-shard/references/sdk.md) | Everything a shard can call |
| [Shard checks](shards/checks.md) | Every rule, and how to fix it |
| [Publishing a shard](shards/marketplace.md) | The marketplace |

### Shards to learn from

| | Shows how to |
|---|---|
| [`hello`](../shards/hello) | Add an entity, a setting, an overlay, an asset and words in two languages |
| [`guestwifi`](../shards/guestwifi) | Keep a secret, and lay out a card for wide and narrow panels |
| [`scanner`](../shards/scanner) | Use the camera, and send an event with what it saw |
| [`sleepsounds`](../shards/sleepsounds) | Play sound, and give way to voice and calls |
| [`gestures`](../shards/gestures) | Hear touch gestures, tell Home Assistant and flip through views |
| [`photos`](../shards/photos) | Be the screensaver, show Home Assistant's pictures and talk to a server |
| [`intercom`](../shards/intercom) | Ship native code, and use the microphone |

## Build

A shard is an **Android library module** with the `dev.glassworks.shard` plugin applied. The plugin
([its README](../libs/shard-gradle-plugin/README.md)) builds the release variant into one signed file,
`build/outputs/shard/<id>-<version>.gwp`.

```kotlin
plugins {
    id("com.android.library") version "9.3.3"
    id("dev.glassworks.shard") version "0.1.0"
}

android {
    namespace = "com.example.hello"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig.minSdk = 26
}

shard {
    id = "hello"                           // 2-32 lowercase letters and digits; never change it
    name = "Hello"                         // the name on the Shards list
    version = "1.0.0"                      // MAJOR.MINOR.PATCH; each update must be higher
    publisher = "Example"                  // shown beside your key on the install screen
    main = "com.example.hello.HelloShard"  // your Shard class
    uses = listOf("speaker")               // any of network, microphone, speaker, camera
}

dependencies {
    compileOnly("dev.glassworks:shard-sdk:0.1.0")
}
```

The plugin, the SDK and D8 come from Maven Central and Google's repository, so `settings.gradle.kts` lists them for
plugins and for dependencies alike, as the template's does:

```kotlin
pluginManagement {
    repositories {
        if (providers.gradleProperty("glassworks.mavenLocal").isPresent) {
            mavenLocal { content { includeGroupByRegex("dev\\.glassworks(\\..*)?") } }
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        if (providers.gradleProperty("glassworks.mavenLocal").isPresent) {
            mavenLocal { content { includeGroupByRegex("dev\\.glassworks(\\..*)?") } }
        }
        google()   // D8, which the shard plugin runs
        mavenCentral()
    }
}
```

Then:

```sh
./gradlew assemble
```

To build against an unreleased local Glassworks checkout instead of Maven Central (as CI does), publish to Maven local
and pass `-Pglassworks.mavenLocal`:

```sh
# In the Glassworks checkout:
./gradlew publishToMavenLocal
# Build the hello template from the Glassworks checkout root:
./gradlew -p shards/hello -Pglassworks.mavenLocal assemble
# Or inside your own shard folder:
./gradlew -Pglassworks.mavenLocal assemble
```

The `shards/hello` template has no Gradle wrapper of its own; projects created with `npx @glassworks/shard new` include
one. In a copied template, run `gradle wrapper --gradle-version 9.8.1` once.

What goes in the package:

| From | Into the `.gwp` |
|---|---|
| Your classes and your runtime dependencies, through D8 | `classes.dex` |
| Native libraries (`src/main/jniLibs/<abi>/lib*.so`, an NDK build, or a dependency's) | `lib/<abi>/` |
| `src/main/shard/words/<lang>.json` | `words/<lang>.json` |
| `src/main/shard/icon.svg` | `icon.svg` |
| `src/main/shard/assets/` (optional) | `assets/` |
| `shard { }`, `minSdk`, and the ABIs found | `manifest.json` |
| Your key | `SIGNATURE` |

Some rules the plugin enforces:

- **Android 8 and later.** `minSdk` must be 26 or more. The legacy Android 6–7 build of Glassworks doesn't load
  shards.
- **No Android resources or assets.** A panel can't load another APK's resources, so build your views in code, put
  your text in words, and put files you read at run time in `src/main/shard/assets`. A module with anything in `res/`
  or `src/main/assets/` is refused.
- **Assets: 16 MB, plain names.** Each path's folders and name are letters, digits, `.`, `_` and `-`, none starting
  with `.` or `-` (so no `.DS_Store`), at most 8 deep and 200 characters, and no two may differ only in case. Links
  are refused. A panel refuses a package that breaks these too.
- **The panel provides three things, and only three:** the SDK, `esphome-api` and Kotlin's standard library. Your
  shard shares them with the panel, so the plugin leaves them out of your dex, along with anything that reaches you
  only through them. Depend on the SDK with `compileOnly`. Everything else the panel uses is private to it and can
  change in any release. Bouncy Castle is one: if you need it, declare it and it goes in your dex.
- **Kotlin up to the panel's standard library.** The plugin compiles your Kotlin with `apiVersion` 2.1, the standard
  library this SDK is built against, so you can't call a stdlib function a panel might not have.
- **Native code is welcome.** A shard with no native libraries installs on any panel. One with native libraries must
  include the panel's ABI: `armeabi-v7a` for the Aqara S1 Plus, `arm64-v8a` for most others. A panel without a match
  refuses it and says why.

Before the plugin writes the file, it opens the package exactly as a panel will, so a build that passes is a package
panels read. Keep a test like [`HelloPackageTest`](../shards/hello/src/test/kotlin/dev/glassworks/shard/hello/HelloPackageTest.kt)
in your shard to check it in your own CI.

## Code

Implement `Shard`. The panel calls `start` with a `ShardContext` when the owner turns your shard on, reads
`entities()`, and calls `stop` when it's turned off. The smallest useful shard, from the template:

```kotlin
class HelloShard : Shard {
    private lateinit var shard: ShardContext
    private lateinit var wave: ButtonEntity

    override fun start(context: ShardContext) {
        shard = context
        // A button on the panel's ESPHome device: shard_hello_wave in Home Assistant.
        wave = ButtonEntity(context.objectId("wave"), context.words("hello.wave"), icon = "mdi:hand-wave") {
            Handler(Looper.getMainLooper()).post {
                context.overlays.showText(context.words("hello.greeting.title"), "Hi!", OverlayOptions(timeoutMs = 5_000))
            }
        }
    }

    override fun stop() {} // cancel your work and release what you hold

    override fun entities(): List<ApiEntity> = listOf(wave)
}
```

`start` and `stop` run on the panel's main thread, so return quickly and do network and disk work on a thread of your
own. `onEvent`, `entities()` and your entities' commands can come on any thread, and overlays are shown from the main
thread, as above. Turning a shard on or off restarts the app, so `start` runs once per app start, and `stop` when the
app stops.

- **Entities** are esphome-api's (`ButtonEntity`, `SwitchEntity`, `EventEntity` and the rest) on the panel's ESPHome
  device. Their object ids start with `shard_<id>_`: make them with `context.objectId("wave")`. Home Assistant reaches
  your shard only through these. Nothing gets installed in Home Assistant.
- **Settings** are data, so the Manage page can show them too: `context.settings.show(listOf(Setting.Text(…)))`. The
  panel saves each value in `context.prefs` under its key. A setting can also be a `CONFIG` entity in Home Assistant;
  follow the panes' rule and leave it disabled by default unless people will want to automate it.
  Draw the section again on `ShardEvent.LanguageChanged` with labels from `context.words`. Keep keys and
  option values stable. Home Assistant gets the option values, and both settings pages show the labels.
- **Assets** are the files you ship to read at run time: images, sounds, data. `context.assets.open("images/wave.png")`
  opens one (close it when you're done) and `context.assets.list("images")` lists a folder. They're read-only and the
  same on every panel; keep what changes in `context.files`.
- **Richer settings.** Beyond switches, text, choices and numbers:
  - `Setting.EntityPicker` picks one of Home Assistant's entities (a String, its id) or, with `multiple`, several.
  - `Setting.TextList` is a list of short texts the owner adds to and removes from.
  - `Setting.Color` saves `0xRRGGBB` as an Int, and `Setting.TimeOfDay` saves minutes after midnight as an Int,
    picked in 15-minute steps.
  - Read a list with `Setting.list(context.prefs, key)`. It's empty for a missing or malformed value and never
    throws. The panel saves a list only once the owner changes it, so until then a `TextList` has its default:
    `if (prefs.contains("greetings")) Setting.list(prefs, "greetings") else defaultGreetings`.
  - `Setting.ShownWhen(key, values, settings)` shows `settings` only while an earlier setting has one of `values`, a
    switch's `"true"` or `"false"` or a choice's value.
  - A `Setting.Button` that starts slow work can say how it's going on its row: `context.settings.progress(key, 0.4f)`,
    then `finished(key, "Both lights answered", ok = true)`.
  - These kinds are never entities.
- **Secrets** (passwords, tokens, keys) go in `context.secrets`, never in `context.prefs`: the panel seals each one
  with its Keystore key and removes them with the shard. For a key or a token on its own, use
  `Setting.Password("api_key", "API key")`: the panel and Manage ask only for the secret and keep it in `secrets` under
  the key. For an account, use `Setting.SignIn("account", "Account")`: the user name lands in `prefs` under the key and the password in `secrets` under the same key. The panel and Manage
  only say whether a password is set and take a new one; nobody sees it again, Manage's API can't change it, and it's
  never an entity. Don't log a secret or put one in an entity's state.
- **Actions** (esphome-api's `ApiAction`) let Home Assistant ask your shard to do something. Like entities, their
  names start with `shard_<id>_`. They don't count toward the five uncategorised entities, and the panel makes every
  one answer only the Home Assistant that holds its API key.
- **Overlays** sit above the dashboard, below voice, timers and setup. The shard draws its own content. Core
  owns placement, the shard name, dismissal and timing.
- **The whole screen** (`context.fullScreen`, from `apiVersion` 2) is for something worth the whole panel for a while, such
  as what's playing. `show(screen)` takes a `FullScreen`: `create(context)` makes the view, and `onHidden()` cleans up. It
  covers the dashboard and the screensaver and takes touches, while voice, timers, notifications, shards' overlays and the
  settings stay above it. One shard's shows at a time, and each shard may show six a minute. Put a close button in your
  view that calls `close()`. Back closes it too, and then calls `onDismissed()`: don't bring it straight back. It doesn't
  keep the screen awake. When it goes, the panel is on the dashboard, or back in the screensaver if that's due. If a shard
  opens its own Android `Dialog` or `PopupWindow` with text fields, exclude its decor or content view from autofill on
  Android 11 builds where `AutofillManager.isAutofillSupported()` is false (`IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`),
  because separate windows do not inherit the panel activity's guard.
- **Home Assistant's media players** (`context.mediaPlayers`, from `apiVersion` 2). `follow(entityId) { state -> … }`
  tells you what a player plays: its title, artist, album, length and position, and what it can do. Let the owner choose it
  with a `Setting.EntityPicker` for `media_player`. `state.positionMs()` moves on by itself, so draw from it instead of
  waiting for news. `send(MediaCommand.PAUSE) { result -> … }` and `seek(positionMs)` control it, and only when a person
  touches something. `NO_ANSWER` usually means that the owner hasn't allowed the panel to perform Home Assistant actions
  yet, so say how. `copyArtwork(state.artwork, output)` fetches the picture on a worker thread, up to 20 a minute.
  Call `follow` and `close` on the main thread. All of it goes over the panel's ESPHome connection.
- **Screensavers** are optional. During `start`, call `context.screensaver.register(screensaver)` once, with a
  `Screensaver`: its `create(context, media)` makes the view, and its `onHidden()` (empty unless you override it)
  cleans up. The owner picks one under Screen on the panel or Manage. None is the default. Core calls `create` on the
  main thread with an activity context and a read-only `HomeAssistantMedia` reader. Return a new full-screen view.
  Running timers and live activities stay on top of it and keep their own touches. Core takes the first touch
  anywhere else, and presence, voice, a timer that finishes, a notification or a shard overlay ends the idle view.
  Cancel work and release the view in `onHidden`. A screensaver never extends the screen’s power deadline.
  Always on still allows the screensaver. The delay appears only when a provider is selected and defaults
  to two minutes. If the panel sleeps sooner or at the same time, sleep wins. The first touch only dismisses
  the screensaver. The next one reaches the dashboard. The owner can have Core draw a
  [dashboard view](vitro.md#show-a-dashboard-view-over-the-screensaver) over any screensaver. Your shard isn't told.
- **Read-only media for screensavers.** Declare `network`. On a worker thread while visible,
  call `media.list(folderId)` with a media-source folder from your settings, for example
  `media-source://media_source/local/Trips` (blank for My media). It returns only opaque IDs and titles.
  Use `media.copy(image.id, output)` to fetch one listed `HomeAssistantImage` before refreshing the list. Close your
  output and discard it on false. Core keeps credentials and signed URLs private, follows no redirects,
  and accepts only downloads from the panel’s own Home Assistant. The limits are 20 MiB per image and
  12 list or fetch calls per minute per shard. The resolver supplies originals, so downsample on decode.
- **The speaker and microphone** are shared. Take the claim before you play or record, and release it when you're done.
  Declare `microphone` in `uses` and call `context.microphone.take()` off the UI thread. A conversation refuses
  the claim immediately. Otherwise Core waits up to two seconds for voice to release its recorder. Open yours
  only on `true`. A busy or unavailable microphone or a timeout returns `false`. Nothing is queued.
  For an intercom, take the claim at ring or dial, before opening AAudio with `VOICE_COMMUNICATION`.
  At hang-up or on a failed call, close your recorder before calling `release()` so wake word detection can resume.
  Close it in `stop()` too. Core stops a shard that throws during a callback while holding the microphone.
  `ShardEvent.ClaimHeld` says when something else holds the speaker or the microphone, or lets it go: go quiet while
  another holds the speaker, and don't try for the microphone while another shard holds it.
- **The camera** is a claim too (`context.camera`), on a panel that has one. Declare `camera` in `uses`. Take it off
  the UI thread: `take()` opens the camera and waits for its first frame, up to ten seconds on a camera slow to start. Then
  `camera.analyze(maxFps) { frame -> … }` gets YUV_420_888 frames at a size the panel chooses, with the turn that shows
  them upright, on a thread of the panel's own. A frame is valid only during the call, so copy what you keep. A slow
  analyzer gets the newest frame, never a queue.
  The camera pane's own uses (presence, Home Assistant's stills and stream) share the same frames and never lose the
  camera to you, so your rate may drop while the panel streams. One shard holds it at a time. `ClaimHeld(CAMERA, …)`
  says when another shard does; while you hold it, it says when its frames stop and come back, which includes the
  privacy switch going on (the indicator goes off; you keep the claim, and frames come back when it's off again). `isAvailable` is false without a camera, without Android's permission (the panel asks for it while a shard that
  declares the camera is on), or while the camera pane's privacy switch is on. While you analyze, the panel's privacy
  indicator shows, as for a stream. The panel records nothing; `release()` when you're done, and in `stop()`. Once
  `release()` returns, your analyzer isn't running (it waits up to a second for a frame under way).
- **Volume.** `ShardEvent.VolumeGain` comes after `start` and on every change of the panel's volume. Scale audio you
  play on Android's media stream by `gain` (1 unless the device's volume is fixed). Audio on another stream, such as a
  call's `VOICE_COMMUNICATION`, doesn't follow the panel's volume: scale it by `level` yourself, 0 is silence.
  `context.volume` reads and sets the panel's master volume, and `stepUp()` and `stepDown()` move it a step, for
  buttons a person presses. A shard that changes
  the volume changes the panel's volume, for everyone.
- **Status line.** `context.status.show(text, state)` puts one line under your shard's name on the Shards page, on the
  panel and on Manage: `OK` when it works ("Connected to 2 panels"), `WORKING` while it connects or loads, `PROBLEM`
  when the owner may need to fix something ("Couldn't reach Immich"). Use your own words (`context.words`). One line,
  at most 80 characters; the panel shows at most one change a second, and clears the line when your shard stops.
  `clear()` takes it away.
- **Room light** (`apiVersion` 2, in this checkout). Read `val light = context.panel.roomLight` for a snapshot without starting
  a listener. A panel without a sensor returns `null`. Until the sensor reports, both `light.lux` and `light.ageMillis`
  are null. Zero lux means the room is dark. The age counts milliseconds since the panel received the reading,
  including sleep. A sensor that reports only changes can stay quiet for hours in steady light.
  A direct call needs `apiVersion = 2` and an SDK that includes the getter. For an optional reading on older panels, see how
  [Photos](../shards/photos/src/main/kotlin/dev/glassworks/shard/photos/RoomLight.kt) checks `context.apiVersion`,
  looks up the public getters at run time and falls back to Android's light sensor. A version check alone still
  leaves a direct reference in the package that `checkShard` will flag.
- **The panel's own UI.** `context.panel.listen(setOf(PanelEventKind.VIEW))` asks for the panel's own events of those
  kinds: `SCREEN` (`ScreenChanged`), `PRESENCE` (`PresenceChanged`, on a panel with a presence sensor), `VOICE`
  (`VoiceChanged`: idle, listening, thinking, speaking), `KEYS` (`KeyPressed`, on a panel with keys; the panel still
  does what the key does), `VIEW` (`ViewChanged`, the dashboard's path, such as `/lovelace/kitchen`) and `NOW_PLAYING`
  (`NowPlaying`, the panel's own player). `GESTURES` (`GestureMade`, from `apiVersion` 2) is below. Each kind you ask for
  comes with its current value right away, where it has one. The panel does
  no work for a kind no shard listens to, so ask only for what you use.
  The controls move only the panel's own screen, never Home Assistant's state. `wakeScreen()` wakes it as a touch would,
  and keeps it on until `letScreenSleep()`, your stop, or ten minutes; it's refused while Home Assistant keeps the
  screen off. `showView(path)` shows one of the dashboards' views, in place: only dashboard paths, never Home
  Assistant's own pages, a query or a fragment. `startVoiceTurn()` is a tap on the microphone, on a screen that's on.
  Each returns `false` when the panel says no: setup, the settings menu, a pane's card or another shard's urgent overlay
  is in front, or you asked too often (six wakes, six views and two voice turns a minute). The panel's log names your
  shard for each.
- **Touch gestures** (`apiVersion` 2). Listen for `PanelEventKind.GESTURES` and `GestureMade` says which deliberate
  gesture someone made, never where else they touch:
  - `CornerTaps(corner, count)`: two or more quick taps in a corner, sent once the run is over (0.4 seconds after the
    last tap), so you never hear two taps before three. Never the top-left corner, where five taps open the settings.
  - `CornerHold(corner)`: a corner held for a second.
  - `CornerSequence(corners)`: different corners tapped one after another. It comes at each tap with the corners so far,
    so compare the last ones with yours: `corners.takeLast(mine.size) == mine`.
  - `FingerHold(fingers)`: two or three fingers held still for a second, anywhere.
  - `TwoFingerSwipe(direction)`: two fingers swiped quickly side by side. A pinch, a turn or a slow drag isn't one.

  The panel only watches. The dashboard gets every touch too, so a card under the fingers still reacts, and a two-finger
  swipe may scroll the page or move a map. You hear nothing about the touch that wakes the screen or ends the
  screensaver, or one on a shard's card, nor while setup, the settings menu, a pane's card, an urgent shard overlay or a
  shard's full screen is in front. The first control you use within two seconds of a gesture doesn't count toward its limit a minute, so people can flip through views as
  fast as they like. Not every touchscreen follows two or three fingers: Android's
  `PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT` and `…_JAZZHAND` say so.
- **Events** (`ShardEvent`) tell you when the language changes, a setting changes, something else holds the speaker,
  the microphone or the camera (`ClaimHeld`), and what you `listen` for. Ignore the ones you don't know. `ShardEvent`
  and `Setting` are open, and `Claim.Kind` may gain kinds: later SDKs add them, so keep an `else` branch in every
  `when` over them. From the template:

  ```kotlin
  override fun onEvent(event: ShardEvent) {
      when (event) {
          // The settings page speaks the panel's language: draw it again in the new one.
          is ShardEvent.LanguageChanged -> showSettings()
          // The dashboard shows another view: the settings page says which.
          is ShardEvent.ViewChanged -> {
              view = event.path
              showSettings()
          }
          // Later SDKs add events: ignore the ones you don't know.
          else -> {}
      }
  }
  ```

### Show an overlay

On the main thread, use `context.overlays.showText(title, message, OverlayOptions(timeoutMs = 5_000))` for a
short message. For a custom view, such as live video with Answer and Hang up buttons, use the same host.

Ordinary views and every `showText` message appear at the top right, 16 dp from the edges. The card is
360 dp wide with 324 dp for your view, or narrower if the screen needs it. On panels up to 520 dp in
both directions, it leaves 12 dp on each side and 14 dp of padding inside (428 dp for your view on a
480 dp square). Use `MATCH_PARENT` width and let text wrap. Core sizes default theme titles and body
text to 18 and 14 sp on cards and keeps your custom sizes. Tall content scrolls. A wider fixed-width
Android view, even inside a wrapper, makes the card scroll sideways. Handle overflow inside Compose
yourself because Core sees only the Compose root. Updating with a new view starts at the top left.
Updating the same view keeps its scroll position.

The card makes room for timers and live activities. It sits below a notification, to its left if
there’s more room there, or waits behind it until it leaves. A tap beside the card reaches the
dashboard. Swipe right, use the × or choose Dismiss with a screen reader to close it.

With `urgent = true`, `show(view, options)` fills the screen and takes all touches. Core keeps the shard name
and gives your view a centered column up to 520 dp wide. Set the view’s layout height to `MATCH_PARENT` to
use all the available space, for example to put video beside the controls. Allow for the header and margins.
Older panels still show a card, so check that the controls fit at card width too.

The light at the bottom can show a level, such as call volume. Give a determinate Android `ProgressBar`
the ID `android.R.id.progress` and a positive maximum. Core reads `progress / max` when the view lays out,
so call `requestLayout()` after changing the level. Use another ID to leave the light at full strength.

Use `context.theme` on the main thread to match the panel. Its `title`, `body` and `button` helpers return
ordinary Android text views. Choose `PRIMARY` for the main action, `QUIET` for a secondary one, or
`POSITIVE` and `NEGATIVE` for a choice like Answer and Decline. For custom views the theme also supplies
regular, medium and bold typefaces, ARGB colors, the card radius and the single-line button height in pixels.
Test hosts can inherit a neutral dark theme with system fonts. The panel always supplies the real theme.

```kotlin
val theme = context.theme
val app = context.appContext
val decline = theme.button(app, context.words("call.decline"), ButtonKind.NEGATIVE)
incomingView.addView(decline)
val options = OverlayOptions(urgent = true, wakeScreen = true, ownDismiss = true) { endCall() }
val call = context.overlays.show(incomingView, options)
decline.setOnClickListener { call.dismiss() }
```

Set `ownDismiss = true` only when the view has a visible action that calls `dismiss()`. Core then hides
its close control. Back still dismisses the top overlay. The timeout still applies. When you call
`call.update(connectedView, options)`, give that view its own Hang up button too, or pass fresh options
with `ownDismiss = false` to bring it back. On touch panels, `showText` always includes the ×.
See [Hello’s greeting](../shards/hello/src/main/kotlin/dev/glassworks/shard/hello/GreetingCard.kt) for a timed example.

Core accepts six overlays per shard in any minute, including urgent ones. A new one replaces the previous one.
The latest `onDismissed` runs once on the main thread, even on refusal, replacement or shard shutdown. Treat
Close on an incoming call as a decline. Release any resources even if the overlay never became visible.

Non-urgent shard overlays wait while Do not disturb is on (Android's, or the panel's own switch, which Home
Assistant can schedule). Supply a positive timeout in milliseconds. Waiting counts toward that time. Core caps
timeouts at five minutes, and updates can shorten the deadline. Only urgent overlays can omit the timeout or
interrupt Do not disturb. Use `wakeScreen` to wake the screen when the overlay appears.

The [SDK's README](../libs/shard-sdk/README.md) has the whole surface.

## Testing your shard

Test your shard's code on your computer with [`shard-sdk-testing`](../libs/shard-sdk-testing/README.md), released with
the SDK at the same version. Its `FakeShardContext` is a whole panel in memory: preferences, secrets, words, assets (read from your
`src/main/shard/assets`), the speaker and microphone claims, volume, overlays, the full screen, the screensaver, Home Assistant media and media players, settings, peers and the theme. Each fake
records what your shard did, so a test can check it. Don't write your own `ShardContext`: the panel's side of the SDK
gains members with each release, which would break it, while this one is updated with the SDK.

```kotlin
dependencies {
    compileOnly("dev.glassworks:shard-sdk:0.1.0")
    testImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
    testImplementation("org.robolectric:robolectric:4.17")   // views and the main thread on your computer
}
```

`runShard` starts your shard, runs the test, stops it, and fails if the shard kept the speaker, the microphone, an
overlay, the full screen or a media player. Helpers act as the panel and Home Assistant do: `settingChanged`, `pressSettingsButton`, `languageChanged`,
`claimHeld`, `volumeChanged`, `homeAssistantConnected`, `press` (a button entity) and `cameraFrame` (a frame for the
analyzer your shard set on `camera`), and for the panel's own events
`screenChanged`, `presenceChanged`, `voiceChanged`, `keyPressed`, `viewChanged`, `nowPlaying` and `gestureMade`, which fail the test
unless your shard listens for their kind. `panel` records the controls your shard used. `peers.values` are what other
panels running your shard publish. From the template's
[`HelloShardTest`](../shards/hello/src/test/kotlin/dev/glassworks/shard/hello/HelloShardTest.kt):

```kotlin
context.runShard(HelloShard()) { shard ->
    val wave = shard.entities().single() as ButtonEntity
    context.settingChanged(shard, "greeting", "Hi from the hallway")
    context.press(wave)
    shadowOf(Looper.getMainLooper()).idle()
    val card = checkNotNull(context.overlays.current?.view)
}
```

Run `./gradlew checkShard` as well. It [checks the package](shards/checks.md) a panel will install: what it uses against
what it declares, and which panels it runs on. `./gradlew check` runs both.

## Sign

Every package is signed with **your key**: an Ed25519 key and an SLH-DSA-SHA2-128s key, the hybrid pair Glassworks
signs its own frame bundles with. `SIGNATURE` lists every file's SHA-256 and carries both signatures, and a panel checks
both.

- **The first build makes your key**, at `~/.gradle/glassworks/shard-signing.key`, and prints its fingerprint
  (`3f2a 91c0 …`). It's in your Gradle home, never in your project.
- **Back it up and keep it private.** A panel pins your shard to the key it was first installed with, and an update
  signed with any other key is refused. Lose the key and you can't update your shard; leak it and someone else can.
- **Use a key from elsewhere** (a CI secret, say) by setting the Gradle property `glassworks.shard.key` or the
  environment variable `GLASSWORKS_SHARD_KEY` to its path. The plugin won't make a key inside your project, and warns
  if it reads one from there.
- **Post your fingerprint** where your users will find it, so they can check it on the install screen.
- **"From Glassworks" means Glassworks' key, nothing else.** Shards Glassworks publishes are signed with its own key
  and marked so. Your `publisher` is shown as you wrote it, and if it names Glassworks without that key, the panel
  says the shard isn't signed by Glassworks. Use your own name.

## Install

Owners install a shard on the panel's **Manage page**, signed in with a Home Assistant administrator: they upload the
`.gwp` or paste an `https://` link to it. The panel re-checks their administrator status with Home Assistant, verifies
the package, and shows the install screen with what the shard uses, who published it, and their key's fingerprint.
Confirming **Install** on that screen installs the shard turned off; the Shards page, on Manage and in the panel's
settings, turns it on (the app restarts to load it).

**Updates come from your link.** A shard installed from a link checks it when Manage opens, at most once an hour, with
`If-None-Match` and `If-Modified-Since`, so serve your `.gwp` with an `ETag` or `Last-Modified` and keep the same URL
for new versions. An update must be a newer `version` signed with the same key, and the panel asks again when it uses
more than the version installed.

What owners see after that:

- **On and off restart the app.** A shard loads only when the app starts, so the Shards page restarts Glassworks
  after the switch, and says so first.
- **Remove** deletes the shard with its files, its `prefs`, its `secrets` and its entities. A shard that's running is
  turned off and removed when the app starts again, before it loads. A factory reset removes every shard.

### Try it on a panel

`npx @glassworks/shard install` puts your shard on a panel that runs a **debug build** of Glassworks, over adb: it builds
it, installs it, turns it on, restarts the app and waits until the shard says it started. Don't use a panel your household
relies on. A release build takes a shard only on its Manage page.

To install by hand, replace `<package>` in each command with the app’s ID (`dev.glassworks.generic_android` for the generic app):

```sh
adb push build/outputs/shard/hello-1.0.0.gwp /data/local/tmp/
adb shell "run-as <package> sh -c 'mkdir -p files/shard-drop && cp /data/local/tmp/hello-1.0.0.gwp files/shard-drop/'"
adb shell am broadcast -n <package>/dev.glassworks.shards.ShardDebugReceiver -a dev.glassworks.debug.SHARD \
    --es op install --es file hello-1.0.0.gwp
adb shell am broadcast -n <package>/dev.glassworks.shards.ShardDebugReceiver -a dev.glassworks.debug.SHARD \
    --es op enable --es id hello        # also: disable, remove, list
adb shell am force-stop <package>        # then open the app: the change takes effect at its next start
```

Each result is logged under `Glassworks.ShardDebug`. The panel's own lines about shards are under `Glassworks.ESPHome`,
and its crash guard's under `Glassworks.Shards` (`adb logcat -s Glassworks.ESPHome Glassworks.Shards Glassworks.ShardDebug`).

## When your shard crashes

Your shard runs in the panel's process, so a crash in it takes the app down. The panel's crash sentinel keeps one shard
from crashing every start:

- **A crash in your code** (a Java or Kotlin exception whose stack runs in your classes, or on Android 12 and later a
  native crash in your `.so`) turns only your shard off at the next start. Its row on the Shards page says it was
  turned off and why. The owner turns it back on when you've shipped a fix.
- **A crash no shard can be named for** counts against every shard that was on. Two such failed starts in a row turn
  them all off, and the Shards page says the shards were paused.
- **An exception thrown in a callback** (an entity's command, an event) is logged and skipped. It doesn't crash the
  panel, but don't rely on that: catch what you expect.

## Publish

The [marketplace](shards/marketplace.md) lists community shards on glassworks.dev and gives each a link that stays the same
from version to version, so panels find updates. `npx @glassworks/shard submit` adds yours. You don't have to use it: a
link to your own `.gwp` works too, as [Install](#install) says.

## API versions

The SDK's **`apiVersion`** started at 1 with Glassworks 1.2. Version 2 adds touch gestures, full screens, media
players, structured diagnostics and room light. In a running shard,
`context.apiVersion` is the panel's (and so is `ShardSdk.API_VERSION`, which isn't a constant). Your manifest names the
one your shard needs: `shard { apiVersion }`, by default the newest the plugin knows. A shard made with
`npx @glassworks/shard new` starts at 1, and `checkShard` tells you when it uses something newer.

- **A panel with an older SDK refuses your shard** with a clear message ("needs shard SDK apiVersion 3"), instead of
  loading it and crashing.
- **A panel with a newer SDK runs it.** The SDK only ever adds:
  - `Shard`, which you implement, only gains members with a body, compiled as JVM default methods, so your class never
    meets an `AbstractMethodError`. The SDK builds with Kotlin's `-jvm-default=no-compatibility`, which keeps Kotlin's
    compatibility bridges off the panel's start path, and the plugin compiles your shard the same way. Don't set
    `jvmDefault` yourself: a build that forces `disable` fails.
  - `ShardContext` and the hosts, which the panel implements, gain members freely. You only call them.
  - Classes keep every constructor they had.
- **Set `apiVersion` to the lowest your shard needs** if you want it on older panels. Use only what that version has.
- **`minSdk`** (from `android.defaultConfig.minSdk`) is the oldest Android your shard runs on, 26 (Android 8) or later. Compatibility with Glassworks is determined by `apiVersion` and the package format, not by a frame's app version. The current plugin writes package format 2 even when `apiVersion` is 1, so older preview panels that only read format 1 need an app update before they can install newly built packages.

The SDK's public API is pinned in [`libs/shard-sdk/api/shard-sdk.api`](../libs/shard-sdk/api/shard-sdk.api), and CI
keeps a hello shard built against each released SDK to check that new panels still read it.

## Translations

Your shard's words live in `src/main/shard/words/<lang>.json`, one file per language, in the same catalog format as
Glassworks' own ([docs/i18n.md](i18n.md#how-text-is-stored)):

```json
{
  "hello.wave": "Wave",
  "hello.waves": "{count, plural, =0 {No waves yet} one {Waved once} other {Waved # times}}"
}
```

- **English (`en.json`) is required.** It's the source, and other languages may only use its keys, with the same
  arguments.
- **Messages use Glassworks' ICU subset:** `{name}`, `{n, number}`, `plural` (`=N`, then the language's categories,
  then `other`) and `select`. Apostrophes need no escaping in normal text: "don't" just works.
- **In code**, ask for a key: `context.words("hello.waves", "count" to 3)`. A key a language lacks falls back to
  English, and the words follow the panel's language live (`ShardEvent.LanguageChanged`).
- **Name your language files by tag:** `de.json`, `pt-BR.json`, `zh-Hans.json`.

The plugin checks every file when it builds, so a typo in a plural fails your build, not a panel.
