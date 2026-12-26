/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The welcome's moves (#1878): the boot screen's stack draws breath, bursts into pieces of glass, and they come back
 * together as the mark. Every moment is a function of the time alone ([at]), from the same fixed set of pieces, so a
 * frame that comes late is simply the next moment, and a test or a mock-up can ask for any of them.
 *
 * No Android in it.
 */
class WelcomeMotion : WelcomeShow() {
    override val dearest = BURST + 0.3f
    override val busy = 1f..STILL
    override val start = START
    override val ready = READY
    override val settled = SWEEP + 1.5f

    // ---- the pieces, the same every time

    private class Chip(val plate: Int, val u: Float, val v: Float, val home: FloatArray, val way: FloatArray, val axis: FloatArray, val spin: Float, val back: Float, val swing: Float)
    private class Splinter(val way: FloatArray, val far: Float, val size: Float, val axis: FloatArray, val spin: Float, val hue: Float, val light: Float)
    private class Speck(val x: Float, val y: Float, val z: Float, val far: Float, val size: Float, val hue: Float, val beat: Float, val phase: Float, val stays: Boolean)
    private class Drawn(val x: Float, val y: Float, val far: Float, val at: Float, val size: Float, val hue: Float)
    private class Pane(val way: FloatArray, val size: Float, val spin: Float, val axis: FloatArray, val hue: Float)
    private class Moon(val at: Float, val far: Float, val up: Float, val size: Float, val axis: FloatArray, val spin: Float, val speed: Float)

    private var seed = 11L
    private fun next(): Float { seed = seed * 16807L % 2147483647L; return (seed.toDouble() / 2147483647.0).toFloat() }
    private fun next(a: Float, b: Float) = a + (b - a) * next()
    private fun axis(): FloatArray { val x = next(-1f, 1f); val y = next(-1f, 1f); val z = next(-1f, 1f); val l = sqrt(x * x + y * y + z * z).let { if (it == 0f) 1f else it }; return floatArrayOf(x / l, y / l, z / l) }
    private fun way() = if (next() < 0.5f) -1f else 1f

    private val chips = List(48) { n ->
        val p = n / 16; val a = n / 4 % 4; val b = n % 4
        val u = -22.5f + 15f * a; val v = -22.5f + 15f * b
        val home = FloatArray(3) { E1[it] * u + E2[it] * v + UP[it] * (1 - p) * GAP }
        val ty = home[1] * 1.3f + next(-14f, 14f); val tx = home[0] + next(-14f, 14f)
        val th = atan2(ty, tx) + next(-0.35f, 0.35f)
        val q = sqrt(next(0.12f, 1f))
        val out = floatArrayOf(cos(th) * q, sin(th) * q * 0.95f, next(-0.8f, 0.86f))
        val k = axis(); val w = next(3f, 8f) * way()
        Chip(p, u / 30f, v / 30f, home, out, k, w, BACK[p] + next(0f, 0.22f), next(-90f, 90f))
    }
    private val loose = List(SPLINTERS) {
        val th = next(0f, TURN)
        val d = floatArrayOf(cos(th), sin(th), next(-0.5f, 1.5f))
        val far = next(0.8f, 2.3f); val s = next(1.8f, 9f); val k = axis(); val w = next(4f, 14f) * way()
        Splinter(d, far, s, k, w, next(), next(0.7f, 1.5f))
    }
    private val dust = List(DUST) { i ->
        val th = next(0f, TURN); val z = next(-1f, 1f)
        Speck(cos(th), sin(th), z, next().pow(0.7f) * 1.35f + 0.05f, next(0.7f, 2.1f), next(), next(0.5f, 2f), next(0f, TURN), i < STAYING)
    }
    private val breath = List(BREATH) {
        val th = next(0f, TURN)
        Drawn(cos(th), sin(th) * 0.8f, next(0.25f, 1f), next(1.05f, 1.72f), next(0.7f, 1.6f), next())
    }
    private val panes = PANES.mapIndexed { i, a -> Pane(floatArrayOf(a[0], a[1], a[2]), a[3], a[4], axis(), i / 6f) }
    private val moons = List(6) { i ->
        val a = i * 1.047f + next(-0.3f, 0.3f)
        Moon(a, next(62f, 92f), next(-24f, 30f), next(2.2f, 4.6f), axis(), next(0.4f, 1.1f), next(0.16f, 0.26f))
    }

