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
        now = { 1794499680000L },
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

    @Test
    fun hebrewSetsRtlParagraphDirectionOnMixedTitleAndMedia() {
        hebrew()
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "media_player.den_speaker", "playing",
                    mapOf(
                        "device_class" to "speaker",
                        "supported_features" to 152511,
                        "friendly_name" to "Den רמקול!",
                        "media_title" to "Track 1 - שיר ראשון",
                    ),
                ),
            )
        }
        val raw = JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.den_speaker"}""")
        val view = show(MiniMediaPlayerCardView(ctx(store), CardConfig("custom:mini-media-player", raw))) as ViewGroup
        val texts = all(view).filterIsInstance<TextView>()
        val name = texts.first { it.text.toString() == "Den רמקול!" }
        val media = texts.first { it.text.toString() == "Track 1 - שיר ראשון" }
        val shownName = name.transformationMethod?.getTransformation(name.text, name)?.toString()
        val shownMedia = media.transformationMethod?.getTransformation(media.text, media)?.toString()
        assertEquals("mixed name gets RLM in Hebrew", "\u200FDen רמקול!", shownName)
        assertEquals("mixed media title gets RLM in Hebrew", "\u200FTrack 1 - שיר ראשון", shownMedia)
    }

    @Test
    fun hebrewProgressFillGrowsFromRightAndOrdersRuntime() {
        hebrew()
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "media_player.den_speaker", "playing",
                    mapOf(
                        "device_class" to "speaker",
                        "supported_features" to 152511,
                        "friendly_name" to "Den Speaker",
                        "volume_level" to 0.31,
                        "is_volume_muted" to false,
                        "media_content_type" to "music",
                        "media_duration" to 245,
                        "media_position" to 92,
                        "media_position_updated_at" to "2026-11-12T16:07:00+00:00",
                        "media_title" to "Evening Tide",
                        "media_artist" to "The Placeholder Trio",
                    ),
                ),
            )
        }
        val raw = JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.den_speaker","hide":{"runtime":false,"runtime_remaining":false}}""")
        val view = show(MiniMediaPlayerCardView(ctx(store), CardConfig("custom:mini-media-player", raw))) as ViewGroup
        val views = all(view)
        val bar = views.first { it.contentDescription == "Track position" }
        assertTrue("progress bar is visible and laid out", bar.visibility == View.VISIBLE && bar.width > 0 && bar.height > 0)
        val bmp = android.graphics.Bitmap.createBitmap(bar.width, bar.height, android.graphics.Bitmap.Config.ARGB_8888)
        bar.draw(android.graphics.Canvas(bmp))
        val y = bar.height - 2
        // Sample past the rounded bottom corners so both pixels sit on the bar strip.
        val inset = (bar.width * 0.1f).toInt().coerceAtLeast(24)
        val leftAlpha = android.graphics.Color.alpha(bmp.getPixel(inset, y))
        val rightAlpha = android.graphics.Color.alpha(bmp.getPixel(bar.width - inset, y))
        assertTrue("progress fill sits on the right in Hebrew (right alpha=$rightAlpha vs left=$leftAlpha)", rightAlpha > leftAlpha)

        val texts = views.filterIsInstance<TextView>()
        val duration = texts.first { it.text.toString() == "04:05" }
        val remaining = texts.first { it.text.toString().startsWith("-") && it.text.toString().contains("|") }
        val elapsed = texts.first { it.text.toString().matches(Regex("\\d\\d:\\d\\d")) && it !== duration }
        assertTrue("duration sits left of remaining in Hebrew (${x(duration)} vs ${x(remaining)})", x(duration) < x(remaining))
        assertTrue("remaining sits left of elapsed in Hebrew (${x(remaining)} vs ${x(elapsed)})", x(remaining) < x(elapsed))
        val shownRem = remaining.transformationMethod?.getTransformation(remaining.text, remaining)?.toString().orEmpty()
        assertTrue("remaining gets RLM in Hebrew so '-t | ' reads ' | t-' (got '$shownRem')", shownRem.startsWith("\u200F-"))
    }

    @Test
    fun hebrewStatelessVolumeButtonsStayOnLeft() {
        hebrew()
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "media_player.den_speaker", "playing",
                    mapOf(
                        "device_class" to "speaker",
                        "supported_features" to 152511,
                        "friendly_name" to "Den Speaker",
                        "volume_level" to 0.31,
                        "is_volume_muted" to false,
                        "media_content_type" to "music",
                        "media_duration" to 245,
                        "media_position" to 92,
                        "media_position_updated_at" to "2026-11-12T16:07:00+00:00",
                        "media_title" to "Evening Tide",
                        "media_artist" to "The Placeholder Trio",
                    ),
                ),
            )
        }
        val raw = JSONObject("""{"type":"custom:mini-media-player","entity":"media_player.den_speaker","volume_stateless":true}""")
        val view = show(MiniMediaPlayerCardView(ctx(store), CardConfig("custom:mini-media-player", raw))) as ViewGroup
        val views = all(view)
        val up = views.first { it.contentDescription == "Volume up" }
        val down = views.first { it.contentDescription == "Volume down" }
        val mute = views.first { it.contentDescription == "Mute" }
        val prev = views.first { it.contentDescription == "Previous track" }
        assertTrue("volume buttons stay ordered up < down < mute in Hebrew", x(up) < x(down) && x(down) < x(mute))
        val leftGap = x(up) - (x(prev) + prev.width)
        val rightGap = view.width - (x(mute) + mute.width)
        assertTrue("volume buttons pack to the left against prev (leftGap=$leftGap vs rightGap=$rightGap)", leftGap < rightGap)
    }
}
