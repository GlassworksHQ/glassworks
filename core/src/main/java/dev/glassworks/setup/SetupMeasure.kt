/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Bitmap
import android.util.Log
import android.view.Choreographer
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.Uplight

/**
 * Plays one of setup's moves for `tools/perf/setup_moves.py`: it says in the log between which two moments that moved, and the
 * script reads the window's own frames in between. A preview's, so nothing of the panel changes. Main thread.
 */
internal class SetupMeasure(private val stage: SetupStage, private val lamp: SetupLamp, private val words: SetupWords, private val screen: Screen) {
    /** What a move, or several that come together, begins with and does. The [ms] it's looked at, at most. */
    enum class Play(val ms: Long) {
        /** The home's colors spread. Alone, and with your plate lying down at the same time, as after the sign-in. */
        LIGHT(0), LANDS(0),

        /** The code stands up. Alone, and with new words beside it. */
        STANDS(1_300), SPEAKS(1_300),

        /** The dashboard lies down as the last plate, with all that comes at the end. */
        ENDS(1_900),

        /** The last plate opens into the dashboard. */
        OPENS(1_250),
    }

    /** What the setup screen has for it. */
    interface Screen {
        var can: Set<SetupMove>
        fun picture(then: (Bitmap?) -> Unit)

        /** The measuring is over: the screen goes on with what its step says. */
        fun back()
    }

    private val clock = Choreographer.getInstance()

    /** It has the stage and the light: what the step says waits. */
    var on = false
        private set

    private var had: Set<SetupMove>? = null
    private var starting: Runnable? = null
    private var run = 0
    private val ends = Runnable { end() }

    private fun cancel() {
        run++
        starting?.let(stage::removeCallbacks)
        starting = null
        stage.removeCallbacks(ends)
    }

    fun end() {
        if (!on) return
        cancel()
        on = false
        had?.let { screen.can = it }
        had = null
        lamp.draws = Uplight.Draws.BOTH
        stage.fold()
        screen.back()
    }

    /** [level] and [ms] are the light's: how far it reaches, and how long its colors spread. [draws]: one of its layers alone. */
    fun play(what: Play, can: Set<SetupMove>, level: Float, ms: Long, draws: Uplight.Draws = Uplight.Draws.BOTH) {
        cancel()
        on = true
        if (had == null) had = screen.can
        screen.can = can
        stage.fold()
        lamp.draws = draws
        val code = SetupStage.Held.Code(Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) })
        val home = SetupLight.of("#fbbf6b", "#2dd4bf")!!
        val spreads = what == Play.LIGHT || what == Play.LANDS
        stage.show(when (what) {
            Play.LIGHT, Play.STANDS, Play.SPEAKS -> SetupStage.Scene(plates = 1)
            Play.LANDS -> SetupStage.Scene(plates = 1, held = code)
            Play.ENDS -> SetupStage.Scene(plates = 2, held = SetupStage.Held.Dashboard(code.picture, ""))
            Play.OPENS -> SetupStage.Scene(plates = 3, camera = SetupStage.Camera.END)
        })
        lamp.lamp(if (spreads) SetupLight.BRAND else home)
        if (spreads) { lamp.level(level); lamp.prepare(home) }
        // The light is baked first, whatever it is, and what stands there has come to rest.
        starting = Runnable { starting = null; go(what, home, level, ms, code) }.also {
            stage.postDelayed(it, if (spreads) READY_MS else REST_MS)
        }
    }

    private fun go(what: Play, home: SetupLight, level: Float, ms: Long, code: SetupStage.Held.Code) {
        val current = run
        when (what) {
            Play.LIGHT -> lamp.lamp(home, ms)
            Play.LANDS -> { lamp.lamp(home, ms); stage.show(SetupStage.Scene(plates = 2, camera = SetupStage.Camera.BIG)) }
            Play.STANDS -> stage.show(SetupStage.Scene(plates = 1, held = code))
            Play.SPEAKS -> { words.remember(); words.letGo(); words.comeIn(); stage.show(SetupStage.Scene(plates = 1, held = code)) }
            Play.ENDS -> stage.show(SetupStage.Scene(plates = 3, camera = SetupStage.Camera.END))
            Play.OPENS -> return screen.picture { b -> if (current == run) { stage.unfold(b, {}, {}); watch(what, home, level, ms) } }
        }
        watch(what, home, level, ms)
    }

    private fun watch(what: Play, home: SetupLight, level: Float, ms: Long) {
        val current = run
        val to = LampLight(home.a, home.b)
        val spreads = what.ms == 0L
        var asked = 0L
        var began = 0L
        clock.postFrameCallback(object : Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                if (current != run) return
                if (asked == 0L) asked = now
                val spreading = lamp.colorNow != to && lamp.colorNow != LampLight.GLASSWORKS
                if (began == 0L && (!spreads || spreading)) began = now
                val over = if (spreads) began != 0L && !spreading else now - began >= what.ms * 1_000_000
                if (over) return logEnd("$what${if (spreads) " $ms ms at $level" else ""}: from $began to $now")
                if (now - asked > GIVES_UP_NS) return logEnd("$what never moved")
                clock.postFrameCallback(this)
            }
        })
    }

    private fun logEnd(says: String) {
        Log.i(TAG, says)
        // Nothing else moves until the script has read the frames: the window keeps only its last 120.
        stage.postDelayed(ends, HOLDS_MS)
    }

    companion object {
        const val TAG = "Glassworks.Moves"
        private const val HOLDS_MS = 2_500L
        private const val READY_MS = 4_000L
        private const val REST_MS = 1_600L
        private const val GIVES_UP_NS = 12_000_000_000L
    }
}
