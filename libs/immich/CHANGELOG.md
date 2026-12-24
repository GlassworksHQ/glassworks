# Changelog: immich

What changed in each release of `dev.glassworks:immich` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/immich/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **An Immich client (developer preview).** Server version, albums, an album's images and videos, their server-side previews, and a video's bytes from any point, with an API key holding `album.read`, `asset.read` and `asset.view`; Immich 2.0.0 and later (#940). Not published yet.
