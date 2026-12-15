<h1 align="center">shard-format</h1>

<p align="center">
  <b>The Glassworks shard package format, in Kotlin.</b><br>
  Read, check, sign and write a <code>.gwp</code>, the signed zip a shard ships in.
</p>

> **Developer preview.** Shards are beta and coming in Glassworks 1.2 ([#940](https://github.com/GlassworksHQ/glassworks/issues/940)).
> The format can still change before 1.2 ships, and nothing is on Maven Central yet.

A [shard](../../docs/design/shards/README.md) is an add-on a panel owner installs: code from someone else that runs
inside Glassworks. It ships as one `.gwp` file. This library is that format: the
[`dev.glassworks.shard` Gradle plugin](../shard-gradle-plugin/README.md) writes packages with it, and the panel reads
them with it, so both follow one set of rules. It's pure Kotlin/JVM and runs on Android 8 and later.

Most shard authors never call it: the plugin does. Read [Writing a shard](../../docs/shards-authoring.md) instead.

## The package

```
manifest.json          id, name, version, publisher, main, apiVersion, minApp, minSdk, abis, uses
classes.dex            the shard's code (d8 output); classes2.dex... when it needs more
lib/<abi>/lib*.so      native libraries, one folder per ABI in abis (optional)
words/<lang>.json      its words, words/en.json required, in Glassworks' catalog format
icon.svg               its icon on the Shards list
assets/<path>          files the shard reads at run time (optional), 16 MB in all
SIGNATURE              the publisher's key, every other file's SHA-256, Ed25519 + SLH-DSA signatures
```

`SIGNATURE` uses the hybrid scheme Glassworks frame bundles use (#1430): an Ed25519 signature (RFC 8032) and an
SLH-DSA-SHA2-128s signature (FIPS 205, pure, empty context) of the same text, and a package verifies only when both
do. The text lists the publisher's key pair, then each file's size, SHA-256 and path:

```
GLASSWORKS-SHARD-SIGNATURE 1
key <ed25519 public key hex> <slh-dsa public key hex>
file 412 9b1c…e0 classes.dex
…
end
ed25519 <signature hex>
slh-dsa-sha2-128s <signature hex>
```

`ShardPackage.open` refuses a package that breaks any rule, and says which in a `ShardRefusal`:

- **The zip:** no Zip64, split archives, links, directory entries, encryption or names outside printable ASCII. At most
  512 files, 96 MB in all and 64 MB each; the manifest, words and icon have smaller caps.
- **The layout:** only the paths above, nothing that climbs out of the package, and every required file.
- **The signatures:** both must verify with the key `SIGNATURE` names, every file must be signed, and each must match
  its size and SHA-256. Given the key a shard was first installed with, a package from another key is refused too.
- **The manifest:** every field's rule (`ShardManifest`), and `abis` naming exactly the `lib/` folders.
- **The words:** each catalog parses, every message is in the catalog subset, and other languages use only English's
  keys, with its arguments.
- **The icon:** an SVG, with nothing in it that runs.
- **The assets:** each path's folders and name are letters, digits, `.`, `_` and `-`, none starting with `.` or `-`; at
  most 8 deep and 200 characters; no two that differ only in case; 16 MB in all.

## Use

Read and check a package, then check it against the panel it's for:

```kotlin
fun check(file: File, pinned: ShardKey?): String {
    val shard = ShardPackage.open(file, expectedKey = pinned)
    val panel = ShardPanel(apiVersion = 1, appVersion = "1.2.0", sdkInt = 27, abi = "armeabi-v7a")
    shard.installableOn(panel)?.let { return "Can't install: ${it.message}" }
    return "${shard.manifest.name} ${shard.manifest.version}, key ${shard.publisher.fingerprint}"
}
```

Write one, signed with a key of your own:

```kotlin
fun build(out: File, classes: File, icon: File, english: File) {
    val key = ShardSigningKey.generate()
    val manifest = ShardManifest(
        id = "hello", name = "Hello", version = "1.0.0", publisher = "Example",
        main = "com.example.hello.HelloShard", apiVersion = 1, minApp = "1.2.0", minSdk = 26,
        abis = emptyList(), uses = emptyList(),
    )
    val files = mapOf("classes.dex" to classes, "icon.svg" to icon, "words/en.json" to english)
    ShardPackageWriter.write(out, manifest, files, key)
}
```

The writer's output is reproducible, and it opens the package again before it replaces `out`, so what it writes is
what a panel reads. Keep your `ShardSigningKey` out of every repository: lose it and you can't update your shards,
leak it and anyone can.

## Licence

MIT ([LICENSE](../../LICENSE)). Its dependency is [Bouncy Castle](https://www.bouncycastle.org) (`bcprov-jdk18on`, MIT),
for Ed25519 and SLH-DSA.
