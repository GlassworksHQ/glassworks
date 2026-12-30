# Shelly Wall Display X1i frame changelog

The Shelly Wall Display X1i's frame version covers the parts of the panel Glassworks owns outside the app: the shared
frame agent and Shelly Stargate root helper, the Android 11 runtime resource overlays (`hotspot-name` and
`boot-strings`), and the 720×720 boot animation. It counts separately from the app's version
([CHANGELOG.md](CHANGELOG.md)). A release is tagged `frames/shelly-wall-display-x1i/v<version>` and carries a
hybrid-signed frame bundle ([docs/releasing.md](../../docs/releasing.md)).

## [Unreleased]

## [1.0.1] - 2026-12-30

**Glassworks lets go of the panel's storage before a restart, so Android can shut down cleanly.**

### Changed
- **Restarts should be faster.** On the Shelly Wall Display XL, the same change cut about 4 seconds from shutting down.
  We haven't measured it on the X1i yet. (#4805)

## [1.0.0] - 2026-12-24

**The Shelly Wall Display X1i is now stable, and computers you approve for ADB in Manage stay approved.**

### Changed
- **The X1i's frame leaves alpha.** Install, Undo and updates from Home Assistant work the same as before.

### Fixed
- **Approved computers stay approved.** The frame agent now repairs the permissions of Android's ADB key folder each
  time it starts and each time it saves an approval, so an approval isn't lost after a restart. (#2336)

## [0.1.1] - 2026-12-21

**1 GiB zram swap and multi-locale Glassworks boot-screen strings.**

### Changed
- **Resize `/dev/block/zram0` to 1024 MiB (`lz4`) at boot.** Doubles the stock 484 MiB swap ceiling so Android 11's `lmkd` does not kill the foreground kiosk process when GeckoView loads on 1 GB RAM.

### Fixed
- **Glassworks boot-screen strings now apply in non-English system locales.** Replicates `android_start_title` and `android_upgrading_title` across all 87 AOSP locale qualifiers so the overlay beats Shelly's locale-qualified vendor RRO.

## [0.1.0] - 2026-12-20

**First signed frame bundle for the Shelly Wall Display X1i.**

Carries the shared Shelly Stargate root helper and frame agent, Android 11 runtime resource overlays
(`hotspot-name` and `boot-strings`), and the upright 720×720 Glassworks boot animation, signed with both Ed25519 and
SLH-DSA-SHA2-128s and verified by `glassworks_verify` in the boot image before loading.
