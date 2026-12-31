/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.model.GridPlaces
import dev.glassworks.engine.vitro.model.GridTemplateAreas
import dev.glassworks.engine.vitro.model.LayoutGrids
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssPaint
import dev.glassworks.engine.vitro.theme.CssSheet
import dev.glassworks.engine.vitro.theme.CssSheet.Companion.cssTrim
import dev.glassworks.i18n.Catalog
import org.json.JSONArray
import org.json.JSONObject

private val T = Catalog("vitro")

/**
 * The strict compat rule: a card Vitro draws natively claims a config only when it draws every option and value in it
 * the way Home Assistant (or the custom card) does. Anything else falls back: a custom card to its island
 * ([CardCompat]), a built-in card, or a custom card that holds built-in ones, to HA's frontend ([WebFallback]).
 *
 * What each card supports is data, in `native-options.json` next to this class, so the engine, the site's checker
 * (`site/src/lib/vitroCompat.ts`) and the audit script read one declaration, and this object is the only code that
 * reads it. A card type with no declaration (button-card, which [ButtonCardCompat] checks) isn't checked here.
 *
 * The file holds `defs` (shared specs), `common` (keys every card accepts), `cards` (a spec per card type), and `view`,
 * `section` and `badge`. A spec is one of:
 * - `"any"`: every value is drawn as HA draws it.
 * - `"text"`: a string, number or boolean, never an object or a list.
 * - `"@name"`: the spec `defs.name`.
 * - `{"values": [...]}`: one of these JSON scalars.
 * - `{"pattern": "regex"}`: a string the expression finds a match in.
 * - `{"range": [min, max]}`: a finite number in the range (a null bound is open), or text that is one in plain decimal
 *   notation. `"exclusive": ["min"]` (or `"max"`) leaves that bound out: `{"range": [0, null], "exclusive": ["min"]}`
 *   is any positive number. Use `"numberOnly": true` when HA adds a number without coercing strings.
 *   Use `"integer": true` for whole numbers (a quoted count must also be written as an integer).
 * - `{"entity": ["light", ...]}`: an entity id of one of these domains (`"*"`: any), never one a template completes.
 * - `{"keys": {"key": spec}, "required": ["key"]}`: an object; a key the spec doesn't list isn't drawn, and neither is
 *   an object without a `required` key. A null value counts as absent, except for a key `"notNull": ["key"]` names:
 *   HA reads that one's null as a value of its own (`{default, ...config}` keeps it), so it isn't drawn. `"others": spec` checks every key it doesn't
 *   list instead (a card a container holds, whose own keys its own spec checks), and with `"names": spec` each such key
 *   passes that one itself (the media queries of layout-card's grid); reasons call it `*`.
 * - `{"list": spec}`: a list whose items each pass `spec` (a single value that isn't a list is checked as one item).
 *   With `"array": true` a single value isn't drawn: the card itself expects a list (bar-card's `severity.forEach`).
 * - `{"anyOf": [spec, ...]}`: passes when one of them does.
 * - `{"by": "field", "default": "value", "cases": {"value": spec}}`: an object whose `field` (or `default`, when it
 *   has none) picks the case that checks it; a value with no case isn't drawn. `"own": {"climate": "climate"}` maps an
 *   entity's domain to its row type: a value with no case that names the entity's own (`climate-entity`) is the default.
 * - `{"dataImage": {...}}`: a `data:` image Vitro draws exactly ([DataImages]: a raster within `maxChars`, or an SVG
 *   made only of the `svg` list's elements, attributes and values); any other value is checked by its `otherwise`.
 * - `{"paint": "color"}`: a color of a card's own CSS ([CssPaint]): a CSS color name, hex, `rgb()`, `hsl()`, `hwb()`, or a
 *   `var()` of one. With `"background"` also `none`, with `"border"` a width in px, `solid` and a color, `none` or 0.
 * - `{"sheet": {".selector": {"keys": {"property": spec}}}}`: a text of flat CSS ([CssSheet]) with these selectors alone, each with
 *   these properties and values. With `"controlLine": "jinja"` check all branches together, skipping only standalone
 *   control tags. One thing outside the lists and none of it is drawn.
 * - `{"gap": "why"}`: never drawn exactly, so it always falls back.
 *
 * Any spec object may carry `"why"`, a short reason the checker quotes, and `"note"`, the longer evidence for whoever
 * edits the file, which nothing shows. Reasons go to logcat and the HUD, so they name keys and enum-like values only:
 * never a path, a URL, a template or an entity id (an entity is named by its domain).
 *
 * A key HA never reads is one HA ignores, so Vitro ignores it too: a key of a card's (or the view's) own config that
 * its spec doesn't list passes when `ha-reads.json`, next to the declaration, lists the keys HA's code reads for that
 * card type (or for a view) and doesn't list this one (an `id`, a history graph's `refresh_interval`, an iframe
 * card's `name`). tools/vitro-parity/branches.mjs writes that file from HA's frontend at the harness's pin; a card it
 * doesn't list (a custom card, or one whose config HA hands somewhere the extractor can't follow) has no such keys, and
 * a key HA reads but Vitro doesn't claim still falls back.
 *
 * `ignored` in the declaration lists the other keys nothing reads: nested ones, a custom card's, and those of a card
 * `ha-reads.json` can't list, each with its proof ([IgnoredKeys]).
 */
