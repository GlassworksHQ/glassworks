/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.io.File

internal fun previewIcons(context: Context) {
    if (System.getProperty("vitro.mockupDir") == null) return
    MdiIcons.init(context)
    MdiIcons.catalogSize()
}

internal fun previewShot(view: View, tag: String, side: Int = 0, below: Int = 0) {
    val dir = System.getProperty("vitro.mockupDir") ?: return
    val bitmap = Bitmap.createBitmap(view.width + side * 2, view.height + below, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(0xff1c1c1c.toInt())
    canvas.translate(side.toFloat(), 0f)
    view.draw(canvas)
    File(File(dir).apply { mkdirs() }, "$tag-${view.resources.displayMetrics.densityDpi}.png").outputStream().use {
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
    }
}
