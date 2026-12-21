# Updating and removing Glassworks

Glassworks does not update itself, and Home Assistant does not install updates for it. You update it the way you installed it.

## Updating

- **With adb:** download the newer `generic-android-v*` APK from [GitHub Releases](https://github.com/GlassworksHQ/glassworks/releases) and run `adb install -r <apk>`. Settings, the Home Assistant sign-in and your dashboard are kept.
- **With Obtainium:** it watches the GitHub releases and installs new versions for you. See [Install with Obtainium](../frames/generic-android/README.md#install-with-obtainium-android-10-no-computer).

An update must be signed with the same key as the installed app, so a release installs over a release. To move from a development build to a release build, uninstall the development build first; that clears its settings.

## Removing

1. If Glassworks is the device owner, release that first: see [Device owner](../frames/generic-android/README.md#device-owner).
2. If you turned on Glassworks as a device administrator, open Android's Settings, search for **Device admin apps**, and turn Glassworks off.
3. Uninstall it like any other app.

Removing Glassworks does not change Home Assistant. Delete the ESPHome device under **Settings -> Devices & services** if you no longer want it listed.