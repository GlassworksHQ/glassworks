# lululemon Studio Mirror 1.1 frame changelog

The lululemon Studio Mirror 1.1's frame version covers the parts of the mirror Glassworks owns outside the app: the
shared frame agent and scripts, the Android 10 runtime resource overlay (`hotspot-name`), and the 1080×1920 boot
animation. It counts separately from the `:generic-android` app version. A release is tagged
`frames/lululemon-mirror-1.1/v<version>` and carries a hybrid-signed frame bundle
([docs/releasing.md](../../docs/releasing.md)).

## [Unreleased]

- **Initial Mirror 1.1 frame agent and branding.** Magisk `u:r:magisk:s0` services for stock Android 10
  (`user/release-keys`, SELinux Enforcing), 1080×1920 portrait boot animation, Android 10 `hotspot-name` RRO, and
  hybrid-signed bundle verification (`frame-agent/glassworks_bundle.keys`).
