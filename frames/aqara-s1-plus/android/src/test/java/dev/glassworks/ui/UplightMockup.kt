package dev.glassworks.ui

import android.graphics.Bitmap
import java.nio.ByteBuffer

/** Bakes [Uplight]'s light in place for the mock-ups, in the byte order of the computer that draws them (blue first on Windows). */
fun uplightInPlace() {
    Uplight.bakeOn = { it.run() }
    val dot = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFF0000.toInt()) }
    val blueFirst = ByteBuffer.allocate(4).also { dot.copyPixelsToBuffer(it) }.get(0) == 0.toByte()
    val plain = Uplight.picture
    if (blueFirst && !swapped) {
        swapped = true
        Uplight.picture = { w, h, rgba ->
            for (i in rgba.indices step 4) { val r = rgba[i]; rgba[i] = rgba[i + 2]; rgba[i + 2] = r }
            plain(w, h, rgba)
        }
    }
}

private var swapped = false
