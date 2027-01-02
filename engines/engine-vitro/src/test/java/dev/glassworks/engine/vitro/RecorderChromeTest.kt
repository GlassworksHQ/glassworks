/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.LogbookPanelView
import dev.glassworks.engine.vitro.panels.RecorderFilterView
import dev.glassworks.engine.vitro.panels.RecorderIntegrations
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.panels.TargetPickerItems
import dev.glassworks.engine.vitro.panels.TargetPickerView
import dev.glassworks.engine.vitro.panels.filterBadge
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/** Shared Activity and History chrome against the 1.5x GeckoView crops in #2285. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecorderChromeTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun panel(dark: Boolean = false, vars: Map<String, String> = emptyMap(), path: String = "/logbook"): LogbookPanelView {
        val ctx = testContext(activity, theme = testTheme(dark).copy(vars = vars))
        val panel = LogbookPanelView(ctx, HistoryQuery.of(path, 1700000000000L), {}, {}, {}, true)
        panel.measure(View.MeasureSpec.makeMeasureSpec(1620, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 1620, 1080)
        return panel
    }

    @Test fun toolbarUsesTheHeaderSurfaceInBothThemesAndFollowsTheColorChain() {
        fun surface(dark: Boolean, vars: Map<String, String> = emptyMap()) =
            (panel(dark, vars).getChildAt(0).background as ColorDrawable).color
        assertEquals(Color.WHITE, surface(false))
        assertEquals(Color.rgb(28, 28, 28), surface(true))
        val sidebar = mapOf("sidebar-background-color" to "var(--example)", "example" to "#123456")
        assertEquals(Color.rgb(18, 52, 86), surface(true, sidebar))
        assertEquals(Color.BLACK, surface(true, sidebar + ("app-header-background-color" to "#000000")))
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    @Test fun titleAndBothToolbarIconsFollowTheSidebarInkWithHeaderOverride() {
        fun check(vars: Map<String, String>, expected: Int) {
            val header = panel(vars = vars).getChildAt(0)
            val title = descendants(header).filterIsInstance<TextView>().single()
            assertEquals(expected, title.currentTextColor)
            val icons = descendants(header).filterIsInstance<MdiIconView>().map { it.tintColor }.toList()
            assertEquals(listOf(expected, expected), icons)
        }

        val sidebar = mapOf(
            "sidebar-background-color" to "#123456",
            "sidebar-text-color" to "var(--ink)",
            "ink" to "#ffddcc",
        )
        check(sidebar, Color.rgb(255, 221, 204))
        check(sidebar + ("app-header-text-color" to "var(--accent)") + ("accent" to "#abcdef"),
            Color.rgb(171, 205, 239))
        check(emptyMap(), testTheme(false).primaryTextColor)
    }

    private fun baselines(key: String): List<Int> {
        val root = panel()
        val label = descendants(root).filterIsInstance<TextView>().single { it.text.toString() == HaText.ui(key) }
        val box = Rect(0, 0, label.width, label.height)
        root.offsetDescendantRectToMyCoords(label, box)
        return (0 until label.lineCount).map {
            box.top + label.baseline + label.layout.getLineBaseline(it) - label.layout.getLineBaseline(0)
        }
    }

    @Test fun activityKeepsTheToolbarWhenTheTitleSizeIsZero() = checkHiddenTitle("/logbook")

    @Test fun historyKeepsTheToolbarWhenTheTitleSizeIsZero() = checkHiddenTitle("/history")

    private fun checkHiddenTitle(path: String) {
        val ctx = testContext(activity, theme = testTheme(false).copy(vars = mapOf("ha-font-size-xl" to "0px")))
        val query = HistoryQuery.of(path, 1700000000000L)
        val root = if (query.isLogbook) LogbookPanelView(ctx, query, {}, {}, {}, true)
            else HistoryPanelView(ctx, query, {}, {}, {}, true)
        root.measure(View.MeasureSpec.makeMeasureSpec(1620, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1620, 1080)
        val header = root.getChildAt(0)
        val title = descendants(header).filterIsInstance<TextView>().single()
        assertEquals(0f, title.textSize, 0f)
        assertEquals(84, header.height)
        assertEquals(84, title.layout.height)
    }

    @Test fun recorderSizesKeepTheHeaderAndChipsFixedInHeight() {
        for ((vars, xl, body) in listOf(
            Triple(mapOf("ha-font-size-m" to "20px"), 20f, 20f),
            Triple(mapOf("ha-font-size-scale" to "1.25"), 25f, 17.5f),
        )) {
            val root = panel(vars = vars)
            val labels = descendants(root).filterIsInstance<TextView>().toList()
            fun label(key: String) = labels.first { it.text.toString() == HaText.ui(key) }
            val title = label("panel.logbook")
            assertEquals("$vars heading", xl * 1.5f, title.textSize, 0.01f)
            assertEquals(84, title.height)
            assertEquals("$vars heading baseline", if (xl == 25f) 54 else 52, title.top + title.baseline)
            val add = label("ui.components.target-picker.add_target")
            assertEquals("$vars add target", body * 1.5f, add.textSize, 0.01f)
            val button = add.parent as View
            assertEquals(48, button.height)
            // GeckoView puts the 32px button inside a 35.5px picker line at M20.
            val bounds = Rect(0, 0, button.width, button.height)
            root.offsetDescendantRectToMyCoords(button, bounds)
            assertEquals("$vars add top", if (body == 20f) 353 else 348, bounds.top)
            assertEquals("$vars description", body * 1.5f, label("ui.panel.logbook.no_targets").textSize, 0.01f)
            val chip = label("ui.panel.logbook.sources")
            assertEquals("$vars chip", 12.25f * 1.5f, chip.textSize, 0.01f)
            assertEquals(48, (chip.parent as View).height)
            val field = searchField(RecorderFilterView.Kind.TYPE, "door", vars)
            val input = descendants(field).filterIsInstance<EditText>().single()
            assertEquals("$vars search", body * 1.5f, input.textSize, 0.01f)
            assertEquals(60, field.height)
        }
    }

    @Test fun sourceAndRangeKeepTheirLineBoxAfterTheDateChanges() {
        val root = panel()
        val labels = descendants(root).filterIsInstance<TextView>().toList()
        val sources = labels.first { it.text.toString() == HaText.ui("ui.panel.logbook.sources") }
        val range = labels.single { " – " in it.text }
        fun checkLabels() {
            for (label in listOf(sources, range)) {
                val bounds = Rect(0, 0, label.width, label.height)
                root.offsetDescendantRectToMyCoords(label, bounds)
                // GeckoView at 1.5x. The chip's 1.25rem line is 17.5 CSS px.
                assertEquals(label.text.toString(), 26, label.layout.height)
                assertEquals(label.text.toString(), 132, bounds.top + label.baseline)
            }
        }
        checkLabels()
        val before = range.text.toString()
        descendants(root).first { it.contentDescription == HaText.ui("ui.common.previous") }.performClick()
        root.measure(View.MeasureSpec.makeMeasureSpec(1620, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1620, 1080)
        assertTrue(before != range.text.toString())
        checkLabels()
    }

    @Test fun theFilterCountUsesExtraSmallText() {
        val ctx = testContext(activity, theme = testTheme(false).copy(vars = mapOf("ha-font-size-xs" to "12px")))
        assertEquals(18f, filterBadge(ctx, 3).textSize, 0.01f)
    }

    // The default HA title uses a 56px line. Both toolbar labels use 1.25rem.
    private fun checkRecorderBaselines(title: Int, chip: Int) {
        val root = panel()
        val labels = descendants(root).filterIsInstance<TextView>().toList()
        fun check(label: TextView, baseline: Int) {
            val bounds = Rect(0, 0, label.width, label.height)
            root.offsetDescendantRectToMyCoords(label, bounds)
            assertEquals(label.text.toString(), baseline, bounds.top + label.baseline)
        }
        check(labels.single { it.text.toString() == HaText.ui("panel.logbook") }, title)
        check(labels.first { it.text.toString() == HaText.ui("ui.panel.logbook.sources") }, chip)
        check(labels.single { " – " in it.text }, chip)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-213dpi")
    fun titleAndChipsAtOneAndAThird() = checkRecorderBaselines(46, 117)

    @Test fun activityTitleAlignsWithTheMenu() = checkRecorderBaselines(52, 132)

    @Test @Config(qualifiers = "w1080dp-h720dp-420dpi")
    fun titleAndChipsAtTwoAndFiveEighths() = checkRecorderBaselines(90, 229)

    @Test @Config(qualifiers = "w1080dp-h720dp-xhdpi")
    fun aTwoPixelRuleMovesTheAppBarContentUpOnePixel() {
        val bar = panel().getChildAt(0) as ViewGroup
        val title = descendants(bar).filterIsInstance<TextView>().single()
        val icon = descendants(bar).filterIsInstance<MdiIconView>().first()
        fun center(view: View): Int {
            val rect = Rect(0, 0, view.width, view.height)
            bar.offsetDescendantRectToMyCoords(view, rect)
            return rect.centerY()
        }
        assertEquals(112, bar.height)
        assertEquals(112, title.height)
        assertEquals(55, center(title))
        assertEquals(55, center(icon))
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-213dpi")
    fun activityHintWrapsAtTheSameWordAsGecko() {
        val root = panel()
        val hint = descendants(root).filterIsInstance<TextView>().single {
            it.text.toString() == HaText.ui("ui.panel.logbook.no_targets")
        }
        assertEquals("narrow it down.", hint.text.substring(hint.layout.getLineStart(1)).trim())
        assertEquals(346, hint.width)
        assertEquals(listOf(224, 253), baselines("ui.panel.logbook.no_targets"))
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-213dpi")
    fun selectedSourcesKeepTheirFractionalRowHeights() {
        val ids = listOf("light.one", "light.two", "light.three", "light.four")
        val root = panel(path = "/logbook?entity_id=" + ids.joinToString(","))
        val labels = descendants(root).filterIsInstance<TextView>().filter { it.text.toString() in ids }.toList()
        // The two bars, picker padding, hairline and 32px summary put the first row at
        // (112 + 16 + 32) * 60/45 + 1. Each 56px target then adds 74 and two thirds.
        val rows = labels.map { it.parent.parent as View }
        assertEquals(listOf(214, 289, 364, 438), rows.map { dev.glassworks.engine.vitro.cards.GeckoSnap.topIn(it, root) })
        for (label in labels) {
            val rect = Rect(0, 0, label.width, label.height)
            root.offsetDescendantRectToMyCoords(label, rect)
            assertEquals(97, rect.left)
        }
    }

    @Test fun theHintUsesTheInheritedLineHeightAroundItsCenter() {
        assertEquals(listOf(251, 285), baselines("ui.panel.logbook.no_targets"))
    }

    private fun inkCenter(view: View): Pair<Float, Float> {
        val size = view.width
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        // The fill has no red. Weight by the white ink, including its antialiased edges.
        var total = 0
        var xSum = 0
        var ySum = 0
        for (y in 0 until size) for (x in 0 until size) {
            val weight = Color.red(bitmap.getPixel(x, y))
            total += weight
            xSum += x * weight
            ySum += y * weight
        }
        return xSum.toFloat() / total to ySum.toFloat() / total
    }

    @Test fun theCountIsCenteredInTheBadgeInBothDirections() {
        val info = activity.applicationInfo
        val flags = info.flags
        fun digitCenter(direction: Int): Float {
            val badge = filterBadge(testContext(activity), 2)
            val row = FrameLayout(activity).apply {
                layoutDirection = direction
                textDirection = if (direction == View.LAYOUT_DIRECTION_RTL) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
                addView(badge)
            }
            row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)
            assertEquals(24, badge.width)
            assertEquals(direction, badge.layoutDirection)
            return inkCenter(badge).first
        }
        try {
            info.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            val center = digitCenter(View.LAYOUT_DIRECTION_LTR)
            // On the wide Activity crop the badge starts at 189 and the 2 is centered at 201.10.
            assertEquals(12.10f, center, 0.35f)
            assertEquals(center, digitCenter(View.LAYOUT_DIRECTION_RTL), 0.01f)
        } finally {
            info.flags = flags
        }
    }

    @Test fun theTickIsCenteredInsideTheOddSizedIconBox() {
        val box = HaCheckbox(testContext(activity), checked = true, mixed = false)
        box.layout(0, 0, 30, 30)
        val (x, y) = inkCenter(box)
        assertEquals(15.28f, x, 0.3f)
        assertEquals(16.59f, y, 0.3f)
    }

    private fun picker(dark: Boolean, vars: Map<String, String> = emptyMap(), sheet: Boolean = true): TargetPickerView {
        val ctx = testContext(activity, theme = testTheme(dark).copy(vars = vars))
        val states = mapOf(
            "light.ceiling" to JSONObject("""{"state":"on","attributes":{"brightness":200}}"""),
            "light.rgb" to JSONObject("""{"state":"on","attributes":{"rgb_color":[20,40,60]}}"""),
            "light.island" to JSONObject("""{"state":"off","attributes":{}}"""),
            "switch.lost" to JSONObject("""{"state":"unavailable","attributes":{}}"""),
            "switch.coffee" to JSONObject("""{"state":"on","attributes":{}}"""),
        )
        val inputs = TargetPickerItems.Inputs(states, JSONObject(), JSONObject(), JSONObject(), JSONObject(),
            JSONArray(), emptyMap(), { key, _ -> key })
        return TargetPickerView(ctx, sheet, null, { inputs }, { _, _ -> }, {})
    }

    @Test fun targetListFadesOnlyAtEdgesThatHaveMoreRows() {
        for (sheet in listOf(true, false)) {
            val list = picker(false, mapOf("ha-color-shadow-scrollable-fade" to "#ff0000"), sheet).rowList
            val width = View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY)
            val height = View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY)
            fun edge(y: Int): Int {
                list.measure(width, height)
                list.layout(0, 0, 420, 120)
                val bitmap = Bitmap.createBitmap(420, 120, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                list.draw(Canvas(bitmap))
                return Color.green(bitmap.getPixel(4, y))
            }
            assertTrue(edge(0) > 100)
            assertTrue(edge(119) < 30)
            list.setSelection(list.count - 1)
            assertTrue(edge(0) < 30)
            assertTrue(edge(119) > 100)
        }
    }

    @Test fun pickerPopoverUsesTheQuietBorderOnlyOnTheOuterPixel() {
        // HA 20261125.1 wa.globals.ts:62–63. At 1.5× the popover starts at x24, the fill at x25.
        fun check(dark: Boolean, expected: Int, vars: Map<String, String> = emptyMap(), sheet: Boolean = false) {
            val surface = picker(dark, vars, sheet).sheetSurface
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            surface.background.setBounds(0, 0, 96, 96)
            surface.background.draw(Canvas(bitmap))
            for (edge in listOf(0, 95)) {
                assertEquals(expected, bitmap.getPixel(edge, 48))
                assertEquals(expected, bitmap.getPixel(48, edge))
            }
            assertEquals(testTheme(dark).cardBackgroundColor, bitmap.getPixel(1, 48))
        }
        check(true, Color.rgb(94, 94, 94))
        check(false, Color.rgb(230, 230, 230))
        check(true, Color.rgb(18, 52, 86), mapOf("ha-color-border-neutral-quiet" to "#123456"))
        val overrides = mapOf("wa-color-surface-border" to "#456789", "ha-color-border-neutral-quiet" to "#123456")
        check(false, Color.rgb(69, 103, 137), overrides)
        check(false, testTheme(false).cardBackgroundColor, overrides, sheet = true)
    }

    @Test fun pickerBadgesUseTheLightColorAndBrightness() {
        for (dark in listOf(false, true)) {
            val picker = picker(dark)
            // #2188: Ceiling in history-panel-picker, GeckoView at 1.5x. Amber at brightness 200.
            assertEquals(Color.rgb(227, 172, 6), picker.rowIcon("light.ceiling")!!.second)
            assertEquals(Color.rgb(20, 40, 60), picker.rowIcon("light.rgb")!!.second)
        }
    }

    @Test fun pickerBadgesInheritTheStartColorForInactiveLightsAndActiveSwitches() {
        val picker = picker(false)
        for (id in listOf("light.island", "switch.coffee")) {
            assertEquals(id, testTheme(false).secondaryTextColor, picker.rowIcon(id)!!.second)
        }
    }

    @Test fun pickerUnavailableBadgeTakesItsOwnThemeColor() {
        val picker = picker(true, mapOf("state-unavailable-color" to "#987654"))
        assertEquals(0xFF987654.toInt(), picker.rowIcon("switch.lost")!!.second)
    }

    @Test fun pickerSeparatorDrawsTwoOnePixelBordersInTheQuietColor() {
        for (dark in listOf(false, true)) {
            val chips = (picker(dark).chipsRow as ViewGroup).getChildAt(0) as ViewGroup
            val divider = chips.getChildAt(3)
            val ink = (divider.background as ColorDrawable).color
            assertEquals(if (dark) 0xFF5E5E5E.toInt() else 0xFFE6E6E6.toInt(), ink)
            assertEquals(2, divider.layoutParams.width)
            assertEquals(50, divider.layoutParams.height)
        }
    }

    @Test fun pickerSaysWhenThereIsNothingToPick() {
        val picker = picker(false)
        fun row(): View { picker.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)); return picker.rowList.adapter.getView(0, null, picker.rowList) }
        picker.type(" zebra ")
        assertEquals(listOf<TargetPickerItems.Row>(TargetPickerItems.Row.Nothing("zebra")), picker.shownRows)
        val text = descendants(row()).filterIsInstance<TextView>().single().text as android.text.Spanned
        assertEquals("No target found for \u2018zebra\u2019", text.toString())
        val bold = text.getSpans(0, text.length, dev.glassworks.engine.vitro.cards.MdTypefaceSpan::class.java).single()
        assertEquals("\u2018zebra\u2019", text.substring(text.getSpanStart(bold), text.getSpanEnd(bold)))
        assertEquals("mdi:magnify", descendants(row()).filterIsInstance<MdiIconView>().single().icon)
        assertEquals("read as one, like the other rows", text.toString(), row().contentDescription)
        assertEquals("it takes no tap", false, picker.rowList.adapter.isEnabled(0))
        assertEquals("nor Enter", false, picker.pickActive())
        picker.type("light")
        assertTrue(picker.shownRows.none { it is TargetPickerItems.Row.Nothing })
        val none = TargetPickerItems.rows(TargetPickerItems.Inputs(emptyMap(), JSONObject(), JSONObject(), JSONObject(), JSONObject(), JSONArray(), emptyMap(), { key, _ -> key }), "")
        assertEquals("a home without any", listOf<TargetPickerItems.Row>(TargetPickerItems.Row.Nothing("")), none)
    }

    @Test fun pickerPlaceholderUsesTheInputNeutralInBothThemes() {
        fun hint(picker: TargetPickerView) = descendants(picker.searchField).filterIsInstance<EditText>().single().currentHintTextColor
        for (dark in listOf(false, true)) assertEquals(0xFF989898.toInt(), hint(picker(dark)))
        val vars = mapOf("ha-color-neutral-60" to "var(--hint)", "hint" to "#456789")
        assertEquals(0xFF456789.toInt(), hint(picker(false, vars)))
    }

    @Test fun pickerSearchCentersTheHintAndMagnifierLikeTheSourcesFilter() {
        val field = picker(false).searchField
        field.measure(View.MeasureSpec.makeMeasureSpec(852, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY))
        field.layout(0, 0, 852, 60)
        val input = descendants(field).filterIsInstance<EditText>().single()
        val magnifier = descendants(field).filterIsInstance<MdiIconView>().single { it.icon == "mdi:magnify" }
        assertEquals(37 to 17, (input.top + input.baseline) to magnifier.top)
    }

    private fun searchField(kind: RecorderFilterView.Kind, query: String, vars: Map<String, String> = emptyMap()): ViewGroup {
        val state = RecorderFilterView.State(kind, emptySet(), query)
        val ctx = testContext(activity, theme = testTheme(false).copy(vars = vars))
        val filter = RecorderFilterView(ctx, emptyList(), state, null, false,
            java.util.concurrent.Executor { it.run() }, { error("Unexpected handoff") }, {})
        filter.measure(View.MeasureSpec.makeMeasureSpec(509, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY))
        filter.layout(0, 0, 509, 360)
        return filter.getChildAt(0) as ViewGroup
    }

    // #2322, GeckoView at hdpi. The 40 CSS px field starts at y=258 in History, y=652 in Activity.
    @Test fun searchHintAndQueryShareTheGeckoBaseline() {
        for ((kind, query) in listOf(RecorderFilterView.Kind.TYPE to "", RecorderFilterView.Kind.INTEGRATIONS to "phil")) {
            val field = searchField(kind, query)
            val input = descendants(field).filterIsInstance<EditText>().single()
            assertEquals(60, field.height)
            assertEquals(37, input.top + input.baseline)
            assertEquals(query.length, input.selectionStart)
        }
    }

    @Test fun searchMagnifierRoundsItsHalfPixelInsetDownThePage() {
        val field = searchField(RecorderFilterView.Kind.TYPE, "")
        val magnifier = descendants(field).filterIsInstance<MdiIconView>().single { it.icon == "mdi:magnify" }
        assertEquals(27, magnifier.height)
        assertEquals(17, magnifier.top)
    }

    private fun clearInk(clear: MdiIconView): Rect {
        val image = Bitmap.createBitmap(clear.width, clear.height, Bitmap.Config.ARGB_8888)
        clear.draw(Canvas(image))
        val bounds = Rect()
        for (y in 0 until image.height) for (x in 0 until image.width) {
            if (Color.alpha(image.getPixel(x, y)) > 96) bounds.union(x, y, x + 1, y + 1)
        }
        return bounds
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-200dpi")
    fun clearIconKeepsItsFractionalSizeUntilTheInsetIsRounded() {
        val field = searchField(RecorderFilterView.Kind.INTEGRATIONS, "phil")
        val clear = descendants(field).filterIsInstance<MdiIconView>().single { it.icon == "mdi:close" }
        // A 22.5px glyph in 30x50 has 3.75px and 13.75px insets. Snap to (4, 14).
        val bounds = clearInk(clear)
        assertEquals(15.25f, bounds.exactCenterX(), 0.25f)
        assertEquals(25.25f, bounds.exactCenterY(), 0.25f)
    }

    @Test fun searchClearInkIsSnappedInsideTheFullHitTarget() {
        val field = searchField(RecorderFilterView.Kind.INTEGRATIONS, "phil")
        val clear = descendants(field).filterIsInstance<MdiIconView>().single { it.icon == "mdi:close" }
        assertEquals(36, clear.width)
        assertEquals(60, clear.height)
        val bounds = clearInk(clear)
        // Ink covers x=459..473, y=675..689 in the wide Activity capture.
        assertEquals(466.5f, 12 + clear.left + bounds.exactCenterX(), 0f)
        assertEquals(682.5f, 652 + clear.top + bounds.exactCenterY(), 0f)
    }

    @Test fun integrationRowsDrawTheSelectedDomainWithTheSnappedTick() {
        val options = RecorderIntegrations(
            org.json.JSONArray("""[{"domain":"demo","name":"Demo"},{"domain":"hue","name":"Hue"}]"""),
            null, java.util.Locale.ENGLISH,
        )
        val state = RecorderFilterView.State(RecorderFilterView.Kind.INTEGRATIONS, emptySet(), options = options)
        val filter = RecorderFilterView(testContext(activity), listOf("hue"), state, null, false,
            java.util.concurrent.Executor { it.run() }, { error("Unexpected handoff") }, {})
        activity.setContentView(filter)
        filter.measure(View.MeasureSpec.makeMeasureSpec(509, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY))
        filter.layout(0, 0, 509, 360)

        fun checkbox(domain: String): HaCheckbox {
            val row = descendants(filter).single { it.tag == domain }
            return descendants(row).filterIsInstance<HaCheckbox>().single()
        }
        val selected = checkbox("hue")
        assertEquals(30, selected.width)
        assertEquals(30, selected.height)
        val (x, y) = inkCenter(selected)
        assertEquals(15.28f, x, 0.3f)
        assertEquals(16.59f, y, 0.3f)
        val empty = Bitmap.createBitmap(30, 30, Bitmap.Config.ARGB_8888)
        checkbox("demo").draw(Canvas(empty))
        assertEquals(Color.TRANSPARENT, empty.getPixel(15, 15))
    }

    @Test fun fractionalIconSizesDoNotSnapLikeOddWholePixels() {
        for ((dpi, fontScale) in listOf(240 to 1.2f, 200 to 1f, 213 to 1f, 360 to 1f)) {
            val context = activity.createConfigurationContext(Configuration().apply { densityDpi = dpi })
            val ctx = testContext(context, theme = testTheme().copy(fontScale = fontScale))
            val box = HaCheckbox(ctx, checked = true, mixed = false)
            val side = ctx.px(20f)
            box.layout(0, 0, side, side)
            // The tick occupies 14 of the 16 SVG units. Its ink sits just under one unit
            // left of center when the unsnapped origin is retained.
            val unit = 14f * ctx.dp * fontScale * 0.9f / 16
            val (x, _) = inkCenter(box)
            assertEquals("dpi=$dpi scale=$fontScale", (side - 1) / 2f - unit, x, 0.55f)
        }
    }
}
