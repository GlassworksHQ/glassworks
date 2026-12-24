/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.MmpBox
import dev.glassworks.engine.vitro.cards.MmpControl
import dev.glassworks.engine.vitro.cards.MmpLayout
import dev.glassworks.engine.vitro.cards.MmpStrip
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.ceil

/**
 * mini-media-player's boxes against HA's page: every number here is what tools/vitro-parity/debug/mini-media-probe.mjs
 * read off mini-media-player 1.16.12 in HA 2026.12's frontend (CSS px from the card's outer edge), for the parity
 * cases named. The text widths are the ones HA's Roboto gave ("Den Speaker" 77 px, the media line 213, "Unavailable"
 * 72, "31%" 26).
 */
class MiniMediaPlayerLayoutTest {
    private class Text(val name: Float = 77f, val media: Float = 213f, val label: Float = 72f) : MmpLayout.Text {
        override fun nameWidth() = name
        override fun mediaWidth() = media
        // One 22.4 px line per as many widths of the text as it takes (word breaks aside).
        override fun mediaHeight(width: Float, short: Boolean) = if (media == 0f) 0f else if (short) 22.4f else ceil(media / width.coerceAtLeast(1f)) * 22.4f
        override fun labelWidth() = label
        override fun levelWidth() = 26f
        override fun sourceWidth() = 0f
    }

    private val media = listOf(MmpControl.PREV, MmpControl.PLAY_PAUSE, MmpControl.NEXT)
    private fun controls(volume: List<MmpControl> = listOf(MmpControl.MUTE, MmpControl.SLIDER), media: List<MmpControl> = this.media, shuffle: Boolean = false, repeat: Boolean = false, flow: Boolean = false, stateless: Boolean = false) =
        MmpLayout.Controls(volume, stateless, shuffle, repeat, media, flow)

    private fun layout(
        width: Float,
        text: Text = Text(),
        strip: List<MmpStrip> = listOf(MmpStrip.POWER),
        stripControls: MmpLayout.Controls? = null,
        adds: MmpLayout.Controls? = controls(flow = width < 390f),
        padding: FloatArray = floatArrayOf(16f, 16f, 16f, 16f),
        short: Boolean = false,
        cover: Float = 0f,
        group: Boolean = false,
        showIcon: Boolean = true,
    ) = MmpLayout(40f, if (group) 0f else 1f, group, text).layout(
        MmpLayout.Input(width, MmpLayout.Header(showIcon, true, true, short, false), MmpLayout.Strip(strip, stripControls, false), adds, padding, cover,
            width < 390f || !showIcon, false),
    )

    private fun MmpLayout.Result.at(k: MmpControl) = controls.filter { it.first == k }.map { it.second }
    private fun MmpLayout.Result.at(k: MmpStrip) = strip.single { it.first == k }.second
    private fun box(b: MmpBox?, x: Float, y: Float, w: Float, h: Float) {
        requireNotNull(b)
        assertEquals("x of $b", x, b.x, 0.05f); assertEquals("y of $b", y, b.y, 0.05f)
        assertEquals("w of $b", w, b.w, 0.05f); assertEquals("h of $b", h, b.h, 0.05f)
    }

    @Test
    fun aPlayingSpeaker() {
        // x-census-mini-media-player-bare at 500 px.
        val r = layout(500f)
        assertEquals(130f, r.height, 0.01f)
        box(r.icon, 17f, 17f, 40f, 40f)
        box(r.name, 73f, 19.8f, 213f, 20f)
        box(r.media, 73f, 39.8f, 213f, 22.4f)
        box(r.at(MmpStrip.POWER), 435f, 17f, 48f, 48f)
        box(r.at(MmpControl.MUTE).single(), 65f, 65f, 48f, 48f)
        box(r.at(MmpControl.SLIDER).single(), 113f, 87f, 226f, 4f)
        assertEquals(listOf(339f, 387f, 435f), media.map { r.at(it).single().x })
    }

    @Test
    fun narrowCardsWrapTheControlsAndDropTheIndent() {
        // The same at 324 px: the media line wraps to two lines, the media group to its own row, spread out.
        val r = layout(324f)
        assertEquals(194.8f, r.height, 0.05f)
        box(r.info, 73f, 17f, 186f, 64.8f)
        box(r.at(MmpStrip.POWER), 259f, 25.4f, 48f, 48f)
        box(r.at(MmpControl.SLIDER).single(), 65f, 103.8f, 242f, 4f)
        assertEquals(listOf(17f, 138f, 259f), media.map { r.at(it).single().x })
        // At 150 px the info shrinks to 12 px and its six lines stop at 6em (84 px); the controls spill past the card.
        val n = layout(150f)
        assertEquals(234f, n.height, 0.05f)
        box(n.info, 73f, 17f, 12f, 104f)
        box(n.at(MmpControl.SLIDER).single(), 65f, 143f, 100f, 4f)
        assertEquals(listOf(17f, 65f, 113f), media.map { n.at(it).single().x })
    }

