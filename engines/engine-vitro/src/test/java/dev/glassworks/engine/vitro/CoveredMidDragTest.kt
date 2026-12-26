/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.MotionEvent
import android.view.MotionEvent.ACTION_CANCEL
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BrightnessDialView
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * The photos or the black come with a finger on a slider: its touch ends with a cancel (#3985). It sends nothing and shows the real
 * value again. The controls whose own tests don't have one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class CoveredMidDragTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val context by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> calls += "$d.$s $data" },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    /** Presses [control], drags it and has the touch cancelled. [value] is what it shows. */
    private fun coveredMidDrag(control: View, from: Pair<Float, Float>, to: Pair<Float, Float>, value: () -> Any?) {
        assertTrue("in sight", control.isShown && control.width > 0)
        val real = value()
        fun touch(action: Int, at: Pair<Float, Float>, ms: Long) = MotionEvent.obtain(0, ms, action, at.first, at.second, 0).let { control.dispatchTouchEvent(it); it.recycle() }
        touch(ACTION_DOWN, from, 0)
        touch(ACTION_MOVE, to, 50)
        assertNotEquals("it follows the finger", real, value())
        touch(ACTION_CANCEL, to, 60)
        // The light card's percentage goes half a second after a drag, as HA's.
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals("nothing sent", emptyList<String>(), calls)
        assertEquals("the real value again", real, value())
    }

    private fun shown(state: EntityState, view: () -> View): View {
        store.putLocal(state)
        return view().also { activity.setContentView(it); ShadowLooper.idleMainLooper() }
    }

    /** The light card times its own hold. */
    @Test fun aHoldOnTheLightCardAboutToCount() {
        val light = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("brightness")))
        val hold = """{"action": "perform-action", "perform_action": "light.turn_off"}"""
        val card = shown(light) { LightCardView(context, LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk", "hold_action": $hold}"""))) }
        val dial = all(card).filterIsInstance<BrightnessDialView>().single()
        dial.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY))
        dial.layout(0, 0, 400, 400)
        fun touch(action: Int) = MotionEvent.obtain(0, 0, action, 200f, 200f, 0).let { dial.dispatchTouchEvent(it); it.recycle() }
        fun after(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
        touch(ACTION_DOWN)
        after(ActionGestures.HOLD_MS - 1)
        touch(ACTION_CANCEL)
        after(2 * ActionGestures.HOLD_MS)
        assertEquals("nothing sent", emptyList<String>(), calls)
        touch(ACTION_DOWN)
        after(ActionGestures.HOLD_MS + 1)
        touch(MotionEvent.ACTION_UP)
        after(1_000)
        assertEquals("held in sight: $calls", 1, calls.size)
    }

    @Test fun theLightCardsDial() {
        val light = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("brightness")))
        val card = shown(light) { LightCardView(context, LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk"}"""))) }
        val dial = all(card).filterIsInstance<BrightnessDialView>().single()
        dial.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY))
        dial.layout(0, 0, 400, 400)
        val radius = 400f * 145f / 320f
        coveredMidDrag(dial, 200f to 200f - radius, 200f + radius to 200f) { all(card).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() } }
    }

    @Test fun theMediaCardsPosition() {
        val song = mapOf("media_title" to "Song", "media_duration" to 120, "media_position" to 10, "supported_features" to 8321599)
        val card = shown(EntityState(PLAYER, "paused", song)) { MediaControlCardView(context, LovelaceParser.parseCard(JSONObject("""{"type": "media-control", "entity": "$PLAYER"}"""))) }
        val bar = all(card).single { it.javaClass.simpleName == "MediaProgressBar" }
        val fraction = bar.javaClass.getDeclaredMethod("getFraction").apply { isAccessible = true }
        coveredMidDrag(bar, bar.width / 2f to 1f, bar.width * .8f to 1f) { fraction.invoke(bar) }
    }

    @Test fun theVolumeInMoreInfo() {
        val sheet = MoreInfoSheet(context) {}
        shown(EntityState(PLAYER, "playing", mapOf("volume_level" to .4, "supported_features" to (1 or 4 or 16384)))) { sheet }
        sheet.show(PLAYER)
        ShadowLooper.idleMainLooper()
        val bar = all(sheet).filterIsInstance<SeekBar>().single { it.isShown }
        coveredMidDrag(bar, bar.width * .3f to 5f, bar.width * .8f to 5f) { bar.progress }
    }

    private companion object { const val PLAYER = "media_player.lounge" }
}
