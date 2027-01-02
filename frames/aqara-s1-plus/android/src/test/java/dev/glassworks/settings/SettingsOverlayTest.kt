package dev.glassworks.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.KioskPrefs
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.Uplight

/** The menu applies each change on its own (#63): no Save & restart, a restart only offered. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SettingsOverlayTest {

    private val prefs get() = KioskPrefs(RuntimeEnvironment.getApplication())
    private var restarts = 0

    private fun open(
        radioRunning: Boolean = true,
        model: (android.content.Context) -> KioskSettingsOverlay.Model = { a -> MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = radioRunning))) },
    ): KioskSettingsOverlay {
        val a = Mockup.activity()
        val o = KioskSettingsOverlay(a).apply { onRestart = { restarts++ } }
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(model(a))
        Mockup.idle()
        return o
    }

    /** A menu of one section: [items] under [master], named "Test". */
    private fun one(items: List<SettingsItem>, master: SettingsItem.Switch? = null, unavailable: String? = null): KioskSettingsOverlay = open(model = { _ ->
        KioskSettingsOverlay.Model(listOf(SettingsSection("test", "Test", items, master = master, unavailable = { unavailable })), "0.4.3", setOf("test"))
    })

    /** Waits for an answer from another thread to reach the main thread. */
    private fun settle() { repeat(20) { Mockup.idle(); Thread.sleep(5) } }

    /** The row whose name is [name]: the label's parents up to the clickable row. */
    private fun row(o: View, name: String): View {
        var v: View = Mockup.label(o, name)
        while (!v.isClickable) v = v.parent as View
        return v
    }

    private fun views(o: View) = generateSequence(listOf(o)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null } }.flatten()

    private fun shown(o: View, text: String) = runCatching { Mockup.label(o, text).isShown }.getOrDefault(false)

    private fun editor(o: View): EditText? = generateSequence(listOf(o)) { level ->
        level.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null }
    }.flatten().filterIsInstance<EditText>().firstOrNull { it.isShown }

    /** #4708: baking a light takes a slow panel long, so a page that was open a moment ago has its own at once. Closed, the menu keeps none. */
    @Test
    fun backOnAPageItsLightIsntBakedAgain() {
        val bakeOn = Uplight.bakeOn
        var bakes = 0
        Uplight.bakeOn = { bakes++; it.run() }
        try {
            val o = open()
            fun page(id: String): Int {
                o.previewSection(id); Mockup.idle(); Mockup.layout(o)
                bakes = 0
                o.draw(Canvas(Bitmap.createBitmap(Mockup.W, Mockup.H, Bitmap.Config.ARGB_8888)))
                return bakes
            }
            assertEquals("a first visit", 1, page("screen"))
            assertEquals("its light is another one", 1, page("voice"))
            assertEquals(0, page("screen"))
            assertEquals(0, page("voice"))
            o.hide(); Mockup.idle()
            o.show(MenuFixture.model(o.context, radioDefinition(o.context, FixedReadout(null, running = true)))); Mockup.idle()
            assertEquals("the menu was closed", 1, page("screen"))
        } finally { Uplight.bakeOn = bakeOn }
    }

    /** #242: a change made on the Manage page (or in Home Assistant) shows on the open menu at its next refresh. */
    @Test
    fun rowsFollowAChangeMadeElsewhere() {
        prefs.screenMode = "presence"; prefs.idleOffSec = 120
        prefs.autoBrightness = true
        val o = open()
        o.reload = { MenuFixture.model(o.context, radioDefinition(o.context, FixedReadout(null, running = true))) }
        o.previewSection("screen")
        Mockup.idle()
        assertTrue(shown(o, "After 2 minutes"))
        prefs.idleOffSec = 300
        prefs.autoBrightness = false
        o.refresh()
        Mockup.idle()
        assertTrue("the duration's row follows", shown(o, "After 5 minutes"))
        assertFalse(shown(o, "After 2 minutes"))
        val toggle = generateSequence(listOf<View>(row(o, CoreSettings.AUTO_BRIGHTNESS_TITLE))) { level ->
            level.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null }
        }.flatten().filterIsInstance<dev.glassworks.ui.Glass.Toggle>().single()
        assertFalse("the switch follows", toggle.checked)
        assertTrue("manual brightness slider appears when auto brightness is off", shown(o, CoreSettings.BRIGHTNESS_TITLE))
    }

    /** The wake word threshold's line says which word it is for, and Home Assistant changes the words (#5422). */
    @Test
    fun aSlidersLineFollowsAChangeMadeElsewhere() {
        fun model(line: String) = KioskSettingsOverlay.Model(listOf(SettingsSection("test", "Test", listOf(
            SettingsItem.Slider("Threshold", { 0.5f }, 0f, 1f, 0.1f, { "$it" }, detail = line) { _, d -> d(null) },
        ))), "0.4.3", setOf("test"))
        val o = open(model = { model("For the first word.") })
        var line = "For the first word."
        o.reload = { model(line) }
        o.previewSection("test"); Mockup.idle()
        assertTrue(shown(o, "For the first word."))
        line = "No effect right now."
        o.refresh(); Mockup.idle()
        assertTrue(shown(o, "No effect right now."))
        assertFalse(shown(o, "For the first word."))
    }

    @Test
    fun togglingAutoBrightnessOffRevealsManualBrightnessSliderImmediately() {
        prefs.autoBrightness = true
        val o = open()
        o.reload = { MenuFixture.model(o.context, radioDefinition(o.context, FixedReadout(null, running = true))) }
        o.previewSection("screen")
        Mockup.idle()
        assertFalse("hidden while auto brightness is on", shown(o, CoreSettings.BRIGHTNESS_TITLE))

        row(o, CoreSettings.AUTO_BRIGHTNESS_TITLE).performClick()
        Mockup.idle()
        assertFalse(prefs.autoBrightness)
        assertTrue("slider appears as soon as auto brightness turns off", shown(o, CoreSettings.BRIGHTNESS_TITLE))

        row(o, CoreSettings.AUTO_BRIGHTNESS_TITLE).performClick()
        Mockup.idle()
        assertTrue(prefs.autoBrightness)
        assertFalse("slider hides again when auto brightness turns back on", shown(o, CoreSettings.BRIGHTNESS_TITLE))
    }

    /** #4449: the brightness over the Screen page's lamp. While it follows the room it says so, and set there it's by hand again. */
    @Test
    fun theNumberOverTheLampSetsTheBrightness() {
        prefs.autoBrightness = false
        prefs.manualBrightness = 0.5f
        val o = open()
        o.reload = { MenuFixture.model(o.context, radioDefinition(o.context, FixedReadout(null, running = true))) }
        o.previewSection("screen")
        Mockup.idle()
        assertTrue(shown(o, "50") && shown(o, CoreSettings.BRIGHTNESS_TITLE))
        assertTrue("its slider isn't a row under it too", views(o).filterIsInstance<dev.glassworks.ui.GlassSlider>().filter { it.isShown }.count { it.contentDescription == CoreSettings.BRIGHTNESS_TITLE } == 1)
        Mockup.label(o, "+").performClick()
        settle()
        assertEquals(0.55f, prefs.manualBrightness, 0.001f)
        assertTrue(shown(o, "55"))

        prefs.autoBrightness = true
        o.refresh(); Mockup.idle()
        assertTrue(shown(o, "Set by the room"))
        Mockup.label(o, "−").performClick()
        settle()
        assertFalse("taken over", prefs.autoBrightness)
        assertEquals(0.5f, prefs.manualBrightness, 0.001f)
        assertTrue(shown(o, CoreSettings.BRIGHTNESS_TITLE))

        // The room has just made it what the button sets, and the number didn't show it yet: it's taken over all the same.
        prefs.autoBrightness = true
        o.refresh(); Mockup.idle()
        prefs.manualBrightness = 0.55f
        Mockup.label(o, "+").performClick()
        settle()
        assertFalse("taken over", prefs.autoBrightness)
        assertEquals(0.55f, prefs.manualBrightness, 0.001f)
    }

    /** #4449: another theme picked on the Manage page while a page is open: its switches and sliders follow, as its lamp does. */
    @Test
    fun switchesAndSlidersFollowTheTheme() {
        var theme = Themes.GLASSWORKS
        val a = Mockup.activity()
        fun page() = KioskSettingsOverlay.Model(listOf(SettingsSection("p", "P", listOf(
            SettingsItem.Slider("How much", { 1f }, 0f, 2f, 1f, { "$it" }) { _, d -> d(null) },
        ), master = SettingsItem.Switch("P", "", { true }) { _, d -> d(null) })), "0.4.3", setOf("p"))
        val o = KioskSettingsOverlay(a).also { it.theme = { theme }; it.reload = ::page } // no Overview: Manage can be off
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(page())
        o.previewSection("p"); Mockup.idle()
        fun slider() = views(o).filterIsInstance<dev.glassworks.ui.GlassSlider>().single { it.contentDescription == "How much" }
        assertEquals(LampLight.of(theme), slider().light)
        val before = slider()
        o.refresh(); Mockup.idle()
        assertTrue("the same page otherwise", slider() === before)
        theme = Themes.ALL.first { LampLight.of(it) != LampLight.of(Themes.GLASSWORKS) }
        o.refresh(); Mockup.idle()
        assertEquals(LampLight.of(theme), slider().light)
    }

    @Test
    fun settingsScrollersAvoidFadingEdgeSaveLayersAndKeepFadeLength() {
        val o = withOverview()
        Mockup.layout(o)
        val scrollers = views(o).filterIsInstance<android.widget.ScrollView>().toList()
        assertTrue("settings scrollers present", scrollers.isNotEmpty())
        for (s in scrollers) {
            assertFalse("no saveLayer fading edge", s.isVerticalFadingEdgeEnabled)
            assertTrue("fade length preserved for layout contrast checks", s.verticalFadingEdgeLength > 0)
        }
    }

    /** #252: a sign-in on the panel. Its password is write-only: never shown, an empty field keeps it, Clear removes it. */
    @Test
    fun aSignInsPasswordNeverShows() {
        val secret = "made-up-secret-7"
        var stored: Pair<String, String>? = "viewer" to secret
        val o = one(listOf(SettingsItem.SignIn("Sign-in", { stored != null }, { stored?.first }) { v, d ->
            stored = v?.let { (u, p) -> u to (p ?: stored!!.second) }; d(null)
        }))
        fun views() = generateSequence(listOf<View>(o)) { level ->
            level.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null }
        }.flatten().toList()
        fun texts() = views().filterIsInstance<android.widget.TextView>().map { it.text.toString() }
        assertTrue(shown(o, "Set"))
        row(o, "Sign-in").performClick()
        Mockup.idle()
        assertFalse("not in the sheet", texts().any { it.contains(secret) })
        assertFalse("no Show", views().filterIsInstance<android.widget.TextView>().any { it.isShown && it.text.toString() == "Show" })
        val fields = views().filterIsInstance<EditText>().filter { it.isShown }
        assertEquals("a user name and a new password", 2, fields.size)
        assertEquals("", fields[1].text.toString())
        assertEquals(SettingsChange.NEW_PASSWORD, fields[1].hint.toString())
        fields[0].setText("viewer2")
        Mockup.label(o, "Save").performClick()
        settle()
        assertEquals("an empty field keeps it", "viewer2" to secret, stored)
        row(o, "Sign-in").performClick()
        Mockup.idle()
        assertFalse("not when it opens again", texts().any { it.contains(secret) })
        Mockup.label(o, "Clear").performClick()
        settle()
        assertEquals(null, stored)
        assertTrue(shown(o, "Not set"))
    }

    /** A secret alone (a shard's API key): the sheet asks for it with no user name field, and saves "" for the user. */
    @Test
    fun aPasswordAloneAsksForNoUserName() {
        var stored: Pair<String, String?>? = null
        val o = one(listOf(SettingsItem.SignIn("API key", { stored != null }, askUser = false) { v, d -> stored = v; d(null) }))
        fun views() = generateSequence(listOf<View>(o)) { level ->
            level.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null }
        }.flatten().toList()
        row(o, "API key").performClick()
        Mockup.idle()
        val fields = views().filterIsInstance<EditText>().filter { it.isShown }
        assertEquals("the password field only", 1, fields.size)
        fields[0].setText("made-up-key-9")
        Mockup.label(o, "Save").performClick()
        settle()
        assertEquals("" to "made-up-key-9", stored)
    }

    /** As it opens, and as it opens again: closing it sets the password's type once more. */
    @Test
    fun aSignInsPasswordStandsAsDots() {
        val o = one(listOf(SettingsItem.SignIn("Sign-in", { false }, { null }) { _, d -> d(null) }))
        repeat(2) {
            row(o, "Sign-in").performClick()
            Mockup.idle()
            dev.glassworks.testing.PasswordDots.check("time ${it + 1}", views(o).filterIsInstance<EditText>().filter { f -> f.isShown }.last())
            Mockup.label(o, "Cancel").performClick()
            Mockup.idle()
        }
    }

    /** A row whose value and hint are empty still follows: its value view is there, gone until it has words. */
    @Test
    fun anEmptyRowFollowsAValueSetElsewhere() {
        var now = ""
        val o = one(listOf(SettingsItem.Text("Allowed", "", SettingsItem.TextKind.ADDRESS, { now }) { _, d -> d(null) }))
        assertFalse(shown(o, "192.0.2.20"))
        now = "192.0.2.20"
        o.refresh()
        Mockup.idle()
        assertTrue(shown(o, "192.0.2.20"))
    }

    @Test
    fun aSwitchAppliesWhenTapped() {
        val o = open()
        prefs.hideHeader = true
        o.previewSection("dashboard")
        Mockup.idle()
        row(o, "Full screen").performClick()
        Mockup.idle()
        assertFalse(prefs.hideHeader)
        assertFalse(prefs.hideSidebar)
        assertFalse(shown(o, KioskSettingsOverlay.RESTART_TEXT)) // the page follows it live
        assertEquals(0, restarts)
    }

    @Test
    fun enablingVitroFromDashboardOffersARestartBeforeShowingDetails() {
        val o = open()
        o.previewSection("dashboard")
        Mockup.idle()
        row(o, "Vitro (Beta)").performClick()
        Mockup.idle()
        assertTrue(prefs.vitroEnabled)
        assertTrue(shown(o, KioskSettingsOverlay.RESTART_TEXT))
        assertFalse(shown(o, "Vitro details"))
        assertEquals(0, restarts)
    }

    @Test
    fun aValueThatGeckoReadsAtStartOffersARestart() {
        val o = open()
        o.previewSection("dashboard")
        Mockup.idle()
        row(o, "Zoom").performClick()
        Mockup.idle()
        editor(o)!!.setText("1.5")
        Mockup.label(o, "Save").performClick()
        Mockup.idle()
        assertEquals(1.5f, prefs.zoom)
        assertEquals(null, editor(o)) // the editor closed
        assertTrue(shown(o, "1.5×")) // the row says the new value
        assertTrue(shown(o, KioskSettingsOverlay.RESTART_TEXT))
        assertEquals(0, restarts) // offered, not done
        Mockup.label(o, "Restart now").performClick()
        assertEquals(1, restarts)
    }

    @Test
    fun cancelLeavesTheValue() {
        prefs.screenMode = "presence"; prefs.idleOffSec = 120
        val o = open()
        o.previewSection("screen")
        Mockup.idle()
        row(o, "Idle timeout").performClick()
        Mockup.idle()
        assertEquals(null, editor(o)) // picked, never typed: no keyboard
        Mockup.label(o, "Cancel").performClick()
        Mockup.idle()
        assertEquals(120, prefs.idleOffSec)
        assertTrue(shown(o, "After 2 minutes"))
    }

    /** A shard's port: no slider can be put on one of 64,512 places. */
    @Test
    fun aPortIsTyped() {
        var port = 8100f
        val o = one(listOf(SettingsItem.Slider("Port", { port }, 1024f, 65535f, 1f, { it.toInt().toString() }) { v, done -> port = v; done(null) }))
        assertTrue(shown(o, "8100"))
        row(o, "Port").performClick()
        Mockup.idle()
        editor(o)!!.setText("80")
        Mockup.label(o, "Save").performClick()
        Mockup.idle()
        assertTrue("stays open and says why", shown(o, "Pick from 1024 to 65535."))
        assertEquals(8100f, port)
        editor(o)!!.setText("8101")
        Mockup.label(o, "Save").performClick()
        settle()
        assertEquals(8101f, port)
        assertTrue(shown(o, "8101"))
    }

    @Test
    fun aRestartIsStillOfferedWhenTheEditorClosedBeforeItSaved() {
        // CodeRabbit on #163: the save's answer came after Cancel, and the restart it needs was dropped.
        var finish: ((String?) -> Unit)? = null
        var zoom = ""
        val o = one(listOf(SettingsItem.Text("Zoom", "Auto", SettingsItem.TextKind.DECIMAL, { zoom }, restartsApp = true) { v, done -> zoom = v; finish = done }))
        row(o, "Zoom").performClick()
        Mockup.idle()
        editor(o)!!.setText("1.5")
        Mockup.label(o, "Save").performClick()
        Mockup.label(o, "Cancel").performClick() // closed while the save runs
        Mockup.idle()
        finish!!(null) // it saved
        settle()
        assertTrue(shown(o, KioskSettingsOverlay.RESTART_TEXT))
    }

    @Test
    fun aDurationAppliesWhenSaved() {
        prefs.screenMode = "presence"; prefs.idleOffSec = 120
        val o = open()
        o.previewSection("screen")
        Mockup.idle()
        row(o, "Idle timeout").performClick()
        Mockup.idle()
        fun picked() = views(o.previewSheet()!!).filterIsInstance<TextView>().filter { android.view.accessibility.AccessibilityNodeInfo.obtain().also(it::onInitializeAccessibilityNodeInfo).isChecked }.map { it.text.toString() }.toList()
        assertEquals(listOf("After 2 minutes"), picked())
        views(o.previewSheet()!!).filterIsInstance<TextView>().first { it.text.toString() == "After 5 minutes" }.performClick()
        settle()
        assertEquals("a tap marks it, and a reader hears which", listOf("After 5 minutes"), picked())
        assertEquals("nothing until Save", 120, prefs.idleOffSec)
        Mockup.label(o, "Save").performClick()
        settle()
        assertEquals(300, prefs.idleOffSec)
        assertTrue(shown(o, "After 5 minutes"))
    }

    /** Marked and then canceled, or asked about and canceled there: the setting stays what it was. */
    @Test
    fun cancelingAChoiceKeepsWhatWasSet() {
        prefs.screenMode = "presence"; prefs.idleOffSec = 120
        val o = open()
        o.previewSection("screen")
        Mockup.idle()
        row(o, "Idle timeout").performClick()
        Mockup.idle()
        views(o.previewSheet()!!).filterIsInstance<TextView>().first { it.text.toString() == "After 5 minutes" }.performClick()
        Mockup.label(o.previewSheet()!!, "Cancel").performClick()
        settle()
        assertTrue("closed", o.previewSheet() == null)
        assertEquals(120, prefs.idleOffSec)

        var channel = dev.glassworks.update.UpdateChannel.STABLE
        val c = one(listOf(dev.glassworks.update.UpdateChannelRow.item({ channel }, { channel = it }) {}))
        row(c, "Update channel").performClick()
        Mockup.idle()
        views(c.previewSheet()!!).filterIsInstance<TextView>().first { it.text.toString() == "Beta" }.performClick()
        Mockup.label(c.previewSheet()!!, "Save").performClick()
        settle()
        assertTrue("it asks first", shown(c, dev.glassworks.update.UpdateChannelRow.TO_BETA.title))
        assertEquals("nothing until that's answered", dev.glassworks.update.UpdateChannel.STABLE, channel)
        Mockup.label(c.previewSheet()!!, "Cancel").performClick()
        settle()
        assertEquals(dev.glassworks.update.UpdateChannel.STABLE, channel)
    }

    /** A save that's refused leaves the sheet open with the reason and what was marked, and the next try can work. */
    @Test
    fun aRefusedChoiceKeepsTheSheetOpenAndSaysWhy() {
        var word = "okay_nabu"
        var refuse: String? = "The microphone is busy."
        val o = one(listOf(SettingsItem.Choice("Wake word", { word }, { listOf("okay_nabu" to "Okay Nabu", "hey_jarvis" to "Hey Jarvis") }) { v, done -> if (refuse == null) word = v; done(refuse) }))
        row(o, "Wake word").performClick()
        Mockup.idle()
        Mockup.label(o.previewSheet()!!, "Hey Jarvis").performClick()
        Mockup.label(o.previewSheet()!!, "Save").performClick()
        settle()
        assertTrue("the reason, on the sheet", shown(o.previewSheet()!!, "The microphone is busy."))
        assertEquals("okay_nabu", word)
        refuse = null
        Mockup.label(o.previewSheet()!!, "Save").performClick()
        settle()
        assertEquals("hey_jarvis", word)
        assertTrue(o.previewSheet() == null)
    }

    /** A tap tells a screen reader at once which one is marked now, and that the other no longer is, from Android 6 on. */
    @Test @Config(sdk = [23, 34])
    fun aReaderHearsWhichOptionIsMarked() {
        val o = one(listOf(SettingsItem.Choice("Wake word", { "okay_nabu" }, { listOf("okay_nabu" to "Okay Nabu", "hey_jarvis" to "Hey Jarvis", "alexa" to "Alexa") }) { _, done -> done(null) }))
        row(o, "Wake word").performClick()
        Mockup.idle()
        val heard = ArrayList<Pair<String, Boolean>>()
        for (v in views(o.previewSheet()!!).filterIsInstance<TextView>().filter { it.accessibilityClassName == android.widget.RadioButton::class.java.name }) {
            v.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun sendAccessibilityEvent(host: View, eventType: Int) {
                    if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                        val e = AccessibilityEvent.obtain(eventType)
                        host.onInitializeAccessibilityEvent(e)
                        heard += (host as TextView).text.toString() to e.isChecked
                    }
                    super.sendAccessibilityEvent(host, eventType)
                }
            }
        }
        Mockup.label(o.previewSheet()!!, "Hey Jarvis").performClick()
        assertEquals(setOf("Okay Nabu" to false, "Hey Jarvis" to true), heard.toSet())
    }

    /** More options than the screen is high (the time zones): the list scrolls to the one that's picked, and the buttons stay. */
    @Test
    fun aLongListScrollsAndItsButtonsStay() {
        var zone = "40"
        val saved = ArrayList<String>()
        val o = one(listOf(SettingsItem.Choice("Zone", { zone }, { List(60) { "$it" to "Zone $it" } }) { id, done -> zone = id; saved += id; done(null) }))
        row(o, "Zone").performClick()
        Mockup.idle()
        val sheet = o.previewSheet()!!
        val at = { v: View -> android.graphics.Rect(0, 0, v.width, v.height).also { (o as ViewGroup).offsetDescendantRectToMyCoords(v, it) } }
        val save = Mockup.label(o, "Save")
        assertTrue("the sheet ${at(sheet)} in ${o.height}", at(sheet).top >= 0 && at(sheet).bottom <= o.height)
        assertTrue("Save ${at(save)}", save.height > 0 && at(save).bottom <= at(sheet).bottom)
        val list = views(sheet).filterIsInstance<android.widget.ScrollView>().single()
        assertTrue("it scrolls", list.canScrollVertically(1) && list.canScrollVertically(-1))
        val picked = views(list).filterIsInstance<TextView>().first { it.text.toString() == "Zone 40" }
        val seen = at(list).apply { offset(0, list.scrollY) } // a view's own scrolling counts in its place
        assertTrue("the picked one shows: ${at(picked)} in $seen", at(picked).top >= seen.top && at(picked).bottom <= seen.bottom)
        save.performClick()
        settle()
        assertTrue("the same one again saves nothing", saved.isEmpty() && o.previewSheet() == null)
    }

    private fun View.findViewsWithText(desc: String): List<View> {
        val out = ArrayList<View>()
        findViewsWithText(out, desc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return out
    }
    private fun List<View>.performFirstClick() { first { it.isShown }.performClick(); Mockup.idle() }

    @Test
    fun aRefusedSwitchSaysWhyAndALaterChangeClearsIt() {
        // F4: the switch goes back with the reason; the next change that works takes the reason away.
        var refuse = true
        var value = false
        val o = one(listOf(SettingsItem.Switch("Thing", "", { value }) { v, done -> if (refuse) done("the thing is busy") else { value = v; done(null) } }))
        row(o, "Thing").performClick()
        settle()
        assertTrue(shown(o, "the thing is busy"))
        assertFalse(value)
        refuse = false
        row(o, "Thing").performClick()
        settle()
        assertTrue(value)
        assertFalse(shown(o, "the thing is busy"))
    }

    @Test
    fun aSaveThatThrowsIsSaidNotACrash() {
        // F8: a save that throws (a pref, a binder call) shows what went wrong; the menu stays.
        val o = one(listOf(SettingsItem.Switch("Thing", "", { false }) { _, _ -> error("binder died") }))
        row(o, "Thing").performClick()
        settle()
        assertTrue(shown(o, "That didn't save: binder died."))
        assertTrue(o.isShowing)
    }

    @Test
    fun aSliderSavesWhenLetGoAndARefusalPutsItBack() {
        var saved = 1f
        var refuse: String? = "no permission"
        val o = one(listOf(SettingsItem.Slider("Range", { saved }, 0f, 2.5f, 0.1f, { "Up to $it m" }) { v, done -> if (refuse == null) saved = v; done(refuse) }))
        val slider = generateSequence(listOf<View>(o)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null } }
            .flatten().filterIsInstance<dev.glassworks.ui.GlassSlider>().first()
        slider.value = 2f
        slider.onSet!!(2f)
        settle()
        assertTrue(shown(o, "no permission"))
        assertEquals(1f, slider.value) // back to what the sensor has
        refuse = null
        slider.value = 2f
        slider.onSet!!(2f)
        settle()
        assertEquals(2f, saved)
        assertFalse(shown(o, "no permission"))
    }

    @Test
    fun aPanesSwitchAsksFirstWhenItSaysSo() {
        var on = true
        val master = SettingsItem.Switch("Test", "", { on }, confirm = { v -> if (!v) SettingsItem.Confirm("Turn it off?", "It stops.", "Turn off") else null }) { v, done -> on = v; done(null) }
        val o = one(listOf(SettingsItem.Note { "body" }), master = master)
        Mockup.label(o, "Test").let { } // the heading
        val toggle = generateSequence(listOf<View>(o)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null } }
            .flatten().filterIsInstance<dev.glassworks.ui.Glass.Toggle>().single { it.isShown && it.contentDescription == "Test" }
        toggle.performClick()
        Mockup.idle()
        assertTrue(shown(o, "Turn it off?"))
        assertTrue(on) // not until it's answered
        Mockup.label(o, "Turn off").performClick()
        settle()
        assertFalse(on)
    }

    @Test
    fun aPaneThatCantRunIsGreyedWithItsReason() {
        val o = one(listOf(SettingsItem.Note { "body" }), master = SettingsItem.Switch("Test", "", { true }) { _, done -> done(null) }, unavailable = "it needs a part")
        assertTrue(views(o).any { it.contentDescription == "status Can't run" && it.isShown }) // the sidebar's dot
        assertTrue(shown(o, "This pane can't run on this panel: it needs a part."))
        assertFalse(generateSequence(listOf<View>(o)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null } }
            .flatten().any { it is dev.glassworks.ui.Glass.Toggle && it.isShown }) // no switch for what can't run
    }

    @Test
    fun backClosesOnlyTheTopmostLayer() {
        // Root's panel run: Back on the idle picker closed the picker and the whole menu.
        prefs.screenMode = "presence"
        val o = open()
        o.previewSection("screen")
        Mockup.idle()
        row(o, "Idle timeout").performClick()
        Mockup.idle()
        assertTrue(shown(o, "Cancel"))
        o.back()
        Mockup.idle()
        assertFalse(shown(o, "Cancel")) // the picker closed
        assertTrue(o.isShowing) // the menu stays
        o.back()
        assertFalse(o.isShowing)
    }

    @Test
    fun backClosesAPanesDialogBeforeTheMenu() {
        // Verifier 6d0f2cd7: the radio's own dialog (NativeView.back) is a layer of its own.
        val o = open(radioRunning = true)
        o.previewSection("radio")
        Mockup.idle()
        val radio = o.previewNative("radio") as dev.glassworks.radio.ui.RadioSettingsView
        val ask = dev.glassworks.radio.ui.RadioFollowUp.Ask(
            dev.glassworks.radio.ui.RadioFollowUp.Request.Mode(dev.glassworks.radio.RadioMode.THREAD), "Switch to Thread border router?", "It restarts.", "Switch",
        )
        var answer: Boolean? = null
        radio.previewDialog.show(ask) { answer = it }
        Mockup.idle()
        assertTrue(radio.previewDialog.isOpen)
        o.back()
        Mockup.idle()
        assertFalse(radio.previewDialog.isOpen) // the dialog closed, as a no
        assertEquals(false, answer)
        assertTrue(o.isShowing) // the menu stays
        o.back()
        assertFalse(o.isShowing)
    }

    @Test
    fun theSidebarScrollsAndDoneStaysReachable() {
        // The approved layout lists every group open: at the S1's 480 dp it runs past the screen. The list
        // scrolls to its last row, and Done stays on screen under it.
        val many = (1..8).map { n -> SettingsSection("p$n", "Pane $n", listOf(SettingsItem.Note { "" }), master = SettingsItem.Switch("x", "", { true }) { _, d -> d(null) }) }
        val o = open(model = { a -> MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true))).let { m -> m.copy(sections = m.sections + many, panes = m.panes + many.map { it.id }) } })
        Mockup.layout(o)
        assertFalse("the list doesn't fit", o.railFits)
        fun inMenu(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { o.offsetDescendantRectToMyCoords(v, it) }
        val done = inMenu(Mockup.label(o, "Done"))
        assertTrue("Done on screen: $done", done.top >= 0 && done.bottom <= o.height)
        val about = Mockup.label(o, "About")
        val list = generateSequence(about as View) { it.parent as? View }.first { it is android.widget.ScrollView } as android.widget.ScrollView
        fun port() = android.graphics.Rect(list.scrollX, list.scrollY, list.scrollX + list.width, list.scrollY + list.height).also { o.offsetDescendantRectToMyCoords(list, it) }
        assertTrue("About starts out of view", inMenu(about).top >= port().bottom)
        list.scrollTo(0, list.getChildAt(0).height) // as far as it goes
        val shown = inMenu(about)
        assertTrue("About scrolls into view: $shown in ${port()}, Done $done", port().contains(shown) && port().bottom <= done.top)
        // A page picked from elsewhere (the Overview's list) brings its row into view.
        list.scrollTo(0, 0)
        o.previewSection("p8")
        Mockup.idle(); Mockup.layout(o)
        assertTrue("the picked row in view", port().contains(inMenu(Mockup.label(o, "Pane 8"))))
    }

    @Test
    fun theSidebarListsPanelPanesAndSystem() {
        val o = open()
        o.previewSection("dashboard")
        Mockup.idle()
        for (t in listOf("Panel", "Panes", "System", "Voice", "Music", "About")) assertTrue(t, shown(o, t))
        for (t in listOf("Overview", "Log")) assertFalse("no $t without its source", shown(o, t))
    }

    /** The menu with the Manage page's Overview, as MainActivity opens it. */
    private fun withOverview(f: dev.glassworks.manage.ManageFixture = dev.glassworks.manage.ManageFixture()): KioskSettingsOverlay {
        val a = Mockup.activity()
        val m = MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true)))
        val panes = m.sections.filter { it.id in m.panes }.map { dev.glassworks.manage.paneRow(it.id, it) }
        val o = KioskSettingsOverlay(a).apply { overview = KioskSettingsOverlay.Overview({ f.status.copy(panes = panes, sections = m.sections) }, f.actions) }
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(m)
        Mockup.idle()
        return o
    }

    @Test
    fun itOpensOnTheOverviewAndItsPanesOpenTheirPages() {
        val o = withOverview()
        for (t in listOf("Everything's working", "Home Assistant", "Wi-Fi", "Engine", "Memory", "Glassworks 0.9.2 · up 3 days, 4 h")) assertTrue(t, shown(o, t))
        row(o, "Music").performClick() // the pane's card
        Mockup.idle()
        assertFalse(shown(o, "Wi-Fi"))
        o.previewSection("about")
        o.hide(); Mockup.idle()
        o.show(MenuFixture.model(o.context, radioDefinition(o.context, FixedReadout(null, running = true))))
        Mockup.idle()
        assertTrue("opened again: the Overview", shown(o, "Wi-Fi"))
    }

    @Test
    fun aRefreshKeepsTheRowsATapMayBeOn() {
        // CodeRabbit on #299: drawn anew on each tick, the sidebar and the Overview cancelled a tap in progress.
        val f = dev.glassworks.manage.ManageFixture()
        var uptime = 60_000L
        var rssi = "−52 dBm"
        val a = Mockup.activity()
        val m = MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true)))
        val o = KioskSettingsOverlay(a).apply {
            reload = { m }
            overview = KioskSettingsOverlay.Overview({
                f.status.copy(uptimeMs = uptime, tiles = f.status.tiles.map { if (it.label == "Wi-Fi") it.copy(detail = rssi) else it })
            }, f.actions)
        }
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(m)
        Mockup.idle()
        val voice = row(o, "Voice")
        val wifi = Mockup.label(o, "−52 dBm")
        uptime = 3 * 60 * 60_000L
        rssi = "−61 dBm"
        o.refresh()
        assertTrue("the sidebar's row is the same view", row(o, "Voice") === voice)
        assertTrue("the tile's line is the same view, changed", wifi.text == "−61 dBm" && wifi.isShown)
        assertTrue(shown(o, "Glassworks 0.9.2 · up 3 h, 0 min"))
    }

    @Test
    fun withoutItsSourceTheMenuOpensOnItsFirstPageNotTheOverview() {
        // CodeRabbit on #299: the Manage page stopped between two openings (HaAuth.stopServer).
        val o = withOverview()
        o.hide(); Mockup.idle()
        o.overview = null
        o.show(MenuFixture.model(o.context, radioDefinition(o.context, FixedReadout(null, running = true))))
        Mockup.idle()
        assertFalse(shown(o, "Wi-Fi"))
        assertTrue("the first section's page", shown(o, "Full screen"))
    }

    @Test
    fun theOverviewsButtonsRunTheManagePagesActions() {
        val f = dev.glassworks.manage.ManageFixture()
        val o = withOverview(f)
        assertFalse("under More", shown(o, "Check for updates"))
        Mockup.label(o, "More").performClick()
        Mockup.idle()
        Mockup.label(o, "Check for updates").performClick()
        Mockup.idle()
        assertEquals(listOf("update"), f.ran.toList())
        assertTrue(shown(o, "Checking for updates…"))
        Mockup.label(o, "Reload dashboard").performClick()
        Mockup.idle()
        assertEquals(listOf("update", "reload"), f.ran.toList())
    }

    /** The Overview with the pane [id] as [state], its switch asking first when [ask]. */
    private fun overviewWith(id: String, state: dev.glassworks.pane.PaneState, refuse: String? = null, ask: Boolean = false, haDown: Boolean = false, choose: Boolean = false, unavailable: String? = null, hold: MutableList<() -> Unit>? = null): Pair<KioskSettingsOverlay, MutableList<Boolean>> {
        val f = dev.glassworks.manage.ManageFixture()
        val saved = mutableListOf<Boolean>()
        var on = state.kind != dev.glassworks.pane.PaneState.Kind.OFF
        val a = Mockup.activity()
        fun master() = SettingsItem.Switch("Voice", "", { on }, see = if (choose && on) "Role" else null, confirm = { if (ask) SettingsItem.Confirm("Turn it off?", "It stops listening.", "Turn off") else null }) { v, d ->
            saved += v
            val answer = { if (refuse == null) on = v; d(refuse) }
            hold?.add(answer) ?: answer()
        }
        fun sec() = SettingsSection(id, "Voice", listOf(SettingsItem.Note { "voice's own page" }), master = master(), status = { state }, unavailable = { unavailable })
        fun m() = KioskSettingsOverlay.Model(listOf(sec()), "0.4.3", setOf(id))
        val o = KioskSettingsOverlay(a).apply {
            overview = KioskSettingsOverlay.Overview({ f.status.copy(panes = listOf(dev.glassworks.manage.paneRow(id, sec())), sections = listOf(sec()),
                tiles = f.status.tiles.map { if (haDown && it.label == "Home Assistant") it.copy(value = "Not connected", tone = dev.glassworks.manage.Tile.Tone.PROBLEM) else it }) }, f.actions)
            reload = ::m
        }
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(m())
        Mockup.idle()
        return o to saved
    }

    private val runs = dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.RUNNING, "Listening")
    private fun switch(o: View) = views(o).filterIsInstance<dev.glassworks.ui.Glass.Toggle>().single { it.isShown }

    @Test
    fun aPanesCardHasItsSwitch() {
        val (o, saved) = overviewWith("assist", runs)
        assertEquals("Voice", switch(o).contentDescription)
        switch(o).performClick()
        settle()
        assertEquals(listOf(false), saved)
        assertTrue("still the Overview, its card changed", shown(o, "Everything's working") && shown(o, "Off") && !switch(o).checked)
    }

    @Test
    fun aCardsSwitchThatIsRefusedGoesBackAndSaysWhy() {
        val (o, saved) = overviewWith("assist", runs, refuse = "The microphone is busy.")
        switch(o).performClick()
        settle()
        assertEquals(listOf(false), saved)
        assertTrue(shown(o, "The microphone is busy."))
        assertTrue(switch(o).checked)
    }

    @Test
    fun aCardsSwitchAsksFirstWhenItsPaneDoes() {
        val (o, saved) = overviewWith("assist", runs, ask = true)
        switch(o).performClick()
        Mockup.idle()
        assertTrue(shown(o, "Turn it off?"))
        assertTrue("nothing yet", saved.isEmpty() && switch(o).checked)
        Mockup.label(o, "Turn off").performClick()
        settle()
        assertEquals(listOf(false), saved)
    }

    @Test
    fun cancelingTheQuestionLeavesTheSwitchAsItWas() {
        val (o, saved) = overviewWith("assist", runs, ask = true)
        switch(o).performClick()
        Mockup.idle()
        Mockup.label(o, "Cancel").performClick()
        settle()
        assertTrue("nothing saved", saved.isEmpty())
        assertTrue("still on", switch(o).checked)
        assertFalse("the question is gone", shown(o, "Turn it off?"))
        assertTrue(shown(o, "Everything's working"))
    }

    /** The pane answers after the menu closed: opened again, it starts as ever, with the switch as the pane has it. */
    @Test
    fun anAnswerThatComesAfterTheMenuClosedChangesNothingOnScreen() {
        val off = dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.OFF, "Turned off")
        for (refuse in listOf(null, "The microphone is busy.")) {
            val answers = ArrayList<() -> Unit>()
            val (o, saved) = overviewWith("assist", off, refuse = refuse, choose = true, hold = answers)
            switch(o).performClick()
            Mockup.idle()
            assertEquals(listOf(true), saved)
            o.hide()
            Mockup.idle()
            answers.single()()
            settle()
            assertFalse("it stays closed", o.isShowing)
            o.show(o.reload!!())
            Mockup.idle()
            assertTrue("on the Overview, not the pane's page", shown(o, "Wi-Fi") && !shown(o, "voice's own page"))
            assertFalse("no answer to a tap from before", shown(o, "The microphone is busy."))
            assertEquals(refuse == null, switch(o).checked)
            // And it isn't locked by the answer that came late.
            switch(o).performClick()
            assertEquals(2, saved.size)
        }
    }

    /** What a screen reader hears of a card and its switch: the name, whether it's on, and the pane's line. */
    @Test
    fun aScreenReaderHearsTheNameAndTheState() {
        val (o, _) = overviewWith("assist", runs)
        fun said(v: View) = android.view.accessibility.AccessibilityNodeInfo.obtain().also { v.onInitializeAccessibilityNodeInfo(it) }
        val before = said(switch(o))
        assertEquals("Voice", before.contentDescription)
        assertEquals("android.widget.Switch", before.className)
        assertTrue(before.isCheckable && before.isChecked)
        switch(o).performClick()
        settle()
        val after = said(switch(o))
        assertEquals("the name stays", "Voice", after.contentDescription)
        assertTrue(after.isCheckable && !after.isChecked)
        val (stopped, _) = overviewWith("assist", dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.PROBLEM, "No microphone"))
        assertTrue("why, not only which", views(stopped).any { it.isClickable && it.contentDescription == "Voice, No microphone" })
        // Its own page's switch has the name too.
        o.previewSection("assist")
        Mockup.idle()
        assertEquals("Voice", said(switch(o)).contentDescription)
    }

    /** A finger down and up at [x], [y] in [o]. */
    private fun tap(o: View, x: Float, y: Float) {
        val t = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) android.view.MotionEvent.obtain(t, t, action, x, y, 0).let { o.dispatchTouchEvent(it); it.recycle() }
        settle()
    }

    private fun at(o: View, v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { (o as ViewGroup).offsetDescendantRectToMyCoords(v, it) }

    /** The head of a page outlives the switches it shows: each lets go of it, so none is laid out or tapped once it's gone. */
    @Test
    fun aPagesSwitchLeavesNothingBehind() {
        val saved = mutableListOf<String>()
        val on = mutableMapOf("a" to true, "b" to true)
        fun model() = KioskSettingsOverlay.Model(listOf("a", "b", "c").map { id ->
            val master = if (id == "c") null else SettingsItem.Switch(id.uppercase(), "", { on.getValue(id) }) { v, done -> saved += "$id $v"; on[id] = v; done(null) }
            SettingsSection(id, id.uppercase(), listOf(SettingsItem.Note { "page $id" }), master = master)
        }, "0.4.3", setOf("a", "b", "c"))
        val o = open(model = { model() }).apply { reload = ::model }
        fun page(id: String) { o.previewSection(id); Mockup.idle(); Mockup.layout(o); assertTrue(shown(o, "page $id")) }
        fun beside(r: android.graphics.Rect) = tap(o, r.exactCenterX(), r.bottom + 8 * 1.5f)
        fun reached() = views(o).filter { it.isShown && it.touchDelegate != null }.toList()

        page("a")
        page("b")
        val where = at(o, switch(o))
        assertEquals("one host, for the switch that's there", 1, reached().size)
        page("c")
        assertTrue("no switch, nothing to reach", reached().isEmpty())
        tap(o, where.exactCenterX(), where.exactCenterY())
        beside(where)
        assertTrue("nothing is saved: $saved", saved.isEmpty())

        // Saved, the page is drawn again with a new model's switch: the taps are that one's.
        page("b")
        beside(at(o, switch(o)))
        assertEquals(listOf("b false"), saved)
        Mockup.layout(o)
        assertFalse(switch(o).checked)
        beside(at(o, switch(o)))
        assertEquals(listOf("b false", "b true"), saved)
        Mockup.layout(o)
        assertEquals(1, reached().size)
        // The menu closed and open again starts with nothing of it.
        o.hide(); Mockup.idle()
        o.show(model())
        Mockup.idle(); Mockup.layout(o)
        assertTrue(reached().size <= 1)
    }

    /** The switch is 30 dp high: a finger just beside it means the switch, one well away from it the card. */
    @Test
    fun aNearMissTurnsTheSwitchAndDoesNotOpenThePage() {
        val dp = 1.5f
        for (off in listOf(0f to -8f, 0f to 8f, -1f to 0f)) {
            val (o, saved) = overviewWith("assist", runs)
            Mockup.layout(o)
            val r = at(o, switch(o))
            val x = if (off.first == 0f) r.exactCenterX() else r.left + off.first * dp
            val y = when { off.second < 0 -> r.top + off.second * dp; off.second > 0 -> r.bottom + off.second * dp; else -> r.exactCenterY() }
            tap(o, x, y)
            assertEquals("beside it by $off dp", listOf(false), saved)
            assertTrue("still here", shown(o, "Wi-Fi"))
        }
        val (o, saved) = overviewWith("assist", runs)
        Mockup.layout(o)
        val name = at(o, views(o).filterIsInstance<android.widget.TextView>().first { it.isShown && it.text.toString() == "Voice" && it.textSize > 24f })
        tap(o, name.exactCenterX(), name.exactCenterY())
        assertTrue("the card opens its page", saved.isEmpty() && shown(o, "voice's own page"))
    }

    @Test
    fun whatNeedsALookComesFirstWithTheWayToIt() {
        val (o, _) = overviewWith("assist", dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.PROBLEM, "No microphone"))
        assertTrue(shown(o, "Voice needs a look"))
        Mockup.label(o, "Open settings").performClick()
        Mockup.idle()
        assertTrue(shown(o, "voice's own page"))
    }

    /** The radio turned on is still off until a role is picked (#4533): its page opens, as on Manage. */
    @Test
    fun aSwitchThatLeavesSomethingToChooseOpensItsPage() {
        val (o, saved) = overviewWith("assist", dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.OFF, "Turned off"), choose = true)
        switch(o).performClick()
        settle()
        assertEquals(listOf(true), saved)
        assertTrue(shown(o, "voice's own page"))
    }

    /** On but stopped by something to put right, a pane needs a look and keeps its switch; without the hardware it's only not "everything". */
    @Test
    fun theHeadlineClaimsNoMoreThanWorks() {
        val stopped = dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.CANT_RUN, "it is asleep")
        val (o, _) = overviewWith("assist", stopped)
        assertTrue(shown(o, "Voice needs a look") && shown(o, "It is asleep") && switch(o).checked)
        val (none, _) = overviewWith("assist", runs, unavailable = "it has no microphone")
        assertTrue(shown(none, "Running"))
        assertFalse(shown(none, "Everything's working") || shown(none, "Open settings"))
        assertTrue("a reason standing alone starts as a sentence", shown(none, "It has no microphone"))
        assertTrue("no switch for what isn't there", views(none).none { it is dev.glassworks.ui.Glass.Toggle && it.isShown })
    }

    /** One white button a page: Done, until a problem has a page to open; one that has none leaves it to the next. */
    @Test
    fun theWhiteButtonIsTheFirstProblemsThatHasAPage() {
        fun white(o: View, text: String) = Mockup.label(o, text).currentTextColor == dev.glassworks.ui.Glass.BG
        val (fine, _) = overviewWith("assist", runs)
        assertTrue(white(fine, "Done"))
        val (o, _) = overviewWith("assist", dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.PROBLEM, "No microphone"), haDown = true)
        assertTrue(shown(o, "2 need a look"))
        assertTrue("the pane's, though Home Assistant comes first", white(o, "Open settings"))
        assertFalse(white(o, "Done"))
        val (none, _) = overviewWith("assist", runs, haDown = true)
        assertFalse(shown(none, "Open settings"))
        assertTrue("nothing to open: Done", white(none, "Done"))
    }

    @Test
    fun aDisabledFieldDoesNotOpen() {
        // The radio's allow-list shows "" and is disabled without its service: editing it could wipe the
        // list if the service started while the menu was open.
        val o = open(radioRunning = false)
        o.previewSection("radio")
        Mockup.idle()
        Mockup.label(o, "Allowed addresses").let { (it.parent.parent as View).performClick() }
        Mockup.idle()
        assertEquals(null, editor(o))
    }

    /** Panes a, b and c; [off] are turned off. The model is made again on each reload, as MainActivity does. */
    private fun panes(off: MutableSet<String>): KioskSettingsOverlay {
        fun model() = KioskSettingsOverlay.Model(listOf("a", "b", "c").map { id ->
            val master = SettingsItem.Switch(id.uppercase(), "", { id !in off }) { on, done -> if (on) off -= id else off += id; done(null) }
            SettingsSection(id, id.uppercase(), listOf(SettingsItem.Note { if (id in off) "$id is off" else "$id is on" }), master = master)
        }, "0.4.3", setOf("a", "b", "c"))
        return open(model = { model() }).apply { reload = ::model }
    }

    @Test
    fun offPanesFoldUnderOffAtTheEndOfTheGroup() {
        val o = panes(mutableSetOf("a"))
        o.previewSection("b")
        Mockup.idle()
        assertTrue(shown(o, "B")); assertTrue(shown(o, "C")); assertTrue(shown(o, "Off · 1"))
        assertFalse("folded", shown(o, "A"))
        val rail = generateSequence(Mockup.label(o, "B") as View) { it.parent as? View }.first { it.parent is android.widget.ScrollView } as ViewGroup
        val order = List(rail.childCount) { rail.getChildAt(it).let { v -> v.contentDescription?.toString() ?: (v as android.widget.TextView).text.toString() } }
        assertEquals(listOf("Panes", "B", "C", "Off: 1 panes"), order)
        // Tapping the fold lists what's in it, and the page stays; a tap on a name opens it, as anywhere.
        rail.getChildAt(3).performClick()
        Mockup.idle()
        assertTrue(shown(o, "b is on")); assertTrue(shown(o, "A"))
        rail.getChildAt(4).performClick()
        Mockup.idle()
        assertTrue(shown(o, "a is off"))
    }

    @Test
    fun aPaneTurnedOffFoldsAndItsPageChangesAtOnce() {
        val o = panes(mutableSetOf())
        o.previewSection("b")
        Mockup.idle()
        assertTrue(shown(o, "b is on"))
        views(o).filterIsInstance<dev.glassworks.ui.Glass.Toggle>().single { it.contentDescription == "B" }.performClick()
        Mockup.idle()
        settle()
        assertTrue("the page was made again", shown(o, "b is off"))
        assertTrue(shown(o, "Off · 1"))
    }

    @Test
    fun homeAssistantsRowsFollowTheirValues() {
        var watts = "12.4 W"
        val o = one(listOf(SettingsItem.States("In Home Assistant") { listOf(SettingsItem.StateRow("Base power", watts), SettingsItem.StateRow("Base firmware", "0.0.0_0034", offByDefault = true)) }))
        assertTrue(shown(o, "12.4 W"))
        assertTrue(shown(o, KioskSettingsOverlay.OFF_BY_DEFAULT))
        watts = "3.1 W"
        o.refresh()
        assertTrue(shown(o, "3.1 W"))
    }

    @Test
    fun aChoiceAppliesWhenSaved() {
        var word = "okay_nabu"
        val o = one(listOf(SettingsItem.Choice("Wake word", { word }, { listOf("okay_nabu" to "Okay Nabu", "hey_jarvis" to "Hey Jarvis") }) { v, done -> word = v; done(null) }))
        assertTrue(shown(o, "Okay Nabu"))
        row(o, "Wake word").performClick()
        Mockup.idle()
        Mockup.label(o, "Hey Jarvis").performClick()
        settle()
        assertEquals("only marked", "okay_nabu", word)
        Mockup.label(o, "Save").performClick()
        settle()
        assertEquals("hey_jarvis", word)
        assertTrue(shown(o, "Hey Jarvis"))
    }

    @Test
    fun everyPaneHasItsStatusChipAfterItsName() {
        // Maintainer, #243 (2026-11-14): a chip after every pane's name, Running / On / Off / Can't run, the
        // Manage page's words; every name starts at the same x.
        fun master(on: Boolean) = SettingsItem.Switch("x", "", { on }) { _, d -> d(null) }
        val running = dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.RUNNING, "Zigbee coordinator")
        val o = open(model = { _ ->
            KioskSettingsOverlay.Model(listOf(
                SettingsSection("dashboard", "Dashboard", listOf(SettingsItem.Note { "" })),
                SettingsSection("voice", "Voice", listOf(SettingsItem.Note { "" }), master = master(true)),
                SettingsSection("radio", "Radio", listOf(SettingsItem.Note { "" }), master = master(true), status = { running }),
                SettingsSection("base", "Wall base", listOf(SettingsItem.Note { "" }), master = master(true), unavailable = { "no base port" }),
                SettingsSection("music", "Music", listOf(SettingsItem.Note { "" }), master = master(false)),
            ), "0.4.3", setOf("voice", "radio", "base", "music"))
        })
        o.previewSection("music") // opens the fold too
        Mockup.layout(o)
        fun chipOf(name: String): String? {
            val row = Mockup.label(o, name).parent as ViewGroup
            assertEquals("the name first", Mockup.label(o, name), row.getChildAt(0))
            return (1 until row.childCount).map { row.getChildAt(it) }.firstOrNull { it.contentDescription?.startsWith("status ") == true }
                ?.contentDescription?.removePrefix("status ")?.toString()
        }
        assertEquals("On", chipOf("Voice"))
        assertEquals("Running", chipOf("Radio"))
        assertEquals("Can't run", chipOf("Wall base"))
        assertEquals("Off", chipOf("Music"))
        assertEquals("a core section has none", null, runCatching { chipOf("Dashboard") }.getOrNull())
        fun x(v: View) = IntArray(2).also { v.getLocationInWindow(it) }[0]
        val xs = listOf("Voice", "Radio", "Wall base", "Music").map { x(Mockup.label(o, it)) }.toSet()
        assertEquals("every pane's name starts at the same x", 1, xs.size)
    }

    @Test
    fun aPaneTurnedOffFromHomeAssistantChangesItsOpenPage() {
        // CodeRabbit on #235: the switch followed, the page kept the pane's controls.
        val off = mutableSetOf<String>()
        val o = panes(off)
        o.previewSection("b")
        Mockup.idle()
        assertTrue(shown(o, "b is on"))
        off += "b"
        o.refresh()
        Mockup.idle()
        assertTrue(shown(o, "b is off"))
        assertTrue(shown(o, "Off · 1"))
    }

    @Test
    fun aPageWhoseItemsChangeWhileOpenIsDrawnAgain() {
        // CodeRabbit on #235: a base mounted while the page was open kept the "no base" card.
        var attached = false
        fun model() = KioskSettingsOverlay.Model(listOf(SettingsSection("wall-base", "Wall base",
            if (attached) listOf(SettingsItem.Info({ "Relay 1" }, { "On" })) else listOf(SettingsItem.Note { "No base connected" }),
        )), "0.4.3", setOf("wall-base"))
        val o = open(model = { model() }).apply { reload = ::model }
        assertTrue(shown(o, "No base connected"))
        o.refresh()
        assertTrue("the same shape: not drawn again", shown(o, "No base connected"))
        attached = true
        o.refresh()
        Mockup.idle()
        assertTrue(shown(o, "Relay 1"))
        assertFalse(shown(o, "No base connected"))
    }

    /**
     * #269, CodeRabbit on #331: an action reloaded with the same title but another zone shows the new line and
     * runs the new zone, not the one the row was drawn with.
     */
    @Test
    fun anActionRunsTheModelsCurrentAction() {
        var zone = "Europe/London"
        val used = ArrayList<String>()
        fun model() = KioskSettingsOverlay.Model(listOf(SettingsSection("test", "Test", listOf(
            zone.let { z -> SettingsItem.Action("Home Assistant's time zone", { "like $z" }, if (z == "Europe/London") "Use it" else "Use Dublin") { done -> used += z; done(null) } },
        ))), "0.4.3", setOf("test"))
        val o = open(model = { model() }).apply { reload = ::model }
        assertTrue(shown(o, "like Europe/London"))
        zone = "Europe/Dublin"
        o.refresh()
        Mockup.idle()
        assertTrue("the new line", shown(o, "like Europe/Dublin"))
        assertTrue("the new button word", shown(o, "Use Dublin") && !shown(o, "Use it"))
        Mockup.label(o, "Use Dublin").performClick()
        settle()
        assertEquals(listOf("Europe/Dublin"), used)
    }

    @Test
    fun aSliderFollowsAValueChangedElsewhere() {
        // CodeRabbit on #235: Home Assistant set the volume, the open page kept the old one.
        var volume = 40f
        val o = one(listOf(SettingsItem.Slider("Volume", { volume }, 0f, 100f, 1f, { "${it.toInt()} %" }) { v, done -> volume = v; done(null) }))
        assertTrue(shown(o, "40 %"))
        volume = 25f
        o.refresh()
        assertTrue(shown(o, "25 %"))
        val slider = Mockup.label(o, "Volume").let { generateSequence(listOf<View>(o)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null } }
            .flatten().filterIsInstance<dev.glassworks.ui.GlassSlider>().single() }
        assertEquals(25f, slider.value, 0f)
    }

    @Test
    fun aPageIsDrawnFromThePaneThatRunsNow() {
        // CodeRabbit on #235: after a device restart the tiles kept reading the stopped pane.
        class Run(val reading: String)
        var running = Run("23 % (stopped pane)")
        fun model() = running.let { r ->
            KioskSettingsOverlay.Model(listOf(SettingsSection("diagnostics", "Diagnostics", listOf(SettingsItem.Info({ "CPU" }, { r.reading })), source = r)), "0.4.3", setOf("diagnostics"))
        }
        val o = open(model = { model() }).apply { reload = ::model }
        assertTrue(shown(o, "23 % (stopped pane)"))
        running = Run("9 % (new pane)")
        o.refresh()
        Mockup.idle()
        assertTrue(shown(o, "9 % (new pane)"))
    }

    @Test
    fun nativeViewsOfAnOldPaneAreLetGoAndOnlyTheShownOneRefreshes() {
        // #235 verifier N5: views keyed by the running pane piled up across device restarts, and every
        // kept view refreshed every tick, shown or not.
        var run = 1
        val refreshed = HashMap<String, Int>()
        fun native(key: String) = SettingsItem.Native(key) { host ->
            object : SettingsItem.NativeView {
                override val view = android.widget.TextView(host.context).apply { text = key }
                override fun refresh() { refreshed[key] = (refreshed[key] ?: 0) + 1 }
            }
        }
        fun model() = KioskSettingsOverlay.Model(listOf(
            SettingsSection("a", "A", listOf(native("a-run$run"))),
            SettingsSection("b", "B", listOf(native("b-run$run"))),
        ), "0.4.3", setOf("a", "b"))
        val o = open(model = { model() }).apply { reload = ::model }
        o.previewSection("b")
        o.previewSection("a")
        Mockup.idle()
        assertEquals(setOf("a-run1", "b-run1"), o.keptNatives)
        refreshed.clear()
        o.refresh()
        assertEquals("only the page on screen", mapOf("a-run1" to 1), refreshed.toMap())
        run = 2 // the device restarted: new panes, new keys
        o.refresh()
        Mockup.idle()
        assertEquals("the old pane's views are let go of", setOf("a-run2"), o.keptNatives)
    }

    @Test
    fun aPaneTurnedBackOnFromHomeAssistantRedrawsItsPageAndLeavesTheFold() {
        // #235 verifier N6.
        val off = mutableSetOf("b")
        val o = panes(off)
        o.previewSection("b")
        Mockup.idle()
        assertTrue(shown(o, "b is off"))
        assertTrue(shown(o, "Off · 1"))
        off -= "b"
        o.refresh()
        Mockup.idle()
        assertTrue("the page is the pane's own again", shown(o, "b is on"))
        assertFalse("nothing left to fold", shown(o, "Off · 1"))
    }

    @Test
    fun aChoiceFollowsAValueChangedElsewhere() {
        // CodeRabbit on #235: Home Assistant picked another wake word; the open page kept the old name.
        var word = "okay_nabu"
        val o = one(listOf(SettingsItem.Choice("Wake word", { word }, { listOf("okay_nabu" to "Okay Nabu", "hey_jarvis" to "Hey Jarvis") }) { v, done -> word = v; done(null) }))
        assertTrue(shown(o, "Okay Nabu"))
        word = "hey_jarvis"
        o.refresh()
        assertTrue(shown(o, "Hey Jarvis"))
        assertFalse(shown(o, "Okay Nabu"))
    }

    @Test
    fun switchingTabsReusesSidebarRowsAndReleasesLayersOnClose() {
        val o = withOverview()
        Mockup.layout(o)
        val sidebar = views(o).filterIsInstance<SettingsSidebar>().single()
        assertEquals("wide sidebar avoids persistent FBO layer", View.LAYER_TYPE_NONE, sidebar.layerType)
        val screenRow = views(sidebar).first { it.isClickable && it.contentDescription == "Screen" }
        val overviewRow = views(sidebar).first { it.isClickable && it.contentDescription == "Overview" }
        assertTrue("overview selected initially", overviewRow.isSelected)
        assertFalse("screen unselected initially", screenRow.isSelected)

        screenRow.performClick()
        Mockup.idle()
        assertFalse("in-place pill alpha toggle avoids sidebar relayout", sidebar.isLayoutRequested)
        Mockup.layout(o)
        assertTrue("same sidebar row view reused in place", views(sidebar).any { it === screenRow })
        assertTrue("same overview row view reused in place", views(sidebar).any { it === overviewRow })
        assertTrue("screen selected after switch", screenRow.isSelected)
        assertFalse("overview unselected after switch", overviewRow.isSelected)

        overviewRow.performClick()
        Mockup.idle()
        Mockup.layout(o)
        assertTrue("overview selected again", overviewRow.isSelected)
        assertFalse("screen unselected again", screenRow.isSelected)

        // Page stays unlayered on open and tab switch, then promotes lazily on first scroll touch when scrollable.
        val ov = views(o).filterIsInstance<OverviewPage>().single()
        var p: View? = ov.parent as? View
        while (p != null && p !is android.widget.ScrollView) p = p.parent as? View
        val scroller = p as android.widget.ScrollView
        assertEquals("no eager FBO allocated on open or tab switch", View.LAYER_TYPE_NONE, ov.layerType)
        val down = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        scroller.dispatchTouchEvent(down)
        down.recycle()
        val up = android.view.MotionEvent.obtain(0L, 10L, android.view.MotionEvent.ACTION_UP, 100f, 100f, 0)
        scroller.dispatchTouchEvent(up)
        up.recycle()
        if (ov.height > scroller.height) {
            assertEquals("scrollable page promotes lazily on first touch", View.LAYER_TYPE_HARDWARE, ov.layerType)
        }

        o.hide()
        Mockup.idle()
        assertEquals("overlay layer cleared on close", View.LAYER_TYPE_NONE, o.layerType)
        assertEquals("sidebar layer stays none", View.LAYER_TYPE_NONE, sidebar.layerType)
        assertTrue("settled page layers cleared on close", views(o).filterIsInstance<OverviewPage>().all { it.layerType == View.LAYER_TYPE_NONE })
    }

    @Test
    fun overviewReusesPassedModel() {
        val f = dev.glassworks.manage.ManageFixture()
        val a = Mockup.activity()
        val m = MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true)))
        val panes = m.sections.filter { it.id in m.panes }.map { dev.glassworks.manage.paneRow(it.id, it) }
        var fallbackCalls = 0
        var reusedCalls = 0
        var seenModel: KioskSettingsOverlay.Model? = null
        val o = KioskSettingsOverlay(a).apply {
            overview = KioskSettingsOverlay.Overview(
                status = {
                    fallbackCalls++
                    f.status.copy(panes = panes, sections = m.sections)
                },
                actions = f.actions,
                statusFor = { passed ->
                    reusedCalls++
                    seenModel = passed
                    f.status.copy(panes = panes, sections = m.sections)
                },
            )
        }
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(m)
        Mockup.idle()
        assertEquals("reused model path used instead of duplicate model build", 0, fallbackCalls)
        assertTrue("statusFor invoked", reusedCalls >= 1)
        assertEquals("statusFor received the exact passed model", m, seenModel)
    }

    @Test
    fun scrollLayerReleasesAfterIdleAndOnTrimMemoryClearsLayer() {
        val a = Mockup.activity()
        val f = dev.glassworks.manage.ManageFixture()
        val m = MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true)))
        val panes = m.sections.filter { it.id in m.panes }.map { dev.glassworks.manage.paneRow(it.id, it) }
        val o = KioskSettingsOverlay(a).apply {
            reload = { m }
            overview = KioskSettingsOverlay.Overview(
                status = { f.status.copy(panes = panes, sections = m.sections) },
                actions = f.actions,
                statusFor = { f.status.copy(panes = panes, sections = m.sections) },
            )
        }
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(m)
        Mockup.idle()
        Mockup.layout(o)

        val ov = views(o).filterIsInstance<OverviewPage>().single()
        var p: View? = ov.parent as? View
        while (p != null && p !is android.widget.ScrollView) p = p.parent as? View
        val scroller = p as android.widget.ScrollView

        // Touch promotes scrollable page layer; settling past idle delay drops it automatically.
        val down = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        scroller.dispatchTouchEvent(down)
        down.recycle()
        val up = android.view.MotionEvent.obtain(0L, 10L, android.view.MotionEvent.ACTION_UP, 100f, 100f, 0)
        scroller.dispatchTouchEvent(up)
        up.recycle()
        assertTrue("overview is taller than scroll viewport", ov.height > scroller.height)
        assertEquals("scrollable page promotes on touch", View.LAYER_TYPE_HARDWARE, ov.layerType)

        org.robolectric.shadows.ShadowLooper.idleMainLooper(1000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("scroll layer released shortly after scrolling stops", View.LAYER_TYPE_NONE, ov.layerType)

        // Promote again, then send onTrimMemory: active hardware layer drops immediately.
        val down2 = android.view.MotionEvent.obtain(1000L, 1000L, android.view.MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        scroller.dispatchTouchEvent(down2)
        down2.recycle()
        val up2 = android.view.MotionEvent.obtain(1000L, 1010L, android.view.MotionEvent.ACTION_UP, 100f, 100f, 0)
        scroller.dispatchTouchEvent(up2)
        up2.recycle()
        assertEquals("layer re-promoted on next touch", View.LAYER_TYPE_HARDWARE, ov.layerType)

        (a.applicationContext as Application).onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals("onTrimMemory releases active scroll layer", View.LAYER_TYPE_NONE, ov.layerType)

        // Promote again, start hiding (which cancels idleRelease), then reopen before the close fade ends:
        // temporary page layer must not remain stuck on idle Overview.
        val down3 = android.view.MotionEvent.obtain(2000L, 2000L, android.view.MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        scroller.dispatchTouchEvent(down3)
        down3.recycle()
        val up3 = android.view.MotionEvent.obtain(2000L, 2010L, android.view.MotionEvent.ACTION_UP, 100f, 100f, 0)
        scroller.dispatchTouchEvent(up3)
        up3.recycle()
        assertEquals("layer re-promoted before interrupted hide", View.LAYER_TYPE_HARDWARE, ov.layerType)

        o.hide()
        o.show(m)
        Mockup.idle()
        assertEquals("interrupted hide must not retain temporary scroll layer", View.LAYER_TYPE_NONE, ov.layerType)
    }

    @Test
    @Config(qualifiers = "w800dp-h700dp-mdpi")
    fun verticalSplitScreenResizeUpdatesSectionPaddingAndStage() {
        val o = open()
        val sectionPage = KioskSettingsOverlay::class.java.getDeclaredField("sectionPage").apply { isAccessible = true }.get(o) as View
        val dp = o.resources.displayMetrics.density
        assertEquals((28f * dp).toInt(), sectionPage.paddingTop)
        // Vertical split-screen resize: width stays 800 dp, height drops below 600 dp.
        o.resources.configuration.screenHeightDp = 450
        Mockup.layout(o, 800, 450)
        assertEquals("height-only resize recalculates padding", (20f * dp).toInt(), sectionPage.paddingTop)
    }
}
