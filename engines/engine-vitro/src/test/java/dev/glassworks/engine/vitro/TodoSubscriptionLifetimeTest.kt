/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * The to-do list card's `todo/item/subscribe` subscriptions end with the card. The session's subscriptions come back on
 * every reconnect, so one the card leaves open (a one-shot read still waiting for its first event when the card goes)
 * would stay on Home Assistant for the rest of the session. And a late answer for a subscription the card already
 * ended doesn't drop the one it holds now.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TodoSubscriptionLifetimeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().also {
        it.putLocal(EntityState("todo.shopping", "1", mapOf("friendly_name" to "Shopping", "supported_features" to 15)))
    }

    /** One `subscribeWs` the card made: its callbacks, and whether the card ended it. */
    private class Sub(val onEvent: (JSONObject) -> Unit, val onError: (JSONObject?) -> Unit) {
        var released = false
    }

    private val subs = ArrayList<Sub>()

    /** What `subscribeWs` does with the next subscription the card makes, by its index. */
    private var answer: (index: Int, sub: Sub) -> Unit = { _, _ -> }

    private fun card(): TodoListCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, onError ->
                val sub = Sub(onEvent, onError)
                subs += sub
                answer(subs.size - 1, sub)
                val unsub: () -> Unit = { sub.released = true }
                unsub
            },
        )
        return TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "todo-list").put("entity", "todo.shopping")))
    }

    private fun items() = JSONObject().put("items", JSONArray().put(JSONObject().put("uid", "1").put("summary", "Milk").put("status", "needs_action")))

    @Test fun aReadStillWaitingWhenTheCardDetachesIsReleased() {
        val card = card()
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        assertEquals("the item subscription", 1, subs.size)
        // Home Assistant rejects it: the card reads the list instead, with a one-shot subscription that waits for its
        // first event (the session would renew it on each reconnect while it's open).
        subs[0].onError(null)
        ShadowLooper.idleMainLooper()
        val reads = subs.drop(1)
        assertTrue("the card read the list", reads.isNotEmpty())
        assertFalse(reads.any { it.released })
        // The card leaves before that event comes.
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        assertTrue("a read left open on detach: ${reads.map { it.released }}", reads.all { it.released })
        // Its event, arriving after all, changes nothing and opens nothing.
        reads.forEach { it.onEvent(items()) }
        ShadowLooper.idleMainLooper(1, TimeUnit.MINUTES)
        assertEquals(1 + reads.size, subs.size)
    }

    @Test fun aReadStillWaitingWhenTheCardFailsIsReleased() {
        val card = card()
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        subs[0].onError(null)
        ShadowLooper.idleMainLooper()
        val reads = subs.drop(1)
        assertTrue(reads.isNotEmpty())
        card.fail("draw", IllegalStateException("todo boom"))
        ShadowLooper.idleMainLooper()
        assertTrue("a read left open on failure: ${reads.map { it.released }}", reads.all { it.released })
    }

    @Test fun aReadAnsweredAtOnceIsReleasedOnce() {
        // The read's first event lands on the socket's thread before subscribeWs has even returned its handle.
        answer = { i, sub -> if (i == 0) sub.onError(null) else sub.onEvent(items()) }
        val card = card()
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        val reads = subs.drop(1)
        assertTrue(reads.isNotEmpty())
        assertTrue(reads.all { it.released })
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        assertTrue(card.toString(), reads.all { it.released })
    }

    @Test fun aLateRejectionOfAnEndedSubscriptionKeepsTheLiveOne() {
        val card = card()
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        val first = subs.single()
        // Off screen and back: the first subscription ended, a second one is live.
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        assertTrue(first.released)
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        assertEquals(2, subs.size)
        val live = subs[1]
        assertFalse(live.released)
        // Home Assistant's answer to the first one arrives only now.
        first.onError(null)
        ShadowLooper.idleMainLooper(1, TimeUnit.MINUTES)
        assertEquals("no read, no resubscribe: the live subscription brings the list", 2, subs.size)
        // The live one is still the card's: leaving ends it.
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        assertTrue("the live subscription was dropped without being ended", live.released)
    }
}
