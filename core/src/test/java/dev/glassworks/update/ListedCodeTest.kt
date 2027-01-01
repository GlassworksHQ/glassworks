/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ListedCodeTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun countsOnlyHotInstructionsInEveryDexIncludingSharedBodies() {
        assertEquals(2L * (10 + 10 + 20 + 20), listedCode(apk()) { true })
    }

    @Test fun stopsWhenTheDashboardStartsLoadingAgain() {
        var passes = 0
        assertThrows(IllegalStateException::class.java) { listedCode(apk()) { ++passes == 1 } }
        assertEquals(2, passes)
    }

    @Test fun loadingDefersTheScanForTwoMinutesThenStopsReloadingUntilReady() {
        var now = 0L
        var ready = false
        val apk = apk()
        val cache = folder.newFile()
        val check = OptimizationCheck(123, "arm", { ready }, { now }) { "" }
        fun about(): Optimization {
            val task = FutureTask { check.checkApp(apk, cache, 29) }
            task.run()
            return check.await(task, 0)
        }
        assertEquals(Optimization.CHECKING, about())
        now = 119_999
        assertEquals(Optimization.CHECKING, about())
        now++
        assertEquals(Optimization.UNKNOWN, about())
        now += 180_000
        assertEquals(Optimization.UNKNOWN, about())
        assertEquals(0L, cache.length())
        ready = true
        assertEquals(Optimization.UNKNOWN, about()) // this sample is too small
        assertEquals(120L, ListedCodeCache().read(apk, 123, cache) { false })
    }

    @Test fun aCompletedScanSurvivesAnUnwritableCacheButNotAnotherApk() {
        var ready = true
        val check = OptimizationCheck(123, "arm", { ready }) { "" }
        val apk = apk()
        val cache = folder.newFolder() // opening a directory for output fails, even as root
        assertEquals(Optimization.UNKNOWN, check.checkApp(apk, cache, 29)) // the sample is too small
        ready = false
        assertEquals(Optimization.UNKNOWN, check.checkApp(apk, cache, 29))
        assertEquals(Optimization.CHECKING, check.checkApp(this.apk(), cache, 29))
    }

    @Test fun anUpdateDuringTheScanOrANewPageLoadNeedsAnotherCheck() {
        var status = ""
        val apk = apk()
        val cache = folder.newFile()
        val change = OptimizationCheck(123, "arm", { status = "waiting: low memory"; true }) { status }
        assertEquals(Optimization.CHECKING, change.checkApp(apk, cache, 29))
        var passes = 0
        val loading = OptimizationCheck(123, "arm", { ++passes < 3 }) { "" }
        assertEquals(Optimization.CHECKING, loading.checkApp(apk, folder.newFile(), 29))
    }

    @Test fun waitingAndRunningShareOneDeadlineThenAboutChecksTheApk() {
        val apk = apk()
        val cache = folder.newFile()
        var now = 0L
        var status = "waiting: versionCode 123, the kiosk's first start"
        val check = OptimizationCheck(123, "arm", { true }, { now }) { key ->
            if (key == "sys.glassworks.compile.status") status else "running"
        }
        assertEquals(Optimization.RUNNING, check.checkApp(apk, cache, 29))
        now = 10 * 60_000L
        status = "waiting: low memory, 230 MB available"
        assertEquals(Optimization.RUNNING, check.checkApp(apk, cache, 29))
        status = "running: speed-profile, versionCode 123, 541 MB available, profman"
        assertEquals(Optimization.RUNNING, check.checkApp(apk, cache, 29))
        assertEquals(0L, cache.length())
        now = 15 * 60_000L
        assertEquals(Optimization.UNKNOWN, check.checkApp(apk, cache, 29)) // no ODEX in this fixture
        assertEquals(120L, ListedCodeCache().read(apk, 123, cache) { false })
    }

    @Test fun rejectsAProfileForAnotherReleaseOrFormat() {
        assertThrows(IllegalArgumentException::class.java) { listedCode(apk(delta = 1)) { true } }
        assertThrows(IllegalArgumentException::class.java) { listedCode(apk(version = "015")) { true } }
    }

    @Test fun theSameReleaseCanUseItsCountWhileLoadingButNeverAnotherBuildsOrAPartialRecord() {
        val apk = apk()
        val cache = folder.newFile()
        assertEquals(null, ListedCodeCache().read(apk, 1, cache) { false })
        assertEquals(120L, ListedCodeCache().read(apk, 1, cache) { true })
        assertEquals(120L, ListedCodeCache().read(apk, 1, cache) { false })
        assertEquals(null, ListedCodeCache().read(apk, 2, cache) { false })
        assertEquals(null, ListedCodeCache().read(apk(), 1, cache) { false })
        cache.writeBytes(cache.readBytes().dropLast(1).toByteArray())
        assertEquals(null, ListedCodeCache().read(apk, 1, cache) { false })
    }

    // One class with a field, a direct method and two virtual methods. Methods 0 and 2 share
    // code at 144, and method 1 (not listed) has a larger body at 208. Class data follows both.
    private fun dex(units: Int): ByteArray = buffer(368).apply {
        put("dex\n".toByteArray())
        putInt(0x58, 3)
        putInt(0x60, 1)
        putInt(0x64, 112)
        putInt(112 + 24, 340)
        putInt(144 + 12, units)
        putInt(208 + 12, 50)
        position(340)
        put(byteArrayOf(1, 0, 1, 2, 0, 1, 0, 1, -112, 1, 1, 1, -48, 1, 1, 1, -112, 1))
    }.array()

    private fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun apk(version: String = "010", delta: Int = 0): File {
        val files = mapOf("classes.dex" to dex(10), "classes2.dex" to dex(20))
        val body = buffer(128)
        for ((name, data) in files) {
            val crc = CRC32().apply { update(data) }.value.toInt()
            body.putShort(name.length.toShort()).putShort(1).putInt(8).putInt(crc + delta).putInt(3).put(name.toByteArray())
        }
        repeat(files.size) { body.putShort(0).putShort(0).putShort(2).putShort(0).putShort(0).put(0) }
        val packed = ByteArrayOutputStream()
        DeflaterOutputStream(packed).use { it.write(body.array(), 0, body.position()) }
        val header = buffer(17).put("pro\u0000$version\u0000".toByteArray()).put(2).putInt(body.position()).putInt(packed.size())
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("assets/dexopt/baseline.prof"))
            zip.write(header.array())
            zip.write(packed.toByteArray())
            for ((name, data) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
            }
        }
        return file
    }
}
