/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.LogbookNode
import dev.glassworks.engine.vitro.cards.MoreInfoHistoryView
import dev.glassworks.engine.vitro.cards.MoreInfoLogbookView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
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
 * The More Info sheet's History and Activity sections in a right-to-left HA language, as a panel lays them out (#3027):
 * no `supportsRtl`, so only the Hebrew profile says the page reads from the right. HA's `ha-more-info-history` and
 * `ha-more-info-logbook` set no `direction`: each header has its title on the right and Show more on the left, and each
 * logbook row has its dot and value on the right, its time and a left chevron on the left (case
 * `rtl-he-more-info-activity`). In an English profile all of it stays left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MoreInfoActivityRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val now = 1_794_499_680_000L
    private val nowSec = now / 1000.0
    private val events = ArrayList<(JSONObject, Boolean) -> Unit>()

    @After fun tearDown() {
        HaLocale.set(FrontendLocale(), notify = false)
        HaDisplay.reset()
        HaText.reset()
    }

    private fun open(): MoreInfoSheet {
        val store = EntityStore().apply {
            putLocal(EntityState(DOOR, "off", mapOf("device_class" to "door", "friendly_name" to "Front Door")))
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("components", JSONArray(listOf("logbook", "history"))) },
            haUser = { JSONObject().put("is_admin", false) },
            callWs = { _, _ -> },
            subscribeWsFresh = { message, onEvent, _ ->
                if (message().getString("type") == "logbook/event_stream") events += onEvent
                ({})
            },
            now = { now },
        )
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(DOOR)
        ShadowLooper.idleMainLooper()
        val rows = listOf(row("on", 3_600.0), row("off", 1_800.0))
        events.forEach { it(JSONObject().put("events", JSONArray(rows)).put("start_time", nowSec - 86_400).put("end_time", nowSec), false) }
        repeat(3) { ShadowLooper.idleMainLooper() }
        return sheet
    }

    private fun row(state: String, agoSec: Double) = JSONObject().put("entity_id", DOOR).put("when", nowSec - agoSec).put("state", state)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    /** Where [tv]'s first line's ink starts and ends, px from the window's left. */
    private fun ink(tv: TextView): IntRange {
        val l = tv.layout
        return (x(tv) + tv.totalPaddingLeft + l.getLineLeft(0).toInt())..(x(tv) + tv.totalPaddingLeft + l.getLineRight(0).toInt())
    }

    private fun text(root: View, s: String): TextView =
        all(root).filterIsInstance<TextView>().first { it.text.toString().trim('\u200e', '\u200f') == s && it.isShown }

    /** A section's title, its Show more, and (the Activity section's) first row's node, value, time and chevron. */
    private class Parts(val title: TextView, val more: TextView)

    private fun header(section: View, titleKey: String) =
        Parts(text(section, HaText.ui(titleKey)), text(section, HaText.ui("ui.dialogs.more_info_control.show_more")))

    private fun firstRow(sheet: View): List<View> {
        val logbook = all(sheet).filterIsInstance<MoreInfoLogbookView>().single()
        val node = all(logbook).filterIsInstance<LogbookNode>().first()
        val row = node.parent as View
        val texts = all(row).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }
        val chevron = all(row).filterIsInstance<MdiIconView>().last()
        return listOf(node, texts.first(), texts.last(), chevron)
    }

    @Test fun inAnEnglishProfileTheSectionsRunFromTheLeft() {
        val sheet = open()
        for ((section, key) in listOf(all(sheet).filterIsInstance<MoreInfoHistoryView>().single() to "ui.dialogs.more_info_control.history",
            all(sheet).filterIsInstance<MoreInfoLogbookView>().single() to "ui.dialogs.more_info_control.logbook")) {
            val h = header(section, key)
            assertTrue("$key: the title left of Show more", ink(h.title).last < ink(h.more).first)
        }
        val (node, value, time, chevron) = firstRow(sheet)
        assertTrue("the dot, the value, the time, the chevron from the left", x(node) < ink(value as TextView).first && ink(value).last < ink(time as TextView).first && ink(time).last < x(chevron))
        assertTrue("a right chevron", (chevron as MdiIconView).icon.endsWith("chevron-right"))
    }

    @Test fun bothHebrewShowMoreLinksHaveOneSolidUnderlinePixelAtHdpi() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        HaText.install("he", mapOf("ui.dialogs.more_info_control.show_more" to "הצג עוד"))
        val sheet = open()
        val links = all(sheet).filterIsInstance<TextView>().filter {
            it.text.toString() == HaText.ui("ui.dialogs.more_info_control.show_more") && it.isShown
        }
        assertEquals(2, links.size)
        for (link in links) {
            val bitmap = Bitmap.createBitmap(link.width, link.height, Bitmap.Config.ARGB_8888)
            link.draw(Canvas(bitmap))
            // הצג עוד has no descender crossing the line. Only its underline spans the whole run.
            val rows = (0 until bitmap.height).filter { y ->
                (0 until bitmap.width).count { x -> Color.alpha(bitmap.getPixel(x, y)) > 128 } > bitmap.width * 0.8
            }
            assertEquals("underline rows $rows", 1, rows.size)
        }
    }

    @Test fun inAHebrewProfileTheSectionsRunFromTheRight() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val sheet = open()
        for ((section, key) in listOf(all(sheet).filterIsInstance<MoreInfoHistoryView>().single() to "ui.dialogs.more_info_control.history",
            all(sheet).filterIsInstance<MoreInfoLogbookView>().single() to "ui.dialogs.more_info_control.logbook")) {
            val h = header(section, key)
            assertTrue("$key: the title right of Show more", ink(h.title).first > ink(h.more).last)
            assertTrue("$key: the title ends on the right", ink(h.title).last > sheet.width / 2)
        }
        val (node, value, time, chevron) = firstRow(sheet)
        assertTrue("the dot, the value, the time, the chevron from the right", x(node) > ink(value as TextView).last && ink(value).first > ink(time as TextView).last && ink(time).first > x(chevron))
        assertTrue("a left chevron", (chevron as MdiIconView).icon.endsWith("chevron-left"))
    }

    private companion object {
        const val DOOR = "binary_sensor.front_door"
    }
}
