/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.icons

import java.io.Reader
import java.util.Locale

/** An icon's `d` ([path]) and the part of the plane it's drawn in: [x], [y], [width], [height]. */
internal data class SetIcon(val path: String, val x: Float, val y: Float, val width: Float, val height: Float)

/**
 * Reads icons out of an icon set's script as text (#3350): the sets people load (`phu:`, `hue:`) are tables of names and
 * paths. Nothing is run or evaluated. An entry is `name: [0, 0, 24, 24, "M…"]` or `name: {path: "M…", viewBox: "…"}`, its
 * name quoted or not; what looks otherwise isn't read.
 *
 * The text is anybody's. Every quote and every word is looked at as the start of a name by itself, so nothing before it
 * (an apostrophe in a comment) can mislead the rest. What's looked at from there is limited ([MAX_ENTRY]), and so is how
 * often one name is tried: the time grows with the text's length, whatever is in it. The text goes by in a window, so its
 * length costs no memory. Names are compared in lower case, as Vitro asks for them.
 */
internal object IconSetText {
    /** The longest text read (custom-brand-icons was one file of 7 MB until late 2026), and the longest path taken. */
    const val MAX_TEXT = 8 shl 20
    const val MAX_PATH = 128 shl 10

    /**
     * What a text has: which of the sets asked about it [registers], its [icons] by name, and for a set in several files
     * the file beside its script that has an icon ([files]).
     */
    class Found(val registers: Set<String>, val icons: Map<String, SetIcon>, val files: Map<String, String>)

    /**
     * Reads [text] to its end for the icons [names] (without their prefix, in lower case; the first entry that can be read
     * counts), and for the registration of [prefixes]: `customIcons.phu`, `customIcons["phu"]`, or in `customIconsets`. Null
     * for a text over [MAX_TEXT]. Throws what [text] throws.
     */
    fun read(text: Reader, prefixes: Set<String>, names: Set<String>): Found? {
        val pass = Pass(prefixes, names)
        val window = CharArray(2 * MAX_ENTRY)
        var length = 0
        var total = 0
        var at = 0
        while (true) {
            val n = text.read(window, length, window.size - length)
            if (n >= 0) {
                length += n
                total += n
                if (total > MAX_TEXT) return null
                if (length < window.size) continue
            }
            // An entry that starts before this is whole in the window.
            val end = if (n < 0) length else length - MAX_ENTRY
            val scan = Scan(window, length)
            while (at < end) pass.look(scan, at++)
            if (n < 0) return pass.found()
            // The character before the next is kept: a word doesn't start in the middle.
            window.copyInto(window, 0, end - 1, length)
            length -= end - 1
            at = 1
        }
    }

    /** One text's reading: what was found so far, and how often each name was tried. */
    private class Pass(private val prefixes: Set<String>, private val names: Set<String>) {
        private val registers = HashSet<String>()
        private val icons = HashMap<String, SetIcon>()
        private val tries = HashMap<String, Int>()
        private var list: List<String> = emptyList()
        private val places = HashMap<String, Int>()

        fun look(scan: Scan, at: Int) {
            scan.from(at)
            when {
                scan.nameStarts() -> {
                    if (registers.size < prefixes.size) {
                        registration(scan)?.lowercase(Locale.ROOT)?.let { if (it in prefixes) registers += it }
                        scan.from(at)
                    }
                    val name = scan.key()
                    if (name != null && name in names && name !in icons) entry(scan, name)
                }
                list.isEmpty() && scan.take("[") -> list = files(scan)
            }
        }

        private fun entry(scan: Scan, name: String) {
            val tried = (tries[name] ?: 0) + 1
            tries[name] = tried
            if (tried > MAX_TRIES) return
            val value = scan.at
            val icon = icon(scan)
            if (icon != null) {
                icons[name] = icon
            } else if (name !in places) {
                scan.at = value
                scan.index()?.let { places[name] = it }
            }
        }

