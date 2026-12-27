# Changelog: synced-audio

What changed in each release of `dev.glassworks:synced-audio` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/synced-audio/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

## [0.1.0] - 2026-12-27

### Added
- **`PlaybackScheduler`, a player that plays each sample at its time.** Push 16-bit PCM with the time
  it's due on the source's clock (`StreamClock`), and it plays through an `AudioTrack`, corrected
  against where the output really is. It's the player from `dev.glassworks:sendspin` 0.2.0, now a library
  of its own. Android 6 (API 23) and newer.