object NativeOptions {
    private const val RESOURCE = "/dev/glassworks/engine/vitro/compat/native-options.json"
    private const val READS = "/dev/glassworks/engine/vitro/compat/ha-reads.json"

    /** The declaration, read once. */
    internal val schema: JSONObject by lazy {
        val text = NativeOptions::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("$RESOURCE is missing from the engine")
        JSONObject(text)
    }

    /** What HA's code reads from each built-in card's config and a view's (`ha-reads.json`), read once. */
    internal val haReads: JSONObject by lazy {
        val text = NativeOptions::class.java.getResourceAsStream(READS)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("$READS is missing from the engine")
        JSONObject(text)
    }

    private fun keySet(a: JSONArray?): Set<String>? = a?.let { (0 until it.length()).map { i -> it.getString(i) }.toSet() }

    /** The keys HA reads from a [type] card's config, or null when HA's reads aren't known for it. */
    private fun cardReads(type: String): Set<String>? {
        val keys = keySet(haReads.optJSONObject("cards")?.optJSONArray(type)) ?: return null
        // The generated reads still come from December. January's hui-tile-card reads both lines.
        return if (type == "tile") keys + listOf("primary", "secondary") else keys
    }

    private val viewReads: Set<String>? by lazy { keySet(haReads.optJSONArray("view")) }

    private val defs: JSONObject get() = schema.getJSONObject("defs")
    private val common: JSONObject get() = schema.getJSONObject("common")

    /** The cards an entity-filter card may hold that never read the `entities` it gives them (`filterSingleCards`). */
    val filterSingleCards: Set<String> by lazy { keySet(schema.optJSONArray("filterSingleCards")).orEmpty() }

    /**
     * The cards that take a `theme:`: those that call `applyThemesOnElement` themselves (Home Assistant 20260930.5 to 20261125.6), and
     * the ones made of them (`sensor`, `entity-button`, `shopping-list`). On any other card, custom ones included, it does nothing.
     */
    val themedCards: Set<String> by lazy { keySet(schema.optJSONArray("themedCards")).orEmpty() }

    private val autoGridWidthCards: Set<String> by lazy { keySet(schema.optJSONArray("autoGridWidthCards")).orEmpty() }

    /** The card types with a declaration. */
    val declaredTypes: Set<String> get() = schema.getJSONObject("cards").keys().asSequence().toSet()

    /**
     * Why [raw], a `type` card's config, isn't drawn exactly natively, in the config's order: empty when every option
     * and value in it is one the native card draws. Empty for a type with no declaration.
     */
    fun cardReasons(type: String, raw: JSONObject): List<String> {
        val spec = schema.getJSONObject("cards").opt(type) ?: return emptyList()
        val ignored = IgnoredKeys(schema.getJSONObject("ignored"), type, raw)
        val reasons = Walk("`$type`", cardReads(type), ignored).apply { check(raw, spec, "", common) }.reasons
        if (reasons.isEmpty() && type == "custom:layout-card" && raw.text("layout_type") in LayoutGrids.TYPES) {
            val l = raw.opt("layout").takeUnless { it == null || it == JSONObject.NULL || it == false || it == "" || it == 0 } as? JSONObject
                ?: raw.optJSONObject("layout_options")
            autoGridColumnGap(l, raw.optJSONArray("cards"))?.let { (path, def) -> reasons += gapReason(type, path, def) }
        }
        return reasons.toList()
    }

