# lululemon Mirror frame changelog

The Mirror's frame version: the parts of the Mirror Glassworks owns besides the app, which is the legacy build of
Glassworks for generic Android ([its changelog](../generic-android/CHANGELOG.md)). Those parts are the changes Kiln
makes to the Glass Panes system image when it flashes the Mirror. The frame version counts separately from the
app's and starts at 1.0.0, with Glassworks 1.0.0. Kiln writes it into the image as `ro.glassworks.frame.version`.

A release is tagged `frames/lululemon-mirror/v<version>`. It's a notice with no files: a Mirror gets a new frame
version by flashing again with Kiln ([docs/releasing.md](../../docs/releasing.md#frame-releases)). Its section here
is the release notes, and its first line is what Home Assistant's Frame update card shows.

## [Unreleased]

## [1.1.0] - 2026-12-10

**Lemon Glass Panes 2AO v1.0.1226 base image and automatic microphone, camera, and location permission grants on first boot.**

### Changed
- **Kiln installs Lemon Glass Panes' newest Mirror image.** Glass Panes is now called Lemon Glass Panes, and Kiln uses
  the new name. Both Mirror options in Kiln now use its lemon glass panes 2AO v1.0.1226 release in place of image 3,
  and Kiln names that release on each option and on its download screen, so you can see which image goes on. As before,
  Kiln lets in only your browser over USB and leaves out the image's own app when it installs Glassworks. Takes a fresh
  flash with Kiln.

### Fixed
- **Microphone, camera, and location permissions are granted on first boot.** Kiln now retargets the image's default
  permission grants (`DefaultPermissionGrantPolicy` in `services.jar`) to Glassworks when replacing lululemon's
  software, so Android 6 grants microphone, camera, and location permissions (needed for Bluetooth proxy scanning) at
  boot even if Kiln's USB first-start step isn't completed afterward. Reconnecting an already-flashed Mirror to Kiln
  set-up also repairs any missing runtime grants. Takes a fresh flash with Kiln for the image change, or one USB
  set-up pass on an existing Mirror.

## [1.0.0] - 2026-12-01

**The first lululemon Mirror frame release: Glassworks built into Glass Panes image 3 for silent updates, with true-black screen sleep.**

**Upgrading.** A Mirror flashed before 1.0.0 shows an older frame version (or none). Home Assistant's **Frame update**
card offers 1.0.0 and directs you to flash the Mirror again with Kiln. The Glassworks app updates independently on its
own update card either way.

### Added
- **First stable Mirror frame.** Kiln flashes Glass Panes image 3 with Glassworks built in as a system app (for silent
  updates from Home Assistant), adds the Glassworks boot animation, trims unused apps, and replaces the image's default
  ADB key with your browser's own key.
- **True-black backlight sleep.** A small overlay lets the backlight reach zero when the screen sleeps—just like
  lululemon's stock software—while keeping the display visible whenever it's awake.
