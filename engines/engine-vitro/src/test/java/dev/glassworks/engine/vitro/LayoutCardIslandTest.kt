/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.Looper
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.SidebarNow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Web cards in a layout-card whose cards change with the window or the sidebar (#3727): their pages. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
class LayoutCardIslandTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })
    private val pages = LinkedHashMap<String, ArrayList<RecordingPage>>()
    private var building = ""
    private var dock = "docked"

    private val ctx by lazy {
        val page = VitroCardContext(
            context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, islandServer = islands,
            openIslandPage = { RecordingPage(activity).also { pages.getOrPut(building) { ArrayList() } += it } },
        )
        VitroCardContext(page.session, page.scope.copy(sidebar = SidebarNow(dock = { dock })))
    }

    @After fun tearDown() {
        runCatching { islands.stop() }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun card(title: String, show: String) = """{"type": "custom:acme-lock-card", "title": "$title", "view_layout": {"show": $show}}"""

    /** Each card's pages, oldest first: `+` open, `-` closed. */
    private fun pages() = pages.entries.sortedBy { it.key }.joinToString(" ") { (k, v) -> k + v.joinToString("") { if (it.closed) "-" else "+" } }

    @Test fun aGridsCardThatStaysKeepsItsPageAndOneThatComesBackGetsANewOne() = follow("grid")

    @Test fun aColumnsCardThatStaysKeepsItsPageAndOneThatComesBackGetsANewOne() = follow("masonry", "horizontal", "vertical")

    private fun follow(vararg types: String) {
        for (type in types) {
            pages.clear()
            dock = "docked"
            val cards = listOf(card("A", "\"always\""), card("S", """{"sidebar": "shown"}"""), card("W", """{"mediaquery": "(min-width: 800px)"}"""))
            val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "$type", "cards": [${cards.joinToString()}]}"""))
            val view = LayoutCardView(ctx, config, { c -> building = c.raw.getString("title"); WebIslandCardView(ctx, c) }, widthDp = 960)
            val root = FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
            activity.setContentView(root)
            fun lay(width: Int) {
                root.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(4000, MeasureSpec.AT_MOST))
                root.layout(0, 0, width, root.measuredHeight)
                idle()
            }
            fun turn(width: Int) {
                val c = Configuration(activity.resources.configuration).apply { screenWidthDp = width }
                activity.resources.updateConfiguration(c, activity.resources.displayMetrics)
                view.dispatchConfigurationChanged(c)
                idle()
                lay(width)
            }
            idle()
            lay(960)
            assertEquals(type, "A+ S+ W+", pages())
            turn(600)
            assertEquals("$type, turned", "A+ S+ W-", pages())
            turn(960)
            assertEquals("$type, turned back", "A+ S+ W-+", pages())
            if (type == "grid") continue // a grid's cards don't follow the sidebar while it's open
            dock = "auto"
            lay(900)
            lay(900)
            assertEquals("$type, the sidebar's rail", "A+ S- W-+", pages())
            dock = "docked"
            lay(960)
            lay(960)
            assertEquals("$type, the sidebar again", "A+ S-+ W-+", pages())
        }
    }
}
