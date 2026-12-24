/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroMetrics
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A sections view builds its first screen in one pass and adds the cards below it in chunks, as a masonry view does
 * ([dev.glassworks.engine.vitro.ui.SlicedBuild], MasonrySlicesTest): each card below the first screen holds its grid
 * slot with a placeholder of the same span and rows until its chunk, a chunk never splits a grid row, and the finished
 * view is the one a build of every card in its first pass makes ([dev.glassworks.engine.vitro.ui.BuildScheduler.sliceSections]
 * off). Chunks are counted on a clock the test moves: 5 ms per look.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-mdpi")
class SectionsSlicesTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun tile(entity: String) = JSONObject().put("type", "tile").put("entity", entity)

    /** A card with `rows: auto` in a grid section, of a height that varies with [i]. */
    private fun markdown(name: String, i: Int) = JSONObject().put("type", "markdown").put("content", name + "\n\nline".repeat(i % 4))

    /**
     * [n] sections of 24 cards: pairs of half-width tiles (fixed rows: two to a row), and full-width markdown cards
     * (`rows: auto`) between them, so every section is taller than the screen.
     */
    private fun sections(n: Int, prefix: String = "s") = JSONArray().apply {
        for (s in 0 until n) {
            val cards = JSONArray()
            for (i in 0 until 24) {
                cards.put(if (i % 3 == 2) markdown("$prefix$s card $i", i) else tile("light.l${i % 6}").put("name", "$prefix$s card $i"))
            }
            put(JSONObject().put("type", "grid").put("cards", cards))
        }
    }

    private fun sectionsView(path: String, sections: JSONArray, title: String = path.uppercase()) =
        JSONObject().put("path", path).put("title", title).put("type", "sections").put("sections", sections)

    private fun dashboard(vararg views: JSONObject) = JSONObject().put("views", JSONArray().apply { views.forEach(::put) }).toString()

    /** The chunks waiting for the main thread, oldest first. */
    private val queued = ArrayDeque<Runnable>()

    private fun store() = EntityStore().apply {
        for (i in 0 until 6) putLocal(EntityState("light.l$i", if (i % 2 == 0) "on" else "off", mapOf("friendly_name" to "Light $i")))
    }

    /** A view of [dashboard]; [sliced]: on a clock that moves 5 ms per look, else every card in the first pass. */
    private fun vitroView(
        dashboard: String,
        sliced: Boolean,
        store: EntityStore = store(),
        metrics: MutableList<VitroMetrics> = ArrayList(),
        before: (VitroView) -> Unit = {},
    ): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        if (sliced) {
            var t = 0L
            vv.scheduler.sliceClock = { t += 5; t }
            vv.scheduler.postSlice = { task, _ ->
                queued += task
                val cancel = { queued.remove(task); Unit }
                cancel
            }
        } else {
            vv.scheduler.sliceSections = false
        }
        vv.onMetrics = { metrics += it }
        vv.useTestSession(
            accessToken = { FakeHaServer.TOKEN },
            fetchHistory = { _, _, done -> done(emptyMap()) },
            haUser = { JSONObject().put("id", "u1") },
        )
        activity.setContentView(vv)
        before(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
        return vv
    }

    /** The next chunk runs, and whatever else the main thread has queued. */
    private fun chunk() {
        queued.removeFirstOrNull()?.run()
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun layOut(vv: VitroView) {
        vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1440, 720)
    }

    /** The view on screen's grid sections. */
    private fun sectionGrids(vv: VitroView): List<HaGridLayout> =
        all(vv.currentScroll()!!).filterIsInstance<HaGridLayout>().filter { it.cullsChildren }

    /** The sections grid round them. */
    private fun outerGrid(vv: VitroView): HaGridLayout = all(vv.currentScroll()!!).filterIsInstance<HaGridLayout>().first { !it.cullsChildren }

    /** A placeholder holding a card's slot until its chunk makes it. */
    private fun isPlaceholder(v: View) = v.javaClass == View::class.java

    private fun placeholders(vv: VitroView): Int = sectionGrids(vv).sumOf { g -> (0 until g.childCount).count { isPlaceholder(g.getChildAt(it)) } }

    private fun cards(vv: VitroView): Int = sectionGrids(vv).sumOf { g -> (0 until g.childCount).count { !isPlaceholder(g.getChildAt(it)) } }

    /** The name a test card shows (`s3 card 12`). */
    private fun nameOf(card: View): String? =
        all(card).filterIsInstance<TextView>().firstNotNullOfOrNull { Regex("""\w+ card \d+""").find(it.text)?.value }

    /** [v]'s top and left in the scroller's content. */
    private fun placeIn(v: View, vv: VitroView): Pair<Int, Int> {
        val content = vv.currentScroll()!!.getChildAt(0)
        var x = 0
        var y = 0
        var p: View = v
        while (p !== content) {
            x += p.left
            y += p.top
            p = p.parent as View
        }
        return x to y
    }

    /** Every view under the sections grid: its depth, class, place and size, and whether it shows. */
    private fun layoutDump(vv: VitroView): List<String> {
        layOut(vv)
        val out = ArrayList<String>()
        fun walk(v: View, depth: Int) {
            val text = (v as? TextView)?.text?.toString().orEmpty()
            out += "$depth ${v.javaClass.simpleName} ${v.left},${v.top} ${v.width}x${v.height} ${v.visibility} $text"
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
        }
        walk(vv.currentScroll()!!, 0)
        return out
    }

    @Test
    fun theFirstPassBuildsTheWholeFirstScreenAndLeavesTheRestPending() {
        val config = dashboard(sectionsView("home", sections(8)))
        // The cards a build of every card puts on the first screen (their top above the panel's 720 px).
        val once = vitroView(config, sliced = false)
        assertFalse(once.buildInProgress)
        layOut(once)
        val onFirstScreen = sectionGrids(once).flatMap { g -> (0 until g.childCount).map(g::getChildAt) }
            .filter { placeIn(it, once).second < 720 }.mapNotNull(::nameOf).toSet()
        assertTrue("first screen: $onFirstScreen", onFirstScreen.size in 10..120)

        val metrics = ArrayList<VitroMetrics>()
        val vv = vitroView(config, sliced = true, metrics = metrics)
        assertTrue(vv.buildInProgress)
        val first = sectionGrids(vv).flatMap { g -> (0 until g.childCount).map(g::getChildAt) }.mapNotNull(::nameOf).toSet()
        assertTrue("every card of the first screen, at once: missing ${onFirstScreen - first}", first.containsAll(onFirstScreen))
        assertTrue("the rest waits: ${first.size} of ${8 * 24}", first.size < 8 * 24)
        assertEquals("each card left for later holds its slot", 8 * 24, cards(vv) + placeholders(vv))
        assertTrue("the view's tree is on screen", vv.currentViewOnScreen)
        assertFalse("not built until its last card", vv.currentViewBuilt)
        assertTrue("no metrics until the view is built", metrics.isEmpty())
        assertEquals("one chunk waits", 1, queued.size)

        var left = placeholders(vv)
        var n = 0
        while (vv.buildInProgress) {
            assertTrue("a build in progress has its next chunk waiting", queued.isNotEmpty())
            assertTrue("the build ends within 300 chunks", n++ < 300)
            chunk()
            assertTrue("each chunk places cards", placeholders(vv) < left)
            left = placeholders(vv)
        }
        assertTrue("built in several chunks: $n", n > 3)
        assertEquals(0, placeholders(vv))
        assertEquals(8 * 24, cards(vv))
        assertTrue(vv.currentViewBuilt)
        assertEquals(1, metrics.size)
    }

    @Test
    fun aLongSidebarsCardsWaitForTheirChunksAndAreCulledAsTheSectionsAre() {
        // A sidebar of four sections of 24 cards: its cards below the first screen wait for chunks too, instead of all
        // being built before the view's first frame.
        val view = sectionsView("home", sections(1)).put("sidebar", JSONObject().put("sections", sections(4, "side")))
        val config = dashboard(view)
        val vv = vitroView(config, sliced = true)
        val sidebar = all(vv.currentScroll()!!).filterIsInstance<dev.glassworks.engine.vitro.ui.SidebarColumn>().single()
        fun sideGrids() = all(sidebar).filterIsInstance<HaGridLayout>()
        fun waiting() = sideGrids().sumOf { g -> (0 until g.childCount).count { isPlaceholder(g.getChildAt(it)) } }
        assertTrue("the sidebar's cards below the first screen wait: ${waiting()}", waiting() > 24)
        while (vv.buildInProgress) chunk()
        assertEquals(0, waiting())
        // Finished, it's the view a build of every card makes, and its grid sections draw only what's near the screen.
        assertEquals(layoutDump(vitroView(config, sliced = false)), layoutDump(vv))
        assertTrue("culled", sideGrids().all { it.cullsChildren && it.cull != null })
    }

    private fun sidebarWaiting(vv: VitroView): Pair<Int, Int> {
        val sidebar = all(vv.currentScroll()!!).filterIsInstance<dev.glassworks.engine.vitro.ui.SidebarColumn>().single()
        val grids = all(sidebar).filterIsInstance<HaGridLayout>()
        return grids.sumOf { g -> (0 until g.childCount).count { isPlaceholder(g.getChildAt(it)) } } to grids.sumOf { it.childCount }
    }

    @Test
    fun aHiddenSidebarsCardsAllWaitForChunks() {
        // Its `visibility` hides it now (nine columns don't fit): it has no place on the first screen, so none of its
        // cards is built up front.
        val view = sectionsView("home", sections(1)).put("sidebar", JSONObject().put("sections", sections(1, "side"))
            .put("visibility", JSONArray().put(JSONObject().put("condition", "view_columns").put("min", 9))))
        val config = dashboard(view)
        val vv = vitroView(config, sliced = true)
        val (waiting, cards) = sidebarWaiting(vv)
        assertEquals("hidden: every card waits", cards, waiting)
        while (vv.buildInProgress) chunk()
        assertEquals(layoutDump(vitroView(config, sliced = false)), layoutDump(vv))
    }

    @Test
    fun aHiddenSidebarsLiveCameraWaitsToo() {
        // A live camera's stream starts with the view, but not in a sidebar its `visibility` hides: nothing of it is
        // drawn, so its camera is made with the rest of it, later.
        val store = store().apply { putLocal(EntityState("camera.porch", "idle", mapOf("friendly_name" to "Porch"))) }
        val side = sections(1, "side")
        side.getJSONObject(0).getJSONArray("cards").put(JSONObject().put("type", "picture-entity").put("entity", "camera.porch").put("camera_view", "live"))
        val view = sectionsView("home", sections(1)).put("sidebar", JSONObject().put("sections", side)
            .put("visibility", JSONArray().put(JSONObject().put("condition", "view_columns").put("min", 9))))
        val vv = vitroView(dashboard(view), sliced = true, store = store)
        assertEquals("no camera made up front", 0, all(vv.currentScroll()!!).filterIsInstance<dev.glassworks.engine.vitro.cards.PictureCardView>().size)
        while (vv.buildInProgress) chunk()
        assertEquals(1, all(vv.currentScroll()!!).filterIsInstance<dev.glassworks.engine.vitro.cards.PictureCardView>().size)
    }

    @Test
    fun aSidebarStackedUnderTheSectionsWaitsBelowThem() {
        // One column: the sidebar is under a section longer than the screen, not at the top beside it.
        val view = sectionsView("home", sections(1)).put("max_columns", 1).put("sidebar", JSONObject().put("sections", sections(1, "side")))
        val config = dashboard(view)
        val vv = vitroView(config, sliced = true)
        val (waiting, cards) = sidebarWaiting(vv)
        assertEquals("under the first screen: every card waits", cards, waiting)
        while (vv.buildInProgress) chunk()
        assertEquals(layoutDump(vitroView(config, sliced = false)), layoutDump(vv))
    }

    @Test
    fun aTabbedSidebarShownAtTheBuildIsPlannedFromTheTopOfTheContent() {
        // Codacy on #1957: with the tabs (one column, both labelled), the sidebar's tab shows the sidebar where the
        // sections start, not under them: a view built with that tab chosen builds its first screen of sidebar cards
        // up front, and the finished view is the one a build of every card makes.
        val view = sectionsView("home", sections(1)).put("max_columns", 1).put("sidebar", JSONObject().put("sections", sections(1, "side"))
            .put("content_label", "Devices").put("sidebar_label", "Activity"))
        val config = dashboard(view)
        val sideTab: (VitroView) -> Unit = { it.viewCache.sidebarTabs += "home" }
        val vv = vitroView(config, sliced = true, before = sideTab)
        val (waiting, cards) = sidebarWaiting(vv)
        assertTrue("the first screen is built: $waiting of $cards wait", waiting < cards)
        while (vv.buildInProgress) chunk()
        assertEquals(layoutDump(vitroView(config, sliced = false, before = sideTab)), layoutDump(vv))
    }

    @Test
    fun aTabbedSidebarBehindTheContentsTabWaits() {
        // The content's tab: the sidebar is `display: none`, with no place on the first screen, so its cards all wait.
        val view = sectionsView("home", sections(1)).put("max_columns", 1).put("sidebar", JSONObject().put("sections", sections(1, "side"))
            .put("content_label", "Devices").put("sidebar_label", "Activity"))
        val vv = vitroView(dashboard(view), sliced = true)
        val (waiting, cards) = sidebarWaiting(vv)
        assertEquals(cards, waiting)
    }

    @Test
    fun theFinishedViewIsTheOneABuildOfEveryCardMakes() {
        val config = dashboard(sectionsView("home", sections(8)))
        val once = layoutDump(vitroView(config, sliced = false))
        assertTrue("every card and its insides, laid out", once.size > 8 * 24 * 3)

        val vv = vitroView(config, sliced = true)
        assertTrue(vv.buildInProgress)
        while (vv.buildInProgress) chunk()
        assertEquals(once, layoutDump(vv))
    }

    // What's on screen doesn't move as the rest of the view arrives: each card placed keeps its place, and a chunk
    // never leaves a grid row half built (a card placed later in it would change the row's height under the others).
    @Test
    fun cardsAlreadyPlacedKeepTheirPlaceAndNoRowIsHalfBuilt() {
        val vv = vitroView(dashboard(sectionsView("home", sections(8))), sliced = true)
        val places = java.util.IdentityHashMap<View, Pair<Int, Int>>()
        fun check(after: String) {
            layOut(vv)
            for (g in sectionGrids(vv)) {
                val children = (0 until g.childCount).map(g::getChildAt).filter { it.visibility != View.GONE }
                for (c in children) {
                    if (isPlaceholder(c)) continue
                    val was = places.put(c, placeIn(c, vv))
                    assertTrue("${nameOf(c)} moved $after: $was → ${places[c]}", was == null || was == places[c])
                }
                // A grid row holds only cards, or only placeholders.
                for ((top, row) in children.groupBy { it.top }) {
                    assertTrue("row at $top half built $after", row.all(::isPlaceholder) || row.none(::isPlaceholder))
                }
            }
        }
        check("in the first pass")
        var n = 0
        while (vv.buildInProgress) {
            chunk()
            check("in chunk ${++n}")
        }
    }

    // A chunk measures and lays out the cards it placed and no others: the cards placed before it, a stretched card in a
    // row beside it included, keep their size and place without being measured again.
    @Test
    fun aChunkMeasuresOnlyTheCardsItPlaced() {
        val vv = vitroView(dashboard(sectionsView("home", sections(8))), sliced = true)
        layOut(vv)
        var n = 0
        while (vv.buildInProgress) {
            val before = all(vv).filterIsInstance<CardSurface>().associateWith { it.measures to it.layouts }
            chunk()
            layOut(vv)
            n++
            val again = before.keys.filter { (it.measures to it.layouts) != before.getValue(it) }
            assertTrue("chunk $n measured or laid out again: ${again.map { nameOf(it) }}", again.isEmpty())
        }
        assertTrue(n > 3)
    }

    @Test
    fun aViewSwitchStopsTheBuildAndAddsNoCardToTheViewLeft() {
        val metrics = ArrayList<VitroMetrics>()
        val light = sectionsView("light", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(tile("light.l0")))))
        val vv = vitroView(dashboard(sectionsView("home", sections(8)), light), sliced = true, metrics = metrics)
        val homeGrids = sectionGrids(vv)
        val homeTree = vv.currentScroll()!!
        fun placed() = homeGrids.sumOf { g -> (0 until g.childCount).count { !isPlaceholder(g.getChildAt(it)) } }
        val firstPass = placed()
        assertTrue(vv.buildInProgress)

        assertTrue(vv.navigateToView("light"))
        assertFalse("the light view is built in one pass, and the home build stopped", vv.buildInProgress)
        assertTrue("no chunk waits", queued.isEmpty())
        repeat(10) { chunk() }
        assertEquals("no card added to the view left", firstPass, placed())
        assertNull("its half-built tree is gone", homeTree.parent)
        assertEquals(listOf("LIGHT"), metrics.map { it.viewTitle })

        // Back to it: built again from the start, all of it.
        assertTrue(vv.navigateToView("home"))
        assertTrue(vv.buildInProgress)
        while (vv.buildInProgress) chunk()
        assertEquals(0, placeholders(vv))
        assertEquals(8 * 24, cards(vv))
        assertEquals(listOf("LIGHT", "HOME"), metrics.map { it.viewTitle })
    }

    @Test
    fun aRebuildOfTheSameViewStartsAgain() {
        val metrics = ArrayList<VitroMetrics>()
        val vv = vitroView(dashboard(sectionsView("home", sections(8))), sliced = true, metrics = metrics)
        chunk()
        assertTrue(vv.buildInProgress)
        // A new config (a lovelace_updated): the build starts over, and only the new one finishes.
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard(sectionsView("home", sections(6, prefix = "n"))))), null)
        while (vv.buildInProgress) chunk()
        assertEquals(6 * 24, cards(vv))
        assertEquals(0, placeholders(vv))
        assertEquals(1, metrics.size)
        assertTrue("the old cards are gone", all(vv.currentScroll()!!).mapNotNull(::nameOf).all { it.startsWith("n") })
    }

    // The risk of leaving cards for later in a sections view: a section without a title whose cards are all hidden takes
    // no cell, and the sections grid counts its columns again without it. A placeholder is hidden when its card is, so
    // such a section is gone from the first frame and the columns never change mid-build.
    @Test
    fun aSectionWhoseCardsAreAllHiddenIsGoneFromTheFirstFrame() {
        val store = store().apply { putLocal(EntityState("input_boolean.guest", "off", emptyMap())) }
        val gated = JSONObject().put("type", "tile").put("entity", "light.l1")
            .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.guest").put("state", "on")))
        // Two tall sections, then a wide one without a title whose cards are all hidden now: it doesn't fit beside them,
        // so it's below the first screen. Shown, it would make the grid 4 columns; hidden, 2.
        val withHidden = sections(2).put(
            JSONObject().put("type", "grid").put("column_span", 3).put("cards", JSONArray().apply { repeat(6) { put(gated) } }),
        )
        val config = dashboard(sectionsView("home", withHidden).put("max_columns", 4))
        val once = vitroView(config, sliced = false, store = store)
        val onceDump = layoutDump(once)
        assertEquals("the hidden section takes no column", 2, outerGrid(once).columns)

        val vv = vitroView(config, sliced = true, store = store)
        assertTrue(vv.buildInProgress)
        val section = sectionGrids(vv).last()
        assertTrue("its cards wait for a chunk", (0 until section.childCount).all { isPlaceholder(section.getChildAt(it)) })
        assertEquals("gone from the first frame", View.GONE, section.visibility)
        assertEquals(2, outerGrid(vv).columns)
        while (vv.buildInProgress) {
            chunk()
            assertEquals("the columns never change mid-build", 2, outerGrid(vv).columns)
            assertEquals(View.GONE, section.visibility)
        }
        assertEquals(onceDump, layoutDump(vv))

        // Its cards follow their condition once they're built, as in a build of every card.
        store.putLocal(EntityState("input_boolean.guest", "on", emptyMap()))
        ShadowLooper.idleMainLooper(1_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(View.VISIBLE, section.visibility)
        assertEquals("shown, it takes its columns", 4, outerGrid(vv).columns)
    }

    // A card can hide itself as it's built, which no condition says: auto-entities with nothing to show and
    // `show_empty: false`. Alone in a section without a title it hides the section, and the view has fewer columns.
    // A placeholder shown for it would show the section, and the view's columns would change once its chunk came
    // (the review's case: 4 columns on the first frame, then 2). The section builds it in the first pass instead.
    @Test
    fun aCardThatHidesItselfDoesntChangeTheColumnsMidBuild() {
        val empty = JSONObject().put("type", "custom:auto-entities").put("show_empty", false)
            .put("filter", JSONObject().put("include", JSONArray().put(JSONObject().put("entity_id", "switch.none*").put("state", "on"))))
        val all = sections(2).put(JSONObject().put("type", "grid").put("column_span", 3).put("cards", JSONArray().put(empty)))
        val config = dashboard(sectionsView("home", all).put("max_columns", 4))
        val once = vitroView(config, sliced = false)
        val onceDump = layoutDump(once)
        assertEquals("the section of the empty card takes no column", 2, outerGrid(once).columns)

        val vv = vitroView(config, sliced = true)
        assertTrue(vv.buildInProgress)
        val columns = arrayListOf(outerGrid(vv).columns)
        while (vv.buildInProgress) {
            chunk()
            columns += outerGrid(vv).columns
        }
        assertEquals("the view's columns over its build", listOf(2), columns.distinct())
        assertEquals(onceDump, layoutDump(vv))
    }

    // A placeholder follows its card's conditions while it waits, as the card would: a section whose cards are all
    // hidden comes back as soon as one may show, before its chunk, and the view takes its columns.
    @Test
    fun aPlaceholderFollowsItsCardsConditionsWhileItWaits() {
        val store = store().apply { putLocal(EntityState("input_boolean.guest", "off", emptyMap())) }
        val gated = JSONObject().put("type", "tile").put("entity", "light.l1")
            .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.guest").put("state", "on")))
        val all = sections(2).put(
            JSONObject().put("type", "grid").put("column_span", 3).put("cards", JSONArray().apply { repeat(6) { put(gated) } }),
        )
        val config = dashboard(sectionsView("home", all).put("max_columns", 4))
        val vv = vitroView(config, sliced = true, store = store)
        val section = sectionGrids(vv).last()
        assertEquals(View.GONE, section.visibility)
        store.putLocal(EntityState("input_boolean.guest", "on", emptyMap()))
        ShadowLooper.idleMainLooper(1_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue("still waiting for its chunk", vv.buildInProgress && (0 until section.childCount).all { isPlaceholder(section.getChildAt(it)) })
        assertEquals("shown with its placeholders", View.VISIBLE, section.visibility)
        assertEquals(4, outerGrid(vv).columns)
        while (vv.buildInProgress) chunk()
        assertEquals(4, outerGrid(vv).columns)
        // As a build of every card with the same states makes it.
        val sliced = layoutDump(vv)
        assertEquals(layoutDump(vitroView(config, sliced = false, store = store)), sliced)
    }

    // The cards left for later come down the view, not section by section: a short section beside a long one gets its
    // cards as their rows come, before the long one's last.
    @Test
    fun cardsComeDownTheViewNotSectionBySection() {
        val all = sections(2)
        // The second section shorter, so its last rows come well before the first's.
        val second = all.getJSONObject(1).getJSONArray("cards")
        while (second.length() > 16) second.remove(second.length() - 1)
        val vv = vitroView(dashboard(sectionsView("home", all).put("max_columns", 2)), sliced = true)
        val (left, right) = sectionGrids(vv)
        fun waiting(g: HaGridLayout) = (0 until g.childCount).count { isPlaceholder(g.getChildAt(it)) }
        assertTrue("both wait for chunks", waiting(left) > 0 && waiting(right) > 0)
        val touched = ArrayList<String>()
        while (vv.buildInProgress) {
            val l = waiting(left)
            val r = waiting(right)
            chunk()
            touched += listOfNotNull("L".takeIf { waiting(left) < l }, "R".takeIf { waiting(right) < r }).joinToString("")
        }
        val firstRight = touched.indexOfFirst { "R" in it }
        val lastLeft = touched.indexOfLast { "L" in it }
        assertTrue("the right section's cards come before the left's last: $touched", firstRight in 0 until lastLeft)
    }

    // A sections view's culling feeds the same path as a masonry view's: a card far below the band isn't drawn by its
    // grid section, and it's paused as a hidden card is (CardSurface.paused): a clock's timer waits, and it shows the
    // current time at once as it's scrolled to, then ticks on.
    @Test
    fun aCulledSectionsCardStopsDrawingAndPausesLikeAMasonryOne() {
        // Drive the clock from VitroClock rather than wall time: comparing against a hardcoded 13:37 UTC instant
        // collides twice a day at 01:37 / 13:37 UTC (#2224).
        val t0 = 978_356_220_000L
        VitroClock.freeze(t0)
        try {
            val all = sections(4)
            all.getJSONObject(3).getJSONArray("cards").put(JSONObject().put("type", "clock").put("clock_size", "small"))
            val vv = vitroView(dashboard(sectionsView("home", all).put("max_columns", 1)), sliced = true)
            while (vv.buildInProgress) chunk()
            layOut(vv)
            val cull = requireNotNull(vv.currentCull())
            cull.update()
            val clock = all(vv.currentScroll()!!).filterIsInstance<dev.glassworks.engine.vitro.cards.ClockCardView>().single()
            // Its slot in its grid section: what the section leaves out of its drawing.
            var slot: View = clock
            while (slot.parent !is HaGridLayout) slot = slot.parent as View
            assertTrue("far below the band, its section doesn't draw it", cull.skips(slot))
            assertTrue("culled", clock.culled)
            assertTrue("and paused, as a hidden card is", clock.paused)
            // Its timer waits while culled even as VitroClock advances.
            val stale = clock.renderedTime
            VitroClock.freeze(t0 + 61 * 60_000L)
            ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("no tick while it's paused", stale, clock.renderedTime)
            // Scrolled to: drawn again, caught up at once, then ticking.
            val r = android.graphics.Rect(0, 0, clock.width, clock.height)
            vv.currentScroll()!!.offsetDescendantRectToMyCoords(clock, r)
            vv.currentScroll()!!.scrollTo(0, r.top)
            cull.update()
            assertFalse(cull.skips(slot))
            assertFalse(clock.paused)
            assertTrue("caught up at once: still $stale", clock.renderedTime != stale)
            val woke = clock.renderedTime
            VitroClock.freeze(t0 + 122 * 60_000L)
            ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue("it ticked: still $woke", clock.renderedTime != woke)
        } finally {
            VitroClock.reset()
        }
    }

    // A live camera below the first screen starts with the view: its row is made in the first pass, as masonry's is.
    @Test
    fun aLiveCameraBelowTheFirstScreenIsMadeInTheFirstPass() {
        val store = store().apply { putLocal(EntityState("camera.porch", "idle", mapOf("friendly_name" to "Porch"))) }
        val all = sections(4)
        val last = all.getJSONObject(3).getJSONArray("cards")
        last.put(JSONObject().put("type", "picture-entity").put("entity", "camera.porch").put("camera_view", "live"))
        for (i in 0 until 6) last.put(tile("light.l$i").put("name", "after $i"))
        val vv = vitroView(dashboard(sectionsView("home", all)), sliced = true, store = store)
        assertTrue(vv.buildInProgress)
        val camera = all(vv.currentScroll()!!).filterIsInstance<dev.glassworks.engine.vitro.cards.PictureCardView>()
        assertEquals("the camera is made with the first screen", 1, camera.size)
        layOut(vv)
        assertTrue("and it's below it", placeIn(camera.single(), vv).second > 720)
        while (vv.buildInProgress) chunk()
        assertEquals(1, all(vv.currentScroll()!!).filterIsInstance<dev.glassworks.engine.vitro.cards.PictureCardView>().size)
    }

    // A pinned card (card-mod `position: fixed`) goes to the overlay with the first pass, wherever its section is.
    @Test
    fun aPinnedCardFarDownIsPinnedWithTheFirstPass() {
        val all = sections(6)
        val pinned = JSONObject().put("type", "markdown").put("content", "pinned card 0")
            .put("card_mod", JSONObject().put("style", "ha-card { position: fixed; bottom: 0px; left: 0px; }"))
        all.getJSONObject(5).getJSONArray("cards").put(pinned)
        val vv = vitroView(dashboard(sectionsView("home", all)), sliced = true)
        assertTrue(vv.buildInProgress)
        assertFalse("not in the scrolling layout", all(vv.currentScroll()!!).any { nameOf(it) == "pinned card 0" && it is CardSurface })
        assertTrue("in the overlay", all(vv).any { (it as? TextView)?.text?.contains("pinned card 0") == true })
        while (vv.buildInProgress) chunk()
    }

    /** A view that counts its measures, as tall as [natural] on its own. */
    private class Counted(context: Context, var natural: Int) : View(context) {
        var measures = 0
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measures++
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else natural)
        }
    }

    // A grid section measures again only the children that asked for it: a card stretched to its row (shorter than the
    // card beside it) isn't measured again when another card changes, and still follows its row when the row changes.
    @Test
    fun aStretchedCardIsMeasuredAgainOnlyWhenItsRowChanges() {
        val grid = HaGridLayout(activity, 12, 8, 8, stretch = true)
        val short = Counted(activity, 40)
        val tall = Counted(activity, 100)
        val below = Counted(activity, 30)
        grid.addView(short, HaGridLayout.LayoutParams(6))
        grid.addView(tall, HaGridLayout.LayoutParams(6))
        grid.addView(below, HaGridLayout.LayoutParams(12))
        fun pass() {
            grid.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        }
        pass()
        assertEquals("stretched to its row", 100, short.height)
        val counts = { listOf(short.measures, tall.measures, below.measures) }
        val first = counts()
        // The card below changes: only it is measured again.
        below.natural = 50
        below.requestLayout()
        pass()
        assertEquals(listOf(first[0], first[1], first[2] + 1), counts())
        assertEquals(100, short.height)
        assertEquals(108, below.top)
        // The tall card shrinks: its row with it, and the card stretched to it follows.
        tall.natural = 70
        tall.requestLayout()
        pass()
        assertEquals(70, short.height)
        assertEquals(78, below.top)
        // Shorter than the short card's own height: back to it.
        tall.natural = 20
        tall.requestLayout()
        pass()
        assertEquals(40, short.height)
        assertEquals(48, below.top)
    }

    // A card stretched to its row (beside a taller one) goes back to its own height when the taller one goes, and so
    // does what fills it: measured for real, not taken from its measure cache with its insides left stretched.
    @Test
    fun aCardBackToItsOwnHeightMeasuresWhatFillsIt() {
        val grid = HaGridLayout(activity, 12, 8, 8, stretch = true)
        val fill = Counted(activity, 40)
        val short = android.widget.FrameLayout(activity).apply {
            addView(fill, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val tall = Counted(activity, 100)
        grid.addView(short, HaGridLayout.LayoutParams(6))
        grid.addView(tall, HaGridLayout.LayoutParams(6))
        val width = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        val unbounded = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        grid.measure(width, unbounded)
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        assertEquals("stretched to its row", 100, short.height)
        assertEquals("and what fills it", 100, fill.height)
        // The tall card goes: the short one is as tall as it is again, and so is what fills it, as measured.
        tall.visibility = View.GONE
        grid.measure(width, unbounded)
        assertEquals(40, short.measuredHeight)
        assertEquals("what fills it, measured again", 40, fill.measuredHeight)
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        assertEquals(40, short.height)
        assertEquals(40, fill.height)
    }

    // A section of staggered multi-row cards shares a grid row from one card to the next, all the way down: one long
    // chain. It's still left for later past the first screen, and split into chunks of a bounded size, and it ends as
    // a build of every card lays it out.
    @Test
    fun aSectionOfStaggeredCardsIsStillSliced() {
        fun sized(name: String, rows: Int) = tile("light.l${name.length % 6}").put("name", name)
            .put("grid_options", JSONObject().put("columns", 6).put("rows", rows))
        val cards = JSONArray().put(sized("b card 0", 2)).put(sized("b card 1", 1))
        for (i in 2 until 60) cards.put(sized("b card $i", 2))
        val config = dashboard(sectionsView("home", JSONArray().put(JSONObject().put("type", "grid").put("cards", cards))))
        val once = layoutDump(vitroView(config, sliced = false))

        val vv = vitroView(config, sliced = true)
        val sizes = ArrayList<Int>()
        vv.scheduler.onChunk = { sizes += it.size }
        assertTrue("the first pass leaves the rest for later", vv.buildInProgress && placeholders(vv) > 30)
        while (vv.buildInProgress) chunk()
        assertTrue("several chunks: $sizes", sizes.size >= 3)
        assertTrue("each chunk bounded (two budgets): $sizes", sizes.all { it <= 12 })
        assertEquals(once, layoutDump(vv))
    }

    // A section that hides itself as its cards build (an empty auto-entities with `show_empty: false`, nothing else)
    // takes no room, so the plan of the first screen doesn't count it: the section below it comes up into the first
    // screen and is built in the first pass, not left as placeholders at the top (the review's case: 30 rows reserved).
    @Test
    fun aSectionThatHidesItselfAsItBuildsLeavesNoPlaceholderOnTheFirstScreen() {
        val empty = JSONObject().put("type", "custom:auto-entities").put("show_empty", false)
            .put("filter", JSONObject().put("include", JSONArray().put(JSONObject().put("entity_id", "switch.none*").put("state", "on"))))
            .put("grid_options", JSONObject().put("rows", 30))
        val all = JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(empty))).apply {
            val rest = sections(1)
            put(rest.getJSONObject(0))
        }
        val config = dashboard(sectionsView("home", all).put("max_columns", 1))
        val vv = vitroView(config, sliced = true)
        assertTrue(vv.buildInProgress)
        layOut(vv)
        val (hidden, shown) = sectionGrids(vv)
        assertEquals("the empty card hid its section", View.GONE, hidden.visibility)
        val onScreen = (0 until shown.childCount).map { shown.getChildAt(it) }
            .filter { it.visibility != View.GONE && placeIn(it, vv).second < 720 }
        assertTrue("the first screen has cards", onScreen.isNotEmpty())
        assertEquals("placeholders on the first screen", 0, onScreen.count(::isPlaceholder))
        assertTrue("the rest still waits", placeholders(vv) > 0)
        val once = layoutDump(vitroView(config, sliced = false))
        while (vv.buildInProgress) chunk()
        assertEquals(once, layoutDump(vv))
    }

    // The same in the sidebar: an untitled sidebar section that hides itself as it builds takes no room, so the
    // sidebar's section below it comes up into the first screen and is built at once, not left as placeholders at
    // its old place (#1633's review: the sidebar's chunks were planned once, never again without it).
    @Test
    fun aSidebarSectionThatHidesItselfAsItBuildsLeavesNoPlaceholderOnTheFirstScreen() {
        val empty = JSONObject().put("type", "custom:auto-entities").put("show_empty", false)
            .put("filter", JSONObject().put("include", JSONArray().put(JSONObject().put("entity_id", "switch.none*").put("state", "on"))))
            .put("grid_options", JSONObject().put("rows", 30))
        val side = JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(empty))).apply {
            put(sections(1, "side").getJSONObject(0))
        }
        val config = dashboard(sectionsView("home", sections(1)).put("sidebar", JSONObject().put("sections", side)))
        val vv = vitroView(config, sliced = true)
        assertTrue(vv.buildInProgress)
        layOut(vv)
        val sidebar = all(vv.currentScroll()!!).filterIsInstance<dev.glassworks.engine.vitro.ui.SidebarColumn>().single()
        val (hidden, shown) = all(sidebar).filterIsInstance<HaGridLayout>()
        assertEquals("the empty card hid its sidebar section", View.GONE, hidden.visibility)
        val onScreen = (0 until shown.childCount).map { shown.getChildAt(it) }
            .filter { it.visibility != View.GONE && placeIn(it, vv).second < 720 }
        assertTrue("the sidebar's first screen has cards", onScreen.isNotEmpty())
        assertEquals("placeholders on the sidebar's first screen", 0, onScreen.count(::isPlaceholder))
        val once = layoutDump(vitroView(config, sliced = false))
        while (vv.buildInProgress) chunk()
        assertEquals(once, layoutDump(vv))
    }

    // A card that hides moves the cards after it in its section without changing the section's bounds (a tall card
    // beside it keeps the height): the culling looks again, and the card that came up into the band is drawn.
    @Test
    fun aCardMovedUpInsideItsSectionIsDrawnAgain() {
        val store = store().apply { putLocal(EntityState("input_boolean.guest", "on", emptyMap())) }
        fun sized(name: String, rows: Int) = tile("light.l1").put("name", name)
            .put("grid_options", JSONObject().put("columns", 6).put("rows", rows))
        val gated = sized("c card 1", 20)
            .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.guest").put("state", "on")))
        val cards = JSONArray().put(sized("x card 0", 40)).put(gated).put(sized("d card 2", 2))
        val config = dashboard(sectionsView("home", JSONArray().put(JSONObject().put("type", "grid").put("cards", cards))).put("max_columns", 1))
        val vv = vitroView(config, sliced = false, store = store)
        layOut(vv)
        ShadowLooper.idleMainLooper()
        val cull = requireNotNull(vv.currentCull())
        cull.update()
        val section = sectionGrids(vv).single()
        val label = all(section).filterIsInstance<TextView>().first { it.text.toString() == "d card 2" }
        var slot: View = label
        while (slot.parent !== section) slot = slot.parent as View
        assertTrue("below the band, it isn't drawn", cull.skips(slot))
        val height = section.height

        store.putLocal(EntityState("input_boolean.guest", "off", emptyMap()))
        ShadowLooper.idleMainLooper(1_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        layOut(vv)
        ShadowLooper.idleMainLooper()
        assertEquals("the section keeps its height", height, section.height)
        assertTrue("it came up into the band: ${placeIn(slot, vv)}", placeIn(slot, vv).second < 720)
        assertFalse("and it's drawn", cull.skips(slot))
    }
}
