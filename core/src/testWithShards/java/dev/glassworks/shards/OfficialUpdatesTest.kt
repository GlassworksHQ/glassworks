/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import dev.glassworks.PanelExtensions
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.UpdateEntity
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardPanel
import dev.glassworks.shard.format.ShardSigningKey
import dev.glassworks.update.GithubRelease
import dev.glassworks.update.ReleaseAsset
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
import java.io.IOException
import java.nio.file.Files

/** An update entity in Home Assistant for each installed Glassworks shard, and the same offer on the Shards page (#4415). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OfficialUpdatesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val work = Files.createTempDirectory("official-updates").toFile()
    private var panel = ShardPanel(1, 34, "arm64-v8a")
    private val state = app.getSharedPreferences("store-test", Context.MODE_PRIVATE)
    private val served = HashMap<String, ByteArray>()
    private val fetched = ArrayList<String>()
    private var broken: RuntimeException? = null
    private val links = ShardLinks { url, _, _ ->
        fetched += url.substringAfterLast('/')
        broken?.let { throw it }
        during()
        ShardLinks.Fetched((served[url] ?: throw IOException("HTTP 404")).inputStream(), null, null)
    }
    private var published = 0
    private var relisted = 0
    private var checks = 0
    private var restarts = 0
    private var busy = false
    private var catalogReads = 0

    /** Runs as a package is fetched. */
    private var during: () -> Unit = {}
    private var noThreads = false
    private var hardware: (String) -> Boolean = { true }
    private val offers get() = app.getSharedPreferences("offers-test", Context.MODE_PRIVATE)

    /** Holds the installer's work until a test lets it go. */
    private var hold: MutableList<() -> Unit>? = null

    /** What the app's own catalog lists. */
    private var shipped: List<OfficialCatalog.Entry> = emptyList()

    private inner class Panel {
        val store = ShardStore(File(work, "shards"), state, panel, { true })
        val installer = CatalogInstaller(store, links, File(work, "downloads"), { 8L shl 30 }, { w ->
            if (noThreads) throw OutOfMemoryError("no thread")
            hold?.add(w) ?: w()
        })
        val updates = OfficialUpdates({ catalogReads++; OfficialCatalog(shipped) }, store, links, { installer }, panel, { hardware(it) },
            { offers }, { if (noThreads) throw OutOfMemoryError("no thread") else it() }, { 8L shl 30 }, official = { it == KEY.publicKey })
        val link = PanelExtensions.UpdatesLink({ published++ }, { relisted++ }, { checks++ }, { busy }, { restarts++ })
        lateinit var device: PanelExtensions.Updates
        fun start() = apply { device = updates.connect(link) }
        fun entity(id: String = "chime") = device.entities().single { it.objectId == "update_shard_$id" } as UpdateEntity
    }

    private fun gwp(version: String, key: ShardSigningKey = KEY, id: String = "chime", uses: List<String> = listOf("network"), api: Int = 1): ByteArray {
        val src = File(work, "$id-$version").apply { mkdirs() }
        val m = ShardManifest(id, id.replaceFirstChar(Char::uppercase), version, "Glassworks", "com.example.Chime", api, 26, emptyList(), uses)
        val files = linkedMapOf("classes.dex" to "dex\n035\u0000 $id $version", "icon.svg" to "<svg/>", "words/en.json" to "{}")
            .mapValuesTo(LinkedHashMap()) { (n, text) -> File(src, n).apply { parentFile!!.mkdirs(); writeText(text) } }
        return File(work, "$id-$version-${System.nanoTime()}.gwp").also { ShardPackageWriter.write(it, m, files, key) }.readBytes()
    }

    /** A release of [id] [version], served as [bytes]. */
    private fun release(version: String, bytes: ByteArray?, id: String = "chime", draft: Boolean = false, pre: Boolean = false, digest: Int = 1): GithubRelease {
        val url = OfficialCatalog.url(id, version)
        if (bytes != null) served[url] = bytes
        return GithubRelease(OfficialCatalog.tag(id, version), id, "What's new in $version.", "", draft, pre, listOf(ReleaseAsset("$id-$version.gwp", url, 100, ByteArray(32) { digest.toByte() })))
    }

    /** What Home Assistant reads: installed, latest, in progress, summary, link. */
    private class Seen(val installed: String, val latest: String, val inProgress: Boolean, val summary: String, val url: String)
    private fun UpdateEntity.seen(): Seen {
        val m = ProtoMessage(state()!!.toByteArray())
        return Seen(m.string(6), m.string(7), m.bool(3), m.string(9), m.string(10))
    }
    private fun UpdateEntity.press(command: Int) = command(ProtoMessage(ProtoWriter().uint32(2, command).toByteArray()))

    @Test fun `each Glassworks shard gets an entity, and another author's none`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.store.install(gwp("1.0.0", OTHER, id = "doorbell").inputStream())
        p.start()
        assertEquals(listOf("Chime update"), p.device.entities().map { it.name })
        assertEquals("1.0.0", p.entity().seen().installed)
        assertEquals("no update before a check", "1.0.0", p.entity().seen().latest)
        p.device.listed(listOf(release("2.0.0", gwp("2.0.0", OTHER, id = "doorbell"), id = "doorbell")))
        assertEquals("never looked at", emptyList<String>(), fetched)
        p.entity().press(2)
        assertEquals(1, checks)
    }

    @Test fun `a newer release is checked once, offered with its notes, and installs with a restart when the shard is on`() {
        val p = Panel()
        p.store.install(p.store.stage(gwp("1.0.0").inputStream()), enableNew = true)
        p.start()
        val list = listOf(release("1.1.0", gwp("1.1.0")), release("1.0.0", gwp("1.0.0")))
        p.device.listed(list)
        p.device.listed(list)
        assertEquals(listOf("chime-1.1.0.gwp"), fetched)
        val s = p.entity().seen()
        assertEquals("1.0.0" to "1.1.0", s.installed to s.latest)
        assertEquals("What's new in 1.1.0.", s.summary)
        assertEquals("https://github.com/GlassworksHQ/glassworks/releases/tag/shards/chime/v1.1.0", s.url)
        assertEquals("the checked copy is gone", 0, File(work, "shards/.incoming").list().orEmpty().size)

        hold = ArrayList()
        p.entity().press(1)
        assertTrue(p.entity().seen().inProgress)
        p.entity().press(1)
        hold!!.single()()
        assertEquals("1.1.0", p.store.installed("chime")!!.manifest.version)
        assertTrue(p.store.installed("chime")!!.enabled)
        assertEquals(1, restarts)
        val after = p.entity().seen()
        assertEquals("1.1.0" to "1.1.0", after.installed to after.latest)
        assertFalse(after.inProgress)
    }

    @Test fun `a shard that's off updates without a restart`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        p.entity().press(1)
        assertEquals("1.1.0", p.entity().seen().installed)
        assertFalse(p.store.installed("chime")!!.enabled)
        assertEquals(0, restarts)
    }

    @Test fun `the offer is still there after a restart, before the first check`() {
        Panel().apply { store.install(gwp("1.0.0").inputStream()) }.start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        assertEquals("1.1.0", Panel().start().entity().seen().latest)
        assertEquals(1, fetched.size)
    }

    @Test fun `an offer's notes are still there after a restart, before the first check, and nothing is fetched for them`() {
        Panel().apply { store.install(gwp("1.0.0").inputStream()) }.start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        fetched.clear()
        val s = Panel().start().entity().seen()
        assertEquals("1.1.0" to "What's new in 1.1.0.", s.latest to s.summary)
        assertEquals(emptyList<String>() to 0, fetched to checks)
    }

    @Test fun `the notes of an offer from the app's catalog are kept too, and a check without its release leaves them`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        shipped = listOf(p.updates.merged().entry("chime")!!)
        offers.edit().clear().commit()
        Panel().start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        assertEquals("only the notes: the app lists the version itself", setOf("chime.notes"), offers.all.keys)
        Panel().start().device.listed(emptyList())
        assertEquals("What's new in 1.1.0.", Panel().start().entity().seen().summary)
    }

    @Test fun `kept notes go when their version is installed, a newer one is found or it's withdrawn`() {
        fun kept() = offers.getString("chime.notes", null)
        fun offered() = Panel().apply { store.install(gwp("1.0.0").inputStream()) }.start().apply {
            device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
            assertTrue(kept()!!.contains("What's new in 1.1.0."))
        }
        offered().entity().press(1)
        assertNull("installed", kept())
        offers.edit().clear().commit()

        work.resolve("shards").deleteRecursively()
        state.edit().clear().commit()
        offered().device.listed(listOf(release("1.2.0", gwp("1.2.0")), release("1.1.0", gwp("1.1.0"))))
        assertFalse("a newer one's notes take their place", kept()!!.contains("1.1.0"))
        assertEquals("What's new in 1.2.0.", Panel().start().entity().seen().summary)
        Panel().start().device.listed(listOf(release("1.0.0", gwp("1.0.0"))))
        assertNull("withdrawn", kept())
    }

    @Test fun `notes of another version than the one offered aren't shown, and long ones are kept in part with the same summary`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start()
        val long = "First.\n\n" + (1..2000).joinToString("\n") { "- **Change $it.** With a sentence on it." }
        p.device.listed(listOf(release("1.1.0", gwp("1.1.0")).copy(body = long)))
        val before = p.entity().seen().summary
        assertTrue(before.startsWith("First."))
        assertTrue("${offers.getString("chime.notes", null)!!.length}", offers.getString("chime.notes", null)!!.length < 2500)
        assertEquals(before, Panel().start().entity().seen().summary)
        offers.edit().putString("chime.notes", org.json.JSONObject().put("version", "1.0.5").put("notes", "Old.").toString()).commit()
        assertEquals("", Panel().start().entity().seen().summary)
        offers.edit().putString("chime.notes", "not JSON").commit()
        assertEquals("1.1.0" to "", Panel().start().entity().seen().let { it.latest to it.summary })
    }

    @Test fun `a persisted offer saved before minApp was retired still loads after an app upgrade`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        val saved = org.json.JSONObject(offers.getString("chime.entry", null)!!)
        saved.getJSONArray("shards").getJSONObject(0).put("minApp", "1.2.0")
        val legacy = saved.toString()
        assertTrue(legacy.contains("\"minApp\":\"1.2.0\""))
        org.junit.Assert.assertThrows(OfficialCatalog.Refused::class.java) {
            OfficialCatalog.parse(legacy, official = { true })
        }
        offers.edit().putString("chime.entry", legacy).commit()
        assertEquals("1.1.0", Panel().start().entity().seen().latest)
    }

    @Test fun `only bytes that were checked install`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        served[OfficialCatalog.url("chime", "1.1.0")] = gwp("1.1.0", uses = listOf("network", "microphone"))
        p.entity().press(1)
        assertEquals("1.0.0", p.store.installed("chime")!!.manifest.version)
        assertTrue(p.entity().seen().summary, p.entity().seen().summary.startsWith("The download wasn't the copy"))
        assertFalse(p.entity().seen().inProgress)
    }

    @Test fun `a version that uses more waits for someone on the Shards page`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0", uses = listOf("network", "microphone")))))
        val s = p.entity().seen()
        assertEquals("1.1.0", s.latest)
        assertTrue(s.summary, s.summary.startsWith("This version also uses: ") && "icrophone" in s.summary)
        p.entity().press(1)
        assertEquals("1.0.0", p.store.installed("chime")!!.manifest.version)
        assertEquals(1, fetched.size)
    }

    @Test fun `the Shards page offers the checked version, and installs it`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        val shipped = OfficialCatalog(listOf(OfficialCatalog.Entry("chime", "Chime", "Rings.", "1.0.0", "Glassworks", 1, 26, emptyList(),
            listOf("network"), emptyList(), KEY.publicKey.fingerprint, "MIT", "https://github.com/x", OfficialCatalog.Gwp(OfficialCatalog.url("chime", "1.0.0"), ByteArray(32), 1))))
        val updates = OfficialUpdates({ shipped }, p.store, links, { p.installer }, panel, { true },
            { app.getSharedPreferences("offers-test", Context.MODE_PRIVATE) }, { it() }, { 8L shl 30 }, official = { it == KEY.publicKey })
        fun row() = CatalogPage(updates.merged(), p.store, p.installer, panel, { restarts++ }) { true }.items()
            .filterIsInstance<SettingsItem.Group>().single().items.last()
        assertEquals("Installed", (row() as SettingsItem.Info).title())
        updates.listed(listOf(release("1.1.0", gwp("1.1.0", uses = listOf("network", "microphone")))))
        val update = row() as SettingsItem.Action
        assertEquals("Update Chime to 1.1.0", update.title)
        var why: String? = "not answered"
        SettingsChange.change(update, SettingsItem.Action.RUN) { why = it }
        assertNull(why)
        assertEquals("1.1.0", p.store.installed("chime")!!.manifest.version)
        // Removed: a new install is the app's own version again.
        p.store.remove("chime")
        assertEquals("1.0.0", updates.merged().entries.single().version)
    }

    @Test fun `another key's package is refused, and the next older one that fits is offered`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        val list = listOf(release("1.3.0", gwp("1.3.0", OTHER)), release("1.2.0", gwp("1.2.0", api = 2)), release("1.1.0", gwp("1.1.0")))
        p.start().device.listed(list)
        assertEquals("1.1.0", p.entity().seen().latest)
        p.device.listed(list)
        assertEquals("each refused once", listOf("chime-1.3.0.gwp", "chime-1.2.0.gwp", "chime-1.1.0.gwp"), fetched)
        // A newer Glassworks looks again at what the older one couldn't run.
        panel = ShardPanel(2, 34, "arm64-v8a")
        val newer = Panel().start()
        newer.device.listed(list)
        assertEquals("1.2.0", newer.entity().seen().latest)
    }

    @Test fun `many versions this panel can't run don't hide the one it can`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        val list = (0..3).map { release("2.0.$it", gwp("2.0.$it", api = 2)) } + release("1.1.0", gwp("1.1.0"))
        p.start().device.listed(list)
        assertEquals("three downloads at a time", 3, fetched.size)
        p.device.listed(list)
        assertEquals(5, fetched.size)
        assertEquals("1.1.0", p.entity().seen().latest)
    }

    @Test fun `a broken package that's put right is looked at again`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", "junk".toByteArray(), digest = 1)))
        p.device.listed(listOf(release("1.1.0", "junk".toByteArray(), digest = 1)))
        assertEquals(1, fetched.size)
        p.device.listed(listOf(release("1.1.0", gwp("1.1.0"), digest = 2)))
        assertEquals("1.1.0", p.entity().seen().latest)
    }

    @Test fun `a shard removed or updated during its check spoils nothing for later`() {
        val p = Panel()
        val list = listOf(release("1.1.0", gwp("1.1.0")))
        p.store.install(gwp("1.0.0").inputStream())
        p.start()
        during = { p.store.remove("chime") }
        p.device.listed(list)
        assertTrue(p.device.entities().isEmpty())
        p.store.install(gwp("1.0.0").inputStream())
        during = { p.store.install(gwp("1.1.0").inputStream()) }
        p.device.listed(list)
        assertEquals("1.1.0", p.entity().seen().installed)
        p.store.remove("chime")
        p.store.install(gwp("1.0.0").inputStream())
        during = {}
        p.device.listed(list)
        assertEquals("1.1.0", p.entity().seen().latest)
    }

    @Test fun `nothing is kept of a shard removed or replaced during its check`() {
        val p = Panel()
        val good = listOf(release("1.1.0", gwp("1.1.0")))
        val refused = listOf(release("1.2.0", gwp("1.2.0", api = 2)))
        for (list in listOf(good, refused)) for (remove in listOf<() -> Unit>({ p.store.remove("chime") }, { p.store.removeAtNextStart("chime") })) {
            p.store.install(gwp("1.0.0").inputStream())
            p.start()
            during = { remove(); offers.edit().clear().commit() }
            p.device.listed(list)
            assertEquals(emptyMap<String, Any>(), offers.all)
            p.store.remove("chime")
        }
        // Another author's shard of the same name: Glassworks' version isn't refused for later.
        p.store.install(gwp("1.0.0").inputStream())
        during = { p.store.remove("chime"); p.store.install(gwp("1.0.0", OTHER).inputStream()) }
        p.start().device.listed(good)
        assertEquals(emptyMap<String, Any>(), offers.all)
    }

    @Test fun `a shard waiting for its removal is not downloaded`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.store.install(gwp("1.0.0", id = "bell").inputStream())
        during = { p.store.removeAtNextStart("chime") }
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0", id = "bell"), id = "bell"), release("1.1.0", gwp("1.1.0"))))
        assertEquals(listOf("bell-1.1.0.gwp"), fetched)
    }

    @Test fun `a version that needs hardware the panel lacks doesn't hide one that runs`() {
        shipped = listOf(OfficialCatalog.Entry("chime", "Chime", "Rings.", "1.0.0", "Glassworks", 1, 26, emptyList(),
            listOf("network", "microphone"), listOf("microphone"), KEY.publicKey.fingerprint, "MIT", "https://github.com/x", OfficialCatalog.Gwp(OfficialCatalog.url("chime", "1.0.0"), ByteArray(32), 1)))
        hardware = { it != "microphone" }
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.2.0", gwp("1.2.0", uses = listOf("network", "microphone"))), release("1.1.0", gwp("1.1.0"))))
        assertEquals("1.1.0", p.entity().seen().latest)
    }

    @Test fun `a check that can't start leaves the next one free to`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        val list = listOf(release("1.1.0", gwp("1.1.0")))
        p.start()
        noThreads = true
        p.device.listed(list)
        noThreads = false
        p.device.listed(list)
        assertEquals("1.1.0", p.entity().seen().latest)
    }

    @Test fun `an install that can't start says so, and can be tried again`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        noThreads = true
        p.entity().press(1)
        assertFalse(p.entity().seen().inProgress)
        assertTrue(p.entity().seen().summary.startsWith("Couldn't install it."))
        assertNull("the Shards page can install too", p.installer.working)
        noThreads = false
        // Updated on the Shards page instead: the card doesn't go on about it.
        p.store.install(gwp("1.1.0").inputStream())
        assertEquals("", p.entity().seen().summary)
        p.store.remove("chime")
        p.store.install(gwp("1.0.0").inputStream())
        assertEquals("What's new in 1.1.0.", p.entity().seen().summary)
        p.entity().press(1)
        assertEquals("1.1.0", p.entity().seen().installed)
    }

    @Test fun `an app update that begins meanwhile isn't cut short by the shard's restart`() {
        val p = Panel()
        p.store.install(p.store.stage(gwp("1.0.0").inputStream()), enableNew = true)
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        during = { busy = true }
        p.entity().press(1)
        assertEquals("1.1.0", p.entity().seen().installed)
        assertEquals(0, restarts)
    }

    @Test fun `a panel without shards reads no catalog, and an older device leaves the newer one connected`() {
        val p = Panel().start()
        p.device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        assertEquals(0, catalogReads)
        val older = p.device
        p.device = p.updates.connect(PanelExtensions.UpdatesLink({ published++ }, { relisted++ }, { checks++ }, { busy }, { restarts++ }))
        older.stop()
        relisted = 0
        p.store.install(gwp("1.0.0").inputStream())
        assertEquals(1, relisted)
    }

    @Test fun `a shard the app's catalog doesn't list has its update on the Shards page too`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0", uses = listOf("network", "microphone")))))
        assertEquals(listOf("chime 1.1.0"), p.updates.merged().entries.map { it.id + " " + it.version })
    }

    @Test fun `drafts, betas, other shards and releases without their package are no updates`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        val good = gwp("1.1.0")
        p.start().device.listed(listOf(
            release("1.1.0", good, draft = true), release("1.2.0", good, pre = true), release("1.3.0", good, id = "chimes"),
            release("1.4.0", good).copy(assets = emptyList()), release("1.5.0", good).copy(tag = "shards/chime/v1.5"),
            release("0.9.0", good), release("1.0.0", good),
            release("1.6.0", good).copy(assets = listOf(ReleaseAsset("chime-1.6.0.gwp", "https://example.com/chime-1.6.0.gwp", 1))),
        ))
        assertEquals(emptyList<String>(), fetched)
        assertEquals("1.0.0", p.entity().seen().latest)
    }

    @Test fun `a failed download offers nothing and is tried at the next check`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", null)))
        assertEquals("1.0.0", p.entity().seen().latest)
        p.device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        assertEquals("1.1.0", p.entity().seen().latest)
        // Withdrawn, with an older release still there.
        p.device.listed(listOf(release("1.0.0", gwp("1.0.0"))))
        assertEquals("1.0.0", p.entity().seen().latest)
    }

    @Test fun `an unexpected error in a check is logged, and the next check works`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        broken = IllegalStateException("no such thing")
        val list = listOf(release("1.1.0", gwp("1.1.0")))
        p.start().device.listed(list)
        assertEquals("1.0.0", p.entity().seen().latest)
        broken = null
        p.device.listed(list)
        assertEquals("1.1.0", p.entity().seen().latest)
    }

    @Test fun `nothing installs while the app updates`() {
        val p = Panel()
        p.store.install(gwp("1.0.0").inputStream())
        p.start().device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        busy = true
        p.entity().press(1)
        assertEquals("1.0.0", p.entity().seen().installed)
        assertTrue(p.entity().seen().summary.startsWith("Glassworks is installing another update."))
        busy = false
        p.entity().press(1)
        assertEquals("1.1.0", p.entity().seen().installed)
        assertEquals("What it said is gone", "", p.entity().seen().summary.substringBefore("What's new"))
    }

    @Test fun `Home Assistant lists the entities again when a shard comes or goes, and hears of an update without`() {
        val p = Panel().start()
        assertTrue(p.device.entities().isEmpty())
        p.store.install(gwp("1.0.0").inputStream())
        assertEquals(1, relisted)
        assertEquals(1, p.device.entities().size)
        published = 0
        p.device.listed(listOf(release("1.1.0", gwp("1.1.0"))))
        assertEquals(1, relisted)
        assertTrue(published > 0)
        p.store.removeAtNextStart("chime")
        assertEquals(2, relisted)
        assertTrue(p.device.entities().isEmpty())
        // A device that's gone hears nothing.
        p.device.stop()
        p.store.install(gwp("1.0.0", id = "bell").inputStream())
        assertEquals(2, relisted)
    }

    private companion object {
        val KEY: ShardSigningKey by lazy { ShardSigningKey.generate() }
        val OTHER: ShardSigningKey by lazy { ShardSigningKey.generate() }
    }
}
