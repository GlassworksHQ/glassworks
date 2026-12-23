---
topic: display
evidence: verified
---

# System dialogs: why are the "Allow" and "Deny" buttons invisible?

**Status (2026-12-23): working.** Aqara's static overlay `com.softwinner.theme.color` (`/product/overlay/AwAccentColor`)
sets Android's accent color to `#ffffffff` on light screens too, and Android writes its dialogs' buttons in that color.

Device: Aqara Panel Hub S1 Plus, Android 10. Tools: adb, aapt2.

A static overlay can't be switched off with `cmd overlay`, but the firmware still has Android's own accent colors, and its
SystemUI applies the one this setting names (verified, over adb):

```sh
adb shell settings get secure theme_customization_overlay_packages   # note this value; null means not set
adb shell settings put secure theme_customization_overlay_packages \
  '{"android.theme.customization.accent_color":"com.android.theme.color.space"}'
adb shell am start -a android.intent.action.DELETE -d package:com.android.theme.color.cinnamon   # look, then press Back
```

To undo it, `settings put` the value you noted, or if it was `null`:
`adb shell settings delete secure theme_customization_overlay_packages`. While the setting is empty and the accent is white,
the app writes "Space" again the next time its service starts, if it has `WRITE_SECURE_SETTINGS`. To keep it empty, remove the
app or revoke that permission first.

The dialog's buttons turned blue-gray (`#47618a`, 6.3:1 on white) at once. The notification shade and Aqara's settings app
looked the same. The dashboard loaded once more. The app's `DialogColors` writes the same setting at its start.

**Not tested:** the app's own write on a panel, and the permission and "Allow USB debugging?" dialogs with the new color
(read: their themes use the same accent color).
