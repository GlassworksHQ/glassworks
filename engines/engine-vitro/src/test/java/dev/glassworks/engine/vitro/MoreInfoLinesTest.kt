/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.LightWhiteSliders
import dev.glassworks.engine.vitro.cards.MoreInfoAutomationView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.GeckoCutText
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * More Info's lines where GeckoView snaps them, by how far apart the device run read them on the emulator at 1.5x
 * (#4006, #4007): the tops of the texts' own boxes, device px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1280dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoLinesTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The top of the box [text] is drawn in, on the screen: its ascent over the baseline. */
    private fun top(root: View, text: String): Int {
        val t = all(root).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == text }
        val fm = t.paint.fontMetrics
        val at = IntArray(2).also(t::getLocationInWindow)
        // Drawn on its line box, the text goes from the top of its content, not where the view centers it.
        val shift = (t as? GeckoCutText)?.lineBoxShiftPx ?: 0
        val baseline = if (shift == 0) t.baseline else t.extendedPaddingTop + t.layout.getLineBaseline(0) + shift
        return at[1] + baseline - CssLineBoxSpan.geckoAscentDescent(-fm.ascent, fm.descent, t.textSize)[0]
    }

    private fun show(view: View) {
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(822, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun anAutomationsLastRunSitsOnItsNormalLine() {
        val view = MoreInfoAutomationView(testContext(activity), "automation.porch")
        view.update(EntityState("automation.porch", "on", mapOf("friendly_name" to "Porch lights at sunset")))
        show(view)
        assertEquals("the last run, then the button's label", 50, top(view, "Run actions") - top(view, "Never"))
    }

    @Test
    fun aLightsSlidersKeepTheirHalfPixels() {
        val view = LightWhiteSliders(testContext(activity), 2) { _, _ -> }
        show(view)
        val tops = listOf("Color brightness *", "Cold white brightness *", "Warm white brightness *").map { top(view, it) }
        assertEquals("45 CSS px and a 28 px line apart", listOf(95, 96), tops.zipWithNext { a, b -> b - a })
    }

    @Test
    fun aPlayersTitleArtistAndTimes() {
        val store = EntityStore()
        store.putLocal(EntityState("media_player.lounge", "paused", mapOf(
            "supported_features" to 0, "media_title" to "Blue City", "media_artist" to "Night Drive", "media_content_type" to "music",
            "media_position" to 80, "media_duration" to 3750,
        )))
        val sheet = MoreInfoSheet(testContext(activity, store = store)) {}
        activity.setContentView(sheet)
        sheet.show("media_player.lounge")
        ShadowLooper.idleMainLooper()
        val title = top(sheet, "Blue City")
        assertEquals("the artist under the title", 48, top(sheet, "Night Drive") - title)
        // 152 in GeckoView: the boxes between them lose a fraction here, less than a px.
        for (time in listOf("01:20", "01:02:30")) assertEquals("$time under the title", 152f, (top(sheet, time) - title).toFloat(), 1f)
    }
}
