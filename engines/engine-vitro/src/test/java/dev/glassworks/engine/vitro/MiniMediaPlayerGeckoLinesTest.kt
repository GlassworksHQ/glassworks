/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Native mini-media-player's entity icon and wrapped media line at 1.5x, where GeckoView draws them (#2656): the device
 * run had the speaker icon in device rows 41–70 of the card (its 24 px box from row 38) and the wrapped track's second
 * line a row higher than Vitro's, at w150, w324, w498 and w672.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniMediaPlayerGeckoLinesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private val playing = EntityState("media_player.den", "playing", mapOf<String, Any?>(
        "friendly_name" to "Den Speaker", "volume_level" to 0.31, "is_volume_muted" to false, "shuffle" to false, "repeat" to "off",
        "supported_features" to 152511, "media_title" to "Evening Tide", "media_artist" to "The Placeholder Trio",
        "media_duration" to 245, "media_position" to 92, "media_position_updated_at" to "2026-11-12T16:07:00+00:00",
    ))

    private fun laidOut(cssWidth: Float): ViewGroup {
        val v = MiniMediaPlayerCardView(
            context(EntityStore().apply { putLocal(playing) }),
            LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den", "artwork": null}""")),
        ).also { ShadowLooper.idleMainLooper() }
        val dp = activity.resources.displayMetrics.density
        repeat(2) { v.measure(View.MeasureSpec.makeMeasureSpec((cssWidth * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)) }
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    @Test
    fun theIconStartsWhereGeckoViewDrawsIt() {
        // A 60 px line of 21 px Roboto: GeckoView's ascent and descent rounded out to device px put its baseline 37 px down,
        // the x-height's half 5.5 over it the icon's middle, so the 36 px box starts 13.5 px down: row 38 of the card,
        // where Chromium's whole-CSS-px line (9.3 CSS px down) puts it at 39.
        for (w in listOf(150f, 324f, 498f, 672f)) {
            val v = laidOut(w)
            val icon = (0 until v.childCount).map(v::getChildAt).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
            assertEquals("w$w: the icon's top", 38, icon.top)
        }
    }

    @Test
    fun theWrappedTracksSecondLineIsWhereGeckoViewDrawsIt() {
        // Each line's baseline on the device px nearest its exact place: 23.8 and 33.6 + 23.8 = 57.4 px under the line
        // box's top, 79 and 112 in the card, where whole 34 px lines put the second at 113.
        val v = laidOut(324f)
        val media = v.all().filterIsInstance<TextView>().single { it.visibility == View.VISIBLE && it.text.startsWith("Evening Tide") }
        var top = 0
        var p: View = media
        while (p !== v) { top += p.top; p = p.parent as View }
        val l = media.layout
        assertEquals("it wraps", 2, l.lineCount)
        assertEquals(listOf(79, 112), (0 until l.lineCount).map { top + media.totalPaddingTop + l.getLineBaseline(it) })
    }
}
