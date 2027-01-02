package dev.glassworks.manage

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.audio.MasterVolume
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.MenuFixture
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.roundToInt

/**
 * The lamp of Manage's settings pages (Uplight, #4449): what stands over it, how high it is, and a number set there without scripts.
 * With -Ps1MockupDir=<dir> it keeps the pages, to draw at a computer's and a phone's width.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ManageStageTest {
    @Before fun language() = Mockup.interFromSources()

    private val app = RuntimeEnvironment.getApplication()
    private val f = ManageFixture()
    private var volume = MenuFixture.volume()

    private fun open(network: List<SettingsItem> = MenuFixture.network()): ManageFixture.Browser {
        f.statusFn = {
            val m = MenuFixture.model(app, radioDefinition(app, FixedReadout(null, running = true)), volume = volume, wifi = network)
            f.status.copy(panes = m.sections.filter { it.id in m.panes }.map { paneRow(it.id, it) }, sections = m.sections)
        }
        return f.Browser().also { it.signInWithHa() }
    }

    private fun page(b: ManageFixture.Browser, id: String, save: String? = null): String {
        val r = b.get("/$id")
        Mockup.dir?.let { d -> if (save != null) File(d, "stage").apply { mkdirs() }.resolve("$save.html").writeBytes(r.body) }
        return r.text()
    }

    private fun stage(html: String) = html.substringAfter("<div class=\"stage").substringBefore("<div class=\"sb\">")
    private fun key(html: String) = Regex("""name="key" value="([^"]*)"""").find(stage(html))!!.groupValues[1]
    private fun count(html: String, what: String) = html.split(what).size - 1

    @Test fun theVolumeIsSetOnItsLampWithoutAScript() {
        volume = MenuFixture.volume(index = 9)
        val b = open()
        val html = page(b, "sound", "sound")
        val now = (volume.level * 100).roundToInt()
        assertTrue(stage(html), stage(html).contains(""">$now</div>"""))
        assertEquals("ten heights", 10, count(stage(html), "data-n="))
        assertTrue("the lamp is as high", stage(html).contains("--h:${"%.2f".format(java.util.Locale.ROOT, now / 100f)}"))
        assertFalse("its row isn't there a second time", html.contains("type=\"range\""))
        assertFalse(html.contains("<script"))
        fun set(value: String) = assertEquals(303, b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "sound", "key" to key(html), "value" to value)).also {
            assertEquals("back at the two buttons", "/sound#" + Regex("""class="stp" id="([^"]+)"""").find(html)!!.groupValues[1], it.headers["Location"])
        }.status)
        set("30")
        assertEquals(30, (volume.level * 100).roundToInt())
        set("100")
        assertTrue("no higher than the top", page(b, "sound").contains("""value="higher" aria-label="Higher" disabled"""))
        set("0")
        assertTrue(page(b, "sound").contains("""value="lower" aria-label="Lower" disabled"""))
    }

    /** What a press of [button] (Lower, Higher) on the page [html] sends: its form's fields and its own, as a browser does without a script. */
    private fun press(html: String, button: String): Map<String, String> {
        val form = Regex("""<form class="stp".*?</form>""").find(html)!!.value
        val fields = Regex("""<input type="hidden" name="([^"]+)" value="([^"]*)">""").findAll(form).associate { it.groupValues[1] to it.groupValues[2] }
        val (name, value) = Regex("""<button type="submit" name="([^"]+)" value="([^"]+)" aria-label="$button"""").find(form)!!.destructured
        return fields + (name to value)
    }

    /** Two browsers with the same page open: a step on the older one starts from what the panel has now. */
    @Test fun aStepStartsFromWhatThePanelHasNow() {
        volume = MenuFixture.volume(index = 9)
        fun now() = (volume.level * 100).roundToInt()
        val a = open()
        val other = open()
        fun set(b: ManageFixture.Browser, value: String) = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "sound", "key" to key(page(b, "sound")), "value" to value))
        set(other, "60")
        val old = page(a, "sound")
        set(other, "10")
        assertEquals("/sound#" + Regex("""class="stp" id="([^"]+)"""").find(old)!!.groupValues[1], a.post("/settings", press(old, "Lower")).headers["Location"])
        assertEquals("a little lower than 10, never back up near 60", 5, now())
        set(other, "90")
        a.post("/settings", press(old, "Higher"))
        assertEquals(95, now())
        repeat(3) { a.post("/settings", press(old, "Higher")) }
        assertEquals("no higher than the top", 100, now())
        set(other, "0")
        a.post("/settings", press(old, "Lower"))
        assertEquals(0, now())
        assertEquals("only the two ways there are", 422, a.post("/settings", press(old, "Lower") + ("step" to "5")).status)
        assertEquals(0, now())
    }

    /** It said a new version shows there by itself, on a page that never changed. */
    @Test fun afterAskingForUpdatesTheOverviewLoadsOnceMore() {
        val b = f.Browser().also { it.signInWithHa() }
        val r = b.post("/action/update", mapOf("csrf" to b.csrf()))
        assertEquals("/?done=update", r.headers["Location"])
        val page = b.get("/?done=update").text()
        assertTrue("This page reloads in a few seconds" in page)
        assertTrue(Regex("<meta http-equiv=\"refresh\" content=\"\\d+;url=/\">").containsMatchIn(page))
        assertFalse("and only once", "http-equiv=\"refresh\"" in b.get("/").text())
    }

    /** A value that can't be read for a moment is an answer on the page, not the end of the app: it's read on its main thread. */
    @Test fun aStepFromAValueThatCantBeReadIsRefused() {
        var broken = false
        val level = SettingsItem.Slider("Level", { if (broken) error("no reading") else 50f }, 0f, 100f, 1f, { "$it" }) { _, d -> d(null) }
        f.statusFn = { f.status.copy(sections = f.status.sections + SettingsSection("level", "Level", listOf(level))) }
        val b = f.Browser().also { it.signInWithHa() }
        val form = mapOf("csrf" to b.csrf(), "section" to "level", "key" to "Level", "step" to "lower")
        broken = true
        val r = b.post("/settings", form)
        assertEquals(422, r.status)
        assertTrue(r.text().contains("class=\"err\" role=\"alert\""))
        broken = false
        assertEquals(303, b.post("/settings", form).status)
    }

    @Test fun aBrightnessStepStartsFromWhatThePanelHasNow() {
        val prefs = KioskPrefs(app)
        prefs.autoBrightness = false
        val a = open()
        fun set(value: String) = a.post("/settings", mapOf("csrf" to a.csrf(), "section" to "screen", "key" to key(page(a, "screen")), "value" to value))
        set("80")
        val old = page(a, "screen")
        set("30")
        a.post("/settings", press(old, "Lower"))
        assertTrue(stage(page(a, "screen")), stage(page(a, "screen")).contains(">25</div>"))
        prefs.autoBrightness = true
        a.post("/settings", press(old, "Lower"))
        assertTrue("the room sets it since: a step does nothing", prefs.autoBrightness)
    }

    @Test fun mutedTheLampIsOutAndTheNumberStays() {
        volume = MenuFixture.volume(index = 9, muted = true)
        val s = stage(page(open(), "sound", "sound-muted"))
        assertTrue(s, s.contains("class=\"lamp off\"") && s.contains("Muted"))
        assertEquals("it can still be set", 10, count(s, "data-n="))
    }

    @Test fun theBrightnessIsSetThereOnlyWhileItsByHand() {
        val prefs = KioskPrefs(app)
        prefs.autoBrightness = true
        val b = open()
        val room = stage(page(b, "screen", "screen-room"))
        assertTrue(room, room.contains("Set by the room"))
        assertFalse("nothing to press", room.contains("<button"))
        prefs.autoBrightness = false
        val html = page(b, "screen", "screen")
        assertTrue(stage(html).contains("Brightness") && count(stage(html), "data-n=") == 10)
        assertFalse("not in the rows as well", html.substringAfter("<div class=\"sb\">").contains("aria-label=\"Brightness\""))
        assertEquals(303, b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "screen", "key" to key(html), "value" to "40")).status)
        assertTrue(stage(page(b, "screen")).contains(">40</div>"))
    }

    @Test fun theNetworkSaysHowStrongItIs() {
        val strong = stage(page(open(), CoreSettings.NETWORK, "network"))
        assertTrue(strong, strong.contains(">Strong</div>") && strong.contains("--h:0.90"))
        val none = stage(page(open(MenuFixture.network(connected = false)), CoreSettings.NETWORK, "network-none"))
        assertTrue(none, none.contains("class=\"lamp off\""))
    }

    @Test fun aPanesLampIsHighLowOrOut() {
        fun pane(state: PaneState, on: Boolean, why: String? = null, save: String): String {
            val s = SettingsSection("camera", "Camera", listOf(SettingsItem.Status({ state.detail }, ok = { state.kind == PaneState.Kind.RUNNING }, problem = { state.kind == PaneState.Kind.PROBLEM })),
                master = SettingsItem.Switch("Camera", "", { on }) { _, d -> d(null) }, status = { state }, unavailable = { why })
            f.statusFn = { f.status.copy(panes = listOf(paneRow("camera", s)), sections = listOf(s)) }
            val b = f.Browser().also { it.signInWithHa() }
            return page(b, "camera", save)
        }
        val runs = pane(PaneState(PaneState.Kind.RUNNING, "Presence, on this panel"), on = true, save = "pane-runs")
        assertTrue(stage(runs), stage(runs).contains("class=\"lamp\" style=\"--h:1.00\""))
        assertTrue("said, for who can't see the light", stage(runs).contains("role=\"img\" aria-label="))
        val bad = pane(PaneState(PaneState.Kind.PROBLEM, "Android refused the camera"), on = true, save = "pane-problem")
        assertTrue("low", stage(bad).contains("class=\"lamp\" style=\"--h:0.30\""))
        val off = pane(PaneState(PaneState.Kind.OFF, ""), on = false, save = "pane-off")
        assertTrue("out", stage(off).contains("class=\"lamp off\""))
        assertTrue("its switch is by its name", off.substringAfter("class=\"phr\"").substringBefore("class=\"stage").contains("name=\"key\" value=\"${SettingsChange.MASTER}\""))
        val cant = pane(PaneState(PaneState.Kind.CANT_RUN, "no camera"), on = false, why = "this device has no camera", save = "pane-cant-run")
        assertTrue(stage(cant).contains("class=\"lamp off\""))
        assertTrue("why, and no switch", cant.contains("this panel: this device has no camera.<") && !cant.contains("role=\"switch\""))
    }

    /** A page about neither a pane nor a number has no lamp. */
    @Test fun otherPagesHaveNone() {
        assertFalse(page(open(), CoreSettings.SECURITY).contains("class=\"stage"))
    }
}
