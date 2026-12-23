/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import dev.glassworks.engine.vitro.cards.ButtonCardCss
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** How often button-card's own keyframes run: once, unless `animation` gives a count or `infinite` (#3804). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ButtonCardAnimationTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun card(animation: String) = CustomButtonCardView(testContext(activity), LovelaceParser.parseCard(JSONObject(
        """{"type": "custom:button-card", "name": "Hi", "styles": {"card": [{"animation": "$animation"}]}}""",
    ))).also { activity.setContentView(it); shadowOf(activity.mainLooper).idle() }

    private fun CustomButtonCardView.animator() = javaClass.getDeclaredField("cardAnimator").apply { isAccessible = true }.get(this) as ValueAnimator?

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
}
