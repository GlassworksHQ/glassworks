/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import dev.glassworks.platform.AppWindow
import dev.glassworks.setup.StageClock.Companion.IN
import dev.glassworks.setup.StageClock.Companion.IN_OUT
import dev.glassworks.setup.StageClock.Companion.LINEAR
import dev.glassworks.setup.StageClock.Companion.OUT
import dev.glassworks.setup.StageClock.Companion.OUT3
import dev.glassworks.setup.StageClock.Companion.SETTLE
import dev.glassworks.setup.StageClock.Companion.SMOOTH
import dev.glassworks.setup.StageClock.Num
import dev.glassworks.setup.StagePaint.Companion.COS30
import dev.glassworks.setup.StagePaint.Companion.mix
import dev.glassworks.setup.StagePaint.Companion.smooth
import dev.glassworks.ui.Bakery
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LineIcon
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.SetupLight
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The stack of plates beside setup's words (#1878), and what it does with them. Each empty plate stands up, turns to face
 * you with something to scan or to look at, and lies down lit once the panel has it: your home, you, your dashboard. The
 * last one opens into the real dashboard ([unfold]).
 *
 * The setup screen says what there is ([show]) and this finds the way there from what was: [Scene] is the same for a redraw
 * every couple of seconds, and nothing moves twice. Where things are on each screen is [StageShape]'s, how glass looks
 * [StagePaint]'s, and everything that moves hangs on one [StageClock]. With animations off each scene is its own last
 * picture. Not read out: the words beside it say all of it. Main thread.
 *
 * Glassworks Pocket's setup has this same stack, and puts it where its own words leave room ([stand]).
 */
class SetupStage(context: Context) : View(context) {
    /** What the stack holds up. */
    sealed interface Held {
        /** A code to scan. [opened]: a phone has it, and the plate shows that instead. */
        data class Code(val picture: Bitmap, val opened: Boolean = false, val radius: Float = .085f) : Held {
            constructor(plate: dev.glassworks.ui.QrCode.Plate, opened: Boolean = false) : this(plate.picture, opened, plate.radius)
        }

        /** A phone with [picture] on it. */
        data class Phone(val picture: PhonePicture) : Held

        /** The dashboard called [name]. Another name turns the plate around. */
        data class Dashboard(val picture: Bitmap, val name: String) : Held
    }

    enum class Camera { REST, BIG, SMALL, KEYBOARD, END }

    /** What there is to see at a step. */
    data class Scene(
        /** How many plates are lit, from the bottom up. */
        val plates: Int = 0,
        val held: Held? = null,
        /** The panel looks for something: rings go out over the floor. */
        val seeks: Boolean = false,
        val camera: Camera = Camera.REST,
        /** Your home's name and yours, beside their plates. */
        val names: List<String> = emptyList(),
        /** The devices around the stack: null for none, else whether they're linked to it. */
        val linked: Boolean? = null,
        /** Something went wrong: the light goes low. */
        val trouble: Boolean = false,
    )

    private val clock = StageClock()
    // SetupOverlay stays in the activity even when setup is never shown. Only a drawing needs these pictures.
    private var painter: StagePaint? = null
    private val paint get() = painter ?: StagePaint().also { painter = it }
    private val dp = resources.displayMetrics.density

    /** What this panel can hold of its movement. */
    var can: Set<SetupMove> = SetupMove.ALL

    var shape: StageShape = StageShape.of(960f, 480f)
        set(v) {
            if (v === field) return
            field = v
            devices = emptyList() // they stand elsewhere now
            settle()
            if (lampCame && scene == null) lampComes(still = true) // the welcome is up, and has another size
        }

    // ---- what there is now

    /** The camera: where the stack's middle is, how large, how far its plates are apart, and whether it's there: not before a scene or the welcome brings it. */
    private val camX = Num(0f); private val camY = Num(0f); private val camU = Num(1f); private val gap = Num(GAP); private val camA = Num(0f)
    private var settledUnit = camU.now
    private var landingUnit = camU.now

    /** Where the stack is when whoever shows it puts it there itself ([stand]); null: where [shape] has it. */
    private var own: PlateStack.Place? = null
    private val restX get() = own?.let { it.left + 60 * it.unit } ?: (shape.rest.x * dp)
    private val restY get() = own?.let { it.top + 60 * it.unit } ?: (shape.rest.y * dp)
    private val restU get() = own?.unit ?: (shape.rest.unit * dp)

    /** How much there is of the last plate. */
    private val last = Num(1f)

    private class Plate {
        val lit = Num(0f); val drop = Num(0f); val flash = Num(0f); val sweep = Num(-1f); val label = Num(0f)
        var name = ""
    }
    private val plates = List(3) { Plate() }

    private val glow = Num(0f)
    private val seeking = Num(0f)
    private val labels = Num(1f)
    private val floats = Num(0f)
    private val sparks = Num(0f)

    /**
     * The lamp under the stack: how far its light reaches (0 to 1), that it's on, where its line stands and how long that is;
     * how much of the line there is, and how high its light climbs. Its light itself is [lamp]'s.
     */
    private val level = Num(0f); private val lampOn = Num(1f); private val lampX = Num(0f); private val lampY = Num(0f)
    private val lampLong = Num(0f); private val lampShows = Num(1f); private val lampFlat = Num(1f)

    /** The light behind all of it goes along with the scenes. */
    var lamp: SetupLamp? = null
        set(v) { field = v; v?.level(level.goal); v?.let(::light) }

    /** How far the light reaches now, for whoever draws it. */
    val lampLevel: Float get() = level.now

    // What's held up: 0 lying as plate [from], 1 standing.
    private var held: Held? = null
        set(v) { field = v; painted() }
    private var from = 1
    private val up = Num(0f); private val upA = Num(0f); private val picture = Num(0f); private val cone = Num(0f); private val lum = Num(.25f)
    private val opened = Num(0f); private val turn = Num(1f); private val comes = Num(1f); private val upFlash = Num(0f); private val upSweep = Num(-1f); private val full = Num(0f)
    /** The picture that was there before, while it turns over or fades into the one that's held. */
    private var before: Bitmap? = null
        set(v) { field = v; painted() }

    /** Its paint keeps the pictures it still draws, and no other: each is about a megabyte. */
    private fun painted() {
        val now = when (val h = held) { is Held.Dashboard -> h.picture; is Held.Code -> h.picture; else -> null }
        painter?.only(now, before, real)
    }

    /** It goes back into a plate that stays lit meanwhile: the phone, into yours. */
    private var folding = false

    /** What was held up is on its way down. A name that comes meanwhile, or any other news, doesn't stop it. */
    private var goesDown = false

    private class Ring(val back: Boolean, val ms: Float, val far: Float, val born: Float) { var kill = Float.MAX_VALUE }
    private val rings = ArrayList<Ring>()

    private class Chip(val icon: LineIcon) { val t = Num(0f); val gone = Num(0f); var on = false; val drawn = icon.drawable(Color.BLACK) }
    private var chips = emptyList<Chip>()

    private class Device(val icon: LineIcon, val x: Float, val y: Float) { val t = Num(0f); val line = Num(0f); val gone = Num(0f); val spark = Num(0f); val drawn = icon.drawable(0xFFA1A1AA.toInt()) }
    private var devices = emptyList<Device>()

    private var scene: Scene? = null

    // ---- the light: each plate turns to a new one a little after the one under it

    private var old = SetupLight.BRAND
    private var new = old
    private val turned = Num(1f)
    private var turning = false
    private val between = arrayOfNulls<StagePaint.Tones>(STEPS + 1)

    /** Sets of gradients still held by the stage (tests). */
    internal val toneSets: Int get() = between.count { it != null }

