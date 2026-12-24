/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The dashboard on screen follows Android's dark theme as it changes, as HA's frontend does in a browser. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "notnight-mdpi")
class AndroidDarkModeTest {
    private fun withView(check: (VitroView, (Boolean) -> Unit) -> Unit) = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val owner = VitroView(a.get(), EntityStore(), 0).apply { useTestSession(); holdFirstBuildForStatesMs = 0 }
        a.get().setContentView(owner)
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"heading","heading":"Hi"}]}]}""")), null)
        check(owner) { night ->
            val c = Configuration(a.get().resources.configuration)
            c.uiMode = (c.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            @Suppress("DEPRECATION") a.get().resources.updateConfiguration(c, null)
            owner.dispatchConfigurationChanged(c)
        }
    }

    /** The card on screen. */
    private fun drawn(owner: VitroView): HeadingCardView {
        owner.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
        owner.layout(0, 0, 400, 800)
        ShadowLooper.idleMainLooper()
        return ParityViews.all(owner).filterIsInstance<HeadingCardView>().single()
    }

    @Test fun theDashboardOnScreenFollowsAndroid() = withView { owner, android ->
        val light = drawn(owner)
        val themes = mutableListOf<Boolean>()
        owner.onThemeResolved = { themes += it.dark }
        android(true)
        assertTrue(owner.darkMode)
        assertNotSame("built again in the dark theme", light, drawn(owner))
        assertEquals("and the app hears of it", true, themes.last())
        android(false)
        assertFalse(owner.darkMode)
    }

    @Test fun aModePickedInTheProfileStays() = withView { owner, android ->
        owner.setUserTheme(null, dark = false)
        val light = drawn(owner)
        android(true)
        assertFalse(owner.darkMode)
        assertSame("nothing to build again", light, drawn(owner))
    }
}
