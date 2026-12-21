# Changelog: Glassworks for SONOFF NSPanel Pro 120

What changed in each release of Glassworks for the SONOFF NSPanel Pro 120 (`dev.glassworks.nspanel_pro_120`), for
people running one. The S1 app's changes live in the repo's [CHANGELOG.md](../../CHANGELOG.md), and the generic Android
app's changes live in [frames/generic-android/CHANGELOG.md](../generic-android/CHANGELOG.md).

A version's section is the release notes of `sonoff-nspanel-pro-120-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.2.0-beta.1] - 2026-12-21

**Beta of Glassworks 1.2: official Photos and Intercom shards, draft translations, faster Vitro with RTL support, and custom wake words.**

### Added
- **Shards (beta) with official Photos and Intercom.** Install add-ons from the panel's Shards page or Manage, including the official Photos screensaver (`1.1.0`) and Intercom (`1.0.0`, beta).
- **Draft translations, Vitro (Beta) setup choice, and custom microWakeWord manifest URLs on Manage.**

### Changed
- **Faster Vitro with RTL layout support and shared 1.2 fixes.** See the [repo changelog](../../CHANGELOG.md) for the full shared 1.2 beta notes. Frame updates stay on their own release track.

## [0.5.1] - 2026-12-16

**Radio role switches finish, the Thread join link opens, and Settings and setup fit the portrait screen.**

### Fixed
- **Fresh Kiln installs include frame 0.5.0 and skip the extra frame update.** On stock 4.x with SONOFF’s rollback firmware, you can try the Zigbee and Thread roles right away.
- **Glassworks is the home screen again after a crash,** and no longer fails to start when Android 8.1 is slow to start its service. (#2767)
- **Switching radio roles no longer stalls,** UART checks are faster, and SONOFF’s competing Zigbee services pause while Glassworks is the home screen. (#2772)
- **Radio setup and Settings show full Zigbee and Thread role names on narrow screens.** Roles move to separate rows when a label needs more room. (#2769)
- **The Thread join link opens on the panel and fits the portrait screen.** All five radio roles appear as soon as the frame agent starts, and Setup keeps Off even before it’s ready. (#2829)
- **The Radio page asks for your Zigbee backup only when a switch needs it,** shows a switch as starting until it really starts, and keeps the role you tapped selected while it asks. (#2830)
- **Settings questions are centered, and setup, Settings, radio instructions and notification buttons fit the portrait screen.** Radio cards stack their buttons when they don’t fit in one row. (#2829, #2830, #2844)

## [0.5.0] - 2026-12-15

**Choose experimental Zigbee or Thread roles in Settings or Home Assistant, plus a larger connecting screen and roomier Settings.**

### Added
- **Choose Zigbee or Thread in Settings or Home Assistant.** The new frame bundle on stock 4.x with SONOFF’s rollback GBL adds experimental Zigbee repeater, Thread border router and Thread repeater roles.

### Changed
- **The connecting screen has a larger logo and status line.** Settings opens one page at a time so labels and values have more room.
- **Switching Screen mode to Always in Home Assistant wakes the panel and keeps it awake.** You can still turn the screen off explicitly.

### Fixed
- **Kiln Setup asks the frame agent to save your time zone on Android 8.1.** The setup log warns you if the panel rejects the request. Fresh installs report frame 0.3.0 so they skip the redundant update.

## [0.4.0] - 2026-12-15

**Fixes idle screen-off and approach wake, plus full stock 4.5.3 install support in Kiln.**

### Fixed
- **Idle screen-off and approach wake:** Inverted the STK3A5x proximity sensor polarity (`0.0` = far, `1.0` = near) so
  resting readings no longer keep the screen awake or wake it when walking away.
- **Stock 4.5.3 installs and Undo in Kiln:** Accepted 1–3 trailing zero alignment bytes on v0 boot ramdisks, staged
  `glassworks_radio.sh` and `glassworks_serial_bridge` directly in the Kiln boot image so Zigbee coordinator mode works
  out of the box, and resolved eWeLink's HOME activity dynamically (`com.eWeLinkControlPanel`) across both `3.7.0` and
  `4.5.3`.

### Changed
- **Vitro camera More Info:** Matches Home Assistant's camera stream details sheet, supports two-way audio talk, and
  preserves fullscreen mode.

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
