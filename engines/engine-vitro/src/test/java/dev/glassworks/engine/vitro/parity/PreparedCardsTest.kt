/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.FakeHaServer
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.readyAhead
import dev.glassworks.engine.vitro.useTestSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Every card type idle time builds ahead ([readyAhead]), with real configs from the parity corpus: hidden, it asks Home
 * Assistant for nothing, and as its page opens it looks as one built then. A type that can't is named in
 * PreparedViewInputs.kt and made as the page opens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1600dp-mdpi")
class PreparedCardsTest {
    private val root = ParityFiles.committed
    private val now = 1_798_550_400_000L

    @After fun done() {
        ImageLoads.onStartForTests = null
        VitroClock.reset()
    }

    /** A few of each type, spread over its cases, so an option far down the list has its turn too. */
    private fun casesByType(): Map<String, List<ParityCase>> =
        ParityCase.loadAll(root).filter { it.card != null && it.device == null && it.panel == null && it.route == ParityRoute.NATIVE }
            .groupBy { it.card!!.optString("type") }.filterKeys { CardSpecs[it] != null }
            .mapValues { (_, all) -> ((0 until PER_TYPE).map { all[it * all.size / PER_TYPE] } + all.filter { it.id in ASKED }).distinct() }

    private fun store(case: ParityCase) = EntityStore().also { store ->
        val given = case.withFixture(root).frontendFixture?.optJSONObject("states") ?: return@also
        val states = JSONObject()
        for (id in given.keys()) {
            val state = given.optJSONObject(id) ?: continue
            states.put(id, JSONObject().put("s", state.optString("state")).put("a", state.optJSONObject("attributes") ?: JSONObject()).put("lc", now / 1000.0 - 600))
        }
        store.applyCompressedEvent(JSONObject().put("a", states), snapshotScope = emptySet())
    }

