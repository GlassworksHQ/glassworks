/* SPDX-License-Identifier: MIT */

package dev.glassworks.archive

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReadmeExampleTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun listOnlyRegularFiles() {
        val file = files.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("words/"))
            zip.putNextEntry(ZipEntry("words/en.json"))
            zip.write("{}".toByteArray())
        }
        val entries = ZipListing.read(file, maxBytes = 1_048_576L, maxEntries = 32)
        val names = entries.filter { it.isRegularFile }.map { it.name }
        assertEquals(listOf("words/en.json"), names)
    }
}
