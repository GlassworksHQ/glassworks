/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import dev.glassworks.shard.format.ShardRefusal.Kind

/**
 * A shard's words: `words/<lang>.json`, one catalog per language in the format every Glassworks catalog uses
 * (docs/i18n.md): a flat JSON object of keys to messages in Glassworks' ICU MessageFormat subset, English as the
 * source.
 *
 * ```json
 * { "hello.title": "Hello", "hello.waves": "{count, plural, one {# wave} other {# waves}}" }
 * ```
 *
 * The subset: an argument `{name}`, a number `{n, number}`, `{n, plural, =0 {…} one {# …} other {…}}` and
 * `{x, select, a {…} other {…}}`. `other` is required. Apostrophes follow ICU's default: `''` is one, and a single one
 * quotes only before `{`, `}`, or `#` in a plural, so "don't" needs no escaping. The panel formats them with the same
 * formatter panes use.
 */
public object ShardWords {
    /** The most keys one catalog may have. */
    public const val MAX_KEYS: Int = 2000

    /** The longest message, in characters. */
    public const val MAX_MESSAGE: Int = 2000

    /** The language every shard has: the source its other languages translate. */
    public const val SOURCE: String = "en"

    private val KEY = Regex("^[a-z0-9_]+(\\.[a-zA-Z0-9_-]+)*$")
    private val LANG = Regex("^[a-z]{2,3}(-[A-Za-z0-9]{2,8}){0,2}$")
    private val PLURAL_KEYS = setOf("zero", "one", "two", "few", "many", "other")
    private val EXACT = Regex("=\\d+")

    /** Whether [tag] can name a words file: a language tag like `de`, `pt-BR` or `zh-Hans`. */
    public fun isLanguage(tag: String): Boolean = tag.length <= 20 && LANG.matches(tag)

    /**
     * The catalog in [text], [language]'s words file. Each message is checked against the subset. Throws
     * [ShardRefusal] ([ShardRefusal.Kind.WORDS]).
     */
    public fun parse(language: String, text: String): Map<String, String> {
        val file = "words/$language.json"
        fun bad(what: String): Nothing = refuse(Kind.WORDS, "$file: $what")
        val o = try {
            Json.parse(text)
        } catch (e: Json.Error) {
            bad("not valid JSON (${e.message})")
        } as? Map<*, *> ?: bad("not a JSON object")
        if (o.size > MAX_KEYS) bad("more than $MAX_KEYS keys")
        val out = LinkedHashMap<String, String>()
        for ((k, v) in o) {
            k as String
            if (!KEY.matches(k) || k.length > 120) bad("\"${k.take(40)}\" isn't a key (like hello.title)")
            if (v !is String) bad("$k must be a string")
            if (v.length > MAX_MESSAGE) bad("$k is longer than $MAX_MESSAGE characters")
            try {
                arguments(v)
            } catch (e: IllegalArgumentException) {
                bad("$k: ${e.message}")
            }
            out[k] = v
        }
        return out
    }

    /**
     * Checks a shard's catalogs together: English is there, and each other language has only keys English has, with
     * the same arguments. Throws [ShardRefusal] ([ShardRefusal.Kind.WORDS]).
     */
    public fun checkAll(catalogs: Map<String, Map<String, String>>) {
        val en = catalogs[SOURCE] ?: refuse(Kind.WORDS, "no words/$SOURCE.json: English is every shard's source language")
        for ((lang, words) in catalogs) {
            if (lang == SOURCE) continue
            for ((k, v) in words) {
                val source = en[k] ?: refuse(Kind.WORDS, "words/$lang.json: $k isn't in words/$SOURCE.json")
                if (arguments(v) != arguments(source)) refuse(Kind.WORDS, "words/$lang.json: $k uses other arguments than English")
            }
        }
    }

    /**
     * The argument names [message] uses, nested ones too (`#` aside). Throws [IllegalArgumentException], with where,
     * when [message] isn't in the subset.
     */
    public fun arguments(message: String): Set<String> = LinkedHashSet<String>().also { Check(message, it).message(nested = false, inPlural = false) }

    private class Check(private val src: String, private val args: MutableSet<String>) {
        private var i = 0

        private fun fail(what: String): Nothing = throw IllegalArgumentException("$what at $i")

        private fun ws() { while (i < src.length && src[i].isWhitespace()) i++ }

        private fun word(): String {
            val start = i
            while (i < src.length && !src[i].isWhitespace() && src[i] != ',' && src[i] != '{' && src[i] != '}') i++
            if (i == start) fail("expected a name")
            return src.substring(start, i)
        }

        /** Text and arguments to the end, or (nested) to the `}` that closes an option, which it leaves. */
        fun message(nested: Boolean, inPlural: Boolean) {
            while (i < src.length) {
                val c = src[i]
                when {
                    c == '\'' -> quote(inPlural)
                    c == '}' -> if (nested) return else fail("unmatched }")
                    c == '{' -> argument(inPlural)
                    else -> i++
                }
            }
            if (nested) fail("unclosed {")
        }

        private fun quote(inPlural: Boolean) {
            val next = src.getOrNull(i + 1)
            if (next == '\'') { i += 2; return }
            if (next == '{' || next == '}' || (inPlural && next == '#')) {
                i++
                while (true) {
                    if (i >= src.length) fail("unclosed quote")
                    if (src[i] == '\'') {
                        if (src.getOrNull(i + 1) == '\'') { i += 2; continue }
                        i++
                        return
                    }
                    i++
                }
            }
            i++
        }

        private fun argument(inPlural: Boolean) {
            i++ // {
            ws()
            val name = word()
            args += name
            ws()
            if (src.getOrNull(i) == '}') { i++; return }
            if (src.getOrNull(i) != ',') fail("expected , or }")
            i++
            ws()
            val type = word()
            ws()
            if (type == "number") {
                if (src.getOrNull(i) != '}') fail("a number takes no style")
                i++
                return
            }
            if (type != "plural" && type != "select") fail("unknown type $type")
            if (src.getOrNull(i) != ',') fail("expected ,")
            i++
            val plural = type == "plural"
            val seen = HashSet<String>()
            while (true) {
                ws()
                if (src.getOrNull(i) == '}') { i++; break }
                if (i >= src.length) fail("unclosed {")
                val word = word()
                if (plural && word !in PLURAL_KEYS && !EXACT.matches(word)) fail("not a plural form: $word")
                val key = if (plural && EXACT.matches(word)) "=" + word.substring(1).trimStart('0').ifEmpty { "0" } else word
                if (!seen.add(key)) fail("$key twice")
                ws()
                if (src.getOrNull(i) != '{') fail("expected {")
                i++
                message(nested = true, inPlural = plural || inPlural)
                i++ // }
            }
            if ("other" !in seen) fail("$type needs other")
        }
    }
}
