/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomFanCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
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

/**
 * The text a card shows after its entity changes is cut where a fresh card cuts it (device parity cases
 * `t-mushroom-*-removed-to-added` and `-added-to-removed` at 150 px): a new text takes its own cut, however TextView
 * decides about measuring it again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class TransitionTextCutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun lay(v: View, width: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    @Test fun aCutTextThatChangesIsMeasuredAgainWhereItsWidthIsFixed() {
        // TextView leaves a `match_parent` line alone when the new text is as tall: without this, the cut chosen for the
        // old text stays.
        val parent = FrameLayout(activity)
        val line = GeckoCutText(activity).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = "Entity not found"
        }
        parent.addView(line, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        lay(parent, 127)
        assertFalse(line.isLayoutRequested)
        line.text = "Bedroom Ceiling Fan"
        // The new text takes its own cut in place, the one a view built with it takes, without asking its parents for a
        // layout pass: a requestLayout() would make every card and stack around it record again (HardwareRedrawTest).
        assertFalse("the new cut is made in place", line.isLayoutRequested)
        val fresh = GeckoCutText(activity).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = "Bedroom Ceiling Fan"
        }
        FrameLayout(activity).also { p ->
            p.addView(fresh, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            lay(p, 127)
        }
        fun shown(v: GeckoCutText): String {
            val l = v.layout
            val t = l.text.toString()
            val cut = l.getEllipsisCount(0)
            return if (cut > 0) t.substring(0, l.getEllipsisStart(0)) + "…" else t
        }
        assertEquals("a new text gets the cut a fresh view gets", shown(fresh), shown(line))
        lay(parent, 127)
        assertFalse(line.isLayoutRequested)
        assertEquals(shown(fresh), shown(line))
        // The same text again keeps its cut: no layout pass for it.
        line.text = "Bedroom Ceiling Fan"
        assertFalse(line.isLayoutRequested)
        // Measuring again at another width, which may set the view's own cut, doesn't leave a layout pending.
        lay(parent, 100)
        assertFalse(line.isLayoutRequested)
    }

    @Test fun aMushroomFanThatAppearsIsCutAsAFreshOneIs() {
        fun fan() = EntityState("fan.fan_on_speed", "on", mapOf("percentage" to 67, "friendly_name" to "Bedroom Ceiling Fan", "supported_features" to 49))
        fun ctx(store: EntityStore) = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-fan-card", "entity": "fan.fan_on_speed"}"""))
        fun all(x: View): List<View> = listOf(x) + ((x as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        fun cuts(v: View): List<String> = all(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }.map {
            val shown = it.transformationMethod?.getTransformation(it.text, it) ?: it.text
            "$shown|${it.layout?.getEllipsisCount(0)}|${it.ellipsize}"
        }
        val width = (150 * activity.resources.displayMetrics.density).toInt()
        val fresh = MushroomFanCardView(ctx(EntityStore().also { it.putLocal(fan()) }), config)
        lay(fresh, width)

        val store = EntityStore()
        val owner = Any()
        store.resetSnapshot(owner)
        store.markSnapshot(setOf("fan.fan_on_speed"), owner)
        val card = MushroomFanCardView(ctx(store), config)
        lay(card, width)
        assertTrue(cuts(card).any { it.startsWith("Entity not f") })
        store.putLocal(fan())
        idle()
        lay(card, width)
        assertEquals(cuts(fresh), cuts(card))
        store.applyCompressedEvent(JSONObject().put("r", JSONArray(listOf("fan.fan_on_speed"))))
        idle()
        lay(card, width)
        assertTrue(cuts(card).any { it.startsWith("Entity not f") })
    }
}