        /** The set registered here, or null. */
        private fun registration(scan: Scan): String? {
            if (!scan.take("customIcons")) return null
            scan.take("ets")
            scan.space()
            if (scan.take(".")) return scan.word()
            if (!scan.take("[")) return null
            scan.space()
            return scan.string(MAX_NAME)
        }

        fun found() = Found(
            registers, icons,
            places.filterKeys { it !in icons }.mapNotNull { (name, place) -> list.getOrNull(place)?.let { name to it } }.toMap(),
        )
    }

    /** The entry [scan] is at, or null. */
    private fun icon(scan: Scan): SetIcon? = when {
        scan.take("[") -> listed(scan)
        scan.take("{") -> keyed(scan)
        else -> null
    }

    /** The rest of `[0, 0, 24, 24, "…"]`. Another path after it is a second tone, which isn't drawn. */
    private fun listed(scan: Scan): SetIcon? {
        val box = ArrayList<Float>(4)
        repeat(4) {
            scan.space()
            box += scan.number() ?: return null
            scan.space()
            if (!scan.take(",")) return null
        }
        scan.space()
        val path = scan.string(MAX_PATH)
        scan.space()
        if (scan.take(",")) scan.space()
        return if (scan.take("]")) icon(path, box) else null
    }

    /** The rest of `{path: "…", viewBox: "…", keywords: ["…"]}`, its parts in any order. */
    private fun keyed(scan: Scan): SetIcon? {
        var path: String? = null
        var box: List<Float>? = DEFAULT_BOX
        repeat(MAX_PARTS) {
            scan.space()
            if (scan.take("}")) return icon(path, box)
            when (scan.key() ?: return null) {
                "path" -> path = scan.string(MAX_PATH) ?: return null
                "viewbox" -> box = numbers(scan.string(MAX_NAME) ?: return null)
                "secondarypath" -> if (scan.string(MAX_PATH) != "") return null
                else -> if (!scan.skipPlain()) return null
            }
            scan.space()
            if (!scan.take(",")) return if (scan.take("}")) icon(path, box) else null
        }
        return null
    }

    private fun icon(path: String?, box: List<Float>?): SetIcon? {
        if (path == null || box == null || box.size != 4 || box.any { it !in -MAX_SIDE..MAX_SIDE } || box[2] <= 0f || box[3] <= 0f) return null
        val d = path.trim()
        if (!d.startsWith("m", ignoreCase = true) || !d.all { it in PATH || it == ' ' || it == '\n' || it == '\r' || it == '\t' }) return null
        return SetIcon(d, box[0], box[1], box[2], box[3])
    }

    private fun numbers(viewBox: String): List<Float>? =
        viewBox.split(' ', ',').filter(String::isNotEmpty).map { it.toFloatOrNull() ?: return null }

    /** The rest of a list of script names (`["set-0.js?v=1", "set-1.js"]`), each a file beside this one; empty for another. */
    private fun files(scan: Scan): List<String> {
        val list = ArrayList<String>()
        while (list.size < MAX_FILES) {
            scan.space()
            list += scan.string(MAX_NAME)?.takeIf(::isScript) ?: break
            scan.space()
            if (!scan.take(",")) break
        }
        return list
    }

    /** `name.js`, with a query or not: no folder, no address. */
    private fun isScript(file: String): Boolean {
        val name = file.substringBefore('?')
        return name.endsWith(".js") && name.length > 3 && name[0] != '.' && name.all(::inFile) && file.all { inFile(it) || it == '?' || it == '=' || it == '&' }
    }

