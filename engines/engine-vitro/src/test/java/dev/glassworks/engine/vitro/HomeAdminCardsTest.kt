/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AdminCountCardView
import dev.glassworks.engine.vitro.cards.EmptyStateCardView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.StartingCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * HA's Home dashboard's administrator tiles (`hui-updates-card`, `hui-repairs-card`, `hui-discovered-devices-card`),
 * its `empty-state` and `starting` cards, and the `button` heading badge, drawn natively (frontend 20261125.1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-land-mdpi")
class HomeAdminCardsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val navigated = ArrayList<String>()
    private val calls = ArrayList<JSONObject>()
    private val subscribed = ArrayList<Pair<JSONObject, (JSONObject) -> Unit>>()
    private var admin = true
    private var repairs = JSONArray()

    private fun ctx(vars: Map<String, String> = emptyMap()) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true).let { it.copy(vars = it.vars + vars) }, resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        callWs = { msg, done ->
            calls += msg
            val answer = { if (msg.optString("type") == "repairs/list_issues") done(true, JSONObject().put("issues", repairs), null) else done(false, null, null) }
            if (holdReplies) heldReplies += answer else answer()
        },
        navigate = { navigated += it }, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        subscribeWs = { msg, onEvent, onError -> subscribeWs(msg, onEvent, onError) },
        watchToken = { onChange -> userWatchers += onChange; { userWatchers -= onChange } },
        haUser = { JSONObject().put("id", "u1").put("name", "Wall").put("is_admin", admin) },
        watchConnection = { onChange -> connectionWatchers += onChange; { connectionWatchers -= onChange } },
        watchEntity = { watched += it },
    )
    private val watched = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** The live subscriptions (released ones leave), with how each one fails ([fail]). */
    private val live = java.util.concurrent.CopyOnWriteArrayList<Triple<JSONObject, (JSONObject) -> Unit, (JSONObject?) -> Unit>>()
    private fun subscribeWs(msg: JSONObject, onEvent: (JSONObject) -> Unit, onError: (JSONObject?) -> Unit): () -> Unit {
        subscribed += msg to onEvent
        val sub = Triple(msg, onEvent, onError)
        live += sub
        renderCount(sub)
        return { live -= sub; ended += msg.optString("type") }
    }
    /** The live `render_template` subscriptions of the updates count. */
    private fun counts() = live.filter { it.first.optString("type") == "render_template" && it.first.optString("template") == AdminCountCardView.UPDATE_COUNT_TEMPLATE }
    /**
     * HA rendering the count for [sub] (its `{"result": n}` event): the store's `update` entities that are on and can
     * install, as HA's frontend counts `hass.states` (the template's own text is checked against HA's jinja by fakehome).
     */
    private fun renderCount(sub: Triple<JSONObject, (JSONObject) -> Unit, (JSONObject?) -> Unit>) {
        if (sub !in counts()) return
        val n = store.ordered().count { it.entityId.startsWith("update.") && it.state == "on" &&
            ((it.attributes["supported_features"] as? Number)?.toInt() ?: 0) and 1 != 0 }
        android.os.Handler(android.os.Looper.getMainLooper()).post { if (sub in live) sub.second(JSONObject().put("result", n)) }
    }
    private val ended = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** While true, HA's replies wait in [heldReplies] (in flight) until the test lets them land. */
    private var holdReplies = false
    private val heldReplies = ArrayList<() -> Unit>()
    private val userWatchers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    /** HA answered `auth/current_user` again (VitroEngine's onCurrentUser tells [VitroCardContext.watchToken]). */
    private fun userArrives() { userWatchers.forEach { it() }; ShadowLooper.idleMainLooper() }

    @org.junit.After fun forgetRegistry() = dev.glassworks.engine.vitro.data.HaDisplay.reset()

    @Test fun anAdministratorsUpdatesCardCountsOnHasSideNotAnEntityAtATime() {
        // HA's card counts every `update.*` entity in `hass.states`. Vitro asks HA for that count with one template over
        // `states.update` (a domain listener: no entity list, no runtime cap), never for each registry entity, and a
        // view with the card still doesn't follow every entity. A hidden card (anyone but an administrator) asks nothing.
        dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "update.core")).put(JSONObject().put("ei", "light.kitchen")).put(JSONObject().put("ei", "update.esphome"))))
        val view = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject().put("type", "sections")
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(raw("updates")))))))).views.single()
        assertTrue("no view-wide subscription", !dev.glassworks.engine.vitro.model.CardRouter.followsAllEntities(view))
        admin = false
        admin(AdminCountCardView.Kind.UPDATES)
        ShadowLooper.idleMainLooper()
        assertTrue("hidden: $subscribed", subscribed.isEmpty())
        admin = true
        admin(AdminCountCardView.Kind.UPDATES)
        ShadowLooper.idleMainLooper()
        assertEquals("one count, on HA's side: $subscribed", 1, counts().size)
        assertEquals(1, subscribed.size)
        assertTrue("no entity followed on its own: $watched", watched.isEmpty())
    }

    @Test fun theUpdatesCountIsReleasedWhenAdminScopeEndsAndFollowedAgainWhenItReturns() {
        update("update.core", "on", 1)
        val card = admin(AdminCountCardView.Kind.UPDATES)
        ShadowLooper.idleMainLooper()
        assertEquals("an administrator's: one count followed", 1, counts().size)
        assertEquals(listOf("Updates", "1 update available"), lines(card))
        // No longer an administrator: hidden, and the count let go.
        admin = false
        userArrives()
        assertEquals(View.GONE, card.visibility)
        assertTrue("released: $live", counts().isEmpty())
        // An administrator again: followed again, once.
        admin = true
        userArrives()
        assertEquals("followed again: $live", 1, counts().size)
        assertEquals(View.VISIBLE, card.visibility)
        // Detached for good: released.
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        assertTrue("detached: released: $live", counts().isEmpty())
    }

    @Test fun theUpdatesCountAsksWithReportErrorsSoARenderErrorIsAnEvent() {
        // Core's render_template sends `{"error", "level"}` events only with `report_errors: true` (else it only logs):
        // the tile asks with it, so a render error reaches it and shows no count.
        admin(AdminCountCardView.Kind.UPDATES)
        ShadowLooper.idleMainLooper()
        assertTrue(counts().single().first.optBoolean("report_errors", false))
    }

    @Test fun aReattachedOrReturningAdminsTileShowsNoOldCountBeforeTheFirstRender() {
        update("update.core", "on", 1)
        val card = admin(AdminCountCardView.Kind.UPDATES)
        assertEquals(listOf("Updates", "1 update available"), lines(card))
        // Detached and attached again: the count was let go, and until HA's first render lands the tile shows none.
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        activity.setContentView(card)
        assertEquals("before the new render: no old number", listOf("Updates", "Up to date"), lines(card))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Updates", "1 update available"), lines(card))
        assertEquals("one subscription after detach and attach", 1, counts().size)
        // An administrator no longer, then again: the same, no old number before the first render.
        admin = false
        userArrives()
        admin = true
        userWatchers.forEach { it() }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).runOneTask()
        assertEquals(View.VISIBLE, card.visibility)
        assertEquals("before the new render: no old number", listOf("Updates", "Up to date"), lines(card))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Updates", "1 update available"), lines(card))
        assertEquals(1, counts().size)
    }

    @Test fun aLateRenderFromAnEarlierSubscriptionChangesNothing() {
        update("update.core", "on", 1)
        val card = admin(AdminCountCardView.Kind.UPDATES)
        val first = counts().single()
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        lay(card)
        assertEquals(listOf("Updates", "1 update available"), lines(card))
        // The released subscription's event or error, queued before it was let go, lands now: it's ignored.
        first.second(JSONObject().put("result", 7))
        first.third(JSONObject().put("code", "unknown_error"))
        ShadowLooper.idleMainLooper()
        assertEquals("the current subscription's count stays", listOf("Updates", "1 update available"), lines(card))
    }

    @Test fun theUpdatesCountShowsEachRenderAndNoStaleNumberWhenHaFails() {
        val card = admin(AdminCountCardView.Kind.UPDATES)
        ShadowLooper.idleMainLooper()
        fun send(ev: JSONObject) { counts().single().second(ev); ShadowLooper.idleMainLooper() }
        // HA renders the first count at once, then at most about once a second (`states.update`'s rate limit), its last
        // render the settled one: each render is shown as it lands.
        send(JSONObject().put("result", 3))
        assertEquals(listOf("Updates", "3 updates available"), lines(card))
        send(JSONObject().put("result", 1))
        assertEquals("the burst settles on the last render", listOf("Updates", "1 update available"), lines(card))
        // A render error (`{"error", "level"}`, no result): no count, shown as HA's tile shows one it doesn't have
        // (`_updateCount ?? 0`), never the last number.
        send(JSONObject().put("error", "UndefinedError").put("level", "ERROR"))
        assertEquals(listOf("Updates", "Up to date"), lines(card))
        // A result read as text ("2") is the same count.
        send(JSONObject().put("result", "2"))
        assertEquals(listOf("Updates", "2 updates available"), lines(card))
        // HA turning the subscription down: no count either.
        counts().single().third(JSONObject().put("code", "unknown_error"))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Updates", "Up to date"), lines(card))
    }
    private val connectionWatchers = java.util.concurrent.CopyOnWriteArrayList<(Boolean) -> Unit>()

    private fun raw(type: String) = JSONObject().put("type", type)
    private fun admin(kind: AdminCountCardView.Kind, raw: JSONObject = raw(kind.type)) =
        AdminCountCardView(ctx(), LovelaceParser.parseCard(raw), kind).also { lay(it) }

    private fun lay(v: View, w: Int = 300) {
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun lines(v: View) = all(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
    private fun update(id: String, state: String, features: Int, skipped: String? = null) {
        store.putLocal(EntityState(id, state, mapOf("supported_features" to features, "skipped_version" to skipped)))
        live.forEach(::renderCount)
    }

    private fun gridTile(kind: AdminCountCardView.Kind, w: Int, cssWidth: Float, vertical: Boolean = true): AdminCountCardView {
        val height = if (vertical) 180 else 84
        val v = admin(kind, raw(kind.type).put("vertical", vertical))
        if (kind == AdminCountCardView.Kind.DISCOVERED) {
            subscribed.last().second(JSONObject().put("items", JSONArray().put(
                JSONObject().put("type", JSONObject.NULL).put("flow_id", "1").put("flow", flow("1", "zeroconf")))))
            ShadowLooper.idleMainLooper()
        }
        (v.parent as ViewGroup).removeView(v)
        v.layoutParams = HaGridLayout.LayoutParams(span = 12).apply { exactWidthCss = cssWidth }
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, height)
        return v
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun verticalAdminIconsSnapFromTheExactGridTrack() {
        // GeckoView at 1.5x. The nominal 498 px section is only 497.8 CSS px wide.
        for (kind in AdminCountCardView.Kind.entries) {
            for ((w, css, left) in listOf(Triple(225, 150f, 95), Triple(369, 246f, 167),
                Triple(486, 324f, 225), Triple(747, 497.8f, 355), Triple(1008, 672f, 486))) {
                val v = gridTile(kind, w, css)
                val icon = all(v).filterIsInstance<MdiIconView>().single()
                val bounds = android.graphics.Rect()
                icon.getDrawingRect(bounds)
                v.offsetDescendantRectToMyCoords(icon, bounds)
                assertEquals("$kind at $css", left, bounds.left)
            }
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun verticalAdminCountBaselineCentersBothLinesWithTheIcon() {
        for (kind in AdminCountCardView.Kind.entries) {
            val v = gridTile(kind, 225, 150f)
            val count = all(v).filterIsInstance<TextView>().last { it.visibility == View.VISIBLE }
            assertEquals(kind.name, 147, GeckoSnap.topIn(count, v) + count.baseline)
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun widerVerticalAdminCountsKeepTheSameBaseline() {
        for (kind in AdminCountCardView.Kind.entries) {
            for ((w, css) in listOf(486 to 324f, 747 to 497.8f, 1008 to 672f)) {
                val v = gridTile(kind, w, css)
                val count = all(v).filterIsInstance<TextView>().last { it.visibility == View.VISIBLE }
                assertEquals("$kind at $css", 147, GeckoSnap.topIn(count, v) + count.baseline)
            }
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun horizontalAdminTileKeepsTheIconBesideTheCount() {
        val v = gridTile(AdminCountCardView.Kind.UPDATES, 369, 246f, vertical = false)
        fun position(child: View): Pair<Int, Int> {
            val bounds = android.graphics.Rect()
            child.getDrawingRect(bounds)
            v.offsetDescendantRectToMyCoords(child, bounds)
            return bounds.left to bounds.top
        }
        val children = all(v)
        assertEquals(24 to 24, position(children.filterIsInstance<MdiIconView>().single()))
        assertEquals(84 to 48, position(children.filterIsInstance<TextView>().last { it.visibility == View.VISIBLE }))
    }

    // ---- updates ----

    @Test fun theUpdatesCardCountsUpdatesThatCanInstall() {
        update("update.core", "on", 1)
        update("update.esphome", "on", 17)
        update("update.skipped", "off", 1, skipped = "2.0") // skipped: off, and not shown
        update("update.firmware", "on", 0) // can't install: left out
        val card = admin(AdminCountCardView.Kind.UPDATES)
        assertEquals(View.VISIBLE, card.visibility)
        assertEquals(listOf("Updates", "2 updates available"), lines(card))
        update("update.esphome", "off", 17)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Updates", "1 update available"), lines(card))
    }

    @Test fun anAdminTileHidesForAnyoneButAnAdministratorAndWhenEmptyWithHideEmpty() {
        admin = false
        assertEquals("HA's card is hidden for a non-admin", View.GONE, admin(AdminCountCardView.Kind.UPDATES).visibility)
        admin = true
        val shown = admin(AdminCountCardView.Kind.UPDATES)
        assertEquals(listOf("Updates", "Up to date"), lines(shown))
        val hidden = admin(AdminCountCardView.Kind.UPDATES, raw("updates").put("hide_empty", true))
        assertEquals("none to install, hide_empty", View.GONE, hidden.visibility)
    }

    @Test fun withNoTapActionATileOpensItsPage() {
        admin(AdminCountCardView.Kind.UPDATES).performClick()
        admin(AdminCountCardView.Kind.REPAIRS).performClick()
        // HA opens its add-integration dialog on the discovered devices; Vitro the integrations page that lists them.
        admin(AdminCountCardView.Kind.DISCOVERED).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("/config/updates", "/config/repairs", "/config/integrations/dashboard"), navigated)
        // A tap_action of `none` is no button at all.
        val none = admin(AdminCountCardView.Kind.UPDATES, raw("updates").put("tap_action", JSONObject().put("action", "none")))
        assertTrue(!none.isClickable)
    }

    // ---- repairs ----

    @Test fun theRepairsCardCountsIssuesNotIgnoredAndFollowsTheRegistry() {
        repairs = JSONArray().put(JSONObject().put("issue_id", "a").put("ignored", false)).put(JSONObject().put("issue_id", "b").put("ignored", true))
        val card = admin(AdminCountCardView.Kind.REPAIRS)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Repairs", "1 issue"), lines(card))
        val (sub, onEvent) = subscribed.single { it.first.optString("type") == "subscribe_events" }
        assertEquals("repairs_issue_registry_updated", sub.optString("event_type"))
        repairs = JSONArray()
        onEvent(JSONObject())
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Repairs", "No issues"), lines(card))
    }

    @Test fun theRepairsCountIsFetchedAgainOnEachNewConnection() {
        // `subscribe_events` doesn't replay the issues: a count from before a disconnect would stay until the next change.
        repairs = JSONArray().put(JSONObject().put("issue_id", "a").put("ignored", false))
        val card = admin(AdminCountCardView.Kind.REPAIRS)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Repairs", "1 issue"), lines(card))
        repairs = JSONArray()
        connectionWatchers.forEach { it(false) }
        connectionWatchers.forEach { it(true) }
        ShadowLooper.idleMainLooper()
        assertEquals("fetched again on the new connection", listOf("Repairs", "No issues"), lines(card))
    }

    @Test fun anAdminTileAsksHaOnceTheUserIsKnownToBeAnAdministrator() {
        // HA's user arrives after the dashboard: a card built before it shows and asks HA once it's known.
        admin = false
        val repairsCard = AdminCountCardView(ctx(), LovelaceParser.parseCard(raw("repairs")), AdminCountCardView.Kind.REPAIRS)
        val discovered = AdminCountCardView(ctx(), LovelaceParser.parseCard(raw("discovered-devices")), AdminCountCardView.Kind.DISCOVERED)
        lay(android.widget.LinearLayout(activity).apply { addView(repairsCard); addView(discovered) })
        ShadowLooper.idleMainLooper()
        assertTrue(calls.isEmpty() && subscribed.isEmpty())
        // `auth/current_user` answers (onCurrentUser → watchToken), not the registries.
        admin = true
        userArrives()
        assertEquals(View.VISIBLE, repairsCard.visibility)
        assertEquals(View.VISIBLE, discovered.visibility)
        assertTrue("repairs/list_issues: $calls", calls.any { it.optString("type") == "repairs/list_issues" })
        assertEquals(setOf("subscribe_events", "config_entries/flow/subscribe"), subscribed.map { it.first.optString("type") }.toSet())
        // No longer an administrator: hidden, and what it asked of HA ends.
        admin = false
        userArrives()
        assertEquals(View.GONE, repairsCard.visibility)
        assertEquals(setOf("subscribe_events", "config_entries/flow/subscribe"), ended.toSet())
    }

    @Test fun anAdminTileThatShowsLaterBringsItsUntitledSectionBack() {
        // HA's `card-visibility-changed`: a section of only an updates tile (hidden while there's nothing to install)
        // shows once an update can install.
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, store, 0xFF000000.toInt())
        // HA's side answers the view's subscriptions as the card's own (the updates count, [subscribeWs]).
        vv.useTestSession(testSession(store = vv.store, fetchHistory = { _, _, done -> done(emptyMap()) },
            haUser = { JSONObject().put("id", "u1").put("is_admin", true) }, subscribeWs = { m, e, err -> subscribeWs(m, e, err) }))
        val tiles = JSONObject().put("type", "grid").put("cards", JSONArray().put(raw("updates").put("hide_empty", true)))
        val other = JSONObject().put("type", "grid").put("cards", JSONArray().put(JSONObject().put("type", "heading").put("heading", "Other")))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject().put("type", "sections")
            .put("sections", JSONArray().put(tiles).put(other))))), null)
        activity.setContentView(vv)
        fun relayout() {
            ShadowLooper.idleMainLooper()
            vv.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 800, 600)
            ShadowLooper.idleMainLooper()
        }
        relayout()
        val section = all(vv).filterIsInstance<dev.glassworks.engine.vitro.ui.HaGridLayout>().first().getChildAt(0)
        assertEquals("nothing to install: the section hides", View.GONE, section.visibility)
        update("update.core", "on", 1)
        relayout()
        assertEquals("one to install: the section shows", View.VISIBLE, section.visibility)
    }

    @Test fun aFailedAdminTileLetsGoOfWhatItAskedHa() {
        val card = admin(AdminCountCardView.Kind.REPAIRS)
        ShadowLooper.idleMainLooper()
        assertTrue(subscribed.any { it.first.optString("type") == "subscribe_events" })
        card.fail("test", IllegalStateException("broken"))
        ShadowLooper.idleMainLooper()
        assertTrue("its subscription ended: $ended", "subscribe_events" in ended)
    }

    @Test fun aRepairsReplyLandingAfterTheTileStoppedAskingChangesNothing() {
        repairs = JSONArray().put(JSONObject().put("issue_id", "a").put("ignored", false))
        holdReplies = true
        val card = admin(AdminCountCardView.Kind.REPAIRS)
        ShadowLooper.idleMainLooper()
        assertEquals("the list hasn't come", listOf("Repairs"), lines(card))
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        heldReplies.forEach { it() }
        ShadowLooper.idleMainLooper()
        assertEquals("detached: the late reply is dropped", listOf("Repairs"), lines(card))
    }

    @Test fun aTileReattachedForANonAdministratorHides() {
        val card = admin(AdminCountCardView.Kind.REPAIRS)
        assertEquals(View.VISIBLE, card.visibility)
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        admin = false
        lay(card)
        assertEquals("no longer an administrator's: hidden", View.GONE, card.visibility)
    }

    @Test fun theUpdatesCardCountsAgainWhenItComesBack() {
        val card = admin(AdminCountCardView.Kind.UPDATES)
        assertEquals(listOf("Updates", "Up to date"), lines(card))
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        update("update.core", "on", 1)
        lay(card)
        assertEquals("changed while detached, counted as it's back", listOf("Updates", "1 update available"), lines(card))
    }

    @Test fun theAdminTilesHaveHaGridMinimums() {
        fun size(raw: JSONObject) = dev.glassworks.engine.vitro.ui.HaGridSize.of(LovelaceParser.parseCard(raw))
        for (type in listOf("updates", "repairs", "discovered-devices")) {
            assertEquals(type, 6, size(raw(type).put("grid_options", JSONObject().put("columns", 3))).columns)
            val vertical = size(raw(type).put("vertical", true).put("grid_options", JSONObject().put("columns", 2).put("rows", 1)))
            assertEquals(type, 3, vertical.columns)
            assertEquals(type, 2, vertical.rows)
        }
    }

    @Test fun aNonAdminCardAsksHaForNothing() {
        admin = false
        admin(AdminCountCardView.Kind.REPAIRS)
        admin(AdminCountCardView.Kind.DISCOVERED)
        ShadowLooper.idleMainLooper()
        assertTrue("no repairs/list_issues: $calls", calls.isEmpty())
        assertTrue("no subscriptions: $subscribed", subscribed.isEmpty())
    }

    // ---- discovered devices ----

    private fun flow(id: String, source: String) = JSONObject().put("flow_id", id).put("handler", "demo").put("context", JSONObject().put("source", source))

    @Test fun theDiscoveredDevicesCardCountsFlowsFromADiscoverySource() {
        val card = admin(AdminCountCardView.Kind.DISCOVERED)
        assertEquals("the list hasn't come: no line yet", listOf("Devices discovered"), lines(card))
        val (sub, onEvent) = subscribed.single()
        assertEquals("config_entries/flow/subscribe", sub.optString("type"))
        // The first event lists every flow (`type: null`); a user flow isn't a discovery.
        onEvent(JSONObject().put("items", JSONArray()
            .put(JSONObject().put("type", JSONObject.NULL).put("flow_id", "1").put("flow", flow("1", "zeroconf")))
            .put(JSONObject().put("type", JSONObject.NULL).put("flow_id", "2").put("flow", flow("2", "user")))))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Devices discovered", "1 device to add"), lines(card))
        onEvent(JSONObject().put("items", JSONArray().put(JSONObject().put("type", "added").put("flow_id", "3").put("flow", flow("3", "dhcp")))))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Devices discovered", "2 devices to add"), lines(card))
        onEvent(JSONObject().put("items", JSONArray().put(JSONObject().put("type", "removed").put("flow_id", "1"))))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Devices discovered", "1 device to add"), lines(card))
    }

    // ---- empty-state and starting ----

    @Test fun theEmptyStateCardStacksItsIconTitleContentAndButtons() {
        val raw = raw("empty-state").put("icon", "mdi:home-assistant").put("content_only", true)
            .put("title", "Welcome home").put("content", "Add your devices")
            .put("buttons", JSONArray().put(JSONObject().put("text", "Areas").put("appearance", "plain").put("variant", "brand")
                .put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/config/areas/dashboard"))))
        val card = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw)).also { lay(it, 600) }
        assertNull("content_only: no background", card.background)
        assertEquals(listOf("Welcome home", "Add your devices", "Areas"), lines(card))
        all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>().single().performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("/config/areas/dashboard"), navigated)
    }

    @Test fun centeredEmptyStateButtonsLeaveAnOddSparePixelAtTheEnd() {
        val buttons = JSONArray().put(JSONObject().put("text", "Add device")).put(JSONObject().put("text", "Edit areas"))
        val card = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw("empty-state").put("buttons", buttons)))
        lay(card, 600)
        val items = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>()
        assertEquals(2, items.size)
        val row = items.first().parent as View
        val used = items.last().right - items.first().left
        if ((row.width - used) % 2 == 0) lay(card, 601)
        assertEquals(items.first().left + 1, row.width - items.last().right)
    }

    @Test fun theEmptyStateCardsTitleAndContentSitOnThePagesLines() {
        // No line-height of their own: HA's page's `--ha-line-height-normal`, 1.6 (20 px × 1.6 = 32, 14 px × 1.6 = 22.4).
        val raw = raw("empty-state").put("title", "Welcome home").put("content", "Add your devices")
        val card = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw)).also { lay(it, 600) }
        val texts = all(card).filterIsInstance<TextView>().associateBy { it.text.toString() }
        assertEquals("the title's line", 32, texts.getValue("Welcome home").height)
        val content = texts.getValue("Add your devices").height
        assertTrue("the content's line, 22.4 px: $content", content in 22..23)
    }

    @Test fun anEmptyStateButtonIsDrawnInItsAppearance() {
        // ha-button.ts: `filled` is the tinted `--ha-color-fill-primary-normal-resting`, `plain` nothing, and none is
        // webawesome's default `accent`, the loud fill (HA's Home welcome: "Add device" filled, "Edit areas" plain).
        val buttons = JSONArray()
            .put(JSONObject().put("text", "Filled").put("appearance", "filled").put("variant", "brand"))
            .put(JSONObject().put("text", "Plain").put("appearance", "plain"))
            .put(JSONObject().put("text", "Default"))
        val card = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw("empty-state").put("buttons", buttons))).also { lay(it, 600) }
        fun fill(label: String) = (all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>().single { it.contentDescription == label }
            .background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        assertEquals("filled", dev.glassworks.engine.vitro.cards.filledFill(ctx()), fill("Filled"))
        assertEquals("plain", android.graphics.Color.TRANSPARENT, fill("Plain"))
        val loud = ThemeResolver.parseColor(ctx().theme.vars["ha-color-fill-primary-loud-resting"]) ?: 0xFF009AC7.toInt()
        assertEquals("none: accent, the loud fill", loud, fill("Default"))
    }

    @Test fun anEmptyStateButtonsIconLeadsItsLabel() {
        // hui-empty-state-card.ts: `button.icon ? <ha-icon slot="start">`. ha-button.ts: the start slot 4 px before the
        // label (`margin-inline-end: var(--ha-space-1)`), the pill 8 px inside its border on that side
        // (`.button.has-start { padding-inline-start: var(--ha-space-2) }`), ha-icon's 24 px in the label's color.
        val buttons = JSONArray()
            .put(JSONObject().put("text", "Add device").put("icon", "mdi:plus").put("appearance", "filled").put("variant", "brand"))
            .put(JSONObject().put("text", "Edit areas").put("icon", "mdi:home-edit").put("appearance", "plain"))
            .put(JSONObject().put("text", "Bare").put("icon", ""))
        val c = ctx()
        val card = EmptyStateCardView(c, LovelaceParser.parseCard(raw("empty-state").put("buttons", buttons))).also { lay(it, 600) }
        fun button(label: String) = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>().single { it.contentDescription == label }
        for ((label, icon) in listOf("Add device" to "mdi:plus", "Edit areas" to "mdi:home-edit")) {
            val b = button(label)
            val glyph = all(b).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
            val text = all(b).filterIsInstance<TextView>().single()
            assertEquals("$label: its icon", icon, glyph.icon)
            assertEquals("$label: 24 px", c.px(24f), glyph.width)
            assertEquals("$label: 24 px tall", c.px(24f), glyph.height)
            assertEquals("$label: centered on the 40 px pill", (b.height - glyph.height) / 2, glyph.top)
            assertEquals("$label: 8 px inside the 1 px border", c.px(9f), glyph.left)
            assertEquals("$label: the label 4 px after it", glyph.right + c.px(4f), text.left)
            assertEquals("$label: the label 16 px from the end, inside the border", b.width - c.px(17f), text.right)
            assertEquals("$label: the label's color", text.currentTextColor, glyph.tintColor)
        }
        // `button.icon ?`: an empty icon is none, and the pill keeps its 16 px on both sides.
        val bare = button("Bare")
        assertTrue("no icon for \"\"", all(bare).none { it is dev.glassworks.engine.vitro.ui.MdiIconView && it.visibility == View.VISIBLE })
        val bareText = all(bare).filterIsInstance<TextView>().single()
        assertEquals("16 px inside the border", c.px(17f), bareText.left)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun aBoundedStartIconButtonCentersWrappedLines() {
        val c = ctx()
        val button = dev.glassworks.engine.vitro.cards.HaButton(c, accent = false, filled = true, wraps = true).apply {
            setLabel("Add another device")
            setStartIcon("mdi:plus")
        }
        lay(button, c.px(130f))
        val label = all(button).filterIsInstance<TextView>().single()
        assertTrue(label.lineCount > 1)
        assertEquals(android.text.Layout.Alignment.ALIGN_CENTER, label.layout.alignment)
    }

    @Test fun anEmptyStateButtonsIconColorFollowsItsState() {
        val c = ctx()
        val b = dev.glassworks.engine.vitro.cards.HaButton(c, accent = false, filled = true, wraps = true).apply {
            setLabel("Add device")
            setStartIcon("mdi:plus")
        }
        lay(b, 300)
        val glyph = all(b).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
        val text = all(b).filterIsInstance<TextView>().single()
        b.setState(enabled = false, loading = false)
        assertEquals("disabled: the label's color", text.currentTextColor, glyph.tintColor)
        // `:host([loading])`: the start slot hides with the label behind the spinner.
        b.setState(enabled = true, loading = true)
        assertEquals("loading: hidden", View.INVISIBLE, glyph.visibility)
        // webawesome's `.loading wa-spinner { position: absolute; left: calc(50% - 0.5em) }`: centered on the whole pill,
        // not inside its uneven padding (8 px at the start, 16 at the end).
        lay(b, 300)
        val spinner = all(b).filterIsInstance<dev.glassworks.engine.vitro.cards.HaSpinner>().single()
        assertEquals("the spinner on the pill's middle", b.width / 2f, (spinner.left + spinner.right) / 2f, 0.5f)
        assertEquals("the spinner on the pill's middle, vertically", b.height / 2f, (spinner.top + spinner.bottom) / 2f, 0.5f)
        // Right to left, the 8 px start is on the right: the spinner still on the pill's middle. A view resolves right
        // to left only in an app that says it supports it (the test app doesn't by itself; EntityRowViewTest).
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            b.layoutDirection = View.LAYOUT_DIRECTION_RTL
            lay(b, 300)
            assertEquals("RTL: the start padding on the right", c.px(9f), b.paddingRight)
            assertEquals("RTL: the spinner on the pill's middle", b.width / 2f, (spinner.left + spinner.right) / 2f, 0.5f)
        } finally {
            activity.applicationInfo.flags = flags
        }
        // The narrowest a wrapped button gets: its widest word, the icon and its gap, and its padding.
        assertEquals(kotlin.math.ceil(text.paint.measureText("device").toDouble()).toInt() + c.px(28f) + c.px(9f) + c.px(17f), b.minContentWidth())
    }

    @Test fun aJsonNullStringIsNone() {
        // A JSON null reads as "null" on a panel's org.json: HA's `config.title ?`, `config.text ?` find nothing there.
        val empty = AndroidJson().put("type", "empty-state").put("title", JSONObject.NULL).put("icon", JSONObject.NULL).put("content", "Add a device")
            .put("buttons", JSONArray().put(AndroidJson().put("text", JSONObject.NULL)))
        // The configs as the card reads them, not a parsed copy: the panel's own org.json objects.
        val card = EmptyStateCardView(ctx(), dev.glassworks.engine.vitro.model.CardConfig("empty-state", empty)).also { lay(it, 600) }
        assertTrue("no \"null\": ${lines(card)}", "null" !in lines(card))
        val headingRaw = JSONObject().put("type", "heading").put("heading", "Kitchen").put("badges", JSONArray()
            .put(AndroidJson().put("type", "button").put("icon", "mdi:power").put("text", JSONObject.NULL).put("color", JSONObject.NULL).put("label", "Lights")))
        val heading = HeadingCardView(ctx(), dev.glassworks.engine.vitro.model.CardConfig("heading", headingRaw)).also { lay(it, 600) }
        assertTrue("no \"null\": ${lines(heading)}", "null" !in lines(heading))
    }

    @Test fun aButtonBadgesFalsyTextIsNoTextAndItsTransparentColorNoFill() {
        // `config.text ?`: the number 0 and false are falsy (no text), the string "0" isn't. `--color` at 0.2 opacity
        // over a transparent color is none.
        fun heading(vararg badges: JSONObject) = HeadingCardView(ctx(), LovelaceParser.parseCard(raw("heading").put("heading", "Kitchen")
            .put("badges", JSONArray().also { a -> badges.forEach(a::put) }))).also { lay(it, 600) }
        val zero = heading(JSONObject().put("type", "button").put("icon", "mdi:power").put("text", 0).put("label", "Zero"),
            JSONObject().put("type", "button").put("icon", "mdi:power").put("text", false).put("label", "False"))
        assertEquals("no text for 0 or false: ${lines(zero)}", listOf("Kitchen"), lines(zero))
        val text = heading(JSONObject().put("type", "button").put("text", "0").put("label", "Text"))
        assertTrue("the string \"0\" shows: ${lines(text)}", "0" in lines(text))
        val clear = heading(JSONObject().put("type", "button").put("text", "Clear").put("color", "rgba(255,0,0,0)"))
        val pill = all(clear).filterIsInstance<android.widget.LinearLayout>().single { it.contentDescription == "Clear" }
        val fill = (pill.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        assertEquals("a transparent color: no fill", 0, android.graphics.Color.alpha(fill))
    }

    @Test fun aSubtitleHeadingWithAButtonBadgeHasNoTopRoom() {
        // A button badge is `--ha-heading-badge-size` (26 px), taller than the card's 24 px minimum: no room above the row.
        val raw = raw("heading").put("heading", "Lights").put("heading_style", "subtitle")
            .put("badges", JSONArray().put(JSONObject().put("type", "button").put("icon", "mdi:power").put("text", "All off")))
        val heading = HeadingCardView(ctx(), LovelaceParser.parseCard(raw)).also { lay(it, 600) }
        assertEquals(0, heading.paddingTop)
    }

    @Test fun aWrapRowRunsFromTheRightRightToLeft() {
        // Android lays a view out right to left only in an app that declares RTL support (none of the frames' apps does
        // yet): the test declares it.
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        val row = dev.glassworks.engine.vitro.ui.BadgeWrapRow(activity, 8, android.view.Gravity.START).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            repeat(2) { addView(View(activity).apply { minimumWidth = 50; minimumHeight = 20 }) }
        }
        lay(row, 300)
        assertEquals("the first at the right edge", 300, row.getChildAt(0).right)
        assertEquals("the second to its left, 8 px apart", row.getChildAt(0).left - 8, row.getChildAt(1).right)
    }

    @Test fun aDisabledFilledButtonTakesHasDisabledNormalColors() {
        // `:host([appearance~="filled"]) .button.disabled`: --ha-color-fill-disabled-normal-resting (neutral-20, #363636 dark).
        val button = dev.glassworks.engine.vitro.cards.HaButton(ctx(), accent = false, filled = true).apply { setLabel("Add"); setState(enabled = false, loading = false) }
        lay(button)
        assertEquals(0xFF363636.toInt(), (button.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor)
    }

    // Native graphics: Robolectric's legacy text layout doesn't break lines.
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun aLongButtonShrinksToTheRowWrapsAndSpillsUnclippedAboveAndBelow() {
        // #1675: ha-button in `.buttons` shrinks to the row when every word fits, wraps to > 40 px tall, keeps its
        // 40 px pill with lines spilling unclipped (`!clipChildren` on button, row, column), and keeps the next row at top + 40 + 8.
        val long = "Add a device from the integrations page so it shows up on this home dashboard"
        val card = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw("empty-state").put(
            "buttons",
            JSONArray()
                .put(JSONObject().put("text", long).put("appearance", "filled"))
                .put(JSONObject().put("text", "Next").put("appearance", "plain")),
        ))).also { lay(it, 160) }
        val buttons = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>()
        assertEquals(2, buttons.size)
        val (button, nextButton) = buttons
        val row = button.parent as ViewGroup
        val column = row.parent as ViewGroup
        assertTrue("within the row: ${button.left}..${button.right} of ${row.width}", button.left >= 0 && button.right <= row.width)
        val label = all(button).filterIsInstance<TextView>().single()
        assertTrue("label taller than the 40 px pill: ${label.height} px", label.height > 40)
        assertEquals("the pill stays 40 px", 40, button.height)
        assertFalse("button does not clip overflowing lines", button.clipChildren)
        assertFalse("button does not clip to padding", button.clipToPadding)
        assertFalse("row does not clip overflowing lines", row.clipChildren)
        assertFalse("row does not clip to padding", row.clipToPadding)
        assertFalse("column does not clip overflowing lines", column.clipChildren)
        assertFalse("column does not clip to padding", column.clipToPadding)
        assertEquals("next row stays at top + 40 + 8", button.top + 40 + 8, nextButton.top)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun aButtonNeverShrinksBelowItsLongestWord() {
        // #1675: ha-button is a flex item with `min-width: auto`, so below its widest word + horizontal padding it
        // keeps its min-content width and spills past the row instead of squeezing the pill.
        val word = "Supercalifragilistic"
        val card = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw("empty-state")
            .put("buttons", JSONArray().put(JSONObject().put("text", "Open $word now").put("appearance", "filled"))))).also { lay(it, 100) }
        val button = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>().single()
        val row = button.parent as View
        val label = all(button).filterIsInstance<TextView>().single()
        val widestWord = kotlin.math.ceil(label.paint.measureText(word).toDouble()).toInt()
        val minContent = widestWord + button.paddingLeft + button.paddingRight
        assertTrue("button width ${button.width} >= min-content $minContent", button.width >= minContent)
        assertTrue("button width ${button.width} spills past narrow row ${row.width}", button.width > row.width)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun aButtonsMinContentWidthBreaksAtHyphensAndCjkSegments() {
        // #1697 Codacy: CSS min-content breaks at Unicode UAX #14 line-break opportunities (hyphens and between CJK
        // characters), not only whitespace.
        val hyphenated = "Auto-configure-integration"
        val hyphenCard = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw("empty-state")
            .put("buttons", JSONArray().put(JSONObject().put("text", hyphenated).put("appearance", "filled"))))).also { lay(it, 150) }
        val hyphenBtn = all(hyphenCard).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>().single()
        val hyphenLabel = all(hyphenBtn).filterIsInstance<TextView>().single()
        val wholeHyphen = kotlin.math.ceil(hyphenLabel.paint.measureText(hyphenated).toDouble()).toInt() + hyphenBtn.paddingLeft + hyphenBtn.paddingRight
        val longestSeg = kotlin.math.ceil(hyphenLabel.paint.measureText("integration").toDouble()).toInt() + hyphenBtn.paddingLeft + hyphenBtn.paddingRight
        assertEquals("hyphenated min-content width matches widest UAX #14 segment", longestSeg, hyphenBtn.minContentWidth())
        assertTrue("hyphenated min-content ${hyphenBtn.minContentWidth()} < whole $wholeHyphen", hyphenBtn.minContentWidth() < wholeHyphen)
        assertTrue("hyphenated button ${hyphenBtn.width} fits inside row ${(hyphenBtn.parent as View).width}", hyphenBtn.width <= (hyphenBtn.parent as View).width)

        val cjk = "添加设备集成配置"
        val cjkCard = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw("empty-state")
            .put("buttons", JSONArray().put(JSONObject().put("text", cjk).put("appearance", "filled"))))).also { lay(it, 110) }
        val cjkBtn = all(cjkCard).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>().single()
        val cjkLabel = all(cjkBtn).filterIsInstance<TextView>().single()
        val wholeCjk = kotlin.math.ceil(cjkLabel.paint.measureText(cjk).toDouble()).toInt() + cjkBtn.paddingLeft + cjkBtn.paddingRight
        assertTrue("CJK min-content ${cjkBtn.minContentWidth()} < whole $wholeCjk", cjkBtn.minContentWidth() < wholeCjk)
        assertTrue("CJK button ${cjkBtn.width} fits inside row ${(cjkBtn.parent as View).width}", cjkBtn.width <= (cjkBtn.parent as View).width)
    }

    @Test fun theEmptyStatesColumnIsAtMost640PxCentered() {
        // `.container { max-width: 640px; margin: 0 auto }`.
        val card = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw("empty-state").put("title", "Welcome home"))).also { lay(it, 1000) }
        val column = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Welcome home" }.parent as View
        assertEquals(640, column.width)
        val around = (column.parent as View).width
        assertTrue("centered in $around: ${column.left}", kotlin.math.abs(column.left - (around - 640) / 2) <= 1)
    }

    @Test fun theEmptyStatesButtonsWrapOntoCenteredRows() {
        // `.buttons { flex-wrap: wrap; justify-content: center; gap: 8px }`: buttons that don't fit go on to a next row.
        val buttons = JSONArray()
        // Long labels: wider than a third of the row, whatever the text metrics.
        repeat(4) { buttons.put(JSONObject().put("text", "A button with a long label to show it wraps, number $it").put("appearance", "plain")) }
        val card = EmptyStateCardView(ctx(), LovelaceParser.parseCard(raw("empty-state").put("buttons", buttons))).also { lay(it, 300) }
        val pills = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>()
        assertEquals(4, pills.size)
        val rows = pills.map { it.top }.distinct()
        assertTrue("more than one row: $rows", rows.size > 1)
        val row = pills.first().parent as View
        assertTrue("each inside the card's row", pills.all { it.left >= 0 && it.right <= row.width })
        val first = pills.filter { it.top == rows[0] }
        val spare = row.width - (first.last().right - first.first().left)
        assertTrue("centered: ${first.first().left} of $spare", kotlin.math.abs(first.first().left - spare / 2) <= 1)
    }

    @Test fun theStartingCardFillsTheScreenUnderTheHeaderWithItsMessage() {
        val card = StartingCardView(ctx(), LovelaceParser.parseCard(raw("starting"))).also { lay(it, 600) }
        assertEquals(listOf("Home Assistant is starting, please wait…"), lines(card))
        assertEquals("100vh less the 56 px header", 600 - 56, card.measuredHeight)
    }

    // ---- the button heading badge ----

    @Test fun aButtonHeadingBadgeIsAPillThatRunsItsAction() {
        val raw = raw("heading").put("heading", "Kitchen").put("badges", JSONArray()
            .put(JSONObject().put("type", "button").put("icon", "mdi:lightbulb").put("text", "All off").put("color", "amber")
                .put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/light"))))
        val heading = HeadingCardView(ctx(), LovelaceParser.parseCard(raw)).also { lay(it, 600) }
        val pill = all(heading).filterIsInstance<android.widget.LinearLayout>().single { it.contentDescription == "All off" }
        assertEquals("--ha-heading-badge-size", 26, pill.height)
        assertTrue(pill.isClickable)
        assertTrue("its text", "All off" in lines(pill))
        pill.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("/light"), navigated)
    }

    @Test fun aColoredButtonBadgesTextTakesItsColorOnALineAsTallAsItsFont() {
        // `.colored { --control-button-icon-color: var(--color) }`, which ha-control-button's `.button` takes as its
        // `color`: the text is amber too (HA's reference: "All off" in rgb(255, 193, 7)). `.text { line-height: 1 }`.
        fun badge(color: String?) = HeadingCardView(ctx(), LovelaceParser.parseCard(raw("heading").put("heading", "Kitchen").put("badges",
            JSONArray().put(JSONObject().put("type", "button").put("text", "All off").apply { color?.let { put("color", it) } })))).also { lay(it, 600) }
        fun label(v: View) = all(v).filterIsInstance<TextView>().single { it.text.toString() == "All off" }
        val amber = label(badge("amber"))
        assertEquals("amber", 0xFFFFC107.toInt(), amber.currentTextColor)
        assertEquals("a 12 px line", 12, amber.height)
        val plain = label(badge(null))
        assertEquals("no color: --primary-text-color", ThemeResolver.resolve(ThemeCatalog(), true).primaryTextColor, plain.currentTextColor)
    }

    @Test fun anUncoloredButtonBadgeIsFilledWithTheThemesDisabledColor() {
        // ha-control-button: `--control-button-background-color: var(--disabled-color)` at 0.2. HA's dark theme's
        // `--disabled-color` is #464646 (its light one's #bdbdbd): HA's ⋮ badge on the dark card is ~rgb(27,27,27).
        val raw = raw("heading").put("heading", "Kitchen").put("badges", JSONArray().put(JSONObject().put("type", "button").put("icon", "mdi:dots-vertical").put("label", "More")))
        val dark = ThemeResolver.resolve(ThemeCatalog(), true)
        assertTrue("the dark theme", dark.dark)
        val heading = HeadingCardView(ctx(), LovelaceParser.parseCard(raw)).also { lay(it, 600) }
        val pill = all(heading).filterIsInstance<android.widget.LinearLayout>().single { it.contentDescription == "More" }
        val fill = (pill.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        assertEquals(dev.glassworks.engine.vitro.ui.CardSurface.withAlpha(0xFF464646.toInt(), 0.2f), fill)
    }

    @Test fun aButtonBadgesCornersFollowTheThemesHeadingBadgeRadius() {
        val squared = ctx(mapOf("ha-heading-badge-border-radius" to "4px"))
        val raw = raw("heading").put("heading", "Kitchen").put("badges", JSONArray().put(JSONObject().put("type", "button").put("text", "Go")))
        val heading = HeadingCardView(squared, LovelaceParser.parseCard(raw)).also { lay(it, 600) }
        val pill = all(heading).filterIsInstance<android.widget.LinearLayout>().single { it.contentDescription == "Go" }
        assertEquals("--ha-heading-badge-border-radius", 4f, (pill.background as android.graphics.drawable.GradientDrawable).cornerRadius, 0.01f)
    }

    @Test fun emptyStateDrawsAllButtonVariantsAndOutlinedAppearance() {
        // #3387: ha-button's four appearances (accent, filled, outlined, plain) across all five variants (brand,
        // neutral, success, warning, danger), in both light and dark modes.
        val expected = listOf(
            // (appearance, variant, lightBg, darkBg, lightFg, darkFg, lightBorder, darkBorder)
            listOf("accent", "brand", 0xFF009AC7, 0xFF009AC7, 0xFFFFFFFF, 0xFFFFFFFF, 0x00000000, 0x00000000),
            listOf("accent", "neutral", 0xFF5E5E5E, 0xFF989898, 0xFFFFFFFF, 0xFFFFFFFF, 0x00000000, 0x00000000),
            listOf("accent", "success", 0xFF00883C, 0xFF036730, 0xFFFFFFFF, 0xFFFFFFFF, 0x00000000, 0x00000000),
            listOf("accent", "warning", 0xFFFF9342, 0xFF9D3800, 0xFFFFFFFF, 0xFFFFFFFF, 0x00000000, 0x00000000),
            listOf("accent", "danger", 0xFFDC3146, 0xFFB30532, 0xFFFFFFFF, 0xFFFFFFFF, 0x00000000, 0x00000000),
            listOf("filled", "brand", 0xFFDFF3FC, 0xFF002E3E, 0xFF009AC7, 0xFF37C8FD, 0x00000000, 0x00000000),
            listOf("filled", "neutral", 0xFFE6E6E6, 0xFF202020, 0xFF5E5E5E, 0xFF989898, 0x00000000, 0x00000000),
            listOf("filled", "success", 0xFFC2F2C1, 0xFF052310, 0xFF036730, 0xFF00AC49, 0x00000000, 0x00000000),
            listOf("filled", "warning", 0xFFFFE0C8, 0xFF3B0F00, 0xFF9D3800, 0xFFF36D00, 0x00000000, 0x00000000),
            listOf("filled", "danger", 0xFFFFDEDC, 0xFF3E0913, 0xFFB30532, 0xFFF3676C, 0x00000000, 0x00000000),
            listOf("outlined", "brand", 0x00000000, 0x00000000, 0xFF18BCF2, 0xFF7BD4FB, 0xFF009AC7, 0xFF009AC7),
            listOf("outlined", "neutral", 0x00000000, 0x00000000, 0xFF7A7A7A, 0xFFB1B1B1, 0xFF5E5E5E, 0xFFB1B1B1),
            listOf("outlined", "success", 0x00000000, 0x00000000, 0xFF00883C, 0xFF5DC36F, 0xFF036730, 0xFF036730),
            listOf("outlined", "warning", 0x00000000, 0x00000000, 0xFFC94E00, 0xFFFF9342, 0xFF9D3800, 0xFFC94E00),
            listOf("outlined", "danger", 0x00000000, 0x00000000, 0xFFDC3146, 0xFFFD8F90, 0xFFB30532, 0xFFDC3146),
            listOf("plain", "brand", 0x00000000, 0x00000000, 0xFF009AC7, 0xFF37C8FD, 0x00000000, 0x00000000),
            listOf("plain", "neutral", 0x00000000, 0x00000000, 0xFF5E5E5E, 0xFF989898, 0x00000000, 0x00000000),
            listOf("plain", "success", 0x00000000, 0x00000000, 0xFF036730, 0xFF00AC49, 0x00000000, 0x00000000),
            listOf("plain", "warning", 0x00000000, 0x00000000, 0xFF9D3800, 0xFFF36D00, 0x00000000, 0x00000000),
            listOf("plain", "danger", 0x00000000, 0x00000000, 0xFFB30532, 0xFFF3676C, 0x00000000, 0x00000000),
        )
        for (dark in listOf(false, true)) {
            val c = testContext(activity, store, theme = ThemeResolver.resolve(ThemeCatalog(), dark))
            val btns = JSONArray()
            for (row in expected) {
                btns.put(JSONObject().put("text", "${row[0]}-${row[1]}").put("icon", "mdi:check")
                    .put("appearance", row[0]).put("variant", row[1]))
            }
            val cfg = LovelaceParser.parseCard(raw("empty-state").put("buttons", btns))
            assertNull("all appearances & variants route natively", dev.glassworks.engine.vitro.compat.WebFallback.cardReason(cfg))
            val card = EmptyStateCardView(c, cfg).also { lay(it, 600) }
            val built = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>()
            assertEquals(expected.size, built.size)
            for ((i, row) in expected.withIndex()) {
                val tag = "${row[0]}/${row[1]} (dark=$dark)"
                val btn = built[i]
                val bg = (btn.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
                val label = all(btn).filterIsInstance<TextView>().single()
                val icon = all(btn).filterIsInstance<MdiIconView>().single()
                val wantBg = (row[if (dark) 3 else 2] as Number).toInt()
                val wantFg = (row[if (dark) 5 else 4] as Number).toInt()
                val wantBorder = (row[if (dark) 7 else 6] as Number).toInt()
                assertEquals("bg $tag", wantBg, bg)
                assertEquals("fg $tag", wantFg, label.currentTextColor)
                assertEquals("icon $tag", wantFg, icon.tintColor)
                assertEquals("border $tag", wantBorder, btn.borderColor)
            }
            // Disabled state for all four appearances: accent, filled, outlined, plain.
            val disabledQuiet = c.theme.color("ha-color-on-disabled-quiet")
            val disabledCases = listOf(
                Triple("accent", dev.glassworks.engine.vitro.cards.HaButton(c, accent = true),
                    Triple(c.theme.color("ha-color-fill-disabled-loud-resting"), c.theme.color("ha-color-on-disabled-loud"), 0)),
                Triple("filled", dev.glassworks.engine.vitro.cards.HaButton(c, accent = false, filled = true),
                    Triple(c.theme.color("ha-color-fill-disabled-normal-resting"), c.theme.color("ha-color-on-disabled-normal"), 0)),
                Triple("outlined", dev.glassworks.engine.vitro.cards.HaButton(c, accent = false, outlined = true),
                    Triple(0, disabledQuiet, disabledQuiet)),
                Triple("plain", dev.glassworks.engine.vitro.cards.HaButton(c, accent = false),
                    Triple(0, disabledQuiet, 0)),
            )
            for ((name, btn, want) in disabledCases) {
                btn.setLabel("Off")
                btn.setState(enabled = false, loading = false)
                val bg = (btn.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
                assertFalse("disabled $name isEnabled (dark=$dark)", btn.isEnabled)
                assertEquals("disabled $name alpha (dark=$dark)", dev.glassworks.engine.vitro.cards.HaButton.DISABLED_OPACITY, btn.alpha, 0.001f)
                assertEquals("disabled $name bg (dark=$dark)", want.first, bg)
                assertEquals("disabled $name fg (dark=$dark)", want.second, all(btn).filterIsInstance<TextView>().single().currentTextColor)
                assertEquals("disabled $name border (dark=$dark)", want.third, btn.borderColor)
            }
            // Loading state keeps variant colors, disables clicks, hides label/icon and shows the spinner.
            val loadingBtn = dev.glassworks.engine.vitro.cards.HaButton(
                c, accent = false, outlined = true, variant = dev.glassworks.engine.vitro.cards.HaButton.Variant.SUCCESS,
            ).apply { setLabel("Save"); setStartIcon("mdi:check"); setState(enabled = true, loading = true) }
            assertFalse("loading isEnabled (dark=$dark)", loadingBtn.isEnabled)
            assertEquals("loading label hidden (dark=$dark)", View.INVISIBLE, all(loadingBtn).filterIsInstance<TextView>().single().visibility)
            assertEquals("loading icon hidden (dark=$dark)", View.INVISIBLE, all(loadingBtn).filterIsInstance<MdiIconView>().single().visibility)
            val spinner = all(loadingBtn).filterIsInstance<dev.glassworks.engine.vitro.cards.HaSpinner>().single()
            assertEquals("loading spinner visible (dark=$dark)", View.VISIBLE, spinner.visibility)
            assertEquals("loading spinner color (dark=$dark)", c.theme.color("ha-color-on-success-quiet"), spinner.color)
            assertEquals("loading border kept (dark=$dark)", c.theme.color("ha-color-border-success-loud"), loadingBtn.borderColor)
        }
        // Unknown appearance or variant still falls back to HA's frontend.
        for (bad in listOf(
            JSONObject().put("text", "Bad").put("appearance", "ghost"),
            JSONObject().put("text", "Bad").put("variant", "bogus"),
        )) {
            val cfg = LovelaceParser.parseCard(raw("empty-state").put("buttons", JSONArray().put(bad)))
            assertTrue("unsupported $bad falls back", dev.glassworks.engine.vitro.compat.WebFallback.cardReason(cfg) != null)
        }
    }

    @Test fun emptyStateResolvesAllHaIconColorNamesAndVariables() {
        // #3387: HA's computeCssColor accepts all 25 THEME_COLORS + 3 YAML_ONLY_THEMES_COLORS + var(--<name>-color).
        for (dark in listOf(false, true)) {
            val theme = ThemeResolver.resolve(ThemeCatalog(), dark)
            val c = testContext(activity, store, theme = theme)
            val cases = listOf(
                "light-grey" to 0xFFBDBDBD.toInt(),
                "dark-grey" to 0xFF606060.toInt(),
                "primary-text" to theme.primaryTextColor,
                "secondary-text" to theme.secondaryTextColor,
                "disabled" to if (dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt(),
                "var(--red-color)" to 0xFFF44336.toInt(),
                "var(--light-grey-color)" to 0xFFBDBDBD.toInt(),
                "var(--primary-text-color)" to theme.primaryTextColor,
                "" to theme.secondaryTextColor,
            )
            for ((spec, want) in cases) {
                val cfg = LovelaceParser.parseCard(raw("empty-state").put("icon", "mdi:home").put("icon_color", spec))
                assertNull("icon_color='$spec' routes natively", dev.glassworks.engine.vitro.compat.WebFallback.cardReason(cfg))
                val card = EmptyStateCardView(c, cfg).also { lay(it, 600) }
                val icon = all(card).filterIsInstance<MdiIconView>().single()
                assertEquals("icon_color='$spec' (dark=$dark)", want, icon.tintColor)
            }
        }
        val bad = LovelaceParser.parseCard(raw("empty-state").put("icon", "mdi:home").put("icon_color", "oklch(60% 0.2 30)"))
        assertTrue("unsupported CSS color falls back", dev.glassworks.engine.vitro.compat.WebFallback.cardReason(bad) != null)
    }

    @Test fun aRenderQueuedBeforeTheUpdatesGateClosesCannotChangeTheTile() {
        val gate = dev.glassworks.engine.vitro.ui.CardGate(null, shown = true)
        val base = ctx()
        val kind = AdminCountCardView.Kind.UPDATES
        val card = AdminCountCardView(VitroCardContext(base.session, base.scope.withGate(gate)), LovelaceParser.parseCard(raw(kind.type)), kind)
        lay(card)
        counts().single().second(JSONObject().put("result", 7))
        gate.hide()
        ShadowLooper.idleMainLooper()
        assertTrue(counts().isEmpty())
        assertEquals(listOf("Updates", "Up to date"), lines(card))
        gate.show()
        assertEquals(1, counts().size)
    }
}
