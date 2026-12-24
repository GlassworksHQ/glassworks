/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MoreInfoClimateView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The climate dialog's "Current temperature" label where GeckoView draws it (#2235 (c)): it was a device px right of
 * HA's and a px high on every viewport and theme of the device run, where the value under it sat on HA's.
 *
 * Down: HA's line is 14 x 1.2 CSS px (25.2 at 1.5x) with its content area, ceil(ascent) + ceil(descent) = 26 px,
 * centred on it: the baseline 19.6 px under the line's top, drawn at 20 (main's run, w960: line top 210.0, baseline
 * 229.6, drawn at 230). Across: HA centres the label's whole advance, Gecko's trailing letter spacing (0.4 CSS px a
 * letter) included, on the column (box 620.25, 199.47 wide, centred on 720.0): its first glyph at the column's centre
 * less half of Gecko's advance, to a fraction of a px. Android centres the advance floored to an even px, with the
 * spacing half before and half after each glyph.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class MoreInfoClimateCurrentLabelTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun tearDown() {
        HaDisplay.reset()
        HaText.reset()
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** Each text drawn, where its pen starts and its baseline, in the drawn view's px. */
    private class Recorder(bmp: Bitmap) : Canvas(bmp) {
        val texts = ArrayList<Triple<String, Float, Float>>()
        private val m = FloatArray(9)
        private fun note(text: CharSequence, x: Float, y: Float) {
            val matrix: Matrix = matrix
            matrix.getValues(m)
            texts += Triple(text.toString(), x + m[Matrix.MTRANS_X], y + m[Matrix.MTRANS_Y])
        }
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) { note(text, x, y); super.drawText(text, x, y, paint) }
        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) { note(text.substring(start, end), x, y); super.drawText(text, start, end, x, y, paint) }
        override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) { note(text.subSequence(start, end), x, y); super.drawText(text, start, end, x, y, paint) }
        override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) { note(String(text, index, count), x, y); super.drawText(text, index, count, x, y, paint) }
        override fun drawTextRun(text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) {
            note(String(text, index, count), x, y); super.drawTextRun(text, index, count, contextIndex, contextCount, x, y, isRtl, paint)
        }
        override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) {
            note(text.subSequence(start, end), x, y); super.drawTextRun(text, start, end, contextStart, contextEnd, x, y, isRtl, paint)
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** [v]'s top in [root]'s px. */
    private fun topIn(v: View, root: View): Int {
        var top = 0
        var cur: View = v
        while (cur !== root) {
            top += cur.top
            cur = cur.parent as View
        }
        return top
    }

    /** Where [view]'s label is drawn: its baseline under its line's top, and its first glyph less Gecko's start. */
    private class Placed(val text: String, val down: Int, val across: Float)

    /**
     * The dialog of a climate at 26 °C, its current-temperature attribute named [name] (HA's own words when null),
     * laid out [rtl] or not in a 1392 px column: Android centres the advance floored to an even px, up to a px off.
     */
    private fun placed(name: String? = null, rtl: Boolean = false): Placed {
        HaDisplay.reset()
        if (name != null) {
            HaDisplay.applyTranslations(
                JSONObject().put("resources", JSONObject().put("component.climate.entity_component._.state_attributes.current_temperature.name", name)),
                component = true, requested = listOf("climate"),
            )
        }
        val state = EntityState(
            "climate.living_room", "cool",
            mapOf("friendly_name" to "Living Room", "hvac_modes" to listOf("off", "cool"), "min_temp" to 16.0, "max_temp" to 30.0, "temperature" to 24.0, "current_temperature" to 26.0),
        )
        store.putLocal(state)
        val ctx = ctx()
        val view = MoreInfoClimateView(ctx, state.entityId)
        if (rtl) {
            activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        view.bind(state)
        val width = 1392
        view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val rec = Recorder(Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888))
        view.draw(rec)
        val text = name ?: "Current temperature"
        val label = all(view).filterIsInstance<TextView>().first { it.text.toString() == text }
        if (rtl) assertEquals("laid out right to left", View.LAYOUT_DIRECTION_RTL, label.layoutDirection)
        val (_, penX, baseline) = rec.texts.first { it.first == text }
        // Gecko's advance, centred on the column; Android's pen is half a letter spacing before its first glyph. Gecko
        // spaces a letter after it: a right-to-left line's leftmost letter has its spacing on its left.
        val au = GeckoTextCut.appUnitsPerDevPx(ctx.dp)
        val advance = GeckoTextCut.advances(label.text, label.paint, au).sum().toFloat() / au
        val spacing = label.paint.letterSpacing * label.textSize
        val rtlLine = label.layout.getParagraphDirection(0) == android.text.Layout.DIR_RIGHT_TO_LEFT
        val glyph = penX + spacing / 2f
        val gecko = width / 2f - advance / 2f + if (rtlLine) spacing else 0f
        return Placed(text, baseline.roundToInt() - topIn(label, view), glyph - gecko)
    }

    @Test fun theCurrentTemperatureLabelStartsAndSitsWhereGeckoViewDrawsIt() {
        // Down: 20 px under the line's top, as HA's 19.6 is drawn. Across: at Gecko's start, to a quarter px, in HA's
        // English, in a longer translation (so it isn't the English width that's tuned), laid out right to left, and
        // in a right-to-left translation, a line Android draws from its right edge.
        val all = listOf(placed(), placed("Aktuelle Temperatur"), placed(rtl = true), placed("\u05D8\u05DE\u05E4\u05E8\u05D8\u05D5\u05E8\u05D4 \u05E0\u05D5\u05DB\u05D7\u05D9\u05EA", rtl = true))
        assertEquals(
            all.joinToString { "${it.text}: ${it.down} down, ${it.across} across" },
            List(all.size) { 20 to true }, all.map { it.down to (abs(it.across) <= 0.25f) },
        )
    }
}
