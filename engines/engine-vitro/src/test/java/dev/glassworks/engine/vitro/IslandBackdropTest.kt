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
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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

/**
 * What an island's page lies on, and where it sits in its card. The page draws the card's whole `ha-card`, so it fills
 * the card from its outer edge; it paints the one color under the island (the view's, or a stack-in-card's own fill
 * under the cards it holds), and on a view that isn't one color (a gradient) it opens see-through, with the frame
 * under it painting nothing. Found by the device parity run's island cards in containers (#1226, #1255, #1211).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandBackdropTest {
    private lateinit var activity: Activity
    private val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })

    /** The background each page was opened over, in order. */
    private val openedOver = CopyOnWriteArrayList<Int>()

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
        islandServer = islands, openIslandPage = { _, background -> openedOver += background; RecordingPage(activity) },
    )

    private fun lockCard() = LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}"""))

    /** The theme message a page connecting now gets: its `css`. */
    private fun themeCssSent(): String {
        @Suppress("UNCHECKED_CAST")
        val handler = (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
        val sent = CopyOnWriteArrayList<JSONObject>()
        handler.onConnected { sent += it }
        return sent.first { it.optString("type") == "theme" }.getString("css")
    }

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

    @Test
    fun onAViewOfOneColorThePageOpensOverItAndPaintsIt() {
        val ctx = context()
        WebIslandCardView(ctx, lockCard())
        val view = ctx.theme.backgroundColor
        assertEquals(listOf(view), openedOver.toList())
        assertEquals(0xFF, Color.alpha(openedOver.single()))
        assertTrue(themeCssSent().contains("html:root { background-color: ${ctx.theme.hex(view)}; }"))
    }

    @Test
    fun onAGradientViewThePageIsSeeThroughAndTheFrameUnderItPaintsNothing() {
        val ctx = context(viewBackground = "radial-gradient(900px 600px at 110% 120%, rgba(167, 139, 250, 0.14), transparent 60%), #0a0b0f")
        val island = WebIslandCardView(ctx, lockCard())
        assertEquals(Color.TRANSPARENT, openedOver.single())
        assertFalse(themeCssSent().contains("html:root { background-color"))
        assertEquals("the frame's fill and border would show under the page's own", 0, island.background?.alpha ?: 0)
        // card_mod restyling the frame later keeps it invisible too.
        island.applyStyleCss("ha-card { background: rgba(255, 255, 255, 0.045); border: 1px solid rgba(255, 255, 255, 0.07); }")
        assertEquals(0, island.background?.alpha ?: 0)
        // A see-through page is never handed to a card on a view of one color, nor the other way round.
        assertNotEquals(
            WebIslandCardView.keyOf(lockCard(), false, "sections", seeThrough = true),
            WebIslandCardView.keyOf(lockCard(), false, "sections", seeThrough = false),
        )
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
