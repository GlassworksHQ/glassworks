# Changelog: ha-webrtc

What changed in each release of `dev.glassworks:ha-webrtc` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/ha-webrtc/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **Home Assistant cameras over WebRTC on Android.** `HaWebRtcPlayer` plays a camera the way HA's frontend
  does: HA's `camera/webrtc` signaling with candidates trickled both ways, then the video on libwebrtc with
  hardware H.264 decoding where the device has it, drawn into a `TextureView`. It times out, reconnects when the
  connection drops, and closes the connection while paused. Android 6 (API 23) and newer.
- **Waits for Home Assistant to come back.** While the connection to HA is down (HA restarting, the device's Wi-Fi
  gone), a reconnecting player keeps trying without using up its retries, and `connectionRestored()` makes it try at
  once when the connection is back.
- **Faster players after the first.** libwebrtc's shared parts stay 30 s after the last player closes, so a player
  opened again soon starts without making them again. `HaWebRtcPlayer.prewarm()` makes them ahead of the first
  player, and `setRendering(false)` keeps a player connected while its view is off screen without drawing.
- **The signaling on its own.** `HaWebRtcSignaling` and `HaWebRtcStream` are plain Kotlin behind
  `HaCommandChannel`, so any HA WebSocket client and any WebRTC stack can use them.
- **Mute a camera while it plays.** `HaWebRtcPlayer.muted` silences the sound, or plays it again, without a new
  connection, and closes the audio output while nobody is heard. `hasSound` and `onSound` say whether the camera sends
  any, for a button that's only there when it does.
- **No per-frame reports nobody listens to.** A listener that also implements `HaWebRtcPlayer.FrameDemand` can say
  it doesn't want each frame now (`wantsFrames`): the player then posts no main-thread task for each steady frame. A
  new size, the first frame and errors are still reported, and a listener without it hears of every frame.
- **Know when a player is really gone.** `HaWebRtcPlayer.close(done)` closes like `close()` and tells you once the
  connection and its video decoders are free, for an app that is about to end its process.
- **Steadier video for cameras nobody talks to.** A new `HaWebRtcPlayer.Options` constructor takes
  `passiveCamera = true`, which holds the video back at least 250 ms, so several cameras at once pause less. Such
  players have a libwebrtc factory of their own and can't have sound. Leave it off for doorbells, intercoms and calls.
- **Prepare the right player.** `Options.prewarm()` and `Options.whenPreparing()` work like the ones on
  `HaWebRtcPlayer`, for the factory that a player with those options uses.

### Changed
- **Cameras that need audio in the offer play.** Google Nest cameras refuse an offer without audio, video and a
  data channel, in that order, so a player asks a camera that names a data channel for its audio too. It asks any other
  camera only when the sound is played (`HaWebRtcStream.Options.audio`), as unheard sound costs a panel work. Without
  that option no audio output is opened.
- **Video drawn without garbage.** Frames from the hardware decoder are drawn with nothing allocated per frame.
  libwebrtc's own drawer makes a `Matrix` (with a native peer) and two arrays for every frame it draws, which with a
  few cameras playing adds up to dozens of short-lived objects a second.
- **The first frame a little sooner.** A player asks Home Assistant for its WebRTC configuration while libwebrtc and
  its renderer start, rather than after both are ready.
