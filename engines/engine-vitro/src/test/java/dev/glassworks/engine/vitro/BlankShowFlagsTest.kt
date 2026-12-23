/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro


import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * hui-glance-card and hui-button-card spread the config over `show_name: true` and the rest, so a key with nothing after
 * it (null) hides that part, as `false` does, in what is drawn and in the card's size (frontend 20261125.5, #3640).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BlankShowFlagsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))) }

    private fun config(type: String, flags: Map<String, Any?>) = LovelaceParser.parseCard(
        JSONObject().put("type", type).apply {
            if (type == "glance") put("entities", org.json.JSONArray().put("light.desk")) else put("entity", "light.desk")
            for ((k, v) in flags) put(k, v ?: JSONObject.NULL)
        },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** What the card shows, and how tall it is. */
    private fun drawn(type: String, flags: Map<String, Any?>): String {
        val ctx = testContext(activity, store)
        val card = config(type, flags)
        val v = if (type == "glance") GlanceCardView(ctx, card) else ButtonCardView(ctx, card)
        activity.setContentView(v)
        idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val texts = all(v).filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }
        return "$texts icon=${all(v).any { it is MdiIconView }} height=${v.measuredHeight}"
    }

    private val flags = listOf("show_name", "show_state", "show_icon")

    @Test
    fun aBlankFlagDrawsAsFalse() {
        for (type in listOf("glance", "button")) for (f in flags) {
            assertEquals("$type $f", drawn(type, mapOf(f to false)), drawn(type, mapOf(f to null)))
        }
        assertEquals("the name goes", false, drawn("glance", mapOf("show_name" to null)).contains("Desk"))
        assertEquals("without the key it stays", true, drawn("glance", emptyMap()).contains("Desk"))
    }

    @Test
    fun theCardsSizeFollows() {
        for (type in listOf("glance", "button", "entity-button")) for (f in flags) {
            val blank = config(type, mapOf(f to null))
            val off = config(type, mapOf(f to false))
            assertEquals("$type $f masonry", HaCardSize.of(off), HaCardSize.of(blank), 0.0)
            assertEquals("$type $f grid", HaGridSize.defaults(off), HaGridSize.defaults(blank))
            assertEquals("$type $f grid minimum", HaGridSize.minimums(off), HaGridSize.minimums(blank))
        }
        assertEquals("a button without its icon is half as wide", 3, HaGridSize.defaults(config("button", mapOf("show_icon" to null))).columns)
    }
}
