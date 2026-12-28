<h1 align="center">shard-studio</h1>

<p align="center">
  <b>A Glassworks panel in your browser, for the shard you're writing.</b><br>
  It runs the shard, shows its screen, and reloads it when you save.
</p>

> **Beta.** Shards are in beta ([#940](https://github.com/GlassworksHQ/glassworks/issues/940)); published on Maven
> Central as `dev.glassworks:shard-studio:0.1.0`.

You don't depend on this library. The [`dev.glassworks.shard`](../shard-gradle-plugin/README.md) plugin starts it:

```sh
./gradlew shardStudio
```

[Shard Studio](../../docs/shards/studio.md) says what it does and how close it is to a panel.

## How it works

- **Android** is Robolectric's: Android 14's own view code, drawing with its own graphics library, in a JVM.
- **The panel's side of the SDK** is [shard-sdk-testing](../shard-sdk-testing/README.md)'s, with a screen, the panel's
  look and its rules in front. A shard's classes load through a loader that shows them what a panel does and no more.
- **Reloading** is the Kotlin compiler your build uses, kept warm in the same process, and a new class loader. Gradle
  isn't involved until you build the package.
- **The page** is one HTML file and a small HTTP API on `127.0.0.1`. It answers only requests addressed to this computer.

`shardStudio` writes what it knows about the shard to `build/shard-studio/studio.properties` and starts `main` in a JVM
with Studio and `android.jar` on its class path. A build of your own can do the same:

```kotlin
System.setProperty("shard.studio.config", "build/shard-studio/studio.properties")
dev.glassworks.shard.studio.main()
```

## Licence

MIT ([LICENSE](../../LICENSE)). It carries [Inter](https://github.com/rsms/inter) (SIL OFL 1.1), the panel's typeface,
with its licence beside it.
