/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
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
        // Each tile asks HA while attached, once the user is known to be an administrator ([askHa]).
        render()
        // HA's registries arrive after the dashboard: the card shows or hides again, and asks HA then. The user itself
        // ([VitroCardContext.watchToken], while attached) may arrive later still.
        observe(EntityStore.DISPLAY_KEY) { render(); askHa() }
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        if (!vertical) return
        // ha-tile-container centers the icon before snapping. LinearLayout floors a half pixel,
        // but rounding the track first also loses the fraction in a 497.8 CSS px section.
        val dp = ctx.dp
        val track = (layoutParams as? HaGridLayout.LayoutParams)?.exactWidthCss?.times(dp)
            ?.takeIf { kotlin.math.abs(it - width) < 1f } ?: width.toFloat()
        val inner = row.width - row.paddingLeft - row.paddingRight + (track - width)
        val x = row.paddingLeft + GeckoSnap.centeredTop(0, GeckoSnap.au(inner, dp), iconFrame.width, dp)
        iconFrame.offsetLeftAndRight(x - iconFrame.left)

        if (secondary.visibility != VISIBLE || primary.visibility != VISIBLE) return
        if (secondary is GeckoCutText && secondary.lineBoxShiftPx != 0) return
        // Center the whole column, including the 36 px icon and 10 px gap. The count starts
        // after the exact 22.4 px title line, before rounding either line to a view height.
        val info = secondary.parent as View
        val box = GeckoSnap.au((row.height - row.paddingTop - row.paddingBottom).toFloat(), dp)
        val above = GeckoSnap.au(46f * dp, dp) + GeckoSnap.lineAu(primary.paint, dp)
        val countLine = GeckoSnap.au(1.2f * secondary.textSize, dp)
        val start = (row.paddingTop - info.top) * GeckoSnap.perPx(dp)
        secondary.baselineAt(GeckoSnap.centeredBaseline(start + above, box - above, countLine, secondary.paint, dp))
    }

    /** What [askHa] started, ended on detach; null while the card asks HA nothing. */
    private var asking: List<() -> Unit>? = null

    /** Follows the signed-in user while attached ([VitroCardContext.watchToken]: `auth/current_user` answered). */
    private var userWatch: (() -> Unit)? = null

    /** The updates count's current subscription, which alone may change the count; null while there's none. */
    private var updatesSub: Any? = null

    /**
     * Ends what [askHa] started: the card detached or failed, or its user is no longer an administrator. The updates
     * count goes with its subscription: shown again (a re-attach, an administrator back), the tile has none until the
     * new subscription's first render, never the old number.
     */
    private fun stopAsking() {
        asking?.forEach { runCatching { it() } }
        asking = null
        if (kind == Kind.UPDATES && updatesSub != null) {
            updatesSub = null
            count = null
            render()
        }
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
            // HA's card counts every `update` entity in `hass.states`: Vitro has HA count them ([UPDATE_COUNT_TEMPLATE]),
            // one template over the domain, so no entity is followed on its own and no install is too large for it.
            // Core's `render_template` needs no administrator; the tile asks only for one because HA's card is an
            // administrator's (anyone else's is hidden). Held across connections (subscribeWs): a reconnect asks again
            // and its first render replaces the count. HA renders the first count at once and then at most about once
            // a second, its last render the settled one; each render shows as it lands. With `report_errors` a render
            // error is an `{"error", "level"}` event (without it core only logs one): that, or HA turning the
            // subscription down, is no count, shown as HA's card shows one it doesn't have (`_updateCount ?? 0`), never
            // the last number. Only this subscription's answers count ([updatesSub]): one queued before it was let go
            // is dropped.
            Kind.UPDATES -> {
                val mine = Any()
                updatesSub = mine
                listOf(
                    ctx.subscribeWs(JSONObject().put("type", "render_template").put("template", UPDATE_COUNT_TEMPLATE).put("report_errors", true),
                        { ev -> val n = countOf(ev.opt("result")); ctx.main.post { if (updatesSub === mine) { count = n; render() } } },
                        { ctx.main.post { if (updatesSub === mine) { count = null; render() } } }),
                )
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // A failed card is HA's error card: it asks HA nothing.
        if (failure != null) return
        // `auth/current_user` may answer after the card is built: it shows (or hides) and asks HA (or stops) then.
        userWatch = ctx.watchToken { ctx.main.post { if (isAttachedToWindow) { render(); askHa() } } }
        // The user may have changed while detached: show or hide again, and ask HA again (a fresh count).
        render()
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

    /** A render's count: HA parses a plain number into one (a result read as text is one too); anything else is none. */
    private fun countOf(result: Any?): Int? = when (result) {
        is Number -> result.toInt()
        is String -> result.trim().toIntOrNull()
        else -> null
    }

    companion object {
        /**
         * The updates count, rendered by HA, as hui-updates-card counts it (frontend 20261125.1, hui-updates-card.ts:56-66:
         * `filterUpdateEntities(states).filter((entity) => updateCanInstall(entity, false)).length`):
         * - `filterUpdateEntities` (data/update.ts:120-128) keeps the `update` domain and only sorts it;
         * - `updateCanInstall(entity, false)` (data/update.ts:56-61) is `updateAvailable(entity, false)`, which is
         *   `state === "on"` alone (:49-54: a skipped version counts only with showSkipped, false here; core turns a
         *   skipped update's state off, and `in_progress` isn't read: an installing update stays on and counts);
         * - and `supportsFeature(entity, UpdateEntityFeature.INSTALL)`, `(supported_features & 1) !== 0`
         *   (common/entity/supports-feature.ts:8-13; INSTALL = 1, data/update.ts:21): a missing value is 0.
         * Over `states.update`, a domain listener HA rate-limits to about one render a second: no entity list to follow.
         */
        const val UPDATE_COUNT_TEMPLATE = "{{ states.update | selectattr('state', 'eq', 'on') | map(attribute='attributes.supported_features', default=0) " +
            "| map('int', 0) | map('bitwise_and', 1) | select | list | count }}"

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
