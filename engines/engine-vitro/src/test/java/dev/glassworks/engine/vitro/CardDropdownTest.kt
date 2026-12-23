/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.HaDropdownPopup
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.HaDropdown.Placement
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import org.robolectric.util.ReflectionHelpers

/** performClick alone doesn't change the window's input mode. */
internal fun View.setDropdownTouchMode(tap: Boolean) {
    val info = ReflectionHelpers.getField<Any>(this, "mAttachInfo")
    ReflectionHelpers.setField(info, "mInTouchMode", tap)
}

internal fun Activity.shownDropdown(): PopupWindow =
    shadowOf(application).latestPopupWindow.also { assertTrue(it.isShowing) }

internal fun PopupWindow.dropdownRows(): List<LinearLayout> {
    val list = (contentView as HaDropdown).surface.getChildAt(0) as ViewGroup
    return List(list.childCount) { list.getChildAt(it) as LinearLayout }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class CardDropdownTest {
    private val previous = HaLocale.current
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val names = listOf("1. Day", "2. Night")
    private val store = EntityStore()
    private val services = mutableListOf<String>()
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store, haConfig = { JSONObject().put("version", "2026.12.0") },
            callService = { _, service, _, _ -> services += service },
            callWs = { msg, done ->
                if (msg.optString("type") == "call_service") services += msg.getString("service")
                done(true, null, null)
            }))
    }

    @Before fun setup() {
        HaConfirmDialog.forget()
        dev.glassworks.engine.vitro.ui.MdiIcons.init(activity)
        HaLocale.set(previous.copy(language = "he"), notify = false)
        store.putLocal(EntityState("input_select.mode", names.last(), mapOf("options" to names)))
        store.putLocal(EntityState("climate.hall", "cool", mapOf("hvac_modes" to listOf("heat", "cool"))))
        store.putLocal(EntityState("media_player.den", "playing", mapOf("supported_features" to (152511 or 65536 or 2048),
            "source_list" to names, "source" to names.last(), "sound_mode_list" to names, "sound_mode" to names.last())))
        store.putLocal(EntityState("todo.home", "0", mapOf("supported_features" to 2)))
    }

    @After fun restore() = HaLocale.set(previous, notify = false)

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) List(v.childCount) { all(v.getChildAt(it)) }.flatten() else emptyList()

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun attach(view: View): List<View> {
        activity.setContentView(view)
        showWindow(activity.window.decorView)
        if (view is MoreInfoSheet) view.show("media_player.den")
        if (view is TodoListCardView) view.setItemsForTest(listOf(TodoItem("a", "Done", true)))
        idleMainLooper()
        return all(view).filter { it.isShown }
    }

    private fun open(view: View, name: String, tap: Boolean = true): PopupWindow {
        view.setDropdownTouchMode(tap)
        assertTrue(view.performClick())
        idleMainLooper()
        val window = activity.shownDropdown()
        assertTrue(name, window.contentView is HaDropdown)
        return window
    }

    private fun checkOptions(trigger: View, name: String, selected: Int = 1) {
        val popup = open(trigger, name)
        val rows = popup.dropdownRows()
        val list = rows.first().parent as View
        assertEquals(2, list.createAccessibilityNodeInfo().collectionInfo.rowCount)
        assertEquals(rows[selected], rows.single { it.isSelected })
        assertTrue(rows[selected].createAccessibilityNodeInfo().isChecked)
        assertTrue(rows.none { it.isFocused })
        rows.forEach {
            val label = it.getChildAt(0) as TextView
            assertEquals(Layout.DIR_RIGHT_TO_LEFT, label.layout.getParagraphDirection(0))
            // HA draws an option's iconPath before its label: only the climate's modes have one here (#3338).
            val icon = it.getChildAt(1) as? MdiIconView
            assertEquals(name == "climate", icon != null)
            assertEquals(it.width - it.paddingRight, (icon ?: label).right)
        }
        val surface = (popup.contentView as HaDropdown).surface
        when (name) {
            "media", "mini" -> assertEquals(screenRight(trigger), screenRight(surface))
            else -> assertTrue(surface.width >= trigger.width)
        }
        if (name == "mini") {
            assertEquals(0x267f7f7f, (rows[selected].background as GradientDrawable).color!!.defaultColor)
            assertEquals(148, surface.width)
        } else {
            assertEquals(ctx.theme.primaryColor, (rows[selected].getChildAt(0) as TextView).currentTextColor)
        }
        popup.dismiss()
        idleMainLooper()
        rows.first().performClick()
        assertTrue(services.isEmpty())
        val live = open(trigger, name)
        assertTrue(live.dropdownRows().single { !it.isSelected }.performClick())
        assertFalse(live.isShowing)
        val service = when (name) {
            "media", "mini" -> "select_source"
            "climate" -> "set_hvac_mode"
            else -> "select_option"
        }
        assertEquals(listOf(service), services)
        val key = if (name == "mini") open(trigger, name, tap = false) else openBottomDropdown(trigger, name)
        assertTrue(key.dropdownRows().first().isFocused)
        activity.setContentView(View(activity))
        assertFalse(key.isShowing)
    }

    private fun screenRight(view: View) = IntArray(2).also { view.getLocationOnScreen(it) }[0] + view.width

    @Test fun entityField() {
        val views = attach(EntitiesCardView(ctx, card("""{"type":"entities","entities":["input_select.mode"]}""")))
        checkOptions(views.filterIsInstance<TextView>().single { it.text.toString() == names.last() }.parent as View, "entity")
    }

    @Test fun tileSelect() {
        val config = card("""{"type":"tile","entity":"input_select.mode","features":[{"type":"select-options"}]}""")
        checkOptions(attach(TileCardView(ctx, config)).filterIsInstance<HaSelectMenuBox>().single(), "tile")
    }

    // HA's HVAC ordering puts cool first, regardless of the source array order.
    @Test fun climate() {
        val config = card("""{"type":"tile","entity":"climate.hall","features":[{"type":"climate-hvac-modes","style":"dropdown"}]}""")
        checkOptions(attach(TileCardView(ctx, config)).filterIsInstance<HaSelectMenuBox>().single(), "climate", selected = 0)
    }

    @Test fun mushroom() {
        val config = card("""{"type":"custom:mushroom-select-card","entity":"input_select.mode"}""")
        checkOptions(attach(MushroomSelectCardView(ctx, config)).filterIsInstance<HaSelectMenuBox>().single(), "mushroom")
    }

    @Test fun media() {
        val sheet = MoreInfoSheet(ctx) {}
        val views = attach(sheet)
        val source = views.single { it is MdiIconView && it.icon == "mdi:login-variant" }
        checkOptions(if (source.isClickable) source else source.parent as View, "media")
    }

    @Test fun closingMediaSheetRejectsDelayedSoundModePicks() {
        val sheet = MoreInfoSheet(ctx) {}
        val sound = attach(sheet).single { it is MdiIconView && it.icon == "mdi:music-note-eighth" }
        val popup = open(sound.parent as View, "sound")
        val first = popup.dropdownRows().first()
        sheet.dismiss()
        assertFalse(popup.isShowing)
        first.performClick()
        assertTrue(services.isEmpty())
    }

    @Test fun englishOptionsStartOnTheLeftAndRotationClosesTheWindow() {
        HaLocale.set(previous.copy(language = "en"), notify = false)
        val views = attach(EntitiesCardView(ctx, card("""{"type":"entities","entities":["input_select.mode"]}""")))
        val anchor = views.filterIsInstance<TextView>().single { it.text.toString() == names.last() }.parent as View
        val popup = open(anchor, "english")
        val row = popup.dropdownRows().first()
        val label = row.getChildAt(0) as TextView
        assertEquals(Layout.DIR_LEFT_TO_RIGHT, label.layout.getParagraphDirection(0))
        assertEquals(row.paddingLeft, label.left)
        popup.contentView.dispatchConfigurationChanged(activity.resources.configuration)
        assertFalse(popup.isShowing)
    }

    @Test fun miniMedia() {
        val config = card("""{"type":"custom:mini-media-player","entity":"media_player.den"}""")
        checkOptions(attach(MiniMediaPlayerCardView(ctx, config)).single { it.contentDescription == "Source: 2. Night" }, "mini")
    }

    private fun View.screenTop() = IntArray(2).also { getLocationOnScreen(it) }[1]

    private fun openBottomDropdown(trigger: View, name: String): PopupWindow {
        val host = activity.window.decorView
        trigger.translationY += host.screenTop() + host.height - 5 - trigger.screenTop() - trigger.height
        val window = open(trigger, name, tap = false)
        val surface = (window.contentView as HaDropdown).surface
        assertEquals("$name flips above its trigger", trigger.screenTop(), surface.screenTop() + surface.height)
        assertEquals(surface.getChildAt(0).height, surface.height)
        return window
    }

    private fun miniAtBottom(scrollable: Boolean): Pair<View, PopupWindow> {
        val config = card("""{"type":"custom:mini-media-player","entity":"media_player.den"}""")
        val card = MiniMediaPlayerCardView(ctx, config)
        val page = FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        val host = if (scrollable) ScrollView(activity).apply { addView(page) } else page
        val trigger = attach(host).single { it.contentDescription == "Source: 2. Night" }
        if (scrollable) page.minimumHeight = host.height + 400
        val params = card.layoutParams as FrameLayout.LayoutParams
        params.topMargin = host.screenTop() + host.height - 5 - trigger.screenTop() - trigger.height
        card.layoutParams = params
        idleMainLooper()
        assertEquals(host.screenTop() + host.height - 5, trigger.screenTop() + trigger.height)
        return trigger to open(trigger, "mini")
    }

    @Test fun miniScrollsTheDashboardToRevealAllSourcesBelowTheTrigger() {
        val (trigger, window) = miniAtBottom(scrollable = true)
        val menu = window.contentView as HaDropdown
        val surface = menu.surface
        assertEquals(surface.getChildAt(0).height, surface.height)
        assertEquals(trigger.screenTop() + trigger.height + 2, surface.screenTop())
        assertTrue(surface.bottom <= menu.height)
        assertEquals(screenRight(trigger), screenRight(surface))
        window.dismiss()
    }

    @Test fun miniKeepsAllSourcesReachableOnAFixedDashboard() {
        val (_, window) = miniAtBottom(scrollable = false)
        val menu = window.contentView as HaDropdown
        val surface = menu.surface
        assertEquals(surface.getChildAt(0).height, surface.height)
        assertEquals(menu.height, surface.bottom)
        assertEquals(72, surface.height)
        val first = window.dropdownRows().first()
        assertTrue(first.isShown && first.performClick())
        assertEquals(listOf("select_source"), services)
        assertFalse(window.isShowing)
    }

    @Test fun miniLongListScrollsThroughTheLastSource() {
        val choices = names + (3..20).map { "Source $it" }
        store.putLocal(EntityState("media_player.den", "playing", mapOf("supported_features" to (152511 or 2048),
            "source_list" to choices, "source" to names.last())))
        val (_, window) = miniAtBottom(scrollable = false)
        val surface = (window.contentView as HaDropdown).surface
        assertEquals(328, surface.height)
        assertTrue(surface.canScrollVertically(1))
        surface.scrollTo(0, surface.getChildAt(0).height)
        val last = window.dropdownRows().last()
        assertEquals(choices.last(), last.contentDescription)
        assertTrue(last.screenTop() >= surface.screenTop() && last.screenTop() + last.height <= surface.screenTop() + surface.height)
        window.dismiss()
    }

    private fun todoTrigger(dark: Boolean = true): View {
        val themed = if (dark) ctx else testContext(activity, store, theme = testTheme(dark = false), session = ctx.session)
        val views = attach(TodoListCardView(themed, card("""{"type":"todo-list","entity":"todo.home"}""")))
        return views.single { it.isClickable && it.contentDescription?.toString()?.endsWith(" menu") == true }
    }

    @Test fun completedMenuStaysVisibleWhenItsTriggerMovesOffScreen() {
        val trigger = todoTrigger()
        val popup = open(trigger, "todo")
        val surface = checkOffscreenTrigger(trigger, popup)
        assertEquals(surface.getChildAt(0).height, surface.height)
        assertTrue(popup.dropdownRows().single().performClick())
        idleMainLooper()
        assertTrue(services.isEmpty())
        assertTrue(HaConfirmDialog.lastView!!.confirmButton.performClick())
        idleMainLooper()
        assertEquals(listOf("remove_completed_items"), services)
    }

    @Test fun aLongMenuStillScrollsWhenItsTriggerMovesOffScreen() {
        val trigger = View(activity)
        attach(FrameLayout(activity).apply { addView(trigger, FrameLayout.LayoutParams(120, 48)) })
        val menu = HaDropdownPopup()
        menu.options(trigger, ctx.theme, (1..40).map { it to "Option $it" }, 1) {}
        idleMainLooper()
        val surface = checkOffscreenTrigger(trigger, activity.shownDropdown())
        assertTrue(surface.canScrollVertically(1))
        menu.dismiss()
    }

    private fun checkOffscreenTrigger(trigger: View, popup: PopupWindow): ScrollView {
        val layer = popup.contentView as HaDropdown
        val surface = layer.surface
        fun moveTo(top: Int) {
            trigger.translationY += layer.screenTop() + top - trigger.screenTop()
            // Drive the listener used when a dashboard update moves a still-attached trigger.
            trigger.viewTreeObserver.dispatchOnGlobalLayout()
            idleMainLooper()
            assertTrue(popup.isShowing)
            assertTrue(surface.height in 1..layer.height)
        }
        moveTo(layer.height + 100)
        assertEquals(layer.height, surface.bottom)
        moveTo(-trigger.height - 100)
        assertEquals(0, surface.top)
        return surface
    }

    @Test fun clearCompletedUsesTheQuietDangerColorForTextAndIcon() {
        for (dark in listOf(false, true)) {
            val window = open(todoTrigger(dark), "todo")
            val row = window.dropdownRows().single()
            val quiet = if (dark) 0xfffd8f90.toInt() else 0xffdc3146.toInt()
            assertEquals(quiet, (row.getChildAt(0) as MdiIconView).tintColor)
            assertEquals(quiet, (row.getChildAt(1) as TextView).currentTextColor)
            window.dismiss()
        }
    }

    @Test fun clearCompletedIsAnActionInTheMenuWithoutACheckbox() {
        val window = open(todoTrigger(), "todo")
        val row = window.dropdownRows().single()
        val info = row.createAccessibilityNodeInfo()
        assertFalse(info.isCheckable)
        assertTrue(info.isClickable)
        val item = requireNotNull(info.collectionItemInfo)
        assertEquals(0, item.rowIndex)
        assertEquals(1, item.rowSpan)
        assertEquals(0, item.columnIndex)
        assertFalse(item.isSelected)
        window.dismiss()
    }

    private fun checkTrigger(trigger: View, color: Int) {
        val rest = trigger.background
        val popup = open(trigger, "icon button")
        assertTrue(trigger.isSelected)
        val selected = if (rest == null) trigger.background else {
            val layers = trigger.background as LayerDrawable
            assertSame(rest, layers.getDrawable(0))
            layers.getDrawable(1)
        }
        val fill = selected as GradientDrawable
        assertEquals(GradientDrawable.OVAL, fill.shape)
        assertEquals((color and 0xffffff) or 0x1a000000, fill.color!!.defaultColor)
        assertFalse(popup.dropdownRows().first().isFocused)
        popup.dismiss()
        assertFalse(trigger.isSelected)
        assertSame(rest, trigger.background)
    }

    @Test fun mediaTriggersShowTheirSelectedFillUntilDismissal() {
        val views = attach(MoreInfoSheet(ctx) {})
        for (name in listOf("mdi:login-variant", "mdi:music-note-eighth")) {
            val icon = views.single { it is MdiIconView && it.icon == name }
            checkTrigger(icon.parent as View, ctx.theme.secondaryTextColor)
        }
    }

    @Test fun completedTriggerShowsItsSelectedFillUntilDismissal() {
        checkTrigger(todoTrigger(), ctx.theme.primaryTextColor)
    }

    @Test fun wideSelectCentersOnTheTrigger() = checkWideList(Placement.Select)
    @Test fun wideMediaMenuFollowsInlineStart() = checkWideList(Placement.Start)
    @Test fun wideActionMenuFollowsInlineEnd() = checkWideList(Placement.End)
    @Test fun wideMiniMenuKeepsThePhysicalRightEdge() = checkWideList(Placement.MiniSource(40f))

    private fun checkWideList(placement: Placement) {
        val anchor = View(activity)
        attach(FrameLayout(activity).apply {
            addView(anchor, FrameLayout.LayoutParams(48, 48).apply { leftMargin = 216; topMargin = 80 })
        })
        val label = "Choose another source"
        for (language in listOf("en", "he")) {
            HaLocale.set(previous.copy(language = language), notify = false)
            val popup = HaDropdownPopup()
            if (placement == Placement.End) {
                popup.dangerAction(anchor, ctx.theme, "delete-sweep", label) {}
            } else {
                popup.options(anchor, ctx.theme, listOf("id" to label), null, placement) {}
            }
            idleMainLooper()
            val surface = (activity.shownDropdown().contentView as HaDropdown).surface
            val extra = surface.width - anchor.width
            assertTrue(extra > 60)
            val offset = when (placement) {
                Placement.Select -> extra / 2
                Placement.Start -> if (language == "en") extra else 0
                Placement.End -> if (language == "en") 0 else extra
                else -> 0 // Mini Media Player always uses physical right.
            }
            assertEquals("$language $placement", (screenRight(anchor) + offset).toFloat(), screenRight(surface).toFloat(), 1f)
            popup.dismiss()
            idleMainLooper()
        }
    }

    @Test fun completedItems() {
        val anchor = todoTrigger()
        val popup = open(anchor, "todo")
        val row = popup.dropdownRows().single()
        val icon = row.getChildAt(0) as MdiIconView
        val label = row.getChildAt(1) as TextView
        assertEquals("mdi:delete-sweep", icon.icon)
        assertEquals(ctx.theme.color("ha-color-on-danger-quiet"), icon.tintColor)
        assertTrue(icon.left > label.right)
        assertEquals(ctx.theme.color("ha-color-on-danger-quiet"), label.currentTextColor)
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, label.layout.getParagraphDirection(0))
        assertFalse(row.isFocused)
        val surface = (popup.contentView as HaDropdown).surface
        assertEquals((screenRight(anchor) - anchor.width).coerceAtLeast(10), screenRight(surface) - surface.width)
        assertEquals(1, (row.parent as View).createAccessibilityNodeInfo().collectionInfo.rowCount)
        popup.dismiss()
        idleMainLooper()
        row.performClick()
        assertTrue(services.isEmpty())
        val key = openBottomDropdown(anchor, "todo")
        val focused = key.dropdownRows().single()
        assertTrue(focused.isFocused)
        focused.performClick()
        assertFalse(key.isShowing)
        idleMainLooper()
        assertTrue(services.isEmpty())
        assertTrue(HaConfirmDialog.lastView!!.confirmButton.performClick())
        idleMainLooper()
        assertEquals(listOf("remove_completed_items"), services)
    }
}
