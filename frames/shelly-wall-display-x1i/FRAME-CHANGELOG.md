# Shelly Wall Display X1i frame changelog

The Shelly Wall Display X1i's frame version covers the parts of the panel Glassworks owns outside the app: the shared
frame agent and Shelly Stargate root helper, the Android 11 runtime resource overlays (`hotspot-name` and
`boot-strings`), and the 720×720 boot animation. It counts separately from the app's version
([CHANGELOG.md](CHANGELOG.md)). A release is tagged `frames/shelly-wall-display-x1i/v<version>` and carries a
hybrid-signed frame bundle ([docs/releasing.md](../../docs/releasing.md)).

## [Unreleased]

## [0.1.0] - 2026-12-20

**First signed frame bundle for the Shelly Wall Display X1i.**

Carries the shared Shelly Stargate root helper and frame agent, Android 11 runtime resource overlays
(`hotspot-name` and `boot-strings`), and the upright 720×720 Glassworks boot animation, signed with both Ed25519 and
SLH-DSA-SHA2-128s and verified by `glassworks_verify` in the boot image before loading.
