/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import dev.glassworks.PanelExtensions.Offer
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardPanel
import dev.glassworks.shard.format.ShardSigningKey
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

/**
 * "Add a shard" (#2483): the official shards on the Shards page, the same on the panel and on Manage. Each entry's
 * state, installing and updating from the panel's own download with the catalog's SHA-256 checked first, and why a
 * panel can't run one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CatalogPageTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val work = Files.createTempDirectory("shard-catalog").toFile()
    private val host by lazy { ShardHost(app, AppBuild("1.2.0", 10200, debug = false)) }
    private val panel = ShardPanel(1, 34, "arm64-v8a")
    private var hardware = setOf("microphone", "speaker")
    private var restarts = 0

    /** What the panel's download gets for each URL; a missing one fails as a network error would. */
    private val served = HashMap<String, ByteArray>()
    private val fetched = ArrayList<String>()
    private val links = ShardLinks { url, _, _ ->
        fetched += url
        ShardLinks.Fetched(ByteArrayInputStream(served[url] ?: throw IOException("no route")), null, null)
    }

    /** Runs each install at once unless a test holds it. */
    private var hold: MutableList<() -> Unit>? = null
    private val installer by lazy {
        CatalogInstaller(host.store, links, File(work, "downloads"), { 8L shl 30 }, { w -> hold?.add(w) ?: w() })
    }

    private fun gwp(version: String, key: ShardSigningKey = KEY, id: String = "chime", uses: List<String> = listOf("network", "speaker")): ByteArray {
        val src = File(work, "$id-$version").apply { mkdirs() }
        val dex = File(src, "classes.dex").apply { writeText("dex\n035\u0000 $id") }
        val m = ShardManifest(id, "Chime", version, "Glassworks", "com.example.Chime", 1, 26, emptyList(), uses)
        return File(work, "$id-$version.gwp").also {
            ShardPackageWriter.write(it, m, linkedMapOf("classes.dex" to dex, "icon.svg" to File(src, "icon.svg").apply { writeText("<svg/>") },
                "words/en.json" to File(src, "words/en.json").apply { parentFile.mkdirs(); writeText("{}") }), key)
        }.readBytes()
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** A catalog with one entry, [version], released as [bytes] (or not released when null), served as [serve]. */
    private fun catalog(version: String, bytes: ByteArray?, serve: ByteArray? = bytes, id: String = "chime", extra: JSONObject.() -> Unit = {}): OfficialCatalog {
        val url = OfficialCatalog.url(id, version)
        if (serve != null) served[url] = serve
        val e = JSONObject().put("id", id).put("name", "Chime").put("description", "Rings.").put("version", version)
            .put("publisher", "Glassworks").put("apiVersion", 1).put("minSdk", 26).put("abis", JSONArray(listOf<String>()))
            .put("uses", JSONArray(listOf("network", "speaker"))).put("requires", JSONArray(listOf("speaker"))).put("key", KEY.publicKey.fingerprint)
            .put("license", "MIT").put("source", "https://github.com/GlassworksHQ/glassworks/tree/main/shards/chime")
            .put("gwp", bytes?.let { JSONObject().put("url", url).put("sha256", sha(it)).put("size", it.size) } ?: JSONObject.NULL)
            .apply(extra)
        return OfficialCatalog.parse(JSONObject().put("format", 1).put("shards", JSONArray(listOf(e))).toString(), official = { true })
    }

    private fun page(c: OfficialCatalog) = CatalogPage(c, host.store, installer, panel, { restarts++ }) { it in hardware }
    private fun group(c: OfficialCatalog) = page(c).items().filterIsInstance<SettingsItem.Group>().single()
    private fun state(c: OfficialCatalog) = group(c).items.last()
    private fun run(item: SettingsItem): String? {
        var answer: String? = "not answered"
        SettingsChange.change(item, SettingsItem.Action.RUN) { answer = it }
        return answer
    }

    @Test fun `unreleased entries are previews without install controls or setup offers`() {
        val c = catalog("1.0.0", null)
        assertEquals("It isn't released yet.", (state(c) as SettingsItem.Info).title())
        assertTrue(page(c).offers().isEmpty())
    }

    @Test fun `the page says to install on Manage only when it offers nothing itself`() {
        fun notes(c: OfficialCatalog) = ShardsPage(host, catalog = page(c)) {}.section().items
            .filterIsInstance<SettingsItem.Note>().map { it.text() }
        val none = "No shards installed yet. You can install one on the Manage page."
        assertTrue(none in notes(OfficialCatalog(emptyList())))
        assertTrue(none !in notes(catalog("1.0.0", gwp("1.0.0"))))
    }

    @Test fun `install asks first, and on Manage needs an administrator and the code`() {
        val install = state(catalog("1.0.0", gwp("1.0.0"))) as SettingsItem.Action
        assertEquals("Install and enable Chime 1.0.0", install.title)
        assertEquals("Install and enable Chime?", install.confirm!!.title)
        assertTrue(install.confirm!!.detail.contains(ShardsPage.TRUST))
        assertFalse("an official shard needs no code from the panel", install.needsCode)
        assertTrue(install.needsHomeAssistant)
        assertEquals("Chime", group(catalog("1.0.0", gwp("1.0.0"))).title)
    }

    @Test fun `installing downloads the catalog's package, checks it, enables it and restarts`() {
        val c = catalog("1.0.0", gwp("1.0.0"))
        assertNull(run(state(c)))
        assertEquals(listOf(OfficialCatalog.url("chime", "1.0.0")), fetched)
        val installed = host.store.installed("chime")!!
        assertEquals("1.0.0", installed.manifest.version)
        assertTrue(installed.enabled)
        assertEquals(1, restarts)
        val restarted = ShardHost(app, AppBuild("1.2.0", 10200, debug = false))
        assertEquals(setOf("chime"), restarted.store.enabledIds())
        val section = ShardsPage(restarted, configurable = { it == "chime" }) {}.section()
        val link = section.items.filterIsInstance<SettingsItem.Group>().single().items.filterIsInstance<SettingsItem.Link>().single()
        assertEquals("shard_chime", link.section)
        val now = state(c) as SettingsItem.Info
        assertEquals("Installed", now.title())
        assertEquals("Version 1.0.0", now.detail())
        assertTrue("the download is gone", File(work, "downloads").listFiles().orEmpty().isEmpty())
    }

    @Test fun `bytes that aren't the catalog's install nothing`() {
        val other = gwp("1.0.0", key = ShardSigningKey.generate())
        for (served in listOf(other, gwp("1.0.0") + byteArrayOf(0), gwp("1.0.0").copyOf(100))) {
            val c = catalog("1.0.0", gwp("1.0.0"), serve = served)
            assertEquals("The download wasn't the copy Glassworks expects, so nothing was installed.", run(state(c)))
            assertNull(host.store.installed("chime"))
        }
    }

    @Test fun `a package that's the catalog's bytes but another version than the entry says is refused`() {
        val bytes = gwp("1.0.1")
        val c = catalog("1.0.0", bytes)
        assertEquals("The download wasn't the copy Glassworks expects, so nothing was installed.", run(state(c)))
        assertNull(host.store.installed("chime"))
    }

    @Test fun `a download that fails says so and installs nothing`() {
        val c = catalog("1.0.0", gwp("1.0.0"), serve = null)
        served.clear()
        assertEquals("Couldn't download it. Check the panel's internet connection and try again.", run(state(c)))
        assertNull(host.store.installed("chime"))
    }

    @Test fun `a newer catalog version updates the installed one, and restarts only when it's on`() {
        gwp("1.0.0").inputStream().use { host.store.install(it) }
        val c = catalog("1.1.0", gwp("1.1.0"))
        val update = state(c) as SettingsItem.Action
        assertEquals("Update Chime to 1.1.0", update.title)
        assertEquals("Version 1.0.0 is installed now.", update.detail())
        assertNull(run(update))
        assertEquals("1.1.0", host.store.installed("chime")!!.manifest.version)
        assertEquals(0, restarts)

        host.turnOn("chime")
        assertNull(run(state(catalog("1.2.0", gwp("1.2.0")))))
        assertEquals(1, restarts)
        assertTrue(host.store.installed("chime")!!.enabled)
    }

    @Test fun `the same shard installed with another key is said so, with nothing to press`() {
        gwp("1.0.0", key = ShardSigningKey.generate()).inputStream().use { host.store.install(it) }
        val s = state(catalog("1.1.0", gwp("1.1.0"))) as SettingsItem.Info
        assertEquals("Installed from another publisher", s.title())
    }

    @Test fun `a shard this panel can't run is flagged with why, and can't be installed`() {
        fun why(c: OfficialCatalog) = (state(c) as SettingsItem.Info).let { assertEquals("Can't run on this panel", it.title()); it.detail() }
        assertEquals("It needs a newer version of Glassworks.", why(catalog("1.0.0", gwp("1.0.0")) { put("apiVersion", 2) }))
        assertEquals("It needs a newer version of Android.", why(catalog("1.0.0", gwp("1.0.0")) { put("minSdk", 35) }))
        assertEquals("It isn't built for this panel's processor.", why(catalog("1.0.0", gwp("1.0.0")) { put("abis", JSONArray(listOf("armeabi-v7a"))) }))
        hardware = setOf("microphone")
        assertEquals("It needs a speaker, and this panel has none.", why(catalog("1.0.0", gwp("1.0.0"))))
    }

    @Test fun `a frame at app version 0_1_0 still installs compatible shards`() {
        val freshFrame = ShardHost(app, AppBuild("0.1.0", 100, debug = false))
        assertNull(CatalogPage.cantRun(catalog("1.0.0", gwp("1.0.0")).entries.single(), freshFrame.panel) { true })
    }

    @Test fun `one install at a time, and the row says it's working meanwhile`() {
        hold = ArrayList()
        val c = catalog("1.0.0", gwp("1.0.0"))
        val first = state(c) as SettingsItem.Action
        var answer: String? = "not answered"
        SettingsChange.change(first, SettingsItem.Action.RUN) { answer = it }
        assertEquals("Downloading and checking…", (state(c) as SettingsItem.Action).detail())
        assertEquals("Another shard is installing. Try again in a moment.", run(state(c)))
        hold!!.single()()
        assertNull(answer)
        assertEquals("Installed", (state(c) as SettingsItem.Info).title())
    }

    private fun setup(page: CatalogPage, vararg ids: String): String? {
        val answers = mutableListOf<String?>()
        page.installAndEnable(ids.toList(), answers::add)
        return answers.single()
    }

    @Test fun `setup lists compatible new releases and validates every selection before downloading`() {
        val c = page(catalog("1.0.0", gwp("1.0.0")))
        assertEquals(listOf(Offer("chime", "Chime", "Rings.", listOf("network", "speaker"), by = "Glassworks")), c.offers())
        assertNotNull(setup(c, "chime", "unknown"))
        assertNotNull(setup(c, "chime", "chime"))
        hardware = emptySet()
        assertTrue(c.offers().isEmpty())
        assertNotNull(setup(c, "chime"))
        assertTrue(fetched.isEmpty())
    }

    @Test fun `setup enables only the selection in order without restarting or touching existing shards`() {
        host.store.install(gwp("1.0.0", id = "other").inputStream())
        fun entry(id: String) = catalog("1.1.0", gwp("1.1.0", id = id), id = id).entries.single()
        val c = page(OfficialCatalog(listOf(entry("chime"), entry("other"), entry("light"))))
        assertEquals(listOf("chime", "light"), c.offers().map { it.id })
        assertNotNull(setup(c, "other"))
        assertNull(setup(c, "light", "chime"))
        assertEquals(listOf("light", "chime").map { OfficialCatalog.url(it, "1.1.0") }, fetched)
        assertEquals(setOf("light", "chime"), host.store.enabledIds())
        assertTrue(c.offers().isEmpty())
        assertNotNull(setup(c, "light"))
        assertEquals("1.0.0", host.store.installed("other")!!.manifest.version)
        assertEquals(0, restarts)
    }

    @Test fun `a different signer or undeclared uses cannot be enabled even when the digest matches`() {
        for (bytes in listOf(gwp("1.0.0", key = ShardSigningKey.generate()), gwp("1.0.0", uses = listOf("camera")))) {
            assertNotNull(setup(page(catalog("1.0.0", bytes)), "chime"))
            assertNull(host.store.installed("chime"))
        }
        assertEquals(0, restarts)
    }

    @Test fun `setup cannot replace a shard installed while the download was pending`() {
        hold = ArrayList()
        var answer: String? = null
        page(catalog("1.1.0", gwp("1.1.0"))).installAndEnable(listOf("chime")) { answer = it }
        host.store.install(gwp("1.0.0").inputStream())
        hold!!.single()()
        assertNotNull(answer)
        assertEquals("1.0.0", host.store.installed("chime")!!.manifest.version)
        assertTrue(host.store.enabledIds().isEmpty())
    }

    @Test fun `updating a shard pending removal asks for a restart first`() {
        host.store.install(gwp("1.0.0").inputStream())
        host.store.removeAtNextStart("chime")
        val c = catalog("1.1.0", gwp("1.1.0"))
        assertEquals("Restart Glassworks first to finish removing the old one.", run(state(c)))
    }

    private companion object {
        val KEY: ShardSigningKey by lazy { ShardSigningKey.generate() }
    }

    @Test fun `gestures need a touchscreen`() {
        val c = catalog("1.0.0", gwp("1.0.0", id = "gestures"), id = "gestures")
        assertEquals("It needs a touchscreen, and this panel has none.", CatalogPage.cantRun(c.entries.single(), panel) { it in hardware })
        assertTrue(page(c).offers().isEmpty())
        hardware = hardware + "touchscreen"
        assertEquals(null, CatalogPage.cantRun(c.entries.single(), panel) { it in hardware })
    }
}
