/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.FakeHaServer
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.device.RunBox
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CssLineHeight
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The large clock's digits measured as the device run's width gate measures them: each run's ink inside the box Vitro's
 * dump weighs it in (its glyph box, cut to its line box by [RunBox]), on a native-graphics draw at 1.5x, against the ink
 * widths the same gate read on HA's page in run 46952727794 (`exp/vitro` at 6af92720d, shard 1, b001): "10" 97 device px
 * and "08" 100 or 101 at every width, in every one of these cases.
 *
 * That run failed `clock-date` (+8.2% on "10"), `locale-fr-clock` (+5 to 6% on "08") and `w150/clock` (+6.0% on "08"). The
 * digits weren't wider: in the plain clock at w324 to w672 Vitro's own read 98 and 101, inside the gate's 2.25 px of
 * slack. What widened them was ink that wasn't theirs, in the 114-row glyph box that run weighed Vitro's digits in. A
 * date line spans the card, so its ascenders under the digits filled every column of that box (105 for "10"). At w150 the
 * card to the right, a dated clock, drew its digits on the plain clock's row instead of 25 px higher (#1347), and its
 * "1" fell in the last columns of the plain clock's "08" box (106). The dump's line-box cut ([RunBox]) keeps the date
 * out, and a dated clock centered with its date, as GeckoView centers it (`DigitalBlock`), keeps the neighbour's "1"
 * above the line box. Without the second, the w150 check fails here as it did on the device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ClockDigitsWidthTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp: Float get() = activity.resources.displayMetrics.density

    // The card writes the time in the device's zone: hold it at UTC, where the run's 10:08 is built.
    private val zone = java.util.TimeZone.getDefault()

    // HaLocale keeps the device's zone once read: cleared with the default, or a zone an earlier test class left there
    // (CalendarCardTest's Los Angeles, read after its own reset) puts 10:08 UTC at 2:08.
    @Before
    fun utc() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    @After
    fun restore() {
        VitroClock.reset()
        java.util.TimeZone.setDefault(zone)
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    private val plain = """{"type": "clock", "clock_size": "large", "time_format": "24"}"""
    private val dated = """{"type": "clock", "clock_size": "large", "time_format": "12", "date_format": ["weekday-long", "month-long", "day-numeric"]}"""

    private fun card(json: String): ClockCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("time_zone", "UTC") },
        )
        return ClockCardView(ctx, LovelaceParser.parseCard(JSONObject(json)))
    }

    /**
     * Cards side by side on HA's dark page, as the run's canvas puts them: each [Pair] is a card and its left edge (CSS
     * px), all [widthCss] wide and 120 tall. Returns the cards and the page's pixels.
     */
    private fun page(widthCss: Int, cards: List<Pair<String, Int>>): Pair<List<ClockCardView>, Bitmap> {
        val tenOhEight = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"), java.util.Locale.US).apply {
            clear(); set(2026, java.util.Calendar.NOVEMBER, 12, 10, 8)
        }.time
        // Attachment schedules a tick that can run during the 50 ms layout wait at a minute boundary.
        VitroClock.freeze(tenOhEight.time)
        val views = cards.map { card(it.first) }
        val right = cards.maxOf { it.second } + widthCss + 24
        val holder = FrameLayout(activity).apply {
            setBackgroundColor(0xff111111.toInt())
            clipChildren = false
            views.zip(cards).forEach { (v, c) ->
                addView(v, FrameLayout.LayoutParams((widthCss * dp).toInt(), (120 * dp).toInt()).apply { leftMargin = (c.second * dp).toInt() })
            }
        }
        activity.setContentView(FrameLayout(activity).apply { addView(holder, FrameLayout.LayoutParams((right * dp).toInt(), (120 * dp).toInt())) })
        views.forEach { it.renderAt(tenOhEight) }
        org.robolectric.shadows.ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        val bmp = Bitmap.createBitmap(holder.width, holder.height, Bitmap.Config.ARGB_8888)
        holder.draw(Canvas(bmp))
        return views to bmp
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** Where [v]'s top left is drawn on the page (the cards' holder), device px: layouts and translations up to it. */
    private fun at(v: View, page: View): FloatArray {
        var x = 0f; var y = 0f
        var c: View = v
        while (c !== page) {
            x += c.left + c.translationX; y += c.top + c.translationY
            c = c.parent as View
        }
        return floatArrayOf(x, y)
    }

    /**
     * The box VitroDump weighs [text] in ([RunBox]): the run's glyph box (ascent and descent each up to a device px around
     * its baseline, from its first character to its line's right) cut to its CSS line box.
     */
    private fun weighBox(card: ClockCardView, text: String, page: View): IntArray {
        val v = all(card).filterIsInstance<TextView>().first { it.text.toString() == text }
        val l = v.layout!!
        val (x, y) = at(v, page).let { it[0] to it[1] }
        val ox = x + v.totalPaddingLeft - v.scrollX
        val baseline = y + v.totalPaddingTop - v.scrollY + l.getLineBaseline(0)
        val fm = v.paint.fontMetrics
        val left = (ox + l.getPrimaryHorizontal(0)).toInt()
        val right = ceil(ox + l.getLineRight(0)).toInt()
        val top = floor(baseline - ceil(-fm.ascent)).toInt()
        val bottom = ceil(baseline + ceil(fm.descent)).toInt()
        val line = (v as? CssLineHeight)?.cssLineHeightPx?.takeIf { it > 0f } ?: (l.getLineBottom(0) - l.getLineTop(0)).toFloat()
        val (t, h) = RunBox.cut(top, bottom, line)
        return intArrayOf(left, t, right - left, h)
    }

    /** [text]'s ink width in its weigh box, as ParityGates reads it with the run's text color. */
    private fun inkWidth(card: ClockCardView, text: String, bmp: Bitmap, page: View): Int {
        val px = IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }
        val tv = all(card).filterIsInstance<TextView>().first { it.text.toString() == text }
        return ParityGates.inkProfile(px, bmp.width, bmp.height, weighBox(card, text, page), tv.paint.color)!!.width
    }

    /** The gate's verdict on a width: inside its slack (2.25 device px), or within ±3% of HA's. */
    private fun assertWidth(what: String, ha: Int, vitro: Int) {
        val ok = abs(vitro - ha) <= ParityGates.MIN_WIDTH_SLACK_CSS * dp || abs(vitro.toDouble() / ha - 1) <= ParityGates.MAX_WIDTH
        assertTrue("$what: Vitro's ink $vitro device px against HA's $ha", ok)
    }

    @Test
    fun aDatedClocksDigitsWeighOnlyTheirOwnInk() {
        // clock-date at the three widths the run failed it at: its date's top used to fall in the digits' rows.
        for (w in listOf(324, 498, 672)) {
            val (cards, bmp) = page(w, listOf(dated to 0))
            val p = cards[0].parent as View
            assertWidth("w$w \"10\"", 97, inkWidth(cards[0], "10", bmp, p))
            assertWidth("w$w \"08\"", 101, inkWidth(cards[0], "08", bmp, p))
        }
    }

    @Test
    fun aPlainClockAtW150LeavesItsNeighboursDigitsOutOfItsOwn() {
        // b001's w150 pair: `clock` at 204 CSS px, `clock-date` at 378 (174 to the right). Both clocks' digits overflow
        // their 150 px cells on both sides (the plain one starts 24 px left of the page here, so none of it is cut); HA
        // draws the dated one's digits 25 device px higher than the plain one's, so its "1"'s flag stays above the plain
        // "08"'s line box. Vitro's dated clock drew them on the plain clock's row, the flag in the "08" box's last columns
        // and its stem from the box's last column: 106 (run 46952727794, w150/clock width +6.0%).
        val (cards, bmp) = page(150, listOf(plain to 24, dated to 24 + 174))
        val p = cards[0].parent as View
        assertWidth("w150 \"08\"", 100, inkWidth(cards[0], "08", bmp, p))
    }
}
