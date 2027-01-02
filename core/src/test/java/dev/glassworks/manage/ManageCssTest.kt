/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.brand.Tokens
import dev.glassworks.theme.Themes
import dev.glassworks.web.PageShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A status chip looks the same wherever it sits (2026-11-15): on what was the Overview's Panes card, `.row span` beat
 * `.chip`, so the chip lost its inline-flex and gap, and its dot touched its word ("●Running"). A small
 * cascade over [ManagePages.MANAGE_CSS] (specificity, then order) for each place a chip is drawn, at desktop
 * and phone width.
 */
class ManageCssTest {

    @Test
    fun chipKeepsItsOwnStyleEverywhere() {
        val want = mapOf(
            "display" to "inline-flex",
            "gap" to "${Tokens.Chip.GAP}px",
            "font-size" to "${Tokens.Chip.TEXT}px",
            "color" to "var(--muted)",
        )
        val chip = El("span", "chip")
        // Ancestors from the outside in, as ManagePages draws them.
        val places = mapOf(
            "settings row" to listOf(El("section", "card", "list"), El("a", "row"), chip),
            "blueprint row" to listOf(El("div", "row", "bp"), El("div", "act"), chip),
            "state row" to listOf(El("div", "grp"), El("div", "sr"), El("div", "srn"), chip),
            "nav item" to listOf(El("nav"), El("a", "ni"), chip),
            "Overview legacy chip" to listOf(El("div", "hdr"), El("div"), El("div", "say"), El("p", "meta", "lgm"), El("span", "lg"), El("button", "chip")),
        )
        val all = rules(PAGE)
        for (phone in listOf(false, true)) {
            val rules = all.filter { phone || it.media?.contains("max-width") != true }
            for ((place, path) in places) for ((prop, value) in want) {
                assertEquals("$place, ${if (phone) "phone" else "desktop"}: $prop", value, computed(rules, path, prop))
            }
        }
    }

    /** A chip's dot is [Tokens.Chip.DOT] with only the chip's gap beside it, in the stylesheet the signed-in pages carry. */
    @Test
    fun chipDotKeepsItsSizeInEveryRow() {
        val dot = listOf(El("span", "chip"), El("i", "dot", "ok"))
        val places = mapOf(
            "settings row" to listOf(El("section", "card", "list"), El("a", "row")) + dot,
            "blueprint row" to listOf(El("div", "row", "bp"), El("div", "act")) + dot,
        )
        val all = rules(PAGE)
        for (phone in listOf(false, true)) {
            val rules = all.filter { phone || it.media?.contains("max-width") != true }
            for ((place, path) in places) {
                val at = "$place, ${if (phone) "phone" else "desktop"}"
                assertEquals("$at: width", "${Tokens.Chip.DOT}px", computed(rules, path, "width"))
                assertEquals("$at: height", "${Tokens.Chip.DOT}px", computed(rules, path, "height"))
                assertEquals("$at: margin", null, computed(rules, path, "margin-right"))
                assertEquals("$at: border", null, computed(rules, path, "border"))
            }
        }
    }

    /**
     * The phone's menu button styles its own summary only (2026-11-15): `.menu summary` also hit the nav's
     * "Off · 1" group inside the dropdown, squashing it into a 28 px column. Nothing in the dropdown takes a
     * `.menu` rule, and the hamburger keeps its look.
     */
    @Test
    fun menuButtonRulesStayOnTheButton() {
        val rules = rules(PAGE)
        val menu = listOf(El("header", "top"), El("details", "menu"))
        val button = menu + El("summary")
        assertEquals("28px", computed(rules, button, "width"))
        assertEquals("column", computed(rules, button, "flex-direction"))
        assertEquals("2px", computed(rules, button + El("span"), "height"))
        val nav = menu + El("div", "drop") + El("nav")
        val off = nav + El("details", "off") + El("summary")
        for (prop in listOf("width", "height", "flex-direction", "gap")) assertEquals("Off group's $prop", null, computed(rules, off, prop))
        assertEquals("flex", computed(rules, off, "display"))
        val inside = listOf(off, nav + El("h3"), nav + El("a", "ni") + El("span", "nt"), nav + El("details", "off") + El("a", "ni"),
            menu + El("div", "drop") + El("form", "who") + El("span") + El("span", "nm"))
        for (path in inside) {
            val hit = rules.filter { "menu" in it.selector && matches(it.selector, path) }.map { it.selector }
            assertEquals("${path.last().tag} in the dropdown", emptyList<String>(), hit)
        }
    }