    private fun inFile(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c == '.' || c == '+'

    private const val PATH = "MmLlHhVvCcSsQqTtAaZzEe0123456789.,+-"
    private val DEFAULT_BOX = listOf(0f, 0f, 24f, 24f)
    private const val MAX_SIDE = 100_000f

    /** How far from a name its entry may reach. */
    internal const val MAX_ENTRY = MAX_PATH + (32 shl 10)
    private const val MAX_NAME = 120
    private const val MAX_SPACE = 256
    private const val MAX_DIGITS = 32
    private const val MAX_PARTS = 16
    private const val MAX_WORDS = 256
    private const val MAX_FILES = 500
    private const val MAX_TRIES = 8

    /** A place in [text], whose first [length] characters are there, and what stands at it. A read that finds nothing may move on. */
    private class Scan(private val text: CharArray, private val length: Int) {
        var at = 0
        private var end = 0

        /** Looks from [place] on, no further than [MAX_ENTRY]. */
        fun from(place: Int) {
            at = place
            end = minOf(length, place + MAX_ENTRY)
        }

        /** A quote, or a word that doesn't go on from before. */
        fun nameStarts(): Boolean {
            val c = text[at]
            return c == '"' || c == '\'' || inWord(c) && (at == 0 || !inWord(text[at - 1]))
        }

        fun take(what: String): Boolean {
            if (at + what.length > end) return false
            for (k in what.indices) if (text[at + k] != what[k]) return false
            at += what.length
            return true
        }

        fun space() {
            val stop = minOf(end, at + MAX_SPACE)
            while (at < stop && text[at].isWhitespace()) at++
        }

        /** The name at this place, in lower case, with the `:` after it: quoted, or a word. */
        fun key(): String? {
            if (at >= end) return null
            val name = if (text[at] == '"' || text[at] == '\'') string(MAX_NAME) else word()
            if (name.isNullOrEmpty()) return null
            space()
            if (!take(":")) return null
            space()
            return name.lowercase(Locale.ROOT)
        }

        fun word(): String {
            val from = at
            val stop = minOf(end, at + MAX_NAME)
            while (at < stop && inWord(text[at])) at++
            return String(text, from, at - from)
        }

        /** A quoted text of at most [most] characters as written, with its escapes read, or null. It ends on its line. */
        fun string(most: Int): String? {
            if (at >= end) return null
            val quote = text[at]
            if (quote != '"' && quote != '\'') return null
            val stop = minOf(end, at + most + 2)
            var i = at + 1
            var from = i
            var read: StringBuilder? = null
            while (i < stop) {
                val c = text[i]
                if (c == quote) {
                    at = i + 1
                    return read?.append(text, from, i - from)?.toString() ?: String(text, from, i - from)
                }
                if (c == '\n' || c == '\r') return null
                if (c != '\\') {
                    i++
                    continue
                }
                if (i + 1 >= stop) return null
                val out = read ?: StringBuilder().also { read = it }
                out.append(text, from, i - from)
                when (val e = text[i + 1]) {
                    'u' -> {
                        out.append((hex(i + 2, stop) ?: return null).toChar())
                        i += 6
                    }
                    'n', 'r', 't' -> { out.append(' '); i += 2 }
                    '"', '\'', '\\', '/' -> { out.append(e); i += 2 }
                    else -> return null
                }
                from = i
            }
            return null
        }

        private fun hex(from: Int, stop: Int): Int? {
            if (from + 4 > stop) return null
            var n = 0
            for (k in from until from + 4) {
                val digit = Character.digit(text[k], 16)
                if (digit < 0) return null
                n = n * 16 + digit
            }
            return n
        }

        fun number(): Float? {
            val from = at
            val stop = minOf(end, at + MAX_DIGITS)
            while (at < stop && text[at].let { it in '0'..'9' || it == '.' || it == '-' || it == '+' || it == 'e' || it == 'E' }) at++
            return String(text, from, at - from).toFloatOrNull()
        }

        /** A small whole number by itself, the place of a file in its list. */
        fun index(): Int? {
            val from = at
            val stop = minOf(end, at + 4)
            while (at < stop && text[at] in '0'..'9') at++
            if (at == from) return null
            val n = String(text, from, at - from).toInt()
            space()
            return n.takeIf { take(",") || take("}") }
        }

        /** Passes a text, a number, a word (`true`) or a list of them. */
        fun skipPlain(): Boolean {
            if (!take("[")) return plain()
            repeat(MAX_WORDS) {
                space()
                if (take("]")) return true
                if (!plain()) return false
                space()
                if (!take(",")) return take("]")
            }
            return false
        }

        private fun plain(): Boolean = string(MAX_NAME) != null || number() != null || word().isNotEmpty()

        private fun inWord(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'
    }
}
