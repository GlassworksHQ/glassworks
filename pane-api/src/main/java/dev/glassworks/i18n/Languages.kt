/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * The languages Glassworks speaks, read from `dev/glassworks/i18n/languages.json` (a Java resource beside this class):
 * each one's name, CLDR plural rules and number format. Adding a language is an entry there.
 */
object Languages {

    /** One language of the table. */
    class Info internal constructor(
        /** Its BCP 47 tag ("de", "pt-BR"). */
        val tag: String,
        /** Its name in itself ("Deutsch"), for a picker. */
        val name: String,
        internal val plural: List<Pair<String, PluralRules.Condition>>,
        /** Every plural category a whole count from 0 to 999 falls in, and `other`: what a translated plural gives. */
        val counts: Set<String>,
        private val group: String,
        private val decimal: String,
        private val minus: String,
        private val minGroup: Int,
    ) {
        /** The plural categories the language has, `other` included. */
        val categories: Set<String> get() = plural.map { it.first }.toSet() + "other"

        /** [v] as `Intl.NumberFormat(tag).format(v)` prints it: grouped, up to three decimals, rounded half away from 0. */
        fun number(v: Double): String {
            if (v.isNaN() || v.isInfinite()) return Message.plain(v)
            val digits = BigDecimal(kotlin.math.abs(v).toString()).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            val whole = digits.substringBefore('.')
            val fraction = digits.substringAfter('.', "")
            val out = StringBuilder()
            if (v < 0) out.append(minus)
            if (whole.length >= 3 + minGroup) {
                val lead = whole.length % 3
                if (lead > 0) out.append(whole, 0, lead)
                var at = lead
                while (at < whole.length) {
                    if (at > 0) out.append(group)
                    out.append(whole, at, at + 3)
                    at += 3
                }
            } else out.append(whole)
            if (fraction.isNotEmpty()) out.append(decimal).append(fraction)
            return out.toString()
        }
    }

    private const val PATH = "dev/glassworks/i18n/languages.json"

    /** Every language, English first, by tag. */
    val all: Map<String, Info> by lazy { load() }

    /** The tags of [all], English first. */
    val tags: List<String> get() = all.keys.toList()

    /** [tag]'s entry, else its language's ("de-CH" reads "de"), else English's. */
    fun of(tag: String): Info {
        val table = all
        table[tag]?.let { return it }
        val lower = tag.lowercase(Locale.ROOT)
        table.values.firstOrNull { it.tag.lowercase(Locale.ROOT) == lower }?.let { return it }
        val base = lower.substringBefore('-')
        return table.values.firstOrNull { it.tag.lowercase(Locale.ROOT).substringBefore('-') == base } ?: table.getValue("en")
    }

    private fun load(): Map<String, Info> {
        val text = (Languages::class.java.classLoader ?: ClassLoader.getSystemClassLoader()).getResourceAsStream(PATH)
            ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: error("$PATH is missing")
        val json = JSONObject(text)
        val out = LinkedHashMap<String, Info>()
        val keys = json.keys().asSequence().filterNot { it.startsWith("_") }.toList()
        // English first, whatever order the JSON reader keeps.
        for (tag in listOf("en") + keys.filter { it != "en" }.sorted()) {
            val o = json.getJSONObject(tag)
            val p = o.getJSONObject("plural")
            val n = o.getJSONObject("number")
            val counts = o.getJSONArray("counts").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
            out[tag] = Info(
                tag = tag,
                name = o.getString("name"),
                // In CLDR's order, so a number in two categories' conditions gets the first (CLDR keeps them apart).
                plural = PluralRules.ORDER.filter { p.has(it) }.map { it to PluralRules.Condition.parse(p.getString(it)) },
                counts = counts,
                group = n.getString("group"),
                decimal = n.getString("decimal"),
                minus = n.getString("minus"),
                minGroup = n.getInt("min_group"),
            )
        }
        return out
    }
}
