/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.TodoText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaOversize
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.MediaCell
import dev.glassworks.engine.vitro.panels.MediaClass
import dev.glassworks.engine.vitro.panels.MediaColumns
import dev.glassworks.engine.vitro.panels.MediaFolder
import dev.glassworks.engine.vitro.panels.MediaHeader
import dev.glassworks.engine.vitro.panels.MediaId
import dev.glassworks.engine.vitro.panels.MediaItem
import dev.glassworks.engine.vitro.panels.MediaPanelView
import dev.glassworks.engine.vitro.panels.MediaPicture
import dev.glassworks.engine.vitro.panels.MediaPictures
import dev.glassworks.engine.vitro.panels.MediaPlayerBar
import dev.glassworks.engine.vitro.panels.MediaRest
import dev.glassworks.engine.vitro.panels.MediaRoute
import dev.glassworks.engine.vitro.panels.MediaRow
import dev.glassworks.engine.vitro.panels.NativePanels
import dev.glassworks.engine.vitro.panels.PickedPlayer
import dev.glassworks.engine.vitro.panels.canBrowse
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.ImagePool
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/** HA's media page for one player (#1736), against ha-panel-media-browser of 20260930.5 to 20261230.0. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaPanelTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val originalLocale = HaLocale.current
    private val asked = mutableListOf<Pair<JSONObject, (Boolean, Any?, JSONObject?) -> Unit>>()
    private val moves = mutableListOf<String>()
    private val web = mutableListOf<String>()
    private val services = mutableListOf<String>()
    private val connection = mutableListOf<(Boolean) -> Unit>()
    private val answers = mutableListOf<(Boolean) -> Unit>()
    private val toasts = mutableListOf<String>()
    private var connected = true
    private var epoch = 1L
    private var version = "2027.1.0"
    private var admin = false
    private var stored: String? = null
    private var base = FakeHaServer.BASE
    private lateinit var panel: MediaPanelView

    @Before fun setUp() {
        HaDisplay.reset()
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        store.putLocal(EntityState(PLAYER, "playing", mapOf("friendly_name" to "Kitchen speaker", "supported_features" to EVERYTHING,
            "media_title" to "Song one", "media_artist" to "The Fixtures", "media_content_type" to "music", "media_duration" to 245, "media_position" to 61)))
        store.markSnapshot(emptySet())
    }

    @After fun cleanUp() {
        if (::panel.isInitialized) (panel.parent as? ViewGroup)?.removeView(panel)
        HaDisplay.reset()
        HaLocale.set(originalLocale, notify = false)
    }

    private fun context() = VitroCardContext(
        context = activity, store = store, haBase = base, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { TOKEN },
        haConfig = { JSONObject().put("version", version) }, haUser = { JSONObject().put("is_admin", admin) },
        callService = { domain, service, data, _ -> services += "$domain.$service $data" },
        callServiceThen = { domain, service, data, _, done -> services += "$domain.$service $data"; answers += done },
        callWs = { msg, done -> if (msg.getString("type") == "media_player/browse_media") asked += msg to done else done(true, JSONObject().put("token", "t"), null) },
        navigate = { moves += it }, pageStorage = { JSONObject().apply { stored?.let { put("mediaBrowserPreferredLayout", JSONObject.quote(it)) } } },
        haConnected = { connected }, showToast = { toasts += it.message }, haConnectionEpoch = { epoch }, watchConnection = { connection += it; { connection -= it } },
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun show(route: MediaRoute = MediaRoute(PLAYER), width: Int = 960, height: Int = 480) {
        panel = MediaPanelView(context(), route) { web += it }
        activity.setContentView(FrameLayout(activity).apply { addView(panel) })
        layout(width, height)
    }

    private fun layout(width: Int, height: Int = 480) {
        val d = activity.resources.displayMetrics.density
        // The window lays it out too, and a list whose height changes goes back to where it was.
        panel.layoutParams = FrameLayout.LayoutParams((width * d).roundToInt(), (height * d).roundToInt())
        idle()
        repeat(2) {
            panel.measure(exactly((width * d).roundToInt()), exactly((height * d).roundToInt()))
            panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        }
        idle()
    }

    private fun exactly(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)

    private fun item(title: String, cls: String = "album", play: Boolean = false, expand: Boolean = true, thumbnail: String? = null, id: String = title) =
        JSONObject().put("title", title).put("media_class", cls).put("media_content_type", "kind").put("media_content_id", id)
            .put("can_play", play).put("can_expand", expand).put("thumbnail", thumbnail ?: JSONObject.NULL)

    private fun folder(children: List<JSONObject>, cls: String = "directory", kids: String = "album", play: Boolean = false, title: String = "Library") =
        item(title, cls, play).put("children_media_class", kids).put("children", JSONArray(children)).put("not_shown", 0)

    private fun answer(folder: JSONObject, at: Int = asked.lastIndex, width: Int = 960) {
        asked[at].second(true, folder, null)
        layout(width)
    }

    private fun all(v: View = panel): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun words() = all().filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }.toList()
    private fun click(name: String) {
        all().first { it.isShown && it.contentDescription?.toString() == name }.performClick()
        idle()
    }

    private val list get() = all().filterIsInstance<ListView>().single()

    @Test fun addressesKeepWhatThePlayerCalledItsFolders() {
        val ids = listOf(MediaId("album", "a/b,c d"), MediaId("", "ąö+%/?#"), MediaId("music", "media-source://radio/x"))
        val route = MediaRoute(PLAYER, ids)
        assertEquals("/media-browser/$PLAYER/album%2Ca%2Fb%2Cc%20d/%2C%C4%85%C3%B6%2B%25%2F%3F%23/music%2Cmedia-source%3A%2F%2Fradio%2Fx", route.path)
        assertEquals(route, MediaRoute.parse(route.path))
        assertEquals(route, MediaRoute.parse("http://192.0.2.10:8123" + route.path))
        assertEquals(MediaRoute(PLAYER, ids.dropLast(1)), route.parent)
        assertNull(MediaRoute(PLAYER).parent)
        assertEquals("a plus is itself", "a+b", MediaRoute.parse("/media-browser/$PLAYER/t,a+b")!!.folders.single().id)
        for (other in listOf("/media-browser", "/media-browser/", "/media-browser/browser", "/media-browser/light.lamp", "/media-browser/$PLAYER/",
            "/media-browser/$PLAYER?x=1", "/media-browser/$PLAYER#x", "/media-browser/$PLAYER/nocomma", "/media-browser/$PLAYER/t%2C%FF", "/media-browser/$PLAYER/t%2",
            "/media-browser/$PLAYER/p%2Cmedia-source%3A%2F%2Ftts%2Fcloud", "/media-browser/$PLAYER/%2C__MANUAL_ENTRY__", "/config")) {
            assertNull(other, MediaRoute.parse(other))
        }
        assertNull(NativePanels.frontendReason(route.path, 400f))
    }

    @Test fun onlyPlayersHomeAssistantCanBrowse() {
        fun can(state: String, features: Int) = EntityState(PLAYER, state, mapOf("supported_features" to features)).canBrowse()
        assertTrue(can("idle", 131072))
        assertFalse(can("idle", 131071))
        assertTrue("its page says it's unavailable", can("unavailable", 0))
    }

    @Test fun januaryChangesTheSpaceBetweenRowsOfAlbums() {
        for ((release, step) in listOf("2026.12.4" to 232, "2027.1.0b0" to 242)) {
            version = release
            show(width = 384, height = 810)
            answer(folder(List(8) { item("Album $it", play = true) }), width = 384)
            layout(384, 810)
            val cells = all().filterIsInstance<MediaCell>().filter { it.isShown }.toList()
            assertEquals(release, (step * activity.resources.displayMetrics.density).roundToInt(), top(cells[2], panel) - top(cells[0], panel))
            System.getProperty("vitro.mockupDir")?.let { dir ->
                val image = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
                image.eraseColor(0xff111111.toInt())
                panel.draw(android.graphics.Canvas(image))
                java.io.File(dir, "albums-$release.png").apply { parentFile?.mkdirs() }.outputStream().use {
                    image.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }

    @Test fun theTitleKeepsItsHeightWhenTheThumbnailResizes() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (scale in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = scale
                for (kind in listOf("album", "movie")) {
                    show(width = 384)
                    answer(folder(List(8) { item("Title $it", kind) }, kids = kind), width = 384)
                    for (width in listOf(384, 600, 960)) {
                        layout(width, 850)
                        val cells = all().filterIsInstance<MediaCell>().filter { it.isShown }.toList()
                        val first = cells.first()
                        val next = cells.first { top(it, panel) > top(first, panel) }
                        val gap = top(next, panel) - top(first, panel) - first.height
                        assertEquals("$kind at $width and $scale", 16.5 * scale, gap.toDouble(), 1.5 + scale / 2)
                    }
                }
            }
        } finally {
            metrics.density = original
        }
    }

    @Test fun columnsAreHomeAssistants() {
        version = "2026.12.4"
        // width, portrait: count, cell, step, as lit-virtualizer 2.1.1's grid placed them on HA's page.
        for ((width, portrait, want) in listOf(Triple(960f, false, Triple(5, 173, 238)), Triple(384f, false, Triple(2, 168, 232)),
            Triple(384f, true, Triple(2, 168, 316)), Triple(960f, true, Triple(5, 173, 324)))) {
            val c = MediaColumns(width, portrait, context())
            assertEquals("$width $portrait", want, Triple(c.count, c.cell, c.step))
        }
        assertEquals(1, MediaColumns(120f, false, context()).count)
    }

    @Test fun aClassNobodyKnowsIsADirectory() {
        assertEquals(MediaClass.DIRECTORY, MediaClass.of("audiobook"))
        assertEquals(MediaClass.DIRECTORY, MediaClass.of(null))
        assertEquals("mdi:album", MediaItem.of(item("x", "directory").put("children_media_class", "album")).icon)
        assertEquals("stefan", MediaItem.fold(" Ștefan "))
        assertNull(MediaFolder.of(JSONObject()))
        assertNull(MediaFolder.of(folder(List(MediaFolder.MOST + 1) { item("$it") })))
    }

    @Test fun aFolderOpensByItsAddressAndTheWayBackKeepsIt() {
        show()
        assertEquals("""{"entity_id":"$PLAYER"}""", JSONObject(asked.single().first.toString()).apply { remove("type"); remove("id") }.toString())
        assertTrue(panel.isLoading)
        answer(folder(List(60) { item("Album $it") }))
        assertFalse(panel.isLoading)
        assertTrue("Library" in words())
        list.setSelectionFromTop(5, -30)
        layout(960)
        val before = list.firstVisiblePosition to list.getChildAt(0).top
        assertTrue(before.first > 0)
        val inside = MediaRoute(PLAYER, listOf(MediaId("kind", "Album 25")))
        click("Album 25")
        assertEquals(listOf(inside.path), moves)
        panel.open(inside)
        layout(960)
        assertEquals("kind", asked.last().first.getString("media_content_type"))
        answer(folder(listOf(item("One", "track", play = true, expand = false)), "album", "track", play = true, title = "Album 25"))
        click("Back")
        assertEquals(MediaRoute(PLAYER).path, moves.last())
        panel.open(MediaRoute(PLAYER))
        layout(960)
        assertEquals("nothing is asked again", 2, asked.size)
        assertEquals(before, list.firstVisiblePosition to list.getChildAt(0).top)
    }

    @Test fun anAnswerForAFolderLeftBehindChangesNothing() {
        show()
        panel.open(MediaRoute(PLAYER, listOf(MediaId("kind", "Inside"))))
        layout(960)
        answer(folder(listOf(item("Old")), title = "Root"), at = 0)
        assertTrue(panel.isLoading)
        answer(folder(listOf(item("New")), title = "Inside"))
        assertTrue("New" in words())
        assertFalse("Old" in words())
    }

    @Test fun whatHomeAssistantSaysIsShownAndALostConnectionAsksOnceMore() {
        show()
        asked[0].second(false, null, JSONObject().put("code", "unknown_error").put("message", "The speaker did not answer."))
        layout(960)
        assertTrue("The speaker did not answer." in all().mapNotNull { it.contentDescription?.toString() }.toList() + words())
        assertFalse(panel.isLoading)
        show()
        asked[1].second(false, null, JSONObject().put("code", HaDashboardClient.DISCONNECTED))
        layout(960)
        assertTrue(panel.isLoading)
        epoch++
        connection.toList().forEach { it(true) }
        idle()
        connection.toList().forEach { it(true) }
        idle()
        assertEquals(3, asked.size)
        store.putLocal(EntityState(PLAYER, "unavailable", emptyMap()))
        asked[2].second(false, null, JSONObject().put("code", "entity_not_found").put("message", "Entity not found"))
        layout(960)
        assertTrue(all().any { it.contentDescription == "The selected media player is unavailable." })
        assertTrue(web.isEmpty())
    }

    @Test fun whatThisPageDoesNotDoOpensHomeAssistantsAndSendsNothing() {
        fun handsOff(what: String, route: MediaRoute = MediaRoute(PLAYER), act: () -> Unit) {
            web.clear()
            show(route)
            act()
            idle()
            assertEquals(what, listOf(route.path), web)
        }
        handsOff("text to speech", inside) { answer(folder(listOf(item("Voice", expand = false, id = "media-source://tts/cloud")), "album", "track")); click("Voice") }
        handsOff("another player") { answer(songs); all().filterIsInstance<PickedPlayer>().single().performClick() }
        handsOff("search") { answer(folder(listOf(item("a"))).put("can_search", true)); click("Search Library") }
        handsOff("files") { answer(folder(listOf(item("a"))).put("media_content_id", "media-source://media_source/local/.")); all().first { it.contentDescription == "Manage" }.performClick() }
        handsOff("a folder too large to keep") { answer(folder(List(MediaFolder.MOST + 1) { item("$it") })) }
        handsOff("an answer the socket reads past") { asked.last().second(false, null, JSONObject().put("code", HaOversize.CODE).put("message", "too large")) }
        handsOff("no media folder yet", MediaRoute(PLAYER, listOf(MediaId("", "media-source://media_source/local/.")))) { asked.last().second(false, null, JSONObject().put("message", "Media directory does not exist.")) }
        handsOff("no longer allowed") { answer(songs); panel.accessChanged(false); panel.accessChanged(false) }
        admin = true
        handsOff("collections") { answer(folder(listOf(item("a"))).put("media_content_id", "media-source://collection_image/1")) }
        assertTrue(services.isEmpty())
        // Opening another folder of Mix is this page's.
        web.clear()
        show(inside)
        answer(songs)
        click("Mix")
        assertEquals(inside.child(MediaId("kind", "Mix")).path, moves.last())
        assertTrue(web.isEmpty())
    }

    @Test fun theFilterComesWithTheReleaseAndFindsAccents() {
        val many = folder(List(9) { item("Album $it") } + item("Ștefan"))
        val inside = MediaRoute(PLAYER, listOf(MediaId("kind", "x")))
        fun fields(release: String, route: MediaRoute): Int {
            version = release
            show(route)
            answer(many)
            return all().filterIsInstance<EditText>().count { it.isShown }
        }
        assertEquals(listOf(0, 1, 1, 1), listOf("2026.10.4", "2026.11.0", "2026.12.0", "2027.1.0").map { fields(it, inside) })
        assertEquals(listOf(0, 0, 0, 1), listOf("2026.10.4", "2026.11.0", "2026.12.0", "2027.1.0").map { fields(it, MediaRoute(PLAYER)) })
        val field = all().filterIsInstance<EditText>().single()
        field.setText("STEF")
        layout(960)
        assertEquals(listOf("Ștefan"), all().filterIsInstance<MediaCell>().filter { it.isShown }.map { it.contentDescription.toString() }.toList())
        field.setText("nothing")
        layout(960)
        assertTrue("No items match your filter" in words())
        field.setText("")
        layout(960)
        assertEquals(10, all().filterIsInstance<MediaCell>().count { it.isShown })
        assertEquals("typing asks nothing", 8, asked.size)
    }

    @Test fun theLayoutIsThePagesOwnChoice() {
        val songs = folder(List(3) { item("Song $it", "track", play = true, expand = false) }, "album", "track")
        show()
        answer(songs)
        assertEquals(0, all().filterIsInstance<MediaCell>().count())
        stored = "grid"
        show()
        answer(songs)
        assertEquals(3, all().filterIsInstance<MediaCell>().count { it.isShown })
        stored = "list"
        show()
        answer(folder(listOf(item("a"))))
        assertEquals(1, all().filterIsInstance<MediaRow>().count())
    }

    @Test fun aLongFolderMakesOnlyTheRowsOnScreen() {
        show()
        answer(folder(List(4_000) { item("Album $it") }))
        for (at in 0 until 700 step 50) {
            list.setSelectionFromTop(at, 0)
            layout(960)
            assertTrue("$at", all().filterIsInstance<MediaCell>().count() <= 30)
        }
        assertTrue("Album 3250" in words())
    }

    /** Waits on the main thread until [cond]. */
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    /** Answers with [body], once [hold] lets it. [seen]: each address with the sign-in it came with. */
    private fun picture(type: String, body: ByteArray, hold: CountDownLatch, seen: MutableList<Pair<String, String?>>) = HttpHandler { ex ->
        seen += ex.requestURI.toString() to ex.requestHeaders.getFirst("Authorization")
        hold.await(20, TimeUnit.SECONDS)
        ex.responseHeaders.add("Content-Type", type)
        runCatching { ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
    }

    /** Home Assistant's pictures come from [answer] while [use] runs. */
    private fun pictures(answer: HttpHandler, hold: CountDownLatch, use: (port: Int) -> Unit) {
        val workers = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = workers
            createContext("/", answer)
            start()
        }
        try {
            base = "http://127.0.0.1:${server.address.port}"
            use(server.address.port)
        } finally {
            hold.countDown()
            server.stop(0)
            workers.shutdown()
        }
    }

    /**
     * Two at a time, as large pictures: the pool's third thread stays free for the dashboard's own. None for a row that's gone, the
     * panel's token only for Home Assistant, and those on their way end with the page.
     */
    @Test fun picturesComeTwoAtATimeAndOnlyHomeAssistantGetsTheToken() {
        val hold = CountDownLatch(1)
        val before = VitroCardContext.pendingImageLoads.get() // Another class can leave one behind.
        val seen = CopyOnWriteArrayList<Pair<String, String?>>()
        val png = java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        pictures(picture("image/png", png, hold, seen), hold) { port ->
            show()
            answer(folder(List(10) { item("Album $it", thumbnail = if (it == 1) "http://localhost:$port/cover.png" else "/api/thumb/$it") }))
            awaitMain("the first pictures") { seen.size == MediaPictures.AT_ONCE }
            val large = AtomicInteger()
            val small = AtomicInteger()
            ImagePool.executeLarge { large.incrementAndGet() }
            ImagePool.executor.execute { small.incrementAndGet() }
            awaitMain("a small picture") { small.get() == 1 }
            Thread.sleep(200)
            idle()
            assertEquals("they take the large pictures' places", 0, large.get())
            assertEquals(mapOf("/api/thumb/0" to "Bearer $TOKEN", "/cover.png" to null), seen.toMap())
            assertEquals(2, seen.size)
            panel.open(MediaRoute(PLAYER, listOf(MediaId("kind", "x"))))
            layout(960)
            (panel.parent as ViewGroup).removeView(panel)
            awaitMain("the end of what was on its way") { VitroCardContext.pendingImageLoads.get() <= before && large.get() == 1 }
            assertEquals("nothing for a row that's gone", 2, seen.size)
        }
    }

    /** An SVG only a browser can draw leaves no empty card: its class's icon stands there. */
    @Test fun aPictureVitroCannotDrawGivesWayToTheIcon() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><foreignObject width="10" height="10"/></svg>"""
        val open = CountDownLatch(0)
        pictures(picture("image/svg+xml", svg.toByteArray(), open, CopyOnWriteArrayList()), open) {
            show()
            answer(folder(listOf(item("Album", thumbnail = "/api/cover.svg"))))
            awaitMain("the icon") { all().filterIsInstance<MediaCell>().first().let(::all).any { it is MdiIconView && it.isShown } }
        }
    }

    /** Home Assistant's page goes over to this device. A panel is no player, so the page says so, and goes on when the player is back. */
    @Test fun aPlayerThatIsRemovedLeavesAMessageAndComesBack() {
        val says = "The selected media player is unavailable."
        show()
        answer(folder(listOf(item("Album"))))
        store.markSnapshot(setOf(PLAYER))
        store.applyCompressedEvent(JSONObject().put("r", JSONArray(listOf(PLAYER))))
        layout(960)
        assertTrue(all().any { it.isShown && it.contentDescription == says })
        assertFalse(all().any { it.isShown && it.contentDescription == "Pause" })
        assertFalse("Album" in words())
        assertFalse(panel.isLoading)
        store.putLocal(EntityState(PLAYER, "playing", mapOf("supported_features" to EVERYTHING)))
        layout(960)
        assertEquals(2, asked.size)
        answer(folder(listOf(item("Album"))))
        assertTrue("Album" in words())
        assertFalse(all().any { it.contentDescription == says })
        assertTrue(all().any { it.isShown && it.contentDescription == "Pause" })
        assertTrue(web.isEmpty())
    }

    @Test fun anIntegrationsPictureIsKnownByItsAddress() {
        assertEquals("cast", MediaPictures.brandOf("https://brands.home-assistant.io/_/cast/logo.png"))
        assertEquals("cast", MediaPictures.brandOf("/api/brands/integration/cast/icon.png?token=x"))
        assertNull(MediaPictures.brandOf("/api/image/serve/1"))
        assertNull(MediaPictures.brandOf("https://example.com/api.png"))
    }

    private fun left(v: View, of: View): Int = if (v === of) 0 else v.left + left(v.parent as View, of)
    private fun top(v: View, of: View): Int = if (v === of) 0 else v.top + top(v.parent as View, of)

    /** Every edge within a px of Home Assistant's own boxes, in the page's direction where the page has one. */
    @Test fun rowsCardsAndTheBarStandWhereHomeAssistantsDo() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (scale in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (lang in listOf("en", "he")) {
                metrics.density = scale
                HaLocale.set(FrontendLocale(language = lang), notify = false)
                val rtl = lang == "he"
                fun near(what: String, css: Double, px: Int) = assertEquals("$what $scale $lang", css * scale, px.toDouble(), 1.51)
                show()
                answer(folder(List(7) { item("Album $it", play = true) }))
                val cells = all().filterIsInstance<MediaCell>().filter { it.isShown }.toList()
                near("second card", 205.0, left(cells[1], panel)) // The grid is left to right in any language.
                near("second line", 319.0, top(cells[5], panel))
                near("card", 230.6, cells[0].height)
                near("icon", 67.5, left(all(cells[0]).filterIsInstance<MdiIconView>().single(), panel))
                version = "2027.1.0"
                show(MediaRoute(PLAYER, listOf(MediaId("kind", "x"))))
                answer(folder(List(9) { item("Song $it", "track", play = true, expand = false) }, "album", "track", play = true))
                val rows = all().filterIsInstance<MediaRow>().toList()
                near("header", 56.0 + 182.25 + 10, top(rows[0], panel))
                near("row", 48.0, rows[0].height)
                val icon = all(rows[0]).filterIsInstance<MdiIconView>().single()
                near("play", if (rtl) 960.0 - 48 else 24.0, left(icon, panel))
                val bar = all().filterIsInstance<MediaPlayerBar>().single()
                near("bar", 380.0, top(bar, panel))
                val picked = all().filterIsInstance<PickedPlayer>().single()
                if (rtl) near("picker", 188.0, picked.right) else near("picker", 772.0, picked.left)
                assertTrue(all().filterIsInstance<MediaHeader>().single().height > 0)
            }
        } finally {
            metrics.density = original
        }
    }

    /** `.grid.not-shown` is a flex row: a line that fits stands at the page's side, and only wrapped lines are centered. */
    @Test fun theLineOfWhatIsHiddenStartsAtThePagesSide() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (scale in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (lang in listOf("en", "he")) {
                metrics.density = scale
                HaLocale.set(FrontendLocale(language = lang), notify = false)
                fun line(width: Int): TextView {
                    show(width = width)
                    answer(folder(listOf(item("a"))).put("not_shown", 3), width = width)
                    val said = MediaRest.notShown(3)
                    return all().filterIsInstance<TextView>().single { it.text.toString() == said }
                }
                val fits = line(960)
                val where = "$scale $lang"
                assertTrue(where, fits.width < 700 * scale)
                if (lang == "he") assertEquals(where, panel.width, left(fits, panel) + fits.width) else assertEquals(where, 0, left(fits, panel))
                assertEquals(where, 1, fits.lineCount)
                val wraps = line(200)
                assertTrue(where, wraps.lineCount > 1)
                assertEquals(where, panel.width, wraps.width)
            }
        } finally {
            metrics.density = original
        }
    }

    /** `-webkit-line-clamp` puts its "…" after the words of its last line, with no letters of the word that wrapped. */
    @Test fun aLongTitleIsCutAfterTheWordsOfItsLastLine() {
        val name = "Morning mix with a title too long for its card"
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (scale in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = scale
                show(MediaRoute(PLAYER, listOf(MediaId("kind", "x"))), 480, 1280)
                asked.last().second(true, folder(listOf(item("Song", "track")), "playlist", "track", play = true, title = name).put("thumbnail", "/api/image/serve/1"), null)
                layout(480, 1280)
                val title = all().filterIsInstance<TodoText>().single { it.isShown }
                val lines = title.layout.text.toString()
                assertTrue("$scale $lines", title.isCut && title.lineCount == 2 && lines.endsWith("…"))
                val kept = lines.removeSuffix("…")
                assertTrue("$scale $lines", name.startsWith(kept) && name[kept.length] == ' ')
                assertEquals("read whole", name, title.contentDescription)
            }
        } finally {
            metrics.density = original
        }
    }

    @Test fun thePlayersBarHasHomeAssistantsControlsAndSendsThemOnce() {
        show()
        answer(folder(listOf(item("a"))))
        for (name in listOf("Pause", "Next track", "Volume")) assertTrue(name, all().any { it.isShown && it.contentDescription == name })
        click("Pause")
        assertEquals(listOf("""media_player.media_pause {"entity_id":"$PLAYER"}"""), services)
        layout(400, 800)
        assertFalse("a narrow bar has one button", all().any { it.isShown && it.contentDescription == "Next track" })
        assertTrue(all().any { it.isShown && it.contentDescription == "Pause" })
        store.putLocal(EntityState(PLAYER, "off", mapOf("supported_features" to EVERYTHING)))
        layout(400, 800)
        assertFalse(all().any { it.isShown && it.contentDescription == "Pause" })
        assertTrue("Nothing playing" in words())
    }

    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        layout(960)
    }

    private fun bar() = all().filterIsInstance<MediaPlayerBar>().single()
    private fun inBar() = all(bar()).filter { it !== bar() && it.isShown }.toList()
    private fun sent(id: String, type: String = "kind") =
        "media_player.play_media " + JSONObject().put("entity_id", PLAYER).put("media_content_id", id).put("media_content_type", type)

    private val songs get() = folder(listOf(item("Song", "track", play = true, expand = false), item("Mix", "playlist", play = true)), "album", "track", play = true, title = "Album")
    private val inside = MediaRoute(PLAYER, listOf(MediaId("kind", "x")))

    /** `play_media` with the item's id and type, to the player the page was opened for, once for each tap. */
    @Test fun aTapPlaysOnceOnThePlayerItCameWith() {
        for ((name, id) in listOf("Song" to "Song", "Play media" to "Mix", "Play" to "Album")) {
            services.clear()
            show(inside)
            answer(songs)
            click(name)
            click(name)
            assertEquals(name, listOf(sent(id)), services)
            answers.last()(true)
            idle()
            // Its state is there at once, and the second tap of a double tap still isn't another song.
            store.putLocal(EntityState(PLAYER, "playing", mapOf("supported_features" to EVERYTHING, "media_title" to name)))
            idle()
            click(name)
            assertEquals(name, 1, services.size)
            pass(600)
            click(name)
            assertEquals("a tap of its own", 2, services.size)
        }
        assertTrue(web.isEmpty() && moves.isEmpty() && toasts.isEmpty())
    }

    /** ha-bar-media-player's `_newMediaExpected`: an empty bar, a spinner after 500 ms, and the player again after 2 s at most. */
    @Test fun theBarIsEmptyUntilThePlayerChanges() {
        show(inside)
        answer(songs)
        fun pause() = inBar().any { it.contentDescription == "Pause" }
        fun again(expected: Boolean, why: String) = assertEquals(why, expected, pause() && inBar().any { it is PickedPlayer })
        again(true, "before")
        click("Song")
        layout(960)
        assertEquals("nothing at first", emptyList<View>(), inBar())
        val high = bar().height
        // A layout moves the clock on by a frame or two.
        pass(400)
        assertEquals(emptyList<View>(), inBar())
        pass(150)
        val spinner = inBar().single() as HaSpinner
        assertEquals("in the middle of the whole bar", panel.width / 2.0, left(spinner, panel) + spinner.width / 2.0, 1.0)
        assertEquals(high, bar().height)
        answers.last()(true)
        idle()
        assertEquals("Home Assistant took it, the player hasn't changed yet", 1, inBar().size)
        store.putLocal(EntityState(PLAYER, "playing", mapOf("supported_features" to EVERYTHING, "media_title" to "Song")))
        pass(0)
        again(true, "the player changed")
        assertTrue("Song" in all(bar()).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList())
        click("Song")
        pass(1900)
        again(false, "still waiting")
        pass(150)
        again(true, "no longer than 2 s")
    }

    /** Refused: the player is back at once, and nothing is sent again. A late refusal doesn't end the next one's wait. */
    @Test fun aRefusalEndsTheWaitAndIsNotTriedAgain() {
        show(inside)
        answer(songs)
        click("Song")
        answers.last()(false)
        pass(0)
        assertTrue(inBar().any { it.contentDescription == "Pause" })
        pass(5000)
        connection.toList().forEach { it(true) }
        idle()
        assertEquals(1, services.size)
        click("Song")
        pass(2500)
        click("Song")
        assertEquals(3, services.size)
        answers[1](false)
        layout(960)
        assertEquals(emptyList<View>(), inBar())
    }

    @Test fun withoutAConnectionATapSaysSoAndIsNotKept() {
        show(inside)
        answer(songs)
        connected = false
        click("Song")
        assertEquals(listOf("Connection lost. Reconnecting…"), toasts)
        assertTrue(inBar().any { it.contentDescription == "Pause" })
        connected = true
        epoch++
        connection.toList().forEach { it(true) }
        pass(5000)
        assertTrue("$services", services.isEmpty())
        click("Song")
        assertEquals(listOf(sent("Song")), services)
    }

    /** The half second of a double tap goes on while the panel sleeps: the tap that comes after is a new one. */
    @Test fun aTapAfterASleepIsNotTheSecondOfADoubleTap() {
        show(inside)
        answer(songs)
        click("Song")
        store.putLocal(EntityState(PLAYER, "playing", mapOf("supported_features" to EVERYTHING)))
        idle()
        click("Song")
        assertEquals("a double tap", 1, services.size)
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(5))
        click("Song")
        assertEquals(2, services.size)
    }

    /** A refusal that comes once Home Assistant's page takes over changes nothing here. */
    @Test fun aRefusalAfterThePageIsLeftDoesNothing() {
        show(inside)
        answer(songs)
        click("Song")
        layout(960)
        panel.accessChanged(false)
        answers.last()(false)
        layout(960)
        assertEquals(emptyList<View>(), inBar())
        assertEquals(1, web.size)
    }

    /** Leaving while it waits: nothing more is sent, and nothing runs on. */
    @Test fun leavingWhileItWaitsSendsNothingMore() {
        show(inside)
        answer(songs)
        click("Song")
        val root = panel.parent as ViewGroup
        root.removeView(panel)
        answers.last()(false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(1, services.size)
        assertTrue(web.isEmpty())
        root.addView(panel)
        layout(960)
        assertTrue("the player is there when the page comes back", inBar().any { it.contentDescription == "Pause" })
    }

    @Test fun noReleaseShowsStopBesidePause() {
        for (release in listOf("2026.10.4", "2026.12.0", "2027.1.0")) {
            version = release
            show()
            answer(folder(listOf(item("a"))))
            val names = all().filterIsInstance<MediaPlayerBar>().single().let(::all).filter { it.isShown }.mapNotNull { it.contentDescription?.toString() }.toList()
            assertTrue("$release $names", "Pause" in names && "Stop" !in names)
        }
    }

    @Test fun theFilterRunsLeftToRightInAnyLanguage() {
        for (lang in listOf("en", "he")) {
            HaLocale.set(FrontendLocale(language = lang), notify = false)
            show()
            answer(folder(List(10) { item("Album $it") }))
            val input = all().filterIsInstance<EditText>().single()
            assertTrue(lang, (input.parent as ViewGroup).getChildAt(0).left < input.left)
        }
    }

    /** An open popup's content, laid out over the whole window. */
    private fun popup(): View = shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow.contentView.also {
        val root = panel.rootView
        repeat(2) { _ ->
            it.measure(exactly(root.width), exactly(root.height))
            it.layout(0, 0, root.width, root.height)
            idle()
        }
    }

    @Test fun theVolumeStandsOverItsButtonAndSendsOnRelease() {
        show()
        answer(folder(listOf(item("a"))))
        val button = all().first { it.isShown && it.contentDescription == "Volume" }
        click("Volume")
        val menu = popup() as HaDropdown
        val d = activity.resources.displayMetrics.density
        assertEquals(220 * d, menu.surface.width.toFloat(), 1.5f)
        assertEquals(36 * d, menu.surface.height.toFloat(), 1.5f)
        val at = IntArray(2).also(button::getLocationOnScreen)
        assertEquals(at[0] + button.width / 2f, menu.surface.left + menu.surface.width / 2f, 1.5f)
        val slider = all(menu).filterIsInstance<SeekBar>().single()
        slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        assertEquals(listOf("""media_player.volume_set {"entity_id":"$PLAYER","volume_level":0.02}"""), services)
    }

    /** Somebody turns it up elsewhere while the slider is open: the next step goes on from there. */
    @Test fun theOpenVolumeFollowsThePlayer() {
        fun volume(level: Double) {
            store.putLocal(EntityState(PLAYER, "playing", mapOf("supported_features" to EVERYTHING, "volume_level" to level)))
            idle()
        }
        fun louder() = all(popup()).filterIsInstance<SeekBar>().single().performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        fun sent() = services.map { JSONObject(it.substringAfter(' ')).getDouble("volume_level") }
        show()
        answer(folder(listOf(item("a"))))
        volume(.5)
        click("Volume")
        popup()
        volume(.8)
        louder()
        assertEquals(listOf(.82), sent())
        shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow.dismiss()
        volume(.3)
        click("Volume")
        volume(.4)
        louder()
        assertEquals("the one open now", listOf(.82, .42), sent())
    }

    /** A narrow page has Play on the picture and square corners, a wide one the wide button and round ones: also after a turn. */
    @Test fun aHeaderThatWasNarrowIsWholeWhenItIsWide() {
        show(inside)
        asked.last().second(true, folder(listOf(item("Song", "track", play = true, expand = false)), "album", "track", play = true).put("thumbnail", "/api/cover"), null)
        fun check(width: Int, wide: Boolean) {
            layout(width, 800)
            val header = all().filterIsInstance<MediaHeader>().single()
            val plays = all(header).filter { it.isShown && it.contentDescription?.toString() == "Play" }.toList()
            assertEquals("$width", 1, plays.size)
            assertEquals("$width", wide, plays.single().width > 300 * activity.resources.displayMetrics.density)
            assertEquals("$width", if (wide) 2f else 0f, all(header).filterIsInstance<MediaPicture>().single().corners)
        }
        check(960, true)
        check(400, false)
        check(960, true)
        check(400, false)
    }

    /** The page is left while the song's picture is on its way, and comes back. */
    @Test fun theBarsPictureIsAskedForAgainWhenThePageComesBack() {
        val hold = CountDownLatch(1)
        val before = VitroCardContext.pendingImageLoads.get()
        val seen = CopyOnWriteArrayList<Pair<String, String?>>()
        val png = java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        pictures(picture("image/png", png, hold, seen), hold) {
            store.putLocal(EntityState(PLAYER, "playing", mapOf("supported_features" to EVERYTHING, "media_title" to "Song one", "entity_picture" to "/api/art/${System.nanoTime()}")))
            show()
            answer(folder(listOf(item("a"))))
            fun art() = all(bar()).filterIsInstance<ImageView>().any { it.isShown && it.drawable != null }
            awaitMain("the request") { seen.size == 1 }
            val root = panel.parent as ViewGroup
            root.removeView(panel)
            hold.countDown()
            awaitMain("its end") { VitroCardContext.pendingImageLoads.get() <= before }
            assertFalse(art())
            root.addView(panel)
            layout(960)
            awaitMain("the picture") { layout(960); art() }
        }
    }

    @Test fun theLayoutMenuRunsWithThePageAndKeepsTheChoice() {
        for (lang in listOf("en", "he")) {
            HaLocale.set(FrontendLocale(language = lang), notify = false)
            show()
            answer(folder(List(3) { item("Album $it") }))
            click(HaText.ui("ui.common.menu"))
            val row = all(popup()).filterIsInstance<ViewGroup>().first { it.childCount == 2 && it.getChildAt(0) is MdiIconView }
            assertEquals(lang, lang == "he", row.getChildAt(0).left > row.getChildAt(1).left)
            all(popup()).first { it.contentDescription == HaText.ui("ui.components.media-browser.list") }.performClick()
            layout(960)
            assertEquals(3, all().filterIsInstance<MediaRow>().count())
        }
    }

    @Test fun nothingListensOnceItIsGone() {
        val before = store.listenerCount(PLAYER)
        show()
        answer(folder(listOf(item("a", thumbnail = "/api/thumb/1"))))
        assertTrue(all().filterIsInstance<MediaPicture>().any())
        (panel.parent as ViewGroup).removeView(panel)
        idle()
        assertEquals(before, store.listenerCount(PLAYER))
        assertTrue(connection.isEmpty())
    }

    private companion object {
        const val PLAYER = "media_player.kitchen"
        const val TOKEN = "secret"
        const val EVERYTHING = 1 or 2 or 4 or 8 or 16 or 32 or 128 or 256 or 512 or 4096 or 16384 or 32768 or 131072 or 262144
    }
}
