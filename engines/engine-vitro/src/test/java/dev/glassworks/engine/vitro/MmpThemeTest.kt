/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MmpArtView
import dev.glassworks.engine.vitro.cards.MmpProgressBar
import dev.glassworks.engine.vitro.cards.mmpStateLabel
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** What a theme and a `background` picture do to mini-media-player 1.16.12 (style.ts, progress.js, translation.ts; #3847 to #3850). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MmpThemeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun words() = HaText.reset()

    private fun player(state: String = "playing", vararg extra: Pair<String, Any?>) = store.putLocal(EntityState("media_player.den", state, mapOf<String, Any?>(
        "friendly_name" to "Den", "volume_level" to 0.3, "is_volume_muted" to false, "media_title" to "Evening Tide", "media_duration" to 245, "media_position" to 122.5,
        "media_position_updated_at" to "2026-11-12T16:07:00+00:00",
    ) + extra))

    private fun card(options: String = "", vararg vars: Pair<String, String>): MiniMediaPlayerCardView {
        if (store["media_player.den"] == null) player("paused")
        val theme = ThemeResolver.resolve(ThemeCatalog(), true).let { it.copy(vars = it.vars + vars, themeDeclared = it.themeDeclared + vars) }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val card = MiniMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den"$options}""")))
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(500, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        return card
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun text(v: View, words: String) = all(v).filterIsInstance<TextView>().first { it.text.toString() == words && it.visibility == View.VISIBLE }
    private fun pixel(v: View, x: Int, y: Int): Int = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }.getPixel(x, y)
    private fun picture(color: Int) = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Test
    fun theProgressBarsHeightAddsToThePaddingUnderIt() {
        val height = "mini-media-player-progress-height"
        fun more(options: String) = card(options, height to "14px").height - card(options).height
        // `16px + (14 - 6)`, and 10 more in a group, whose own bar is 4 px but whose padding counts from 6.
        assertEquals("a bar alone", 8, more(""))
        assertEquals("in a group", 8, more(""", "group": true"""))
        // With the times it's `32px + height`, or `+ 0` without one of the theme's.
        assertEquals("with the times", 14, more(""", "hide": {"runtime": false}"""))
        assertEquals("a number without a unit is no length", card().height, card("", height to "14").height)
        assertEquals("a thin one", -5, card("", height to "1px").height - card().height)
        val bar = all(card("", height to "14px")).filterIsInstance<MmpProgressBar>().single()
        assertEquals(14f, bar.heightCss, 0f)
        player("off")
        assertEquals("no bar, no more room", 0, more(""))
    }

    @Test
    fun theTimesSitHalfTheCornersIn() {
        val runtime = """, "hide": {"runtime": false}"""
        fun left(vararg vars: Pair<String, String>) = text(card(runtime, *vars), "02:02").let { it.left + 1 }
        val border = card(runtime).let { it.contentInsetPx }
        assertEquals("a theme without corners of its own: 2 and 6 px", border + 8, left() - 1)
        assertEquals("half of 24, and 6", border + 18, left("ha-card-border-radius" to "24px") - 1)
    }

    @Test
    fun aThemesScaleAndNameWeightAreTheCardsUnlessItHasItsOwn() {
        val scale = "mini-media-player-scale" to "1.5"
        fun size(v: View) = text(v, "Den").textSize
        val plain = size(card())
        assertEquals(plain * 1.5f, size(card("", scale)), 0.01f)
        assertEquals("the card's own wins", plain * 1.2f, size(card(""", "scale": 1.2""", scale)), 0.01f)
        assertEquals("nothing to scale by", plain, size(card("", "mini-media-player-scale" to "0")), 0.01f)
        fun weight(vararg vars: Pair<String, String>) = text(card("", *vars), "Den").typeface.weight
        assertEquals(400, weight())
        assertEquals(700, weight("mini-media-player-name-font-weight" to "bold"))
        assertEquals(500, weight("mini-media-player-name-font-weight" to "500"))
    }

    /** `.progress-bar.seeking` is a style the card never puts on its bar (#3850). */
    @Test
    fun theBarStaysAsTallUnderAFinger() {
        val c = card()
        val bar = all(c).filterIsInstance<MmpProgressBar>().single()
        fun tall() = (1..30).count { pixel(bar, 20, bar.height - it) == pixel(bar, 20, bar.height - 1) }
        val before = tall()
        assertEquals(6, before)
        MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, bar.width * 0.9f, bar.height - 2f, 0).also { assertTrue(bar.dispatchTouchEvent(it)); it.recycle() }
        assertEquals("at the finger", pixel(bar, 20, bar.height - 1), pixel(bar, (bar.width * 0.8f).toInt(), bar.height - 1))
        assertEquals(before, tall())
    }

    @Test
    fun aBackgroundPictureFillsTheCardUnlessCoverArtIsOverIt() {
        fun art(c: View) = all(c).filterIsInstance<MmpArtView>().single()
        val c = card(""", "background": "/local/a.jpg", "artwork": "cover"""")
        val view = art(c).apply { layout(0, 0, 500, 100) }
        view.backdrop = picture(Color.GREEN)
        assertEquals("no veil over it", Color.GREEN, pixel(view, 100, 10))
        view.bitmap = picture(Color.RED)
        assertEquals("the art's, under its veil", Color.rgb(127, 0, 0), pixel(view, 100, 10))
        view.bitmap = null
        view.opacity = 0.5f
        assertEquals(127f, Color.alpha(pixel(view, 100, 10)).toFloat(), 1.5f)
        val color = text(c, "Evening Tide").currentTextColor
        assertEquals("the line over a background has the card's color", text(c, "Den").currentTextColor, color)
        assertNotEquals(color, text(card(), "Evening Tide").currentTextColor)
    }

    @Test
    fun aThemesOpacityIsTheBackgroundsAlone() {
        val solid = Color.alpha(pixel(card(), 250, 20))
        val faded = card("", "mini-media-player-background-opacity" to "0.4")
        assertEquals(255, solid)
        assertEquals(102f, Color.alpha(pixel(faded, 250, 20)).toFloat(), 2f)
        assertEquals("the name isn't", 1f, text(faded, "Den").alpha, 0f)
    }

    /** translation.ts: the card's word for the whole language, Home Assistant's, the card's for the plain one, its English (#3848). */
    @Test
    fun wordsComeInTheCardsOrder() {
        fun unavailable(lang: String) = mmpStateLabel("unavailable", lang)
        HaText.install("da", mapOf("state.default.unavailable" to "Utilgængelig"))
        assertEquals("a language the card doesn't have", "Utilgængelig", unavailable("da"))
        assertEquals("a regional one: Home Assistant's before the plain language's", "Utilgængelig", unavailable("pt-BR"))
        assertEquals("one the card has: its own", "Nicht verfügbar", unavailable("de"))
        assertEquals("Home Assistant has no word for idle", "Ocioso", mmpStateLabel("idle", "pt-BR"))
        assertEquals("Idle", mmpStateLabel("idle", "da"))
    }

    @Test
    fun aGroupCountsBehindTheName() {
        player("playing", "group_members" to listOf("media_player.den", "media_player.a", "media_player.b"))
        text(card(""", "speaker_group": {"platform": "sonos", "show_group_count": true}"""), "Den +2")
        text(card(""", "speaker_group": {"platform": "sonos", "show_group_count": false}"""), "Den")
        text(card(""", "speaker_group": {"platform": "squeezebox"}"""), "Den")
    }
}
