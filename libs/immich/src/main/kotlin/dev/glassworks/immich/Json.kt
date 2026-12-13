/* SPDX-License-Identifier: MIT */

package dev.glassworks.immich

/**
 * A small JSON reader for Immich's answers: objects become Maps, arrays Lists, numbers Long or Double. Strict about
 * syntax (trailing text, a key given twice and nesting deeper than [MAX_DEPTH] are errors), so a broken answer fails
 * here and never half-reads. JSON writing isn't needed beyond [quote].
 */
internal object Json {
    const val MAX_DEPTH = 32

    class Error(message: String) : Exception(message)

    fun parse(text: String): Any? = Reader(text).run {
        ws()
        val v = value(0)
        ws()
        if (i != s.length) fail("text after the JSON value")
        v
    }

    /** [s] as a JSON string. */
    fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    private class Reader(val s: String) {
        var i = 0

        fun fail(what: String): Nothing = throw Error("$what at character $i")

        fun ws() { while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++ }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("nested too deep")
            if (i >= s.length) fail("end of text")
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> num()
            }
        }

        fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) fail("not JSON")
            i += w.length
            return v
        }

        fun obj(depth: Int): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("a key")
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail("':'")
                i++
                ws()
                if (out.containsKey(k)) fail("the key $k twice")
                out[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("end of text")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return out }
                    else -> fail("',' or '}'")
                }
            }
        }

        fun arr(depth: Int): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            ws()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                ws()
                out += value(depth + 1)
                ws()
                if (i >= s.length) fail("end of text")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return out }
                    else -> fail("',' or ']'")
                }
            }
        }

        fun str(): String {
            i++
            val b = StringBuilder()
            while (true) {
                if (i >= s.length) fail("an unclosed string")
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("an unfinished escape")
                        when (val e = s[i++]) {
                            '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000c'); 'n' -> b.append('\n')
                            'r' -> b.append('\r'); 't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("an unfinished \\u escape")
                                val hex = s.substring(i, i + 4)
                                // Four hex digits: toInt(16) alone would take a sign, as in "-001".
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("a bad \\u escape")
                                b.append(hex.toInt(16).toChar())
                                i += 4
                            }
                            else -> fail("the escape \\$e")
                        }
                    }
                    c < ' ' -> fail("a control character in a string")
                    else -> b.append(c)
                }
            }
        }

        fun num(): Any {
            val start = i
            if (i < s.length && s[i] == '-') i++
            while (i < s.length && s[i].isDigit()) i++
            var fraction = false
            if (i < s.length && s[i] == '.') { fraction = true; i++; while (i < s.length && s[i].isDigit()) i++ }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                fraction = true
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                while (i < s.length && s[i].isDigit()) i++
            }
            val text = s.substring(start, i)
            if (text.isEmpty() || text == "-") fail("not JSON")
            return if (fraction) text.toDoubleOrNull() ?: fail("a bad number") else text.toLongOrNull() ?: text.toDoubleOrNull() ?: fail("a bad number")
        }
    }
}
