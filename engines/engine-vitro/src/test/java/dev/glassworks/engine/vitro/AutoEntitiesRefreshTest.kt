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
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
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

    private fun auto(): AutoEntitiesCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:auto-entities", "card": {"type": "entities"},
            "filter": {"include": [{"domain": "light"}]}}"""))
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
        ShadowLooper.idleMainLooper()
        assertEquals(ids.toSet(), auto.matchedEntities.toSet())
    }
}
