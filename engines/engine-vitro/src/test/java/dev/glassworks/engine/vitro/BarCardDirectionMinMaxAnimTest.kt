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
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.BarCardFlex
import dev.glassworks.engine.vitro.cards.BarCardModel
import dev.glassworks.engine.vitro.cards.BarCardView
import dev.glassworks.engine.vitro.cards.BarFillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * `custom:bar-card` 3.2.0 `positions.minmax`, `direction: up`, and throttled change `animation` (#3367).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BarCardDirectionMinMaxAnimTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val originalScaleReader = AnimatorScale.reader
    private var nowMs = 1_000L

    @After
    fun restoreAnimatorScale() {
        AnimatorScale.reader = originalScaleReader
    }

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        now = { nowMs },
        haConfig = { JSONObject() },
    )

    private fun mount(json: String, vararg states: EntityState, width: Int = 400): Pair<BarCardView, EntityStore> {
        val store = EntityStore().apply { states.forEach { putLocal(it) } }
        val raw = JSONObject(json)
        val view = BarCardView(context(store), CardConfig(raw.getString("type"), raw))
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, width, view.measuredHeight)
        ShadowLooper.idleMainLooper()
        return view to store
    }

    @Test
    fun minMaxInsideAndOutsideFormatWithoutSpaceBeforeUnitAndShiftAutoMargin() {
        val sensor = EntityState("sensor.cpu", "42", mapOf("friendly_name" to "CPU", "unit_of_measurement" to "%"))
        val (insideCard, _) = mount(
            """{"type":"custom:bar-card","entity":"sensor.cpu","min":10,"max":90,"positions":{"minmax":"inside"}}""",
            sensor,
        )
        val insideRow = insideCard.rows.single()
        assertEquals("10%", insideRow.minView!!.text.toString())
        assertEquals("90%", insideRow.maxView!!.text.toString())
        // With minmax inside, bar-card-min owns margin-left: auto and valueInside drops it.
        assertTrue((insideRow.minView.layoutParams as BarCardFlex.Lp).autoStart)
        assertFalse((insideRow.valueView!!.layoutParams as BarCardFlex.Lp).autoStart)
        assertTrue(insideRow.minView.left < insideRow.maxView.left)
        assertTrue(insideRow.maxView.left < insideRow.valueView.left)

        val (outsideCard, _) = mount(
            """{"type":"custom:bar-card","entity":"sensor.cpu","min":0,"max":100,"positions":{"minmax":"outside","value":"outside"}}""",
            sensor,
        )
        val outsideRow = outsideCard.rows.single()
        assertEquals("0%", outsideRow.minView!!.text.toString())
        assertEquals("100%", outsideRow.maxView!!.text.toString())
        // With minmax outside, valueOutside keeps margin-left: auto.
        assertFalse((outsideRow.minView.layoutParams as BarCardFlex.Lp).autoStart)
        assertTrue((outsideRow.valueView!!.layoutParams as BarCardFlex.Lp).autoStart)
    }

    @Test
    fun minMaxDropsUnitWhenStateIsNonNumeric() {
        val unavailable = EntityState("sensor.cpu", "unavailable", mapOf("friendly_name" to "CPU", "unit_of_measurement" to "%"))
        val out = BarCardModel.render(
            BarCardModel(JSONObject("""{"type":"custom:bar-card","entity":"sensor.cpu","min":0,"max":100}""")).bars.single(),
            unavailable,
            BarCardModel.Js.Undefined,
        )
        assertEquals("0", out.minText)
        assertEquals("100", out.maxText)
    }

    /** `#states`, `bar-card-row` and `bar-card-background` have `flex-grow: 1`, but bar-card.ts takes the first away unless the card goes `up`. */
    @Test
    fun barsThatGoUpFillATallerSpace() {
        val states = listOf("a", "b", "c").map { EntityState("sensor.$it", "60", mapOf("friendly_name" to it)) }
        fun card(options: String) = mount("""{"type":"custom:bar-card","entities":["sensor.a","sensor.b","sensor.c"],"columns":2$options}""", states[0], states[1], states[2]).first
        fun BarCardView.tall(height: Int): List<Int> {
            measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            layout(0, 0, 400, measuredHeight)
            return rows.map { it.fill.height }
        }
        val up = card(""","direction":"up"""")
        val natural = up.height
        val bars = up.rows.map { it.fill.height }
        assertEquals("two rows share it", bars.map { it + 50 }, up.tall(natural + 100))
        assertEquals("again, in another space", bars.map { it + 20 }, up.tall(natural + 40))
        assertEquals("and none", bars, up.tall(natural))
        assertEquals("nor in less", bars, up.tall(natural - 10))
        assertEquals(bars.map { it + 50 }, up.tall(natural + 100))
        assertEquals("the card itself stays as tall as it was", natural, up.apply { measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)) }.measuredHeight)
        val right = card("")
        val before = right.rows.map { it.fill.height }
        assertEquals("bars to the right keep their height", before, right.tall(right.height + 100))
    }

    @Test
    fun directionUpStacksColumnReverseAndFillsFromBottom() {
        val sensor = EntityState("sensor.tank", "60", mapOf("friendly_name" to "Tank", "unit_of_measurement" to "%"))
        val (card, _) = mount(
            """{"type":"custom:bar-card","entity":"sensor.tank","direction":"up","height":"160px","positions":{"icon":"outside","name":"inside","value":"outside","minmax":"inside"}}""",
            sensor,
            width = 200,
        )
        val row = card.rows.single()
        assertTrue(row.isUp)
        assertTrue(row.fill.vertical)
        assertEquals(BarCardFlex.Direction.COLUMN_REVERSE, row.card.direction)
        // Visual top-to-bottom in column-reverse: valueOutside -> background -> iconOutside.
        val background = row.fill.parent as View
        val iconBox = row.iconView!!.parent as View
        assertTrue("valueOutside above background", row.valueView!!.top < background.top)
        assertTrue("background above iconOutside", background.bottom <= iconBox.top)
        // Inside the vertical bar, name is near the top and min/max pushed to the bottom via autoTop.
        assertTrue((row.minView!!.layoutParams as BarCardFlex.Lp).autoTop)
        assertTrue(row.nameView!!.bottom < row.minView.top)
        assertTrue(row.minView.bottom <= row.maxView!!.top)
        // Drawing vertical fill fills bottom 60% and leaves top 40% at backgroundbar alpha.
        val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        row.fill.measure(View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        row.fill.layout(0, 0, 100, 100)
        row.fill.draw(Canvas(bmp))
        val topAlpha = android.graphics.Color.alpha(bmp.getPixel(50, 10))
        val bottomAlpha = android.graphics.Color.alpha(bmp.getPixel(50, 85))
        assertTrue("bottom filled ($bottomAlpha) darker/more opaque than top background ($topAlpha)", bottomAlpha > topAlpha)
    }

    @Test
    fun changeAnimationStartsOnlyAfterChangeThrottlesAndStopsOnPauseOrDetach() {
        AnimatorScale.reader = { 1f }
        val (card, store) = mount(
            """{"type":"custom:bar-card","entity":"sensor.load","animation":{"state":"on","speed":4}}""",
            EntityState("sensor.load", "30", mapOf("friendly_name" to "Load", "unit_of_measurement" to "%")),
        )
        val row = card.rows.single()
        // Initial render has no previous value -> animation must NOT tick yet.
        assertEquals(0, row.animationDir)
        assertFalse(row.fill.isAnimating)
        assertFalse(card.animTicking)

        // Increase 30 -> 50 starts increase animation.
        nowMs = 2_000L
        store.putLocal(EntityState("sensor.load", "50", mapOf("friendly_name" to "Load", "unit_of_measurement" to "%")))
        ShadowLooper.idleMainLooper()
        assertEquals(1, row.animationDir)
        assertTrue(row.fill.isAnimating)
        assertTrue(card.animTicking)

        // Advance 1 s through the 4 s cycle: ease-out progress > 0.25 (faster at start).
        nowMs = 3_000L
        Shadows.shadowOf(activity.mainLooper).idleFor(BarCardView.ANIM_FRAME_MS, TimeUnit.MILLISECONDS)
        val ease = row.fill.currentAnimationEase()
        assertTrue("ease-out at t=0.25 should exceed linear 0.25, got $ease", ease > 0.35f && ease < 0.7f)

        // Decrease 50 -> 20 switches direction to -1.
        nowMs = 4_000L
        store.putLocal(EntityState("sensor.load", "20", mapOf("friendly_name" to "Load", "unit_of_measurement" to "%")))
        ShadowLooper.idleMainLooper()
        assertEquals(-1, row.animationDir)

        // Culling/pausing the card stops the tick immediately; resuming restarts it.
        card.setCulled(true)
        assertFalse(card.animTicking)
        card.setCulled(false)
        assertTrue(card.animTicking)

        // Detaching stops the tick cleanly.
        (card.parent as ViewGroup).removeView(card)
        assertFalse(card.animTicking)
    }

    @Test
    fun reducedMotionDisablesAnimationTicker() {
        AnimatorScale.reader = { 0f }
        val (card, store) = mount(
            """{"type":"custom:bar-card","entity":"sensor.load","animation":{"state":"on","speed":4}}""",
            EntityState("sensor.load", "30", mapOf("friendly_name" to "Load")),
        )
        store.putLocal(EntityState("sensor.load", "60", mapOf("friendly_name" to "Load")))
        ShadowLooper.idleMainLooper()
        assertNotNull(card.rows.single())
        assertFalse(card.animTicking)
        // Ease-out boundary sanity.
        assertEquals(0f, BarFillView.cssEaseOut(0f), 1e-4f)
        assertEquals(1f, BarFillView.cssEaseOut(1f), 1e-4f)
    }

    @Test
    fun directionUpAtDefault40pxHeightShrinksNameSoValueStaysInsideBar() {
        val sensor = EntityState("sensor.tank", "72", mapOf("friendly_name" to "Cistern", "unit_of_measurement" to "%"))
        val (card, _) = mount(
            """{"type":"custom:bar-card","entity":"sensor.tank","direction":"up"}""",
            sensor,
            width = 240,
        )
        val row = card.rows.single()
        val background = row.fill.parent as View
        val value = row.valueView!!
        val name = row.nameView!!
        val dp = activity.resources.displayMetrics.density
        assertEquals("default bar height is 40dp", (40f * dp).toInt(), background.height)
        assertTrue(
            "value bottom (${value.bottom}) must stay inside 40dp bar (${background.height})",
            value.bottom <= background.height,
        )
        assertTrue(
            "name (${name.height}) shrinks vertically below its 22.4dp line box so value fits",
            name.height < (15f * dp).toInt(),
        )
    }
}
