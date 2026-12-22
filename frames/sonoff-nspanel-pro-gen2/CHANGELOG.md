# Changelog: Glassworks for SONOFF NSPanel Pro (Gen 2)

What changed in each release of Glassworks for the SONOFF NSPanel Pro (Gen 2) (`dev.glassworks.nspanel_pro_gen2`).

A version's section is the release notes of `sonoff-nspanel-pro-gen2-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.1.10] - 2026-12-22

**First alpha release of Glassworks for the SONOFF NSPanel Pro (Gen 2).**

Turn the SONOFF NSPanel Pro (Gen 2) (`ns_relay_4.7.0`, Android 11) into an open Home Assistant wall panel over USB
with dual built-in mains relays, an on-board EFR32MG24 Zigbee and Thread radio, Assist voice, Sendspin/AirPlay audio,
browser Kiln installation, and one-click Undo back to eWeLink.

### Added
- **Initial alpha support for the SONOFF NSPanel Pro (Gen 2).** Full-screen Home Assistant dashboard (GeckoView and
  beta Vitro), ESPHome native API with Improv BLE setup, Assist voice, Sendspin/AirPlay audio, Bluetooth proxy,
  notifications, two built-in mains relays (`/sys/class/st_relay/relay1..2`), EFR32MG24 Zigbee coordinator over TCP
  (port 6638) with per-IP firewall, Zigbee router, Thread border router and Thread router modes, STK3A5x proximity
  wake and ambient light auto-brightness, hardened USB ADB, upright 480×480 boot branding, compact square setup UI,
  and browser Kiln install with Undo.
