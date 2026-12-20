/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * The option list of a select's More Info row and of More Info's [HaControlSelectMenu]: `ha-control-select-menu`'s
 * `ha-dropdown` (frontend 20261125.5). It takes the page's direction, so on a Hebrew page "2. Cotton" reads from the
 * right as "Cotton .2" (#3276). The selected option is highlighted, with no check mark. Like a panel, the test app
 * doesn't declare `supportsRtl`, so Android lays every view out left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1280dp-port-hdpi")
class MoreInfoSelectOptionsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val previous = HaLocale.current
    private val theme = ThemeResolver.resolve(ThemeCatalog(), false)
    private val services = ArrayList<Pair<String, JSONObject?>>()

    @After fun tearDown() {
        HaLocale.set(previous, notify = false)
        HaDisplay.reset()
    }

    private fun page(language: String) = HaLocale.set(previous.copy(language = language), notify = false)

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity, store = store, haBase = FakeHaServer.BASE, theme = theme, resources = emptyList(),
        accessToken = { null }, callService = { d, s, data, _ -> services += "$d.$s" to data },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun View.xOnScreen() = IntArray(2).also { getLocationOnScreen(it) }[0]
    private fun View.yOnScreen() = IntArray(2).also { getLocationOnScreen(it) }[1]

    private fun dryer(state: String) = EntityState(
        "input_select.dryer", state, mapOf("options" to listOf("1. Synthetics", "2. Cotton", "3. Wool"), "friendly_name" to "Dryer"),
    )

    /** More Info for [entity], its select menu tapped: the option list that opens. */
    private fun openOptions(entity: EntityState): Pair<View, PopupWindow> {
        val sheet = MoreInfoSheet(context(EntityStore().apply { putLocal(entity) })) {}
        activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(entity.entityId)
        idleMainLooper()
        val trigger = all(sheet).single { it is HaSelectMenuBox && it.isShown }
        trigger.performClick()
        idleMainLooper()
        return trigger to shownPopup()
    }

    private fun shownPopup(): PopupWindow = shadowOf(activity.application).latestPopupWindow.also { assertTrue("the option list is open", it.isShowing) }

    private fun rows(popup: PopupWindow) = all(popup.contentView).filterIsInstance<LinearLayout>().filter { it.contentDescription != null }

    private fun LinearLayout.label() = getChildAt(0) as TextView

    private fun assertReadsFromTheRight(rows: List<LinearLayout>) {
        for (row in rows) {
            val label = row.label()
            assertEquals("${row.contentDescription}: a right-to-left paragraph", Layout.DIR_RIGHT_TO_LEFT, label.layout.getParagraphDirection(0))
            assertEquals("${row.contentDescription}: at the inline start, on the right", row.width - row.paddingRight, label.right)
        }
    }

    @Test
    fun aHebrewPagesOptionsReadFromTheRight() {
        page("he")
        val (_, popup) = openOptions(dryer("2. Cotton"))
        val rows = rows(popup)
        assertEquals(listOf("1. Synthetics", "2. Cotton", "3. Wool"), rows.map { it.contentDescription.toString() })
        assertReadsFromTheRight(rows)
        popup.dismiss()
    }

    @Test
    fun anEnglishPagesOptionsReadFromTheLeft() {
        page("en")
        val (_, popup) = openOptions(dryer("2. Cotton"))
        val rows = rows(popup)
        assertEquals(3, rows.size)
        for (row in rows) {
            assertEquals(Layout.DIR_LEFT_TO_RIGHT, row.label().layout.getParagraphDirection(0))
            assertEquals(row.paddingLeft, row.label().left)
        }
        popup.dismiss()
    }

    @Test
    fun theSelectedOptionIsHighlightedWithoutACheck() {
        page("he")
        val (_, popup) = openOptions(dryer("2. Cotton"))
        val (first, selected, last) = rows(popup)
        // ha-dropdown-item[selected]: --primary-color, medium weight, on --ha-color-fill-primary-quiet-resting.
        assertTrue(selected.isSelected)
        assertFalse(first.isSelected || last.isSelected)
        assertEquals(theme.primaryColor, selected.label().currentTextColor)
        assertEquals(theme.primaryTextColor, last.label().currentTextColor)
        assertEquals(theme.color("ha-color-fill-primary-quiet-resting"), (selected.background as GradientDrawable).color?.defaultColor)
        assertEquals(null, last.background)
        assertEquals(500, selected.label().typeface.weight)
        assertEquals(400, last.label().typeface.weight)
        // No check mark: each row is its label alone.
        assertEquals(listOf(1, 1, 1), listOf(first, selected, last).map { it.childCount })
        popup.dismiss()
    }

    @Test
    fun theListIsCentredUnderTheMenuAndAtLeastAsWide() {
        page("en")
        val (trigger, popup) = openOptions(dryer("2. Cotton"))
        val surface = all(popup.contentView).single { it is ScrollView }
        assertEquals(trigger.yOnScreen() + trigger.height, surface.yOnScreen())
        assertTrue("${surface.width} < ${trigger.width}", surface.width >= trigger.width)
        assertEquals((trigger.xOnScreen() * 2 + trigger.width) / 2f, (surface.xOnScreen() * 2 + surface.width) / 2f, 1f)
        popup.dismiss()
    }

    @Test
    fun pickingAnOptionClosesTheListAndSelectsIt() {
        page("he")
        val (_, popup) = openOptions(dryer("2. Cotton"))
        rows(popup)[2].performClick()
        idleMainLooper()
        assertFalse(popup.isShowing)
        assertEquals("input_select.select_option", services.single().first)
        assertEquals("3. Wool", services.single().second?.getString("option"))
    }

    /** The sheet's views in or out of touch mode, as a tap or a key last left the window. */
    private fun touchMode(view: View, on: Boolean) {
        val info = org.robolectric.util.ReflectionHelpers.getField<Any>(view, "mAttachInfo")
        org.robolectric.util.ReflectionHelpers.setField(info, "mInTouchMode", on)
    }

    @Test
    fun aTappedMenuFocusesNoOptionSoNoRingShows() {
        // wa-dropdown focuses its first item from script; after a tap that isn't :focus-visible, so HA draws no ring.
        page("he")
        val sheet = MoreInfoSheet(context(EntityStore().apply { putLocal(dryer("2. Cotton")) })) {}
        activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show("input_select.dryer")
        idleMainLooper()
        val trigger = all(sheet).single { it is HaSelectMenuBox && it.isShown }
        touchMode(trigger, true)
        trigger.performClick()
        idleMainLooper()
        val popup = shownPopup()
        val rows = rows(popup)
        assertTrue(rows.none { it.isFocused })
        assertEquals(null, rows[0].background)
        popup.dismiss()
        idleMainLooper()
        // Opened from a key, the first option takes the focus and its ring, as :focus-visible draws it.
        touchMode(trigger, false)
        trigger.performClick()
        idleMainLooper()
        assertTrue(rows(shownPopup())[0].isFocused)
        shownPopup().dismiss()
    }

    @Test
    fun aMenuNearTheBottomOpensItsListAboveIt() {
        // wa-popup's flip: the climate mode menu low in a long sheet has no room for its list below, so it opens above.
        page("en")
        val ctx = context(EntityStore())
        val menu = HaControlSelectMenu(ctx, "mdi:thermostat", "Mode")
        menu.bind(listOf("off" to "Off", "heat" to "Heat", "cool" to "Cool", "auto" to "Auto"), "heat", true)
        val host = FrameLayout(activity)
        activity.setContentView(host)
        showWindow(activity.window.decorView)
        idleMainLooper()
        host.addView(menu, FrameLayout.LayoutParams(ctx.px(160f), ctx.px(48f)).apply { topMargin = host.height - ctx.px(60f) })
        idleMainLooper()
        menu.performClick()
        idleMainLooper()
        val popup = shownPopup()
        val surface = all(popup.contentView).single { it is ScrollView }
        assertEquals(4, rows(popup).size)
        assertEquals("the list ends at the menu's top", menu.yOnScreen(), surface.yOnScreen() + surface.height)
        // Its whole height: none of the four items cut.
        assertEquals((surface as ScrollView).getChildAt(0).height, surface.height)
        assertTrue(surface.height >= 4 * ctx.px(40f))
        popup.dismiss()
    }

    @Test
    fun anOpenListFollowsItsMenuWhenOnlyTheMenusWidthChanges() {
        // On a right-to-left page a menu that widens keeps its left edge, the only edge HaDropdown read before; the
        // centred list must still move to its new centre and grow to its new width.
        page("he")
        val ctx = context(EntityStore())
        val menu = HaControlSelectMenu(ctx, "mdi:fan", "מצב")
        menu.bind(listOf("low" to "1. Low", "high" to "2. High"), "high", true)
        val host = FrameLayout(activity)
        host.addView(menu, FrameLayout.LayoutParams(ctx.px(160f), ctx.px(48f)).apply { leftMargin = ctx.px(40f) })
        activity.setContentView(host)
        showWindow(activity.window.decorView)
        idleMainLooper()
        menu.performClick()
        idleMainLooper()
        val popup = shownPopup()
        val surface = all(popup.contentView).single { it is ScrollView }
        fun centred() {
            assertTrue("${surface.width} < ${menu.width}", surface.width >= menu.width)
            assertEquals((menu.xOnScreen() * 2 + menu.width) / 2f, (surface.xOnScreen() * 2 + surface.width) / 2f, 1f)
        }
        centred()
        menu.layoutParams = (menu.layoutParams as FrameLayout.LayoutParams).apply { width = ctx.px(320f) }
        idleMainLooper()
        assertEquals(ctx.px(320f), menu.width)
        centred()
        popup.dismiss()
    }

    @Test
    fun aControlSelectMenuOnAHebrewPageListsItsOptionsFromTheRight() {
        page("he")
        val ctx = context(EntityStore())
        val menu = HaControlSelectMenu(ctx, "mdi:fan", "מצב")
        menu.bind(listOf("low" to "1. Low", "high" to "2. High"), "high", true)
        val picked = ArrayList<String>()
        menu.onPick = { picked += it }
        activity.setContentView(FrameLayout(activity).apply { addView(menu, FrameLayout.LayoutParams(ctx.px(160f), ctx.px(48f))) })
        showWindow(activity.window.decorView)
        idleMainLooper()
        menu.performClick()
        idleMainLooper()
        val popup = shownPopup()
        val rows = rows(popup)
        assertEquals(listOf("1. Low", "2. High"), rows.map { it.contentDescription.toString() })
        assertReadsFromTheRight(rows)
        assertTrue(rows[1].isSelected)
        rows[0].performClick()
        idleMainLooper()
        assertFalse(popup.isShowing)
        assertEquals(listOf("low"), picked)
    }
}
