# What a shard is checked for

`./gradlew checkShard` (or `npx @glassworks/shard check`) opens the package you built and reads its code, without running it. The [marketplace](marketplace.md) runs the same checks on every submission.

**The checks find mistakes, not malice.** A shard has the same access as Glassworks, and code that means to hide what it does can. Passing means the manifest matches what the code plainly does. It doesn't mean anyone reviewed the shard.

An **error** stops the build and a submission. A **warning** is probably a mistake. A **review** line is allowed, and something an owner should know: say why in your README.

## Errors

| Rule | What it means | What to do |
|---|---|---|
| `main-class` | The manifest's `main` isn't in the package, or isn't a `Shard`. | Set `shard { main }` to your class. |
| `main-constructor` | A panel can't make your class. | Make it public and not abstract, with a public constructor without arguments. |
| `undeclared-network`, `-microphone`, `-speaker`, `-camera`, `-audio` | The code uses something the manifest doesn't say. Owners read that list before they install. | Add it to `shard { uses }`. |
| `unclaimed-microphone` | It records without taking the microphone, and fights the wake word for it. | `context.microphone.take()` before, `release()` after. |
| `own-camera` | It opens the camera itself, and takes it from presence and streaming. | `context.camera` and its `analyze()`. |
| `panel-internals` | It uses a class of Glassworks that isn't in the SDK. A panel won't load it. | Use the SDK. If something's missing, open an issue. |
| `sdk-version` | It uses something its `apiVersion` doesn't have. | Raise `shard { apiVersion }`, or don't use it. |
| `packs-provided` | The SDK, of any version, or Kotlin's standard library is in the package. | `compileOnly` for the SDK. |
| `missing-class` | A Kotlin class that's neither in the package nor on a panel. | Declare its library with `implementation`. |
| `secret` | A token or a private key is in the package. Anyone can read it. | Remove it and revoke it. Ask owners for theirs with `Setting.Password`. |
| `native-abi` | A library is in the wrong processor's folder. | Move it. |

## Warnings

| Rule | What it means | What to do |
|---|---|---|
| `unused-network` and the like | The manifest declares something nothing uses. | Remove it from `uses`. |
| `unclaimed-speaker` | It plays over voice and calls. | `context.speaker.take()` before, `release()` after. |
| `panel-storage` | It stores things in Glassworks' own folder or preferences, which stay when the shard is removed. | `context.files`, `context.prefs`, `context.secrets`. |
| `home-address` | An address from a home network is in the package. | Make it a setting. |
| `native-page-size` | A 64-bit library won't load on Android 15 panels with 16 KB pages. | Link it with `-Wl,-z,max-page-size=16384`. |
| `missing-class` | A library names a class that isn't there. Often an optional part of it. | Nothing, if your code doesn't need it. |
| `newer-sdk` | The check is older than the shard's SDK. | Update the plugin. |
| `unused-accept` | `accept` names a rule that found nothing. | Remove it from `accept`. |

## When a check is wrong about your shard

The checks look at all the code in the package, a library's unused parts too. A WebRTC library, for example, can open a camera and a microphone, even if your shard only plays video. When you've looked and a finding doesn't apply, accept its rule and say why:

```kotlin
shard {
    accept = listOf("own-camera", "undeclared-camera") // the WebRTC library can, and this shard only watches
}
```

The finding stays in the report as a review line and no longer stops your build. On a submission it still shows as an error, so say why in the pull request, and a maintainer decides.

## Review

`loads-code`, `runs-programs`, `local-sockets`, `opens-reflection`, `web-page`, `browser-cookies`, `installs-apps` and `native-code` say what they're named for. The marketplace shows them to whoever looks at the submission.

## Which panels it runs on

The report ends with every panel Glassworks supports: ✓ it runs, ~ it depends (part of it needs hardware the panel lacks, or the panel's Android version or hardware isn't known), ✗ it can't. It comes from each panel's own data, your `minSdk`, your native libraries and what you use.

If your shard is useless without a microphone, a speaker or a camera, say so, and panels without one read ✗:

```kotlin
shard {
    uses = listOf("camera", "network")
    requires = listOf("camera")
}
```

`checkShard` also writes `build/reports/shard/check/check.md` and `check.json`.
