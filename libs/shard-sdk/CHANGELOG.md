# Changelog: shard-sdk

What changed in each release of `dev.glassworks:shard-sdk` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/shard-sdk/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **The shard SDK, `apiVersion` 1 (developer preview).** `Shard`, `ShardContext`, `ShardEvent`, `Claim`, `OverlayHost`, `ScreensaverHost`, `MediaPhotos`, `SettingsHost` and `Words`: what a shard implements and what a panel gives it (#940). Not published yet.
- **Secrets and sign-ins.** `ShardContext.secrets`, a `SecretStore` the panel seals with its Keystore key, and `Setting.SignIn`, a user name and a write-only password the panel and Manage never show again (#940).
- **The panel's volume.** `ShardContext.volume`, a `PanelVolume` to read, set and step the panel's master volume, and `ShardEvent.VolumeGain.level`, the master level for audio on a stream the panel's volume doesn't reach, such as a call's (#940).
- **Consumer keep rules.** An app that shrinks with R8 keeps the SDK's public API, which shards link against by name (#2287).
