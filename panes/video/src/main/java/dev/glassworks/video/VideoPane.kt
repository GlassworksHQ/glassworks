/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.view.SurfaceView
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent

/** What the pane asks of the screen. The app runs these on the main thread ([dev.glassworks.screen.ScreenPolicy]). */
interface VideoScreen {
    /** Turn the screen on, as for any other reason; night dimming and the idle timeout apply. */
    fun wake()
    /**
     * Pause the idle timeout while a picture plays ([dev.glassworks.screen.ScreenPolicy.stayOn]). Unlike a notification's
     * hold, it doesn't lift the night brightness limit: a film at night stays at night brightness.
     */
    fun keepOn(on: Boolean)
}

/**
 * The video pane: Home Assistant calls `esphome.<panel>_play_media` with a link, and the panel plays it full screen
 * (the overlay reads [hub]). A link with no picture plays as the Now playing card instead.
 *
 * - Its entities stay while it is off, so the action answers "Video is off on this panel" instead of disappearing.
 * - It holds the speaker while it plays ([PanelEvent.SpeakerClaimed], as [OWNER]), so the Music pane goes quiet until
 *   it lets go, whatever else claims and lets go meanwhile. While voice, an announcement or a sound holds the speaker,
 *   the picture's sound ducks.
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
    /** The running controller's engine hook on the hub, so a stop clears only its own. */
    private var attach: ((SurfaceView?) -> Unit)? = null
    /** Who else holds the speaker now (voice, announcements, sounds); the picture's sound ducks while any does. */
    private val others = HashSet<String>()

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
        override fun holdScreen(on: Boolean) = screen.keepOn(on)
        override fun claimSpeaker(on: Boolean) = ctx.emit(PanelEvent.SpeakerClaimed(on, OWNER))
        override fun phaseChanged() = ctx.publishStates()
    }

    override fun start() {
        val c = VideoController(engine, hub, outputs, main, schedule)
        controller = c
        hub.attach(c)
        // Someone may hold the speaker already (it changed while the pane was off): start at the level that matches.
        c.othersClaim(synchronized(others) { others.isNotEmpty() })
        val a: (SurfaceView?) -> Unit = engine::attach
        attach = a
        // On the main thread, in order with stop()'s: `main` always posts, so a stop can't run before this.
        main {
            if (controller !== c) return@main
            hub.onSurface = a
            engine.attach(hub.surface)
        }
    }

    override fun stop() {
        val c = controller ?: return
        controller = null
        hub.detach(c)
        c.shutdown()
        val a = attach
        main {
            if (hub.onSurface === a) hub.onSurface = null
            engine.attach(null)
            release()
        }
        ctx.publishStates()
    }

    override fun onEvent(event: PanelEvent) {
        when (event) {
            is PanelEvent.SpeakerClaimed -> if (event.owner != OWNER) {
                val any = synchronized(others) {
                    if (event.claimed) others += event.owner else others -= event.owner
                    others.isNotEmpty()
                }
                controller?.othersClaim(any)
            }
            is PanelEvent.VolumeGain -> main { engine.setMasterGain(event.gain) }
        }
    }

    companion object {
        const val ID = "video"
        /** The pane's name on the speaker ([PanelEvent.SpeakerClaimed.owner]). */
        const val OWNER = "video"
        const val OFF = "Video is off on this panel. Turn it on in the panel's settings."
    }
}
