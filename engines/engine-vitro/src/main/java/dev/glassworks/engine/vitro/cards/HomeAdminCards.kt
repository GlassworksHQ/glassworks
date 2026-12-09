/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONArray
import org.json.JSONObject

/**
 * HA 2026's admin tiles, which its Home dashboard puts first among the summaries: `updates` (`hui-updates-card.ts`),
 * `repairs` (`hui-repairs-card.ts`) and `discovered-devices` (`hui-discovered-devices-card.ts`). Each is a tile of its
 * icon in `--info-color` or `--warning-color`, its title, and how many it counts (or "No …"), which the card follows
 * live. Only an administrator sees one: for anyone else HA's card is `hidden`, and so is Vitro's (no cell, a section
 * of only these hides). With `hide_empty` it hides too while it counts none (`repairs` and `discovered-devices` once
 * their list has arrived). A tap with no `tap_action` opens its page: `/config/updates`, `/config/repairs`, and for
 * discovered devices HA's integrations page, where they're listed (HA opens its add-integration dialog there).
 */
class AdminCountCardView(ctx: VitroCardContext, private val config: CardConfig, private val kind: Kind) :
    HaTileLikeCardView(ctx, config.raw.optBoolean("vertical", false)) {
    /** The three cards: their type, icon, color variable, page and HA's keys. */
    enum class Kind(
        val type: String, val icon: String, val colorVar: String, val defaultColor: String, val page: String,
        val titleKey: String, val countKey: String, val noneKey: String,
    ) {
        UPDATES("updates", "mdi:package-up", "info-color", "#039be5", "/config/updates",
            "ui.card.updates.title", "ui.card.updates.count_updates", "ui.card.updates.no_updates"),
        REPAIRS("repairs", "mdi:wrench", "warning-color", "#ffa600", "/config/repairs",
            "ui.card.repairs.title", "ui.card.repairs.count_issues", "ui.card.repairs.no_issues"),
        DISCOVERED("discovered-devices", "mdi:devices", "info-color", "#039be5", "/config/integrations/dashboard",
            "ui.card.discovered-devices.title", "ui.card.discovered-devices.count_devices", "ui.card.discovered-devices.no_devices"),
    }

    private val raw = config.raw

    /** What the card counts; null until its list has arrived (HA's `secondaryLoading`). */
    private var count: Int? = null

    /** `config_entries/flow/subscribe`'s flows from a discovery source, by flow id ([handleFlows]). */
    private val flows = LinkedHashSet<String>()

    private val admin: Boolean get() = ctx.haUser().optBoolean("is_admin", false)

    init {
        val color = ThemeResolver.parseColor(ctx.theme.vars[kind.colorVar] ?: kind.defaultColor) ?: ThemeResolver.parseColor(kind.defaultColor)!!
        paintIcon(kind.icon, color, withDisc = false)
        // No `tap_action`: the card opens its page (`_handleAction`); a set one runs as usual.
        val tapRaw = raw.optJSONObject("tap_action")
        val tap = if (tapRaw == null) ActionConfig("navigate", navigationPath = kind.page) else ActionConfig.parse(tapRaw, "none")
        val hold = ActionConfig.parse(raw.optJSONObject("hold_action"), "none")
        val doubleTap = ActionConfig.doubleTap(raw)
        if (tap.action != "none" || hold.action != "none" || doubleTap != null) {
            isClickable = true
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
            setGuardedClickListener { ctx.performAction(tap, null) }
            bindHoldAction(hold, null)
            bindDoubleTapAction(doubleTap, null)
            VitroAccess.role(this, A11yRole.BUTTON)
        }
        contentDescription = HaText.ui(kind.titleKey)
        when (kind) {
            Kind.UPDATES -> {
                countUpdates()
                renewing { ctx.store.subscribeAny { changed -> if (changed.any { it.startsWith("update.") }) ctx.main.post { countUpdates() } } }
            }
            // Repairs and discovered devices ask HA while attached, once the user is known to be an administrator
            // ([askHa]).
            Kind.REPAIRS, Kind.DISCOVERED -> Unit
        }
        render()
        // HA's registries arrive after the dashboard: the card shows or hides again, and asks HA then. The user itself
        // ([VitroCardContext.watchToken], while attached) may arrive later still.
        observe(EntityStore.DISPLAY_KEY) { render(); askHa() }
    }

    /** What [askHa] started, ended on detach; null while the card asks HA nothing. */
    private var asking: List<() -> Unit>? = null

    /** Follows the signed-in user while attached ([VitroCardContext.watchToken]: `auth/current_user` answered). */
    private var userWatch: (() -> Unit)? = null

    /** Ends what [askHa] started: the card detached or failed, or its user is no longer an administrator. */
    private fun stopAsking() {
        asking?.forEach { runCatching { it() } }
        asking = null
    }

    /**
     * Only an administrator's card asks HA: HA's discovered-devices card subscribes only then (its controller's
     * `enabled: is_admin`), and `repairs/list_issues` is an administrator's command. Started while the card is
     * attached and the user is an administrator, which may be known only after the card was built (HA's registries and
     * the user arrive after the dashboard). The repairs count is fetched with the subscription, and again on each new
     * connection: `subscribe_events` doesn't replay the issues, as HA's own collection fetches them again on a reconnect.
     */
    private fun askHa() {
        if (!admin) return stopAsking()
        if (asking != null || !isAttachedToWindow) return
        asking = when (kind) {
            Kind.REPAIRS -> {
                fetchRepairs()
                listOf(
                    ctx.subscribeWs(JSONObject().put("type", "subscribe_events").put("event_type", "repairs_issue_registry_updated"),
                        { ctx.main.post { if (asking != null) fetchRepairs() } }, {}),
                    ctx.watchConnection { connected -> if (connected) ctx.main.post { if (asking != null) fetchRepairs() } },
                )
            }
            Kind.DISCOVERED -> listOf(
                ctx.subscribeWs(JSONObject().put("type", "config_entries/flow/subscribe"),
                    { ev -> val items = ev.optJSONArray("items"); ctx.main.post { if (asking != null) handleFlows(items) } }, {}),
            )
            Kind.UPDATES -> {
                followUpdates()
                return
            }
        }
    }

    /** The update entities the card has asked HA for ([followUpdates]). */
    private val followedUpdates = HashSet<String>()

    /**
     * HA's card counts every `update.*` entity in `hass.states`. Vitro asks HA for those of HA's entity registry, each
     * on its own ([VitroCardContext.watchEntity]), never for every entity, as the Mushroom person card does for zones:
     * an administrator's card only (anyone else's is hidden and asks for nothing), again as the registry arrives.
     */
    private fun followUpdates() {
        for (id in HaDisplay.registry.keys) if (id.startsWith("update.") && followedUpdates.add(id)) ctx.watchEntity(id)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // A failed card is HA's error card: it asks HA nothing.
        if (failure != null) return
        // `auth/current_user` may answer after the card is built: it shows (or hides) and asks HA (or stops) then.
        userWatch = ctx.watchToken { ctx.main.post { if (isAttachedToWindow) { render(); askHa() } } }
        // Changes while detached weren't counted, and the user may have changed: count again, or show or hide again.
        if (kind == Kind.UPDATES) countUpdates() else render()
        askHa()
    }

    override fun onDetachedFromWindow() {
        releaseWatches()
        super.onDetachedFromWindow()
    }

    override fun onCardFailed() {
        releaseWatches()
        super.onCardFailed()
    }

    private fun releaseWatches() {
        stopAsking()
        userWatch?.let { runCatching { it() } }
        userWatch = null
    }

    /** `filterUpdateEntities(...).filter(updateCanInstall)`: updates on (`updateAvailable`) that can install (feature 1). */
    private fun countUpdates() {
        count = ctx.store.ordered().count { s ->
            s.entityId.startsWith("update.") && s.state == "on" && ((s.attributes["supported_features"] as? Number)?.toInt() ?: 0) and 1 != 0
        }
        render()
    }

    /** `repairs/list_issues`, the ones not ignored (`subscribeRepairsIssueRegistry`'s list). */
    private fun fetchRepairs() {
        ctx.callWs(JSONObject().put("type", "repairs/list_issues")) { ok, result, _ ->
            val issues = (result as? JSONObject)?.optJSONArray("issues") ?: return@callWs
            if (!ok) return@callWs
            val n = (0 until issues.length()).count { issues.optJSONObject(it)?.optBoolean("ignored", false) == false }
            // A reply that lands after the card stopped asking (detached, failed, no longer an administrator's) is dropped.
            ctx.main.post { if (asking != null && failure == null) { count = n; render() } }
        }
    }

    /**
     * `_handleFlowMessages`: `removed` drops a flow; `added`, or a message of type null (the whole list, which starts
     * over), adds a flow from a discovery source (`DISCOVERY_SOURCES`). An empty batch is none at all.
     */
    private fun handleFlows(messages: JSONArray?) {
        val list = messages ?: JSONArray()
        if (list.length() == 0) {
            flows.clear()
        } else {
            var full = false
            val added = ArrayList<String>()
            for (i in 0 until list.length()) {
                val m = list.optJSONObject(i) ?: continue
                val type = if (m.isNull("type")) null else m.optString("type")
                if (type == "removed") {
                    flows -= m.optString("flow_id")
                } else if (type == null || type == "added") {
                    if (type == null) full = true
                    val flow = m.optJSONObject("flow") ?: continue
                    if (flow.optJSONObject("context")?.optString("source") in DISCOVERY_SOURCES) added += flow.optString("flow_id")
                }
            }
            if (added.isNotEmpty() || full) {
                if (full) flows.clear()
                flows += added
            }
        }
        count = flows.size
        render()
    }

    private fun render() {
        val hidden = !admin || (raw.optBoolean("hide_empty", false) && if (kind == Kind.UPDATES) (count ?: 0) == 0 else count == 0)
        val now = if (hidden) GONE else VISIBLE
        if (visibility != now) {
            visibility = now
            // HA's `card-visibility-changed`: the section (an untitled one of only these tiles) shows or hides with it.
            generateSequence(parent) { it.parent }.filterIsInstance<dev.glassworks.engine.vitro.ui.HaGridLayout>().firstOrNull()
                ?.childVisibilityChanged(snap = true)
        }
        val n = count
        val second = when {
            n == null && kind != Kind.UPDATES -> null
            (n ?: 0) > 0 -> HaText.ui(kind.countKey, "count" to n)
            else -> HaText.ui(kind.noneKey)
        }
        setLines(HaText.ui(kind.titleKey), second)
    }

    companion object {
        /** `DISCOVERY_SOURCES` (data/config_flow.ts). */
        val DISCOVERY_SOURCES = setOf(
            "bluetooth", "dhcp", "discovery", "esphome", "hardware", "hassio", "homekit", "integration_discovery", "mqtt",
            "ssdp", "unignore", "usb", "zeroconf",
        )
    }
}