    /** Why [value] doesn't pass `defs.`[def], for tests of a declaration's own parts. */
    internal fun defReasons(def: String, value: Any): List<String> = Walk("it").apply { check(value, "@$def", "", null) }.reasons.toList()

    /** The same reason as a missing schema key when a newer release starts reading it. */
    internal fun unsupportedKey(type: String, key: String): String = Walk("`$type`").apply { fail(key) }.reasons.first()

    /** The same reason as a feature type the declaration doesn't list. */
    internal fun unsupportedFeature(type: String, feature: String): String =
        Walk("`$type`").apply { fail(join("features", shown(feature)), why = defs.getJSONObject("tileFeature").getString("why")) }.reasons.first()

    /** Why [key] of a [type] card isn't drawn, as `defs.`[def] (a `gap`) says it: for a rule the declaration can't express. */
    fun gapReason(type: String, key: String, def: String): String = Walk("`$type`").apply { check("", "@$def", key, null) }.reasons.first()

    /**
     * [raw], a `type` card's config, without the top-level keys HA never reads for that card type (`ha-reads.json`, `ignored`):
     * HA ignores them, so the native card mustn't draw them either (a heading's `title`, a tile's `layout`). A copy, or
     * [raw] itself when it has none or HA's reads aren't known for the type. A card_mod template may read them: it's
     * given the dashboard's own map ([dev.glassworks.engine.vitro.model.CardConfig.source]).
     */
    fun withoutUnread(type: String, raw: JSONObject): JSONObject {
        val read = cardReads(type)
        val ignored = schema.getJSONObject("ignored").getJSONObject("cards").optJSONObject(type)
        if (read == null && ignored == null) return raw
        val unread = raw.keys().asSequence().filter { read != null && it !in read || ignored?.has(it) == true }.toList()
        if (unread.isEmpty()) return raw
        return JSONObject(raw.toString()).apply { unread.forEach { remove(it) } }
    }

    /**
     * Why a view's own config ([raw]: its keys, sections and badges; its cards are checked one by one) isn't drawn
     * exactly natively.
     */
    fun viewReasons(raw: JSONObject): List<String> =
        Walk(VIEW, viewReads).apply {
            check(raw, schema.get("view"), "", null)
            check(raw, schema.get("viewLayout"), "", null)
            if (reasons.isEmpty() && raw.text("type") == "custom:grid-layout") {
                autoGridColumnGap(raw.optJSONObject("layout"), raw.optJSONArray("cards"))?.let { (path, def) -> check("", "@$def", path, null) }
            }
        }.reasons.toList()

    /** What a reason about a view's own config is about. */
    private const val VIEW = "the view"
    private val AREA_REPEAT = Regex("""^repeat\(\s*([1-9]|1[0-9]|2[0-4])\s*,\s*(.+)\)$""", RegexOption.IGNORE_CASE)

    /**
     * Why a layout-card grid of [cards] (a view's own for a null [type]) isn't drawn natively in the window [layout] is for
     * ([LayoutGrids.now]), or null. The checks above ask only about the layout that no `mediaquery` changes.
     */
    fun gridReason(type: String?, layout: JSONObject, cards: JSONArray?): String? =
        autoGridColumnGap(layout, cards)?.let { (path, def) -> optionReason(type, path, def) }

    /** Why option [path] of a `type` card (the view's own for a null [type]) isn't drawn, in the words of `defs` [def]. */
    fun optionReason(type: String?, path: String, def: String): String =
        if (type != null) gapReason(type, path, def) else Walk(VIEW).apply { check("", "@$def", path, null) }.reasons.first()

