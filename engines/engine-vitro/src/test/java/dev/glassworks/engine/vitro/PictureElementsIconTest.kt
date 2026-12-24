/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * HA's picture-elements `icon` element (`hui-icon-element`, frontend 20261125.5): an inline-flex `ha-icon` on the
 * host's one line, which translate(-50%, -50%) centres (#3401 CI: the device run drew picture-elements-conditional's
 * icon 4 device px low).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PictureElementsIconTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun anIconElementIsCentredWithTheLineItSitsOn() {
        val ctx = testContext(activity, EntityStore())
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "picture-elements", "image": "/x.png", "elements": [{"type": "icon", "icon": "mdi:lightbulb-off", "style": {"left": "75%", "top": "40%"}}]}""")))
        activity.setContentView(card)
        idleMainLooper()
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        val box = icon.parent as View
        val floor = box.parent as View
        // The card's 14 px strut on HA's 1.6 line reaches about 6.7 CSS px under the 24 px icon: a 30.7 px box, the
        // icon at its top, so the icon's middle sits about 3.3 px above the element's `top`.
        assertEquals(30.7f, box.height / dp, 1.5f)
        assertEquals(3.3f, (0.4f * floor.height - (box.top + icon.top + icon.height / 2f)) / dp, 1f)
        assertEquals(0.75f * floor.width, box.left + box.width / 2f, 1f)
        // The tap target is that whole box, as HA's hit test takes the host's rect.
        assertTrue(box.isClickable)
    }
}
