# Changelog: Glassworks for Dahua VTH5341G-W

What changed in each release of Glassworks for the Dahua VTH5341G-W (`dev.glassworks.dahua_vth5341g`).

A version's section is the release notes of `dahua-vth5341g-v<version>`. The first line of each version is what Home
Assistant shows on the update card.

## [Unreleased]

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
