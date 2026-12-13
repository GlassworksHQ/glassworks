# Photos

Photos is a screensaver shard for Glassworks on Android 8 and later. It shows one folder of photos with an optional clock. It has no native libraries and opens no browser.

## Set it up

1. Build and sign the shard as in [Writing a shard](../../docs/shards-authoring.md). Install it and turn it on.
2. Under **Shards → Photos**, choose **This panel** or **Home Assistant**. Enter a relative folder such as `Trips/Coast`. Leave it blank to use the top level. Photos reads JPEG, PNG and WebP files directly in that folder, in name order.
3. Choose the time between pictures (10 seconds to 10 minutes) and whether to show the clock.
4. Under **Screen**, select **Photos** as the screensaver. The default is **None**. The screensaver starts after a minute unless you change the delay. If you also set a time to turn off the screen, make it longer than this delay. The screensaver never keeps the screen awake.

### This panel

Use the app’s external **Pictures** folder, usually `Android/data/<application-id>/files/Pictures`. This works without access to your camera roll. With a development panel connected, for example, you can put photos in the generic Android app’s folder with

```sh
adb push Trips /sdcard/Android/data/dev.glassworks.generic_android/files/Pictures/
```

Keep a separate copy of your photos. Android can delete app-specific files when you uninstall the app.

### Home Assistant

Use a folder in **My media** on the Home Assistant the panel is signed in to. The panel needs read access. No extra integration or admin token is needed. Core browses that folder and copies a single image at a time, up to 20 MiB. It refuses redirects and keeps the sign-in inside Core. The shard discards its temporary file after decoding.

## How it works

The host calls the factory only while the panel is idle. Touch, presence, voice, a timer, a notification or another shard overlay dismisses it. The shard stops its clock and worker when hidden. It reads image dimensions before decoding, limits decoded pixels to the screen area or two megapixels, whichever is smaller, and rotates and crops while drawing. Only the current photo and its replacement need decoded pixels.

Direct Immich album support is a follow-up. It would need a separate sign-in and album selection.