    private fun autoGridColumnGap(layout: JSONObject?, cards: JSONArray?): Pair<String, String>? {
        if (layout == null || cards == null || cards.length() == 0) return null
        // A card that never shows isn't in the grid (layoutCardShows). One that shows at times counts as if it did.
        val shown = (0 until cards.length()).filter { i -> cards.optJSONObject(i)?.let { it.optJSONObject("view_layout")?.opt("show") != "never" } == true }
        val cardObjs = shown.map(cards::getJSONObject)
        if (cardObjs.isEmpty()) return null
        val areas = GridTemplateAreas.parse(layout.text("grid-template-areas"))
        val colTokens = expandColumnTokens(layout.text("grid-template-columns").orEmpty())
        val areaCols = areas?.firstOrNull()?.size ?: 0
        val totalCols = maxOf(colTokens.size, areaCols)
        val multiAuto = totalCols >= 2 && (colTokens.any { it.lowercase(java.util.Locale.ROOT) == "auto" } || colTokens.size < areaCols)
        if (multiAuto && cardObjs.any { !isAutoGridMeasurable(it) }) {
            return "layout.grid-template-columns" to "layoutCardAutoCard"
        }
        val names = areas?.flatten()?.filterTo(HashSet()) { it != "." }.orEmpty()
        // A column past the template is as wide as its cards, and so is a card that doesn't fill its place across.
        val places = cardObjs.map { GridPlaces.of(it.optJSONObject("view_layout")) }
        for ((i, place) in places.withIndex()) {
            val area = (place.columnStart as? GridPlaces.Line.Area)?.name
            if (area != null && area !in names && !isAutoGridMeasurable(cardObjs[i])) return "layout.grid-template-areas" to "layoutCardUnknownAreaCard"
        }
        val placed = GridPlaces.place(areas, colTokens.size, expandColumnTokens(layout.text("grid-template-rows").orEmpty()).size, places)
        val own = placed.columnShift until placed.columnShift + totalCols
        for ((i, c) in cardObjs.withIndex()) {
            if (isAutoGridMeasurable(c)) continue
            val at = placed.cells[i]
            if (placed.columns > 1 && (at.c0 < own.first || at.c1 > own.last + 1)) return "cards[" + shown[i] + "].view_layout" to "layoutCardOutsideCard"
            if (places[i].justify != GridPlaces.Self.STRETCH) return "cards[" + shown[i] + "].view_layout.place-self" to "layoutCardPlacedCard"
        }
        return null
    }

    private fun isAutoGridMeasurable(card: JSONObject): Boolean {
        val type = card.text("type") ?: "entities"
        if (type !in autoGridWidthCards) return false
        return when (type) {
            "entities" -> card.isNull("header") && card.isNull("footer")
            "custom:auto-entities" -> {
                val inner = card.optJSONObject("card")
                inner == null || ((inner.text("type") ?: "entities") == "entities" && inner.isNull("header") && inner.isNull("footer"))
            }
            "horizontal-stack" -> {
                card.text("title") == null && (card.optJSONArray("cards")?.let { arr ->
                    (0 until arr.length()).all { i -> arr.optJSONObject(i)?.let(::isAutoGridMeasurable) ?: true }
                } ?: true)
            }
            else -> true
        }
    }

    private fun expandColumnTokens(raw: String): List<String> =
        GridTemplateAreas.splitTopLevel(raw).flatMap { tok ->
            val m = AREA_REPEAT.find(tok)
            if (m != null) {
                val inner = GridTemplateAreas.splitTopLevel(m.groupValues[2])
                List(m.groupValues[1].toInt().coerceIn(1, 24)) { inner }.flatten()
            } else {
                listOf(tok)
            }
        }

    /**
     * One check: the reasons it found, worded for [subject] (the card's type, or the view). [read]: the keys HA reads
     * from the config's top level, or null when that isn't known (every key the spec doesn't list then falls back).
     */
    private class Walk(val subject: String, val read: Set<String>? = null, val ignored: IgnoredKeys? = null) {
        val reasons = LinkedHashSet<String>()

        fun fail(path: String, detail: String? = null, why: String? = null) {
            val where = if (path.isEmpty()) "" else " `$path`"
            reasons += "$subject$where" + (detail?.let { " ($it)" } ?: "") + " isn't drawn natively" + (why?.let { ": $it" } ?: "")
        }

