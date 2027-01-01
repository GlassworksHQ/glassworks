/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.compat.NativeOptions
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Bubble card's `sub_button`, as Bubble Card 3.4.3 groups it (components/sub-button, create.js and changes.js): the
 * plain list, or `main` (at the card's end) and `bottom` (along its bottom edge), each with buttons and groups of them.
 * Where they stand is [dev.glassworks.engine.vitro.cards.BubbleSubLayout]'s.
 */
internal class BubbleSubButtons(
    val main: List<Group>, val bottom: List<Group>, val mainRows: Boolean, val bottomRows: Boolean,
    /** The ones at the card's end stand on their own, in no group (`needsMainAutoGroup`): each has a cell of a [Grid]. */
    val apart: Boolean = false,
) {
    /** What `card_layout` makes of the ones at the card's end: a row, or cells filled column by column. */
    enum class Grid(val layout: String) { SUB_BUTTONS("large-sub-buttons-grid"), TWO_ROWS("large-2-rows") }

    /** [justify]: how the group places its buttons, null where CSS drops the value it was given. */
    class Group(val buttons: List<Button>, val column: Boolean, val justify: String?, val lane: Lane)

    /** [fill]: `fill_width`, which a button along the bottom has unless it says otherwise. [index]: 1-based class index (`.bubble-sub-button-N`, `changes.js`). */
    class Button(val raw: JSONObject, val fill: Boolean, val index: Int = 0) {
        val slider = raw.opt("sub_button_type") == "slider"
        val inlineSlider = slider && raw.optBoolean("always_visible")

        /** Its own `width`: px, or a share of its group along the bottom ([Lane.FILL]). */
        val width: Float? = if (fill) null else number("width")
        val height: Float = number("custom_height") ?: 36f
        private fun number(key: String) = raw.opt(key)?.toString()?.toFloatOrNull()?.takeIf { it > 0f && it.isFinite() }
    }

    /** `normalizeBottomAlignment`: the part of the bottom row a group stands in, in the order they come. */
    enum class Lane { START, CENTER, FILL, END }

    val all: List<Button> get() = (main + bottom).flatMap { it.buttons }

    companion object {
        /** Null for a card without any. */
        fun of(raw: JSONObject): BubbleSubButtons? {
            val given = raw.opt("sub_button")
            val sections = given as? JSONObject
            // cards/sub-buttons/index.js clears main; cards/pop-up/create.js:198 replaces sub_button with
            // { main: sectioned.main || [], bottom: [] }, dropping bottom, main_layout and bottom_layout.
            val popUp = raw.opt("card_type") == "pop-up"
            val main = if (raw.opt("card_type") == "sub-buttons") emptyList() else items(given as? JSONArray ?: sections?.optJSONArray("main"))
            val bottom = if (popUp) emptyList() else items(sections?.optJSONArray("bottom"))
            if (main.isEmpty() && bottom.isEmpty()) return null
            val indices = numberButtons(main, bottom)
            val mainRows = !popUp && sections?.text("main_layout") == "rows"
            val bottomRows = !popUp && sections?.text("bottom_layout") == "rows"
            return BubbleSubButtons(
                groups(main, bottom = false, indices), groups(bottom, bottom = true, indices),
                mainRows = mainRows, bottomRows = bottomRows,
                apart = bottom.isEmpty() && !mainRows && main.none { (it.opt("group") as? JSONArray)?.length().let { n -> n != null && n > 0 } },
            )
        }

        /** `cards/pop-up/create.js:23` (`_hasHeaderContent`): any entry in `sub_button.bottom` still makes the header show. */
        fun hasBottomEntries(raw: JSONObject): Boolean =
            ((raw.opt("sub_button") as? JSONObject)?.optJSONArray("bottom")?.length() ?: 0) > 0

        /** `tools/utils.js:1084-1088` (`setLayout`): truthy entries in `sub_button.bottom` upgrade `normal` to `large`. */
        fun hasTruthyBottom(raw: JSONObject): Boolean {
            val arr = (raw.opt("sub_button") as? JSONObject)?.optJSONArray("bottom") ?: return false
            return (0 until arr.length()).any { i ->
                val v = arr.opt(i)
                v != null && v !== JSONObject.NULL && v != false && v != 0 && v != "" && !(v is Number && v.toDouble() == 0.0)
            }
        }

        /** A menu with a list [BubbleMenu] doesn't know. A button without an entity takes its card's. */
        fun menuReason(raw: JSONObject): String? {
            val card = raw.text("entity")
            val unknown = of(raw)?.all.orEmpty().any {
                val entity = it.raw.text("entity") ?: card
                BubbleMenu.isMenu(it.raw, entity) && !BubbleMenu.isAlarm(it.raw, entity) && BubbleMenu.of(it.raw, entity) == null
            }
            return if (unknown) NativeOptions.gapReason("custom:bubble-card", "sub_button", "bubbleSubMenu") else null
        }

        /** Its icon is over or under its text. */
        private fun isStacked(b: Button): Boolean = b.raw.text("content_layout") in setOf("icon-top", "icon-bottom")

        /** In `large-2-rows` a sub-button is 20 px tall: an icon over or under its text runs into it there (inline sliders ignore `content_layout`). */
        fun shortReason(raw: JSONObject): String? {
            if (raw.text("card_layout") != Grid.TWO_ROWS.layout) return null
            return if (of(raw)?.all.orEmpty().any { !it.inlineSlider && isStacked(it) }) NativeOptions.gapReason("custom:bubble-card", "sub_button", "bubbleShortStack") else null
        }

        private fun items(list: JSONArray?): List<JSONObject> = list?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }.orEmpty()

        /**
         * Bubble 3.4.3's 1-based `.bubble-sub-button-N` numbering (`components/sub-button/changes.js`): explicit main
         * groups, loose main buttons, explicit bottom groups, then loose bottom buttons.
         */
        private fun numberButtons(main: List<JSONObject>, bottom: List<JSONObject>): java.util.IdentityHashMap<JSONObject, Int> {
            val map = java.util.IdentityHashMap<JSONObject, Int>()
            var next = 1
            for (section in listOf(main, bottom)) {
                for (item in section) {
                    val own = item.opt("group") as? JSONArray ?: continue
                    for (b in items(own)) map[b] = next++
                }
                for (item in section) {
                    if (item.opt("group") !is JSONArray) map[item] = next++
                }
            }
            return map
        }

        /**
         * `createSubButtonStructure`: the buttons outside a group share one, in the place of the first of them; along the
         * bottom, beside other groups, each has its own. An empty group isn't there.
         */
        private fun groups(items: List<JSONObject>, bottom: Boolean, indices: java.util.IdentityHashMap<JSONObject, Int>): List<Group> {
            val (grouped, loose) = items.partition { it.opt("group") is JSONArray }
            val apart = bottom && grouped.any { it.getJSONArray("group").length() > 0 }
            var shared = false
            return items.mapNotNull { item ->
                val own = item.opt("group") as? JSONArray
                val buttons = when {
                    own != null -> items(own).ifEmpty { return@mapNotNull null }
                    apart -> listOf(item)
                    shared -> return@mapNotNull null
                    else -> loose.also { shared = true }
                }
                val justify = if (own != null) item.text("justify_content") else null
                Group(
                    buttons.map { b -> Button(b, fill = if (b.has("fill_width") && !b.isNull("fill_width")) b.optBoolean("fill_width") else bottom, index = indices[b] ?: 0) },
                    column = own != null && item.text("buttons_layout") == "column",
                    justify = if (justify == null) "end" else justify.takeIf { it in JUSTIFY },
                    lane = lane(justify),
                )
            }
        }

        private fun lane(justify: String?): Lane = when (justify?.lowercase()?.trim()) {
            "start", "flex-start", "left" -> Lane.START
            "end", "flex-end", "right" -> Lane.END
            "center" -> Lane.CENTER
            else -> Lane.FILL
        }

        private val JUSTIFY = setOf("start", "flex-start", "left", "center", "end", "flex-end", "right", "space-between", "space-around", "space-evenly")
    }
}
