# Shelly Wall Display XL frame changelog

The Shelly Wall Display XL's frame version covers the parts of the panel Glassworks owns outside the app: the shared
frame agent and scripts, the runtime resource overlays (`hotspot-name` and `boot-strings`), and the boot animation. It
counts separately from the app's version ([CHANGELOG.md](CHANGELOG.md)). A release is tagged
`frames/shelly-wall-display-xl/v<version>` and carries a hybrid-signed frame bundle
([docs/releasing.md](../../docs/releasing.md)). Its section here is the release notes, and its first line is what Home
Assistant's Frame update card shows.

## [Unreleased]

## [1.1.8] - 2026-12-15

**Keeps Shelly's Stargate app from taking the device owner back on Shelly 2.8.6.**

### Fixed
- **Shelly's Stargate app can no longer take the device owner back from Glassworks.** At each boot the frame clears
  the owner files that name Stargate, masks the templates Shelly 2.8.6 copies back, and refuses `dpm` calls that name
  it. If Stargate is still the owner at first boot, the frame restarts Android's framework once.

## [1.1.5] - 2026-12-13

**Network ADB can be turned on from Manage → Security, for a time you choose.**

### Added
- **Network ADB, when you turn it on in Manage → Security.** The frame agent opens ADB on port 5556 only while key
  authentication is on, closes it when the time you picked runs out (also across a restart), and keeps it closed
  otherwise. Port 5555 stays blocked.

## [1.1.0] - 2026-12-10

**Background AOT app compilation after updates and automatic Shelly 2.8.5 Device Owner recovery.**

### Changed
- **The app is compiled after each update.** Once a Glassworks app update installs, the frame compiles the app's
  start path ahead of time in the background, at low priority, as the Aqara S1 Plus does. The dashboard comes up
  faster on the next start. You can see the compile's progress in the frame's diagnostics.

### Fixed
- **Shelly `2.8.5` Device Owner recovery on upgraded panels.** Clears leftover Stargate Device Owner placeholders so
  Glassworks recovers Device Owner and active admin automatically (panels on pre-`#1593` boot images taking this over
  the air need one extra restart after the frame update to complete the handoff).

## [0.2.0] - 2026-12-03

**Over-the-air frame updates with post-quantum hybrid signing. Needs the Glassworks XL 0.2.0 app or later.**

First signed frame bundle for the Shelly Wall Display XL. Frame bundles carry the shared root-side frame agent and
scripts, the `hotspot-name` and `boot-strings` resource overlays, and the 1280 × 800 Glassworks boot animation,
signed with both Ed25519 and SLH-DSA-SHA2-128s and verified by `glassworks_verify` in the boot image before loading.

Panels installed before frame version `0.2.0` need one fresh boot patch from Kiln and the Glassworks XL `0.2.0` app
before frame updates can install over the air.
