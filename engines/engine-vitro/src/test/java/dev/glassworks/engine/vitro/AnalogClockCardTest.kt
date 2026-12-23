/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AnalogClockCardView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.DateCardView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.Date
import java.util.TimeZone

/**
 * HA's analog clock card (`hui-clock-card-analog`) and HA 2026.12's `date_format` presets / `separator-comma`
 * (#3349): hand angles, z-order, dial layer isolation, `SlowTicker` + [Attention] fallback to 1 step/s, animations-off
 * fallback, `holdStill()`, single-item TalkBack, HA 2026.11 vs 2026.12 gating, locale presets, and option routing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class AnalogClockCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val savedLocale = HaLocale.current
    private val savedDeviceTz = HaLocale.deviceTimeZone

    @Before
    fun setUp() {
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "24", timeZone = "local"), notify = false)
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("UTC") }
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        Attention.here()
    }

    @After
    fun tearDown() {
        VitroClock.reset()
        HaLocale.set(savedLocale, notify = false)
        HaLocale.deviceTimeZone = savedDeviceTz
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        Attention.here()
    }

    private fun ctx(haVersion: String = "2026.12.2", serverTz: String = "UTC"): VitroCardContext = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        haConfig = { JSONObject().put("version", haVersion).put("time_zone", serverTz) },
    )

    private fun attachAndDraw(v: View, w: Int = 300, h: Int = 300) {
        val host = FrameLayout(activity)
        host.addView(v, FrameLayout.LayoutParams(w, h))
        activity.setContentView(host)
        host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        host.draw(Canvas(bmp))
        bmp.recycle()
    }

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out += v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    @Test
    fun handAnglesMatchContinuousAndTickMotionAcrossTimeZones() {
        // 2026-11-12 14:35:20.500 UTC -> h=2, m=35, s=20.5
        VitroClock.freeze(1_794_494_120_500L)

        val smooth = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","show_seconds":true,"time_zone":"UTC"}""")),
        )
        attachAndDraw(smooth)
        val (hDeg, mDeg, sDeg) = smooth.renderedAngles
        assertEquals(((2 * 3600f + 35 * 60f + 20.5f) / 43200f) * 360f, hDeg, 0.05f)
        assertEquals(((35 * 60f + 20.5f) / 3600f) * 360f, mDeg, 0.05f)
        assertEquals((20.5f / 60f) * 360f, sDeg, 0.05f)

        val tick = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","show_seconds":true,"seconds_motion":"tick","time_zone":"UTC"}""")),
        )
        attachAndDraw(tick)
        assertEquals(120f, tick.renderedAngles.third, 0.01f)

        // Asia/Tokyo is UTC+9 -> 23:35:20.500 -> h=11 -> (11*3600 + 35*60 + 20.5) / 43200 * 360
        val tokyo = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","show_seconds":true,"time_zone":"Asia/Tokyo"}""")),
        )
        attachAndDraw(tokyo)
        assertEquals(((11 * 3600f + 35 * 60f + 20.5f) / 43200f) * 360f, tokyo.renderedAngles.first, 0.05f)
    }

    @Test
    fun faceStylesTicksAndZOrderMatchHaSpec() {
        VitroClock.freeze(1_794_494_120_000L)

        val numbers = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","clock_size":"medium","face_style":"numbers","ticks":"hour","border":true,"show_seconds":true,"date_format":"short"}""")),
        )
        attachAndDraw(numbers)
        val numTexts = allViews(numbers).filterIsInstance<TextView>().filter { it.text.toString().all(Char::isDigit) }
        assertEquals(12, numTexts.size)
        assertTrue("non-upright numbers rotate around the dial", numTexts.any { it.rotation != 0f })

        val uprightRoman = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","clock_size":"large","face_style":"roman_upright","ticks":"quarter"}""")),
        )
        attachAndDraw(uprightRoman)
        val romans = allViews(uprightRoman).filterIsInstance<TextView>().map { it.text.toString() }
        assertEquals(listOf("XII", "III", "VI", "IX"), romans)
        assertTrue("upright roman numerals keep 0 rotation", allViews(uprightRoman).filterIsInstance<TextView>().all { it.rotation == 0f })

        val noneTicks = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","face_style":"numbers","ticks":"none"}""")),
        )
        attachAndDraw(noneTicks)
        assertEquals("ticks: none draws no numerals", 0, allViews(noneTicks).filterIsInstance<TextView>().size)

        // Separate sibling views in exact HA z-order: dial (0), dateBox (1), hourHand (2), secondHand (3), minuteHand+dot (4).
        val clockBox = allViews(numbers).filterIsInstance<FrameLayout>().first { it !== numbers && it.childCount == 5 }
        assertEquals(5, clockBox.childCount)
        assertEquals("AnalogDialView", clockBox.getChildAt(0).javaClass.simpleName)
        assertEquals("AnalogDateBox", clockBox.getChildAt(1).javaClass.simpleName)
        assertEquals("HandView", clockBox.getChildAt(2).javaClass.simpleName)
        assertEquals("SecondHandView", clockBox.getChildAt(3).javaClass.simpleName)
        assertEquals("HandView", clockBox.getChildAt(4).javaClass.simpleName)
    }

    @Test
    fun continuousFallsBackToOneStepPerSecondWhenAwayOrAnimationsOffAndResumesOnTouch() {
        var now = 1_794_494_120_250L
        VitroClock.freeze(now)

        val card = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","show_seconds":true,"time_zone":"UTC"}""")),
        )
        attachAndDraw(card)
        assertTrue("continuous starts on SlowTicker", card.smoothSecondRunning)
        assertFalse("not stepped while looking", card.steppedSecondRunning)
        assertTrue("static dial sits on hardware layer while seconds move", card.dialLayered)
        assertTrue("VitroView keeps analog clock with seconds off card-wide layer", VitroView.keepsMoving(
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","show_seconds":true}""")),
            activity,
        ))

        // Simulate nobody touching the panel for > 60 s -> falls back to 1 step/s (never stands still).
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Attention.AWAY_MS + 1_000L))
        now += 1_000L
        VitroClock.freeze(now)
        card.draw(Canvas(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)))
        assertFalse("smooth pauses when away", card.smoothSecondRunning)
        assertTrue("steps once per second when away instead of freezing", card.steppedSecondRunning)
        assertEquals("stepped angle snaps to whole second (21 * 6 = 126)", 126f, card.renderedAngles.third, 0.01f)

        // One second later while still away: second hand advances to 22 * 6 = 132.
        now += 1_000L
        VitroClock.freeze(now)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        card.draw(Canvas(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)))
        assertEquals(132f, card.renderedAngles.third, 0.01f)

        // Touch / Attention.here() immediately resumes smooth 15 fps motion.
        now += 500L
        VitroClock.freeze(now)
        Attention.here()
        card.draw(Canvas(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)))
        assertTrue("smooth resumes on Attention.here()", card.smoothSecondRunning)
        assertEquals((22.75f / 60f) * 360f, card.renderedAngles.third, 0.1f)

        // Animations disabled in Android settings -> continuous falls back to 1 step/s, never frozen.
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        card.setViewHidden(true)
        card.setViewHidden(false)
        card.draw(Canvas(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)))
        assertFalse("no smooth SlowTicker when animations off", card.smoothSecondRunning)
        assertTrue("steps once per second when animations off", card.steppedSecondRunning)

        // holdStill() stops motion and zeroes hands to match HA's cancelled CSS animation.
        card.holdStill()
        assertFalse(card.smoothSecondRunning)
        assertFalse(card.steppedSecondRunning)
        assertEquals(Triple(0f, 0f, 0f), card.renderedAngles)
    }

    @Test
    fun talkBackIsSingleAccessibleItemWithFormattedTimeAndNoAnnouncements() {
        VitroClock.freeze(1_794_494_120_000L) // 2026-11-12 14:35:20 UTC
        val am = activity.getSystemService(AccessibilityManager::class.java)
        shadowOf(am).setEnabled(true)

        val card = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","title":"Studio","face_style":"numbers_upright","show_seconds":true,"date_format":"iso","time_zone":"UTC"}""")),
        )
        attachAndDraw(card)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, card.importantForAccessibility)
        assertEquals("Studio, 14:35:20, 2026-11-12", card.contentDescription?.toString())

        // All numerals and internal children are hidden from TalkBack.
        val wrapper = card.getChildAt(0)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, wrapper.importantForAccessibility)
        for (tv in allViews(wrapper).filterIsInstance<TextView>()) {
            assertEquals("child text hidden from TalkBack", View.IMPORTANT_FOR_ACCESSIBILITY_NO, tv.importantForAccessibility)
        }

        // Advancing time must not self-announce.
        val before = shadowOf(am).sentAccessibilityEvents.count { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
        VitroClock.freeze(1_794_494_180_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        val after = shadowOf(am).sentAccessibilityEvents.count { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
        assertEquals("no self-announcements on clock ticks", before, after)
        assertEquals("Studio, 14:36:20, 2026-11-12", card.contentDescription?.toString())
    }

    @Test
    fun datePresetsAndSeparatorCommaFollowHaReleaseAndLocaleTables() {
        val instant = 1_794_494_120_000L // Thu 2026-11-12 14:35:20 UTC
        VitroClock.freeze(instant)

        // HA 2026.12: English presets via HaIntl locale tables + ISO.
        fun clockDate(fmt: Any, lang: String = "en", haVer: String = "2026.12.2"): String {
            HaLocale.set(FrontendLocale(language = lang, timeFormat = "24", timeZone = "local"), notify = false)
            val c = ClockCardView(
                ctx(haVersion = haVer),
                LovelaceParser.parseCard(JSONObject().put("type", "clock").put("date_format", fmt).put("time_zone", "UTC")),
            )
            c.renderAt(Date(instant))
            return c.renderedDate
        }
        assertEquals("11/12/26", clockDate("short", "en"))
        assertEquals("Nov 12, 2026", clockDate("medium", "en"))
        assertEquals("November 12, 2026", clockDate("long", "en"))
        assertEquals("Thursday, November 12, 2026", clockDate("full", "en"))
        assertEquals("2026-11-12", clockDate("iso", "en"))

        // Non-English locales match Chromium's Intl.DateTimeFormat tables (German, Japanese, Thai Buddhist).
        assertEquals("12.11.26", clockDate("short", "de"))
        assertEquals("12. November 2026", clockDate("long", "de"))
        assertEquals("2026年11月12日", clockDate("long", "ja"))
        assertTrue("Thai full uses Buddhist year 2569", clockDate("full", "th").contains("2569"))

        // Separator-comma works on HA 2026.12 and is ignored on HA 2026.11.
        val commaParts = JSONArray().put("weekday-short").put("separator-comma").put("day-numeric").put("month-short")
        assertEquals("Thu, 12 Nov", clockDate(commaParts, "en", "2026.12.2"))
        assertEquals("Thu 12 Nov", clockDate(commaParts, "en", "2026.11.3"))
        assertEquals("HA 2026.11 ignores preset string on clock", "", clockDate("short", "en", "2026.11.3"))

        // DateCardView: HA 2026.12 uses presets & separator-comma; HA 2026.11 falls back to default weekday+day+month.
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "24", timeZone = "local"), notify = false)
        val date2612 = DateCardView(
            ctx("2026.12.2"),
            LovelaceParser.parseCard(JSONObject("""{"type":"date","date_format":"iso","time_zone":"UTC"}""")),
        )
        assertEquals("2026-11-12", date2612.textAt(Date(instant)))
        val date2611 = DateCardView(
            ctx("2026.11.3"),
            LovelaceParser.parseCard(JSONObject("""{"type":"date","date_format":"iso","time_zone":"UTC"}""")),
        )
        assertEquals("Thursday, November 12", date2611.textAt(Date(instant)))
    }

    @Test
    fun gridOptionsAndNativeRoutingMatchHa() {
        fun gridSize(json: String): Pair<Int?, Int?> {
            val s = HaGridSize.of(LovelaceParser.parseCard(JSONObject(json)))
            return s.columns to s.rows
        }
        assertEquals(6 to 2, gridSize("""{"type":"clock","clock_style":"analog"}"""))
        assertEquals(6 to 3, gridSize("""{"type":"clock","clock_style":"analog","title":"Home"}"""))
        assertEquals(6 to 3, gridSize("""{"type":"clock","clock_style":"analog","clock_size":"medium"}"""))
        assertEquals(6 to 4, gridSize("""{"type":"clock","clock_style":"analog","clock_size":"medium","title":"Home"}"""))
        assertEquals(6 to 4, gridSize("""{"type":"clock","clock_style":"analog","clock_size":"large"}"""))
        assertEquals(6 to 5, gridSize("""{"type":"clock","clock_style":"analog","clock_size":"large","title":"Home"}"""))
        // min_columns clamping: small min 2, medium min 5, large min 6.
        assertEquals(2 to 2, gridSize("""{"type":"clock","clock_style":"analog","grid_options":{"columns":1}}"""))
        assertEquals(5 to 3, gridSize("""{"type":"clock","clock_style":"analog","clock_size":"medium","grid_options":{"columns":2}}"""))
        assertEquals(6 to 4, gridSize("""{"type":"clock","clock_style":"analog","clock_size":"large","grid_options":{"columns":2}}"""))

        // Unknown analog options fall back to HA frontend.
        assertTrue(NativeOptions.cardReasons("clock", JSONObject("""{"type":"clock","clock_style":"analog","ticks":"hour","face_style":"numbers_upright","seconds_motion":"continuous","border":true,"date_format":"medium"}""")).isEmpty())
        assertFalse(NativeOptions.cardReasons("clock", JSONObject("""{"type":"clock","clock_style":"analog","ticks":"weird"}""")).isEmpty())
        assertFalse(NativeOptions.cardReasons("clock", JSONObject("""{"type":"clock","clock_style":"analog","face_style":"weird"}""")).isEmpty())
        assertFalse(NativeOptions.cardReasons("clock", JSONObject("""{"type":"clock","clock_style":"analog","seconds_motion":"weird"}""")).isEmpty())
        assertFalse(NativeOptions.cardReasons("clock", JSONObject("""{"type":"clock","clock_style":"weird"}""")).isEmpty())
        assertFalse(NativeOptions.cardReasons("clock", JSONObject("""{"type":"clock","date_format":"day-numeric"}""")).isEmpty())
    }
}
