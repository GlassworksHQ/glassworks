/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/** Optional side-by-side captures for #5283, only with -PvitroMockupDir. */
internal fun View.moreInfoPicture(name: String, overlay: View? = null) {
    val dir = System.getProperty("vitro.mockupDir") ?: return
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
    val scene = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(scene)
    draw(canvas)
    overlay?.draw(canvas)
    val file = File(dir, "$name.png")
    file.parentFile?.mkdirs()
    file.outputStream().use { scene.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
