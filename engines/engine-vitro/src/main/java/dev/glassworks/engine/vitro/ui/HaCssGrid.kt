/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.model.text
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The parts of CSS Grid (Level 1) that HA's grids use, for `auto` rows and items that hold only their own height: the
 * sparse auto-placement of items with an auto position (§8.5, `grid-auto-flow: row`), and the track sizing of `auto`
 * rows in a grid whose height is its content (§11.5, then §11.6's maximize step with indefinite free space).
 */
object HaCssGrid {
    /** An item [span] rows tall from [row], whose content is [height] px, [exact] px before it was rounded ([ExactHeight]). */
    data class Item(val row: Int, val span: Int, val height: Int, val exact: Double = height.toDouble())

    /**
     * Each item's (row, column), for items given as (columns, rows) spans: the placement cursor starts at the first
     * cell; an item goes to the first column from the cursor where its area overlaps no placed item, else the cursor
     * moves to the next row's first column. The cursor then moves past the item, so no later item goes before it.
     * [dense] (`grid-auto-flow: row dense`): the cursor starts at the first cell again for each item, which fills the
     * holes the ones before it left.
     */
    fun place(columns: Int, spans: List<Pair<Int, Int>>, dense: Boolean = false): List<Pair<Int, Int>> {
        val taken = ArrayList<BooleanArray>()
        fun free(r: Int, c: Int, cs: Int, rs: Int): Boolean {
            for (rr in r until r + rs) {
                val row = taken.getOrNull(rr) ?: continue
                for (cc in c until c + cs) if (row[cc]) return false
            }
            return true
        }
        var cr = 0
        var cc = 0
        return spans.map { (rawCs, rawRs) ->
            val cs = rawCs.coerceIn(1, columns)
            val rs = rawRs.coerceAtLeast(1)
            if (dense) {
                cr = 0
                cc = 0
            }
            while (true) {
                while (cc + cs <= columns && !free(cr, cc, cs, rs)) cc++
                if (cc + cs <= columns) break
                cr++
                cc = 0
            }
            while (taken.size < cr + rs) taken += BooleanArray(columns)
            for (rr in cr until cr + rs) for (c in cc until cc + cs) taken[rr][c] = true
            (cr to cc).also { cc += cs }
        }
    }

    /**
     * The heights of [count] `auto` rows with [gap] px between them, for [items] whose minimum and maximum content
     * contributions are both their height (a block's are). Items one row tall size their row (its base size and growth
     * limit). Then, by span, the items that span several rows add what they lack: to the base sizes first, equally among
     * the rows still under their growth limit (a row nothing sizes has none), then past those limits, equally; then to
     * the growth limits, equally among the rows that have none yet. Every row such an item spans has a limit from then
     * on, its base size where nothing was lacking: a taller item beside it grows the rows still without one. A row
     * nothing sized is its base size; every row ends at its growth limit, since the grid's height is its content.
     */
    fun rows(count: Int, items: List<Item>, gap: Int): IntArray = rows(count, items, gap.toDouble())

    fun rows(count: Int, items: List<Item>, gap: Double): IntArray = rowsExact(count, items, gap, exact = false).let { r -> IntArray(count) { r[it].roundToInt() } }

    /** [rows] before rounding, from the items' [Item.exact] heights ([exact]) or their whole ones. */
    fun rowsExact(count: Int, items: List<Item>, gap: Int, exact: Boolean = true): DoubleArray = rowsExact(count, items, gap.toDouble(), exact)

    /**
     * [rows] before rounding, with fractional [gap] px kept unrounded until edges are placed (#4767). [fixed] gives the rows
     * with a height of their own (`40px`), NaN for an `auto` one; null is `auto` for all. Such a row never grows: what a card
     * across it lacks goes to the `auto` rows it spans.
     */
    fun rowsExact(count: Int, items: List<Item>, gap: Double, exact: Boolean = true, fixed: DoubleArray? = null): DoubleArray {
        val inf = Double.POSITIVE_INFINITY
        fun auto(row: Int) = fixed == null || fixed[row].isNaN()
        val base = DoubleArray(count) { r -> fixed?.get(r)?.takeUnless(Double::isNaN) ?: 0.0 }
        val limit = DoubleArray(count) { r -> if (auto(r)) inf else base[r] }
        for (item in items) if (item.span == 1 && item.row < count && auto(item.row)) {
            val h = if (exact) item.exact else item.height.toDouble()
            base[item.row] = max(base[item.row], h)
            limit[item.row] = if (limit[item.row] == inf) h else max(limit[item.row], h)
        }
        for (r in 0 until count) if (limit[r] < base[r]) limit[r] = base[r]
        val spanning = items.filter { it.span > 1 && it.row + it.span <= count }.groupBy { it.span }.toSortedMap()
        for ((_, group) in spanning) {
            // §11.5.1 for the base sizes: up to each row's growth limit, then past it.
            val planned = DoubleArray(count)
            for (item in group) {
                val tracks = item.row until item.row + item.span
                var space = (if (exact) item.exact else item.height.toDouble()) - tracks.sumOf { t -> base[t] } - gap * (item.span - 1)
                val growing = tracks.filter(::auto)
                if (space <= 0 || growing.isEmpty()) continue
                val inc = DoubleArray(count)
                while (space > 1e-9) {
                    val open = growing.filter { t -> base[t] + inc[t] < limit[t] - 1e-9 }
                    if (open.isEmpty()) break
                    val share = space / open.size
                    for (t in open) {
                        val add = min(share, limit[t] - base[t] - inc[t])
                        inc[t] += add
                        space -= add
                    }
                }
                if (space > 1e-9) for (t in growing) inc[t] += space / growing.size
                for (t in growing) planned[t] = max(planned[t], inc[t])
            }
            for (r in 0 until count) {
                base[r] += planned[r]
                if (limit[r] < base[r]) limit[r] = base[r]
            }
            // The growth limits: a row with none yet takes the share; past that, every `auto` row spanned.
            val plannedLimit = DoubleArray(count)
            val spanned = BooleanArray(count)
            for (item in group) {
                val tracks = item.row until item.row + item.span
                for (t in tracks) spanned[t] = true
                fun affected(t: Int) = if (limit[t] == inf) base[t] else limit[t]
                val space = (if (exact) item.exact else item.height.toDouble()) - tracks.sumOf { t -> affected(t) } - gap * (item.span - 1)
                if (space <= 0) continue
                val open = tracks.filter { t -> limit[t] == inf }.ifEmpty { tracks.filter(::auto) }
                for (t in open) plannedLimit[t] = max(plannedLimit[t], space / open.size)
            }
            for (r in 0 until count) {
                if (limit[r] == inf) {
                    // §11.5.1, step 3: with nothing planned too, the limit is the base size.
                    if (spanned[r]) limit[r] = base[r] + plannedLimit[r]
                } else {
                    limit[r] += plannedLimit[r]
                }
            }
        }
        return DoubleArray(count) { r -> if (limit[r] == inf) base[r] else limit[r] }
    }
}

/**
 * The size of a card in a grid section, as HA computes it (`hui-card.getGridOptions()`): the card's own
 * `grid_options` (or the old `layout_options`) over the defaults its type reports. [columns] is in 12ths of a
 * section column, null for `"full"`; [rows] is the grid rows the card spans, or null for `auto`. [rowSize] is HA's
 * `--row-size`, which a fixed-rows slot's height follows (`rowSize * (row height + gap) - gap`): [rows] itself, or a
 * fraction a card may answer (Bubble Card's separator is 0.8 rows, its horizontal buttons stack 1.3), where the slot
 * spans one row (`grid-row: span 1.3` isn't valid CSS, so the browser spans one) and is that much of a row tall.
 */
data class HaGridSize(val columns: Int?, val rows: Int?, val rowSize: Double? = rows?.toDouble()) {
    /** What a card spec's grid size reads: [minimums]' and [defaults]' parameters, and this class's helpers. */
    internal class GridProbe(val card: CardConfig, val state: dev.glassworks.engine.vitro.data.EntityState?, val haConfig: org.json.JSONObject? = null, val missing: Boolean = false) {
        val raw: org.json.JSONObject = card.raw
        fun tileFeatureLayout(raw: org.json.JSONObject): Pair<Boolean, Int> = HaGridSize.tileFeatureLayout(raw)
        fun featureRows(raw: org.json.JSONObject): Int = HaGridSize.featureRows(raw)
        fun buttonHasIconAndText(raw: org.json.JSONObject): Boolean = HaGridSize.buttonHasIconAndText(raw)
        fun mushroomGrid(type: String, raw: org.json.JSONObject, s: dev.glassworks.engine.vitro.data.EntityState?): Triple<Int, Int, Int> =
            HaGridSize.mushroomGrid(type, raw, s, missing)
    }

    companion object {
        /** The keys of HA's `LovelaceGridOptions`: what a card's `getGridOptions()` and a config's `grid_options` hold. */
        internal val GRID_KEYS = listOf("columns", "rows", "min_columns", "max_columns", "min_rows", "max_rows")

        /**
         * hui-error-card's `getGridOptions()`: what a card whose config its own `setConfig` refused (HA's
         * createCardElement shows the error card in its place) answers in a sections grid.
         */
        internal fun errorCardOptions(): org.json.JSONObject =
            org.json.JSONObject().put("columns", 6).put("rows", 1).put("min_columns", 6).put("min_rows", 1)

        /**
         * [state] is the card's entity's (when it has one): some cards' rows depend on what it supports. [element] is
         * what the card itself answered to `getGridOptions()` in its island (hui-card's `getElementGridOptions`,
         * [dev.glassworks.engine.vitro.compat.IslandCardSizes.gridOptions]): it replaces the type's defaults Vitro
         * ports, as HA asks the card. Null (a card Vitro draws, or an island that hasn't said yet): the ports.
         * [haConfig]: whose release the defaults are of, unknown the newest. What lays a card out has to give it.
         * [missing]: Home Assistant has no such entity, unlike one whose [state] just isn't here yet.
         */
        fun of(
            card: CardConfig,
            state: dev.glassworks.engine.vitro.data.EntityState? = null,
            element: org.json.JSONObject? = dev.glassworks.engine.vitro.compat.IslandCardSizes.gridOptions(card.raw),
            haConfig: org.json.JSONObject? = null,
            missing: Boolean = false,
        ): HaGridSize {
            val raw = card.raw
            // hui-card.getGridOptions: the card type's options ({columns, rows, min_columns, min_rows}), overridden key by
            // key by the config's: `grid_options`, else the old `layout_options` migrated (columns and their bounds x 3).
            val merged = HashMap<String, Any?>()
            if (element != null) {
                // computeCardGridSize's defaults for what the card leaves out: 12 columns, "auto" rows.
                for (k in GRID_KEYS) if (element.has(k) && !element.isNull(k)) merged[k] = element.opt(k)
                if (merged["columns"] == null) merged["columns"] = 12
                if (merged["rows"] == null) merged["rows"] = "auto"
            } else {
                val default = defaults(card, state, haConfig, missing)
                val typeMin = minimums(card, state, missing)
                merged["columns"] = default.columns ?: "full"
                merged["rows"] = default.rowSize ?: "auto"
                typeMin.columns?.let { merged["min_columns"] = it }
                typeMin.rows?.let { merged["min_rows"] = it }
                val typeMax = maximums(card, state)
                typeMax.columns?.let { merged["max_columns"] = it }
                typeMax.rows?.let { merged["max_rows"] = it }
            }
            val g = raw.optJSONObject("grid_options")
            val legacy = raw.optJSONObject("layout_options")
            if (g != null) {
                for (k in GRID_KEYS) if (g.has(k)) merged[k] = g.opt(k)
            } else if (legacy != null) {
                fun times3(v: Any?): Any? = (v as? Number)?.let { it.toDouble() * 3 } ?: v
                if (legacy.has("grid_columns")) merged["columns"] = times3(legacy.opt("grid_columns"))
                if (legacy.has("grid_max_columns")) merged["max_columns"] = times3(legacy.opt("grid_max_columns"))
                if (legacy.has("grid_min_columns")) merged["min_columns"] = times3(legacy.opt("grid_min_columns"))
                if (legacy.has("grid_rows")) merged["rows"] = legacy.opt("grid_rows")
                if (legacy.has("grid_max_rows")) merged["max_rows"] = legacy.opt("grid_max_rows")
                if (legacy.has("grid_min_rows")) merged["min_rows"] = legacy.opt("grid_min_rows")
            }
            fun bound(k: String): Int? = (merged[k] as? Number)?.toInt()
            // `options.columns ?? 12`: an empty `columns:` is 12 of them, as an empty `rows:` is "auto".
            val cols: Any? = merged["columns"].takeUnless { it == org.json.JSONObject.NULL } ?: 12
            val rows: Any? = merged["rows"]
            // conditionalClamp: each bound only when it's set.
            val minCols = bound("min_columns")
            val maxCols = bound("max_columns")
            val minRows = bound("min_rows")
            val maxRows = bound("max_rows")
            val c = when (cols) {
                is Number -> cols.toInt().let { v -> v.coerceAtLeast(minCols ?: 1).let { maxCols?.let { m -> minOf(it, m) } ?: it } }.coerceIn(1, 48)
                else -> null
            }
            val exact = (rows as? Number)?.toDouble()?.takeIf { it.isFinite() }
            if (exact != null && exact != Math.floor(exact)) {
                // A fraction of a row (Bubble Card's 0.8 and 1.3): HA's conditionalClamp, each bound only when it's set.
                var size: Double = exact
                minRows?.let { size = maxOf(size, it.toDouble()) }
                maxRows?.let { size = minOf(size, it.toDouble()) }
                if (size <= 0) return HaGridSize(c, null)
                if (size == Math.floor(size)) return HaGridSize(c, size.toInt())
                return HaGridSize(c, 1, size)
            }
            val r = when (rows) {
                is Number -> rows.toInt().let { v -> v.coerceAtLeast(minRows ?: 1).let { maxRows?.let { m -> minOf(it, m) } ?: it } }
                else -> null
            }
            // No rows at all (a Mushroom template card with no icon, picture, primary, secondary or feature: it renders
            // only its `ha-card`, and `getGridOptions` answers `rows: 0` and no `min_rows`): hui-grid-section's
            // `.fit-rows` height is `0 * (row + gap) - gap`, which CSS clamps to 0, and `grid-row: span 0` isn't valid,
            // so the card spans one auto row: a 0 px cell between two gaps, with the card's two borders drawn over it
            // ([HaGridLayout]). HA's computeCardGridSize clamps only to the bounds the card gives.
            if ((rows as? Number)?.toDouble() == 0.0 && minRows == null) return HaGridSize(c, 1, 0.0)
            return HaGridSize(c, r?.takeIf { it > 0 })
        }

        /**
         * hui-tile-card's `_featurePosition` and `computeCardFeatureRows`: whether the features sit inline (never on a
         * vertical tile, and only with at least one feature), and how many rows the ones below take: one per feature at the
         * bottom, else `ceil(below / min(below, 2))` for the features after the inline one.
         */
        internal fun tileFeatureLayout(raw: org.json.JSONObject, vertical: Boolean = raw.optBoolean("vertical")): Pair<Boolean, Int> {
            val features = raw.optJSONArray("features")?.length() ?: 0
            val inline = features > 0 && !vertical && raw.text("features_position") == "inline"
            if (!inline) return false to features
            val below = features - 1
            val columns = minOf(below, 2).coerceAtLeast(1)
            return true to (below + columns - 1) / columns
        }

        /** A state-control card's rows for its `features`: `Math.ceil(features.length * 2 / 3)`. */
        private fun featureRows(raw: org.json.JSONObject): Int = ((raw.optJSONArray("features")?.length() ?: 0) * 2 + 2) / 3

        /** Mushroom 5.3.0's cards that extend `MushroomBaseCard` and keep its `getGridOptions`. */
        internal val MUSHROOM_BASE_CARDS = setOf(
            "custom:mushroom-entity-card", "custom:mushroom-light-card", "custom:mushroom-fan-card",
            "custom:mushroom-cover-card", "custom:mushroom-person-card", "custom:mushroom-lock-card",
            "custom:mushroom-media-player-card", "custom:mushroom-climate-card", "custom:mushroom-vacuum-card",
            "custom:mushroom-humidifier-card", "custom:mushroom-number-card", "custom:mushroom-select-card",
            "custom:mushroom-alarm-control-panel-card", "custom:mushroom-update-card",
        )

        /** Mushroom's `isActive` (`ha/data/entity.ts`): what a card with collapsible controls shows its controls for. */
        internal fun mushroomIsActive(s: dev.glassworks.engine.vitro.data.EntityState): Boolean {
            val domain = s.entityId.substringBefore('.')
            if (domain in setOf("button", "input_button", "scene")) return s.state != "unavailable"
            if (s.state in setOf("unavailable", "unknown", "off")) return false
            return when (domain) {
                "cover", "valve" -> s.state !in setOf("closed", "closing")
                "device_tracker", "person" -> s.state != "not_home"
                "media_player" -> s.state != "standby"
                "vacuum" -> s.state !in setOf("idle", "docked", "paused")
                "plant" -> s.state == "problem"
                else -> true
            }
        }

        /**
         * Each Mushroom 5.3.0 card's `hasControls`. The light, cover, climate, vacuum and update cards read their state
         * object, and have none without one ([stateless]: `if (!this._stateObj) return []`); the fan, humidifier, media
         * player and alarm cards read only their config; the lock, number and select cards always have controls, the
         * entity and person cards never. With a state that isn't known yet ([s] null, not [stateless]), the light,
         * cover and climate read as any option on ([mushroomHasControls]).
         */
        internal fun mushroomCardHasControls(type: String, raw: org.json.JSONObject, s: dev.glassworks.engine.vitro.data.EntityState?, stateless: Boolean = false): Boolean = when (type) {
            "custom:mushroom-light-card", "custom:mushroom-cover-card", "custom:mushroom-climate-card" ->
                !stateless && mushroomHasControls(type, raw, s)
            // vacuum-card.ts: `isCommandsControlSupported`, a configured command one of whose buttons the vacuum
            // supports (VACUUM_BUTTONS: on_off TURN_ON 1 or TURN_OFF 2, start_pause START 8192 or PAUSE 4, stop 8,
            // clean_spot 1024, locate 512, return_home 16). With no state yet, any configured command.
            "custom:mushroom-vacuum-card" -> !stateless && raw.optJSONArray("commands").let { cmds ->
                val listed = (0 until (cmds?.length() ?: 0)).map { cmds!!.textAt(it) }
                if (s == null) listed.isNotEmpty() else {
                    val f = (s.attributes["supported_features"] as? Number)?.toInt() ?: 0
                    val masks = mapOf("on_off" to 3, "start_pause" to (8192 or 4), "stop" to 8, "clean_spot" to 1024, "locate" to 512, "return_home" to 16)
                    listed.any { c -> masks[c]?.let { f and it != 0 } == true }
                }
            }
            // update-card.ts: `show_buttons_control` and an entity that supports INSTALL (1).
            "custom:mushroom-update-card" -> !stateless && raw.optBoolean("show_buttons_control") &&
                (s == null || ((s.attributes["supported_features"] as? Number)?.toInt() ?: 0) and 1 != 0)
            // fan-card.ts: any of its three options, whatever the fan supports.
            "custom:mushroom-fan-card" -> raw.optBoolean("show_percentage_control") || raw.optBoolean("show_oscillate_control") ||
                raw.optBoolean("show_direction_control")
            "custom:mushroom-entity-card", "custom:mushroom-person-card" -> false
            else -> mushroomHasControls(type, raw, s)
        }

        /**
         * `MushroomBaseCard.getGridOptions` (Mushroom 5.3.0, `utils/base-card.ts`): (columns, rows, min_columns), with
         * `min_rows` its rows. A row for the icon or info and one for the controls (vertical: one each for the icon, the
         * info and the controls); horizontal is one 12-column row; a card with neither controls nor info is 3 x 1.
         * Collapsible controls count only while the entity is active ([mushroomIsActive]).
         */
        internal fun mushroomGrid(type: String, raw: org.json.JSONObject, s: dev.glassworks.engine.vitro.data.EntityState?, missing: Boolean = false): Triple<Int, Int, Int> {
            fun opt(k: String) = if (raw.has(k) && !raw.isNull(k)) raw.optString(k) else null
            // computeAppearance: `layout ?? (vertical ? "vertical" : "default")`; the infos and icon `||` their defaults.
            val layout = opt("layout") ?: if (raw.optBoolean("vertical", false)) "vertical" else "default"
            val primary = opt("primary_info")?.ifEmpty { null } ?: if (raw.optBoolean("hide_name")) "none" else "name"
            val secondary = opt("secondary_info")?.ifEmpty { null } ?: if (raw.optBoolean("hide_state")) "none" else "state"
            val icon = opt("icon_type")?.ifEmpty { null } ?: if (raw.optBoolean("hide_icon")) "none" else "icon"
            val collapsible = raw.has("collapsible_controls") && raw.optBoolean("collapsible_controls")
            val hasInfo = primary != "none" || secondary != "none"
            val hasIcon = icon != "none"
            val active = s != null && mushroomIsActive(s)
            val controls = mushroomCardHasControls(type, raw, s, stateless = missing) && (!collapsible || active)
            var rows = 0
            var columns = 6
            var minColumns = 4
            when (layout) {
                "vertical" -> {
                    rows += (if (hasIcon) 1 else 0) + (if (hasInfo) 1 else 0) + (if (controls) 1 else 0)
                    minColumns = 2
                }
                "horizontal" -> { rows = 1; columns = 12 }
                "default" -> rows += (if (hasInfo || hasIcon) 1 else 0) + (if (controls) 1 else 0)
            }
            if (!controls && !hasInfo) { columns = 3; rows = 1; minColumns = 2 }
            return Triple(columns, maxOf(rows, 1), minColumns)
        }

        /** The minimum size a card type reports from `getGridOptions()`: entity and sensor 6 x 2, the graphs 6 wide. */
        fun minimums(card: CardConfig, state: dev.glassworks.engine.vitro.data.EntityState? = null, missing: Boolean = false): HaGridSize =
            // A config the card's setConfig refuses is hui-error-card ([HaConfigErrors]): its minimums.
            if (HaConfigErrors.of(card) != null) HaGridSize(6, 1)
            else CardSpecs[card.type]?.gridMinimums?.invoke(GridProbe(card, state, missing = missing)) ?: HaGridSize(null, null)

        /** The most columns and rows a section gives a card, from its `getGridOptions()`. */
        fun maximums(card: CardConfig, state: dev.glassworks.engine.vitro.data.EntityState? = null): HaGridSize =
            if (HaConfigErrors.of(card) != null) HaGridSize(null, null)
            else CardSpecs[card.type]?.gridMaximums?.invoke(GridProbe(card, state)) ?: HaGridSize(null, null)

        /** hui-button-card's getGridOptions: 6 x 2 with an icon and a name or state (its defaults: icon, name), else 3 x 1. */
        private fun buttonHasIconAndText(raw: org.json.JSONObject): Boolean =
            raw.defaultOn("show_icon") && (raw.defaultOn("show_name") || raw.optBoolean("show_state", false))

        /**
         * Whether [card]'s `getGridOptions` can change with its entity: it asks for a control, which it has only while
         * the entity supports it (light, cover, climate, vacuum) or is active (`collapsible_controls`).
         */
        internal fun mushroomFollowsState(card: CardConfig): Boolean = card.type in MUSHROOM_BASE_CARDS && mushroomHasControls(card.type, card.raw) &&
            (card.raw.optBoolean("collapsible_controls") || card.type in setOf("custom:mushroom-light-card", "custom:mushroom-cover-card", "custom:mushroom-climate-card", "custom:mushroom-vacuum-card"))

        /**
         * Whether a Mushroom card draws its row of controls (Mushroom's `hasControls`): an option that is on and that
         * [state]'s entity supports (a brightness control for a light that dims; with no state yet, any option on).
         */
        internal fun mushroomHasControls(type: String, raw: org.json.JSONObject, state: dev.glassworks.engine.vitro.data.EntityState? = null): Boolean = when (type) {
            "custom:mushroom-light-card" -> {
                val modes = (state?.attributes?.get("supported_color_modes") as? List<*>)?.map { it.toString() }
                // `supported_color_modes?.some(…) || false`: an unavailable light has no such attribute, and no control.
                fun any(vararg of: String) = state == null || modes.orEmpty().any { it in of }
                (raw.optBoolean("show_brightness_control") && any("hs", "xy", "rgb", "rgbw", "rgbww", "color_temp", "brightness", "white")) ||
                    (raw.optBoolean("show_color_temp_control") && any("color_temp")) ||
                    (raw.optBoolean("show_color_control") && any("hs", "rgb", "rgbw", "rgbww", "xy"))
            }
            "custom:mushroom-fan-card" -> {
                // FanEntityFeature: SET_SPEED 1, OSCILLATE 2, DIRECTION 4.
                val f = if (state == null) null else (state.attributes["supported_features"] as? Number)?.toInt() ?: 0
                fun has(bit: Int) = f == null || f and bit != 0
                (raw.optBoolean("show_percentage_control") && has(1)) || (raw.optBoolean("show_oscillate_control") && has(2)) ||
                    (raw.optBoolean("show_direction_control") && has(4))
            }
            "custom:mushroom-cover-card" -> {
                // Mushroom 5.3.0's `_controls`: buttons for a cover with OPEN 1, CLOSE 2 or STOP 8, the position slider
                // with SET_POSITION 4, the tilt one with SET_TILT_POSITION 128 (none without supported_features).
                val f = if (state == null) null else (state.attributes["supported_features"] as? Number)?.toInt() ?: 0
                fun has(bits: Int) = f == null || f and bits != 0
                (raw.optBoolean("show_buttons_control") && has(1 or 2 or 8)) || (raw.optBoolean("show_position_control") && has(4)) ||
                    (raw.optBoolean("show_tilt_position_control") && has(128))
            }
            "custom:mushroom-climate-card" -> {
                // A temperature control with a target to show; the hvac_modes the entity has and the card lists.
                val target = state == null || state.attributes["temperature"] != null ||
                    (state.attributes["target_temp_low"] != null && state.attributes["target_temp_high"] != null)
                val listed = (0 until (raw.optJSONArray("hvac_modes")?.length() ?: 0)).map { raw.optJSONArray("hvac_modes")!!.textAt(it) }
                val modes = (state?.attributes?.get("hvac_modes") as? List<*>)?.map { it.toString() }
                (raw.optBoolean("show_temperature_control") && target) || listed.any { state == null || it in modes.orEmpty() }
            }
            "custom:mushroom-humidifier-card" -> raw.optBoolean("show_target_humidity_control")
            "custom:mushroom-vacuum-card" -> (raw.optJSONArray("commands")?.length() ?: 0) > 0
            "custom:mushroom-media-player-card" -> (raw.optJSONArray("media_controls")?.length() ?: 0) > 0 || (raw.optJSONArray("volume_controls")?.length() ?: 0) > 0
            "custom:mushroom-number-card", "custom:mushroom-select-card", "custom:mushroom-lock-card" -> true
            // Mushroom's `hasControls`: `Boolean(config.states?.length)`; without `states` the card has no buttons.
            "custom:mushroom-alarm-control-panel-card" -> (raw.optJSONArray("states")?.length() ?: 0) > 0
            else -> false
        }

        /** What each card type reports from `getGridOptions()` (HA 2026.11, Mushroom 5). */
        fun defaults(card: CardConfig, state: dev.glassworks.engine.vitro.data.EntityState? = null, haConfig: org.json.JSONObject? = null, missing: Boolean = false): HaGridSize {
            // A config the card's setConfig refuses is hui-error-card ([HaConfigErrors]): 6 columns, 1 row.
            if (HaConfigErrors.of(card) != null) return HaGridSize(6, 1)
            return CardSpecs[card.type]?.gridDefaults?.invoke(GridProbe(card, state, haConfig, missing)) ?: HaGridSize(12, null)
        }
    }
}

/** The text at [i], or "" for a missing or JSON null entry (a YAML list item left empty), never the text "null" (#1659). */
private fun JSONArray.textAt(i: Int): String = opt(i).takeUnless { it == null || it == JSONObject.NULL }?.toString() ?: ""
