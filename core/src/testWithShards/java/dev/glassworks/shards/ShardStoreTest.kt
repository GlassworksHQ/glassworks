/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardPanel
import dev.glassworks.shard.format.ShardRefusal
import dev.glassworks.shard.format.ShardSigningKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** The shard store: verify, then extract the same copy; pinned keys; updates kept until they start; removal. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val work = Files.createTempDirectory("shard-store").toFile()
    private val root = File(work, "shards")
    private val deleted = ArrayList<String>()
    private val panel = ShardPanel(apiVersion = 1, sdkInt = 34, abi = "arm64-v8a")
    private fun store(p: ShardPanel = panel) =
        ShardStore(root, app.getSharedPreferences("shards-test", Context.MODE_PRIVATE), p, { deleted += it; prefsGo }) { it in loaded }
    private var prefsGo = true
    private val loaded = HashSet<String>()

    private fun gwp(version: String, key: ShardSigningKey = KEY, abis: List<String> = emptyList(), minSdk: Int = 26, apiVersion: Int = 1, uses: List<String> = emptyList()): File {
        val src = File(work, "src-$version-${System.nanoTime()}").apply { mkdirs() }
        fun file(path: String, text: String) = File(src, path).apply { parentFile.mkdirs(); writeText(text) }
        val files = linkedMapOf(
            "classes.dex" to file("classes.dex", "dex\n035\u0000 hello $version"),
            "icon.svg" to file("icon.svg", "<svg/>"),
            "words/en.json" to file("words/en.json", """{ "hello.title": "Hello" }"""),
        )
        for (abi in abis) files["lib/$abi/libhello.so"] = file("lib/$abi/libhello.so", "ELF $abi")
        val m = ShardManifest("hello", "Hello", version, "Example", "com.example.Hello", apiVersion, minSdk, abis, uses)
        return File(work, "hello-$version-${System.nanoTime()}.gwp").also { ShardPackageWriter.write(it, m, files, key) }
    }

    private fun refused(kind: ShardRefusal.Kind, block: () -> Unit) {
        try {
            block()
            fail("not refused")
        } catch (e: ShardRefusal) {
            assertEquals(e.message, kind, e.kind)
        }
    }

    @Test fun `an install is verified, extracted, read-only where Android needs it, and off`() {
        val s = store()
        val installed = s.install(gwp("1.0.0").inputStream())
        assertEquals("1.0.0", installed.manifest.version)
        assertFalse(installed.enabled)
        assertEquals(setOf("hello"), s.ids())
        assertEquals(emptySet<String>(), s.enabledIds())
        assertTrue(File(installed.dir, "words/en.json").isFile)
        assertFalse("dex is read-only", File(installed.dir, "classes.dex").canWrite())
        assertEquals(KEY.publicKey, installed.publisher)
        // Nothing left of the incoming copy.
        assertEquals(emptyList<String>(), File(root, ".incoming").list().orEmpty().toList())
        s.setEnabled("hello", true)
        assertEquals(setOf("hello"), s.enabledIds())
    }

    @Test fun `a tampered package installs nothing`() {
        val good = gwp("1.0.0")
        val bad = File(work, "bad.gwp")
        ZipFile(good).use { z ->
            ZipOutputStream(bad.outputStream()).use { out ->
                for (e in z.entries()) {
                    out.putNextEntry(ZipEntry(e.name))
                    val b = z.getInputStream(e).readBytes()
                    if (e.name == "classes.dex") b[3] = (b[3] + 1).toByte()
                    out.write(b)
                    out.closeEntry()
                }
            }
        }
        val s = store()
        refused(ShardRefusal.Kind.SIGNATURE) { s.install(bad.inputStream()) }
        assertEquals(emptySet<String>(), s.ids())
        assertFalse(File(root, "hello").exists() && File(root, "hello").list().orEmpty().isNotEmpty())
    }

    @Test fun `an update must come from the key of the first install, and be newer`() {
        val s = store()
        s.install(gwp("1.0.0").inputStream())
        refused(ShardRefusal.Kind.WRONG_KEY) { s.install(gwp("1.1.0", key = OTHER).inputStream()) }
        refused(ShardRefusal.Kind.NOT_NEWER) { s.install(gwp("1.0.0").inputStream()) }
        refused(ShardRefusal.Kind.NOT_NEWER) { s.install(gwp("0.9.0").inputStream()) }
        assertEquals("1.0.0", s.installed("hello")!!.manifest.version)
    }

    @Test fun anUpdateThatReplacesAMissingManifestKeepsTheSwitchAndPinnedKey() {
        val s = store()
        val first = s.install(gwp("1.0.0").inputStream())
        assertTrue(s.setEnabled("hello", true))
        assertTrue(File(first.dir, ShardPackage.MANIFEST).delete())
        assertNull(s.installed("hello"))
        refused(ShardRefusal.Kind.WRONG_KEY) { s.install(gwp("1.1.0", key = OTHER).inputStream()) }
        assertTrue(s.install(gwp("1.1.0").inputStream()).enabled)
    }

    @Test fun `an update keeps the version that ran until it starts, and can go back to it`() {
        val s = store()
        s.install(gwp("1.0.0").inputStream())
        s.setEnabled("hello", true)
        s.markStarted("hello")
        val v1 = s.installed("hello")!!.dir
        val v2 = s.install(gwp("1.1.0").inputStream())
        assertTrue("an update keeps it on", v2.enabled)
        assertTrue("1.0.0 is kept", v1.isDirectory)
        // 1.1.0 never started: back to 1.0.0, and 1.1.0's files go.
        assertTrue(s.rollBack("hello"))
        assertEquals("1.0.0", s.installed("hello")!!.manifest.version)
        assertFalse(v2.dir.exists())
        assertFalse("nothing further back", s.rollBack("hello"))

        // An update that starts drops the one before it.
        val v3 = s.install(gwp("1.2.0").inputStream())
        s.markStarted("hello")
        assertFalse(v1.exists())
        assertFalse(s.rollBack("hello"))
        assertEquals("1.2.0", s.installed("hello")!!.manifest.version)
        assertTrue(v3.dir.isDirectory)
    }

    /** Prefs whose next commit fails as Android's can: the change lands in memory, the call returns false. */
    private class FailingPrefs(private val real: android.content.SharedPreferences) : android.content.SharedPreferences by real {
        var failNext = false
        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor by real.edit() {
            private val inner = real.edit()
            override fun putString(k: String?, v: String?) = apply { inner.putString(k, v) }
            override fun putStringSet(k: String?, v: MutableSet<String>?) = apply { inner.putStringSet(k, v) }
            override fun putBoolean(k: String?, v: Boolean) = apply { inner.putBoolean(k, v) }
            override fun remove(k: String?) = apply { inner.remove(k) }
            override fun commit(): Boolean {
                inner.commit()
                return if (failNext) { failNext = false; false } else true
            }
        }
    }

    @Test fun `a commit that fails keeps the version that ran, in the state and on disk`() {
        val prefs = FailingPrefs(app.getSharedPreferences("shards-failing", Context.MODE_PRIVATE))
        val s = ShardStore(root, prefs, panel, { true })
        s.install(gwp("1.0.0").inputStream())
        s.markStarted("hello")
        val v1 = s.installed("hello")!!.dir
        prefs.failNext = true
        try {
            s.install(gwp("1.1.0").inputStream())
            fail("installed with a failed commit")
        } catch (_: java.io.IOException) {
        }
        assertEquals("1.0.0", s.installed("hello")!!.manifest.version)
        assertTrue(v1.isDirectory)

        // An update that starts, but whose start can't be recorded, keeps the version before it for the next try.
        s.install(gwp("1.1.0").inputStream())
        prefs.failNext = true
        s.markStarted("hello")
        assertTrue("1.0.0 still kept", v1.isDirectory)
        assertTrue(s.rollBack("hello"))
        assertEquals("1.0.0", s.installed("hello")!!.manifest.version)
    }

    @Test fun `what this panel can't run is refused`() {
        refused(ShardRefusal.Kind.ABI) { store().install(gwp("1.0.0", abis = listOf("armeabi-v7a")).inputStream()) }
        refused(ShardRefusal.Kind.API_VERSION) { store(ShardPanel(1, 34, "arm64-v8a")).install(gwp("1.0.0", apiVersion = 2).inputStream()) }
        // The legacy Android 6-7 build runs no shards.
        refused(ShardRefusal.Kind.ANDROID_VERSION) { store(ShardPanel(1, 23, "arm64-v8a")).install(gwp("1.0.0").inputStream()) }
        val native = store().install(gwp("1.0.0", abis = listOf("arm64-v8a")).inputStream())
        assertTrue(File(native.dir, "lib/arm64-v8a/libhello.so").isFile)
    }

    @Test fun `remove deletes the files, the preferences and the pinned key`() {
        val s = store()
        val dir = s.install(gwp("1.0.0").inputStream()).dir
        assertEquals("a first install starts with no settings or secrets left from before", listOf("hello"), deleted)
        s.install(gwp("1.1.0").inputStream())
        assertEquals("an update keeps them", listOf("hello"), deleted)
        s.remove("hello")
        assertNull(s.installed("hello"))
        assertEquals(emptySet<String>(), s.ids())
        assertFalse(dir.exists())
        assertEquals(listOf("hello", "hello"), deleted)
        // The key went too: another publisher's "hello" installs now.
        assertNotNull(s.install(gwp("0.1.0", key = OTHER).inputStream()))
        assertEquals(OTHER.publicKey, s.installed("hello")!!.publisher)
    }

    @Test fun `a package past the size cap is refused while it's copied`() {
        val huge = object : java.io.InputStream() {
            var left = dev.glassworks.shard.format.ShardPackage.MAX_ZIP + 1
            override fun read(): Int = if (left-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                val n = minOf(len.toLong(), left).toInt(); left -= n; java.util.Arrays.fill(b, off, off + n, 0); return n
            }
        }
        refused(ShardRefusal.Kind.TOO_LARGE) { store().install(huge) }
        assertEquals(emptyList<String>(), File(root, ".incoming").list().orEmpty().toList())
    }

    @Test fun `stage verifies a copy and installs nothing, and install takes that same copy`() {
        val s = store()
        val file = gwp("1.0.0", uses = listOf("network"))
        val staged = s.stage(file.inputStream())
        assertEquals("hello", staged.manifest.id)
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }, staged.sha256)
        assertNull(staged.current)
        assertEquals(listOf("network"), staged.newUses)
        assertEquals("nothing installed yet", emptySet<String>(), s.ids())
        assertEquals(1, File(root, ".incoming").list()!!.size)
        // The file it came from changes after the check: the store installs its own copy, never the source.
        file.writeBytes(byteArrayOf(1, 2, 3))
        val installed = s.install(staged, link = "https://example.com/hello.gwp")
        assertEquals("1.0.0", installed.manifest.version)
        assertEquals("https://example.com/hello.gwp", s.link("hello"))
        assertEquals(emptyList<String>(), File(root, ".incoming").list().orEmpty().toList())
    }

    @Test fun `an update staged says what it uses that the installed one doesn't, and keeps the link`() {
        val s = store()
        s.install(s.stage(gwp("1.0.0", uses = listOf("network")).inputStream()), link = "https://example.com/a.gwp")
        val up = s.stage(gwp("1.1.0", uses = listOf("network", "camera")).inputStream())
        assertEquals("1.0.0", up.current!!.manifest.version)
        assertEquals(listOf("camera"), up.newUses)
        s.install(up)
        assertEquals("an update with no link keeps the one it had", "https://example.com/a.gwp", s.link("hello"))
        s.remove("hello")
        assertNull(s.link("hello"))
    }

    @Test fun `a staged package another install overtook is checked again`() {
        val s = store()
        val first = s.stage(gwp("1.0.0").inputStream())
        val second = s.stage(gwp("1.0.0").inputStream())
        s.install(first)
        refused(ShardRefusal.Kind.NOT_NEWER) { s.install(second) }
        assertEquals(emptyList<String>(), File(root, ".incoming").list().orEmpty().toList())
    }

    @Test fun `a refused stage and a discard leave nothing`() {
        val s = store()
        s.install(gwp("1.0.0").inputStream())
        refused(ShardRefusal.Kind.WRONG_KEY) { s.stage(gwp("1.1.0", key = OTHER).inputStream()) }
        s.discard(s.stage(gwp("1.2.0").inputStream()))
        assertEquals(emptyList<String>(), File(root, ".incoming").list().orEmpty().toList())
    }

    @Test fun `a shard removed while it runs is hidden at once and listed for the next start`() {
        val s = store()
        s.install(gwp("1.0.0").inputStream())
        assertFalse("not installed: nothing saved", s.setEnabled("other", true))
        assertTrue(s.setEnabled("hello", true))
        assertTrue(s.removeAtNextStart("hello"))
        assertEquals("gone from the list", emptySet<String>(), s.ids())
        assertEquals("and off", emptySet<String>(), s.enabledIds())
        assertEquals(setOf("hello"), s.removing())
        assertTrue("its files stay until then", File(root, "hello").isDirectory)
        s.remove("hello")
        assertEquals(emptySet<String>(), s.removing())
        assertFalse(File(root, "hello").exists())
    }

    @Test fun `a copy an install screen left behind goes with the next stage`() {
        val s = store()
        val left = s.stage(gwp("1.0.0").inputStream())
        val old = File(root, ".incoming").listFiles()!!.single()
        assertTrue(old.setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000L))
        s.discard(s.stage(gwp("1.0.1").inputStream()))
        assertFalse("an hour old: dropped", old.exists())
        assertEquals(emptyList<String>(), File(root, ".incoming").list().orEmpty().toList())
        assertEquals("hello", left.manifest.id)
    }

    @Test fun `a switch or a removal mark whose commit fails leaves nothing in memory for a later commit`() {
        val prefs = FailingPrefs(app.getSharedPreferences("shards-failing-2", Context.MODE_PRIVATE))
        val s = ShardStore(root, prefs, panel, { true })
        s.install(gwp("1.0.0").inputStream())
        prefs.failNext = true
        assertFalse(s.setEnabled("hello", true))
        assertEquals("rolled back", emptySet<String>(), s.enabledIds())
        prefs.failNext = true
        assertFalse(s.removeAtNextStart("hello"))
        assertEquals(setOf("hello"), s.ids())
        assertEquals(emptySet<String>(), s.removing())
        // A later commit that works writes nothing of the failed ones.
        s.markStarted("hello")
        assertEquals(emptySet<String>(), s.enabledIds())
        assertEquals(emptySet<String>(), s.removing())
    }

    @Test fun `a removal whose files won't go keeps the shard on record, off and marked for the next start`() {
        val s = store()
        s.install(gwp("1.0.0").inputStream())
        s.setEnabled("hello", true)
        prefsGo = false
        var told = 0
        s.onChanged = { told++ }
        assertFalse(s.remove("hello"))
        assertEquals("it's hidden from now on, so whoever lists it hears", 1, told)
        assertEquals("not forgotten while its secrets may be left", setOf("hello"), s.removing())
        assertEquals(emptySet<String>(), s.enabledIds())
        prefsGo = true
        assertTrue("the next try finishes it", s.remove("hello"))
        assertEquals(emptySet<String>(), s.removing())
    }

    @Test fun `a reinstall waits while the old code is loaded, else finishes the removal first`() {
        val s = store()
        s.install(gwp("1.0.0").inputStream())
        assertTrue(s.removeAtNextStart("hello"))
        loaded += "hello"
        try {
            s.stage(gwp("1.0.0").inputStream())
            fail("staged while the old code is loaded")
        } catch (e: ShardStore.RemovalPending) {
            assertEquals("hello", e.id)
        }
        assertEquals(setOf("hello"), s.removing())
        loaded.clear()
        deleted.clear()
        // Same version, other key: a fresh install, not an update of what was being removed.
        val installed = s.install(gwp("1.0.0", key = OTHER).inputStream())
        assertEquals(OTHER.publicKey, installed.publisher)
        assertEquals(emptySet<String>(), s.removing())
        assertFalse("off, as a new install", installed.enabled)
        assertTrue("the old one's settings and secrets went first", "hello" in deleted)
    }

    @Test fun `install extracts outside the store lock so readers never block`() {
        val inExtract = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val s = ShardStore(
            root, app.getSharedPreferences("shards-lock-test", Context.MODE_PRIVATE), panel, { true },
        ).apply {
            extract = { pkg, copy, part ->
                inExtract.countDown()
                assertTrue("test timed out waiting to release extract", release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                pkg.extract(copy, part)
            }
        }
        val staged = s.stage(gwp("1.0.0").inputStream())
        val err = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val installer = Thread { runCatching { s.install(staged) }.onFailure(err::set) }.apply { start() }
        try {
            assertTrue("reached extract", inExtract.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val readDone = java.util.concurrent.CountDownLatch(1)
            val reader = Thread {
                s.ids()
                s.installed("hello")
                readDone.countDown()
            }.apply { start() }
            assertTrue("readers must not block while install extracts", readDone.await(2, java.util.concurrent.TimeUnit.SECONDS))
            reader.join(2_000)
        } finally {
            release.countDown()
        }
        installer.join(5_000)
        assertNull(err.get())
        assertEquals("1.0.0", s.installed("hello")!!.manifest.version)
    }

    @Test fun `a crash during remove of a disabled shard still leaves it marked for removal`() {
        var crashOnce = false
        val s = ShardStore(root, app.getSharedPreferences("shards-remove-crash", Context.MODE_PRIVATE), panel, {
            if (crashOnce) {
                crashOnce = false
                throw IllegalStateException("simulated power cut after deleting files")
            }
            true
        })
        val installed = s.install(gwp("1.0.0").inputStream())
        assertFalse(installed.enabled)
        crashOnce = true
        try {
            s.remove("hello")
            fail("expected simulated crash")
        } catch (_: IllegalStateException) {
        }
        assertFalse("files already deleted", installed.dir.exists())
        assertEquals("hidden from ids", emptySet<String>(), s.ids())
        assertEquals("still marked for removal so next start unpins key", setOf("hello"), s.removing())
        assertTrue("next start finishes removal", s.remove("hello"))
        assertEquals(emptySet<String>(), s.removing())
        // Key was unpinned: another publisher can install now.
        assertNotNull(s.install(gwp("0.1.0", key = OTHER).inputStream()))
    }

    @Test fun `sweepOrphans removes unreferenced directories without touching current, previous, or data`() {
        val s = store()
        val v1 = s.install(gwp("1.0.0").inputStream()).dir
        s.markStarted("hello")
        val v2 = s.install(gwp("1.1.0").inputStream()).dir
        val shardDir = File(root, "hello")
        val dataFile = File(shardDir, "data/state.json").apply { parentFile.mkdirs(); writeText("{}") }
        val orphanPart = File(shardDir, "1.2.0-deadbe.part").apply { mkdirs(); File(this, "x").writeText("1") }
        val orphanDir = File(shardDir, "1.2.0-deadbe").apply { mkdirs(); File(this, "x").writeText("1") }
        val incomingPart = File(root, ".incoming/hello-1.2.0-beef01.part").apply { mkdirs(); File(this, "x").writeText("1") }
        s.sweepOrphans()
        assertTrue("current version kept", v2.isDirectory)
        assertTrue("previous version kept", v1.isDirectory)
        assertTrue("shard data kept", dataFile.isFile)
        assertFalse("orphan .part removed", orphanPart.exists())
        assertFalse("orphan folder removed", orphanDir.exists())
        assertFalse("incoming .part removed", incomingPart.exists())
    }

    @Test fun `a sweep while an update extracts leaves that update alone`() {
        val s = store()
        s.install(gwp("1.0.0").inputStream())
        val stale = File(root, ".incoming/1.0.5-beef01.part").apply { mkdirs() }
        s.extract = { pkg, copy, part -> pkg.extract(copy, part); s.sweepOrphans() }
        assertEquals("1.1.0", s.install(gwp("1.1.0").inputStream()).manifest.version)
        assertFalse("what nobody writes to goes", stale.exists())
    }

    @Test fun `two installs at once leave one whole version and nothing else`() {
        val s = store()
        val both = java.util.concurrent.CyclicBarrier(2)
        s.extract = { pkg, copy, part -> both.await(10, java.util.concurrent.TimeUnit.SECONDS); pkg.extract(copy, part); s.sweepOrphans() }
        val staged = listOf("1.0.0", "1.1.0").map { s.stage(gwp(it).inputStream()) }
        val failed = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        staged.map { Thread { runCatching { s.install(it) }.onFailure(failed::add) }.apply { start() } }.forEach { it.join(20_000) }
        assertTrue("only the older one may come too late: $failed", failed.all { (it as? ShardRefusal)?.kind == ShardRefusal.Kind.NOT_NEWER })
        val now = s.installed("hello")!!
        assertEquals("1.1.0", now.manifest.version)
        assertTrue(File(now.dir, "classes.dex").isFile)
        s.sweepOrphans()
        assertEquals(setOf(now.dir.name), File(root, "hello").list()!!.toSet())
        assertEquals(emptyList<String>(), File(root, ".incoming").list()!!.toList())
    }

    /** Android 6 and 7 keep a shard's code compiled there: without it they compile it again at every start. */
    @Test fun `a sweep keeps the compiled code beside the versions`() {
        val s = store()
        s.install(gwp("1.0.0").inputStream())
        val oat = File(root, "hello/oat/classes.dex").apply { parentFile.mkdirs(); writeText("odex") }
        s.sweepOrphans()
        assertTrue(oat.isFile)
    }

    @Test fun `a first install that was cut off goes, and a shard whose record can't be read stays`() {
        val s = store()
        val installed = s.install(gwp("1.0.0").inputStream())
        assertEquals("nothing but the version", listOf(installed.dir.name), File(root, "hello").list()!!.toList())
        // As a power cut leaves it: the files are in place, and nothing says so yet.
        val cutOff = File(root, "other/1.0.0-beef01").apply { mkdirs(); File(this, "classes.dex").writeText("x") }
        File(root, "other/.unrecorded").createNewFile()
        // The same shards' folder at a start that reads no record at all.
        val blank = ShardStore(root, app.getSharedPreferences("shards-unread", Context.MODE_PRIVATE), panel, { true })
        blank.sweepOrphans()
        assertFalse("the one that never was", cutOff.parentFile!!.exists())
        assertTrue("the healthy one", File(installed.dir, "classes.dex").isFile)
        assertEquals("1.0.0", store().installed("hello")!!.manifest.version)
    }

    private companion object {
        val KEY: ShardSigningKey by lazy { ShardSigningKey.generate() }
        val OTHER: ShardSigningKey by lazy { ShardSigningKey.generate() }
    }
}
