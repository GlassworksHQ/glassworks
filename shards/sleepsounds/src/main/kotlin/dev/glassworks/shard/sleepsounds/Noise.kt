/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.sleepsounds

import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** A sound without an end, made as it plays: samples from -1 to 1. Not for two threads at once. */
internal interface Sound {
    fun next(): Float

    companion object {
        /** The sounds by the value the select and the settings use, which never changes. */
        val ALL: Map<String, (Int, Long) -> Sound> = linkedMapOf(
            "white" to { _, seed -> White(seed) },
            "pink" to { _, seed -> Pink(seed) },
            "brown" to { _, seed -> Brown(seed) },
            "rain" to { rate, seed -> Rain(rate, seed) },
            "waves" to { rate, seed -> Waves(rate, seed) },
        )

        /** [name] at [rate] samples a second; pink for a name nobody has. */
        fun of(name: String, rate: Int, seed: Long = System.nanoTime()): Sound = (ALL[name] ?: ALL.getValue("pink"))(rate, seed)
    }
}

/** Every frequency alike: a hiss. Quieter than the rest, because ears hear it louder. */
private class White(seed: Long) : Sound {
    private val random = Random(seed)
    override fun next() = (random.nextFloat() * 2 - 1) * 0.35f
}

/** Half the power for each octave up, close to what ears call even: Paul Kellet's filter. */
private class Pink(seed: Long) : Sound {
    private val random = Random(seed)
    private val b = FloatArray(7)

    override fun next(): Float {
        val w = random.nextFloat() * 2 - 1
        b[0] = 0.99886f * b[0] + w * 0.0555179f
        b[1] = 0.99332f * b[1] + w * 0.0750759f
        b[2] = 0.96900f * b[2] + w * 0.1538520f
        b[3] = 0.86650f * b[3] + w * 0.3104856f
        b[4] = 0.55000f * b[4] + w * 0.5329522f
        b[5] = -0.7616f * b[5] - w * 0.0168980f
        val out = b[0] + b[1] + b[2] + b[3] + b[4] + b[5] + b[6] + w * 0.5362f
        b[6] = w * 0.115926f
        return (out * 0.14f).coerceIn(-1f, 1f)
    }
}

/** Deeper still: a leaky sum of white noise, a far-off rumble. */
private class Brown(seed: Long) : Sound {
    private val random = Random(seed)
    private var sum = 0f

    override fun next(): Float {
        sum = (sum + 0.02f * (random.nextFloat() * 2 - 1)) / 1.02f
        return (sum * 3.5f).coerceIn(-1f, 1f)
    }
}

/** Pink noise for the downpour, and single drops on it: short tones that die away, each its own pitch and weight. */
private class Rain(private val rate: Int, seed: Long) : Sound {
    private val random = Random(seed)
    private val bed = Pink(seed + 1)
    private var level = 0f
    private var phase = 0.0
    private var step = 0.0
    private val fade = exp(-1.0 / (rate * 0.006)).toFloat()

    override fun next(): Float {
        if (random.nextInt(rate) < DROPS) {
            level = 0.08f + random.nextFloat() * 0.22f
            step = 2 * PI * (1200 + random.nextInt(2600)) / rate
        }
        level *= fade
        phase += step
        return (bed.next() * 0.75f + sin(phase).toFloat() * level).coerceIn(-1f, 1f)
    }

    private companion object { const val DROPS = 26 }
}

/** Brown and pink noise that swells and draws back, a wave every eleven seconds or so, no two quite alike. */
private class Waves(private val rate: Int, seed: Long) : Sound {
    private val random = Random(seed)
    private val deep = Brown(seed + 1)
    private val foam = Pink(seed + 2)
    private var at = 0
    private var length = rate * 11
    private var swell = 0f
    private var step = 0f

    override fun next(): Float {
        if (at >= length) {
            at = 0
            length = rate * 9 + random.nextInt(rate * 4)
        }
        // Up quicker than down, and never silent. It starts and ends each wave at the same level. Worked out a few hundred
        // times a second and straight lines between: a wave takes seconds, and a slow panel plays this all night.
        if (at % EVERY == 0) step = (sin(PI * Math.pow(minOf(1.0, (at + EVERY).toDouble() / length), 0.7)).toFloat() - swell) / EVERY
        swell += step
        at++
        return (deep.next() * (0.35f + 0.5f * swell) + foam.next() * (0.06f + 0.7f * swell * swell)).coerceIn(-1f, 1f)
    }

    private companion object { const val EVERY = 64 }
}
