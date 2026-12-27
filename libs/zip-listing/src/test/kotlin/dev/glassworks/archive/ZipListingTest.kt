/* SPDX-License-Identifier: MIT */

package dev.glassworks.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipListingTest {
    @get:Rule val files = TemporaryFolder()

    private fun listing(count: Int = 2, trailer: ByteArray = byteArrayOf()): List<String> {
        val file = files.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("one"))
            zip.putNextEntry(ZipEntry("two"))
        }
        val bytes = file.readBytes()
        val end = bytes.size - 22 // no archive comment
        val record = ByteBuffer.wrap(bytes, end, 22).slice().order(ByteOrder.LITTLE_ENDIAN)
        record.putShort(8, count.toShort())
        record.putShort(10, count.toShort())
        record.putInt(12, record.getInt(12) + trailer.size)
        file.writeBytes(bytes.copyOf(end) + trailer + bytes.copyOfRange(end, bytes.size))
        return ZipListing.read(file, 4096, 2).map { it.name }
    }

    @Test fun theEntryCountMustAccountForEveryHeader() {
        assertEquals(listOf("one", "two"), listing())
        val error = assertThrows(ZipListing.Refused::class.java) { listing(count = 1) }
        assertEquals(ZipListing.Reason.BAD_DIRECTORY, error.reason)
    }

    @Test fun anOptionalDirectorySignatureMustFitExactly() {
        val record = byteArrayOf(0x50, 0x4b, 0x05, 0x05, 1, 0, 42)
        assertEquals(listOf("one", "two"), listing(trailer = record))
        assertThrows(ZipListing.Refused::class.java) { listing(trailer = byteArrayOf(0)) }
        assertThrows(ZipListing.Refused::class.java) { listing(trailer = record.clone().apply { this[0] = 0 }) }
        assertThrows(ZipListing.Refused::class.java) { listing(trailer = record.copyOf(6)) }
        assertThrows(ZipListing.Refused::class.java) { listing(trailer = record + 0) }
    }
}
