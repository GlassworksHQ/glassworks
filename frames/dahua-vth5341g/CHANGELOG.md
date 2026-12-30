# Changelog: Glassworks for Dahua VTH5341G-W

What changed in each release of Glassworks for the Dahua VTH5341G-W (`dev.glassworks.dahua_vth5341g`).

A version's section is the release notes of `dahua-vth5341g-v<version>`. The first line of each version is what Home
Assistant shows on the update card.

## [Unreleased]

## [1.3.0-beta.1] - 2026-12-29

**Control lights over your photos, zoom into your energy use, manage several panels from one browser, and see more cards drawn right by Vitro (beta).**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights. [Every change since
1.2.0](https://github.com/GlassworksHQ/glassworks/compare/dahua-vth5341g-v1.2.0...dahua-vth5341g-v1.3.0-beta.1) is on
GitHub.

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

**First beta release of Glassworks for the Dahua VTH5341G-W.**

Turn the 10-inch PoE + Wi-Fi Dahua `DHI-VTH5341G-W` intercom monitor into an open Home Assistant wall panel over
Micro-USB via PX30 MaskROM without touching U-Boot or `/system`—with native PoE Ethernet, wired I/O entities, Assist
voice, Sendspin/AirPlay audio, Vitro (beta), browser Kiln installation, and zero-tweezer software Undo back to stock
Dahua software.

### Added

- **Initial beta release for the Dahua `DHI-VTH5341G-W`:** 64-bit `arm64-v8a` app compiled with `speed-profile`, native
  PoE Ethernet + 2.4 GHz Wi-Fi support, wired I/O pane exposing 2 outputs (`relay_1`, `relay_2`), 8 dry-contact alarm
  inputs (`alarm_input_1`–`alarm_input_8`), and tamper sensor (`tamper`), plus root frame agent integration.
