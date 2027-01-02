/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The official shards compiled into the Google Play build (#2483): what each says it is, its words, and its page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BuiltInShardsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    /** What `shards/<id>/build.gradle.kts`'s `shard { }` block says [name] is, a literal or a `val` it names. */
    private fun gradle(id: String, name: String): String {
        val text = RepoFiles.file("shards/$id/build.gradle.kts").readText()
        val block = Regex("(?ms)^shard \\{\\n(.*?)^}").find(text)!!.groupValues[1]
        val raw = Regex("(?m)^\\s*$name = (.+)$").find(block)!!.groupValues[1].trim()
        return if (raw.startsWith("\"")) raw.trim('"') else Regex("(?m)^val ${Regex.escape(raw)} = \"([^\"]*)\"$").find(text)!!.groupValues[1]
    }

    @Test fun `each built-in shard is what its own build says it is`() {
        for (b in BuiltInShards.ALL) {
            assertEquals(b.id, gradle(b.id, "id"))
            assertEquals(b.id, b.name, gradle(b.id, "name"))
            assertEquals(b.id, b.version, gradle(b.id, "version"))
            val uses = Regex("(?m)^\\s*uses = listOf\\(([^)]*)\\)$").find(RepoFiles.file("shards/${b.id}/build.gradle.kts").readText())!!
                .groupValues[1].let { Regex("\"([^\"]+)\"").findAll(it).map { m -> m.groupValues[1] }.toList() }
            assertEquals(b.id, uses, b.uses)
            assertEquals(b.id, gradle(b.id, "main").substringBeforeLast('.') + ".", b.packagePrefix)
            assertEquals(b.id, gradle(b.id, "main"), b.make().javaClass.name)
        }
    }

    @Test fun `intercom names the native libraries its build ships and its code loads`() {
        val intercom = BuiltInShards.named("intercom")!!
        val loads = Regex("System\\.loadLibrary\\(\"([^\"]+)\"\\)")
            .findAll(RepoFiles.file("shards/intercom/src/main/kotlin/dev/glassworks/shard/intercom/NativeBaresip.kt").readText())
            .map { "lib${it.groupValues[1]}.so" }.toSet()
        assertEquals(loads, intercom.libraries.toSet())
        for (b in BuiltInShards.ALL - intercom) assertEquals(b.id, emptyList<String>(), b.libraries)
    }

    @Test fun `each built-in shard's words are in the app, English among them`() {
        for (b in BuiltInShards.ALL) {
            val words = ShardCatalog.resources(b.id, b.words)
            val en = RepoFiles.file("shards/${b.id}/src/main/shard/words/en.json").readText()
            val key = Regex("\"([^\"]+)\"\\s*:").find(en)!!.groupValues[1]
            assertFalse("${b.id}: $key isn't in the app's words", words(key) == key)
        }
    }

    @Test fun onlyAnUnexplainedPauseIsRetriedOnceBeforeThePlayBuildLoadsShards() {
        val state = BuiltInShardsPage.State(app.getSharedPreferences("test-builtin", Context.MODE_PRIVATE))
        val prefs = app.getSharedPreferences("test-sentinel", Context.MODE_PRIVATE)
        fun sentinel() = ShardSentinel(prefs, { state.set(it, false) },
            { 0L }, { 0L }, { null }, { 1 }, { null }, { null }, { 0L })
        prefs.edit().putString("off.photos", "start").putString("off.intercom", "native_crash").commit()
        assertEquals(setOf("photos"), state.enabledIds(sentinel()))
        assertNull(sentinel().offBecause("photos"))
        assertEquals("native_crash", sentinel().offBecause("intercom"))
        state.set("photos", false)
        prefs.edit().putString("off.photos", "start").commit()
        assertTrue(state.enabledIds(sentinel()).isEmpty())
    }

    private val intercom = BuiltInShards.named("intercom")!!
    private fun sentinel(state: BuiltInShardsPage.State) = ShardSentinel(app.getSharedPreferences("test-sentinel-agreed", Context.MODE_PRIVATE),
        { state.set(it, false) }, { 0L }, { 0L }, { null }, { 1 }, { null }, { null }, { 0L })

    /** 1.2.0's Intercom had no camera. Turned on there, this version's gets it only after a yes, whatever Android allows. */
    @Test fun anUpdateThatWantsMoreWaitsForTheOwner() {
        val prefs = app.getSharedPreferences("test-builtin-agreed", Context.MODE_PRIVATE)
        val own = app.getSharedPreferences("test-intercom-own", Context.MODE_PRIVATE)
        fun state() = BuiltInShardsPage.State(prefs) { own }
        prefs.edit().putBoolean("intercom", true).putBoolean("photos", true).commit() // all that 1.2.0 wrote
        fun pane(): Boolean {
            val b = intercom
            return RunningShard(b.id, b.make(), javaClass.classLoader!!, null, b.name, b.uses) { state().agreed(b, it) }.may("camera")
        }
        assertEquals(setOf("intercom", "photos"), state().enabledIds(sentinel(state())))
        assertEquals(listOf("camera"), state().waiting(intercom))
        assertEquals("the rest is as it was", listOf(true, true, true, false), intercom.uses.map { state().agreed(intercom, it) })
        assertEquals(emptyList<String>(), state().waiting(BuiltInShards.named("photos")!!))
        assertFalse(pane())

        own.edit().putBoolean("camera", true).commit()
        assertTrue("its own switch is a yes", pane())
        own.edit().putBoolean("camera", false).commit()
        assertFalse("and off is a no again", pane())

        var restarts = 0
        fun group() = BuiltInShardsPage(state(), { sentinel(state()) }) { restarts++ }.section().items.filterIsInstance<SettingsItem.Group>().single { it.title.startsWith("Intercom") }
        val ask = group().items.filterIsInstance<SettingsItem.Action>().single()
        assertEquals("This version can also use: Camera", ask.title)
        assertEquals("Let Intercom use: Camera?", ask.confirm!!.title)
        assertEquals("it runs already", "Glassworks restarts to apply this.", ask.confirm!!.detail)
        ask.run { assertNull(it) }
        assertEquals(1, restarts)
        assertTrue(pane())
        assertTrue("said once", group().items.none { it is SettingsItem.Action })
    }

    /** Turning one on shows all it uses. The crash sentinel turns shards off and on by itself: that's no yes. */
    @Test fun onlyTheOwnerAgrees() {
        val prefs = app.getSharedPreferences("test-builtin-owner", Context.MODE_PRIVATE)
        val state = BuiltInShardsPage.State(prefs)
        prefs.edit().putBoolean("intercom", true).commit()
        state.enabledIds(sentinel(state))
        state.set("intercom", false)
        state.set("intercom", true)
        assertEquals(listOf("camera"), state.waiting(intercom))
        state.turn(intercom, false)
        assertEquals(listOf("camera"), state.waiting(intercom))
        state.turn(intercom, true)
        assertEquals(emptyList<String>(), state.waiting(intercom))
        val later = BuiltInShards.BuiltIn("intercom", "Intercom", "9.0.0", intercom.uses + "location", intercom.packagePrefix, emptyList(), make = intercom.make)
        assertEquals("what a later version wants", listOf("location"), state.waiting(later))
        state.forget("intercom")
        assertFalse(state.on("intercom"))
        assertTrue("a reset leaves nothing", prefs.all.isEmpty())
    }

    /** "Camera on calls" said that Glassworks may not use the camera, and went on saying it once Android allowed that. */
    @Test fun aShardsSwitchLooksAgainOnceAndroidAllowsTheCamera() {
        val heard = ArrayList<String>()
        val shard = object : dev.glassworks.shard.Shard {
            override fun start(context: dev.glassworks.shard.ShardContext) {}
            override fun onEvent(event: dev.glassworks.shard.ShardEvent) { if (event is dev.glassworks.shard.ShardEvent.SettingChanged) heard += event.key }
            override fun stop() {}
        }
        fun pane(switches: Map<String, String>): ShardPane {
            val identity = dev.glassworks.esphome.DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "test", "Example", "Test", 0)
            return ShardPane(
                RunningShard("intercom", shard, javaClass.classLoader!!, null, "Intercom", intercom.uses, switches = switches), ShardCatalog.resources(intercom.id, intercom.words),
                app.getSharedPreferences("test-switch", Context.MODE_PRIVATE), java.io.File(app.filesDir, "test-switch"),
                ShardSecrets("intercom", app.getSharedPreferences("test-switch-secrets", Context.MODE_PRIVATE), dev.glassworks.secrets.SecretStore { error("none") }),
                ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}),
            )
        }
        for ((switches, says) in listOf(intercom.switches to listOf("camera"), emptyMap<String, String>() to emptyList())) {
            heard.clear()
            val p = pane(switches)
            p.permissionGranted()
            assertEquals("not before it runs", emptyList<String>(), heard)
            p.start()
            org.robolectric.Shadows.shadowOf(app.mainLooper).idle()
            p.permissionGranted()
            assertEquals(says, heard)
            p.stop()
        }
    }

    /** Its own switch is the one the shard has: a renamed key would leave the camera off for good. */
    @Test fun theSwitchesAreTheShardsOwn() {
        val source = RepoFiles.file("shards/intercom/src/main/kotlin/dev/glassworks/shard/intercom/IntercomShard.kt").readText()
        for (b in BuiltInShards.ALL) for ((use, key) in b.switches) {
            assertTrue(use in b.uses)
            assertTrue("$use: $key", "const val CAMERA = \"$key\"" in source && "shard.prefs.getBoolean(CAMERA, false)" in source)
        }
    }

    @Test fun `with the page open, a status line's row comes with its first line and goes when the shard stops`() {
        val state = BuiltInShardsPage.State(app.getSharedPreferences("test-builtin-status", Context.MODE_PRIVATE)).apply { set("intercom", true) }
        val sentinel = ShardSentinel(app.getSharedPreferences("test-sentinel-status", Context.MODE_PRIVATE), { state.set(it, false) },
            { 0L }, { 0L }, { null }, { 1 }, { null }, { null }, { 0L })
        ShardStatusRows.followTheLine("intercom") { status -> BuiltInShardsPage(state, { sentinel }, status) {}.section() }
    }

    @Test fun `the page lists each built-in shard, off until it's turned on, and turning one on asks and restarts`() {
        val prefs = app.getSharedPreferences("test-builtin", Context.MODE_PRIVATE)
        val state = BuiltInShardsPage.State(prefs)
        var restarts = 0
        val sentinel = ShardSentinel(app.getSharedPreferences("test-sentinel", Context.MODE_PRIVATE), { state.set(it, false) },
            { 0L }, { 0L }, { null }, { 1 }, { null }, { null }, { 0L })
        fun section() = BuiltInShardsPage(state, { sentinel }) { restarts++ }.section()
        val groups = section().items.filterIsInstance<SettingsItem.Group>()
        assertEquals(listOf("Photos 1.2.1", "Intercom 1.2.0", "Gestures 1.0.1", "Now Playing 1.0.1", "MCP Server 1.1.1"), groups.map { it.title })
        for (g in groups) assertTrue("${g.title} says what it does", g.items.filterIsInstance<SettingsItem.Note>().first().text().isNotBlank())
        val photos = groups.first()
        assertEquals("From Glassworks · built into this app",
            photos.items.filterIsInstance<SettingsItem.Info>().first().detail())
        val on = photos.items.filterIsInstance<SettingsItem.Switch>().single()
        assertTrue(on.restartsApp)
        assertFalse(on.value())
        assertEquals("Turn on Photos?", on.confirm(true)!!.title)
        var restoreAnswer: String? = "not answered"
        dev.glassworks.manage.ManageBackup.whileRestoring { SettingsChange.change(on, "on") { restoreAnswer = it } }
        assertNull(restoreAnswer)
        assertEquals("no immediate restart while restoring a backup", 0, restarts)
        assertTrue(state.on("photos"))
        var answer: String? = "not answered"
        SettingsChange.change(on, "off") { answer = it }
        assertNull(answer)
        assertFalse(state.on("photos"))
        assertEquals(1, restarts)
        SettingsChange.change(on, "on") { answer = it }
        assertNull(answer)
        assertTrue(state.on("photos"))
        assertFalse(state.on("intercom"))
        assertEquals(2, restarts)
        assertTrue(section().items.filterIsInstance<SettingsItem.Group>().first().items.filterIsInstance<SettingsItem.Switch>().single().value())
    }

    @Test fun `a shard that's on leads to its settings`() {
        val b = BuiltInShards.ALL.first()
        val state = BuiltInShardsPage.State(app.getSharedPreferences("test-builtin-link", Context.MODE_PRIVATE))
        val sentinel = ShardSentinel(app.getSharedPreferences("test-sentinel-link", Context.MODE_PRIVATE), { state.set(it, false) },
            { 0L }, { 0L }, { null }, { 1 }, { null }, { null }, { 0L })
        fun links() = BuiltInShardsPage(state, { sentinel }, configurable = { it == b.id }) {}.section().items.filterIsInstance<SettingsItem.Group>()
            .flatMap { it.items }.filterIsInstance<SettingsItem.Link>().map { it.title to it.section }
        state.set(b.id, false)
        assertEquals(emptyList<Pair<String, String?>>(), links())
        state.set(b.id, true)
        assertEquals(listOf("Configure ${b.name}" to "shard_${b.id}"), links())
    }

    @Test fun factoryResetClearsTheShardSentinel() {
        val runtime = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(dev.glassworks.Glassworks::class.java),
        ) { _, _, _ -> error("unexpected") } as dev.glassworks.Glassworks
        val extensions = dev.glassworks.panelExtensions(runtime)!!
        ShardFiles.open(app, "glassworks_builtin_shards").edit().putBoolean("photos", true).commit()
        val sentinelPrefs = ShardFiles.open(app, "glassworks_shard_sentinel")
        sentinelPrefs.edit().putString("paused", "start").putString("off.photos", "native_crash").commit()

        assertTrue(extensions.clear(app))
        assertTrue("sentinel prefs cleared", sentinelPrefs.all.isEmpty())
        val section = extensions.page(app) {}
        assertTrue("no stale pause banner after reset", section.items.none { it is SettingsItem.Status })
        val photos = section.items.filterIsInstance<SettingsItem.Group>().first { it.title.startsWith("Photos") }
        val on = photos.items.filterIsInstance<SettingsItem.Switch>().single()
        assertEquals(dev.glassworks.i18n.Catalog("settings")("settings.shards.offHint"), on.detail)
    }
}
