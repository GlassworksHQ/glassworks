/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardGate
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.EntityFilterBadge
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildBadge
import dev.glassworks.engine.vitro.ui.canPrepare
import dev.glassworks.engine.vitro.ui.cardsAhead
import dev.glassworks.engine.vitro.ui.filterInnerParsesForTests
import dev.glassworks.engine.vitro.ui.idleInputs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Filter views (`entity-filter` and `custom:auto-entities`) (#5429):
 * - Bounded native `entity-filter` views prepare ahead, stay quiet while hidden, and re-check synchronously on show.
 * - Mixed views with `auto-entities` (`show_empty: false`) prepare sibling cards and build `auto-entities` fresh on show.
 * - `auto-entities`-only views stay cold (unbounded match count, whole-store `subscribeAny`, dynamic inner cards).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class PreparedFilterViewsTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @After fun tearDown() {
        VitroClock.reset()
    }

    private inner class Host(
        views: List<JSONObject>,
        val store: EntityStore = EntityStore(),
        totalMb: Long = 2_048,
    ) {
        val asked = ArrayList<String>()
        val owner = VitroView(activity, store, Color.BLACK)

        init {
            owner.useTestSession(
                testSession(
                    store = store,
                    callWs = { msg, _ -> asked += msg.optString("type") },
                    fetchHistory = { _, _, _ -> asked += "history" },
                    subscribeWs = { msg, _, _ -> asked += msg.optString("type"); {} },
                    subscribeTemplate = { _, _ -> asked += "template"; {} },
                ),
            )
            owner.resourcesList = emptyList()
            owner.onWebView = { _, _ -> asked += "frontend" }
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = {
                IdleViewPreparer.MemorySnapshot(totalMb / 2 shl 20, 64L shl 20, totalMb shl 20, false)
            }
            activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
            layout()
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray(views))), "home")
            layout()
        }

        fun layout() {
            owner.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, 1024, 600)
        }
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun home(path: String) = JSONObject()
        .put("path", "home").put("title", "Home")
        .put("cards", JSONArray().put(JSONObject().put("type", "button").put("name", "Open")
            .put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/lovelace/$path"))))

    private fun md(text: String) = JSONObject().put("type", "markdown").put("content", text)

    private fun visibleTexts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v.visibility != View.VISIBLE) return out
        if (v is EntityRowView && v.nameText.isNotEmpty()) out += v.nameText.toString()
        if (v is TextView && !v.text.isNullOrEmpty()) out += v.text.toString()
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) visibleTexts(v.getChildAt(i), out)
        }
        return out
    }

    @Test fun entityFilterOnlyViewsPrepareStayQuietAndRecheckOnShow() {
        val entitiesFilter = JSONObject("""{
            "type": "entity-filter",
            "entities": ["light.alpha", "light.beta"],
            "state_filter": ["on"]
        }""")
        val glanceFilter = JSONObject("""{
            "type": "entity-filter",
            "card": {"type": "glance"},
            "entities": ["light.alpha", "light.beta"],
            "state_filter": ["on"]
        }""")
        val cases = listOf(
            JSONObject().put("path", "f").put("type", "masonry").put("cards", JSONArray().put(entitiesFilter)),
            JSONObject().put("path", "f").put("type", "sections").put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(glanceFilter)))),
            JSONObject().put("path", "f").put("type", "panel").put("cards", JSONArray().put(entitiesFilter)),
        )

        for (view in cases) {
            val store = EntityStore().apply {
                putLocal(EntityState("light.alpha", "on", mapOf("friendly_name" to "Alpha Lamp")))
                putLocal(EntityState("light.beta", "off", mapOf("friendly_name" to "Beta Lamp")))
            }
            val host = Host(listOf(home("f"), view), store = store, totalMb = 1_024)
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

            val prepared = host.owner.viewCache[1]
            assertNotNull("entity-filter ${view.getString("type")} view must be prepared", prepared)
            assertTrue(1 in host.owner.viewCache.preparedViews)
            assertFalse(1 in host.owner.viewCache.unfinished)
            assertEquals(emptyList<String>(), host.asked)

            // Flip states while hidden: prepared view must post zero main-thread work.
            val main = Shadows.shadowOf(Looper.getMainLooper())
            var messages = 0
            repeat(5) { step ->
                store.putLocal(EntityState("light.alpha", if (step % 2 == 0) "off" else "on", mapOf("friendly_name" to "Alpha Lamp")))
                store.putLocal(EntityState("light.beta", if (step % 2 == 0) "on" else "off", mapOf("friendly_name" to "Beta Lamp")))
                if (!main.isIdle) messages++
                val next = main.nextScheduledTaskTime
                if (!next.isZero && next.toMillis() <= SystemClock.uptimeMillis() + 1_000L) messages++
                idle(1_000)
            }
            assertEquals("zero main-thread refreshes while hidden", 0, messages)

            // Final state before open: only Beta Lamp is on.
            store.putLocal(EntityState("light.alpha", "off", mapOf("friendly_name" to "Alpha Lamp")))
            store.putLocal(EntityState("light.beta", "on", mapOf("friendly_name" to "Beta Lamp")))

            host.owner.navigateToView("f")
            host.layout()
            assertSame("tap must show the prepared view object", prepared, host.owner.viewCache[1])
            // Immediately after navigateToView (before any extra idle), the old list must NEVER be seen!
            val shown = visibleTexts(prepared!!)
            assertTrue("Beta Lamp must be visible immediately on show: $shown", "Beta Lamp" in shown)
            assertFalse("Alpha Lamp (stale) must NOT be visible on show: $shown", "Alpha Lamp" in shown)
        }
    }

    @Test fun entityFilterShowEmptyFalseTransitionsSectionVisibilityCleanlyOnShow() {
        val filter = JSONObject("""{
            "type": "entity-filter",
            "show_empty": false,
            "entities": ["light.office"],
            "state_filter": ["on"],
            "grid_options": {"rows": 16}
        }""")
        val section0 = JSONObject().put("type", "grid").put("cards", JSONArray().put(filter))
        val section1 = JSONObject().put("type", "grid").put("cards", JSONArray((0 until 10).map { md("Control $it") }))
        val view = JSONObject().put("path", "f").put("type", "sections").put("max_columns", 1)
            .put("sections", JSONArray().put(section0).put(section1))

        // Case 1: matching while prepared, then turns off before show -> Section 0 hides immediately, Control 0 shows.
        run {
            val store = EntityStore().apply { putLocal(EntityState("light.office", "on", mapOf("friendly_name" to "Office"))) }
            val host = Host(listOf(home("f"), view), store = store)
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
            val prepared = host.owner.viewCache.getValue(1)
            store.putLocal(EntityState("light.office", "off", mapOf("friendly_name" to "Office")))
            host.owner.navigateToView("f")
            host.layout()
            assertSame(prepared, host.owner.viewCache[1])
            val texts = visibleTexts(prepared)
            assertFalse("Office hidden on show: $texts", "Office" in texts)
            assertTrue("Control 0 visible on show: $texts", "Control 0" in texts)
        }

        // Case 2: empty while prepared, then turns on before show -> Section 0 appears immediately with Office.
        run {
            val store = EntityStore().apply { putLocal(EntityState("light.office", "off", mapOf("friendly_name" to "Office"))) }
            val host = Host(listOf(home("f"), view), store = store)
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
            val prepared = host.owner.viewCache.getValue(1)
            store.putLocal(EntityState("light.office", "on", mapOf("friendly_name" to "Office")))
            host.owner.navigateToView("f")
            host.layout()
            assertSame(prepared, host.owner.viewCache[1])
            val texts = visibleTexts(prepared)
            assertTrue("Office visible on show: $texts", "Office" in texts)
            assertTrue("Control 0 visible on show: $texts", "Control 0" in texts)
        }
    }

    @Test fun entityFilterWithHeavyOrOversizedInnerCardStaysDeferred() {
        val store = EntityStore().apply {
            for (i in 0 until 30) putLocal(EntityState("sensor.s$i", "on", mapOf("friendly_name" to "S$i")))
        }
        val heavyFilter = JSONObject("""{"type":"entity-filter","card":{"type":"history-graph"},"entities":["sensor.s0"],"state_filter":["on"]}""")
        val hugeFilter = JSONObject().put("type", "entity-filter")
            .put("entities", JSONArray((0 until 30).map { "sensor.s$it" }))
            .put("state_filter", JSONArray().put("on"))

        // Heavy-inner or oversized entity-filter alone stays cold.
        for (card in listOf(heavyFilter, hugeFilter)) {
            val host = Host(listOf(home("f"), JSONObject().put("path", "f").put("type", "masonry").put("cards", JSONArray().put(card))), store = store)
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
            assertNull("unsafe entity-filter alone must stay cold", host.owner.viewCache[1])
            assertEquals("zero history fetches while hidden", emptyList<String>(), host.asked)
        }

        // Beside a ready card: sibling prepares, heavy entity-filter waits until open.
        val mixed = JSONObject().put("path", "f").put("type", "masonry").put("cards", JSONArray().put(md("Ready")).put(heavyFilter))
        val host = Host(listOf(home("f"), mixed), store = store)
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
        val prepared = host.owner.viewCache[1]
        assertNotNull(prepared)
        assertEquals("zero history fetches while hidden", emptyList<String>(), host.asked)

        host.owner.navigateToView("f")
        host.layout()
        idle(200)
        assertSame(prepared, host.owner.viewCache[1])
        assertTrue("history fetched only on show: ${host.asked}", host.asked.any { it.startsWith("history") })
    }

    @Test fun mixedViewWithAutoEntitiesShowEmptyFalsePreparesSiblingsAndEvaluatesFreshOnShow() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.one", "on", mapOf("friendly_name" to "One")))
            putLocal(EntityState("light.two", "off", mapOf("friendly_name" to "Two")))
        }
        val auto = JSONObject("""{
            "type": "custom:auto-entities",
            "show_empty": false,
            "card": {"type": "entities"},
            "filter": {"include": [{"domain": "light", "state": "on"}]},
            "grid_options": {"rows": 16}
        }""")
        val section0 = JSONObject().put("type", "grid").put("cards", JSONArray().put(auto))
        val section1 = JSONObject().put("type", "grid").put("cards", JSONArray((0 until 8).map { md("Sibling $it") }))
        val sectionsView = JSONObject().put("path", "mix").put("type", "sections").put("max_columns", 1)
            .put("sections", JSONArray().put(section0).put(section1))

        val host = Host(listOf(home("mix"), sectionsView), store = store)
        val baseAnyListeners = store.anyListenerCount()
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull("mixed view with auto-entities show_empty:false must be prepared", prepared)
        assertEquals("auto-entities must not subscribeAny while hidden", baseAnyListeners, store.anyListenerCount())

        // Turn both off while hidden -> auto-entities will be empty (GONE) on open.
        store.putLocal(EntityState("light.one", "off", mapOf("friendly_name" to "One")))
        host.owner.navigateToView("mix")
        host.layout()
        assertSame("tap must reuse prepared view", prepared, host.owner.viewCache[1])
        val texts = visibleTexts(prepared!!)
        assertFalse("One must not show when empty", "One" in texts)
        assertTrue("Sibling 0 must show on first frame: $texts", "Sibling 0" in texts)
    }

    @Test fun autoEntitiesOnlyViewStaysCold() {
        val store = EntityStore().apply { putLocal(EntityState("light.one", "on", mapOf("friendly_name" to "One"))) }
        val auto = JSONObject("""{
            "type": "custom:auto-entities",
            "card": {"type": "entities"},
            "filter": {"include": [{"domain": "light", "state": "on"}]}
        }""")
        val view = JSONObject().put("path", "only").put("type", "masonry").put("cards", JSONArray().put(auto))
        val host = Host(listOf(home("only"), view), store = store)
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
        assertNull("auto-entities-only view must stay cold", host.owner.viewCache[1])
    }

    @Test fun entityFilterBadgeWithTimeConditionCatchesUpOnOpen() {
        HaLocale.applyConfig(JSONObject("""{"time_zone":"UTC"}"""))
        HaLocale.set(FrontendLocale(language = "en", timeZone = "server"), notify = false)
        VitroClock.freeze(Instant.parse("2027-01-04T07:50:00Z").toEpochMilli())

        val store = EntityStore().apply {
            putLocal(EntityState("light.morning", "on", mapOf("friendly_name" to "Morning Lamp")))
            putLocal(EntityState("light.porch", "off", mapOf("friendly_name" to "Porch Lamp")))
        }
        val badge = JSONObject("""{
            "type": "entity-filter",
            "entities": [
                {"entity": "light.morning", "show_name": true, "visibility": [{"condition": "time", "after": "08:00", "before": "09:00"}]},
                {"entity": "light.porch", "show_name": true}
            ],
            "state_filter": ["on"]
        }""")
        val view = JSONObject().put("path", "badge").put("title", "Badge").put("type", "masonry")
            .put("badges", JSONArray().put(badge))
            .put("cards", JSONArray().put(md("Body")))

        val host = Host(listOf(home("badge"), view), store = store)
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull("view with entity-filter badge must be prepared", prepared)
        val before = visibleTexts(prepared!!)
        assertFalse("morning badge must be hidden at 07:50: $before", "Morning Lamp" in before)
        assertFalse("porch badge must be hidden while off: $before", "Porch Lamp" in before)

        // Advance time past 08:00 (no state change on light.morning) and turn light.porch on while hidden.
        VitroClock.freeze(Instant.parse("2027-01-04T08:10:00Z").toEpochMilli())
        store.putLocal(EntityState("light.porch", "on", mapOf("friendly_name" to "Porch Lamp")))
        host.owner.navigateToView("badge")
        host.layout()
        assertSame("tap must reuse prepared view", prepared, host.owner.viewCache[1])
        val shown = visibleTexts(prepared)
        assertTrue("time-gated badge catches up on open: $shown", "Morning Lamp" in shown)
        assertTrue("state-filtered badge catches up on open: $shown", "Porch Lamp" in shown)

        // Direct EntityFilterBadge check: time condition inside `conditions:` catches up on CardGate.catchUpBeforeShow()
        // even with zero entity changes.
        VitroClock.freeze(Instant.parse("2027-01-04T07:50:00Z").toEpochMilli())
        val gate = CardGate(outer = null, shown = false, onEntity = {})
        val ctx = VitroCardContext(
            session = testSession(store = store),
            scope = CardScope(context = activity, theme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true), build = ViewBuildTag(), gate = gate),
        )
        val directCfg = LovelaceParser.parseCard(JSONObject("""{
            "type": "entity-filter",
            "entities": [{"entity": "light.morning", "show_name": true}],
            "conditions": [{"condition": "time", "after": "08:00", "before": "09:00"}]
        }"""), strip = false)
        val direct = EntityFilterBadge(ctx, directCfg) { b -> host.owner.buildBadge(b, ctx) }
        direct.setPageHidden(true)
        assertEquals("empty before 08:00", 0, direct.childCount)
        VitroClock.freeze(Instant.parse("2027-01-04T08:10:00Z").toEpochMilli())
        direct.setPageHidden(false)
        gate.catchUpBeforeShow()
        assertEquals("EntityFilterBadge must catch up time condition on prepared-view open", 1, direct.childCount)
    }

    @Test fun entityFilterInnerCardIsParsedOncePerCardDuringPlanning() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        }
        val viewJson = JSONObject().put("path", "once").put("type", "masonry").put(
            "cards",
            JSONArray().put(JSONObject("""{"type":"entity-filter","show_empty":false,"entities":["light.a"],"state_filter":["on"]}""")),
        )
        val host = Host(listOf(home("once"), viewJson), store = store)
        val target = host.owner.dashboard!!.views[1]
        filterInnerParsesForTests = 0
        repeat(4) {
            assertTrue(host.owner.canPrepare(target))
            assertEquals(1, host.owner.cardsAhead(target).size)
            host.owner.idleInputs(target, emptySet())
        }
        assertEquals("entity-filter innerCard must be cached per card config", 1, filterInnerParsesForTests)
    }
}
