# Shelly Wall Display X2i frame changelog

The Shelly Wall Display X2i's frame version covers the parts of the panel Glassworks owns outside the app: the shared
frame agent and Shelly Stargate root helper, the Android 11 runtime resource overlays (`hotspot-name` and
`boot-strings`), and the 1440×720 boot animation. It counts separately from the app's version
([CHANGELOG.md](CHANGELOG.md)). A release is tagged `frames/shelly-wall-display-x2i/v<version>` and carries a
hybrid-signed frame bundle ([docs/releasing.md](../../docs/releasing.md)).

## [Unreleased]

## [1.0.0] - 2026-12-27

**The Shelly Wall Display X2i frame is now stable.**

### Changed
- **The X2i's frame leaves alpha.** Install, Undo, 4-orientation boot splashes, and updates from Home Assistant work
  the same as before.
- **Restarts should be faster.** Glassworks now lets go of the panel's storage when Android shuts down. On the Shelly Wall
  Display XL, the same change cut about 4 seconds from shutting down. We haven't measured it on the X2i yet. (#4805)

## [0.1.0] - 2026-12-25

**First signed frame bundle for the Shelly Wall Display X2i.**

Carries the shared Shelly Stargate root helper and frame agent, Android 11 runtime resource overlays
(`hotspot-name` and `boot-strings`), and the 1440×720 Glassworks boot animation, signed with both Ed25519 and
SLH-DSA-SHA2-128s and verified by `glassworks_verify` in the boot image before loading.
