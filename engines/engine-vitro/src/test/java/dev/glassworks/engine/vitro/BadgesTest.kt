/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.StateBadgeImage
import dev.glassworks.engine.vitro.cards.CssFlex
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.BadgePill
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.ViewBadge
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildBadge
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.TimeZone

/** A view's and a heading's badges: what they say, in what color, and when they show (#3347, #3346, #3348). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class BadgesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var now = NOW
    private var user = JSONObject()
    private val opened = mutableListOf<String>()
    private val zone = TimeZone.getDefault()

    @Before fun chicago() = at(TimeZone.getTimeZone("America/Chicago"))
    @After fun back() = at(zone)

    /** The panel's zone, and not the one Vitro kept from an earlier test. */
    private fun at(zone: TimeZone) {
        TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = { opened += it }, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, haConfig = { JSONObject("""{"unit_system": {"temperature": "°C"}}""") }, now = { now }, haUser = { user },
        )
    }

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Thing") + attrs))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun show(v: View): View {
        activity.setContentView(FrameLayout(activity).apply { addView(v) })
        shadowOf(Looper.getMainLooper()).idle()
        return v
    }

    /** The view badge [json] makes, on screen. */
    private fun badge(json: String): View {
        val view = VitroView(activity, store, 0xFF000000.toInt())
        return show(view.buildBadge(CardConfig("entity", JSONObject(json)), ctx)!!)
    }

    private fun words(id: String, state: String, vararg attrs: Pair<String, Any?>): String? {
        put(id, state, *attrs)
        return ViewBadge.lines(CardConfig("entity", JSONObject().put("entity", id)), store[id], NOW, ctx.haConfig()).second
    }

    /** A heading's badge whose condition names no entity shows by its own; one condition may be a mapping (HA 2026.12). */
    @Test fun aHeadingsBadgeShowsByItsOwnEntity() {
        put("sensor.floor", "Wet")
        put("sensor.roof", "Dry")
        val card = HeadingCardView(ctx, CardConfig("heading", JSONObject("""{"type": "heading", "heading": "Leaks", "badges": [
            {"type": "entity", "entity": "sensor.floor", "visibility": [{"condition": "state", "state": "Wet"}]},
            {"type": "entity", "entity": "sensor.roof", "visibility": {"state": "Leaking"}}]}""")))
        show(card)
        assertEquals(listOf("Leaks", "Wet"), texts(card))
        put("sensor.floor", "Clear")
        put("sensor.roof", "Leaking")
        assertEquals(listOf("Leaks", "Leaking"), texts(card))
    }

    /** 18 of its 36 px leave 13.5 at each side at 1.5: GeckoView draws the icon on the px after, as measured on the panel's page (#2225). */
    @Test fun aBadgesIconIsCenteredOnThePxAfterAHalf() {
        put("light.lamp", "on")
        fun icon(more: String): View {
            val pill = badge("""{"type": "entity", "entity": "light.lamp"$more}""")
            pill.measure(0, 0)
            pill.layout(0, 0, pill.measuredWidth, pill.measuredHeight)
            return all(pill).filterIsInstance<MdiIconView>().single()
        }
        assertEquals("beside its text", 14, icon("").top)
        assertEquals("alone", 14 to 14, icon(""", "show_state": false""").let { it.left to it.top })
    }

    /** 105.13 px on the panel's page, which GeckoView draws as 105: a text's fraction rounds, up or down (#2225). */
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real widths, with fractions
    @Test fun aBadgeIsAsWideAsItsTextToTheNearestPx() {
        val off = listOf("Wet", "Dry", "Open", "Closed", "Locked", "Heating", "Unlocked", "Away", "Raining").map { word ->
            put("sensor.a", word)
            val pill = badge("""{"type": "entity", "entity": "sensor.a"}""") as BadgePill
            pill.measure(0, 0)
            // Beside the text: 12 px and the border at each side, and the icon's 18, 4 of them in the padding and 8 px after it.
            pill.measuredWidth - (2 * (18 + 1) - 6 + 27 + 12) - CssFlex.width(pill.state)
        }
        assertTrue("each within half a px: $off", off.all { kotlin.math.abs(it) <= 0.51f })
        assertTrue("some down: $off", off.any { it < -0.01f })
    }

    @Test fun aViewThemeSizesThePillAndTheHeadingButtonIncludingItsRow() {
        put("light.hall", "on")
        val theme = ctx.theme.copy(vars = ctx.theme.vars + mapOf(
            "ha-badge-size" to "52px", "ha-badge-icon-size" to "28px",
            "ha-heading-badge-size" to "42px", "ha-heading-badge-icon-size" to "24px",
            "ha-badge-font-size" to "17px", "ha-heading-badge-font-size" to "18px",
            "ha-font-size-xs" to "11px", "ha-line-height-condensed" to "1.5",
            "ha-heading-badge-line-height" to "34px",
        ))
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val c = VitroCardContext(ctx.session, ctx.scope.copy(context = controller.get(), theme = theme))
                assertEquals(dpi / 160f, c.dp, 0.001f)
                val badge = CardConfig("entity", JSONObject("""{"entity":"light.hall","show_state":false}"""))
                val pill = VitroView(c.context, store, 0).buildBadge(badge, c) as BadgePill
                pill.measure(0, 0)
                assertEquals(c.px(52f), pill.measuredHeight)
                assertEquals(c.px(52f), pill.measuredWidth)
                assertEquals(26f * c.dp, pill.corners, 0.001f)
                assertEquals(c.px(28f), pill.icon.measuredWidth)
                assertEquals(17f * c.dp, pill.state.textSize, 0.01f)
                assertEquals(11f * c.dp, pill.name.textSize, 0.01f)
                assertEquals(Math.round(25.5f * c.dp), pill.state.layoutParams.height)
                val heading = HeadingCardView(c, CardConfig("heading", JSONObject("""
                    {"heading":"Hall","badges":[{"type":"button","icon":"mdi:lightbulb","text":"All"},
                        {"type":"entity","entity":"light.hall"}]}
                """)))
                heading.measure(View.MeasureSpec.makeMeasureSpec(c.px(400f), View.MeasureSpec.EXACTLY), 0)
                val button = all(heading).single { it.contentDescription == "All" }
                assertEquals(c.px(42f), button.measuredHeight)
                assertTrue(heading.measuredHeight >= button.measuredHeight)
                assertEquals(c.px(24f), all(button).filterIsInstance<MdiIconView>().single().measuredWidth)
                assertEquals(18f * c.dp, all(button).filterIsInstance<TextView>().single().textSize, 0.01f)
                val entity = all(heading).single { it.contentDescription == "Thing" }
                assertEquals(c.px(16f), all(entity).filterIsInstance<MdiIconView>().single().measuredWidth)
                assertEquals(18f * c.dp, all(entity).filterIsInstance<TextView>().single().textSize, 0.01f)
                assertEquals(Math.round(34f * c.dp), entity.measuredHeight)
                assertEquals(42f * c.dp, heading.exactHeightPx, 0.01f)
                val hidden = HeadingCardView(c, CardConfig("heading", JSONObject("""
                    {"heading":"Hall","badges":[{"type":"button","text":"Off",
                        "visibility":[{"condition":"state","entity":"light.hall","state":"off"}]},"light.hall"]}
                """)))
                assertEquals(34f * c.dp, hidden.exactHeightPx, 0.01f)
            }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTallHeadingStateKeepsItsWholeDescenderCenteredOnTheCssLine() {
        put("input_text.letter", "g")
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                for ((key, scale) in listOf("ha-heading-badge-font-size" to 1f, "ha-font-size-m" to 1f, "" to 1.3f)) {
                    val vars = ctx.theme.vars - "ha-font-size-m"
                    val theme = ctx.theme.copy(fontScale = scale, vars = if (key.isEmpty()) vars else vars + (key to "24px"))
                    val c = testContext(controller.get(), store, theme)
                    val heading = HeadingCardView(c, LovelaceParser.parseCard(JSONObject("""
                        {"type":"heading","badges":[{"entity":"input_text.letter","show_icon":false}]}
                    """)))
                    heading.measure(View.MeasureSpec.makeMeasureSpec(c.px(200f), View.MeasureSpec.EXACTLY), 0)
                    heading.layout(0, 0, heading.measuredWidth, heading.measuredHeight)
                    val state = all(heading).filterIsInstance<TextView>().single { it.text.toString() == "g" }
                    val item = state.parent as View
                    val case = "$dpi $key scale $scale"
                    assertEquals(case, Math.round(c.dp * 20f), item.height)
                    assertEquals(case, (if (key.isEmpty()) 14f * scale else 24f) * c.dp, state.textSize, 0.05f)
                    // Draw the same glyph without the badge's clipping. Compare the actual painted rows,
                    // including the descender, relative to the center of the 20 CSS px flex item.
                    val pad = c.px(16f)
                    val y = generateSequence(item) { it.parent as? View }.takeWhile { it !== heading }.sumOf { it.top }
                    fun ink(draw: (Canvas) -> Unit): IntRange {
                        val bmp = Bitmap.createBitmap(heading.width + 2 * pad, heading.height + 2 * pad, Bitmap.Config.ARGB_8888)
                        draw(Canvas(bmp).apply { translate(pad.toFloat(), pad.toFloat()) })
                        val rows = (0 until bmp.height).filter { row -> (0 until bmp.width).any { Color.alpha(bmp.getPixel(it, row)) > 12 } }
                        bmp.recycle()
                        return rows.first()..rows.last()
                    }
                    val drawn = ink { heading.draw(it) }
                    val expected = ink {
                        it.translate(0f, y + (item.height - state.layout.height) / 2f)
                        state.layout.draw(it)
                    }
                    assertEquals(case, expected.first.toDouble(), drawn.first.toDouble(), 1.0)
                    assertEquals(case, expected.last.toDouble(), drawn.last.toDouble(), 1.0)
                    assertEquals(case, expected.count(), drawn.count())
                }
            }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aScrollingHeadingClipsTheSameTextForDrawingAndVisibleBounds() {
        val text = "Kitchen Pendant · On"
        put("input_text.label", text)
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val c = testContext(controller.get(), store)
                val card = HeadingCardView(c, LovelaceParser.parseCard(JSONObject("""
                    {"type":"heading","heading":"Hall","badges":[{"entity":"input_text.label","show_icon":false}]}
                """)))
                // A ContainedCard lets a heading spill. Its scroller is what cuts the state at the end.
                FrameLayout(c.context).apply { clipChildren = false; addView(card) }
                val label = all(card).filterIsInstance<TextView>().single { it.text.toString() == text }
                fun visibleWidth(dp: Float): Int {
                    card.measure(View.MeasureSpec.makeMeasureSpec(c.px(dp), View.MeasureSpec.EXACTLY), 0)
                    card.layout(0, 0, card.measuredWidth, card.measuredHeight)
                    return checkNotNull(dev.glassworks.engine.vitro.device.SlotClip.visibleRect(label, card)).width()
                }
                val narrow = visibleWidth(110f)
                assertTrue("$dpi dpi, $narrow of ${label.width}", narrow in 1 until label.width)
                assertEquals("$dpi dpi after widening", label.width, visibleWidth(400f))
                assertEquals("$dpi dpi after shrinking", narrow, visibleWidth(110f))
            }
        }
    }

    @Test fun aZeroMinimumButtonStillPlacesItsContentsAsOneBox() {
        val theme = ctx.theme.copy(vars = ctx.theme.vars + ("ha-heading-badge-size" to "0px"))
        val c = VitroCardContext(ctx.session, ctx.scope.copy(theme = theme))
        val card = HeadingCardView(c, CardConfig("heading", JSONObject("""
            {"heading":"Hall","badges":[{"type":"button","icon":"mdi:lightbulb","text":"All"}]}
        """)))
        card.measure(View.MeasureSpec.makeMeasureSpec(c.px(300f), View.MeasureSpec.EXACTLY), 0)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val label = all(card).filterIsInstance<TextView>().single { it.text.toString() == "All" }
        assertEquals(0f, label.translationX, 0f)
        assertEquals(0f, all(card).filterIsInstance<MdiIconView>().single().translationX, 0f)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aScrollingHeadingKeepsTheTallButtonLabelAboveAndBelowItsPill() {
        val theme = ctx.theme.copy(vars = ctx.theme.vars + mapOf(
            "ha-heading-badge-size" to "18px", "ha-font-size-s" to "36px",
        ))
        val c = VitroCardContext(ctx.session, ctx.scope.copy(theme = theme))
        fun ink(extra: String) {
            val card = HeadingCardView(c, CardConfig("heading", JSONObject("""
                {"badges":[{"type":"button","text":"Ag"}, {"type":"button","text":"Very long label"}$extra]}
            """)))
            card.measure(View.MeasureSpec.makeMeasureSpec(c.px(140f), View.MeasureSpec.EXACTLY), 0)
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val label = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Ag" }
            val pill = label.parent as View
            val top = generateSequence(pill) { it.parent as? View }.takeWhile { it !== card }.sumOf { it.top }
            val pad = c.px(30f)
            fun rows(draw: (Canvas) -> Unit): IntRange {
                val image = Bitmap.createBitmap(card.width, card.height + 2 * pad, Bitmap.Config.ARGB_8888)
                draw(Canvas(image).apply { translate(0f, pad.toFloat()) })
                // Ignore the translucent pill and stop before the next badge.
                val painted = (0 until image.height).filter { y ->
                    (0 until pill.width).any { x -> Color.alpha(image.getPixel(x, y)) > 100 }
                }
                image.recycle()
                return painted.first()..painted.last()
            }
            val drawn = rows { card.draw(it) }
            val expected = rows {
                it.translate(0f, top + (pill.height - label.layout.height) / 2f)
                label.layout.draw(it)
            }
            assertEquals("rows $drawn vs $expected", expected.first.toDouble(), drawn.first.toDouble(), 1.0)
            assertEquals("rows $drawn vs $expected", expected.last.toDouble(), drawn.last.toDouble(), 1.0)
        }
        ink("")
        ink(""", {"entity":"sensor.small"}""")
    }

    @Test fun missingHeadingBadgeReservesItsErrorLineUntilTheEntityReturns() {
        store.markSnapshot(emptySet())
        val theme = ctx.theme.copy(vars = ctx.theme.vars + ("ha-heading-badge-line-height" to "38px"))
        val c = VitroCardContext(ctx.session, ctx.scope.copy(theme = theme))
        val heading = HeadingCardView(c, LovelaceParser.parseCard(JSONObject("""
            {"type":"heading","heading":"Entry","badges":[{"entity":"sensor.door","show_state":false}]}
        """)))
        show(heading)
        fun height(css: Float) {
            heading.measure(View.MeasureSpec.makeMeasureSpec(c.px(360f), View.MeasureSpec.EXACTLY), 0)
            assertEquals(css * c.dp, heading.exactHeightPx, 0.01f)
            assertEquals(Math.round(css * c.dp), heading.measuredHeight)
        }
        height(38f)
        put("sensor.door", "open")
        height(25.6f)
        store.applyCompressedEvent(JSONObject().put("r", org.json.JSONArray().put("sensor.door")))
        shadowOf(Looper.getMainLooper()).idle()
        height(38f)
    }

    @Test fun aViewBadgeSaysWhatATileDoes() {
        assertEquals("Heat · 19.5 °C", words("climate.hall", "heat", "current_temperature" to 19.5)?.replace('\u00A0', ' '))
        assertEquals("Open · 40%", words("valve.garden", "open", "current_position" to 40))
        assertEquals("a closed one's 0% stays out", "Closed", words("valve.boiler", "closed", "current_position" to 0))
        assertEquals("40 minutes ago", words("event.doorbell", "2026-11-12T15:28:00+00:00"))
    }

    /**
     * The device run's `rtl-he-heading-badges-domains` at 324 px: the badges run past the row, and GeckoView keeps each
     * width's fraction from the title's end on, an icon on the nearest px. Whole px put two of the three icons a px left.
     */
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real widths, with fractions
    @Test fun aHeadingsBadgesKeepTheFractionsOfWhatIsBeforeThem() {
        put("humidifier.bedroom", "on", "current_humidity" to 42)
        put("valve.garden", "open", "current_position" to 40)
        put("event.doorbell", "2026-11-12T15:28:00+00:00")
        val config = JSONObject("{type: 'heading', heading: 'Air', badges: [{entity: 'humidifier.bedroom'}, {entity: 'valve.garden'}, {entity: 'event.doorbell'}]}")
        for (rtl in listOf(false, true)) for (width in listOf(486, 1008)) {
            HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
            try {
                val card = HeadingCardView(ctx, CardConfig("heading", config))
                activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT)) })
                shadowOf(Looper.getMainLooper()).idle()
                fun left(v: View): Float = generateSequence(v) { it.parent as? View }.takeWhile { it !== card }.sumOf { (it.left + it.translationX).toDouble() }.toFloat()
                val items = all(card).filter { it is TextView || it is MdiIconView }
                val texts = items.filterIsInstance<TextView>()
                // Measured apart from the views: a left-to-right line's own layout says a width rounded up.
                fun wide(v: View) = if (v is TextView) android.text.Layout.getDesiredWidth(v.text, v.paint) else 24f
                assertEquals(7, items.size)
                assertTrue("widths with fractions", texts.any { wide(it) % 1f in 0.05f..0.95f })
                // The title, 8 px, then each icon, 3 px, its state and 8 px: from the start, or all at the row's end.
                val badges = items.drop(1)
                val total = badges.sumOf { wide(it).toDouble() }.toFloat() + 3 * 4.5f + 2 * 12f
                val room = width - 12f - wide(texts[0]) - 12f
                var at = if (total > room) 6f + wide(texts[0]) + 12f else width - 6f - total
                badges.forEachIndexed { i, v ->
                    val start = if (rtl) width - left(v) - v.width else left(v)
                    val what = "$width, rtl $rtl, ${i / 2}"
                    if (v is TextView) assertEquals(what, at, start, 0.06f) else {
                        assertEquals("$what: whole px", 0f, left(v) % 1f, 0f)
                        assertEquals(what, at, start, 0.51f)
                    }
                    at += wide(v) + if (i % 2 == 0) 4.5f else 12f
                }
            } finally {
                HaLocale.set(FrontendLocale(), notify = false)
            }
        }
    }

    @Test fun aTimersBadgeCountsDown() {
        put("timer.tea", "active", "duration" to "0:05:00", "remaining" to "0:05:00", "finishes_at" to "2026-11-12T16:10:00+00:00")
        val pill = badge("""{"type": "entity", "entity": "timer.tea"}""")
        assertEquals(listOf("2:00"), texts(pill))
        now += 30_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(listOf("1:30"), texts(pill))
    }

    /** Off the screen as HA answers that it has no such entity, a badge says so once it's back (#3577). */
    @Test fun aBadgeBackOnScreenSaysItsEntityIsMissing() {
        val pill = badge("{type: 'entity', entity: 'sensor.gone'}")
        assertEquals("not known yet", listOf("…"), texts(pill))
        val root = pill.parent as ViewGroup
        root.removeView(pill)
        store.markSnapshot(emptySet())
        shadowOf(Looper.getMainLooper()).idle()
        root.addView(pill)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("sensor.gone", "Entity not found"), texts(pill))
    }

    @Test fun aNameShowsOnlyWhenAsked() {
        put("sensor.outdoor", "7.4")
        assertEquals(listOf("7.4"), texts(badge("""{"type": "entity", "entity": "sensor.outdoor", "name": "Garden"}""")))
        assertEquals(listOf("Garden", "7.4"), texts(badge("""{"type": "entity", "entity": "sensor.outdoor", "name": "Garden", "show_name": true}""")))
        assertEquals(listOf("Garden"), texts(badge("""{"type": "entity", "entity": "sensor.outdoor", "name": "Garden", "show_name": true, "show_state": false}""")))
        val icon = badge("""{"type": "entity", "entity": "sensor.outdoor", "show_state": false}""")
        assertEquals(emptyList<String>(), texts(icon))
        assertEquals("an icon alone is still named", "Thing", icon.contentDescription)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aNamesLettersKeepTheirTails() {
        put("sensor.outdoor", "7.4")
        val pill = badge("""{"type": "entity", "entity": "sensor.outdoor", "name": "Living", "show_name": true}""")
        val (name, state) = all(pill).filterIsInstance<TextView>()
        val tails = name.layout.getLineBaseline(0) + name.paint.fontMetrics.descent
        assertTrue("room for them: $tails in ${name.height}", name.paint.fontMetrics.descent > 0 && tails <= name.height)
        assertTrue("the state doesn't move down for it", state.top < name.bottom)
    }

    @Test fun anEntityHaDoesntHaveIsSaidToBeMissing() {
        put("light.a", "on")
        store.markSnapshot(emptySet())
        assertEquals(listOf("sensor.missing_door", "Entity not found"), texts(badge("""{"type": "entity", "entity": "sensor.missing_door"}""")))
    }

    @Test fun errorBadgesStopActionsUntilTheirEntityReturns() {
        store.markSnapshot(emptySet())
        val raw = """{"type":"entity","entity":"sensor.gone",
            "tap_action":{"action":"navigate","navigation_path":"/lovelace/tap"},
            "hold_action":{"action":"navigate","navigation_path":"/lovelace/hold"},
            "double_tap_action":{"action":"navigate","navigation_path":"/lovelace/double"}}"""
        val heading = HeadingCardView(ctx, CardConfig("heading", JSONObject("""{"type":"heading","heading":"Hall","badges":[$raw]}""")))
        val pill = badge(raw)
        val root = pill.parent as ViewGroup
        root.addView(heading)
        shadowOf(Looper.getMainLooper()).idle()
        val item = all(heading).filterIsInstance<TextView>().single { it.text.toString() == "-" }.parent as View
        fun gestures(v: View) {
            v.performClick()
            v.performLongClick()
            repeat(2) {
                val time = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(time, time, action, v.width / 2f, v.height / 2f, 0)
                    v.dispatchTouchEvent(event)
                    event.recycle()
                }
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        }
        for (v in listOf(pill, item)) {
            assertTrue(!v.isEnabled && !v.isClickable && !v.isLongClickable)
            gestures(v)
        }
        assertTrue(opened.isEmpty())
        put("sensor.gone", "unavailable")
        val actions = listOf("/lovelace/tap", "/lovelace/hold", "/lovelace/double")
        for (v in listOf(pill, item)) {
            assertTrue(v.isEnabled && v.isClickable && v.isLongClickable)
            gestures(v)
        }
        assertEquals(actions + actions, opened)
    }

    @Test fun aBadgesColorIsForAnActiveEntity() {
        fun color(id: String, state: String, own: String?, vararg attrs: Pair<String, Any?>) = ViewBadge.iconColor(ctx, EntityState(id, state, mapOf(*attrs)), own)
        val theme = ctx.theme
        assertEquals(theme.stateInactiveColor, color("switch.a", "off", "red"))
        assertEquals(0xFFF44336.toInt(), color("switch.a", "on", "red"))
        assertEquals("a sensor has no state color", theme.primaryColor, color("sensor.a", "7", null))
        assertEquals("a light's own", 0xFFFF9809.toInt(), color("light.a", "on", null, "rgb_color" to listOf(255, 152, 9)))
    }

    // ---- a heading's badges by the clock and the user ----

    private fun heading(condition: String): View =
        show(HeadingCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "heading", "heading": "Kitchen",
            "badges": [{"type": "entity", "entity": "sensor.outdoor", "visibility": [$condition]}]}"""))!!))

    @Test fun aHeadingChecksBadgeVisibilityAgainWhenReattached() {
        put("sensor.outdoor", "7.4")
        put("binary_sensor.away", "off")
        val card = heading("""{"condition": "state", "entity": "binary_sensor.away", "state": "off"}""")
        assertEquals(listOf("Kitchen", "7.4"), texts(card))
        (card.parent as ViewGroup).removeView(card)
        put("binary_sensor.away", "on")
        put("sensor.outdoor", "8.2")
        assertEquals(listOf("Kitchen"), texts(show(card)))
        put("binary_sensor.away", "off")
        assertEquals(listOf("Kitchen", "8.2"), texts(card))
    }

    @Test fun aHeadingBadgeComesAndGoesWithTheClock() {
        put("sensor.outdoor", "7.4")
        // 10:08 now: the badge is for 10:09 to 10:10.
        val card = heading("""{"condition": "time", "after": "10:09", "before": "10:10"}""")
        assertEquals(listOf("Kitchen"), texts(card))
        now += 61_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertEquals(listOf("Kitchen", "7.4"), texts(card))
        now += 61_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertEquals(listOf("Kitchen"), texts(card))
    }

    @Test fun aHeadingOffThePageDoesntWatchTheClock() {
        put("sensor.outdoor", "7.4")
        val card = heading("""{"condition": "time", "after": "10:09"}""")
        (card.parent as ViewGroup).removeView(card)
        shadowOf(Looper.getMainLooper()).idle()
        val before = shadowOf(Looper.getMainLooper()).nextScheduledTaskTime
        assertEquals("nothing waits to run", Duration.ZERO, before)
        now += 120_000L
        // Back on the page, it's right at once.
        assertEquals(listOf("Kitchen", "7.4"), texts(show(card)))
    }

    @Test fun aHeadingBadgeForAUserFollowsWhoSignsIn() {
        put("sensor.outdoor", "7.4")
        val card = heading("""{"condition": "user", "users": ["robin"]}""")
        assertEquals(listOf("Kitchen"), texts(card))
        user = JSONObject().put("id", "robin")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
        assertEquals(listOf("Kitchen", "7.4"), texts(card))
    }

    @Test fun aPicturesCornersAreItsDomains() {
        assertEquals(listOf(0f, 3.2f, 12f), listOf("update.a", "media_player.a", "person.a").map { StateBadgeImage.badgeCorners(ctx, it) })
        val camera = EntityState("camera.a", "idle", mapOf("entity_picture" to "/api/camera_proxy/camera.a?x=1"))
        val row = LovelaceParser.parseCard(JSONObject("""{"type": "glance", "entities": ["camera.a"]}"""))!!.entities().single()
        assertEquals("/api/camera_proxy/camera.a?x=1&width=80&height=80", EntityRowSupport.rowPictureUrl(row, camera))
        assertNull(EntityRowSupport.rowPictureUrl(row, EntityState("person.a", "home", emptyMap())))
    }

    private companion object {
        /** 10:08 in Chicago, a Thursday. */
        const val NOW = 1_794_499_680_000L
    }
}
