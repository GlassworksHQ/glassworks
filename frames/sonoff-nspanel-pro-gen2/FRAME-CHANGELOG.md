# SONOFF NSPanel Pro (Gen 2) frame changelog

The SONOFF NSPanel Pro (Gen 2)'s frame version covers the parts of the panel Glassworks owns outside the app: the
shared frame agent, Zigbee serial bridge and radio firewall, Android 11 runtime resource overlays (`hotspot-name` and
`boot-strings`), relay sysfs permissions, and the 480×480 boot animation. It counts separately from the app's version
([CHANGELOG.md](CHANGELOG.md)). A release is tagged `frames/sonoff-nspanel-pro-gen2/v<version>` and carries a
hybrid-signed frame bundle ([docs/releasing.md](../../docs/releasing.md)).

## [Unreleased]

## [0.1.1] - 2026-12-30

**Computers you approve for ADB stay approved, and Glassworks lets go of the panel's storage before a restart.**

### Changed
- **Restarts should be faster.** On the Shelly Wall Display XL, the same change cut about 4 seconds from shutting down.
  We haven't measured it on this panel yet. (#4805)

### Fixed
- **Computers you approve for ADB in Manage stay approved.** The frame agent now repairs the permissions of Android's key
  folder each time it starts and each time it saves an approval, so an approval isn't lost after a restart. (#2336)

The radio firmware is the same as in 0.1.0.

## [0.1.0] - 2026-12-21

**First signed frame bundle for the SONOFF NSPanel Pro (Gen 2).**

Carries the shared frame agent, Zigbee TCP serial bridge (`glassworks_serial_bridge`) and firewall, relay sysfs
permissions, Android 11 runtime resource overlays (`hotspot-name` and `boot-strings`), and the upright 480×480
Glassworks boot animation, signed with both Ed25519 and SLH-DSA-SHA2-128s and verified by `glassworks_verify` in the
boot image before loading.