    fun turnTo(light: SetupLight, ms: Float = 0f) {
        if (light == new) return
        val from = toneIndex(0)
        val start = between[from]
        old = lightAt(from)
        new = light
        turning = true
        between.fill(null)
        between[0] = start
        clock.set(turned, 0f)
        move { clock.to(turned, 1f, ms, SMOOTH, TURN_AFTER.takeIf { ms > 0f } ?: 0f) }
        run()
    }

    /** For the tests: [turnTo] as it runs on a screen, to be played with [previewAfter]. */
    fun previewTurn(light: SetupLight) { turnTo(light); clock.set(turned, 0f); clock.to(turned, 1f, TURN_MS, SMOOTH, TURN_AFTER) }

    private fun toneIndex(i: Int): Int {
        if (turned.now >= 1f) return STEPS
        val t = smooth((turned.now * 1.5f - i * .22f - .30f) / .42f)
        return (t * STEPS + .5f).toInt()
    }

    private fun lightAt(k: Int) = when (k) {
        0 -> old
        STEPS -> new
        else -> SetupLight.between(old, new, k.toFloat() / STEPS)
    }

    /** The light plate [i] is in. Keep intermediate gradients only during the turn. */
    private fun tones(i: Int): StagePaint.Tones {
        // Reversing before the first plate moves can leave both ends the same color.
        if (turning && turned.now >= 1f) {
            between.fill(null, 0, STEPS)
            old = new
            turning = false
        }
        val k = toneIndex(i)
        return between[k] ?: paint.Tones(lightAt(k)).also { between[k] = it }
    }

    // ---- the scenes

    /** How many plates there are by now, and small tiles on them. */
    val lit: Int get() = chips.count { it.on }
    val plateCount: Int get() = scene?.plates ?: 0

    /** How much of what's held up is there, down to its last moment on the way, and how brightly plate [i] is lit (tests). */
    val heldUp: Float get() = if (held == null) 0f else upA.now
    fun litNow(i: Int): Float = plates[i].lit.now

    /** What's held up now, for the tests. */
    val holding: Held? get() = scene?.held

    /** Where that stands once it's up, in this view's pixels; null while nothing is held up. */
    val heldAt: android.graphics.RectF? get() = scene?.held?.let(::sizeOf)?.let { (w, h) ->
        val x = shape.held.x * dp; val y = shape.held.y * dp
        android.graphics.RectF(x - w * dp / 2, y - h * dp / 2, x + w * dp / 2, y + h * dp / 2)
    }

    /** How large what's held up is, in dp, and how round. */
    private fun sizeOf(what: Held) = when (what) {
        is Held.Code -> Triple(shape.code, shape.code, shape.code * what.radius)
        is Held.Phone -> Triple(shape.phone.x, shape.phone.y, shape.phone.x * .15f)
        is Held.Dashboard -> Triple(shape.dashboard.x, shape.dashboard.y, shape.dashboard.x * .04f + 3f)
    }

    /** This is what there is. Does nothing while that's what there was. */
    fun show(next: Scene) {
        val was = scene
        if (next == was || opening) return
        scene = next
        move { if (was == null) place(next) else go(was, next) }
        run()
    }

    /** Runs [what] with everything it moves there at once where nothing may move. */
    private fun move(what: () -> Unit) {
        rests = !moving()
        clock.still = rests
        what()
        clock.still = false
    }

    /** Nothing may move just now: what would go on by itself holds still too. */
    private var rests = false

    private fun moving() = isAttachedToWindow && isShown && awake && width > 0 && Motion.animatorsOn(context)

    /** Everything as the scene has it, with no way there. */
    private fun settle() {
        clock.finish()
        rings.clear()
        scene?.let { s -> clock.still = true; place(s); clock.still = false }
        invalidate()
    }

    private fun place(s: Scene) {
        plates.forEachIndexed { i, p -> clock.set(p.lit, if (i < s.plates) 1f else 0f); clock.set(p.flash, 0f); clock.set(p.sweep, -1f); clock.set(p.drop, 0f); name(i, s) }
        if (own == null) clock.set(camA, 1f)
        aim(s, 0f)
        held = null
        goesDown = false
        if (s.held != null) lift(s.held, s)
        seek(s.seeks)
        clock.set(level, reach(s))
        lamp?.level(reach(s))
        light(s, 0f)
        link(s.linked)
    }

    private fun go(was: Scene, s: Scene) {
        // Something else comes up, or the panel lost what this was: it lies there at once, and what still waited to land there
        // doesn't take the new one away.
        if (goesDown && (s.held != null || s.plates < was.plates)) liesDown(was)
        val code = held is Held.Code
        val phone = held is Held.Phone
        val gained = s.plates > was.plates
        // The same place and light again are no news to what's on its way there.
        val moves = s.camera != was.camera || (s.held == null) != (was.held == null)
        val relit = reach(s) != reach(was)
        if (!s.seeks || !was.seeks) seek(s.seeks)
        // It reaches further as the plate lands, not before.
        val lands = if (gained && s.plates == 2 && code) 780f else if (gained && s.plates == 1) 480f else if (s.camera == Camera.END) 760f else 0f
        val to = reach(s)
        if (relit) {
            clock.to(level, to, LEVEL_MS, OUT3, lands)
            clock.clear(LAMP)
            clock.after(lands, LAMP) { lamp?.level(to, if (clock.still) 0 else LEVEL_MS.toLong()) }
        }
        if (moves) light(s, if (s.camera == Camera.END) 1_000f else 900f)
        for (i in 0..2) name(i, s)
        for (i in 0..2) if (i >= s.plates && plates[i].lit.goal > 0f) { clock.to(plates[i].lit, 0f, 240f, LINEAR); clock.to(plates[i].label, 0f, 200f, LINEAR) }
        when {
            s.held != null -> lift(s.held, s)
            held == null || (goesDown && !gained) -> {}
            // What was scanned becomes your plate; the phone folds into it, and the dashboard into the last one.
            gained && code && from == s.plates - 1 -> { layDown(s, 760f); aim(s, 900f, 60f); return }
            gained && s.plates == 3 -> { layDown(s, 960f); aim(s, if (SetupMove.STANDS in can) 1_050f else 560f, 60f); return }
            phone && s.plates == 2 -> { foldPhone(); aim(s, 900f, 200f); link(s.linked); return }
            else -> drop()
        }
        if (gained) {
            val first = was.plates
            for (i in first until s.plates) if (!(held != null && from == i)) {
                if (i == 0 && was.seeks) found(s) else clock.after(LAND_APART * (i - first), PLATES) { if (i < plateCount) land(i, s) }
            }
        }
        if (s.held == null && moves) aim(s, if (s.camera == Camera.KEYBOARD) 420f else if (s.camera == Camera.BIG) 1_000f else 800f)
        if (was.linked != s.linked) link(s.linked)
    }

    private fun reach(s: Scene) = when {
        s.trouble -> LOW
        s.camera == Camera.END -> 1f
        else -> LEVELS[s.plates.coerceIn(0, 3)]
    }

    /** The lamp to where [s] has it. */
    private fun light(s: Scene, ms: Float) {
        val end = s.camera == Camera.END
        val to = if (end) shape.lampEnd else if (s.held != null) shape.lampHeld else if (s.camera == Camera.SMALL) shape.lampSmall else shape.lamp
        // Past the words: the line and its own light go out here and come on there, and the room's light slides along.
        val passes = shape.over && !clock.still && lampOn.now > 0f && kotlin.math.abs(lampY.now - to.y * dp) > PASSES * dp
        // Nor is it where somebody types: the field is there.
        if (shape.over && s.camera == Camera.KEYBOARD) clock.to(lampShows, 0f, 180f, LINEAR)
        else if (passes) clock.to(lampShows, 0f, 170f, LINEAR) { clock.to(lampShows, 1f, 480f, OUT3, 330f) }
        else if (lampShows.goal < 1f) clock.to(lampShows, 1f, 480f, OUT3)
        val takes = if (passes) 600f else ms
        clock.to(lampX, to.x * dp, takes, IN_OUT)
        clock.to(lampY, to.y * dp, takes, IN_OUT)
        clock.to(lampLong, to.width * dp, takes, IN_OUT)
        // Under the last words it lies low.
        clock.to(lampFlat, if (end && !shape.over) FLAT else 1f, ms, IN_OUT)
        lamp?.let(::light)
    }

