/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko.legacy

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #3963: Gecko's driver workarounds go off on the PowerVR SGX 530 and 540, and nowhere else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GpuPrefsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val off = mapOf<String, Any>("gfx.work-around-driver-bugs" to false)
    private val none = emptyMap<String, Any>()
    private var asked = 0

    /** One start of the app on [build], where OpenGL answers with [answer]. */
    private fun start(build: String = "one", answer: () -> String?) = GpuPrefs("test", build) { asked++; answer() }.forThisDevice(context)

    @Test
    fun `only the two chips with stale tiles`() {
        for (name in listOf("PowerVR SGX 540", "PowerVR SGX 530", "Imagination PowerVR SGX 540 (build 1.8)")) assertEquals(name, off, GpuPrefs.forRenderer(name))
        for (name in listOf(
            "Adreno (TM) 306", // the Mirror
            "PowerVR SGX 544MP", "PowerVR SGX 5400", "PowerVR SGX 535", "PowerVR Rogue G6200", "SGX 540", "Mali-400 MP", "Android Emulator OpenGL ES Translator", "", null,
        )) assertEquals(name, none, GpuPrefs.forRenderer(name))
    }

    @Test
    fun `the chip is asked for once for each build of Android`() {
        repeat(3) { assertEquals(off, start { "PowerVR SGX 540" }) }
        assertEquals(1, asked)
        assertEquals("after an update of Android", none, start("two") { "Adreno (TM) 306" })
        assertEquals(none, start("two") { error("not asked again") })
        assertEquals(2, asked)
    }

    @Test
    fun `without an answer Gecko starts as ever, and the next start asks again`() {
        for (answer in listOf<() -> String?>({ null }, { "" }, { throw IllegalArgumentException("no OpenGL") })) assertEquals(none, start(answer = answer))
        assertEquals(off, start { "PowerVR SGX 540" })
        assertEquals(4, asked)
    }

    /** A driver that crashes takes the app with it: what's left is the note written before the question. */
    @Test
    fun `a question that ended the app is never asked again on that build`() {
        assertThrows(StackOverflowError::class.java) { start { throw StackOverflowError("stands for a crash: not caught") } }
        repeat(2) { assertEquals(none, start { error("not asked again") }) }
        assertEquals(1, asked)
        assertEquals("another build may ask", off, start("two") { "PowerVR SGX 540" })
    }
}
