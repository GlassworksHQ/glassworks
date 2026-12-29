/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
import android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
import android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.KeptViews
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.forEachCard
import dev.glassworks.engine.vitro.ui.rebuildForTheme
import dev.glassworks.engine.vitro.ui.scrollOnLayout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

/** Built views nobody looks at give their memory back ([KeptViews]), and come back as they were left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp") // the size it's measured at below
class KeptViewsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    /** A stand-in for a web card: what matters here is that it's one, and whether its page was closed. */
    private class Web(context: android.content.Context, override val islandConfig: CardConfig) : View(context), IslandCard {
        var released = false
        override fun holds(pages: Set<dev.glassworks.engine.Page>) = false
        override fun setShown(shown: Boolean) = Unit
        override fun handOff(): WebIslandCardView.Island? = null
        override fun release() { released = true }
    }

    private val webs = ArrayList<Web>()

    /** Four views: home (0), long (1), lights (2) and [last] (3). Home is the panel's. */
    private fun page(
        last: String = """{"type":"markdown","content":"Last"}""",
        home: String = """{"type":"markdown","content":"Home"}""",
        lastSubview: Boolean = false,
    ): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(fetchHistory = { _, _, done -> done(emptyMap()) })
        vv.testCards = { card, ctx -> if (card.type == "custom:web") Web(ctx.context, card).also { webs += it } else null }
        vv.keptViews.home = { 0 }
        val long = longCards()
        fun view(name: String, cards: String) = """{"title":"$name","path":"$name","subview":${lastSubview && name == "last"},"cards":[$cards]}"""
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[${view("home", home)},${view("long", long)},
            ${view("lights", """{"type":"tile","entity":"light.porch"}""")},${view("last", last)}]}""")), "home")
        activity.setContentView(vv)
        settle(vv)
        return vv
    }

    private fun longCards() = (1..40).joinToString(",") { """{"type":"markdown","content":"Card $it\n\nA line\n\nAnother line"}""" }

    private fun settle(vv: VitroView) {
        repeat(3) {
            ShadowLooper.idleMainLooper()
            vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1440, 720)
        }
        ShadowLooper.idleMainLooper()
    }

    private fun VitroView.go(path: String) { navigateToView(path); settle(this) }
    private fun minutes(n: Long) = ShadowLooper.idleMainLooper(n * 60 + 1, TimeUnit.SECONDS)

    /** Android's signal, as a message on the main thread. */
    private fun VitroView.trim(level: Int) {
        mainHandler.post { keptViews.lowMemory(level) }
        ShadowLooper.idleMainLooper()
    }

    /** The to-do card's field in built view [index]. */
    private fun VitroView.field(index: Int): EditText {
        fun find(v: View): EditText? = v as? EditText ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(viewCache[index]!!)!!
    }

    private val VitroView.kept get() = viewCache.keys.toSet()

    @Test
    fun aViewGoesHalfAnHourAfterItLeftAndTheLastVisitedStays() {
        val vv = page()
        vv.go("long"); vv.go("lights"); vv.go("home")
        assertEquals(setOf(0, 1, 2), vv.kept)
        minutes(29)
        assertEquals("not before its time", setOf(0, 1, 2), vv.kept)
        minutes(1)
        assertEquals(setOf(0, 2), vv.kept)
        assertEquals("its tree is out of the page too", 2, vv.contentHost.childCount)
        minutes(600)
        assertEquals("the one visited last stays", setOf(0, 2), vv.kept)
    }

    @Test
    fun theHomeViewStaysWhileAnotherIsOnScreen() {
        val vv = page()
        vv.go("long"); vv.go("lights")
        minutes(40)
        vv.trim(TRIM_MEMORY_RUNNING_LOW)
        assertEquals(setOf(0, 2), vv.kept)
        val home = vv.viewCache[0]
        vv.go("home")
        assertEquals("it's the same tree, there at once", home, vv.viewCache[0])
    }

    @Test
    fun aTabVisitStartsAtTheTopButBackStillRestoresThePreviousView() {
        val vv = page()
        fun tab(name: String) { assertTrue(vv.openViewAsTab(name)); settle(vv) }
        tab("long")
        val first = vv.currentScroll()!!
        first.scrollTo(0, 600)
        tab("lights")
        assertTrue(vv.goBack())
        settle(vv)
        assertEquals(600, first.scrollY)
        tab("home")
        vv.scrollOnLayout(first, 700)
        tab("long")
        first.requestLayout()
        settle(vv)
        assertEquals(first, vv.currentScroll())
        assertEquals(0, first.scrollY)
        first.scrollTo(0, 600)
        tab("home")
        vv.keptViews.drop(1)
        tab("long")
        assertNotSame(first, vv.currentScroll())
        assertEquals(0, vv.currentScroll()!!.scrollY)
    }

    @Test
    fun theLastNativeTabOpensAgainFromAWebView() {
        val vv = page()
        vv.go("long")
        val scroll = vv.currentScroll()!!
        scroll.scrollTo(0, 400)
        vv.onViewLink = { it.path == "lights" }
        vv.openViewAsTab("lights")
        settle(vv)
        assertEquals(2, vv.webViewIndex)
        assertEquals(1, vv.currentViewIndex)
        vv.openViewAsTab("long")
        settle(vv)
        assertNull(vv.webViewIndex)
        assertEquals(scroll, vv.currentScroll())
        assertEquals(0, scroll.scrollY)
    }

    @Test
    fun onlyOctoberScrollsUpOnTappingTheSelectedTab() {
        for (month in 10..12) {
            val vv = page()
            vv.setThemes(ThemeCatalog(haVersion = "2026.$month.1"))
            vv.go("long")
            val scroll = vv.currentScroll()!!
            scroll.scrollTo(0, 600)
            vv.openViewAsTab("long")
            settle(vv)
            assertEquals("2026.$month", if (month == 10) 0 else 600, scroll.scrollY)
        }
    }

    @Test
    fun aTabWithAnUnsentDraftKeepsItsPlaceEvenAfterEviction() {
        val vv = page(last = "$TODO,${longCards()}")
        vv.go("last")
        vv.field(3).setText("Milk")
        vv.currentScroll()!!.scrollTo(0, 400)
        assertEquals("draft view scrolls", 400, vv.currentScroll()!!.scrollY)
        for (drop in listOf(false, true)) {
            vv.go("home")
            if (drop) vv.keptViews.drop(3)
            vv.openViewAsTab("last")
            settle(vv)
            assertEquals("Milk", vv.field(3).text.toString())
            assertEquals("draft after drop=$drop", 400, vv.currentScroll()!!.scrollY)
        }
    }

    @Test
    fun aFreshDashboardActionResetsTabsAndSubviewsButBackRestoresBoth() {
        val vv = page(last = longCards(), lastSubview = true)
        for (path in listOf("last", "long")) {
            vv.go(path)
            val scroll = vv.currentScroll()!!
            scroll.scrollTo(0, 400)
            assertEquals("can scroll $path", 400, scroll.scrollY)
            vv.go("home")
            assertTrue(vv.goBack())
            settle(vv)
            assertEquals("Back to $path", 400, vv.currentScroll()!!.scrollY)
            vv.go("home")
            vv.navigateToView(path, freshVisit = true)
            settle(vv)
            assertEquals(scroll, vv.currentScroll())
            assertEquals(path, 0, scroll.scrollY)
        }
    }

    @Test
    fun aDroppedViewComesBackWhereItWasScrolled() {
        val vv = page()
        vv.go("long")
        val before = vv.currentScroll()!!
        before.scrollTo(0, 600)
        assertEquals("the view is tall enough to scroll", 600, before.scrollY)
        vv.go("lights"); vv.go("home")
        minutes(31)
        assertEquals(setOf(0, 2), vv.kept)
        vv.go("long")
        assertNotSame("it was built again", before, vv.currentScroll())
        assertEquals(600, vv.currentScroll()!!.scrollY)
        // As a kept view: left at the top, it comes back at the top.
        vv.currentScroll()!!.scrollTo(0, 0)
        vv.go("lights"); vv.go("home")
        minutes(31)
        vv.go("long")
        assertEquals(0, vv.currentScroll()!!.scrollY)
    }

    @Test
    fun anotherThemeLeavesEveryViewWhereItWasScrolled() {
        val vv = page()
        vv.go("long")
        val before = vv.currentScroll()!!
        before.scrollTo(0, 600)
        vv.rebuildForTheme()
        settle(vv)
        assertNotSame("it was built again", before, vv.currentScroll())
        assertEquals("the one on screen", 600, vv.currentScroll()!!.scrollY)
        vv.go("home")
        vv.rebuildForTheme()
        settle(vv)
        assertEquals(setOf(0), vv.kept)
        vv.go("long")
        assertEquals("one that isn't", 600, vv.currentScroll()!!.scrollY)
    }

    @Test
    fun lowMemoryDropsAllButHomeAtOnce() {
        val vv = page()
        vv.go("long"); vv.go("lights"); vv.go("home")
        vv.trim(TRIM_MEMORY_RUNNING_MODERATE)
        vv.trim(TRIM_MEMORY_UI_HIDDEN)
        assertEquals("neither says that memory runs low", setOf(0, 1, 2), vv.kept)
        vv.trim(TRIM_MEMORY_RUNNING_LOW)
        assertEquals("the last visited too", setOf(0), vv.kept)
        // That was for then: views left later have their time.
        vv.go("long"); vv.go("lights"); vv.go("home")
        minutes(5)
        assertEquals(setOf(0, 1, 2), vv.kept)
    }

    @Test
    fun aViewWithWebCardsGoesOnlyWhenMemoryRunsLow() {
        val vv = page(last = """{"type":"custom:web"}""")
        vv.go("last"); vv.go("lights"); vv.go("home")
        minutes(60)
        assertEquals(setOf(0, 2, 3), vv.kept)
        assertTrue(webs.none { it.released })
        vv.trim(TRIM_MEMORY_RUNNING_LOW)
        assertEquals(setOf(0), vv.kept)
        assertTrue("its page is closed", webs.single().released)
    }

    @Test
    fun aViewWithTextSomebodyTypedStays() {
        val vv = page(last = TODO)
        vv.go("last")
        val field = vv.field(3)
        field.setText("Milk")
        vv.go("lights"); vv.go("home")
        minutes(60)
        assertEquals(setOf(0, 2, 3), vv.kept)
        field.setText("")
        vv.go("lights"); vv.go("home")
        minutes(31)
        assertEquals("sent: it goes like any other", setOf(0, 2), vv.kept)
    }

    /** Memory that runs low takes the view all the same, and so do three others somebody opens: the text comes back with it. */
    @Test
    fun textThatWasntSentComesBackWithItsView() {
        val vv = page(last = TODO)
        vv.go("last")
        vv.field(3).setText("Milk")
        vv.go("lights"); vv.go("home")
        vv.trim(TRIM_MEMORY_RUNNING_LOW)
        assertEquals(setOf(0), vv.kept)
        vv.go("last")
        assertEquals("Milk", vv.field(3).text.toString())
        vv.go("long"); vv.go("lights")
        assertEquals("home stays, the oldest other one makes room", setOf(0, 1, 2), vv.kept)
        vv.go("last")
        assertEquals("Milk", vv.field(3).text.toString())
        // Sent since: it doesn't come back a second time.
        vv.field(3).setText("")
        vv.go("lights"); vv.go("home")
        vv.trim(TRIM_MEMORY_RUNNING_LOW)
        vv.go("last")
        assertEquals("", vv.field(3).text.toString())
    }

    @Test
    fun eachOfTwoEqualCardsGetsItsOwnTextBack() {
        val vv = page(last = "$TODO,$TODO")
        fun fields(): List<EditText> {
            val found = ArrayList<EditText>()
            fun find(v: View) { if (v is EditText) found += v else if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i)) }
            find(vv.viewCache[3]!!)
            return found
        }
        vv.go("last")
        assertEquals(2, fields().size)
        fields()[1].setText("Milk")
        vv.go("home")
        vv.trim(TRIM_MEMORY_RUNNING_LOW)
        vv.go("last")
        assertEquals(listOf("", "Milk"), fields().map { it.text.toString() })
    }

    /** After an item is added its field keeps the focus, on some Androids for good (review of the first version). */
    @Test
    fun aFieldThatOnlyHasTheFocusHoldsNothingUp() {
        val vv = page(home = TODO)
        vv.go("long"); vv.go("lights"); vv.go("home")
        assertTrue(vv.field(0).requestFocus())
        minutes(31)
        assertEquals("by time", setOf(0, 2), vv.kept)
        vv.go("long"); vv.go("home")
        assertTrue(vv.field(0).requestFocus())
        vv.field(0).setText("Mi")
        vv.trim(TRIM_MEMORY_RUNNING_LOW)
        assertEquals("and when memory runs low, even as somebody types", setOf(0), vv.kept)
        assertEquals("Mi", vv.field(0).text.toString())
    }

    /** `BACKGROUND` only says that another app is in front, and on Android 14 it's all an app hears. */
    @Test
    fun androidsOwnSignalArrivesAndAnAppSwitchIsNone() {
        val vv = page()
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val end = dev.glassworks.engine.vitro.ui.VitroPageCallbacks.register(activity, {}, {}, {}, vv.keptViews)
        vv.go("long"); vv.go("lights"); vv.go("home")
        fun say(level: Int) { vv.mainHandler.post { app.onTrimMemory(level) }; ShadowLooper.idleMainLooper() }
        say(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(setOf(0, 1, 2), vv.kept)
        say(TRIM_MEMORY_RUNNING_LOW)
        assertEquals(setOf(0), vv.kept)
        vv.go("long"); vv.go("home")
        vv.mainHandler.post { app.onLowMemory() }
        ShadowLooper.idleMainLooper()
        assertEquals(setOf(0), vv.kept)
        end()
        vv.go("long"); vv.go("home")
        say(TRIM_MEMORY_RUNNING_LOW)
        assertEquals("the page has ended", setOf(0, 1), vv.kept)
    }

    /** A clock that moves with each look at it: one card a slice. */
    private fun VitroView.slowly() { var t = 0L; keptViews.clock = { t += 5; t } }

    private fun VitroView.cardsIn(tree: View): Int { var n = 0; forEachCard(tree) { n++ }; return n }

    @Test
    fun aViewLeavesOverManyFramesAndHearsNothingMeanwhile() {
        val vv = page()
        val idle = store.listenerCount("light.porch")
        vv.go("lights"); vv.go("long"); vv.go("home")
        vv.slowly()
        val long = vv.viewCache[1]!!
        vv.keptViews.drop(1)
        vv.keptViews.drop(2)
        assertEquals("neither listens any more, with every card still on the page", idle, store.listenerCount("light.porch"))
        assertEquals(40, vv.cardsIn(long))
        ShadowLooper.idleMainLooper(17, TimeUnit.MILLISECONDS)
        val left = vv.cardsIn(long)
        assertTrue("some are gone, not all: $left", left in 20..39)
        minutes(1)
        assertNull("then it's off the page", long.parent)
        assertEquals(1, vv.contentHost.childCount)
    }

    /** An auto-entities card makes a card for each light, a web page here: not for one that comes while its view leaves. */
    @Test
    fun aLeavingViewMakesNoNewCards() {
        fun light(id: String) = store.putLocal(EntityState(id, "on", emptyMap()))
        light("light.one")
        val vv = page(last = """{"type":"custom:auto-entities","card":{"type":"grid"},"card_param":"cards","filter":{"include":[{"domain":"light","options":{"type":"custom:web"}}]}}""")
        vv.go("last")
        assertEquals("the card is made", 1, webs.size)
        light("light.two")
        settle(vv)
        val made = webs.size
        assertTrue("and follows the lights: $made", made > 1)
        vv.go("lights"); vv.go("home")
        vv.slowly()
        val tree = vv.viewCache[3]!!
        vv.keptViews.drop(3)
        light("light.three")
        assertTrue("the view is still on the page", tree.parent != null)
        minutes(1)
        assertEquals(made, webs.size)
        assertTrue(webs.all { it.released })
        assertNull(tree.parent)
    }

    @Test
    fun aPageThatEndsWhileAViewLeavesIsLeftAlone() {
        val vv = page()
        vv.go("long"); vv.go("home")
        vv.slowly()
        val long = vv.viewCache[1]!!
        vv.keptViews.drop(1)
        ShadowLooper.idleMainLooper(17, TimeUnit.MILLISECONDS)
        val left = vv.cardsIn(long)
        assertTrue(left in 20..39)
        vv.keptViews.stop()
        minutes(1)
        assertEquals("nothing goes on", left, vv.cardsIn(long))
    }

    /** Somebody opens a dropped view and leaves before all of it is built: the next time it's still where it was. */
    @Test
    fun aPlaceOutlivesABuildThatWasLeft() {
        val vv = page()
        vv.go("long")
        vv.currentScroll()!!.scrollTo(0, 600)
        vv.go("lights"); vv.go("home")
        vv.trim(TRIM_MEMORY_RUNNING_LOW)
        // Built in slices, 5 ms a look at the clock.
        var t = 0L
        vv.scheduler.sliceClock = { t += 5; t }
        vv.navigateToView("long")
        assertTrue("still being built", vv.scheduler.building != null)
        vv.navigateToView("home")
        settle(vv)
        vv.go("long")
        assertEquals(600, vv.currentScroll()!!.scrollY)
    }

    @Test
    fun nothingGoesUnderAFingerOrASheet() {
        val vv = page()
        vv.go("long"); vv.go("lights"); vv.go("home")
        vv.session!!.stateDraws.touched(true)
        minutes(32)
        assertEquals("a finger is down", setOf(0, 1, 2), vv.kept)
        vv.openMoreInfo("light.porch")
        vv.session!!.stateDraws.touched(false)
        minutes(1)
        assertEquals("More Info is open", setOf(0, 1, 2), vv.kept)
        vv.closeMoreInfo()
        minutes(1)
        assertEquals(setOf(0, 2), vv.kept)
    }

    @Test
    fun nothingOfADroppedViewIsLeft() {
        val vv = page()
        val idle = store.listenerCount("light.porch")
        vv.go("lights")
        assertTrue(store.listenerCount("light.porch") > idle)
        val tree = WeakReference(vv.viewCache[2])
        vv.go("long"); vv.go("home")
        minutes(31)
        assertEquals("nothing listens for its lights", idle, store.listenerCount("light.porch"))
        for (i in 0 until 40) {
            if (tree.get() == null) break
            System.gc()
            Thread.sleep(25)
            ShadowLooper.idleMainLooper()
        }
        assertNull("the view itself is gone", tree.get())
    }

    @Test
    fun cardModLetsGoOfTheThemesOfEvictedViews() {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession()
        // Unstyled views now share one profile. More than eight named themes force real evictions.
        vv.setThemes(ThemeCatalog(themes = (0..9).associate { "Room $it" to
            ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#00000$it")) }))
        val views = (0..9).joinToString(",") {
            """{"path":"v$it","theme":"Room $it","cards":[{"type":"markdown","content":"Room $it","card_mod":{"style":"ha-card { color: var(--primary-color); }"}}]}"""
        }
        val themes = ArrayList<WeakReference<ResolvedTheme>>()
        val maps = ArrayList<WeakReference<Map<String, String>>>()
        vv.onThemeResolved = { themes += WeakReference(it); maps += WeakReference(it.vars) }
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$views]}""")), "v0")
        activity.setContentView(vv)
        settle(vv)
        for (i in 1 until 40) {
            vv.go("v${i % 10}")
            // Navigation and taking a dropped tree apart both leave work for later frames.
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        }
        assertEquals(40, themes.size)
        assertEquals(setOf(7, 8, 9), vv.kept)
        // Three trees are mounted. Eight themes stay warm, so the first 32 must be collectible.
        val warm = 8
        assertNotSame(themes[0].get(), themes.last().get())
        val old = themes.dropLast(warm) + maps.dropLast(warm)
        for (i in 0 until 40) {
            System.gc()
            if (old.none { it.get() != null }) break
            Thread.sleep(25)
            ShadowLooper.idleMainLooper()
        }
        assertEquals("themes left after eviction", 0, themes.dropLast(warm).count { it.get() != null })
        assertEquals("variable maps left after eviction", 0, maps.dropLast(warm).count { it.get() != null })
    }

    /** Its cards leave a few at a time; the view can be opened again meanwhile, and is a new one. */
    @Test
    fun aViewOpenedAgainWhileItsOldCardsLeaveIsWhole() {
        val vv = page()
        vv.go("long")
        val old = vv.viewCache[1]!!
        vv.go("lights"); vv.go("home")
        vv.session!!.stateDraws.touched(false)
        vv.keptViews.drop(1)
        assertTrue("its cards are still there, hidden", old.parent != null && old.visibility == View.GONE)
        vv.session!!.stateDraws.touched(true)
        vv.go("long")
        assertNotSame(old, vv.viewCache[1])
        var cards = 0
        vv.forEachCard(vv.viewCache[1]!!) { cards++ }
        assertEquals("all of the new one's", 40, cards)
        vv.session!!.stateDraws.touched(false)
        minutes(1)
        assertNull("the old one is gone", old.parent)
        assertEquals("and no other view is hurt", setOf(0, 1, 2), vv.kept)
    }

    @Test
    fun aPageThatEndsLeavesNoTimer() {
        val vv = page()
        vv.go("long"); vv.go("home")
        vv.keptViews.stop()
        minutes(40)
        assertEquals("nothing looks any more", setOf(0, 1), vv.kept)
        // Nor does a drop that was only waiting for a quiet moment as the page ended, or a signal that comes too late.
        val other = page()
        other.go("long"); other.go("lights"); other.go("home")
        other.mainHandler.post { other.keptViews.lowMemory(TRIM_MEMORY_RUNNING_LOW); other.keptViews.stop() }
        minutes(40)
        other.trim(TRIM_MEMORY_RUNNING_LOW)
        assertEquals(setOf(0, 1, 2), other.kept)
    }

    @Test
    fun theHomeViewIsTheOneThePanelsAddressOpens() {
        val dash = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject().put("path", "a")).put(JSONObject().put("path", "b"))))
        val shown = "http://homeassistant.local:8123" to "dashboard-wall"
        assertEquals(1, viewOf("http://homeassistant.local:8123/dashboard-wall/b", shown, dash, null))
        assertEquals("without a view it's the first", 0, viewOf("http://homeassistant.local:8123/dashboard-wall", shown, dash, null))
        assertNull("another dashboard", viewOf("http://homeassistant.local:8123/lovelace/b", shown, dash, null))
        assertNull(viewOf(null, shown, dash, null))
    }

    private companion object {
        const val TODO = """{"type":"todo-list","entity":"todo.shopping"}"""
    }
}
