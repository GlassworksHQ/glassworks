/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.FakeHaServer
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.device.ShownChars
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.TimeZone

/**
 * A line the clip cuts at its top or bottom shows when the middle of its glyphs is inside the clip, on both engines
 * ([ShownChars.Rows], lib/devicepage.mjs), and a middle within half a device px of the edge reads either way, as a
 * character's does at the sides (#3079). Seen on the device run of #3495 (shard 19, b611): the list's second date at 150 px,
 * cut by the card's bottom edge at 7491 px, has its middle at 7491.546 on HA's page and 7491.5 in Vitro, on the same
 * pixels. Vitro's dump read the whole-px line around the glyphs instead (7474 to 7508), half in, and showed "Novem".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class, qualifiers = "w1000dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EdgeLinesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private val zone = TimeZone.getDefault()

    @Before
    fun chicago() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After
    fun back() {
        TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    /** The texts the dump reads of the list card [height] device px tall, 150 CSS px wide. */
    private fun shown(height: Int): List<String> {
        val events = JSONArray()
            .put(JSONObject().put("start", "2026-11-12").put("end", "2026-11-13").put("summary", "Recycling pickup"))
            .put(JSONObject().put("start", "2026-11-13T09:30:00-06:00").put("end", "2026-11-13T10:15:00-06:00").put("summary", "Dentist"))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore().apply { putLocal(EntityState("calendar.family", "off", emptyMap())) },
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", events)); {} },
            now = { Instant.parse("2026-11-12T16:08:00Z").toEpochMilli() },
        )
        val card = CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"calendar","entities":["calendar.family"],"initial_view":"listWeek"}""")))
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(225, height)) })
        repeat(2) { shadowOf(Looper.getMainLooper()).idle() }
        // The card clips to its background's outline, whose bounds are set as it draws.
        card.draw(Canvas(Bitmap.createBitmap(225, height, Bitmap.Config.ARGB_8888)))
        val texts = JSONArray().also { VitroDump.appendTextsAndDescribed(card, 0, 1.5f, it, JSONArray()) }
        return (0 until texts.length()).map { texts.getJSONObject(it) }.map { it.getString("text") }
    }

    @Test
    fun theDateTheCardCutsInHalfReadsAsHAsPageReadsIt() {
        assertTrue(shown(564).toString(), "November 12, 2026" in shown(564))
        assertTrue(shown(564).toString(), "November 13, 2026" !in shown(564))
        // A few px more of it, and it shows.
        assertTrue(shown(568).toString(), "November 13, 2026" in shown(568))
    }

    /** A one-line run whose glyphs' middle is [mid], read against a clip from 6940 to 7491; null when it shows nothing. */
    private fun run(mid: Float): ParityGates.Run? {
        val rows = ShownChars.Rows(6940, 7491)
        val lines = VitroDump.Lines()
        fun text(shows: Boolean) = if (shows) "Novem" else ""
        lines.add(text(rows.shows(mid)), text(rows.sure(mid)), text(rows.may(mid)))
        val visible = VitroDump.readable(lines.visible).ifEmpty { return null }
        val edge = lines.edgeChars(visible, false)
        return ParityGates.Run(visible, "November 13, 2026", lines.lines, null, 16.0, 400, inner = edge?.first, outer = edge?.second)
    }

    private fun problems(web: ParityGates.Run?, vitro: ParityGates.Run?) = ParityGates.matchTexts(listOfNotNull(web), listOfNotNull(vitro)).flatMap { it.problems }

    @Test
    fun aLineOnTheEdgeMayShowOnOneSideOnly() {
        assertEquals(null, run(7491.546f))
        val edge = run(7490.8f)!!
        assertEquals("" to "Novem", edge.inner to edge.outer)
        assertEquals(emptyList<String>(), problems(null, edge))
        assertEquals(emptyList<String>(), problems(edge, null))
        // The top edge too.
        assertEquals("", run(6940.3f)!!.inner)
        assertEquals(null, run(6939.6f))
    }

    @Test
    fun aLineThatClearlyShowsOnOneSideOnlyStillFails() {
        for (mid in listOf(7490.4f, 7480f, 6940.6f)) {
            val clear = run(mid)!!
            assertEquals("$mid", null, clear.inner)
            assertEquals(listOf("extra in Vitro: “Novem”"), problems(null, clear))
            assertEquals(listOf("not in Vitro: “Novem”"), problems(clear, null))
        }
    }

    @Test
    fun aLineOnTheEdgeExcusesNothingElse() {
        // Another text clearly shown, and one of a wrapped run's lines on the edge.
        val other = ParityGates.Run("Dentist", "Dentist", 1, null, 14.0, 400)
        assertEquals(listOf("extra in Vitro: “Dentist”"), ParityGates.matchTexts(emptyList(), listOf(run(7490.8f)!!, other)).flatMap { it.problems })
        val two = ParityGates.Run("ab cd", "ab cd", 2, null, 14.0, 400, inner = "ab", outer = "ab\ncd")
        assertEquals(listOf("extra in Vitro: “ab cd”"), problems(null, two))
        assertEquals(emptyList<String>(), problems(ParityGates.Run("ab", "ab cd", 1, null, 14.0, 400, inner = "ab", outer = "ab\ncd"), two))
    }
}
