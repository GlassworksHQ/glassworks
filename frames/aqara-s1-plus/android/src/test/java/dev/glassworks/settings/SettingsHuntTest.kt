/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.i18n.Language
import dev.glassworks.manage.PanelActions
import dev.glassworks.manage.PanelStatus
import dev.glassworks.manage.Tile
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.Uplight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a walk through the whole menu found (2027-01-01): typed values, where the page stays, and what it says. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SettingsHuntTest {
    private val prefs get() = KioskPrefs(RuntimeEnvironment.getApplication())

    private val bakeOn = Uplight.bakeOn

    @After fun asItWas() { Language.reset(); Uplight.bakeOn = bakeOn }

    private fun open(overview: KioskSettingsOverlay.Overview? = null, model: (android.content.Context) -> KioskSettingsOverlay.Model): KioskSettingsOverlay {
        val a = Mockup.activity()
        val o = KioskSettingsOverlay(a).apply { this.overview = overview; reload = { model(a) } }
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(model(a))
        Mockup.idle()
        return o
    }

    private fun menu() = open { a -> MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true))) }

    private fun one(items: () -> List<SettingsItem>) = open { KioskSettingsOverlay.Model(listOf(SettingsSection("test", "Test", items())), "1.3") }

    private fun views(o: View): Sequence<View> = sequence { yield(o); if (o is ViewGroup) for (i in 0 until o.childCount) yieldAll(views(o.getChildAt(i))) }
    private fun says(o: View) = views(o).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun settle() { repeat(20) { Mockup.idle(); Thread.sleep(5) } }
    private fun scroll(o: View) = views(o).filterIsInstance<ScrollView>().single { it.isShown && it.isVerticalScrollBarEnabled }
    private fun field(o: KioskSettingsOverlay) = views(o.previewSheet()!!).filterIsInstance<EditText>().first { it.isShown }
    private fun press(o: KioskSettingsOverlay, label: String) { Mockup.label(o.previewSheet()!!, label).performClick(); settle() }

    /** Types as a keyboard does, through the field's own filters: Android's decimal field dropped the comma there. */
    private fun type(o: KioskSettingsOverlay, title: String, text: String) {
        o.previewEdit(title)
        val f = field(o)
        f.setText("")
        for (c in text) f.append(c.toString())
    }

    private val restart get() = KioskSettingsOverlay.RESTART_TEXT

    @Test fun zoomTakesACommaAndAPoint() {
        for ((language, save) in listOf("en" to "Save", "de" to "Speichern")) for (typed in listOf("1,25", "1.25")) {
            Language.setProfile(language)
            prefs.zoom = 0f
            val o = menu()
            o.previewSection("dashboard"); Mockup.idle()
            type(o, "Zoom", typed)
            assertEquals("$language: nothing typed is lost", typed, field(o).text.toString())
            press(o, save)
            assertEquals("$language $typed", 1.25f, prefs.zoom, 0f)
        }
    }

    @Test fun trustedAddressesKeepTheirHosts() {
        val o = menu()
        o.previewSection("dashboard"); Mockup.idle()
        type(o, "Trusted HTTP addresses", "http://192.0.2.20:8080 192.0.2.21")
        press(o, "Save")
        assertEquals("192.0.2.20, 192.0.2.21", prefs.extraSecureHosts)
        assertTrue("${prefs.secureHosts()}", prefs.secureHosts().containsAll(listOf("192.0.2.20", "192.0.2.21")))
        type(o, "Trusted HTTP addresses", "<camera>")
        press(o, "Save")
        assertTrue("says what to type", says(o).any { it.startsWith("Enter addresses like") })
        assertEquals("192.0.2.20, 192.0.2.21", prefs.extraSecureHosts)
    }

    /** What an older version saved counts for no more than it did, and saving it as it stands makes it count. */
    @Test fun anOldTrustedAddressCountsOnceItsSavedAgain() {
        prefs.extraSecureHosts = "http://user:pw@192.0.2.20:8080"
        assertFalse("192.0.2.20" in prefs.secureHosts())
        val o = menu()
        o.previewSection("dashboard"); Mockup.idle()
        o.previewEdit("Trusted HTTP addresses")
        assertEquals("http://user:pw@192.0.2.20:8080", field(o).text.toString())
        press(o, "Save")
        assertEquals("192.0.2.20", prefs.extraSecureHosts)
        assertTrue("192.0.2.20" in prefs.secureHosts())
    }

    @Test fun aPreviewSaysWhatIsKept() {
        val row = MenuFixture.model(Mockup.activity(), radioDefinition(Mockup.activity(), FixedReadout(null, running = true))).sections.single { it.id == "dashboard" }
            .items.filterIsInstance<SettingsItem.Text>().single { it.title == "Trusted HTTP addresses" }
        val said = dev.glassworks.pane.SettingsChange.validate(row, "http://user:pw@NAS.local:8080 192.0.2.21") as dev.glassworks.pane.SettingsChange.Validation.Ok
        assertEquals("nas.local, 192.0.2.21" to "nas.local, 192.0.2.21", said.normalized to said.shown)
    }

    @Test fun onlyAChangeAsksForARestart() {
        prefs.zoom = 0f; prefs.vitroEnabled = false
        val o = menu()
        o.previewSection("dashboard"); Mockup.idle()
        o.previewEdit("Zoom"); press(o, "Save")
        assertFalse("saved as it was", restart in says(o))
        type(o, "Zoom", "1.5"); press(o, "Save")
        assertTrue(restart in says(o))
        type(o, "Zoom", ""); press(o, "Save")
        assertFalse("put back", restart in says(o))
        fun vitro() = views(o).filterIsInstance<Glass.Toggle>().single { it.contentDescription == CoreSettings.VITRO_TITLE }
        vitro().performClick(); settle()
        assertTrue(restart in says(o))
        vitro().performClick(); settle()
        assertFalse("off again", restart in says(o))
    }

    /** What the app started with is what counts: Home Assistant or Manage may have changed it before the menu opened, or while it is. */
    @Test fun theRestartBannerComparesWithTheStart() {
        prefs.zoom = 1f; prefs.vitroEnabled = false; prefs.extraSecureHosts = "nas"
        AtStart.take(prefs)
        prefs.zoom = 2f // Home Assistant's number
        val o = open { a -> MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true))) }
        o.changedSinceStart = { AtStart.changed(prefs) }
        o.previewSection("dashboard"); Mockup.idle()
        assertTrue("changed before the menu opened", restart in says(o))
        type(o, "Zoom", "1"); press(o, "Save")
        assertFalse("back to what it started with", restart in says(o))
        prefs.extraSecureHosts = "nas, 192.0.2.20" // on Manage, with the menu open
        o.refresh(); Mockup.idle()
        assertTrue(restart in says(o))
        prefs.extraSecureHosts = "nas"
        o.refresh(); Mockup.idle()
        assertFalse(restart in says(o))
        prefs.urlSetting = "http://192.0.2.10:8123"
        AtStart.loads(prefs)
        prefs.urlSetting = "http://192.0.2.10:8123/lovelace/wall"
        assertFalse("another dashboard of the same home", AtStart.changed(prefs))
        prefs.urlSetting = "http://192.0.2.11:8123"
        assertTrue(AtStart.changed(prefs))
        AtStart.loads(prefs)
        assertFalse("taken on without a restart", AtStart.changed(prefs))
    }

    /** A screen reader says a refusal and the restart banner by itself, without stopping what it reads. */
    @Test fun aRefusalAndTheBannerAreReadOut() {
        val o = long(refuse = "Try again in a minute.")
        o.previewSection("test"); Mockup.idle()
        views(o).filterIsInstance<Glass.Toggle>().single { it.contentDescription == "Refused" }.performClick(); settle()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, Mockup.label(o, "Try again in a minute.").accessibilityLiveRegion)
        val m = menu()
        m.previewSection("dashboard"); m.previewRestart(); Mockup.idle()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, Mockup.label(m, restart).accessibilityLiveRegion)
    }

    private fun home(seen: Boolean, skipped: Boolean) = KioskSettingsOverlay.Overview({
        PanelStatus("Glassworks Panel", "S1 Plus", "1.3", 0L, null, listOf(dev.glassworks.manage.AppManage.haTile("http://homeassistant.local:8123", connected = seen, seen = seen, signInMissing = false, skipped = skipped)),
            emptyList(), emptyList(), emptyList())
    }, Actions())

    @Test fun aPanelThatIsntInHomeAssistantShowsHow() {
        val empty = { KioskSettingsOverlay.Model(listOf(SettingsSection("test", "Test", emptyList())), "1.3") }
        for ((seen, skipped) in listOf(true to false, false to true)) assertFalse("Show me how" in says(open(home(seen, skipped)) { empty() }.apply { onAdd = {}; refresh(); Mockup.idle() }))
        var asked = 0
        val o = open(home(seen = false, skipped = false)) { empty() }
        assertTrue("Add it to Home Assistant" in says(o))
        assertFalse("nothing to show it with", "Show me how" in says(o))
        o.onAdd = { asked++ }
        o.hide(); settle(); o.show(empty()); Mockup.idle()
        Mockup.label(o, "Show me how").performClick(); settle()
        assertEquals(1, asked)
        assertFalse("the menu makes way for setup", o.isShowing)
    }

    private var picked = "a"
    private var on = false
    private fun long(refuse: String? = null) = one {
        List(20) { n -> SettingsItem.Info({ "Row $n" }, { "Line" }) } + listOf(
            SettingsItem.Choice("Last", { picked }, { listOf("a" to "A", "b" to "B") }) { v, done -> picked = v; done(null) },
            SettingsItem.Switch("Refused", "", { on }) { _, done -> done(refuse) },
        )
    }

    @Test fun savingAValueStaysWhereThePageWas() {
        val o = long()
        o.previewSection("test"); Mockup.idle()
        val s = scroll(o)
        s.scrollTo(0, 100_000); Mockup.idle()
        val y = s.scrollY
        assertTrue("there is something to scroll", y > 200)
        generateSequence<View>(Mockup.label(o, "Last")) { it.parent as? View }.first { it.isClickable }.performClick(); Mockup.idle()
        Mockup.label(o.previewSheet()!!, "B").performClick()
        press(o, "Save")
        assertEquals("b", picked)
        assertEquals(y, s.scrollY)
    }

    @Test fun aRefusedChangeSaysWhyWhereItsSeen() {
        val o = long(refuse = "Try again in a minute.")
        o.previewSection("test"); Mockup.idle()
        val s = scroll(o)
        s.scrollTo(0, 100_000); Mockup.idle()
        views(o).filterIsInstance<Glass.Toggle>().single { it.contentDescription == "Refused" }.performClick()
        repeat(20) { settle(); s.computeScroll() } // as each frame does
        val r = android.graphics.Rect()
        assertTrue("on the screen", Mockup.label(o, "Try again in a minute.").getGlobalVisibleRect(r) && r.height() > 0)
    }

    @Test fun offOpensAndClosesWithoutLeavingThePage() {
        val o = open {
            KioskSettingsOverlay.Model(listOf("a", "b").map { id ->
                SettingsSection(id, id.uppercase(), listOf(SettingsItem.Note { "page $id" }), master = SettingsItem.Switch(id, "", { id == "b" }) { _, d -> d(null) })
            }, "1.3", setOf("a", "b"))
        }
        o.previewSection("b"); Mockup.idle()
        fun fold() = generateSequence<View>(Mockup.label(o, "Off · 1")) { it.parent as? View }.first { it.isClickable }
        fold().performClick(); Mockup.idle()
        assertTrue("A" in says(o)); assertTrue("page b" in says(o))
        fold().performClick(); Mockup.idle()
        assertFalse("A" in says(o)); assertTrue("page b" in says(o))
        // A page that's off brings its name into view, and can be folded away too.
        o.previewSection("a"); Mockup.idle()
        assertEquals(2, says(o).count { it == "A" })
        fold().performClick(); Mockup.idle()
        assertEquals("only the page's own title", 1, says(o).count { it == "A" })
    }

    @Test fun equalNamesInAnEntityListShowTheirIds() {
        val o = one { listOf(SettingsItem.Choice("Lamp", { "" }, { listOf("" to "None", "light.a" to "Ceiling", "light.b" to "Ceiling", "light.c" to "Desk") }, group = { it.substringBefore('.') }) { _, d -> d(null) }) }
        o.previewSection("test"); Mockup.idle()
        o.previewEdit("Lamp"); Mockup.idle()
        val list = says(o.previewSheet()!!)
        assertTrue("$list", list.containsAll(listOf("None", "Ceiling\nlight.a", "Ceiling\nlight.b", "Desk")))
    }

    /** After a key press Android laid its 6 % white focus color over the whole menu, and black was gray until something else had the focus. */
    @Test fun theFocusedMenuStaysBlack() = assertFalse(menu().defaultFocusHighlightEnabled)

    /** The Log page is for people: how long a lamp's picture took is for a developer's logcat. */
    @Test fun aLampsPictureIsntNewsForTheLogPage() {
        // Made in place, so it's there once the menu is drawn. The menu has no picture kept from before, and may make one as it opens.
        Uplight.bakeOn = { it.run() }
        org.robolectric.shadows.ShadowLog.clear()
        val o = menu()
        o.previewSection("screen"); Mockup.idle(); Mockup.layout(o)
        o.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(Mockup.W, Mockup.H, android.graphics.Bitmap.Config.ARGB_8888)))
        val baked = org.robolectric.shadows.ShadowLog.getLogs().filter { "baked a light" in it.msg }
        assertTrue("one was made", baked.isNotEmpty())
        assertEquals(listOf(android.util.Log.DEBUG), baked.map { it.type }.distinct())
    }

    private class Actions : PanelActions {
        var answer: ((String) -> Unit)? = null
        override fun reloadDashboard(): String? = null
        override fun restartApp(): String? = null
        override val canReboot = false
        override fun reboot(): String? = null
        override fun checkForUpdates(): String? = null
        override fun checkForUpdates(done: (String) -> Unit): String? { answer = done; return null }
    }

    private fun overview(actions: PanelActions) = KioskSettingsOverlay.Overview({
        PanelStatus("Glassworks Panel", "S1 Plus", "1.3", 0L, null, listOf("Home Assistant", "Wi-Fi", "Engine", "Memory").map { Tile(it, "1.1 of 2 GB", "Free 0.9 GB", Tile.Tone.OK) },
            emptyList(), emptyList(), emptyList())
    }, actions)

    @Test fun checkForUpdatesAnswersInTheSameLine() {
        val actions = Actions()
        val o = open(overview(actions)) { KioskSettingsOverlay.Model(listOf(SettingsSection("test", "Test", emptyList())), "1.3") }
        Mockup.label(o, "More").performClick(); Mockup.idle()
        Mockup.label(o, "Check for updates").performClick(); Mockup.idle()
        assertTrue("Checking for updates…" in says(o))
        actions.answer!!("You have the newest version."); settle()
        assertTrue("You have the newest version." in says(o)); assertFalse("Checking for updates…" in says(o))
    }

    /** With Android's text at 1.3 times, the S1's four facts are taller than the lamp beside them. */
    @Test fun theFactsFitAtALargeTextSize() {
        RuntimeEnvironment.setFontScale(1.3f)
        val o = open(overview(Actions())) { KioskSettingsOverlay.Model(listOf(SettingsSection("test", "Test", emptyList())), "1.3") }
        Mockup.layout(o)
        val values = views(o).filterIsInstance<TextView>().filter { it.text.toString() == "1.1 of 2 GB" }.toList()
        assertEquals(4, values.size)
        for (v in values) assertTrue("its letters whole: ${v.layout.height} in ${v.height}", v.layout.height <= v.height)
        for (v in values) generateSequence(v.parent as? View) { it.parent as? View }.takeWhile { it !is ScrollView }.fold(v as View) { child, parent ->
            assertTrue("${child.javaClass.simpleName} ${child.bottom} in ${parent.javaClass.simpleName} ${parent.height}", child.bottom <= parent.height); parent
        }
    }
}
