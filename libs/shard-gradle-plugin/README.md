<h1 align="center">shard-gradle-plugin</h1>

<p align="center">
  <b>The <code>dev.glassworks.shard</code> Gradle plugin.</b><br>
  Builds an Android library module into a signed <code>.gwp</code> Glassworks shard.
</p>

> **Developer preview.** Shards are beta and coming in Glassworks 1.2 ([#940](https://github.com/GlassworksHQ/glassworks/issues/940)).
> Nothing is on Maven Central or the Gradle Plugin Portal yet.

A [shard](../../docs/design/shards/README.md) is an add-on a panel owner installs: code from someone else that runs
inside Glassworks. This plugin builds one. [Writing a shard](../../docs/shards-authoring.md) walks through it end to
end, and [`shards/hello`](../../shards/hello) is a template to copy.

## Use

Apply it beside the Android library plugin, and say what goes in the manifest:

```kotlin
plugins {
    id("com.android.library") version "9.3.3"
    id("dev.glassworks.shard") version "0.1.0"
}

android {
    namespace = "com.example.hello"
    defaultConfig.minSdk = 26
}

shard {
    id = "hello"
    name = "Hello"
    version = "1.0.0"
    publisher = "Example"
    main = "com.example.hello.HelloShard"
    uses = listOf("speaker")
}

dependencies {
    compileOnly("dev.glassworks:shard-sdk:0.1.0")
}
```

`./gradlew assemble` (or `packageShard`) writes `build/outputs/shard/<id>-<version>.gwp` from the release variant:

1. **D8** turns the module's classes and its runtime dependencies into `classes.dex`, at the module's `minSdk` (26 or
   later). It leaves out the three things the panel provides to every shard, the SDK, `esphome-api` and Kotlin's
   standard library, and what reaches the shard only through them. That's why the SDK is `compileOnly`. Anything the
   shard declares itself is packed, Bouncy Castle included: the panel's copy is private to it. Kotlin compiles with
   `apiVersion` 2.1, the standard library this SDK is built against and every panel on it has, and with
   `-jvm-default=no-compatibility`, the SDK's own mode: no Kotlin compatibility bridges on the panel's start path
   (docs/research/art-start-path.md), and no `DefaultImpls` to call. A build that forces `disable` is refused.
2. **Native libraries** from the module (`src/main/jniLibs`, or an NDK build) and its dependencies go in
   `lib/<abi>/`, and the manifest's `abis` lists the ABIs they cover.
3. **The icon** comes from `src/main/shard/icon.svg`, and **the words** from `src/main/shard/words/<lang>.json`,
   `en.json` required. **Assets**, the files a shard reads at run time with `ShardContext.assets`, come from
   `src/main/shard/assets` (optional, 16 MB in all): each path's folders and name are letters, digits, `.`, `_` and
   `-`, none starting with `.` or `-`, at most 8 deep and 200 characters.
4. **The manifest** comes from `shard { }`. `apiVersion` defaults to the newest the plugin knows, and `minApp` to
   1.2.0.
5. **The signature:** your key signs every file. On first use the plugin makes one at
   `~/.gradle/glassworks/shard-signing.key`, outside every repository, and prints its fingerprint. Back it up: updates
   to a shard must be signed with the same key. To use another, set the Gradle property `glassworks.shard.key` or the
   environment variable `GLASSWORKS_SHARD_KEY` to its path, or `shard { signingKey = file(...) }`.

Before it writes the file, the plugin opens the package as a panel will ([shard-format](../shard-format/README.md)), so
a package it builds is one a panel reads. A module with Android resources or assets is refused: a panel can't load
them, so build views in code, put text in your words, and put files in `src/main/shard/assets`.

D8 is `com.android.tools:r8` 9.3.28 from Google's Maven repository, the version AGP 9.3 carries; it runs in a JVM of
its own. To run another, declare it in the `shardD8` configuration.

### See it and check it

```sh
./gradlew shardStudio   # the shard on a simulated panel in your browser, reloading when you save
./gradlew checkShard    # what it uses against what it declares, and which panels it runs on
```

[Shard Studio](../../docs/shards/studio.md) needs no Android device. `-Pglassworks.studio.port=5000` moves it from 4747.
[`checkShard`](../../docs/shards/checks.md) runs with `check`, prints what it found, writes `build/reports/shard/check`,
and fails on an error. Say what the shard is useless without, and it tells you which panels are out:
`shard { requires = listOf("camera") }`. A finding that doesn't apply, in a library's unused part say, you can
[accept](../../docs/shards/checks.md#when-a-check-is-wrong-about-your-shard).

### From Kotlin

A convention plugin of your own can set the same block from Kotlin:

```kotlin
fun configure(project: Project) {
    project.pluginManager.apply("dev.glassworks.shard")
    project.extensions.configure(ShardExtension::class.java) { shard ->
        shard.id.set("hello")
        shard.name.set("Hello")
        shard.version.set("1.0.0")
        shard.publisher.set("Example")
        shard.main.set("com.example.hello.HelloShard")
    }
}
```

## Licence

MIT ([LICENSE](../../LICENSE)). It runs D8 (BSD-3-Clause) at build time; nothing of it goes in a shard.
