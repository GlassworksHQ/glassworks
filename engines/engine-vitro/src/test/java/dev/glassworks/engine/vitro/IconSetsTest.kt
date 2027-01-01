/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.vitro.cards.MdIconSpan
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NamedIcons
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.icons.IconSetFiles
import dev.glassworks.engine.vitro.icons.IconSets
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.ui.IdleBlock
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildView
import dev.glassworks.engine.vitro.ui.fallbackReason
import dev.glassworks.engine.vitro.ui.iconSetRoute
import dev.glassworks.engine.vitro.ui.rebuildForColumns
import dev.glassworks.engine.vitro.ui.rebuildForFonts
import dev.glassworks.engine.vitro.ui.rebuildForTheme
import dev.glassworks.engine.vitro.ui.resolveViewTheme
import dev.glassworks.web.HaPageData
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** Icons of other sets on native cards (#3350): asked for once, read from Home Assistant's own files while nobody uses the panel, and kept. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class IconSetsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val asked = CopyOnWriteArrayList<String>()
    private val files = HashMap<String, (HttpExchange) -> Unit>()
    private val servers = ArrayList<HttpServer>()

    private fun server(): String {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        servers += server
        val base = "http://127.0.0.1:${server.address.port}"
        server.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        server.createContext("/") { ex ->
            val at = ex.requestURI.toString()
            asked += at
            if (ex.requestHeaders.containsKey("Authorization")) asked += "with a token"
            ex.use { files[at]?.invoke(it) ?: it.sendResponseHeaders(404, -1) }
        }
        server.start()
        return base
    }

    private fun HttpExchange.use(block: (HttpExchange) -> Unit) = try { runCatching { block(this) } } finally { close() }
    private fun file(at: String, text: String) { files[at] = { ex -> text.toByteArray().let { ex.sendResponseHeaders(200, it.size.toLong()); ex.responseBody.write(it) } } }

    private inner class Page(override val base: String, var scripts: List<String> = emptyList()) : IconSets.Host {
        @Volatile var idle = true
        val looks = java.util.concurrent.atomic.AtomicInteger()
        var back: (() -> Unit)? = null
        override val folder: File = File(temporary.root, HaPageData.ICONS_CACHE)
        override fun resources() = scripts
        override var app = "1"
        var names = emptySet<String>()
        override fun named() = names
        override fun quiet(ms: Long): Boolean { looks.incrementAndGet(); return idle }
        override fun onceBack(atMost: Long, then: () -> Unit) { back = then }
        fun isBack() = back!!.also { back = null }()
    }

    /** [IconSets] holds a page only weakly: in the app its session keeps it, here this does, whenever the memory is cleaned up. */
    private val followed = ArrayList<Page>()

    private fun follow(page: Page) {
        followed += page
        IconSets.follow(page)
    }

    @Before fun fresh() = IconSets.resetForTests()

    @After fun stop() {
        settle()
        IconSets.resetForTests()
        IconSetFiles.clock = SystemClock::elapsedRealtime
        servers.forEach { it.stop(0) }
    }

    /** [seconds] go by, and what runs in the background meanwhile ends. */
    private fun pass(seconds: Long) = repeat((seconds / 5).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        settle()
    }

    private fun settle() {
        val until = System.nanoTime() + 30_000_000_000L
        while (IconSets.running && System.nanoTime() < until) {
            Thread.sleep(2)
            shadowOf(Looper.getMainLooper()).idle()
        }
        if (IconSets.running) {
            val readers = Thread.getAllStackTraces().entries.filter { it.key.name == "vitro-icon-sets" }
                .joinToString("\n") { (thread, stack) -> "${thread.state}\n" + stack.joinToString("\n") }
            throw AssertionError("Icon reader still running after 30 s. Last request ${asked.lastOrNull()}\n$readers")
        }
    }

    private fun box(path: Path) = RectF().also { path.computeBounds(it, true) }.let { listOf(it.left, it.top, it.right, it.bottom) }

    private class Shown(activity: Activity) : View(activity), dev.glassworks.engine.vitro.ui.IconHost {
        var draws = 0
        override fun reloadIcon() = Unit
        override fun invalidate() { draws++; super.invalidate() }
    }

    private fun gone(asks: Boolean) = java.lang.ref.WeakReference<View>(Shown(activity).also { if (asks) IconSets.await(it, "tst:wide") })
    private fun isLetGo(asks: Boolean): Boolean {
        val view = gone(asks)
        for (i in 0 until 50) if (view.get() != null) { System.gc(); System.runFinalization(); Thread.sleep(20) }
        return view.get() == null
    }

    private val set = """window.customIcons = window.customIcons || {}; window.customIcons["tst"] = {}; const I = {"wide":[0,0,48,24,"M0 0H48V24H0Z"],"tall":{path:"M0 0h12v24h-12z"}};"""

    @Test fun aHomeWithoutSuchIconsDoesNothing() {
        val page = Page(server(), listOf("/hacsfiles/set.js"))
        follow(page)
        for (name in listOf("mdi:lamp", "hass:lamp", "hassio:lamp", "lamp", "mdi:none", "")) MdiIconView(activity).setIcon(name)
        pass(3_600)
        assertEquals("not even a look whether the panel is quiet", 0, page.looks.get())
        assertTrue(asked.isEmpty())
        assertFalse(page.folder.exists())
    }

    @Test fun anIconIsDrawnOnceItsRead() {
        file("/hacsfiles/set.js?v=1", set)
        val page = Page(server(), listOf("/hacsfiles/other.js", "/hacsfiles/set.js?v=1"))
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        assertTrue("nothing at first", wide.isEmpty)
        val (shows, other) = Shown(activity) to Shown(activity)
        IconSets.await(shows, "tst:wide")
        IconSets.await(other, "tst:unknown")
        pass(10)
        assertTrue("not at once", asked.isEmpty())
        pass(30)
        assertSame("the same path for good", wide, MdiIcons.pathFor("TST:Wide"))
        assertEquals("its box fitted into 24 by 24", listOf(0f, 6f, 24f, 18f), box(wide))
        assertEquals(1, shows.draws)
        assertEquals("only what shows it is drawn again", 0, other.draws)
        assertEquals("each script once, without a token", listOf("/", "/hacsfiles/other.js", "/hacsfiles/set.js?v=1"), asked.sorted())
        // Another of the set: from where it was.
        asked.clear()
        assertTrue(MdiIcons.pathFor("tst:tall").isEmpty)
        pass(40)
        assertEquals(listOf(0f, 0f, 12f, 24f), box(MdiIcons.pathFor("tst:tall")))
        assertEquals(listOf("/", "/hacsfiles/set.js?v=1"), asked.toList())
    }

    @Test fun aSetOfTheStartPageInSeveralFiles() {
        file("/", """<script type="module">import("/frontend/app.js");import("/local/icons/set.js").catch(function(e){});import("https://example.com/icons.js")</script>""")
        file("/local/icons/set.js", """var C=["part-0.js?v=1","part-1.js?v=2"],M={"one":0,"two":1,"gone":1};window.customIconsets["tst"]=f""")
        file("/local/icons/part-1.js?v=2", """export default {"two":[0,0,24,24,"M1 1h2v2z"],}""")
        follow(Page(server()))
        val (two, gone) = MdiIcons.pathFor("tst:two") to MdiIcons.pathFor("tst:gone")
        pass(40)
        assertFalse(two.isEmpty)
        assertTrue(gone.isEmpty)
        assertEquals("only the file it's in", listOf("/local/icons/part-1.js?v=2"), asked.filter { "part" in it })
        asked.clear()
        pass(3_600)
        assertTrue("what isn't there isn't looked for again", asked.isEmpty())
    }

    @Test fun whatWasReadIsThereAtOnceInTheNextStart() {
        file("/set.js", set)
        val page = Page(server(), listOf("/set.js"))
        follow(page)
        MdiIcons.pathFor("tst:wide")
        pass(40)
        val until = System.nanoTime() + 10_000_000_000L
        while (page.folder.list().orEmpty().none { it.endsWith(".json") } && System.nanoTime() < until) Thread.sleep(5)
        val kept = page.folder.listFiles()!!.single()
        kept.setLastModified(1_000_000)
        IconSets.resetForTests()
        asked.clear()
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        shadowOf(Looper.getMainLooper()).idle()
        settle()
        assertFalse("from the panel", wide.isEmpty)
        assertTrue(asked.isEmpty())
        pass(40)
        assertEquals("then only whether the set is where it was", listOf("/"), asked.toList())
        Thread.sleep(200)
        assertEquals("nothing new, nothing written", 1_000_000, kept.lastModified())
        assertTrue(HaPageData.forgetWarmStart(temporary.root))
        assertFalse("a sign-out takes them along", page.folder.exists())
    }

    @Test fun aNewVersionOfTheSetIsRead() {
        file("/set.js?v=1", set)
        file("/set.js?v=2", set.replace("M0 0H48V24H0Z", "M0 0H24V24H0Z"))
        val page = Page(server(), listOf("/set.js?v=1"))
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(40)
        page.scripts = listOf("/set.js?v=2")
        follow(page)
        assertFalse("the old one stays until then", wide.isEmpty)
        pass(40)
        assertEquals(listOf(0f, 6f, 12f, 18f), box(wide))
    }

    @Test fun someoneAtThePanelComesFirst() {
        val page = Page(server(), listOf("/set.js"))
        follow(page)
        page.idle = false
        val wide = MdiIcons.pathFor("tst:wide")
        pass(600)
        assertTrue("nothing while it's in use", asked.isEmpty())
        // A touch while the file comes in.
        files["/set.js"] = { ex ->
            ex.sendResponseHeaders(200, 0)
            repeat(20) { ex.responseBody.write(ByteArray(100_000) { ' '.code.toByte() }); if (it == 5) page.idle = false }
            ex.responseBody.write(set.toByteArray())
        }
        page.idle = true
        pass(40)
        assertTrue(wide.isEmpty)
        assertEquals(1, asked.count { it == "/set.js" })
        file("/set.js", set)
        page.idle = true
        pass(30)
        assertEquals("not again at once", 1, asked.count { it == "/set.js" })
        pass(120)
        assertFalse(wide.isEmpty)
    }

    @Test fun noAnswerIsAskedForAgainWhenHomeAssistantIsBack() {
        files["/"] = { it.sendResponseHeaders(503, -1) }
        file("/set.js", set)
        val page = Page(server(), listOf("/set.js"))
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(600)
        assertEquals(listOf("/"), asked.toList())
        files.remove("/")
        page.isBack()
        pass(40)
        assertFalse(wide.isEmpty)
    }

    /** A script that breaks off, as one on a share that's gone. */
    private fun dead(at: String) { files[at] = { ex -> ex.sendResponseHeaders(200, 5_000); ex.responseBody.write(ByteArray(10)) } }

    @Test fun aScriptThatNeverAnswersIsPassedOver() {
        dead("/dead.js")
        file("/set.js", set)
        val page = Page(server(), listOf("/dead.js", "/set.js"))
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(40)
        assertFalse("the icon still comes", wide.isEmpty)
        // Nor does one that brings a byte now and then use up the run.
        val now = AtomicLong()
        IconSetFiles.clock = now::get
        files["/slow.js"] = { ex ->
            ex.sendResponseHeaders(200, 0)
            while (true) { ex.responseBody.write(32); ex.responseBody.flush(); now.set(minOf(now.get() + 1_000, IconSetFiles.FILE_MS + 1_000)); Thread.sleep(5) }
        }
        page.scripts = listOf("/slow.js", "/other.js")
        file("/other.js", set.replace("tst", "two"))
        val other = MdiIcons.pathFor("two:tall")
        pass(40)
        assertFalse(other.isEmpty)
    }

    @Test fun oneThatFailedIsTriedLastAndLessAndLessOften() {
        dead("/maybe.js")
        val page = Page(server(), listOf("/maybe.js", "/none.js"))
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(40)
        assertEquals(listOf("/", "/maybe.js", "/none.js"), asked.toList())
        assertEquals("Home Assistant answers: no wait for its connection", null, page.back)
        asked.clear()
        pass(24 * 3_600)
        val times = asked.count { it == "/maybe.js" }
        assertTrue("$times times in a day", times in 4..9)
        assertEquals("what was read isn't read again", listOf("/", "/maybe.js"), asked.take(2))
        file("/maybe.js", set)
        pass(12 * 3_600)
        assertFalse("and once it answers, the icon comes", wide.isEmpty)
    }

    @Test fun severalInARowMeanHomeAssistantDoesntAnswer() {
        val scripts = List(6) { "/dead-$it.js" }.onEach(::dead)
        file("/set.js", set)
        val page = Page(server(), scripts + "/set.js")
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(40)
        assertEquals("three, and no more", 3, asked.count { "dead" in it })
        assertTrue(page.back != null)
        repeat(2) { page.isBack(); pass(40) }
        assertFalse("those that failed come last then", wide.isEmpty)
    }

    @Test fun moreScriptsThanARunReadsAreLookedThroughInTurn() {
        val page = Page(server(), List(70) { "/none-$it.js" } + "/set.js")
        file("/set.js", set)
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(40)
        assertTrue(wide.isEmpty)
        pass(600)
        assertFalse(wide.isEmpty)
        MdiIcons.pathFor("abc:none")
        asked.clear()
        pass(12 * 3_600)
        assertTrue("then it ends: ${asked.size}", asked.size in 73..80)
    }

    @Test fun iconsTheViewItselfNamesComeSoon() {
        file("/set.js", set)
        val page = Page(server(), listOf("/set.js"))
        page.names = setOf("tst:wide")
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        page.idle = false
        pass(30)
        assertTrue("a finger is down", wide.isEmpty)
        page.idle = true
        pass(5)
        assertFalse("not a minute after it's gone", wide.isEmpty)
    }

    @Test fun aSetThatIsntThereIsKeptAsSuch() {
        file("/set.js", set)
        val page = Page(server(), listOf("/set.js"))
        val names = setOf("kuf:lamp", "tst:none")
        page.names = names
        follow(page)
        assertEquals("nobody knows yet", null, IconSets.unread(names, page.scripts))
        names.forEach(MdiIcons::pathFor)
        pass(40)
        assertEquals("kuf", IconSets.unread(names, page.scripts))
        assertEquals("read, but no such icon: Home Assistant shows nothing either", null, IconSets.unread(setOf("tst:none"), page.scripts))
        assertEquals("other resources may have it", null, IconSets.unread(names, page.scripts + "/kuf.js"))
        // It's written in the background.
        val until = System.nanoTime() + 10_000_000_000L
        while (page.folder.list().orEmpty().none { it.endsWith(".sets.json") } && System.nanoTime() < until) Thread.sleep(2)
        // The next start knows at once.
        IconSets.resetForTests()
        follow(page)
        assertEquals("kuf", IconSets.unread(names, page.scripts))
        // A newer app may read more.
        IconSets.resetForTests()
        page.app = "2"
        follow(page)
        assertEquals(null, IconSets.unread(names, page.scripts))
        names.forEach(MdiIcons::pathFor)
        file("/set.js", set.replace("tst", "kuf"))
        pass(40)
        assertEquals("and does", null, IconSets.unread(names - "tst:none", page.scripts))
    }

    private fun views(vararg cards: String) =
        LovelaceParser.parseDashboard(JSONObject("""{"views": [${cards.joinToString { """{"title": "A", "cards": [$it]}""" }}]}"""))

    /** The view stays native while it's open, whatever is found out meanwhile, and is decided again when it's opened next. */
    @Test fun aViewWithAnUnreadableSetGoesToHomeAssistantTheNextTimeItOpens() {
        file("/set.js", set)
        val base = server()
        val dashboard = views(
            """{"type": "tile", "entity": "light.desk", "icon": "kuf:lamp"}""",
            """{"type": "entities", "entities": [{"entity": "light.desk", "icon": "TST:Wide"}]}""",
        )
        val view = VitroView(activity, EntityStore().apply { putLocal(EntityState("light.desk", "on", emptyMap())) }, 0xFF000000.toInt())
        view.useTestSession(haBase = base)
        view.resourcesList = listOf(LovelaceResource("/set.js", "module"))
        val page = Page(base, listOf("/set.js"))
        follow(page)
        assertEquals("nobody knows yet: native", null, view.fallbackReason(dashboard.views[0]))
        view.setDashboard(dashboard, null)
        activity.setContentView(view)
        MdiIcons.pathFor("tst:wide")
        pass(40)
        assertEquals("not while someone looks at it", null, view.fallbackReason(dashboard.views[0], opening = false))
        assertEquals("icons of the set `kuf`, which it can't find or read", view.fallbackReason(dashboard.views[0]))
        assertEquals("its set was read", null, view.fallbackReason(dashboard.views[1]))
        assertEquals(listOf("kuf"), IconSets.unreadSets())
        view.resourcesList += LovelaceResource("/kuf.js", "module")
        assertEquals("it may be in the new one", null, view.fallbackReason(dashboard.views[0]))
        assertTrue(page.idle)
    }

    private fun icons(cards: String, scripts: IslandScripts = IslandScripts.ANY) = views(cards).views[0].namedIcons(scripts)

    @Test fun badgesCountAndWhatIsntShownDoesnt() {
        fun of(view: String) = LovelaceParser.parseView(0, JSONObject(view)).namedIcons(IslandScripts.ANY)
        val badge = """"badges": [{"type": "entity", "entity": "light.a", "icon": "phu:ard"}, "light.b"]"""
        assertEquals(setOf("phu:ard"), of("""{"type": "sections", $badge}"""))
        assertEquals(setOf("phu:ard"), of("""{"cards": [], $badge}"""))
        assertEquals("a panel view draws none", emptySet<String>(), of("""{"type": "panel", "cards": [{"type": "tile", "entity": "light.a"}], $badge}"""))
        val sends = """{"action": "perform-action", "perform_action": "script.turn_on", "data": {"variables": {"icon": "phu:ard"}}, "icon": "phu:ard"}"""
        assertEquals(emptySet<String>(), icons("""{"type": "tile", "entity": "light.a", "icon": "mdi:lamp", "tap_action": $sends, "icon_hold_action": $sends}"""))
        assertEquals(setOf("phu:row"), icons("""{"type": "entities", "entities": [{"type": "perform-action", "name": "A", "icon": "phu:row", "action": "script.a", "data": {"icon": "phu:ard"}}]}"""))
        val popUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#a", "icon": "phu:up", "cards": [{"type": "tile", "entity": "light.a", "icon": "phu:in"}]}"""
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards": [$popUp, {"type": "tile", "entity": "light.a", "icon": "phu:ard"}]}"""))
        assertEquals("closed", setOf("phu:ard"), view.namedIcons(IslandScripts.ANY))
        assertEquals("open", setOf("phu:up", "phu:in"), NamedIcons.of(BubblePopUps.of(view).getValue("#a"), IslandScripts.ANY))
    }

    /** A Bubble card Vitro would send to an island is drawn natively, or not at all, where no script draws it there. */
    @Test fun whichCardsAreInAnIslandGoesByTheDashboardsScripts() {
        val card = """{"type": "custom:mushroom-template-card", "icon": "phu:ard", "card_mod": {"style": "ha-card { background: url(x.png) }"}}"""
        val config = LovelaceParser.parseCard(JSONObject(card))
        for (scripts in listOf(IslandScripts.ANY, IslandScripts.of(emptyList()), IslandScripts.of(listOf(LovelaceResource("/mushroom.js", "module"), LovelaceResource("/card-mod.js", "module"))))) {
            assertEquals(if (config.inIsland(scripts)) emptySet() else setOf("phu:ard"), icons(card, scripts))
        }
        assertTrue("it makes a difference", config.inIsland(IslandScripts.ANY) && !config.inIsland(IslandScripts.of(emptyList())))
    }

    /** A limit isn't a finger: what's read again at once would be read again all day. */
    @Test fun aRunThatReachesALimitDoesntStartOverAtOnce() {
        val page = Page(server(), List(200) { "/none-$it.js" })
        page.names = setOf("kuf:lamp")
        follow(page)
        MdiIcons.pathFor("kuf:lamp")
        pass(30)
        assertTrue("one run: ${asked.size}", asked.size in 30..40)
        pass(3_600)
        assertTrue("and all of them within the hour: ${asked.size}", asked.toSet().size > 200)
    }

    /** One script fails once, another time all are read and the set still isn't there: that's what the next start knows. */
    @Test fun whatASecondSearchConfirmsIsKept() {
        dead("/dead.js")
        file("/set.js", set)
        val page = Page(server(), listOf("/dead.js", "/set.js"))
        follow(page)
        MdiIcons.pathFor("kuf:lamp")
        pass(40)
        assertEquals("kuf", IconSets.unread(setOf("kuf:lamp"), page.scripts))
        file("/dead.js", "nothing")
        pass(2 * 3_600)
        saved(page)
        IconSets.resetForTests()
        follow(page)
        assertEquals("kuf", IconSets.unread(setOf("kuf:lamp"), page.scripts))
        assertEquals("Vitro details names it, though no card asked for it", listOf("kuf"), IconSets.unreadSets())
    }

    private fun saved(page: Page) {
        val until = System.nanoTime() + 10_000_000_000L
        while (page.folder.list().orEmpty().none { it.endsWith(".sets.json") } && System.nanoTime() < until) Thread.sleep(2)
    }

    /** The set's script leaves the dashboard: another of its icons is nowhere to be found, whatever was read before. */
    @Test fun aSetWhoseScriptIsGoneIsNotThere() {
        file("/set.js", set)
        file("/other.js", "nothing")
        val page = Page(server(), listOf("/set.js", "/other.js"))
        follow(page)
        MdiIcons.pathFor("tst:wide")
        pass(40)
        assertEquals(null, IconSets.unread(setOf("tst:tall"), page.scripts))
        page.scripts = listOf("/other.js")
        follow(page)
        MdiIcons.pathFor("tst:tall")
        pass(40)
        assertEquals("tst", IconSets.unread(setOf("tst:tall"), page.scripts))
    }

    /** The file at the same address is repaired. A view that opens in Home Assistant asks for nothing, so after a week it opens here once. */
    @Test fun aSetThatWasRepairedIsFoundAgain() {
        file("/set.js", "broken")
        val page = Page(server(), listOf("/set.js"))
        val names = setOf("tst:wide")
        page.names = names
        try {
            VitroClock.freeze(1_800_000_000_000L)
            follow(page)
            MdiIcons.pathFor("tst:wide")
            pass(40)
            saved(page)
            IconSets.resetForTests()
            follow(page)
            VitroClock.freeze(1_800_000_000_000L + IconSets.KNOWN_MS)
            assertEquals("tst", IconSets.unread(names, page.scripts))
            VitroClock.freeze(1_800_000_000_000L + IconSets.KNOWN_MS + 1)
            assertEquals("it opens here", null, IconSets.unread(names, page.scripts))
            val wide = MdiIcons.pathFor("tst:wide")
            pass(10)
            assertTrue(wide.isEmpty)
            assertEquals("still broken: another week", "tst", IconSets.unread(names, page.scripts))
            // In the same process too, where the icon was asked for before.
            file("/set.js", set)
            VitroClock.freeze(1_800_000_000_000L + 3 * IconSets.KNOWN_MS)
            assertEquals(null, IconSets.unread(names, page.scripts))
            pass(10)
            assertFalse(wide.isEmpty)
            assertEquals(null, IconSets.unread(names, page.scripts))
        } finally {
            VitroClock.reset()
        }
    }

    /** A block over the page has the page's connection and icons of its own: gone, or built again, it leaves the page's asking as it was. */
    @Test fun aBlockOverThePageLeavesItsIconsAlone() {
        file("/set.js", set)
        val base = server()
        for (again in listOf(false, true)) {
            IconSets.resetForTests()
            File(temporary.root, HaPageData.ICONS_CACHE).deleteRecursively()
            var title = "One"
            var changed: ((JSONObject) -> Unit)? = null
            val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", emptyMap())) }
            val view = VitroView(activity, store, 0xFF000000.toInt())
            view.useTestSession(testSession(
                store, base,
                callWs = { msg, done ->
                    if (msg.optString("type") == "lovelace/config") done(true, JSONObject("""{"views": [{"title": "$title", "cards": [{"type": "tile", "entity": "light.desk"}]}]}"""), null)
                    else done(false, null, null)
                },
                subscribeWs = { msg, onEvent, _ -> if (msg.optString("event_type") == "lovelace_updated") changed = onEvent; { } },
            ))
            view.resourcesList = listOf(LovelaceResource("/set.js", "module"))
            view.setDashboard(views("""{"type": "tile", "entity": "light.desk"}"""), null)
            activity.setContentView(view)
            val blocks = ArrayList<View?>()
            val block = IdleBlock(view, ViewBlock("idle", null, 360, true), mayOpen = { true }, inFrontend = { false }) { v, _ -> blocks += v }
            block.open()
            pass(5)
            if (again) {
                title = "Two"
                changed!!(JSONObject().put("data", JSONObject().put("url_path", "idle")))
                pass(5)
            } else {
                block.close()
            }
            assertEquals("$again: shown", if (again) 2 else 1, blocks.filterNotNull().size)
            assertTrue("what nobody holds is collected", isLetGo(asks = false))
            repeat(5) { System.gc(); System.runFinalization() }
            val wide = MdiIcons.pathFor("tst:wide")
            pass(40)
            assertFalse("built again $again: the icon comes", wide.isEmpty)
            block.close()
        }
    }

    /** A theme builds the open view again: nobody opened it, so it stays here until somebody does. */
    @Test fun aThemeDoesntSendTheOpenViewAway() {
        file("/set.js", set)
        val base = server()
        val dashboard = views("""{"type": "tile", "entity": "light.desk", "icon": "kuf:lamp"}""", """{"type": "tile", "entity": "light.desk"}""")
        val view = VitroView(activity, EntityStore().apply { putLocal(EntityState("light.desk", "on", emptyMap())) }, 0xFF000000.toInt())
        view.useTestSession(haBase = base)
        view.resourcesList = listOf(LovelaceResource("/set.js", "module"))
        val gone = ArrayList<Int>()
        view.onWebView = { v, _ -> gone += v.index }
        follow(Page(base, listOf("/set.js")))
        view.setDashboard(dashboard, null)
        activity.setContentView(view)
        MdiIcons.pathFor("kuf:lamp")
        pass(40)
        view.rebuildForTheme()
        view.rebuildForFonts()
        view.rebuildForColumns(0)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<Int>(), gone)
        view.navigateToView("1")
        view.navigateToView("0")
        assertEquals("the next time it's opened", listOf(0), gone)
    }

    @Test fun theIconsAViewNamesItself() {
        val stack = """{"type": "vertical-stack", "cards": [{"type": "tile", "entity": "a.b", "icon": " PHU:Ard "}, {"type": "entities", "entities": [{"entity": "a.b", "icon": "hue:bulb"}]}]}"""
        val others = """{"type": "tile", "entity": "a.b", "icon": "mdi:lamp"}, {"type": "tile", "entity": "a.b", "name": "kuf:no"}, {"type": "custom:acme-card", "icon": "kuf:theirs"}"""
        assertEquals(setOf("phu:ard", "hue:bulb"), icons("$stack, $others"))
        for (name in listOf(" PHU:Ard ", "hue:Bulb-Group", "tst:a_b")) {
            assertEquals("the key IconSets has it by", setOf(MdiIcons.keyOf(name)), icons("""{"type": "tile", "entity": "a.b", "icon": "$name"}"""))
        }
    }

    /** One script never answers: Home Assistant's page may get it, so the view needn't wait for hours. */
    @Test fun aSetThatMayBeInADeadScriptIsUnreadToo() {
        dead("/dead.js")
        file("/set.js", set)
        val page = Page(server(), listOf("/dead.js", "/set.js"))
        follow(page)
        MdiIcons.pathFor("kuf:lamp")
        pass(40)
        assertEquals("kuf", IconSets.unread(setOf("kuf:lamp"), page.scripts))
        IconSets.resetForTests()
        follow(page)
        assertEquals("not kept", null, IconSets.unread(setOf("kuf:lamp"), page.scripts))
        file("/dead.js", set.replace("tst", "kuf").replace("wide", "lamp"))
        val lamp = MdiIcons.pathFor("kuf:lamp")
        pass(40)
        assertFalse(lamp.isEmpty)
        assertEquals(null, IconSets.unread(setOf("kuf:lamp"), page.scripts))
    }

    @Test fun onlyHomeAssistantsOwnFilesAreRead() {
        val elsewhere = server()
        file("/theirs.js", set)
        files["/moved.js"] = { ex -> ex.responseHeaders.add("Location", "$elsewhere/theirs.js"); ex.sendResponseHeaders(302, -1) }
        files["/near.js"] = { ex -> ex.responseHeaders.add("Location", "/set.js"); ex.sendResponseHeaders(302, -1) }
        file("/part.js", """var C=["sub/x.js"],M={"wide":0};""")
        val page = Page(server(), listOf("$elsewhere/theirs.js", "/moved.js", "//example.com/a.js", "file:///etc/hosts", "javascript:1", "/part.js"))
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(40)
        assertTrue(wide.isEmpty)
        assertEquals(listOf("/", "/moved.js", "/part.js"), asked.sorted())
        asked.clear()
        for (at in listOf("$elsewhere/theirs.js", "file:///etc/hosts")) assertEquals(at, null, IconSetFiles(page.base, emptyList(), { true }).read(at) { it.readText() })
        assertEquals("nor when it's asked for by itself", emptyList<String>(), asked.toList())
        file("/set.js", set)
        page.scripts = listOf("/near.js")
        follow(page)
        pass(40)
        assertFalse("a redirect at home is followed", wide.isEmpty)
    }

    @Test fun aHugeOrEndlessFileIsPassedOver() {
        files["/endless.js"] = { ex ->
            ex.sendResponseHeaders(200, 0)
            // The server can finish even if the client drains the response on disconnect.
            // Reading to EOF would exhaust the whole run's budget before it reached /set.js.
            val quotes = ByteArray(1 shl 16) { '"'.code.toByte() }
            repeat((IconSetFiles.MAX_BYTES / quotes.size).toInt() + 1) { ex.responseBody.write(quotes) }
        }
        files["/huge.js"] = { ex -> ex.sendResponseHeaders(200, 1L shl 30); ex.responseBody.write(ByteArray(1 shl 16)) }
        file("/set.js", set)
        val page = Page(server(), listOf("/huge.js", "/endless.js", "/set.js"))
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(40)
        assertEquals(listOf("/", "/huge.js", "/endless.js", "/set.js"), asked.toList())
        assertFalse("they're passed over", wide.isEmpty)
    }

    @Test fun aBrokenByteDoesntEndTheReading() {
        val broken = byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0xF0.toByte(), 0x9F.toByte())
        files["/set.js"] = { ex ->
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.write("/* ".toByteArray() + broken + " */ ".toByteArray() + set.toByteArray() + broken)
        }
        val page = Page(server(), listOf("/set.js"))
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(40)
        assertFalse(wide.isEmpty)
        assertTrue(page.idle)
    }

    @Test fun anUnreadSetIsLookedForAgainInOtherResources() {
        file("/set.js", """window.customIcons[NAME]=1;var I={"wide":"M0 0z"}""")
        val page = Page(server(), listOf("/set.js"))
        follow(page)
        val wide = MdiIcons.pathFor("tst:wide")
        pass(40)
        assertTrue(wide.isEmpty)
        file("/set.js?v=2", set)
        page.scripts = listOf("/set.js?v=2")
        MdiIconView(activity).setIcon("tst:wide")
        pass(40)
        assertFalse(wide.isEmpty)
    }

    @Test fun whoeverDrawsTheIconDrawsItAgain() {
        file("/set.js", set)
        val page = Page(server(), listOf("/set.js"))
        follow(page)
        val drawn = ArrayList<String>()
        val text = object : android.widget.TextView(activity) { override fun invalidate() { drawn += "text"; super.invalidate() } }
        text.text = android.text.SpannableString("x").apply { setSpan(MdIconSpan("tst:wide", 0, 24, 8f), 0, 1, 0) }
        MdIconSpan.await(text)
        drawn.clear()
        assertTrue("without asking", isLetGo(asks = false))
        assertTrue("a view that's gone isn't held", isLetGo(asks = true))
        pass(40)
        assertEquals(listOf("text"), drawn)
        assertEquals("both still in use here", "x" to true, text.text.toString() to page.idle)
    }

    @Test fun madeUpNamesHaveAnEnd() {
        follow(Page(server()))
        val made = (0 until 5_000).map { MdiIcons.pathFor("tst:$it") }.toSet()
        assertTrue(made.size <= IconSets.MAX_NEW_A_DAY + 1)
        assertSame(MdiIcons.pathFor("tst:4999"), MdiIcons.pathFor("tst:4998"))
        for (odd in listOf("a:b:c", ":a", "a:", "tst:" + "x".repeat(500))) assertTrue(odd, MdiIcons.pathFor(odd).isEmpty)
        // A day later there's room for as many again, up to what is kept in all.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(25))
        settle()
        val all = (made + (5_000 until 9_000).map { MdiIcons.pathFor("tst:$it") }).size
        assertTrue("$all", all in IconSets.MAX_NEW_A_DAY + 2..IconSets.MAX_NAMES + 1)
    }

    @Test fun anotherHomeAssistantStartsOver() {
        file("/set.js", set)
        follow(Page(server(), listOf("/set.js")))
        MdiIcons.pathFor("tst:wide")
        pass(40)
        follow(Page(server()))
        assertTrue("its set may be another", MdiIcons.pathFor("tst:wide").isEmpty)
    }

    /** A card in a hardware layer records itself again, so its layer, and the islands it spills onto, show the icon. */
    @Test fun aCardInALayerShowsTheIconThatComesLater() {
        file("/set.js", set)
        val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "icon" to "tst:wide"))) }
        val dashboard = VitroView(activity, store, 0xFF000000.toInt()).apply { useTestSession() }
        val page = Page(server(), listOf("/set.js"))
        follow(page)
        val tile = JSONObject().put("type", "tile").put("entity", "light.desk")
        val home = JSONObject().put("title", "Home").put("cards", JSONArray().put(tile))
        dashboard.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(home))), null)
        activity.setContentView(dashboard)
        val card = all(dashboard).filterIsInstance<TileCardView>().single()
        val icon = all(card).filterIsInstance<MdiIconView>().first()
        card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        repeat(2) { hardwareFrame(dashboard) }
        val drawn = ArrayList<String>()
        for ((name, view) in listOf("card" to card, "icon" to icon)) view.foreground = Marker { drawn += name }
        repeat(2) { hardwareFrame(dashboard) }
        drawn.clear()
        pass(40)
        hardwareFrame(dashboard)
        assertEquals(setOf("card", "icon"), drawn.toSet())
        assertTrue(page.idle)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private class Marker(val drawn: () -> Unit) : Drawable() {
        override fun draw(canvas: Canvas) = drawn()
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Drawable API") override fun getOpacity() = PixelFormat.TRANSPARENT
    }

    /** Whoever looks up a glyph by a name from a dashboard waits for it too, or an icon that comes later isn't drawn. */
    @Test fun everyViewThatLooksUpAnIconWaitsForIt() {
        val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name != "MdiIcons.kt" }
        val lookup = Regex("""\bpathFor\(([^\n]*)""")
        val ours = Regex("""^(if \([\w.]+\) )?"[\w:-]+"( else "[\w:-]+")?\)|^MdiIcons\.weatherIcon\(""")
        val asks = sources.associate { f -> f.name to f.readText() }
            .filterValues { text -> lookup.findAll(text).any { !ours.containsMatchIn(it.groupValues[1]) } }
        assertEquals("the callers", CALLERS, asks.keys.toSortedSet().toList())
        for ((name, text) in asks) assertTrue("$name: IconSets.await", "IconSets.await(" in text)
        // Its drawable can't wait: the text that shows the span does.
        val spans = File("src/main/java").walkTopDown().filter { it.extension == "kt" && Regex("""(?<!class )\bMdi?Icon(Span|Drawable)\(""").containsMatchIn(it.readText()) }
        assertEquals(listOf("MarkdownRenderer.kt"), spans.map { it.name }.toList())
    }

    @Test fun noIconWalkForAnUnnamedOrUnknownSetEvenOnACacheHit() {
        val view = VitroView(activity, EntityStore().apply { putLocal(EntityState("light.desk", "on", emptyMap())) }, 0)
        file("/set.js", set)
        val page = Page(server(), listOf("/set.js"))
        view.useTestSession(haBase = page.base)
        view.resourcesList = listOf(LovelaceResource("/set.js", "module"))
        view.onWebView = { _, reason -> error(reason.toString()) }
        var walks = 0
        view.viewCache.onIconWalk = { walks++ }
        val dash = views(
            """{"type":"tile","entity":"light.desk"}""",
            """{"type":"tile","entity":"light.desk","icon":"kuf:lamp"}""",
        )
        view.setDashboard(dash, null)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        val first = checkNotNull(view.viewCache[0])
        view.navigateToView("1")
        view.navigateToView("0")
        assertTrue(first === view.viewCache[0])
        assertEquals(0, walks)

        // The same cached config does require a walk once the set is known to be unreadable.
        follow(page)
        MdiIcons.pathFor("kuf:lamp")
        pass(40)
        assertEquals("kuf", IconSets.unread(setOf("kuf:lamp"), page.scripts))
        assertTrue(view.fallbackReason(dash.views[1]) != null)
        assertEquals(1, walks)
    }

    @Test fun customCardWithUnreadableIconSetBecomesAnIslandInsteadOfFallingBackTheWholeView() {
        file("/set.js", set)
        val base = server()
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
            putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den")))
        }
        val mmpScript = LovelaceResource("/hacsfiles/mini-media-player/mini-media-player-bundle.js", "module")
        val setScript = LovelaceResource("/set.js", "module")
        val customView = """{"type": "tile", "entity": "light.desk"}, {"type": "custom:mini-media-player", "entity": "media_player.den", "icon": "kuf:music"}"""
        val otherView = """{"type": "tile", "entity": "light.desk"}"""
        val builtInView = """{"type": "tile", "entity": "light.desk", "icon": "kuf:lamp"}"""
        val stackInCardView = """{"type": "custom:stack-in-card", "cards": [{"type": "tile", "entity": "light.desk", "icon": "kuf:lamp"}]}"""
        val missingScriptView = """{"type": "custom:mushroom-entity-card", "entity": "light.desk", "icon": "kuf:music"}"""
        val dashboard = views(customView, otherView, builtInView, stackInCardView, missingScriptView)

        val view = VitroView(activity, store, 0xFF000000.toInt())
        view.useTestSession(haBase = base)
        view.resourcesList = listOf(setScript, mmpScript)
        val gone = ArrayList<Int>()
        view.onWebView = { v, _ -> gone += v.index }
        val page = Page(base, view.resourcesList.map { it.url })
        follow(page)

        // First open: kuf is not known unreadable yet, so both cards build natively.
        view.setDashboard(dashboard, null)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("first open stays native", emptyList<Int>(), gone)
        assertTrue("first open builds mini-media-player natively",
            all(view).none { it is dev.glassworks.engine.vitro.cards.WebIslandCardView })

        // Background icon search runs and learns kuf is unreadable.
        MdiIcons.pathFor("kuf:music")
        pass(40)
        assertEquals("kuf", IconSets.unread(setOf("kuf:music"), page.scripts))

        // While open, in-place rebuild keeps the view native.
        view.rebuildForTheme()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("in-place rebuild doesn't send view away", emptyList<Int>(), gone)

        assertTrue("the theme rebuild cannot introduce an unbudgeted island",
            all(view).none { it is dev.glassworks.engine.vitro.cards.WebIslandCardView })

        // With mini-media-player's script present, only that custom card becomes an island; the view stays in Vitro.
        assertEquals("view with custom card + script stays in Vitro", null, view.fallbackReason(dashboard.views[0]))
        // Built-in card and custom container holding a built-in card still send the whole view to HA's frontend.
        assertEquals("icons of the set `kuf`, which it can't find or read", view.fallbackReason(dashboard.views[2]))
        assertEquals("icons of the set `kuf`, which it can't find or read", view.fallbackReason(dashboard.views[3]))

        // Navigating away and back rebuilds view 0 with mini-media-player as a WebIslandCardView and tile still native.
        view.navigateToView("1")
        view.navigateToView("0")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("view 0 never handed to HA frontend", emptyList<Int>(), gone)
        val islands = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.WebIslandCardView>()
        assertEquals("only mini-media-player becomes an island", listOf("custom:mini-media-player"), islands.map { it.config.type })
        assertTrue("tile stays native", all(view).any { it is TileCardView })
        assertEquals("metrics count 1 web island", 1, view.lastMetrics?.webIslandCards)
        assertEquals("metrics count 1 native core card", 1, view.lastMetrics?.nativeCoreCards)
        assertTrue("Labs islandCards explains icon set", view.lastMetrics?.islandCards.orEmpty().any { "kuf" in it.why })

        view.rebuildForTheme()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the island stays an island on a theme change", 1, view.lastMetrics?.webIslandCards)

        // Island budget still applies to icon-set islands.
        val prevBudget = view.islandBudget
        try {
            view.islandBudget = 0
            assertTrue("over island budget falls back", view.fallbackReason(dashboard.views[0]) != null)
        } finally {
            view.islandBudget = prevBudget
        }

        // Without the custom card's script in resources, the island can't draw it -> whole view falls back.
        assertEquals("missing script falls back whole view",
            "icons of the set `kuf`, which it can't find or read", view.fallbackReason(dashboard.views[4]))
    }

    @Test fun popUpCustomCardWithUnreadableIconSetBecomesAnIsland() {
        file("/set.js", set)
        val base = server()
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
            putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den")))
        }
        val bubbleScript = LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")
        val mmpScript = LovelaceResource("/hacsfiles/mini-media-player/mini-media-player-bundle.js", "module")
        val setScript = LovelaceResource("/set.js", "module")
        val dash = views(
            """{"type": "tile", "entity": "light.desk"},
               {"type": "vertical-stack", "cards": [
                 {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#media", "name": "Media"},
                 {"type": "custom:mini-media-player", "entity": "media_player.den", "icon": "kuf:music"}
               ]},
               {"type": "vertical-stack", "cards": [
                 {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#tile", "name": "Tile"},
                 {"type": "tile", "entity": "light.desk", "icon": "kuf:lamp"}
               ]},
               {"type": "vertical-stack", "cards": [
                 {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#hdr", "name": "Hdr", "icon": "kuf:lamp"},
                 {"type": "tile", "entity": "light.desk"}
               ]}""",
        )
        val view = VitroView(activity, store, 0xFF000000.toInt())
        view.useTestSession(haBase = base)
        view.resourcesList = listOf(setScript, bubbleScript, mmpScript)
        val page = Page(base, view.resourcesList.map { it.url })
        follow(page)
        MdiIcons.pathFor("kuf:music")
        pass(40)
        assertEquals("kuf", IconSets.unread(setOf("kuf:music"), page.scripts))

        view.setDashboard(dash, null)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("pop-up with custom card + script draws natively", view.popUps.draws(dash.views[0], "/lovelace/0#media"))
        assertFalse("pop-up with built-in card falls back", view.popUps.draws(dash.views[0], "/lovelace/0#tile"))
        assertFalse("pop-up with header unreadable icon falls back", view.popUps.draws(dash.views[0], "/lovelace/0#hdr"))

        // Opening #media renders mini-media-player inside the pop-up as a WebIslandCardView.
        view.popUps.follow(dash.views[0], "/lovelace/0#media")
        shadowOf(Looper.getMainLooper()).idle()
        val popContent = view.popUps.content
        assertTrue("pop-up opened", popContent != null)
        val islands = all(popContent!!).filterIsInstance<dev.glassworks.engine.vitro.cards.WebIslandCardView>()
        assertEquals(listOf("custom:mini-media-player"), islands.map { it.config.type })

        // The missing-set verdict belonged to the old list of resources. The new list has not been searched yet.
        view.resourcesList = listOf(setScript, bubbleScript, mmpScript, LovelaceResource("/added.js", "module"))
        shadowOf(Looper.getMainLooper()).idle()
        val rebuilt = checkNotNull(view.popUps.content)
        assertTrue(rebuilt !== popContent)
        assertTrue(all(rebuilt).none { it is dev.glassworks.engine.vitro.cards.WebIslandCardView })
    }

    @Test fun unreadableIconsChangeIdleEligibilityAndDirectBuildsKeepTheirIsland() {
        file("/set.js", set)
        val base = server()
        val store = EntityStore().apply { putLocal(EntityState("media_player.den", "playing", emptyMap())) }
        val dashboard = views(
            """{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/1"}}""",
            """{"type":"custom:mini-media-player","entity":"media_player.den","icon":"kuf:music"}""",
        )
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        val pages = mutableListOf<RecordingPage>()
        server.ensureStarted()
        try {
            val view = VitroView(activity, store, 0xFF000000.toInt())
            view.useTestSession(
                haBase = base,
                islandServer = server,
                openIslandPage = { RecordingPage(activity).also { pages += it } },
            )
            view.resourcesList = listOf(
                LovelaceResource("/set.js", "module"),
                LovelaceResource("/hacsfiles/mini-media-player/mini-media-player-bundle.js", "module"),
            )
            view.onWebView = { _, _ -> error("The card has an island script") }
            val host = Page(base, view.resourcesList.map { it.url })
            follow(host)
            view.setDashboard(dashboard, null)
            fun eligible() = 1 in view.idlePreparer.rankedCandidates(dashboard)
            assertTrue(eligible())
            MdiIcons.pathFor("kuf:music")
            pass(40)
            assertEquals("kuf", IconSets.unread(setOf("kuf:music"), host.scripts))
            var walks = 0
            view.viewCache.onIconWalk = { walks++ }
            assertFalse(eligible())
            assertFalse(eligible())
            assertEquals(1, walks)

            // A caller building off screen directly must pass the same route the next open will see.
            val target = dashboard.views[1]
            val route = view.iconSetRoute(target, IslandScripts.of(view.resourcesList))
            assertEquals(1, route.islands.size)
            val built = checkNotNull(view.buildView(1, target, view.resolveViewTheme(target), iconWeb = route.islands))
            assertTrue(1 in view.viewCache.preparedViews)
            val page = pages.single()
            view.navigateToView("1")
            assertTrue(built.root === view.viewCache[1])
            assertTrue(page === pages.single())
            assertFalse(page.closed)
        } finally {
            server.stop()
        }
    }

    /** A set nobody can read makes a prepared page's card a web card: the page is built again without it, and opens no page for it. */
    @Test fun aPreparedPageIsBuiltAgainWhenAnIconMakesACardAWebCard() {
        val base = server()
        file("/set.js", set)
        val store = EntityStore()
        store.putLocal(EntityState("media_player.den", "playing", mapOf("media_title" to "Song")))
        val dashboard = LovelaceParser.parseDashboard(
            JSONObject("""{"views":[{"path":"home","cards":[{"type":"markdown","content":"Home"}]},{"path":"room","cards":[
                {"type":"markdown","content":"One"},{"type":"custom:mini-media-player","entity":"media_player.den","icon":"kuf:music"}]}]}"""),
        )
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        val pages = mutableListOf<RecordingPage>()
        server.ensureStarted()
        try {
            val view = VitroView(activity, store, 0xFF000000.toInt())
            view.useTestSession(haBase = base, islandServer = server, openIslandPage = { RecordingPage(activity).also { pages += it } })
            view.resourcesList = listOf(
                LovelaceResource("/set.js", "module"),
                LovelaceResource("/hacsfiles/mini-media-player/mini-media-player-bundle.js", "module"),
            )
            view.onWebView = { _, _ -> error("The card has an island script") }
            view.idlePreparer.memoryInfo = { dev.glassworks.engine.vitro.ui.IdleViewPreparer.MemorySnapshot(1_152L shl 20, 128L shl 20, 4_096L shl 20, false) }
            activity.setContentView(view, android.widget.FrameLayout.LayoutParams(1024, 600))
            view.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1024, 600)
            val host = Page(base, view.resourcesList.map { it.url })
            follow(host)
            view.setDashboard(dashboard, "home")
            pass(10)
            val whole = view.viewCache.getValue(1)
            assertTrue(1 in view.viewCache.preparedViews && view.viewCache.builtIconWeb[1] == null)
            MdiIcons.pathFor("kuf:music")
            pass(40)
            assertEquals("kuf", IconSets.unread(setOf("kuf:music"), host.scripts))
            view.idlePreparer.onUserActivity()
            pass(10)
            assertTrue("prepared again", 1 in view.viewCache.preparedViews && view.viewCache[1] !== whole)
            assertEquals("no page for the card that is a web card now", 0, pages.size)
            val partly = view.viewCache[1]
            view.navigateToView("room")
            pass(5)
            assertSame(partly, view.viewCache[1])
            assertFalse(pages.single().closed)
        } finally {
            server.stop()
        }
    }

    private companion object {
        val CALLERS = listOf("EntityRowView.kt", "LightCard.kt", "MarkdownRenderer.kt", "McgDial.kt", "MdiIconView.kt", "PictureStateBadge.kt")
    }
}
