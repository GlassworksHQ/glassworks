# Changelog: urlcast

What changed in each release of `dev.glassworks:urlcast` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/urlcast/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **`UrlcastReceiver`, a receiver for the FCast protocol.** Phones and computers running Grayjay or FCast's
  own sender apps cast a URL to the device and control it: play, pause, seek, volume, speed, playlists and
  their events. It speaks versions 2 and 3 and keeps every connected sender up to date. Playback stays
  with your app. Android 6 (API 23) and newer.
