<h1 align="center">shard-sdk</h1>

<p align="center">
  <b>The Glassworks shard SDK.</b><br>
  The interfaces a shard implements, and the ones a Glassworks panel gives it.
</p>

> **Beta.** Shards are in beta ([#940](https://github.com/GlassworksHQ/glassworks/issues/940)); panels on the 1.2 line
> install and run shards from the Manage page, and `dev.glassworks:shard-sdk:0.1.0` is live on Maven Central.

A [shard](../../docs/design/shards/README.md) is an add-on a panel owner installs: code from someone else that runs
inside Glassworks and adds a feature Glassworks doesn't have, such as an intercom or a photo screensaver. This is the
API a shard is written against. [Writing a shard](../../docs/shards-authoring.md) walks through building one, and
[`shards/hello`](../../shards/hello) is a template to copy.

**A shard runs with the same access as Glassworks itself**, native code included. The SDK hands it less than it could
reach (no Home Assistant token, no root, no other pane's settings) to keep shards simple and stable across releases.
That isn't a security boundary, and owners install a shard only when they trust its publisher.

## Use

Depend on it with `compileOnly`: the panel provides it at run time.

```kotlin
dependencies {
    compileOnly("dev.glassworks:shard-sdk:0.1.0")
}
```

Implement `Shard` in the class your manifest's `main` names:

```kotlin
class DoorbellShard : Shard {
    private lateinit var shard: ShardContext
    private lateinit var ring: EventEntity

    override fun start(context: ShardContext) {
        shard = context
        ring = EventEntity(context.objectId("ring"), context.words("doorbell.ring"), eventTypes = listOf("pressed"))
        context.settings.show(
            listOf(
                Setting.Switch(
                    key = "chime", title = context.words("doorbell.chime"), detail = "",
                    default = true, entity = SettingEntity.DISABLED_BY_DEFAULT,
                ),
            ),
        )
    }

    override fun stop() {
        shard.speaker.release()
    }

    override fun entities(): List<ApiEntity> = listOf(ring)

    fun pressed() {
        shard.sendEvent(ring, "pressed")
        if (shard.prefs.getBoolean("chime", true) && shard.speaker.take()) {
            // Play the chime, then let go of the speaker.
            shard.speaker.release()
        }
    }
}
```

What a shard gets, from `ShardContext`:

| | |
|---|---|
| `appContext`, `prefs`, `files` | The application context, and the shard's own preferences and folder, removed with it |
| `words` | Its words in the panel's language, from `words/<lang>.json` |
| `assets` | Files it ships to read at run time, from `src/main/shard/assets`: `list(dir)` and `open(path)` |
| `device` | The panel's ESPHome device, as Home Assistant knows it |
| `entities()`, `entitiesChanged()`, `publishStates()`, `sendEvent()` | Entities on the panel's device, in the shard's namespace `shard_<id>_` (`objectId()`) |
| `speaker`, `microphone` | Claims on the shared speaker and microphone, the way voice and video take them |
| `camera` | A claim on the panel's camera, with its YUV frames for an analyzer, on a panel that has one |
| `volume` | The panel's master volume: read it, set it, `stepUp()` and `stepDown()` |
| `screensaver` | Register a `Screensaver`: an idle view, a cleanup callback, and `HomeAssistantMedia` to read Home Assistant's pictures while visible |
| `theme` | Panel typefaces, colors, dimensions, and title, body and button views for custom content |
| `fullScreen` | The whole screen for a while, above the dashboard and the screensaver (`apiVersion` 2) |
| `mediaPlayers` | Home Assistant's media players: what they play, their artwork, and play, pause, skip and seek (`apiVersion` 2) |
| `overlays` | Views over the dashboard, below voice, timers and setup |
| `settings` | A settings section on the panel and the Manage page: switches, text, choices, numbers, sign-ins, buttons, entity pickers, text lists, colors and times of day, some shown only when another setting says so; each of the first four optionally a `CONFIG` entity. `progress` and `finished` put a button's work on its row |
| `status` | One status line under the shard's name on the Shards page (`ShardStatus`: `OK`, `WORKING`, `PROBLEM`), at most 80 characters, cleared when it stops |
| `diagnostics` | Structured, redacted diagnostics (`ShardDiagnostics.Snapshot`) contributed to the panel's Manage API (`apiVersion` 2), bounded and cleared when it stops |
| `panel` | The panel's own UI: `listen` for its screen, presence, voice, keys, dashboard view, player and touch gestures, and wake the screen, show a dashboard view or start a voice turn |
| `panel.roomLight` | Latest `lux` and `ageMillis` (`apiVersion` 2, in this checkout). No sensor returns null. A sensor awaiting a reading has two null fields. Zero lux means darkness. |

The panel tells a shard what happens through `ShardEvent`s: the speaker or the microphone held by something else
(`ClaimHeld`), the volume, the language, a setting changed, Home Assistant connected; and, for the kinds a shard
`panel.listen`s for, the screen, presence, voice, keys, the dashboard's view, what the panel plays and touch gestures. These are the SDK's
own events, kept stable while the panel's internals change. Ignore the ones you don't know: `ShardEvent` and `Setting`
are open, and later SDKs add subclasses, so keep an `else` branch in every `when` over them.

## API versions

`ShardSdk.API_VERSION` is 2. Glassworks 1.2 has 1. Version 2 adds touch gestures, `fullScreen`, `mediaPlayers`,
`diagnostics` and `panel.roomLight`. Set `apiVersion` in `shard { }` to the lowest version your shard needs.
At run time, both `ShardSdk.API_VERSION` and `ShardContext.apiVersion` report the panel's version.
A panel with an older SDK refuses to install a shard that needs a newer one, with a clear message, instead of crashing.

The SDK only ever adds:

- **`Shard`** (which you implement) only gains members with a body. The SDK compiles with Kotlin's
  `-jvm-default=no-compatibility`, so those bodies are real JVM default methods, and a shard built against an older SDK
  never hits `AbstractMethodError`. It has no Kotlin compatibility bridges, which Android 10 would verify again at every
  start. The shard plugin compiles your shard in the same mode.
- **`Screensaver`** and **`FullScreen`** (which you implement) gain members only with a body, as `Shard` does.
- **`ShardContext`, `Claim`, `OverlayHost`, `FullScreenHost`, `MediaPlayers`, `MediaPlayer`, `ScreensaverHost`, `SettingsHost`, `HomeAssistantMedia`, `PanelVolume`,
  `PanelControls`, `ShardStatus`, `ShardAssets`, `ShardCamera`, `CameraFrame`, `CameraPlane` and `Words`** (which the
  panel and shard-sdk-testing implement) may gain any member, abstract ones included: a shard only calls them. Don't implement them yourself; test with
  shard-sdk-testing's fakes.
- **Classes** keep every constructor they ever had, with the same parameters in the same order. A new parameter goes
  at the end, in a new constructor, and the old constructor stays as an explicit secondary one that passes the new
  parameter's default. Kotlin's default arguments alone don't do that: they change the constructor's JVM signature.
  `ConstructorsTest` fails if a public constructor in the dump disappears.

The public API is pinned in [`api/shard-sdk.api`](api/shard-sdk.api), and CI fails a change that alters it without
updating the dump.

## Licence

MIT ([LICENSE](../../LICENSE)). It builds on [esphome-api](../esphome-api/README.md) (MIT) for entities.
