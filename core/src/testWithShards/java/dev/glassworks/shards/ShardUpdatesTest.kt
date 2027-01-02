/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardPanel
import dev.glassworks.shard.format.ShardSigningKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Update checks for shards installed from a link: in the background, at most hourly, conditional, and quiet when they fail. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardUpdatesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val work = Files.createTempDirectory("shard-updates").toFile()
    private val store = ShardStore(File(work, "shards"), app.getSharedPreferences("store-test", Context.MODE_PRIVATE), ShardPanel(1, 34, "arm64-v8a"), { true })
    private var now = 1_700_000_000_000L
    private val asked = ArrayList<Pair<String?, String?>>()
    private var answer: () -> ShardLinks.Fetched = { throw IOException("offline") }
    private val queued = ArrayList<() -> Unit>()
    private val updates = ShardUpdates(store, { _, etag, modified -> asked += etag to modified; answer() },
        { app.getSharedPreferences("updates-test", Context.MODE_PRIVATE) }, background = { queued += it }, now = { now }, freeSpace = { free })
    private var free = Long.MAX_VALUE

    private fun gwp(version: String, key: ShardSigningKey = KEY): ByteArray {
        val dex = File(work, "classes-$version.dex").apply { writeText("dex\n035\u0000 $version") }
        val m = ShardManifest("hello", "Hello", version, "Example", "com.example.Hello", 1, 26, emptyList(), emptyList())
        return File(work, "hello-$version-${System.nanoTime()}.gwp").also { ShardPackageWriter.write(it, m, linkedMapOf("classes.dex" to dex, "icon.svg" to File(work, "icon.svg").apply { writeText("<svg/>") }, "words/en.json" to File(work, "words/en.json").apply { parentFile.mkdirs(); writeText("{}") }), key) }.readBytes()
    }

    private fun runQueued() { val q = queued.toList(); queued.clear(); q.forEach { it() } }

    @Test fun `a shard installed from a file is never checked`() {
        store.install(gwp("1.0.0").inputStream())
        updates.check()
        assertEquals(emptyList<() -> Unit>(), queued)
    }

    @Test fun `a check runs in the background, finds a newer version, then waits an hour and asks conditionally`() {
        store.install(store.stage(gwp("1.0.0").inputStream()), link = "https://example.com/hello.gwp")
        answer = { ShardLinks.Fetched(gwp("1.1.0").inputStream(), "\"abc\"", "Sat, 12 Dec 2026 10:00:00 GMT") }
        updates.check()
        assertNull("nothing yet: it runs in the background", updates.available("hello"))
        runQueued()
        assertEquals("1.1.0", updates.available("hello"))
        assertEquals(listOf<Pair<String?, String?>>(null to null), asked)
        assertEquals("the copy it checked is gone", emptyList<String>(), File(work, "shards/.incoming").list().orEmpty().toList())

        now += ShardUpdates.INTERVAL_MS - 1
        updates.check()
        assertEquals("not within the hour", emptyList<() -> Unit>(), queued)
        now += 1
        answer = { ShardLinks.Fetched(null, "\"abc\"", "Sat, 12 Dec 2026 10:00:00 GMT") }
        updates.check(); runQueued()
        assertEquals("\"abc\"" to "Sat, 12 Dec 2026 10:00:00 GMT", asked.last())
        assertEquals("unchanged keeps the last result", "1.1.0", updates.available("hello"))
    }

    @Test fun `a failed check is quiet and keeps the last result, and another key offers nothing`() {
        store.install(store.stage(gwp("1.0.0").inputStream()), link = "https://example.com/hello.gwp")
        answer = { ShardLinks.Fetched(gwp("1.1.0").inputStream(), null, null) }
        updates.check(); runQueued()
        now += ShardUpdates.INTERVAL_MS
        answer = { throw IOException("offline") }
        updates.check(); runQueued()
        assertEquals("1.1.0", updates.available("hello"))

        now += ShardUpdates.INTERVAL_MS
        answer = { ShardLinks.Fetched(gwp("1.2.0", key = OTHER).inputStream(), null, null) }
        updates.check(); runQueued()
        assertNull(updates.available("hello"))
    }

    @Test fun `only https links with a host are taken`() {
        assertEquals("https://example.com/a.gwp", ShardLinks.checked("  https://example.com/a.gwp "))
        for (bad in listOf("http://example.com/a.gwp", "file:///sdcard/a.gwp", "https:///a.gwp", "https://user@example.com/a.gwp", "https://exa mple.com/a", "x".repeat(3000))) {
            assertNull(bad, ShardLinks.checked(bad))
        }
    }

    @Test fun `without room for a package a check downloads nothing`() {
        store.install(store.stage(gwp("1.0.0").inputStream()), link = "https://example.com/hello.gwp")
        answer = { error("no fetch without room") }
        free = 1024
        updates.check(); runQueued()
        assertEquals(emptyList<Pair<String?, String?>>(), asked)
        assertNull(updates.available("hello"))
    }

    @Test fun `what a check found stays with its link`() {
        store.install(store.stage(gwp("1.0.0").inputStream()), link = "https://example.com/a.gwp")
        answer = { ShardLinks.Fetched(gwp("1.1.0").inputStream(), "\"a1\"", null) }
        updates.check(); runQueued()
        assertEquals("1.1.0", updates.available("hello"))
        // Removed, and installed again from another link: no old result, no old ETag for the new source.
        store.remove("hello")
        store.install(store.stage(gwp("1.0.0").inputStream()), link = "https://example.org/b.gwp")
        assertNull(updates.available("hello"))
        now += ShardUpdates.INTERVAL_MS
        answer = { ShardLinks.Fetched(null, null, null) }
        updates.check(); runQueued()
        assertEquals(null to null, asked.last())
    }

    @Test fun `a clock behind the last check time still runs an update check`() {
        store.install(store.stage(gwp("1.0.0").inputStream()), link = "https://example.com/hello.gwp")
        answer = { ShardLinks.Fetched(gwp("1.1.0").inputStream(), null, null) }
        updates.check(); runQueued()
        assertEquals(1, asked.size)
        // Panel rebooted without RTC: wall clock starts years earlier than the saved check timestamp.
        now = 100_000L
        updates.check()
        assertEquals("must not stall when clock is behind last check", 1, queued.size)
        runQueued()
        assertEquals(2, asked.size)
    }

    private companion object {
        val KEY: ShardSigningKey by lazy { ShardSigningKey.generate() }
        val OTHER: ShardSigningKey by lazy { ShardSigningKey.generate() }
    }
}
