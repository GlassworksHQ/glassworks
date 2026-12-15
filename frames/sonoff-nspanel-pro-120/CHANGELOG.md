# Changelog: Glassworks for SONOFF NSPanel Pro 120

What changed in each release of Glassworks for the SONOFF NSPanel Pro 120 (`dev.glassworks.nspanel_pro_120`), for
people running one. The S1 app's changes live in the repo's [CHANGELOG.md](../../CHANGELOG.md), and the generic Android
app's changes live in [frames/generic-android/CHANGELOG.md](../generic-android/CHANGELOG.md).

A version's section is the release notes of `sonoff-nspanel-pro-120-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

### Fixed
- **Kiln Setup and Undo on stock 4.5.3 HOME activity:** recognize any valid activity under `com.eWeLinkControlPanel` (including `4.5.3`'s `com.coolkit.nspanelpro.ui.activity.MainActivity`) and resolve eWeLink's HOME component dynamically (`-p com.eWeLinkControlPanel`) when restoring the stock launcher.
- **Kiln fresh installs on 4-byte-aligned v0 boot images (including stock 4.5.3):** accept 1–3 trailing zero alignment bytes in `openBoot` (covering both Install and Undo), stage `glassworks_radio.sh` and `glassworks_serial_bridge` in the Kiln boot image so Zigbee coordinator mode works right out of the box (with a graceful contract v1 fallback if absent), and accept any positive agent contract version during Setup.
- **Idle screen-off and approach wake:** Inverted the STK3A5x proximity sensor polarity (`0.0` = far, `1.0` = near) so resting readings no longer keep the screen awake or wake it when walking away.

## [0.3.0] - 2026-12-14

**USB and Network ADB can be managed from Manage → Security.**

### Added
- **Approve or remove ADB computers from Manage → Security,** over USB or, once you turn it on, over the network on
  port 5556 (off by default, for a time you choose or until you turn it off; Home Assistant admins only). It needs
  frame 0.3.0, which is out; until the panel has it, the card says *Update needed*.
- **Manage's diagnostics include the frame agent's ADB and radio state,** and Manage's Log names Radio and Time zone
  entries.

### Changed
- **Vitro gets the improvements from Glassworks 1.1.5:** it follows your Home Assistant theme, and draws the sidebar,
  the dashboard title, tabs and menus, and more of History, Activity and More Info natively.

## [0.2.0] - 2026-12-12

First alpha release for the SONOFF NSPanel Pro 120, adding Zigbee coordinator mode over TCP and fixing idle screen-off.

### Added
- **Zigbee coordinator mode (TCP):** Exposes the NSPanel Pro 120's on-board EFR32MG21 radio to Home Assistant ZHA (`socket://<panel-ip>:6638`) behind the agent's radio firewall, automatically backing up SONOFF's Zigbee network over loopback before opening beyond localhost.

### Fixed
- **Idle screen-off:** Lowered the STK3A5x proximity threshold to `0.5 cm` so its binary `0.0` / `1.0` readings no longer keep the screen awake indefinitely.
