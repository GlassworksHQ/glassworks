/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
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
import org.robolectric.annotation.GraphicsMode

/**
 * The expanded dock's labels start where GeckoView starts them (#2198): ha-sidebar's title at 55 CSS px and each row's
 * label at 56 (the row's 4 px inset and the label's 52), at every density. Measured on HA 20261125.1 at 1.5×: the
 * title at 82.5 device px, which Vitro drew at 83, and the rows' two rounded parts drifting to 148 at 2.625× (147).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SidebarLabelOriginTest {
    private val ref = JSONObject(java.io.File("src/test/resources/dev/glassworks/engine/vitro/dashboard-sidebar.json").readText())
    private val panels = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", ref.get("panels")))).sidebar

    private fun all(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i))) }

    /**
     * Each expanded label's drawn start, in device px from the sidebar's edge (its view's left plus its shift), and its
     * view's own left: the whole pixel the shift is drawn from.
     */
    private fun starts(qualifier: String, check: (Float, Map<String, Float>, Map<String, Int>) -> Unit) {
        RuntimeEnvironment.setQualifiers("w960dp-h640dp-$qualifier")
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            activity.get().setContentView(owner)
            val d = activity.get().resources.displayMetrics.density
            val host = FrameLayout(activity.get())
            val w = Math.round(256 * d)
            host.addView(SidebarRows(owner, owner.headerTheme(), false, true, "lovelace").build(panels, null, 3, null),
                FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT))
            host.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.round(640 * d), MeasureSpec.EXACTLY))
            host.layout(0, 0, w, Math.round(640 * d))
            fun left(v: View): Int { var x = 0; var c: View? = v; while (c != null && c !== host) { x += c.left; c = c.parent as? View }; return x }
            val out = LinkedHashMap<String, Float>()
            val views = LinkedHashMap<String, Int>()
            for (t in all(host).filterIsInstance<TextView>().filter { it.text.length > 1 }) {
                out[t.text.toString()] = left(t) + ((t as? SidebarLabel)?.shiftX ?: 0f)
                views[t.text.toString()] = left(t)
            }
            check(d, out, views)
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theDockCentersItsLabelsAndInitialsBeforeRoundingAtThreeQuarterZoom() {
        RuntimeEnvironment.setQualifiers("w2160dp-h1440dp-ldpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            val dock = SidebarRows(owner, owner.headerTheme(), false, true, "lovelace")
                .build(panels, JSONObject().put("name", "Sam"), 0, 0)
            dock.measure(MeasureSpec.makeMeasureSpec(192, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY))
            dock.layout(0, 0, 192, 1080)
            val labels = all(dock).filterIsInstance<TextView>().associateBy { it.text.toString() }
            // Record the translation from the label and TextView to its one-line Layout, including any
            // shift applied at draw time. Neither this nor the avatar's background moves the view.
            class Recording(t: TextView) : Canvas(Bitmap.createBitmap(t.width, t.height, Bitmap.Config.ARGB_8888)) {
                var y = 0f
                override fun translate(dx: Float, dy: Float) { y += dy; super.translate(dx, dy) }
            }
            // 14 CSS px Roboto at 0.75 has a 10 px ascent and 3 px descent. The baseline in a 30 px
            // row is 18.5, snapped to 19. The avatar's 24 px circle puts it at 15.5, snapped to 16.
            val baselines = mapOf("Overview" to 19, "Settings" to 19, "Notifications" to 19, "Sam" to 19, "S" to 16, "Home Assistant" to 26)
            assertEquals(baselines, baselines.mapValues { (name, _) ->
                val t = labels.getValue(name)
                val canvas = Recording(t)
                t.draw(canvas)
                assertEquals("$name text bounds", canvas.y.toInt(), t.totalPaddingTop)
                assertEquals("$name baseline", t.layout.getLineBaseline(0) + canvas.y.toInt(), t.baseline)
                t.baseline
            })
        }
    }

    @Test fun theTitleAndRowLabelsStartAtTheirExactCssOrigin() {
        for (q in listOf("mdpi", "hdpi", "280dpi", "420dpi")) starts(q) { d, at, _ ->
            assertEquals("$q: the title at 55 CSS px", 55 * d, at.getValue("Home Assistant"), 0.001f)
            for (row in listOf("Overview", "Energy", "History", "Notifications")) {
                assertEquals("$q: $row at 56 CSS px", 56 * d, at.getValue(row), 0.001f)
            }
        }
    }

    @Test fun eachRowLabelSitsOnTheWholePixelItsOwnOriginRoundsTo() {
        // The plain integer part (#2198 review): one rounding of 56 CSS px, never two rounded parts added (148 at 2.625×).
        // The view itself, whatever its shift draws: a shift worked out from the laid-out left would hide a drifting margin.
        for (q in listOf("hdpi", "280dpi", "420dpi")) starts(q) { d, _, views ->
            for (row in listOf("Overview", "Notifications")) assertEquals("$q: $row's view", Math.round(56 * d), views.getValue(row))
        }
    }

    @Test fun aRightToLeftSidebarDrawsItsLabelsWithoutAShift() {
        // The shift is worked out from the left edge, so it's left to right only: mirrored, the labels draw as before.
        // The app doesn't declare supportsRtl, so on a panel every view resolves left to right today; the guard keeps the
        // shift right if a view ever resolves right to left, which only an app supporting it can (as these tests do).
        RuntimeEnvironment.setQualifiers("w960dp-h640dp-hdpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            activity.get().applicationInfo.flags = activity.get().applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            val owner = VitroView(activity.get(), EntityStore(), 0)
            activity.get().setContentView(owner)
            val host = FrameLayout(activity.get()).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            host.addView(SidebarRows(owner, owner.headerTheme(), false, true, "lovelace").build(panels, null, 0, null), FrameLayout.LayoutParams(384, 960))
            // Attached, as the dock is: a view resolves its layout direction from its parent only in a window.
            activity.get().findViewById<ViewGroup>(android.R.id.content).addView(host, FrameLayout.LayoutParams(384, 960))
            host.measure(MeasureSpec.makeMeasureSpec(384, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY))
            host.layout(0, 0, 384, 960)
            val labels = all(host).filterIsInstance<SidebarLabel>().toList()
            assertEquals(true, labels.size > 3)
            for (l in labels) assertEquals(l.text.toString(), 0f, l.shiftX, 0f)
        }
    }

    @Test fun theLabelDrawsItsTextShiftedByItsFraction() {
        // The draw applies the shift its layout worked out (#2875 review): one translate by shiftX, before the text's
        // own; a label on its whole pixel adds none.
        class Recording(bitmap: android.graphics.Bitmap) : android.graphics.Canvas(bitmap) {
            val xs = mutableListOf<Float>()
            override fun translate(dx: Float, dy: Float) { xs += dx; super.translate(dx, dy) }
        }
        RuntimeEnvironment.setQualifiers("w960dp-h640dp-hdpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            fun drawn(exact: Float): Pair<Float, List<Float>> {
                val label = SidebarLabel(activity.get(), exact, 0).apply { text = "Home Assistant" }
                val frame = FrameLayout(activity.get())
                frame.addView(label, FrameLayout.LayoutParams(300, 84).apply { leftMargin = 83 })
                frame.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(84, MeasureSpec.EXACTLY))
                frame.layout(0, 0, 400, 84)
                val canvas = Recording(android.graphics.Bitmap.createBitmap(300, 84, android.graphics.Bitmap.Config.ARGB_8888))
                label.draw(canvas)
                return label.shiftX to canvas.xs
            }
            val (shift, xs) = drawn(82.5f)
            assertEquals(-0.5f, shift, 0f)
            assertEquals("the first translate is the shift", -0.5f, xs.first(), 0f)
            val (none, plain) = drawn(83f)
            assertEquals(0f, none, 0f)
            assertEquals("no shift, no translate of its own", false, plain.any { it == -0.5f })
        }
    }
}
