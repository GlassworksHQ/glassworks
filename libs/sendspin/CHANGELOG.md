# Changelog: sendspin

What changed in each release of `dev.glassworks:sendspin` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/sendspin/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

## [0.3.0] - 2026-12-27

### Added
- **`SendspinPlayer.track`: what plays, in full.** The title, artist and album, the cover's link and the position
  (`Progress.positionAt`), from the server's metadata. A scheduled update, as Music Assistant sends ahead of a gapless
  track change, shows once its time comes.
- **Play, pause and skip: `SendspinPlayer.commands` and `send(command)`.** The player now takes Sendspin's controller
  role, so an app can play, pause, stop or skip for the whole group it plays in. `commands` lists what the server
  accepts now, and is empty with a server that doesn't offer the role.
- **`SendspinPlayer.outputTap`.** Each block of samples the player writes to its output, for a level meter.
- **`WsClient` limits per connection, and can read past a message that's too large.** `maxMessageBytes` sets the
  longest message `receive()` returns (4 MiB as before). A longer one throws `WsClient.MessageTooLargeException`
  with its size and first bytes, and is never held. With `skipOversizeUpTo` set, `receive()` reads past such a
  message and the connection carries on (`resumable`); by default it gives up at once, as before. A message in one
  frame is now returned without a copy.

### Changed
- **Playback moved to `dev.glassworks:synced-audio`.** The jitter buffer, the playback scheduler and the
  `AudioTrack` output are now their own library, for other sources to share. The player plays as
  before. `synced-audio` is a new runtime dependency, and it isn't part of the API.

### Fixed
- **`WsClient.receive()` no longer crashes on a continuation frame whose length overflows the message size.** A
  server announcing a length near `Long.MAX_VALUE` for a later frame of a message made its size go negative, which
  slipped past both limits and threw `NegativeArraySizeException`. That message is now too large
  (`WsClient.MessageTooLargeException`) at once, whatever `skipOversizeUpTo` is, `Long.MAX_VALUE` included.

## [0.2.0] - 2026-11-26

### Added
- **`SendspinPlayer.setOutputGain(gain)`.** A gain from 0 to 1 over the player's own volume, for an app with a
  master volume of its own on a device whose volume Android keeps fixed. The server isn't told: the player's
  volume stays where Music Assistant set it.

## [0.1.0] - 2026-11-22

### Added
- **First release on Maven Central.** `SendspinPlayer` is a native Sendspin player for Music Assistant:
  it finds the server, pairs with a pairing token, decodes FLAC or takes PCM, and plays in sync with
  the server's other speakers. Android 6 (API 23) and newer. It is the player the Glassworks S1 panel
  has run since S1 Kiosk 0.4, split out of its pane (#152).
- **The API.** `SendspinPlayer` with its `Identity`, `Settings` and `Status`; `SsStore`, `MemoryStore`,
  `SsIdentity` and `SsPairingRecord` for what it keeps across restarts; and `WsClient`, the WebSocket
  client it runs on. `WsClient.connect` can take an `openSocket` function that makes the TCP
  connection, so an app can try every address a name resolves to.
