/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.view.View

/**
 * The engine as the controller sees it: each call in [calls]; the levels in [master] and [stream], which [load] sets
 * back to 1 as Media3's engine does.
 */
internal class FakeEngine : VideoEngine {
    override var listener: VideoEngine.Listener? = null
    val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile var master = 1f
    @Volatile var stream = 1f
    @Volatile var headers: Map<String, String> = emptyMap()
    @Volatile var mimeType: String? = null
    var position = 0L
    override fun load(url: String, startMs: Long, headers: Map<String, String>, mimeType: String?, initialGain: Float) {
        this.headers = headers; this.mimeType = mimeType; stream = initialGain
        calls += "load $url $startMs"
    }
    override fun play() { calls += "play" }
    override fun pause() { calls += "pause" }
    override fun seekTo(ms: Long) { calls += "seek $ms"; position = ms }
    override fun toLive() { calls += "live" }
    override fun setSpeed(speed: Float) { calls += "speed $speed" }
    override fun setMasterGain(gain: Float) { master = gain; calls += "master $gain" }
    override fun setStreamGain(gain: Float) { stream = gain; calls += "stream $gain" }
    override fun setDucked(ducked: Boolean) { calls += "ducked $ducked" }
    override fun stop() { calls += "stop" }
    override fun positionMs() = position
    override fun bufferedMs() = position
    override fun attach(view: View?) {}
    fun report(s: VideoEngine.Snapshot) = listener!!.changed(s)
}

internal class Outputs : VideoOutputs {
    val log = mutableListOf<String>()
    override fun wake() { log += "wake" }
    override fun holdScreen(on: Boolean) { log += "hold $on" }
    override fun claimSpeaker(on: Boolean) { log += "speaker $on" }
    override fun phaseChanged() { log += "phase" }
}

/** A sender's session: what it heard, in order. */
internal class FakeSession(val name: String = "phone") : VideoSession {
    val states = mutableListOf<Pair<VideoState, Long>>()
    var closed = 0
    override fun onState(state: VideoState, positionMs: Long) { states += state to positionMs }
    override fun onClosed() { closed++ }
    val last: VideoState get() = states.last().first
}
