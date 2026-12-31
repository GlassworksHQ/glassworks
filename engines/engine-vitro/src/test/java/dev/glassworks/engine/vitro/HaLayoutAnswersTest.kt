/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.ButtonCardTemplates
import dev.glassworks.engine.vitro.cards.CardStates
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.HaMasonry
import dev.glassworks.testing.RepoFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Vitro's ports of what HA's layouts ask a card, checked against HA's own answers for every card config in the parity
 * corpus (#1046, #1047): `getCardSize()`, which the masonry view and layout-card's masonry deal cards into columns
 * by ([HaCardSize]), and `getGridOptions()` after hui-card merges the config's own, which a sections grid sizes a card
 * by ([HaGridSize]). The answers are the corpus's `layout.json`, which `tools/vitro-parity/layout-probe.mjs --all`
 * reads from HA's frontend on the fake HA with the pinned cards, each card on the page until its answer holds: HA's
 * settled answers. Vitro models HA's settled layout, the one every masonry pass after HA's first places by (on its
 * very first pass a card inside a container has no state object yet, so a nested Mushroom light weighs no controls;
 * a wall panel that runs for days gets a later pass). A card whose answer Vitro can't know ahead (a
 * custom card an island draws, which tells Vitro its size itself: IslandCardSizes) is left out, and a known
 * difference is listed in [OPEN] with its issue: the test fails once it matches, so the fix drops it.
 */
class HaLayoutAnswersTest {
    private val corpus = File(RepoFiles.root, "engines/engine-vitro/src/test/parity")
    private val answers = JSONObject(File(corpus, "layout.json").readText())

    /**
     * Known differences, by `<case> <card type>` (`#2` and on for the case's next card of that type), with the issue
     * that owns each.
     */
    private val OPEN: Map<String, String> = emptyMap()

    /** Cards Vitro never draws natively, whose answers come from their islands at run time (IslandCardSizes). */
    private fun islandOnly(type: String) = type.startsWith("custom:") && type !in VITRO_SIZED

    /**
     * [config] as Vitro parses it in the case's dashboard: with the case's `button_card_templates` merged in
     * ([ButtonCardTemplates.expandDashboard]), as layout-probe.mjs's page has them at the top of its dashboard.
     */
    private fun merged(case: String, config: JSONObject): JSONObject {
        val templates = File(corpus, "corpus/$case.json").takeIf { it.isFile }
            ?.let { JSONObject(it.readText()).optJSONObject(ButtonCardTemplates.TEMPLATES_KEY) } ?: return config
        val dashboard = JSONObject().put(ButtonCardTemplates.TEMPLATES_KEY, templates)
            .put("views", JSONArray().put(JSONObject().put("cards", JSONArray().put(config))))
        return ButtonCardTemplates.expandDashboard(dashboard).getJSONArray("views").getJSONObject(0).getJSONArray("cards").getJSONObject(0)
    }

    /** The states and pinned clock HA's page held for the case, from its reference (any frame's). */
    private fun statesOf(case: String): Pair<EntityStore, Long> {
        val store = EntityStore()
        val ref = listOf("s1", "tablet", "mirror").map { File(corpus, "refs/$it/$case.json") }.firstOrNull { it.isFile }
        val json = ref?.let { JSONObject(it.readText()) }
        json?.optJSONObject("states")?.let { store.applyCompressedEvent(JSONObject().put("a", it)) }
        val now = json?.optLong("now", 0L)?.takeIf { it > 0L } ?: System.currentTimeMillis()
        return store to now
    }

    @Test fun fractionalMarkdownSizesFillAColumnBeforeTheNextCard() {
        fun cards(vararg sizes: Double) = sizes.map { size ->
            LovelaceParser.parseCard(JSONObject("""{"type":"markdown","content":"Card","card_size":$size}"""))
        }
        val positive = cards(2.5, 2.5, 24.0)
        assertEquals(listOf(0, 0, 1), HaMasonry.place(positive, 1280).first.toList())
        assertEquals(listOf(2.5, 2.5, 24.0), positive.map { HaCardSize.of(it) })
        // -1.5 + 6 leaves the first column below five. Truncating to -1 fills it too soon.
        val negative = cards(-1.5, 6.0, 1.0, 1.0)
        assertEquals(listOf(0, 0, 0, 1), HaMasonry.place(negative, 1280).first.toList())
    }

    /** The harness's Home Assistant doesn't have swipe-card and weather-card, and few of its cases have auto-entities. */
    @Test fun cardsThatHoldOthersAnswerFromThem() {
        val store = EntityStore()
        for (i in 1..3) store.putLocal(EntityState("light.l$i", "on", emptyMap()))
        fun size(json: String) = HaCardSize.of(LovelaceParser.parseCard(JSONObject(json)), { true }, CardStates(store))
        fun auto(card: String, include: String = """[{"domain":"light"}]""") = size("""{"type":"custom:auto-entities","card":$card,"filter":{"include":$include}}""")
        assertEquals("a card that says 1 counts as its rows", 3.0, auto("""{"type":"custom:mushroom-chips-card"}"""), 0.0)
        assertEquals("its card's own size", size("""{"type":"entities","title":"Lights","entities":["light.l1","light.l2","light.l3"]}"""), auto("""{"type":"entities","title":"Lights"}"""), 0.0)
        val none = """[{"domain":"fan"},{"domain":"vacuum"}]"""
        assertEquals("its rules where the card says 0", 2.0, auto("""{"type":"vertical-stack","cards":[]}""", none), 0.0)
        assertEquals(5.0, size("""{"type":"custom:auto-entities","card":{"type":"vertical-stack","cards":[]},"entities":[]}"""), 0.0)
        assertEquals(12.0, size("""{"type":"custom:swipe-card","cards":[{"type":"calendar","entities":["calendar.a"]},{"type":"markdown","content":"A"}]}"""), 0.0)
        assertEquals(3.0, size("""{"type":"custom:weather-card","entity":"weather.a"}"""), 0.0)
    }

