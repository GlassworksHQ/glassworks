# Shelly Wall Display XL frame changelog

The Shelly Wall Display XL's frame version covers the parts of the panel Glassworks owns outside the app: the shared
frame agent and scripts, the runtime resource overlays (`hotspot-name` and `boot-strings`), and the boot animation. It
counts separately from the app's version ([CHANGELOG.md](CHANGELOG.md)). A release is tagged
`frames/shelly-wall-display-xl/v<version>` and carries a hybrid-signed frame bundle
([docs/releasing.md](../../docs/releasing.md)). Its section here is the release notes, and its first line is what Home
Assistant's Frame update card shows.

## [Unreleased]

### Added
- **Over-the-air frame updates with post-quantum hybrid signing. Needs the Glassworks XL 0.2 app or later.** Frame
  updates are signed with both Ed25519 and SLH-DSA-SHA2-128s and verified by the boot image before loading. Panels
  installed before frame updates were added need a fresh boot patch from Kiln and the updated XL app first.
