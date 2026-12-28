/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import dev.glassworks.ui.Glass
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.Uplight
import dev.glassworks.ui.UplightMath
import dev.glassworks.ui.UplightThrow

/**
 * The one light behind setup's glass (#1878): [Uplight]'s lamp on plain night, with setup's own layers. [SetupStage] says where
 * it stands and how far it reaches, scene by scene; the screen gives it a home's colors. Everything lit in setup is lit from
 * here. Its two views, [night] and then the light over it, lie under all the others. Main thread.
 */
class SetupLamp(context: Context) {
    private val light = Uplight(context)
    val night = View(context).apply { background = ColorDrawable(Glass.BG); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** Where its line stands on the glass, in pixels. */
    var x = 0f
        private set
    var y = 0f
        private set

    /** How far it reaches, 0 to 1: where [level] is taking it. */
    var level = SetupStage.LEVELS[0]
        private set

    /** Whose colors it has, or is on its way to. */
    var colors = SetupLight.BRAND
        private set

    private var width = 0f
    private var height = 0f
    private var shape = StageShape.of(960f, 480f)
    private val underStack get() = shape.over
    private val dp = context.resources.displayMetrics.density
    /** How long the line is, in pixels. */
    private var long = 0f
    private var shown = 1f
    private var on = 1f
    private var next: Runnable? = null

    /** What's on the glass now: between the last colors and [colors] while they spread. */
    val colorNow: LampLight get() = light.colorNow

    /** Has [colors] ready, and nothing else: they aren't asked for yet. */
    fun prepare(colors: SetupLight) { if (width > 0f) light.prepare(wash(colors)) }

    /** New colors are about to spread over the glass (tests). */
    val spreads: Boolean get() = next != null

    internal val preparing get() = light.preparing

    internal fun warm(colors: SetupLight, width: Int, height: Int) {
        lamp(colors)
        glass(width.toFloat(), height.toFloat(), StageShape.of(width / dp, height / dp, night.resources.configuration.fontScale))
    }

    fun into(parent: ViewGroup) { parent.addView(night); parent.addView(light) }

    fun views(): List<View> = listOf(night, light)

    /** The glass is [width] by [height] pixels, with everything where [shape] has it: the lamp under the stack ([StageShape.over]), or at the foot of the glass. */
    fun glass(width: Float, height: Float, shape: StageShape) {
        if (this.width == width && this.height == height && this.shape === shape) return
        this.width = width; this.height = height; this.shape = shape
        if (long == 0f) long = shape.lamp.width * dp
        set(0)
        light.prepare(wash(colors)) // there when it's first seen, also under the welcome
    }

    private fun wash(of: SetupLight): UplightMath.Wash {
        val brand = of == SetupLight.BRAND
        val room = if (brand) UplightMath.setup(width, height, underStack = underStack)
        else UplightMath.setup(width, height, home = LampLight(of.a, of.b), middle = of.middle, underStack = underStack)
        val l = shape.lamp
        return room.copy(lamp = UplightThrow(
            width = if (underStack) l.width * dp * 5.2f else width * 1.12f, above = if (underStack) l.y * dp * 1.25f else height * .96f,
            below = if (underStack) (if (shape.height > 1000f) 150f else 92f) * dp else height - (l.y - 2f) * dp, under = underStack,
            thick = shape.lampThick * dp,
            fallBelow = if (shape.height > 1000f) 5.2f else 4.6f,
            light = if (brand) LampLight(of.a, of.b) else UplightThrow.colors(of.a, of.middle, of.b)))
    }

    private fun set(revealMs: Long) {
        next?.let(light::removeCallbacks)
        next = null
        if (width <= 0f || height <= 0f) return
        light.lamp(wash(colors), x, foot, long, revealMs = revealMs, line = y)
        light.level(level)
    }

    /** It has [colors] now; [revealMs] above 0: they spread from the lamp over that long, [after] a moment to get them ready. */
    fun lamp(colors: SetupLight, revealMs: Long = 0, after: Long = 0) {
        if (colors == this.colors && next == null) return
        this.colors = colors
        if (revealMs <= 0 || width <= 0f || !awake) return set(0)
        light.prepare(wash(colors))
        next?.let(light::removeCallbacks)
        next = Runnable { set(revealMs) }.also { light.postDelayed(it, after) }
    }

    /** The room's light comes from under the stack, or from the foot of a wide glass. */
    private val foot get() = if (underStack) y else height

    /**
     * Its line's middle is at [x] and [y], and it's [long]. [shows]: how much of the line and its own light there is, 0 to 1.
     * [flat]: how high that climbs, of what it could.
     */
    fun place(x: Float, y: Float, long: Float = this.long, shows: Float = light.lampShows, flat: Float = light.flat) {
        if (x == this.x && y == this.y && long == this.long && shows == light.lampShows && flat == light.flat) return
        this.x = x
        this.y = y
        this.long = long
        light.place(x, foot, long, line = y)
        light.lampShows = shows
        light.flat = flat
    }

    /** It reaches as far as [value] in [durationMs]. */
    fun level(value: Float, durationMs: Long = 0) { level = value; light.level(value, durationMs) }

    /** How much of setup is there: it fades in, and out to the dashboard. */
    fun show(v: Float) { shown = v; night.alpha = v; light.alpha = v * on }

    /** How much of its line there is, how high its own light climbs, and how much of all of it is on ([place], [turn]). */
    val shows: Float get() = light.lampShows
    val flat: Float get() = light.flat
    val lit: Float get() = on

    /** How much of the light is on, 0 to 1. The night stays. */
    fun turn(v: Float) { if (on != v) { on = v; light.alpha = shown * v } }

    /** For measuring: one of its two layers alone. */
    var draws by light::draws

    /** The panel's screen is on. Off, new colors are there at once, those on their way too. */
    var awake = true
        set(v) {
            if (field == v) return
            field = v
            light.awake = v
            if (!v && next != null) set(0)
        }

    /** The panel woke. */
    fun retry() = light.retry()

    /** Pre-links the light spread's GPU programs, one a frame, once setup is still. */
    fun warmSpread() = light.warmSpread()

    /** Stops any in-flight early linking; a later [warmSpread] picks up at the remaining steps. */
    fun cancelWarm() = light.cancelWarm()

    /** Setup is off the screen: no picture is kept, and the next one starts in the brand's colors. */
    fun rest() {
        next?.let(light::removeCallbacks)
        next = null
        light.release()
        colors = SetupLight.BRAND
        set(0)
    }
}
