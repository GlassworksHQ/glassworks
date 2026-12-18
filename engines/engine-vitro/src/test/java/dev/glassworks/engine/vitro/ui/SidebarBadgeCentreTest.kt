/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaPanels
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The notification badge's count starts where GeckoView centres it (#2198): HA's `.badge` is a flex box that centres
 * its text exactly, and Android's Layout centred it from its advance floored to an even px. On #2200's same-emulator
 * crops at 1.5x the badges' boxes and the digit's rows matched HA's and the "2" sat half a device px right of it,
 * expanded and on the rail. Here each count from 1 to 12 is drawn, where it starts compared with Gecko's centre: the
 * badge's content left plus half of what its advance leaves of the content box.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SidebarBadgeCentreTest {
    private val ref = JSONObject(java.io.File("src/test/resources/dev/glassworks/engine/vitro/dashboard-sidebar.json").readText())
    private val panels = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", ref.get("panels")))).sidebar

    private fun all(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i))) }

    /** Where each text run is drawn from, across the translations the view and its layout make around it. */
    private class Recorder(bmp: Bitmap) : Canvas(bmp) {
        val starts = ArrayList<Float>()
        private val saved = ArrayList<Float>()
        private var dx = 0f

        override fun save(): Int {
            saved += dx
            return super.save()
        }

        override fun restore() {
            dx = saved.removeAt(saved.size - 1)
            super.restore()
        }

        override fun restoreToCount(saveCount: Int) {
            while (saved.size >= saveCount) dx = saved.removeAt(saved.size - 1)
            super.restoreToCount(saveCount)
        }

        override fun translate(dx: Float, dy: Float) {
            this.dx += dx
            super.translate(dx, dy)
        }

        override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) { starts += dx + x }
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) { starts += dx + x }
        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) { starts += dx + x }
        override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) { starts += dx + x }
        override fun drawTextRun(text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int, x: Float, y: Float,
            isRtl: Boolean, paint: Paint) { starts += dx + x }
        override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float,
            isRtl: Boolean, paint: Paint) { starts += dx + x }
    }

    /** For each count, where the badge draws it and where Gecko centres it, in the badge's own px. */
    private fun starts(qualifier: String, expanded: Boolean, widthDp: Int): List<Triple<Int, Float, Float>> {
        RuntimeEnvironment.setQualifiers("w960dp-h640dp-$qualifier")
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            activity.get().setContentView(owner)
            val d = activity.get().resources.displayMetrics.density
            return (1..12).map { count ->
                val host = FrameLayout(activity.get())
                val w = Math.round(widthDp * d)
                host.addView(SidebarRows(owner, owner.headerTheme(), false, expanded, "lovelace").build(panels, null, count, null),
                    FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT))
                host.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.round(640 * d), MeasureSpec.EXACTLY))
                host.layout(0, 0, w, Math.round(640 * d))
                val badge = all(host).filterIsInstance<TextView>().single { it.text.toString() == count.toString() }
                // What drawing it in its window does first: a one-line view scrolls its line into its box.
                badge.viewTreeObserver.dispatchOnPreDraw()
                val rec = Recorder(Bitmap.createBitmap(badge.width, badge.height, Bitmap.Config.ARGB_8888))
                badge.draw(rec)
                val au = GeckoTextCut.appUnitsPerDevPx(d)
                val advance = GeckoTextCut.advances(count.toString(), badge.paint, au).sum().toFloat() / au
                val box = badge.width - badge.compoundPaddingLeft - badge.compoundPaddingRight
                // The parent draws a view moved by its scroll, which View.draw(Canvas) alone doesn't.
                Triple(count, rec.starts.single() - badge.scrollX, badge.compoundPaddingLeft + (box - advance) / 2f)
            }
        }
    }

    @Test fun theExpandedBadgesCountStartsWhereGeckoCentresIt() {
        for (q in listOf("hdpi", "xhdpi")) for ((count, drawn, gecko) in starts(q, expanded = true, widthDp = 256)) {
            assertEquals("$q: $count's start", gecko, drawn, 0.01f)
        }
    }

    @Test fun theRailBadgesCountStartsWhereGeckoCentresIt() {
        for (q in listOf("hdpi", "xhdpi")) for ((count, drawn, gecko) in starts(q, expanded = false, widthDp = 56)) {
            assertEquals("$q: $count's start", gecko, drawn, 0.01f)
        }
    }
}
