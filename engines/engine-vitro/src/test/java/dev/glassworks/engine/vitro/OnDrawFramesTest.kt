/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.cards.CoverControlView
import dev.glassworks.engine.vitro.cards.CoverMode
import dev.glassworks.engine.vitro.cards.CoverRequest
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.HaProgressBar
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.VacuumStatusView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * The views that animate in their onDraw (the progress bar and spinner, Bubble's marquee, the gauge's sweep, the cover
 * and the vacuum), drawn on skia frame by frame from a fixed clock: Robolectric's, which only moves as the test moves it.
 *
 * Each test holds what a view's cached geometry must never change: a view drawn twice at one instant draws the same
 * pixels, and a view that changed size, value or pose draws what a fresh one does there. With `-PvitroMockupDir=<dir>`
 * every frame is written to `<dir>/ondraw/` (raw RGBA and PNG) and its SHA-256 printed: run it before and after a change
 * to a draw path and compare the two directories, byte for byte (the per-frame allocations taken out of onDraw).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class OnDrawFramesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dump = System.getProperty("vitro.mockupDir")?.let { File(it, "ondraw").apply { mkdirs() } }

    @After
    fun forget() {
        HaDisplay.reset()
        animations(true)
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** Android's "Remove animations" off ([on]) or on, as the views read it. */
    private fun animations(on: Boolean) =
        android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, if (on) 1f else 0f)

    private val root: FrameLayout by lazy { FrameLayout(activity).also { activity.setContentView(it) } }

    /** [v] in the window at [w] × [h] px (a height of 0 lets it measure its own), laid out. */
    private fun <T : View> place(v: T, w: Int, h: Int = 0): T {
        if (v.parent == null) root.addView(v, FrameLayout.LayoutParams(w, if (h > 0) h else ViewGroup.LayoutParams.WRAP_CONTENT))
        else v.layoutParams = v.layoutParams.apply { width = w; if (h > 0) height = h }
        relayout(v)
        return v
    }

    private fun relayout(v: View) {
        val lp = v.layoutParams
        v.measure(
            View.MeasureSpec.makeMeasureSpec(lp.width, View.MeasureSpec.EXACTLY),
            if (lp.height > 0) View.MeasureSpec.makeMeasureSpec(lp.height, View.MeasureSpec.EXACTLY) else View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST),
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun shot(v: View): Bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    /** [v] drawn once after each of [steps] ms of the clock, each frame dumped as `<name>-<i>`. */
    private fun frames(name: String, v: View, steps: List<Long>, target: () -> View = { v }): List<Bitmap> = steps.mapIndexed { i, ms ->
        if (ms > 0) ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
        relayout(v)
        shot(target()).also { save("$name-$i", it) }
    }

    private fun save(name: String, b: Bitmap) {
        val dir = dump ?: return
        val buf = ByteBuffer.allocate(b.byteCount)
        b.copyPixelsToBuffer(buf)
        val bytes = buf.array()
        File(dir, "$name.rgba").writeBytes(bytes)
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        println("ondraw $name ${b.width}x${b.height} $sha")
    }

    private fun blank(b: Bitmap) = b.sameAs(Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888))

    /** Frames that show a moving view: none blank, and not all alike. */
    private fun assertMoves(name: String, f: List<Bitmap>) {
        assertTrue("$name: a frame is blank", f.none { blank(it) })
        assertTrue("$name: every frame alike", f.drop(1).any { !it.sameAs(f[0]) })
    }

    private fun assertStill(name: String, f: List<Bitmap>) {
        assertTrue("$name: a frame is blank", f.none { blank(it) })
        assertTrue("$name: a still view moved", f.all { it.sameAs(f[0]) })
    }

    /** Drawn twice at one instant, [v] draws the same: nothing a frame leaves behind changes the next. */
    private fun assertRepeatable(name: String, v: View) = assertTrue("$name: a second draw at the same instant differs", shot(v).sameAs(shot(v)))

    private val steps = listOf(0L, 180L, 420L, 950L, 1700L)

    // ---- ha-progress-bar and ha-spinner (More Info of an update)

    @Test
    fun progressBarFrames() {
        val c = ctx()
        val dp = activity.resources.displayMetrics.density
        val h = (12 * dp).toInt()
        val withValue = place(HaProgressBar(c).apply { bind(42f) }, 300, h)
        assertMoves("progress-42", frames("progress-42", withValue, steps))
        assertRepeatable("progress-42", withValue)
        root.removeAllViews()
        val indeterminate = place(HaProgressBar(c).apply { bind(null) }, 300, h)
        assertMoves("progress-indeterminate", frames("progress-indeterminate", indeterminate, steps))
        root.removeAllViews()
        // Two bars from one instant: one drawn at 300 px, then both at 200, where the first's cached shapes must follow.
        val a = place(HaProgressBar(c).apply { bind(70f) }, 300, h)
        val b = HaProgressBar(c).apply { bind(70f) }
        frames("progress-resize-before", a, listOf(250L))
        place(a, 200, h)
        root.addView(b, FrameLayout.LayoutParams(200, h))
        relayout(b)
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
        val fa = shot(a).also { save("progress-resize-warm", it) }
        val fb = shot(b).also { save("progress-resize-fresh", it) }
        assertTrue("a resized bar draws as a fresh one", fa.sameAs(fb))
    }

    @Test
    fun progressBarStillWithoutAnimations() {
        animations(false)
        val c = ctx()
        val h = (12 * activity.resources.displayMetrics.density).toInt()
        val bar = place(HaProgressBar(c).apply { bind(42f) }, 300, h)
        assertStill("progress-still", frames("progress-still", bar, steps))
        root.removeAllViews()
        val ind = place(HaProgressBar(c).apply { bind(null) }, 300, h)
        assertStill("progress-indeterminate-still", frames("progress-indeterminate-still", ind, steps))
    }

    @Test
    fun spinnerFrames() {
        val c = ctx()
        val dp = activity.resources.displayMetrics.density
        val big = place(HaSpinner(c, 48f), (48 * dp).toInt(), (48 * dp).toInt())
        assertMoves("spinner-48", frames("spinner-48", big, steps))
        assertRepeatable("spinner-48", big)
        root.removeAllViews()
        val small = place(HaSpinner(c, 14f, small = true).apply { color = 0xFF2196F3.toInt() }, (14 * dp).toInt(), (14 * dp).toInt())
        assertMoves("spinner-14", frames("spinner-14", small, steps))
        // A resized spinner draws its ring at the new size, as a fresh one does.
        val a = place(HaSpinner(c, 48f), (48 * dp).toInt(), (48 * dp).toInt())
        val b = HaSpinner(c, 48f)
        shot(a)
        place(a, (30 * dp).toInt(), (30 * dp).toInt())
        root.addView(b, FrameLayout.LayoutParams((30 * dp).toInt(), (30 * dp).toInt()))
        relayout(b)
        assertTrue("a resized spinner draws as a fresh one", shot(a).sameAs(shot(b)))
    }

    @Test
    fun spinnerStillWithoutAnimations() {
        animations(false)
        val dp = activity.resources.displayMetrics.density
        val s = place(HaSpinner(ctx(), 48f), (48 * dp).toInt(), (48 * dp).toInt())
        assertStill("spinner-still", frames("spinner-still", s, steps))
    }

    // ---- Bubble Card's name marquee

    private fun bubbleLine(cssWidth: Int, name: String): Pair<BubbleCardView, BubbleTextLine> {
        store.putLocal(EntityState("light.k", "off", mapOf("friendly_name" to name)))
        val json = """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "light.k", "card_layout": "large"}"""
        val card = BubbleCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))
        val dp = activity.resources.displayMetrics.density
        place(card, (cssWidth * dp).toInt(), (56 * dp).toInt())
        ShadowLooper.idleMainLooper()
        relayout(card)
        fun walk(v: View): BubbleTextLine? {
            if (v is BubbleTextLine && v.wholeText.toString() == name) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            return null
        }
        return card to walk(card)!!
    }

    @Test
    fun bubbleMarqueeFrames() {
        val (card, line) = bubbleLine(150, "Kitchen Pendant over the island")
        val f = frames("bubble-marquee", card, steps) { line }
        assertMoves("bubble-marquee", f)
        assertRepeatable("bubble-marquee", line)
        // Wider: still too narrow for the name, the fade's edges move with the box.
        place(card, (200 * activity.resources.displayMetrics.density).toInt(), (56 * activity.resources.displayMetrics.density).toInt())
        assertMoves("bubble-marquee-wider", frames("bubble-marquee-wider", card, listOf(0L, 300L, 900L)) { line })
        // A name that fits draws as a plain line.
        root.removeAllViews()
        val (fits, short) = bubbleLine(300, "Desk")
        assertStill("bubble-fits", frames("bubble-fits", fits, listOf(0L, 400L)) { short })
    }

    // ---- The gauge's sweep

    private fun gauge(config: String, state: String): GaugeCardView {
        store.putLocal(EntityState("sensor.ink", state, mapOf("friendly_name" to "Ink", "unit_of_measurement" to "%")))
        return GaugeCardView(ctx(), LovelaceParser.parseCard(JSONObject(config)))
    }

    @Test
    fun gaugeSweepFrames() {
        // Bound before it's in a window, a gauge starts settled (HaMotion.run): it sweeps only to a value that comes later.
        val plain = place(gauge("""{"type": "gauge", "entity": "sensor.ink"}""", "74"), 400)
        assertStill("gauge-plain", frames("gauge-plain", plain, listOf(0L, 300L)))
        assertRepeatable("gauge-plain", plain)
        store.putLocal(EntityState("sensor.ink", "31", mapOf("friendly_name" to "Ink", "unit_of_measurement" to "%")))
        assertMoves("gauge-plain-change", frames("gauge-plain-change", plain, listOf(0L, 120L, 300L, 600L, 1200L)))
        root.removeAllViews()
        val needle = place(gauge("""{"type": "gauge", "entity": "sensor.ink", "needle": true, "severity": {"green": 50, "yellow": 20, "red": 10}}""", "74"), 400)
        assertStill("gauge-needle", frames("gauge-needle", needle, listOf(0L, 300L)))
        // A new value sweeps the needle and redraws its text.
        store.putLocal(EntityState("sensor.ink", "18", mapOf("friendly_name" to "Ink", "unit_of_measurement" to "%")))
        val after = frames("gauge-needle-change", needle, listOf(0L, 250L, 1300L))
        assertMoves("gauge-needle-change", after)
        // Settled at 18, it draws what a fresh gauge settled at 18 does.
        root.removeAllViews()
        val fresh = place(gauge("""{"type": "gauge", "entity": "sensor.ink", "needle": true, "severity": {"green": 50, "yellow": 20, "red": 10}}""", "18"), 400)
        val settled = frames("gauge-needle-fresh", fresh, listOf(0L, 1300L)).last()
        assertTrue("a gauge that changed value draws as a fresh one", after.last().sameAs(settled))
    }

    // ---- The cover's drawing (More Info of a cover)

    private fun cover(state: String, vararg attrs: Pair<String, Any?>) =
        EntityState("cover.shade", state, mapOf("supported_features" to 255, "friendly_name" to "Shade") + attrs)

    @Test fun coverFrameUsesTheSameSurfaceAsItsSheet() {
        fun drawing(wide: Boolean, sheet: String): Bitmap {
            val vars = mapOf("ha-dialog-surface-backdrop-filter" to "blur(6px)", "ha-dialog-surface-background" to "#ff0000",
                "ha-bottom-sheet-surface-background" to sheet)
            val theme = ThemeResolver.resolve(ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(vars))), true, "t")
            val v = CoverControlView(testContext(activity, theme = theme), wide)
            v.bind(cover("open", "device_class" to "shade", "current_position" to 60), CoverMode.POSITION, null)
            return shot(place(v, 300)).also { root.removeView(v) }
        }
        val dialog = drawing(true, "#0000ff")
        assertTrue(dialog.sameAs(drawing(false, "#ff0000")))
        assertTrue(!dialog.sameAs(drawing(false, "#0000ff")))
    }

    @Test
    fun coverFrames() {
        val c = ctx()
        val v = CoverControlView(c, wide = true)
        v.bind(cover("open", "device_class" to "shade", "current_position" to 60), CoverMode.POSITION, null)
        place(v, 300)
        frames("cover-shade-rest", v, listOf(0L, 200L))
        // Opening, with a value asked for: the springs move, the chevrons drift, the ghost shows where it goes.
        v.bind(cover("opening", "device_class" to "shade", "current_position" to 20), CoverMode.POSITION, CoverRequest(CoverMode.POSITION, 90.0))
        val moving = frames("cover-shade-moving", v, steps)
        assertMoves("cover-shade-moving", moving)
        assertRepeatable("cover-shade-moving", v)
        // A blind in tilt: the gauge handle.
        root.removeAllViews()
        val blind = CoverControlView(c, wide = true)
        blind.bind(cover("open", "device_class" to "blind", "current_position" to 40, "current_tilt_position" to 30), CoverMode.TILT, null)
        place(blind, 300)
        blind.bind(cover("closing", "device_class" to "blind", "current_position" to 40, "current_tilt_position" to 80), CoverMode.TILT, null)
        assertMoves("cover-blind-tilt", frames("cover-blind-tilt", blind, steps))
        // A garage door, left to right.
        root.removeAllViews()
        val garage = CoverControlView(c, wide = true)
        garage.bind(cover("closing", "device_class" to "garage", "current_position" to 70), CoverMode.POSITION, null)
        place(garage, 300)
        assertMoves("cover-garage", frames("cover-garage", garage, steps))
    }

    @Test
    fun coverStillWithoutAnimationsDrawsAsAFreshOne() {
        animations(false)
        val c = ctx()
        val v = CoverControlView(c, wide = true)
        v.bind(cover("opening", "device_class" to "shade", "current_position" to 60), CoverMode.POSITION, null)
        place(v, 300)
        assertStill("cover-still", frames("cover-still", v, steps))
        v.bind(cover("closing", "device_class" to "shade", "current_position" to 25), CoverMode.POSITION, CoverRequest(CoverMode.POSITION, 10.0))
        val warm = frames("cover-still-changed", v, listOf(0L, 300L)).last()
        val fresh = CoverControlView(c, wide = true)
        fresh.bind(cover("closing", "device_class" to "shade", "current_position" to 25), CoverMode.POSITION, CoverRequest(CoverMode.POSITION, 10.0))
        root.addView(fresh, FrameLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
        relayout(fresh)
        assertTrue("a cover that moved draws as a fresh one", warm.sameAs(shot(fresh)))
    }

    // ---- The vacuum's robot (More Info of a vacuum)

    private fun vacuum(state: String) = EntityState("vacuum.robot", state, mapOf("friendly_name" to "Robot"))

    @Test
    fun vacuumFrames() {
        val c = ctx()
        val dp = activity.resources.displayMetrics.density
        val size = (200 * dp).toInt()
        for (state in listOf("cleaning", "returning", "docked", "error", "idle")) {
            root.removeAllViews()
            val v = place(VacuumStatusView(c).apply { bind(vacuum(state)) }, size, size)
            val f = frames("vacuum-$state", v, steps)
            if (state == "idle") assertStill("vacuum-$state", f) else assertMoves("vacuum-$state", f)
            assertRepeatable("vacuum-$state", v)
        }
    }

    @Test
    fun vacuumStillWithoutAnimationsDrawsAsAFreshOne() {
        animations(false)
        val c = ctx()
        val size = (200 * activity.resources.displayMetrics.density).toInt()
        val v = place(VacuumStatusView(c).apply { bind(vacuum("cleaning")) }, size, size)
        assertStill("vacuum-still-cleaning", frames("vacuum-still-cleaning", v, steps))
        for (state in listOf("returning", "docked")) {
            v.bind(vacuum(state))
            val warm = frames("vacuum-still-$state", v, listOf(0L, 400L)).last()
            val fresh = VacuumStatusView(c).apply { bind(vacuum(state)) }
            root.addView(fresh, FrameLayout.LayoutParams(size, size))
            relayout(fresh)
            assertTrue("a vacuum that changed pose draws as a fresh one ($state)", warm.sameAs(shot(fresh)))
            assertFalse(blank(warm))
            root.removeView(fresh)
        }
    }
}