        private fun resolve(spec: Any?): Any? {
            var s = spec
            var hops = 0
            while (s is String && s.startsWith("@")) {
                s = defs.opt(s.substring(1)) ?: error("native-options.json: no def ${s.substring(1)}")
                if (++hops > 16) error("native-options.json: a def refers to itself")
            }
            return s
        }

        /** Checks [value] (never null or JSON null: the caller skips those) against [spec] at [path]. */
        fun check(value: Any, rawSpec: Any?, path: String, extra: JSONObject?) {
            when (val spec = resolve(rawSpec)) {
                "any" -> Unit
                "text" -> if (value is JSONObject || value is JSONArray) fail(path, "an object or a list")
                is JSONObject -> checkObject(value, spec, path, extra)
                else -> error("native-options.json: unknown spec $spec at $path")
            }
        }

        /** Whether [value] passes [spec], which says why not if it doesn't. */
        private fun passes(value: Any, spec: Any, path: String): Boolean = reasons.size.let { check(value, spec, path, null); it == reasons.size }

        private fun checkObject(value: Any, spec: JSONObject, path: String, extra: JSONObject?) {
            val why = spec.optString("why", "").ifEmpty { null }
            when {
                spec.has("gap") -> fail(path, why = spec.getString("gap"))
                spec.has("values") -> {
                    val allowed = spec.getJSONArray("values")
                    if ((0 until allowed.length()).none { same(allowed.opt(it), value) }) fail(join(path, shown(value)), why = why)
                }
                spec.has("dataImage") -> {
                    val image = spec.getJSONObject("dataImage")
                    if (DataImages.isDataUri(value)) DataImages.problem(value as String, image)?.let { fail(path, it, why) }
                    else check(value, image.get("otherwise"), path, extra)
                }
                spec.has("pattern") -> {
                    if (value !is String || !patternRegex(spec.getString("pattern")).containsMatchIn(value)) fail(path, why = why)
                }
                spec.has("paint") -> if (value !is String || !painted(value, spec.getString("paint"))) fail(path, why = why)
                spec.has("sheet") -> {
                    // Bubble lets HA choose declarations. Check all branches together before routing the card.
                    val css = if (value is String && spec.opt("controlLine") == "jinja" && value.length <= CssSheet.MAX_LENGTH) {
                        value.split('\n').joinToString("\n") { if (JINJA_CONTROL_LINE.matches(it)) "" else it }
                    } else value
                    sheetProblem(css, spec.getJSONObject("sheet"))?.let { fail(path, it, why) }
                }
                spec.has("range") -> {
                    val r = spec.getJSONArray("range")
                    val n = (value as? Number)?.toDouble() ?: (value as? String)?.takeIf { NUMBER.matches(it) }?.trim()?.toDoubleOrNull()
                    val ex = spec.optJSONArray("exclusive")
                    fun out(bound: String) = ex != null && (0 until ex.length()).any { ex.opt(it) == bound }
                    val ok = n != null && n.isFinite() && (!spec.optBoolean("numberOnly") || value is Number) &&
                        (!spec.optBoolean("integer") || (n % 1.0 == 0.0 && (value !is String || INTEGER.matches(value)))) &&
                        (r.isNull(0) || if (out("min")) n > r.getDouble(0) else n >= r.getDouble(0)) &&
                        (r.isNull(1) || if (out("max")) n < r.getDouble(1) else n <= r.getDouble(1))
                    // Never the value itself: a number that isn't one may be any text of the dashboard's.
                    if (!ok) fail(path, "not a number in range", why)
                }
                spec.has("entity") -> {
                    val domains = spec.getJSONArray("entity")
                    val domain = (value as? String)?.substringBefore('.', "")?.trim().orEmpty()
                    val ok = domain.isNotEmpty() && (0 until domains.length()).any { domains.optString(it) == "*" || domains.optString(it) == domain }
                    val template = ok && ENTITY_TEMPLATE.containsMatchIn(value as String)
                    if (!ok || template) fail(path, if (!template && domain.isNotEmpty() && SAFE.matches(domain)) "a `$domain` entity" else "this entity", why)
                }
                spec.has("keys") -> {
                    val obj = value as? JSONObject ?: return fail(path, "not an object", why)
                    val keys = spec.getJSONObject("keys")
                    spec.optJSONArray("required")?.let { req ->
                        for (i in 0 until req.length()) {
                            val k = req.getString(i)
                            if (!obj.has(k) || obj.isNull(k)) fail(if (path.isEmpty()) k else "$path.$k", "missing", why)
                        }
                    }
                    val notNull = spec.optJSONArray("notNull")
                    val names = spec.opt("names")
                    for (k in obj.keys()) {
                        if (obj.isNull(k)) {
                            if (notNull != null && (0 until notNull.length()).any { notNull.optString(it) == k }) {
                                fail(if (path.isEmpty()) k else "$path.$k", "null", why)
                            }
                            continue
                        }
                        val sub = keys.opt(k) ?: extra?.opt(k) ?: spec.opt("others")
                        val named = names != null && !keys.has(k)
                        val at = if (named) "$path.*" else if (path.isEmpty()) k else "$path.$k"
                        if (named && !passes(k, names!!, at)) continue
                        // A top-level key HA never reads: HA ignores it, and so does Vitro.
                        if (sub == null && path.isEmpty() && read != null && k !in read) continue
                        if (sub == null && ignored?.has(path, k) == true) continue
                        if (sub == null) fail(if (SAFE.matches(k)) at else join(path, "an option"), why = why)
                        else check(obj.get(k), sub, at, null)
                    }
                }
                spec.has("list") -> {
                    val item = spec.get("list")
                    if (value is JSONArray) {
                        for (i in 0 until value.length()) if (!value.isNull(i)) check(value.get(i), item, "$path[$i]", null)
                    } else if (spec.optBoolean("array")) {
                        fail(join(path, "not a list"), why = why)
                    } else {
                        check(value, item, path, null)
                    }
                }
                spec.has("anyOf") -> {
                    val options = spec.getJSONArray("anyOf")
                    val tries = (0 until options.length()).map { i -> Walk(subject, read, ignored).also { it.check(value, options.get(i), path, extra) } }
                    if (tries.any { it.reasons.isEmpty() }) return
                    // The option meant for this shape of value says best what's wrong with it.
                    val best = (0 until options.length()).firstOrNull { fits(value, options.get(it)) } ?: 0
                    reasons += tries[best].reasons
                }
                spec.has("by") -> {
                    val obj = value as? JSONObject ?: return fail(path, "not an object", why)
                    val field = spec.getString("by")
                    val default = spec.optString("default", "")
                    val picked = obj.opt(field).takeUnless { it == null || it == JSONObject.NULL }?.toString() ?: default
                    val cases = spec.getJSONObject("cases")
                    val own = spec.optJSONObject("own")?.opt((obj.opt("entity") as? String)?.substringBefore('.', "")?.trim().orEmpty())
                    val case = cases.opt(if (own != null && picked == "$own-entity" && !cases.has(picked)) default else picked)
                    if (case == null) fail(join(if (path.isEmpty()) field else "$path.$field", shown(picked)), why = why)
                    else check(obj, case, path, extra)
                }
                else -> error("native-options.json: unknown spec $spec at $path")
            }
        }

