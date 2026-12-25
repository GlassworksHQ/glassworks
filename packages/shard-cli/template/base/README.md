# @@NAME@@

A [Glassworks](https://www.glassworks.dev) shard: an add-on for a Home Assistant wall panel.

## Work on it

```sh
npx @glassworks/shard dev       # a simulated panel in your browser, which reloads when you save
npx @glassworks/shard check     # what a panel and the marketplace check
npx @glassworks/shard install   # onto a panel's debug build, over adb
```

You need JDK 17 or later and the Android SDK. `npx @glassworks/shard doctor` says what's missing.

## Release it

1. Raise `version` in `build.gradle.kts`.
2. Push a tag such as `v0.1.0`. The workflow in `.github/workflows/shard.yml` builds, checks and signs it, and attaches it to a GitHub release.
3. `npx @glassworks/shard submit` writes the marketplace entry and opens the pull request.

Back up `~/.gradle/glassworks/shard-signing.key`. Panels accept an update only from the key that signed the first install, so losing it means nobody can update.

## What it uses

A shard runs with the same access as Glassworks itself. Say here what yours reaches, and why.
