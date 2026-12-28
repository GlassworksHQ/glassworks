/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import kotlin.math.cos
import kotlin.math.pow

/**
 * Everything on setup's stage that moves hangs on this one clock, so two moves that belong together never drift apart, and a
 * test or a mock-up can stop it at any moment. [to] takes a [Num] somewhere, [after] does something later; [advance] is a
 * frame. With [still], everything is where it's going at once. Plain Kotlin, main thread.
 */
internal class StageClock {
    /** A number that moves. */
    class Num(@JvmField var now: Float) {
        internal var from = 0f
        internal var target = now
        internal var begins = 0f
        internal var ms = 0f
        internal var ease: (Float) -> Float = LINEAR
        internal var end: (() -> Unit)? = null
        internal var started = false
        internal var moves = false

        /** Where it's going, or is. */
        val goal: Float get() = if (moves) target else now
    }

    private class Later(val at: Float, val tag: Int, val run: () -> Unit)

    var time = 0f
        private set

    /** How often it was cleared: a callback that does that ends the [advance] it's called from. */
    private var clears = 0

    /** Nothing takes any time: animations are off, or nobody can see it. */
    var still = false

    private val moving = ArrayList<Num>()
    private val later = ArrayList<Later>()

    val idle: Boolean get() = moving.isEmpty() && later.isEmpty()

    /** What's still to come: how many numbers move, the last of them until when, and how many things wait. */
    fun left() = listOf(moving.size, moving.maxOfOrNull { it.begins + it.ms }, later.size)

    fun to(n: Num, target: Float, ms: Float, ease: (Float) -> Float = OUT, delay: Float = 0f, end: (() -> Unit)? = null) {
        if (still || ms <= 0f && delay <= 0f) { set(n, target); end?.invoke(); return }
        n.target = target
        n.begins = time + delay
        n.ms = ms
        n.ease = ease
        n.end = end // the move this one replaces has no end to tell
        n.started = false
        if (!n.moves) { n.moves = true; moving += n }
    }

    fun set(n: Num, value: Float) {
        if (n.moves) { n.moves = false; moving -= n }
        n.end = null
        n.now = value
    }

    /** [run] in [ms]. [tag]: what [clear] calls off together. */
    fun after(ms: Float, tag: Int = 0, run: () -> Unit) {
        if (still) run() else later += Later(time + ms, tag, run)
    }

    fun clear(tag: Int) { later.removeAll { it.tag == tag } }

    /** Stops every move, drops everything waiting without firing callbacks, and rewinds the clock. */
    fun clear() {
        moving.forEach { it.moves = false; it.end = null }
        moving.clear()
        later.clear()
        time = 0f
        still = false
        clears++
    }

    /** [ms] go by. What's due on the way happens at its own time, so a long frame changes nothing but how often it's drawn. */
    fun advance(ms: Float) {
        val until = time + ms
        val was = clears
        while (true) {
            val next = later.filter { it.at <= until }.minByOrNull { it.at } ?: break
            later -= next
            step(maxOf(time, next.at))
            if (clears != was) return
            next.run()
            if (clears != was) return
        }
        step(until)
    }

    private fun step(at: Float) {
        time = at
        var i = 0
        while (i < moving.size) {
            val n = moving[i]
            if (time < n.begins) { i++; continue }
            if (!n.started) { n.started = true; n.from = n.now }
            val p = if (n.ms <= 0f) 1f else ((time - n.begins) / n.ms).coerceAtMost(1f)
            n.now = if (p >= 1f) n.target else n.from + (n.target - n.from) * n.ease(p)
            if (p < 1f) { i++; continue }
            n.moves = false
            moving.removeAt(i)
            n.end?.also { n.end = null }?.invoke()
        }
    }

    /** Everything is where it was going, and nothing is left to come. */
    fun finish() {
        var rounds = 0
        while (!idle && rounds++ < 64) advance(60_000f)
    }

    companion object {
        val LINEAR: (Float) -> Float = { it }
        val OUT: (Float) -> Float = { if (it >= 1f) 1f else 1f - (1f - it).pow(4) }
        val OUT3: (Float) -> Float = { 1f - (1f - it).pow(3) }
        val IN: (Float) -> Float = { it * it }

        /** Slow, fast, slow: the camera, and a plate that stands up. */
        val IN_OUT: (Float) -> Float = { if (it < .5f) 4 * it * it * it else 1f - (-2 * it + 2).pow(3) / 2f }
        val SMOOTH: (Float) -> Float = { it * it * (3 - 2 * it) }

        /** A touch past the spot and back, never a second time. */
        val SETTLE: (Float) -> Float = { if (it >= 1f) 1f else 1f - (1f - it).pow(3) * cos(it * 2.35f) }
    }
}