    /** As it is now, to whoever draws it. As the dashboard opens, the lamp goes out under it. */
    private fun light(l: SetupLamp) = l.place(lampX.now, lampY.now, lampLong.now, lampShows.now * (1f - smooth(full.now * 2.2f)), lampFlat.now)

    // Retargeting the camera resets the clock's start, even in midair. Only a size we
    // actually reached can become the starting size for the next set of outlines.
    private fun sizeTo(unit: Float) {
        if (camU.now == landingUnit) settledUnit = landingUnit
        landingUnit = unit
    }

    /** The camera to where [s] has it. */
    private fun aim(s: Scene, ms: Float, delay: Float = 0f) {
        if (own != null) return
        val to = when {
            s.held != null -> shape.hold ?: run { clock.to(camA, 0f, 160f, LINEAR); return }
            s.camera == Camera.BIG -> shape.big
            s.camera == Camera.SMALL -> shape.small ?: shape.rest
            s.camera == Camera.END -> shape.end
            s.camera == Camera.KEYBOARD -> shape.rest.let { if (shape.over) { clock.to(camA, 0f, 160f, LINEAR); return } else it.copy(y = it.y * .49f, unit = it.unit * .55f) }
            else -> shape.rest
        }
        val ease = if (s.camera == Camera.KEYBOARD) OUT else IN_OUT
        clock.to(camX, to.x * dp, ms, ease, delay)
        clock.to(camY, to.y * dp, ms, ease, delay)
        sizeTo(to.unit * dp)
        clock.to(camU, landingUnit, ms, ease, delay)
        clock.to(camA, 1f, ms * .5f, LINEAR, delay)
        clock.to(floats, if (s.camera == Camera.END) 1f else 0f, 600f, LINEAR)
        clock.to(labels, if (s.camera == Camera.REST && s.linked == null) 1f else 0f, 260f, LINEAR, if (s.camera == Camera.REST) 300f else 0f)
    }

    private fun name(i: Int, s: Scene) {
        val p = plates[i]
        p.name = s.names.getOrElse(i) { "" }
        if (i < s.plates && p.label.goal < 1f) clock.to(p.label, 1f, 700f, OUT, 420f)
    }

    /** Plate [i] is there now: a flash, and a band of light that crosses it once. */
    private fun land(i: Int, s: Scene, atOnce: Boolean = false) {
        val p = plates[i]
        if (atOnce) clock.set(p.lit, 1f) else clock.to(p.lit, 1f, 120f, LINEAR)
        if (clock.still || !moving()) return
        clock.set(p.flash, .85f); clock.to(p.flash, 0f, 900f, OUT)
        clock.set(p.sweep, 0f); clock.to(p.sweep, 1f, 1_100f, SMOOTH, 120f) { p.sweep.now = -1f }
        clock.set(glow, .7f); clock.to(glow, 0f, 1_300f, OUT)
        name(i, s)
        run()
    }

    /** The stack takes a landing: its plates go closer, and back. */
    private fun press() = clock.to(gap, GAP - 3.4f, 110f, OUT3) { clock.to(gap, GAP, 620f, OUT) }

    /** The last ring comes back in, and the lowest plate lights. */
    private fun found(s: Scene) {
        rings.forEach { it.kill = min(it.kill, clock.time) }
        ring(back = true, ms = 520f)
        clock.after(500f, PLATES) { if (plateCount > 0) { land(0, s); press() } } // unless that home was left meanwhile
    }

    private fun seek(on: Boolean) {
        clock.clear(SEEK)
        goes(seeking, on, 300f)
        if (!on || clock.still) return
        fun next() { ring(false, RING_MS); clock.after(RING_EVERY_MS, SEEK) { next() } }
        clock.after(150f, SEEK) { next() }
    }

    /** [n] comes or goes. Nothing is drawn for one that's there already. */
    private fun goes(n: Num, on: Boolean, ms: Float) { (if (on) 1f else 0f).let { if (n.goal != it) clock.to(n, it, ms, LINEAR) } }

    private fun ring(back: Boolean, ms: Float, far: Float = 2.45f) {
        if (clock.still) return
        rings += Ring(back, ms, far, clock.time)
        if (rings.size > MOST_RINGS) rings.removeAt(0)
    }

    // ---- where Glassworks Pocket has it

    /**
     * The stack goes to [at], the mark's box in this view's pixels, and no scene moves it: Pocket's words leave it another
     * place at every step. [there]: it can be seen there.
     */
    fun stand(at: PlateStack.Place, there: Boolean, ms: Float) {
        own = at
        move {
            sizeTo(restU)
            clock.to(camX, restX, ms, TRAVELS)
            clock.to(camY, restY, ms, TRAVELS)
            clock.to(camU, landingUnit, ms, TRAVELS)
            clock.to(camA, if (there) 1f else 0f, ms * .5f, LINEAR)
        }
        run()
    }

    /** The plates fall into their places, the lowest first. */
    fun fallIn() {
        move {
            plates.forEachIndexed { i, p -> clock.set(p.drop, 150f); clock.to(p.drop, 0f, FALL_MS, TRAVELS, 90f * i) }
            val to = camA.goal
            clock.set(camA, 0f)
            clock.to(camA, to, FALL_MS, LINEAR)
        }
        run()
    }

    /** The last plate's place. Not there while something else comes down on it. */
    fun crown(on: Boolean) { move { goes(last, on, 400f) }; run() }

    /** Something came down on the stack: light goes through its lit plates. */
    fun flash() {
        move { plates.forEach { if (it.lit.goal > 0f) { clock.set(it.flash, .35f); clock.to(it.flash, 0f, 500f, OUT) } } }
        run()
    }

    /** What somebody else moves along with the stack, and how far that is. */
    private var rides: ((Float) -> Unit)? = null
    private val ride = Num(0f)

    /**
     * Something outside of this view moves with the stack for [ms]: [each] gets how far it is, 0 to 1, with every frame. It has the
     * stack's own clock, so on a slow device, where a long frame counts for a short one, the two stay together.
     */
    fun along(ms: Float, each: (Float) -> Unit, end: () -> Unit) {
        rides = each
        move {
            clock.set(ride, 0f)
            clock.to(ride, 1f, ms, LINEAR) { rides = null; end() }
        }
        run()
        awaitRide()
    }

    /**
     * Whoever comes [along] waits for the end, and that never hangs on frames alone, as with [ends]: once the clock has stood still for a
     * while with somebody looking, everything is there. Slow frames are frames: they aren't cut short.
     */
    private val rideEnds = Runnable { if (rides != null && seen) { if (clock.time == rideAt) clock.finish() else awaitRide() } }
    private var rideAt = 0f

    private fun awaitRide() {
        removeCallbacks(rideEnds)
        rideAt = clock.time
        if (rides != null && seen) postDelayed(rideEnds, SPARE_MS)
    }

    /** The stack gives way to what opens over it. */
    fun leave() { move { clock.to(camA, 0f, 600f, LINEAR) }; run() }

    /** Where the mark's box is now (tests). */
    internal val now: PlateStack.Place get() = PlateStack.Place(camX.now - 60 * camU.now, camY.now - 60 * camU.now, camU.now)

    // ---- under the welcome

