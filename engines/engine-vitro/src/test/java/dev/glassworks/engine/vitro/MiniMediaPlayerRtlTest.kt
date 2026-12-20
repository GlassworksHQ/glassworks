/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * mini-media-player mirrors its layout natively in a right-to-left HA language on a panel without `supportsRtl`
 * (#3108): the icon and name sit on the right (name right-aligned) and the power button sits on the left. In English
 * it stays left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MiniMediaPlayerRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun ctx(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun show(view: View, widthPx: Int = 516): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(): MiniMediaPlayerCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "media_player.den_speaker", "off",
                    mapOf("device_class" to "speaker", "supported_features" to 152511, "friendly_name" to "Den Speaker"),
                ),
            )
        }
        val raw = JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.den_speaker","artwork":"cover"}""")
        return MiniMediaPlayerCardView(ctx(store), CardConfig("custom:mini-media-player", raw))
    }

    @Test
    fun hebrewMirrorsIconNameAndPowerButton() {
        hebrew()
        var handoffReason: String? = null
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "media_player.den_speaker", "off",
                    mapOf("device_class" to "speaker", "supported_features" to 152511, "friendly_name" to "Den Speaker"),
                ),
            )
        }
        val c = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            matchedNeedFrontend = { _, reason -> handoffReason = reason },
        )
        val raw = JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.den_speaker","artwork":"cover"}""")
        val view = show(MiniMediaPlayerCardView(c, CardConfig("custom:mini-media-player", raw))) as ViewGroup
        val views = all(view)
        val name = views.filterIsInstance<TextView>().first { it.text.toString() == "Den Speaker" }
        val icon = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:speaker-off" }
        val power = views.first { it.contentDescription == "Power" }

        assertTrue("speaker icon sits right of name in Hebrew (${x(icon)} vs ${x(name)})", x(icon) > x(name))
        assertEquals("name aligns right in Hebrew", Gravity.RIGHT, name.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        assertTrue("power button sits left of name in Hebrew (${x(power)} vs ${x(name)})", x(power) < x(name))
        assertEquals("mini-media-player renders natively in Hebrew without frontend handoff", null, handoffReason)
    }

    @Test
    fun englishKeepsIconNameAndPowerButtonLeftToRight() {
        val view = show(card()) as ViewGroup
        val views = all(view)
        val name = views.filterIsInstance<TextView>().first { it.text.toString() == "Den Speaker" }
        val icon = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:speaker-off" }
        val power = views.first { it.contentDescription == "Power" }

        assertTrue("speaker icon sits left of name in English (${x(icon)} vs ${x(name)})", x(icon) < x(name))
        assertTrue("power button sits right of name in English (${x(power)} vs ${x(name)})", x(power) > x(name))
    }
}