    /** #3462: null `primary` on a Mushroom template card counts as empty (size 0, 0-row grid cell), never `"null"`. */
    @Test fun mushroomTemplateWithNullPrimaryHasZeroSize() {
        val c = LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-template-card","entity":"light.a","primary":null}"""))
        assertEquals(0.0, HaCardSize.of(c), 0.0)
        assertEquals(HaGridSize(6, 1, 0.0), HaGridSize.of(c))
    }

    @Test fun everyCardAnswersAsHaDoes() {
        // The recorded answers come from the December page, including its older getCardSize formulas.
        val release = JSONObject().put("version", "2026.12.0")
        val cards = answers.getJSONArray("cards")
        assertTrue("layout.json has no cards: run tools/vitro-parity/layout-probe.mjs --all", cards.length() > 100)
        val stores = HashMap<String, Pair<EntityStore, Long>>()
        val diffs = LinkedHashMap<String, String>()
        val seenInCase = HashMap<String, Int>()
        for (i in 0 until cards.length()) {
            val a = cards.getJSONObject(i)
            val config = a.getJSONObject("config")
            val type = config.optString("type")
            if (type.isEmpty() || islandOnly(type)) continue
            val case = a.getString("case")
            val (store, now) = stores.getOrPut(case) { statesOf(case) }
            val card = LovelaceParser.parseCard(merged(case, config))
            val n = seenInCase.merge("$case $type", 1, Int::plus)!!
            val key = "$case $type" + if (n > 1) "#$n" else ""
            val what = ArrayList<String>()
            (a.opt("size") as? Number)?.toDouble()?.let { haSize ->
                val mine = HaCardSize.of(card, { true }, CardStates(store, haConfig = release, now = { now }))
                if (Math.abs(mine - haSize) > 1e-9) what += "getCardSize $mine, HA $haSize"
            }
            a.optJSONObject("grid")?.let { g ->
                val (haCols, haRows) = computeCardGridSize(g)
                val mine = HaGridSize.of(card, card.entity?.let { store[it] }, haConfig = release)
                val cols = mine.columns?.toString() ?: "full"
                val rows = if (mine.rowSize == 0.0) "0" else mine.rows?.toString() ?: "auto"
                if (cols != haCols || rows != haRows) what += "grid $cols x $rows, HA $haCols x $haRows"
            }
            if (what.isNotEmpty()) diffs[key] = "${config.optString("type")}: ${what.joinToString("; ")} ($config)"
        }
        val unexpected = diffs.filterKeys { it !in OPEN }
        val fixed = OPEN.keys.filter { it !in diffs }
        if (unexpected.isNotEmpty() || fixed.isNotEmpty()) {
            fail(
                buildString {
                    if (unexpected.isNotEmpty()) append("Vitro answers differently than HA (layout.json):\n" + unexpected.entries.joinToString("\n") { "  ${it.key}: ${it.value}" } + "\n")
                    if (fixed.isNotEmpty()) append("Matches HA now, drop it from OPEN: ${fixed.joinToString()}\n")
                },
            )
        }
    }

    /**
     * HA's `computeCardGridSize`: `rows` (else "auto") and `columns` (else 12), each clamped to its bounds when set.
     * Vitro's [HaGridSize] keeps the full width as null columns, "auto" rows as null.
     */
    private fun computeCardGridSize(g: JSONObject): Pair<String, String> {
        fun bound(k: String) = (g.opt(k) as? Number)?.toInt()
        fun clamp(v: Int, lo: Int?, hi: Int?): Int = v.let { if (lo != null) maxOf(it, lo) else it }.let { if (hi != null) minOf(it, hi) else it }
        val rows = when (val r = g.opt("rows")) {
            is Number -> clamp(r.toInt(), bound("min_rows"), bound("max_rows")).toString()
            null -> "auto"
            else -> r.toString()
        }
        val cols = when (val c = g.opt("columns")) {
            is Number -> clamp(c.toInt(), bound("min_columns"), bound("max_columns")).toString()
            null -> "12"
            else -> c.toString()
        }
        return cols to rows
    }

    private companion object {
        /** The custom cards whose answers Vitro ports itself (HaCardSize, HaGridSize). */
        val VITRO_SIZED = setOf(
            "custom:stack-in-card", "custom:vertical-stack-in-card", "custom:button-card", "custom:mushroom-template-card",
            "custom:mushroom-empty-card", "custom:mushroom-entity-card", "custom:mushroom-light-card", "custom:mushroom-fan-card",
            "custom:mushroom-cover-card", "custom:mushroom-person-card", "custom:mushroom-lock-card", "custom:mushroom-media-player-card",
            "custom:mushroom-climate-card", "custom:mushroom-vacuum-card", "custom:mushroom-humidifier-card",
            "custom:mushroom-number-card", "custom:mushroom-select-card", "custom:mushroom-alarm-control-panel-card",
            "custom:mushroom-update-card", "custom:mini-media-player",
            "custom:auto-entities", "custom:swipe-card", "custom:weather-card",
        )
    }
}
