# Changelog: shard-gradle-plugin

What changed in each release of `dev.glassworks:shard-gradle-plugin` (plugin id `dev.glassworks.shard`) on Maven
Central. Versions follow [semver](https://semver.org); while they start with 0, a minor version may change the API.
Releases are cut from `libs/shard-gradle-plugin/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)),
which publish the matching section below as the release notes.

## [Unreleased]

### Added
- **The shard Gradle plugin (developer preview).** `dev.glassworks.shard` builds an Android library module into a signed `.gwp`: D8, native libraries per ABI, icon, words and manifest, signed with a key it keeps in the Gradle user home (#940). Not published yet.
- **Assets.** Files in `src/main/shard/assets` (or `shard { assets }`) go in the package's `assets/`, checked against the panel's path rules and its 16 MB cap (#2490).