    // ---- the camera

    private val cam = FloatArray(9)
    private val e1 = FloatArray(3)
    private val e2 = FloatArray(3)
    private val up = FloatArray(3)
    private val half = FloatArray(3)
    private val c = FloatArray(3)
    private val h = FloatArray(3)
    private val a1 = FloatArray(3)
    private val a2 = FloatArray(3)

    private fun turnCamera(yaw: Float, pitch: Float) {
        // About the stack's own upright, then about the screen's width.
        val co = cos(yaw); val si = sin(yaw); val d = 1f - co
        val (x, y, z) = UPRIGHT
        val r = scratch
        r[0] = co + x * x * d; r[1] = x * y * d - z * si; r[2] = x * z * d + y * si
        r[3] = y * x * d + z * si; r[4] = co + y * y * d; r[5] = y * z * d - x * si
        r[6] = z * x * d - y * si; r[7] = z * y * d + x * si; r[8] = co + z * z * d
        val cp = cos(pitch); val sp = sin(pitch)
        for (k in 0..2) { cam[k] = r[k]; cam[3 + k] = cp * r[3 + k] - sp * r[6 + k]; cam[6 + k] = sp * r[3 + k] + cp * r[6 + k] }
    }
    private val scratch = FloatArray(9)

    private fun see(v: FloatArray, out: FloatArray) {
        val x = v[0]; val y = v[1]; val z = v[2]
        for (k in 0..2) out[k] = cam[3 * k] * x + cam[3 * k + 1] * y + cam[3 * k + 2] * z
    }

    /** [v] turned by [a] about [k]. */
    private fun turn(v: FloatArray, k: FloatArray, a: Float, out: FloatArray) {
        val co = cos(a); val si = sin(a)
        val d = (k[0] * v[0] + k[1] * v[1] + k[2] * v[2]) * (1f - co)
        val x = k[1] * v[2] - k[2] * v[1]; val y = k[2] * v[0] - k[0] * v[2]; val z = k[0] * v[1] - k[1] * v[0]
        out[0] = v[0] * co + x * si + k[0] * d; out[1] = v[1] * co + y * si + k[1] * d; out[2] = v[2] * co + z * si + k[2] * d
    }

    // ---- the glass, kept until it's sorted

    private val glass = FloatArray(FLOATS * MOST_GLASS)
    private val far = FloatArray(MOST_GLASS)
    private val order = IntArray(MOST_GLASS)
    private var panesLeft = 0

    /**
     * A square of glass around [c], [size] to each side along [a1] and [a2]. [body]: how solid it is; [color]: its color
     * over the dark; [light]; [alpha]. [round] and [edge]: its corners and its edge's weight, as parts of its half;
     * [soft]: out of focus; [edgeAlpha]. [u], [v], [part]: which part of a plate it is, for the color across it; [glint]:
     * the light it throws back, or one of the kinds below. [mirror]: how much it glints as it turns. [over]: which of the
     * whole plates is on top, where none is nearer.
     */
    private fun put(size: Float, body: Float, color: Float, light: Float, alpha: Float, round: Float, edge: Float, soft: Float, edgeAlpha: Float, u: Float, v: Float, part: Float, glint: Float, mirror: Float, over: Int = 0) {
        val z = c[2] * depth
        if (FOCUS - z < 90f || panesLeft >= MOST_GLASS) return
        val k = FOCUS / (FOCUS - z)
        val nx = a1[1] * a2[2] - a1[2] * a2[1]; val ny = a1[2] * a2[0] - a1[0] * a2[2]; val nz = a1[0] * a2[1] - a1[1] * a2[0]
        val l = sqrt(nx * nx + ny * ny + nz * nz).let { if (it == 0f) 1f else it }
        val g = (abs(nx * half[0] + ny * half[1] + nz * half[2]) / l).pow(26)
        val blur = soft + if (depth > 0f) max(0f, abs(z) - 140f) / 2600f * min(1f, 30f / (size * k)) else 0f
        val near = if (z > 430f) 1f - part(z, 430f, 780f) else 1f
        val i = panesLeft++
        far[i] = z + over * 0.01f
        order[i] = i
        write(glass, i, size, body, color, light, alpha * near, round, edge, blur, edgeAlpha, u, v, part, if (glint < 0f) glint else glint + g * mirror)
    }

