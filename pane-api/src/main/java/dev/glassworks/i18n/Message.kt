/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import java.util.concurrent.ConcurrentHashMap

/** A message that isn't in the subset [Message] reads, with where it went wrong. */
class MessageError(what: String, val source: String, val at: Int) : IllegalArgumentException("$what at $at in \"$source\"")

/**
 * One catalog text in the ICU MessageFormat subset every Glassworks catalog uses: an argument `{name}`, a number
 * `{n, number}`, `{n, plural, =0 {…} one {# …} other {# …}}` and `{x, select, a {…} other {…}}`. Nothing else.
 *
 * The web apps read the same subset (kiln/packages/i18n/src/message.ts) and both pass the cases in
 * tools/i18n/message-vectors.json, so a message says the same on the panel and in a browser:
 *
 * - A plural picks `=N` first (`=01` is `=1`), then the language's CLDR category ([PluralRules]), then `other`. `#` is the number in
 *   the language's grouping ("1,200", "1.200"); outside a plural it is plain text, and it still works in a select
 *   inside a plural. `other` is required; an option given twice, or a plural key that isn't a CLDR category or `=N`,
 *   is an error.
 * - `{name}` prints the value as it is: a whole number with no grouping ("1200"), as the code printed it before.
 * - A missing argument prints as `{name}`.
 * - Apostrophes follow ICU's default (DOUBLE_OPTIONAL): `''` is one apostrophe, and a single one starts quoted text
 *   only before `{`, `}`, or `#` inside a plural. So English like "don't" needs no escaping.
 *
 * Parsing is done once per text ([parse] caches). [format] is safe on any thread.
 */
class Message private constructor(val source: String, private val nodes: List<Node>) {

    private sealed interface Node
    private class Text(val text: String) : Node
    private class Arg(val name: String) : Node
    private class Num(val name: String) : Node
    private object Pound : Node
    private class Choice(val plural: Boolean, val name: String, val options: Map<String, List<Node>>) : Node

    /** The text with [args] filled in, plurals and numbers in [language]'s rules (a tag from languages.json). */
    fun format(args: Map<String, Any?> = emptyMap(), language: String = "en"): String =
        StringBuilder().also { render(nodes, args, language, null, it) }.toString()

    /** The argument names the text uses (`#` aside), nested ones too: a translation must use the same ones. */
    val arguments: Set<String> by lazy { LinkedHashSet<String>().also { walk(nodes, it) } }

    /** The option keys of each plural in the text, in order, for checking a translation's forms. */
    val pluralForms: List<Set<String>> by lazy { ArrayList<Set<String>>().also { plurals(nodes, it) } }

    private fun walk(nodes: List<Node>, into: MutableSet<String>) {
        for (n in nodes) when (n) {
            is Arg -> into += n.name
            is Num -> into += n.name
            is Choice -> { into += n.name; n.options.values.forEach { walk(it, into) } }
            else -> Unit
        }
    }

    private fun plurals(nodes: List<Node>, into: MutableList<Set<String>>) {
        for (n in nodes) if (n is Choice) {
            if (n.plural) into += n.options.keys
            n.options.values.forEach { plurals(it, into) }
        }
    }

    private fun render(nodes: List<Node>, args: Map<String, Any?>, language: String, n: Double?, out: StringBuilder) {
        for (node in nodes) when (node) {
            is Text -> out.append(node.text)
            is Arg -> args[node.name].let { if (it == null) out.append('{').append(node.name).append('}') else out.append(plain(it)) }
            is Num -> args[node.name].let { if (it == null) out.append('{').append(node.name).append('}') else out.append(number(toNumber(it), language)) }
            Pound -> if (n == null) out.append('#') else out.append(number(n, language))
            is Choice -> {
                val raw = args[node.name]
                if (node.plural) {
                    if (raw == null) { out.append('{').append(node.name).append('}'); continue }
                    val v = toNumber(raw)
                    val pick = node.options["=" + plain(v)] ?: node.options[PluralRules.select(language, v)] ?: node.options.getValue("other")
                    render(pick, args, language, v, out)
                } else {
                    val pick = raw?.let { node.options[plain(it)] } ?: node.options.getValue("other")
                    render(pick, args, language, n, out)
                }
            }
        }
    }

