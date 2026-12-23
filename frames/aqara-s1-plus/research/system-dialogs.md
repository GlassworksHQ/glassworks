---
topic: display
evidence: verified
---

# System dialogs: why are the "Allow" and "Deny" buttons invisible?

**Status (2026-12-23): working.** Aqara's firmware makes Android's accent color white, and Android writes its dialogs'
buttons in that color on white. The app now picks one of Android's own accent colors, which the firmware still has.

Device: Aqara Panel Hub S1 Plus, Android 10. Tools: adb, aapt2.

## Question

On the S1 Plus, the buttons of Android's dialogs can't be seen until they are pressed. That hides which button allows a
permission, or this computer's debugging key, and which one refuses it.

## How we got here

The dialogs are Android's, not ours, so their colors come from the system theme. Night mode was off and no theme was
picked in the settings, which left the firmware's resource overlays.

## What we tried

1. **Read the overlays** (2026-12-23, verified)
   ```
   $ adb shell dumpsys overlay com.softwinner.theme.color
     mTargetPackageName.....: android
     mState.................: STATE_ENABLED_STATIC
     mIsStatic..............: true
     mCategory..............: android.theme.customization.accent_color
   $ aapt2 dump resources AwAccentColorOverlay.apk
     color/accent_device_default_dark   #ffffffff
     color/accent_device_default_light  #ffffffff
   ```
   `/product/overlay/AwAccentColor` makes the accent color white on light screens too. It is static, so it can't be
   switched off with `cmd overlay`.
2. **Traced the buttons to that color** (2026-12-23, read). `Theme.DeviceDefault.Light.Dialog.Alert` sets `colorAccent`
   to `accent_device_default_light`, and `btn_colored_borderless_text_material`, the buttons' text color, is
   `?attr/colorAccent`.
3. **Picked one of Android's accent colors** (2026-12-23, verified). The firmware still has Android's own, disabled, and
   its SystemUI has the `ThemeOverlayController` that applies the one a setting names.
   ```
   $ adb shell settings put secure theme_customization_overlay_packages \
       '{"android.theme.customization.accent_color":"com.android.theme.color.space"}'
   D ThemeOverlayController: updateThemeOverlays: {"android.theme.customization.accent_color":"com.android.theme.color.space"}
   $ adb shell dumpsys overlay com.android.theme.color.space
     mState.................: STATE_ENABLED
   ```
   At once, without root or a restart, the package installer's dialog showed its two buttons in blue-gray. The
   notification shade and Aqara's settings app looked the same as before. The app's process kept running, but its
   screen was made again, so the dashboard loaded once more.

## Result

`DialogColors` writes that setting when the app's service starts, only while the accent color is white, no theme is
picked and the color is installed. It needs `WRITE_SECURE_SETTINGS`, which Kiln and `tools/install.sh` grant.

"Space" is `#47618a` on light screens, 6.3:1 on white, and `#99accc` on dark ones.

## How to reproduce

Open a dialog without changing anything, and leave it with Back:

```sh
adb shell am start -a android.intent.action.DELETE -d package:com.android.theme.color.cinnamon
```

The setting is stored on the panel. To undo it: `adb shell settings delete secure theme_customization_overlay_packages`.
The app sets it again at its next start.

## Open questions

- The permission dialog and "Allow USB debugging?" were traced in their resources, not opened with the new color.
- The setting was written over adb. The app's own write is covered by unit tests, not yet by a run on a panel.
