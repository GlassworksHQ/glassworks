/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.TimeZone

/**
 * The calendar card's list in German, a week with all-day events and an empty one, for a PR's screenshots. Only with
 * `-PvitroMockupDir=<dir>` (`./gradlew :engine-vitro:testDebugUnitTest --tests '*CalendarLocaleMockups*'
 * -PvitroMockupDir=<dir>`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarLocaleMockups {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dir: String? = System.getProperty("vitro.mockupDir")

    private fun shot(name: String, next: Boolean) {
        val store = EntityStore()
        store.putLocal(EntityState("calendar.maintenance", "off", mapOf("friendly_name" to "Maintenance")))
        val events = JSONArray("""[
            {"start": "2026-11-26", "end": "2026-11-27", "summary": "Filter reinigen"},
            {"start": "2026-11-24", "end": "2026-11-25", "summary": "Ölwechsel"}
        ]""")
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", events)); {} },
            now = { 1_795_543_680_000L }, // 2026-11-24 10:08 in Los Angeles
        )
        val c = CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "calendar", "entities": ["calendar.maintenance"], "initial_view": "listWeek"}""",
        )))
        val (w, h) = 500 to 376
        fun layout() {
            ShadowLooper.idleMainLooper()
            c.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            c.layout(0, 0, w, h)
        }
        activity.setContentView(c)
        layout(); layout()
        if (next) {
            fun all(v: View): List<View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            all(c).first { it.contentDescription == HaText.ui("ui.common.next") }.performClick()
            layout(); layout()
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF111111.toInt())
        c.draw(Canvas(bmp))
        File(dir!!).also { it.mkdirs() }.let { out -> File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test fun germanList() {
        assumeTrue("only with -PvitroMockupDir", dir != null)
        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        HaLocale.deviceZoneChanged(null)
        HaLocale.set(FrontendLocale(language = "de"), notify = false)
        // HA's own German for the card's header, as a panel signed in to a German profile has it.
        val de = javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/locale/strings-de.json")!!.use { s ->
            JSONObject(s.readBytes().toString(Charsets.UTF_8)).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
        }
        HaText.install("de", de)
        try {
            shot("calendar-de-list", next = false)
            shot("calendar-de-list-empty", next = true)
        } finally {
            HaText.install("en", emptyMap())
            HaLocale.reset()
            TimeZone.setDefault(zone)
            HaLocale.deviceZoneChanged(null)
        }
    }
}
