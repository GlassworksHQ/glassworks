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
import dev.glassworks.engine.vitro.compat.WebFallback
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
import dev.glassworks.engine.vitro.ui.keepsMoving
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
import org.robolectric.annotation.GraphicsMode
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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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
        assertTrue("VitroView keeps analog clock with seconds off card-wide layer", keepsMoving(
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","show_seconds":true}""")),
            activity,
        ))
        assertTrue("VitroView keeps analog clock with long scrolling date off card-wide layer", keepsMoving(
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","date_format":"full"}""")),
            activity,
        ))
        assertFalse("short date that does not scroll keeps card-wide cached layer", keepsMoving(
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","date_format":"short"}""")),
            activity,
        ))
        assertFalse("iso date that does not scroll keeps card-wide cached layer", keepsMoving(
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","date_format":"iso"}""")),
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

        // Non-English & en-GB locales match Firefox 159's Intl.DateTimeFormat tables (en-GB comma, German, Japanese, Thai Buddhist).
        assertEquals("Thursday, 12 November 2026", clockDate("full", "en-GB"))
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

    private fun dateTextView(card: View): TextView {
        val box = allViews(card).first { it.javaClass.simpleName == "AnalogDateBox" }
        return allViews(box).filterIsInstance<TextView>().first()
    }

    @Test
    fun dateTextViewSurvivesRebuildAfterApplyStyleCss() {
        VitroClock.freeze(1_794_494_120_000L) // 2026-11-12 14:35:20 UTC
        val card = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","show_seconds":true,"date_format":"iso","time_zone":"UTC"}""")),
        )
        attachAndDraw(card)
        assertEquals("2026-11-12", dateTextView(card).text.toString())
        assertTrue("dial starts layered", card.dialLayered)

        // Templated card_mod triggers applyStyleCss -> build(): new AnalogDateBox must still hold the date and dial stays layered.
        card.applyStyleCss("ha-card { background: #112233; }")
        assertEquals("date TextView must not go blank after rebuild", "2026-11-12", dateTextView(card).text.toString())
        assertTrue("build() must re-apply dial hardware layer", card.dialLayered)
    }

    @Test
    fun longDateMarqueeUsesSlowTickerStopsWhenAwayOrAnimationsOffLayersDialAndStartsRightInRtl() {
        VitroClock.freeze(1_794_494_120_000L) // Thu, November 12, 2026 -> scrolls in small 45 px box
        val card = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","date_format":"full","time_zone":"UTC"}""")),
        )
        attachAndDraw(card)
        assertTrue("dial gets hardware layer when long date scrolls even without seconds", card.dialLayered)

        // When Attention.away(), scrolling stops completely.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Attention.AWAY_MS + 2_000L))
        card.draw(Canvas(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)))
        val tv = dateTextView(card)
        val xWhileAway = tv.translationX
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        card.draw(Canvas(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)))
        assertEquals("analog date stops scrolling when Attention.away()", xWhileAway, tv.translationX, 0.01f)

        // When animations are off, long date never scrolls.
        Attention.here()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val noAnim = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","date_format":"full","time_zone":"UTC"}""")),
        )
        attachAndDraw(noAnim)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        noAnim.draw(Canvas(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)))
        assertEquals("no scrolling when animations are off", 0f, dateTextView(noAnim).translationX, 0.01f)

        // Digital clock marquee also stops when Attention.away() or animations off.
        val digital = ClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_size":"large","date_format":"full","time_zone":"UTC"}""")),
        )
        attachAndDraw(digital, w = 150, h = 120)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        val digDate = allViews(digital).filterIsInstance<TextView>().first { it.text.toString().contains("November") }
        assertEquals("digital clock marquee stops when animations are off", 0f, digDate.translationX, 0.01f)

        // In RTL, a long date starts at the right edge (w - tw), not 0.
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        val rtlCard = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","date_format":"full","time_zone":"UTC"}""")),
        )
        val rtlHost = FrameLayout(activity).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(rtlCard, FrameLayout.LayoutParams(300, 300))
        }
        activity.setContentView(rtlHost)
        rtlHost.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        rtlHost.layout(0, 0, 300, 300)
        val rtlTv = dateTextView(rtlCard)
        val rtlLine = rtlTv.parent as View
        assertTrue("long date is wider than box", rtlTv.width > rtlLine.width)
        assertEquals("RTL long date starts at right edge", rtlLine.width - rtlTv.width, rtlTv.left)
    }

    @Test
    fun faceRadiusUsesRealPercentageOfOuterBoxAndGradientOrImageFallsBackToWeb() {
        VitroClock.freeze(1_794_494_120_000L)
        fun themedCtx(vars: Map<String, String>): VitroCardContext {
            val base = ThemeResolver.resolve(ThemeCatalog(), true)
            return VitroCardContext(
                context = activity,
                haBase = FakeHaServer.BASE,
                store = EntityStore(),
                theme = base.copy(vars = base.vars + vars),
                resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN },
                callService = { _, _, _, _ -> },
                navigate = {},
                openMoreInfo = {},
                fetchHistory = { _, _, _ -> },
                subscribeTemplate = { _, _ -> {} },
                haConfig = { JSONObject().put("version", "2026.12.2").put("time_zone", "UTC") },
            )
        }

        // 50% on a 100px clock with 20px padding -> outerPx = 140, radius = 70 -> (15, 15) is outside circle (dist 77.8 > 70).
        val paddedRound = AnalogClockCardView(
            themedCtx(mapOf(
                "ha-clock-card-analog-face-background" to "#ff0000",
                "ha-clock-card-analog-face-padding" to "20px",
                "ha-clock-card-analog-face-border-radius" to "50%",
            )),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","ticks":"none","no_background":true}""")),
        )
        attachAndDraw(paddedRound, w = 200, h = 200)
        val dial1 = allViews(paddedRound).first { it.javaClass.simpleName == "AnalogDialView" }
        val bmp1 = Bitmap.createBitmap(dial1.width, dial1.height, Bitmap.Config.ARGB_8888)
        dial1.draw(Canvas(bmp1))
        // On a 140x140 box, (15, 15) is 77.8px from (70, 70) -> outside r=70 circle (alpha=0),
        // whereas with the old buggy r=50 (50% of 100px) it is 49.5px from (50, 50) -> inside (alpha=255).
        assertEquals("50% on padded 140px dial must be a circle (corner transparent)", 0, android.graphics.Color.alpha(bmp1.getPixel(15, 15)))
        bmp1.recycle()

        // 10% on a 100px clock (no padding) -> radius = 10 -> (12, 12) is inside rounded rect (red).
        val tenPct = AnalogClockCardView(
            themedCtx(mapOf(
                "ha-clock-card-analog-face-background" to "#ff0000",
                "ha-clock-card-analog-face-border-radius" to "10%",
            )),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","ticks":"none","no_background":true}""")),
        )
        attachAndDraw(tenPct, w = 200, h = 200)
        val dial2 = allViews(tenPct).first { it.javaClass.simpleName == "AnalogDialView" }
        val bmp2 = Bitmap.createBitmap(dial2.width, dial2.height, Bitmap.Config.ARGB_8888)
        dial2.draw(Canvas(bmp2))
        assertEquals("10% radius must not collapse to 50% circle", 0xFFFF0000.toInt(), bmp2.getPixel(12, 12))
        bmp2.recycle()

        // Linear and radial gradients on the face draw natively via CssBackgroundDrawable (no fallback, and sibling cards stay native).
        val gradCard = LovelaceParser.parseCard(JSONObject(
            """{"type":"clock","clock_style":"analog","ticks":"none","no_background":true,"card_mod":{"style":"ha-card { --ha-clock-card-analog-face-background: linear-gradient(180deg, #ff0000, #0000ff); }"}}""",
        ))
        assertEquals("linear-gradient face background stays native", null, WebFallback.cardReason(gradCard))
        val gradView = AnalogClockCardView(ctx(), gradCard).also { it.applyCardMod(gradCard) }
        attachAndDraw(gradView, w = 200, h = 200)
        val dialGrad = allViews(gradView).first { it.javaClass.simpleName == "AnalogDialView" }
        val bmpGrad = Bitmap.createBitmap(dialGrad.width, dialGrad.height, Bitmap.Config.ARGB_8888)
        dialGrad.draw(Canvas(bmpGrad))
        assertTrue("top of vertical red->blue gradient is redder than bottom", android.graphics.Color.red(bmpGrad.getPixel(50, 5)) > android.graphics.Color.red(bmpGrad.getPixel(50, 95)))
        assertTrue("bottom of vertical red->blue gradient is bluer than top", android.graphics.Color.blue(bmpGrad.getPixel(50, 95)) > android.graphics.Color.blue(bmpGrad.getPixel(50, 5)))
        bmpGrad.recycle()

        // Image or conic/repeating gradient face background falls back to HA's frontend.
        val imgCard = LovelaceParser.parseCard(JSONObject(
            """{"type":"clock","clock_style":"analog","card_mod":{"style":"ha-card { --ha-clock-card-analog-face-background: url(/local/dial.png); }"}}""",
        ))
        assertTrue("image face background falls back to web", WebFallback.cardReason(imgCard) != null)
        val conicCard = LovelaceParser.parseCard(JSONObject(
            """{"type":"clock","clock_style":"analog","card_mod":{"style":"ha-card { --ha-clock-card-analog-face-background: conic-gradient(red, blue); }"}}""",
        ))
        assertTrue("conic-gradient face background falls back to web", WebFallback.cardReason(conicCard) != null)
        val solidCard = LovelaceParser.parseCard(JSONObject(
            """{"type":"clock","clock_style":"analog","card_mod":{"style":"ha-card { --ha-clock-card-analog-face-background: #ff0000; }"}}""",
        ))
        assertEquals("solid color face background stays native", null, WebFallback.cardReason(solidCard))

        // Theme-level linear/radial gradient stays native alongside sibling cards; theme url() triggers fallback unless card_mod overrides with a solid color.
        val plainAnalog = LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog"}"""))
        assertFalse(
            "theme radial-gradient face background draws natively",
            WebFallback.hasUnsupportedAnalogFaceBackground(plainAnalog, mapOf("ha-clock-card-analog-face-background" to "radial-gradient(red, blue)")),
        )
        assertTrue(
            "theme image face background falls back to web",
            WebFallback.hasUnsupportedAnalogFaceBackground(plainAnalog, mapOf("ha-clock-card-analog-face-background" to "url(/local/face.png)")),
        )
        assertFalse(
            "solid card_mod overrides theme image",
            WebFallback.hasUnsupportedAnalogFaceBackground(solidCard, mapOf("ha-clock-card-analog-face-background" to "url(/local/face.png)")),
        )

        // View with an analog clock + a sibling native card under a gradient theme stays 100% native (both cards native).
        val gradientThemeView = LovelaceParser.parseView(
            0,
            JSONObject(
                """{"title":"Home","cards":[{"type":"clock","clock_style":"analog"},{"type":"entities","entities":["light.kitchen"]}]}""",
            ),
        )
        assertEquals("view with linear/radial gradient analog clock and sibling card stays native", null, WebFallback.viewReason(gradientThemeView))
        assertFalse(
            "gradient theme does not send view to HA frontend",
            WebFallback.analogClockCards(gradientThemeView).any { (_, c, inherited) ->
                WebFallback.hasUnsupportedAnalogFaceBackground(c, mapOf("ha-clock-card-analog-face-background" to "linear-gradient(180deg, #ff0000, #0000ff)"), inherited)
            },
        )
    }

    @Test
    fun cardModVariablesAndTimeWrapperAlignmentApplyToAnalogClock() {
        VitroClock.freeze(1_794_494_120_000L)
        val cfg = LovelaceParser.parseCard(JSONObject(
            """{"type":"clock","clock_style":"analog","face_style":"numbers_upright","ticks":"quarter","no_background":true,"card_mod":{"style":"ha-card { --ha-clock-card-analog-face-background: #00ff00; --primary-text-color: #0000ff; } ha-card .time-wrapper { align-items: flex-start; justify-content: flex-start; }"}}""",
        ))
        val card = AnalogClockCardView(ctx(), cfg)
        card.applyCardMod(cfg)
        card.applyCardMod(cfg)
        assertEquals("applying identical card_mod twice must build once", 1, card.buildCount)
        attachAndDraw(card, w = 300, h = 300)

        val dial = allViews(card).first { it.javaClass.simpleName == "AnalogDialView" }
        val bmp = Bitmap.createBitmap(dial.width, dial.height, Bitmap.Config.ARGB_8888)
        dial.draw(Canvas(bmp))
        assertEquals("card_mod --ha-clock-card-analog-face-background paints dial face", 0xFF00FF00.toInt(), bmp.getPixel(dial.width / 2, dial.height / 2))
        bmp.recycle()

        val numeral = allViews(dial).filterIsInstance<TextView>().first()
        assertEquals("card_mod --primary-text-color tints numerals", 0xFF0000FF.toInt(), numeral.currentTextColor)

        val clockBox = dial.parent as View
        assertTrue("align-items: flex-start places clockBox near start (was ${clockBox.left})", clockBox.left < 50)
        assertTrue("justify-content: flex-start places clockBox near top (was ${clockBox.top})", clockBox.top < 50)

        // Dropping the custom property rebuilds once; repeating the same CSS rebuilds zero more times.
        card.applyStyleCss("ha-card { background: #222222; }")
        card.applyStyleCss("ha-card { background: #222222; }")
        assertEquals("repeating changed card_mod CSS must not rebuild again", 2, card.buildCount)
    }

    @Test
    fun timezoneChangeWithinSameMinuteUpdatesDateImmediately() {
        // 2026-11-12 22:30:00 UTC -> UTC is 2026-11-12, Asia/Tokyo (UTC+9) is 2026-11-13 07:30!
        VitroClock.freeze(1_794_522_600_000L)
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("UTC") }
        val card = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","date_format":"iso","time_zone":"local"}""")),
        )
        attachAndDraw(card)
        assertEquals("2026-11-12", dateTextView(card).text.toString())

        // Zone switches to Asia/Tokyo within the exact same UTC minute -> 5s slowTick must update date!
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("Asia/Tokyo") }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertEquals("date must update when zone changes within same minute", "2026-11-13", dateTextView(card).text.toString())
    }

    @Test
    fun analogFaceBackgroundStrictLayersThemeVarFallbackAndModCardWrapper() {
        // Finding 1: mixed valid + invalid gradient layer must reject the whole background (not draw only the valid layer).
        val mixedLayers = LovelaceParser.parseCard(JSONObject(
            """{"type":"clock","clock_style":"analog","card_mod":{"style":"ha-card { --ha-clock-card-analog-face-background: linear-gradient(red, blue), radial-gradient(circle at right 20px bottom 30px, red, blue); }"}}""",
        ))
        assertTrue("mixed valid + unsupported gradient layer falls back to HA", WebFallback.cardReason(mixedLayers) != null)

        // Finding 4: var(--dial, url(/local/dial.png)) defers in static check; native when theme supplies --dial color,
        // frontend when effective theme (including default / empty catalog) leaves --dial undefined.
        val varFallbackCard = LovelaceParser.parseCard(JSONObject(
            """{"type":"clock","clock_style":"analog","card_mod":{"style":"ha-card { --ha-clock-card-analog-face-background: var(--dial, url(/local/dial.png)); }"}}""",
        ))
        assertEquals("var(--dial, url(...)) does not prematurely reject before theme resolution", null, WebFallback.cardReason(varFallbackCard))
        assertFalse(
            "theme defining --dial as a solid color keeps clock native",
            WebFallback.hasUnsupportedAnalogFaceBackground(varFallbackCard, mapOf("dial" to "#112233")),
        )
        assertTrue(
            "default theme without --dial resolves to url() and falls back to HA",
            WebFallback.hasUnsupportedAnalogFaceBackground(varFallbackCard, emptyMap()),
        )

        // Finding 3: custom:mod-card setting --ha-clock-card-analog-face-background around an analog clock is detected.
        val modWrappedView = LovelaceParser.parseView(
            0,
            JSONObject(
                """{"title":"Home","cards":[{"type":"custom:mod-card","card_mod":{"style":"ha-card { --ha-clock-card-analog-face-background: url(/local/dial.png); }"},"card":{"type":"clock","clock_style":"analog"}}]}""",
            ),
        )
        assertTrue("custom:mod-card face url() around analog clock falls back to HA", WebFallback.viewReason(modWrappedView) != null)
        val clocks = WebFallback.analogClockCards(modWrappedView)
        assertEquals(1, clocks.size)
        assertTrue(
            "analogFaceThemeDecision sees inherited custom:mod-card vars even on empty theme catalog",
            WebFallback.hasUnsupportedAnalogFaceBackground(clocks[0].second, emptyMap(), clocks[0].third),
        )
    }

    @Test
    fun rotatedAnalogClockNumeralsAreMeasuredByParityGeometryWithoutThrowing() {
        VitroClock.freeze(1_794_494_120_000L)
        val card = AnalogClockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_style":"analog","face_style":"numbers","ticks":"hour"}""")),
        )
        attachAndDraw(card, w = 324, h = 240)
        // Numeral "1" is rotated 30 degrees (non-multiple of 90).
        val numeralOne = allViews(card).filterIsInstance<TextView>().first { it.text.toString() == "1" }
        assertEquals(30f, numeralOne.rotation, 0.01f)
        val rect = dev.glassworks.engine.vitro.parity.ParityViews.drawnRect(
            card, numeralOne, 0f, 0f, numeralOne.width.toFloat(), numeralOne.height.toFloat(),
            allowArbitraryRotation = true,
        )
        assertTrue("rotated numeral drawnRect has positive bounds", rect.width() > 0f && rect.height() > 0f)
        // VitroRender.showsIn and lineGlyphsShow must succeed on rotated numerals instead of throwing "rotated clip not modelled".
        val slot = dev.glassworks.engine.vitro.parity.CssRect(0.0, 0.0, 324.0, 240.0)
        val bmp = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        val render = dev.glassworks.engine.vitro.parity.VitroRender(
            bitmap = bmp,
            density = 1f,
            slots = listOf(slot),
            slotViews = listOf(card),
            root = card,
            templatesAsked = emptyList(),
            templatesMissing = emptyList(),
            assetsMissing = emptyList(),
        )
        val vtOne = render.texts(0).first { it.normalized == "1" }
        assertTrue(
            "rotated numeral '1' shows inside slot via VitroRender.showsIn",
            render.showsIn(vtOne, 0, vtOne.text.length, slot, clipTo = card),
        )
        assertTrue(
            "rotated numeral '1' glyphs show via VitroRender.lineGlyphsShow",
            render.lineGlyphsShow(vtOne, 0, clipTo = card),
        )
    }
}
