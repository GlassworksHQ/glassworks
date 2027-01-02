package dev.glassworks.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.ui.Mockup
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/** A pane's page in the approved layout (2026-11-15), at the S1's size: cards of rows, values on the right. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanePageLayoutTest {
    @get:Rule val light = LightInPlace()
    @Before fun interFromSources() = Mockup.interFromSources()

    private val page = SettingsSection("assist", "Voice", listOf(
        SettingsItem.Status({ "Listening" }, ok = { true }),
        SettingsItem.Group("On the panel", listOf(
            SettingsItem.Choice("Wake word", { "okay_nabu" }, { listOf("okay_nabu" to "Okay Nabu") }) { _, d -> d(null) },
            SettingsItem.Switch("Sound when listening", "A short chime", { true }) { _, d -> d(null) },
        )),
        SettingsItem.States("In Home Assistant") { listOf(SettingsItem.StateRow("Assist in progress", "Off")) },
    ), master = SettingsItem.Switch("Voice", "", { true }) { _, d -> d(null) })

    private fun open(): KioskSettingsOverlay {
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.show(KioskSettingsOverlay.Model(listOf(page, SettingsSection("other", "Other", listOf(SettingsItem.Note { "x" }))), "0.4.3", setOf("assist", "other")))
        Mockup.idle()
        Mockup.layout(o)
        return o
    }

    /** Where [v] is in the menu. */
    private fun at(v: View) = IntArray(2).also { v.getLocationInWindow(it) }.let { (x, y) -> android.graphics.Rect(x, y, x + v.width, y + v.height) }

    private fun rowOf(v: View): View = generateSequence(v) { it.parent as? View }.first { it.parent.javaClass.simpleName == "Columns" }

    @Test @Config(qualifiers = "w600dp-h900dp-port-hdpi")
    fun addressAndStatesFollowTheSpaceBesideTheSidebar() {
        val address = "http://homeassistant.local:8123/lovelace/panel"
        val name = "Connected dashboard clients right now"
        val state = "Living room panel 101"
        val section = SettingsSection("dashboard", "Dashboard", listOf(
            SettingsItem.Text("Home Assistant", "", SettingsItem.TextKind.ADDRESS, { address }) { _, done -> done(null) },
            SettingsItem.States("In Home Assistant") { listOf(SettingsItem.StateRow(name, state)) },
        ))
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.show(KioskSettingsOverlay.Model(listOf(section), "0.4.3"))
        o.previewSection(section.id)
        Mockup.idle()
        val title = Mockup.label(o, "Home Assistant")
        val url = Mockup.label(o, address)
        val labels = listOf(Mockup.label(o, name), Mockup.label(o, state))
        for (w in listOf(900, Mockup.W, 900)) {
            Mockup.layout(o, w, if (w == 900) 1350 else Mockup.H)
            Mockup.assertFullText(url)
            labels.forEach(Mockup::assertFullText)
            assertTrue("the address under its name", at(url).top >= at(title).bottom)
            assertEquals("on ${w}px, the name's lines", w == 900, labels[0].lineCount > 1)
        }
    }

    @Test
    fun aRowsValueSitsUnderItsName() {
        val o = open()
        val name = Mockup.label(o, "Wake word")
        val value = Mockup.label(o, "Okay Nabu")
        assertEquals(at(name).left, at(value).left)
        assertTrue(at(value).top >= at(name).bottom)
        assertTrue("a finger's height: ${rowOf(name).height}", rowOf(name).height >= (60 * o.resources.displayMetrics.density).toInt())
    }

    /** #4449: groups stand two by two under the lamp, each under its name; the status line has the whole width. */
    @Test
    fun groupsStandSideBySideWhereThereIsRoom() {
        val o = open()
        val first = at(Mockup.label(o, "On the panel"))
        val second = at(Mockup.label(o, "In Home Assistant"))
        assertEquals("their names at one height", first.top, second.top)
        assertTrue(second.left > first.right)
        val rows = listOf("Wake word", "Sound when listening").map { at(rowOf(Mockup.label(o, it))) }
        assertTrue("in half a page one row under the other", rows[1].top > rows[0].bottom && rows[1].left == rows[0].left && rows[0].right < second.left)
        assertTrue(at(Mockup.label(o, "Listening")).bottom < first.top)
        // No room for two: one under the other.
        Mockup.layout(o, 1000, 720)
        assertTrue(at(Mockup.label(o, "In Home Assistant")).top > at(Mockup.label(o, "Sound when listening")).bottom)
    }

    /** Rows with no group go two by two, as high as each other; one alone, a line of text and an address have the whole width. */
    @Test
    fun rowsGoTwoByTwo() {
        fun link(n: String, line: String = "") = SettingsItem.Link(n, line) {}
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.show(KioskSettingsOverlay.Model(listOf(
            SettingsSection("four", "Four", listOf(link("A", "a line that needs more than one line in half of a page, so its row is higher than the other"), link("B"), SettingsItem.Note { "a note" }, link("C"))),
            SettingsSection("one", "One", listOf(link("Alone"))),
            SettingsSection("note", "Note", listOf(link("Only"), SettingsItem.Note { "with a note" })),
            SettingsSection("address", "Address", listOf(SettingsItem.Text("Where", "", SettingsItem.TextKind.ADDRESS, { "http://homeassistant.local:8123" }) { _, d -> d(null) }, link("D"), link("E"))),
        ), "0.4.3"))
        Mockup.idle(); Mockup.layout(o)
        fun row(n: String) = at(rowOf(Mockup.label(o, n)))
        assertTrue(row("A").top == row("B").top && row("A").bottom == row("B").bottom && row("B").left > row("A").right)
        assertTrue("the note under both", row("a note").top >= row("A").bottom && row("a note").width() > row("A").width() * 2)
        assertTrue(row("C").top >= row("a note").bottom && row("C").left == row("A").left)
        val whole = row("a note").width()
        o.previewSection("one")
        Mockup.idle(); Mockup.layout(o)
        assertEquals(whole, row("Alone").width())
        o.previewSection("note")
        Mockup.idle(); Mockup.layout(o)
        assertEquals("a note is nothing to stand beside", whole, row("Only").width())
        o.previewSection("address")
        Mockup.idle(); Mockup.layout(o)
        assertEquals(whole, row("Where").width())
        assertTrue(row("D").top >= row("Where").bottom && row("E").top == row("D").top)
    }

    @Test
    fun aLinksLineFollowsTheModel() {
        // #301 verifier: the page is drawn again only when its shape changes, so a link's line froze.
        var mode = "Zigbee coordinator (TCP)"
        fun model() = KioskSettingsOverlay.Model(listOf(SettingsSection("device", "S1 Plus", listOf(SettingsItem.Link("Radio mode", mode) {}))), "0.4.3")
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity())).apply { reload = ::model }
        o.show(model())
        Mockup.idle()
        mode = "Thread border router"
        o.refresh()
        assertEquals("Thread border router", Mockup.label(o, "Thread border router").text.toString())
        assertTrue(Mockup.label(o, "Thread border router").isShown)
    }

    @Test
    fun aLinkFollowsItsOwnLineWhenAnotherGroupHasOneOfTheSameName() {
        // CodeRabbit on #301: refreshed links were found by title alone; the key is the group path and the title.
        var first = "1a"
        var second = "2a"
        fun model() = KioskSettingsOverlay.Model(listOf(SettingsSection("p", "P", listOf(
            SettingsItem.Group("First", listOf(SettingsItem.Link("Status", first) {})),
            SettingsItem.Group("Second", listOf(SettingsItem.Link("Status", second) {})),
        ))), "0.4.3")
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity())).apply { reload = ::model }
        o.show(model())
        Mockup.idle()
        first = "1b"; second = "2b"
        o.refresh()
        assertTrue(Mockup.label(o, "1b").isShown)
        assertTrue(Mockup.label(o, "2b").isShown)
    }

    @Test
    fun statesAndBlueprintsInAGroupAreDrawnByTheirOwnBuilders() {
        // CodeRabbit on #301: a grouped States or Blueprints hit error("laid out by layOut").
        val bp = dev.glassworks.pane.Blueprint("p", "panes/p/blueprints/x.yaml", "A blueprint", "What it does.")
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.show(KioskSettingsOverlay.Model(listOf(SettingsSection("p", "P", listOf(SettingsItem.Group("More", listOf(
            SettingsItem.States("In Home Assistant") { listOf(SettingsItem.StateRow("Base power", "12 W")) },
            SettingsItem.Blueprints(listOf(bp), { s -> dev.glassworks.pane.blueprintCard(listOf(bp), s, dev.glassworks.pane.BlueprintAccess.Admin(emptyList()), "http://homeassistant.local:8123", "v0.5.0") }, {}),
        ))))), "0.4.3"))
        Mockup.idle()
        assertTrue(Mockup.label(o, "12 W").isShown)
        assertTrue(Mockup.label(o, "A blueprint").isShown)
    }
}
