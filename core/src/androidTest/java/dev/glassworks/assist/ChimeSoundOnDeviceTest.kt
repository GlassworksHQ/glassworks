/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A person's own sound (#3590) through Android's real decoders: 0.3 s of an 880 Hz tone, 44.1 kHz stereo, made with ffmpeg. */
@RunWith(AndroidJUnit4::class)
class ChimeSoundOnDeviceTest {
    private val test = InstrumentationRegistry.getInstrumentation()

    private fun file(name: String, bytes: ByteArray) = File(test.targetContext.cacheDir, name).apply { writeBytes(bytes) }

    @Test fun compressedFilesDecode() {
        for (name in listOf("tone.mp3", "tone.flac", "tone.ogg")) {
            val sound = ChimeSounds.decode(file(name, test.context.assets.open("sounds/$name").use { it.readBytes() }))
            assertEquals(name, 44_100, sound.rate)
            // MP3 pads its ends.
            assertTrue("$name is ${sound.millis} ms", sound.millis in 280..400)
            val samples = ByteBuffer.wrap(sound.pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var crossings = 0
            for (i in 1 until samples.limit()) if ((samples.get(i - 1) < 0) != (samples.get(i) < 0)) crossings++
            // 0.3 s of 880 Hz crosses zero 528 times; a wrong rate, width or channel count would be far off.
            assertTrue("$name crosses zero $crossings times", crossings in 500..580)
        }
    }

    @Test fun aPageIsNotASound() {
        try {
            ChimeSounds.decode(file("page.html", "<!doctype html><title>Not found</title>".toByteArray()))
            fail("took a web page")
        } catch (e: ChimeSoundException) {
            assertEquals(ChimeSoundException.Kind.NOT_AUDIO, e.kind)
        }
    }
}
