/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * More Info sits in no card, so no card's guard catches what it throws: the sheet is its own guard, as a card's
 * [dev.glassworks.engine.vitro.ui.CardSurface] is. A throw in a control's click, a touch, a measure, a layout or a
 * draw closes the sheet and is reported ([VitroFailures]), and the app goes on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoSheetGuardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val contained = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
    private var dismissed = 0
    private var servicesThrow = false

    @Before fun listen() {
        VitroFailures.resetForTest()
        VitroFailures.listener = { where, type, _ -> contained += where to type }
    }

    @After fun stopListening() {
        VitroFailures.listener = null
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun sheet(): MoreInfoSheet {
        store.putLocal(EntityState(SCENE, "2026-12-01T10:00:00+00:00", mapOf("friendly_name" to "Evening")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> if (servicesThrow) throw IllegalStateException("a control's bug") },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val root = FrameLayout(activity)
        // As VitroView does: the host takes the sheet away when it says it closed.
        var self: MoreInfoSheet? = null
        val sheet = MoreInfoSheet(ctx) { dismissed++; self?.let(root::removeView) }
        self = sheet
        activity.setContentView(root)
        sheet.show(SCENE)
        root.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        idle()
        return sheet
    }

    private fun MoreInfoSheet.body(): ViewGroup = all(this).filterIsInstance<ScrollView>().single().getChildAt(0) as ViewGroup

    private fun layOut(v: View) {
        v.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 800, 1200)
    }

    private fun assertClosedAndReported(sheet: MoreInfoSheet, where: String) {
        idle()
        assertTrue("the sheet closed", sheet.isDismissed)
        assertEquals("the host was told once", 1, dismissed)
        assertEquals("the sheet left the window", null, sheet.parent)
        assertEquals(listOf(where to "more-info"), contained.toList())
    }

    @Test
    fun aControlThatThrowsOnClickClosesTheSheet() {
        val sheet = sheet()
        // state-card-scene's Activate (#1894): the label's button.
        val activate = all(sheet).filterIsInstance<TextView>().single { it.text == "Activate" }.parent as View
        servicesThrow = true
        // The click runs where Android posts it, outside any touch dispatch: nothing above it would catch.
        activate.performClick()
        assertClosedAndReported(sheet, "action")
    }

    @Test
    fun aControlThatThrowsOnDrawClosesTheSheet() {
        val sheet = sheet()
        sheet.body().addView(object : View(activity) {
            override fun onDraw(canvas: Canvas) = throw IllegalStateException("a control's draw")
        }, ViewGroup.LayoutParams(100, 100))
        layOut(sheet)
        sheet.draw(Canvas(Bitmap.createBitmap(800, 1200, Bitmap.Config.ARGB_8888)))
        assertClosedAndReported(sheet, "draw")
    }

    @Test
    fun aControlThatThrowsOnMeasureClosesTheSheet() {
        val sheet = sheet()
        sheet.body().addView(object : View(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = throw IllegalStateException("a control's measure")
        }, ViewGroup.LayoutParams(100, 100))
        layOut(sheet)
        assertClosedAndReported(sheet, "measure")
    }

    @Test
    fun aControlThatThrowsOnTouchClosesTheSheet() {
        val sheet = sheet()
        // Over the whole sheet, so the touch reaches it wherever the panel's entrance has it.
        sheet.addView(object : View(activity) {
            override fun onTouchEvent(event: MotionEvent): Boolean = throw IllegalStateException("a control's touch")
        }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        layOut(sheet)
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 400f, 600f, 0)
        sheet.dispatchTouchEvent(down)
        down.recycle()
        assertClosedAndReported(sheet, "touch")
    }

    /** VitroView builds and opens the sheet: a throw there (here the session's hook) opens nothing and is reported. */
    @Test
    fun aSheetThatThrowsAsItOpensOpensNothing() {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(testSession(store, watchEntity = { throw IllegalStateException("the session's bug") }))
        activity.setContentView(vv)
        idle()
        vv.openMoreInfo("light.desk")
        idle()
        assertNull("no sheet", vv.openSheet)
        assertTrue("nothing of it is left in the view", all(vv).none { it is MoreInfoSheet })
        assertEquals(listOf("build" to "more-info"), contained.toList())
        // The dashboard takes focus again, and the next More Info opens.
        vv.useTestSession(testSession(store))
        vv.openMoreInfo("light.desk")
        idle()
        assertNotNull(vv.openSheet)
    }

    private companion object {
        const val SCENE = "scene.evening"
    }
}
