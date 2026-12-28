# Changelog: shard-sdk-testing

What changed in each release of `dev.glassworks:shard-sdk-testing` on Maven Central. It's released with
`dev.glassworks:shard-sdk`, at the same version. Versions follow [semver](https://semver.org); while they start with 0,
a minor version may change the API. Releases are cut from `libs/shard-sdk-testing/v<version>` tags
([docs/releasing.md](../../docs/releasing.md#libraries)), which publish the matching section below as the release notes.

## [Unreleased]

## [0.1.0] - 2026-12-27

### Added
- **The full screen and media players.** `FakeFullScreenHost` makes the shard's view, refuses while `available` is false, and presses Back with `back()`. `FakeMediaPlayers` gives players a state with `set`, holds their artwork, and each `FakeMediaPlayer` records what the shard `sent`. `runShard` fails a shard that kept either.
- **Test fakes for shards (developer preview).** `FakeShardContext`, with an in-memory fake for every host the panel gives a shard: preferences, secrets, words, the speaker and microphone claims, volume, overlays, the screensaver, Home Assistant media, settings, the peer directory and the theme. Each records what the shard did. `runShard` starts and stops a shard and fails if it kept a claim or an overlay, and helpers send the panel's events, press settings buttons and button entities. A check fails the build while an SDK interface the panel implements lacks a fake, or a fake lacks one of its members (#2405).
- **Richer settings.** `settingChanged` takes a `List<String>` and saves it as the panel saves a list setting, and `FakeSettingsHost.lines` records each button's `progress` and `finished` (#2491).
- **`FakeShardStatus`**, the status line (#2492): `history` keeps each line as the panel would show it (one line, cut to 80 characters), and `current` is the one showing.
- **The camera.** `FakeShardCamera` (`FakeShardContext.camera`), `FakeCameraFrame` and `FakeCameraPlane`, and `cameraFrame` to give a shard's analyzer a frame; `claimHeld` covers `Claim.Kind.CAMERA`, and `runShard` fails a shard that kept the camera (#2493).
- **The panel's own UI.** `FakePanelControls` (`FakeShardContext.panel`) records what a shard listens for and the controls it used, and `screenChanged`, `presenceChanged`, `voiceChanged`, `keyPressed`, `viewChanged` and `nowPlaying` send the panel's own events to a shard that listens for them (#2489).
- **Touch gestures.** `gestureMade` sends a `TouchGesture` to a shard that listens for `PanelEventKind.GESTURES` (#3919).
- **`FakeShardAssets`,** `FakeShardContext.assets`: reads the module's own `src/main/shard/assets` with the panel's path rules, and records what the shard opened (#2490).
