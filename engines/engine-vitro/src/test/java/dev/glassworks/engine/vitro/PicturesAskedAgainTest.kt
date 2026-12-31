/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MushroomPersonCardView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.RoundedCoverDrawable
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.LoadedPicture
import dev.glassworks.engine.vitro.ui.PictureAsk
import dev.glassworks.engine.vitro.ui.PicturesAgain
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** A picture that couldn't be fetched comes later, with no change of its entity: once the connection or its view is back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class PicturesAskedAgainTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val connection = ArrayList<(Boolean) -> Unit>()
    private lateinit var renderTemplate: (String) -> Unit
    private var epoch = 1L
    private var up = true
    private val pending = VitroCardContext.pendingImageLoads.get()

    /** What the server says: 0 for a connection it cuts, -1 for half a picture, else the status. */
    @Volatile private var answer = 200
    private val asked = CopyOnWriteArrayList<String>()
    private val currentProxyRequests = CopyOnWriteArrayList<Boolean>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        createContext("/") { ex ->
            asked += ex.requestURI.path
            if (ex.requestURI.path == "/api/image_proxy/image.entry") {
                currentProxyRequests += ex.requestURI.rawQuery.orEmpty().startsWith("token=fixture3&")
            }
            if (answer == 200) {
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.write(png)
            } else if (answer == -1) {
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.write(png, 0, png.size / 2)
                ex.responseBody.flush()
            } else if (answer != 0) ex.sendResponseHeaders(answer, -1)
            ex.close()
        }
        start()
    }

    @After fun stopServer() {
        HaDisplay.reset()
        server.stop(0)
    }

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = "http://127.0.0.1:${server.address.port}", store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, render -> renderTemplate = render; {} },
            haConnectionEpoch = { epoch }, haConnected = { up },
            callWs = { msg, done -> done(true, JSONObject().put("url", "/local/" + msg.getString("media_content_id").substringAfterLast('/')), null) },
            watchConnection = { heard -> connection += heard; { connection -= heard } },
        )
    }

    private class Case(val name: String, val config: String, val build: (VitroCardContext, CardConfig) -> View)

    private val cases = listOf(
        Case("button-card", """{"type": "custom:button-card", "entity": "person.a", "show_entity_picture": true}""", ::CustomButtonCardView),
        Case("tile", """{"type": "tile", "entity": "person.a", "show_entity_picture": true}""", ::TileCardView),
        Case("mushroom person", """{"type": "custom:mushroom-person-card", "entity": "person.a", "icon_type": "entity-picture"}""", ::MushroomPersonCardView),
        Case("picture", """{"type": "picture", "image": "/local/PIC.png"}""", ::PictureCardView),
        Case("media source", """{"type": "picture", "image": "media-source://media_source/local/PIC.png"}""", ::PictureCardView),
        Case("mushroom template", """{"type": "custom:mushroom-template-card", "primary": "A", "icon": "mdi:account", "picture": "/local/PIC.png"}""", ::TileCardView),
        Case("bubble button", """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "person.a"}""", ::BubbleCardView),
        Case("entities row", """{"type": "entities", "entities": ["person.a"]}""") { c, config -> EntitiesCardView(c, config) },
        Case("area", """{"type": "area", "area": "PIC", "display_type": "picture"}""", ::AreaCardView),
        Case("media control", """{"type": "media-control", "entity": "media_player.a"}""", ::MediaControlCardView),
    )

    private fun settle() {
        val main = shadowOf(Looper.getMainLooper())
        val until = System.nanoTime() + 10_000_000_000L
        do {
            main.idle()
            Thread.sleep(5)
        } while (VitroCardContext.pendingImageLoads.get() > pending && System.nanoTime() < until)
        main.idle()
    }

    /** [case]'s card on the page, its picture at /local/<[pic]>.png, in a frame that is its view. */
    private fun show(case: Case, pic: String, hidden: Boolean = false): FrameLayout {
        for (id in listOf("person.a", "media_player.a")) {
            store.putLocal(EntityState(id, if (id == "person.a") "home" else "playing", mapOf("friendly_name" to "A", "entity_picture" to "/local/$pic.png", "media_title" to "Song")))
        }
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", pic).put("name", "A").put("picture", "/local/$pic.png")))
        val card = case.build(ctx, LovelaceParser.parseCard(JSONObject(case.config.replace("PIC", pic))))
        val view = FrameLayout(activity).apply { addView(card, ViewGroup.LayoutParams(300, 200)); if (hidden) visibility = View.GONE }
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        settle()
        return view
    }

    private fun disconnect() {
        up = false
        connection.toList().forEach { it(false) }
        settle()
    }

    private fun reconnect() {
        up = true
        epoch++
        connection.toList().forEach { it(true) }
        settle()
    }

    /** Whether [view] shows a picture somewhere. */
    private fun hasPicture(view: View): Boolean = when (view) {
        is ImageView -> view.isShown && (view.drawable is BitmapDrawable || view.drawable is RoundedCoverDrawable)
        is ViewGroup -> (0 until view.childCount).any { hasPicture(view.getChildAt(it)) }
        else -> false
    }

    private fun times(pic: String) = asked.count { it == "/local/$pic.png" }

    /** Which cards don't ask, all at once. */
    private fun assertAll(want: Int, what: String = "", got: Map<String, Int>) = assertEquals(what, cases.associate { it.name to want }, got)

    @Test fun aPictureThatFailedWithoutAConnectionComesWhenItsBack() {
        assertAll(1, got = cases.withIndex().associate { (i, case) ->
            answer = 0
            show(case, "gone$i")
            val before = times("gone$i")
            assertTrue("${case.name} asked at first", before > 0) // Android repeats a request that's cut off by itself.
            answer = 200
            reconnect()
            case.name to times("gone$i") - before
        })
    }

    @Test fun aPictureWhoseViewLeftBeforeItShowedComesWhenItsBack() {
        assertAll(1, got = cases.withIndex().associate { (i, case) ->
            val view = show(case, "left$i", hidden = true)
            assertEquals("${case.name}: a hidden card asks for nothing", 0, times("left$i"))
            val page = view.parent as ViewGroup
            page.removeView(view)
            settle()
            view.visibility = View.VISIBLE
            page.addView(view)
            settle()
            case.name to times("left$i")
        })
    }

    @Test fun aPictureThatWaitsForItsViewComesWhenItShows() {
        assertAll(1, got = cases.withIndex().associate { (i, case) ->
            val view = show(case, "late$i", hidden = true)
            view.visibility = View.VISIBLE
            settle()
            case.name to times("late$i")
        })
    }

    /** A server's own answer isn't asked for again. */
    @Test fun aMissingPictureIsntAskedForAgain() {
        assertAll(0, got = cases.withIndex().associate { (i, case) ->
            answer = 404
            show(case, "missing$i")
            val before = times("missing$i")
            assertEquals("${case.name} asked at first", 1, before)
            reconnect()
            case.name to times("missing$i") - before
        })
    }

    /** A button-card drawn again asks no more than the browser does with an unchanged `src`, nor does a template card as time goes by. */
    @Test fun aMissingPictureIsAskedForOnceHoweverOftenTheCardIsDrawn() {
        val behind = Case("button-card behind", """{"type": "custom:button-card", "entity": "person.a", "styles": {"card": [{"background": "url(/local/PIC.png)"}]}}""", ::CustomButtonCardView)
        for (case in cases.filter { it.name in listOf("button-card", "mushroom template") } + behind) {
            val name = case.name
            val pic = "gone-$name".replace(' ', '-')
            answer = 404
            val card = show(case, pic).getChildAt(0)
            for ((i, state) in listOf("away", "home", "away", "home", "away").withIndex()) {
                card.layoutParams = card.layoutParams.apply { width = 310 + 50 * i }
                store.putLocal(EntityState("person.a", state, mapOf("friendly_name" to "A", "entity_picture" to "/local/$pic.png")))
                settle()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
                settle()
            }
            assertEquals(name, 1, times(pic))
        }
    }

    /** A proxy's 503 while Home Assistant restarts and half a picture are no answer either. */
    @Test fun aProxysErrorAndHalfAPictureCountAsNoAnswer() {
        for (none in listOf(503, -1)) assertAll(1, "answer $none", got = cases.withIndex().associate { (i, case) ->
            answer = none
            show(case, "none$none-$i")
            val before = times("none$none-$i")
            answer = 200
            reconnect()
            case.name to times("none$none-$i") - before
        })
        assertEquals("nothing listens once every picture is there", 0, connection.size)
    }

    /** The cards that forget an address once it failed show the picture too, and those built during the outage ask as well. */
    @Test fun thePictureIsShownWhenItComes() {
        for ((i, case) in cases.filter { it.name in listOf("tile", "mushroom person", "mushroom template", "button-card", "bubble button", "area") }.withIndex()) {
            answer = 0
            val first = show(case, "shown$i")
            assertFalse("${case.name}: no picture yet", hasPicture(first))
            disconnect()
            val second = show(case, "shown$i")
            answer = 200
            reconnect()
            assertTrue("${case.name}: the picture shows", hasPicture(second))
        }
    }

    /** The failing answer comes after the view has left: it asks when it's back, and never while it's away. */
    @Test fun aViewThatLeftAsksWhenItsBackAndLeavesNothingBehind() {
        answer = 0
        val view = show(cases[1], "away")
        val before = times("away")
        val page = view.parent as ViewGroup
        page.removeView(view)
        settle()
        assertEquals("a view that's away listens to nothing", 0, connection.size)
        answer = 200
        reconnect()
        assertEquals("nothing is asked for a view that's away", before, times("away"))
        page.addView(view)
        settle()
        assertEquals(before + 1, times("away"))
        assertTrue(hasPicture(view))
    }

    /** An old song's artwork never replaces the new one's, whichever comes last. */
    @Test fun anAddressThatChangedMeanwhileIsNeverShown() {
        answer = 0
        val asks = ArrayList<Pair<String, (LoadedPicture) -> Unit>>()
        val again = PicturesAgain(ctx.session)
        var wanted = "old"
        var shown: String? = null
        val view = FrameLayout(activity).also { activity.setContentView(it) }
        for (url in listOf("old", "new")) PictureAsk(url, view, again, ctx.main, { asks += url to it }, { if (it != null && url == wanted) shown = url }).start()
        shadowOf(Looper.getMainLooper()).idle()
        asks.toList().also { asks.clear() }.forEach { it.second(LoadedPicture(null, answered = false)) }
        wanted = "new"
        reconnect()
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        for ((_, done) in asks.sortedBy { it.first }.toList()) done(LoadedPicture(bitmap)) // "new" first, "old" last.
        assertEquals("new", shown)
    }

    /** Home Assistant restarted: the old address is refused for its token, and the state brings the new one. */
    @Test fun anAddressWithANewTokenComesWithTheState() {
        for ((i, case) in cases.filter { it.name in listOf("tile", "mushroom person", "button-card", "bubble button") }.withIndex()) {
            answer = 0
            val view = show(case, "token$i-old")
            answer = 401
            reconnect()
            assertFalse("${case.name}: refused", hasPicture(view))
            answer = 200
            store.putLocal(EntityState("person.a", "home", mapOf("friendly_name" to "A", "entity_picture" to "/local/token$i-new.png")))
            settle()
            assertEquals("${case.name} asks for the new address", 1, times("token$i-new"))
            assertTrue("${case.name}: the new picture shows", hasPicture(view))
        }
    }

    /** Signed in again, or moved to another Home Assistant: nothing that waited is asked for. */
    @Test fun aSignInChangeEndsTheWait() {
        answer = 0
        for ((i, case) in cases.withIndex()) {
            show(case, "signed$i")
            val before = times("signed$i")
            VitroImageCache.clear()
            answer = 200
            val view = View(activity)
            val fetched = ArrayList<(LoadedPicture) -> Unit>()
            (activity.findViewById<ViewGroup>(android.R.id.content)).addView(view)
            PictureAsk("x$i", view, ctx.session.picturesAgain, ctx.main, { fetched += it }, {}).start()
            settle()
            fetched.single()(LoadedPicture(null, answered = false))
            VitroImageCache.clear()
            reconnect()
            assertEquals("${case.name}: not asked again after the change", 1, fetched.size)
            assertTrue(times("signed$i") <= before + 1)
            answer = 0
        }
    }

    /** Thirty pictures after a reconnect: those on screen first, never more than three under way. */
    @Test fun manyPicturesAreAskedForThreeAtATime() {
        val page = FrameLayout(activity).also { activity.setContentView(it) }
        val under = ArrayList<Pair<Int, (LoadedPicture) -> Unit>>()
        val views = List(30) { View(activity).apply { page.addView(this) } }
        views.forEachIndexed { i, v -> PictureAsk("many$i", v, ctx.session.picturesAgain, ctx.main, { under += i to it }, {}).start() }
        settle()
        under.toList().also { under.clear() }.forEach { it.second(LoadedPicture(null, answered = false)) }
        for (i in 0 until 10) views[i].visibility = View.GONE
        reconnect()
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val order = ArrayList<Int>()
        while (under.isNotEmpty()) {
            assertTrue("${under.size} under way", under.size <= 3)
            val (i, done) = under.removeAt(0)
            order += i
            done(LoadedPicture(bitmap))
        }
        assertEquals("the shown ones, in order; the hidden ones wait until they show", (10 until 30).toList(), order)
        assertEquals(0, connection.size)
        views[0].visibility = View.VISIBLE
        page.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(listOf(0), under.map { it.first })
    }

    /** Home Assistant is there, but a proxy lost the pictures' route: a card that never asks by itself gets its picture too. */
    @Test fun aPictureComesWithNoReconnectToo() {
        // In steps, so that an answer comes when it would, not after the whole wait.
        fun wait(minutes: Int, seconds: Int = 0) = repeat((minutes * 60 + seconds) / 10) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10)); settle() }
        for (name in listOf("picture", "media control", "media source", "button-card", "mushroom template")) {
            val pic = "route-$name".replace(' ', '-')
            answer = 503
            val view = show(cases.first { it.name == name }, pic)
            val first = times(pic)
            wait(1, 50)
            assertEquals("$name: not before two minutes", first, times(pic))
            wait(0, 20)
            assertEquals("$name: once", first + 1, times(pic))
            wait(9, 40)
            assertEquals("$name: then not before ten more", first + 1, times(pic))
            answer = 200
            wait(0, 20)
            assertEquals("$name: once more", first + 2, times(pic))
            assertTrue("$name listens to nothing once it's there", connection.isEmpty())
            wait(30)
            assertEquals("$name: and never again", first + 2, times(pic))
            (view.parent as ViewGroup).removeView(view)
        }
    }

    @Test fun aHiddenThumbnailOnlyRequestsTheLatestAddressOnReturn() {
        val template = Case("template", """{"type":"custom:mushroom-template-card","icon":"mdi:account","picture":"{{ states('sensor.picture') }}"}""", ::TileCardView)
        val tab = show(template, "unused")
        renderTemplate("/local/previous.png")
        settle()
        assertTrue(hasPicture(tab))
        asked.clear()
        tab.visibility = View.GONE
        repeat(64) { renderTemplate("/local/hidden$it.png") }
        settle()
        assertEquals(0, asked.size)
        tab.visibility = View.VISIBLE
        tab.viewTreeObserver.dispatchOnPreDraw()
        assertFalse("no frame of the previous picture", hasPicture(tab))
        settle()
        assertEquals(listOf("/local/hidden63.png"), asked.toList())
        assertTrue(hasPicture(tab))
    }

    @Test fun anIdleRoomFetchesOnlyTheLatestTilePortraitOnFirstOpen() {
        val main = shadowOf(Looper.getMainLooper())
        fun portrait(name: String) {
            store.putLocal(EntityState("person.a", "home", mapOf("entity_picture" to "/local/$name.png")))
            main.idle()
        }
        portrait("initial")
        val owner = VitroView(activity, store, Color.BLACK).apply {
            useTestSession(ctx.session)
            resourcesList = emptyList()
            idlePreparer.runWarmup = { it() }
            idlePreparer.memoryInfo = {
                IdleViewPreparer.MemorySnapshot(512L shl 20, 64L shl 20, 2_048L shl 20, false)
            }
        }
        val tile = cases.single { it.name == "tile" }.config
        val page = JSONObject("""{"views":[
            {"path":"home","cards":[{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/room"}}]},
            {"path":"room","subview":true,"cards":[$tile]}
        ]}""")
        activity.setContentView(owner, FrameLayout.LayoutParams(640, 480))
        owner.setDashboard(LovelaceParser.parseDashboard(page), "home")
        main.idleFor(Duration.ofSeconds(4))
        val room = owner.viewCache.getValue(1)
        assertTrue(1 in owner.viewCache.preparedViews && 1 !in owner.viewCache.unfinished)
        repeat(8) { portrait("hidden$it") }
        settle()
        assertTrue(asked.isEmpty())
        owner.navigateToView("room")
        assertTrue(room === owner.viewCache[1])
        room.viewTreeObserver.dispatchOnPreDraw()
        settle()
        assertEquals(listOf("/local/hidden7.png"), asked.toList())
        assertTrue(hasPicture(room))
    }

    @Test fun theLatestCachedThumbnailIsThereOnTheFirstVisibleFrame() {
        val view = View(activity).also { activity.setContentView(it) }
        settle()
        val picture = SmallPicture(ctx, view) { 48 to 48 }
        for (url in listOf("/local/warm.png", "media-source://media_source/local/warm-media.png")) {
            var cached: Bitmap? = null
            picture.load(url) { cached = it }
            settle()
            assertTrue(cached != null)
            asked.clear()
            val shown = mutableListOf<Bitmap?>()
            view.visibility = View.GONE
            picture.load("/local/obsolete.png") { shown += it }
            picture.load(url) { shown += it }
            view.visibility = View.VISIBLE
            view.viewTreeObserver.dispatchOnPreDraw()
            assertEquals(listOf(cached), shown)
            settle()
            assertEquals(0, asked.size)
            assertEquals(1, shown.size)
        }
    }

    @Test fun aHiddenPlayerKeepsOnlyItsLatestArtworkAndItsOwnPlaceholder() {
        val view = show(cases.first { it.name == "media control" }, "initial", hidden = true)
        val main = shadowOf(Looper.getMainLooper())
        repeat(32) {
            store.putLocal(EntityState("media_player.a", "playing", mapOf("entity_picture_local" to "/local/track$it.png")))
            main.idle()
        }
        assertEquals(0, asked.size)
        view.visibility = View.VISIBLE
        view.viewTreeObserver.dispatchOnPreDraw()
        settle()
        assertEquals(listOf("/local/track31.png", "/static/images/card_media_player_bg.png"), asked.sorted())
    }

    @Test fun aPlayerThatLostItsArtworkWhileHiddenOnlyFetchesThePlaceholder() {
        val view = show(cases.first { it.name == "media control" }, "gone", hidden = true)
        store.putLocal(EntityState("media_player.a", "idle", emptyMap()))
        settle()
        view.visibility = View.VISIBLE
        view.viewTreeObserver.dispatchOnPreDraw()
        settle()
        assertEquals(listOf("/static/images/card_media_player_bg.png"), asked.toList())
    }

    private fun changePicture(id: String, name: String?) {
        val attrs = if (name == null) emptyMap() else mapOf("entity_picture" to "/local/$name.png")
        store.putLocal(EntityState(id, if (id == "person.a") "home" else "playing", attrs))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun portrait(tab: FrameLayout): Bitmap? {
        val card = tab.getChildAt(0) as PictureCardView
        val image = (0 until card.childCount).map { card.getChildAt(it) }.filterIsInstance<ImageView>().first()
        return (image.drawable as? BitmapDrawable)?.bitmap
    }

    @Test fun aPictureEntityOnlyAsksForTheLastPictureAfterLayout() {
        val tab = show(Case("person", """{"type":"picture-entity","entity":"person.a"}""", ::PictureCardView), "before")
        val previous = checkNotNull(portrait(tab))
        asked.clear()
        tab.visibility = View.GONE
        repeat(24) { changePicture("person.a", "person$it") }
        assertEquals(0, asked.size)
        tab.visibility = View.VISIBLE
        tab.viewTreeObserver.dispatchOnPreDraw()
        assertTrue("keep the portrait until the replacement arrives", portrait(tab) === previous)
        settle()
        assertEquals(listOf("/local/person23.png"), asked.toList())
        assertTrue(checkNotNull(portrait(tab)) !== previous)
        tab.visibility = View.GONE
        changePicture("person.a", "discard")
        changePicture("person.a", null)
        tab.visibility = View.VISIBLE
        tab.viewTreeObserver.dispatchOnPreDraw()
        settle()
        assertEquals(null, portrait(tab))
        assertEquals(1, asked.size)
    }

    @Test fun rotatingOnlyAnImageTokenWhileHiddenNeverBlanksThePicture() {
        fun rotate(version: Int) {
            store.putLocal(EntityState("image.entry", "2026-12-22T00:00:00Z", mapOf("access_token" to "fixture$version")))
            shadowOf(Looper.getMainLooper()).idle()
        }
        rotate(0)
        val tab = show(Case("image", """{"type":"picture-entity","entity":"image.entry"}""", ::PictureCardView), "unused")
        val previous = checkNotNull(portrait(tab))
        currentProxyRequests.clear()
        tab.visibility = View.GONE
        for (version in 1..3) rotate(version)
        assertEquals(0, currentProxyRequests.size)
        tab.visibility = View.VISIBLE
        tab.viewTreeObserver.dispatchOnPreDraw()
        assertTrue(portrait(tab) === previous)
        settle()
        assertEquals("only the latest token", listOf(true), currentProxyRequests.toList())
        assertTrue(checkNotNull(portrait(tab)) !== previous)
    }

    private fun miniPlayer(mode: String) = Case(mode,
        """{"type":"custom:mini-media-player","entity":"media_player.a","artwork":"$mode"}""", ::MiniMediaPlayerCardView)

    @Test fun compactArtworkWaitsOnlyForTheCurrentTrack() = changeTracks("default")

    @Test fun fullCardArtworkWaitsOnlyForTheCurrentTrack() = changeTracks("cover")

    private fun changeTracks(mode: String) {
        val tab = show(miniPlayer(mode), "album")
        val card = tab.getChildAt(0) as MiniMediaPlayerCardView
        val previous = checkNotNull(card.shownArt)
        asked.clear()
        tab.visibility = View.GONE
        repeat(24) { changePicture("media_player.a", "album$it") }
        assertEquals(0, asked.size)
        tab.visibility = View.VISIBLE
        tab.viewTreeObserver.dispatchOnPreDraw()
        assertTrue("keep the cover until the replacement arrives", card.shownArt === previous)
        settle()
        assertEquals(listOf("/local/album23.png"), asked.toList())
        assertTrue(checkNotNull(card.shownArt) !== previous)
        asked.clear()
        tab.visibility = View.GONE
        changePicture("media_player.a", "discard")
        changePicture("media_player.a", null)
        tab.visibility = View.VISIBLE
        tab.viewTreeObserver.dispatchOnPreDraw()
        settle()
        assertEquals(0, asked.size)
        assertEquals(null, card.shownArt)
    }

    @Test fun aCachedPlayerCoverDrawsBeforeItsColorsAreExtracted() {
        val tab = show(cases.first { it.name == "media control" }, "old")
        var cached: Bitmap? = null
        ctx.loadImage("/local/now.png", fullColor = true) { cached = it }
        settle()
        assertTrue(cached != null)
        asked.clear()
        tab.visibility = View.GONE
        changePicture("media_player.a", "now")
        tab.visibility = View.VISIBLE
        tab.viewTreeObserver.dispatchOnPreDraw()
        val background = (tab.getChildAt(0) as MediaControlCardView).getChildAt(0)
        val art = background.javaClass.getDeclaredField("artwork").apply { isAccessible = true }
        assertTrue("the first draw uses the cached track", art.get(background) === cached)
        assertEquals(0, asked.size)
    }

    @Test fun clearingAThumbnailRetiresBothPendingAndLateRetries() {
        val view = View(activity).also { activity.setContentView(it) }
        settle()
        val picture = SmallPicture(ctx, view) { 48 to 48 }
        answer = 503
        picture.load("/local/first.png") {}
        settle()
        assertEquals(1, connection.size)
        picture.load("/local/second.png") {}
        picture.clear()
        settle()
        assertEquals(2, asked.size)
        answer = 200
        reconnect()
        assertEquals("neither request should retry", 2, asked.size)
        assertEquals(0, connection.size)
    }

    @Test fun aThumbnailReplacedDuringTheFirstDrawDoesNotLoadFromTheOldListenerSnapshot() {
        val view = View(activity).also { activity.setContentView(it) }
        settle()
        view.visibility = View.GONE
        val picture = SmallPicture(ctx, view) { 48 to 48 }
        val observer = view.viewTreeObserver
        observer.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                observer.removeOnPreDrawListener(this)
                picture.load("/local/current.png") {}
                return true
            }
        })
        picture.load("/local/stale.png") {}
        view.visibility = View.VISIBLE
        observer.dispatchOnPreDraw()
        settle()
        assertEquals(listOf("/local/current.png"), asked.toList())
    }

    /** A card that asks again by itself, and one whose picture keeps changing, don't pile up waits. */
    @Test fun aViewsWaitsDontPileUp() {
        val view = View(activity).also { activity.setContentView(it) }
        val asks = ArrayList<Pair<String, (LoadedPicture) -> Unit>>()
        fun ask(url: String) = PictureAsk(url, view, ctx.session.picturesAgain, ctx.main, { asks += url to it }, {}).start()
        fun fail() = asks.toList().also { asks.clear() }.forEach { it.second(LoadedPicture(null, answered = false)) }
        shadowOf(Looper.getMainLooper()).idle()
        repeat(5) { ask("same"); fail() }
        for (i in 0 until 60) { ask("song$i"); fail() }
        reconnect()
        val asked = ArrayList<String>()
        while (asks.isNotEmpty()) { val (url, done) = asks.removeAt(0); asked += url; done(LoadedPicture(null)) }
        assertEquals("the latest ones, each once", (28 until 60).map { "song$it" }, asked)
        assertEquals(0, connection.size)
    }

    /** A view opened while many pictures are asked for again doesn't wait behind them. */
    @Test fun aNewViewsPictureIsAskedForAtOnce() {
        val page = FrameLayout(activity).also { activity.setContentView(it) }
        val asks = ArrayList<Pair<String, (LoadedPicture) -> Unit>>()
        fun ask(url: String) = PictureAsk(url, View(activity).also(page::addView), ctx.session.picturesAgain, ctx.main, { asks += url to it }, {}).start()
        for (i in 0 until 30) ask("old$i")
        shadowOf(Looper.getMainLooper()).idle()
        asks.toList().also { asks.clear() }.forEach { it.second(LoadedPicture(null, answered = false)) }
        reconnect()
        assertEquals(3, asks.size)
        ask("new")
        assertEquals(listOf("old0", "old1", "old2", "new"), asks.map { it.first })
    }
}