    @Test
    fun collapsedTheControlsGoInTheHeader() {
        // mini-media-player-hide-volume at 500 and 324 px: the media group in the powerstrip, at most five units wide,
        // the power button shrunk to its unit.
        val r = layout(500f, adds = null, strip = listOf(MmpStrip.CONTROLS, MmpStrip.POWER), stripControls = controls(volume = emptyList()), short = true)
        assertEquals(82f, r.height, 0.01f)
        box(r.name, 73f, 21f, 213f, 20f)
        box(r.at(MmpStrip.POWER), 443f, 17f, 40f, 48f)
        assertEquals(listOf(299f, 347f, 395f), media.map { r.at(it).single().x })
        val n = layout(324f, adds = null, strip = listOf(MmpStrip.CONTROLS, MmpStrip.POWER), stripControls = controls(volume = emptyList()), short = true)
        box(n.info, 73f, 17f, 42f, 48f)
        box(n.at(MmpStrip.POWER), 267f, 17f, 40f, 48f)
        assertEquals(listOf(123f, 171f, 219f), media.map { n.at(it).single().x })
        // mini-media-player-hide-controls: the slider in the powerstrip.
        val v = layout(500f, adds = null, strip = listOf(MmpStrip.CONTROLS, MmpStrip.POWER), stripControls = controls(media = emptyList()), short = true)
        box(v.at(MmpControl.MUTE).single(), 286f, 17f, 48f, 48f)
        box(v.at(MmpControl.SLIDER).single(), 334f, 39f, 109f, 4f)
    }

    @Test
    fun shuffleAndRepeatPushTheMediaGroupToItsOwnRow() {
        val six = listOf(MmpControl.PREV, MmpControl.REWIND, MmpControl.PLAY_PAUSE, MmpControl.STOP, MmpControl.FAST_FORWARD, MmpControl.NEXT)
        val r = layout(500f, adds = controls(media = six, shuffle = true, repeat = true))
        assertEquals(178f, r.height, 0.01f)
        box(r.at(MmpControl.SLIDER).single(), 113f, 87f, 274f, 4f)
        box(r.at(MmpControl.SHUFFLE).single(), 387f, 65f, 48f, 48f)
        box(r.at(MmpControl.REPEAT).single(), 435f, 65f, 48f, 48f)
        assertEquals(listOf(65f, 139f, 213f, 287f, 361f, 435f), six.map { r.at(it).single().x })
    }

    @Test
    fun statelessButtonsAndTheLevel() {
        val r = layout(500f, adds = controls(volume = listOf(MmpControl.MUTE, MmpControl.VOL_DOWN, MmpControl.VOL_UP, MmpControl.LEVEL), stateless = true))
        assertEquals(listOf(65f, 113f, 161f), listOf(MmpControl.MUTE, MmpControl.VOL_DOWN, MmpControl.VOL_UP).map { r.at(it).single().x })
        box(r.at(MmpControl.LEVEL).single(), 209f, 77.8f, 26f, 22.4f)
    }

    @Test
    fun groupRuntimeAndUnavailable() {
        // mini-media-player-group: no border, `padding: 2px 0` and 10 px at the bottom for the bar.
        val g = layout(500f, group = true, padding = floatArrayOf(2f, 0f, 10f, 0f))
        assertEquals(108f, g.height, 0.01f)
        box(g.icon, 0f, 2f, 40f, 40f)
        box(g.name, 56f, 4.8f, 213f, 20f)
        box(g.at(MmpControl.SLIDER).single(), 96f, 72f, 260f, 4f)
        // mini-media-player-runtime: 32 px under the controls for the times.
        assertEquals(146f, layout(500f, padding = floatArrayOf(16f, 16f, 32f, 16f)).height, 0.01f)
        // mini-media-player-unavailable: the label, no controls, a 40 px row.
        val u = layout(500f, text = Text(media = 0f), strip = listOf(MmpStrip.LABEL), adds = null, short = true)
        assertEquals(74f, u.height, 0.01f)
        box(u.name, 73f, 27f, 77f, 20f)
        box(u.at(MmpStrip.LABEL), 403f, 25.8f, 72f, 22.4f)
    }

