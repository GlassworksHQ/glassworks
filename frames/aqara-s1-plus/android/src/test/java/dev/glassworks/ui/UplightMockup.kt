package dev.glassworks.ui

import android.graphics.Color

/** Bakes [Uplight]'s light in place for the mock-ups, in the byte order of the computer that draws them (blue first on Windows). */
fun uplightInPlace() {
    Uplight.bakeOn = { it.run() }
    val plain = Uplight.picture
    val red = plain(1, 1, byteArrayOf(-1, 0, 0, -1))
    if (red.getPixel(0, 0) == Color.BLUE) {
        Uplight.picture = { w, h, rgba ->
            for (i in rgba.indices step 4) { val r = rgba[i]; rgba[i] = rgba[i + 2]; rgba[i + 2] = r }
            plain(w, h, rgba)
        }
    }
}