    companion object {
        private val PLURAL_KEYS = setOf("zero", "one", "two", "few", "many", "other")
        private val EXACT = Regex("=\\d+")
        private val parsed = ConcurrentHashMap<String, Message>()

        /** [source] parsed, or a [MessageError] when it isn't in the subset. */
        fun parse(source: String): Message = parsed[source] ?: Message(source, Parser(source).message(nested = false, inPlural = false))
            .also { if (parsed.size < 4096) parsed[source] = it }

        /** A value as `String(v)` prints it on the web: a whole number without ".0". */
        internal fun plain(v: Any): String = when (v) {
            is Double -> if (v % 1.0 == 0.0 && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
            is Float -> plain(v.toDouble())
            else -> v.toString()
        }

        private fun toNumber(v: Any): Double = when (v) {
            is Number -> v.toDouble()
            else -> v.toString().trim().toDoubleOrNull() ?: Double.NaN
        }

        /** [v] as `Intl.NumberFormat(language)` prints it ([Languages.Info.number]). */
        internal fun number(v: Double, language: String): String = Languages.of(language).number(v)
    }

    private class Parser(private val src: String) {
        private var i = 0

        private fun fail(what: String): Nothing = throw MessageError(what, src, i)

        private fun ws() { while (i < src.length && src[i].isWhitespace()) i++ }

        private fun word(): String {
            val start = i
            while (i < src.length && !src[i].isWhitespace() && src[i] != ',' && src[i] != '{' && src[i] != '}') i++
            if (i == start) fail("expected a name")
            return src.substring(start, i)
        }

        /** Text and arguments up to the end, or (nested) up to the `}` that closes this option, which it leaves. */
        fun message(nested: Boolean, inPlural: Boolean): List<Node> {
            val out = ArrayList<Node>()
            val text = StringBuilder()
            fun flush() { if (text.isNotEmpty()) { out += Text(text.toString()); text.setLength(0) } }
            while (i < src.length) {
                val c = src[i]
                if (c == '\'') {
                    val next = src.getOrNull(i + 1)
                    if (next == '\'') { text.append('\''); i += 2; continue }
                    if (next == '{' || next == '}' || (inPlural && next == '#')) {
                        i++
                        while (true) {
                            if (i >= src.length) fail("unclosed quote")
                            val q = src[i]
                            if (q == '\'') {
                                if (src.getOrNull(i + 1) == '\'') { text.append('\''); i += 2; continue }
                                i++
                                break
                            }
                            text.append(q)
                            i++
                        }
                        continue
                    }
                    text.append(c); i++
                    continue
                }
                if (c == '}') {
                    if (nested) { flush(); return out }
                    fail("unmatched }")
                }
                if (c == '#' && inPlural) { flush(); out += Pound; i++; continue }
                if (c == '{') { flush(); out += argument(inPlural); continue }
                text.append(c); i++
            }
            if (nested) fail("unclosed {")
            flush()
            return out
        }

        private fun argument(inPlural: Boolean): Node {
            i++ // {
            ws()
            val name = word()
            ws()
            if (src.getOrNull(i) == '}') { i++; return Arg(name) }
            if (src.getOrNull(i) != ',') fail("expected , or }")
            i++
            ws()
            val type = word()
            ws()
            if (type == "number") {
                if (src.getOrNull(i) != '}') fail("a number takes no style")
                i++
                return Num(name)
            }
            if (type != "plural" && type != "select") fail("unknown type $type")
            if (src.getOrNull(i) != ',') fail("expected ,")
            i++
            val plural = type == "plural"
            val options = LinkedHashMap<String, List<Node>>()
            while (true) {
                ws()
                if (src.getOrNull(i) == '}') { i++; break }
                if (i >= src.length) fail("unclosed {")
                val word = word()
                if (plural && word !in PLURAL_KEYS && !EXACT.matches(word)) fail("not a plural form: $word")
                // `=01` is `=1`: the same selector, so both in one plural is a duplicate.
                val key = if (plural && EXACT.matches(word)) "=" + word.substring(1).trimStart('0').ifEmpty { "0" } else word
                if (key in options) fail("$key twice")
                ws()
                if (src.getOrNull(i) != '{') fail("expected {")
                i++
                options[key] = message(nested = true, inPlural = plural || inPlural)
                i++ // }
            }
            if ("other" !in options) fail("$type needs other")
            return Choice(plural, name, options)
        }
    }
}
