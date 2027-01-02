/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.ui.Mockup
import dev.glassworks.web.HttpResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The Manage page's Backup: the settings as a file, and a file restored. Illustrative values only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ManageBackupTest {
    private var follow = true
    private var idle = 120
    private var level = 0.4f
    private var zoom = "100"
    private var sound = "https://media.example.com/chime.wav"
    private var role = "zigbee"
    private var voiceOn = true
    private var word = "nabu"
    private var cameraSet = true
    private var haUrl = "http://homeassistant.local:8123"
    private var dashboard = "Default"
    private var relay = false
    private var saves = 0
    private val f = ManageFixture()
    private val b = f.Browser().also { it.signInWithHa() }

    init {
        f.statusFn = {
            val screen = SettingsSection("screen", "Screen", listOf(
                SettingsItem.Switch("Screen follows presence", "", { follow }) { v, d -> saves++; follow = v; d(null) },
                SettingsItem.Duration("Turn off when idle", { idle }, listOf(60, 120, 300, 0), { if (it == 0) "Never" else "After ${it / 60} min" }) { v, d -> saves++; idle = v; d(null) },
                SettingsItem.Slider("Brightness", { level }, 0f, 1f, 0.1f, { "${(it * 100).toInt()} %" }) { v, d -> saves++; level = v; d(null) },
                SettingsItem.Text("Zoom", "", SettingsItem.TextKind.NUMBER, { zoom }, restartsApp = true) { v, d -> saves++; if (v == "13") d("Not <that> zoom.") else { zoom = v; d(null) } },
                SettingsItem.Text("Sound", "", SettingsItem.TextKind.ADDRESS, { sound }) { v, d -> saves++; sound = v; d(null) },
            ))
            // As paneSections: a pane that's off has only its on/off.
            val voice = SettingsSection("assist", "Voice", if (!voiceOn) emptyList() else listOf(
                SettingsItem.Choice("Wake word", { word }, { listOf("nabu" to "Okay Nabu", "jarvis" to "Hey Jarvis") }) { v, d -> saves++; word = v; d(null) },
            ), master = SettingsItem.Switch("Voice", "", { voiceOn }) { v, d -> saves++; voiceOn = v; d(null) })
            val radio = SettingsSection("radio", "Radio", listOf(
                SettingsItem.Choice("Role", { role }, { listOf("zigbee" to "Zigbee coordinator", "thread" to "Thread border router") },
                    confirm = { SettingsItem.Confirm("Change the radio's role?", "Zigbee devices stop.", "Change") }) { v, d -> saves++; role = v; d(null) },
            ))
            val camera = SettingsSection("camera", "Camera", listOf(SettingsItem.SignIn("Stream sign-in", { cameraSet }, { "viewer" }) { _, d -> d(null) }))
            val dash = SettingsSection("dashboard", "Home Assistant & dashboard", listOf(
                SettingsItem.Text("Home Assistant", "", SettingsItem.TextKind.ADDRESS, { haUrl }, perPanel = true) { v, d -> saves++; haUrl = v; d(null) },
                SettingsItem.Choice("Dashboard", { dashboard }, { listOf("Default" to "Default", "Tablet" to "Tablet") }, perPanel = true) { v, d -> saves++; dashboard = v; d(null) },
                SettingsItem.Switch("Relay 1", "", { relay }, perPanel = true) { v, d -> saves++; relay = v; d(null) },
                SettingsItem.Action("Reset", { "" }, "Reset") { d -> d(null) },
            ))
            f.status.copy(sections = listOf(screen, voice, radio, camera, dash))
        }
    }

    private fun download(): String = b.get(ManageBackup.DOWNLOAD).also { assertEquals(200, it.status) }.text()

    private fun upload(file: String, csrf: String? = b.csrf(), field: String = ManageBackup.FIELD): HttpResponse = b.upload(
        "--XX\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"b.json\"\r\nContent-Type: application/json\r\n\r\n$file\r\n--XX--\r\n".toByteArray(),
        "multipart/form-data; boundary=XX", csrf, path = ManageBackup.UPLOAD)

    private fun page() = b.get(ManageBackup.PATH).text()

    /** The row for [label]: its checkbox's name, and whether it is checked. */
    private fun box(html: String, label: String): Pair<String, Boolean>? =
        Regex("<input type=\"checkbox\" name=\"(r\\d+)\" value=\"1\"( checked)?><div><b>([^<]*)</b>").findAll(html)
            .firstOrNull { it.groupValues[3] == label }?.let { it.groupValues[1] to it.groupValues[2].isNotEmpty() }

    /** What the review's form sends with [labels] checked, or with what it checks itself. */
    private fun form(html: String, labels: List<String>? = null): Map<String, String> {
        val hidden = Regex("<input type=\"hidden\" name=\"([^\"]+)\" value=\"([^\"]*)\">").findAll(html.substringAfter("class=\"bkr\"")).associate { it.groupValues[1] to it.groupValues[2] }
        val picked = labels?.map { box(html, it)!!.first }
            ?: Regex("name=\"(r\\d+)\" value=\"1\" checked").findAll(html).map { it.groupValues[1] }.toList()
        return hidden + picked.associateWith { "1" }
    }

    private fun settings(file: String): Map<String, JSONObject> = JSONObject(file).getJSONArray("settings").let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.associateBy { it.getString("section") + "/" + it.getString("key") } }

    @Test fun theFileHoldsTheSettingsAndNoSignInAddressOrRelay() {
        val page = page().also { Mockup.page("backup", it) }
        assertEquals("one white button", 1, page.split("pill sm primary").size - 1)
        val r = b.get(ManageBackup.DOWNLOAD)
        assertTrue(r.headers["content-disposition"]!!.startsWith("attachment;filename=glassworks-panel-backup-"))
        val file = r.text()
        val s = settings(file)
        assertEquals("120", s["screen/Turn off when idle"]!!.getString("value"))
        assertEquals("on", s["assist/on"]!!.getString("value"))
        assertEquals("Default", s["dashboard/Dashboard"]!!.getString("value"))
        assertFalse("a sign-in is named, never its value", s["camera/Stream sign-in"]!!.has("value"))
        assertFalse("viewer" in file)
        assertFalse("homeassistant.local" in file)
        assertFalse(s.keys.any { "Relay" in it || "Reset" in it })
    }

    /** An address someone typed can carry a token: the file only says there was one, and a restore says to type it again. */
    @Test fun anAddressThatCanHoldATokenStaysOutOfTheFile() {
        val plain = sound
        assertEquals(plain, settings(download())["screen/Sound"]!!.getString("value"))
        for (secret in listOf(
            "https://media.example.com/chime.wav?token=EXAMPLE", "https://EXAMPLE@media.example.com/chime.wav",
            " HTTPS://media.example.com/chime.wav#EXAMPLE", "/local/chime.wav?authSig=EXAMPLE",
            "homeassistant.local:8123/local/chime.wav#EXAMPLE", "//EXAMPLE@media.example.com/chime.wav",
        )) {
            sound = secret
            val file = download()
            assertFalse(secret, "EXAMPLE" in file || settings(file)["screen/Sound"]!!.has("value"))
            sound = plain
            assertEquals(303, upload(file).status)
            assertNull("not offered", box(page(), "Screen › Sound"))
            assertTrue("Type it again on its page." in page())
            assertEquals(plain, sound)
        }
    }

    @Test fun aRestoreRecognizesAnOmittedAddressEvenWhileItsDownloadHasFailed() {
        sound = "https://media.example.com/chime.wav?authSig=EXAMPLE"
        val file = download()
        sound = "/local/chime.wav?authSig=EXAMPLE"
        assertEquals(303, upload(file).status)
        assertFalse("Type it again on its page." in page())
        assertEquals(0, saves)
    }

    @Test fun aRestoreShowsTheChangesAndMakesOnlyThePickedOnes() {
        val file = download()
        follow = false; idle = 60; level = 0.9f; dashboard = "Tablet"
        assertEquals(303, upload(file).status)
        val html = page().also { Mockup.page("backup-review", it) }
        assertEquals("nothing changes before Restore", 0, saves)
        assertTrue("After 1 min → After 2 min" in html)
        assertTrue(box(html, "Screen › Turn off when idle")!!.second)
        assertFalse("a panel's own is never picked for the person", box(html, "Home Assistant &amp; dashboard › Dashboard")!!.second)
        assertNull("what matches isn't offered", box(html, "Voice › Wake word"))
        assertEquals(303, b.post(ManageBackup.RESTORE, form(html, listOf("Screen › Screen follows presence", "Screen › Turn off when idle"))).status)
        assertTrue(follow); assertEquals(120, idle)
        assertEquals("not picked", 0.9f, level, 0f)
        assertEquals("Tablet", dashboard)
        val after = page().also { Mockup.page("backup-after", it) }
        assertTrue("2 settings restored." in after)
        assertTrue("8 settings are the same already." in after)
        assertFalse("every slot is filled", Regex("\\{[a-z]+\\}").containsMatchIn(after.substringAfter("<main")))
        assertTrue("the rest is still offered", box(after, "Screen › Brightness")!!.second)
        assertTrue(f.events.any { "changed Screen › Turn off when idle from a backup" in it })
    }

    @Test fun theSameFormTwiceRestoresOnce() {
        val file = download()
        idle = 60
        upload(file)
        val form = form(page())
        b.post(ManageBackup.RESTORE, form)
        idle = 300
        b.post(ManageBackup.RESTORE, form)
        assertEquals(300, idle)
        assertEquals(1, saves)
    }

    @Test fun aSettingThatAsksFirstNeedsItsAnswer() {
        val file = download()
        role = "thread"
        upload(file)
        val html = page()
        assertTrue("Change the radio&#39;s role?" in html || "Change the radio's role?" in html)
        assertFalse(box(html, "Radio › Role")!!.second)
        b.post(ManageBackup.RESTORE, form(html, listOf("Radio › Role")).filterKeys { !it.startsWith("a") })
        assertEquals("without the question's token", "thread", role)
        val again = page()
        assertTrue("It asks first" in again)
        b.post(ManageBackup.RESTORE, form(again, listOf("Radio › Role")))
        assertEquals("zigbee", role)
    }

    @Test fun aPaneThatIsOffComesBackWithItsSettings() {
        val file = download()
        voiceOn = false; word = "jarvis"
        upload(file)
        val html = page()
        assertTrue("listed, and picked along", box(html, "Voice › Wake word")!!.second)
        assertTrue("Okay Nabu, once its pane is on" in html)
        b.post(ManageBackup.RESTORE, form(html))
        assertTrue(voiceOn)
        assertEquals("nabu", word)
    }

    @Test fun whatThePanelCannotTakeIsSaidAndNeverSent() {
        cameraSet = true
        val file = JSONObject(download())
        val a = JSONArray(settings(file.toString()).values.map {
            when (it.getString("key")) {
                "Turn off when idle" -> it.put("value", "77")
                "Brightness" -> it.put("value", "0.43")
                "Wake word" -> it.put("value", "alexa")
                else -> it
            }
        })
        a.put(JSONObject().put("section", "wall").put("key", "x").put("kind", "switch").put("value", "on").put("label", "<b>Wall</b> › X"))
        // By hand in the file: neither is ever restored.
        a.put(JSONObject().put("section", "dashboard").put("key", "Home Assistant").put("kind", "text").put("value", "http://192.0.2.99").put("label", "HA"))
        a.put(JSONObject().put("section", "dashboard").put("key", "Relay 1").put("kind", "switch").put("value", "on").put("label", "Relay"))
        file.put("settings", a)
        cameraSet = false
        upload(file.toString())
        val html = page()
        assertFalse("nothing to pick", "type=\"checkbox\"" in html)
        assertEquals(3, Regex("but not that value").findAll(html).count())
        assertTrue("Set this one again" in html)
        assertTrue("&lt;b&gt;Wall&lt;/b&gt; › X" in html)
        val forged = form(html) + (0..20).associate { "r$it" to "1" }
        b.post(ManageBackup.RESTORE, forged)
        assertEquals(0, saves)
    }

    @Test fun aRefusedChangeSaysWhyAndARestartIsOffered() {
        val file = JSONObject(download())
        val bad = file.toString().replace("\"value\":\"100\"", "\"value\":\"13\"")
        zoom = "90"
        upload(bad)
        b.post(ManageBackup.RESTORE, form(page()))
        page().let { assertTrue("Not &lt;that&gt; zoom." in it); assertFalse("/action/restart" in it) }
        upload(file.toString())
        b.post(ManageBackup.RESTORE, form(page()))
        assertEquals("100", zoom)
        assertTrue("/action/restart" in page())
    }

    @Test fun restoringShardsDefersRestartUntilTheSummaryAndAppliesEverythingAfter() {
        var shardOn = true
        var shardRuns = true
        val restoring = ArrayList<Boolean>()
        val baseStatus = f.statusFn
        f.statusFn = {
            val base = baseStatus?.invoke() ?: f.status
            val shard = SettingsSection("shards", "Shards", listOf(
                SettingsItem.Group("Photos 1.0.0", listOf(
                    SettingsItem.Switch("On", "", { shardOn }, restartsApp = true) { v, d ->
                        saves++; shardOn = v; d(null)
                        restoring += ManageBackup.restoring // what the Shards page's own switch goes by (ShardsPageTest)
                    },
                )),
            ))
            // The shard's own page is there only while it runs.
            val own = SettingsSection("shard_photos", "Photos", listOf(SettingsItem.Switch("Clock", "", { shardRuns }) { _, d -> saves++; d(null) }))
            base.copy(sections = listOf(shard) + (if (shardRuns) listOf(own) else emptyList()) + base.sections)
        }
        val file = download()
        shardOn = false; shardRuns = false; idle = 60
        assertEquals(303, upload(file).status)
        val html = page()
        assertEquals(303, b.post(ManageBackup.RESTORE, form(html)).status)
        assertEquals("the switch hears that a restore is under way", listOf(true), restoring)
        assertFalse("and it's over", ManageBackup.restoring)
        assertTrue("shard was restored", shardOn)
        assertEquals("settings after the shard also restored", 120, idle)
        val after = page()
        assertTrue("summary kept", "2 settings restored." in after)
        assertTrue("restart offered once at the end", "/action/restart" in after)
        assertTrue("its own settings come with the restart: $after", "Restart, then restore this file again." in after)
    }

    @Test fun aFileThatIsNoBackupIsRefused() {
        for (bad in listOf("", "{}", "[]", "not json", "[".repeat(200_000), "{\"glassworks\":\"other\"}", " ".repeat(SettingsBackup.MAX_BYTES + 1))) {
            val r = b.follow(upload(bad))
            assertTrue("isn&#39;t a Glassworks backup" in r.text() || "isn't a Glassworks backup" in r.text())
        }
        assertTrue("newer version" in b.follow(upload("{\"glassworks\":\"settings-backup\",\"format\":2}")).text())
        assertTrue("another field", "role=\"alert\"" in b.follow(upload(download(), field = "other")).text())
        assertFalse("nothing waits", "class=\"bkr\"" in page())
    }

    @Test fun onlyThisPagesFormInASignedInBrowser() {
        val file = download()
        assertEquals(403, upload(file, csrf = null).status)
        assertEquals(403, upload(file, csrf = "wrong").status)
        idle = 60
        upload(file)
        assertEquals(403, b.post(ManageBackup.RESTORE, form(page()) - "csrf").status)
        val other = f.Browser().also { it.signInWithHa() }
        assertFalse("another browser doesn't see the file", "class=\"bkr\"" in other.get(ManageBackup.PATH).text())
        assertFalse("signed out: the sign-in page", "settings-backup" in f.Browser().get(ManageBackup.DOWNLOAD).text())
        assertEquals(0, saves)
    }

    @Test fun cancelAndTimeForgetTheFile() {
        val file = download()
        idle = 60
        upload(file)
        val form = form(page())
        b.post(ManageBackup.CANCEL, form)
        assertFalse("class=\"bkr\"" in page())
        upload(file)
        val late = form(page())
        f.monoMs += ManageBackup.KEEP_MS + 1
        assertTrue(b.post(ManageBackup.RESTORE, late).headers["Location"]!!.endsWith("done=gone"))
        assertEquals(60, idle)
    }

    /** Two tabs, a file each: the later one is the one that waits. Cancel on the earlier review leaves it alone. */
    @Test fun cancelOnAnOlderReviewKeepsTheNewerFile() {
        idle = 300
        val first = download()
        idle = 120
        val second = download()
        idle = 60
        upload(first)
        val older = form(page())
        upload(second)
        val newer = form(page())
        assertEquals(303, b.post(ManageBackup.CANCEL, older).status)
        assertTrue("the newer review is still there", "After 1 min → After 2 min" in page())
        assertEquals(ManageBackup.PATH, b.post(ManageBackup.RESTORE, newer).headers["Location"])
        assertEquals("and restores", 120, idle)
        b.post(ManageBackup.CANCEL, newer)
        assertTrue("its own token from before the restore cancels nothing either", "class=\"bkr\"" in page())
        b.post(ManageBackup.CANCEL, form(page()))
        assertFalse("class=\"bkr\"" in page())
    }

    @Test fun anOldBackupContainingAssistLookIsIgnoredWithoutError() {
        val file = JSONObject(download())
        val arr = file.getJSONArray("settings")
        arr.put(JSONObject().put("section", "appearance").put("key", "Assist").put("kind", "choice").put("value", "orb"))
        arr.put(JSONObject().put("section", "appearance").put("key", "assist_look").put("kind", "text").put("value", "glow"))
        idle = 300
        val up = upload(file.toString())
        assertEquals("upload with removed assist_look succeeds cleanly", 303, up.status)
        val review = page()
        assertTrue("review renders without error", "class=\"bkr\"" in review)
        assertTrue("both are listed", "Assist" in review && "assist_look" in review)
        assertEquals("both as settings this panel doesn't have", 2, review.split("have this setting now").size - 1)
        val res = b.post(ManageBackup.RESTORE, form(review))
        assertEquals(303, res.status)
        assertEquals("valid settings in the same backup still restore", 120, idle)
    }

    /** The page as it starts, the review and what a restore did, as HTML to render. Skipped unless asked, as PanelManageMockups. */
    @Test fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val out = File(Mockup.dir!!, "backup").apply { mkdirs() }
        val file = download()
        File(out, "start.html").writeText(page())
        follow = false; idle = 60; level = 0.9f; dashboard = "Tablet"; role = "thread"; zoom = "90"; cameraSet = false; voiceOn = false
        upload(file)
        File(out, "review.html").writeText(page())
        b.post(ManageBackup.RESTORE, form(page()))
        File(out, "done.html").writeText(page())
    }
}
