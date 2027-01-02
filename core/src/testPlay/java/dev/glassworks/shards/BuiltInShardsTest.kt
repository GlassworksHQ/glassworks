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
        assertEquals(listOf("Photos 1.2.0", "Intercom 1.2.0", "Gestures 1.0.0", "Now Playing 1.0.0", "MCP Server 1.1.0"), groups.map { it.title })
        for (g in groups) assertTrue("${g.title} says what it does", g.items.filterIsInstance<SettingsItem.Note>().first().text().isNotBlank())
        val photos = groups.first()
        assertEquals("From Glassworks · built into this app",
            photos.items.filterIsInstance<SettingsItem.Info>().first().detail())
        val on = photos.items.filterIsInstance<SettingsItem.Switch>().single()
        assertFalse(on.value())
        assertEquals("Turn on Photos?", on.confirm(true)!!.title)
        var answer: String? = "not answered"
        SettingsChange.change(on, "on") { answer = it }
        assertNull(answer)
        assertTrue(state.on("photos"))
        assertFalse(state.on("intercom"))
        assertEquals(1, restarts)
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
}
