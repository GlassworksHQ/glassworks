/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * A card above that grows by a fraction of a px gives the ones under it a new one ([HaGridLayout]), and their tiles are
 * laid out again from it. What's in them can still ask for a layout afterwards: a view on the way to a tile that kept
 * its "needs layout" mark would stop the next request, and the card stayed as it was (device run of #3501:
 * `t-stack-in-added-to-removed`, whose tile had no "Entity not found" and no size for it).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class FractionLayoutRequestTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).also { it.viewType = "sections" }

    private fun idle() = repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private inner class Above : View(activity), ExactHeight {
        override var exactHeightPx = 100f
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 100)
    }

    /**
     * #3499: the grid card between an island and its section kept the mark, the island's new size stopped there, and the
     * page's view stayed 240 px tall (its 160 CSS px start) in place of the 83 its page asked for.
     */
    @Test
    fun anIslandInAGridUnderACardThatGrewByAFractionTakesItsPagesHeight() {
        store.putLocal(EntityState("switch.heater", "on", emptyMap()))
        val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })
        try {
            val pages = ArrayList<RecordingPage>()
            val ctx = testContext(activity, session = testSession(store = store, islandServer = islands, openIslandPage = { RecordingPage(activity).also { pages += it } }))
            val island = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-vacuum-card","entity":"vacuum.robot"}""")))
            val cards = GridCardLayout(activity, columns = 2, gap = 12, square = false).apply {
                addView(island)
                addView(TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"switch.heater"}"""))))
            }
            // As the view's own wrapper sits round a grid card.
            val wrapper = FrameLayout(activity).apply { addView(cards, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
            val above = Above()
            val grid = HaGridLayout(activity, 1, 0, 0, stretch = true).apply {
                addView(above, HaGridLayout.LayoutParams(1))
                addView(wrapper, HaGridLayout.LayoutParams(1))
            }
            activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(225, ViewGroup.LayoutParams.WRAP_CONTENT)) })
            idle()
            assertEquals(240, pages.single().view.height)

            above.exactHeightPx = 100.4f
            above.requestLayout()
            idle()
            assertEquals("views left waiting for a layout nobody asked for", emptyList<String>(), all(grid).filter { it.isLayoutRequested }.map { it.javaClass.simpleName })
            island.handleIslandMessage(JSONObject("""{"type":"resize","height":55.33}""")) {}
            idle()
            assertEquals(83, pages.single().view.height)
        } finally {
            islands.stop()
        }
    }

    @Test
    fun aCardUnderOneThatGrewByAFractionStillShowsItsEntityIsGone() {
        for (id in listOf("light.pendant", "switch.heater")) store.putLocal(EntityState(id, "on", emptyMap()))
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:stack-in-card","cards":[{"type":"tile","entity":"light.pendant"},{"type":"tile","entity":"switch.heater"}]}"""))
        val ctx = ctx()
        val stack = StackInCardView(ctx, config, { TileCardView(ctx, it) })
        val above = Above()
        val grid = HaGridLayout(activity, 1, 0, 0, stretch = true).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(stack, HaGridLayout.LayoutParams(1))
        }
        store.markSnapshot(setOf("light.pendant", "switch.heater"))
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(486, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
        assertEquals(180, stack.height)

        above.exactHeightPx = 100.4f
        above.requestLayout()
        idle()
        assertEquals("views left waiting for a layout nobody asked for", emptyList<String>(), all(grid).filter { it.isLayoutRequested }.map { it.javaClass.simpleName })

        store.applyCompressedEvent(JSONObject("""{"r":["light.pendant"]}"""))
        idle()
        val warning = (stack.children.first() as TileCardView).missingWarning
        assertTrue("the warning: ${warning?.width} x ${warning?.height}", warning != null && warning.width == stack.children.first().width && warning.height > 0)
        // Its 84.25 px, 12, a tile's 83 and the card's border: 181.25 px from 100.4, which GeckoView draws from 100 to 282.
        assertEquals("the stack holds the warning's height", 182, stack.height)
        assertEquals("and says how high it is, for what's under it", 181.25f, stack.exactHeightPx, 0.01f)
    }
}
