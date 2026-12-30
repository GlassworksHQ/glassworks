/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.LockRequests
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.PageControls
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Check both whole-view fallbacks before exercising the card's actual route with its script installed. */
internal fun routedActionCard(json: String, tier: CardTier): CardConfig {
    val view = LovelaceParser.parseView(0, JSONObject("""{"cards":[$json]}"""))
    val card = view.cards.single()
    val resources = listOf(LovelaceResource("/local/button-card.js", "module"), LovelaceResource("/local/bubble-card.js", "module"))
    val scripts = IslandScripts.of(LovelaceResourceList(resources, bubbleModules = true))
    assertNull(json, WebFallback.viewReason(view))
    assertNull(json, BubbleFallback.reason(view, scripts))
    assertEquals(json, tier, CardRouter.tier(card, scripts))
    return card
}

/** The messages sent by island-hass.test.mjs, through the real dialog and up to the Home Assistant call. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandActionsTest {
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val replies = mutableListOf<JSONObject>()
    private var lookOnly = false
    private var version: String? = null
    private val toasts = mutableListOf<HaToast>()
    private val island by lazy {
        val ctx = VitroCardContext(
            context = Robolectric.buildActivity(Activity::class.java).setup().get(),
            haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            showToast = { toasts += it }, resources = emptyList(), accessToken = { null }, knownUserId = { "wall" },
            callService = { domain, service, data, target ->
                assertNull(target)
                assertEquals(1, data?.length())
                calls += "$domain.$service ${data?.getString("entity_id")}"
            },
            pageUrl = { "${FakeHaServer.BASE}/home" }, navigate = { calls += it }, openMoreInfo = { calls += it },
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("version", version) },
        )
        ctx.session.page = PageControls(back = { calls += "back" }, toggleMenu = { calls += "menu" })
        val cardContext = if (lookOnly) VitroCardContext(ctx.session, ctx.scope.copy(beside = CardScope.Beside(null, null))) else ctx
        WebIslandCardView(cardContext, LovelaceParser.parseCard(JSONObject("""{"type":"custom:acme-island-card"}""")))
    }

    @Before fun reset() = HaConfirmDialog.forget()
    @After fun close() = HaConfirmDialog.forget()

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))

    private fun send(action: String, entity: String? = null, id: Int? = null) {
        val msg = JSONObject().put("type", "action").put("action", JSONObject(action)).put("entity", entity).put("id", id)
        island.handleIslandMessage(msg) { replies += it }
        idle()
    }

    @Test fun iconServicesAndButtonCardTemplatesRunInTheIsland() {
        for (service in listOf("lock", "unlock")) {
            val card = routedActionCard(
                """{"type":"custom:button-card","entity":"lock.front_door","icon_tap_action":{
                    "action":"perform-action","perform_action":"lock.$service","target":{"entity_id":"lock.front_door"}}}""",
                CardTier.WEB_ISLAND,
            )
            assertEquals("lock.$service", card.raw.getJSONObject("icon_tap_action").getString("perform_action"))
        }
        val desk = """"type":"custom:button-card","entity":"light.desk""""
        routedActionCard("{$desk}", CardTier.NATIVE_HACS)
        routedActionCard("""{$desk,"name":"[[[ return entity.attributes.friendly_name ]]]"}""", CardTier.WEB_ISLAND)
        routedActionCard("""{$desk,"tap_action":{"action":"javascript","javascript":"[[[ return 1 ]]]"}}""", CardTier.WEB_ISLAND)
        routedActionCard("""{$desk,"hold_action":{"action":"multi-actions","actions":[{"action":"toggle"}]}}""", CardTier.WEB_ISLAND)
    }

    @Test fun islandLockCallsUseBothEntityListsAndBroadTargetsButReadsCancelNothing() {
        val front = LockRequests.next(store, "lock.front")
        val side = LockRequests.next(store, "lock.side")
        val back = LockRequests.next(store, "lock.back")
        fun call(request: String) {
            island.handleIslandMessage(JSONObject().put("type", "callWs").put("msg", JSONObject(request))) {}
        }
        call("""{"type":"get_states","domain":"lock"}""")
        assertTrue(front.last && side.last && back.last)
        call("""{"type":"call_service","domain":"lock","service":"lock","service_data":{"entity_id":["lock.front","lock.side"]}}""")
        assertTrue(!front.last && !side.last && back.last)
        call("""{"type":"call_service","domain":"lock","service":"lock","target":{"area_id":"hall"}}""")
        assertTrue(!back.last)
    }

    /** Frontend 20261223.0, toggle-entity.ts: from 2027.1 a moving cover stops on a toggle, as on a native card. */
    @Test fun aToggleUsesCoresOwnServiceFromJanuary() {
        store.putLocal(EntityState("cover.shade", "opening", emptyMap()))
        store.putLocal(EntityState("light.desk", "on", emptyMap()))
        store.putLocal(EntityState("lock.front", "locked", emptyMap()))
        store.putLocal(EntityState("group.room", "off", emptyMap()))
        val entities = listOf("cover.shade", "light.desk", "lock.front", "group.room")
        version = "2026.12.4"
        entities.forEach { send("""{"action":"toggle"}""", it) }
        assertEquals(listOf("cover.close_cover cover.shade", "light.turn_off light.desk", "lock.unlock lock.front",
            "homeassistant.turn_on group.room"), calls)
        calls.clear()
        version = "2027.1.0"
        entities.forEach { send("""{"action":"toggle"}""", it) }
        assertEquals(listOf("cover.toggle cover.shade", "light.toggle light.desk", "lock.unlock lock.front",
            "homeassistant.turn_on group.room"), calls)
    }

    @Test fun togglesKeepUsingTheDisplayedStateUntilItChanges() {
        fun toggle(entity: String, state: String) {
            store.putLocal(EntityState(entity, state, emptyMap()))
            send("""{"action":"toggle"}""", entity)
        }
        toggle("light.desk", "off")
        send("""{"action":"toggle"}""", "light.desk")
        toggle("light.desk", "on")
        toggle("button.bell", "unknown")
        toggle("group.room", "off")
        toggle("cover.shade", "closed")
        assertEquals(listOf(
            "light.turn_on light.desk", "light.turn_on light.desk", "light.turn_off light.desk",
            "button.press button.bell", "homeassistant.turn_on group.room", "cover.open_cover cover.shade",
        ), calls)
    }

    @Test fun aConfirmedToggleUsesOnlyTheCardEntityAndOnlyAfterOk() {
        for (id in listOf("lock.front", "lock.other")) store.putLocal(EntityState(id, "locked", emptyMap()))
        val toggle = """{"action":"toggle","entity":"lock.other","confirmation":true}"""
        val card = routedActionCard(
            """{"type":"custom:bubble-card","card_type":"button","button_type":"switch","entity":"lock.front","tap_action":$toggle}""",
            CardTier.WEB_ISLAND,
        )
        val tap = card.raw.getJSONObject("tap_action").toString()
        send(tap, card.entity)
        HaConfirmDialog.lastView!!.dismissButton.performClick()
        idle()
        send(tap, card.entity)
        assertTrue(calls.isEmpty())
        HaConfirmDialog.lastView!!.confirmButton.performClick()
        idle()
        assertEquals(listOf("lock.unlock lock.front"), calls)
    }

    @Test fun noGuessForMissingEntitiesOrUnknownActions() {
        send("""{"action":"toggle","entity":"button.bell"}""")
        send("""{"action":"toggle"}""", "button.missing")
        send("""{"action":"toggle"}""", "light.missing")
        send("""{"action":"javascript","service":"button.press","confirmation":true}""")
        send("""{"action":"fire-dom-event","home_panel":{"type":"add_integration"}}""")
        assertTrue(calls.toString(), calls.isEmpty())
        assertNull(HaConfirmDialog.lastView)
        assertTrue(replies.isEmpty())
    }

    @Test fun islandControlsUseTheHostPageAndToast() {
        fun control(value: String) = island.handleIslandMessage(JSONObject().put("type", "pageControl").put("control", value)) {}
        control("menu")
        control("back")
        control("other")
        island.handleIslandMessage(JSONObject("""{"type":"toast","message":"Light on","duration":5000,"dismissable":true,"id":12,"button":"Undo"}""")) { replies += it }
        idle()
        assertEquals(listOf("menu", "back"), calls)
        assertEquals("Light on", toasts.single().message)
        assertEquals(5000L, toasts.single().durationMs)
        assertTrue(toasts.single().dismissable)
        assertTrue(replies.isEmpty())
        val undo = toasts.single().action!!
        assertEquals("Undo", undo.text)
        undo.run()
        assertEquals(12, replies.single().getInt("id"))
        control("back")
        island.setShown(false)
        island.setShown(true)
        idle()
        assertEquals(listOf("menu", "back"), calls)
    }

    @Test fun aLookOnlyIslandCannotControlThePageOrShowAToast() {
        lookOnly = true
        island.handleIslandMessage(JSONObject("""{"type":"pageControl","control":"menu"}""")) {}
        island.handleIslandMessage(JSONObject("""{"type":"toast","message":"Light on"}""")) {}
        idle()
        assertTrue(calls.isEmpty() && toasts.isEmpty())
    }

    @Test fun aKeptIslandCannotAnswerAfterLeavingAndReturning() {
        send("""{"action":"fire-dom-event","confirmation":true}""", id = 1)
        island.setShown(false)
        island.setShown(true)
        HaConfirmDialog.lastView!!.confirmButton.performClick()
        idle()
        assertTrue(replies.none { it.optBoolean("ok") })
        send("""{"action":"fire-dom-event","confirmation":true}""", id = 2)
        HaConfirmDialog.lastView!!.confirmButton.performClick()
        idle()
        assertEquals(listOf(2), replies.filter { it.optBoolean("ok") }.map { it.getInt("id") })
    }

    @Test fun customEventsGetJustTheDecisionForTheirOwnRequest() {
        val action = """{"action":"fire-dom-event","confirmation":{"text":"Continue?"}}"""
        send(action, id = 7)
        assertEquals("Continue?", HaConfirmDialog.lastView!!.textView.text.toString())
        assertTrue(replies.isEmpty())
        HaConfirmDialog.lastView!!.dismissButton.performClick()
        idle()
        send(action, id = 8)
        HaConfirmDialog.lastView!!.confirmButton.performClick()
        idle()
        assertEquals(listOf(7 to false, 8 to true), replies.map {
            assertEquals("domConfirmation", it.getString("type"))
            it.getInt("id") to it.getBoolean("ok")
        })
        assertTrue(calls.isEmpty())
    }

    @Test fun customActionsHonorTheSignedInUsersExemption() {
        send("""{"action":"fire-dom-event","confirmation":{"exemptions":[{"user":"wall"}]}}""", id = 9)
        assertNull(HaConfirmDialog.lastView)
        assertEquals(9, replies.single().getInt("id"))
        assertTrue(replies.single().getBoolean("ok"))
    }

    @Test fun aLookOnlyCardCannotOpenADialogOrApproveACallback() {
        lookOnly = true
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        send("""{"action":"toggle","confirmation":true}""", "light.desk")
        send("""{"action":"fire-dom-event","confirmation":{"exemptions":[{"user":"wall"}]}}""", id = 3)
        assertNull(HaConfirmDialog.lastView)
        assertTrue(calls.isEmpty())
        assertEquals(false, replies.single().getBoolean("ok"))
    }
}
