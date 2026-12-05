/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import dev.glassworks.esphome.ApiEntity
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent

/** What the pane asks of the screen. The app runs these on the main thread ([dev.glassworks.screen.ScreenPolicy]). */
interface VideoScreen {
    fun wake()
    fun hold()
    fun release()
}

/**
 * The video pane: Home Assistant calls `esphome.<panel>_play_media` with a link, and the panel plays it full screen
 * (the overlay reads [hub]). A link with no picture plays as the Now playing card instead.
 *
 * - Its entities stay while it is off, so the action answers "Video is off on this panel" instead of disappearing.
 * - It holds the speaker while it plays ([PanelEvent.SpeakerClaimed]), so the Music pane goes quiet. Another pane that
 *   lets the speaker go (a chime that ended) would bring the music back under the picture, so the pane takes it again.
 * - The master volume is the player's volume; on a device whose volume is fixed, the pane scales its own output
 *   ([PanelEvent.VolumeGain]), as every player does.
 */
class VideoPane(
    private val ctx: PaneContext,
    private val hub: VideoHub,
    private val engine: VideoEngine,
    private val screen: VideoScreen,
    private val haBase: () -> String?,
    private val main: (() -> Unit) -> Unit,
    private val schedule: (delayMs: Long, () -> Unit) -> () -> Unit,
    /** Lets go of the engine when the pane stops (main thread). */
    private val release: () -> Unit = {},
) : Pane {
    override val id = ID // ID; tools/size reads this literal

    @Volatile private var controller: VideoController? = null

    private val entities = VideoEntities(
        onPlay = { url, title, data ->
            val c = controller ?: throw IllegalStateException(OFF)
            c.play(VideoRequest.parse(url, title, data, haBase()))
        },
        onStop = { controller?.stop() ?: throw IllegalStateException(OFF) },
        phase = { hub.state.phase },
    )

    override fun entities(): List<ApiEntity> = entities.all

    private val outputs = object : VideoOutputs {
        override fun wake() = screen.wake()
        override fun holdScreen(on: Boolean) = if (on) screen.hold() else screen.release()
        override fun claimSpeaker(on: Boolean) = ctx.emit(PanelEvent.SpeakerClaimed(on))
        override fun phaseChanged() = ctx.publishStates()
    }

    override fun start() {
        val c = VideoController(engine, hub, outputs, main, schedule)
        controller = c
        hub.attach(c)
        main {
            hub.onSurface = engine::attach
            engine.attach(hub.surface)
        }
    }

    override fun stop() {
        val c = controller ?: return
        controller = null
        hub.detach(c)
        c.shutdown()
        main {
            if (hub.onSurface != null && controller == null) hub.onSurface = null
            engine.attach(null)
            release()
        }
        ctx.publishStates()
    }

    override fun onEvent(event: PanelEvent) {
        when (event) {
            is PanelEvent.SpeakerClaimed -> if (!event.claimed) controller?.speakerReleasedElsewhere()
            is PanelEvent.VolumeGain -> main { engine.setGain(event.gain) }
        }
    }

    companion object {
        const val ID = "video"
        const val OFF = "Video is off on this panel. Turn it on in the panel's settings."
    }
}