    /**
     * The welcome's mark is on its way here from [mark], [seconds] after "Get started": the empty plates are inside its
     * outlines, in the same places, and their glass comes up as they travel. Null: it has arrived.
     */
    fun alongWelcome(seconds: Float?, mark: PlateStack.Place? = null) {
        val t = seconds ?: 1f
        val x = ((t - .04f) / .8f).coerceIn(0f, 1f)
        val k = if (mark == null) 1f else x * x * x * (x * (x * 6 - 15) + 10)
        val from = mark ?: PlateStack.Place(0f, 0f, 1f)
        sizeTo(restU)
        clock.set(camU, if (k == 1f) landingUnit else mix(from.unit, landingUnit, k))
        clock.set(camX, mix(from.left + 60 * from.unit, restX, k))
        clock.set(camY, mix(from.top + 60 * from.unit, restY, k))
        val up = if (mark == null) 1f else smooth((t - .08f) / .8f)
        clock.set(camA, up)
        // The lamp goes with the stack, from under the one to under the other. It's on already, unless nobody saw it come.
        val on = if (lampCame) 1f else up
        clock.set(lampOn, on)
        travels(k)
        lamp?.let { light(it); it.turn(on) }
        invalidate()
    }

    /** How far down the lamp may stand above the welcome's words, in pixels. */
    var welcomeLimit = Float.MAX_VALUE
        set(v) {
            if (field == v) return
            field = v
            if (lampCame && shape.over) { travels(0f); lamp?.let(::light) }
        }

    /** The lamp [k] of the way from the welcome's stack to setup's. */
    private fun travels(k: Float) {
        val a = shape.lampEnd; val b = shape.lamp
        val y = if (shape.over) min(a.y * dp, welcomeLimit) else a.y * dp
        clock.set(lampX, mix(a.x, b.x, k) * dp)
        clock.set(lampY, mix(y, b.y * dp, k))
        clock.set(lampLong, mix(a.width, b.width, k) * dp)
    }

    /** The lamp came on under the welcome's stack ([lampComes]): the first scene doesn't switch it on once more. */
    private var lampCame = false

    /** The welcome's stack is about to be whole: the lamp comes on under it. [still]: it's there at once. */
    fun lampComes(still: Boolean) {
        lampCame = true
        travels(0f)
        clock.set(lampShows, 1f)
        clock.set(lampFlat, 1f)
        val quick = still || !moving()
        clock.set(lampOn, if (quick) 1f else 0f)
        clock.set(level, if (quick) LEVELS[0] else .02f)
        lamp?.let { it.level(level.now); light(it); it.turn(lampOn.now) }
        if (quick) return
        clock.to(lampOn, 1f, 1_100f, SMOOTH)
        clock.to(level, LEVELS[0], 1_500f, OUT3)
        lamp?.level(LEVELS[0], 1_500)
        run()
    }

    /** The plain welcome's mark is on its way here: the lamp goes along. */
    fun lampTravels() {
        if (!lampCame || !moving()) return
        travels(0f)
        clock.to(lampX, shape.lamp.x * dp, 800f, IN_OUT, 40f)
        clock.to(lampY, shape.lamp.y * dp, 800f, IN_OUT, 40f)
        clock.to(lampLong, shape.lamp.width * dp, 800f, IN_OUT, 40f)
        lamp?.let(::light)
        run()
    }

    /** How much of the empty plates there is on their way here (tests). */
    val glassUp: Float get() = camA.now

    // ---- what it holds up

    private fun lift(what: Held, s: Scene) {
        val now = held
        if (now != null && now::class == what::class && up.goal > 0f) {
            held = what
            if (what is Held.Code && now is Held.Code) {
                if (what.opened != now.opened) clock.to(opened, if (what.opened) 1f else 0f, 420f, LINEAR)
                else if (what.picture !== now.picture) { clock.set(upFlash, .8f); clock.to(upFlash, 0f, 700f, OUT) }
            }
            if (what is Held.Dashboard && now is Held.Dashboard && what.name != now.name) {
                before = now.picture
                clock.set(comes, 1f)
                clock.set(turn, 0f)
                clock.to(turn, 1f, TURN_OVER_MS, SMOOTH) { before = null }
            } else if (what is Held.Dashboard && now is Held.Dashboard && what.picture !== now.picture) {
                // The same one, now that it's known what's on it: the new picture comes up through the old.
                if (turn.now >= 1f && what.picture.width == now.picture.width && what.picture.height == now.picture.height) { before = now.picture; clock.set(comes, 0f); clock.to(comes, 1f, COMES_MS, SMOOTH) { before = null } }
                sweep()
            }
            return
        }
        held = what
        folding = false
        goesDown = false
        shine(what)
        if (what is Held.Phone && !clock.still) what.picture.start(clock.time)
        from = if (what is Held.Code) min(s.plates, 1).coerceAtLeast(0).let { if (s.plates >= 2) 2 else 1 } else 2
        clock.set(lum, if (plates[from].lit.now > 0f) LIT[from] else .25f)
        clock.set(full, 0f); clock.set(turn, 1f); clock.set(comes, 1f); clock.set(upFlash, 0f); clock.set(upSweep, -1f); clock.set(cone, 0f)
        clock.set(opened, if ((what as? Held.Code)?.opened == true) 1f else 0f)
        clock.set(upA, 0f); clock.set(picture, 0f)
        if (SetupMove.STANDS !in can) {
            clock.set(up, 1f); clock.set(picture, 1f)
            clock.to(upA, 1f, 220f, LINEAR, 260f)
            clock.to(cone, 1f, 220f, LINEAR, 260f)
            aim(s, 420f, 60f)
        } else {
            clock.set(up, 0f)
            clock.to(upA, 1f, 160f, LINEAR, LIFT_AFTER)
            clock.to(up, 1f, UP_MS, IN_OUT, LIFT_AFTER)
            clock.to(picture, 1f, 380f, LINEAR, LIFT_AFTER + 470f)
            clock.to(cone, 1f, 700f, LINEAR, LIFT_AFTER + 500f)
            aim(s, UP_MS, LIFT_AFTER - 100f)
        }
        clock.to(labels, 0f, 200f, LINEAR)
    }

    private var shaft: StagePaint.Shaft? = null

    /** The light on its way up is made on this thread, for pictures and tests. */
    var inPlace = false

    /** The lamp's light up to [what], once it stands: made beside its way up, which it only comes at the end of. */
    private fun shine(what: Held) {
        val wide = sizeOf(what).first
        val long = shape.lampHeld.width
        if (shaft?.fits(long, wide) == true) return
        shaft = null
        val asked = shape
        fun use(b: StagePaint.Shaft) { if (shape === asked && held?.let { it::class } == what::class) { shaft = b; invalidate() } }
        if (rests || inPlace || !isAttachedToWindow) use(StagePaint.Shaft(long, wide))
        else Bakery.bake("setup's light on its way up", { StagePaint.Shaft(long, wide) }, ::use)
    }

    /** What was held up lies down on its place, lit: it's what the panel has now. */
    private fun layDown(s: Scene, ms: Float) {
        val i = from
        goesDown = true
        fun there() {
            held = null
            goesDown = false
            land(i, s, atOnce = true)
            press()
            if (s.camera == Camera.END) finale()
        }
        clock.to(cone, 0f, 200f, LINEAR)
        if (SetupMove.STANDS !in can || clock.still) { clock.to(upA, 0f, 180f, LINEAR) { held = null }; clock.after(if (s.camera == Camera.END) 620f else 420f, PLATES) { there() }; return }
        clock.to(lum, LIT[i], 200f, LINEAR)
        clock.to(picture, 0f, 260f, LINEAR, 60f)
        clock.to(opened, 0f, 160f, LINEAR)
        clock.to(up, 0f, ms, IN_OUT, 90f) { there() }
    }

    /** What was on its way down has arrived: the plates [was] has are lit, and nothing waits any more. */
    private fun liesDown(was: Scene) {
        clock.clear(PLATES)
        for (i in 0 until was.plates.coerceAtMost(3)) { clock.set(plates[i].lit, 1f); clock.set(plates[i].flash, 0f) }
        clock.set(gap, GAP)
        for (n in arrayOf(up, upA, picture, cone, opened)) clock.set(n, 0f)
        held = null
        folding = false
        goesDown = false
    }

