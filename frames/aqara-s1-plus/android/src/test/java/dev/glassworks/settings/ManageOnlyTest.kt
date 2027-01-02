package dev.glassworks.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.manage.LogEntry
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.onlyOnManage
import dev.glassworks.manage.paneRow
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * What the panel's menu shows from its Manage page: the log itself on the Log page, and what only a browser can do, grayed
 * out on the page where someone would look for it. The pictures are written only with -Ps1MockupDir=<dir>.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ManageOnlyTest {
    @get:Rule val light = LightInPlace()
    private val f = ManageFixture()
    private var address: String? = "192.0.2.10:8099"

    @Before fun font() = Mockup.interFromSources()

    private fun line(level: LogEntry.Level, source: String, text: String) {
        f.now += 61_000
        f.log.append(LogEntry(f.now, level, source, text))
    }

    private fun open(): KioskSettingsOverlay {
        val a = Mockup.activity()
        val m = MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true)), status = "Someone near: yes · Room light: 120 lux · Brightness: 40 %")
        val status = { f.status.copy(panes = m.sections.filter { it.id in m.panes }.map { paneRow(it.id, it) }, sections = m.sections) }
        val o = KioskSettingsOverlay(a).apply {
            logReader = { it() }
            reload = { m }
            overview = KioskSettingsOverlay.Overview(status, f.actions, f.log, { onlyOnManage(adb = true, networkAdb = true, installs = true, reboot = true) }, address = { address })
        }
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(m)
        Mockup.idle()
        return o
    }

    private fun page(o: KioskSettingsOverlay, id: String) = o.also { it.previewSection(id); Mockup.idle() }
    private fun texts(v: View): List<String> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v.text.toString())
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }
    private fun row(o: View, name: String): View = generateSequence(Mockup.label(o, name) as View) { it.parent as? View }.first { it is android.widget.LinearLayout }

    @Test fun securityNamesWhatNeedsABrowserAndLeadsThere() {
        val o = page(open(), "security")
        for (t in listOf("Only on the Manage page", "Network ADB", "Allow a new computer", "Allowed computers", "Signed-in browsers")) assertTrue(t, t in texts(o))
        assertTrue(texts(o).any { "192.0.2.10:8099" in it })
        row(o, "Network ADB").performClick()
        Mockup.idle()
        assertTrue("a QR code for it", texts(o.previewSheet()!!).let { "Network ADB" in it && it.any { t -> t.startsWith("Scan with a phone") } })
    }

    @Test fun withoutAnAddressTheRowsStillShowAndOpenNothing() {
        address = null
        val o = page(open(), "security")
        assertTrue("Network ADB" in texts(o))
        assertFalse(row(o, "Network ADB").isClickable)
        assertTrue(texts(o).any { it.startsWith("These need a browser.") })
        address = "192.0.2.10:8099"
        o.refresh(); Mockup.idle()
        assertTrue("an address came up", row(o, "Network ADB").isClickable)
    }

    @Test fun onlyWhatThisPanelsManagePageHas() {
        val none = onlyOnManage(adb = false, networkAdb = false, installs = false, reboot = false).map { it.title }
        assertEquals(listOf("All panels", "Back up and restore settings", "Search the log", "Download diagnostics", "Signed-in browsers"), none)
        assertTrue("each opens a page: http://<address><path>", onlyOnManage(adb = true, networkAdb = true, installs = true, reboot = true).all { it.path.startsWith("/") })
        val o = page(open(), "screen")
        assertFalse("nothing is missing from Screen", "Only on the Manage page" in texts(o))
        page(o, "overview")
        assertTrue(texts(o).containsAll(listOf("Only on the Manage page", "All panels", "Reboot")))
    }

    @Test fun theLogPageShowsTheLog() {
        val o = page(open(), "log")
        assertTrue("Nothing here yet." in texts(o))
        assertFalse("readings are the Screen page's", texts(o).any { "Someone near" in it })
        line(LogEntry.Level.INFO, "Screen", "Screen off after 60 s idle")
        line(LogEntry.Level.ERROR, "Wi-Fi", "Lost the network")
        val fp = List(16) { "AB" }.joinToString(":")
        line(LogEntry.Level.INFO, "Manage", "Alex allowed adb key $fp over USB")
        o.refresh(); Mockup.idle()
        fun lines() = texts(o).filter { "   " in it }.map { it.substringAfter("   ") }
        assertEquals("newest first, without the fingerprint", listOf("Manage   Alex allowed adb key <fingerprint> over USB", "Wi-Fi   Lost the network", "Screen   Screen off after 60 s idle"), lines())
        Mockup.label(o, "Download diagnostics").performClick(); Mockup.idle()
        assertTrue("a QR code for it", "Download diagnostics" in texts(o.previewSheet()!!))
        o.back()
        Mockup.label(o, "Errors").performClick(); Mockup.idle()
        assertEquals(listOf("Wi-Fi   Lost the network"), lines())
        repeat(105) { line(LogEntry.Level.ERROR, "App", "line $it") }
        o.refresh(); Mockup.idle()
        assertEquals("bounded", 100, lines().size)
    }

    /** On a panel the log is read on a thread of its own, which can be done before the card is on the screen. */
    @Test fun aLogReadBeforeTheCardIsShownStillShows() {
        line(LogEntry.Level.INFO, "App", "Glassworks started")
        val o = open()
        o.logReader = { read -> Thread(read).apply { start(); join() } }
        page(o, "log")
        assertTrue(texts(o).any { it.endsWith("Glassworks started") })
    }

    @Test fun aReadThatFailsKeepsTheLinesAndIsTriedAgain() {
        repeat(40) { line(LogEntry.Level.INFO, "App", "line $it") }
        val o = open()
        var pending: (() -> Unit)? = null
        o.logReader = { pending = it }
        page(o, "log")
        fun finish() { pending!!(); pending = null; Mockup.idle(); Mockup.layout(o, Mockup.W, Mockup.H) }
        fun has(t: String) = texts(o).any { it.endsWith(t) }
        finish()
        assertTrue(has("line 39"))
        // The person scrolls down while new lines are read: nothing moves until they're back at the top.
        line(LogEntry.Level.INFO, "App", "second")
        o.refresh()
        val top = Mockup.label(o, "All")
        o.previewScrollTo(texts(o).first { it.endsWith("line 5") }.let { Mockup.label(o, it) })
        finish()
        assertFalse(has("second"))
        o.refresh()
        assertEquals("not read while further down", null, pending)
        o.previewScrollTo(top, alignBottom = true); o.refresh(); finish()
        assertTrue(has("second"))
        // A file that can't be read isn't an empty log.
        line(LogEntry.Level.INFO, "App", "third")
        o.refresh()
        val file = java.io.File(f.dir, "log/log.0")
        val bytes = file.readBytes()
        file.delete(); file.mkdir()
        finish()
        assertTrue("the lines stay", has("second"))
        file.delete(); file.writeBytes(bytes)
        o.refresh(); finish()
        assertTrue("read again", has("third"))
    }

    private fun sample() {
        line(LogEntry.Level.INFO, "App", "Glassworks started")
        line(LogEntry.Level.INFO, "Home Assistant", "Connected")
        line(LogEntry.Level.INFO, "Voice", "Wake word ready")
        line(LogEntry.Level.WARNING, "Wi-Fi", "Weak signal, retrying the connection to the access point in the hallway in 5 s")
        line(LogEntry.Level.ERROR, "Updates", "Couldn't check for updates: timed out")
        line(LogEntry.Level.INFO, "Screen", "Screen off after 60 s idle")
        line(LogEntry.Level.INFO, "Screen", "Screen on: someone came close")
    }

    private fun shots(size: String, w: Int, h: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        java.io.File(Mockup.dir!!, "manage-only").mkdirs()
        sample()
        fun shot(name: String, o: KioskSettingsOverlay) { Mockup.idle(); Mockup.layout(o, w, h); Mockup.save("manage-only/$size-$name", o, w, h) }
        for (id in listOf("log", "screen", "security", "overview")) {
            val o = page(open(), id)
            shot("$id-after", o)
            if (id == "log") continue
            o.previewScrollTo(Mockup.label(o, mapOf("overview" to "Reboot", "screen" to "Someone near: yes · Room light: 120 lux · Brightness: 40 %").getOrDefault(id, "Signed-in browsers")), alignBottom = true)
            shot("$id-after-end", o)
            if (id == "security") { row(o, "Network ADB").performClick(); shot("qr", o) }
        }
    }

    @Test fun s1() = shots("s1", Mockup.W, Mockup.H)

    @Test @Config(qualifiers = "w500dp-h889dp-port-hdpi")
    fun portrait() = shots("portrait", 750, 1334)
}
