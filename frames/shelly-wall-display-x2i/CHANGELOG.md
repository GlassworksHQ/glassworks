# Changelog: Glassworks for Shelly Wall Display X2i

What changed in each release of Glassworks for the Shelly Wall Display X2i (`dev.glassworks.shelly_x2i`).

A version's section is the release notes of `shelly-wall-display-x2i-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.3.0-beta.1] - 2026-12-29

**Control lights over your photos, zoom into your energy use, manage several panels from one browser, and see more cards drawn right by Vitro (beta).**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights. [Every change since
1.2.0](https://github.com/GlassworksHQ/glassworks/compare/shelly-wall-display-x2i-v1.2.0...shelly-wall-display-x2i-v1.3.0-beta.1)
is on GitHub.

### Added

- **Put a dashboard over your photos.** Tap a light or pause music without leaving the screensaver. Locks, alarms and
  garage doors stay off limits there. Photos 1.2.0 adds a night mode and a clock-only screen.
- **Explore your energy use.** Vitro draws more of Home Assistant's Home and Energy pages. Tap a graph to read it, or
  pinch to zoom in.
- **More cards in Vitro**, including Bubble Card pop-ups, sliders and music controls, more Mushroom cards and
  interactive floor plans.
- **Manage several panels from your browser.** See and control a panel's screen with permission, back up its settings,
  or change several panels at once.
- **See what's playing.** A small handle keeps music controls close. Install the Now Playing shard for full-screen
  artwork and optional lyrics.
- **Follow a wash cycle or a delivery** with a badge that updates in place.
- **Answer the door.** Intercom 1.1.0 adds optional two-way video and a button you can connect to a Home Assistant
  automation.
- **Move a panel to another Wi-Fi network** where the device allows it, and protect settings with a PIN.

### Changed

- **Assist, calls, timers and alerts fill the screen in your home's colors.** The old Orb / Edge glow choice is gone.
- **Zoom now applies to Vitro too.** If you set a size for Home Assistant's own page, check it after updating. Clear it
  to go back to automatic sizing.
- **A long press can run the tap action** on ordinary Entities rows and on picture, gauge, weather, entity and sensor
  cards, as in Home Assistant. Set a `hold_action` if you want something else.

### Fixed

- **Setup and connections explain themselves.** Setup says why it can't reach Home Assistant, and the dashboard returns
  by itself after an outage.
- **Ready for Home Assistant 2027.1.** A view that uses its new card options opens in Home Assistant's own page until
  Vitro can draw them.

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
