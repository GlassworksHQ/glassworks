/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.platform.AppBuild
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardSigningKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** The Shards page, the same on the panel and on the Manage page: the list, On with a restart, Remove, and why one is off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardsPageTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val work = Files.createTempDirectory("shard-settings").toFile()
    private val sentinelPrefs get() = app.getSharedPreferences(ShardHost.SENTINEL, Context.MODE_PRIVATE)
    private var restarts = 0
    private val host by lazy {
        ShardHost(app, AppBuild("1.2.0", 10200, debug = false), makeSentinel = { store ->
            ShardSentinel(sentinelPrefs, { store.setEnabled(it, false) }, { 0L }, { 0L }, { null }, { 1 }, { null }, { null }, { 0L })
        })
    }
    private fun section(): SettingsSection = ShardsPage(host) { restarts++ }.section()

    private fun install(uses: List<String> = listOf("network", "speaker")) {
        val src = File(work, "src").apply { mkdirs() }
        val dex = File(src, "classes.dex").apply { writeText("dex\n035\u0000 hello") }
        val m = ShardManifest("hello", "Hello", "1.0.0", "Example Labs", "com.example.Hello", 1, 26, emptyList(), uses)
        val gwp = File(work, "hello.gwp").also { ShardPackageWriter.write(it, m, linkedMapOf("classes.dex" to dex, "icon.svg" to File(work, "icon.svg").apply { writeText("<svg/>") }, "words/en.json" to File(work, "words/en.json").apply { parentFile.mkdirs(); writeText("{}") }), KEY) }
        gwp.inputStream().use { host.store.install(it) }
    }

    private fun group(s: SettingsSection) = s.items.filterIsInstance<SettingsItem.Group>().single()
    private fun switch(s: SettingsSection) = group(s).items.filterIsInstance<SettingsItem.Switch>().single()
    private fun remove(s: SettingsSection) = group(s).items.filterIsInstance<SettingsItem.Action>().single()
    private fun change(item: SettingsItem, raw: String): String? {
        var answer: String? = "not answered"
        SettingsChange.change(item, raw) { answer = it }
        return answer
    }

    @Test fun `with none installed the page says so, with the trust sentence`() {
        val s = section()
        assertEquals(ShardsPage.ID, s.id)
        assertEquals("Shards", s.title)
        val notes = s.items.filterIsInstance<SettingsItem.Note>().map { it.text() }
        assertTrue(notes.first().contains("Shards are in beta."))
        assertTrue(notes.first().contains("A shard runs with the same access as Glassworks. Only install shards from people you trust."))
        assertTrue(notes.last().contains("install one on the Manage page"))
        assertFalse("no shard folder made just to list none", File(app.filesDir, ShardHost.ROOT).exists())
    }

    @Test fun `an installed shard shows its publisher and what it uses, keyed by its id`() {
        install()
        val s = section()
        val g = group(s)
        assertEquals("Hello 1.0.0", g.title)
        val info = g.items.filterIsInstance<SettingsItem.Info>().associate { it.title() to it.detail() }
        assertEquals("Example Labs", info["Publisher"])
        assertEquals("Network, Speaker", info["Uses"])
        val keys = SettingsChange.keyed(s).map { it.key }
        assertEquals("the Manage page finds them in any language", listOf("hello/enabled", "hello/remove"), keys)
        assertEquals("Off. Turning it on restarts Glassworks.", switch(s).detail)
    }

    @Test fun `a shard signed with one of Glassworks' keys says From Glassworks, and one that only names Glassworks says it isn't`() {
        install()
        val official = ShardsPage(host, official = { it == KEY.publicKey }) {}.section()
        val line = { s: dev.glassworks.pane.SettingsSection -> group(s).items.filterIsInstance<SettingsItem.Info>().first().detail() }
        assertEquals("From Glassworks", line(official))
        assertEquals("Example Labs", line(section()))
        assertEquals("Glassworks · not signed by Glassworks",
            ShardsPage.publisherLine("Glassworks", KEY.publicKey) { false })
    }

    @Test fun `a running shard's status line is first under its name, red for a problem, and absent without one`() {
        install()
        var line: ShardStatusLine.Line? = ShardStatusLine.Line("Couldn't reach Immich", dev.glassworks.shard.ShardStatus.State.PROBLEM)
        fun page() = ShardsPage(host, status = { id -> line.takeIf { id == "hello" } }) {}.section()
        val first = group(page()).items.first() as SettingsItem.Status
        assertEquals("Couldn't reach Immich", first.text())
        assertTrue(first.problem())
        assertFalse(first.ok())
        line = ShardStatusLine.Line("Connected", dev.glassworks.shard.ShardStatus.State.OK)
        assertTrue("read again while the page is open", first.ok())
        line = null
        assertTrue(group(page()).items.none { it is SettingsItem.Status })
    }

    @Test fun `with the page open, a status line's row comes with its first line and goes when the shard stops`() {
        install()
        ShardStatusRows.followTheLine("hello") { status -> ShardsPage(host, status = status) {}.section() }
    }

    @Test fun `a shard that uses nothing says so`() {
        install(uses = emptyList())
        assertEquals("No network, microphone, speaker or camera", group(section()).items.filterIsInstance<SettingsItem.Info>().last().detail())
    }

    @Test fun `turning one on asks first, saying the app restarts, then saves and restarts`() {
        install()
        val sw = switch(section())
        val ask = sw.confirm(true)!!
        assertEquals("Turn on Hello?", ask.title)
        assertTrue(ask.detail.startsWith("Glassworks restarts to start it."))
        assertTrue(ask.detail.contains("Only install shards from people you trust."))
        assertEquals("Turn on and restart", ask.action)
        assertTrue(sw.confirm(false)!!.detail.contains("Glassworks restarts to stop it."))

        assertNull(change(sw, "on"))
        assertEquals(setOf("hello"), host.store.enabledIds())
        assertEquals(1, restarts)
        assertNull(change(switch(section()), "off"))
        assertEquals(emptySet<String>(), host.store.enabledIds())
        assertEquals(2, restarts)
    }

    @Test fun `remove asks first and needs the code and an administrator on Manage, and restarts only if the shard was on`() {
        install()
        val r = remove(section())
        assertTrue(r.needsCode)
        assertTrue(r.needsHomeAssistant)
        assertEquals("Remove Hello?", r.confirm!!.title)
        assertNull(change(r, SettingsItem.Action.RUN))
        assertEquals(emptySet<String>(), host.store.ids())
        assertEquals("it was off: no restart", 0, restarts)
        assertEquals(0, section().items.filterIsInstance<SettingsItem.Group>().size)

        install()
        host.turnOn("hello")
        assertNull(change(remove(section()), SettingsItem.Action.RUN))
        assertEquals(1, restarts)
    }

    @Test fun `when the sentinel paused the shards, the page and the shard's row say why, until it's on again`() {
        install()
        sentinelPrefs.edit().putString("paused", ShardSentinel.PAUSE_ANR).putString("off.hello", ShardSentinel.PAUSE_ANR).commit()
        val s = section()
        val notice = s.items.filterIsInstance<SettingsItem.Status>().single()
        assertTrue(notice.problem())
        assertEquals(
            "Glassworks paused the shards that were on because it failed to start twice in a row. " +
                "The app stopped responding while it started. Turn each one back on when you're ready.",
            notice.text(),
        )
        assertEquals("Glassworks turned it off. The app stopped responding while it started. Turn it on to try again.", switch(s).detail)

        assertNull(change(switch(s), "on"))
        val after = section()
        assertTrue("the notice goes with the last one back on", after.items.none { it is SettingsItem.Status })
        assertEquals("Running. Turning it off restarts Glassworks.", switch(after).detail)
    }

    @Test fun `each pause code reads in words`() {
        for (code in listOf(ShardSentinel.PAUSE_CRASH, ShardSentinel.PAUSE_NATIVE, ShardSentinel.PAUSE_ANR, ShardSentinel.PAUSE_START)) {
            val line = ShardsPage.offLine(code)
            assertFalse(code, line.contains("{why}"))
        }
        assertTrue(ShardsPage.offLine(ShardSentinel.PAUSE_NATIVE).contains("native code"))
    }

    @Test fun `a running shard removed goes at the next start, before it loads`() {
        install()
        host.turnOn("hello")
        assertEquals(true, host.remove("hello"))
        assertEquals("hidden at once", 0, section().items.filterIsInstance<SettingsItem.Group>().size)
        assertTrue("its files wait for the start", File(app.filesDir, "${ShardHost.ROOT}/hello").isDirectory)
        val services = ShardServices(app, { error("no identity needed") }, {}, {}, { _, _ -> }, {}, {})
        assertEquals(emptyList<ShardPane>(), host.panes(services))
        assertFalse("removed before anything loaded", File(app.filesDir, "${ShardHost.ROOT}/hello").exists())
        assertEquals(emptySet<String>(), host.store.removing())
    }

    @Test fun `a factory reset removes every shard and what the sentinel and update checks kept`() {
        install()
        sentinelPrefs.edit().putString("paused", ShardSentinel.PAUSE_CRASH).commit()
        app.getSharedPreferences(ShardUpdates.PREFS, Context.MODE_PRIVATE).edit().putString("hello.newer", "2.0.0").commit()
        assertTrue(host.removeAll())
        assertEquals(emptySet<String>(), host.store.ids())
        assertTrue(sentinelPrefs.all.isEmpty())
        assertTrue(app.getSharedPreferences(ShardUpdates.PREFS, Context.MODE_PRIVATE).all.isEmpty())
    }

    private fun secretsFile() = File(File(app.applicationInfo.dataDir, "shared_prefs"), "${ShardHost.secretsName("hello")}.xml")

    @Test fun `a factory reset removes a shard already waiting for removal, with its secrets`() {
        install()
        app.getSharedPreferences(ShardHost.secretsName("hello"), Context.MODE_PRIVATE).edit().putString("account", "sealed").commit()
        assertTrue(secretsFile().isFile)
        // Removed while it ran, in an earlier process: marked, its code no longer loaded here.
        assertTrue(host.store.removeAtNextStart("hello"))
        assertTrue(host.removeAll())
        assertEquals(emptySet<String>(), host.store.removing())
        assertEquals(emptySet<String>(), host.store.ids())
        assertFalse("no secrets file outlives the shard", secretsFile().exists())
        assertTrue(app.getSharedPreferences(ShardHost.secretsName("hello"), Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test fun `a shard whose code is loaded here is removed only at a start, even when it's off`() {
        install()
        host.loaded += "hello" // turned off since, but its class loader lives until the app ends
        assertEquals("the app must restart", true, host.remove("hello"))
        assertEquals(setOf("hello"), host.store.removing())
        assertTrue("nothing deleted under its code", File(app.filesDir, "${ShardHost.ROOT}/hello").isDirectory)
        // A factory reset leaves it marked too, for the restart that follows.
        assertTrue(host.removeAll())
        assertEquals(setOf("hello"), host.store.removing())
    }

    @Test fun `toggling a shard during a backup restore marks restart without killing the restore`() {
        install()
        val sw = switch(section())
        assertTrue("backup summary knows toggling a shard needs a restart", sw.restartsApp)
        val why = dev.glassworks.manage.ManageBackup.whileRestoring { change(sw, "on") }
        assertNull(why)
        assertEquals("deferred while backup restore is active", 0, restarts)
        assertEquals(setOf("hello"), host.store.enabledIds())
        assertNull(change(switch(section()), "off"))
        assertEquals("direct toggle still restarts immediately", 1, restarts)
    }

    private companion object {
        val KEY: ShardSigningKey by lazy { ShardSigningKey.generate() }
    }
}