    /** A finger needs 44 px: the menu button has them around its two lines, without moving anything, and so has each row. */
    @Test
    fun thePhonesMenuIsLargeEnoughForAFinger() {
        val rules = rules(PAGE)
        val button = listOf(El("header", "top"), El("details", "menu"), El("summary"))
        fun px(prop: String) = computed(rules, button, prop)!!.split(" ").map { it.removeSuffix("px").toInt() }
        val (tall, wide) = px("padding")
        assertEquals("content-box", computed(rules, button, "box-sizing"))
        assertEquals(44, px("height").single() + 2 * tall)
        assertEquals(44, px("width").single() + 2 * wide)
        assertEquals("the header keeps its height", listOf(-tall, -wide), px("margin"))
        val drop = listOf(El("header", "top"), El("details", "menu"), El("div", "drop"))
        val rows = listOf(listOf(El("nav"), El("a", "ni")), listOf(El("nav"), El("details", "off"), El("summary")), listOf(El("form", "who"), El("button")))
        for (row in rows) assertEquals(row.last().tag, "44px", computed(rules, drop + row, "min-height"))
    }

    /** #29: the Legacy chip's limits stay hidden until hover, focus or a tap; then they sit under the chip, above the page. */
    @Test
    fun legacyTipIsHiddenAtRest() {
        val all = rules(PAGE)
        val tip = listOf(El("div", "hdr"), El("div", "say"), El("p", "meta", "lgm"), El("span", "lg"), El("span", "tip"))
        for (phone in listOf(false, true)) {
            val rules = all.filter { phone || it.media?.contains("max-width") != true }
            assertEquals("display, ${if (phone) "phone" else "desktop"}", "none", computed(rules, tip, "display"))
            assertEquals("absolute", computed(rules, tip, "position"))
        }
        assertEquals("relative", computed(all, listOf(El("p", "meta", "lgm")), "position"))
    }

    /** "Home Assistant & Dashboard" is wider than the sidebar in some languages: it takes a second line, as on the panel. */
    @Test
    fun longNamesInTheMenuWrapInsteadOfBeingCut() {
        val name = listOf(El("nav"), El("a", "ni"), El("span", "nt"))
        val rules = rules(PAGE)
        for (prop in listOf("white-space", "text-overflow", "overflow")) assertEquals(prop, null, computed(rules, name, prop))
    }

    /** Uplight (#4449): only the lamp glows, nothing has a drop shadow, and status colors stay on their dots. */
    @Test
    fun nothingButTheLampGlows() {
        val rules = rules(PAGE)
        val shadow = rules.filter { it.decls["box-shadow"]?.let { v -> v != "none" && !v.startsWith("0 0 0") && !v.startsWith("inset") } == true }.map { it.selector }
        assertEquals(listOf(".lamp::after"), shadow)
        for (lit in listOf("--amber", "--green")) {
            val on = rules.filter { r -> r.decls.any { (p, v) -> p in listOf("background", "border", "border-color") && lit in v } && !r.selector.contains("dot") && !r.selector.endsWith("::before") }
            assertEquals("$lit off a dot", emptyList<String>(), on.map { it.selector })
        }
        // Daylight has no glow: the slit is a line, longer the higher the lamp.
        val day = rules.filter { it.media?.contains("light") == true }
        assertEquals("none", computed(day, listOf(El("div", "lamp"), El("after")), "box-shadow", pseudoElement = ".lamp::after"))
    }

