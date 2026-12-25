/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import dev.glassworks.shard.CameraFrame
import dev.glassworks.shard.KeyPress
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.PlaybackState
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.TouchGesture
import dev.glassworks.shard.VoiceState

// The panel's own events (PanelControls.listen), sent as the panel sends them: only to a shard that listens for their
// kind. Each fails with an AssertionError when the shard doesn't, so a test can't pass on an event the panel would
// never have sent it.

/** The screen turned on or off: tells [shard]. */
public fun FakeShardContext.screenChanged(shard: Shard, on: Boolean) {
    deliver(shard, PanelEventKind.SCREEN, ShardEvent.ScreenChanged(on))
}

/** Someone came near the panel, or nobody is near any more: tells [shard]. */
public fun FakeShardContext.presenceChanged(shard: Shard, near: Boolean) {
    deliver(shard, PanelEventKind.PRESENCE, ShardEvent.PresenceChanged(near))
}

/** The panel's voice assistant now does [state]: tells [shard]. */
public fun FakeShardContext.voiceChanged(shard: Shard, state: VoiceState) {
    deliver(shard, PanelEventKind.VOICE, ShardEvent.VoiceChanged(state))
}

/** Someone pressed the panel's [key]: tells [shard]. */
public fun FakeShardContext.keyPressed(shard: Shard, key: String, press: KeyPress = KeyPress.SINGLE) {
    deliver(shard, PanelEventKind.KEYS, ShardEvent.KeyPressed(key, press))
}

/** The dashboard shows the view at [path], such as `/lovelace/kitchen`: tells [shard]. */
public fun FakeShardContext.viewChanged(shard: Shard, path: String) {
    deliver(shard, PanelEventKind.VIEW, ShardEvent.ViewChanged(path))
}

/** The panel's own player now does [state], with the track's text: tells [shard]. */
public fun FakeShardContext.nowPlaying(
    shard: Shard,
    state: PlaybackState,
    title: String? = null,
    artist: String? = null,
    album: String? = null,
) {
    deliver(shard, PanelEventKind.NOW_PLAYING, ShardEvent.NowPlaying(state, title, artist, album))
}

/** Someone made [gesture] on the panel's touchscreen, such as `TouchGesture.FingerHold(2)`: tells [shard]. */
public fun FakeShardContext.gestureMade(shard: Shard, gesture: TouchGesture) {
    deliver(shard, PanelEventKind.GESTURES, ShardEvent.GestureMade(gesture))
}

private fun FakeShardContext.deliver(shard: Shard, kind: PanelEventKind, event: ShardEvent) {
    if (kind !in panel.listening) {
        throw AssertionError("the shard doesn't listen for $kind (context.panel.listen), so the panel wouldn't send $event")
    }
    shard.onEvent(event)
}

/**
 * The camera sends [frame]: [shard]'s analyzer gets it, as the panel gives it. Fails when the shard doesn't hold the
 * camera with an analyzer set, as the panel would send it nothing.
 */
public fun FakeShardContext.cameraFrame(shard: Shard, frame: CameraFrame = FakeCameraFrame.gray(64, 48)) {
    if (!camera.push(frame)) {
        throw AssertionError("the shard ${shard.javaClass.simpleName} doesn't hold the camera with an analyzer, so the panel wouldn't send it a frame")
    }
}
