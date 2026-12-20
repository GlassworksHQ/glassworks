/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * A JSON array of strings, read without org.json (Android's own isn't there in a shard's plain unit tests).
 * Only what [Setting.list] needs: anything else is null.
 */
internal object StringArray {
    /** [raw]'s strings, or null when it isn't a JSON array of strings. */
    fun parse(raw: String): List<String>? {
        var i = 0
        fun ws() { while (i < raw.length && raw[i].isWhitespace()) i++ }
        fun string(): String? {
            if (i >= raw.length || raw[i] != '"') return null
            i++
            val out = StringBuilder()
            while (i < raw.length) {
                val c = raw[i++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (i >= raw.length) return null
                        when (val e = raw[i++]) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (i + 4 > raw.length) return null
                                out.append(raw.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: return null)
                                i += 4
                            }
                            else -> return null
                        }
                    }
                    c < ' ' -> return null
                    else -> out.append(c)
                }
            }
            return null
        }
        ws()
        if (i >= raw.length || raw[i] != '[') return null
        i++
        val items = ArrayList<String>()
        ws()
        if (i < raw.length && raw[i] == ']') { i++; ws(); return if (i == raw.length) items else null }
        while (true) {
            ws()
            items += string() ?: return null
            ws()
            if (i >= raw.length) return null
            when (raw[i++]) {
                ',' -> continue
                ']' -> { ws(); return if (i == raw.length) items else null }
                else -> return null
            }
        }
    }
}
