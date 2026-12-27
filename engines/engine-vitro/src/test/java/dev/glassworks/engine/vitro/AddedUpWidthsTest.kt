/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonChip
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.GroupButton
import dev.glassworks.engine.vitro.cards.KeypadGrid
import dev.glassworks.engine.vitro.cards.SpecialRows
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.viewport
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Fixed sizes side by side stand where GeckoView draws them at every density: a buttons row's chips, the code dialog's
 * keys and the area controls in a tile. Each length cut to whole px, they drifted by up to 5 px at 1.33x (#3493). The
 * places are the CSS of HA 2026.12 worked out: every edge is within a device px of its uncut sum.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths
class AddedUpWidthsTest {
    private val ctx by lazy {
        VitroCardContext(
            context = RuntimeEnvironment.getApplication(), haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun lay(v: View, width: Int, widthMode: Int = MeasureSpec.EXACTLY, height: Int = 0, heightMode: Int = MeasureSpec.UNSPECIFIED) {
        v.measure(MeasureSpec.makeMeasureSpec(width, widthMode), MeasureSpec.makeMeasureSpec(height, heightMode))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun near(what: String, css: Double, px: Int) = assertEquals("$what at ${ctx.dp}x", css * ctx.dp, px.toDouble(), 0.51)

    private fun View.leftIn(root: View): Int = generateSequence(this) { it.parent as? View }.takeWhile { it !== root }.sumOf { it.left }
    private fun View.topIn(root: View): Int = generateSequence(this) { it.parent as? View }.takeWhile { it !== root }.sumOf { it.top }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun css(label: TextView): Double =
        GeckoTextCut.appUnitsPerDevPx(ctx.dp).let { GeckoTextCut.advances(label.text, label.paint, it).sum().toDouble() / it / ctx.dp }

    private fun row(names: List<String?>): View =
        SpecialRows.buttonsBase(ctx, names.map { n -> JSONObject().apply { if (n != null) put("name", n); put("icon", "mdi:lamp") } }, { _, _ -> }, side = 28f, top = 8f, bottom = 8f)

    private fun chips() {
        val row = row(listOf(null, "Porch", "Stair Lamp", "Kitchen", "Hall", "Garden light"))
        lay(row, Math.round(900 * ctx.dp))
        val chips = all(row).filterIsInstance<ButtonChip>()
        var x = 28.0
        for ((i, chip) in chips.withIndex()) {
            val text = css(chip.label)
            near("chip $i's left", x, chip.leftIn(row))
            near("chip $i's right", x + 34 + text + 16, chip.leftIn(row) + chip.width)
            near("chip $i's label", x + 34, chip.label.leftIn(row))
            near("chip $i's top", 8.0, chip.topIn(row))
            near("chip $i's bottom", 40.0, chip.topIn(row) + chip.height)
            assertEquals("chip $i's label is whole", 0, chip.label.layout.getEllipsisCount(0))
            x += 34 + text + 16 + 8
        }
        // One chip a line: 40 px from line to line.
        lay(row, Math.round(190 * ctx.dp))
        chips.forEachIndexed { i, chip -> near("line $i", 8.0 + 40 * i, chip.topIn(row)) }
        near("the row's height", 8 + 6 * 40 - 8 + 8.0, row.height)
    }

    private fun keypad() {
        for (columns in listOf(3, 6)) {
            val grid = KeypadGrid(ctx.context, columns)
            repeat(12) { grid.addView(View(ctx.context)) }
            lay(grid, 0, MeasureSpec.UNSPECIFIED)
            near("$columns columns' width", columns * 80.0, grid.width)
            near("$columns columns' height", 12 / columns * 80.0, grid.height)
            for (i in 0 until 12) grid.getChildAt(i).let { key ->
                near("key $i's left", 12.0 + i % columns * 80, key.left)
                near("key $i's right", 68.0 + i % columns * 80, key.right)
                near("key $i's top", 12.0 + i / columns * 80, key.top)
                near("key $i's bottom", 68.0 + i / columns * 80, key.bottom)
            }
        }
    }

    private fun controls(n: Int, widthCss: Int, rtl: Boolean = false) {
        val group = ButtonGroup(ctx, noStretch = true)
        group.bind(List(n) { GroupButton("$it", "mdi:lamp", "$it", disabled = false, onTap = {}) })
        val width = Math.round(widthCss * ctx.dp)
        // Twice: at first from its first layout, then again as it is.
        repeat(2) { lay(group, width, height = 60, heightMode = MeasureSpec.EXACTLY); group.requestLayout() }
        val each = minOf(48.0, (width / ctx.dp.toDouble() - 12 * (n - 1)) / n)
        for (i in 0 until n) {
            val fromEnd = (n - 1 - i) * (each + 12)
            val b = group.getChildAt(i)
            val end = if (rtl) b.left else width - b.right
            near("$n controls in $widthCss px: button $i's end", fromEnd, end)
            near("$n controls in $widthCss px: button $i's start", fromEnd + each, end + b.width)
        }
    }

    private fun everything() {
        chips()
        keypad()
        for (n in 1..5) controls(n, 330)
        // Narrower than they are: an equal share each, down to the 20 px of their icons.
        controls(3, 130)
        controls(4, 150)
    }

    @Test @Config(qualifiers = "w1080dp-h1080dp-tvdpi") fun at133() = everything()

    @Test @Config(qualifiers = "w1080dp-h1080dp-hdpi") fun at15() = everything()

    @Test @Config(qualifiers = "w1080dp-h1080dp-420dpi") fun at2625() = everything()

    /** Two chips that just fit a line stay on it, and don't a CSS px narrower. */
    @Test @Config(qualifiers = "w1080dp-h1080dp-tvdpi") fun aLineBreaksWhereItsUncutWidthsDo() {
        val row = row(listOf("Porch", "Stair Lamp"))
        lay(row, 900)
        val chips = all(row).filterIsInstance<ButtonChip>()
        val both = 28 * 2 + chips.sumOf { 50 + css(it.label) } + 8
        lay(row, Math.ceil(both * ctx.dp).toInt())
        assertEquals("they fit", chips[0].topIn(row), chips[1].topIn(row))
        lay(row, Math.floor((both - 1) * ctx.dp).toInt())
        assertTrue("they don't", chips[1].topIn(row) > chips[0].topIn(row))
    }

    @Test @Config(qualifiers = "w1080dp-h1080dp-tvdpi") fun fromTheRight() {
        val saved = HaLocale.current
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            controls(3, 330, rtl = true)
            chipsFromTheRight()
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    /** On a small panel they're in one line that scrolls, as wide as the row at least. */
    @Test @Config(qualifiers = "w480dp-h480dp-hdpi") fun fromTheRightInOneLine() {
        val saved = HaLocale.current
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            assertTrue("one line", ctx.viewport.phoneSized)
            chipsFromTheRight()
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    private fun chipsFromTheRight() {
        val row = row(listOf("Porch", "Stair Lamp"))
        lay(row, Math.round(460 * ctx.dp))
        var x = 28.0
        for (chip in all(row).filterIsInstance<ButtonChip>()) {
            near("from the right", x, row.width - chip.leftIn(row) - chip.width)
            near("the label", x + 34, row.width - chip.label.leftIn(row) - chip.label.width)
            x += 34 + css(chip.label) + 16 + 8
        }
    }
}
