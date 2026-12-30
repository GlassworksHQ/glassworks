# lululemon Studio Mirror 1.1 frame changelog

The lululemon Studio Mirror 1.1's frame version covers the parts of the panel Glassworks owns outside the app: the
shared frame agent and scripts, this frame's first boot, Android 10 framework-res RRO, and the 1080×1920 boot
animation. It counts separately from the generic Android app's version. A release is tagged
`frames/lululemon-mirror-1.1/v<version>` and carries a hybrid-signed frame bundle
([docs/releasing.md](../../docs/releasing.md)). Its section here is the release notes, and its first line is what Home
Assistant's Frame update card shows. Boot images from frame 0.1.0 on carry the verifier and keyring that install it.

## [Unreleased]

## [1.1.9] - 2026-12-30

**Computers you approve for ADB in Manage are now also saved where the Mirror's own ADB service looks for them.**

### Fixed
- **Approved computers are saved in the right place.** The Mirror kept refusing computers you had approved in Manage, after
  a reconnect or a restart. Its ADB service only looks in one place for allowed computers, and approvals never got there.
  Now they do, including the ones you approved before this update. This is new, and so far we've only tried it on a
  simulated Mirror. If your computer is still refused, please tell us.
- **Mirror's own factory key no longer lets a computer in** while the ADB key check is on. On a Mirror where you removed
  the installer's computer in Manage, that starts about when the dashboard appears after a restart. Running Kiln again
  covers those first moments too.

### Changed
- **To allow a removed computer again, use Manage → Security.** Removing one keeps it from connecting again. A connection
  that's already open stays until you disconnect it. Removing the computer you installed from with Kiln is different: it
  ends every open ADB connection.

## [1.1.8] - 2026-12-30

**Glassworks lets go of the Mirror's storage before a restart, and its startup text shows in every language.**

### Changed
- **Restarts should be faster.** On the Shelly Wall Display XL, the same change cut about 4 seconds from shutting down.
  We haven't measured it on the Mirror yet. (#4805)
- **The frame agent also checks Android's ADB key folder** each time it starts and each time it saves an approval, and
  repairs its permissions if they're wrong. (#2336)

### Fixed
- **"Glassworks is starting…" now shows in every language.** Mirrors set to a language other than English still showed
  Android's own text. It changes from the second restart after this update. (#3329)

## [1.1.7] - 2026-12-15

**Stops stock `co.mirror.elevator` from crash-looping after Glassworks disables it, eliminating idle `logd` CPU burn on Mirror 1.1.**

### Fixed
- **Stops `co.mirror.elevator` from crash-looping after Glassworks disables it:** stages a reversible Magisk systemless whiteout (`glassworks_mirror11_debloat`) over `/vendor/priv-app/co.mirror.elevator/` so Android 10 no longer restarts the persistent stock package ~13–14 times a second or burns CPU in `logd`. Exposes `sys.glassworks.debloat.status` (`hidden`, `hidden after a restart`, or `off`) and supports `persist.glassworks.mirror_elevator=keep` as a live opt-out.

## [1.1.6] - 2026-12-13

**Fixes SELinux access to `/data/glassworks-pub` on Mirror 1.1 so Manage → Security ADB keys, Network ADB, and Bluetooth MAC work under SELinux Enforcing.**

### Fixed
- **App access to `/data/glassworks-pub` on SELinux Enforcing Android 10:** labels `/data/glassworks-pub` and every published state file (`adb-asking`, `adb-keys`, `adb-result`, `adb-net`, `bluetooth-address`, `frame-bundle`) as `u:object_r:system_file:s0` on write and at agent start, fixing `avc: denied { open }` when Glassworks reads Manage → Security ADB state.

## [1.1.5] - 2026-12-13

**The first frame update for the lululemon Studio Mirror 1.1 (alpha), with Network ADB from Manage → Security.**

### Added
- **The Mirror 1.1's frame can now be updated from Home Assistant's Frame update card,** like the other rooted
  panels. Boot images from frame 0.1.0 on verify and install it.
- **The frame agent handles USB and Network ADB approvals from Manage → Security,** and covers Android's USB
  debugging prompt, which the Mirror's display can't answer by touch.
- **Network ADB, when you turn it on.** The agent opens ADB on port 5556 only while key authentication is on,
  closes it when the time you picked runs out (also across a restart), and keeps it closed otherwise.
