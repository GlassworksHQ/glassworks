# Changelog: Glassworks for Shelly Wall Display X2i

What changed in each release of Glassworks for the Shelly Wall Display X2i (`dev.glassworks.shelly_x2i`).

A version's section is the release notes of `shelly-wall-display-x2i-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.2.0] - 2026-12-27

**Version jump from 0.1.0 to 1.2.0 to match the rest of the 1.2.0 fleet: Shards (beta) support, Manage overview fix, and verified 220 kΩ cold-boot recovery.**

Jumps the Shelly Wall Display X2i (`dev.glassworks.shelly_x2i`) app version from `0.1.0` to `1.2.0` so it matches
every other 1.2.0 panel and can install 1.2.0 shards (Photos, Intercom) from Home Assistant or Manage.

### Added

- **Shards (beta) compatibility at 1.2.0:** Matches the 1.2.0 fleet version so Photos and Intercom shards install
  cleanly from the Shards page on the panel or in Manage.

### Fixed

- **Manage overview page loads instead of returning HTTP 500.** Renamed the overview HTML template so Android's APK
  packager no longer strips it as a Javadoc file. (#4846)

## [0.1.0] - 2026-12-25

**First alpha release of Glassworks for the Shelly Wall Display X2i.**

Turn the Shelly Wall Display X2i (`Jenna`) into an open Home Assistant wall panel over USB without opening the
case—with local hardware control, auto-rotate, Assist voice, Sendspin/AirPlay audio, browser Kiln installation, and
Undo back to stock Shelly software.

### Added

- **Initial alpha release for the Shelly Wall Display X2i (`Jenna`).** Supports the 6.95-inch 1440×720 display
  with accelerometer auto-rotate, interchangeable 1- and 2-output active-high relay bases, wired wall switch
  input, ambient light and proximity sensors, speaker/mic Assist, Sendspin, Bluetooth proxy, and Kiln browser
  installation (experimental alpha; full post-unprovision stock boot restore and cold-boot resistor recovery
  pending final bench verification).
