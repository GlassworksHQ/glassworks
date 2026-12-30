# Aqara S1 Plus frame changelog

The S1's frame version: the parts of the panel Glassworks owns besides the app (the loader in its boot image,
the service scripts, the radio's files and the boot animation). It counts separately from the app's
version ([CHANGELOG.md](../../CHANGELOG.md)) and starts at 1.0.0, with Glassworks 1.0.0. A release is tagged
`frames/aqara-s1-plus/v<version>` and carries the signed frame bundle
([docs/releasing.md](../../docs/releasing.md#the-s1-frame-bundle)). Its section here is the release notes, and
its first line is what Home Assistant's Frame update card shows.

## [Unreleased]

## [1.1.6] - 2026-12-30

**Restarts finish a few seconds sooner, and computers you approve for ADB stay approved.**

On an S1 that doesn't have the newer signing keys yet, this update also refreshes the panel's boot image and restarts
the panel once more. The app downloads the official Magisk app for that first, and the panel checks what it wrote before
it restarts. Keep the panel powered until it's back. An S1 that already has the keys restarts once.

### Changed
- **The panel restarts a few seconds sooner.** Glassworks now lets go of the panel's storage when Android shuts down. On
  our test S1, one restart took about 11 seconds to reach the next start, down from about 13.5. (#4805)

### Fixed
- **Computers you approve for ADB in Manage stay approved.** On panels set up before Glassworks 1.1.5, Android's key
  folder could have the wrong permissions, so an approval could be lost after a restart. The frame agent now repairs
  the folder each time it starts and each time it saves an approval. (#2336)

## [1.1.5] - 2026-12-13

**Network ADB can be turned on from Manage → Security, for a time you choose.**

### Added
- **Network ADB, when you turn it on in Manage → Security.** The frame agent opens ADB on port 5556 only while key
  authentication is on, closes it when the time you picked runs out (also across a restart), and keeps it closed
  otherwise. Port 5555 stays blocked.

## [1.1.0] - 2026-12-10

**Post-quantum hybrid frame signing (requires Glassworks 1.1 app or later) and background AOT app compilation after updates.**

### Changed
- **Signed for post-quantum security. Needs the Glassworks 1.1 app or later.** Frame updates are now signed twice,
  with the current Ed25519 key and a post-quantum SLH-DSA key, so a later update can make the panel require both.
  Update the S1 app to 1.1 first, because older versions of the app can't install this frame update.
- **The S1 prepares the app's start path after each update.** About a minute after an app update installs, the frame
  compiles the code the app runs at start in the background at low priority so dashboards open faster on every start.

## [1.0.0] - 2026-12-01

**The first Aqara S1 Plus frame release: over-the-air frame updates from Home Assistant, full Aqara internet isolation, and Manage-approved USB debugging.**

**Upgrading from 0.4.x.** Check the *Radio helper* sensor in Home Assistant first—if it says the boot image needs
refreshing, run a full Kiln install once more. Otherwise, update the S1 app and its radio bundle installs the frame
loader over the air; from then on, Home Assistant's **Frame update** card installs this release and every future one.
Keep the backup `.zip` from your first Kiln install with the original Aqara boot partition.

### Added
- **Over-the-air frame loader and Home Assistant updates.** A small boot-image loader runs signed frame bundles from
  Home Assistant's **Frame update** card (or Device / Manage page), verifying signatures and falling back cleanly if
  needed.
- **Complete Aqara cloud isolation.** With **Block Aqara cloud** on (the default), all Aqara services and queued
  analytics stay blocked from the internet while Home Assistant works normally.
- **Authorized USB debugging from Manage.** ADB now checks each computer's key and lets Home Assistant admins approve
  or remove computers from the Manage page's **Security** tab.
