/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import kotlin.math.PI
import kotlin.math.exp

/**
 * Where Pocket's loading screen is ([PocketLoading]), as times and shares and with nothing drawn: what comes when, and
 * what a page that's ready early, late, twice or not at all does to it.
 *
 * Two clocks run. [at] is the way in: the plate leaves the pocket and lies back as the stack, which then stands and
 * waits. [open] is the way out: the top plate unfolds into the page. It also runs backwards, when the page that was
 * ready goes again.
 *
 * The way in takes its time only while there's something to wait for. A page that's ready is on its own within 400 ms:
 * the plate hurries out of the pocket ([HURRY]) and unfolds, faster the less of the stack there is ([unfold]). Before
 * anything has moved there's nothing to finish, and the page just fades in ([vanished]).
 */
internal class LoadingClock {
    /** It's on screen, over the page. */
    var shown = true
        private set

    /** It covers a page that isn't there yet; false from the moment the page is ready, while it still unfolds. */
    val waiting get() = shown && !ready

    /** ms into the way in. 0, the picture on the launch splash, until [start]. */
    var at = 0f
        private set

    /** As [at], but it never stops for a page that's ready: the pocket falls away also under a plate that opens out of it. */
    var passed = 0f
        private set

    /** ms into the way out, or [CLOSED]. */
    var open = CLOSED
        private set

    /** How long the stack draws itself together before the plate lifts off. Nothing when the plate is still in the air. */
    var lead = LEAD
        private set

    /** How long the plate then takes to unfold. */
    var unfold = UNFOLD
        private set

    /** 0 to 1: all of it has faded off a page that was ready before the plate moved. */
    var vanished = 0f
        private set

    /** The page takes the touches now: nearly all of it is there, and it's where it will be. */
    val through get() = shown && ready && !folding && (open >= lead + unfold * THROUGH || vanished >= THROUGH)

    /** 0 to 1: the top plate is the dashed one. */
    var trouble = 0f
        private set

    /** 0 to 1: the words under the name are there. */
    var said = 0f
        private set

    /** Animations are off: one still picture, then the page. Also from now on, in the middle of one. */
    var still = false
        set(v) { field = v; if (v) { if (ready) finish() else settle() } }

    /** What [trouble] and [said] are on their way to. */
    var troubled = false
        set(v) { field = v; if (still || away) settle() }
    var says = false
        set(v) { field = v; if (still || away) settle() }

    private var started = false
    private var ready = false
    private var folding = false

    /** How long the plate goes on lying back once it opens in the air: none when it stands, and it never stops short. */
    private var glide = 0f

    /** Nobody is looking: whatever happens now has happened by the time someone does. */
    private var away = false

    /** The next frame differs from this one. */
    val moving get() = shown && started && !still && !away &&
        (at < STANDING || open != CLOSED || ready || trouble < 1f || !troubled || said < 1f)

    fun start() {
        started = true
        if (still || away) settle()
    }

    /** The page is there. A second time, or with nothing over the page, it changes nothing. */
    fun ready() {
        if (!shown) return
        ready = true
        folding = false
        if (still || away) finish()
    }

    /** The page isn't there, after all or any more. */
    fun cover() {
        ready = false
        if (!shown) {
            shown = true
            started = true
            at = STANDING
            passed = at
            lead = LEAD
            unfold = UNFOLD
            open = lead + unfold
        }
        folding = open != CLOSED
        if (still || away) settle()
    }

    fun leave() {
        away = true
        if (ready) finish() else settle()
    }

    fun comeBack() { away = false }

    fun step(ms: Float) {
        if (!moving) return
        // A page being built holds up the frames. The plates go on from where they are then, they don't jump.
        val dt = ms.coerceIn(0f, LONGEST_FRAME)
        val early = ready && open == CLOSED && at < MOVES
        vanished = towards(vanished, early, dt / VANISH)
        if (early) { if (vanished == 1f) finish(); return }
        passed += if (ready) dt * HURRY else dt
        at = when {
            open != CLOSED && !folding && lead == 0f -> at + if (glide > 0f) dt * exp(-open / glide) else 0f
            ready && at < RISEN -> minOf(at + dt * HURRY, RISEN)
            else -> at + dt
        }
        if (at > STANDING + ROUNDS) at -= ROUNDS
        when {
            folding -> { open -= dt * FOLD_SPEED; if (open <= 0f) { open = CLOSED; folding = false } }
            open != CLOSED -> { open += dt; if (open >= lead + unfold) return finish() }
            ready && at >= RISEN -> {
                open = 0f
                lead = if (at < LAID) 0f else LEAD
                if (at < RISEN + LONGEST_FRAME) at = RISEN // it stood when it came out, and that's how it opens
                unfold = if (at == RISEN) UNFOLD_STANDING_PLATE else if (lead == 0f) UNFOLD_IN_THE_AIR else UNFOLD
                glide = minOf(at - RISEN, GLIDE)
            }
        }
        if (at >= STANDING || ready) trouble = towards(trouble, troubled && !ready, dt / if (ready) LEAD else FADE)
        if (at >= STANDING) said = towards(said, says, dt / FADE)
    }

    private fun towards(v: Float, on: Boolean, by: Float) = if (on) minOf(1f, v + by) else maxOf(0f, v - by)

    /** The still picture of what's going on. */
    fun settle() {
        if (!shown) return
        at = maxOf(at, STANDING)
        passed = at
        open = CLOSED
        vanished = 0f
        folding = false
        trouble = if (troubled) 1f else 0f
        said = if (says) 1f else 0f
    }

    private fun finish() {
        shown = false
        ready = false
        folding = false
        open = CLOSED
        vanished = 0f
        troubled = false
        says = false
        trouble = 0f
        said = 0f
    }

    companion object {
        const val CLOSED = -1f

        /** The plate is out of the pocket: from here it can go anywhere. */
        const val RISEN = 330f

        /** It lies on the stack. */
        const val LAID = 900f

        /** The stack is whole and the light climbs. */
        const val STANDING = 1_590f
        const val LEAD = 60f

        /** The stack's top plate unfolds. One that's still in the air has further to go, and one that just came out of the pocket is the page's shape already. */
        const val UNFOLD = 320f
        const val UNFOLD_IN_THE_AIR = 360f
        const val UNFOLD_STANDING_PLATE = 260f

        /** Up to here it's the launch splash's picture. */
        const val MOVES = 90f
        const val VANISH = 120f

        /** How much faster the plate leaves the pocket once the page is ready. */
        const val HURRY = 2.5f
        const val THROUGH = 2 / 3f
        private const val FADE = 400f
        private const val FOLD_SPEED = 0.8f
        private const val GLIDE = 120f
        private const val LONGEST_FRAME = 50f

        /** How fast the light climbs, in radians a second. */
        const val LIGHT = 3.5f

        /** The light is where it was: [at] never gets too large for a Float to count single ms. */
        private const val ROUNDS = (20 * 2 * PI / LIGHT * 1000).toFloat()
    }
}
