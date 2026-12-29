/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import org.robolectric.RuntimeEnvironment
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [Inter.fileBytes] keeps its one in-memory direct buffer of the font only on Android 10 up ([dev.glassworks.platform.Platform.hasFontBuilder]),
 * where [Inter.typeface] reads from that buffer too. Below Android 10, [Inter.typeface] reads a private file on disk (API 26–28)
 * or falls back to the system font (below 26) and never reads an in-memory buffer, so [Inter.fileBytes] reads per call and holds no buffer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class InterFileBytesTest {
    private val font = byteArrayOf(1, 2, 3, 4, 5)
    private var reads = 0

    @After fun restore() {
        Inter.load = { c -> c.resources.openRawResource(dev.glassworks.core.R.font.inter).use { it.readBytes() } }
    }

    private fun held(): Any? = Inter::class.java.getDeclaredField("data").apply { isAccessible = true }.get(Inter)

    private fun twice(): List<ByteArray> {
        Inter.load = { reads++; font.copyOf() }
        val context = RuntimeEnvironment.getApplication()
        return listOf(Inter.fileBytes(context), Inter.fileBytes(context))
    }

    @Test @Config(sdk = [26])
    fun belowTheFontBuilderTheFileIsReadEachTimeAndNoBufferIsKept() {
        twice().forEach { assertArrayEquals(font, it) }
        assertEquals(2, reads)
        assertEquals(null, held())
    }

    @Test @Config(sdk = [29])
    fun withTheFontBuilderTheFileIsReadOnceIntoTheSharedBuffer() {
        val (a, b) = twice()
        assertArrayEquals(font, a)
        assertArrayEquals(font, b)
        assertEquals(1, reads)
        assertEquals(true, held() != null)
    }
}