// `getCardSize`: 1, 2 vertical; `getGridOptions`: 6 columns, a row (two vertical), at least 6 columns (3 vertical) and
// its rows, for each of the three.

internal object UpdatesCardSpec : CardSpec(
    type = "updates",
    build = { AdminCountCardView(ctx, card, AdminCountCardView.Kind.UPDATES) },
    masonry = MasonrySize.Static { if (raw.optBoolean("vertical", false)) 2 else 1 },
    gridDefaults = { HaGridSize(6, if (raw.optBoolean("vertical", false)) 2 else 1) },
    gridMinimums = { if (raw.optBoolean("vertical", false)) HaGridSize(3, 2) else HaGridSize(6, 1) },
    // tileCardStyle: `ha-card { height: 100% }`, which a card pinned with card-mod's `position: fixed` resolves against
    // the viewport (a grid cell already stretches every card).
    fullHeight = true,
)

internal object RepairsCardSpec : CardSpec(
    type = "repairs",
    build = { AdminCountCardView(ctx, card, AdminCountCardView.Kind.REPAIRS) },
    masonry = MasonrySize.Static { if (raw.optBoolean("vertical", false)) 2 else 1 },
    gridDefaults = { HaGridSize(6, if (raw.optBoolean("vertical", false)) 2 else 1) },
    gridMinimums = { if (raw.optBoolean("vertical", false)) HaGridSize(3, 2) else HaGridSize(6, 1) },
    // tileCardStyle: `ha-card { height: 100% }`, which a card pinned with card-mod's `position: fixed` resolves against
    // the viewport (a grid cell already stretches every card).
    fullHeight = true,
)

internal object DiscoveredDevicesCardSpec : CardSpec(
    type = "discovered-devices",
    build = { AdminCountCardView(ctx, card, AdminCountCardView.Kind.DISCOVERED) },
    masonry = MasonrySize.Static { if (raw.optBoolean("vertical", false)) 2 else 1 },
    gridDefaults = { HaGridSize(6, if (raw.optBoolean("vertical", false)) 2 else 1) },
    gridMinimums = { if (raw.optBoolean("vertical", false)) HaGridSize(3, 2) else HaGridSize(6, 1) },
    // tileCardStyle: `ha-card { height: 100% }`, which a card pinned with card-mod's `position: fixed` resolves against
    // the viewport (a grid cell already stretches every card).
    fullHeight = true,
)
