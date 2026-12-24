<h1 align="center">immich</h1>

<p align="center">
  <b>An Immich client in Kotlin, for a photo frame.</b><br>
  Albums, their photos' previews and their videos, with an API key.
</p>

> **Developer preview.** Written for the Photos shard (#940), coming in Glassworks 1.2. Nothing is on Maven Central yet.

[Immich](https://immich.app) is a self-hosted photo library. This library asks an Immich server for what a screensaver
needs and nothing more: which albums there are, which images an album holds, and each image's **preview**, the JPEG
Immich resizes on the server, so a wall panel never downloads or decodes a 40-megapixel original. It can also list an
album's videos and stream the copy Immich plays in a browser. It's pure Kotlin/JVM
with no dependencies, and runs on Android 8 and later.

## Use

```kotlin
val server = ImmichServer.parse("https://photos.example.com") ?: error("not an address this client uses")
val immich = ImmichClient(server, apiKey)

val version = immich.connect()                 // "2.1.0"; refuses Immich older than 2.0.0, then checks the key
val albums = immich.albums()                   // id, name, asset count, cover asset
val ids = immich.albumImages(albums[0].id)     // images only, videos left out
File(cacheDir, "next.jpg").outputStream().use { immich.preview(ids[0], it) }   // at most 20 MiB
```

For a slideshow with videos, `albumAssets()` lists both kinds in the album's order. Each `ImmichAsset` says whether it's a
video, and `preview()` gives a still for those too. `video(id, from)` opens a video at any byte, so a player can read just
what it plays:

```kotlin
immich.video(id).use { video -> video.body.read(buffer) }   // video.length is the whole size, or -1
```

Calls block, so make them off the main thread. A failure is an `ImmichException` with a `reason` you can put into
words: `UNREACHABLE`, `NOT_IMMICH`, `TOO_OLD`, `BAD_KEY`, `MISSING_PERMISSION`, `NOT_FOUND`, `TOO_LARGE`, `REDIRECTED`
or `BAD_RESPONSE`. Neither its message nor anything else here holds the key.

## The API key

Make one in Immich: **Account Settings → API Keys → New API Key**. Give it only these permissions:

| Permission | For |
|---|---|
| `album.read` | the album list, and checking the key on `connect()` |
| `asset.read` | an album's images and videos (Immich lists them through its metadata search) |
| `asset.view` | each image's preview, and videos |

A key with more works too, but a photo frame needs nothing else. The server's version needs no key.

## Addresses

`ImmichServer.parse` takes what people paste: `https://photos.example.com`, with or without a trailing `/` or `/api`,
a port, or a path prefix when Immich sits behind a reverse proxy.

- **`https://` anywhere.**
- **Plain `http://` only on the local network:** a private, link-local, loopback or shared (100.64/10) address, a
  `.local` name, `localhost`, or a name every address of which is one of those (the caller passes its own lookup). Then
  `plainHttp` is true, and a settings page should say that the key travels unencrypted on the local network.
- **No redirects.** A 3xx answer is refused, so a key is never sent on to another host.

## Versions

Immich's API changes often. The client works with Immich 2.0.0 and later, and CI checks it against 2.0.0 and 3.4.2.
It uses only these calls, which read the same in the API specs of 2.0.0, 3.4.2 and 4.0.0-rc.1:

| Call | Endpoint |
|---|---|
| `version()` | `GET /api/server/version` |
| `albums()` | `GET /api/albums` |
| `albumImages()` | `POST /api/search/metadata` with `albumIds` and `type: IMAGE`, paged by `nextPage` |
| `albumAssets()` | the same search without `type` |
| `preview()` | `GET /api/assets/{id}/thumbnail?size=preview` |
| `video()` | `GET /api/assets/{id}/video/playback`, with a `range` |

`connect()` refuses a server older than `ImmichClient.MIN_VERSION`, 2.0.0, with `TOO_OLD`. Albums stopped listing
their assets in 3.0, which is why images come from the search.

## Tests

`ImmichClientTest` runs against answers shaped as those versions give them, in `src/test/resources`.
`ImmichContractTest` runs against real servers in CI: pr.yml's `immich-contract` job starts Immich 2.0.0 and 3.4.2 from
each release's own compose file (server, Postgres and Redis, machine learning off). Then `contract/setup.py` makes an
admin, a key with exactly the three permissions above, two images, a one-second
video and an album. The test skips without `IMMICH_URL`.

## Gradle

```kotlin
dependencies {
    implementation("dev.glassworks:immich:0.1.0") // not on Maven Central yet: publishToMavenLocal from a checkout
}
```

## Licence

MIT.
