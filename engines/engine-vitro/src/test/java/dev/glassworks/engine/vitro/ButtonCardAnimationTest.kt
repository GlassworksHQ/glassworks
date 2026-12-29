/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.cards.ButtonCardCss
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** How often button-card's own keyframes run: once, unless `animation` gives a count or `infinite` (#3804). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ButtonCardAnimationTest {
    private val pendingImagesBefore = dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads.get()

    // The opacity test asks for an entity picture. Its size request ends on this test's looper (#5119).
    @After fun imageLoadsSettle() = awaitImageLoads(pendingImagesBefore)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /**
     * Time goes on only with [frames]: else a blink has run its times before anyone looks. A minute after the start, as an animation that
     * seems to have begun before the clock did ([halfway]) begins anew.
     */
    private fun stopTheClock() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
    }

    /** A few frames, in which a blink of some seconds hardly gets on. */
    private fun frames() = shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(48))

    /** Moves a blink on to its middle, once it's going. */
    private fun ObjectAnimator.halfway() {
        repeat(20) { if (animatedFraction == 0f) frames() }
        assertTrue("it's going", isStarted && animatedFraction > 0f)
        setCurrentFraction(0.5f)
    }

    private fun card(animation: String) = CustomButtonCardView(testContext(activity), LovelaceParser.parseCard(JSONObject(
        """{"type": "custom:button-card", "name": "Hi", "styles": {"card": [{"animation": "$animation"}]}}""",
    ))).also { activity.setContentView(it); shadowOf(activity.mainLooper).idle() }

    private fun CustomButtonCardView.animator() = javaClass.getDeclaredField("cardAnimator").apply { isAccessible = true }.get(this) as ValueAnimator?

    @Test fun aHiddenButtonAndItsIconTakeNoAnimationFrames() {
        stopTheClock()
        val button = CustomButtonCardView(testContext(activity), LovelaceParser.parseCard(JSONObject(
            """{"type":"custom:button-card","icon":"mdi:fan","rotate":true,"styles":{"card":[{"animation":"blink 8s linear infinite"}]}}""",
        )))
        val parent = android.widget.FrameLayout(activity).apply { visibility = View.GONE; addView(button) }
        activity.setContentView(parent)
        val icon = button.javaClass.getDeclaredField("iconAnimator").apply { isAccessible = true }.get(button) as ValueAnimator
        val animations = listOf(icon, button.animator()!!)
        var updates = 0
        animations.forEach { it.addUpdateListener { updates++ } }
        repeat(3) { frames() }
        assertEquals("attached behind a condition", 0, updates)
        for (hidden in listOf(parent, button)) {
            hidden.visibility = View.VISIBLE
            repeat(3) { frames() }
            assertEquals(2, animations.count { it.isStarted && !it.isPaused })
            assertTrue(updates > 0)
            hidden.visibility = View.GONE
            frames()
            updates = 0
            repeat(3) { frames() }
            assertEquals(0, updates)
            hidden.visibility = View.VISIBLE
        }
    }

    @Test fun itRunsAsOftenAsItSays() {
        assertEquals(0, card("blink 2s ease").animator()!!.repeatCount)
        assertEquals(2, card("blink 1s linear 3").animator()!!.repeatCount)
        assertEquals("a part of a run is one", 1, card("rotating 500ms 1.5").animator()!!.repeatCount)
        // Robolectric's animator never repeats forever: what it's told instead.
        assertEquals(null, ButtonCardCss.animation("blink 2s ease infinite")!!.times)
        assertEquals(1, ButtonCardCss.animation("blink 2s ease")!!.times)
        assertNull(card("blink 2s 0").animator())
    }

    @Test fun oneThatIsOverStaysOverUntilTheCardIsBackOnThePage() {
        val card = card("blink 100ms linear 1")
        val animator = card.animator()!!
        animator.end()
        shadowOf(activity.mainLooper).idleFor(Duration.ofSeconds(1))
        val run = card.javaClass.getDeclaredMethod("runAnimation", ValueAnimator::class.java).apply { isAccessible = true }
        run.invoke(card, animator)
        assertEquals("the card runs again after a wait", false, animator.isStarted)
        activity.setContentView(android.view.View(activity))
        activity.setContentView(card)
        assertEquals("the view is shown again", true, animator.isStarted)
    }

    /** A blink that's taken away leaves the card as it is without one, wherever in it that happens, and the next one is whole. */
    @Test fun aBlinkThatsTakenAwayGivesTheOpacityBack() {
        stopTheClock()
        for ((own, rest) in listOf("" to 1f, """, {"opacity": "0.6"}""" to 0.6f)) {
            val store = EntityStore()
            fun turn(state: String) { store.putLocal(EntityState("light.a", state, emptyMap())); frames() }
            turn("on")
            val card = CustomButtonCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject(
                """{"type": "custom:button-card", "entity": "light.a", "styles": {"card": [{"height": "80px"}$own]}, "state": [{"value": "on", "styles": {"card": [{"animation": "blink 8s"}]}}]}""",
            )))
            activity.setContentView(card)
            frames()
            repeat(3) { round ->
                if (round == 2) { // away from the page and back, as when another view shows
                    activity.setContentView(View(activity))
                    activity.setContentView(card)
                    frames()
                }
                val blink = card.animator() as ObjectAnimator
                val surface = blink.target as View
                assertEquals("before it, $own", rest, surface.alpha, 0.05f)
                blink.halfway()
                assertEquals("gone in the middle, $own", 0f, surface.alpha, 0.05f)
                turn("off")
                assertNull(card.animator())
                assertEquals("back without it, $own", rest, surface.alpha, 0.05f)
                turn("on")
            }
        }
    }

    /** A card with these [states] (each a value and its `styles`), one of them on, and what it has for a surface, an icon and a picture. */
    private inner class Stated(vararg states: Pair<String, String>, more: String = "") {
        private val store = EntityStore()
        val card: CustomButtonCardView

        init {
            store.putLocal(EntityState("light.a", states[0].first, emptyMap()))
            val list = states.joinToString { (value, styles) -> """{"value": "$value", "styles": {$styles}}""" }
            card = CustomButtonCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type": "custom:button-card", "entity": "light.a", "icon": "mdi:lamp"$more, "state": [$list]}""")))
            activity.setContentView(card)
            frames()
        }

        fun turn(state: String) { store.putLocal(EntityState("light.a", state, emptyMap())); frames() }
        fun animator(of: String) = card.javaClass.getDeclaredField(of).apply { isAccessible = true }.get(card) as ObjectAnimator?
    }

    /** The styles say another opacity while the same blink goes on, or as it goes: it's theirs that counts in the end, on the card, its icon and its picture. */
    @Test fun theStylesLastOpacityIsWhatsLeft() {
        stopTheClock()
        val picture = """, "show_entity_picture": true, "entity_picture": "/local/none.png""""
        for ((part, animator, more) in listOf(Triple("card", "cardAnimator", ""), Triple("icon", "iconAnimator", ""), Triple("entity_picture", "iconAnimator", picture))) {
            // The icon's and the picture's animation is the icon's; the picture's own opacity goes over it.
            val blinking = if (part == "card") part else "icon"
            fun styles(blink: String?, opacity: String?) = listOfNotNull(
                blink?.let { """"$blinking": [{"animation": "$it"}${if (opacity != null && part == blinking) """, {"opacity": "$opacity"}""" else ""}]""" },
                opacity?.takeIf { part != blinking || blink == null }?.let { """"$part": [{"opacity": "$it"}]""" },
            ).joinToString()
            val stated = Stated(
                "a" to styles("blink 8s", null), "b" to styles("blink 8s", "0.6"), "c" to styles(null, "0.6"), "d" to styles("blink 8s", null), "e" to styles(null, null),
                "f" to styles("blink 3s", "0.6"), "g" to styles("rotating 2s", "0.6"), more = more,
            )
            val blink = stated.animator(animator)!!
            val v = blink.target as View
            blink.halfway()
            stated.turn("b")
            assertEquals("$part: the same blink", blink, stated.animator(animator))
            assertEquals("$part: goes on", 0f, v.alpha, 0.05f)
            stated.turn("c")
            assertNull(stated.animator(animator))
            assertEquals("$part: another opacity since", 0.6f, v.alpha, 0.05f)
            stated.turn("d")
            stated.animator(animator)!!.halfway()
            stated.turn("e")
            assertEquals("$part: and none again", 1f, v.alpha, 0.05f)
            stated.turn("a")
            stated.animator(animator)!!.halfway()
            stated.turn("f")
            val other = stated.animator(animator)!!
            assertEquals("$part: another blink begins from the styles'", 0.6f, v.alpha, 0.05f)
            other.halfway()
            stated.turn("g")
            assertEquals("$part: turning now", "rotation", stated.animator(animator)!!.propertyName)
            assertEquals("$part: at the styles' opacity", 0.6f, v.alpha, 0.05f)
        }
    }

    /** A blink that has run its times ends at the opacity the styles say by then. */
    @Test fun aBlinkThatEndsByItselfLeavesTheStylesOpacity() {
        stopTheClock()
        val stated = Stated("a" to """"card": [{"animation": "blink 1s linear 1"}]""", "b" to """"card": [{"animation": "blink 1s linear 1"}, {"opacity": "0.6"}]""", "c" to """"card": [{"animation": "blink 1s linear 1"}, {"opacity": "0.3"}]""")
        val blink = stated.animator("cardAnimator")!!
        assertEquals("it runs", true, blink.isStarted)
        val v = blink.target as View
        blink.halfway()
        stated.turn("b")
        blink.end()
        assertEquals("as it ends", 0.6f, v.alpha, 0.05f)
        stated.turn("c")
        assertEquals("over, so nothing holds it", 0.3f, v.alpha, 0.05f)
    }
}
