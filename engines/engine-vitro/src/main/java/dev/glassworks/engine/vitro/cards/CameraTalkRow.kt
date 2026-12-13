/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.camera.CameraMicrophone.State
import dev.glassworks.engine.vitro.ui.VitroCardContext

internal class CameraTalkRow(private val ctx: VitroCardContext, private val toggle: () -> Unit) : FrameLayout(ctx.context) {
    val button = HaButton(ctx, accent = false, filled = true)
    val waves = View(ctx.context)
    fun update(state: State, level: Float, webRtc: Boolean, unavailable: Boolean) {}
}
