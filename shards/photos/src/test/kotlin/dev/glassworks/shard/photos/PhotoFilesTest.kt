/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import dev.glassworks.shard.HomeAssistantImage
import dev.glassworks.shard.HomeAssistantMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.OutputStream

class PhotoFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun usesOnlyTheListedHandleAndDiscardsFailedAndCompletedCopies() {
        val cache = temp.newFolder()
        val folder = "media-source://media_source/local/Trips"
        val media = object : HomeAssistantMedia {
            var items = listOf(HomeAssistantImage("first", "Sunset"), HomeAssistantImage("second", "Beach"))
            var complete = true
            override fun list(folderId: String): List<HomeAssistantImage> {
                assertEquals(folder, folderId)
                return items
            }
            override fun copy(id: String, destination: OutputStream): Boolean {
                destination.write(id.toByteArray())
                return complete
            }
        }
        fun slide() = PhotoFiles.remote(media, cache, folder, 2) { it.readText() }
        assertEquals("second", slide())
        assertTrue(cache.list()!!.isEmpty())
        media.complete = false
        assertNull(slide())
        assertTrue(cache.list()!!.isEmpty())
        media.items = emptyList()
        assertNull(slide())
    }

    @Test fun decodeBudgetIsAtMostTheScreenEvenForPanoramas() {
        for ((w, h) in listOf(8000 to 6000, 24000 to 401, 960 to 640, 400 to 200)) {
            val sample = PhotoFiles.sample(w, h, 960, 640)
            assertTrue(((w + sample - 1) / sample) * ((h + sample - 1) / sample) <= 960 * 640)
            assertEquals(0, sample and (sample - 1))
        }
        assertEquals(1, PhotoFiles.sample(640, 480, 960, 640))
        assertEquals(8, PhotoFiles.sample(6400, 4800, 960, 640))
    }
}
