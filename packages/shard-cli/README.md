<h1 align="center">@glassworks/shard</h1>

<p align="center">
  <b>Make a Glassworks shard.</b><br>
  Start a project, run it on a simulated panel, check it, install it and publish it.
</p>

A [shard](../../docs/design/shards/README.md) is an add-on for a Home Assistant wall panel that runs
[Glassworks](https://www.glassworks.dev). You write it in Kotlin. Home Assistant sees it as entities, events and actions
on the panel's device.

```sh
npx @glassworks/shard new doorbell
cd doorbell
npx @glassworks/shard dev
```

`dev` opens [Shard Studio](../../docs/shards/studio.md): a panel in your browser that runs your shard and reloads it when
you save. You need JDK 17 or later and the Android SDK, but no Android device. `npx @glassworks/shard doctor` says what's
missing.

> **Beta.** The Shard SDK libraries and Gradle plugin are live on Maven Central (`0.1.0`). To test against an
> unreleased [Glassworks](https://github.com/GlassworksHQ/glassworks) checkout, run `./gradlew publishToMavenLocal`
> there and add `--local` to commands here.

## Commands

| | |
|---|---|
| `new [folder]` | A new shard from a template: `card`, `action` or `screensaver`. It asks for what you don't say with `--name`, `--id`, `--publisher`, `--package` and `--template` |
| `dev` | Shard Studio |
| `test` | The shard's tests |
| `check` | [What a panel and the marketplace check](../../docs/shards/checks.md) |
| `install` | Onto a panel that runs a debug build of Glassworks, over adb. It waits until the shard has started |
| `submit` | Its [marketplace](../../docs/shards/marketplace.md) entry, as a pull request. `--dry-run` only shows it |
| `doctor` | Whether this computer has what it takes |

`dev`, `test`, `check` and `install` run the project's own Gradle build, which works without this tool. Anything after
`--` goes to Gradle.

A new project comes with tests, a GitHub workflow that builds, checks, signs and releases it, and the
[agent skill](../../skills/glassworks-shard/SKILL.md) that teaches a coding agent the SDK and the panel's rules.

## Licence

MIT ([LICENSE](../../LICENSE)). What `new` writes is yours, under any license you like, except the Gradle wrapper
(Apache-2.0, [its licence](LICENSE)).
