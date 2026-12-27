/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

/**
 * A scene the welcome can play: every moment of it a function of the time ([at]), as pieces of glass and the light over
 * them, which [WelcomeRenderer] draws the same way for all of them. Which one is played is [WelcomeGlass]'s to say.
 * Numbers only, nothing allocated per frame. Lengths are dp, times are seconds. One thread.
 */
abstract class WelcomeShow {
    /** A stack: the middle of its middle plate, and how many dp a unit of the mark's box of 120 is. */
    class Spot(val x: Float, val y: Float, val unit: Float) {
        constructor(box: dev.glassworks.ui.PlateStack.Place, dp: Float) : this((box.left + 60f * box.unit) / dp, (box.top + 60f * box.unit) / dp, box.unit / dp)
    }

    /** The screen, and where the stack stands on it: as the boot left it, under the words, and in the next scene. */
    class Layout(val width: Float, val height: Float, val boot: Spot, val rest: Spot, val next: Spot) {
        companion object {
            /** About where they'll be, on a screen of this size: to measure by, before anything is laid out. */
            fun about(w: Float, h: Float): Layout {
                val shape = WelcomeShape.of(w, h)
                val s = shape.scale(w, h)
                return Layout(w, h, Spot(w / 2, h * shape.boot, shape.bootUnit * s), Spot(w / 2, h * shape.mark, shape.unit * s), Spot(w / 4, h / 2, 1.9f * s))
            }
        }
    }

    var layout = Layout(960f, 480f, Spot(480f, 176f, 1.25f), Spot(480f, 158f, 1.86f), Spot(236f, 240f, 1.9f))

    /** How much of it a device draws. */
    var level = WelcomeLevel.FULL

    /** The scene [t] seconds after the boot screen, and [gone] seconds after "Get started" (below zero: it wasn't tapped). */
    abstract fun at(t: Float, gone: Float = -1f)

    /** The moment that costs the most, and between which times a lot moves: outside of those a frame is cheap. */
    abstract val dearest: Float
    abstract val busy: ClosedFloatingPointRange<Float>

    /** Its first moment: the boot screen's last picture. */
    abstract val start: Float

    /** From when on the button can be tapped, and the panes lean after a finger. */
    abstract val ready: Float

    /** From when on nothing moves but a slow float, unless a finger leans the panes: every other frame will do. */
    abstract val settled: Float

    /** How far the panes lean after a finger, -1 to 1 across and down ([WelcomeGlass.lean]). */
    var leanX = 0f
    var leanY = 0f

    // ---- what there is to draw

    /** [FLOATS] numbers for each of [count] pieces, back to front: piece.vert says which. */
    val pieces = FloatArray(FLOATS * MOST)
    var count = 0
        protected set

    /** The stack's middle, dp. */
    var cx = 0f; protected set
    var cy = 0f; protected set

    /** How much depth shows, 0 none. */
    var depth = 0f; protected set

    /** Four rings of light, each: how far out, how wide, how much it bends what's behind it, how bright. */
    val rings = FloatArray(16)

    /** The flare at the stack, the rays out of it, the flash over everything, all of it at once, and the wide halo. */
    var flare = 0f; protected set
    var rays = 0f; protected set
    var flash = 0f; protected set
    var exposure = 1f; protected set
    var halo = 0f; protected set

    /**
     * Where the light is that runs once over the whole plates, from their left corner, -1, to their right one, 1. It also
     * moves as they lean.
     */
    var sweep = -9f; protected set

    /** How far the tiles have become the plates they make up, 0 to 1. */
    var merge = 0f; protected set

    /** Where the two corners' lights are (x, y each), and how bright they and the middle are. */
    val lights = FloatArray(4)
    val lit = FloatArray(3)

    /** How much of what's behind the picture shows through where it has no light of its own: setup's lamp ([dev.glassworks.setup.SetupLamp]). */
    var through = 0f; protected set

    companion object {
        const val FLOATS = 21
        const val MOST = 460
    }
}