    /** With the system's own colors, a picked tab and a switch that's on are the system's, whatever style comes later. */
    @Test
    fun whatIsOnShowsInTheSystemsColors() {
        val rules = rules(PAGE + ManagePages.PANELS_CSS).filter { it.media == null || "forced-colors" in it.media }
        val html = El("html")
        for (on in listOf(listOf(html, El("button", "pc", "on")), listOf(html, El("button", "tg", "on")), listOf(html, El("nav"), El("a", "ni", "on")))) {
            assertEquals(on.last().classes.toString(), "Highlight", computed(rules, on, "background"))
        }
        assertEquals("HighlightText", computed(rules, listOf(html, El("button", "tg", "on"), El("i")), "background"))
        assertEquals("ButtonText", computed(rules, listOf(html, El("button", "tg", "mix"), El("i")), "background"))
    }

    /** The keyboard's focus ring: sky is under 2:1 on the ground by day, so every ring is sky ink. Kiln's: focus-ring.test.ts. */
    @Test
    fun theFocusRingStandsOutByDayToo() {
        val usb = ManagePages::class.java.getResourceAsStream("/dev/glassworks/manage/usb.html")!!.use { it.readBytes().toString(Charsets.UTF_8) }
        val css = PageShell.qrPage("", "", "", PageShell.Look.START) + PAGE + ManagePages.PANELS_CSS + ManageAppearance.CSS + ManageStage.CSS + usb
        val rings = Regex("""outline(?:-color)?:[^;}]*var\((--[\w-]+)\)""").findAll(css).map { it.groupValues[1] }.toList()
        assertTrue("rings found: ${rings.size}", rings.size > 10)
        assertEquals(setOf("--ink-sky"), rings.toSet())
        for (t in listOf(Tokens.DAY, Tokens.NIGHT)) for (ground in listOf(t.bg, t.bg2)) {
            assertTrue("${t.inkSky.css} on ${ground.css}", Themes.contrast(t.inkSky.argb, ground.argb) >= 3)
        }
        assertTrue("why it isn't sky by day", Themes.contrast(Tokens.SKY.argb, Tokens.DAY.bg.argb) < 2)
    }

    /** The cascade keeps up with the stylesheet: a row's text still gets its own look. */
    @Test
    fun rowTextStillStyled() {
        val rules = rules(PAGE).filter { it.media == null }
        val detail = listOf(El("a", "row"), El("div"), El("span"))
        assertEquals("block", computed(rules, detail, "display"))
        assertEquals("15px", computed(rules, detail, "font-size"))
    }

    /** The pending client approval card's verification code stays clear of DIALOG_CSS's `.code` input boxes. */
    @Test
    fun pendingClientCardStylesStayIsolatedFromCodeDialog() {
        val all = rules(PAGE)
        val desktop = all.filter { it.media == null }
        val vcode = listOf(El("section", "ask"), El("div", "grid"), El("div", "vcode"))
        assertEquals("right", computed(desktop, vcode, "text-align"))
        assertEquals(null, computed(desktop, vcode, "display"))
        val codeEl = vcode + El("code")
        assertEquals("all", computed(desktop, codeEl, "user-select"))
        assertEquals("anywhere", computed(desktop, codeEl, "overflow-wrap"))
        val heading = listOf(El("section", "ask"), El("h2"))
        assertEquals("anywhere", computed(desktop, heading, "overflow-wrap"))
        assertEquals("isolate", computed(desktop, heading + El("bdi", "nm"), "unicode-bidi"))
        val phone = all.filter { it.media == null || it.media.contains("max-width:900px") }
        assertEquals("left", computed(phone, vcode, "text-align"))
        assertEquals("-1", computed(phone, vcode, "order"))
    }

    private companion object {
        /** What the signed-in pages carry. */
        val PAGE = ManagePages.MANAGE_CSS + ManagePages.LAMP_CSS + ManagePages.DIALOG_CSS
    }