        private fun painted(value: String, kind: String): Boolean {
            val function = { f: String -> colorFunction.containsMatchIn(f) }
            return when (kind) {
                "border" -> CssPaint.border(value, function) != null
                "mix" -> CssPaint.isMix(value, function)
                else -> kind == "background" && value.cssTrim().lowercase(java.util.Locale.ROOT) == "none" || CssPaint.parse(value, function) != null
            }
        }

        /** The first thing in [value] that [lists] doesn't hold, in the text's order. */
        private fun sheetProblem(value: Any, lists: JSONObject): String? {
            if (value !is String) return T("vitro.styles.not_text")
            val read = CssSheet.parse(value)
            for (rule in read.sheet?.rules ?: return read.problem) {
                for (selector in rule.selectors) {
                    val entry = if (selector == SUB_BUTTON_PATTERN) null
                        else lists.opt(selector) ?: if (SUB_BUTTON_INDEX.matches(selector)) lists.opt(SUB_BUTTON_PATTERN) else null
                    val properties = (resolve(entry ?: return otherSelector(selector)) as JSONObject).getJSONObject("keys")
                    for (d in rule.declarations) {
                        val spec = properties.opt(d.property) ?: return otherProperty(d.property)
                        if (Walk(subject).also { it.check(d.value, spec, "", null) }.reasons.isNotEmpty()) return T("vitro.styles.value", "name" to d.property)
                    }
                }
            }
            return null
        }

