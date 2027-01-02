/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.Signature
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Every update goes through [ApkDownload], the wall panels' and Glassworks Pocket's: nothing but the release's own file, for
 * this app, newer and signed as it is, ever gets to be installed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ApkDownloadTest {
    private val app = RuntimeEnvironment.getApplication()
    private val dir = File(app.filesDir, "update")
    private val kept = File(dir, "pending.apk")
    private val part = File(dir, "download.part")
    private val apk = ByteArray(200_000) { (it * 31).toByte() }
    private val ours = byteArrayOf(1, 2, 3)

    /** GitHub, in memory: what each address sends, and how long it says that is. */
    private class GitHub : UpdateHttp("test") {
        val files = mutableMapOf<String, ByteArray>()
        val lengths = mutableMapOf<String, Int>()
        val streams = mutableMapOf<String, () -> InputStream>()
        val asked = mutableListOf<String>()
        var opened: () -> Unit = {}
        override fun open(url: String): HttpURLConnection {
            val name = url.substringAfterLast('/')
            asked += name
            opened()
            return object : HttpURLConnection(URL(url)) {
                override fun getResponseCode() = if (name in files || name in streams) 200 else 404
                override fun getContentLength() = lengths[name] ?: files[name]?.size ?: -1
                override fun getInputStream(): InputStream = streams[name]?.invoke() ?: files[name]?.inputStream() ?: throw IOException("404")
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        }
    }

    private val github = GitHub()
    private val downloads = ApkDownload(app, github, dir)

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    @Suppress("DEPRECATION")
    private fun info(version: String, signer: ByteArray) = PackageInfo().apply {
        packageName = app.packageName
        versionName = version
        versionCode = requireNotNull(AppVersion.parse(version)?.versionCode)
        signatures = arrayOf(Signature(signer))
    }

    /** What Android reads in the file, wherever it lies. */
    private fun inside(info: PackageInfo?) {
        for (name in listOf("download.part", "pending.apk")) shadowOf(app.packageManager).setPackageArchiveInfo(File(dir, name).path, info)
    }

    private fun offer(size: Long = apk.size.toLong(), digest: ByteArray? = sha(apk), version: String = "1.3.1") = UpdateOffer(
        requireNotNull(AppVersion.parse(version)), "generic-android-v$version", "", "",
        ReleaseAsset("app.apk", "https://github.com/o/r/releases/download/t/app.apk", size, digest), ReleaseAsset("app.apk.sha256", "https://github.com/o/r/releases/download/t/app.apk.sha256", 80),
    )

    private class Watch(val isOver: () -> Boolean = { false }) : ApkDownload.Progress {
        var complete = 0
        var verifying = 0
        override fun over() = isOver()
        override fun downloaded(fraction: Double) = assertTrue(fraction in 0.0..1.0)
        override fun complete() { complete++ }
        override fun verifying() { verifying++ }
    }

    private fun says(digest: ByteArray) { github.files["app.apk.sha256"] = "${Releases.hex(digest)}  app.apk\n".toByteArray() }

    private fun refused(got: ApkDownload.Result, why: ApkDownload.Why = ApkDownload.Why.RELEASE): String {
        assertTrue("$got", got is ApkDownload.Result.Refused)
        assertEquals(why, (got as ApkDownload.Result.Refused).why)
        assertFalse("nothing is left to install", kept.exists())
        return got.reason
    }

    @Before fun release() {
        github.files["app.apk"] = apk
        says(sha(apk))
        @Suppress("DEPRECATION")
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).apply { versionName = "1.3.0"; versionCode = 10300; signatures = arrayOf(Signature(ours)) }
        inside(info("1.3.1", ours))
    }

    @Test fun theReleasesOwnFileIsReady() {
        val watch = Watch()
        val got = downloads.get(offer(), watch) as ApkDownload.Result.Ready
        assertEquals(kept, got.apk)
        assertArrayEquals(apk, kept.readBytes())
        assertArrayEquals(sha(apk), got.sha256)
        assertEquals(1 to 1, watch.complete to watch.verifying)
        assertNull(downloads.recheck(kept, got.sha256, offer().version))
        // GitHub didn't always have a digest of its own.
        assertTrue(downloads.get(offer(digest = null), Watch()) is ApkDownload.Result.Ready)
    }

    @Test fun anotherFileThanTheReleaseSaysIsRefused() {
        github.files["app.apk"] = apk.copyOf().also { it[150_000] = (it[150_000] + 1).toByte() }
        assertTrue(refused(downloads.get(offer(), Watch())).startsWith("SHA-256 mismatch"))
    }

    @Test fun aSha256FileThatGitHubsOwnDigestContradictsIsRefused() {
        // Whoever swapped both files: they agree, and GitHub's digest of what was uploaded doesn't.
        val other = ByteArray(apk.size) { 9 }
        github.files["app.apk"] = other
        says(sha(other))
        assertTrue(refused(downloads.get(offer(), Watch())).contains("disagrees with GitHub's digest"))
        assertEquals("not even downloaded", listOf("app.apk.sha256"), github.asked)
        github.files["app.apk.sha256"] = "nonsense".toByteArray()
        assertEquals("malformed app.apk.sha256", refused(downloads.get(offer(), Watch())))
    }

    @Test fun aFileOfAnotherLengthIsRefused() {
        github.files["app.apk"] = apk.copyOf(1_000)
        assertTrue(refused(downloads.get(offer(), Watch())).startsWith("size 1000 differs"))
        github.lengths["app.apk"] = apk.size // it says the right length, and then the connection ends early
        assertEquals("download incomplete (1000 of ${apk.size} bytes)", refused(downloads.get(offer(), Watch()), ApkDownload.Why.SHORT))
        github.files["app.apk"] = apk + 1
        assertEquals("download larger than announced", refused(downloads.get(offer(), Watch())))
        github.lengths["app.apk"] = Int.MAX_VALUE
        assertTrue(refused(downloads.get(offer(), Watch())).startsWith("download too large"))
    }

    @Test fun anotherSignerIsRefusedAndToldApart() {
        inside(info("1.3.1", byteArrayOf(9)))
        assertTrue(refused(downloads.get(offer(), Watch()), ApkDownload.Why.KEY).contains("signed with a different key"))
        // Another app's file is no sign of who built this one.
        inside(info("1.3.1", byteArrayOf(9)).apply { packageName = "another.app" })
        refused(downloads.get(offer(), Watch()))
        inside(null)
        assertEquals("the download is not a valid APK", refused(downloads.get(offer(), Watch())))
    }

    @Test fun aVersionThatIsNotHigherIsRefused() {
        for (version in listOf("1.3.0", "1.2.9")) {
            inside(info(version, ours))
            assertTrue(refused(downloads.get(offer(version = version), Watch())).contains("is not newer"))
        }
        inside(info("1.4.0", ours))
        assertTrue("not the one the release is named for", refused(downloads.get(offer(), Watch())).contains("does not match release"))
    }

    @Test fun aGoodFileThatIsHereAlreadyIsNotDownloadedAgain() {
        downloads.get(offer(), Watch())
        github.asked.clear()
        assertTrue(downloads.get(offer(), Watch(), reuse = true) is ApkDownload.Result.Ready)
        assertEquals(listOf("app.apk.sha256"), github.asked)
        assertTrue("a panel starts over each time", downloads.get(offer(), Watch()) is ApkDownload.Result.Ready)
        assertEquals(listOf("app.apk.sha256", "app.apk.sha256", "app.apk"), github.asked)
    }

    @Test fun aCorruptFileThatIsHereAlreadyGoesAndIsNotReplacedUnasked() {
        dir.mkdirs()
        kept.writeBytes(ByteArray(apk.size))
        assertSame(ApkDownload.Result.Unusable, downloads.get(offer(), Watch(), reuse = true))
        assertFalse(kept.exists())
        assertEquals(listOf("app.apk.sha256"), github.asked)
        assertTrue(downloads.get(offer(), Watch(), reuse = true) is ApkDownload.Result.Ready)
    }

    @Test fun anOlderReleasesFileMakesRoomForThisOne() {
        dir.mkdirs()
        kept.writeBytes(ByteArray(50))
        assertTrue(downloads.get(offer(), Watch(), reuse = true) is ApkDownload.Result.Ready)
        assertArrayEquals(apk, kept.readBytes())
    }

    /** Right bytes, and still not for this app any more: it was updated meanwhile, say. */
    @Test fun aKeptFileIsHeldToEveryRuleAgain() {
        downloads.get(offer(), Watch())
        assertNotNull(downloads.recheck(kept, sha(ByteArray(3)), offer().version))
        inside(info("1.3.1", byteArrayOf(9)))
        assertNotNull(downloads.recheck(kept, sha(apk), offer().version))
        assertSame(ApkDownload.Result.Unusable, downloads.get(offer(), Watch(), reuse = true))
    }

    @Test fun oneThatIsOverAsksForNothingMore() {
        assertSame(ApkDownload.Result.Stopped, downloads.get(offer(), Watch { true }))
        assertTrue("no connection", github.asked.isEmpty())
        assertSame("over by the time the APK is next", ApkDownload.Result.Stopped, downloads.get(offer(), Watch { github.asked.isNotEmpty() }))
        assertEquals(listOf("app.apk.sha256"), github.asked)
        assertSame("in the middle", ApkDownload.Result.Stopped, downloads.get(offer(), Watch { "app.apk" in github.asked }))
        assertFalse(kept.exists())
    }

    @Test fun partFileIsGoneAfterCancelFailureAndWrongKey() {
        // Cancel mid-download after bytes have been written to download.part.
        var sawPartRunning = false
        var cancel = false
        val canceled = downloads.get(offer(), object : ApkDownload.Progress {
            override fun over() = cancel
            override fun downloaded(fraction: Double) {
                sawPartRunning = part.isFile && part.length() > 0
                cancel = true
            }
            override fun complete() = Unit
        })
        assertSame(ApkDownload.Result.Stopped, canceled)
        assertTrue("download.part exists while downloading", sawPartRunning)
        assertFalse("download.part is gone after cancel", part.exists())

        // Mid-stream I/O error (network drop or ENOSPC).
        github.streams["app.apk"] = {
            object : InputStream() {
                private var sent = false
                override fun read() = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (!sent) { sent = true; return minOf(len, 1024) }
                    throw IOException("connection reset")
                }
            }
        }
        assertTrue(runCatching { downloads.get(offer(), Watch()) }.exceptionOrNull() is IOException)
        assertFalse("download.part is gone after IOException", part.exists())
        github.streams.clear()

        // Truncated stream (Why.SHORT).
        github.files["app.apk"] = apk.copyOf(1_000)
        github.lengths["app.apk"] = apk.size
        refused(downloads.get(offer(), Watch()), ApkDownload.Why.SHORT)
        assertFalse("download.part is gone after short download", part.exists())
        github.lengths.clear()

        // SHA-256 mismatch (Why.RELEASE).
        github.files["app.apk"] = apk.copyOf().also { it[150_000] = (it[150_000] + 1).toByte() }
        refused(downloads.get(offer(), Watch()), ApkDownload.Why.RELEASE)
        assertFalse("download.part is gone after SHA-256 mismatch", part.exists())

        // Wrong signing key (Why.KEY).
        github.files["app.apk"] = apk
        inside(info("1.3.1", byteArrayOf(9)))
        refused(downloads.get(offer(), Watch()), ApkDownload.Why.KEY)
        assertFalse("download.part is gone after wrong key", part.exists())

        // Normal download keeps download.part only while streaming, then renames to pending.apk.
        inside(info("1.3.1", ours))
        var sawPartDuringSuccess = false
        val ready = downloads.get(offer(), object : ApkDownload.Progress {
            override fun over() = false
            override fun downloaded(fraction: Double) { if (part.isFile) sawPartDuringSuccess = true }
            override fun complete() = Unit
        })
        assertTrue(ready is ApkDownload.Result.Ready)
        assertTrue(sawPartDuringSuccess)
        assertFalse(part.exists())
        assertTrue(kept.isFile)
    }

    @Test fun onlyHttps() {
        val plain = offer().run { copy(sha256 = ReleaseAsset("app.apk.sha256", "http://github.com/app.apk.sha256", 80)) }
        assertTrue(runCatching { downloads.get(plain, Watch()) }.exceptionOrNull() is IOException)
        assertTrue(github.asked.isEmpty())
    }
}
