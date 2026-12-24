# Changelog: avtransport

What changed in each release of `dev.glassworks:avtransport` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/avtransport/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **`AvTransportRenderer`, a DLNA-compatible media renderer.** Home Assistant's DLNA integration, VLC,
  BubbleUPnP and other UPnP AV control points find the device on the network and tell it what to play:
  a URL with its title, artist and album art, then play, pause, stop, seek, volume and mute. It answers
  discovery, serves the device and service descriptions, and keeps every subscribed control point up to
  date with events. Playback stays with your app. Android 6 (API 23) and newer.