    @Test
    fun fullCoverArtSetsTheHeight() {
        // mini-media-player-full-cover (a song: 100 %) and -movie (56 %): the player at the bottom.
        val s = layout(500f, cover = 1f)
        assertEquals(500f, s.height, 0.01f)
        box(s.icon, 17f, 387f, 40f, 40f)
        assertEquals(280.88f, layout(500f, cover = 0.56f).height, 0.01f)
    }

    @Test
    fun noIconTakesTheIndentAway() {
        // x-census-mini-media-player-speaker-group: `hide.icon`, so the card is `--responsive`.
        val r = layout(500f, showIcon = false, strip = listOf(MmpStrip.GROUP))
        box(r.name, 25f, 19.8f, 213f, 20f)
        box(r.at(MmpStrip.GROUP), 435f, 17f, 48f, 48f)
        box(r.at(MmpControl.SLIDER).single(), 65f, 87f, 274f, 4f)
    }

    @Test
    fun theCollapsedControlsKeepRoomForShuffleAndRepeat() {
        // The powerstrip's `mmp-media-controls` holds every group it shows: with shuffle and repeat next to the media
        // group its min-content is 240 px, clamped to its 200 px maximum, so the info shrinks for it rather than the
        // controls overlapping (the media group alone would have let it shrink to 144).
        val c = MmpLayout.Controls(emptyList(), false, true, true, media, false)
        val r = layout(500f, adds = null, strip = listOf(MmpStrip.CONTROLS, MmpStrip.POWER), stripControls = c, short = true)
        box(r.at(MmpStrip.CONTROLS), 235f, 17f, 200f, 48f)
        assertEquals(162f, r.info!!.w, 0.05f)
    }

    @Test
    fun scalesBelowOneAndAboveOnePointTwoFiveMatchHaProbe() {
        // mini-media-probe.mjs at scale 0.75 (unit 30), 1.5 (unit 60) and 2.0 (unit 80) on w500 and w324 (#3371).
        val s075 = MmpLayout(30f, 1f, false, object : MmpLayout.Text {
            override fun nameWidth() = 58f
            override fun mediaWidth() = 176f
            override fun mediaHeight(width: Float, short: Boolean) = 16.8f
            override fun labelWidth() = 0f
            override fun levelWidth() = 0f
            override fun sourceWidth() = 0f
        }).layout(
            MmpLayout.Input(
                500f, MmpLayout.Header(true, true, true, false, false),
                MmpLayout.Strip(listOf(MmpStrip.POWER), null, false),
                controls(flow = false), floatArrayOf(16f, 16f, 16f, 16f), 0f, false, false,
            ),
        )
        assertEquals(130f, s075.height, 0.05f)
        box(s075.at(MmpStrip.POWER), 435f, 17f, 48f, 48f)
        box(s075.at(MmpControl.MUTE).single(), 53f, 65f, 48f, 48f)

        val s20 = MmpLayout(80f, 1f, false, object : MmpLayout.Text {
            override fun nameWidth() = 160f
            override fun mediaWidth() = 440f
            override fun mediaHeight(width: Float, short: Boolean) = 89.6f
            override fun labelWidth() = 0f
            override fun levelWidth() = 0f
            override fun sourceWidth() = 0f
        }).layout(
            MmpLayout.Input(
                500f, MmpLayout.Header(true, true, true, false, false),
                MmpLayout.Strip(listOf(MmpStrip.POWER), null, false),
                controls(flow = false), floatArrayOf(16f, 16f, 16f, 16f), 0f, false, false,
            ),
        )
        // At scale 2.0 (font 28 px), ha-icon-button grows to 52.03 px tall and 80 px wide in GeckoView (b004: 4.03 px
        // baseline offset, 52.03 px row height, card height 267.00 at 1px device border / 267.66 at 1px CSS border).
        assertEquals(267.66f, s20.height, 0.1f)
        box(s20.at(MmpStrip.POWER), 403f, 55.78f, 80f, 52.03f)
        box(s20.at(MmpControl.MUTE).single(), 113f, 146.6f, 80f, 52.03f)
        assertEquals(4.03f, MmpLayout.buttonTopOffset(80f), 0.05f)
        assertEquals(0f, MmpLayout.buttonTopOffset(60f), 0.01f)
    }
}
