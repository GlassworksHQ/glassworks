/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The glance card's Arabic title where GeckoView draws it (#3096): on the Latin title's line and baseline, in the elegant
 * Noto Naskh Arabic. A TextView's compact "UI" face put the glyphs 6 device px higher on the device run
 * (`glance-title-arabic`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlanceTitleScriptTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The title view of a glance card titled [title], laid out 486 px wide. */
    private fun title(title: String): TextView {
        val raw = JSONObject().put("type", "glance").put("title", title).put("entities", org.json.JSONArray())
        val card = GlanceCardView(ctx(), CardConfig("glance", raw))
        card.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, 486, card.measuredHeight)
        return all(card).filterIsInstance<TextView>().first { it.text.toString().trim('\u200e', '\u200f') == title }
    }

    /**
     * A wrapped title moved to another fraction of a px without the card being measured again (#3487): it's set anew each
     * time, and has to be broken and marked anew too. `glance-title-arabic` at 150 px lost its mark, and ran from the right.
     */
    @Test fun aWrappedTitleKeepsItsSideAndItsLinesAtEveryFraction() {
        for (text in listOf("الإلكترونيات المنزلية", "התאורה בקומה העליונה", "Elektroinstallationsraum im Keller")) {
            val raw = JSONObject().put("type", "glance").put("title", text).put("entities", org.json.JSONArray())
            val card = GlanceCardView(ctx(), CardConfig("glance", raw))
            val params = dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(1)
            card.layoutParams = params
            card.measure(MeasureSpec.makeMeasureSpec(225, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            card.layout(0, 0, 225, card.measuredHeight)
            val title = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.CssBlockText>().single()
            fun shown() = Triple(title.text.toString(), (0 until title.lineCount).map { title.layout.getLineLeft(it) }, title.layout.getParagraphDirection(0))
            val first = shown()
            assertTrue("$text wraps", title.lineCount > 1)
            assertEquals("$text starts at the left", android.text.Layout.DIR_LEFT_TO_RIGHT to 0f, first.third to first.second.max())
            for ((k, fraction) in listOf(0.2f, 0.4f, 0.2f, 0.6f, 0f).withIndex()) {
                params.originFractionY = fraction
                // Laid out a px further down, as a card under another one that grew: its bounds change, its measure doesn't.
                card.layout(0, k + 1, 225, k + 1 + card.measuredHeight)
                assertEquals("$text at $fraction, the ${k + 1}. move", first, shown())
            }
        }
    }

    /**
     * The title draws Arabic in the elegant Noto Naskh Arabic, as GeckoView does: its glyphs sit lower on the baseline
     * than the compact "UI" face's (here at 36 px, ink top 4 px and bottom 5 px lower), on the same line metrics.
     */
    @Test fun anArabicTitleDrawsInTheElegantFace() {
        val arabic = title("الإلكترونيات المنزلية")
        val shaped = android.text.TextPaint().apply { set(arabic.paint) }
        val runs = arabic.text as android.text.Spanned
        runs.getSpans(0, runs.length, android.text.style.MetricAffectingSpan::class.java).forEach { it.updateMeasureState(shaped) }
        assertTrue("the elegant variant", shaped.isElegantTextHeight)
        val compact = android.graphics.Paint(arabic.paint).apply { isElegantTextHeight = false }
        fun inkTop(p: android.graphics.Paint) = android.graphics.Rect().also { p.getTextBounds(arabic.text.toString(), 0, arabic.text.length, it) }.top
        assertTrue("its glyphs sit lower than the compact face's", inkTop(shaped) > inkTop(compact))
        val latin = title("Home electronics")
        assertEquals("the same line box", latin.height, arabic.height)
        assertEquals("the same baseline", latin.layout.getLineBaseline(0), arabic.layout.getLineBaseline(0))
    }
}
