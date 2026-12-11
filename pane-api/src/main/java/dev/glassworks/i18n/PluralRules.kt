/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import java.math.BigDecimal

/**
 * CLDR's plural categories, as `Intl.PluralRules(language).select(n)` gives them, from the rules in languages.json
 * ([Languages]). Android's own (`android.icu.text.PluralRules`) arrived in API 24, after the panels' Android 6.
 *
 * The rules are CLDR's text: `or` of `and` of relations `operand [% m] (= | !=) list`, the list values and ranges
 * (`2..4`), with the operands of a decimal number (UTS #35: n, i, v, w, f, t, and e/c, always 0 here). A number is read
 * as it prints, without trailing zeros (1.0 is 1), as JavaScript's numbers are.
 */
object PluralRules {
    /** CLDR's categories in its order. */
    val ORDER = listOf("zero", "one", "two", "few", "many")

    /** [n]'s plural category in [language] (a tag from languages.json; another reads its language's, else English's). */
    fun select(language: String, n: Double): String {
        if (n.isNaN() || n.isInfinite()) return "other"
        val ops = Operands.of(n)
        return Languages.of(language).plural.firstOrNull { it.second.matches(ops) }?.first ?: "other"
    }

    fun select(language: String, n: Long): String = select(language, n.toDouble())

    /** UTS #35's operands of a number. */
    class Operands(val n: Double, val i: Long, val v: Int, val w: Int, val f: Long, val t: Long) {
        fun of(name: Char): Double = when (name) {
            'n' -> n
            'i' -> i.toDouble()
            'v' -> v.toDouble()
            'w' -> w.toDouble()
            'f' -> f.toDouble()
            't' -> t.toDouble()
            'e', 'c' -> 0.0
            else -> throw IllegalArgumentException("not a plural operand: $name")
        }

        companion object {
            fun of(value: Double): Operands {
                val text = BigDecimal(kotlin.math.abs(value).toString()).stripTrailingZeros().toPlainString()
                val whole = text.substringBefore('.')
                val fraction = text.substringAfter('.', "")
                val f = fraction.toLongOrNull() ?: 0L
                return Operands(kotlin.math.abs(value), whole.toLong(), fraction.length, fraction.length, f, f)
            }
        }
    }

    /** One category's condition, parsed from CLDR's text. */
    class Condition private constructor(private val any: List<List<Relation>>) {
        fun matches(o: Operands): Boolean = any.any { all -> all.all { it.matches(o) } }

        private class Relation(val operand: Char, val mod: Long?, val equal: Boolean, val ranges: List<LongRange>) {
            fun matches(o: Operands): Boolean {
                var x = o.of(operand)
                if (mod != null) x %= mod.toDouble()
                // A range holds whole numbers only: 2.5 isn't in 2..4 (n is the only operand that can have a fraction).
                val inList = x % 1.0 == 0.0 && ranges.any { x.toLong() in it }
                return inList == equal
            }
        }

        companion object {
            private val RELATION = Regex("""^\s*([nivwftce])\s*(?:%\s*(\d+))?\s*(!=|=)\s*([\d.,\s]+?)\s*$""")

            /** [text] parsed (`@integer`/`@decimal` samples, if any, left out); an [IllegalArgumentException] if it can't be. */
            fun parse(text: String): Condition {
                val rule = text.substringBefore('@')
                return Condition(rule.split(" or ").map { ands ->
                    ands.split(" and ").map { r ->
                        val m = RELATION.matchEntire(r) ?: throw IllegalArgumentException("not a CLDR plural relation: '$r' in '$text'")
                        Relation(
                            operand = m.groupValues[1][0],
                            mod = m.groupValues[2].takeIf { it.isNotEmpty() }?.toLong(),
                            equal = m.groupValues[3] == "=",
                            ranges = m.groupValues[4].split(',').map { part ->
                                val p = part.trim()
                                if (".." in p) p.substringBefore("..").toLong()..p.substringAfter("..").toLong()
                                else p.toLong()..p.toLong()
                            },
                        )
                    }
                })
            }
        }
    }
}
