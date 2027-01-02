package dev.glassworks.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Mockup
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * Panes' states at the panel's size: the sidebar's dots and the Overview's chips, with real text measuring (native graphics, Inter), so a
 * cut word shows: the legacy graphics mode measures text wrong.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RailChipsTest {
    @get:Rule val light = LightInPlace()
    /** The settings' faint ink (SETTINGS_COLORS): 4.5 to 1 on night. */
    private val SETTINGS_FAINT = 0xff7a7a84.toInt()

    @Before fun interFromSources() = Mockup.interFromSources()

    private fun open(model: (android.content.Context) -> KioskSettingsOverlay.Model): KioskSettingsOverlay {
        val a = Mockup.activity()
        val o = KioskSettingsOverlay(a)
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(model(a))
        Mockup.idle()
        return o
    }

    /**
     * #253 verifiers: the sidebar reads a pane's state from paneState, as the Manage page's nav. Off wins over
     * can't run: such a pane folds under "Off" and isn't greyed; a pane that is on but can't run is greyed
     * with its dot.
     */
    @Test
    fun offWinsOverCantRunAndCantRunGreys() {
        fun master(on: Boolean) = SettingsItem.Switch("x", "", { on }) { _, d -> d(null) }
        val o = open { _ ->
            KioskSettingsOverlay.Model(listOf(
                SettingsSection("radio", "Radio", listOf(SettingsItem.Note { "" }), master = master(true)),
                SettingsSection("wall-base", "Wall base", listOf(SettingsItem.Note { "" }), master = master(true), unavailable = { "no base port" }),
                SettingsSection("bluetooth-proxy", "Bluetooth proxy", listOf(SettingsItem.Note { "" }), master = master(false), unavailable = { "it has no Bluetooth LE" }),
            ), "0.4.3", setOf("radio", "wall-base", "bluetooth-proxy"))
        }
        fun railName(title: String) = generateSequence(listOf<View>(o)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null } }
            .flatten().filter { it.contentDescription == title && it is ViewGroup }.map { (it as ViewGroup).getChildAt(0) }
            .filterIsInstance<android.widget.TextView>().single()
        fun chips() = generateSequence(listOf<View>(o)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null } }
            .flatten().filter { it.contentDescription?.startsWith("status ") == true && it.isShown }.map { it.contentDescription.toString() }.toList()
        o.previewSection("radio")
        Mockup.idle()
        assertTrue("folded under Off", runCatching { Mockup.label(o, "Off · 1") }.isSuccess)
        assertEquals("on but can't run: greyed", SETTINGS_FAINT, railName("Wall base").currentTextColor)
        assertEquals(listOf("status On", "status Can't run"), chips())
        // Picked, the off pane opens its fold: drawn as picked, not greyed, with the Off chip.
        o.previewSection("bluetooth-proxy")
        Mockup.idle()
        assertEquals("off and can't run: not greyed", Glass.TX, railName("Bluetooth proxy").currentTextColor)
        assertTrue("status Off" in chips())
    }

    /** The menu on its Overview, with [panes] as the Manage page's status has them. */
    private fun overview(panes: List<dev.glassworks.manage.PaneRow>): KioskSettingsOverlay {
        val f = dev.glassworks.manage.ManageFixture()
        val a = Mockup.activity()
        val o = KioskSettingsOverlay(a)
        o.overview = KioskSettingsOverlay.Overview({ f.status.copy(panes = panes) }, f.actions)
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(KioskSettingsOverlay.Model(emptyList(), "0.4.3"))
        Mockup.layout(o)
        return o
    }

    private fun views(o: View) = generateSequence(listOf(o)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null } }.flatten()

    /**
     * #235, #249: long names and lines on the Overview's cards stay inside them, whole where they fit in two lines, with the
     * card's switch still there.
     */
    @Test
    fun longNamesAndLinesStayInsideTheirCard() {
        val line = "A line under the pane's name that runs on for a good while longer than any card is wide, whatever its panel"
        fun row(id: String, title: String, kind: dev.glassworks.pane.PaneState.Kind, word: String? = null) =
            dev.glassworks.manage.PaneRow(id, title, dev.glassworks.pane.PaneState(kind, line, word), id)
        val rows = arrayOf(
            row("bluetooth-proxy", "Bluetooth proxy for everything upstairs", dev.glassworks.pane.PaneState.Kind.CANT_RUN),
            row("diagnostics", "Diagnostics", dev.glassworks.pane.PaneState.Kind.PROBLEM),
            row("radio", "Radio", dev.glassworks.pane.PaneState.Kind.RUNNING, "Waiting for Bluetooth to turn on"),
        )
        val o = overview(rows.toList() + dev.glassworks.manage.PaneRow("video", "Video", dev.glassworks.pane.PaneState(dev.glassworks.pane.PaneState.Kind.RUNNING, "Ready"), "video"))
        fun card(name: String) = views(o).filterIsInstance<ViewGroup>().first { it.contentDescription?.startsWith(name) == true && it.isClickable && views(it).any { v -> v is dev.glassworks.ui.PaneIcon.IconView } }
        // The names in a row start at one height, whatever their lines need.
        fun top(name: String) = android.graphics.Rect().also { r -> (o as ViewGroup).offsetDescendantRectToMyCoords(Mockup.label(card(name), name), r) }.top
        assertEquals(top("Diagnostics"), top("Radio"))
        for (r in rows) {
            val card = card(r.title)
            for (t in views(card).filterIsInstance<android.widget.TextView>()) {
                val at = android.graphics.Rect(0, 0, t.width, t.height).also { card.offsetDescendantRectToMyCoords(t, it) }
                assertTrue("${t.text} at $at in ${card.width} by ${card.height}", at.left >= 0 && at.right <= card.width && at.bottom <= card.height)
                assertTrue("${t.text} in ${t.lineCount} lines", t.lineCount in 1..2)
            }
            assertEquals("the name is whole", 0, Mockup.label(card, r.title).let { t -> (0 until t.lineCount).sumOf { t.layout.getEllipsisCount(it) } })
        }
    }
}
