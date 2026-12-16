/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import dev.glassworks.engine.vitro.fonts.WebFonts.MAX_CSS_BYTES
import dev.glassworks.engine.vitro.fonts.WebFonts.MAX_SHEETS
import java.io.File

/** Reads the dashboard's stylesheets on the font loader, in CSS import order. */
internal class FontSheets(
    private val liveGeneration: () -> Int,
    private val hash: (String) -> String,
    private val fetch: (String, Int) -> WebFonts.Fetched?,
    private val publish: (File, ByteArray, Int) -> Boolean,
) {
    /**
     * Every sheet of [urls] and the ones they import, joined in the order the browser applies them (an imported sheet
     * where its `@import` stands, before the rules of the sheet that imports it), or null when none could be read.
     * A cached copy that can't be read is a cache miss.
     */
    fun readSheets(urls: List<String>, dir: File?, network: Boolean, gen: Int): String? {
        val out = StringBuilder()
        // Each sheet is read once ([MAX_SHEETS] of them), but every place it's imported counts, in order: the cascade
        // sees `common.css` again after `a.css`'s overrides when `b.css` imports it too. Only a cycle is cut.
        val read = HashMap<String, Pair<String, String>?>()
        val open = HashSet<String>()
        var occurrences = 0
        var any = false
        // A cached sheet keeps the URL it came from in the end (its first line): its URLs resolve against that.
        fun cached(file: File?): Pair<String, String>? = file?.takeIf { it.isFile }?.let { f ->
            runCatching { f.readText() }.getOrNull()?.let { it.substringBefore('\n') to it.substringAfter('\n', "") }
        }
        fun load(url: String): Pair<String, String>? {
            if (url in read) return read[url]
            if (read.size >= MAX_SHEETS) return null
            val file = dir?.let { File(it, hash(url) + ".css") }
            val sheet = if (network) {
                fetch(url, MAX_CSS_BYTES)?.let { f ->
                    val t = f.bytes.toString(Charsets.UTF_8)
                    if (file != null) runCatching { publish(file, (f.url + "\n" + t).toByteArray(), gen) }
                    f.url to t
                } ?: cached(file)
            } else {
                cached(file)
            }
            read[url] = sheet
            return sheet
        }
        fun visit(url: String) {
            if (gen != liveGeneration() || url in open || occurrences >= MAX_SHEET_OCCURRENCES) return
            val (base, text) = load(url) ?: return
            occurrences++
            any = true
            open += url
            // After a redirect, the sheet's URLs resolve against where it came from, as in the browser.
            CssFontFaces.parse(text, base).imports.forEach(::visit)
            open -= url
            // Each sheet's URLs resolve against that sheet: kept as a marker the parser splits on.
            out.append(SHEET_MARK).append(base).append('\n').append(text).append('\n')
        }
        urls.forEach(::visit)
        return if (any) out.toString() else null
    }

    fun parseAll(joined: String): Map<String, List<FontFace>> {
        val all = ArrayList<FontFace>()
        for (part in joined.split(SHEET_MARK)) {
            if (part.isBlank()) continue
            val url = part.substringBefore('\n')
            all += CssFontFaces.parse(part.substringAfter('\n'), url).faces
        }
        return all.groupBy { it.family }
    }

    private companion object {
        const val SHEET_MARK = "\u0000sheet:"

        /** How many times sheets may appear in the cascade in all, imports repeated included. */
        const val MAX_SHEET_OCCURRENCES = 32
    }
}