    /** The phone lies down into your plate, which stays. */
    private fun foldPhone() {
        clock.to(cone, 0f, 200f, LINEAR)
        if (SetupMove.STANDS !in can || clock.still) { clock.to(upA, 0f, 180f, LINEAR) { held = null }; return }
        from = 1
        folding = true
        goesDown = true
        clock.to(picture, 0f, 240f, LINEAR, 80f)
        clock.to(up, 0f, 760f, IN_OUT, 60f)
        clock.to(lum, LIT[1], 300f, LINEAR)
        clock.to(upA, 0f, 130f, LINEAR, 800f) { held = null; folding = false; goesDown = false }
        clock.after(790f, PLATES) { clock.set(plates[1].flash, .5f); clock.to(plates[1].flash, 0f, 800f, OUT); press() }
    }

    /** Nothing came of it: it's gone. */
    private fun drop() {
        clock.to(cone, 0f, 200f, LINEAR)
        clock.to(upA, 0f, 240f, LINEAR) { held = null }
    }

    /** A band of light crosses what's held up: something about it changed. */
    fun sweep() { move { clock.set(upSweep, 0f); clock.to(upSweep, 1f, 800f, SMOOTH) { upSweep.now = -1f } }; run() }

    /** All three plates are there. */
    private fun finale() {
        if (!moving()) return
        plates.forEachIndexed { i, p ->
            clock.set(p.flash, if (i == 2) .62f else .34f); clock.to(p.flash, 0f, 1_100f, OUT)
            if (SetupMove.BAND in can) { clock.set(p.sweep, 0f); clock.to(p.sweep, 1f, 1_200f, SMOOTH, 60f + 70f * (2 - i)) { p.sweep.now = -1f } }
        }
        ring(false, 1_500f, 1.95f)
        clock.after(300f, PLATES) { ring(false, 1_500f, 1.95f) }
        clock.set(glow, 1.3f); clock.to(glow, 0f, 1_500f, OUT)
        if (SetupMove.GLOW in can) clock.to(sparks, 1f, 1_300f, OUT, 0f)
        chips.forEachIndexed { i, c -> clock.to(c.gone, 1f, 420f, LINEAR, 40f * i) }
    }

    // ---- the small tiles on your plate

    /** There's room for one of each of [icons]. */
    fun tiles(icons: List<LineIcon>) {
        val n = icons.take(MOST_TILES)
        if (n != chips.map { it.icon }) { chips = n.map(::Chip); invalidate() }
    }

    fun turnOn(on: BooleanArray) {
        // Asked at every refresh: nothing new starts no frames.
        if (chips.indices.all { on.getOrElse(it) { false } == chips[it].on }) return
        move {
            var fresh = 0
            chips.forEachIndexed { i, c ->
                val now = on.getOrElse(i) { false }
                if (now == c.on) return@forEachIndexed
                c.on = now
                clock.set(c.gone, 0f)
                if (now) clock.to(c.t, 1f, 460f, LINEAR, 80f * fresh++) else clock.to(c.t, 0f, 180f, LINEAR)
            }
        }
        run()
    }

    // ---- the devices the radio reaches

    private fun link(on: Boolean?) {
        if (on == null) { devices.forEach { clock.to(it.gone, 1f, 260f, LINEAR) }; if (clock.still) devices = emptyList(); return }
        if (devices.isEmpty() || devices.first().gone.goal > 0f) {
            devices = shape.around.zip(DEVICES) { at, icon -> Device(icon, at.x * dp, at.y * dp) }
            devices.forEachIndexed { j, d -> clock.to(d.t, 1f, 520f, LINEAR, 300f + 70f * j) }
        }
        devices.forEachIndexed { j, d ->
            clock.to(d.line, if (on) 1f else 0f, if (on) 520f else 220f, OUT, if (on) 60f * j else 0f)
            if (on && !clock.still) { clock.set(d.spark, 0f); clock.to(d.spark, 1f, 800f, SMOOTH, 380f + 60f * j) }
        }
    }

    /** Where those are (tests). */
    val around: List<android.graphics.RectF> get() = if (scene?.linked == null) emptyList() else (shape.tile / 2 * dp).let { r -> devices.map { android.graphics.RectF(it.x - r, it.y - r, it.x + r, it.y + r) } }

    // ---- the last plate becomes the dashboard

    private var opening = false

    /**
     * The last plate lifts off, turns to face you and fills the screen, and as its light fades it is the dashboard:
     * [picture], or with none whatever is under this view. [each] gets how much of the night is left, 1 to 0, and
     * [done] comes once the dashboard fills the screen. The two plates left behind sink away.
     */
    fun unfold(picture: Bitmap?, each: (Float) -> Unit, done: () -> Unit) {
        clock.finish()
        if (!moving()) { done(); return }
        rise(picture)
        night = each.takeIf { picture == null } // with a picture, the plate covers it
        clock.after(OPEN_MS + 160f, OPEN) { done() }
        run()
        awaitEnd()
    }

    private fun rise(picture: Bitmap?) {
        opening = true
        real = picture
        held = Held.Dashboard(picture ?: NOTHING, "")
        from = 2
        folding = false
        goesDown = false
        for (n in arrayOf(up, this.picture, full, upSweep, upFlash)) clock.set(n, 0f)
        clock.set(upSweep, -1f); clock.set(upA, 1f); clock.set(turn, 1f); clock.set(lum, 1f); clock.set(cone, 0f)
        clock.set(plates[2].lit, 1f)
        clock.to(labels, 0f, 150f, LINEAR); clock.to(sparks, 0f, 300f, LINEAR)
        clock.to(full, 1f, OPEN_MS, IN_OUT, 150f)
        clock.to(this.picture, 1f, 430f, SMOOTH, 520f)
        clock.to(camA, 0f, 420f, SMOOTH, 330f)
        clock.to(lampOn, 0f, 520f, LINEAR, 420f)
        for (i in 0..1) clock.to(plates[i].drop, -34f, 560f, IN, 150f)
        chips.forEach { clock.to(it.t, 0f, 300f, LINEAR, 200f) }
    }

    private var real: Bitmap? = null
        set(v) { field = v; painted() }
    private var night: ((Float) -> Unit)? = null

    /** Setup is over: none of its pictures stays in memory. */
    fun letGo() {
        painter = null
        between.fill(null)
        held = null
        before = null
        real = null
        shaft = null
        scene = scene?.copy(held = null)
    }

    /** Back to the stack, with the plates it has: another run of setup may follow. */
    fun fold() {
        clock.clear(OPEN)
        removeCallbacks(ends)
        opening = false
        real = null
        night = null
        clock.set(full, 0f); clock.set(lampOn, 1f); clock.set(sparks, 0f)
        lampCame = false
        lamp?.turn(1f)
        settle()
    }

