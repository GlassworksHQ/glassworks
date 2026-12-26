/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.ControlNumberButtons
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroSession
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileMediaPlayerFeaturesTest {
    private data class ServiceCall(val domain: String, val service: String, val data: JSONObject?)

    @After
    fun tearDown() {
        HaLocale.reset()
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun featureView(tile: View, type: String): View =
        all(tile).first { it.tag == "tile-feature:$type" }

    private fun mount(activity: Activity, view: View, widthPx: Int = 360) {
        val root = FrameLayout(activity)
        root.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, widthPx, root.measuredHeight)
        ShadowLooper.idleMainLooper()
    }

    private fun tile(activity: Activity, store: EntityStore, session: VitroSession, json: String): TileCardView =
        TileCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(JSONObject(json)))

    @Test
    fun wrongDomainAndAreaControlsOnEntityTileStayHidden() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("lock.front", "locked", mapOf("supported_features" to 0x1FFFF, "source_list" to listOf("A"), "sound_mode_list" to listOf("M"))))
            putLocal(EntityState("light.lamp", "on", mapOf("supported_features" to 0x1FFFF)))
        }
        val calls = mutableListOf<ServiceCall>()
        val session = testSession(store = store, callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) })

        for (feat in listOf("media-player-source", "media-player-sound-mode", "media-player-volume-buttons", "area-controls")) {
            val t = tile(activity, store, session, """{"type":"tile","entity":"lock.front","features":[{"type":"$feat"}]}""")
            assertEquals("$feat must hide on lock.front", View.GONE, featureView(t, feat).visibility)
        }
        val areaTile = tile(activity, store, session, """{"type":"tile","entity":"light.lamp","features":[{"type":"area-controls"}]}""")
        assertEquals("area-controls on entity tile draws nothing", View.GONE, featureView(areaTile, "area-controls").visibility)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun sourceAndSoundModeHandleMissingListsOutOfListValueFilterRefusalAndStates() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val replies = mutableListOf<(Boolean) -> Unit>()
        val session = testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.0") },
            callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
            callServiceThen = { d, s, data, _, done ->
                calls += ServiceCall(d, s, data)
                replies += done
            },
        )

        // media-player-source stays visible even without source_list; media-player-sound-mode hides without sound_mode_list.
        store.putLocal(EntityState("media_player.avr", "playing", mapOf("supported_features" to (2048 or 65536))))
        val tNoList = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"media_player.avr","features":[{"type":"media-player-source"},{"type":"media-player-sound-mode"}]}""",
        )
        mount(activity, tNoList)
        assertEquals(View.VISIBLE, featureView(tNoList, "media-player-source").visibility)
        assertEquals(View.GONE, featureView(tNoList, "media-player-sound-mode").visibility)

        // Source not in source_list shows label alone (no value text visible).
        store.putLocal(
            EntityState(
                "media_player.avr",
                "playing",
                mapOf(
                    "supported_features" to (2048 or 65536),
                    "source" to "UnknownInput",
                    "source_list" to listOf("HDMI 1", "Spotify", "Phono"),
                    "sound_mode" to "Movie",
                    "sound_mode_list" to listOf("Music", "Movie", "Direct"),
                ),
            ),
        )
        ShadowLooper.idleMainLooper()
        val srcMenu = featureView(tNoList, "media-player-source") as HaSelectMenuBox
        val sndMenu = featureView(tNoList, "media-player-sound-mode") as HaSelectMenuBox
        assertEquals(View.VISIBLE, sndMenu.visibility)
        val srcTexts = all(srcMenu).filterIsInstance<TextView>()
        assertEquals("Source", srcTexts[0].text.toString())
        assertEquals("out-of-list source hides value line", View.GONE, srcTexts[1].visibility)

        // Picking from source dropdown sends select_source; refused call reverts optimistic value.
        srcMenu.performClick()
        ShadowLooper.idleMainLooper()
        val srcRows = activity.shownDropdown().dropdownRows()
        assertEquals(3, srcRows.size)
        srcRows[1].performClick() // Spotify
        ShadowLooper.idleMainLooper()
        assertEquals(1, calls.size)
        assertEquals("media_player", calls[0].domain)
        assertEquals("select_source", calls[0].service)
        assertEquals("Spotify", calls[0].data?.optString("source"))
        assertEquals("Spotify", store["media_player.avr"]?.attributes?.get("source"))
        replies.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        assertEquals("UnknownInput", store["media_player.avr"]?.attributes?.get("source"))

        // Picking from sound_mode dropdown sends select_sound_mode; off/standby/grouped stay enabled, unavailable disables.
        calls.clear()
        for (st in listOf("off", "standby")) {
            store.putLocal(
                EntityState(
                    "media_player.avr",
                    st,
                    mapOf(
                        "supported_features" to (2048 or 65536),
                        "source" to "HDMI 1",
                        "source_list" to listOf("HDMI 1", "Spotify"),
                        "sound_mode" to "Movie",
                        "sound_mode_list" to listOf("Music", "Movie"),
                        "group_members" to listOf("media_player.avr", "media_player.kitchen"),
                    ),
                ),
            )
            ShadowLooper.idleMainLooper()
            assertTrue("state=$st sound_mode enabled", sndMenu.isEnabled)
        }
        sndMenu.performClick()
        ShadowLooper.idleMainLooper()
        activity.shownDropdown().dropdownRows()[0].performClick() // Music
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("select_sound_mode"), calls.map { it.service })
        assertEquals("Music", calls[0].data?.optString("sound_mode"))
        replies.removeAt(0)(true)

        // Unavailable disables both menus.
        store.putLocal(
            EntityState(
                "media_player.avr",
                "unavailable",
                mapOf("supported_features" to (2048 or 65536), "source_list" to listOf("HDMI 1"), "sound_mode_list" to listOf("Music")),
            ),
        )
        ShadowLooper.idleMainLooper()
        assertFalse(srcMenu.isEnabled)
        assertFalse(sndMenu.isEnabled)

        // Configured sources/sound_modes filter keeps order; empty list is unfiltered.
        store.putLocal(
            EntityState(
                "media_player.avr",
                "playing",
                mapOf(
                    "supported_features" to (2048 or 65536),
                    "source" to "HDMI 1",
                    "source_list" to listOf("HDMI 1", "Spotify"),
                    "sound_mode" to "Music",
                    "sound_mode_list" to listOf("Movie", "Music"),
                ),
            ),
        )
        val tFiltered = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"media_player.avr","features":[{"type":"media-player-source","sources":["Spotify","Missing"]},{"type":"media-player-sound-mode","sound_modes":[]}]}""",
        )
        mount(activity, tFiltered)
        (featureView(tFiltered, "media-player-source") as HaSelectMenuBox).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(1, activity.shownDropdown().dropdownRows().size)
    }

    @Test
    fun volumeButtonsAccumulateQuickPressesHandleMissingVolumeMuteOffStandbyAndRefusal() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val replies = mutableListOf<(Boolean) -> Unit>()
        val session = testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.0") },
            callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
            callServiceThen = { d, s, data, _, done ->
                calls += ServiceCall(d, s, data)
                replies += done
            },
        )

        store.putLocal(
            EntityState(
                "media_player.avr",
                "playing",
                mapOf(
                    "supported_features" to (4 or 8),
                    "volume_level" to 0.50,
                    "is_volume_muted" to false,
                    "group_members" to listOf("media_player.avr", "media_player.kitchen"),
                ),
            ),
        )
        val t = tile(activity, store, session, """{"type":"tile","entity":"media_player.avr","features":[{"type":"media-player-volume-buttons"}]}""")
        mount(activity, t)
        val bar = featureView(t, "media-player-volume-buttons") as ViewGroup
        val numBtns = all(bar).filterIsInstance<ControlNumberButtons>().single()
        val muteGroup = all(bar).filterIsInstance<ButtonGroup>().single()
        val minus = numBtns.getChildAt(1)
        val plus = numBtns.getChildAt(2)

        // Rapid presses accumulate from the target just asked for (50 -> 55 -> 60 -> 65), not from stale state.
        plus.performClick()
        plus.performClick()
        plus.performClick()
        assertEquals(3, calls.size)
        assertEquals(0.55, calls[0].data!!.getDouble("volume_level"), 1e-6)
        assertEquals(0.60, calls[1].data!!.getDouble("volume_level"), 1e-6)
        assertEquals(0.65, calls[2].data!!.getDouble("volume_level"), 1e-6)

        // Refusing all replies reverts back to store volume (50%).
        replies.forEach { it(false) }
        replies.clear()
        ShadowLooper.idleMainLooper()
        val valText = all(numBtns).filterIsInstance<TextView>().first()
        assertEquals("50%", valText.text.toString())

        // Mute button toggles is_volume_muted and shows mdi:volume-off when muted.
        calls.clear()
        muteGroup.getChildAt(0).performClick()
        assertEquals(listOf("volume_mute"), calls.map { it.service })
        assertEquals(true, calls[0].data?.optBoolean("is_volume_muted"))
        store.putLocal(EntityState("media_player.avr", "off", mapOf("supported_features" to (4 or 8), "is_volume_muted" to true)))
        ShadowLooper.idleMainLooper()
        assertEquals("mdi:volume-off", all(muteGroup).filterIsInstance<MdiIconView>().first().icon)
        // Missing volume_level while off: minus disabled, plus counts from 0 -> 5% (0.05).
        calls.clear()
        assertFalse(minus.isEnabled)
        assertTrue(plus.isEnabled)
        plus.performClick()
        assertEquals(1, calls.size)
        assertEquals(0.05, calls[0].data!!.getDouble("volume_level"), 1e-6)
        replies.forEach { it(true) }
        replies.clear()

        // Unavailable disables minus, plus, and mute.
        calls.clear()
        store.putLocal(EntityState("media_player.avr", "unavailable", mapOf("supported_features" to (4 or 8))))
        ShadowLooper.idleMainLooper()
        assertFalse(minus.isEnabled)
        assertFalse(plus.isEnabled)
        assertFalse(muteGroup.getChildAt(0).isEnabled)

        // Custom step=10 and show_mute_button=false.
        calls.clear()
        store.putLocal(EntityState("media_player.avr", "standby", mapOf("supported_features" to (4 or 8), "volume_level" to 0.20)))
        val tCustom = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"media_player.avr","features":[{"type":"media-player-volume-buttons","step":10,"show_mute_button":false}]}""",
        )
        mount(activity, tCustom)
        val cBar = featureView(tCustom, "media-player-volume-buttons") as ViewGroup
        assertEquals(View.GONE, all(cBar).filterIsInstance<ButtonGroup>().single().visibility)
        val cPlus = all(cBar).filterIsInstance<ControlNumberButtons>().single().getChildAt(2)
        cPlus.performClick()
        assertEquals(0.30, calls[0].data!!.getDouble("volume_level"), 1e-6)
    }

    @Test
    fun slideOnMuteAndTapOnDisabledFeatureSendNothing() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        store.putLocal(
            EntityState(
                "media_player.avr",
                "playing",
                mapOf(
                    "supported_features" to (4 or 8 or 2048),
                    "volume_level" to 0.0,
                    "is_volume_muted" to false,
                    "source" to "HDMI 1",
                    "source_list" to listOf("HDMI 1", "Spotify"),
                    "group_members" to listOf("media_player.avr", "media_player.kitchen"),
                ),
            ),
        )
        val session = testSession(
            store = store,
            callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
        )
        val t = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"media_player.avr","tap_action":{"action":"toggle"},"features":[{"type":"media-player-volume-buttons"},{"type":"media-player-source"}]}""",
        )
        mount(activity, t)
        val bar = featureView(t, "media-player-volume-buttons") as ViewGroup
        val muteBtn = all(bar).filterIsInstance<ButtonGroup>().single().getChildAt(0)
        // Slide inside the mute button must be rejected by guardTap.
        val cx = muteBtn.width / 2f
        val cy = muteBtn.height / 2f
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, cx - 10f, cy, 0)
        val move = MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_MOVE, cx + 25f, cy, 0)
        val up = MotionEvent.obtain(0L, 40L, MotionEvent.ACTION_UP, cx + 25f, cy, 0)
        muteBtn.dispatchTouchEvent(down)
        muteBtn.dispatchTouchEvent(move)
        muteBtn.dispatchTouchEvent(up)
        down.recycle()
        move.recycle()
        up.recycle()
        assertTrue("slide on mute must send nothing", calls.isEmpty())

        // Grouped media player still calls volume_mute directly on the entity.
        muteBtn.performClick()
        assertEquals(listOf("volume_mute"), calls.map { it.service })
        assertEquals("media_player.avr", calls[0].data?.optString("entity_id"))
        calls.clear()

        // Unavailable: tapping disabled mute or disabled dropdown in FeatureColumn must NOT fall through to tile toggle.
        store.putLocal(
            EntityState(
                "media_player.avr",
                "unavailable",
                mapOf("supported_features" to (4 or 8 or 2048), "source_list" to listOf("HDMI 1")),
            ),
        )
        ShadowLooper.idleMainLooper()
        for (target in listOf(muteBtn, featureView(t, "media-player-source"))) {
            val loc = IntArray(2)
            val rootLoc = IntArray(2)
            target.getLocationOnScreen(loc)
            t.getLocationOnScreen(rootLoc)
            val tx = (loc[0] - rootLoc[0]) + target.width / 2f
            val ty = (loc[1] - rootLoc[1]) + target.height / 2f
            val d = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, tx, ty, 0)
            val u = MotionEvent.obtain(100L, 120L, MotionEvent.ACTION_UP, tx, ty, 0)
            t.dispatchTouchEvent(d)
            t.dispatchTouchEvent(u)
            d.recycle()
            u.recycle()
        }
        assertTrue("tapping disabled feature must not trigger tile tap_action", calls.isEmpty())
    }

    /** Its lines are the font's normal ones, as in a `<button>` that sets no `line-height`: 17.25 CSS px from label to value on HA's page at 2x, not 1.4's 18.2. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "xhdpi")
    fun sourceDropdownsLinesAreCenteredInTheFeatureRow() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "media_player.avr",
                    "playing",
                    mapOf("supported_features" to 2048, "source" to "Demo TV", "source_list" to listOf("Demo TV", "Demo Radio")),
                ),
            )
        }
        val t = tile(
            activity,
            store,
            testSession(store = store),
            """{"type":"tile","entity":"media_player.avr","features":[{"type":"media-player-source"}]}""",
        )
        mount(activity, t)
        val box = featureView(t, "media-player-source") as ViewGroup
        val content = box.getChildAt(0) as ViewGroup
        val label = content.getChildAt(0) as TextView
        val value = content.getChildAt(1) as TextView
        val dp = activity.resources.displayMetrics.density
        assertEquals(17.25f, ((value.top + value.bottom) - (label.top + label.bottom)) / 2f / dp, 0.01f)
        assertEquals(label.height + value.height, content.height)
        assertTrue("label + value stack sits centered inside 42dp row", abs(2 * content.top + content.height - box.height) <= 1)
    }

    /** Label and value stand on the baselines GeckoView rounds from the row's exact start, which is half a px into one at 1.5x. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aDropdownsTextsAreRoundedOnceFromTheRowsExactStart() {
        val hebrew = "\u05D8\u05DC\u05D5\u05D5\u05D9\u05D6\u05D9\u05D4"
        for (dpi in listOf(160, 213, 240, 320, 420)) for (source in listOf("Demo TV", hebrew)) {
            org.robolectric.RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val dp = activity.resources.displayMetrics.density
            val store = EntityStore().apply {
                putLocal(EntityState("media_player.avr", "playing", mapOf("supported_features" to 2048, "source" to source, "source_list" to listOf(source))))
            }
            val t = tile(activity, store, testSession(store = store), """{"type":"tile","entity":"media_player.avr","features":[{"type":"media-player-source"}]}""")
            mount(activity, t)
            val box = featureView(t, "media-player-source") as ViewGroup
            val lines = (box.getChildAt(0) as ViewGroup).let { listOf(it.getChildAt(0) as TextView, it.getChildAt(1) as TextView) }
            val heights = lines.map { it.layoutParams.height }
            var y = t.containerMarginPx + 56f * dp + (42f * dp - heights.sum()) / 2f
            for ((i, tv) in lines.withIndex()) {
                val fm = tv.paint.fontMetrics
                val own = dev.glassworks.engine.vitro.cards.CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize)[1]
                val above = maxOf(own, dev.glassworks.engine.vitro.ui.hebrewLine(tv.text, tv.textSize)?.get(0)?.toFloat() ?: 0f)
                val at = generateSequence(tv as View) { it.parent as? View }.takeWhile { it !== t }.sumOf { it.top } + tv.drawnBaseline
                assertEquals("$dpi dpi, $source, line $i", dev.glassworks.engine.vitro.ui.ExactOrigin.roundHalfUp((y + above).toDouble()), at)
                y += heights[i]
            }
        }
    }

    /** A value in Hebrew has the taller line its font makes, and one in Latin letters after it the font's own again. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "xhdpi")
    fun aHebrewValueHasATallerLineAndALatinOneAfterItNot() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val hebrew = "\u05D8\u05DC\u05D5\u05D5\u05D9\u05D6\u05D9\u05D4"
        fun playing(source: String) = EntityState("media_player.avr", "playing",
            mapOf("supported_features" to 2048, "source" to source, "source_list" to listOf(hebrew, "Demo TV")))
        val store = EntityStore().apply { putLocal(playing("Demo TV")) }
        val t = tile(activity, store, testSession(store = store), """{"type":"tile","entity":"media_player.avr","features":[{"type":"media-player-source"}]}""")
        mount(activity, t)
        val value = ((featureView(t, "media-player-source") as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(1) as TextView
        val latin = value.layoutParams.height
        store.putLocal(playing(hebrew))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(hebrew, value.text.toString())
        assertEquals(dev.glassworks.engine.vitro.ui.hebrewLine(hebrew, value.textSize)!!.sum(), value.layoutParams.height)
        assertTrue("$latin px in Latin letters", value.layoutParams.height > latin)
        store.putLocal(playing("Demo TV"))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(latin, value.layoutParams.height)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sourceDropdownValueTextStaysOnSameScaleAsLineBoxAtFontScale13() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val origScale = activity.resources.configuration.fontScale
        val origScaledDensity = activity.resources.displayMetrics.scaledDensity
        val dp = activity.resources.displayMetrics.density
        activity.resources.configuration.fontScale = 1.3f
        activity.resources.displayMetrics.scaledDensity = dp * 1.3f
        try {
            val store = EntityStore().apply {
                putLocal(
                    EntityState(
                        "media_player.avr",
                        "playing",
                        mapOf("supported_features" to 2048, "source" to "Demo TV", "source_list" to listOf("Demo TV", "Demo Radio")),
                    ),
                )
            }
            val t = tile(
                activity,
                store,
                testSession(store = store),
                """{"type":"tile","entity":"media_player.avr","features":[{"type":"media-player-source"}]}""",
            )
            mount(activity, t)
            val box = featureView(t, "media-player-source") as ViewGroup
            val content = box.getChildAt(0) as ViewGroup
            val label = content.getChildAt(0) as TextView
            val value = content.getChildAt(1) as TextView
            // Both label and value stay on Vitro's CSS dp * theme.fontScale (matching lineBoxPx), not Android system sp.
            assertEquals(12f * dp, label.textSize, 0.01f)
            assertEquals(14f * dp, value.textSize, 0.01f)
            val fm = value.paint.fontMetricsInt
            assertTrue(
                "value glyph box (${fm.descent - fm.ascent} px) must fit inside line box (${value.height} px) at fontScale 1.3",
                (fm.descent - fm.ascent) <= value.height,
            )
        } finally {
            activity.resources.configuration.fontScale = origScale
            activity.resources.displayMetrics.scaledDensity = origScaledDensity
        }
    }
}
