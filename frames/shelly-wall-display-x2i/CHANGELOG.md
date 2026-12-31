# Changelog: Glassworks for Shelly Wall Display X2i

What changed in each release of Glassworks for the Shelly Wall Display X2i (`dev.glassworks.shelly_x2i`).

A version's section is the release notes of `shelly-wall-display-x2i-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.3.0-beta.2] - 2026-12-31

**Timers in every room, a second wake word, replies on any speaker, a screen that dims instead of turning off, and more of Home Assistant drawn by Vitro (beta).**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights since 1.3.0-beta.1. [Every
change](https://github.com/GlassworksHQ/glassworks/compare/shelly-wall-display-x2i-v1.3.0-beta.1...shelly-wall-display-x2i-v1.3.0-beta.2)
is on GitHub.

### Added

- **Sleep mode.** When nobody's there, the screen can turn off, dim to a brightness you choose, or stay on.
- **Timers in every room.** With the new Home Assistant blueprint, a voice timer shows on your other panels, and stopping
  it once stops it everywhere.
- **Two wake words, each with its own assistant.** Some slower panels stay at one for now.
- **Fewer false wake-ups.** With Next-generation voice on in Home Assistant's Labs, Home Assistant double-checks the wake
  word. The panel then also sends it the 1.5 seconds up to the wake word.
- **Hear the assistant's replies on any speaker** in Home Assistant.
- **More of Home Assistant in Vitro.** Calendar, To-do lists, Security and a player's media library open right on the
  panel.
- **Setup shows what each dashboard looks like** before you pick one.
- **Manage says why the screen came on or went off,** for the latest 10 times.

### Changed

- **A panel set to Default opens the dashboard you picked as default in Home Assistant.** With Vitro it always opened
  Overview before, so some panels show another dashboard after this update. You can pick a fixed one in the settings.
- **Pages open faster.** The panel prepares subviews and neighboring tabs while it rests.
- **Sliders, charts, More Info and the sidebar move more smoothly.**
- **The wake word stops a finished timer.**
- **Android's USB debugging prompt no longer covers the dashboard.** Approve a computer in Manage → Security.

### Fixed

- **Ready for Home Assistant 2027.1.** Vitro draws its new Energy charts with heat and fixed charges, timer bars and
  time pickers, and shows ready cards without waiting for the slow ones.
- **Open pages stay as they are while Home Assistant restarts,** and custom cards come back by themselves after a power
  cut.
- **Many cards look more like they do in Home Assistant,** above all button-card, Mushroom, Bubble Card, and dashboards
  in right-to-left languages.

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