    /** No scene and nothing moving: restores every animation Num and scene field so the next run starts fresh. */
    fun reset() {
        frames.cancel()
        lastFrame = 0L
        removeCallbacks(ends)
        clock.clear()
        rests = false
        // Camera
        clock.set(camX, 0f); clock.set(camY, 0f); clock.set(camU, 1f); clock.set(gap, GAP); clock.set(camA, 0f)
        settledUnit = camU.now
        landingUnit = camU.now
        // Plates and scene effects
        plates.forEach { p -> clock.set(p.lit, 0f); clock.set(p.drop, 0f); clock.set(p.flash, 0f); clock.set(p.sweep, -1f); clock.set(p.label, 0f); p.name = "" }
        clock.set(last, 1f)
        removeCallbacks(rideEnds); rides = null; clock.set(ride, 0f)
        clock.set(glow, 0f); clock.set(seeking, 0f); clock.set(labels, 1f); clock.set(floats, 0f); clock.set(sparks, 0f)
        // Lamp
        clock.set(level, 0f); clock.set(lampOn, 1f); clock.set(lampX, 0f); clock.set(lampY, 0f); clock.set(lampLong, 0f); clock.set(lampShows, 1f); clock.set(lampFlat, 1f)
        lampCame = false
        // Held plate and unfold
        held = null; from = 1; before = null; folding = false; goesDown = false; shaft = null
        opening = false; real = null; night = null
        clock.set(up, 0f); clock.set(upA, 0f); clock.set(picture, 0f); clock.set(cone, 0f); clock.set(lum, .25f)
        clock.set(opened, 0f); clock.set(turn, 1f); clock.set(comes, 1f); clock.set(upFlash, 0f); clock.set(upSweep, -1f); clock.set(full, 0f)
        // Collections, scene, and any in-flight color turn (new stays: the host owns the active SetupLight)
        rings.clear()
        chips = emptyList()
        devices = emptyList()
        scene = null
        old = new; turning = false; between.fill(null, 0, STEPS); clock.set(turned, 1f)
        // Stays untouched: host config (can, shape, own, lamp, welcomeLimit, namesFit, inPlace), view lifecycle (awake, windowShows), painter cache (dropped by letGo), scratch draw objects.
        lamp?.let { it.level(0f); light(it); it.turn(1f) }
        invalidate()
    }

    // ---- the frames

