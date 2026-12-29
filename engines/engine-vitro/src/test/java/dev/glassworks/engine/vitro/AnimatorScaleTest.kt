/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.testing.RepoFiles
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** "Remove animations" has one reader ([AnimatorScale]), so nothing goes on moving where the rest stands still. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AnimatorScaleTest {
    private val reader = AnimatorScale.reader

    @After fun back() { AnimatorScale.reader = reader }

    @Test
    fun nothingElseReadsTheSetting() {
        val main = File(RepoFiles.root, "engines/engine-vitro/src/main/java")
        val readers = main.walkTopDown().filter { it.extension == "kt" && ("ANIMATOR_DURATION_SCALE" in it.readText() || "areAnimatorsEnabled" in it.readText()) }
        assertEquals("ask AnimatorScale instead", listOf("AnimatorScale.kt"), readers.map { it.name }.toList())
    }

    @Test
    fun anAlertOnlyRunsItsPulseWhileTheWholeCardIsShown() {
        AnimatorScale.reader = { 1f }
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
        val ctx = testContext(activity)
        ctx.store.putLocal(EntityState("lock.front", "unlocked", emptyMap()))
        val card = AlertCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type":"alert","entity":"lock.front","alert_color":"red","pulse":true}""",
        )))
        val parent = android.widget.FrameLayout(activity).apply { addView(card) }
        activity.setContentView(parent)
        val pulse = card.javaClass.getDeclaredField("pulse").apply { isAccessible = true }
        fun running() = (pulse.get(card) as? android.animation.ValueAnimator)?.isStarted == true
        assertTrue(running())
        for (hidden in listOf(parent, card)) {
            hidden.visibility = View.GONE
            assertFalse(running())
            card.setViewHidden(true)
            hidden.visibility = View.VISIBLE
            assertFalse("the tab is still hidden", running())
            card.setViewHidden(false)
            assertTrue(running())
        }
    }

    @Test
    fun anAlertsPulseStandsStillWithTheRest() {
        // hui-alert-card.ts under `prefers-reduced-motion: reduce`: no pulse, its color held at 30%.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun washes(): List<Float> {
            val ctx = testContext(activity)
            ctx.store.putLocal(EntityState("binary_sensor.door", "on", mapOf("device_class" to "door", "friendly_name" to "Door")))
            val card = AlertCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "alert", "entity": "binary_sensor.door", "pulse": true}""")))
            activity.setContentView(card)
            ShadowLooper.idleMainLooper()
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            return all(card).map { it.alpha }
        }
        AnimatorScale.reader = { 0f }
        assertTrue("held at 30%: ${washes()}", 0.3f in washes())
    }
}