        /** [name] only where it can be a name of Bubble's or of CSS's, not anything a dashboard may say. */
        private fun otherSelector(name: String): String = if (CSS_NAME.matches(name)) T("vitro.styles.selector", "name" to name) else T("vitro.styles.other_selector")
        private fun otherProperty(name: String): String = if (CSS_NAME.matches(name)) T("vitro.styles.property", "name" to name) else T("vitro.styles.other_property")

        /** Whether [spec] is meant for a value shaped like [value] (an object, a list, or a scalar). */
        private fun fits(value: Any, spec: Any?): Boolean = when (val s = resolve(spec)) {
            "any" -> true
            "text" -> value !is JSONObject && value !is JSONArray
            is JSONObject -> when {
                s.has("keys") || s.has("by") -> value is JSONObject
                s.has("list") -> value is JSONArray
                s.has("dataImage") -> DataImages.isDataUri(value) || fits(value, s.getJSONObject("dataImage").get("otherwise"))
                s.has("anyOf") -> s.getJSONArray("anyOf").let { a -> (0 until a.length()).any { fits(value, a.get(it)) } }
                else -> value !is JSONObject && value !is JSONArray
            }
            else -> false
        }
    }

    /** Compiled schema regexes (`"pattern"` entries from `native-options.json` only, never user text). */
    private val patterns = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    /** How many `"pattern"` regexes have been compiled (tests and benchmarks). */
    @Volatile internal var compiledPatterns = 0
        private set

    private fun patternRegex(pattern: String): Regex {
        patterns[pattern]?.let { return it }
        val compiled = Regex(pattern)
        val existing = patterns.putIfAbsent(pattern, compiled)
        if (existing == null) compiledPatterns++
        return existing ?: compiled
    }

    private val colorFunction by lazy { patternRegex(defs.getJSONObject("cssColorFunction").getString("pattern")) }

    /** A number written as text, as all three checkers read one (no hex, `NaN`, `Infinity` or `_`). */
    private val INTEGER = Regex("""[+-]?[0-9]+""")
    private val NUMBER = Regex("""^\s*[-+]?(\d+\.?\d*|\.\d+)([eE][-+]?\d+)?\s*$""")

    /** Values that can be named in a reason: a key, a type, an enum value. Never a path, a URL or an entity id. */
    /** A template or a JavaScript one in an entity id: what it gives isn't known here, and Vitro would look for it as written. */
    private val ENTITY_TEMPLATE = Regex("""\{\{|\{%|\[\[\[""")
    private val SAFE = Regex("""^[A-Za-z0-9_:+\-]{1,48}$""")
    private val JINJA_CONTROL_LINE = Regex("""[\x20\t]*\{%[\x20\t]*(?:(?:if|elif)[\x20\t][^{}%\r\n]+|set[\x20\t]+[A-Za-z_][A-Za-z_0-9]*[\x20\t]*=[^{}%\r\n]+|(?:else|endif)[\x20\t]*)%\}[\x20\t]*\r?""")
    private val CSS_NAME = Regex("""[.:]?[A-Za-z0-9_-]{1,64}""")
    private const val SUB_BUTTON_PATTERN = ".bubble-sub-button-*"
    private val SUB_BUTTON_INDEX = Regex("""\.bubble-sub-button-[1-9][0-9]{0,3}""")

    private fun shown(value: Any?): String? = when (value) {
        is Boolean -> value.toString()
        is Number -> value.toString().takeIf { it.length <= 24 }
        is String -> value.takeIf { SAFE.matches(it) }
        else -> null
    }

    private fun join(path: String, value: String?): String = when {
        value == null -> path
        path.isEmpty() -> value
        else -> "$path: $value"
    }

    /** JSON equality for the scalars a `values` list holds: numbers by value, so `1` and `1.0` are one. */
    private fun same(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        else -> a == b
    }
}
