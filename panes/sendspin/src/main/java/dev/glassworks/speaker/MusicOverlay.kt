/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import dev.glassworks.i18n.Language
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.widget.FrameLayout
import dev.glassworks.edge.EdgeLights
import dev.glassworks.frame.Input
import dev.glassworks.theme.Themes
import dev.glassworks.ui.halo.AudioHalo
import kotlin.math.roundToInt

/** Opt-in music pill, handle and card. The source supplies the transports and may own the volume. */
@SuppressLint("ViewConstructor")
class MusicOverlay(context: Context, private val hub: MusicHub) : FrameLayout(context) {
    var input: Input = Input.TOUCH
        set(v) { field = v; halo.input = v }
    /** The overlays' theme from the Appearance page: the app hands it over (the pane doesn't read the core's settings). */
    var theme: () -> Themes.Pick = { Themes.DEFAULT }
        set(v) { field = v; halo.theme = v }
    /** "Show what's playing" ([SendspinPrefs.card]). */
    var enabled: () -> Boolean = { false }
    /** Fetches Music Assistant's cover from its link; the callback may come on any thread. */
    var fetch: (url: String, done: (Bitmap?) -> Unit) -> Unit = { _, done -> done(null) }
    /** Decodes AirPlay's cover; the callback may come on any thread. */
    var decode: (bytes: ByteArray, done: (Bitmap?) -> Unit) -> Unit = { _, done -> done(null) }
    /** `System.nanoTime` in ms: the clock the sources' positions are on. */
    var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /** The halo; [AudioHalo.lights] comes from the app. */
    val halo = AudioHalo(context, OWNER)

    /** The panel's volume, from the app: the slider moves it unless the source has its own ([MusicHub.volume]). */
    var panelVolume: AudioHalo.Volume? = null

    private val model = MusicCard()
    private var covered = false
    private var coverId: String? = null
    private val ticker = Runnable { refresh() }

    init {
        visibility = GONE
        clipChildren = false
        addView(halo, LayoutParams(-1, -1))
        layer(false)
        halo.onRaised = { raised ->
            layer(raised)
            // Video can clear model.shown before closing the card. Release the hold even then.
            if (!raised || model.shown?.playing == false) post(ticker)
        }
        halo.theme = theme
        halo.onShown = { visibility = if (it) VISIBLE else GONE }
        halo.onArtwork = { needed -> loadCover(if (needed) model.shown?.cover else null) }
        // While Music Assistant plays, the slider is its volume for this player, so it shows what Music Assistant shows
        // (maintainer, 2026-12-05); with any other source, the panel's.
        halo.volume = object : AudioHalo.Volume {
            private fun own() = model.shown?.source?.let { hub.volume(it) }
            override val level: Float get() = own()?.let { it.level / 100f } ?: panelVolume?.level ?: 0f
            override val muted: Boolean get() = own()?.muted ?: panelVolume?.muted ?: false
            override fun set(level: Float) { own()?.set((level * 100).roundToInt()) ?: panelVolume?.set(level) }
            override fun mute(on: Boolean) { own()?.mute(on) ?: panelVolume?.mute(on) }
        }
        halo.controls = object : AudioHalo.Controls {
            override fun hide() = close()
            override fun close() { model.close(); refresh() }
            override fun playPause() = send(if (model.shown?.playing == true) MusicNow.Command.PAUSE else MusicNow.Command.PLAY)
            override fun previous() = send(MusicNow.Command.PREVIOUS)
            override fun next() = send(MusicNow.Command.NEXT)
            override fun positionMs(): Long = model.shown?.positionAt(model.positionTime(clock())) ?: -1
        }
    }

    /** The shared layer that reports the timer dock and Assist. */
    var lights: EdgeLights?
        get() = halo.lights
        set(v) { halo.lights = v }

    /** The video pane shows something (or stopped showing it): the halo goes meanwhile. */
    fun covered(on: Boolean) {
        if (on == covered) return
        covered = on
        refresh()
    }

    /** Called on source changes, including scheduled metadata, and once when a paused track leaves. */
    fun refresh() {
        removeCallbacks(ticker)
        val n = hub.now()
        val shown = model.update(n, clock(), enabled(), covered, held = halo.isOpen)
        halo.update(shown?.let(::content))
        // Position belongs to the timeline. The only local deadline is a stopped track's linger.
        model.remaining(clock())?.let { postDelayed(ticker, it) }
    }

    /** Back closes the sheet. */
    fun back(): Boolean = halo.back()

    /** A button on the sheet: only what the source said it can do now. */
    private fun send(c: MusicNow.Command) {
        val n = model.shown ?: return
        val source = n.source ?: return
        if (c in n.commands) hub.command(source, c)
    }

    private val languageChanged: () -> Unit = {
        post { if (isAttachedToWindow) { refresh(); halo.refresh() } }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Language.addListener(languageChanged)
        refresh()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        Language.removeListener(languageChanged)
        super.onDetachedFromWindow()
    }

    fun release() {
        halo.release()
        removeCallbacks(ticker)
    }

    private fun content(n: MusicNow): AudioHalo.Content {
        val airplay = n.source == MusicNow.Source.AIRPLAY
        return AudioHalo.Content(
            key = n.key.orEmpty(),
            title = MusicCard.title(n),
            subtitle = MusicCard.subtitle(n),
            artworkKey = n.cover?.id,
            artist = n.artist?.takeIf { it.isNotBlank() } ?: MusicCard.subtitle(n),
            source = n.source?.label.orEmpty(),
            playing = n.playing,
            durationMs = n.durationMs.takeIf { n.positionMs >= 0 } ?: 0,
            controls = controls(n),
            controlledFrom = if (airplay) FROM_SENDER else n.source?.label.orEmpty(),
        )
    }

    /** Close, and the transport the source can carry out: Play/Pause needs both, so the button doesn't come and go. */
    private fun controls(n: MusicNow): Set<AudioHalo.Control> = buildSet {
        add(AudioHalo.Control.CLOSE)
        val c = n.commands
        if (MusicNow.Command.PLAY in c && MusicNow.Command.PAUSE in c) add(AudioHalo.Control.PLAY_PAUSE)
        if (MusicNow.Command.PREVIOUS in c && MusicNow.Command.NEXT in c) add(AudioHalo.Control.PREVIOUS_NEXT)
    }

    private fun layer(raised: Boolean) {
        elevation = (if (raised) RAISED_DP else LAYER_DP) * resources.displayMetrics.density
    }

    private fun loadCover(c: Cover?) {
        val id = c?.id
        if (id == coverId) return
        coverId = id
        halo.cover = null
        val done: (Bitmap?) -> Unit = { bmp -> post { if (coverId == id) halo.cover = bmp } }
        when (c) {
            is Cover.Link -> fetch(c.url, done)
            is Cover.Image -> decode(c.bytes, done)
            null -> {}
        }
    }

    companion object {
        const val OWNER = "music"
        /** Over the edge light, under the timers; over the timers while the sheet is open (edge-light rules, rule 4). */
        const val LAYER_DP = 11.5f
        const val RAISED_DP = 13f
        /** Where AirPlay is paused and skipped: the sender's name isn't known here. */
        val FROM_SENDER: String get() = musicText("sendspin.sender")
    }
}
