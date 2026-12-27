package dev.glassworks.ui

import android.graphics.Color
import dev.glassworks.testing.FreshFrames
import org.junit.rules.ExternalResource

/**
 * [Uplight]'s light is baked where it's asked for, not on a thread of its own: now and then that thread was the first to
 * fill a bitmap from a buffer, and Robolectric's native code ended the whole test run ("Class not found: java/nio/IntBuffer").
 * Its bytes are in the order of the computer that draws them (blue first on Windows). Afterwards all of it is as it was, and
 * frames that a test held back run again. The harness that runs the real activity (GeckoPinHarness) bakes in place by itself.
 */
class LightInPlace : ExternalResource() {
    private val frames = FreshFrames()
    private lateinit var bakeOn: (Runnable) -> Unit
    private lateinit var picture: (Int, Int, ByteArray) -> android.graphics.Bitmap

    override fun before() {
        frames.before()
        bakeOn = Uplight.bakeOn
        picture = Uplight.picture
        Uplight.bakeOn = { it.run() }
        val plain = picture
        if (plain(1, 1, byteArrayOf(-1, 0, 0, -1)).getPixel(0, 0) == Color.BLUE) Uplight.picture = { w, h, rgba ->
            for (i in rgba.indices step 4) { val r = rgba[i]; rgba[i] = rgba[i + 2]; rgba[i + 2] = r }
            plain(w, h, rgba)
        }
    }

    override fun after() {
        frames.after()
        Uplight.bakeOn = bakeOn
        Uplight.picture = picture
    }
}
