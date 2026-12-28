<h1 align="center">shard-check</h1>

<p align="center">
  <b>Checks a Glassworks shard before a panel does.</b><br>
  What its code uses, what it declares, and which panels it runs on.
</p>

> **Beta.** Shards are in beta ([#940](https://github.com/GlassworksHQ/glassworks/issues/940)); published on Maven
> Central as `dev.glassworks:shard-check:0.1.0`.

A [shard](../../docs/design/shards/README.md) says in its manifest what it uses: the network, the microphone, the speaker,
the camera. Owners read that before they install it. This library opens a built `.gwp`, reads its code and native
libraries, and checks that the manifest is true, that it only calls what panels have, and where it runs. It never runs the
shard.

**It finds mistakes, not malice.** Shards aren't sandboxed, and code that means to hide what it does can. A clean report
doesn't say a shard is safe.

## Use

You rarely need this library itself. The [`dev.glassworks.shard`](../shard-gradle-plugin/README.md) plugin runs it as
`./gradlew checkShard`, and the [marketplace](../../docs/shards/marketplace.md) runs it on every submission.
[Every rule](../../docs/shards/checks.md) says what it looks for and how to fix it.

From Kotlin:

```kotlin
fun review(gwp: File): Boolean {
    val report = ShardCheck.check(gwp)
    for (finding in report.findings) println("${finding.level}: ${finding.message} ${finding.fix}")
    for (panel in report.compatibility) println("${panel.name}: ${panel.verdict} ${panel.reason}")
    return report.passed
}
```

From a terminal, in a Glassworks checkout:

```sh
./gradlew -q :shard-check:run --args="path/to/hello-1.0.0.gwp --markdown"   # or --json
```

It exits with 1 when something stops the shard, and 2 when the file isn't a package a panel would read.

## Where the facts come from

The SDK's and esphome-api's public API dumps, Kotlin's standard library as panels have it, and each frame's own
`frame.json`, all read when the library is built. There's no second list to keep.

## Licence

MIT ([LICENSE](../../LICENSE)).
