/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.SidebarLive
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.SidebarLiveRow
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** A row of the app's that tells how something goes on ([SidebarRow.live]): it comes, changes and goes, and the other rows stay where they are. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SidebarLiveRowTest {
    private val ref = JSONObject(File("src/test/resources/dev/glassworks/engine/vitro/dashboard-sidebar.json").readText())
    private val panels = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", ref.get("panels")))).sidebar

    private class News(override var label: String = "Update Glassworks", override var under: String = "Version 1.3.1, 85 MB", override var percent: Int? = null) : SidebarLive {
        val heard = mutableListOf<() -> Unit>()
        override fun listen(changed: () -> Unit) { heard += changed }
        override fun unlisten(changed: () -> Unit) { heard -= changed }
        fun say(label: String, under: String, percent: Int? = null) {
            this.label = label; this.under = under; this.percent = percent
            heard.toList().forEach { it() }
        }
    }

    @After fun reset() {
        Language.reset()
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        HaText.reset()
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private val own = listOf(SidebarRow("settings", "Glassworks", "M2,2H22V22H2Z") {}, SidebarRow("app", "Home Assistant app", "M4,4H20V20H4Z", leaves = true) {})
    private fun row(news: News, open: () -> Unit = {}) = SidebarRow("update", "", "M5,18H19V20H5Z", live = news) { open() }

    private fun sidebar(width: Int, height: Int, count: Int = 5, dock: String = "docked", check: (VitroView, (List<SidebarRow>) -> Unit) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            var rows = own
            owner.sidebar.panels = { panels.take(count) }
            owner.sidebar.appRows = { rows }
            activity.get().setContentView(owner)
            fun layout() {
                ShadowLooper.idleMainLooper()
                owner.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                owner.layout(0, 0, width, height)
            }
            layout()
            if (width <= 870 || dock == "auto") { owner.sidebar.toggle(); layout(); owner.sidebar.motion.animator?.end(); layout() }
            check(owner) { next -> rows = next; owner.sidebar.refresh(); layout() }
        }
    }

    private fun VitroView.places() = all(sidebar).filter { it.tag is String && it !is SidebarLiveRow }
        .associate { v -> v.tag as String to IntArray(2).also(v::getLocationInWindow).toList() + v.width + v.height }

    @Test fun nothingElseMovesAsItComesAndGoes() {
        for ((width, height, dock) in listOf(Triple(412, 800, "docked"), Triple(320, 568, "docked"), Triple(1000, 640, "docked"), Triple(1000, 640, "auto"))) {
            sidebar(width, height, dock = dock) { owner, show ->
                val before = owner.places()
                assertTrue(before.keys.containsAll(listOf("notifications", "app:settings", "profile")))
                show(listOf(row(News())) + own)
                val live = all(owner.sidebar).filterIsInstance<SidebarLiveRow>().single()
                assertEquals("$width x $height $dock", before, owner.places())
                val at = IntArray(2).also(live::getLocationInWindow)[1]
                assertTrue("over the rows that stand on the bottom", at + live.height <= before.getValue("notifications")[1])
                show(own)
                assertEquals(before, owner.places())
            }
        }
    }

    @Test @Config(qualifiers = "w800dp-h360dp-mdpi")
    fun onALowScreenItIsTheLastThatScrolls() = sidebar(800, 360) { owner, show ->
        val before = owner.places()
        show(listOf(row(News())) + own)
        assertEquals(before, owner.places())
        val live = all(owner.sidebar).filterIsInstance<SidebarLiveRow>().single()
        assertTrue(generateSequence(live.parent) { it.parent }.any { it is ScrollView })
    }

    @Test fun itsWordsChangeInPlaceAndATapOpensIt() = sidebar(412, 800) { owner, show ->
        val news = News()
        var opened = 0
        show(listOf(row(news) { opened++ }) + own)
        val live = all(owner.sidebar).filterIsInstance<SidebarLiveRow>().single()
        val panel = owner.sidebar.panelView
        assertEquals("Update Glassworks, Version 1.3.1, 85 MB", live.contentDescription)
        for (percent in 0..100 step 10) news.say("Downloading the update", "Version 1.3.1", percent)
        show(listOf(row(news) { opened++ }) + own)
        assertEquals("Downloading the update, Version 1.3.1", all(owner.sidebar).filterIsInstance<SidebarLiveRow>().single().contentDescription)
        assertEquals(1, news.heard.size)
        all(owner.sidebar).filterIsInstance<SidebarLiveRow>().single().performClick()
        assertEquals(1, opened)
        assertTrue("the settings lie over it", owner.sidebar.open)
        owner.sidebar.selectionChanged()
        assertFalse(panel == null)
        show(own)
        assertTrue("nobody listens any more", news.heard.isEmpty())
    }

    @Test fun whatItSaysNeverBuildsTheSidebarAgain() = sidebar(1000, 640) { owner, show ->
        val news = News()
        val rows = listOf(row(news)) + own
        show(rows)
        val panel = owner.sidebar.panelView
        news.say("Downloading the update", "Version 1.3.1", 50)
        owner.sidebar.selectionChanged()
        owner.measure(MeasureSpec.makeMeasureSpec(1000, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
        owner.layout(0, 0, 1000, 640)
        assertSame(panel, owner.sidebar.panelView)
    }

    @Test fun itFitsInEveryLanguageAlsoFromTheRight() {
        val words = Catalog("pocket")
        for (page in listOf("en", "he")) for (language in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
            Language.setProfile(language)
            HaLocale.set(FrontendLocale(language = page), notify = false)
            sidebar(320, 568) { owner, show ->
                val about = words("pocket.update.about", "version" to "1.10.0-beta.12", "size" to words("pocket.update.size", "size" to 184))
                for (key in listOf("title", "downloading", "allow.short", "install.short", "installing", "again")) {
                    val news = News(words("pocket.update.$key"), if (key == "downloading") words("pocket.update.closes") else about, 40)
                    show(listOf(row(news)) + own)
                    val live = all(owner.sidebar).filterIsInstance<SidebarLiveRow>().single()
                    for (t in all(live).filterIsInstance<TextView>()) {
                        val where = "$page $language: ${t.text}"
                        assertTrue(where, t.text.isNotEmpty() && !t.text.startsWith("pocket."))
                        for (i in 0 until t.layout.lineCount) assertEquals("$where: cut", 0, t.layout.getEllipsisCount(i))
                        assertTrue("$where: too tall", t.layout.height <= t.height)
                        val left = IntArray(2).also(t::getLocationInWindow)[0] - IntArray(2).also(live::getLocationInWindow)[0]
                        assertTrue("$where: outside its row", left >= 0 && left + t.width <= live.width)
                    }
                }
            }
        }
    }

    /** The bar fills from where the page starts. */
    @Test fun theBarFillsFromThePagesStart() {
        for (page in listOf("en", "he")) {
            HaLocale.set(FrontendLocale(language = page), notify = false)
            sidebar(412, 800) { owner, show ->
                show(listOf(row(News(percent = 30))) + own)
                val live = all(owner.sidebar).filterIsInstance<SidebarLiveRow>().single()
                val image = Bitmap.createBitmap(live.width, live.height, Bitmap.Config.ARGB_8888)
                live.draw(Canvas(image))
                val y = live.height - 5
                val start = android.graphics.Color.alpha(image.getPixel(20, y))
                val end = android.graphics.Color.alpha(image.getPixel(live.width - 20, y))
                assertTrue("$page: $start, $end", if (page == "en") start > end else end > start)
            }
        }
    }
}
