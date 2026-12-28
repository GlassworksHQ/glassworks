/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.cards.AutoEntitiesCardView
import dev.glassworks.engine.vitro.cards.AutoEntitiesFilter
import dev.glassworks.engine.vitro.cards.CompiledAutoEntities
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.fallbackDecision
import dev.glassworks.engine.vitro.ui.matchedIconColorReason
import dev.glassworks.engine.vitro.ui.matchedNeedFrontend
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * auto-entities re-filters on every state, and HA's states arrive on the socket's thread (`vitro-ha-ws`) while the
 * queued refresh clears its flag on the main thread. The flag is the one check-then-act both threads share: a plain
 * field there lets the socket's thread read a stale `true` and drop the state for good, as BuildScheduler's own queued
 * check avoids with an [AtomicBoolean].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AutoEntitiesRefreshTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun tearDown() {
        HaDisplay.reset()
        HaText.reset()
    }

    private fun auto(configJson: String = """{"type": "custom:auto-entities", "card": {"type": "entities"},
            "filter": {"include": [{"domain": "light"}]}}"""): AutoEntitiesCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val config = LovelaceParser.parseCard(JSONObject(configJson))
        return AutoEntitiesCardView(ctx, config) { View(activity) }
    }

    /**
     * The queued-refresh flag is read and set on the socket's thread and cleared on the main one: an atomic
     * compare-and-set, never a plain field. The interleaving that loses a state (a stale read of a cleared flag) is a
     * memory-visibility race no JVM test can force on demand, so this checks the flag's kind.
     */
    @Test fun theQueuedRefreshFlagIsAtomic() {
        val field = AutoEntitiesCardView::class.java.getDeclaredField("pending")
        assertEquals(AtomicBoolean::class.java, field.type)
    }

    @Test fun aRegistryThatLandsAfterTheFirstBuildFindsItsIntegrations() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        store.putLocal(EntityState("light.b", "on", emptyMap()))
        val auto = auto("""{"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"integration": "hue"}]}}""")
        activity.setContentView(auto)
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), auto.matchedEntities)
        HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "light.a", "pl": "hue"}, {"ei": "light.b", "pl": "zha"}]}"""))
        store.renotifyAll()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.a"), auto.matchedEntities)
        // Read again after a change in Home Assistant: no state changed, and the card still follows.
        HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "light.b", "pl": "hue"}]}"""))
        store.renotifyAll()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.b"), auto.matchedEntities)
    }

    @Test fun statesFromManyThreadsAllReachTheMatch() {
        val auto = auto()
        activity.setContentView(auto)
        ShadowLooper.idleMainLooper()
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        val ids = (0 until 200).map { "light.l%03d".format(it) }
        try {
            ids.chunked(50).forEach { chunk ->
                pool.execute {
                    start.await()
                    chunk.forEach { store.putLocal(EntityState(it, "on", emptyMap())) }
                }
            }
            start.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        ShadowLooper.idleMainLooper(AutoEntitiesCardView.REFRESH_COOLDOWN_MS, TimeUnit.MILLISECONDS)
        assertEquals(ids.toSet(), auto.matchedEntities.toSet())
    }

    @Test fun translatedStatesRefreshWhenDisplayDataArrivesAndOnReattach() {
        store.putLocal(EntityState("light.desk", "on", emptyMap()))
        val auto = auto("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"light","state":"Ligado"}]}}""")
        activity.setContentView(auto)
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), auto.matchedEntities)

        // Translations arrive later -> EntityStore.renotifyAll() notifies DISPLAY_KEY -> card re-filters.
        HaDisplay.applyTranslations(
            JSONObject("""{"resources":{"component.light.entity_component._.state.on":"Ligado"}}"""),
            component = true,
            requested = listOf("light"),
        )
        store.renotifyAll()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.desk"), auto.matchedEntities)

        // Detach: display updates while detached don't run; re-attaching catches up via displayGeneration.
        val parent = auto.parent as android.view.ViewGroup
        parent.removeView(auto)
        val countDetached = auto.refreshCount
        HaDisplay.applyTranslations(
            JSONObject("""{"resources":{"component.light.entity_component._.state.on":"Encendido"}}"""),
            component = true,
            requested = listOf("light"),
        )
        store.renotifyAll()
        ShadowLooper.idleMainLooper()
        assertEquals("detached card must not refresh on DISPLAY_KEY", countDetached, auto.refreshCount)

        parent.addView(auto)
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), auto.matchedEntities)
    }

    @Test fun cooldownCoalescesRapidChangesWithoutDroppingTheLastOne() {
        val auto = auto()
        activity.setContentView(auto)
        ShadowLooper.idleMainLooper()
        val initialRefreshes = auto.refreshCount

        // First live state change runs on the next pass and starts the 500 ms cooldown.
        store.putLocal(EntityState("light.first", "on", emptyMap()))
        ShadowLooper.idleMainLooper()
        assertEquals(initialRefreshes + 1, auto.refreshCount)
        assertEquals(listOf("light.first"), auto.matchedEntities)

        // Burst of 10 changes within the 500 ms cooldown: none triggers an immediate refresh.
        for (i in 1..10) {
            ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
            store.putLocal(EntityState("light.burst_$i", "on", emptyMap()))
        }
        assertEquals("no extra refresh during cooldown", initialRefreshes + 1, auto.refreshCount)

        // After the cooldown elapses, one trailing refresh runs and includes the last change.
        ShadowLooper.idleMainLooper(AutoEntitiesCardView.REFRESH_COOLDOWN_MS, TimeUnit.MILLISECONDS)
        assertEquals(initialRefreshes + 2, auto.refreshCount)
        assertTrue("last burst entity must not be lost", "light.burst_10" in auto.matchedEntities)
        assertEquals(11, auto.matchedEntities.size)
    }

    @Test fun formattedStatesAreCachedPerEntityStateAndClearedOnDisplayChange() {
        for (i in 1..5) store.putLocal(EntityState("light.c$i", "on", emptyMap()))
        val auto = auto("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"state":"unavailable"}]}}""")
        activity.setContentView(auto)
        ShadowLooper.idleMainLooper()
        assertEquals("initial build formats all 5 non-matching entities", 5, auto.stateFormatMisses)

        // Updating 1 entity only formats that 1 new EntityState; the other 4 hit the identity cache.
        store.putLocal(EntityState("light.c1", "off", emptyMap()))
        ShadowLooper.idleMainLooper()
        assertEquals("only the changed entity is formatted", 6, auto.stateFormatMisses)

        // Display data change clears the cache so all 5 entities re-format with the new translations/settings.
        store.renotifyAll()
        ShadowLooper.idleMainLooper()
        assertEquals("display change clears cache and formats all 5", 11, auto.stateFormatMisses)
    }

    @Test fun twoThousandEntitiesAndOneChangeEvaluatesOneEntityAndCachesStoreOrder() {
        for (i in 0 until 2000) {
            val state = if (i < 3) "unavailable" else if (i % 2 == 0) "on" else "off"
            store.putLocal(EntityState("sensor.s%04d".format(i), state, mapOf("friendly_name" to "Sensor $i")))
        }
        val orderBefore = store.orderedIds()
        val auto = auto("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"state":"unavailable"}]}}""")
        activity.setContentView(auto)
        ShadowLooper.idleMainLooper()
        assertEquals(3, auto.matchedEntities.size)
        assertEquals(2000, auto.entitiesEvaluated)
        assertEquals(1997, auto.stateFormatMisses)

        // State-only update on 1 of 2,000 entities keeps store's cached order list and evaluates only that 1 entity.
        store.putLocal(EntityState("sensor.s0500", "off", mapOf("friendly_name" to "Sensor 500")))
        assertSame("state-only update keeps orderedIds cache", orderBefore, store.orderedIds())
        ShadowLooper.idleMainLooper()
        assertEquals("only 1 entity evaluated on 1 change", 2001, auto.entitiesEvaluated)
        assertEquals("only 1 entity formatted on 1 change", 1998, auto.stateFormatMisses)
        assertEquals(3, auto.matchedEntities.size)

        // Adding a new entity invalidates orderedIds cache and still evaluates only the new entity.
        store.putLocal(EntityState("sensor.s2000", "unavailable", mapOf("friendly_name" to "Sensor 2000")))
        assertNotSame("adding entity invalidates orderedIds cache", orderBefore, store.orderedIds())
        ShadowLooper.idleMainLooper(AutoEntitiesCardView.REFRESH_COOLDOWN_MS, TimeUnit.MILLISECONDS)
        assertEquals(4, auto.matchedEntities.size)
        assertEquals("adding 1 entity evaluates only that 1 new instance", 2002, auto.entitiesEvaluated)
    }

    @Test fun agoAndGroupRulesAlwaysReevaluateWithoutStaleCache() {
        var clockMs = 1_700_000_000_000L
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { clockMs },
        )
        store.putLocal(EntityState("sensor.recent", "ok", mapOf("seen" to "2023-11-14T22:10:00Z"))) // ~3.3m before clockMs
        val agoCard = AutoEntitiesCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"attributes":{"seen":"< 10 m ago"}}]}}""")),
        ) { View(activity) }
        assertEquals(listOf("sensor.recent"), agoCard.matchedEntities)

        // Clock moves 15 minutes forward with no entity mutation: refresh still drops the aged-out entity.
        clockMs += 15 * 60_000L
        agoCard.refresh()
        assertEquals(emptyList<String>(), agoCard.matchedEntities)

        // Group rule updates when only the group entity changes.
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        store.putLocal(EntityState("light.b", "on", emptyMap()))
        store.putLocal(EntityState("group.room", "on", mapOf("entity_id" to listOf("light.a"))))
        val groupCard = AutoEntitiesCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"group":"group.room"}]}}""")),
        ) { View(activity) }
        activity.setContentView(groupCard)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.a"), groupCard.matchedEntities)

        store.putLocal(EntityState("group.room", "on", mapOf("entity_id" to listOf("light.a", "light.b"))))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.a", "light.b"), groupCard.matchedEntities)
    }

    @Test fun paginatedLastChangedSortPromotesUpdatedEntity() {
        for (i in 0 until 10) {
            store.putLocal(EntityState("sensor.p$i", "on", emptyMap(), lastChanged = 1000.0 + i))
        }
        val auto = auto("""{"type":"custom:auto-entities","card":{"type":"entities"},
            "filter":{"include":[{"domain":"sensor"}]},
            "sort":{"method":"last_changed","reverse":true,"count":3}}""")
        activity.setContentView(auto)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("sensor.p9", "sensor.p8", "sensor.p7"), auto.matchedEntities)
        assertEquals(10, auto.entitiesEvaluated)

        // Update sensor.p0 (previously cut off by count: 3) to newest last_changed: only 1 entity evaluated, result updates.
        store.putLocal(EntityState("sensor.p0", "on", emptyMap(), lastChanged = 2000.0))
        ShadowLooper.idleMainLooper()
        assertEquals(11, auto.entitiesEvaluated)
        assertEquals(listOf("sensor.p0", "sensor.p9", "sensor.p8"), auto.matchedEntities)
    }

    /** main.ts `update_entities`: an include rule sorts and counts its own matches first, and `exclude` takes from those. */
    @Test fun aRulesOwnCountComesBeforeExclude() {
        for (i in 0 until 4) store.putLocal(EntityState("sensor.c$i", "on", emptyMap(), lastChanged = 1000.0 + i))
        val auto = auto("""{"type":"custom:auto-entities","card":{"type":"entities"},
            "filter":{"include":[{"domain":"sensor","sort":{"method":"last_changed","reverse":true,"count":2}}],"exclude":[{"entity_id":"sensor.c3"}]}}""")
        activity.setContentView(auto)
        ShadowLooper.idleMainLooper()
        assertEquals("c3 and c2 count, c3 goes, and c1 doesn't take its place", listOf("sensor.c2"), auto.matchedEntities)
        // An excluded entity that moves within the count pushes another out.
        store.putLocal(EntityState("sensor.c1", "on", emptyMap(), lastChanged = 3000.0))
        store.putLocal(EntityState("sensor.c3", "on", emptyMap(), lastChanged = 4000.0))
        ShadowLooper.idleMainLooper(AutoEntitiesCardView.REFRESH_COOLDOWN_MS, TimeUnit.MILLISECONDS)
        assertEquals(listOf("sensor.c1"), auto.matchedEntities)
        store.putLocal(EntityState("sensor.c3", "on", emptyMap(), lastChanged = 1.0))
        ShadowLooper.idleMainLooper(AutoEntitiesCardView.REFRESH_COOLDOWN_MS, TimeUnit.MILLISECONDS)
        assertEquals("c3 leaves the count, though it never showed", listOf("sensor.c1", "sensor.c2"), auto.matchedEntities)
    }

    @Test fun incrementalMatchesFullEvaluationOverRandomSequenceOfEveryRuleType() {
        val rng = java.util.Random(3370L)
        var clockMs = 1_700_000_000_000L
        val configs = listOf(
            // Pure rules: domain, entity_id glob/regex, state, name, attributes (nested/indexed/numeric/$$), not/or/and, exclude, static, divider, rule sort, global sort + paginate, unique.
            JSONObject("""{
                "entities": ["light.e00", {"type":"divider"}, {"entity":"sensor.e01","name":"Pinned"}],
                "filter": {
                    "include": [
                        {"domain":"light","state":"on","attributes":{"brightness":">= 100"},"options":{"secondary_info":"last-changed"}},
                        {"entity_id":"sensor.e*","attributes":{"hs_color:1":"> 30","nested:flag":true},"sort":{"method":"state","numeric":true,"reverse":true}},
                        {"or":[{"name":"/Lamp/"},{"and":[{"domain":"switch"},{"not":{"state":"off"}}]}]},
                        {"attributes":{"tags":"$$*urgent*"}}
                    ],
                    "exclude": [{"entity_id":"*09"},{"attributes":{"muted":true}}]
                },
                "sort":{"method":"last_changed","reverse":true,"first":0,"count":12},
                "unique":true
            }"""),
            // Dynamic rules: ago + group combined with pure rules and exclude.
            JSONObject("""{
                "filter": {
                    "include": [
                        {"domain":"sensor","attributes":{"seen":"< 20 m ago"}},
                        {"group":"group.watch"},
                        {"state":"unavailable"}
                    ],
                    "exclude": [{"attributes":{"seen":"> 60 m ago"}}]
                },
                "sort":{"method":"entity_id"}
            }"""),
            // Rules that count their matches before the excludes, pure and dynamic ones.
            JSONObject("""{
                "entities": ["light.e00"],
                "filter": {
                    "include": [
                        {"domain":"light","sort":{"method":"last_changed","reverse":true,"count":4}},
                        {"domain":"sensor","sort":{"first":2,"count":3}}
                    ],
                    "exclude": [{"attributes":{"muted":true}},{"state":"off"}]
                }
            }"""),
            JSONObject("""{
                "filter": {
                    "include": [{"group":"group.watch","sort":{"method":"entity_id","count":3}},{"domain":"switch","sort":{"count":3}}],
                    "exclude": [{"attributes":{"seen":"> 30 m ago"}},{"state":"off"}]
                }
            }"""),
        )

        val st = EntityStore()
        val domains = listOf("light", "sensor", "switch")
        fun makeEntity(idx: Int, step: Int): EntityState {
            val dom = domains[idx % domains.size]
            val id = "$dom.e%02d".format(idx)
            val state = when (rng.nextInt(5)) {
                0 -> "on"
                1 -> "off"
                2 -> "unavailable"
                3 -> (rng.nextInt(100)).toString()
                else -> "idle"
            }
            val seenMinAgo = rng.nextInt(90)
            val seenIso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT)
                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                .format(java.util.Date(clockMs - seenMinAgo * 60_000L))
            val attrs = mapOf(
                "friendly_name" to if (rng.nextBoolean()) "Lamp $idx" else "Item $idx",
                "brightness" to rng.nextInt(256),
                "hs_color" to listOf(rng.nextInt(360), rng.nextInt(100)),
                "nested" to mapOf("flag" to rng.nextBoolean()),
                "tags" to if (rng.nextInt(4) == 0) listOf("urgent", "room") else listOf("normal"),
                "muted" to (rng.nextInt(7) == 0),
                "seen" to seenIso,
            )
            return EntityState(id, state, attrs, lastChanged = 1000.0 + step + rng.nextInt(5), lastUpdated = 1000.0 + step)
        }
        for (i in 0 until 30) st.putLocal(makeEntity(i, 0))
        st.putLocal(EntityState("group.watch", "on", mapOf("entity_id" to listOf("light.e00", "sensor.e01"))))

        fun snap(list: List<AutoEntitiesFilter.Match>) =
            list.map { Triple(it.entityId, it.options?.toString(), it.passthrough?.toString()) }

        val plans = configs.map { CompiledAutoEntities(it) }
        var lastResults = plans.map { it.evaluateIncremental(st, dirtyIds = null, displayChanged = false, now = { clockMs })!! }
        for (p in configs.indices) {
            val full = AutoEntitiesFilter.evaluate(configs[p], st.ordered(), st::get, now = { clockMs })
            assertEquals("initial step config $p", snap(full), snap(lastResults[p]))
        }

        for (step in 1..80) {
            val dirty = HashSet<String>()
            var displayChanged = false
            when (rng.nextInt(6)) {
                0, 1, 2 -> { // Update 1..3 existing entities
                    repeat(1 + rng.nextInt(3)) {
                        val idx = rng.nextInt(30)
                        val e = makeEntity(idx, step)
                        st.putLocal(e)
                        dirty += e.entityId
                    }
                }
                3 -> { // Add or remove an entity
                    val id = "sensor.dyn_${rng.nextInt(5)}"
                    if (st[id] != null) {
                        st.applyCompressedEvent(JSONObject().put("r", org.json.JSONArray().put(id)))
                    } else {
                        st.putLocal(EntityState(id, if (rng.nextBoolean()) "unavailable" else "on", mapOf("friendly_name" to "Dyn"), lastChanged = 2000.0 + step))
                    }
                    dirty += id
                }
                4 -> { // Mutate group membership & advance clock
                    val members = (0 until 30).filter { rng.nextInt(6) == 0 }.map { "${domains[it % domains.size]}.e%02d".format(it) }
                    st.putLocal(EntityState("group.watch", "on", mapOf("entity_id" to members)))
                    dirty += "group.watch"
                    clockMs += 5 * 60_000L
                }
                5 -> { // Display generation bump
                    st.renotifyAll()
                    displayChanged = true
                }
            }
            lastResults = plans.indices.map { p ->
                val inc = plans[p].evaluateIncremental(st, dirtyIds = dirty, displayChanged = displayChanged, now = { clockMs }) ?: lastResults[p]
                val full = AutoEntitiesFilter.evaluate(configs[p], st.ordered(), st::get, now = { clockMs })
                assertEquals("step $step config $p mismatch", snap(full), snap(inc))
                inc
            }
        }
    }

    @Test fun fallbackEvaluatesEachFilterOnceWithOrWithoutAnIconColor() {
        val st = EntityStore().apply { putLocal(EntityState("switch.a", "on", emptyMap())) }
        val view = dev.glassworks.engine.vitro.ui.VitroView(activity, st, android.graphics.Color.BLACK)
        view.useTestSession(testSession(store = st))
        for (options in listOf("{}", """{"color":"amber"}""")) {
            val cfg = LovelaceParser.parseView(0, JSONObject("""{"cards":[{"type":"custom:auto-entities",
                "filter":{"include":[{"domain":"switch","options":$options}]}}]}"""))
            var count = 0
            AutoEntitiesFilter.onEvaluate = { count++ }
            try {
                assertEquals(null, view.fallbackDecision(cfg))
                assertEquals("one evaluation for $options", 1, count)
            } finally {
                AutoEntitiesFilter.onEvaluate = null
            }
        }
    }

    @Test fun generatedCardsInheritTheirStacksColorWhenTheFirstMatchArrives() =
        themedStack(staticChild = false)

    @Test fun theFirstMatchShowsTheStaticColoredChildOfAStack() =
        themedStack(staticChild = true)

    @Test fun supportedThemedMatchesNeverRequestAFullViewCheck() =
        themedStack(staticChild = false, supported = true)

    private fun themedStack(staticChild: Boolean, supported: Boolean = false) {
        val view = dev.glassworks.engine.vitro.ui.VitroView(activity, store, android.graphics.Color.BLACK)
        var checks = 0
        view.useTestSession(testSession(store = store, matchedNeedFrontend = { c, r ->
            checks++
            view.matchedNeedFrontend(c, r)
        }))
        val color = "oklch(0.7 0.1 150)"
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{
            "X":{"amber-color":"$color"},"Good":{"amber-color":"#ffa000"}}}""")))
        val row = JSONObject("""{"type":"entities","entities":[{"entity":"switch.a","color":"amber"}]}""")
        if (supported) row.put("theme", "Good")
        val inner = JSONObject("""{"type":"vertical-stack","theme":"X"}""")
        val rule = JSONObject("""{"domain":"switch","state":"on"}""")
        if (staticChild) inner.append("cards", row) else rule.put("options", row)
        val auto = JSONObject("""{"type":"custom:auto-entities","show_empty":false,"card":$inner,
            "card_param":"cards","filter":{"include":[$rule]}}""")
        if (!supported) {
            val sample = EntityState("switch.a", "on", emptyMap())
            val matches = AutoEntitiesFilter.evaluate(auto, listOf(sample), { sample })
            val stack = AutoEntitiesFilter.innerCard(auto, matches)
            val ctx = checkNotNull(view.cardContext(view.headerTheme(), 0))
            // hui-stack-card never calls applyThemesOnElement. Verify the parsed case and the routing
            // contract separately, without making an ignored YAML key take effect on real dashboards.
            assertEquals(null, stack.theme)
            assertEquals(null, matchedIconColorReason(stack, ctx))
            assertTrue("carry an effective theme through the whole path", matchedIconColorReason(stack.copy(theme = "X"), ctx) != null)
        }
        // A real stack passes its color down through :host. A child's own theme may override it.
        auto.getJSONObject("card").put("card_mod", JSONObject().put("style", ":host { --amber-color: $color; }"))
        val dash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[$auto]}]}"""))
        val left = ArrayList<Int>()
        view.onWebView = { v, _ -> left += v.index }
        store.putLocal(EntityState("switch.a", "off", emptyMap()))
        view.setDashboard(dash, null)
        activity.setContentView(view)
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<Int>(), left)
        fun update(id: String, state: String) {
            store.putLocal(EntityState(id, state, emptyMap()))
            ShadowLooper.idleMainLooper(AutoEntitiesCardView.REFRESH_COOLDOWN_MS, TimeUnit.MILLISECONDS)
            ShadowLooper.idleMainLooper()
        }
        update("switch.a", "on")
        if (supported) {
            update("switch.b", "on")
            update("switch.a", "off")
            update("switch.a", "on")
            assertEquals(emptyList<Int>(), left)
            assertEquals(0, checks)
        } else {
            assertEquals("entities", view.fallbackDecision(dash.views.single())?.cardType)
            assertEquals(listOf(0), left)
        }
    }

    @Test fun unmatchedAutoEntitiesIncludeRuleDoesNotTriggerIconColorFallback() {
        val st = EntityStore().apply {
            putLocal(EntityState("switch.a", "off", mapOf("friendly_name" to "Desk")))
        }
        val view = dev.glassworks.engine.vitro.ui.VitroView(activity, st, android.graphics.Color.BLACK)
        view.useTestSession(testSession(store = st, matchedNeedFrontend = { c, r -> view.matchedNeedFrontend(c, r) }))
        view.setThemes(dev.glassworks.engine.vitro.theme.ThemeCatalog.parse(JSONObject("""{"themes":{"Oklch":{
            "amber-color":"oklch(0.7 0.1 150)","modes":{"light":{},"dark":{}}}}}""")))
        view.setUserTheme("Oklch", false)

        // Theme-supplied unsupported icon color on an unmatched include rule must NOT send the view away.
        val themedDash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[
            {"type":"custom:auto-entities","card":{"type":"entities"},
             "filter":{"include":[{"domain":"switch","state":"on","options":{"color":"amber"}}]}}]}]}"""))
        assertEquals("unmatched theme rule stays native", null, view.fallbackDecision(themedDash.views.single()))

        // Same for a parent stack's static card_mod overriding --amber-color.
        view.setUserTheme(null, false)
        val stackModDash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[
            {"type":"vertical-stack","card_mod":{"style":":host { --amber-color: oklch(0.7 0.1 150); }"},
             "cards":[{"type":"custom:auto-entities","card":{"type":"entities"},
                 "filter":{"include":[{"domain":"switch","state":"on","options":{"color":"amber"}}]}}]}]}]}"""))
        assertEquals("unmatched stack card_mod rule stays native", null, view.fallbackDecision(stackModDash.views.single()))

        val defaultDash = LovelaceParser.parseView(0, JSONObject("""{"cards":[
            {"type":"custom:auto-entities","card":{"type":"entities","color":"amber",
            "card_mod":{"style":"ha-card { --amber-color: oklch(0.7 0.1 150); }"}},
            "filter":{"include":[{"domain":"switch","state":"on"}]}}]}"""))
        assertEquals(null, view.fallbackDecision(defaultDash))
        st.putLocal(EntityState("switch.a", "on", emptyMap()))
        assertEquals("matched rows inherit the inner default", "entities", view.fallbackDecision(defaultDash)?.cardType)
        st.putLocal(EntityState("switch.a", "off", emptyMap()))

        // Static entities: entry on auto-entities always draws, so it still falls back immediately.
        val staticRowDash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[
            {"type":"vertical-stack","card_mod":{"style":":host { --amber-color: oklch(0.7 0.1 150); }"},
             "cards":[{"type":"custom:auto-entities","card":{"type":"entities"},
                 "entities":[{"entity":"switch.a","color":"amber"}],
                 "filter":{"include":[]}}]}]}]}"""))
        assertEquals("static row on auto-entities still falls back", "entities", view.fallbackDecision(staticRowDash.views.single())?.cardType)

        // When the view opens native and a matching entity later arrives, auto-entities hands off to HA's frontend.
        val left = ArrayList<Int>()
        view.onWebView = { v, _ -> left += v.index }
        view.setDashboard(stackModDash, null)
        activity.setContentView(view)
        ShadowLooper.idleMainLooper()
        assertEquals("stays native while unmatched", emptyList<Int>(), left)
        st.putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "Desk")))
        ShadowLooper.idleMainLooper(AutoEntitiesCardView.REFRESH_COOLDOWN_MS, TimeUnit.MILLISECONDS)
        ShadowLooper.idleMainLooper()
        assertEquals("matched rule falls back to HA frontend", "entities", view.fallbackDecision(stackModDash.views.single())?.cardType)
        assertEquals("late match hands open view to HA frontend", listOf(0), left)

        val staticCards = LovelaceParser.parseView(0, JSONObject("""{"cards":[
            {"type":"vertical-stack","card_mod":{"style":":host { --amber-color: oklch(0.7 0.1 150); }"},
             "cards":[{"type":"custom:auto-entities","card":{"type":"vertical-stack"},"card_param":"cards",
                 "entities":[{"type":"entities","entities":[{"entity":"switch.a","color":"amber"}]}]}]}]}"""))
        assertEquals("static card template is already matched", "entities", view.fallbackDecision(staticCards)?.cardType)

        // card_param: cards generating an entities card follows the same matched-only rule.
        st.putLocal(EntityState("switch.a", "off", mapOf("friendly_name" to "Desk")))
        val cardsParamDash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","cards":[
            {"type":"vertical-stack","card_mod":{"style":":host { --amber-color: oklch(0.7 0.1 150); }"},
             "cards":[{"type":"custom:auto-entities","card":{"type":"vertical-stack"},"card_param":"cards",
                 "filter":{"include":[{"domain":"switch","state":"on","options":{"type":"entities","entities":[{"entity":"switch.a","color":"amber"}]}}]}}]}]}]}"""))
        assertEquals("unmatched card_param:cards stays native", null, view.fallbackDecision(cardsParamDash.views.single()))
        st.putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "Desk")))
        assertEquals("matched card_param:cards falls back", "entities", view.fallbackDecision(cardsParamDash.views.single())?.cardType)
    }
}
