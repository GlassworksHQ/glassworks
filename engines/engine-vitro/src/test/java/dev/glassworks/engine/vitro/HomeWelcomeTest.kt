/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HomeWelcomeRead
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.model.HomeAccess
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.HomeWelcomeBanner
import dev.glassworks.engine.vitro.ui.VitroView
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers

/** Home's one-time welcome, against ha-panel-home.ts (`_showBanner`, `.banner`) of 20260930.5 to 20261223.0. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeWelcomeTest {
    private val views = """{"title":"Overview","path":"overview"},{"title":"Lounge","path":"areas-lounge","subview":true}"""
    private val stock = SidebarPanel.of("lovelace", JSONObject().put("component_name", "lovelace"))!!
    private val old = SidebarPanel.of("lovelace", JSONObject().put("component_name", "lovelace").put("config", JSONObject().put("mode", "storage")))!!

    private inner class Home {
        val data = hashMapOf<String, Any?>("home" to JSONObject(), "core" to JSONObject())
        val asked = ArrayList<String>()
        /** What the last start kept, instead of Home Assistant's answers. */
        var kept: JSONObject? = null
        val held = ArrayList<() -> Unit>()
        var hold = false
        var panels: List<SidebarPanel>? = listOf(stock)
        var config: JSONObject = JSONObject().put("state", "RUNNING")
        var admin = true
        lateinit var view: VitroView

        /** Null: Home Assistant refuses to say. A string: an error that isn't Home Assistant's. */
        private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
            if (msg.optString("type") != "frontend/get_system_data") return done(false, null, null)
            val key = msg.getString("key").also { asked += it }
            val run = {
                when (val v = data[key]) {
                    null -> done(false, null, JSONObject().put("code", "home_assistant_error"))
                    is String -> done(false, null, JSONObject().put("code", v))
                    else -> done(true, JSONObject().put("value", v), null)
                }
            }
            if (hold) held += run else run()
        }

        /** Home as it's made: its settings, and the version when it's asked for. What's kept for the next start. */
        fun made(): JSONObject? {
            val home = data["home"] as? JSONObject ?: return null
            var version: HomeWelcomeRead.Answer? = null
            if (view.header.welcome.versionWanted && !HomeWelcomeRead.dismissed(home)) answer(HomeWelcomeRead.command("core")) { ok, result, error ->
                version = HomeWelcomeRead.answer(JSONObject().put("success", ok).putOpt("result", result).putOpt("error", error))
            }
            return view.header.welcome.homeSettings(home, version)
        }

        fun leave() { view.drawnDashboard = { "wall" }; view.refreshHeader(); settle() }
        fun comeBack() { view.drawnDashboard = { "home" }; view.refreshHeader(); settle() }

        fun banners() = all(view).filterIsInstance<HomeWelcomeBanner>().filter { it.isShown }
        fun banner() = banners().single()
        fun settle(w: Int = 960) {
            ShadowLooper.idleMainLooper()
            view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
            view.layout(0, 0, w, 600)
        }

        fun open(path: String? = null, dash: String? = "home", test: Home.() -> Unit) = Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val store = EntityStore()
            view = VitroView(controller.get(), store, Color.BLACK).apply {
                useTestSession(testSession(store = store, haConfig = { config }, haUser = { JSONObject().put("id", "u").put("is_admin", admin) }, callWs = ::answer))
                drawnDashboard = { dash }
                header.welcome.panels = { panels }
                holdFirstBuildForStatesMs = 0
                hideHeader = false
            }
            controller.get().setContentView(view)
            kept?.let(view.header.welcome::kept) ?: if (dash == "home") made() else null
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$views]}""")), path)
            settle()
            test()
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun px(dp: Float) = (dp * RuntimeEnvironment.getApplication().resources.displayMetrics.density).roundToInt()
    private fun leftIn(v: View, root: View) = IntArray(2).also(v::getLocationInWindow)[0] - IntArray(2).also(root::getLocationInWindow)[0]

    @Test fun aHomeFromBeforeFebruary2026HasTheWelcomeUntilItsDismissed() {
        for (admin in listOf(true, false)) Home().apply { this.admin = admin }.open {
            assertEquals("a member sees it too: admin $admin", 1, banners().size)
        }
        Home().apply { data["home"] = JSONObject().put("welcome_banner_dismissed", true) }.open { assertEquals(0, banners().size); asked.clear(); made(); assertEquals("nothing more is asked", emptyList<String>(), asked) }
        Home().apply { panels = listOf(old) }.open { assertEquals("it still has its old Overview", 0, banners().size); assertEquals(emptyList<String>(), asked) }
        Home().apply { config = JSONObject().put("state", "STARTING") }.open { assertEquals(0, banners().size) }
        Home().open(dash = "wall") { assertEquals("Home's alone", 0, banners().size); assertEquals(emptyList<String>(), asked) }
    }

    @Test fun theVersionItWasSetUpWithIsReadAsHomeAssistantDoes() {
        val welcomed = mapOf<Any?, Boolean>(
            null to true, "" to true, JSONObject.NULL to true, "2025.12.4" to true, "2026.1.3" to true, "2026" to true, "dev" to true, "2026.x" to true,
            "2026.2.0" to false, "2026.2.0b1" to false, "2026.10.1" to false, "2027.1.0" to false, "2027" to false, 2026 to false,
        )
        for ((version, shown) in welcomed) assertEquals("$version", shown, HomeWelcomeRead.setUpBefore20262(version))
        Home().apply { data["core"] = JSONObject().put("onboarded_version", "2026.2.1") }.open { assertEquals(0, banners().size) }
    }

    /** Nothing shows on a guess: a newer home would see it flash by. */
    @Test fun itWaitsForEveryAnswer() {
        Home().apply { panels = null }.open { assertEquals("no panels yet", 0, banners().size); leave(); panels = listOf(stock); comeBack(); assertEquals(1, banners().size) }
        Home().apply { data["home"] = null }.open { assertEquals("Home's settings are refused", 0, banners().size) }
        Home().apply { data["core"] = null }.open { assertEquals("Home Assistant goes on without the version", 1, banners().size) }
        Home().apply { data["core"] = HaDashboardClient.DISCONNECTED }.open {
            assertEquals("the connection went", 0, banners().size)
            data["core"] = JSONObject(); made(); leave(); comeBack()
            assertEquals("asked again with the next Home", 1, banners().size)
            made()
            assertEquals("and no more", listOf("core", "core"), asked)
        }
    }

    /** Its texts are in a file of Home Assistant's that an older version of the app didn't fetch, or that can't be loaded. */
    @Test fun withoutItsTextsThereIsNoBar() {
        try {
            for (missing in listOf("welcome_message", "learn_more")) {
                HaText.install("en", mapOf("ui.panel.home.banner.$missing" to ""))
                Home().open { assertEquals("no $missing", 0, banners().size); HaText.reset(); leave(); comeBack(); assertEquals(1, banners().size) }
            }
            // They go while it's up: another version's file couldn't be loaded.
            Home().open {
                assertEquals(1, banners().size)
                HaText.install("en", mapOf("ui.panel.home.banner.learn_more" to "")); view.refreshHeader(); settle()
                assertEquals("no bar without a word on its button", 0, banners().size)
                HaText.reset(); view.refreshHeader(); settle()
                assertEquals("nothing moves when they come", 0, banners().size)
                leave(); comeBack()
                assertEquals(1, banners().size)
            }
        } finally { HaText.reset() }
    }

    /** An answer that comes once the cards are there moves nothing: the bar is there the next time Home comes on screen. */
    @Test fun aLateAnswerWaitsUntilHomeOpensAgain() {
        fun Home.late(again: Home.() -> Unit) = apply { config = JSONObject().put("state", "STARTING") }.open {
            assertEquals(0, banners().size)
            val top = view.contentHost.top
            config = JSONObject().put("state", "RUNNING")
            view.refreshHeader(); made(); settle()
            assertEquals(0, banners().size)
            assertEquals("nothing moved", top, view.contentHost.top)
            again()
            assertEquals(1, banners().size)
        }
        Home().late { leave(); comeBack() }
        // The screen was off, or Home Assistant's own page was over it. Nothing else tells the bar that.
        Home().late { banner(view).dispatchWindowVisibilityChanged(View.GONE); settle() }
        Home().late { view.visibility = View.GONE; settle(); view.visibility = View.VISIBLE; settle() }
    }

    /** Home made again on the spot (another theme, its live settings after the saved ones) is no opening. */
    @Test fun buildingHomeAgainMovesNothingEither() {
        fun VitroView.again() { setDashboard(dashboard!!.copy(), null); setUserTheme("another", true) }
        Home().apply { config = JSONObject().put("state", "STARTING") }.open {
            config = JSONObject().put("state", "RUNNING")
            view.again(); settle()
            assertEquals(0, banners().size)
            leave(); comeBack()
            assertEquals(1, banners().size)
            view.again(); settle()
            assertEquals("and one that's there stays", 1, banners().size)
        }
    }

    /** Android 9 calls the listeners before a frame it doesn't draw, with the window hidden: nobody has seen the cards by that. */
    @Test fun aFrameOfAHiddenWindowIsNotSeen() = Home().apply { config = JSONObject().put("state", "STARTING") }.open {
        val info = ReflectionHelpers.getField<Any>(view, "mAttachInfo")
        ReflectionHelpers.setField(info, "mWindowVisibility", View.GONE)
        banner(view).dispatchWindowVisibilityChanged(View.GONE)
        repeat(2) { view.viewTreeObserver.dispatchOnPreDraw() }
        config = JSONObject().put("state", "RUNNING"); view.refreshHeader()
        ReflectionHelpers.setField(info, "mWindowVisibility", View.VISIBLE)
        settle()
        assertEquals("with the first frame somebody sees", 1, banners().size)
    }

    private fun banner(view: VitroView) = all(view).filterIsInstance<HomeWelcomeBanner>().first()

    /** It doesn't come and go with a Home Assistant that starts again under it. */
    @Test fun onceThereItStaysWhileHomeAssistantStartsAgain() = Home().open {
        assertEquals(1, banners().size)
        config = JSONObject().put("state", "STARTING"); view.refreshHeader(); settle()
        assertEquals(1, banners().size)
        data["home"] = JSONObject().put("welcome_banner_dismissed", true); made(); settle()
        assertEquals("dismissed meanwhile", 0, banners().size)
    }

    /** The next start has it with the first cards, before Home Assistant says anything. */
    @Test fun aRestartGoesByWhatWasKept() {
        lateinit var saved: JSONObject
        Home().apply { data["core"] = JSONObject().put("onboarded_version", "2025.12.1").put("onboarded_date", "2025-12-24") }.open { saved = made()!! }
        assertEquals("only what it goes by", """{"home":{"welcome_banner_dismissed":false},"core":{"onboarded_version":"2025.12.1"}}""", saved.toString())
        Home().apply { kept = saved }.open {
            assertEquals(1, banners().size)
            assertEquals(emptyList<String>(), asked)
            made(); settle()
            assertEquals("the version is known", emptyList<String>(), asked)
            assertEquals(1, banners().size)
        }
        Home().apply { kept = saved; data["home"] = JSONObject().put("welcome_banner_dismissed", true) }.open {
            made(); settle()
            assertEquals("dismissed while the panel was off", 0, banners().size)
        }
        Home().apply { kept = JSONObject().put("home", JSONObject().put("welcome_banner_dismissed", false)).put("core", JSONObject().put("onboarded_version", "2026.4.0")) }
            .open { assertEquals(0, banners().size) }
    }

    /** It didn't say the version, and the bar was there: it is after a restart too. The question is asked again. */
    @Test fun aRestartGoesByARefusalToo() {
        lateinit var saved: JSONObject
        Home().apply { data["core"] = null }.open { assertEquals(1, banners().size); saved = made()!! }
        Home().apply { kept = saved; data["core"] = JSONObject().put("onboarded_version", "2026.4.0") }.open {
            assertEquals("with the first cards", 1, banners().size)
            made()
            assertEquals(listOf("core"), asked)
            leave(); comeBack()
            assertEquals("Home Assistant says it now: too new", 0, banners().size)
        }
    }

    /** Another sign-in, or another Home Assistant: what the last one said isn't its answer, also before Home hears of the change. */
    @Test fun aNewSessionIsAskedForItsOwnVersion() = Home().open {
        assertEquals(1, banners().size)
        assertFalse(view.header.welcome.versionWanted)
        view.useTestSession(testSession(store = view.store, haConfig = { config }))
        assertTrue(view.header.welcome.versionWanted)
        view.header.welcome.homeSettings(JSONObject(), HomeWelcomeRead.Answer.Settings(JSONObject().put("onboarded_version", "2025.12.1")))
        assertFalse("it's known now", view.header.welcome.versionWanted)
    }

    /** The disk was slow and Home Assistant quicker: only what it didn't say is taken from the last start. */
    @Test fun aLateDiskStillGivesTheVersion() = Home().apply { data["core"] = HaDashboardClient.DISCONNECTED }.open {
        assertEquals(0, banners().size)
        view.header.welcome.kept(JSONObject().put("home", JSONObject().put("welcome_banner_dismissed", true)).put("core", JSONObject().put("onboarded_version", "2025.12.1")))
        settle()
        assertEquals("nothing moves", 0, banners().size)
        leave(); comeBack()
        assertEquals("not dismissed, as Home Assistant said", 1, banners().size)
    }

    /** Beside a cutout, or a bar at the side: the color goes under it, the text and the button don't (HA's `--safe-area-inset-*`). */
    @Test fun itsContentKeepsClearOfTheScreensEdges() {
        val before = HaLocale.current
        try {
            for (language in listOf("en", "he")) for (path in listOf(null, "areas-lounge")) {
                HaLocale.set(before.copy(language = language))
                Home().open(path) {
                    val bars = android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(40, 24, 60, 0)).build()
                    view.dispatchApplyWindowInsets(bars); settle()
                    val (icon, _, button) = (0..2).map(banner()::getChildAt)
                    val (left, right) = if (language == "he") button to icon else icon to button
                    assertEquals("$language, $path", 40 + 16, leftIn(left, view))
                    assertEquals("$language, $path", view.width - 60 - 16, leftIn(right, view) + right.width)
                }
            }
        } finally { HaLocale.set(before) }
    }

    /** Home Assistant's page doesn't follow `home`'s settings: dismissed on a phone, it stays until the page loads again. */
    @Test fun dismissedElsewhereItGoesWhenHomeOpensAgain() = Home().open {
        data["home"] = JSONObject().put("welcome_banner_dismissed", true)
        view.refreshHeader(); settle()
        assertEquals(1, banners().size)
        assertEquals("read once", listOf("core"), asked)
        leave()
        assertEquals(0, banners().size)
        comeBack()
        assertEquals(0, banners().size)
        assertEquals(listOf("core", "home"), asked)
        leave(); comeBack()
        assertEquals("dismissed for good", listOf("core", "home"), asked)
    }

    /** The dashboard is cleared under it: for another sign-in, or while Home is made again for another role. */
    @Test fun itGoesWithTheDashboard() {
        Home().open { view.resetForServer(); settle(); assertEquals(0, banners().size) }
        Home().open {
            view.setDashboard(view.dashboard!!.copy(homeAccess = HomeAccess(JSONObject().put("id", "u").put("is_admin", true), 1)), null); settle()
            assertEquals(1, banners().size)
            view.clearHomeViews(); settle()
            assertEquals(0, banners().size)
        }
    }

    /** Back from Home Assistant's dialog it's gone. A member's "dismissed" is refused there, so for them it's back the next time. */
    @Test fun afterLearnMoreItsGoneAndHomeAssistantDecidesForTheNextTime() {
        for (saved in listOf(true, false)) Home().open {
            val opened = ArrayList<HeaderAction>()
            view.header.invokeAction = { opened += it }
            banner().button.performClick()
            assertEquals(listOf(HeaderAction.WELCOME), opened)
            assertEquals("still there while Home Assistant's page comes", 1, banners().size)
            view.visibility = View.GONE; settle()
            if (saved) data["home"] = JSONObject().put("welcome_banner_dismissed", true)
            hold = true
            view.visibility = View.VISIBLE; settle()
            assertEquals(0, banners().size)
            held.toList().forEach { it() }; hold = false; settle()
            assertEquals("nothing moves", 0, banners().size)
            leave(); comeBack()
            assertEquals(if (saved) 0 else 1, banners().size)
        }
    }

    @Test fun itsBelowTheHeaderOrARoomsToolbarAndThePageStartsBelowIt() {
        Home().open {
            assertEquals(px(56f), banner().top)
            assertEquals(px(48f), banner().height)
            assertEquals(px(104f), view.contentHost.top)
            view.hideHeader = true; view.refreshHeader(); settle()
            assertEquals("full screen", 0, banner().top)
            assertEquals(px(48f), view.contentHost.top)
        }
        Home().open("areas-lounge") {
            assertEquals("one, below the room's own toolbar", px(56f), banner().top)
            assertEquals(px(104f), (banner().parent as ViewGroup).let { it.getChildAt(it.indexOfChild(banner()) + 1) }.top)
        }
    }

    private fun checkRow(wrappedHeights: Map<String, Int> = emptyMap()) {
        val before = HaLocale.current
        try {
            for (language in listOf("en", "he")) {
                HaLocale.set(before.copy(language = language))
                val words = JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/locale/strings-$language.json")!!.readBytes().toString(Charsets.UTF_8))
                HaText.install(language, words.keys().asSequence().associateWith(words::getString))
                Home().open {
                    val bar = banner()
                    val (icon, text, button) = (0..2).map(bar::getChildAt)
                    fun start(v: View) = if (language == "he") bar.width - leftIn(v, bar) - v.width else leftIn(v, bar)
                    assertEquals(language, listOf(px(16f), px(48f)), listOf(start(icon), start(text)))
                    assertTrue("$language: at the end", abs(bar.width - px(16f) - start(button) - button.width) <= 1)
                    assertEquals(px(32f), button.height)
                    assertEquals("$language: both texts", listOf(true, true), listOf(text, (button as HaButton).labelView).map { (it as TextView).text.isNotEmpty() })
                    for (v in listOf(icon, text, button)) assertTrue("$language: centered", abs((v.top + v.bottom) - bar.height) <= 2)
                    assertEquals(view.headerTheme().primaryColor, (bar.background as ColorDrawable).color)
                    assertEquals(Color.WHITE, (text as TextView).currentTextColor)
                    // GeckoView's home-welcome-* at 1.5x. Both messages have two lines, with a taller fallback font in Hebrew.
                    wrappedHeights[language]?.let { height ->
                        settle(px(360f))
                        assertEquals(language, 2, text.lineCount)
                        assertEquals(language, height, bar.height)
                        // offsetHeight is 53 CSS px for English and 56 for Hebrew. The bar itself keeps the full last pixel.
                        assertEquals(language, if (language == "en") 163 else 168, view.contentHost.top)
                        settle(px(320f))
                        assertEquals(language, 2, text.lineCount)
                        assertEquals(language, height + px(40f), bar.height)
                        assertEquals(language, height, button.top)
                        assertEquals(language, if (language == "en") 223 else 228, view.contentHost.top)
                    }
                    // 200 for the text, 8, and the button need more than there is: a row of its own, at the end.
                    settle(px(300f))
                    assertTrue("$language: below, text to ${text.bottom}, button ${button.top}..${button.bottom} of ${bar.height}",
                        button.top >= text.bottom && abs(button.bottom + px(8f) - bar.height) <= 1)
                    assertTrue("$language: still at the end", abs(bar.width - px(16f) - start(button) - button.width) <= 1)
                    settle(px(480f))
                    assertTrue("$language: one row at 480", button.top < text.bottom)
                }
            }
        } finally { HaText.reset(); HaLocale.set(before) }
    }

    @Test fun itsRowAtOne() = checkRow()
    @Test @Config(qualifiers = "w960dp-h600dp-land-tvdpi") fun itsRowAtOneAndAThird() = checkRow()
    @Test @Config(qualifiers = "w960dp-h600dp-land-hdpi") fun itsRowAtOneAndAHalf() = checkRow(mapOf("en" to 80, "he" to 84))
    @Test @Config(qualifiers = "w960dp-h600dp-land-xhdpi") fun itsRowAtTwo() = checkRow()
    @Test @Config(qualifiers = "w960dp-h600dp-land-420dpi") fun itsRowAtTwoAndFiveEighths() = checkRow()
}
