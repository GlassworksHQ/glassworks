/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ScrollView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** A sidebar toggle lays the page out once, with the new column count already in it (#4784). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h500dp-mdpi")
class DockOnePassTest {
    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun VitroView.frame() = all(this).filterIsInstance<SectionsViewLayout>().single()

    private fun VitroView.pass() {
        measure(MeasureSpec.makeMeasureSpec(1280, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(500, MeasureSpec.EXACTLY))
        layout(0, 0, 1280, 500)
    }

    /** Runs the slide to its end. The wide dock takes its room in the layout after that. */
    private fun VitroView.slide() {
        pass()
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
    }

    private fun page(dock: String, condition: JSONObject? = null, check: (VitroView) -> Unit) {
        val store = EntityStore().apply { putLocal(EntityState("light.lounge", "on", mapOf("friendly_name" to "Lounge"))) }
        val sections = JSONArray()
        repeat(7) { i ->
            val cards = JSONArray()
            repeat(6) { cards.put(JSONObject().put("type", "tile").put("entity", "light.lounge")) }
            val section = JSONObject().put("type", "grid").put("cards", cards)
            if (i == 1 && condition != null) section.put("visibility", JSONArray().put(condition))
            sections.put(section)
        }
        val view = JSONObject().put("title", "Home").put("type", "sections").put("max_columns", 4).put("sections", sections)
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val owner = VitroView(controller.get(), store, 0xFF111111.toInt()).apply {
                useTestSession(testSession(store = store, pageStorage = { JSONObject().put("dockedSidebar", JSONObject.quote(dock)) }))
                applyKiosk(JSONObject().put("hideHeader", true).put("hideSidebar", false))
            }
            controller.get().setContentView(owner, ViewGroup.LayoutParams(1280, 500))
            owner.pass()
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
            owner.slide()
            owner.pass()
            ShadowLooper.idleMainLooper()
            owner.pass()
            check(owner)
        }
    }

    @Test
    fun theFirstLayoutAfterAToggleHasTheNewColumnCount() {
        page("docked") { owner ->
            val frame = owner.frame()
            assertEquals(2, frame.columnCount)
            owner.sidebar.toggle()
            owner.pass()
            assertEquals("collapsing gives the room at once", 3, frame.columnCount)
            assertEquals(3, (frame.content as HaGridLayout).columns)

            owner.slide()
            owner.pass()
            owner.sidebar.toggle()
            owner.pass()
            assertEquals("the page keeps its room during the slide", 3, frame.columnCount)
            owner.slide()
            owner.pass()
            assertEquals("expanding takes the room after the slide", 2, frame.columnCount)
            assertSame(frame, owner.frame())
        }
    }

    @Test
    fun aToggleLaysEachCardOutOnceAndKeepsTheScrollPosition() {
        page("docked") { owner ->
            val scroll = all(owner).filterIsInstance<ScrollView>().first { it.getChildAt(0) === owner.frame() }
            fun range() = scroll.getChildAt(0).height - scroll.height
            scroll.scrollTo(0, range() / 2)
            val cards = all(owner.frame()).filterIsInstance<CardSurface>().toList()
            assertTrue(cards.size >= 42)
            for (columns in listOf(3, 2)) {
                val before = cards.map { it.layouts }
                owner.sidebar.toggle()
                owner.slide()
                owner.pass()
                ShadowLooper.idleMainLooper()
                owner.pass()
                assertEquals(columns, owner.frame().columnCount)
                assertEquals("most layouts of a card at $columns columns", 1, cards.zip(before).maxOf { (card, n) -> card.layouts - n })
                assertEquals("scroll at $columns columns", range() / 2f, scroll.scrollY.toFloat(), 2f)
            }
        }
    }

    @Test
    fun aColumnConditionThatFlipsStillRebuildsThePage() {
        page("docked", JSONObject().put("condition", "view_columns").put("min", 3)) { owner ->
            val old = owner.frame()
            assertEquals(View.GONE, (old.content as HaGridLayout).getChildAt(1).visibility)
            owner.sidebar.toggle()
            owner.pass()
            assertEquals("a page about to be rebuilt isn't changed first", 2, old.columnCount)
            owner.slide()
            owner.pass()
            val rebuilt = owner.frame()
            assertNotSame(old, rebuilt)
            assertEquals(3, rebuilt.columnCount)
            assertEquals(View.VISIBLE, (rebuilt.content as HaGridLayout).getChildAt(1).visibility)
        }
    }
}
