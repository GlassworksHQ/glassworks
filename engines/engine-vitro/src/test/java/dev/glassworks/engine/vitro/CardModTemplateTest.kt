/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The variables card-mod 4.2.1 gives a style's template (`bind_template`, #3736), and when it asks again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardModTemplateTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private class Ask(
        val message: JSONObject,
        val answer: (JSONObject) -> Unit,
        val fail: (JSONObject?) -> Unit = {},
    ) {
        var ended = false
        val variables: JSONObject? get() = message.optJSONObject("variables")
    }

    private class PlainAsk(
        val template: String,
        val answer: (String) -> Unit,
        val fail: (JSONObject?) -> Unit,
    ) {
        var ended = false
    }

    private val asked = ArrayList<Ask>()
    private val plain = ArrayList<String>()
    private val plainAsked = ArrayList<PlainAsk>()
    private var user: String? = "Ana"
    private var signedIn = JSONObject()
    private var url = "https://ha.example/lovelace/kitchen"
    private val userWatchers = ArrayList<() -> Unit>()
    private val pageWatchers = ArrayList<() -> Unit>()

    private val ctx by lazy {
        val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", emptyMap())) }
        testContext(activity, viewIndex = 3, session = testSession(store,
            haUser = { JSONObject(signedIn.toString()).apply { user?.let { put("name", it) } } }, pageUrl = { url },
            subscribeTemplate = { t, _ -> plain += t; {} },
            subscribeTemplateWithError = { t, onRendered, onError ->
                plain += t
                PlainAsk(t, onRendered, onError).let { a -> plainAsked += a; { a.ended = true } }
            },
            subscribeWs = { m, onEvent, onError -> Ask(m, onEvent, onError).let { a -> asked += a; { a.ended = true } } },
            watchToken = { w -> userWatchers += w; { userWatchers -= w } },
            watchPage = { w -> pageWatchers += w; { pageWatchers -= w } },
            cardModPanel = { view -> JSONObject().put("viewTitle", "View ${view.viewIndex}").put("viewNarrow", narrow) }))
    }

    private var narrow = false

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun tile(value: String, options: String = "{}"): TileCardView {
        val raw = JSONObject(options).put("type", "tile").put("entity", "light.desk")
            .put("card_mod", JSONObject().put("style", "ha-card { background: $value; user-select: none; }"))
        val config = LovelaceParser.parseCard(raw)
        return TileCardView(ctx, config).also { it.applyCardMod(config); idle() }
    }

    private fun TileCardView.color() = (background as? GradientDrawable)?.color?.defaultColor

    private fun Ask.says(css: String) { answer(JSONObject().put("result", css)); idle() }

    private fun Ask.fails(error: JSONObject? = JSONObject().put("code", "template_error")) { fail(error); idle() }

    @Test fun onlyWhatATemplateNamesIsSent() {
        tile("{{ 'red' if is_state('light.desk', 'on') else 'blue' }}")
        assertEquals("names none: as before", 1, plain.size)
        assertEquals(0, asked.size)
        tile("{{ 'red' if is_state(entity, 'on') else 'blue' }}")
        assertEquals("card-mod has no `entity`", "ha-card {", plain.last().take(9))

        tile("{{ 'red' if is_state(config.entity, 'on') else 'blue' }}")
        val ask = asked.single()
        assertEquals("render_template", ask.message.getString("type"))
        assertEquals("as written", "ha-card { background: {{ 'red' if is_state(config.entity, 'on') else 'blue' }}; user-select: none; }", ask.message.getString("template"))
        assertEquals(listOf("config"), ask.variables!!.keys().asSequence().toList())
        assertEquals("light.desk", ask.variables!!.getJSONObject("config").getString("entity"))
        assertNull("not strict, as card-mod asks", ask.message.opt("strict"))

        url += "#lamp"
        tile("{% if user == 'Ana' and hash == 'lamp' %}red{% else %}{{ panel.viewTitle }}{% endif %}")
        val all = asked.last().variables!!
        assertEquals(setOf("user", "hash", "panel"), all.keys().asSequence().toSet())
        assertEquals("Ana", all.getString("user"))
        assertEquals("lamp", all.getString("hash"))
        assertEquals("View 3", all.getJSONObject("panel").getString("viewTitle"))
    }

    @Test fun theStyleIsWhatHomeAssistantAnswers() {
        val tile = tile("{{ config.name }}")
        val own = tile.color()
        asked.single().says("ha-card { background: #ffb300; }")
        assertEquals(0xFFFFB300.toInt(), tile.color())
        // No answer comes for a template it can't render: the card keeps its own look.
        assertEquals(own, tile("{{ config.a.b }}").color())
    }

    @Test fun itWaitsForTheUserAndAsksAgainForAnother() {
        user = null
        val tile = tile("{{ 'red' if user == 'Ana' else 'blue' }}")
        assertEquals(0, asked.size)
        user = "Ana"
        userWatchers.toList().forEach { it() }; idle()
        val ana = asked.single()
        userWatchers.toList().forEach { it() }; idle()
        assertEquals("the same user: nothing new", 1, asked.size)
        user = "Ben"
        userWatchers.toList().forEach { it() }; idle()
        assertEquals(true, ana.ended)
        assertEquals("Ben", asked.last().variables!!.getString("user"))
        asked.last().says("ha-card { background: #112233; }")
        ana.says("ha-card { background: #ffb300; }")
        assertEquals("a late answer for the user before", 0xFF112233.toInt(), tile.color())
    }

    @Test fun itFollowsTheAddressOnlyWhenItReadsIt() {
        tile("{{ config.entity }}")
        assertEquals("reads no address", 0, pageWatchers.size)
        val tile = tile("{{ 'red' if hash == 'lamp' else 'blue' }}")
        assertEquals("", asked.last().variables!!.getString("hash"))
        asked.last().says("ha-card { background: #112233; }")
        url += "#lamp"
        pageWatchers.toList().forEach { it() }; idle()
        assertEquals("lamp", asked.last().variables!!.getString("hash"))
        assertEquals("the style stays until the answer", 0xFF112233.toInt(), tile.color())
        val open = asked.last()
        tile.endSubscriptions()
        assertEquals("the card is gone: its question too", true, open.ended)
        assertEquals(0, pageWatchers.size)
    }

    /** `panel.viewNarrow` is the page's width: a page that gets wider without being built again asks again. */
    @Test fun itFollowsThePagesWidthOnlyWhenItReadsThePanel() {
        val viewport = dev.glassworks.engine.vitro.ui.HostViewport(activity.resources)
        ctx.session.viewport = viewport
        viewport.resized(850, 800)
        narrow = true
        val tile = tile("{{ 'red' if panel.viewNarrow else 'blue' }}")
        assertEquals(true, asked.single().variables!!.getJSONObject("panel").getBoolean("viewNarrow"))
        tile("{{ config.entity }}")
        val before = asked.size
        narrow = false
        viewport.resized(900, 800); idle()
        assertEquals("the one that reads it", before + 1, asked.size)
        assertEquals(false, asked.last().variables!!.getJSONObject("panel").getBoolean("viewNarrow"))
        viewport.resized(910, 800); idle()
        assertEquals("the same answer: nothing new", before + 1, asked.size)
        tile.endSubscriptions()
        narrow = true
        viewport.resized(850, 800); idle()
        assertEquals("the card is gone", before + 1, asked.size)
    }

    @Test fun theBrowsersIdIsNotSent() {
        tile("{{ 'red' if browser == 'x' else 'blue' }}")
        assertEquals(0, asked.size)
        assertEquals(1, plain.size)
    }

    /** card-mod's `config` is the dashboard's own map: Home Assistant keeps the options its card doesn't read. */
    @Test fun theConfigIsTheCardAsWritten() {
        tile("{{ config.my_color }}", """{"my_color": "#ffb300", "title": "Desk"}""")
        val config = asked.single().variables!!.getJSONObject("config")
        assertEquals("#ffb300", config.opt("my_color"))
        assertEquals("Desk", config.opt("title"))
        assertEquals("light.desk", config.opt("entity"))
    }

    /** A key nothing reads isn't drawn, but a style still gets it (#3682's gauge `title`). */
    @Test fun aKeyNothingReadsReachesTheStyleAndNothingElse() {
        val raw = JSONObject("""{"type": "gauge", "entity": "sensor.a", "title": "Old", "card_mod": {"style": "ha-card { color: {{ config.title }}; }"}}""")
        val config = LovelaceParser.parseCard(raw)
        assertNull("not drawn", config.raw.opt("title"))
        assertEquals("Old", config.source.opt("title"))
        assertEquals(emptyList<String>(), dev.glassworks.engine.vitro.compat.NativeOptions.cardReasons("gauge", raw))
        val gauge = dev.glassworks.engine.vitro.cards.GaugeCardView(ctx, config)
        gauge.applyCardMod(config)
        idle()
        assertEquals("Old", asked.last().variables!!.getJSONObject("config").opt("title"))
    }

    @Test fun aClosingMarkInsideATemplateDoesNotEndIt() {
        for (template in listOf("{{ '}}' ~ config.entity }}", "{{ {'a': {'b': 1}}[config.entity] }}", "{% set a = '%}' ~ config.entity %}{{ a }}")) {
            asked.clear()
            tile(template)
            assertEquals(template, setOf("config"), asked.singleOrNull()?.variables?.keys()?.asSequence()?.toSet())
        }
    }

    @Test fun aTemplateHandedOnGetsThemAll() {
        for (template in listOf("{% include 'card.jinja' %}", "{% extends 'card.jinja' %}", "{% from 'card.jinja' import color with\n context %}{{ color() }}", "{% from 'card.jinja' import color with context %}{{ color() }}", "{% import 'card.jinja' as c with context %}{{ c.color() }}")) {
            asked.clear()
            tile(template)
            assertEquals(template, setOf("config", "user", "hash", "panel"), asked.singleOrNull()?.variables?.keys()?.asSequence()?.toSet())
        }
        asked.clear()
        tile("{% from 'card.jinja' import color %}{{ color('light.desk') }}")
        assertEquals("a macro is given what it needs", 0, asked.size)
    }

    /** Home Assistant sends nothing for a template it can't render: the style before it can't stay for good. */
    @Test fun anOldStyleGoesWhenNoAnswerComes() {
        val tile = tile("{{ 'red' if hash == 'lamp' else 'blue' }}")
        val own = tile.color()
        fun moveTo(hash: String) { url = url.substringBefore('#') + "#$hash"; pageWatchers.toList().forEach { it() }; idle() }
        fun wait(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        asked.last().says("ha-card { background: #112233; }")
        wait(10_000)
        assertEquals("nothing changed", 0xFF112233.toInt(), tile.color())
        moveTo("lamp")
        wait(500)
        assertEquals("the answer may be on its way", 0xFF112233.toInt(), tile.color())
        wait(5_000)
        assertEquals(own, tile.color())
        asked.last().says("ha-card { background: #ffb300; }")
        assertEquals("a late answer still counts", 0xFFFFB300.toInt(), tile.color())
        moveTo("desk")
        asked.last().says("ha-card { background: #445566; }")
        wait(5_000)
        assertEquals("answered in time", 0xFF445566.toInt(), tile.color())
    }

    /** A reused surface clears its old template style when HA refuses the resubscription, for plain and named templates (#4791). */
    @Test fun aReusedSurfaceClearsItsOldStyleWhenResubscribeFails() {
        val host = android.widget.FrameLayout(activity)
        activity.setContentView(host)
        val named = tile("{{ config.entity }}")
        val namedOwn = named.color()
        host.addView(named); idle()
        asked.last().says("ha-card { background: #112233; }")
        assertEquals(0xFF112233.toInt(), named.color())
        host.removeView(named); idle()
        assertEquals(true, asked.last().ended)
        host.addView(named); idle()
        assertEquals(2, asked.size)
        asked.last().fails()
        assertEquals("refused named resubscribe clears stale style", namedOwn, named.color())

        val plainTile = tile("{{ states('light.desk') }}")
        val plainOwn = plainTile.color()
        host.addView(plainTile); idle()
        plainAsked.last().answer("ha-card { background: #445566; }"); idle()
        assertEquals(0xFF445566.toInt(), plainTile.color())
        host.removeView(plainTile); idle()
        assertEquals(true, plainAsked.last().ended)
        host.addView(plainTile); idle()
        assertEquals(2, plainAsked.size)
        plainAsked.last().fail(JSONObject().put("code", "template_error")); idle()
        assertEquals("refused plain resubscribe clears stale style", plainOwn, plainTile.color())
    }

    /** After hide/show on a CardGate, stale callbacks from the stopped subscription do nothing and a current refusal clears and ends the hold (#4791). */
    @Test fun aGatedCardIgnoresStaleCallbacksAndClearsOnCurrentRefusal() {
        fun check(expr: String, answerAt: (Int, String) -> Unit, failAt: (Int) -> Unit, endedAt: (Int) -> Boolean, count: () -> Int) {
            val gate = dev.glassworks.engine.vitro.ui.CardGate(null, shown = true)
            val gatedCtx = dev.glassworks.engine.vitro.ui.VitroCardContext(ctx.session, ctx.scope.withGate(gate))
            val raw = JSONObject().put("type", "tile").put("entity", "light.desk")
                .put("card_mod", JSONObject().put("style", "ha-card { background: $expr; }"))
            val config = LovelaceParser.parseCard(raw)
            val tile = TileCardView(gatedCtx, config).also { it.applyCardMod(config); idle() }
            val own = tile.color()
            val first = count() - 1
            answerAt(first, "ha-card { background: #112233; }")
            assertEquals(0xFF112233.toInt(), tile.color())
            gate.hide(); idle()
            assertEquals(true, endedAt(first))
            gate.show(); idle()
            val second = count() - 1
            assertEquals("restarted on gate reopen", first + 1, second)
            // Late callbacks from the stopped first subscription neither repaint, clear, nor kill the reopened hold.
            answerAt(first, "ha-card { background: #445566; }")
            assertEquals(0xFF112233.toInt(), tile.color())
            failAt(first)
            assertEquals(0xFF112233.toInt(), tile.color())
            assertEquals(false, endedAt(second))
            // A refusal on the current subscription clears the stale style and ends the hold so a later reopen does not retry.
            failAt(second)
            assertEquals(own, tile.color())
            assertEquals(true, endedAt(second))
            gate.hide(); idle(); gate.show(); idle()
            assertEquals("refused hold is not retried", second + 1, count())
        }
        check(
            "{{ states('light.desk') }}",
            answerAt = { i, css -> plainAsked[i].answer(css); idle() },
            failAt = { i -> plainAsked[i].fail(JSONObject().put("code", "template_error")); idle() },
            endedAt = { i -> plainAsked[i].ended },
            count = { plainAsked.size },
        )
        check(
            "{{ config.entity }}",
            answerAt = { i, css -> asked[i].says(css) },
            failAt = { i -> asked[i].fails() },
            endedAt = { i -> asked[i].ended },
            count = { asked.size },
        )
    }

    @Test fun aUserWithoutANameIsNotWaitedFor() {
        user = null
        signedIn = JSONObject().put("id", "abc")
        tile("{{ 'red' if user == 'Ana' else config.entity }}")
        assertEquals(JSONObject.NULL, asked.single().variables!!.get("user"))
        user = "Ana"
        userWatchers.toList().forEach { it() }; idle()
        assertEquals("the config goes along each time", "light.desk", asked.last().variables!!.getJSONObject("config").getString("entity"))
        assertEquals("Ana", asked.last().variables!!.getString("user"))
    }

    /** `_current_panel_state` (helpers/panel.ts). */
    @Test fun thePanelIsAsHomeAssistantsPageHasIt() {
        val dashboard = LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "path": "home", "cards": []}, {"cards": []}]}"""))
        val answer = JSONObject("""{"title": "Upstairs", "icon": "mdi:stairs", "component_name": "lovelace", "require_admin": true}""")
        val home = dev.glassworks.engine.vitro.data.CardModPanel.of("dash-up", answer, dashboard.views[0], 0, narrow = true)
        assertEquals("""{"title":"Upstairs - Home","fullUrlPath":"dash-up/home","panelTitle":"Upstairs","panelUrlPath":"dash-up","panelComponentName":"lovelace",""" +
            """"panelIcon":"mdi:stairs","panelNarrow":true,"panelRequireAdmin":true,"viewTitle":"Home","viewUrlPath":"home","viewNarrow":true}""", home.toString().replace("\\/", "/"))
        val second = dev.glassworks.engine.vitro.data.CardModPanel.of("lovelace", null, dashboard.views[1], 1, narrow = false)
        assertEquals("no path: its number", "lovelace/1", second.getString("fullUrlPath"))
        assertEquals("", second.getString("viewTitle"))
        assertEquals(false, second.getBoolean("panelRequireAdmin"))
    }
}
