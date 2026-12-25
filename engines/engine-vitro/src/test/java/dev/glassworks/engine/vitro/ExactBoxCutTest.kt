/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.TextUtils
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GeckoCutText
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
import kotlin.math.floor

/** A name that fits its box only by a fraction of a px, which the view's whole px leave out, isn't cut (#4293). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExactBoxCutTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun shown(t: TextView): String {
        val l = t.layout
        val text = l.text.toString()
        return if (l.getEllipsisCount(0) > 0) text.take(l.getEllipsisStart(0)) + "…" else text.trimEnd()
    }

    @Test fun aNameIsCutAtItsExactBox() {
        fun name(text: String, box: (Float) -> Float?): String {
            val t = GeckoCutText(activity).apply { textSize = 14f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; this.text = text }
            t.paint.isSubpixelText = true // As on a panel: letters aren't whole px wide.
            val whole = t.paint.measureText(text)
            t.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            t.exactBox = box(whole)
            // The view has the whole px its parent could give it.
            t.measure(MeasureSpec.makeMeasureSpec(floor(whole).toInt(), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            t.layout(0, 0, t.measuredWidth, t.measuredHeight)
            return shown(t)
        }
        for (text in listOf("Inside Door", "Pause all pumps", "Living Room Temperature")) {
            assertEquals("its box has room", text, name(text) { it + 0.2f })
            assertTrue("its box hasn't", "…" in name(text) { it - 1.5f })
        }
    }

    private val store = EntityStore().apply { putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "A"))) }

    /** Every name of [card] at every width of a range, against the text it has: a cut one never fits the box it was given. */
    private fun cutThoughItFits(widths: IntRange, make: (VitroCardContext, CardConfig) -> View, card: (String) -> String): List<String> {
        val wrong = ArrayList<String>()
        var close = 0
        for (name in listOf("Inside Door", "Pause all pumps", "Indoor Lights", "Temperature")) for (w in widths) {
            val view = make(testContext(activity, store, theme = testTheme()), LovelaceParser.parseCard(JSONObject(card(name))))
            val host = LinearLayout(activity).apply { addView(view, LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)) }
            for (t in all(view).filterIsInstance<GeckoCutText>()) { t.paint.isSubpixelText = true; t.requestLayout() }
            repeat(2) {
                host.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                host.layout(0, 0, w, host.measuredHeight)
            }
            for (t in all(view).filterIsInstance<GeckoCutText>().filter { it.text.toString() == name }) {
                val box = t.exactBox ?: continue
                val room = box - t.paint.measureText(name)
                if (room > 0.05f && t.paint.measureText(name) > t.width - t.compoundPaddingLeft - t.compoundPaddingRight) close++
                if ("…" in shown(t) && room > 0.05f) wrong += "$name at $w px: ${shown(t)}"
            }
        }
        assertTrue("some name fits by a fraction only", close > 0)
        return wrong
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test fun aGlancesNames() = assertEquals(emptyList<String>(), cutThoughItFits(300..470, ::GlanceCardView) { """{"type":"glance","entities":[{"entity":"switch.a","name":"$it"},{"entity":"switch.a","name":"$it"},{"entity":"switch.a","name":"$it"}]}""" })

    @Test fun aMushroomCardsName() = assertEquals(emptyList<String>(), cutThoughItFits(170..300, ::TileCardView) { """{"type":"custom:mushroom-entity-card","entity":"switch.a","name":"$it","icon":"mdi:pause"}""" })
}
