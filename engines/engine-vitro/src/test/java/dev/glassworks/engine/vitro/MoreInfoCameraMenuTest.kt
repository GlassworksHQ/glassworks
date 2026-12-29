/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.View
import android.widget.PopupWindow
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.TableIntlSource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoCameraMenuTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val id = "camera.front_door"
    private val messages = mutableListOf<String>()
    private var requests = 0

    private fun state(value: String) {
        store.putLocal(EntityState(id, value, mapOf("supported_features" to 2)))
        idleMainLooper()
    }

    private fun open(admin: Boolean, initial: String, dark: Boolean = false, version: String = "2026.12.2"): MoreInfoSheet {
        state(initial)
        val ctx = VitroCardContext(
            context = activity, store = store, haBase = FakeHaServer.BASE,
            theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
            haUser = { JSONObject().put("is_admin", admin) },
            haConfig = { JSONObject().put("version", version) },
            accessToken = { requests++; null }, callService = { _, _, _, _ -> requests++ },
            callWs = { _, _ -> requests++ }, navigate = { requests++ }, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            showToast = { messages += it.message },
        )
        return MoreInfoSheet(ctx) {}.also {
            activity.setContentView(it)
            showWindow(activity.window.decorView)
            it.show(id)
            idleMainLooper()
        }
    }

    private fun View.control(name: String): View {
        val views = ArrayList<View>()
        findViewsWithText(views, name, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return requireNotNull(views.singleOrNull { it.isShown && it.contentDescription == name }) { "missing $name" }
    }

    private fun menu(sheet: MoreInfoSheet, tap: Boolean = true): PopupWindow {
        val trigger = sheet.headerChromeView.control("Menu")
        trigger.setDropdownTouchMode(tap)
        trigger.performClick()
        idleMainLooper()
        return shadowOf(activity.application).latestPopupWindow.also { assertTrue(it.isShowing) }
    }

    private fun View.xOnScreen() = IntArray(2).also { getLocationOnScreen(it) }[0]
    private fun View.yOnScreen() = IntArray(2).also { getLocationOnScreen(it) }[1]

    private fun View.menuSurface() = generateSequence(parent as? View) { it.parent as? View }
        .first { it.background is GradientDrawable }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun compactMenuKeepsTheTenCssPixelWindowInset() {
        val sheet = open(false, "streaming")
        val popup = menu(sheet)
        val surface = popup.contentView.control("Download snapshot").menuSurface()
        assertEquals(sheet.rootView.width - 15, surface.xOnScreen() + surface.width)
        popup.dismiss()
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun rtlMenuShiftsInFromTheLeftEdge() {
        val previous = HaLocale.current
        HaLocale.set(previous.copy(language = "he"), notify = false)
        try {
            val sheet = open(false, "streaming")
            assertEquals(View.LAYOUT_DIRECTION_LTR, sheet.layoutDirection)
            idleMainLooper()
            val popup = menu(sheet)
            val surface = popup.contentView.control("Download snapshot").menuSurface()
            assertEquals(15, surface.xOnScreen())
            popup.dismiss()
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test @Config(qualifiers = "w1200dp-h800dp-land-hdpi")
    fun insetPopupKeepsItsSurfaceDirectlyBelowTheTrigger() {
        val sheet = open(false, "streaming")
        val anchor = sheet.headerChromeView.control("Menu")
        val popup = menu(sheet)
        val layer = popup.contentView
        // A status bar and side inset shift the popup window but leave the sheet's window in place.
        popup.update(30, 54, layer.width - 60, layer.height - 54)
        idleMainLooper()
        assertEquals(54, layer.yOnScreen() - sheet.rootView.yOnScreen())
        assertEquals(30, layer.xOnScreen() - sheet.rootView.xOnScreen())
        val surface = layer.control("Download snapshot").menuSurface()
        assertEquals(anchor.yOnScreen() + anchor.height, surface.yOnScreen())
        assertEquals(anchor.xOnScreen() + anchor.width, surface.xOnScreen() + surface.width)
        popup.dismiss()
    }

    @Test @Config(qualifiers = "w1200dp-h800dp-land-hdpi")
    fun resizingWithTheMenuOpenFollowsTheTriggerAndKeepsTheWindowInset() {
        val sheet = open(false, "streaming")
        val anchor = sheet.headerChromeView.control("Menu")
        val popup = menu(sheet)
        val layer = popup.contentView
        val surface = layer.control("Download snapshot").menuSurface()
        fun resize(view: View, width: Int, height: Int) {
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
        }
        // The centered dialog fills the new 400 CSS px split. Its button is just 4 CSS px from the edge.
        resize(sheet, 600, 1000)
        resize(layer, 600, 1000)
        assertEquals(6, sheet.width - anchor.width - (anchor.xOnScreen() - sheet.xOnScreen()))
        assertEquals(585, surface.xOnScreen() + surface.width - layer.xOnScreen())
        assertEquals(anchor.yOnScreen() + anchor.height, surface.yOnScreen())
        resize(sheet, 1800, 1200)
        resize(layer, 1800, 1200)
        assertEquals(anchor.xOnScreen() + anchor.width, surface.xOnScreen() + surface.width)
        assertEquals(anchor.yOnScreen() + anchor.height, surface.yOnScreen())
        popup.dismiss()
    }

    @Test @Config(qualifiers = "w1200dp-h800dp-land-hdpi")
    fun movingTheTriggerAfterPopupLayoutRepositionsTheMenu() {
        val sheet = open(false, "streaming")
        val anchor = sheet.headerChromeView.control("Menu")
        val popup = menu(sheet)
        val surface = popup.contentView.control("Download snapshot").menuSurface()
        // The parent window may lay out the header after the popup has already reached its final size.
        anchor.offsetLeftAndRight(-30)
        sheet.viewTreeObserver.dispatchOnGlobalLayout()
        idleMainLooper()
        assertEquals(anchor.xOnScreen() + anchor.width, surface.xOnScreen() + surface.width)
        popup.dismiss()
    }

    @Test @Config(qualifiers = "w1200dp-h800dp-land-hdpi")
    fun floatingDialogAlignsWithTheButtonInsteadOfTheScreenEdge() {
        val sheet = open(false, "streaming")
        val anchor = sheet.headerChromeView.control("Menu")
        val popup = menu(sheet)
        val surface = popup.contentView.control("Download snapshot").menuSurface()
        assertEquals(anchor.xOnScreen() + anchor.width, surface.xOnScreen() + surface.width)
        popup.dismiss()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTappedSnapshotMenuKeepsTheTriggerTintWithoutHighlightingDownload() {
        dev.glassworks.engine.vitro.ui.MdiIcons.init(activity)
        val sheet = open(false, "streaming")
        val trigger = sheet.headerChromeView.control("Menu")
        val popup = menu(sheet, tap = true)
        val item = popup.contentView.control("Download snapshot")
        assertTrue(trigger.isSelected)
        assertFalse(item.isFocused)
        assertEquals(null, item.background)
        assertTrue(item.performClick())
        idleMainLooper()
        assertFalse(popup.isShowing)
        assertFalse(trigger.isSelected)
        assertEquals(listOf("Not supported on Glassworks"), messages)
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun openingSelectsTheTriggerAndOutlinesTheFocusedActionUntilEscape() {
        val sheet = open(false, "streaming")
        val anchor = sheet.headerChromeView.control("Menu")
        val previous = anchor.background
        val popup = menu(sheet, tap = false)
        val item = popup.contentView.control("Download snapshot")
        assertTrue(anchor.isSelected)
        assertTrue(item.isFocused)
        val surface = item.menuSurface()
        val bitmap = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
        surface.draw(Canvas(bitmap))
        assertEquals(0xff989898.toInt(), bitmap.getPixel(5, surface.height / 2))
        assertEquals(0xffe6e6e6.toInt(), bitmap.getPixel(10, surface.height / 2))
        bitmap.recycle()
        popup.contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
        popup.contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
        assertFalse(popup.isShowing)
        assertFalse(anchor.isSelected)
        assertEquals(previous, anchor.background)
        assertFalse(sheet.isDismissed)
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun snapshotPopupMatchesTheTriggerTintAndFocusArcInBothThemes() {
        for (dark in listOf(false, true)) {
            val sheet = open(false, "streaming", dark)
            val anchor = sheet.headerChromeView.control("Menu")
            val popup = menu(sheet, tap = false)
            val item = popup.contentView.control("Download snapshot")
            val rows = item.parent as View
            val trigger = Bitmap.createBitmap(anchor.width, anchor.height, Bitmap.Config.ARGB_8888)
            trigger.eraseColor(if (dark) 0xff1c1c1c.toInt() else Color.WHITE)
            anchor.draw(Canvas(trigger))
            assertEquals(if (dark) 0xff303030.toInt() else 0xffe7e7e7.toInt(),
                trigger.getPixel(anchor.width / 4, anchor.height / 2))
            trigger.recycle()
            val pixels = Bitmap.createBitmap(rows.width, rows.height, Bitmap.Config.ARGB_8888)
            rows.draw(Canvas(pixels))
            // Sample just inside and outside the 9 device px outer focus arc at 1.5×.
            assertTrue(Color.alpha(pixels.getPixel(item.left, item.top - 1)) >= 204)
            assertEquals(0, Color.alpha(pixels.getPixel(item.left - 2, item.top - 2)))
            pixels.recycle()
            popup.dismiss()
            sheet.dismiss()
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp")
    fun membersAndAdminsSeeDownloadAndOnlyUnavailableDisablesIt() {
        for (admin in listOf(false, true)) {
            val sheet = open(admin, "unavailable")
            val menu = menu(sheet)
            val row = menu.contentView.control("Download snapshot")
            assertFalse(row.isEnabled)
            state("unknown")
            assertTrue(row.isEnabled)
            state("unavailable")
            assertFalse(row.isEnabled)
            sheet.dismiss()
            assertFalse(menu.isShowing)
        }
    }

    @Test fun aQueuedOutageFromThePreviousCameraCannotDisableTheNewMenu() {
        val sheet = open(false, "streaming")
        val features = mapOf("supported_features" to 2)
        store.putLocal(EntityState("camera.patio", "streaming", features))
        store.putLocal(EntityState(id, "unavailable", features))
        // Switch cameras and open the menu before the previous camera's posted update runs.
        sheet.show("camera.patio")
        val row = menu(sheet).contentView.control("Download snapshot")
        assertTrue(row.isEnabled)
        store.putLocal(EntityState("camera.patio", "unavailable", features))
        idleMainLooper()
        assertFalse(row.isEnabled)
        sheet.dismiss()
    }

    @Test fun theKioskNoticeCoversEveryFrontendLocale() {
        val file = java.io.File("src/main/resources/dev/glassworks/engine/vitro/strings/not-supported.json")
        val catalog = JSONObject(file.readText())
        assertEquals(TableIntlSource.languages.toSet(), catalog.keys().asSequence().toSet())
        for (tag in TableIntlSource.languages) {
            val text = catalog.getString(tag)
            assertTrue(tag, text.contains("Glassworks"))
            assertEquals(tag, text, HaToast.unsupported(tag).message)
        }
        assertEquals("Non pris en charge sur Glassworks", HaToast.unsupported("fr-CA").message)
        assertEquals("Not supported on Glassworks", HaToast.unsupported("und").message)
    }

    @Test @Config(qualifiers = "w1200dp-h800dp")
    fun theSnapshotMenuStartsInNovember() {
        val october = open(false, "streaming", version = "2026.10.5")
        val views = ArrayList<View>()
        october.headerChromeView.findViewsWithText(views, "Menu", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        assertTrue(views.none { it.isShown })
        val november = open(false, "streaming", version = "2026.11.1")
        assertTrue(menu(november).contentView.control("Download snapshot").isShown)
    }

    @Test @Config(qualifiers = "w1200dp-h800dp")
    fun downloadOnlyToastsAndLeavesTheCameraOpen() {
        val sheet = open(false, "streaming")
        val menu = menu(sheet)
        val resolver = shadowOf(activity.contentResolver)
        val writes = resolver.insertStatements.size
        val before = requests
        assertTrue(menu.contentView.control("Download snapshot").performClick())
        idleMainLooper()
        assertEquals(listOf("Not supported on Glassworks"), messages)
        assertEquals(before, requests)
        assertEquals(writes, resolver.insertStatements.size)
        assertTrue(shadowOf(activity.application).nextStartedActivity == null)
        assertFalse(sheet.isDismissed)
        assertFalse(menu.isShowing)
    }
}
