/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.ui.DashboardShelf
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.shelf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import java.time.Duration

/** A dashboard [DashboardShelf] kept comes back as one built now would be, and leaves nothing behind when it doesn't. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashboardShelfReturnTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var vv: VitroView
    private var ready = 0

    @Before fun setUp() {
        server.otherPanels = mapOf("light" to "light")
        server.dashboards = JSONArray(
            listOf("dash-a", "dash-script", "dash-b", "dash-cams", "dash-web", "dash-web2", "dash-tall", "dash-alert", "dash-grid", "dash-attr", "dash-affix")
                .map { JSONObject().put("url_path", it).put("title", it) },
        )
        server.dashboardConfigs = mapOf(
            "dash-a" to dash("""{"type":"tile","entity":"light.a"}"""),
            "dash-script" to dash("""{"type":"custom:button-card","entity":"light.a","name":"[[[ x ]]]"}"""),
            "dash-b" to dash("""{"type":"tile","entity":"light.b"}"""),
            "dash-cams" to dash(
                """{"type":"picture-entity","entity":"camera.door","camera_view":"live"},
                   {"type":"vertical-stack","cards":[{"type":"custom:bubble-card","card_type":"pop-up","hash":"#pop"},{"type":"tile","entity":"light.a"}]}""",
            ),
            "dash-web" to dash("""{"type":"custom:acme-card","entity":"light.a"},{"type":"tile","entity":"light.a"}"""),
            "dash-web2" to dash("""{"type":"custom:acme-card","entity":"light.a"},{"type":"tile","entity":"light.b"}"""),
            "dash-tall" to dash((1..60).joinToString(",") { """{"type":"tile","entity":"light.a","name":"$it"}""" }),
            "dash-alert" to dash("""{"type":"tile","entity":"light.a"}"""),
            "dash-grid" to JSONObject(
                """{"views":[{"title":"Main","path":"main","type":"custom:grid-layout",
                    "layout":{"grid-template-columns":"1fr 1fr","mediaquery":{"(max-height: 500px)":{"grid-template-columns":"auto 1fr"}}},
                    "cards":[{"type":"markdown","content":"Hi"}]}]}""",
            ),
            "dash-attr" to dash(
                """{"type":"entities","entities":[{"type":"attribute","entity":"sensor.meta","attribute":"details"}]}""",
            ),
            "dash-affix" to dash(
                """{"type":"entities","entities":[{"type":"attribute","entity":"sensor.link","attribute":"info","prefix":"See "}]}""",
            ),
        )
        server.initialEntities = JSONObject()
            .put("light.a", entity("on")).put("light.b", entity("off")).put("camera.door", entity("idle"))
            .put("sensor.meta", JSONObject("""{"s":"ok","a":{"details":"plain"},"lc":1700000000.0,"lu":1700000000.0}"""))
            .put("sensor.link", JSONObject("""{"s":"ok","a":{"info":"plain"},"lc":1700000000.0,"lu":1700000000.0}"""))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        engine = VitroEngine(
            fallback, { EngineSettings(listOf("192.0.2.10"), 1f, false, "$base/dash-a/main") }, { true },
            { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, server::connect,
        ).apply { warmStart = false }
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        idle()
        vv = (page.view as ViewGroup).getChildAt(0) as VitroView
    }

    @After fun tearDown() {
        runCatching { engine.islandServer.stop() }
        runCatching { client()?.close() }
        runCatching { page.close() }
        server.shutdown()
    }

    private fun dash(cards: String) = JSONObject("""{"views":[{"title":"Main","path":"main","cards":[$cards]}]}""")
    private fun entity(state: String) = JSONObject("""{"s":"$state","a":{},"lc":1700000000.0,"lu":1700000000.0}""")
    private fun client() = page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as? HaDashboardClient
    private fun idle(ms: Long = 0L) = shadowOf(Looper.getMainLooper()).run { if (ms > 0) idleFor(Duration.ofMillis(ms)); idle() }
    private fun await(what: String, cond: () -> Boolean) = awaitCondition(what, tick = { idle() }, cond = cond)
    private fun go(path: String) {
        page.load("$base/$path")
        val n = ++ready
        await("$path is ready") { host.messages("ready").size >= n && vv.currentViewBuilt }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun followed(id: String) = client()!!.coversEntity(id)
    private fun webPages() = fallback.opens.indices.filter { fallback.opens[it].background == Color.TRANSPARENT }.map { fallback.pages[it] }
    private fun tagNow() = ViewBuildTag(emptyList(), 0, vv.walkGen(), 0)

    /** Runs nothing by itself: what a card asked for, and whether it's paused. */
    private class Scripts : dev.glassworks.engine.vitro.scripts.CardScriptRunner {
        val changes = ArrayList<String>()
        val units = ArrayList<Unit1>()
        inner class Unit1(val args: () -> ByteArray, val answered: (dev.glassworks.engine.vitro.scripts.CardScriptAnswer) -> Unit) : dev.glassworks.engine.vitro.scripts.CardScriptUnit {
            var paused = false
            var ended = false
            override fun pause(paused: Boolean) { this.paused = paused }
            override fun end() { ended = true }
            fun say(text: String?) { args(); answered(dev.glassworks.engine.vitro.scripts.CardScriptAnswer(text?.let { """[{"v":"$it"}]""" }, listOf("light.a"))) }
        }
        override fun space(name: String, source: ByteArray) = Unit
        override fun close() = Unit
        override fun changed(ids: Collection<String>) { changes += ids }
        override fun unit(space: String, args: () -> ByteArray, answered: (dev.glassworks.engine.vitro.scripts.CardScriptAnswer) -> Unit) = Unit1(args, answered).also { units += it }
    }

    private fun scripts() = Scripts().also {
        dev.glassworks.engine.vitro.scripts.ScriptCards.provider = { _, _ -> it }
        dev.glassworks.engine.vitro.scripts.ScriptCards.start(EngineSettings(listOf("192.0.2.10"), 1f, false, cardScripts = true))
    }

    private fun words() = all(vv.viewCache[0]!!).filterIsInstance<android.widget.TextView>().filter { it.isShown }.map { it.text.toString() }

    @Test fun aCardWithScriptsRunsNothingOnTheShelfAndIsRightAgainOnceItIsBack() {
        val scripts = scripts()
        try {
            go("dash-script/main")
            val unit = scripts.units.single()
            unit.say("one")
            idle(100)
            assertTrue("${words()}", "one" in words())
            val tree = vv.viewCache[0]
            go("dash-b/main")
            assertTrue("it waits there", unit.paused)
            assertEquals("and goes on with the same one", false, unit.ended)
            go("dash-script/main")
            assertSame("from the shelf", tree, vv.viewCache[0])
            assertEquals(false, unit.paused)
            unit.say("two")
            idle(100)
            assertTrue("${words()}", "two" in words())
        } finally {
            dev.glassworks.engine.vitro.scripts.ScriptCards.reset()
        }
    }

    /** Its first answer comes on the shelf all the same. The dashboard it's on isn't the one on screen, which stays as it is. */
    @Test fun aCardThatGivesUpOnTheShelfIsMadeAnewAndLeavesTheScreenAlone() {
        val scripts = scripts()
        try {
            go("dash-script/main")
            val tree = vv.viewCache[0]
            go("dash-b/main")
            val shown = vv.viewCache[0]
            assertNotNull(vv.shelf.held)
            scripts.units.single().say(null)
            idle(1_000)
            assertNull("nothing wrong is kept", vv.shelf.held)
            assertSame(shown, vv.viewCache[0])
            go("dash-script/main")
            assertNotSame(tree, vv.viewCache[0])
            assertEquals(1, scripts.units.size)
        } finally {
            dev.glassworks.engine.vitro.scripts.ScriptCards.reset()
        }
    }

    /** With the setting off a web card that asks for every state that late changes nothing, as ever. */
    @Test fun whatAsksForEveryStateOnTheShelfHasItMadeAnewOnlyWithScriptsOn() {
        fun keptAfter(): Boolean {
            go("dash-a/main")
            val a = tagNow()
            go("dash-b/main")
            assertNotNull(vv.shelf.held)
            vv.session!!.watchAllEntities(a)
            idle(500)
            return vv.shelf.held != null
        }
        assertEquals(true, keptAfter())
        scripts()
        try { assertEquals(false, keptAfter()) } finally { dev.glassworks.engine.vitro.scripts.ScriptCards.reset() }
    }

    /** A group gets a new member while its dashboard is on the shelf: a card asks for an entity once. */
    @Test fun anEntityACardAsksForOnTheShelfIsFollowedOnceItIsBack() {
        go("dash-a/main")
        val a = tagNow()
        val tree = vv.viewCache[0]
        go("dash-b/main")
        vv.session!!.watchViewEntities(a, listOf("sensor.new_member"))
        idle(500)
        go("dash-a/main")
        assertSame("from the shelf", tree, vv.viewCache[0])
        idle(500)
        await("the new member is followed") { followed("sensor.new_member") }
    }

    @Test fun aCameraPlaysAgainOnADashboardLeftFromItsOpenPopUp() {
        go("dash-cams/main#pop")
        val tree = vv.viewCache[0]!!
        assertTrue("the pop-up is over the camera", vv.popUps.showing)
        val feed = all(tree).filterIsInstance<PictureCardView>().firstNotNullOf { it.feedForTests }
        assertTrue(covered(feed))
        go("dash-b/main")
        assertNotNull(vv.shelf.held)
        go("dash-cams/main")
        assertSame("from the shelf", tree, vv.viewCache[0])
        assertFalse("nothing is over the page now", vv.popUps.showing)
        assertFalse("the camera draws", covered(feed))
    }

    private fun covered(feed: LiveCameraFeed) = LiveCameraFeed::class.java.getDeclaredField("coveredBySheet").apply { isAccessible = true }.getBoolean(feed)

    /** The panel HA's frontend makes up follows the floors. Nothing on a saved dashboard does. */
    @Test fun aGeneratedDashboardIsNotMadeAgainBehindTheOneFromTheShelf() {
        go("dash-a/main")
        val tree = vv.viewCache[0]
        go("light")
        val shown = changeFloors()
        awaitCondition("it's made again while it shows", timeoutMs = 30_000, tick = { idle(200) }) { floorReads() > shown }
        go("dash-a/main")
        assertSame("from the shelf", tree, vv.viewCache[0])
        val shelved = changeFloors()
        untilNoFloorsAreRead()
        assertEquals("the light panel reads nothing any more", shelved, floorReads())
    }

    private fun floorReads() = server.commands("config/floor_registry/list").size

    /** Tells of a change once earlier reads are over. How many there were. */
    private fun changeFloors(): Int {
        untilNoFloorsAreRead()
        val reads = floorReads()
        server.pushEvent(server.eventSubscriptionId("floor_registry_updated")!!, JSONObject().put("event_type", "floor_registry_updated"))
        return reads
    }

    /** A change is read after [HaDashboardClient.REGISTRY_DEBOUNCE_MS] of real time: none came for three times that. */
    private fun untilNoFloorsAreRead() {
        var reads = floorReads()
        var since = System.nanoTime()
        awaitCondition("the floors aren't read any more", timeoutMs = 30_000, tick = { idle(200) }) {
            if (floorReads() != reads) { reads = floorReads(); since = System.nanoTime() }
            System.nanoTime() - since > 3 * HaDashboardClient.REGISTRY_DEBOUNCE_MS * 1_000_000
        }
    }

    @Test fun aWebCardBothDashboardsHaveKeepsItsPage() {
        go("dash-web/main")
        assertEquals(1, webPages().size)
        go("dash-web2/main")
        assertEquals("no second page for the same card", 1, webPages().size)
        assertFalse(webPages().single().closed)
    }

    /** As a dashboard built now: another dashboard's page starts at its top ([dev.glassworks.engine.vitro.ui.ViewCache.forgetViewState]). */
    @Test fun aDashboardFromTheShelfStartsAtItsTop() {
        go("dash-tall/main")
        val tree = vv.viewCache[0]
        val scroll = vv.currentScroll()!!
        scroll.scrollTo(0, 300)
        assertEquals("the page is long enough to scroll", 300, scroll.scrollY)
        go("dash-b/main")
        page.loadHome("$base/dash-tall/main")
        val n = ++ready
        await("home") { host.messages("ready").size >= n }
        assertSame("from the shelf", tree, vv.viewCache[0])
        assertEquals(0, vv.currentScroll()!!.scrollY)
    }

    @Test fun whatAShelvedDashboardHoldsIsLetGo() {
        go("dash-a/main")
        var tree: View? = vv.viewCache[0]
        val gone = WeakReference(tree)
        tree = null
        go("dash-b/main")
        assertNotNull(vv.shelf.held)
        idle(DashboardShelf.KEEP_MS + 100)
        assertNull(vv.shelf.held)
        awaitCondition("the tree is freed", tick = { idle(20); System.gc() }) { gone.get() == null }
    }

    @Test fun whatChangesEveryDashboardEmptiesTheShelf() {
        fun shelved() { go("dash-b/main"); go("dash-a/main"); assertEquals("dash-b", vv.shelf.held?.key?.dashboardPath) }
        shelved(); @Suppress("DEPRECATION") vv.keptViews.lowMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertNull("low memory", vv.shelf.held)
        shelved(); vv.resourcesList = vv.resourcesList + LovelaceResource("/local/another.js", "module"); idle()
        assertNull("resources", vv.shelf.held)
        shelved(); vv.userChanged()
        assertNull("user", vv.shelf.held)
        shelved(); page.reload()
        assertNull("reload", vv.shelf.held)
        ready++; await("reloaded") { host.messages("ready").size >= ready }
        shelved(); page.onSignedOut()
        assertNull("signed out", vv.shelf.held)
    }

    private fun names() = vv.dashboard!!.views[0].cards.map { it.raw.optString("entity") }

    /** Settings, which HA's own page shows: nothing is read for a dashboard meanwhile. */
    private fun toHomeAssistantsPage() {
        page.load("$base/config/dashboard")
        await("HA's page is in front") { !vv.dashboardShown }
        ready = host.messages("ready").size
    }

    private fun panelsChange(change: () -> Unit) {
        val asked = server.commands("get_panels").size
        change()
        server.pushPanelsUpdated()
        await("the panels are read again") { server.commands("get_panels").size > asked }
        repeat(10) { idle(); Thread.sleep(10) }
    }

    private fun edit(path: String, entity: String) {
        server.dashboardConfigs = server.dashboardConfigs + (path to dash("""{"type":"tile","entity":"$entity"}"""))
    }

    private fun edited(path: String) {
        server.pushEvent(
            server.eventSubscriptionId("lovelace_updated")!!,
            JSONObject().put("event_type", "lovelace_updated").put("data", JSONObject().put("url_path", path)),
        )
        repeat(10) { idle(); Thread.sleep(10) }
    }

    /** HA is updated and restarts within the two minutes: its connection goes with it, and the shelf with that. */
    @Test fun aHomeAssistantUpdatedMeanwhileDrawsItAnew() {
        go("dash-a/main")
        val tree = vv.viewCache[0]
        go("dash-b/main")
        assertNotNull(vv.shelf.held)
        server.haConfig = JSONObject(server.haConfig.toString()).put("version", "2026.12.0")
        server.dropConnection()
        server.awaitReconnect("connected to the new release", tick = { idle(100) }) { vv.themeCatalog.haVersion == "2026.12.0" }
        assertNull("nothing the old release drew is kept", vv.shelf.held)
        ready = host.messages("ready").size
        go("dash-a/main")
        assertNotSame(tree, vv.viewCache[0])
    }

    /** Also with the connection left out of it: the themes the shelf compares say which release sent them. */
    @Test fun aViewOfAnotherReleaseIsNotTakenFromTheShelf() {
        go("dash-a/main")
        go("dash-b/main")
        val kept = vv.shelf.held!!
        assertSame(kept, vv.shelf.peekValid(kept.key, "main", kept.stamp.userId))
        VitroView::class.java.getDeclaredField("themeCatalog").apply { isAccessible = true }.set(vv, vv.themeCatalog.copy(haVersion = "2024.1.0"))
        assertNull(vv.shelf.peekValid(kept.key, "main", kept.stamp.userId))
        assertNull(vv.shelf.held)
    }

    /** HA's page is in front, so an edit reads nothing. The dashboard from the shelf is there at once, and read then. */
    @Test fun aReadSkippedBehindHomeAssistantsPageIsMadeUpOnTheShelvedDashboard() {
        go("dash-a/main")
        val tree = vv.viewCache[0]
        go("dash-b/main")
        toHomeAssistantsPage()
        edited("dash-tall")
        val reads = server.commands("lovelace/config").size
        go("dash-a/main")
        assertSame("from the shelf", tree, vv.viewCache[0])
        await("read again") { server.commands("lovelace/config").size == reads + 1 }
        assertEquals("dash-a", server.commands("lovelace/config").last().getString("url_path"))
        repeat(10) { idle(); Thread.sleep(10) }
        assertSame("the same config builds nothing", tree, vv.viewCache[0])
    }

    @Test fun aDashboardEditedBehindHomeAssistantsPageComesBackAsEdited() {
        go("dash-a/main")
        go("dash-b/main")
        toHomeAssistantsPage()
        edit("dash-a", "light.b"); edited("dash-a")
        edit("dash-b", "light.a"); edited("dash-b")
        go("dash-a/main")
        assertEquals(listOf("light.b"), names())
        go("dash-b/main")
        assertEquals(listOf("light.a"), names())
    }

    @Test fun aConnectionLostBehindHomeAssistantsPageReadsTheDashboardAgain() {
        go("dash-a/main")
        go("dash-b/main")
        toHomeAssistantsPage()
        val before = server.commands("subscribe_events").size
        server.dropConnection()
        edit("dash-a", "light.b")
        edit("dash-b", "light.a")
        server.awaitReconnect("connected again", tick = { idle(100) }) { server.commands("subscribe_events").size > before }
        repeat(10) { idle(); Thread.sleep(10) }
        ready = host.messages("ready").size
        go("dash-a/main")
        assertEquals(listOf("light.b"), names())
        go("dash-b/main")
        assertEquals(listOf("light.a"), names())
    }

    /** An integration registers its dashboard again, with another config and no `lovelace_updated`. */
    @Test fun aDashboardGoneForAMomentBehindHomeAssistantsPageIsReadAgain() {
        go("dash-a/main")
        go("dash-b/main")
        toHomeAssistantsPage()
        panelsChange { server.deletedDashboards = setOf("dash-a", "dash-b") }
        edit("dash-a", "light.b")
        edit("dash-b", "light.a")
        panelsChange { server.deletedDashboards = emptySet() }
        go("dash-a/main")
        await("dash-a as it is now") { names() == listOf("light.b") }
        go("dash-b/main")
        await("dash-b as it is now") { names() == listOf("light.a") }
    }

    /** The one last shown before HA's page goes for a moment; the one on the shelf doesn't. */
    @Test fun theDashboardLastShownIsReadAgainAfterTheShelvedOne() {
        go("dash-a/main")
        go("dash-b/main")
        toHomeAssistantsPage()
        panelsChange { server.deletedDashboards = setOf("dash-b") }
        edit("dash-b", "light.a")
        panelsChange { server.deletedDashboards = emptySet() }
        go("dash-a/main")
        repeat(10) { idle(); Thread.sleep(10) }
        go("dash-b/main")
        await("dash-b as it is now") { names() == listOf("light.a") }
    }

    /** Home Assistant's words come a moment after Vitro's own, mostly the very same: what's on the shelf has them already. */
    @Test fun theSameWordsAgainLeaveADashboardOnTheShelf() {
        val key = "ui.card.vitro_test.word"
        try {
            go("dash-a/main")
            val tree = vv.viewCache[0]!!
            HaText.word(key)
            go("dash-b/main")
            val installs = HaText.version
            HaText.install(HaText.language ?: "en", HaText.installed())
            assertTrue("installed again", HaText.version > installs)
            go("dash-a/main")
            assertSame("the same words", tree, vv.viewCache[0])
            go("dash-b/main")
            HaText.install(HaText.language ?: "en", HaText.installed() + (key to "Another"))
            go("dash-a/main")
            assertNotSame("another word", tree, vv.viewCache[0])
        } finally {
            HaText.reset()
        }
    }

    /** Vertical-only resize (same width, shorter height) evicts a shelved layout-card whose height mediaquery now falls back. */
    @Test @Config(qualifiers = "w960dp-h700dp-mdpi")
    fun verticalResizeEvictsShelvedLayoutCardWithHeightMediaQuery() {
        val w = vv.viewport.widthPx
        assertEquals(960, w)
        assertTrue("tall viewport: ${vv.viewport.heightPx}", vv.viewport.heightPx > 500)
        go("dash-grid/main")
        val tree = vv.viewCache[0]!!
        assertTrue("native at tall height", vv.dashboardShown)

        // Same size: returns from shelf cleanly without refetching.
        go("dash-b/main")
        assertEquals("dash-grid", vv.shelf.held?.key?.dashboardPath)
        go("dash-grid/main")
        assertSame("unchanged height restores from shelf", tree, vv.viewCache[0])

        // Shelve again, then shrink height only (width unchanged) past the (max-height: 500px) mediaquery.
        go("dash-b/main")
        assertEquals("dash-grid", vv.shelf.held?.key?.dashboardPath)
        val opensBefore = fallback.opens.size
        page.view.layoutParams = android.widget.FrameLayout.LayoutParams(w, 420)
        page.view.requestLayout()
        idle()
        assertEquals("width stayed constant", w, vv.viewport.widthPx)
        assertEquals("height shrunk vertically", 420, vv.viewport.heightPx)
        assertNull("vertical resize evicted shelved dashboard", vv.shelf.held)
        page.load("$base/dash-grid/main")
        await("handed to HA frontend") { fallback.opens.size > opensBefore && !vv.dashboardShown }
    }

    /** A shelved view whose shown entity attribute turns into a YAML object or affixed link falls back to HA's frontend on return. */
    @Test fun shelvedViewFallsBackWhenShownAttributeBecomesObjectOrAffixedLink() {
        // 1) Object (YAML block) attribute.
        go("dash-attr/main")
        val treeAttr = vv.viewCache[0]!!
        go("dash-b/main")
        assertEquals("dash-attr", vv.shelf.held?.key?.dashboardPath)
        go("dash-attr/main")
        assertSame("scalar attribute restores from shelf", treeAttr, vv.viewCache[0])

        go("dash-b/main")
        val opensBeforeObj = fallback.opens.size
        vv.store.putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.meta", "ok", mapOf("details" to mapOf("zone" to 1))))
        idle()
        assertNull("object attribute rejects shelf restore", vv.shelf.peekValid(vv.shelf.held!!.key, "main", vv.shelf.held!!.stamp.userId))
        page.load("$base/dash-attr/main")
        await("handed to HA frontend for YAML attribute") { fallback.opens.size > opensBeforeObj && !vv.dashboardShown }

        // 2) Affixed http(s) link attribute (reuses the fallback browser page).
        go("dash-affix/main")
        val treeAffix = vv.viewCache[0]!!
        go("dash-b/main")
        assertEquals("dash-affix", vv.shelf.held?.key?.dashboardPath)
        go("dash-affix/main")
        assertSame("scalar affixed attribute restores from shelf", treeAffix, vv.viewCache[0])

        go("dash-b/main")
        vv.store.putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.link", "ok", mapOf("info" to "https://example.com/path")))
        idle()
        assertNull("affixed link rejects shelf restore", vv.shelf.peekValid(vv.shelf.held!!.key, "main", vv.shelf.held!!.stamp.userId))
        page.load("$base/dash-affix/main")
        await("handed to HA frontend for affixed link") { !vv.dashboardShown }
    }

    /** Leaving the Energy panel (when an unsupported energy meter is known) must not falsely evict a normal shelved dashboard. */
    @Test fun returningFromEnergyPanelDoesNotFalselyEvictShelvedDashboard() {
        go("dash-a/main")
        val asked = server.commands("get_config").size
        server.haConfig = JSONObject(server.haConfig.toString()).put("version", "2027.1.0")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        await("2027.1 config loaded") {
            server.commands("get_config").size > asked &&
                vv.session?.haConfig?.invoke()?.optString("version") == "2027.1.0"
        }
        go("dash-b/main")
        val held = vv.shelf.held!!
        // Simulate Energy panel currently displayed on screen while an unknown energy resource was learned.
        vv.drawnDashboard = { dev.glassworks.engine.vitro.model.EnergyPanel.PANEL }
        val prefs = dev.glassworks.engine.vitro.energy.EnergyPrefs.parse(null, vv.session!!.haConfig())
        vv.session!!.javaClass.getDeclaredField("energyPrefs").apply { isAccessible = true }.set(vv.session!!, prefs)
        assertNotNull("energyResources is active", vv.session!!.energyResources)
        assertTrue("outgoing header is energy panel", vv.header.isEnergyPanel)
        assertSame("shelved non-energy dashboard stays valid", held, vv.shelf.peekValid(held.key, "main", held.stamp.userId))
    }

    /** A page shelved while a wording-change redraw is still waiting on [onceStill] must not be stamped with the new words. */
    @Test fun aPageWaitingForWordingRedrawIsNotShelvedWithNewWordStamp() {
        val key = "ui.card.vitro_test.pending_word"
        try {
            go("dash-a/main")
            val tree = vv.viewCache[0]!!
            HaText.word(key)

            // User touches/moves the page so onceStill defers setLocale.
            vv.scheduler.hand.moved()
            HaText.install(HaText.language ?: "en", HaText.installed() + (key to "Updated"))
            val listener = HaDashboardClient::class.java.getDeclaredField("listener")
                .apply { isAccessible = true }.get(client()!!) as HaDashboardClient.Listener
            listener.onLocaleChanged()
            idle()

            // Navigate away before onceStill fires: dash-a still holds old words and must not be shelved under the new wording.
            go("dash-b/main")
            assertNull("page drawn with old words must not be shelved", vv.shelf.held)
            go("dash-a/main")
            assertNotSame("returning builds fresh with the new words", tree, vv.viewCache[0])

            // Once hand goes quiet and onceStill finishes setLocale, shelving works normally again.
            idle(500)
            val fresh = vv.viewCache[0]!!
            go("dash-b/main")
            assertEquals("dash-a", vv.shelf.held?.key?.dashboardPath)
            go("dash-a/main")
            assertSame("after setLocale completes, shelving resumes", fresh, vv.viewCache[0])
        } finally {
            HaText.reset()
        }
    }

    /** Should 2: Switching from a user with custom time format (24h) to a user with default formats must not leave drawnLocale stuck at OTHER_WORDS. */
    @Test fun switchingUsersFromCustomFormatToDefaultProfileStillAllowsShelving() {
        try {
            // 1. User A signs in with a 24-hour clock override.
            server.userData["language"] = JSONObject().put("time_format", "24")
            go("dash-a/main")
            await("User A 24h format applied") {
                dev.glassworks.engine.vitro.data.HaLocale.current.timeFormat == "24" &&
                    vv.drawnLocale?.first?.timeFormat == "24"
            }

            // 2. User B signs in with the same language and default formats (empty profile -> matches HaLocale.newProfile()).
            server.userData["language"] = JSONObject()
            server.currentUser = JSONObject("""{"id":"user-bob","name":"Bob","is_owner":false,"is_admin":true}""")
            val n = ++ready
            page.restart()
            await("User B dash-a ready") {
                host.messages("ready").size >= n && vv.currentViewBuilt &&
                    client()?.currentUser?.optString("id") == "user-bob"
            }
            idle(400)
            assertEquals("User B uses default format", "language", dev.glassworks.engine.vitro.data.HaLocale.current.timeFormat)

            // 3. Ordinary dashboards must still be shelvable for User B.
            val tree = vv.viewCache[0]!!
            go("dash-b/main")
            assertEquals("dash-a must shelf for User B", "dash-a", vv.shelf.held?.key?.dashboardPath)
            go("dash-a/main")
            assertSame("dash-a returns from shelf for User B", tree, vv.viewCache[0])
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.newProfile()
        }
    }
}
