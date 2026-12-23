/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverEntityRowTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val id = "cover.shade"

    private fun state(features: Int, value: String, vararg attrs: Pair<String, Any?>) {
        store.putLocal(EntityState(id, value, mapOf("supported_features" to features, *attrs), lastChanged = 0.0))
        ShadowLooper.idleMainLooper()
    }

    private fun buttons(version: String = "2026.12.2", toggle: Boolean = false): List<View> {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            haConfig = { JSONObject().put("version", version) },
            accessToken = { FakeHaServer.TOKEN }, callService = { domain, service, data, _ ->
                calls += "$domain.$service " + data?.optString("entity_id")
            },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val entry = if (toggle) """{"entity":"$id","tap_action":{"action":"toggle"}}""" else JSONObject.quote(id)
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":[$entry]}"""))
        val card = EntitiesCardView(ctx, cfg)
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        card.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        return all(card).filter { it.isClickable && it.contentDescription != null && it is ViewGroup &&
            it.childCount == 1 && it.getChildAt(0) is MdiIconView }.also { assertEquals(3, it.size) }
    }

    private fun inBothDirections(check: (Boolean) -> Unit) {
        try {
            for (rtl in listOf(false, true)) {
                HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                check(rtl)
            }
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    private fun rowFor(button: View) = generateSequence(button.parent) { it.parent }
        .filterIsInstance<EntityRowLayout>().first()

    private fun EntityRowLayout.boundsOf(child: View) = Rect().also {
        child.getDrawingRect(it)
        offsetDescendantRectToMyCoords(child, it)
    }

    @Test fun hdpiButtonsAndTotalWidthMatchTheExactRowEdges() = checkEdges(1.5f)

    @Test
    @Config(qualifiers = "215dpi")
    fun fractionalSlotsSnapTheirEdgesFromTheRowEndInBothDirections() = checkEdges(215f / 160f)

    private fun checkEdges(dp: Float) {
        state(3, "closed")
        inBothDirections { rtl ->
            val controls = buttons()
            val row = rowFor(controls.first())
            assertEquals(dp, row.resources.displayMetrics.density, 0.001f)
            val gap = row.name!!.paint.measureText(" ")
            val edge = if (rtl) row.paddingLeft else row.width - row.paddingRight
            val bounds = controls.map { row.boundsOf(it) }
            bounds.forEachIndexed { index, rect ->
                val distance = (2 - index) * (48f * dp + gap) - 8f * dp
                val near = distance.roundToInt()
                val far = (distance + 48f * dp).roundToInt()
                assertEquals("left $index, rtl=$rtl", if (rtl) edge + near else edge - far, rect.left)
                assertEquals("right $index, rtl=$rtl", if (rtl) edge + far else edge - near, rect.right)
            }
            val width = ((3 * 48f - 8f) * dp + 2 * gap).roundToInt() - (-8f * dp).roundToInt()
            assertEquals(width, bounds.maxOf { it.right } - bounds.minOf { it.left })
        }
    }

    @Test fun hiddenSlotsAndGapsNeverTriggerTheRowToggle() {
        state(3, "closed", "current_position" to 0)
        inBothDirections {
            calls.clear()
            val controls = buttons(toggle = true)
            val row = rowFor(controls.first())
            val (open, stop, close) = controls.map { row.boundsOf(it) }
            fun tap(x: Int) {
                val time = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(time, time, action, x.toFloat(), stop.exactCenterY(), 0)
                    row.dispatchTouchEvent(event)
                    event.recycle()
                }
                ShadowLooper.idleMainLooper()
            }
            tap(stop.centerX())
            tap((open.centerX() + stop.centerX()) / 2)
            tap((stop.centerX() + close.centerX()) / 2)
            tap(close.centerX())
            assertEquals(emptyList<String>(), calls)
            tap(open.centerX())
            assertEquals(listOf("cover.open_cover $id"), calls)
            tap(row.boundsOf(row.name!!).centerX())
            assertEquals(listOf("cover.open_cover $id", "cover.open_cover $id"), calls)
        }
    }

    @Test fun anOpenOnlyCoverOffersOneActionAndDisablesItAtTheEndpoint() {
        state(1, "closed", "current_position" to 0)
        val b = buttons()
        assertEquals(listOf(View.VISIBLE, View.INVISIBLE, View.INVISIBLE), b.map { it.visibility })
        assertEquals(listOf(true, false, false), b.map { it.isEnabled })
        b.forEach { it.performClick() }
        state(1, "open", "current_position" to 100)
        assertTrue(b.none { it.isEnabled })
        b.forEach { it.performClick() }
        assertEquals(listOf("cover.open_cover $id"), calls)
    }

    @Test fun aPartlyOpenGateWithPositionSupportHasThreeEnabledControls() {
        state(15, "open", "device_class" to "gate", "current_position" to 45)
        val b = buttons()
        assertTrue(b.all { it.visibility == View.VISIBLE && it.isEnabled })
        assertEquals(listOf("mdi:gate-open", "mdi:stop", "mdi:gate"), b.map {
            ((it as ViewGroup).getChildAt(0) as MdiIconView).icon
        })
    }

    @Test fun anUnsupportedStopLeavesItsSpaceAndDoesNotSendACommand() {
        state(3, "closed", "current_position" to 0)
        val b = buttons()
        assertEquals(listOf(View.VISIBLE, View.INVISIBLE, View.VISIBLE), b.map { it.visibility })
        assertEquals(listOf(true, false, false), b.map { it.isEnabled })
        assertEquals(72, b[1].width)
        // Three 48 CSS px slots separated by the inline spaces in HA's template.
        assertEquals(72, b[2].width)
        assertTrue(b[1].left > b[0].right)
        assertEquals(b[1].left - b[0].right, b[2].left - b[1].right)
        b.forEach { it.performClick() }
        assertEquals(listOf("cover.open_cover $id"), calls)
    }

    @Test fun closingAndStoppingUsePositionServicesWhenBothSetsOfButtonsAreAvailable() {
        state(123, "open", "current_position" to 100)
        val b = buttons()
        b.forEach { it.performClick() }
        assertEquals(listOf("cover.stop_cover $id", "cover.close_cover $id"), calls)
    }

    @Test fun tiltButtonsIgnoreSetPositionAndRespectCustomEndpoints() {
        state(116, "open", "current_tilt_position" to 50, "open_tilt_position" to 50)
        val b = buttons()
        assertEquals(listOf("Open cover tilt", "Stop cover", "Close cover tilt"), b.map { it.contentDescription })
        assertEquals(listOf(false, true, true), b.map { it.isEnabled })
        b.forEach { it.performClick() }
        assertEquals(listOf("cover.stop_cover_tilt $id", "cover.close_cover_tilt $id"), calls)
        state(112, "open", "current_tilt_position" to 100, "closed_tilt_positions" to listOf(0, 100))
        assertTrue(!b.last().isEnabled)
    }

    @Test fun featureAndStateChangesRebindBothTheIconsAndTheActions() {
        state(123, "open", "device_class" to "curtain", "current_position" to 100)
        val b = buttons()
        fun icon() = ((b.first() as ViewGroup).getChildAt(0) as MdiIconView).icon
        assertEquals("mdi:arrow-expand-horizontal", icon())
        assertEquals(listOf(false, true, true), b.map { it.isEnabled })
        state(11, "closing")
        assertEquals(listOf(true, true, false), b.map { it.isEnabled })
        state(11, "opening", "assumed_state" to true)
        assertTrue(b.all { it.isEnabled })
        state(16, "closed")
        assertEquals("mdi:arrow-top-right", icon())
        assertEquals(listOf(View.VISIBLE, View.INVISIBLE, View.INVISIBLE), b.map { it.visibility })
        b.first().performClick()
        assertEquals(listOf("cover.open_cover_tilt $id"), calls)
    }

    @Test fun olderFrontendsUseFixedTiltEndpoints() {
        state(112, "open", "current_tilt_position" to 100, "open_tilt_position" to 50, "closed_tilt_positions" to listOf(0, 100))
        assertEquals(listOf(false, true, true), buttons("2026.11.3").map { it.isEnabled })
    }

    @Test fun aDoorWithoutAPositionUsesTheOpeningRulesOfTheConnectedHaRelease() {
        state(3, "open", "device_class" to "door")
        val modern = buttons().first()
        assertTrue(modern.isEnabled)
        assertEquals("mdi:door-open", ((modern as ViewGroup).getChildAt(0) as MdiIconView).icon)
        val old = buttons("2026.11.3").first()
        assertTrue(!old.isEnabled)
        assertEquals("mdi:arrow-expand-horizontal", ((old as ViewGroup).getChildAt(0) as MdiIconView).icon)
    }

    @Test fun anUnavailableOrSetOnlyCoverCannotSendCommands() {
        state(11, "unavailable", "assumed_state" to true)
        val b = buttons()
        assertTrue(b.none { it.isEnabled })
        b.forEach { it.performClick() }
        state(132, "open")
        assertTrue(b.all { it.visibility == View.INVISIBLE })
        b.forEach { it.performClick() }
        assertTrue(calls.isEmpty())
    }
}
