/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.cards.AutoEntitiesCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
}
