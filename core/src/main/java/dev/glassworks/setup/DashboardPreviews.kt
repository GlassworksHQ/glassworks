/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.dashboard.CompatibilityChecks
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.DashboardOutline.About
import dev.glassworks.dashboard.DashboardOutline.Form
import dev.glassworks.dashboard.DashboardOutline.Item
import dev.glassworks.dashboard.DashboardOutline.Kind
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.dashboard.HomeScreen
import dev.glassworks.dashboard.OutlineArt
import org.json.JSONArray
import org.json.JSONObject

/**
 * The dashboards' pictures as they cross the setup channel: what kind each card is, what it's about and how wide, by its place
 * in the picker, and the home's colors. No name of a card, heading, room or dashboard, and no path. Kiln draws them
 * (kiln/apps/kiln/src/setup/outline.ts, which reads the same letters); [columns] is what a Kiln from before 1.3.0 draws.
 */
class DashboardPreviews(
    private val outlines: Map<String, DashboardOutline>,
    look: HomeLook? = null,
    private val screen: HomeScreen = HomeScreen(),
    private val sidebar: Boolean = false,
) {
    /** Kiln has no colors of its own for this: it's told Home Assistant's own ones too. */
    private val look = look ?: HomeLook.of(null, null, night = true)

    /** `{"screen":[960,480],"sidebar":false,"look":{…},"views":{"<index>":{"form":"s","most":4,"groups":["1hof","2tl6gof"]}}}`, or null. */
    fun toJson(labels: List<String>): JSONObject? {
        val views = JSONObject()
        for ((i, o) in chosen(labels)) {
            var left = MAX_CARDS
            val groups = o.groups.map { g -> g.items.take(left).also { left -= it.size }.joinToString("", "${g.span}") { letters(it) } }
                // What's beside the rest stays beside it, also where one of the two is empty.
                .filter { it.length > 1 || o.form == Form.SIDEBAR }
            if (groups.any { it.length > 1 }) views.put("$i", JSONObject().put("form", FORMS.getValue(o.form)).put("most", o.most).put("groups", JSONArray(groups)))
        }
        if (views.length() == 0) return null
        return JSONObject().put("screen", JSONArray(listOf(screen.width, screen.height))).put("sidebar", sidebar).put("views", views).apply {
            fun hex(color: Int) = "#%06x".format(color and 0xFFFFFF)
            put("look", JSONObject().put("page", hex(look.page)).put("card", hex(look.card)).put("header", hex(look.header)).put("text", hex(look.text))
                .put("headerText", hex(look.headerText)).put("primary", hex(look.primary)).put("accent", hex(look.accent)).put("climate", hex(OutlineArt.CLIMATE)))
        }
    }

    /** Up to three columns of a letter per card, as Kiln drew them before it knew [toJson]. */
    fun columns(labels: List<String>): JSONObject? {
        val all = JSONObject()
        for ((i, o) in chosen(labels).take(CompatibilityChecks.MAX_DASHBOARDS)) old(o)?.let { all.put("$i", JSONArray(it)) }
        return all.takeIf { it.length() > 0 }
    }

    private fun chosen(labels: List<String>) = labels.withIndex().mapNotNull { (i, label) -> outlines[label]?.let { i to it } }
        .take(CompatibilityChecks.MAX_DASHBOARDS + 1)

    private fun letters(i: Item) = "${KINDS.getValue(i.kind)}${ABOUT.getValue(i.about)}${WIDTHS.getOrElse(i.columns - 1) { 'f' }}"

    private fun old(o: DashboardOutline): List<String>? {
        val groups = o.groups.map { g -> g.items.mapNotNull { OLD[it.kind] }.joinToString("").replace("oo", "2") }.filter { it.isNotEmpty() }
        return List(minOf(3, groups.size)) { c -> groups.filterIndexed { i, _ -> i % 3 == c }.joinToString("").take(6) }.takeIf { it.isNotEmpty() }
    }

    private companion object {
        /** More than Kiln's small picture has room for. */
        const val MAX_CARDS = 24
        /** One letter for each of up to 48 columns, but for 'f': [DashboardOutline.FULL]. */
        const val WIDTHS = "123456789abcdeghijklmnopqrstuvwxyzABCDEFGHIJKLMN"
        val FORMS = mapOf(Form.SECTIONS to "s", Form.MASONRY to "m", Form.PANEL to "p", Form.SIDEBAR to "b")
        val KINDS = mapOf(Kind.HEADING to 'h', Kind.TILE to 't', Kind.GRAPH to 'g', Kind.LIST to 'l', Kind.PICTURE to 'p', Kind.TEXT to 'x',
            Kind.DIAL to 'd', Kind.WEATHER to 'w', Kind.MEDIA to 'm', Kind.ROOM to 'r', Kind.BLANK to 'b')
        val ABOUT = mapOf(About.LIGHT to 'l', About.COVER to 'v', About.CLIMATE to 'c', About.MEDIA to 'm', About.LOCK to 'k', About.SWITCH to 's',
            About.POWER to 'p', About.CAMERA to 'a', About.WEATHER to 'w', About.PERSON to 'n', About.OTHER to 'o')
        /** Headings and blank cards had none: a Kiln that finds no letters shows its own art. */
        val OLD = mapOf(Kind.TILE to 'o', Kind.ROOM to 'o', Kind.GRAPH to 'g', Kind.LIST to 'e', Kind.TEXT to 'e', Kind.PICTURE to 'p', Kind.DIAL to 'd',
            Kind.WEATHER to 'w', Kind.MEDIA to 'm')
    }
}
