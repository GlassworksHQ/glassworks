# Shard Studio

Shard Studio is a Glassworks panel in your browser. It runs the shard you're writing, shows its screen, and reloads it when you save. You don't need an Android device or an emulator.

```sh
npx @glassworks/shard dev      # or ./gradlew shardStudio
```

The first start downloads Android's own classes, about 150 MB, and takes a minute or two. After that it's up in about half a minute, and a save shows in a second or two. Your settings, secrets and files stay through a reload. **Start fresh** clears them.

## What's on the page

| | |
|---|---|
| **The screen** | What the panel shows. Click it to touch it. Choose another panel at the top: small and square, wide or tall. |
| **Home Assistant** | Your entities and actions, as the device's page has them. Press, switch and call them here. |
| **Settings** | Your settings section. |
| **Panel** | What happens around a shard: the screen, presence, voice, keys, the dashboard's view, the volume, and something else holding the speaker, microphone or camera. **Move time on** saves waiting for a timeout. |
| **Log** | What your shard logs, and what a panel would refuse and why. |

A shard that reads the camera gets this computer's, once you turn it on under **Panel**. Pictures go from the page to Studio on the same computer and nowhere else.

For a screensaver that shows Home Assistant's pictures, put a few in `studio/media` in your project.

## How close it is to a panel

The views are Android 14's own code, drawn by [Robolectric](https://robolectric.org) with the panel's typeface and colors. Your shard's classes load as they do on a panel: it sees the SDK, Kotlin's standard library, Java and Android, and a class it shouldn't reach isn't there. The panel's rules hold too, such as six overlays a minute, the entity limits and `uses`.

It isn't a panel in these ways:

- **There's no sound,** and nothing to record. Claims work.
- **Native libraries don't run.** They're built for Android's processors, not your computer's.
- **A full screen doesn't show, and no music plays.** `fullScreen` and `mediaPlayers` take calls, and nothing comes of them. Try those in a test: `shard-sdk-testing` has a fake of each, and the tests of [Now Playing](../../shards/nowplaying) use both.
- **Video doesn't show.** A `SurfaceView` or a `TextureView` stays empty.
- **It compiles your Kotlin and Java itself,** which is what makes a save quick. Compiler plugins (kotlinx.serialization), generated code (`BuildConfig`) and your own compiler options don't apply, so a shard that needs them builds in Gradle and doesn't compile here.
- **One build only.** A module with product flavors has no `shardStudio` task.
- **It's fast.** An Aqara S1 Plus isn't. Try a shard that animates or decodes pictures on a real panel.

## From a script

Everything the page does is a small HTTP API on `127.0.0.1`, which is how an agent sees its own work. A POST needs the header `X-Shard-Studio`, and answers with the new state:

```sh
curl -s http://127.0.0.1:4747/screen.png -o screen.png
curl -s -H 'X-Shard-Studio: 1' -d '{"id":"shard_hello_wave"}' http://127.0.0.1:4747/entity
```

The [agent skill](../../skills/glassworks-shard/SKILL.md) lists the rest. Studio answers only the computer it runs on, and a web page elsewhere can't press its buttons or show it in a frame.

To use another port, set `-Pglassworks.studio.port=5000`. If it's taken, Studio uses the next free one and says which.
