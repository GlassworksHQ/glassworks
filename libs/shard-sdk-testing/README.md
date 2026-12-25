<h1 align="center">shard-sdk-testing</h1>

<p align="center">
  <b>Test fakes for Glassworks shards.</b><br>
  A <code>ShardContext</code> and every host the panel gives a shard, in memory, for your unit tests.
</p>

> **Developer preview.** Shards are beta and coming in Glassworks 1.2 ([#940](https://github.com/GlassworksHQ/glassworks/issues/940)).
> It's released with [`shard-sdk`](../shard-sdk/README.md), at the same version, and nothing is on Maven Central yet.

A [shard](../../docs/design/shards/README.md)'s unit tests need a `ShardContext` to start it with. Writing your own
means implementing every host the SDK has (`PanelVolume`, `ScreensaverHost`, `OverlayHost`, `Claim`, `SecretStore`
and the rest), and since the panel's side of the SDK gains members with each release, your fake breaks with every
update. This library is that fake, kept in step with the SDK: `FakeShardContext`, with an in-memory fake for each host
that records what your shard did.

## Use

Depend on it in your tests, at the same version as the SDK:

```kotlin
dependencies {
    compileOnly("dev.glassworks:shard-sdk:0.1.0")
    testImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
}
```

`FakeShardContext` takes any Android context (Robolectric's application, say). `runShard` starts your shard, runs the
test, stops it, and fails if the shard kept the speaker, the microphone or an overlay. It stops the shard even when
its start or the test throws, and rethrows the first failure. Helpers send the panel's events
the way the panel does, and update the context to match:

```kotlin
val context = FakeShardContext(app, id = "doorbell")
val shard = DoorbellShard()
context.runShard(shard) {
    context.settingChanged(shard, "chime", false)
    shard.pressed()
    assertEquals(listOf("shard_doorbell_ring" to "pressed"), context.sentEvents)
    assertFalse(context.speaker.isHeld)
}
```

What each fake records or lets a test set:

| Fake | |
|---|---|
| `FakePreferences` (`prefs`) | Shared preferences in memory; listeners hear each change; `values` to set or read straight |
| `FakeShardAssets` (`assets`) | Reads the module's `src/main/shard/assets`, or another `root`, with the panel's path rules; `opened` |
| `FakeSecretStore` (`secrets`) | `values`; `canSeal = false` makes `put` refuse, as a panel whose key store is out does |
| `FakeWords` (`words`) | `messages` by key, `{name}` arguments filled in; any other key comes back as itself and its arguments |
| `FakeClaim` (`speaker`, `microphone`) | `isHeld`, `takes`; `available = false` makes `take` refuse |
| `FakePanelVolume` (`volume`) | `level`, and `changes`: `set 0.4`, `up`, `down` |
| `FakeOverlayHost` (`overlays`) | `shown` and `current`; a new overlay replaces the last, which hears `onDismissed` once |
| `FakeScreensaverHost` (`screensaver`) | `registered`; `show(context, media)` and `hide()` as the panel does when it's idle |
| `FakeHomeAssistantMedia` | Images a test `add`s, by folder; `calls`; `reachable = false` makes `copy` fail |
| `FakeSettingsHost` (`settings`) | `sections` and `current`; `lines`, each button's `progress` and `finished` |
| `FakePeerDirectory` (`peers`) | `values`, the peer values other panels publish; `reachable = false` makes `list` throw; `asks` |
| `FakeShardTheme` (`theme`) | The panel's dark palette with system fonts |
| `FakeShardCamera` (`camera`) | `available`, `takes`, `analyzer` and `maxFps`; `push(frame)` gives the analyzer a frame, and `FakeCameraFrame.gray(w, h)` makes one |
| `FakePanelControls` (`panel`) | `listening`, `wakes`, `keepsScreenOn`, `views`, `voiceTurns`; `allowed = false` makes every control refuse |
| `FakeShardContext` | `sentEvents`, `entitiesChangedCount`, `publishStatesCount`; `apiVersion` and `device` to set |

Events: `send`, `languageChanged`, `settingChanged`, `pressSettingsButton`, `claimHeld`, `volumeChanged` and
`homeAssistantConnected`; and `press` for a button entity, as Home Assistant presses it. The panel's own events
(`screenChanged`, `presenceChanged`, `voiceChanged`, `keyPressed`, `viewChanged`, `nowPlaying` and `gestureMade`) fail the test unless
the shard listens for their kind, as the panel would never send them; `cameraFrame` fails unless the shard holds the
camera with an analyzer.

## In step with the SDK

Each `shard-sdk` release comes with this library at the same version. A member the panel's side of the SDK gains is
implemented here in the same release; a check in this library's tests fails while any SDK interface the panel
implements lacks a fake, or a fake lacks one of its members, defaults included. Update both together, and your tests
keep compiling.

## Licence

MIT ([LICENSE](../../LICENSE)), like the SDK.
