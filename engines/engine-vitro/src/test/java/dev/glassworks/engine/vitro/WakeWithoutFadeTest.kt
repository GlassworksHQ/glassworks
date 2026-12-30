/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.HaMotion
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.time.Duration

/** What changed while the screen was off is there in full as it comes back on; what changes in view still fades (#3917). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WakeWithoutFadeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun unpause() {
        ShadowChoreographer.setPaused(false)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
        VitroClock.reset()
    }

    private fun light(r: Int, g: Int, b: Int) = store.putLocal(
        EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "color_mode" to "rgb", "rgb_color" to listOf(r, g, b), "brightness" to 255)),
    )

    private lateinit var page: VitroView

    private fun page(card: String = """{"type": "tile", "entity": "light.desk"}"""): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [$card]}]}""")), null)
        activity.setContentView(vv)
        later()
        return vv
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun iconOf(vv: VitroView) = all(all(vv).filterIsInstance<TileCardView>().single()).filterIsInstance<MdiIconView>().first()
    /** [n] frames, each drawn before the next is due. */
    private fun frames(n: Int) = repeat(n) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
    private fun later() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))

    /** The icon's color once a page is built with the light like this: what a fade must end in. */
    private fun colorOf(r: Int, g: Int, b: Int): Int { light(r, g, b); return iconOf(page()).tintColor }

    @Test
    fun aColorThatChangedWhileTheScreenWasOffIsThereAsItComesBackOn() {
        val blue = colorOf(20, 110, 230)
        light(214, 40, 40)
        val vv = page()
        val icon = iconOf(vv)
        val red = icon.tintColor
        assertNotEquals(red, blue)
        vv.activityShown = false
        light(20, 110, 230)
        later()
        assertEquals("nothing is drawn with the screen off", red, icon.tintColor)

        vv.activityShown = true
        assertEquals("the new color, before the first frame", blue, icon.tintColor)
        assertFalse("only while the cards catch up", HaMotion.settling)
        later()
        assertEquals(blue, icon.tintColor)
    }

    /** A card whose condition turned while the screen was off turns at once on the wake, before a frame and with no fade (`crossfade`). */
    @Test
    fun aConditionalCardFlipsAtOnceOnTheWake() {
        fun tile() = all(page).filterIsInstance<TileCardView>().single()
        light(214, 40, 40)
        val page = page("""{"type": "tile", "entity": "light.desk", "visibility": [{"condition": "state", "entity": "input_boolean.shown", "state": "on"}]}""")
        this.page = page
        assertEquals("hidden at first", View.GONE, tile().visibility)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        // Two frames of the 300 ms a fade takes.
        fun turn(on: Boolean) {
            store.putLocal(EntityState("input_boolean.shown", if (on) "on" else "off", emptyMap()))
            frames(2)
        }

        page.activityShown = false
        turn(true)
        assertEquals("nothing is done with the screen off", View.GONE, tile().visibility)
        page.activityShown = true
        assertEquals("there in full, with no fade", View.VISIBLE to 1f, tile().visibility to tile().alpha)
        page.activityShown = false
        turn(false)
        assertEquals("nor now", View.VISIBLE, tile().visibility)
        page.activityShown = true
        assertEquals("and gone", View.GONE, tile().visibility)
        page.activityShown = false
        turn(true)
        page.activityShown = true
        assertEquals("nothing left to fade on the wake", View.VISIBLE to 1f, tile().visibility to tile().alpha)

        // With the screen on it still fades.
        turn(false)
        frames(6)
        assertEquals("on its way out", View.VISIBLE, tile().visibility)
        assertNotEquals(1f, tile().alpha)
        frames(30)
        assertEquals(View.GONE, tile().visibility)
    }

    @Test
    fun aColorThatChangesWithTheScreenOnStillFades() {
        val blue = colorOf(20, 110, 230)
        light(214, 40, 40)
        val vv = page()
        val icon = iconOf(vv)
        // Also after it has been off and on again.
        vv.activityShown = false
        vv.activityShown = true
        val red = icon.tintColor
        // Frames as a screen has them: left to itself, Robolectric runs an animation to its end at once.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        light(20, 110, 230)
        ShadowLooper.idleMainLooper()
        frames(6)
        assertNotEquals("under way", red, icon.tintColor)
        assertNotEquals("not there yet", blue, icon.tintColor)
        frames(20)
        assertEquals(blue, icon.tintColor)
    }

    // ---- Under the panel's screensaver (#3942), which goes only after the cards caught up.

    @Test
    fun aColorThatChangedUnderTheScreensaverIsThereInFullOnTheFirstFrame() {
        val blue = colorOf(20, 110, 230)
        light(214, 40, 40)
        val vv = page()
        val icon = iconOf(vv)
        val red = icon.tintColor
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        vv.cover.set(true)
        light(20, 110, 230)
        frames(30)
        assertEquals("nothing is drawn under it", red, icon.tintColor)

        vv.cover.set(false)
        assertEquals("the new color, before the screensaver goes", blue, icon.tintColor)
        assertFalse("only while the cards catch up", HaMotion.settling)
        repeat(20) {
            frames(1)
            assertEquals("and it stays: nothing fades", blue, icon.tintColor)
        }
        // In view, a change fades again.
        light(214, 40, 40)
        frames(4)
        assertNotEquals(blue, icon.tintColor)
        assertNotEquals("not there yet", red, icon.tintColor)
    }

    @Test
    fun conditionalCardsHaveFlippedBeforeTheScreensaverGoes() {
        val noon = 1_794_484_800_000L // 2026-11-12 12:00 UTC
        var now = noon
        VitroClock.freeze(noon)
        light(214, 40, 40)
        store.putLocal(EntityState("input_boolean.shown", "on", emptyMap()))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN }, now = { now })
        val until = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(noon + 60_000L))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [
            {"type": "tile", "entity": "light.desk", "visibility": [{"condition": "state", "entity": "input_boolean.shown", "state": "on"}]},
            {"type": "tile", "entity": "light.desk", "visibility": [{"condition": "time", "before": "$until"}]}]}]}""")), null)
        activity.setContentView(vv)
        later()
        fun tiles() = all(vv).filterIsInstance<TileCardView>().map { it.visibility to it.alpha }
        assertEquals(List(2) { View.VISIBLE to 1f }, tiles())
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        vv.cover.set(true)
        store.putLocal(EntityState("input_boolean.shown", "off", emptyMap()))
        frames(2)
        now += 5 * 60_000L
        VitroClock.freeze(now)
        vv.cover.set(false)
        assertEquals("both gone, neither fading", listOf(View.GONE, View.GONE), tiles().map { it.first })
    }
}
