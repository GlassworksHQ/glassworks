# Changelog: shard-check

What changed in each release of `dev.glassworks:shard-check` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/shard-check/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

## [0.1.0] - 2026-12-27

### Added
- **Checks for a built shard (developer preview).** `ShardCheck.check` reads a `.gwp` and reports what its code uses against what its manifest declares, calls the SDK doesn't have, claims it doesn't take, secrets, native libraries that won't load, and whether each Glassworks panel can run it (#941).
