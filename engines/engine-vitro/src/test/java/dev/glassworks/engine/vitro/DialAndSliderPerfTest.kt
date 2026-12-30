/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.BrightnessDialView
import dev.glassworks.engine.vitro.cards.ClimateHandle
import dev.glassworks.engine.vitro.cards.ClimateTargets
import dev.glassworks.engine.vitro.cards.DIAL_DRAG_COOLDOWN_MS
import dev.glassworks.engine.vitro.cards.DialCachePool
import dev.glassworks.engine.vitro.cards.DialInfo
import dev.glassworks.engine.vitro.cards.DialReadings
import dev.glassworks.engine.vitro.cards.GeckoInfoColumn
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.cards.LightDialStaticCache
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.icons.IconSets
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.platform.Platform
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DialAndSliderPerfTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val prevLocale = HaLocale.current

    @After
    fun tearDown() {
        DialCachePool.trim()
        IconSets.resetForTests()
        HaDisplay.reset()
        HaLocale.set(prevLocale, notify = false)
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun drawHardware(v: View) {
        val rn = android.graphics.RenderNode("test-${v.javaClass.simpleName}")
        rn.setPosition(0, 0, v.width, v.height)
        val rc = rn.beginRecording()
        try {
            v.draw(rc)
        } finally {
            rn.endRecording()
        }
        rn.discardDisplayList()
    }

    private fun touchThermo(dial: ThermostatDialView, action: Int, v: Double) {
        val angle = Math.toRadians(135.0 + 270.0 * (v - 10.0) / 20.0)
        val r = minOf(dial.width, dial.height) * 145f / 320f
        val t = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(
            t, t, action,
            (dial.width / 2f + r * cos(angle)).toFloat(),
            (dial.height / 2f + r * sin(angle)).toFloat(),
            0,
        )
        dial.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun touchLight(dial: BrightnessDialView, action: Int, frac: Float) {
        val angle = Math.toRadians(135.0 + 270.0 * frac)
        val r = minOf(dial.width, dial.height) * 145f / 320f
        val t = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(
            t, t, action,
            (dial.width / 2f + r * cos(angle)).toFloat(),
            (dial.height / 2f + r * sin(angle)).toFloat(),
            0,
        )
        dial.dispatchTouchEvent(e)
        e.recycle()
    }

    @Test
    fun climateTargetsFastPathsMatchBigDecimal() {
        val steps = listOf(1.0, 2.0, 5.0, 10.0, 0.5, 0.1, 0.2, 0.25, 0.05, 0.01, 0.125, 0.005, 0.001, 0.333)
        for (step in steps) {
            val expectedDec = BigDecimal(kotlin.math.abs(step).toString()).stripTrailingZeros().scale().coerceAtLeast(0)
            assertEquals("decimalsOf($step)", expectedDec, ClimateTargets.decimalsOf(step))
            for (k in -40..80) {
                val raw = k * step
                val expected = BigDecimal(raw).setScale(expectedDec, RoundingMode.HALF_UP).toDouble()
                assertEquals("roundToStep($raw, $step)", expected, ClimateTargets.roundToStep(raw, step), 0.0)
            }
        }
        // Halfway ties must still match BigDecimal HALF_UP exactly.
        assertEquals(BigDecimal(2.5).setScale(0, RoundingMode.HALF_UP).toDouble(), ClimateTargets.roundToStep(2.5, 1.0), 0.0)
        assertEquals(BigDecimal(-2.5).setScale(0, RoundingMode.HALF_UP).toDouble(), ClimateTargets.roundToStep(-2.5, 1.0), 0.0)
        assertEquals(BigDecimal(20.15).setScale(1, RoundingMode.HALF_UP).toDouble(), ClimateTargets.roundToStep(20.15, 0.1), 0.0)
    }

    @Test
    fun fastSplitTempMatchesReferenceAcrossLocales() {
        fun reference(v: Double, step: Double): Pair<String, String> {
            val digits = ClimateTargets.decimalsOf(step)
            if (digits == 0) return HaDisplay.formatFixed(v, 0) to ""
            val text = HaDisplay.formatFixed(v, digits)
            val mark = HaFormat.decimalMark()
            val at = text.lastIndexOf(mark)
            return if (at < 0) text to "" else text.substring(0, at) to text.substring(at)
        }
        val locales = listOf(
            FrontendLocale(language = "en", numberFormat = "comma_decimal"),
            FrontendLocale(language = "de", numberFormat = "decimal_comma"),
            FrontendLocale(language = "fr", numberFormat = "space_comma"),
            FrontendLocale(language = "ar", numberFormat = "language"),
            FrontendLocale(language = "en", numberFormat = "none"),
        )
        val values = listOf(-5.5, 0.0, 7.3, 19.0, 20.5, 21.0, 21.25, 30.2, 100.0, 1000.5)
        val steps = listOf(1.0, 0.5, 0.1, 0.25)
        for (loc in locales) {
            HaLocale.set(loc, notify = false)
            for (step in steps) {
                for (v in values) {
                    assertEquals("loc=${loc.language}/${loc.numberFormat} v=$v step=$step", reference(v, step), DialInfo.fastSplitTemp(v, step))
                }
            }
        }
    }

    @Test
    fun dialInfoSplitStaticAndDynamicDrawsPixelIdenticallyToFullDraw() {
        val c = ctx()
        val cases = listOf(
            Triple(DialInfo.Primary.SINGLE, DialInfo.Small.CURRENT, Triple(21.5 as Double?, null as Double?, null as Double?)),
            Triple(DialInfo.Primary.RANGE, DialInfo.Small.CURRENT, Triple(null, 19.5, 24.0)),
            Triple(DialInfo.Primary.CURRENT, DialInfo.Small.TARGET, Triple(21.5, null, null)),
            Triple(DialInfo.Primary.CURRENT, DialInfo.Small.RANGE, Triple(null, 19.5, 24.0)),
        )
        for ((primary, small, vals) in cases) {
            val readings = object : DialReadings {
                override val target = vals.first
                override val low = vals.second
                override val high = vals.third
                override val step = 0.5
                override val selected = ClimateHandle.LOW
                override val stateLabel = "Heating"
                override val waterHeater = false
                override val humidifier = false
                override val climateHumidity = false
                override val rtl = false
                override val ink = c.theme.primaryTextColor
            }
            val fullInfo = DialInfo(c, "°C", true, readings).apply { place(300f, 10f, 160f) }
            val splitInfo = DialInfo(c, "°C", true, readings).apply { place(300f, 10f, 160f) }
            val fullBmp = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            val splitBmp = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            val tint = 0xFFFF8100.toInt()
            fullInfo.draw(Canvas(fullBmp), "Heating", tint, primary, 20.5, tint, small)
            val splitCanvas = Canvas(splitBmp)
            splitInfo.draw(splitCanvas, "Heating", tint, primary, 20.5, tint, small, drawDynamic = false)
            splitInfo.draw(splitCanvas, "Heating", tint, primary, 20.5, tint, small, drawStatic = false)
            assertTrue("pixel-identical for $primary/$small", fullBmp.sameAs(splitBmp))
            assertEquals("lowRect matches for $primary/$small", fullInfo.lowRect, splitInfo.lowRect)
            assertEquals("highRect matches for $primary/$small", fullInfo.highRect, splitInfo.highRect)
        }
    }

    @Test
    fun thermostatDialUpdatesDescriptionOnDragRelease() {
        val commits = ArrayList<Double>()
        val dial = ThermostatDialView(ctx(), "°C").apply { onCommit = { commits += it } }
        dial.bind(10.0, 30.0, 0.5, 20.5, 21.0, "heat", "heating")
        dial.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY))
        dial.layout(0, 0, 320, 320)
        touchThermo(dial, MotionEvent.ACTION_DOWN, 21.0)
        touchThermo(dial, MotionEvent.ACTION_MOVE, 24.5)
        touchThermo(dial, MotionEvent.ACTION_UP, 24.5)
        assertEquals(listOf(24.5), commits)
        assertTrue(dial.contentDescription.toString(), "24.5 °C" in dial.contentDescription.toString())
    }

    @Test
    fun geckoInfoColumnShrinkIntoMatchesShrink() {
        val out = FloatArray(2)
        val cases = listOf(
            floatArrayOf(24f, 24f, 22.5f, 60f),
            floatArrayOf(24f, 24f, 22.5f, 46f),
            floatArrayOf(30f, 24f, 22.5f, 46f),
            floatArrayOf(30f, 24f, 22.5f, 30f),
            floatArrayOf(0f, 24f, 22.5f, 23f),
            floatArrayOf(22.5f, 24f, 22.5f, 45f),
        )
        for (tc in cases) {
            val expected = GeckoInfoColumn.shrink(tc[0], tc[1], tc[2], tc[3])
            GeckoInfoColumn.shrinkInto(tc[0], tc[1], tc[2], tc[3], out)
            assertEquals("labelH for ${tc.toList()}", expected.first, out[0], 0f)
            assertEquals("curH for ${tc.toList()}", expected.second, out[1], 0f)
        }
    }

    @Test
    fun thermostatCardLayersSteppersOnlyWhileDragging() {
        MdiIcons.init(activity)
        val c = ctx()
        c.store.putLocal(
            EntityState(
                "climate.living", "heat",
                mapOf(
                    "supported_features" to 1, "hvac_modes" to listOf("off", "heat"),
                    "min_temp" to 10, "max_temp" to 30, "target_temp_step" to 0.5,
                    "temperature" to 21.0, "current_temperature" to 20.5, "hvac_action" to "heating",
                ),
            ),
        )
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"thermostat","entity":"climate.living"}"""))
        val card = ThermostatCardView(c, cfg)
        val host = FrameLayout(activity).also { activity.setContentView(it) }
        host.addView(card, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
        shadowOf(Looper.getMainLooper()).idle()
        card.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.AT_MOST),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)

        fun allViews(v: View): List<View> =
            listOf(v) + if (v is ViewGroup) List(v.childCount) { allViews(v.getChildAt(it)) }.flatten() else emptyList()
        val views = allViews(card)
        val dial = views.filterIsInstance<ThermostatDialView>().first()
        val steppers = views.filterIsInstance<LinearLayout>().first {
            it.orientation == LinearLayout.HORIZONTAL && it.childCount == 2 && it.getChildAt(0).isClickable
        }
        assertEquals(View.VISIBLE, steppers.visibility)
        assertEquals(View.LAYER_TYPE_NONE, steppers.layerType)

        // Start dragging (after RingTouch's in-card rest window): steppers acquire transient hardware layer.
        touchThermo(dial, MotionEvent.ACTION_DOWN, 21.0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        touchThermo(dial, MotionEvent.ACTION_MOVE, 24.5)
        assertEquals(View.LAYER_TYPE_HARDWARE, steppers.layerType)

        // Release drag: steppers stay warm during drag cooldown, then drop hardware layer cleanly.
        touchThermo(dial, MotionEvent.ACTION_UP, 24.5)
        assertEquals(View.LAYER_TYPE_HARDWARE, steppers.layerType)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DIAL_DRAG_COOLDOWN_MS + 50))
        assertEquals(View.LAYER_TYPE_NONE, steppers.layerType)

        // Cancelled drag also releases hardware layer after cooldown, and detach releases immediately.
        touchThermo(dial, MotionEvent.ACTION_DOWN, 24.5)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        touchThermo(dial, MotionEvent.ACTION_MOVE, 22.0)
        assertEquals(View.LAYER_TYPE_HARDWARE, steppers.layerType)
        touchThermo(dial, MotionEvent.ACTION_CANCEL, 22.0)
        host.removeView(card)
        assertEquals(View.LAYER_TYPE_NONE, steppers.layerType)
    }

    @Test
    fun brightnessDialDrawsIdenticallyWithCachedIconPath() {
        MdiIcons.init(activity)
        val dial = BrightnessDialView(activity, 0xFFFFC107.toInt(), 0x4D888888, 0xFF888888.toInt(), 0xFFFFC107.toInt())
        dial.update(isOn = true, frac = 0.6f, iconName = "lightbulb", dimmable = true, enabled = true)
        dial.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        dial.layout(0, 0, 200, 200)
        val first = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val second = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        dial.draw(Canvas(first))
        dial.draw(Canvas(second))
        assertTrue("repeated draw with cached iconPath must be pixel-identical", first.sameAs(second))
    }

    @Test
    fun brightnessDialRedrawsLateArrivingCustomIcon() {
        val customName = "phu:late-lamp"
        val customPath = MdiIcons.pathFor(customName)
        assertTrue("foreign icon starts empty before IconSets loads it", customPath.isEmpty)

        val dial = BrightnessDialView(activity, 0xFFFFC107.toInt(), 0x4D888888, 0xFF888888.toInt(), 0xFFFFC107.toInt())
        dial.update(isOn = true, frac = 0.6f, iconName = customName, dimmable = true, enabled = true)
        dial.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        dial.layout(0, 0, 200, 200)

        // First draw caches the empty transformed path, and LightDialStaticCache caches the same path reference.
        val before = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        dial.draw(Canvas(before))
        assertEquals(0, Color.alpha(before.getPixel(100, 100)))

        val staticCache = LightDialStaticCache {}
        var records = 0
        val rn = android.graphics.RenderNode("test-late-icon")
        rn.setPosition(0, 0, 200, 200)
        val rc1 = rn.beginRecording()
        try {
            staticCache.draw(rc1, 200, 200, true, 0x4D888888, 0xFFFFC107.toInt(), customPath, MdiIcons.pathRevision) {
                records++
            }
        } finally {
            rn.endRecording()
        }
        assertEquals(1, records)

        // Simulate IconSets.arrived(): fill the exact same Path in place and notify MdiIcons.changed().
        customPath.addRect(4f, 4f, 20f, 20f, Path.Direction.CW)
        MdiIcons.changed(customPath)
        dial.invalidate()

        val after = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        dial.draw(Canvas(after))
        assertFalse("drawn dial must change once custom icon Path is populated", before.sameAs(after))
        assertTrue("center pixel must now render the newly arrived icon", Color.alpha(after.getPixel(100, 100)) > 0)

        // Hardware LightDialStaticCache must also re-record for the same Path reference after pathRevision bumps.
        val rc2 = rn.beginRecording()
        try {
            staticCache.draw(rc2, 200, 200, true, 0x4D888888, 0xFFFFC107.toInt(), customPath, MdiIcons.pathRevision) {
                records++
            }
        } finally {
            rn.endRecording()
        }
        assertEquals("LightDialStaticCache must rebuild when MdiIcons.pathRevision bumps", 2, records)
        staticCache.release()
        rn.discardDisplayList()
    }

    @Test
    fun releasingDialRenderNodeCacheInvalidatesAttachedViews() {
        MdiIcons.init(activity)
        val host = FrameLayout(activity).also { activity.setContentView(it) }
        val thermo = ThermostatDialView(ctx(), "°C").apply { bind(10.0, 30.0, 0.5, 20.5, 21.0, "heat", "heating") }
        val light = BrightnessDialView(activity, 0xFFFFC107.toInt(), 0x4D888888, 0xFF888888.toInt(), 0xFFFFC107.toInt()).apply {
            update(isOn = true, frac = 0.6f, iconName = "lightbulb", dimmable = true, enabled = true)
        }
        host.addView(thermo, FrameLayout.LayoutParams(320, 320))
        host.addView(light, FrameLayout.LayoutParams(200, 200))
        shadowOf(Looper.getMainLooper()).idle()
        thermo.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY))
        thermo.layout(0, 0, 320, 320)
        light.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        light.layout(0, 0, 200, 200)

        // Drag ThermostatDialView so DialDragCache populates hardware RenderNodes, then release and let cooldown elapse.
        touchThermo(thermo, MotionEvent.ACTION_DOWN, 21.0)
        touchThermo(thermo, MotionEvent.ACTION_MOVE, 24.5)
        drawHardware(thermo)
        touchThermo(thermo, MotionEvent.ACTION_UP, 24.5)

        // Drag BrightnessDialView so LightDialStaticCache populates its hardware RenderNode, then release.
        touchLight(light, MotionEvent.ACTION_DOWN, 0.6f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        touchLight(light, MotionEvent.ACTION_MOVE, 0.8f)
        drawHardware(light)
        touchLight(light, MotionEvent.ACTION_UP, 0.8f)

        shadowOf(thermo).clearWasInvalidated()
        shadowOf(light).clearWasInvalidated()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DIAL_DRAG_COOLDOWN_MS + 100))
        assertTrue("ThermostatDialView must invalidate after discarding DialDragCache RenderNodes", shadowOf(thermo).wasInvalidated())
        assertTrue("BrightnessDialView must invalidate after discarding LightDialStaticCache RenderNode", shadowOf(light).wasInvalidated())
    }

    @Test
    fun dialCachePoolEnforcesCapAndReleasesOnHidePauseAndMemoryTrim() {
        // 1. Pool enforces its total byte cap by evicting the least-recently-used entry.
        val evicted = ArrayList<Int>()
        val entries = (0 until 3).map { idx ->
            object : DialCachePool.Releasable {
                override fun releaseFromPool() {
                    evicted += idx
                }
            }
        }
        val halfCap = DialCachePool.MAX_TOTAL_BYTES / 2
        assertTrue(DialCachePool.claim(entries[0], halfCap))
        assertTrue(DialCachePool.claim(entries[1], halfCap))
        assertEquals(DialCachePool.MAX_TOTAL_BYTES, DialCachePool.usedBytes)
        assertTrue(DialCachePool.claim(entries[2], halfCap))
        assertEquals(listOf(0), evicted)
        assertTrue(DialCachePool.usedBytes <= DialCachePool.MAX_TOTAL_BYTES)
        DialCachePool.trim()
        assertEquals(0L, DialCachePool.usedBytes)

        // 2. Real cards populate DialCachePool on hardware drag and drop to 0 on hide, pause, and memory trim.
        MdiIcons.init(activity)
        val c = ctx()
        c.store.putLocal(
            EntityState(
                "climate.living", "heat",
                mapOf(
                    "supported_features" to 1, "hvac_modes" to listOf("off", "heat"),
                    "min_temp" to 10, "max_temp" to 30, "target_temp_step" to 0.5,
                    "temperature" to 21.0, "current_temperature" to 20.5, "hvac_action" to "heating",
                ),
            ),
        )
        c.store.putLocal(EntityState("light.desk", "on", mapOf("brightness" to 150, "supported_color_modes" to listOf("brightness"))))
        val thermoCard = ThermostatCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"thermostat","entity":"climate.living"}""")))
        val lightCard = LightCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"light","entity":"light.desk"}""")))
        val host = FrameLayout(activity).also { activity.setContentView(it) }
        host.addView(thermoCard, FrameLayout.LayoutParams(400, 420))
        host.addView(lightCard, FrameLayout.LayoutParams(320, 320))
        shadowOf(Looper.getMainLooper()).idle()
        thermoCard.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY))
        thermoCard.layout(0, 0, 400, 420)
        lightCard.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY))
        lightCard.layout(0, 0, 320, 320)

        fun allViews(v: View): List<View> =
            listOf(v) + if (v is ViewGroup) List(v.childCount) { allViews(v.getChildAt(it)) }.flatten() else emptyList()
        val thermoDial = allViews(thermoCard).filterIsInstance<ThermostatDialView>().first()
        val lightDial = allViews(lightCard).filterIsInstance<BrightnessDialView>().first()

        fun populateBoth(fromTemp: Double, toTemp: Double, fromFrac: Float, toFrac: Float) {
            touchThermo(thermoDial, MotionEvent.ACTION_DOWN, fromTemp)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
            touchThermo(thermoDial, MotionEvent.ACTION_MOVE, toTemp)
            drawHardware(thermoDial)
            val afterThermo = DialCachePool.usedBytes
            assertTrue("thermostat hardware drag must claim bytes in DialCachePool", afterThermo > 0L)
            touchThermo(thermoDial, MotionEvent.ACTION_UP, toTemp)

            touchLight(lightDial, MotionEvent.ACTION_DOWN, fromFrac)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
            touchLight(lightDial, MotionEvent.ACTION_MOVE, toFrac)
            drawHardware(lightDial)
            assertTrue("light hardware drag must claim additional bytes in DialCachePool", DialCachePool.usedBytes > afterThermo)
            touchLight(lightDial, MotionEvent.ACTION_UP, toFrac)
        }

        // Hiding the host view drops all cached dial layers immediately.
        populateBoth(21.0, 24.0, 0.59f, 0.8f)
        host.visibility = View.GONE
        assertEquals("hiding views must release DialCachePool bytes", 0L, DialCachePool.usedBytes)
        host.visibility = View.VISIBLE

        // Pausing the cards (view hidden) drops all cached dial layers immediately.
        populateBoth(24.0, 21.0, 0.8f, 0.59f)
        thermoCard.setViewHidden(true)
        lightCard.setViewHidden(true)
        assertEquals("pausing cards must release DialCachePool bytes", 0L, DialCachePool.usedBytes)
        thermoCard.setViewHidden(false)
        lightCard.setViewHidden(false)

        // Memory trim drops all cached dial layers immediately.
        populateBoth(21.0, 24.0, 0.59f, 0.8f)
        VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals("memory trim must release DialCachePool bytes", 0L, DialCachePool.usedBytes)
    }

    @Test
    @Config(sdk = [27])
    fun dialsDrawAndDragCleanlyWithoutRenderNode() {
        assertFalse("API 27 must take the non-RenderNode path", Platform.hasRenderNode)
        MdiIcons.init(activity)
        val commits = ArrayList<Double>()
        val thermo = ThermostatDialView(ctx(), "°C").apply {
            onCommit = { commits += it }
            bind(10.0, 30.0, 0.5, 20.5, 21.0, "heat", "heating")
        }
        var brightness: Int? = null
        val light = BrightnessDialView(activity, 0xFFFFC107.toInt(), 0x4D888888, 0xFF888888.toInt(), 0xFFFFC107.toInt()).apply {
            onBrightness = { brightness = it }
            update(isOn = true, frac = 0.5f, iconName = "lightbulb", dimmable = true, enabled = true)
        }
        val host = FrameLayout(activity).also { activity.setContentView(it) }
        host.addView(thermo, FrameLayout.LayoutParams(320, 320))
        host.addView(light, FrameLayout.LayoutParams(200, 200))
        shadowOf(Looper.getMainLooper()).idle()
        thermo.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY))
        thermo.layout(0, 0, 320, 320)
        light.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        light.layout(0, 0, 200, 200)

        class FakeHardwareCanvas(bmp: Bitmap) : Canvas(bmp) {
            override fun isHardwareAccelerated(): Boolean = true
        }

        val thermoBmp = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        touchThermo(thermo, MotionEvent.ACTION_DOWN, 21.0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        touchThermo(thermo, MotionEvent.ACTION_MOVE, 24.5)
        thermo.draw(FakeHardwareCanvas(thermoBmp))
        touchThermo(thermo, MotionEvent.ACTION_UP, 24.5)

        val lightBmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        touchLight(light, MotionEvent.ACTION_DOWN, 0.5f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        touchLight(light, MotionEvent.ACTION_MOVE, 0.8f)
        light.draw(FakeHardwareCanvas(lightBmp))
        touchLight(light, MotionEvent.ACTION_UP, 0.8f)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DIAL_DRAG_COOLDOWN_MS + 50))
        assertEquals(listOf(24.5), commits)
        assertTrue("brightness commit expected on API 27", brightness != null)
        assertEquals("non-RenderNode path must not claim DialCachePool entries", 0L, DialCachePool.usedBytes)
    }
}
