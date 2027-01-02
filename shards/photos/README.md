<p align="center">
  <a href="https://www.glassworks.dev/shards/photos">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-shard-photos-on-dark.svg">
      <img alt="Photos, a Glassworks shard" src="https://www.glassworks.dev/brand/banner-shard-photos-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Photos</h1>

<p align="center">
  <b>Your photos and Immich videos as the panel's screensaver, with a clock and a night mode</b>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/shards">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-shard-on-dark.svg">
      <img alt="Glassworks Shard" src="https://www.glassworks.dev/brand/badge-shard-on-light.svg" height="30">
    </picture>
  </a>
  <a href="../../LICENSE">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-license-mit-on-dark.svg">
      <img alt="License: MIT" src="https://www.glassworks.dev/brand/badge-license-mit-on-light.svg" height="30">
    </picture>
  </a>
</p>

---

Photos is a screensaver shard for Glassworks on Android 8 and later. It shows photos from **Home Assistant's My media**
or an **Immich** album, with an optional clock, or just a large clock on a black screen. Your own dashboard cards can sit
[on top of the photos](#your-dashboard-over-the-photos). It has no native libraries and opens no browser.

## Set it up

1. Open **Shards** in the panel's settings or in Manage, and choose **Install and enable** for Photos. Glassworks restarts to run it. In the Google Play version Photos is already in the app: just turn it on. (To install a copy you built yourself, see [Writing a shard](../../docs/shards-authoring.md#install).)
2. Under **Shards → Photos**, choose the source: **Home Assistant (My media)**, the default, **Immich**, or **No photos, just a clock**. Set it up as below. The **Screensaver** row at the top says whether Photos is in use, and opens the **Screen** page for step 4.
3. Choose the time between pictures (10 seconds to 10 minutes) and whether to show the clock. Without photos there's neither to set.
4. Under **Screen**, select **Photos** as the screensaver. The default is **None**. The screensaver starts after one minute unless you change the delay. If the screen turns off when idle, it turns off on time even with the screensaver up, so make that time longer than the delay (Settings says when it isn't). If the screen wakes when someone's near, **When someone walks up** decides what they find: the dashboard, or the screensaver until they touch it. The screensaver never keeps the screen awake.

### Your dashboard over the photos

![The weather, a family calendar and the music over a photo, with the clock at the bottom left](https://github.com/user-attachments/assets/41fa7162-32af-4d7f-9f5d-69e9f470f98e)

Show the weather, the family calendar, what's playing or a few buttons over your photos, from any source below. You pick a view of your own Home Assistant dashboard, and a button on it works with one tap while the photos stay up.

1. In Home Assistant, make a view with the two or three cards you want to see.
2. On the panel or in Manage, open **Screen** and choose it under **Dashboard over the screensaver**.
3. Choose where it sits and how wide it is.

It needs Glassworks 1.3 or later with Vitro on, and Vitro has to be able to draw every card in the view. Glassworks draws it, so Photos never sees what's on it. [More about the view](../../docs/vitro.md#show-a-dashboard-view-over-the-screensaver), such as which buttons work from here.

### Home Assistant (My media)

Enter a folder ID such as `media-source://media_source/local/Trips`, or just `Trips` for a folder in **My media**. Leave it blank for the top level of **My media**. Use a source that lists its images directly under the folder ID and serves them from the panel’s own Home Assistant. The panel needs read access. No extra integration or admin token is needed.

Core lists titles and temporary IDs, then copies a single image at a time, up to 20 MiB. It allows 12 list or fetch calls a minute. Core refuses redirects and keeps the sign-in and download URLs private. Photos downsamples the image and discards its temporary file.

### Immich

Photos works with Immich 2.0.0 and later.

1. **Make an API key in Immich:** **Account Settings → API Keys → New API Key**. Give it only these permissions:
   - `album.read`, for the list of albums;
   - `asset.read`, for the photos and videos in an album;
   - `asset.view`, for each image's preview, and for videos.
2. **Enter the address** of your Immich server, as you open it in a browser:
   - `https://photos.example.com` works anywhere, with or without a trailing `/` or `/api`, and with a port or a path
     if Immich is behind a reverse proxy;
   - `http://` works only for a server on your local network: a `.local` name such as `http://immich.local:2283`,
     or a private address. The settings then say that the key travels unencrypted on your local network.
3. **Enter the API key.** The panel keeps it sealed in the shard's secrets. It's write-only: neither the panel nor Manage
   shows it again, it isn't logged, and Manage's API can't change it.
4. **Choose an album.** Once the address and key work, the settings say "Connected to Immich" with its version, and the
   **Album** list shows the albums the key's account can see.

Photos is light on the panel. It lists the album at most every 15 minutes, and sooner only while the album is empty.
It fetches one image at a time and makes no more than 12 calls to Immich a minute, plus the few a video can need while
it plays. It downloads only Immich's **preview** of each photo, the JPEG Immich resizes on the server, never the
original, and caps each at 20 MiB. It follows no redirects.

#### Videos

Turn on **Play videos** to mix the album's videos in with its photos, in the album's order. It's off to start with, and
videos are skipped then.

- A video plays without sound, fills the screen and is cropped as photos are. After 30 seconds, or sooner if it ends, the
  next picture comes. The clock, night mode and a dashboard view stay on top.
- Photos plays the copy Immich makes for browsers, and reads it from the server as it plays. Nothing is saved on the panel.
- If the panel can't play a video, or its server is too slow, you see a still from it instead. That includes videos
  larger than 1920×1080 that Immich hasn't converted. To get smaller copies, open **Administration → Settings → Video
  Transcoding** in Immich.
- The API key needs nothing new.

### No photos, just a clock

A large clock and the date, in the middle of a black screen: for a bedside panel, or anyone who wants a clock without
pictures. It loads nothing and draws once a minute. The time is in 12 or 24 hours, as Android or the panel's language
has it. How bright the screen is stays with the panel's **Screen** settings.

If you also show a dashboard view over the screensaver, a tall one can cover part of the clock.

### Night mode

**Screensaver night mode** dims the photos and gives the clock warm, dim digits, so the panel doesn't light up a bedroom.
It's off to start with and works with every source. It changes only the colors of Photos' own screen: a dashboard view
over the screensaver looks the same, and brightness stays with the panel's **Screen** settings.

There are two ways to turn it on by itself, and you can use both:

- **By the light in the room.** With **Turn on in a dark room**, Photos uses the panel's latest light reading when it
  opens. On older panels or while there's no reading, it waits for Android's light sensor. After the first reading,
  night mode comes on after ten seconds of darkness and goes off two seconds after a lamp or the sun is back.
  The setting shows only on panels with a light sensor.
- **From Home Assistant.** Night mode is a switch there, called **Screensaver night mode** on the panel's device page, so
  any automation can turn it on: at a set time, at sunset, or when everyone is in bed. While the switch is on, night mode
  stays on, however light the room is. The panel has no schedule of its own.

For Home Assistant, the easiest way is the
[Panel night mode blueprint](../../docs/blueprints.md#panel-night-mode), which can also limit the screen's brightness at
night. For a clock that stays on all night, leave out the panel's **Idle timeout** there and set its **Screen mode** to
`always`: once the screen turns off, there's no screensaver to see.

## How it works

The host calls the factory only while the panel is idle. Touch, presence (unless **When someone walks up** keeps it), voice, a timer, a notification or another shard overlay dismisses it. The shard stops its clock, its worker, the light sensor and a video when hidden. It reads image dimensions before decoding, limits decoded pixels to the screen area or two megapixels, whichever is smaller, and rotates and crops while drawing. Only the current photo and its replacement need decoded pixels, and only one video plays at a time, with Android's own player.

The clock moves a little each minute, as it draws the new time, so bright digits don't stay in one place all night.

The Immich source uses [`libs/immich`](../../libs/immich/README.md), packed into the shard.

## Changes

- **1.2.1:** When there are no photos to show, the screen says why and what to do: an empty folder, no album chosen, no
  network, or what Home Assistant or Immich answered. A picture that can't be opened is passed over at once. **Refresh** looks for new Immich
  albums and photos right away. The text follows Android's text size, and the small clock always fits its screen.
- **1.2.0:** **No photos, just a clock**, a large clock on a black screen. The clock moves a little each minute.
  **Screensaver night mode** dims the photos and warms the clock. It's a switch in Home Assistant, and can
  turn on by itself in a dark room. **Play videos** plays the videos of an Immich album.
- **1.1.0:** Immich albums. **This panel** is gone. It read photos pushed with `adb` into the app's own folder, which
  Android deletes when the app is uninstalled. A panel that had it chosen shows Home Assistant's My media instead.
