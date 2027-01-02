/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.ManageShards
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.settingsOrder
import dev.glassworks.platform.AppBuild
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardPanel
import dev.glassworks.shard.format.ShardSigningKey
import dev.glassworks.shards.CatalogInstaller
import dev.glassworks.shards.CatalogPage
import dev.glassworks.shards.OfficialCatalog
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardLinks
import dev.glassworks.shards.ShardSentinel
import dev.glassworks.shards.ShardsPage
import dev.glassworks.shards.ShardUpdates
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * The Shards page (#940): the panel's menu at the S1's 1440x720, and the Manage page's list and install screen as HTML
 * to render at phone to desktop widths. One installed shard the sentinel paused, one update waiting on the install
 * screen, and "Add a shard" (#2483) with the official Photos to install and Intercom to update (panel) or install
 * (Manage). Illustrative values only; the key is made for the run. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*ShardsMockups*' -Ps1MockupDir=<dir> [-Ps1MockupLang=de]
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShardsMockups {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val work = Files.createTempDirectory("shards-mockups").toFile()
    private val key = ShardSigningKey.generate()
    /** Stands in for Glassworks' own key: the catalog's shards are signed with it, and only they read "From Glassworks". */
    private val glassworks = ShardSigningKey.generate()
    private val host by lazy { ShardHost(app, AppBuild("1.2.0", 10200, debug = false)) }
    private val suffix get() = Mockup.lang ?: "en"

    @Before fun font() = Mockup.interFromSources()

    private fun gwp(id: String, name: String, version: String, publisher: String, uses: List<String>, signer: ShardSigningKey = key): ByteArray {
        val dex = File(work, "$id-$version.dex").apply { writeText("dex\n035\u0000 $id") }
        val m = ShardManifest(id, name, version, publisher, "com.example.$id.Main", 1, 26, emptyList(), uses)
        return File(work, "$id-$version.gwp").also { ShardPackageWriter.write(it, m, linkedMapOf("classes.dex" to dex, "icon.svg" to File(work, "icon.svg").apply { writeText("<svg/>") }, "words/en.json" to File(work, "words/en.json").apply { parentFile.mkdirs(); writeText("{}") }), signer) }.readBytes()
    }

    /** A doorbell shard on, a photo frame paused by the sentinel. */
    private fun installed() {
        val doorbell = host.store.stage(gwp("doorbell", "Doorbell", "1.0.0", "Example Labs", listOf("network", "speaker")).inputStream())
        host.store.install(doorbell, link = "https://example.com/doorbell.gwp")
        host.store.install(gwp("frame", "Photo frame", "0.3.1", "Example Labs", listOf("network")).inputStream())
        host.turnOn("doorbell")
        app.getSharedPreferences(ShardHost.SENTINEL, Context.MODE_PRIVATE).edit()
            .putString("paused", ShardSentinel.PAUSE_CRASH).putString("off.frame", ShardSentinel.PAUSE_CRASH).commit()
    }

    /**
     * "Add a shard" over a test catalog in the official one's words: Photos released at 1.1.0, Intercom at 0.2.0, both
     * signed with the run's key. [intercomInstalled]: an older Intercom is installed, so it offers the update.
     */
    private fun catalog(intercomInstalled: Boolean): CatalogPage {
        if (intercomInstalled) host.store.install(gwp("intercom", "Intercom", "0.1.0", "Glassworks", listOf("network", "microphone", "speaker"), glassworks).inputStream())
        fun entry(id: String, name: String, version: String, uses: List<String>, requires: List<String>, description: String) = org.json.JSONObject()
            .put("id", id).put("name", name).put("description", description).put("version", version).put("publisher", "Glassworks")
            .put("apiVersion", 1).put("minSdk", 26).put("abis", org.json.JSONArray(emptyList<String>())).put("uses", org.json.JSONArray(uses)).put("requires", org.json.JSONArray(requires))
            .put("key", glassworks.publicKey.fingerprint).put("license", "MIT").put("source", "https://github.com/GlassworksHQ/glassworks/tree/main/shards/$id")
            .put("gwp", org.json.JSONObject().put("url", OfficialCatalog.url(id, version)).put("sha256", "0".repeat(64)).put("size", 1))
        val text = org.json.JSONObject().put("format", 1).put("shards", org.json.JSONArray(listOf(
            entry("photos", "Photos", "1.1.0", listOf("network"), emptyList(), "A full-screen clock over photos."),
            entry("intercom", "Intercom", "0.2.0", listOf("network", "microphone", "speaker"), listOf("microphone", "speaker"), "Turns the panel into an intercom."),
        ))).toString()
        val installer = CatalogInstaller(host.store, { _, _, _ -> error("no downloads in a mock-up") }, File(work, "downloads"), { 8L shl 30 }, {})
        return CatalogPage(OfficialCatalog.parse(text, official = { true }), host.store, installer, ShardPanel(1, 34, "armeabi-v7a")) { true }
    }

    /**
     * Status lines (#2492), as the panel gives them: only a running shard has one, so the doorbell's says it's fine and
     * the photo frame, which the sentinel turned off, has none. Illustrative words.
     */
    private val statuses = mapOf(
        "doorbell" to dev.glassworks.shards.ShardStatusLine.Line("Connected to 2 panels", dev.glassworks.shard.ShardStatus.State.OK),
    )

    /** The doorbell's own settings, as step 5 adds a running shard's (ShardPane.section): under Shards, after All shards. */
    private fun doorbellSettings() = dev.glassworks.pane.SettingsSection("shard_doorbell", "Doorbell", listOf(
        SettingsItem.Switch("Chime", "Plays the doorbell's sound on the panel", { true }) { _, d -> d(null) },
    ))

    @Test fun panel() = panel(true)
    @Test fun catalog() = panel(false)

    @Test
    @Config(qualifiers = "w360dp-h932dp-port-hdpi")
    fun phone() = panel(false, phone = true)

    private fun panel(withInstalled: Boolean, phone: Boolean = false) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        if (withInstalled) installed()
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        val frame = AqaraS1Plus()
        val hardware = ScreenHardware.of(frame, emptyList(), app)
        val core = CoreSettings(
            KioskPrefs(app), "1.2.0", status = { "" },
            deviceSettings = null,
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {},
            hardware = hardware,
        )
        val shards = ShardsPage(host, official = { it == glassworks.publicKey }, restart = {}, catalog = catalog(intercomInstalled = withInstalled), status = statuses::get, configurable = { it == "doorbell" }).section()
        val running = if (withInstalled) listOf(doorbellSettings()) else emptyList()
        val sections = settingsOrder(core.sections() + (SettingsPlace.SHARDS to shards), running)
        o.show(KioskSettingsOverlay.Model(sections, "1.2.0", frame = "Aqara S1 Plus"))
        o.previewSection(ShardsPage.ID)
        Mockup.idle()
        if (!withInstalled) {
            if (phone) Mockup.save("shards-marketplace-phone-$suffix", o, w = 540, h = 1398)
            else Mockup.save("shards-marketplace-$suffix", o)
            return
        }
        Mockup.save("shards-panel-$suffix", o)
        Mockup.save("shards-panel-tall-$suffix", o, h = 1500)
        Mockup.save("shards-panel-catalog-$suffix", o, h = 2900)
    }

    @Test fun manage() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        installed()
        val out = File(Mockup.dir!!, "manage").apply { mkdirs() }
        lateinit var f: ManageFixture
        val links = ShardLinks { _, _, _ -> ShardLinks.Fetched(gwp("doorbell", "Doorbell", "1.1.0", "Example Labs", listOf("network", "speaker", "camera")).inputStream(), null, null) }
        val updates = ShardUpdates(host.store, links, { app.getSharedPreferences("mockup-updates", Context.MODE_PRIVATE) }, background = { it() }, now = { f.now })
        val shards = ManageShards(host, links, updates, freeSpace = { 8L shl 30 }, restart = {}, now = { f.now })
        f = ManageFixture(shards = shards)
        val page = catalog(intercomInstalled = false)
        f.statusFn = { f.status.copy(sections = f.status.sections + ShardsPage(host, official = { it == glassworks.publicKey }, restart = {}, catalog = page, status = statuses::get, configurable = { it == "doorbell" }).section() + doorbellSettings()) }
        val b = f.Browser().also { it.signInWithHa() }
        File(out, "shards-list-$suffix.html").writeBytes(b.get("/shards").body)
        // The update the doorbell's link has, on the install screen.
        b.post(ManageShards.UPDATE, mapOf("csrf" to b.csrf(), "id" to "doorbell"))
        File(out, "shards-update-$suffix.html").writeBytes(b.get("/shards").body)
        val t = Regex("""name="t" value="([0-9a-f]+)"""").find(b.get("/shards").text())!!.groupValues[1]
        b.post(ManageShards.CANCEL, mapOf("csrf" to b.csrf(), "t" to t))
        // A new shard's install screen.
        f.now += 31_000
        val m = ShardManifest("intercom", "Intercom", "0.9.0", "Example Labs", "com.example.intercom.Main", 1, 26, emptyList(), listOf("network", "microphone", "speaker", "camera"))
        val dex = File(work, "intercom.dex").apply { writeText("dex\n035\u0000 intercom") }
        val gwp = File(work, "intercom.gwp").also { ShardPackageWriter.write(it, m, linkedMapOf("classes.dex" to dex, "icon.svg" to File(work, "icon.svg").apply { writeText("<svg/>") }, "words/en.json" to File(work, "words/en.json").apply { parentFile.mkdirs(); writeText("{}") }), key) }.readBytes()
        val boundary = "----gwmockup"
        val body = "--$boundary\r\nContent-Disposition: form-data; name=\"package\"; filename=\"intercom.gwp\"\r\n\r\n".toByteArray() + gwp + "\r\n--$boundary--\r\n".toByteArray()
        b.upload(body, "multipart/form-data; boundary=$boundary", b.csrf())
        File(out, "shards-install-$suffix.html").writeBytes(b.get("/shards").body)
    }

    private fun dev.glassworks.web.HttpResponse.text() = String(body, Charsets.UTF_8)
}
