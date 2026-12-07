# Changelog: Glassworks for Shelly Wall Display XL

What changed in each release of Glassworks for the Shelly Wall Display XL (`dev.glassworks.shelly_xl`), for people
running one. The S1 app's changes live in the repo's [CHANGELOG.md](../../CHANGELOG.md), and the generic Android app's
changes live in [frames/generic-android/CHANGELOG.md](../generic-android/CHANGELOG.md).

A version's section is the release notes of `shelly-wall-display-xl-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

### Fixed
- **Shelly Wall Display XL panels upgraded from Shelly `2.8.5` now finish clearing Stargate's Device Owner and recover Glassworks' device admin automatically.** Before, re-flashing or updating a panel where Glassworks was already installed could leave Stargate's leftover owner placeholders behind and silently leave Glassworks without Device Owner or active admin (`admin=false`), keeping the screen from turning off. Comes with Kiln and the next frame update (panels on pre-`#1593` boot images taking this over the air need one extra restart after the frame update to complete the handoff).

## [1.0.9] - 2026-12-07

### Added
- **Vitro: an experimental native dashboard renderer, in Settings → Labs.** Vitro draws your Home Assistant
  dashboards with the panel's own views instead of a browser, as in the S1 and generic Android apps. It's off by
  default. Whatever it can't draw the way Home Assistant does falls back to the web engine, and if the app keeps
  crashing with Vitro on, it turns Vitro off by itself and says why. See [Try Vitro](../../docs/vitro.md).
- **The panel can be an AirPlay speaker.** Turn on **AirPlay** under **Settings → Panes → Music**, or with the new
  **AirPlay** switch in Home Assistant (enable the entity first), and iPhones, iPads and Macs list the panel in their AirPlay menu. It's off by
  default. Whichever starts playing last has the speaker: while AirPlay plays, the Music Assistant player goes quiet
  and stays in sync with its group, and the other way round. AirPlay 1 for now; see the [AirPlay guide](../../docs/airplay.md).

### Changed
- **A new Music switch covers the whole Music pane.** Home Assistant's **Music Assistant player (Sendspin)** switch
  is now called **Sendspin**, and still turns the Music Assistant player on and off. A new **Music** switch turns the
  whole Music pane on and off, AirPlay included. The status sensor is now called **Sendspin status**. Both keep their
  entity IDs, so automations and dashboards keep working.

### Fixed
- **Kiln now installs cleanly on Shelly Wall Display XL panels running Shelly firmware `2.8.5` (`20261108-215335`) and newer.** Shelly `2.8.5` writes `/data/system/device_owner_2.xml` to claim Android Device Owner for `cloud.shelly.stargate`, which caused Android to protect Stargate from `pm disable-user`, leaving Stargate running and turning USB ADB off mid-install. Glassworks' boot loader now clears Shelly's Device Owner files at `post-fs-data` (never touching Glassworks' own owner) so first-boot disables Stargate cleanly and Glassworks claims Device Owner without manual steps. Comes with Kiln's boot patch.
- **Kiln Undo no longer wipes `/data` via `misc` on the Shelly Wall Display XL.** Real-panel testing showed that
  Android's `recovery --wipe_data` deletes Shelly's `shellyCloudDeviceKey` in `/data`, leaving Shelly's launcher stuck
  on a `ShellyProvisioning` error. Kiln now restores stock `boot` and U-Boot without touching `misc`, leaving Shelly's
  own in-app Factory reset to clear user settings safely. Comes with Kiln; the panel needs no update.
- **Kiln now installs Glassworks on the Shelly Wall Display XL from the latest GitHub release.** Before, clicking **Install Glassworks** at **Set up → App** failed with `installer file xl-apk is not in the manifest`. Comes with Kiln; the panel needs no update.

## [0.2.0] - 2026-12-03

**Over-the-air frame updates with post-quantum hybrid signing, first-install overlays in Kiln, and factory-reset Undo.**

### Added
- **Over-the-air frame updates.** Kiln now installs the hybrid bundle verifier and keyring in the boot image, and the
  app installs signed frame updates from Home Assistant's **Frame update** card without re-running Kiln. Panels
  installed before this release need one fresh Kiln boot patch to pick up the verifier.
- **System overlays staged in Kiln.** Fresh Kiln installs now bake the `hotspot-name` and `boot-strings` resource
  overlays into the boot image so they activate automatically on the next restart without waiting for a frame bundle.
- **Configurable screen rotation.** Manage now lets you choose the display orientation when mounting the panel in a
  non-default orientation.

### Changed
- **Undo can factory-reset the panel for you.** Kiln's Undo now starts on **Keep your settings**, which brings back
  Shelly's launcher with your Wi-Fi and settings. **Reset to Shelly factory settings** first brings back Shelly's
  launcher and removes Glassworks when Android is running, then restores the original software and has the panel erase
  itself on its next start, so it comes back to Shelly's first-run setup with nothing to do on the screen. Before, it
  asked you to reset from Shelly's settings, which the install had turned off. Comes with Kiln; the panel needs no
  update.
- **Device settings link moved to the Device tab.** Android's system settings shortcut now lives on the Device tab in
  Manage alongside other device controls.

## [0.1.0] - 2026-12-01

**First beta release of Glassworks for the Shelly Wall Display XL.**

Turn the Shelly Wall Display XL into an open Home Assistant wall panel over USB without opening the case—with full
local hardware control, Assist voice, Sendspin audio, browser Kiln installation, and one-click Undo back to stock
Shelly software.

### Added
- **Full-screen Home Assistant dashboard and native ESPHome device.** Runs your Home Assistant dashboard on GeckoView
  with Noise-encrypted ESPHome entities, radar presence wake, ambient light sensing, and browser Manage.
- **Relay, wall switch, and bezel button pane (on by default).** Controls the latching mains relay, reports the wired
  wall switch input with an optional local link toggle, and exposes all four physical bezel buttons and their LEDs—each
  button configurable as a Home Assistant event button, a stateful switch, or a local relay toggle.
- **On-board climate and hardware sensors.** Exposes the built-in CHT8305 room temperature and humidity sensors alongside
  RK3566 SoC temperature diagnostics.
- **Hardened USB ADB and silent updates.** Closes stock firmware's unauthenticated network ADB (port 5555), enforces
  RSA key authentication (`ro.adb.secure=1`), lets you manage approved USB computers in Manage → Security, and installs
  app updates silently from Home Assistant.
- **Glassworks boot splash and animation.** Replaces the Rockchip RSCE bootloader splash and binds a 1280 × 800
  Glassworks boot animation without touching `/system` or `/odm`.
