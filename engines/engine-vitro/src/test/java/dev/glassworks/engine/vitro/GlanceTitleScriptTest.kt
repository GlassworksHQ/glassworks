/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The glance card's title on its 28.8 px lines whatever script it's in (#3096): GeckoView keeps the line box on the
 * first font's metrics, so an Arabic title sits on the baseline a Latin one does. Android's fallback line spacing sized
 * the line to the Arabic face, and the title drew 6 device px higher on the device run (`glance-title-arabic`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlanceTitleScriptTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The title view of a glance card titled [title], laid out 486 px wide. */
    private fun title(title: String): TextView {
        val raw = JSONObject().put("type", "glance").put("title", title).put("entities", org.json.JSONArray())
        val card = GlanceCardView(ctx(), CardConfig("glance", raw))
        card.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, 486, card.measuredHeight)
        return all(card).filterIsInstance<TextView>().first { it.text.toString().trim('\u200e', '\u200f') == title }
    }

    /**
     * The title's line box is its own font's (`ownFontLineHeight`): Robolectric's fonts don't grow an Arabic line as a
     * panel's Noto Naskh Arabic does, so the rows themselves are the device case's (`glance-title-arabic`, `text_rows`).
     */
    @Test fun anArabicTitleKeepsItsFirstFontsLineBox() {
        val arabic = title("الإلكترونيات المنزلية")
        assertFalse("no fallback line spacing", arabic.isFallbackLineSpacing)
        val latin = title("Home electronics")
        assertEquals("the same 28.8 px line, 20 px above it", latin.height, arabic.height)
    }
}