    private inner class Page(case: ParityCase, sections: Boolean) {
        private val window = Robolectric.buildActivity(Activity::class.java).setup()
        private val activity = window.get()
        val asked = ArrayList<String>()
        val store = store(case)
        val owner = VitroView(activity, store, Color.BLACK)

        private fun ask(what: String): () -> Unit {
            asked += what
            return {}
        }

        init {
            owner.haOrigin = { FakeHaServer.BASE }
            owner.resourcesList = emptyList()
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(2_048L shl 20, 128L shl 20, 4_096L shl 20, false) }
            owner.onWebView = { _, decision -> asked += "web view: ${decision.reason}" }
            owner.useTestSession(VitroSession(
                haBase = "http://127.0.0.1:9", store = store, accessToken = { FakeHaServer.TOKEN },
                haUser = { JSONObject().put("id", "u").put("name", "Sam").put("is_admin", true) },
                haConfig = { JSONObject().put("version", "2026.12.3").put("time_zone", "UTC").put("components", JSONArray(listOf("history", "energy", "recorder"))) },
                callService = { d, s, _, _ -> asked += "service $d.$s" }, callWs = { m, _ -> asked += m.optString("type") },
                navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> asked += "history" }, fetchStateHistory = { _, _, _, _, _ -> asked += "state history" },
                subscribeTemplate = { _, _ -> ask("template") }, subscribeWs = { m, _, _ -> ask(m.optString("type")) },
                subscribeForecast = { _, _, _ -> ask("forecast") },
                watchEntity = { asked += "entity $it" }, watchAllEntities = { asked += "every entity" },
                openIslandPage = { asked += "island"; null },
            ))
            activity.setContentView(owner, FrameLayout.LayoutParams(960, 1600))
            layout()
            val link = JSONObject("""{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/page"}}""")
            val cards = JSONArray().put(JSONObject(case.card.toString())).put(JSONObject().put("type", "markdown").put("content", "After"))
            val page = JSONObject().put("path", "page")
            if (sections) page.put("type", "sections").put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", cards)))
            else page.put("cards", cards)
            val views = JSONArray().put(JSONObject().put("path", "home").put("cards", JSONArray().put(link))).put(page)
            val config = JSONObject().put("views", views)
            case.buttonCardTemplates?.let { config.put("button_card_templates", it) }
            owner.setDashboard(LovelaceParser.parseDashboard(config), "home")
        }

        fun layout() {
            owner.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, 960, 1600)
        }

        val prepared get() = 1 in owner.viewCache.preparedViews && 1 !in owner.viewCache.unfinished

        fun open() {
            // Another test in this process may have left a load open.
            val open = VitroCardContext.pendingImageLoads.get()
            owner.navigateToView("page")
            repeat(3) {
                layout()
                idle(100)
                // Pictures are read on threads of their own, and give their card its height.
                val until = System.nanoTime() + 2_000_000_000L
                while (VitroCardContext.pendingImageLoads.get() > open && System.nanoTime() < until) {
                    Thread.sleep(2)
                    idle(10)
                }
            }
        }

        /** Every card, text and spoken name on the page, with where it is. */
        fun look(): List<String> {
            val out = ArrayList<String>()
            val tree = owner.viewCache[1] ?: return listOf("no page")
            fun walk(v: View, x: Int, y: Int) {
                if (v.visibility != View.VISIBLE) return
                val at = Rect(x + v.left, y + v.top, x + v.right, y + v.bottom).toShortString()
                if (v is CardSurface) out += "card $at"
                if (v is TextView && !v.text.isNullOrEmpty()) out += "text $at ${v.text}"
                v.contentDescription?.takeIf { it.isNotEmpty() }?.let { out += "says $it" }
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), x + v.left - v.scrollX, y + v.top - v.scrollY)
            }
            walk(tree, 0, 0)
            return out
        }

        fun close() {
            owner.closeIslands()
            owner.keptViews.stop()
            activity.setContentView(View(activity))
            window.pause().stop().destroy()
            idle(50)
        }
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun check(type: String, case: ParityCase, sections: Boolean): String? {
        val waited = Page(case, sections)
        try {
            val page = waited.owner.dashboard!!.views[1]
            val card = if (sections) page.sections.first().cards.first() else page.cards.first()
            if (!card.readyAhead()) return null
            waited.asked.clear()
            val images = ArrayList<String>()
            ImageLoads.onStartForTests = { images += "picture" }
            idle(6_000)
            if (!waited.prepared) {
                return if (type in ON_OPENING) null else "$type (${case.id}) is ready ahead, but its page isn't prepared"
            }
            checked[type] = (checked[type] ?: 0) + 1
            val hidden = (waited.asked + images).distinct()
            ImageLoads.onStartForTests = null
            if (hidden.isNotEmpty()) return "$type (${case.id}) asks while hidden: $hidden"
            waited.open()
            val got = waited.look()
            VitroImageCache.clear()
            val fresh = Page(case, sections)
            val expected = try {
                fresh.owner.idlePreparer.stop()
                fresh.open()
                fresh.look()
            } finally {
                fresh.close()
            }
            if (got == expected) return null
            return "$type (${case.id}) opens with ${(got - expected.toSet()).take(4)} instead of ${(expected - got.toSet()).take(4)}"
        } finally {
            waited.close()
        }
    }

    private val checked = sortedMapOf<String, Int>()

    @Test fun everyTypeBuiltAheadIsQuietAndRight() {
        VitroClock.freeze(now)
        val problems = ArrayList<String>()
        for ((type, cases) in casesByType()) cases.forEachIndexed { i, case ->
            runCatching { check(type, case, sections = i % 2 == 1) }
                .onSuccess { if (it != null) problems += it }
                .onFailure { problems += "$type (${case.id}) threw $it" }
        }
        println("Prepared cards checked: ${checked.size} $checked")
        println("Prepared card problems: ${problems.size}\n${problems.joinToString("\n")}")
        assertEquals("", problems.joinToString("\n"))
        assertEquals("every other type was prepared and compared", ON_OPENING, casesByType().keys - checked.keys)
    }

    private companion object {
        const val PER_TYPE = 3

        /** The types that are only made as their page opens. A new type belongs here only on purpose. */
        val ON_OPENING = setOf(
            "calendar", "custom:auto-entities", "discovered-devices", "entity-filter", "history-graph", "iframe",
            "logbook", "repairs", "statistics-graph", "updates", "weather-forecast",
        )

        /** Read the entity registry before their page opened, found with all of the corpus. */
        val ASKED = setOf("t-feature-valve-position-favorite-available-to-unavailable", "tile-light-features-light-theme", "tile-timer-features-light-theme")
    }
}
