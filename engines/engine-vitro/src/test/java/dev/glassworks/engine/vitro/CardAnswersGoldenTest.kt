/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HA_CARD_FULL_HEIGHT
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * The card registry's characterization (#1417, step 2): what every per-type table answered for every card in the parity
 * corpus before the registry, so moving each `when` arm into a CardSpec can be checked arm by arm. The golden was
 * written once from the code before the move and is never regenerated: an answer that differs is a behavior change.
 * It goes once the registry stands, because HA's own answers are guarded elsewhere (HaLayoutAnswersTest, the corpus,
 * parity); a golden of today's answers would make every later size fix a two-file edit.
 *
 * Each card (nested ones included) is asked with no state, with the case's fixture states, and inside a container
 * that isn't shown; a card with an `entity` is asked once more without it, for the configs HA refuses.
 */
class CardAnswersGoldenTest {
    private val root = File(RepoFiles.root, "engines/engine-vitro")
    private val golden = File(root, "src/test/resources/dev/glassworks/engine/vitro/card-answers.golden.json")
    private val actualOut = File(root, "build/card-answers.actual.json")

    /** Every card config of the corpus, with the states of its case: (key, card, store). */
    private fun cards(): List<Triple<String, CardConfig, EntityStore>> {
        val out = ArrayList<Triple<String, CardConfig, EntityStore>>()
        val files = File(root, "src/test/parity/corpus").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        for (f in files) {
            val case = JSONObject(f.readText())
            val store = EntityStore()
            case.optJSONObject("fixture")?.optJSONObject("states")?.let { states ->
                val added = JSONObject()
                for (id in states.keys()) {
                    val st = states.optJSONObject(id) ?: continue
                    added.put(id, JSONObject().put("s", st.optString("state")).put("a", st.optJSONObject("attributes") ?: JSONObject()))
                }
                store.applyCompressedEvent(JSONObject().put("a", added))
            }
            val tops = ArrayList<JSONObject>()
            case.optJSONObject("card")?.let { tops += it }
            case.optJSONObject("view_config")?.let { view ->
                view.optJSONArray("cards")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { tops += it } }
                view.optJSONArray("sections")?.let { s ->
                    for (i in 0 until s.length()) {
                        s.optJSONObject(i)?.optJSONArray("cards")?.let { a -> for (j in 0 until a.length()) a.optJSONObject(j)?.let { tops += it } }
                    }
                }
            }
            val id = f.name.removeSuffix(".json")
            var n = 0
            fun walk(c: CardConfig) {
                out += Triple("$id#${n++}", c, store)
                c.childCards.forEach(::walk)
            }
            for (t in tops) {
                walk(LovelaceParser.parseCard(t))
                if (t.has("entity")) {
                    val bare = JSONObject(t.toString()).apply { remove("entity") }
                    walk(LovelaceParser.parseCard(bare))
                }
            }
        }
        // HA's recorded layout answers and the strict rule's shared cases hold configs the corpus doesn't: each with its
        // case's states where it names one.
        val stores = out.associate { (key, _, store) -> key.substringBefore('#') to store }
        val layout = JSONObject(File(root, "src/test/parity/layout.json").readText()).getJSONArray("cards")
        for (i in 0 until layout.length()) {
            val a = layout.getJSONObject(i)
            walkAll(out, "layout.json#$i", a.getJSONObject("config"), stores[a.optString("case")] ?: EntityStore())
        }
        val shared = JSONObject(File(root, "src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json").readText())
            .getJSONArray("cards")
        for (i in 0 until shared.length()) {
            shared.getJSONObject(i).optJSONObject("card")?.let { walkAll(out, "native-options-cases.json#$i", it, EntityStore()) }
        }
        // The types no case above holds, and the options only CardCompat's own checks read.
        EXTRA.forEachIndexed { i, json -> walkAll(out, "extra#$i", JSONObject(json), EntityStore()) }
        return out
    }

    /** [top] and every card inside it, as [cards] walks a case's. */
    private fun walkAll(out: MutableList<Triple<String, CardConfig, EntityStore>>, key: String, top: JSONObject, store: EntityStore) {
        var n = 0
        fun walk(c: CardConfig) {
            out += Triple("$key.${n++}", c, store)
            c.childCards.forEach(::walk)
        }
        walk(LovelaceParser.parseCard(top))
    }

    private val EXTRA = listOf(
        """{"type": "map", "entities": ["zone.home"]}""",
        """{"type": "error"}""",
        """{"type": "custom:mushroom-update-card", "entity": "update.core", "show_buttons_control": true}""",
        """{"type": "custom:mushroom-update-card", "entity": "update.core", "layout": "vertical", "collapsible_controls": true}""",
        """{"type": "custom:mushroom-person-card"}""",
        """{"type": "custom:weather-card"}""",
        """{"type": "custom:weather-card", "entity": "weather.home"}""",
        """{"type": "custom:swipe-card", "cards": [{"type": "tile", "entity": "light.a"}, {"type": "history-graph", "entities": ["sensor.a"]}]}""",
        """{"type": "custom:swipe-card", "card_width": "100px", "cards": [], "parameters": {"effect": "fade", "zzz": 1,
            "pagination": {"type": "progressbar", "dynamicBullets": true}, "slidesPerView": 0}}""",
        """{"type": "custom:swipe-card", "cards": [], "parameters": {"slidesPerView": "auto", "pagination": {"type": "fraction"}}}""",
        """{"type": "custom:swipe-card", "cards": [], "parameters": {"slidesPerView": 2, "pagination": {}}}""",
        """{"type": "iframe", "url": "javascript:alert(1)"}""",
        """{"type": "iframe", "url": "https://example.com/", "aspect_ratio": "75%"}""",
        """{"type": "entities", "entities": ["light.a", "light.b", "light.c", "light.d", "light.e", "light.f", "light.g",
            "light.h", "light.i", "light.j"]}""",
        """{"type": "vertical-stack", "cards": [{"type": "entities", "entities": ["light.a"]}, {"type": "map"}]}""",
        """{"type": "custom:button-card", "card_size": 5, "section_mode": true}""",
        """{"type": "plant-status", "entity": "sensor.a"}""",
        """{"type": "toggle-group", "entities": []}""",
        """{"type": "date", "time_zone": "Nowhere/Nothing"}""",
        """{"type": "statistic", "entity": "sensor.a"}""",
        """{"type": "alert", "entity": "light.a"}""",
        """{"type": "entity-button"}""",
        """{"type": "tile"}""",
    )

    private fun grid(g: HaGridSize) = "${g.columns}x${g.rows}@${g.rowSize}"

    /** Everything the per-type tables answer for [card]: one line, the same before and after the registry. */
    private fun answers(card: CardConfig, store: EntityStore): String {
        val state: (CardConfig) -> dev.glassworks.engine.vitro.data.EntityState? = { c -> c.entity?.let { store[it] } }
        val own = state(card)
        val verdict = CardCompat.check(card)
        return listOf(
            "err=" + HaConfigErrors.of(card),
            "m=" + HaCardSize.of(card),
            "ms=" + HaCardSize.of(card, { true }, state),
            "mh=" + HaCardSize.of(card, { false }, state),
            "gmin=" + grid(HaGridSize.minimums(card)),
            "gmins=" + grid(HaGridSize.minimums(card, own)),
            "gdef=" + grid(HaGridSize.defaults(card)),
            "gdefs=" + grid(HaGridSize.defaults(card, own)),
            "gof=" + grid(HaGridSize.of(card)),
            "gofs=" + grid(HaGridSize.of(card, own)),
            "full=" + (card.type in HA_CARD_FULL_HEIGHT),
            "heavy=" + VitroView.isHeavyCard(card),
            "empty=" + (card.type in VitroView.MUSHROOM_ENTITY_CARDS),
            "compat=" + verdict.route + " " + verdict.reasons + " " + verdict.notes,
        ).joinToString("|")
    }

    /**
     * The golden's text: `answers`, each distinct answer once, and `cards`, each card's key and type with the index of
     * its answer (most cards answer alike, so the file stays small). One entry a line, so a change reads as a diff.
     */
    private fun render(all: List<Triple<String, CardConfig, EntityStore>>): String = buildString {
        val lines = all.map { (key, card, store) -> "$key ${card.type}" to answers(card, store) }
        val distinct = lines.map { it.second }.distinct().sorted()
        val index = distinct.withIndex().associate { (i, a) -> a to i }
        append("{\n  \"answers\": [\n")
        distinct.forEachIndexed { i, a -> append("    ").append(JSONObject.quote(a)).append(if (i < distinct.size - 1) ",\n" else "\n") }
        append("  ],\n  \"cards\": {\n")
        lines.forEachIndexed { i, (key, a) ->
            append("    ").append(JSONObject.quote(key)).append(": ").append(index.getValue(a)).append(if (i < lines.size - 1) ",\n" else "\n")
        }
        append("  }\n}\n")
    }

    /** Each card's answer in a golden's text, by its key. */
    private fun answersIn(text: String): Map<String, String> {
        val o = JSONObject(text)
        val answers = o.getJSONArray("answers")
        val cards = o.getJSONObject("cards")
        return cards.keys().asSequence().associateWith { answers.getString(cards.getInt(it)) }
    }

    @Test fun everyCardAnswersAsBeforeTheRegistry() {
        val all = cards()
        // The corpus has thousands of cards: far fewer means the walk lost some.
        assertTrue("only ${all.size} cards", all.size > 2000)
        val text = render(all)
        actualOut.parentFile.mkdirs()
        actualOut.writeText(text)
        if (!golden.isFile) fail("no golden: check ${actualOut.path} was made by the code before the registry, then copy it to ${golden.path}")
        val want = answersIn(golden.readText())
        val got = answersIn(text)
        assertEquals("cards asked", want.keys, got.keys)
        val diffs = want.keys.filter { want[it] != got[it] }
        if (diffs.isNotEmpty()) {
            fail("${diffs.size} cards answer differently:\n" + diffs.take(20).joinToString("\n") { "$it\n  was ${want[it]}\n  now ${got[it]}" })
        }
    }
}
