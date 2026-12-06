# Changelog: raop

What changed in each release of `dev.glassworks:raop` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/raop/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **`RaopReceiver`, an AirPlay 1 audio receiver.** iPhones, iPads and Macs play to the device: Apple
  Lossless or PCM, encrypted or clear, with lost packets asked for again, and each packet timed to the
  sender's clock. It reports the sender's volume, track, cover and progress. Android 6 (API 23) and newer.
  It depends on Bouncy Castle (`bcprov-jdk18on`) for AirPlay 2 groundwork that isn't switched on yet.
- **`DacpRemote`: pause and skip the sender.** `Listener.onRemote` names the sender's remote control (DACP), and
  `DacpRemote.send` asks it to play, pause or skip, only ever at the address the AirPlay session came from.
