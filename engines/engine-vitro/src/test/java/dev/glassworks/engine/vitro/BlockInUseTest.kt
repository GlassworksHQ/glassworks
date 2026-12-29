/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.TextButtonGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

private const val GLASS = 0xFF15161B.toInt()

/** A dashboard view in a notification ([ViewBlock.use]): people use it as on the dashboard, over a scripted Home Assistant. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class BlockInUseTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val server = FakeHaServer()
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var root: FrameLayout
    private val host = RecordingHost()
    private val sheets = ArrayList<Boolean>()
    private var dialogs = 0
    private val frontend = RecordingEngine()

    /** A script tile that needs a field more than it gives: its button opens Home Assistant's form. */
    private val asks = """{"type": "tile", "entity": "script.ask", "features": [{"type": "button", "data": {"message": "Hello"}}]}"""

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        server.dashboardConfigs = mapOf(
            "cards" to JSONObject("""{"views": [{"title": "Lamp", "path": "lamp", "cards": [
                {"type": "tile", "entity": "light.desk", "tap_action": {"action": "toggle"}, "icon_tap_action": {"action": "toggle"}},
                {"type": "picture-entity", "entity": "camera.gate", "camera_view": "live"}]},
                {"path": "info", "cards": [
                {"type": "tile", "entity": "light.desk", "tap_action": {"action": "more-info"}},
                {"type": "tile", "entity": "person.ana", "tap_action": {"action": "more-info"}},
                {"type": "tile", "entity": "script.wash", "tap_action": {"action": "more-info"}}]},
                {"path": "ask", "cards": [$asks]}]}"""),
            "web" to JSONObject("""{"strategy": {"type": "areas"}}"""),
            "wall-test" to JSONObject("""{"views": [{"title": "Living", "path": "living", "cards": [{"type": "entities", "entities": ["light.desk"]}, $asks]}]}"""),
        )
        server.dashboards = JSONArray("""[{"url_path": "wall-test", "title": "Wall", "require_admin": false}, {"url_path": "cards", "title": "Cards", "require_admin": false}, {"url_path": "web", "title": "Web", "require_admin": false}]""")
        server.initialEntities.put("light.desk", JSONObject("""{"s": "off", "a": {"friendly_name": "Desk", "supported_color_modes": ["onoff"]}}"""))
        server.initialEntities.put("script.wash", JSONObject("""{"s": "off", "a": {"friendly_name": "Wash"}}"""))
        server.initialEntities.put("script.ask", JSONObject("""{"s": "off", "a": {"friendly_name": "Ask"}}"""))
        server.services = JSONObject("""{"script": {"wash": {"name": "Wash", "fields": {}},
            "ask": {"name": "Ask", "fields": {"message": {}, "room": {"required": true}}}}}""")
        server.initialEntities.put("person.ana", JSONObject("""{"s": "home", "a": {"friendly_name": "Ana"}}"""))
        server.initialEntities.put("camera.gate", JSONObject("""{"s": "idle", "a": {"friendly_name": "Gate", "supported_features": 2}}"""))
        val settings = EngineSettings(listOf("192.0.2.10"), 1f, false, "${FakeHaServer.BASE}/wall-test/living")
        engine = VitroEngine(
            fallback = frontend, settings = { settings }, enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
        )
        page = engine.open(activity, host, Color.BLACK)
        root = FrameLayout(activity).apply { addView(page.view) }
        activity.setContentView(root)
        page.load("${FakeHaServer.BASE}/wall-test/living")
        awaitCondition("ready", tick = { later(20) }) { host.messages("ready").isNotEmpty() }
    }

    @After
    fun tearDown() {
        page.close()
        engine.islandServer.stop()
        server.shutdown()
    }

    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private val main get() = (page.view as ViewGroup).getChildAt(0) as VitroView
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private lateinit var handle: AutoCloseable

    private var ink = ViewBlock.Ink(dark = true, text = 0xFFF0F0F0.toInt(), quiet = 0xFFAAAAAA.toInt(), ground = GLASS)
    private var aside = false

    /** The last view the block drew. */
    private var drawn: View? = null

    private fun open(path: String = "lamp"): View {
        var shown: View? = null
        var problem: ViewProblem? = null
        handle = page.openBlock(ViewBlock("cards", path, 360, clearCards = true, use = ViewBlock.Use({ sheets += it }, aside) { dialogs++ }, ink = ink)) { v, p -> shown = v; drawn = v; problem = p }!!
        awaitCondition("the view", tick = { later(50) }) { shown != null || problem != null }
        assertNull(problem)
        return shown!!.also {
            root.addView(it, FrameLayout.LayoutParams(360, ViewGroup.LayoutParams.WRAP_CONTENT))
            later(500)
        }
    }

    private fun tap(v: View) {
        val at = android.graphics.Rect(0, 0, v.width, v.height).also { root.offsetDescendantRectToMyCoords(v, it) }
        assertTrue("laid out: $at", v.width > 50 && v.height > 20)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, down + 40, action, at.exactCenterX(), at.exactCenterY(), 0)
            root.dispatchTouchEvent(e)
            e.recycle()
        }
        later(1_000)
    }

    @Test
    fun aTapOnATileActs() {
        tap(all(open()).filterIsInstance<TileCardView>().single())
        val call = server.callsSent(main) { later(20) }.single()
        assertEquals("light", call.getString("domain"))
        assertTrue(call.toString(), "light.desk" in call.toString())
        handle.close()
    }

    @Test
    fun aCameraSetToLiveIsLive() {
        val card = all(open()).filterIsInstance<PictureCardView>().single()
        assertTrue(ReflectionHelpers.getField<Boolean>(card, "stream"))
        handle.close()
    }

    /** More Info belongs to the page, under the card: whoever placed the view hears it open and close. */
    @Test
    fun moreInfoOpensOnThePageAndIsTold() {
        open("info")
        tap(all(drawn!!).filterIsInstance<TileCardView>()[0])
        assertNotNull(main.openSheet)
        assertEquals(listOf(true), sheets)
        main.closeMoreInfo()
        later(2_000)
        assertNull(main.openSheet)
        assertEquals(listOf(true, false), sheets)
        handle.close()
        main.openMoreInfo("light.desk")
        later(1_000)
        assertEquals("closed, it hears nothing", listOf(true, false), sheets)
        assertEquals(0, dialogs)
    }

    /** A script's More Info reads the script first, and Home Assistant may be slow: the card still steps aside when it opens. */
    @Test
    fun moreInfoThatTakesLongIsToldToo() {
        open("info")
        server.holdTypes += "config/entity_registry/get"
        tap(all(drawn!!).filterIsInstance<TileCardView>()[2])
        later(10_000)
        assertNull(main.openSheet)
        assertTrue(sheets.isEmpty())
        server.release("config/entity_registry/get")
        awaitCondition("More Info", tick = { later(50) }) { main.openSheet != null }
        later(500)
        assertEquals(listOf(true), sheets)
        handle.close()
    }

    private fun pressAsk(on: View) {
        server.holdTypes += "config/entity_registry/get"
        all(on).filterIsInstance<TextButtonGroup>().single().at(0).performClick()
        later(500)
    }

    /** The tile's values, kept until its form opens. */
    private fun kept(): Any? = ReflectionHelpers.getField(main.session!!.scriptForms, "pending")

    private fun formOpen() = frontend.pages.any { p -> p.loads.any { "more-info-entity-id=script.ask" in it } }

    /** The script's form open on Home Assistant's page, once the script has been read. */
    private fun formAfterTheRead(): Boolean {
        server.release("config/entity_registry/get")
        later(500)
        val answered = { server.answered.contains("get_services") }
        awaitCondition("the script read", tick = { later(50) }) { answered() }
        later(1_000)
        return formOpen()
    }

    /** A notification that goes shares the page's session: a script just pressed on the dashboard still opens its form. */
    @Test
    fun aNotificationThatGoesLeavesTheDashboardsScriptFormComing() {
        open("info")
        pressAsk(main)
        handle.close()
        assertNotNull(kept())
        // The server has answered before the panel has read it: wait for the form itself.
        formAfterTheRead()
        awaitCondition("the form", tick = { later(50) }) { formOpen() }
        assertTrue("nothing ran", server.commands("call_service").isEmpty())
    }

    /** Its own does go with it: nothing opens for a notification nobody sees any more. */
    @Test
    fun aNotificationsOwnScriptFormGoesWithIt() {
        pressAsk(open("ask"))
        assertNotNull(kept())
        handle.close()
        assertNull("its values are gone at once", kept())
        assertFalse(formAfterTheRead())
        assertTrue("nothing ran", server.commands("call_service").isEmpty())
    }

    /** What the page does still ends any of them: its More Info closed, or its own view gone. */
    @Test
    fun thePageStillEndsAScriptFormThatIsComing() {
        pressAsk(open("ask"))
        main.closeMoreInfo()
        assertNull(kept())
        assertFalse(formAfterTheRead())
        handle.close()
    }

    /** Home Assistant was away and the view is asked for again while its More Info is still open: the new one says when it's gone. */
    @Test
    fun aNewViewHearsTheOldOnesSheetClose() {
        open("info")
        tap(all(drawn!!).filterIsInstance<TileCardView>()[0])
        handle.close()
        aside = true
        open("info")
        assertEquals("still open", listOf(true), sheets)
        main.closeMoreInfo()
        later(2_000)
        assertEquals(listOf(true, false), sheets)
        handle.close()
        open("info")
        assertEquals("gone before it was there", listOf(true, false, false), sheets)
        handle.close()
    }

    /** The dashboard's own More Info is no reason to step aside, until a card here opens one in its place. */
    @Test
    fun aSheetOpenedFromTheDashboardIsntItsOwn() {
        open("info")
        main.openMoreInfo("light.desk")
        later(4_000)
        assertNotNull(main.openSheet)
        assertTrue(sheets.isEmpty())
        tap(all(drawn!!).filterIsInstance<TileCardView>()[0])
        assertEquals(listOf(true), sheets)
        handle.close()
    }

    /** A person's More Info is Home Assistant's own dialog, in its page: nobody hears that close. */
    @Test
    fun homeAssistantsOwnDialogIsTold() {
        open("info")
        tap(all(drawn!!).filterIsInstance<TileCardView>()[1])
        assertTrue(frontend.pages.flatMap { it.loads }.any { "more-info-entity-id=person.ana" in it })
        assertEquals(1, dialogs)
        assertTrue(sheets.isEmpty())
        handle.close()
    }

    /** Home Assistant's page is in front: More Info opens there, not on the dashboard hidden behind it. */
    @Test
    fun moreInfoOpensOnThePageInFront() {
        open("info")
        page.load("${FakeHaServer.BASE}/web")
        awaitCondition("handed over", tick = { later(50) }) { frontend.pages.any { p -> p.loads.any { "/web" in it } } }
        later(1_000)
        tap(all(drawn!!).filterIsInstance<TileCardView>()[0])
        assertNull(main.openSheet)
        val asked = frontend.pages.flatMap { it.posted }.single { it.optString("type") == "moreInfo" }
        assertEquals("light.desk", asked.optString("entityId"))
        assertEquals("the page takes it only for its own address", FakeHaServer.BASE, asked.optString("base"))
        assertEquals(1, dialogs)
        assertTrue(sheets.isEmpty())
        handle.close()
    }

    /** Someone picks another theme or language for the dashboard: what's in the notification is drawn again too. */
    @Test
    fun itIsDrawnAgainWithTheDashboard() {
        main.setUserTheme("default", true)
        val before = open()
        main.setUserTheme("default", false)
        awaitCondition("drawn again", tick = { later(50) }) { drawn !== before }
        val dark = drawn
        main.setLocale(HaLocale.current, "Asia/Tokyo", HaText.version)
        awaitCondition("and again", tick = { later(50) }) { drawn !== dark }
        // A theme that nothing on the dashboard uses: the view here may.
        val tokyo = drawn
        val themes = main.themeCatalog
        main.setThemes(themes.copy(themes = themes.themes + ("porch" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#00ff00")))))
        awaitCondition("for its own theme", tick = { later(50) }) { drawn !== tokyo }
        handle.close()
    }

    /** The cards have no surface of their own, and read on what they're placed on, whatever the dashboard's mode is. */
    @Test
    fun itIsDrawnForWhatIsBehindIt() {
        for (dark in listOf(true, false)) {
            main.setUserTheme("default", !dark)
            later(500)
            ink = ViewBlock.Ink(dark, text = if (dark) 0xFFF0F0F0.toInt() else 0xFF101418.toInt(), quiet = 0xFF777777.toInt(), ground = GLASS)
            val shown = open()
            assertEquals("dark: $dark", dark, all(shown).filterIsInstance<VitroView>().first().darkMode)
            val theme = ReflectionHelpers.getField<VitroCardContext>(all(shown).filterIsInstance<CardSurface>().first(), "ctx").theme
            assertEquals("a menu has a surface, and a card none to see", GLASS, theme.cardBackgroundColor)
            assertEquals("a dialog too", "#15161b", theme.vars["card-background-color"])
            assertEquals(0f, theme.cardBorderWidthDp)
            assertEquals(listOf(ink.text, ink.quiet), listOf(theme.primaryTextColor, theme.secondaryTextColor))
            root.removeView(shown)
            handle.close()
        }
    }
}
