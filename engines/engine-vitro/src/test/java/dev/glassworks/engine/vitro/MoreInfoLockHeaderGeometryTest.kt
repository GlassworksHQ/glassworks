/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoStateHeader
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lock's `ha-more-info-state-header` centres each line's run where GeckoView does, at the header's exact middle
 * (#2201). On the device at 1.5× the state ("Jammed") sat 0.34 to 0.68 px and the time 0.30 px right of GeckoView's:
 * centred on a whole-pixel view. The header's `centerRuns` (#2547, the script's) centres the complete line instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoLockHeaderGeometryTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun descendants(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList()

    private fun header(state: String): MoreInfoStateHeader {
        val store = EntityStore()
        val id = "lock.front_door"
        // Changed 25 minutes ago, so the time row has its run ("25 minutes ago", as the device cases).
        val changed = VitroClock.now() / 1000.0 - 25 * 60
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Front Door", "supported_features" to 1), lastChanged = changed))
        val sheet = MoreInfoSheet(testContext(activity, store)) {}
        sheet.show(id)
        val dm = activity.resources.displayMetrics
        sheet.measure(MeasureSpec.makeMeasureSpec(dm.widthPixels, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dm.heightPixels, MeasureSpec.EXACTLY))
        sheet.layout(0, 0, sheet.measuredWidth, sheet.measuredHeight)
        return descendants(sheet).filterIsInstance<MoreInfoStateHeader>().single()
    }

    /** The middle of [t]'s complete run, in px from [header]'s left edge, with every translation on the way. */
    private fun runCentre(t: TextView, header: View): Float {
        var x = 0f
        var v: View? = t
        while (v != null && v !== header) { x += v.x; v = v.parent as? View }
        val l = t.layout
        return x + t.totalPaddingLeft + (l.getPrimaryHorizontal(0) + l.getPrimaryHorizontal(l.getLineEnd(0))) / 2f
    }

    @Test fun theStateAndTimeRunsAreCentredOnTheHeadersExactMiddle() {
        for (state in listOf("jammed", "locked", "unlocked")) {
            val header = header(state)
            val lines = descendants(header).filterIsInstance<TextView>().filter { it.text.isNotEmpty() && it.layout != null }
            assertEquals("$state: the state and the time", 2, lines.size)
            for (t in lines) assertEquals("$state: \"${t.text}\"", header.width / 2f, runCentre(t, header), 0.01f)
        }
    }
}
