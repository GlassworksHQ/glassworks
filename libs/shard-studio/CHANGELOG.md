# Changelog: shard-studio

What changed in each release of `dev.glassworks:shard-studio` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/shard-studio/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

## [0.1.0] - 2026-12-27

### Added
- **Shard Studio (developer preview).** A simulated panel in the browser that runs a shard and reloads it when you save: its screen on five panel shapes, its entities and actions, its settings, the panel's events, and a log of what a panel would refuse. The `dev.glassworks.shard` plugin starts it with `shardStudio` (#941).