    /** A frame after the other for as long as something moves. Nothing here draws a frame for nothing. */
    private val frames = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1_000
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { frame(it.currentPlayTime) }
    }
    private var lastFrame = 0L
    private var stepping = false

    private val busy: Boolean get() = !clock.idle || rings.isNotEmpty() || seeking.now > 0f || floats.now > 0f || sparks.now > 0f || held is Held.Phone

    /** What keeps it drawing, in words, for a test that says why it still does. */
    internal fun busyWith(): String = listOf(clock.time, clock.left(), rings.size, seeking.now, floats.now, sparks.now, held).toString()

    /** How many rings are out over the floor (tests). */
    internal val ringsOut: Int get() = rings.size

    /** Whether it's drawing frames now (tests). */
    val running: Boolean get() = frames.isStarted

    private fun run() {
        invalidate()
        if (!moving()) { clock.finishStill(); return }
        // Anew with every change: Robolectric plays what never ends only twice, and this move has to end there too.
        // Not from within a frame: the next one comes anyway.
        if (busy && !stepping && seen) { frames.cancel(); lastFrame = 0L; frames.start() }
    }

    private fun StageClock.finishStill() { finish(); rings.clear() }

    private fun frame(played: Long) {
        // A frame that took long counts for a short one: nothing jumps.
        val ms = (played - lastFrame).coerceIn(0L, 50L)
        lastFrame = played
        step(ms.toFloat())
        if (!busy) frames.cancel()
    }

    private fun step(ms: Float) {
        stepping = true
        clock.advance(ms)
        stepping = false
        rides?.invoke(ride.now)
        rings.removeAll { clock.time - it.born > it.ms || clock.time - it.kill > 260f }
        lamp?.let { light(it); it.turn(lampOn.now) }
        night?.invoke(1f - smooth((full.now - .45f) / .45f))
        invalidate()
    }

    /** For the mock-ups: [unfold], to be played with [previewAfter]. */
    fun previewUnfold(picture: Bitmap?) { clock.finish(); rise(picture) }

    /** For the mock-ups and tests: everything [ms] later, a frame at a time. */
    fun previewAfter(ms: Float) { var left = ms; while (left > 0f) { step(min(left, 16f)); left -= 16f } }

    /** Moves also where nothing is on screen (mock-ups). */
    fun preview(next: Scene) { rests = false; inPlace = true; val was = scene; scene = next; if (was == null) { clock.still = true; place(next); clock.still = false } else go(was, next) }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (scene?.seeks == true) move { seek(true) }; run() }

    override fun onDetachedFromWindow() {
        frames.cancel()
        removeCallbacks(ends)
        removeCallbacks(rideEnds)
        clock.clear(OPEN) // whoever waited for its end is gone too
        opening = false
        clock.clear(SEEK)
        clock.finish()
        rings.clear()
        super.onDetachedFromWindow()
    }

    // Not onVisibilityAggregated: Android 6 never calls that.
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); if (isAttachedToWindow) look() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); windowShows = visibility == VISIBLE; if (isAttachedToWindow) look() }

    /** Until Android says otherwise, as it does when the screen goes off. */
    private var windowShows = true

    /** Somebody can see it. */
    private val seen: Boolean get() = isShown && windowShows && awake

    /**
     * The panel's screen is on. Off, nothing is drawn: what was on its way waits there and goes on afterwards, and what
     * changes meanwhile is there at once. Only the dashboard doesn't wait: it's there when the screen is on again.
     */
    var awake = true
        set(v) {
            if (field == v) return
            field = v
            if (!v && opening) clock.finish()
            if (v) move { if (scene?.seeks == true) seek(true) }
            look()
        }

    private fun look() {
        if (!seen) { frames.cancel(); return }
        run()
        awaitEnd()
        awaitRide()
    }

    // ---- drawing

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private val lying = StagePaint.Pose(); private val high = StagePaint.Pose(); private val standing = StagePaint.Pose()
    private val glass = StagePaint.Glass()
    private val lineInk = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val dotInk = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Inter.typeface(context, Inter.MEDIUM, 13.5f) }
    private val phoneMark = LineIcon.PHONE.drawable(Color.WHITE)

    /** How much of the lamp's light reaches plate [i]. */
    private fun low(i: Int) = LOWS[i] * mix(.62f, 1f, level.now) * lampOn.now

    override fun onDraw(canvas: Canvas) {
        val u = camU.now
        val a = camA.now
        val t = clock.time
        held?.let { shaft(canvas, it, u) }
        if (a > 0f) {
            val sum = plates.sumOf { it.lit.now.toDouble() }.toFloat()
            if (SetupMove.GLOW in can) paint.glow(canvas, camX.now, camY.now, 127f * u, 89f * u, a * (.05f + .075f * sum + .5f * glow.now), tones(1))
            rings.forEach { ring(canvas, it, t, u, a) }
            links(canvas)
            if (sparks.now > 0f) bits(canvas, t, u, a, far = true)
            // When the welcome's mark travels here at this same size, land on the exact resting pixels.
            val home = u == restU
            val x = if (home) restX else camX.now
            val y = if (home) restY else camY.now
            for (i in 0..2) plate(canvas, i, t, u, if (i == 2) a * last.now else a, x, y)
            if (sparks.now > 0f) bits(canvas, t, u, a, far = false)
            names(canvas, u, a)
            for (d in devices) device(canvas, d)
        }
        held?.let { held(canvas, it, u) }
    }

    private fun ring(c: Canvas, r: Ring, now: Float, u: Float, a: Float) {
        val t = (now - r.born) / r.ms
        if (t !in 0f..1f) return
        val gone = 1f - ((now - r.kill) / 260f).coerceIn(0f, 1f)
        val k = if (r.back) mix(2.35f, 1f, SMOOTH(t)) else mix(1f, r.far, OUT3(t))
        val alpha = (if (r.back) smooth(t * 2.5f) * .95f else .80f * (1 - t).pow(1.5f) * smooth(t * 6f)) * gone * a
        val pose = paint.changing.lie(camX.now, camY.now + (if (r.back) mix(.6f, 1f, t) else .6f) * gap.now * u, u).grow(k)
        paint.ring(c, pose, alpha, u, tones(0), plain = SetupMove.GLOW !in can)
    }

    // Keep the old renderer's masks at both ends of a zoom. During a delay, a reversal
    // or the welcome's handoff, the size alone tells us whether the glass is in between.
    private val zooming get() = AppWindow.subpixelPathMasks && camU.now != settledUnit && camU.now != landingUnit

    private fun plate(c: Canvas, i: Int, t: Float, u: Float, a: Float, cx: Float, cy: Float) {
        val p = plates[i]
        val float = if (floats.now > 0f) i * .75f * (.5f - .5f * cos(t / 1000f * 1.5f - i * .6f)) * floats.now else 0f
        // While the panel looks for something, light goes up through the plates again and again.
        val wave = if (seeking.now > 0f && !rests) (.5f + .5f * cos(t / 1000f * 4.2f - i * 1.15f)).pow(3) * seeking.now else 0f
        val mark = held != null && !folding && from == i && (up.now > 0f || full.now > 0f)
        val lift = if (mark) 0f else p.drop.now + float + 2.2f * wave
        val pose = if (zooming) paint.changing else paint.plates[i]
        pose.lie(cx, cy + (1 - i) * gap.now * u - lift * u, u)
        pose.slide(camX.now - cx, camY.now - cy)
        val tone = tones(i)
        val lit = p.lit.now
        if (mark) {
            paint.mark(c, pose, .2f * a * (1 - full.now) * upA.now + (1 - upA.now) * .36f * a, u)
        } else {
            if (lit < 1f) paint.clear(c, pose, (1 - lit) * a, u, low(i), wave, tone)
            if (lit > 0f) {
                if (SetupMove.GLOW in can) paint.glow(c, camX.now, pose.v[5] + 30 * u, 68 * u, 42 * u, (.20f * lit + .7f * p.flash.now) * a, tone)
                glass.a = lit * a; glass.lit = LIT[i]; glass.low = min(1.25f, low(i) + .3f * wave); glass.flash = p.flash.now; glass.sweep = p.sweep.now; glass.standing = 0f
                paint.glass(c, pose, glass, u, tone)
            }
        }
        if (i == 1 && lit > 0f) chips(c, u, a * lit, tone, cx, cy)
    }

    private fun chips(c: Canvas, u: Float, a: Float, tone: StagePaint.Tones, cx: Float, cy: Float) {
        lying.lie(cx, cy, u)
        val across = if (chips.size > 9) 4 else if (chips.size > 4) 3 else 2
        val rows = (chips.size + across - 1) / across
        val step = (StagePaint.SIDE - 2 * EDGE + SPACE) / max(3, across)
        val side = step - SPACE
        val cells = max(3, across)
        chips.forEachIndexed { j, k ->
            val t = k.t.now
            if (t <= .01f) return@forEachIndexed
            val x = EDGE + (cells - across) * step / 2 + step * (j % across)
            val y = EDGE + (cells - rows) * step / 2 + step * (j / across)
            // Its far corner on the plate, then the middle of a tile that lies there.
            val far = StagePaint.COS30 * (x - y) * u
            val rise = (1 - SETTLE(t)) * 15f - 3f * k.gone.now
            val pose = if (zooming) paint.changing else paint.tiles[j]
            pose.lie(lying.v[4] + far, lying.v[5] + (x + y) / 2 * u - 3.2f * u + side * u / 2, u, side, .24f)
            pose.slide(camX.now - cx, camY.now - cy - rise * u)
            paint.chip(c, pose, min(1f, t * 3f) * a * (1 - k.gone.now), u, tone, k.drawn)
        }
    }

    /** Your home's name and yours, beside their plates. */
    private fun names(c: Canvas, u: Float, a: Float) {
        if (labels.now <= 0f || !namesFit) return
        val s = resources.displayMetrics.scaledDensity * if (shape.scale > 1f) 17f else 13.5f
        plates.forEachIndexed { i, p ->
            val k = p.label.now * a * labels.now * min(1f, p.lit.now)
            if (k <= .01f || p.name.isEmpty()) return@forEachIndexed
            val x = camX.now + 52 * u
            val y = camY.now + (1 - i) * gap.now * u
            lineInk.color = StagePaint.fade(0xFFF4F4F5.toInt(), k * .5f)
            lineInk.strokeWidth = dp
            c.drawLine(x + 5 * dp, y, x + (5 + 12 * min(1f, p.label.now * 1.6f)) * dp, y, lineInk)
            text.textSize = s
            text.color = StagePaint.fade(0xFFC9C9D1.toInt(), k)
            // Never into the words.
            c.drawText(android.text.TextUtils.ellipsize(p.name, text, shape.namesEnd * dp - x - 23 * dp, android.text.TextUtils.TruncateAt.END).toString(), x + 23 * dp, y + s * .35f, text)
        }
    }

    /**
     * The dashboard never waits for frames alone. Android may end the animations halfway: then this ends the move, a while
     * after it should have been over. Nobody sees it with the screen off, so there it goes on as the screen wakes.
     */
    private val ends = Runnable { if (opening && seen) clock.finish() }

    private fun awaitEnd() {
        removeCallbacks(ends)
        if (opening && seen) postDelayed(ends, (OPEN_MS + 160f).toLong() + SPARE_MS)
    }

    /** With large letters, or little room beside the stack, the words say who and where alone. */
    var namesFit = true

    private fun links(c: Canvas) {
        val tone = tones(1)
        for (d in devices) {
            val a = d.line.now * (1 - d.gone.now)
            if (a <= 0f) continue
            val k = smooth(d.line.now)
            lineInk.color = StagePaint.fade(SetupLight.mix(tone.light.b, Color.WHITE, .3f), .6f * a)
            lineInk.strokeWidth = 1.6f * dp
            c.drawLine(d.x, d.y, mix(d.x, camX.now, k), mix(d.y, camY.now, k), lineInk)
            if (d.spark.now > 0f && d.spark.now < 1f) {
                dotInk.color = StagePaint.fade(Color.WHITE, sin(PI.toFloat() * d.spark.now) * a)
                val s = smooth(d.spark.now)
                c.drawCircle(mix(d.x, camX.now, s), mix(d.y, camY.now, s), 3.2f * dp, dotInk)
            }
        }
    }

    private fun device(c: Canvas, d: Device) {
        val a = min(1f, d.t.now) * (1 - d.gone.now)
        if (a <= 0f) return
        val s = shape.tile * dp * mix(.7f, 1f, SETTLE(min(1f, d.t.now)))
        val k = a * mix(.5f, 1f, d.line.now)
        dotInk.color = StagePaint.fade(0xFF1A1D27.toInt(), k)
        c.drawRoundRect(d.x - s / 2, d.y - s / 2, d.x + s / 2, d.y + s / 2, s * .3f, s * .3f, dotInk)
        lineInk.strokeWidth = 1.5f * dp
        lineInk.color = StagePaint.fade(if (d.line.now > 0f) tones(1).light.b else Color.WHITE, k * if (d.line.now > 0f) .35f + .55f * d.line.now else .15f)
        c.drawRoundRect(d.x - s / 2, d.y - s / 2, d.x + s / 2, d.y + s / 2, s * .3f, s * .3f, lineInk)
        d.drawn.color = StagePaint.fade(if (d.line.now > .5f) Color.WHITE else 0xFFA1A1AA.toInt(), k)
        d.drawn.setBounds((d.x - s / 4).toInt(), (d.y - s / 4).toInt(), (d.x + s / 4).toInt(), (d.y + s / 4).toInt())
        d.drawn.draw(c)
    }

    /** What's left of the welcome's burst goes around the last stack. */
    private fun bits(c: Canvas, t: Float, u: Float, a: Float, far: Boolean) {
        for (i in paint.sparks.indices) {
            val f = (i * 37 % 10) / 10f; val g = (i * 53 % 10) / 10f; val h = (i * 29 % 10) / 10f
            val w = t / 1000f * (.16f + .1f * f) + i * 1.047f
            val s = cos(w) + sin(w)
            if ((s < 0) != far) continue
            val r = (84f + 30f * g) * (1f + (1f - sparks.now) * 1.3f)
            val z = (2.7f + 2.2f * f) * u
            val x = camX.now + COS30 * r * u * (cos(w) - sin(w)) * .72f
            val y = min(height.toFloat(), camY.now + r * u * .36f * s + (h * 50f - 36f) * u)
            val an = t / 1000f * (.4f + i * .09f) + i
            val pose = paint.sparks[i]
            pose.v.let { v ->
                v[0] = z * 2 * cos(an); v[1] = z * 1.2f * sin(an); v[2] = -z * 1.4f * sin(an); v[3] = z * 1.3f * cos(an); v[4] = x; v[5] = y; v[6] = .25f; v[7] = .25f
            }
            val light = tones(1).light
            paint.bit(c, pose, .8f * sparks.now * a, SetupLight.mix(when (i % 3) { 0 -> light.a; 1 -> light.middle; else -> light.b }, Color.WHITE, .25f), dp)
        }
    }

    /** [what] on its way up or into the dashboard. */
    private fun held(what: Held, u: Float): StagePaint.Pose {
        val pose = paint.raised
        lying.lie(camX.now, camY.now + (1 - from) * gap.now * u, u)
        val x = shape.held.x * dp; val y = shape.held.y * dp
        val (w, h, r) = sizeOf(what)
        standing.stand(x, y, w * dp, h * dp, r * dp)
        val f = full.now
        val e = up.now
        when {
            f > 0f -> { standing.stand(width / 2f, height / 2f, width.toFloat(), height.toFloat(), .01f); high.set(lying).grow(1.4f).lift(44 * u); pose.bend(lying, high, standing, f) }
            e <= 0f -> pose.set(lying)
            else -> { high.set(lying).grow(1.18f).lift(46 * u); pose.bend(lying, high, standing, e) }
        }
        if (turn.now < 1f && f <= 0f) pose.turn(turn.now)
        return pose
    }

    /** The lamp's light goes up behind the stack and lands on the lower edge of what's held up. */
    private fun shaft(c: Canvas, what: Held, u: Float) {
        val b = shaft ?: return
        val a = cone.now * smooth(up.now) * upA.now * lampOn.now * lampShows.now
        if (a <= .004f || full.now > 0f) return
        val pose = held(what, u)
        paint.shaft(c, b, pose.midX, max(pose.v[5], pose.v[5] + pose.v[1]) + pose.v[3] - 3 * dp, kotlin.math.abs(pose.v[0]) + kotlin.math.abs(pose.v[2]) * .5f, lampY.now, lampLong.now, dp, a, tones(0))
    }

    private fun held(c: Canvas, what: Held, u: Float) {
        val a = upA.now
        if (a <= 0f) return
        val tone = tones(from)
        val pose = held(what, u)
        val f = full.now
        val e = up.now
        val st = smooth(if (f > 0f) f * 1.4f else e * 1.15f)
        val edge = mix(u, shape.rest.unit * dp, e)
        if (e > 0f && f <= 0f && camA.now > 0f) {
            if (SetupMove.GLOW in can) paint.glow(c, pose.midX, pose.midY, max(pose.v[0], pose.v[3]) * .80f, max(pose.v[0], pose.v[3]) * .7f, .10f * e * a, tone)
        }
        val shows = picture.now
        val open = f > 0f && real == null
        // Without a picture of it, the plate itself fades into whatever is there.
        glass.a = if (open) a * (1 - smooth((f - .45f) / .45f)) else a
        glass.lit = mix(if (f > 0f) 1f else lum.now, if (what is Held.Code) .9f else .8f, min(1f, e * 2 + f * 2))
        glass.low = .75f * lampOn.now; glass.flash = 0f; glass.sweep = -1f; glass.standing = st
        paint.glass(c, pose, glass, edge, tone)
        when (what) {
            is Held.Code -> {
                paint.picture(c, pose, what.picture, shows * (1 - opened.now) * a)
                if (opened.now > 0f) {
                    val s = min(pose.v[0], pose.v[3]) * .17f
                    phoneMark.color = StagePaint.fade(Color.WHITE, opened.now * a * shows)
                    phoneMark.setBounds((pose.midX - s).toInt(), (pose.midY - s).toInt(), (pose.midX + s).toInt(), (pose.midY + s).toInt())
                    phoneMark.draw(c)
                }
            }
            is Held.Phone -> paint.page(c, pose, what.picture.at(clock.time), shows * a)
            is Held.Dashboard -> if (!open) {
                val was = before
                if (real == null && comes.now < 1f && was != null) {
                    paint.picture(c, pose, was, shows * a)
                    paint.picture(c, pose, what.picture, shows * a * comes.now)
                } else paint.picture(c, pose, real ?: if (turn.now < .5f) was ?: what.picture else what.picture, shows * a)
            }
        }
        paint.over(c, pose, upSweep.now, upFlash.now)
        if (what !is Held.Code || e < 1f || opened.now > 0f) paint.rim(c, pose, a * (1 - smooth((f - .45f) / .45f)) * mix(1f, if (what is Held.Code) opened.now * .95f else .8f, shows * e), 1f, edge, .8f * lampOn.now, tone)
    }

    override fun hasOverlappingRendering() = false

    /** Where the mark's box is while nothing is held up, for what flies here ([dev.glassworks.welcome.WelcomeScene.leave]). */
    val box: PlateStack.Place get() = (shape.small?.takeIf { scene?.camera == Camera.SMALL } ?: shape.rest).let { PlateStack.Place((it.x - 60 * it.unit) * dp, (it.y - 60 * it.unit) * dp, it.unit * dp) }

    companion object {
        private const val GAP = 19f
        private const val STEPS = 16

        /** How brightly each plate is lit, and how much of the lamp's light reaches it, from the bottom up. */
        private val LIT = floatArrayOf(.62f, .8f, 1f)
        private val LOWS = floatArrayOf(1f, .74f, .52f)

        /** How far the light reaches with nothing yet, your home, you, and all of it; and when something is wrong. */
        val LEVELS = floatArrayOf(.2f, .5f, .8f, 1f)
        const val LOW = .09f

        /** How high the lamp's light climbs at the very end, beside [LEVELS]'s last: the words stand in it. */
        private const val FLAT = .49f

        /** Further than this up or down, the lamp has words on its way. In dp. */
        private const val PASSES = 90f
        private const val LEVEL_MS = 550f

        /** The home's light comes in over this long, and a moment after your plate begins to land. */
        const val TURN_MS = 1_700f
        const val TURN_AFTER = 300f

        private const val RING_MS = 2_300f
        private const val RING_EVERY_MS = 1_150f
        private const val UP_MS = 900f
        private const val LIFT_AFTER = 120f
        private const val LAND_APART = 150f
        private const val TURN_OVER_MS = 620f
        /** A picture that's known now comes up through the blank one. */
        private const val COMES_MS = 480f
        const val OPEN_MS = 1_050f
        private const val FALL_MS = 800f

        /** As Pocket's lamp goes along under it. */
        private val TRAVELS: (Float) -> Float = { PlateStack.SETTLE.getInterpolation(it) }

        /** What's called off together ([StageClock.clear]). */
        private const val PLATES = 1
        private const val SEEK = 2
        private const val OPEN = 3
        private const val LAMP = 4

        private const val EDGE = 5f

        /** So much longer than it takes may the last move take before it's ended, and so long may no frame come while something comes [along]. */
        private const val SPARE_MS = 1_500L
        private const val SPACE = 4f
        internal const val MOST_TILES = 16
        private const val MOST_RINGS = 6
        private val NOTHING: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }

        /** What stands around the stack, in the order of [StageShape.around]: a small screen has room for the first ones. */
        private val DEVICES = listOf(LineIcon.BULB, LineIcon.PERSON, LineIcon.WARM, LineIcon.BLIND, LineIcon.DOOR)
    }
}