    private fun write(to: FloatArray, i: Int, size: Float, body: Float, color: Float, light: Float, alpha: Float, round: Float, edge: Float, soft: Float, edgeAlpha: Float, u: Float, v: Float, part: Float, glint: Float) {
        var o = i * FLOATS
        for (k in 0..2) to[o++] = c[k]
        for (k in 0..2) to[o++] = a1[k] * size
        for (k in 0..2) to[o++] = a2[k] * size
        to[o++] = body; to[o++] = color; to[o++] = light; to[o++] = alpha
        to[o++] = round; to[o++] = edge; to[o++] = soft; to[o++] = edgeAlpha
        to[o++] = u; to[o++] = v; to[o++] = part; to[o] = glint
    }

    /** A speck of light at ([x], [y]) from the stack's middle, drawn out along ([vx], [vy]). */
    private fun spark(x: Float, y: Float, vx: Float, vy: Float, size: Float, hue: Float, white: Float, alpha: Float) {
        if (count >= MOST) return
        val l = hypot(vx, vy)
        val nx = if (l > 0.001f) vx / l else 1f
        val ny = if (l > 0.001f) vy / l else 0f
        val long = size + min(l, 90f)
        c[0] = x; c[1] = y; c[2] = 0f
        a1[0] = nx * long; a1[1] = ny * long; a1[2] = 0f
        a2[0] = -ny * size; a2[1] = nx * size; a2[2] = 0f
        write(pieces, count++, 1f, hue, white, 1f, alpha, -1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
    }

    private fun sortGlass() {
        // Nearly sorted from one frame to the next, and never many.
        for (i in 1 until panesLeft) {
            val k = order[i]; val z = far[k]
            var j = i - 1
            while (j >= 0 && far[order[j]] > z) { order[j + 1] = order[j]; j-- }
            order[j + 1] = k
        }
        for (i in 0 until panesLeft) {
            if (count >= MOST) return
            System.arraycopy(glass, order[i] * FLOATS, pieces, count++ * FLOATS, FLOATS)
        }
    }

    override fun at(t: Float, gone: Float) {
        val s = layout
        val w = s.width; val hh = s.height
        val since = t - BURST
        val left = gone >= 0f
        val go = if (left) smoother(part(gone, 0.04f, 0.84f)) else 0f
        val inhale = smooth(part(t, 1.12f, BURST - 0.06f))
        val blown = t >= BURST
        val rest = smooth(part(t, HANG, LOCK))
        count = 0
        panesLeft = 0
        cx = mix(mix(s.boot.x, s.rest.x, rest), s.next.x, go)
        cy = mix(mix(s.boot.y, s.rest.y, rest), s.next.y, go)
        val unit = mix(mix(s.boot.unit, s.rest.unit, rest), s.next.unit, go)
        val shake = if (blown) 9f * exp(-5.5f * since) else inhale * inhale * 1.6f
        cx += shake * sin(t * 97f)
        cy += shake * sin(t * 83f + 1f)
        depth = if (blown) mix(1f, 0.32f, rest) * (1f - go) else inhale * 0.25f
        val settle = smooth(part(t, LOCK, LOCK + 1.2f)) * (1f - go)
        // They come home a little too close, and open once. The light has one peak, as they meet.
        val met = max(0f, t - LOCK)
        press = if (!blown) 0f else 0.2f * if (t < LOCK) smooth(part(t, 3.9f, LOCK)) else (1f + 7f * met) * exp(-7f * met)
        peak = if (!blown) 0f else if (t < LOCK) smooth(part(t, LOCK - 0.09f, LOCK)) else exp(-4.2f * met)
        merge = if (blown && t < LOCK) smooth(part(t, LOCK - 0.2f, LOCK)) else 0f
        val yaw = (if (blown) -PI.toFloat() / 2f * (1f - inOut(part(t, BURST + 0.05f, 4.6f))) else 0f) + settle * 0.05f * sin(t * 0.7f)
        val pitch = if (blown) -0.42f * exp(-1.1f * since) * smooth(part(since, 0f, 0.35f)) * (1f - rest) else 0f
        turnCamera(yaw + settle * leanX * 0.46f, pitch - settle * leanY * 0.26f)
        // The light the pieces throw back: half way between where it comes from and who looks.
        val lx = -0.5f + 0.5f * sin(t * 1.3f) + settle * leanX * 0.9f
        val ly = -0.75f + settle * leanY * 0.6f
        val ll = sqrt(lx * lx + ly * ly + 0.8f * 0.8f)
        half[0] = lx / ll; half[1] = ly / ll; half[2] = 0.8f / ll + 1f
        val hl = sqrt(half[0] * half[0] + half[1] * half[1] + half[2] * half[2])
        for (k in 0..2) half[k] /= hl
        see(E1, e1); see(E2, e2); see(UP, up)

        if (!blown) for (k in breath) {
            val u = part(t, k.at, k.at + 0.34f + 0.2f * k.far)
            if (u <= 0f || u >= 1f) continue
            val r = (1f - u * u * u) * k.far * min(w, hh) * 0.62f
            val v = 3f * u * u * k.far * 26f
            spark(k.x * r, k.y * r, k.x * v, k.y * v, k.size, k.hue, 0.4f + 0.5f * u, sin(PI.toFloat() * min(1f, u * 1.1f)) * 0.85f)
        }
        whole(t, gone, left, unit, blown, inhale, settle, go)
        if (blown) flying(t, since, gone, unit, w, hh)
        sortGlass()
        if (blown) drift(t, since, go, settle, w, hh)
        light(t, since, blown, inhale, rest, go, settle, w, hh)
    }

    private var press = 0f
    private var peak = 0f

    /** How far the lower plate [i]'s own float has it, in units: the boot's, on from where it stood still, and slower later. */
    private fun afloat(i: Int, t: Float, blown: Boolean, inhale: Float, settle: Float, go: Float): Float {
        if (blown) {
            // From rest, and less than before: it's home.
            val u = max(0f, t - LOCK)
            return smooth(part(u, 0.35f, 2.4f)) * ((2 - i) * 1.5f * (0.5f - 0.5f * cos(u * 1.5f)) + 1.4f * sin(u * 0.87f)) * (1f - go)
        }
        val ease = smooth(part(t, START, START + 0.7f))
        return (bootFloat(i, BOOT_AT) + ease * (bootFloat(i, BOOT_AT + t - START) - bootFloat(i, BOOT_AT))) * (1f - inhale)
    }

    /** The three plates, whole. */
    private fun whole(t: Float, gone: Float, left: Boolean, unit: Float, blown: Boolean, inhale: Float, settle: Float, go: Float) {
        for (i in 0..2) {
            if (blown && t < LOCK) continue
            var lift: Float; var size = 30f; val body: Float; val color: Float; val edge: Float; var shine = 1f; var glint: Float; var empty = 0f
            var weight = 0.037f; var ink = false
            if (!blown) {
                lift = (1 - i) * mix(GAP, 4.2f, inhale) + afloat(i, t, false, inhale, settle, go)
                size = 30f * (1f - 0.1f * inhale)
                body = if (i > 0) inhale else 1f
                color = mix(if (i > 0) 0f else BOOT_COLOR, 1f, inhale)
                edge = mix(BOOT_LINE[i], 1f, inhale)
                shine = 1f + inhale * 0.55f + if (inhale > 0.9f) 0.12f * sin(t * 60f) else 0f
                glint = inhale * inhale * 0.55f
                // The boot draws the lower two as outlines in the light ink, twice as heavy as an edge of glass.
                if (i > 0) { weight = mix(BOOT_WEIGHT, 0.037f, inhale); ink = inhale < 0.5f }
            } else {
                lift = (1 - i) * GAP * (1f - press) + afloat(i, t, true, inhale, settle, go)
                if (left) empty = smooth(part(gone, 0.02f + 0.075f * i, 0.22f + 0.075f * i))
                body = 1f
                color = SOLID[i]
                edge = 1f
                glint = 0.44f * peak
                shine = 1f + 0.16f * peak
            }
            for (k in 0..2) { c[k] = up[k] * lift * unit; a1[k] = e1[k]; a2[k] = e2[k] }
            // They slide over each other as they lean.
            if (blown) { c[0] -= leanX * (1 - i) * 1.7f * unit * settle; c[1] -= leanY * (1 - i) * 1.1f * unit * settle }
            // The light runs out of a plate, and leaves its outline.
            if (ink) glint = INK else if (empty > 0f) glint = RUNS_OUT + empty
            if (empty < 1f) put(size * unit, body, color, shine, 1f, 0.3f, weight, 0f, edge, 0f, 0f, 1f, glint, 0f, 2 - i)
            if (empty > 0f) put(size * unit, 0f, 0f, 1f, 1f, 0.3f, EMPTY_WIDTH, 0f, EMPTY, 0f, 0f, 1f, EMPTIES - empty, 0f, 2 - i)
        }
    }

    /** What the burst threw out: the plates' own pieces, which come back, and the rest, which doesn't. */
    private fun flying(t: Float, since: Float, gone: Float, unit: Float, w: Float, hh: Float) {
        val out = 1f - exp(-5.2f * since)
        val drift = 0.055f * since
        val rx = w * 0.54f; val ry = hh * 0.56f
        val hot = exp(-3.2f * since)
        for (k in chips) {
            if (t >= LOCK) continue
            val e = inOut(part(t, k.back, LOCK - 0.02f))
            val q = out + drift
            for (j in 0..2) h[j] = k.home[j] * unit
            c[0] = h[0] * 0.3f + k.way[0] * rx * q
            c[1] = h[1] * 0.3f + k.way[1] * ry * q
            c[2] = k.way[2] * 430f * q
            for (j in 0..2) h[j] -= UP[j] * (1 - k.plate) * GAP * press * unit
            see(h, a1)
            val b0 = 1f - exp(-9f * since)
            for (j in 0..2) c[j] = mix(mix(a1[j], c[j], b0), a1[j], e)
            val sw = sin(PI.toFloat() * e) * k.swing
            c[0] += sw * 0.9f * cos(e * 3f)
            c[1] -= abs(sw) * 0.35f
            val an = k.spin * (1f - exp(-1.5f * since)) * (1f - e) + (1f - e) * since * 0.35f * if (k.spin < 0f) -1f else 1f
            turn(e1, k.axis, an, a1); turn(e2, k.axis, an, a2)
            put(7.5f * unit * mix(1.55f, 1f, e), mix(0.42f, 1f, e), mix(1f, SOLID[k.plate], e), 1.05f + 0.6f * hot + 0.15f * sin(PI.toFloat() * e), 1f,
                mix(0.3f, 0.06f, e), mix(0.075f, 0.05f, e), 0f, mix(1f, 0.35f, e), k.u, k.v, 0.25f, 0.45f * hot + 0.44f * peak, 0.8f)
        }
        val a = 1f - part(since, 1.1f, 2.3f)
        if (a > 0f) {
            val warm = exp(-2.6f * since)
            for (n in 0 until min(level.splinters, loose.size)) {
                val k = loose[n]
                val q = (out + 0.25f * since) * k.far
                val an = k.spin * (1f - exp(-1.3f * since))
                turn(e1, k.axis, an, a1); turn(e2, k.axis, an, a2)
                c[0] = k.way[0] * rx * q; c[1] = k.way[1] * ry * q; c[2] = k.way[2] * 430f * q
                put(k.size * unit, 0.45f, 1f, k.light + 0.6f * warm, a, 0.3f, 0.09f, 0f, 1f, k.hue * 1.4f - 0.7f, 0.2f, 0.2f, 0.5f * warm, 0.9f)
            }
        }
        val near = part(since, 0.12f, 0.55f) * (1f - part(t, 3.1f, 4.1f))
        if (near > 0f) for (k in panes) {
            val q = out + 0.16f * since
            val an = k.spin * (1.2f + since * 0.55f)
            turn(e1, k.axis, an, a1); turn(e2, k.axis, an, a2)
            c[0] = k.way[0] * rx * 1.05f * q; c[1] = k.way[1] * ry * 1.1f * q; c[2] = k.way[2] * 430f * min(1f, out)
            put(k.size * unit, 0.2f, 1f, 1f, near, 0.3f, 0.035f, 0.13f, 0.55f, k.hue * 1.6f - 0.8f, 0.1f, 0.3f, 0f, 0.35f)
        }
        val ex = max(gone, 0f)
        val around = smooth(part(t, 4.4f, 5.6f)) * (1f - smooth(part(ex, 0f, 0.5f)))
        if (around > 0f) for (k in moons) {
            val at = k.at + t * k.speed
            val r = k.far * (1f + (1f - around) * 1.6f + part(ex, 0f, 0.6f) * 2f)
            for (j in 0..2) h[j] = (E1[j] * r * cos(at) * 0.8f + E2[j] * r * sin(at) * 0.8f + UP[j] * k.up) * unit
            see(h, c)
            if (c[1] > 0f) c[1] *= 0.5f // off the title
            turn(e1, k.axis, t * k.spin, a1); turn(e2, k.axis, t * k.spin, a2)
            put(k.size * unit, 0.55f, 1f, 1f, around * 0.8f, 0.3f, 0.1f, 0f, 0.9f, 0f, 0f, 0.4f, 0f, 0.8f)
        }
    }

    private fun drift(t: Float, since: Float, go: Float, settle: Float, w: Float, hh: Float) {
        val out = 1f - exp(-4.4f * since)
        val v = 4.4f * exp(-4.4f * since) * 0.02f
        val leaves = part(t, 3f, 4.4f)
        val dims = mix(1f, 0.42f, part(t, 3f, 4.6f)) * (1f - go * 0.6f)
        for (n in 0 until min(level.specks, dust.size)) {
            val k = dust[n]
            val i = (if (k.stays) dims else 1f - leaves) * (0.55f + 0.45f * sin(t * k.beat * 2f + k.phase))
            if (i <= 0.01f) continue
            val q = k.far * (out + 0.035f * since)
            val z = 1f + k.z * 0.35f * out
            val sway = if (k.stays) 6f else 0f
            spark(k.x * w * 0.62f * q * z + sway * sin(t * 0.3f + k.phase) - leanX * settle * 14f * (1f + k.z), k.y * hh * 0.7f * q * z + sway * cos(t * 0.27f + k.phase) - leanY * settle * 10f * (1f + k.z),
                k.x * w * k.far * v, k.y * hh * k.far * v, k.size * (1f + 0.35f * k.z), k.hue, 0.55f, i * 0.9f)
        }
    }

    private fun light(t: Float, since: Float, blown: Boolean, inhale: Float, rest: Float, go: Float, settle: Float, w: Float, hh: Float) {
        ring(0, t - BURST, 2.1f, 34f, 58f, 0.95f, w, hh)
        ring(1, t - BURST - 0.09f, 1.5f, 70f, 26f, 0.22f, w, hh)
        ring(2, t - LOCK, 1.8f, 30f, 0f, 0.30f, w, hh) // only light: nothing jumps as they meet
        ring(3, -1f, 1f, 1f, 0f, 0f, w, hh)
        flare = if (blown) 1.25f * exp(-3.4f * since) + 0.06f * peak else inhale * inhale * 0.5f
        rays = if (blown) 1.7f * exp(-1.5f * since) * (1f - rest) + 0.34f * peak else inhale * 0.3f
        flash = if (blown) 0.5f * exp(-14f * since) else 0f
        exposure = if (blown) 1f else 1f - 0.12f * inhale
        halo = if (blown) 0.55f else 0.45f
        sweep = if (t < LOCK) -9f else mix(-1.55f, 2.05f, smooth(part(t, SWEEP, SWEEP + 1.4f))) + leanX * 1.9f * settle
        val apart = inOut(part(since, -0.02f, 1.5f))
        lights[0] = mix(cx, 0f, apart); lights[1] = mix(cy, 0f, apart)
        lights[2] = mix(cx, w, apart); lights[3] = mix(cy, hh, apart)
        val on = if (blown) 1f else 0f
        // The corners' part ends with the burst: as the stack comes together it's the lamp's light, and only that.
        val corners = 1f - smooth(part(t, HANG, LOCK + 0.7f))
        lit[0] = on * (0.24f * corners + 0.5f * exp(-1.7f * since))
        lit[1] = on * (0.25f * corners + 0.5f * exp(-1.7f * since))
        through = smooth(part(t, BEHIND + 0.1f, LAMP))
        lit[2] = on * (0.10f * (1f - go) + 0.35f * exp(-1.6f * since)) + inhale * (1f - on) * 0.22f
    }

    private fun ring(i: Int, u: Float, speed: Float, width: Float, bend: Float, bright: Float, w: Float, hh: Float) {
        val o = i * 4
        if (u < 0f || u > 1.6f) { rings[o] = -1e4f; rings[o + 1] = 1f; rings[o + 2] = 0f; rings[o + 3] = 0f; return }
        rings[o] = hypot(w, hh) * (1f - exp(-speed * u))
        rings[o + 1] = width * (1f + u * 2.2f)
        rings[o + 2] = bend * exp(-2.6f * u)
        rings[o + 3] = bright * exp(-3.4f * u)
    }

    companion object {
        const val SPLINTERS = 64
        const val DUST = 300
        private const val STAYING = 46
        private const val BREATH = 110
        private const val MOST_GLASS = 160

        /** When it bursts, how long the pieces hang in the air, and when all three plates are whole again. */
        const val BURST = 2.05f
        const val HANG = 3.2f
        const val LOCK = 4.6f
        private val BACK = floatArrayOf(3.5f, 3.32f, 3.15f)

        /** Where the boot screen's last picture is: it's on screen for a while already, so it needn't stand much longer. */
        const val START = 0.6f

        /** Once the mark is whole: the title, the button, and one light that runs over the plates. Little moves after [STILL]. */
        const val TITLE = 4.68f
        const val READY = 4.94f
        const val STILL = 5.6f
        const val SWEEP = LOCK - 0.25f

        /** Setup's lamp comes on under the stack a moment before it's whole, and shows through this picture from here on. What's behind it is ready a little sooner. */
        const val LAMP = LOCK - 0.12f
        const val BEHIND = LAMP - 0.5f

        /** An empty layer's outline: how strong, and its half width as a part of the plate's half. Setup's stack draws the same. */
        const val EMPTY = 0.36f
        const val EMPTY_WIDTH = 0.017f

        /** The camera's distance, dp. */
        const val FOCUS = 900f

        /** Instead of a glint (piece.frag): an outline in the light ink, one that comes as its plate runs empty, and that plate. */
        const val INK = -0.25f
        const val EMPTIES = -1f
        const val RUNS_OUT = 2f

        // The stack in space: a plate's two edges, its upright, and that upright as a direction.
        private val E1 = floatArrayOf(0.866f, 0.5f, 0.7071f)
        private val E2 = floatArrayOf(-0.866f, 0.5f, 0.7071f)
        private val UP = floatArrayOf(0f, -1f, 0.7071f)
        private val UPRIGHT = floatArrayOf(0f, -0.8165f, 0.5774f)
        private const val GAP = 19f

        /** How much color each pane has, the top one first. The plain one ends with the same. */
        val SOLID = floatArrayOf(0.95f, 0.62f, 0.42f)

        /** The boot's own look at rest (branding/boot/stack.py W and TRANS): the lower outlines 5 units wide, the top plate's color. */
        private val BOOT_LINE = floatArrayOf(1f, 0.45f, 0.2f)
        private const val BOOT_WEIGHT = 2.5f / 30f
        private const val BOOT_COLOR = 0.66f

        /** The boot's last picture is its float 0.8 s in (stack.py `float_`). */
        const val BOOT_AT = 0.8f

        /** stack.py `float_`: how far plate [i] floats over its place [u] seconds into it, in units. */
        fun bootFloat(i: Int, u: Float): Float {
            val w = TURN / 3.6f
            return smooth((u / 0.8f).coerceIn(0f, 1f)) * ((2 - i) * 4f * (0.5f - 0.5f * cos(w * u - i * 0.6f)) + 6f * sin(w * u * 0.5f))
        }

        private val PANES = listOf(
            floatArrayOf(-0.62f, 0.5f, 0.62f, 30f, 1.1f), floatArrayOf(0.7f, -0.46f, 0.7f, 36f, -0.8f), floatArrayOf(0.36f, 0.72f, 0.55f, 22f, 1.4f),
            floatArrayOf(-0.42f, -0.68f, 0.5f, 18f, -1.3f), floatArrayOf(0.95f, 0.3f, 0.42f, 24f, 0.9f), floatArrayOf(-1f, -0.12f, 0.36f, 20f, -1f))

        private const val TURN = (2 * PI).toFloat()
        fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

        /** How far [t] is from [a] to [b], 0 to 1. */
        fun part(t: Float, a: Float, b: Float) = ((t - a) / (b - a)).coerceIn(0f, 1f)
        fun smooth(x: Float) = x * x * (3f - 2f * x)
        fun smoother(x: Float) = x * x * x * (x * (x * 6f - 15f) + 10f)
        fun inOut(x: Float) = if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).pow(3) / 2f
        fun outQuint(x: Float) = 1f - (1f - x).pow(5)
    }
}
