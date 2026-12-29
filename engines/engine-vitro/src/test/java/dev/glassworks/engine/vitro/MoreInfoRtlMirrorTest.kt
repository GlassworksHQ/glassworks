/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.text.Layout
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.MoreInfoClimateView
import dev.glassworks.engine.vitro.cards.MoreInfoCoverView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoSheetHeader
import dev.glassworks.engine.vitro.cards.MoreInfoStateCard
import dev.glassworks.engine.vitro.cards.MoreInfoVacuumView
import dev.glassworks.engine.vitro.cards.SelectFlow
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * More Info RTL mirroring (#3047) and select menu RTL text offsets (#2292).
 *
 * Intentionally does NOT set FLAG_SUPPORTS_RTL: real panels lack supportsRtl, so Android keeps
 * every view's layoutDirection LTR and only HA's profile language says the page is right to left.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoRtlMirrorTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val previousLocale = HaLocale.current

    @After fun tearDown() {
        HaLocale.set(previousLocale, notify = false)
        HaDisplay.reset()
        HaText.reset()
    }

    private fun ctx(lang: String, touch: Boolean = false, user: JSONObject = JSONObject()): VitroCardContext {
        HaLocale.set(previousLocale.copy(language = lang), notify = false)
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), false),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            touch = touch, haUser = { user },
        )
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun leftIn(v: View, root: View): Int {
        var left = 0
        var cur: View = v
        while (cur !== root) {
            left += cur.left
            cur = cur.parent as View
        }
        return left
    }

    private fun drawnBaseline(t: GeckoCutText, root: View): Int {
        val shift = t.lineBoxShiftPx
        // drawOnLineBox translates by (extendedPaddingTop + shift) with no TextView centering offset.
        return topIn(t, root) + if (shift != 0) t.extendedPaddingTop + t.layout.getLineBaseline(0) + shift else t.baseline
    }

    private fun topIn(v: View, root: View): Int {
        var top = 0
        var cur: View = v
        while (cur !== root) {
            top += cur.top
            cur = cur.parent as View
        }
        return top
    }

    private fun layout(v: View, w: Int, h: Int) {
        v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    private fun climateState() = EntityState(
        "climate.living_room", "cool",
        mapOf(
            "friendly_name" to "Living Room",
            "hvac_modes" to listOf("off", "cool"),
            "preset_modes" to listOf("none", "eco"),
            "fan_modes" to listOf("auto", "low"),
            "min_temp" to 16.0, "max_temp" to 30.0,
            "temperature" to 24.0, "current_temperature" to 26.0,
            "supported_features" to (1 or 8 or 16),
        ),
    )

    @Test fun selectRowsMirrorTheBadgeAndArrowButKeepTheOptionLeftAligned() {
        for (domain in listOf("select", "input_select")) {
            for (lang in listOf("en", "he")) {
                val rtl = lang == "he"
                val c = ctx(lang)
                val options = listOf("2. Cotton", "ערב")
                val row = MoreInfoStateCard(c, "$domain.program")
                for (option in options) {
                    row.bind(EntityState("$domain.program", option, mapOf("options" to options)))
                    layout(row, 640, c.px(48f))
                    val line = row.getChildAt(0) as ViewGroup
                    val badge = line.getChildAt(0)
                    val menu = line.getChildAt(1) as ViewGroup
                    val value = menu.getChildAt(0) as TextView
                    val arrow = menu.getChildAt(1)
                    assertEquals("badge at inline start", if (rtl) line.width else badge.width, badge.right)
                    assertEquals("menu at inline end", if (rtl) 0 else line.width - menu.width, menu.left)
                    assertEquals(c.px(8f), if (rtl) badge.left - menu.right else menu.left - badge.right)
                    assertEquals("arrow at inline end", c.px(10f), if (rtl) arrow.left else menu.width - arrow.right)
                    assertEquals(c.px(10f), if (rtl) value.left - arrow.right else arrow.left - value.right)
                    assertEquals(option, value.text.toString())
                    assertEquals(if (rtl) Layout.DIR_RIGHT_TO_LEFT else Layout.DIR_LEFT_TO_RIGHT, value.layout.getParagraphDirection(0))
                    assertEquals("physical text-align: left", 0f, value.layout.getLineLeft(0), 1f)
                }
            }
        }
    }

    @Test fun selectBadgeKeepsItsIconInsetFromTheInlineStart() {
        // At 1.5× the 580 CSS px dialog leaves 798 px for the row. GeckoView puts the spare
        // pixel of the 55 px badge after the 36 px icon, on the left in Hebrew (b564 and b565).
        for (domain in listOf("select", "input_select")) {
            for (lang in listOf("en", "he")) {
                val c = ctx(lang)
                val row = MoreInfoStateCard(c, "$domain.program")
                row.bind(EntityState("$domain.program", "Cotton", mapOf("options" to listOf("Cotton"))))
                for ((width, inset) in listOf(496 to 8, 798 to 9, 496 to 8)) {
                    layout(row, width, c.px(48f))
                    val line = row.getChildAt(0) as ViewGroup
                    val badge = line.getChildAt(0) as ViewGroup
                    val icon = badge.getChildAt(0)
                    val left = leftIn(icon, line)
                    assertEquals("$domain $lang at $width", inset, if (lang == "he") width - left - icon.width else left)
                }
            }
        }
    }

    @Test fun historyIsALocalizedNavigationButton() {
        val context = ctx("fr")
        HaText.install("fr", mapOf("ui.dialogs.more_info_control.history" to "Historique"))
        val header = MoreInfoSheetHeader(context, true, { false }, {}, {})
        activity.setContentView(header.bar)
        showWindow(activity.window.decorView)
        val node = header.historyButton.createAccessibilityNodeInfo()
        assertEquals("Historique", node.contentDescription)
        assertEquals("android.widget.Button", node.className.toString())
        assertTrue(!node.isCheckable)
    }

    @Test fun headerMirrorsCloseAndHistoryInRtlWithoutSupportsRtl() {
        val rtl = MoreInfoSheetHeader(ctx("he"), wideHeader = true, isShowingHistory = { false }, onClose = {}, onHistory = {})
        assertEquals(View.LAYOUT_DIRECTION_LTR, rtl.bar.layoutDirection)
        layout(rtl.bar, 870, 102)
        assertTrue(
            "Hebrew header must place close button to the right of history (close=${rtl.closeButton.left}, history=${rtl.historyButton.left})",
            rtl.closeButton.left > rtl.historyButton.left,
        )

        val ltr = MoreInfoSheetHeader(ctx("en"), wideHeader = true, isShowingHistory = { false }, onClose = {}, onHistory = {})
        layout(ltr.bar, 870, 102)
        assertTrue(
            "English header must place close button to the left of history (close=${ltr.closeButton.left}, history=${ltr.historyButton.left})",
            ltr.closeButton.left < ltr.historyButton.left,
        )
    }

    @Test fun adminBreadcrumbFitsOnTheLeftAndFollowsPageDirectionWithoutChangingWidth() {
        val header = MoreInfoSheetHeader(ctx("en", user = JSONObject().put("is_admin", true)), true, { false }, {}, {})
        val state = EntityState("light.desk", "on", mapOf("friendly_name" to "Kitchen"))
        header.setTitle(state.entityId, state, "Desk")
        val crumb = all(header.bar).filterIsInstance<TextView>().single { it.text.toString() == "Kitchen" }
        fun checkButton(edge: Int) {
            layout(header.bar, 870, 102)
            val lp = crumb.layoutParams as FrameLayout.LayoutParams
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, lp.width)
            assertEquals(edge, lp.gravity)
            val column = crumb.parent as FrameLayout
            assertTrue(crumb.width < column.width)
            assertEquals(if (edge == Gravity.LEFT) 0 else column.width - crumb.width, crumb.left)
        }
        checkButton(Gravity.LEFT)
        HaLocale.set(previousLocale.copy(language = "he"), notify = false)
        header.applyBreadcrumbStyle()
        checkButton(Gravity.RIGHT)
        HaLocale.set(previousLocale.copy(language = "en"), notify = false)
        header.applyBreadcrumbStyle()
        checkButton(Gravity.LEFT)
    }

    @Test fun hebrewHeaderKeepsNumberedNamesInPageOrderWhenTheUserArrives() {
        val user = JSONObject()
        val header = MoreInfoSheetHeader(ctx("he", user = user), true, { false }, {}, {})
        val state = EntityState("light.desk", "on", mapOf("friendly_name" to "2. Kitchen"))
        header.setTitle(state.entityId, state, "1. Desk")
        layout(header.bar, 870, 102)
        val labels = all(header.bar).filterIsInstance<TextView>()
        val crumb = labels.single { it.text.toString() == "2. Kitchen" }
        val title = labels.single { it.text.toString() == "1. Desk" }
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, title.layout.getParagraphDirection(0))
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, crumb.layout.getParagraphDirection(0))
        assertEquals(title.width.toFloat(), title.layout.getLineRight(0), 1f)
        assertEquals(0f, crumb.layout.getLineLeft(0), 1f)

        user.put("is_admin", true)
        header.applyBreadcrumbStyle()
        layout(header.bar, 870, 102)
        assertEquals("admin button starts at the right", title.right, crumb.right)
        assertTrue("admin breadcrumb fits its content", crumb.width < title.width)
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, crumb.layout.getParagraphDirection(0))

        user.put("is_admin", false)
        header.applyBreadcrumbStyle()
        layout(header.bar, 870, 102)
        assertEquals(title.width, crumb.width)
        assertEquals(0f, crumb.layout.getLineLeft(0), 1f)
    }

    @Test fun climateSteppersPutPlusLeftOfMinusInRtlAndKeepDescriptionsMatched() {
        val s = climateState()
        store.putLocal(s)

        val rtlView = MoreInfoClimateView(ctx("he"), s.entityId).apply { bind(s) }
        layout(rtlView, 870, 1200)
        val rtlFrame = all(rtlView).filterIsInstance<ThermostatDialView>().map { it.parent as FrameLayout }.first { it.visibility == View.VISIBLE }
        val rtlSteps = rtlFrame.getChildAt(1) as LinearLayout
        val rtlFirst = rtlSteps.getChildAt(0)
        val rtlSecond = rtlSteps.getChildAt(1)
        assertEquals("left button must be + in RTL", 1, rtlFirst.tag)
        assertEquals("right button must be - in RTL", -1, rtlSecond.tag)
        assertTrue("plus must sit left of minus in RTL", rtlFirst.left < rtlSecond.left)
        assertEquals(HaText.ui("ui.components.climate-control.temperature_up"), rtlFirst.contentDescription)
        assertEquals(HaText.ui("ui.components.climate-control.temperature_down"), rtlSecond.contentDescription)

        val ltrView = MoreInfoClimateView(ctx("en"), s.entityId).apply { bind(s) }
        layout(ltrView, 870, 1200)
        val ltrFrame = all(ltrView).filterIsInstance<ThermostatDialView>().map { it.parent as FrameLayout }.first { it.visibility == View.VISIBLE }
        val ltrSteps = ltrFrame.getChildAt(1) as LinearLayout
        assertEquals("left button must be - in LTR", -1, ltrSteps.getChildAt(0).tag)
        assertEquals("right button must be + in LTR", 1, ltrSteps.getChildAt(1).tag)
    }

    @Test fun selectFlowLaysOutMenusRightToLeftInRtl() {
        val s = climateState()
        store.putLocal(s)

        val rtlView = MoreInfoClimateView(ctx("he"), s.entityId).apply { bind(s) }
        layout(rtlView, 870, 1200)
        val rtlFlow = all(rtlView).filterIsInstance<SelectFlow>().first()
        val rtlMenus = (0 until rtlFlow.childCount).map { rtlFlow.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        assertEquals(3, rtlMenus.size)
        assertTrue("Mode menu must sit right of Preset in RTL", rtlMenus[0].left > rtlMenus[1].left)
        assertTrue("Preset menu must sit right of Fan in RTL", rtlMenus[1].left > rtlMenus[2].left)

        val ltrView = MoreInfoClimateView(ctx("en"), s.entityId).apply { bind(s) }
        layout(ltrView, 870, 1200)
        val ltrFlow = all(ltrView).filterIsInstance<SelectFlow>().first()
        val ltrMenus = (0 until ltrFlow.childCount).map { ltrFlow.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        assertEquals(3, ltrMenus.size)
        assertTrue("Mode menu must sit left of Preset in LTR", ltrMenus[0].left < ltrMenus[1].left)
        assertTrue("Preset menu must sit left of Fan in LTR", ltrMenus[1].left < ltrMenus[2].left)
    }

    @Test fun coverButtonsMirrorOrderInRtl() {
        val s = EntityState(
            "cover.shade", "open",
            mapOf("friendly_name" to "Shade", "current_position" to 50, "supported_features" to (1 or 2 or 4 or 8)),
        )
        store.putLocal(s)

        val rtlCover = MoreInfoCoverView(ctx("he"), s.entityId, wide = true).apply { update(s) }
        layout(rtlCover, 870, 1000)
        val rtlOpen = all(rtlCover).first { it.contentDescription == HaText.ui("ui.card.cover.open_cover") }
        val rtlClose = all(rtlCover).first { it.contentDescription == HaText.ui("ui.card.cover.close_cover") }
        assertTrue("Open must sit right of Close in RTL", leftIn(rtlOpen, rtlCover) > leftIn(rtlClose, rtlCover))

        val ltrCover = MoreInfoCoverView(ctx("en"), s.entityId, wide = true).apply { update(s) }
        layout(ltrCover, 870, 1000)
        val ltrOpen = all(ltrCover).first { it.contentDescription == HaText.ui("ui.card.cover.open_cover") }
        val ltrClose = all(ltrCover).first { it.contentDescription == HaText.ui("ui.card.cover.close_cover") }
        assertTrue("Open must sit left of Close in LTR", leftIn(ltrOpen, ltrCover) < leftIn(ltrClose, ltrCover))
    }

    @Test fun rtlSelectMenuMatchesGeckoNormalLineBoxesCutMetricsAndLeftOrigin() {
        val c = ctx("he")

        fun measureMenu(widthDp: Float, labelStr: String, valueStr: String): Pair<GeckoCutText, GeckoCutText> {
            val menu = HaControlSelectMenu(c, "mdi:fan", labelStr)
            menu.setLabel(labelStr)
            menu.bind(listOf("v" to valueStr), "v", true)
            val host = FrameLayout(activity)
            host.addView(menu, FrameLayout.LayoutParams(c.px(widthDp), c.px(48f)))
            activity.setContentView(host)
            layout(host, c.px(widthDp), c.px(48f))
            repeat(2) { menu.viewTreeObserver.dispatchOnPreDraw() }
            val texts = all(menu).filterIsInstance<GeckoCutText>()
            return texts[0] to texts[1]
        }

        // Mixed Hebrew/Latin value cut to Latin-only at 120 CSS px keeps hidden Hebrew metrics (baseline 57, not 55).
        val (cutLabel, cutValue) = measureMenu(120f, "מצב מאורר", "Turbo 2 מהירות גבוהה")
        assertEquals("label box height at 12 CSS px / 1.5x", 26, cutLabel.height)
        assertEquals("value box height at 14 CSS px / 1.5x", 30, cutValue.height)
        val cutValueRoot = cutValue.parent.parent as View
        assertEquals("label baseline matches Gecko", 28, drawnBaseline(cutLabel, cutValueRoot))
        assertEquals("cut Latin-only value baseline keeps Hebrew height", 57, drawnBaseline(cutValue, cutValueRoot))
        assertTrue("cut value layout must retain Hebrew descent/ascent height (>=29, got ${cutValue.layout.height})", cutValue.layout.height >= 29)
        assertTrue("left-aligned RTL label shifts right to match Gecko spacing/extent (${cutLabel.textOriginPx})", cutLabel.textOriginPx > 0.5f)

        // Latin-only value ("Auto") uses Roboto's normalLine (28 px, baseline 56) while Hebrew label stays 26 px (baseline 29).
        val (autoLabel, autoValue) = measureMenu(120f, "מצב מאורר", "Auto")
        val autoRoot = autoValue.parent.parent as View
        assertEquals(26, autoLabel.height)
        assertEquals(28, autoValue.height)
        assertEquals(29, drawnBaseline(autoLabel, autoRoot))
        assertEquals(56, drawnBaseline(autoValue, autoRoot))

        // An LTR menu has the lines of its font (a button's `line-height` is `normal`) and no textOriginPx.
        val enCtx = ctx("en")
        val enMenu = HaControlSelectMenu(enCtx, "mdi:fan", "Fan mode")
        enMenu.setLabel("Fan mode")
        enMenu.bind(listOf("v" to "Auto"), "v", true)
        val enHost = FrameLayout(activity)
        enHost.addView(enMenu, FrameLayout.LayoutParams(enCtx.px(120f), enCtx.px(48f)))
        activity.setContentView(enHost)
        layout(enHost, enCtx.px(120f), enCtx.px(48f))
        val (enLabel, enValue) = all(enMenu).filterIsInstance<GeckoCutText>()
        assertEquals(24, enLabel.height)
        assertEquals(28, enValue.height)
        assertEquals(0f, enLabel.textOriginPx, 0f)
        assertEquals(0f, enValue.textOriginPx, 0f)
    }

    @Test @Config(qualifiers = "w360dp-h480dp-port-hdpi")
    fun overflowingRtlSelectRowStartsScrolledRightAndPreservesUserScroll() {
        val s = EntityState(
            "climate.living_room", "cool",
            mapOf(
                "friendly_name" to "Living Room",
                "hvac_modes" to listOf("off", "cool"),
                "preset_modes" to listOf("none", "eco"),
                "fan_modes" to listOf("auto", "low"),
                "swing_modes" to listOf("off", "on"),
                "swing_horizontal_modes" to listOf("off", "on"),
                "min_temp" to 16.0, "max_temp" to 30.0,
                "temperature" to 24.0, "current_temperature" to 26.0,
                "supported_features" to (1 or 8 or 16 or 32 or 512),
            ),
        )
        store.putLocal(s)
        val view = MoreInfoClimateView(ctx("he", touch = true), s.entityId).apply { bind(s) }
        layout(view, 540, 720)
        val scroll = all(view).filterIsInstance<HorizontalScrollView>().first()
        val flow = all(scroll).filterIsInstance<SelectFlow>().first()
        val menus = (0 until flow.childCount).map { flow.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        assertEquals(5, menus.size)
        assertTrue("overflowing RTL select row must start scrolled right (scrollX=${scroll.scrollX})", scroll.scrollX > 0)
        val modeLeft = flow.left + menus[0].left
        assertTrue(
            "Mode menu must be visible on initial RTL open (modeLeft=$modeLeft, scrollX=${scroll.scrollX}, width=${scroll.width})",
            modeLeft >= scroll.scrollX && modeLeft + menus[0].width <= scroll.scrollX + scroll.width,
        )

        // Simulate user scrolling left; subsequent state update and layout must keep their position.
        scroll.scrollTo(0, 0)
        view.bind(s.copy(attributes = s.attributes + ("current_temperature" to 25.0)))
        layout(view, 540, 720)
        assertEquals("user scroll position must be preserved", 0, scroll.scrollX)
    }

    @Test fun vacuumSelectsRowMirrorsInRtlAndKeepsGapOnlyWhenBothShown() {
        val both = EntityState(
            "vacuum.bot", "cleaning",
            mapOf(
                "friendly_name" to "Bot",
                "fan_speed_list" to listOf("quiet", "turbo"),
                "fan_speed" to "quiet",
                "supported_features" to (32 or 16384),
            ),
        )
        store.putLocal(both)

        val rtlView = MoreInfoVacuumView(ctx("he"), both.entityId).apply { update(both) }
        layout(rtlView, 870, 1000)
        val rtlFan = all(rtlView).filterIsInstance<HaControlSelectMenu>().first()
        val rtlRow = rtlFan.parent as LinearLayout
        val rtlAreas = (0 until rtlRow.childCount).map { rtlRow.getChildAt(it) }.first { it !== rtlFan }
        assertTrue("RTL vacuum must place fan speed right of clean areas", rtlFan.left > rtlAreas.left)
        val rtlLp = rtlAreas.layoutParams as LinearLayout.LayoutParams
        assertEquals(18, rtlLp.rightMargin)
        assertEquals(0, rtlLp.leftMargin)

        val onlyAreas = both.copy(attributes = both.attributes - "fan_speed_list" - "fan_speed" + ("supported_features" to 16384))
        rtlView.update(onlyAreas)
        assertEquals(0, (rtlAreas.layoutParams as LinearLayout.LayoutParams).rightMargin)

        val ltrView = MoreInfoVacuumView(ctx("en"), both.entityId).apply { update(both) }
        layout(ltrView, 870, 1000)
        val ltrFan = all(ltrView).filterIsInstance<HaControlSelectMenu>().first()
        val ltrRow = ltrFan.parent as LinearLayout
        val ltrAreas = (0 until ltrRow.childCount).map { ltrRow.getChildAt(it) }.first { it !== ltrFan }
        assertTrue("LTR vacuum must place fan speed left of clean areas", ltrFan.left < ltrAreas.left)
        assertEquals(18, (ltrAreas.layoutParams as LinearLayout.LayoutParams).leftMargin)
    }

    @Test fun fittingLatinFirstValueGetsRtlParagraphDirectionMark() {
        val c = ctx("he")
        for (value in listOf("Turbo 2 (מהירות)", "Auto!")) {
            val menu = HaControlSelectMenu(c, "mdi:fan", "מצב")
            menu.setLabel("מצב")
            menu.bind(listOf("v" to value), "v", true)
            val host = FrameLayout(activity)
            host.addView(menu, FrameLayout.LayoutParams(c.px(160f), c.px(48f)))
            activity.setContentView(host)
            layout(host, c.px(160f), c.px(48f))
            val valueText = all(menu).filterIsInstance<GeckoCutText>()[1]
            assertEquals("text must remain intact for TalkBack", value, valueText.text.toString())
            assertEquals("value should fit without ellipsis: $value", 0, valueText.layout.getEllipsisCount(0))
            assertEquals("fitting Latin-first value must stay RTL: $value", Layout.DIR_RIGHT_TO_LEFT, valueText.layout.getParagraphDirection(0))
        }
    }

    @Test fun setLabelAfterUnmatchedValueKeepsButtonFontInRtl() {
        val c = ctx("he")
        val menu = HaControlSelectMenu(c, "mdi:thermostat", "מצב")
        menu.bind(listOf("cool" to "קירור"), "unmatched", true)
        menu.setLabel("מצב")
        val host = FrameLayout(activity)
        host.addView(menu, FrameLayout.LayoutParams(c.px(120f), c.px(48f)))
        activity.setContentView(host)
        layout(host, c.px(120f), c.px(48f))
        val labelText = all(menu).filterIsInstance<GeckoCutText>()[0]
        // Gecko's button font is 10 pt. At 1.5x that's 20 device px, with 22 above and 6 below in Noto Sans Hebrew.
        assertEquals(20f, labelText.textSize, 0.01f)
        assertEquals(28, labelText.height)
    }

    @Test fun nonHebrewRtlTextUsesFallbackLineSpacingInsteadOfHebrewMetrics() {
        val c = ctx("ar")
        val menu = HaControlSelectMenu(c, "mdi:fan", "الوضع")
        menu.setLabel("الوضع")
        menu.bind(listOf("v" to "Auto"), "v", true)
        val host = FrameLayout(activity)
        host.addView(menu, FrameLayout.LayoutParams(c.px(120f), c.px(48f)))
        activity.setContentView(host)
        layout(host, c.px(120f), c.px(48f))
        val (labelText, valueText) = all(menu).filterIsInstance<GeckoCutText>()
        assertTrue("Arabic label height should be >= Roboto 24 px (got ${labelText.height})", labelText.height >= 24)
        assertEquals("Latin-only value in Arabic should stay at Roboto 28 px, not Hebrew 30 px", 28, valueText.height)
    }

    /**
     * A menu bound again with a value whose cut needs other line metrics (CodeRabbit r4985861298): its cut is made
     * again with the new text's Hebrew metrics, as a new menu's is, not kept from the last measure with "Auto"'s.
     */
    @Test fun reboundRtlMenuCutTakesTheNewValuesHebrewMetrics() {
        val c = ctx("he")
        val options = listOf("a" to "Auto", "t" to "Turbo 2 מהירות גבוהה")
        val menu = HaControlSelectMenu(c, "mdi:fan", "מצב מאורר")
        menu.setLabel("מצב מאורר")
        menu.bind(options, "a", true)
        val host = FrameLayout(activity)
        host.addView(menu, FrameLayout.LayoutParams(c.px(120f), c.px(48f)))
        activity.setContentView(host)
        layout(host, c.px(120f), c.px(48f))
        repeat(2) { menu.viewTreeObserver.dispatchOnPreDraw() }
        menu.bind(options, "t", true)
        layout(host, c.px(120f), c.px(48f))
        repeat(2) { menu.viewTreeObserver.dispatchOnPreDraw() }
        val value = all(menu).filterIsInstance<GeckoCutText>()[1]
        assertEquals(30, value.height)
        assertTrue("the cut keeps the Hebrew text's height (>=29, got ${value.layout.height})", value.layout.height >= 29)
        assertEquals("as a new menu's cut value", 57, drawnBaseline(value, value.parent.parent as View))
    }

    /** The outer .controls centers a fitting .controls-scroll even when the menus inside it use flex-start. */
    @Test @Config(qualifiers = "w360dp-h480dp-port-hdpi")
    fun phoneCentersFittingMenusAndStartsOverflowAtTheLeadingEdge() = checkMenuRows()

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun shortWideSheetCentersEvenThreeMenus() = checkMenuRows()

    private fun checkMenuRows() {
        val fan = EntityState("fan.bedroom", "on", mapOf("percentage_step" to 20, "percentage" to 60,
            "preset_modes" to listOf("auto", "sleep"), "preset_mode" to "auto", "oscillating" to true, "direction" to "forward"))
        val vacuum = EntityState("vacuum.hall", "idle", mapOf("fan_speed_list" to listOf("low", "high"), "fan_speed" to "low"))
        val light = EntityState("light.lamp", "on", mapOf("supported_color_modes" to listOf("brightness"), "effect_list" to listOf("pulse")))
        fun checkRow(state: EntityState, features: Int, count: Int, lang: String) {
            store.putLocal(state.copy(attributes = state.attributes + ("supported_features" to features)))
            val sheet = MoreInfoSheet(ctx(lang, touch = true)) {}
            sheet.show(state.entityId)
            val dm = activity.resources.displayMetrics
            layout(sheet, dm.widthPixels, dm.heightPixels)
            val label = "$lang ${state.entityId} $count"
            val scroll = all(sheet.surface).filterIsInstance<HorizontalScrollView>().single { scroller ->
                all(scroller).any { it is HaControlSelectMenu && it.visibility == View.VISIBLE }
            }
            val row = scroll.getChildAt(0) as ViewGroup
            assertEquals(label, count, (0 until row.childCount).count { row.getChildAt(it).visibility == View.VISIBLE })
            val room = scroll.width - scroll.paddingLeft - scroll.paddingRight
            assertTrue(label, row.width > 0 && room > 0)
            if (row.width <= room) {
                assertEquals(label, 0, scroll.scrollX)
                assertEquals(label, scroll.paddingLeft + (room - row.width) / 2, row.left)
            } else {
                assertEquals(label, if (lang == "he") row.width - room else 0, scroll.scrollX)
            }
            sheet.dismiss()
        }
        for (lang in listOf("en", "he")) {
            checkRow(light, 4, 1, lang)
            checkRow(vacuum, 32, 1, lang)
            checkRow(vacuum, 32 or 16384, 2, lang)
            for (n in 1..3) {
                checkRow(fan, listOf(9, 13, 63)[n - 1], n, lang)
                checkRow(climateState(), listOf(1, 17, 25)[n - 1], n, lang)
            }
        }
    }

    /**
     * A script button whose label Android cuts with its ellipsis (a narrow sheet): in RTL its icon at the right end and
     * the label beside it, never over it (CodeRabbit r4985861292).
     */
    @Test @Config(qualifiers = "w200dp-h640dp-port-hdpi")
    fun anEllipsizedRtlScriptLabelLeavesItsIconAlone() {
        val id = "script.goodnight"
        store.putLocal(EntityState(id, "on", mapOf("friendly_name" to "Goodnight", "current" to 2, "mode" to "queued")))
        val sheet = MoreInfoSheet(ctx("he")) {}
        sheet.show(id)
        val dm = activity.resources.displayMetrics
        layout(sheet, dm.widthPixels, dm.heightPixels)
        val labels = all(sheet.surface).filterIsInstance<TextView>().filter { it.text.toString() == "Cancel all" }
        assertEquals(1, labels.size)
        val label = labels.single()
        val l = label.layout
        assertTrue("the label is cut by Android's ellipsis at this width", l.lineCount != 1 || l.getEllipsisCount(0) != 0)
        val button = label.parent as ViewGroup
        val icon = button.getChildAt(0)
        val labelLeft = label.left + label.translationX
        val labelRight = label.right + label.translationX
        assertTrue("label [$labelLeft, $labelRight] and icon [${icon.left}, ${icon.right}] in a ${button.width} px button",
            labelRight <= icon.left || labelLeft >= icon.right)
        assertTrue("RTL: the icon at the right end", icon.left > button.width / 2)
    }

    /** A menu bound again with the same text measures its fallback line once, never on every bind (no layout in bind). */
    @Test fun anRtlMenuBoundAgainWithTheSameTextMeasuresItsFallbackLineOnce() {
        val c = ctx("ar")
        val options = listOf("v" to "Auto")
        val menu = HaControlSelectMenu(c, "mdi:fan", "الوضع")
        menu.setLabel("الوضع")
        menu.bind(options, "v", true)
        val builds = HaControlSelectMenu.fallbackLineBuilds
        repeat(3) {
            menu.bind(options, "v", true)
            menu.setLabel("الوضع")
        }
        assertEquals("no fallback line laid out again for the same texts", builds, HaControlSelectMenu.fallbackLineBuilds)
    }

    /**
     * A row that fits at first and overflows once a later state adds menus starts scrolled right then, so the Mode menu
     * at the right end shows (Revix r4986406123); the user's own scroll is kept after that.
     */
    @Test @Config(qualifiers = "w360dp-h480dp-port-hdpi")
    fun anRtlSelectRowThatOverflowsLaterStartsScrolledRight() {
        val base = mapOf(
            "friendly_name" to "Living Room", "hvac_modes" to listOf("off", "cool"),
            "min_temp" to 16.0, "max_temp" to 30.0, "temperature" to 24.0, "current_temperature" to 26.0,
        )
        val few = EntityState("climate.living_room", "cool", base + ("supported_features" to 1))
        store.putLocal(few)
        val view = MoreInfoClimateView(ctx("he", touch = true), few.entityId).apply { bind(few) }
        layout(view, 540, 720)
        val scroll = all(view).filterIsInstance<HorizontalScrollView>().first()
        assertEquals("one menu fits: not scrolled", 0, scroll.scrollX)
        val many = EntityState("climate.living_room", "cool", base + mapOf(
            "preset_modes" to listOf("none", "eco"), "fan_modes" to listOf("auto", "low"),
            "swing_modes" to listOf("off", "on"), "swing_horizontal_modes" to listOf("off", "on"),
            "supported_features" to (1 or 8 or 16 or 32 or 512),
        ))
        store.putLocal(many)
        view.bind(many)
        layout(view, 540, 720)
        val flow = all(scroll).filterIsInstance<SelectFlow>().first()
        assertTrue("the row overflows now (${flow.width} in ${scroll.width})", flow.width > scroll.width - scroll.paddingLeft - scroll.paddingRight)
        assertTrue("an RTL row that came to overflow starts scrolled right (scrollX=${scroll.scrollX})", scroll.scrollX > 0)
        scroll.scrollTo(0, 0)
        view.bind(many.copy(attributes = many.attributes + ("current_temperature" to 25.0)))
        layout(view, 540, 720)
        assertEquals("the user's scroll is kept after that", 0, scroll.scrollX)
    }

    /**
     * A script label Android cut in a narrow sheet, then laid out wide enough to show whole: it no longer keeps the
     * ellipsis branch's move left by the icon's slot (Revix r4986406129).
     */
    @Test @Config(qualifiers = "w200dp-h640dp-port-hdpi")
    fun anRtlScriptLabelShownWholeAgainDropsTheEllipsisShift() {
        val id = "script.goodnight"
        store.putLocal(EntityState(id, "on", mapOf("friendly_name" to "Goodnight", "current" to 2, "mode" to "queued")))
        val sheet = MoreInfoSheet(ctx("he")) {}
        sheet.show(id)
        val dm = activity.resources.displayMetrics
        layout(sheet, dm.widthPixels, dm.heightPixels)
        val label = all(sheet.surface).filterIsInstance<TextView>().single { it.text.toString() == "Cancel all" }
        val icon = (label.parent as ViewGroup).getChildAt(0)
        val slot = icon.width + (icon.layoutParams as ViewGroup.MarginLayoutParams).marginEnd
        assertEquals("cut in the narrow sheet: moved left by the slot", -slot.toFloat(), label.translationX, 0f)
        layout(sheet, dm.widthPixels * 5, dm.heightPixels)
        val l = label.layout
        assertTrue("whole in the wide sheet", l.lineCount == 1 && l.getEllipsisCount(0) == 0)
        assertTrue("no longer moved by the slot (${label.translationX})", label.translationX != -slot.toFloat())
        val labelLeft = label.left + label.translationX + l.getLineLeft(0)
        val labelRight = label.left + label.translationX + l.getLineRight(0)
        // The icon's `margin-right: 4px` is on its right in both directions, so here the label ends where it starts, a whole px.
        assertTrue("run [$labelLeft, $labelRight] up to the icon [${icon.left}, ${icon.right}]", kotlin.math.abs(labelRight - icon.left) < 1f)
    }

    /**
     * Gecko's `line-height: normal` is the tallest of the faces a line uses (Revix r4986730258): a pure Hebrew value keeps
     * Noto Sans Hebrew's `hhea` box (30 px, baseline 23 down at 14 CSS px), and a value with Hebrew and Arabic takes the
     * Arabic fallback's box when that is taller.
     */
    @Test fun aHebrewValueKeepsItsHheaBoxAndAMixedOneTakesTheTallerFace() {
        val c = ctx("he")
        fun value(text: String): GeckoCutText {
            val menu = HaControlSelectMenu(c, "mdi:fan", "מצב")
            menu.setLabel("מצב")
            menu.bind(listOf("v" to text), "v", true)
            val host = FrameLayout(activity)
            host.addView(menu, FrameLayout.LayoutParams(c.px(200f), c.px(48f)))
            activity.setContentView(host)
            layout(host, c.px(200f), c.px(48f))
            return all(menu).filterIsInstance<GeckoCutText>()[1]
        }
        val pure = value("קירור")
        assertEquals(30, pure.height)
        val root = pure.parent.parent as View
        assertEquals("the hhea baseline", 23, drawnBaseline(pure, root) - topIn(pure, root))
        val text = "קירור مكيف"
        val mixed = value(text)
        val (fa, fd) = HaControlSelectMenu.fallbackLine(mixed.paint, text)
        assertTrue("at least the fallback's box (${fa + fd}, got ${mixed.height})", mixed.height >= fa + fd)
        assertTrue("at least the hhea box (got ${mixed.height})", mixed.height >= 30)
    }
}
