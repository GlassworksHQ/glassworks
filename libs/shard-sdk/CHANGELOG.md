# Changelog: shard-sdk

What changed in each release of `dev.glassworks:shard-sdk` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/shard-sdk/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **Structured shard diagnostics.** `ShardContext.diagnostics`, a `ShardDiagnostics` host: `publish(Snapshot)` and `clear()` for redacted, bounded machine-readable status exposed through the local Manage API (`apiVersion` 2, #4812).

## [0.1.0] - 2026-12-27

### Added
- **`apiVersion` 2.** Glassworks 1.2 has 1. A shard that uses nothing new sets `apiVersion = 1` in `shard { }` to keep running there.
- **The whole screen.** `ShardContext.fullScreen`, a `FullScreenHost`: `show` a `FullScreen` above the dashboard and the screensaver, and `close` it. Everything of the panel's stays above it, Back closes it, and one shard's shows at a time (`apiVersion` 2).
- **Home Assistant's media players.** `ShardContext.mediaPlayers`: `follow` one for its `MediaPlayerState`, `send` it a `MediaCommand`, `seek`, and `copyArtwork`. Over the panel's ESPHome connection; the owner allows actions in Home Assistant (`apiVersion` 2).
- **The shard SDK, `apiVersion` 1 (developer preview).** `Shard`, `ShardContext`, `ShardEvent`, `Claim`, `OverlayHost`, `ScreensaverHost`, `Screensaver`, `HomeAssistantMedia`, `SettingsHost` and `Words`: what a shard implements and what a panel gives it (#940).
- **Secrets and sign-ins.** `ShardContext.secrets`, a `SecretStore` the panel seals with its Keystore key, and `Setting.SignIn`, a user name and a write-only password the panel and Manage never show again (#940).
- **The panel's volume.** `ShardContext.volume`, a `PanelVolume` to read and set the panel's master volume and step it up and down, and `ShardEvent.VolumeGain.level`, the master level for audio on a stream the panel's volume doesn't reach, such as a call's (#940).
- **A status line on the Shards page.** `ShardContext.status`, a `ShardStatus`: `show(text, state)` with `OK`, `WORKING` or `PROBLEM`, and `clear()`. One line, at most 80 characters, under the shard's name on the panel's and Manage's Shards pages; the panel shows at most one change a second and clears it when the shard stops (#2492).
- **`ShardContext` is the panel's to implement.** Only the panel and shard-sdk-testing implement it, and later SDKs may add members to it, abstract ones included: a shard only calls them.
- **The panel's own UI.** `ShardContext.panel`, a `PanelControls`: `listen` for the panel's screen, presence, voice, keys, dashboard view and player (`ShardEvent.ScreenChanged`, `PresenceChanged`, `VoiceChanged`, `KeyPressed`, `ViewChanged` and `NowPlaying`), and ask it to wake the screen as a touch would, show a dashboard's view, or start a voice turn. The controls move only the panel's own screen, are limited each minute and refuse while something is in front (#2489).
- **Assets.** `ShardContext.assets`, a `ShardAssets` to list and open the files a shard ships in its package's `assets/` folder: images, sounds and data, up to 16 MB (#2490).
- **The camera.** `ShardContext.camera`, a `ShardCamera` claim: take it, `analyze` its YUV frames (`CameraAnalyzer`, `CameraFrame`, `CameraPlane`) at a size the panel chooses, and release it. Only shards that declare `camera` can take it, on a panel with a camera, while Android allows it and the camera pane's privacy is off; the pane's own uses share the same frames. `Claim.Kind.CAMERA` in `ShardEvent.ClaimHeld` (#2493).
- **Richer settings.** `Setting.EntityPicker` (one of Home Assistant's entities, or several), `Setting.TextList`, `Setting.Color`, `Setting.TimeOfDay` and `Setting.ShownWhen`; `Setting.list(prefs, key)` reads a list value and never throws; `SettingsHost.progress` and `finished` show a button's work on its row (#2491).
- **Touch gestures, `apiVersion` 2.** `PanelEventKind.GESTURES` and `ShardEvent.GestureMade` with a `TouchGesture`: `CornerTaps`, `CornerHold`, `CornerSequence`, `FingerHold` or `TwoFingerSwipe`. The panel recognizes finished gestures and passes on every touch as before. A control that answers a gesture doesn't count toward its limit a minute (#3919).
- **Consumer keep rules.** An app that shrinks with R8 keeps the SDK's public API, which shards link against by name (#2287).

### Changed
Before 0.1.0 is published, from the API review (#2401):
- **Constructors keep their parameters for good.** A later SDK adds a parameter only at the end, in a new constructor, and keeps the old one as an explicit secondary constructor; the README and the KDoc say so, and `ConstructorsTest` fails if a public constructor leaves the API dump.
- **`ScreensaverHost.register` takes a `Screensaver`:** `create(context, media)` makes the view and `onHidden()`, empty by default, cleans up, so the screensaver can gain callbacks the way `Shard` does. It was two lambdas.
- **`ShardContext.context` is `appContext`.**
- **`PanelVolume.step(up)` is `stepUp()` and `stepDown()`.**
- **`ShardEvent.SpeakerHeld` is `ShardEvent.ClaimHeld(claim, held)`,** with `Claim.Kind.SPEAKER` or `Claim.Kind.MICROPHONE`: another shard taking or letting go of the microphone now raises it too.
- **`MediaPhotos` is `HomeAssistantMedia`, and `MediaPhoto` is `HomeAssistantImage`,** with the same `list` and `copy`.
- **`ShardSdk.API_VERSION` isn't a `const`,** so a shard reads the panel's value at run time instead of the one it was built with; `ShardContext.apiVersion` says the same.
