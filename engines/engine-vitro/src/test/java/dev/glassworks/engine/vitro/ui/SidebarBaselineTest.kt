/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.ImageView
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** HA's line centers and Roboto metrics, independent of where Android placed each child. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SidebarBaselineTest {
    private var case = ""

    private fun compare(what: String, expected: Int, actual: Int) {
        assertEquals("$case $what", expected, actual)
    }

    private fun runMatrix(test: (Activity, Double, Int, Boolean) -> Unit) {
        val saved = HaLocale.current
        try {
            for (dpi in listOf(120, 160, 200, 208, 213, 240, 280, 320, 360, 420, 480, 520, 560)) {
                RuntimeEnvironment.setQualifiers("w960dp-h640dp-${dpi}dpi")
                Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                    val activity = controller.get()
                    val density = dpi / 160.0
                    assertEquals(dpi, activity.resources.displayMetrics.densityDpi)
                    // Gecko uses 60 app units per CSS px and a whole number per device px.
                    val perPx = (60 / density).roundToInt()
                    val app = activity.applicationInfo
                    val flags = app.flags
                    try {
                        app.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
                        for (rtl in listOf(false, true)) {
                            HaLocale.set(saved.copy(language = if (rtl) "he" else "en"), notify = false)
                            test(activity, density, perPx, rtl)
                        }
                    } finally {
                        app.flags = flags
                    }
                }
            }
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    // Roboto's hhea ascent/descent, 1900/500 of 2048. FreeType rounds each out to a device pixel.
    private fun baseline(center: Int, size: Int, perPx: Int): Int {
        fun metric(units: Int) = ceil(size * 60.0 * units / (2048 * perPx) - 1.0 / 64).toInt()
        val ascent = metric(1900)
        val descent = metric(500)
        // On a 1.6 line, split leading in whole app units before
        // snapping. At 213 dpi, half a device pixel is 22.5 app units, so this changes ties.
        val line = size * 96
        val leading = line - (ascent + descent) * perPx
        val at = center - line / 2 + leading / 2 + ascent * perPx
        return (at + perPx / 2) / perPx
    }

    private fun TextView.absoluteBaseline(root: View): Int =
        generateSequence(this as View) { it.parent as? View }.takeWhile { it !== root }.sumOf { it.top } +
            drawnBaseline + translationY.roundToInt()

    private fun View.place(width: Int, height: Int = 0) {
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            if (height == 0) MeasureSpec.UNSPECIFIED else MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun labels(v: View): List<TextView> = when (v) {
        is TextView -> if (v.text.isEmpty()) emptyList() else listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { labels(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun profileAvatarFollowsTheFrontendRelease() = runMatrix { activity, dp, _, rtl ->
        for (month in 10..12) {
            case = "$dp $rtl 2026.$month"
            val owner = VitroView(activity, EntityStore(), 0)
            owner.setThemes(ThemeCatalog(haVersion = "2026.$month.1"))
            val dock = SidebarRows(owner, owner.headerTheme(), false, true, "profile")
                .build(emptyList(), JSONObject().put("name", "Sam"), 0, 0)
            dock.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            dock.place((256 * dp).roundToInt(), (640 * dp).roundToInt())
            val avatar = labels(dock).single { it.text.toString() == "S" }
            val size = if (month == 10) 40 else 32
            compare("width", (size * dp).roundToInt(), avatar.width)
            compare("height", (size * dp).roundToInt(), avatar.height)
            compare("inset", ((if (month == 10) 4 else 8) * dp).roundToInt(),
                (avatar.layoutParams as ViewGroup.MarginLayoutParams).marginStart)
            assertEquals(case, (if (month == 10) 20 else 12) * dp,
                (avatar.background as GradientDrawable).cornerRadius.toDouble(), 0.001)

            val theme = owner.headerTheme()
            val custom = theme.copy(vars = theme.vars + mapOf(
                "ha-space-1" to "3px", "ha-space-2" to "6px", "ha-space-8" to "35px",
                "ha-picture-border-radius" to "7px", "ha-border-radius-circle" to "10px",
            ))
            val rail = SidebarRows(owner, custom, false, false, "profile", avatarPicture = "/local/avatar.png")
                .build(emptyList(), JSONObject().put("name", "Sam"), 0, 0)
            rail.layoutDirection = dock.layoutDirection
            rail.place((56 * dp).roundToInt(), (640 * dp).roundToInt())
            val profile = rail.findViewWithTag<ViewGroup>("profile")
            val picture = profile.getChildAt(0) as ImageView
            compare("photo", ((if (month == 10) 40 else 35) * dp).roundToInt(), picture.width)
            compare("inset", ((if (month == 10) 3 else 6) * dp).roundToInt(),
                (picture.layoutParams as ViewGroup.MarginLayoutParams).marginStart)
            assertEquals(case, (if (month == 10) 10 else 7) * dp,
                (picture.background as GradientDrawable).cornerRadius.toDouble(), 0.001)
        }
    }

    @Test fun calculatedProfileSpacingSizesAndPlacesTheAvatar() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val owner = VitroView(activity, EntityStore(), 0)
        owner.setThemes(ThemeCatalog(haVersion = "2026.12.1"))
        val theme = owner.headerTheme()
        val custom = theme.copy(vars = theme.vars + mapOf(
            "ha-space-8" to "calc(5px * 8)", "ha-space-2" to "calc(2px * 5)",
        ))
        val dock = SidebarRows(owner, custom, false, true, "profile")
            .build(emptyList(), JSONObject().put("name", "Sam"), 0, 0)
        dock.place((256 * owner.dp).roundToInt(), (640 * owner.dp).roundToInt())
        val avatar = labels(dock).single { it.text.toString() == "S" }
        assertEquals((40 * owner.dp).roundToInt(), avatar.width)
        assertEquals((10 * owner.dp).roundToInt(), (avatar.layoutParams as ViewGroup.MarginLayoutParams).marginStart)

        val clamped = theme.copy(vars = theme.vars + ("ha-space-8" to "min(24px, 40px)"))
        val minDock = SidebarRows(owner, clamped, false, true, "profile")
            .build(emptyList(), JSONObject().put("name", "Sam"), 0, 0)
        minDock.place((256 * owner.dp).roundToInt(), (640 * owner.dp).roundToInt())
        val minAvatar = labels(minDock).single { it.text.toString() == "S" }
        assertEquals((24 * owner.dp).roundToInt(), minAvatar.width)
    }

    @Test fun alternatingProfileCornersClipThePictureAndInitials() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val owner = VitroView(activity, EntityStore(), 0)
        owner.setThemes(ThemeCatalog(haVersion = "2026.12.1"))
        val theme = owner.headerTheme()
        val custom = theme.copy(vars = theme.vars + ("ha-picture-border-radius" to "8px 0"))
        for (photo in listOf(null, "/local/avatar.png")) {
            val dock = SidebarRows(owner, custom, false, true, "profile", avatarPicture = photo)
                .build(emptyList(), JSONObject().put("name", "Sam"), 0, 0)
            dock.place((256 * owner.dp).roundToInt(), (640 * owner.dp).roundToInt())
            val avatar = dock.findViewWithTag<ViewGroup>("profile").getChildAt(0)
            if (avatar is ImageView) avatar.setImageDrawable(android.graphics.drawable.ColorDrawable(Color.RED))
            val image = Bitmap.createBitmap(avatar.width, avatar.height, Bitmap.Config.ARGB_8888)
            avatar.draw(Canvas(image))
            val last = image.width - 1
            fun alpha(x: Int, y: Int) = Color.alpha(image.getPixel(x, y))
            assertEquals(listOf(0, 255, 0, 255), listOf(alpha(0, 0), alpha(last, 0), alpha(last, last), alpha(0, last)))
            image.recycle()
        }
    }

    @Test fun sidebarBaselines() = runMatrix { activity, dp, perPx, rtl ->
        case = "$dp $rtl sidebar"
        val owner = VitroView(activity, EntityStore(), 0)
        val panels = listOf("Overview", "Energy", "A very long dashboard name that needs truncation").mapIndexed { i, title ->
            requireNotNull(SidebarPanel.of("test$i", JSONObject().put("title", title)))
        }
        val dock = SidebarRows(owner, owner.headerTheme(), false, true, "test0")
            .build(panels, JSONObject().put("name", "Sam"), 0, 0)
        dock.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        val height = (640 * dp).roundToInt()
        dock.place((256 * dp).roundToInt(), height)
        check((dock.layoutDirection == View.LAYOUT_DIRECTION_RTL) == rtl)
        compare("dock", height, dock.measuredHeight)
        // Menu (minus its 1 px border-bottom inside border-box), three nav rows, then settings,
        // notifications, avatar and profile. The bottom group counts up from an 8 CSS px inset.
        // Each row has a 4 CSS px bottom margin.
        val menuBorder = floor(dp).toInt().coerceAtLeast(1) * perPx
        val centers = listOf(28, 84, 128, 172, -120, -76, -32, -32)
        val lines = labels(dock)
        assertEquals(centers.size, lines.size)
        for ((i, line) in lines.withIndex()) {
            val center = if (i == 0) (56 * 60 - menuBorder) / 2
                else centers[i] * 60 + if (centers[i] < 0) height * perPx else 0
            val size = if (i == 0) 20 else 14
            compare("row$i", baseline(center, size, perPx), line.absoluteBaseline(dock))
            compare("height$i", ((if (i == 0) 56 else if (i == 6) 32 else 40) * dp).roundToInt(), line.measuredHeight)
            assertEquals(1, line.layout.lineCount)
        }
    }
}
