package dev.glassworks.manage

import android.app.Application
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.ManagePages
import dev.glassworks.manage.paneRow
import dev.glassworks.manage.text
import dev.glassworks.pane.copyKey
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.platform.AppBuild
import dev.glassworks.web.PageShell.esc
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.s1.KioskApp
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.frame.TimeZoneDefinition
import dev.glassworks.radio.ui.RadioViewWords
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.PaneFixtures
import dev.glassworks.settings.S1Settings
import dev.glassworks.ui.Mockup
import java.net.URLEncoder
import dev.glassworks.s1.manage.S1Manage
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * #242: the panel and the Manage page show the same settings, editable on both, from one model. Walks every
 * section and item the panel's menu draws (the S1's own definitions, every pane running) and checks the
 * Manage page draws the same item, changeable when the panel's is, and that a change from the browser
 * reaches the item's own save. A setting on one side only fails here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class PanelManageParityTest {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val panes = PaneFixtures(app)

    @After fun shutdown() = panes.shutdown()

    /**
     * Words a twin says that its panel view says in its own way (#269), by section. Everything else in a twin
     * must be on the panel's view, and everything its view shows must be in the twin, so a row either side
     * drops fails here. The radio's view picks its role from tiles under a header; its twin is one Role row.
     */
    private fun twinOwn(section: String, word: String): Boolean = section == "radio" && RadioViewWords.twinOwn(panes.coordinator, word)

    /**
     * What a panel view draws that its twin leaves to its own rows, by section: for the radio, the fixture's
     * mode only (the coordinator); RadioTwinTest checks every mode both ways with the same list.
     */
    private fun viewOwn(section: String, text: String): Boolean = section == "radio" && RadioViewWords.own(panes.coordinator, text)

    /** What only the Manage page says, to a screen reader: the themes' lamps, each with its name, stand in place of their heading (#4449). */
    private fun manageOwn(section: String, word: String): Boolean = section == CoreSettings.APPEARANCE && word == CoreSettings.THEME_TITLE

    /** Walk native twins too. A stable form key can differ from the label on the panel. */
    private fun walk(items: List<SettingsItem>, prefix: String = "", f: (SettingsItem, String) -> Unit) = walkTwins(items, prefix) { i, k, _ -> f(i, k) }

    /** The name the page posts for the row called [title]: one renamed since keeps its first name, so older panels still take it. */
    private fun stableKey(title: String) = when (title) {
        "Trusted HTTP addresses" -> "Secure hosts"
        "sounds/wake-sound" -> "On screen/Wake sound"
        else -> title
    }

    /** [walk], saying whether the item is in a native view's twin. */
    private fun walkTwins(items: List<SettingsItem>, prefix: String = "", inTwin: Boolean = false, f: (SettingsItem, String, Boolean) -> Unit) {
        for (i in items) {
            val key = prefix + (i.copyKey ?: SettingsChange.titleOf(i))
            f(i, key, inTwin)
            if (i is SettingsItem.Group) walkTwins(i.items, "$key/", inTwin, f)
            if (i is SettingsItem.Native) walkTwins(SettingsChange.twinOf(i), prefix, true, f)
        }
    }

    /** What the panel's row and the Manage page's both say for [i]. */
    private fun words(i: SettingsItem): List<String> = when (i) {
        is SettingsItem.Note -> listOf(i.text())
        is SettingsItem.Status -> listOf(i.text())
        is SettingsItem.Info -> listOf(i.title(), i.detail()).filter { it.isNotEmpty() }
        is SettingsItem.States -> listOf(i.title) + i.rows().flatMap { listOf(it.name, it.value) }
        is SettingsItem.Tiles -> i.tiles().flatMap { listOf(it.name, it.value) }
        is SettingsItem.Native -> emptyList()
        is SettingsItem.Text -> listOf(i.title, SettingsChange.shown(i))
        is SettingsItem.Slider -> listOf(i.title, i.shown(i.value()))
        is SettingsItem.Duration -> listOf(i.title, i.shown(i.value()))
        is SettingsItem.TimeRange -> listOf(i.title, i.shown(i.value()))
        // A theme picker (#691) shows its title and each card's name; the picked one is ringed and badged, not written.
        is SettingsItem.Choice -> i.swatch?.let { sw -> listOf(i.title) + i.options().map { sw(it.first).group }.distinct() }
            ?: listOf(i.title, SettingsChange.shown(i))
        is SettingsItem.SignIn -> listOf(i.title, i.shown(i.isSet()))
        // Its button may sit elsewhere on the panel (the time zone's "Use it" is in its picker): the row's words.
        is SettingsItem.Action -> listOf(i.title, i.detail()).filter { it.isNotEmpty() }
        else -> listOf(SettingsChange.titleOf(i))
    }

    /** Every word a twin's items say, a group's items' too, with each tile's unit and line. */
    private fun twinWords(items: List<SettingsItem>): Set<String> = items.flatMap { i ->
        words(i) + when (i) {
            is SettingsItem.Group -> twinWords(i.items)
            // Its list's names: the panel can show them all at once (the Zigbee stack's two).
            is SettingsItem.Choice -> i.options().map { it.second }
            is SettingsItem.Tiles -> i.tiles().flatMap { listOf(it.unit, it.detail) }
            else -> emptyList()
        }
    }.filter { it.isNotEmpty() }.toSet()

    /** The words a native view shows now: its visible texts, without glyphs such as the chevron. */
    private fun shownTexts(v: android.view.View): List<String> {
        val out = ArrayList<String>()
        fun walk(x: android.view.View) {
            if (!x.isShown) return
            if (x is android.widget.TextView) x.text?.toString()?.trim()?.takeIf { t -> t.any { it.isLetterOrDigit() } }?.let(out::add)
            if (x is android.view.ViewGroup) for (c in 0 until x.childCount) walk(x.getChildAt(c))
        }
        walk(v)
        return out
    }

    /** The value [i] has now, as a form sends it: posting it back must save and change nothing. */
    private fun current(i: SettingsItem): Map<String, String> = when (i) {
        is SettingsItem.Text -> mapOf("value" to i.value())
        is SettingsItem.Switch -> mapOf("value" to if (i.value()) "on" else "off")
        is SettingsItem.Slider -> mapOf("value" to SettingsChange.plain(i.value()))
        is SettingsItem.Duration -> mapOf("value" to i.value().toString())
        is SettingsItem.Choice -> mapOf("value" to i.value())
        is SettingsItem.TimeRange -> SettingsChange.parseRange(i.value())
            ?.let { (a, b) -> mapOf("on" to "1", "from" to SettingsChange.hhmm(a), "to" to SettingsChange.hhmm(b)) } ?: mapOf("on" to "0")
        else -> error("not changeable: $i")
    }

    @Test fun everySettingOnThePanelIsOnTheManagePageAndChangesThere() {
        val natives = parity(panes.all())
        assertTrue("the panes with native views ran: $natives", natives.containsAll(listOf("radio", "time-zone", "wall-base", "bluetooth-proxy")))
        // The proxy's page was walked listening, in listen and connect: its tiles and both modes, not the no-BLE line.
        val proxyTwin = twinWords(SettingsChange.twinOf(panes.bluetoothProxyDefinition.settings().single().items.filterIsInstance<SettingsItem.Native>().single()))
        assertTrue("the Bluetooth proxy page listening with connections: $proxyTwin",
            proxyTwin.containsAll(listOf("Listening for Home Assistant", "Connections", "of 3", "Listen only", "Listen and connect")))
    }

    /** #269: with no base mounted, the wall base page's "what a base adds" is on both too. With a theme picked, so are its light and dark. */
    @Test fun withoutAWallBaseToo() {
        KioskPrefs(app).overlayTheme = "aurora/light"
        val natives = parity(listOf(panes.wallBase(attached = false)))
        assertTrue(natives.toString(), "wall-base" in natives)
    }

    /**
     * Walks every section of the menu with [running] panes on both surfaces; the sections with a native view. Both draw
     * each section from one reading of the settings: with one each, a pane that starts or stops between the two makes
     * them differ, though neither is wrong (#3228).
     */
    private fun parity(running: List<dev.glassworks.pane.Pane>): Set<String> {
        val model = panes.model(running)
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        var read = model()
        o.reload = { read }
        o.show(read)
        Mockup.idle()

        val f = ManageFixture()
        f.statusFn = { read.let { m -> f.status.copy(panes = m.sections.filter { it.id in m.panes }.map { paneRow(it.id, it) }, sections = m.sections) } }
        val b = f.Browser().also { it.signInWithHa() }
        val natives = HashSet<String>()
        var changed = 0

        for (id in read.sections.map { it.id }) {
            read = model()
            o.show(read)
            val sec = read.sections.firstOrNull { it.id == id } ?: continue
            o.previewSection(sec.id)
            Mockup.idle()
            val path = "/" + sec.id
            val page = b.get(path).text()
            fun onPanel(text: String) = runCatching { Mockup.label(o, text) }.isSuccess
            val nav = page.substringAfter("<aside class=\"side\"").substringBefore("</aside>")
            assertTrue("${sec.id}: the web nav links it, as the rail does", nav.contains("href=\"/${sec.id}\""))
            val keys = SettingsChange.keyed(sec).map { it.key }
            assertEquals("${sec.id}: each changeable item's key is unique on its page", keys.size, keys.toSet().size)
            assertTrue("${sec.id}: no row takes the code dialog's backdrop class", Regex("""class="[^"]*\bdim\b""").find(page) == null)
            assertTrue("${sec.id}: the heading", onPanel(sec.heading) && page.contains(esc(sec.heading)))
            sec.master?.takeIf { sec.unavailable() == null }?.let {
                assertTrue("${sec.id}: its on/off on the page", page.contains("name=\"key\" value=\"${SettingsChange.MASTER}\""))
            }
            walkTwins(sec.items) { item, key, inTwin ->
                // A switch that has nothing to do now (Home Assistant's own colors bring their own light and dark) is on neither.
                if (item is SettingsItem.Switch && !item.shown()) {
                    assertTrue("${sec.id}: the panel hides \"${item.title}\"", item.title !in shownTexts(o))
                    assertTrue("${sec.id}: the Manage page hides \"${item.title}\"", !page.contains(esc(item.title)))
                    return@walkTwins
                }
                for (w in words(item)) {
                    if (!(inTwin && twinOwn(sec.id, w)) && !manageOwn(sec.id, w)) assertTrue("${sec.id}: the panel shows \"$w\"", onPanel(w))
                    assertTrue("${sec.id}: the Manage page shows \"$w\"", page.contains(esc(w)))
                }
                if (item is SettingsItem.Native) natives += sec.id
                if (item is SettingsItem.Native) {
                    // #518: the Manage page draws a view's twin, never a row that says it's on the panel.
                    assertTrue("${sec.id}: ${item.key} has a twin the Manage page draws", SettingsChange.twinOf(item).isNotEmpty())
                    assertTrue("${sec.id}: its twin's rows, not \"On the panel\"", !page.contains(ManagePages.ON_THE_PANEL))
                    // And the other way (#269 verifier): every word the panel's view shows is in its twin, so a row
                    // the twin drops fails here.
                    val twin = twinWords(SettingsChange.twinOf(item))
                    val view = o.previewNative(item.key)?.view ?: error("${sec.id}: the panel drew no ${item.key}")
                    val missing = shownTexts(view).filter { it !in twin && !viewOwn(sec.id, it) }
                    assertTrue("${sec.id}: the panel's view shows $missing, so its twin must have them too ($twin)", missing.isEmpty())
                }
                val posted = stableKey(key)
                val form = page.contains("name=\"key\" value=\"${esc(posted)}\"")
                val link = page.contains("$path?edit=${esc(URLEncoder.encode(posted, "UTF-8"))}\"")
                assertEquals("${sec.id}: \"$key\" is changeable on the Manage page exactly when it is on the panel", SettingsChange.canChange(item), form || link)
            }
            // Each change goes through the item's own save: its value now, sent back, saves and changes nothing.
            for (entry in SettingsChange.keyed(sec, ::stableKey)) {
                val key = entry.key
                val item = entry.item
                if (key == SettingsChange.MASTER && sec.unavailable() != null) continue
                // A sign-in's password is shown on request only, so it has no value here to send back: ManageSettingsTest posts one.
                // An action does something each time it runs: ManageTwinsTest and theTimeZonesUseItIsOnBoth run one.
                if (item is SettingsItem.SignIn || item is SettingsItem.Action) continue
                val before = current(item)
                val r = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to sec.id, "key" to key) + before)
                assertEquals("${sec.id}: \"$key\" saved from the browser (${r.text().substringAfter("class=\"err\"", "").take(120)})", 303, r.status)
                assertEquals("${sec.id}: \"$key\" kept its value", before, current(item))
                changed++
            }
        }
        assertEquals("every change ran on the panel's main thread", changed, f.onMainCalls)
        return natives
    }

    /**
     * #269: Home Assistant's zone keeps another zone's clock, so the panel offers "Use it". The Manage page
     * shows the same row, and its button keeps that zone, as the panel's picker does.
     */
    @Test fun theTimeZonesUseItIsOnBothAndKeepsHomeAssistantsZone() {
        val tz = panes.timeZone(haRule = "GMT0BST,M3.5.0/1,M10.5.0")
        val model = panes.model(listOf(tz))
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.reload = model
        o.show(model())
        o.previewSection("time-zone")
        Mockup.idle()

        val f = ManageFixture()
        f.statusFn = { model().let { m -> f.status.copy(panes = m.sections.filter { it.id in m.panes }.map { paneRow(it.id, it) }, sections = m.sections) } }
        val b = f.Browser().also { it.signInWithHa() }
        val sec = model().sections.first { it.id == "time-zone" }
        val use = SettingsChange.changeable(sec).map { it.second }.filterIsInstance<SettingsItem.Action>().single()
        assertEquals(TimeZoneDefinition.HOME_ASSISTANT, use.title)
        val line = use.detail()
        assertTrue(line, line.contains("like Europe/") && line.endsWith("not the panel's"))
        val zone = line.substringAfter("like ").substringBefore(",")
        assertTrue("the panel shows the row", runCatching { Mockup.label(o, line) }.isSuccess)
        val page = b.get("/time-zone").text()
        assertTrue("the Manage page shows it with Use it", page.contains(esc(line)) && page.contains(">Use it</button>"))

        val r = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "time-zone", "key" to TimeZoneDefinition.HOME_ASSISTANT, "value" to "run"))
        assertEquals(303, r.status)
        assertEquals("the panel keeps Home Assistant's zone now", zone, tz.kept)
        assertEquals(1, f.onMainCalls)
    }

    /**
     * The Manage page's nav lists one page per pane (PaneRow.sectionId): a pane with a second section would
     * land under "Panel". None has one today; this fails the day one does, so the nav is taught first.
     */
    @Test fun everyPaneHasOneSection() {
        val model = panes.model(panes.all())()
        val ids = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false)).paneDefinitions(app).map { it.id }.toSet()
        val sections = model.sections.filter { it.id in model.panes }.map { it.id }
        assertTrue("each pane section has its pane's id: $sections", sections.all { it in ids })
        assertEquals("one section per pane", sections.distinct(), sections)
    }

    @Test fun eitherWakeSoundBackupRestoresTheSameSwitchAndOnlyTheStableKeyIsSaved() {
        val model = panes.model(listOf(panes.voice()))
        val f = ManageFixture()
        fun status() = f.status.copy(sections = model().sections.filter { it.id == "assist" })
        val stable = "On screen/Wake sound"
        val beta = "sounds/wake-sound"
        fun saved() = SettingsBackup.of(status(), 0L).entries.single { it.key == stable || it.key == beta }
        assertEquals(stable, saved().key)
        for ((key, value) in listOf(stable to "off", beta to "on")) {
            val entry = SettingsBackup.Entry("assist", key, "switch", value, "Wake sound")
            val version = if (key == beta) "1.3.0-beta.2" else "1.2.0"
            val file = SettingsBackup("Panel", version, 0L, listOf(entry)).write()
            val row = (SettingsBackup.read(file) as SettingsBackup.Read.Ok).backup.plan(status()).rows.single()
            assertEquals(SettingsBackup.State.CHANGE, row.state)
            SettingsChange.change(row.item!!, row.entry.value) { assertEquals(null, it) }
            assertEquals(value, saved().value)
        }
    }

    @Test fun theManagePageReadsThePanelMenusOwnModel() {
        val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
        val prefs = KioskPrefs(app)
        val tokens = HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = 0 to ""
            override fun get(url: String, maxBytes: Int) = 0 to ""
        })
        val manage = S1Manage(app, runtime, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, prefs)
        // As MainActivity makes it: with the activity's context, which the frame's Device page reads.
        val menu = S1Settings.model(runtime, prefs, runtime.paneDefinitions(app), S1Settings.hasDeviceSettings(runtime, app), fullScreen = {}, context = app)
        fun shape(s: List<SettingsSection>) = s.map { sec ->
            val items = ArrayList<String>()
            walk(sec.items) { i, key -> items += "${i::class.simpleName} $key" }
            listOf(sec.id, sec.heading, sec.master?.title, items)
        }
        assertEquals(shape(menu.sections), shape(manage.status().sections))
        // What the menu says only the Manage page has is what this app's Manage page was built with.
        val only = manage.onlyHere().map { it.title }
        assertEquals(manage.actions.canReboot, "Reboot" in only)
        assertTrue(only.toString(), only.containsAll(listOf("All panels", "Search the log", "Signed-in browsers")))
    }
}
