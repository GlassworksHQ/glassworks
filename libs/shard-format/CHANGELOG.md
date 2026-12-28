# Changelog: shard-format

What changed in each release of `dev.glassworks:shard-format` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/shard-format/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

## [0.1.0] - 2026-12-27

### Added
- **Assets in a package.** `assets/<path>` holds files a shard reads at run time, up to 16 MB in all: `isAssetPath` says which paths are allowed, and `ShardPackage.assets` lists them (#2490).

### Changed
- **The shared ZIP reader moved to `dev.glassworks:zip-listing`.** Frame updates can now check archives without including the shard package format (#2286).

### Added
- **The shard package format (developer preview).** Read, check, sign and write a `.gwp`: the manifest, the layout, size caps, words in the catalog subset, and Ed25519 + SLH-DSA-SHA2-128s signatures over every file's SHA-256 (#940).
