package dev.glassworks.manage

import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.i18n.Language
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsSection
import dev.glassworks.platform.AppBuild
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.shellyxl.relay.RelayDefinition
import dev.glassworks.shellyxl.relay.RelayDriver
import dev.glassworks.shellyxl.relay.RelayPane
import dev.glassworks.ui.Mockup
import dev.glassworks.web.PageShell.esc
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/** The Shelly X1i's and X2i's Relay page on the panel and in Manage: the same wall base on both, and nothing to change it with. Set -Ps1MockupDir to keep the pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h480dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShellyWallBaseManageTest {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val device = Executors.newSingleThreadScheduledExecutor()

    @Before fun interFromSources() = Mockup.interFromSources()
    @After fun shutdown() { device.shutdownNow(); Language.reset() }

    private class Relay(var on: Boolean = false) : RelayDriver {
        override fun read() = on
        override fun write(on: Boolean): Boolean { this.on = on; return true }
    }

    private fun page(report: String, second: Relay = Relay()) = relayPage({ report }, second).second

    /** The running pane, and its page as the menu reads it again. */
    private fun relayPage(report: () -> String?, second: Relay): Pair<RelayPane, () -> SettingsSection> {
        val file = app.getSharedPreferences("shelly-relay", Context.MODE_PRIVATE)
        val def = RelayDefinition(file, Relay(), hasButtons = false, relay2 = second, baseReport = report)
        val ctx = PaneContext(
            app, { file }, DeviceIdentity("x1i", "X1i", "02:00:00:00:00:01", "x", "x", "Shelly", "Wall Display X1i", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> }, build = AppBuild("1.0.0", 10000, debug = false),
        )
        val pane = def.pane(ctx, device).apply { refresh() }
        return pane to { def.settings(pane).single() }
    }

    private fun panel(page: () -> SettingsSection): KioskSettingsOverlay {
        val model = { KioskSettingsOverlay.Model(listOf(page()), "1.0.0", setOf("relay")) }
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.reload = model
        o.show(model())
        o.previewSection("relay")
        Mockup.idle()
        Mockup.layout(o, SIZE, SIZE)
        return o
    }

    private fun manage(page: () -> SettingsSection): String {
        val f = ManageFixture()
        f.statusFn = { page().let { s -> f.status.copy(panes = listOf(paneRow(s.id, s)), sections = listOf(s)) } }
        return f.Browser().also { it.signInWithHa() }.get("/relay").text()
    }

    private val cases = listOf(
        Triple("one", "166", listOf("One output")),
        Triple("two", "300", listOf("Two outputs")),
        Triple("dimmer", "400", listOf("Dimmer", "Glassworks can't control the dimmer yet.")),
        Triple("none", "3300", listOf("None", "If you change the wall base, restart the panel.")),
        Triple("unknown", "", listOf("Not detected", "Both relays stay available. If you change the wall base, restart the panel.")),
    )

    @Test fun thePanelAndManageSayTheSameAndOfferNoChoice() {
        for ((name, report, words) in cases) check(name, page(report), words)
        check("held", page("166", Relay(on = true)), listOf("One output", "A relay that's on or can't be read keeps its control until it's off."))
    }

    /** The rows stay the same while relay 2 keeps its control, so nothing but the words changes on the open page. */
    @Test fun anOpenPageFollowsALateAnswer() {
        var report: String? = null
        val second = Relay(on = true)
        val (pane, page) = relayPage({ report }, second)
        val o = panel(page)
        fun texts() = texts(o)
        assertTrue("Not detected" in texts())

        report = "166"
        pane.refresh()
        o.refresh()
        assertTrue(texts().toString(), "One output" in texts())
        assertTrue(texts().toString(), "A relay that's on or can't be read keeps its control until it's off." in texts())
        assertFalse("Not detected" in texts())
        assertTrue("Relay 2" in texts())

        second.on = false
        pane.refresh()
        o.refresh()
        assertTrue("One output" in texts())
        assertFalse("Relay 2" in texts())
        assertFalse("A relay that's on or can't be read keeps its control until it's off." in texts())
    }

    private fun texts(v: View): List<String> = when {
        !v.isShown -> emptyList()
        v is TextView -> listOf(v.text.toString())
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun check(name: String, page: () -> SettingsSection, words: List<String>) {
        val o = panel(page)
        val html = manage(page)
        if (Mockup.dir != null) {
            Mockup.save("wall-base-$name-panel", o, SIZE, SIZE)
            Mockup.page("wall-base-$name-manage", html)
        }
        if (Mockup.lang != null) return
        for (w in words + "Wall base") {
            val label = Mockup.label(o, w) as TextView
            assertTrue("$name: the panel shows $w", label.isShown)
            assertFalse("$name: $w isn't a control", generateSequence(label as View) { it.parent as? View }.takeWhile { it !== o }.any { it.hasOnClickListeners() })
            assertTrue("$name: Manage shows $w", esc(w) in html)
        }
        assertFalse("$name: nothing to post", Regex("""name="key" value="(wall-base|Wall base)"""").containsMatchIn(html))
        assertEquals("$name: as many relays in Manage", page().items.count { dev.glassworks.pane.SettingsChange.titleOf(it).matches(Regex("Relay \\d")) }, Regex("""name="key" value="Relay \d"""").findAll(html).count())
    }

    private companion object {
        /** The X1i's screen is 720 pixels square. */
        const val SIZE = 720
    }
}
