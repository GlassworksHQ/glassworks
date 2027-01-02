/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

/**
 * A strict JSON reader and writer for the package's small files (manifest.json, words/<lang>.json). Strict on purpose:
 * a key given twice, a lone surrogate, trailing text or nesting deeper than [MAX_DEPTH] is an error, so a signed file
 * can't be read two ways by two parsers. Numbers are whole numbers only; the format has no others. Objects keep
 * their order.
 */
internal object Json {
    const val MAX_DEPTH = 8

    class Error(message: String) : Exception(message)

    fun parse(text: String): Any? = Reader(text).run {
        ws()
        val v = value(0)
        ws()
        if (i != text.length) fail("text after the JSON value")
        v
    }

    /** [value] as compact JSON: a String, a whole number, a Boolean, null, a List or a Map with String keys. */
    fun write(value: Any?, out: StringBuilder = StringBuilder(), indent: String? = null, level: Int = 0): StringBuilder {
        fun nl(l: Int) { if (indent != null) { out.append('\n'); repeat(l) { out.append(indent) } } }
        when (value) {
            null -> out.append("null")
            is String -> quote(value, out)
            is Boolean, is Int, is Long -> out.append(value.toString())
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { n, v -> if (n > 0) out.append(','); if (indent != null) out.append(if (n > 0) " " else ""); write(v, out, indent, level + 1) }
                out.append(']')
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    nl(level + 1)
                    quote(k as String, out)
                    out.append(if (indent != null) ": " else ":")
                    write(v, out, indent, level + 1)
                }
                if (!first) nl(level)
                out.append('}')
            }
            else -> throw IllegalArgumentException("not a JSON value: ${value.javaClass.simpleName}")
        }
        return out
    }

    private fun quote(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) when {
            c == '"' -> out.append("\\\"")
            c == '\\' -> out.append("\\\\")
            c == '\n' -> out.append("\\n")
            c == '\t' -> out.append("\\t")
            c == '\r' -> out.append("\\r")
            c < ' ' -> out.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", c.code))
            else -> out.append(c)
        }
        out.append('"')
    }

    private class Reader(val s: String) {
        var i = 0

        fun fail(what: String): Nothing = throw Error("$what at character $i")

        fun ws() { while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++ }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("nested too deep")
            if (i >= s.length) fail("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else fail("unexpected '$c'")
            }
        }

        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail("unexpected text")
            i += word.length
            return v
        }

        fun num(): Long {
            val start = i
            if (s[i] == '-') i++
            if (i >= s.length || s[i] !in '0'..'9') fail("a bad number")
            if (s[i] == '0' && i + 1 < s.length && s[i + 1] in '0'..'9') fail("a number with a leading zero")
            while (i < s.length && s[i] in '0'..'9') i++
            if (i < s.length && (s[i] == '.' || s[i] == 'e' || s[i] == 'E')) fail("only whole numbers")
            return s.substring(start, i).toLongOrNull() ?: fail("a number out of range")
        }

        fun str(): String {
            i++ // "
            val b = StringBuilder()
            while (true) {
                if (i >= s.length) fail("an unclosed string")
                val c = s[i++]
                when {
                    c == '"' -> break
                    c == '\\' -> {
                        if (i >= s.length) fail("an unclosed string")
                        when (val e = s[i++]) {
                            '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000c'); 'n' -> b.append('\n')
                            'r' -> b.append('\r'); 't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("a bad \\u escape")
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: fail("a bad \\u escape")
                                b.append(code.toChar())
                                i += 4
                            }
                            else -> fail("a bad escape \\$e")
                        }
                    }
                    c < ' ' -> fail("a control character in a string")
                    else -> b.append(c)
                }
            }
            val out = b.toString()
            // Surrogates must come in pairs: a lone one has no meaning, and readers disagree on it.
            var k = 0
            while (k < out.length) {
                val c = out[k]
                if (Character.isHighSurrogate(c)) {
                    if (k + 1 >= out.length || !Character.isLowSurrogate(out[k + 1])) fail("a lone surrogate")
                    k += 2
                    continue
                }
                if (Character.isLowSurrogate(c)) fail("a lone surrogate")
                k++
            }
            return out
        }

        fun arr(depth: Int): List<Any?> {
            i++ // [
            val out = ArrayList<Any?>()
            ws()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                ws()
                out += value(depth + 1)
                ws()
                if (i >= s.length) fail("an unclosed array")
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return out
                    else -> { i--; fail("expected , or ]") }
                }
            }
        }

        fun obj(depth: Int): Map<String, Any?> {
            i++ // {
            val out = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("expected a key")
                val k = str()
                if (k in out) fail("the key \"${k.take(40)}\" twice")
                ws()
                if (i >= s.length || s[i] != ':') fail("expected :")
                i++
                ws()
                out[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("an unclosed object")
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return out
                    else -> { i--; fail("expected , or }") }
                }
            }
        }
    }
}
