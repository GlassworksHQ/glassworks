/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.Backdrop
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What an island's page paints under its card, and where it sits in its card. The page draws the card's whole
 * `ha-card`, so it fills the card from its outer edge. Gecko gives the page an opaque canvas, so the page paints what
 * lies under the island itself: the one color there (the view's, or a stack-in-card's own fill under the cards it
 * holds), or on a view that isn't one color (a gradient) the view's own background, placed where the island sits.
 * Found by the device parity run's island cards in containers (#1226, #1255, #1211).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandBackdropTest {
    private lateinit var activity: Activity
    private val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After fun tearDown() {
        runCatching { islands.stop() }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun context(dark: Boolean = true, viewBackground: String? = null) = VitroCardContext(
        context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), dark, viewBackground = viewBackground), resources = emptyList(),
        accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        islandServer = islands, openIslandPage = { RecordingPage(activity) },
    )

    private fun lockCard() = LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}"""))

    /** What a page connecting now is sent, the main thread's part included. */
    private fun connect(): List<JSONObject> {
        @Suppress("UNCHECKED_CAST")
        val handler = (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
        val sent = CopyOnWriteArrayList<JSONObject>()
        handler.onConnected { sent += it }
        idle()
        return sent
    }

    /** The theme message a page connecting now gets: its `css`. */
    private fun themeCssSent(): String = connect().first { it.optString("type") == "theme" }.getString("css")

    private fun show(v: View, widthPx: Int = 600) {
        val root = FrameLayout(activity)
        root.addView(v, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, widthPx, root.measuredHeight)
    }

    @Test
    fun thePageFillsTheCardFromItsOuterEdgeNotOneBorderIn() {
        // HA's theme gives the card a 1 px border: the page draws it itself, so the frame doesn't inset it by one more.
        val ctx = context()
        assertTrue("the theme has a border", ctx.theme.cardBorderWidthDp > 0f)
        val island = WebIslandCardView(ctx, lockCard())
        show(island)
        val page = island.getChildAt(0)
        assertEquals(0, page.left)
        assertEquals(0, page.top)
        assertEquals(island.width, page.width)
        assertEquals("as tall as the page", page.height, island.height)
    }

    private fun panelIslandStyles(wrapped: Boolean, square: String = "0"): List<String> {
        val stack = """{"type":"vertical-stack","cards":[{"type":"custom:acme-lock-card","entity":"lock.front_door"}]}"""
        val root = if (wrapped) """{"type":"custom:mod-card","card":$stack}""" else stack
        val view = VitroView(activity, EntityStore(), Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(islandServer = this@IslandBackdropTest.islands, openIslandPage = { RecordingPage(activity) })
            val page = ThemeCatalog.ThemeDefinition(mapOf(
                "ha-card-border-width" to "2px",
                "ha-card-border-radius" to "8px",
                "ha-card-box-shadow" to "0px 2px 6px #000",
                "ha-border-radius-square" to square,
                "corner" to "2px",
            ))
            setThemes(ThemeCatalog(defaultTheme = "Page", themes = mapOf("Page" to page)))
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"panel","cards":[$root]}]}""")), null)
        }
        activity.setContentView(view)
        idle()
        // Check both the page's first paint and the CSS the bridge sends on connect.
        return listOf(slot().html.substringAfter(":root {").substringBefore("}"), themeCssSent())
    }

    @Test fun theIslandInsideAModCardInheritsThePanelShape() {
        for (css in panelIslandStyles(wrapped = true)) {
            assertTrue(css.contains("--ha-card-border-width: 0;"))
            assertTrue(css.contains("--ha-card-border-radius: 0;"))
            assertTrue(css.contains("--ha-card-box-shadow: none;"))
        }
    }

    @Test fun thePanelIslandUsesTheSameCalculatedRadiusAsNativeCards() {
        for (css in panelIslandStyles(wrapped = true, square = "calc(var(--corner) + 4px)")) {
            assertTrue(css.contains("--ha-card-border-radius: 6.0px;"))
        }
    }

    @Test fun theIslandInsideADirectPanelStackKeepsTheUsualShape() {
        for (css in panelIslandStyles(wrapped = false)) {
            assertTrue(css.contains("--ha-card-border-width: 2px;"))
            assertTrue(css.contains("--ha-card-border-radius: 8px;"))
            assertTrue(css.contains("--ha-card-box-shadow: 0px 2px 6px #000;"))
            assertFalse(css.contains("--ha-card-border-width: 0;"))
            assertFalse(css.contains("--ha-card-border-radius: 0;"))
            assertFalse(css.contains("--ha-card-box-shadow: none;"))
        }
    }

    @Test
    fun onAViewOfOneColorThePagePaintsIt() {
        val ctx = context()
        val island = WebIslandCardView(ctx, lockCard())
        show(island)
        val sent = connect()
        val css = sent.first { it.optString("type") == "theme" }.getString("css")
        assertTrue(css.contains("html:root { background-color: ${ctx.theme.hex(ctx.theme.backgroundColor)}; }"))
        assertFalse(css.contains("::before"))
        assertTrue("nothing to place on one color", sent.none { it.optString("type") == "backdrop" })
    }

    @Test
    fun onAGradientViewThePagePaintsTheViewsBackgroundWhereTheIslandSits() {
        // Gecko's canvas is opaque: a transparent page showed white, not the view under it.
        val gradient = "radial-gradient(900px 600px at 110% 120%, rgba(167, 139, 250, 0.14), transparent 60%), #0a0b0f"
        val ctx = context(viewBackground = gradient)
        val island = WebIslandCardView(ctx, lockCard())
        val root = FrameLayout(activity)
        root.addView(island, FrameLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = 60; topMargin = 90 })
        activity.setContentView(root)
        idle()
        val sent = connect()
        val css = sent.first { it.optString("type") == "theme" }.getString("css")
        assertTrue(css, css.contains("html:root::before {"))
        assertTrue(css, css.contains("background: $gradient; background-attachment: scroll;"))
        // Outside a VitroView (here), the window's root stands for the view's background.
        val place = sent.last { it.optString("type") == "backdrop" }
        val mine = IntArray(2).also { island.getLocationInWindow(it) }
        val its = IntArray(2).also { island.rootView.getLocationInWindow(it) }
        assertEquals(-(mine[0] - its[0]) / ctx.dp, place.getDouble("x").toFloat(), 0.01f)
        assertEquals(-(mine[1] - its[1]) / ctx.dp, place.getDouble("y").toFloat(), 0.01f)
        assertEquals(island.rootView.width / ctx.dp, place.getDouble("w").toFloat(), 0.01f)

        // Scrolled 40 px up: the next frame tells the page, so the background stays where the view's is.
        val socket = CopyOnWriteArrayList<JSONObject>()
        @Suppress("UNCHECKED_CAST")
        val handler = (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
        handler.onConnected { socket += it }
        idle()
        socket.clear()
        root.scrollTo(0, 40)
        island.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(-(mine[1] - 40 - its[1]) / ctx.dp, socket.single { it.optString("type") == "backdrop" }.getDouble("y").toFloat(), 0.01f)
        island.viewTreeObserver.dispatchOnPreDraw()
        assertEquals("only when it moved", 1, socket.count { it.optString("type") == "backdrop" })
    }

    @Test
    fun aPageThatReconnectsWhilePausedGetsTheSamePlaceOnWake() = reconnect(waiting = false)

    @Test
    fun aWaitingPageGetsItsPlaceOnceTheScriptArrives() = reconnect(waiting = true)

    private fun reconnect(waiting: Boolean) {
        val ctx = context(viewBackground = "linear-gradient(red, blue)")
        val island = WebIslandCardView(ctx, lockCard())
        show(island)
        val first = connect().last { it.optString("type") == "backdrop" }
        if (waiting) island.showWaitingError("late") else island.setShown(false)
        val sent = CopyOnWriteArrayList<JSONObject>()
        slot().onConnected { sent += it }
        idle()
        island.viewTreeObserver.dispatchOnPreDraw()
        assertTrue(sent.none { it.optString("type") == "backdrop" })
        if (waiting) island.scriptArrived() else island.setShown(true)
        repeat(2) { island.viewTreeObserver.dispatchOnPreDraw() }
        assertEquals(first.toString(), sent.single { it.optString("type") == "backdrop" }.toString())
    }

    @Test
    fun thePlaceIsInCssPixels() {
        val m = WebIslandCardView.placeMessage(30, 45, 1620, 900, 1.5f)
        assertEquals("backdrop", m.getString("type"))
        assertEquals(-20.0, m.getDouble("x"), 0.0)
        assertEquals(-30.0, m.getDouble("y"), 0.0)
        assertEquals(1080.0, m.getDouble("w"), 0.0)
        assertEquals(600.0, m.getDouble("h"), 0.0)
    }

    @Test
    fun inAStackInCardThePagePaintsTheStacksFillNotTheView() {
        // stack-in-card takes its cards' backgrounds off: HA shows the stack's own ha-card under them.
        val ctx = context(dark = false)
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type": "custom:stack-in-card", "cards": [{"type": "custom:acme-lock-card", "entity": "lock.front_door"}]}"""))
        val stack = StackInCardView(ctx, cfg, build = { WebIslandCardView(ctx, it) })
        show(stack)
        val css = themeCssSent()
        assertNotEquals("the light theme's card and view differ", ctx.theme.cardBackgroundColor, ctx.theme.backgroundColor)
        assertTrue(css, css.contains("html:root { background-color: ${ctx.theme.hex(ctx.theme.cardBackgroundColor)}; }"))
    }

    @Test
    fun theFirstPaintOfAnIslandInAStackInCardIsTheStacksFill() {
        // The page's HTML (its first paint) had the view's color, and only the theme message on connect had the
        // stack's: the HTML takes the island's backdrop too, known as the stack takes the card, before it's attached.
        val ctx = context(dark = false)
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type": "custom:stack-in-card", "cards": [{"type": "custom:acme-lock-card", "entity": "lock.front_door"}]}"""))
        val stack = StackInCardView(ctx, cfg, build = { WebIslandCardView(ctx, it) })
        val card = "html:root { background-color: ${ctx.theme.hex(ctx.theme.cardBackgroundColor)}; }"
        val view = "html:root { background-color: ${ctx.theme.hex(ctx.theme.backgroundColor)}; }"
        val before = slot().html
        assertTrue(before, before.contains(card))
        assertFalse(before.contains(view))
        show(stack)
        assertTrue("and once placed", slot().html.contains(card))
    }

    @Test
    fun aPageThatConnectsWhileAnotherIsOpenGetsWhereTheIslandSits() {
        // A replacement socket connects while the old one is open. Its placement was posted while the bridge was still
        // seeding it: it could run before the socket was a sender, reach only the old page, and mark the place sent.
        val ctx = context(viewBackground = "radial-gradient(900px 600px at 110% 120%, rgba(167, 139, 250, 0.14), transparent 60%), #0a0b0f")
        val island = WebIslandCardView(ctx, lockCard())
        show(island)
        val handler = slot()
        handler.onConnected { }
        idle()
        val newer = CopyOnWriteArrayList<JSONObject>()
        val seeding = CountDownLatch(1)
        val go = CountDownLatch(1)
        val bridge = Thread {
            handler.onConnected { m ->
                newer += m
                if (m.optString("type") == "auth") {
                    seeding.countDown()
                    go.await(5, TimeUnit.SECONDS)
                }
            }
        }
        bridge.start()
        assertTrue(seeding.await(5, TimeUnit.SECONDS))
        idle() // what the main thread has queued runs while the bridge is still seeding the new socket
        go.countDown()
        bridge.join(5000)
        idle()
        assertTrue(newer.joinToString(" | "), newer.any { it.optString("type") == "backdrop" })
    }

    @Test
    fun aPageThatConnectsBeforeItsIslandAttachesOntoAFillGetsThatBackdrop() {
        // #1329: an island's page loads before the island is attached (a view built ahead), so its socket can still be
        // seeding when the island attaches. The seed sends its theme (the backdrop then: the view's) first and registers
        // the socket last; the attach's backdrop (a card's fill under it) went to the senders registered then, none,
        // and the page kept the view's color under its card until the next theme or placement message.
        val ctx = context()
        val island = WebIslandCardView(ctx, lockCard())
        val red = dev.glassworks.engine.vitro.ui.CardSurface(ctx).apply { setBackgroundColor(Color.RED); addView(island) }
        val handler = slot()
        val page = CopyOnWriteArrayList<JSONObject>()
        val seeding = CountDownLatch(1)
        val go = CountDownLatch(1)
        val bridge = Thread {
            handler.onConnected { m ->
                page += m
                if (m.optString("type") == "auth") {
                    seeding.countDown()
                    go.await(5, TimeUnit.SECONDS)
                }
            }
        }
        bridge.start()
        assertTrue(seeding.await(5, TimeUnit.SECONDS))
        // While the bridge is still seeding: the island attaches, on the red card.
        show(red)
        idle()
        go.countDown()
        bridge.join(5000)
        idle()
        val css = page.last { it.optString("type") == "theme" }.getString("css")
        assertTrue(page.joinToString(" | ") { it.optString("type") }, css.contains("html:root { background-color: ${ctx.theme.hex(Color.RED)}; }"))
    }

    @Test
    fun fillsAreCompositedOntoTheFirstOpaqueOneOrKeptOverAViewThatIsntOneColor() {
        val solid = context()
        val view = solid.theme.backgroundColor
        assertEquals(Backdrop(view, emptyList()), WebIslandCardView.backdropOf(solid, emptyList()))
        assertEquals(Backdrop(Color.RED, emptyList()), WebIslandCardView.backdropOf(solid, listOf(Color.RED, Color.BLUE)))
        assertEquals(
            Backdrop(WebIslandCardView.over(Color.argb(128, 255, 255, 255), Color.RED), emptyList()),
            WebIslandCardView.backdropOf(solid, listOf(Color.argb(128, 255, 255, 255), Color.RED)),
        )
        val gradient = context(viewBackground = "radial-gradient(900px 600px at 110% 120%, rgba(167, 139, 250, 0.14), transparent 60%), #0a0b0f")
        val glass = Color.argb(12, 255, 255, 255)
        assertEquals(Backdrop(null, listOf(glass)), WebIslandCardView.backdropOf(gradient, listOf(glass, Color.TRANSPARENT)))
    }

    /** The island server's slot (the last registered). */
    private fun slot(): VitroIslandServer.SlotHandler {
        @Suppress("UNCHECKED_CAST")
        return (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
    }

    @Test
    fun aTranslucentFillIsCompositedOverWhatIsUnderIt() {
        assertEquals(Color.rgb(128, 128, 128), WebIslandCardView.over(Color.argb(128, 255, 255, 255), Color.BLACK))
        assertEquals(Color.RED, WebIslandCardView.over(Color.RED, Color.BLUE))
        assertEquals(Color.BLUE, WebIslandCardView.over(Color.TRANSPARENT, Color.BLUE))
    }

    @Test
    fun theIslandsHeightIsRoundedToTheNearestDevicePixel() {
        val ctx = context()
        val island = WebIslandCardView(ctx, lockCard())
        assertEquals(Math.round(171.33 * ctx.dp).toInt(), island.islandHeightPx(171.33))
        assertEquals(1, island.islandHeightPx(0.0))
    }
}
