/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.view.View
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.LogbookPanelView
import dev.glassworks.engine.vitro.panels.NativePanels
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Rule

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class RecorderTitleTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    @Test fun bothTitlesUseTheLogicalStartOnEitherSideOfTheNarrowBreakpoint() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val ctx = testContext(activity)
        for (name in listOf("history", "logbook")) {
            for ((width, start) in listOf(870 to 68, 871 to 84)) {
                val wide = width > NativePanels.NARROW_MAX_CSS
                val query = HistoryQuery.of("/$name", 0)
                for (rtl in listOf(false, true)) {
                    val panel = if (query.isLogbook) LogbookPanelView(ctx, query, {}, {}, {}, wide)
                        else HistoryPanelView(ctx, query, {}, {}, {}, wide)
                    panel.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
                    panel.layout(0, 0, width, 640)
                    val matches = ArrayList<View>()
                    panel.findViewsWithText(matches, HaText.ui("panel.$name"), View.FIND_VIEWS_WITH_TEXT)
                    val title = matches.first()
                    assertEquals("$name at $width px, rtl=$rtl", start, if (rtl) width - title.right else title.left)
                }
            }
        }
    }

    @Test fun activeFilterHeaderClearIconUsesSixteenPxEndInset() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx = testContext(activity)
        val query = HistoryQuery.of("/history", 0).copy(
            filters = dev.glassworks.engine.vitro.panels.RecorderFilters(types = listOf("binary_sensor/door")),
        )
        val panel = HistoryPanelView(ctx, query, {}, {}, {}, wide = true)
        activity.setContentView(panel)
        panel.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 1080, 720)
        val pane = panel.sourcesPaneView as android.view.ViewGroup
        val clearDesc = HaText.ui("ui.components.subpage-data-table.clear_filter")
        val typeMatches = ArrayList<View>()
        pane.findViewsWithText(typeMatches, HaText.ui("ui.components.filter-entity-types.caption"), View.FIND_VIEWS_WITH_TEXT)
        val typeRow = typeMatches.first().parent as android.view.ViewGroup
        val clearBtn = (0 until typeRow.childCount).map(typeRow::getChildAt).first { it.contentDescription?.toString() == clearDesc }
        assertEquals("8 px row padding + 8 px marginEnd matching ha-filter-entity-types.ts", 16, typeRow.width - clearBtn.right)
    }

    @Test fun toolbarIs56PxTallAndDoesNotClipFilterBadge() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx = testContext(activity)
        val query = HistoryQuery.of("/history", 0).copy(
            filters = dev.glassworks.engine.vitro.panels.RecorderFilters(types = listOf("binary_sensor/door")),
        )
        val panel = HistoryPanelView(ctx, query, {}, {}, {}, wide = false)
        panel.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 720, 1280)
        val bar = panel.toolbarChromeView as android.view.ViewGroup
        assertEquals("ha-panel-history .toolbar is 56 px tall including its bottom border", 56, bar.height)
        val scroller = (0 until bar.childCount).map(bar::getChildAt).filterIsInstance<android.widget.HorizontalScrollView>().single()
        val row = scroller.getChildAt(0) as android.view.ViewGroup
        assertEquals("toolbar container must not clip the -4 px filter badge", false, bar.clipChildren)
        assertEquals("HorizontalScrollView must not clip the -4 px filter badge", false, scroller.clipChildren)
        assertEquals("toolbar row must not clip the -4 px filter badge", false, row.clipChildren)
    }

    @Test fun targetPickerSearchShowsClearButtonOnlyWhenNonEmpty() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx = testContext(activity)
        val picker = dev.glassworks.engine.vitro.panels.TargetPickerView(
            ctx = ctx,
            sheet = true,
            anchor = null,
            inputs = {
                dev.glassworks.engine.vitro.panels.TargetPickerItems.Inputs(
                    states = emptyMap(),
                    entities = org.json.JSONObject(),
                    devices = org.json.JSONObject(),
                    areas = org.json.JSONObject(),
                    floors = org.json.JSONObject(),
                    labels = org.json.JSONArray(),
                    configEntryDomains = emptyMap(),
                    localize = { key, _ -> key },
                )
            },
            onPick = { _, _ -> },
            onClose = {},
        )
        val field = picker.searchField as android.view.ViewGroup
        val edit = (0 until field.childCount).map(field::getChildAt).filterIsInstance<android.widget.EditText>().single()
        val clear = (0 until field.childCount).map(field::getChildAt).lastOrNull { it !== edit && it.isClickable }
        org.junit.Assert.assertNotNull("ha-input-search clear button should be present", clear)
        assertEquals(View.GONE, clear!!.visibility)
        edit.setText("kit")
        assertEquals(View.VISIBLE, clear.visibility)
        clear.performClick()
        assertEquals("", edit.text.toString())
        assertEquals(View.GONE, clear.visibility)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun targetPickerPopoverDrawsMediumShadowAndQuietHighlight() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val baseCtx = testContext(activity)
        val darkTheme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(
            dev.glassworks.engine.vitro.theme.ThemeCatalog(), dark = true,
        )
        val darkCtx = dev.glassworks.engine.vitro.ui.VitroCardContext(
            baseCtx.session, baseCtx.scope.withTheme(darkTheme),
        )
        val states = mapOf("light.kitchen" to org.json.JSONObject().put("state", "on").put("attributes", org.json.JSONObject().put("friendly_name", "Ceiling")))
        val picker = dev.glassworks.engine.vitro.panels.TargetPickerView(
            ctx = darkCtx,
            sheet = false,
            anchor = android.graphics.Rect(16, 200, 140, 240),
            inputs = {
                dev.glassworks.engine.vitro.panels.TargetPickerItems.Inputs(
                    states = states,
                    entities = org.json.JSONObject(),
                    devices = org.json.JSONObject(),
                    areas = org.json.JSONObject(),
                    floors = org.json.JSONObject(),
                    labels = org.json.JSONArray(),
                    configEntryDomains = emptyMap(),
                    localize = { key, _ -> key },
                )
            },
            onPick = { _, _ -> },
            onClose = {},
        )
        picker.type("cei")
        val itemIdx = picker.shownRows.indexOfFirst { it is dev.glassworks.engine.vitro.panels.TargetPickerItems.Row.Item }
        val rowView = picker.rowList.adapter.getView(itemIdx, null, picker.rowList)
        val bg = (rowView.background as? android.graphics.drawable.ColorDrawable)?.color
        assertEquals("highlighted picker row uses ha-color-fill-neutral-quiet-hover (#202020)", 0xFF202020.toInt(), bg)

        // Popover draws --ha-box-shadow-m via DialogShadow (not hardware-only elevation, which paints nothing on software canvas).
        val lightTheme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(
            dev.glassworks.engine.vitro.theme.ThemeCatalog(), dark = false,
        )
        val lightCtx = dev.glassworks.engine.vitro.ui.VitroCardContext(
            darkCtx.session, darkCtx.scope.withTheme(lightTheme),
        )
        val lightPicker = dev.glassworks.engine.vitro.panels.TargetPickerView(
            ctx = lightCtx,
            sheet = false,
            anchor = android.graphics.Rect(16, 200, 140, 240),
            inputs = {
                dev.glassworks.engine.vitro.panels.TargetPickerItems.Inputs(
                    states = emptyMap(),
                    entities = org.json.JSONObject(),
                    devices = org.json.JSONObject(),
                    areas = org.json.JSONObject(),
                    floors = org.json.JSONObject(),
                    labels = org.json.JSONArray(),
                    configEntryDomains = emptyMap(),
                    localize = { key, _ -> key },
                )
            },
            onPick = { _, _ -> },
            onClose = {},
        )
        lightPicker.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        lightPicker.layout(0, 0, 1080, 720)
        val bmp = android.graphics.Bitmap.createBitmap(1080, 720, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        canvas.drawColor(android.graphics.Color.WHITE)
        lightPicker.draw(canvas)
        val belowY = lightPicker.sheetSurface.bottom + 3
        val farY = lightPicker.sheetSurface.bottom + 18
        val midX = (lightPicker.sheetSurface.left + lightPicker.sheetSurface.right) / 2
        val shadowPx = bmp.getPixel(midX, belowY)
        org.junit.Assert.assertNotEquals("popover must draw --ha-box-shadow-m below surface", android.graphics.Color.WHITE, shadowPx)
        // Verify medium=true layer set specifically (medium=false draws deeper/darker --ha-box-shadow-l layers).
        fun renderWithShadow(medium: Boolean): android.graphics.Bitmap {
            val ref = android.graphics.Bitmap.createBitmap(1080, 720, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(ref)
            c.drawColor(android.graphics.Color.WHITE)
            dev.glassworks.engine.vitro.cards.DialogShadow(
                dark = false,
                dp = lightCtx.dp,
                radiusPx = 8f * lightCtx.dp,
                medium = medium,
            ).draw(c, lightPicker.sheetSurface)
            return ref
        }
        val medRef = renderWithShadow(medium = true)
        val largeRef = renderWithShadow(medium = false)
        assertEquals("popover shadow at +3 px matches --ha-box-shadow-m", medRef.getPixel(midX, belowY), shadowPx)
        assertEquals("popover shadow at +18 px matches --ha-box-shadow-m", medRef.getPixel(midX, farY), bmp.getPixel(midX, farY))
        org.junit.Assert.assertNotEquals(
            "medium=false (--ha-box-shadow-l) must differ from medium=true at +18 px",
            largeRef.getPixel(midX, farY),
            bmp.getPixel(midX, farY),
        )
        assertEquals("API 28+ uses DialogShadow without double elevation", 0f, lightPicker.sheetSurface.elevation, 0.01f)
    }

    @Test
    @Config(sdk = [27])
    fun targetPickerPopoverKeepsElevationFallbackBeforeApi28() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx = testContext(activity)
        val picker = dev.glassworks.engine.vitro.panels.TargetPickerView(
            ctx = ctx,
            sheet = false,
            anchor = android.graphics.Rect(16, 200, 140, 240),
            inputs = {
                dev.glassworks.engine.vitro.panels.TargetPickerItems.Inputs(
                    states = emptyMap(),
                    entities = org.json.JSONObject(),
                    devices = org.json.JSONObject(),
                    areas = org.json.JSONObject(),
                    floors = org.json.JSONObject(),
                    labels = org.json.JSONArray(),
                    configEntryDomains = emptyMap(),
                    localize = { key, _ -> key },
                )
            },
            onPick = { _, _ -> },
            onClose = {},
        )
        picker.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        picker.layout(0, 0, 1080, 720)
        // On an API 23-27 hardware canvas, DialogShadow returns early without drawing shadow layers; surface.elevation must carry the shadow.
        var shadowLayerDraws = 0
        val hwCanvas = object : android.graphics.Canvas() {
            override fun isHardwareAccelerated(): Boolean = true
            override fun drawRoundRect(rect: android.graphics.RectF, rx: Float, ry: Float, paint: android.graphics.Paint) {
                shadowLayerDraws++
                super.drawRoundRect(rect, rx, ry, paint)
            }
            override fun drawBitmap(bitmap: android.graphics.Bitmap, src: android.graphics.Rect?, dst: android.graphics.RectF, paint: android.graphics.Paint?) {
                shadowLayerDraws++
                super.drawBitmap(bitmap, src, dst, paint)
            }
        }
        dev.glassworks.engine.vitro.cards.DialogShadow(
            dark = ctx.theme.dark,
            dp = ctx.dp,
            radiusPx = 8f * ctx.dp,
            medium = true,
        ).draw(hwCanvas, picker.sheetSurface)
        assertEquals("DialogShadow skips hardware canvas below API 28", 0, shadowLayerDraws)
        assertEquals("pre-API 28 keeps elevation fallback when DialogShadow skips hardware canvas", 8f * ctx.dp, picker.sheetSurface.elevation, 0.01f)
        org.junit.Assert.assertTrue("rounded background provides outline for RenderThread elevation shadow",
            picker.sheetSurface.background is android.graphics.drawable.GradientDrawable)
    }
}
