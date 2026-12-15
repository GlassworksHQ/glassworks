/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.PopupWindow
import dev.glassworks.engine.vitro.cards.CameraSnapshotMenu
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.TableIntlSource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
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

    private fun open(admin: Boolean, initial: String): MoreInfoSheet {
        state(initial)
        val ctx = VitroCardContext(
            context = activity, store = store, haBase = FakeHaServer.BASE,
            theme = ThemeResolver.resolve(ThemeCatalog(), false), resources = emptyList(),
            haUser = { JSONObject().put("is_admin", admin) },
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

    private fun menu(sheet: MoreInfoSheet): PopupWindow {
        sheet.headerChromeView.control("Menu").performClick()
        idleMainLooper()
        return shadowOf(activity.application).latestPopupWindow.also { assertTrue(it.isShowing) }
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
            assertEquals(tag, text, CameraSnapshotMenu.unsupported(tag))
        }
        assertEquals("Non pris en charge sur Glassworks", CameraSnapshotMenu.unsupported("fr-CA"))
        assertEquals("Not supported on Glassworks", CameraSnapshotMenu.unsupported("und"))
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
