<p align="center">
  <a href="https://www.glassworks.dev/shards/nowplaying">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-shard-nowplaying-on-dark.svg">
      <img alt="Now Playing, a Glassworks shard" src="https://www.glassworks.dev/brand/banner-shard-nowplaying-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Now Playing</h1>

<p align="center">
  <b>Full-screen media player artwork, playback controls, and synced lyrics</b>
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

Now Playing is a shard for Glassworks on Android 8 and later. It shows what a Home Assistant media player is playing, full
screen, with the album artwork, playback controls and, if you like, lyrics that follow the song. It opens by itself when
music starts. When the music stops, the panel goes back to your dashboard, or to the screensaver if nobody has touched it
for a while. It needs a Glassworks version with shard SDK `apiVersion` 2, so 1.2 can't install it.

It works with any media player in Home Assistant: a speaker, a receiver, Music Assistant, or the panel itself.

## Set it up

1. Open **Shards** in the panel's settings or in Manage, and turn on **Now Playing**. Glassworks restarts to run it. (To
   install a copy you built yourself, see [Writing a shard](../../docs/shards-authoring.md#install).)
2. Under **Shards → Now Playing**, choose one or more media players, up to eight. With several, the screen shows the one
   that's playing.
3. **To use the playback buttons,** allow the panel to control things in Home Assistant. Go to **Settings → Devices &
   services → ESPHome**, find this panel, choose **Configure**, and turn on **Allow the device to perform Home Assistant
   actions**. Everything else works without it. If you tap a button first, the panel tells you what to turn on.

| Setting | Default | What it does |
|---|---|---|
| Media players | None | The players to follow |
| Open when music starts | On | Turn it off to open the screen only with the **Show Now Playing** button entity, from an automation or your dashboard |
| Keep the screen on while music plays | Off | Also wakes the screen when music starts. A screen Home Assistant turned off stays off |
| Show lyrics | Off | See [Lyrics](#lyrics) |

## When it opens and closes

- It opens when a chosen player starts playing something with a title. Announcements have none, so they don't open it, and
  neither do movies and TV shows.
- It stays during a pause of up to a minute, and through the short gap some players leave between two songs. The last song
  stays on the screen until it closes.
- **To close it,** tap the arrow in the corner, swipe down or go back. It stays closed until that music ends and something else starts.
- Voice, timers, notifications, calls and the panel's settings appear on top of it.
- It never keeps the screen awake unless you turn that on. If your panel's screen turns off when idle, it still does.

## Lyrics

Home Assistant's media players don't provide lyrics, so Now Playing looks them up on [LRCLIB](https://lrclib.net), a free
and open lyrics library that needs no account. That's why lyrics are off until you turn them on: for each song, LRCLIB
receives the title, artist, album and length. It gets nothing about your home or your panel beyond the internet address any
website sees.

Only synchronized lyrics are shown, and only when the song's length matches, so the words don't drift. If LRCLIB doesn't
have a song, the artwork takes the space instead. Lyrics follow the position your player reports, so a speaker with a long
audio delay can be slightly behind them.

## How it works

The panel follows the players over its ESPHome connection, the same way ESPHome devices read Home Assistant's entities. It
doesn't use the panel's sign-in, and nothing gets installed in Home Assistant. Core fetches the artwork from your own Home
Assistant and hands the shard only the picture, never its address.

The background is a tiny blurred copy of the artwork, darkened until white text is easy to read on every part of it. While
nothing plays, the shard does no work. While music plays, the view wakes once a second for the time and at each new line of
the lyrics, and it stops while the screen is off.

## Changes

- **1.0.1:** Text follows Android's text size as far as it fits, and the screen changes sides where Android runs from right
  to left. When the music stops, the last song stays until the screen closes. Swipe down to close it. The settings say how
  many players it can follow.

## Build it

It builds like [Photos](../photos), against the shard SDK:

```sh
./gradlew publishToMavenLocal
./gradlew -p shards/nowplaying -Pglassworks.mavenLocal assemble testDebugUnitTest
```

Add `-PnowPlayingMockups=<folder>` to the second command for pictures of the screen at several panels' sizes.
