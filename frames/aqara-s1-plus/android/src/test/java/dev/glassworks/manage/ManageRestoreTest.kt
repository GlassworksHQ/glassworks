/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.engine.Drawing
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.SettingsSection
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.settings.CoreSettings
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Mockup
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

/**
 * One press of Restore brings back everything the review lists, and nothing else: the app's real Screen, Appearance and
 * dashboard settings and made-up panes, from download to done. Illustrative values only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ManageRestoreTest {
    private val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
    private val core = CoreSettings(
        prefs, "1.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link("", "") {},
        hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
        dashboards = { listOf(Dashboard("wall-idle", "Idle")) }, drawing = { Drawing(null) }, screensavers = { listOf("photos" to "Photos") },
    )

    // A shard whose rows depend on its source, a voice pane, and a camera that refuses its use under privacy.
    private var source = "ha"
    private var videos = false
    private var voice = true
    private var word = "nabu"
    private var speaker = "kitchen"
    private var use = "presence"
    private var privacy = false
    private var refuses = false
    private val tries = ArrayList<String>()
    /** What the screen did with nobody there while the photos' source was set. */
    private var modeMeanwhile = ""
    private val f = ManageFixture()
    private val b = f.Browser().also { it.signInWithHa() }

    init {
        f.statusFn = {
            val s = core.sections()
            fun choice(title: String, value: () -> String, ids: List<String>, perPanel: Boolean = false, confirm: (String) -> SettingsItem.Confirm? = { null }, save: (String) -> String?) =
                SettingsItem.Choice(title, value, { ids.map { it to it.uppercase() } }, confirm = confirm, perPanel = perPanel) { v, d -> tries += "$title=$v"; d(save(v)) }
            fun switch(title: String, value: () -> Boolean, save: (Boolean) -> String?) = SettingsItem.Switch(title, "", value) { v, d -> tries += "$title=$v"; d(save(v)) }
            f.status.copy(
                sections = listOf(SettingsPlace.DASHBOARD, SettingsPlace.SCREEN, SettingsPlace.APPEARANCE).map(s::getValue) + listOf(
                    SettingsSection("shard_photos", "Photos", listOfNotNull(
                        choice("Source", { source }, listOf("ha", "immich")) { source = it; modeMeanwhile = prefs.screenMode; null },
                        if (source == "immich") switch("Videos", { videos }) { videos = it; null } else null,
                    )),
                    SettingsSection("assist", "Voice", if (!voice) emptyList() else listOf(
                        choice("Wake word", { word }, listOf("nabu", "jarvis")) { word = it; null },
                        choice("Play replies on", { speaker }, listOf("kitchen", "bedroom"), perPanel = true) { speaker = it; null },
                    ), master = switch("Voice", { voice }) { voice = it; null }),
                    SettingsSection("camera", "Camera", listOf(
                        choice("Use", { use }, listOf("presence", "camera")) { if (privacy || refuses) "Camera privacy is on." else { use = it; null } },
                        switch("Privacy", { privacy }) { privacy = it; null },
                    )),
                ),
                apiRows = mapOf(CoreSettings.SCREEN to core.apiRows()),
            )
        }
    }

    @Before fun english() = Language.setProfile(Mockup.lang ?: "en")
    @After fun reset() = Language.reset()

    private fun download() = b.get(ManageBackup.DOWNLOAD).text()
    private fun upload(file: String) = assertEquals(303, b.upload(
        "--XX\r\nContent-Disposition: form-data; name=\"${ManageBackup.FIELD}\"; filename=\"b.json\"\r\nContent-Type: application/json\r\n\r\n$file\r\n--XX--\r\n".toByteArray(),
        "multipart/form-data; boundary=XX", b.csrf(), path = ManageBackup.UPLOAD).status)
    private fun page() = b.get(ManageBackup.PATH).text()
    private fun boxes(html: String) = Regex("name=\"(r\\d+)\" value=\"1\"( checked)?><div><b>([^<]*)</b>").findAll(html).associate { it.groupValues[3] to (it.groupValues[1] to it.groupValues[2].isNotEmpty()) }
    /** Presses Restore with what the page checked, without [unchecked] and with [also]. */
    private fun restore(vararg unchecked: String, also: List<String> = emptyList(), html: String = page()): String {
        val hidden = Regex("<input type=\"hidden\" name=\"([^\"]+)\" value=\"([^\"]*)\">").findAll(html.substringAfter("class=\"bkr\"")).associate { it.groupValues[1] to it.groupValues[2] }
        tries.clear()
        assertEquals(303, b.post(ManageBackup.RESTORE, hidden + boxes(html).filter { (label, box) -> box.second && label !in unchecked || label in also }.values.associate { it.first to "1" }).status)
        return page()
    }

    @Test fun onePressBringsAResetPanelBack() {
        prefs.customTheme = Themes.custom(Themes.Palette(0xfff97316.toInt(), 0xffdb2777.toInt(), 0xff101418.toInt()), Themes.Palette(0xff0f766e.toInt(), 0xffca8a04.toInt(), 0xfff6f4ef.toInt()))
        prefs.overlayTheme = "glassworks/dark"
        prefs.screenMode = "presence"; prefs.idleOffSec = 20 // the Panel night mode blueprint's
        prefs.autoBrightness = false; prefs.manualBrightness = 0.4f; prefs.maxBrightness = 0.2f
        prefs.screensaver = "photos"; prefs.screensaverSec = 300; prefs.saverDashboard = "wall-idle"; prefs.saverView = "evening"
        source = "immich"; videos = true; word = "jarvis"
        fun now() = listOf(prefs.overlayPick.id, prefs.screenMode, prefs.idleOffSec, prefs.autoBrightness, prefs.manualBrightness, prefs.maxBrightness,
            prefs.screensaver, prefs.screensaverSec, prefs.saverDashboard, prefs.saverView, source, videos, voice, word)
        val had = now()
        val file = download()
        assertTrue(prefs.resetSettings())
        source = "ha"; videos = false; voice = false; word = "nabu"
        upload(file)
        val review = page().also { Mockup.page("restore-review", it) }
        assertFalse("nothing is called missing that comes back", "have this setting" in review)
        val after = restore().also { Mockup.page("restore-after", it) }
        assertEquals(had, now())
        assertTrue(after, "There's nothing left to change" in after || "There&#39;s nothing left to change" in after)
    }

    @Test fun whatThePersonUncheckedStays() {
        prefs.customTheme = Themes.custom(Themes.Palette(0xfff97316.toInt(), 0xffdb2777.toInt(), 0xff101418.toInt()), Themes.GLASSWORKS.light)
        prefs.overlayTheme = "glassworks/dark"
        source = "immich"; videos = true
        val file = download()
        prefs.customTheme = null; prefs.overlayTheme = "aurora/light"
        source = "ha"; videos = false
        upload(file)
        restore("Appearance › Theme › Theme", "Photos › Videos")
        assertEquals("the colors pick Custom, but nobody asked for another theme", "aurora/light", prefs.overlayPick.id)
        assertEquals("#f97316", Themes.hex(prefs.customTheme!!.dark.a))
        assertEquals("immich" to false, source to videos)
    }

    /** The theme matched, so it wasn't listed: the colors mustn't change it. */
    @Test fun whatWasTheSameStaysTheSame() {
        prefs.customTheme = Themes.custom(Themes.Palette(0xfff97316.toInt(), 0xffdb2777.toInt(), 0xff101418.toInt()), Themes.GLASSWORKS.light)
        prefs.overlayTheme = "dusk/dark"
        val file = download()
        prefs.customTheme = null
        upload(file)
        assertFalse("Appearance › Theme › Theme" in boxes(page()))
        restore()
        assertEquals("dusk/dark", prefs.overlayPick.id)
    }

    /** What belongs to one panel, which the review couldn't say while the pane was off, is left for the person to pick. */
    @Test fun onePanelsOwnIsNeverBroughtAlongUnasked() {
        speaker = "bedroom"
        val file = download()
        speaker = "kitchen"; voice = false
        upload(file)
        assertEquals("the file says whose it is", false, boxes(page()).getValue("Voice › Play replies on").second)
        restore(also = listOf("Voice › Play replies on"))
        assertEquals("picked, it comes with its pane", true to "bedroom", voice to speaker)
        // 1.3's betas wrote no such word: then the panel's own row says it, once it's there.
        speaker = "kitchen"; voice = false
        upload(file.lines().filterNot { "\"own\": true" in it }.joinToString("\n"))
        assertEquals(true, boxes(page()).getValue("Voice › Play replies on").second)
        val after = restore()
        assertEquals(true to "kitchen", voice to speaker)
        assertEquals("offered now, not checked", false, boxes(after).getValue("Voice › Play replies on").second)
    }

    /** While the pane is off, the list has only the file's words for its settings: what comes up as something else isn't set by them. */
    @Test fun aFileThatCallsASettingSomethingElseDoesntGetItSet() {
        word = "jarvis"
        val file = download()
        voice = false; word = "nabu"
        upload(file)
        assertTrue("its value in words, as the panel it was on showed it", "JARVIS, once its pane is on" in page())
        fun forged(from: String, to: String) { voice = false; word = "nabu"; assertTrue(from in file); upload(file.replace(from, to)) }
        for ((from, to) in listOf("\"Voice › Wake word\"" to "\"Voice › Volume\"", "\"shown\": \"JARVIS\"" to "\"shown\": \"NABU\"")) {
            forged(from, to)
            val after = restore()
            assertEquals("the pane was listed as it is, the rest wasn't", true to "nabu", voice to word)
            val problems = after.substringAfter("Not restored yet").substringBefore("Backup of")
            assertTrue(after, "Voice › Wake word" in problems && ("It's listed again below." in problems || "It&#39;s listed again below." in problems))
            assertTrue("now by its own name", "NABU → JARVIS" in after)
            restore()
            assertEquals("seen as it is, it comes back", "jarvis", word)
        }
        // A file from before had no such words: the value itself stands there, and that's what is set.
        voice = false; word = "nabu"
        upload(file.lines().filterNot { "\"shown\"" in it }.joinToString("\n").replace(Regex(",(\\s*\\})"), "$1"))
        assertTrue("jarvis, once its pane is on" in page())
        restore()
        assertEquals(true to "jarvis", voice to word)
    }

    /** The pane came on between the page and the press: the person still saw only the file's words for its settings. */
    @Test fun whatThePageSaidCountsNotWhatThePanelHasByThen() {
        word = "jarvis"; speaker = "bedroom"
        // 1.3's betas didn't say what's one panel's own.
        val file = download().replace("\"Voice › Wake word\"", "\"Voice › Volume\"").lines().filterNot { "\"own\": true" in it }.joinToString("\n")
        word = "nabu"; speaker = "kitchen"; voice = false
        upload(file)
        val seen = page()
        assertEquals(listOf(true, true), listOf("Voice › Volume", "Voice › Play replies on").map { boxes(seen).getValue(it).second })
        voice = true
        val after = restore(html = seen)
        assertEquals("nabu" to "kitchen", word to speaker)
        assertEquals("offered as what they are", listOf(true, false), listOf("Voice › Wake word", "Voice › Play replies on").map { boxes(after).getValue(it).second })
    }

    /** Only Auto brightness going off brings up the brightness set by hand: nothing else is worth promising, or waiting for. */
    @Test fun brightnessIsOnlyPromisedWithAutoBrightnessGoingOff() {
        prefs.autoBrightness = false; prefs.manualBrightness = 0.4f; prefs.screenMode = "presence"
        val file = download()
        prefs.autoBrightness = true; prefs.screenMode = "always"
        upload(file)
        assertTrue("Screen › Brightness" in boxes(page()))
        // From a panel without a light sensor: it has no such switch.
        upload(file.replace("\"key\": \"Auto brightness\"", "\"key\": \"Another\""))
        val review = page()
        assertTrue("Screen › Sleep mode" in boxes(review))
        assertFalse("Screen › Brightness" in boxes(review))
        assertTrue("Screen › Brightness" in review)
    }

    /** A time to turn off after is what takes a screen out of None: not when the person left Sleep mode out. */
    @Test fun anIdleTimeWithoutItsSleepModeLeavesAScreenThatStaysOn() {
        prefs.screenMode = "presence"; prefs.idleOffSec = 300; source = "immich"
        val file = download()
        prefs.screenMode = "always"; prefs.idleOffSec = 120; source = "ha"
        upload(file)
        restore("Screen › Sleep mode")
        assertEquals("not even while the rest is set: a screen nobody touched would go off at once", "always", modeMeanwhile)
        assertEquals("always" to 300, prefs.screenMode to prefs.idleOffSec)
        restore()
        assertEquals("checked, it's as in the file", "presence" to 300, prefs.screenMode to prefs.idleOffSec)
    }

    @Test fun whatNeverComesUpIsSaid() {
        source = "immich"; videos = true; privacy = true
        val file = download()
        source = "ha"; videos = false; privacy = false
        upload(file)
        val after = restore("Photos › Source")
        assertEquals("ha" to false, source to videos)
        val problems = after.substringAfter("Not restored yet").substringBefore("Backup of")
        assertTrue(after, "Photos › Videos" in problems && ("This panel doesn't have this setting now." in problems || "This panel doesn&#39;t have this setting now." in problems))
    }

    @Test fun aRefusedChangeIsTriedOnceMoreAfterTheOthersAndThenLeft() {
        use = "camera"
        val file = download()
        use = "presence"; privacy = true
        upload(file)
        restore()
        assertEquals("privacy came off after it", "camera" to false, use to privacy)
        assertEquals(listOf("Use=camera", "Privacy=false", "Use=camera"), tries)
        use = "presence"; privacy = true; refuses = true
        upload(file)
        val after = restore()
        assertEquals("and it ends", listOf("Use=camera", "Privacy=false", "Use=camera"), tries)
        assertTrue("Camera privacy is on." in after)
        assertTrue("1 setting restored." in after)
    }
}