    private class El(val tag: String, vararg classes: String) {
        val classes = classes.toSet()
    }

    private class Rule(val selector: String, val decls: Map<String, String>, val media: String?, val order: Int)

    /** The winning value of [prop] on the last element of [path]: !important, then specificity, then order. */
    private fun computed(rules: List<Rule>, path: List<El>, prop: String, pseudoElement: String? = null): String? = rules
        .filter { prop in it.decls && if (pseudoElement != null) it.selector == pseudoElement else matches(it.selector, path) }
        .maxWithOrNull(compareBy<Rule>({ it.decls[prop]!!.endsWith("!important") }, { specificity(it.selector) }, { it.order }))
        ?.decls?.get(prop)?.removeSuffix("!important")

    private fun rules(css: String, media: String? = null, out: MutableList<Rule> = mutableListOf()): List<Rule> {
        var i = 0
        while (true) {
            val open = css.indexOf('{', i).takeIf { it >= 0 } ?: break
            val head = css.substring(i, open).trim()
            if (head.startsWith("@")) {
                var depth = 1
                var j = open + 1
                while (depth > 0) { if (css[j] == '{') depth++ else if (css[j] == '}') depth--; j++ }
                // A keyframe's steps (from, 50%) are no selectors.
                if (head.startsWith("@media")) rules(css.substring(open + 1, j - 1), head, out)
                i = j
            } else {
                val close = css.indexOf('}', open)
                val decls = css.substring(open + 1, close).split(';').filter { ':' in it }
                    .associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
                for (sel in head.split(',')) out += Rule(sel.trim(), decls, media, out.size)
                i = close + 1
            }
        }
        return out
    }

    private fun parts(selector: String) = selector.replace(">", " > ").trim().split(Regex("\\s+"))

    private fun matches(selector: String, path: List<El>): Boolean {
        val p = parts(selector)
        return compound(p.last(), path.last()) && ancestors(p.dropLast(1), path.dropLast(1))
    }

    /** The rest of the selector, right to left, against the element's ancestors (innermost last). */
    private fun ancestors(sel: List<String>, up: List<El>): Boolean {
        if (sel.isEmpty()) return true
        if (sel.last() == ">") {
            val parent = up.lastOrNull() ?: return false
            return compound(sel[sel.size - 2], parent) && ancestors(sel.dropLast(2), up.dropLast(1))
        }
        return up.indices.reversed().any { k -> compound(sel.last(), up[k]) && ancestors(sel.dropLast(1), up.subList(0, k)) }
    }

    private val pseudo = Regex(""":([\w-]+)(?:\(([^)]*)\))?""")

    private fun compound(c: String, el: El): Boolean {
        if ("::" in c || '[' in c) return false
        val base = c.replace(pseudo, "")
        val tag = base.substringBefore('.')
        if (tag.isNotEmpty() && tag != "*" && tag != el.tag) return false
        if (!base.split('.').drop(1).all { it in el.classes }) return false
        return pseudo.findAll(c).all { m ->
            when (m.groupValues[1]) {
                "not" -> !compound(m.groupValues[2], el)
                "first-child", "last-child" -> true // the chip's siblings don't matter here: may match
                else -> false // :hover, :focus-visible, :disabled: not the resting look
            }
        }
    }

    /** (classes and pseudo-classes, tags), ids unused. */
    private fun specificity(selector: String): Int = parts(selector).filter { it != ">" }.sumOf { c ->
        val not = pseudo.findAll(c).filter { it.groupValues[1] == "not" }.sumOf { specificity(it.groupValues[2]) }
        val other = pseudo.findAll(c).count { it.groupValues[1] != "not" }
        val base = c.replace(pseudo, "")
        val tag = if (base.substringBefore('.').let { it.isNotEmpty() && it != "*" }) 1 else 0
        not + (base.count { it == '.' } + other) * 100 + tag
    }
}
