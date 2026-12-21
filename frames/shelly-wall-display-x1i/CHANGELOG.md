# Changelog: Glassworks for Shelly Wall Display X1i

What changed in each release of Glassworks for the Shelly Wall Display X1i (`dev.glassworks.shelly_x1i`).

A version's section is the release notes of `shelly-wall-display-x1i-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.2.0-beta.1] - 2026-12-21

**Beta of Glassworks 1.2: official Photos and Intercom shards, draft translations, faster Vitro with RTL support, and custom wake words.**

### Added
- **Shards (beta) with official Photos and Intercom.** Install add-ons from the panel's Shards page or Manage, including the official Photos screensaver (`1.1.0`) and Intercom (`1.0.0`, beta).
- **Draft translations and custom microWakeWord manifest URLs on Manage.**

### Changed
- **Faster Vitro with RTL layout support and shared 1.2 fixes.** See the [repo changelog](../../CHANGELOG.md) for the full shared 1.2 beta notes. Frame updates stay on their own release track.

## [0.1.0] - 2026-12-20

**First alpha release of Glassworks for the Shelly Wall Display X1i.**

Turn the Shelly Wall Display X1i (`Cally`) into an open Home Assistant wall panel over USB without opening the
case—with local hardware control, Assist voice, Sendspin/AirPlay audio, browser Kiln installation, and one-click Undo
back to stock Shelly software.

### Added
- **Initial alpha support for the Shelly Wall Display X1i (`Cally`).** Full-screen Home Assistant dashboard (GeckoView
  and beta Vitro), ESPHome native API with Improv BLE setup, Assist voice, Sendspin/AirPlay audio, Bluetooth proxy,
  notifications, active-high mains relay pane with wired SW input, STK3A5x proximity wake and ambient light
  auto-brightness, hardened USB ADB, upright 720×720 boot branding, compact square setup UI, and browser Kiln install
  with Undo.
