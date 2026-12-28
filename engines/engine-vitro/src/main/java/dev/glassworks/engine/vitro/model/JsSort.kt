/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import java.text.Collator
import java.util.Locale

/**
 * `Array.prototype.sort` as V8 (Chromium, and so HA's frontend on most screens) runs it, for code ported from HA's
 * frontend whose comparator isn't consistent: `original-states` orders legacy groups by `order[a] - order[b]`, which is
 * NaN (taken as 0, "equal") for a group whose `order` is missing or 0. Which order such a list ends in depends on the
 * algorithm, so this follows V8's (`third_party/v8/builtins/array-sort.tq`, `ArrayTimSortImpl`): below 64 items a list
 * is one run, found by `CountAndMakeRun` (a strictly descending start is reversed) and finished by
 * `BinaryInsertionSort`. Longer lists use a stable sort, which gives V8's order whenever the comparator is consistent.
 * (Java's TimSort takes the same two steps below 32 items, so `sortedWith` would agree there; from 32 to 63 it merges
 * shorter runs where V8 doesn't, and with such a comparator it may throw.)
 */
object JsSort {
    /** [list] sorted by [compare] (a JS comparator: negative, 0, positive, or NaN for "equal"), as V8 sorts it. */
    fun <T> sorted(list: List<T>, compare: (T, T) -> Double): List<T> {
        fun cmp(a: T, b: T): Int = compare(a, b).let { if (it.isNaN() || it == 0.0) 0 else if (it < 0) -1 else 1 }
        val a = ArrayList(list)
        val n = a.size
        if (n < 2) return a
        if (n >= MIN_MERGE) return runCatching { a.sortedWith { x, y -> cmp(x, y) } }.getOrElse { a }
        val run = countAndMakeRun(a, n, ::cmp)
        binaryInsertionSort(a, run, n, ::cmp)
        return a
    }

    /** V8's `CountAndMakeRun` over the whole list: the length of its first run, reversed in place when descending. */
    private fun <T> countAndMakeRun(a: MutableList<T>, high: Int, cmp: (T, T) -> Int): Int {
        if (high == 1) return 1
        var runLength = 2
        val descending = cmp(a[1], a[0]) < 0
        var previous = a[1]
        for (i in 2 until high) {
            val current = a[i]
            val order = cmp(current, previous)
            if (if (descending) order >= 0 else order < 0) break
            previous = current
            runLength++
        }
        if (descending) a.subList(0, runLength).reverse()
        return runLength
    }

    /** V8's `BinaryInsertionSort(low = 0, start, high)`: the items from [start] on inserted into the sorted run. */
    private fun <T> binaryInsertionSort(a: MutableList<T>, startArg: Int, high: Int, cmp: (T, T) -> Int) {
        var start = if (startArg == 0) 1 else startArg
        while (start < high) {
            var left = 0
            var right = start
            val pivot = a[start]
            while (left < right) {
                val mid = left + ((right - left) shr 1)
                if (cmp(pivot, a[mid]) < 0) right = mid else left = mid + 1
            }
            for (p in start downTo left + 1) a[p] = a[p - 1]
            a[left] = pivot
            start++
        }
    }

    /** V8's `ComputeMinRunLength` is the list's own length below this: the whole list is one run. */
    private const val MIN_MERGE = 64
}

/**
 * HA's `stringCompare` (`src/common/string/compare.ts`) as its generator calls it, with no language:
 * `Intl.Collator(undefined, {numeric: true})`, the browser's own language (on a panel, the device's, [locale]) and ICU's
 * numeric collation, runs of digits compared as numbers ("Room 2" before "Room 10"). From Android 7 it is ICU's own
 * collator; on Android 6 (no `android.icu`) and on a host JVM, [approximate] stands in.
 */
class HaStringCompare(
    locale: Locale = Locale.getDefault(),
    /**
     * `caseInsensitiveStringCompare` (`sensitivity: "accent"`): case doesn't order, accents still do. ICU's secondary
     * strength; the approximation's tie-break at the same strength.
     */
    private val caseInsensitive: Boolean = false,
    /** False: `String.localeCompare`, which reads digits one by one ("Room 10" before "Room 2"). */
    private val numeric: Boolean = true,
) : Comparator<String> {
    /**
     * ICU's own numeric collation (API 24 and later, behind [dev.glassworks.platform.Platform.hasIcuCollator]):
     * `Intl.Collator(undefined, { numeric: true })` at its default tertiary strength, the collator HA's `stringCompare`
     * uses. Null before API 24, where [approximate] stands in.
     */
    private val icu: Comparator<Any>? = runCatching {
        if (dev.glassworks.platform.Platform.hasIcuCollator) cachedIcu(locale, caseInsensitive, numeric) else null
        // A plain JVM (a host test) has no Android platform to ask: the approximation, as on Android 6.
    }.getOrNull()
    private val primary: Collator by lazy {
        javaCollatorsBuilt++
        Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
    }
    private val full: Collator by lazy {
        javaCollatorsBuilt++
        Collator.getInstance(locale).apply { strength = if (caseInsensitive) Collator.SECONDARY else Collator.TERTIARY }
    }

    init {
        built++
    }

    override fun compare(a: String, b: String): Int = icu?.compare(a, b) ?: approximate(a, b)

    /** Android 6 (no android.icu): digit runs by value, the rest by the locale's collator, then a tertiary tie-break. */
    private fun approximate(a: String, b: String): Int {
        val ca = if (numeric) chunks(a) else listOf(a)
        val cb = if (numeric) chunks(b) else listOf(b)
        for (i in 0 until minOf(ca.size, cb.size)) {
            val x = ca[i]
            val y = cb[i]
            val order = if (numeric && x[0].isAsciiDigit() && y[0].isAsciiDigit()) byValue(x, y) else primary.compare(x, y)
            if (order != 0) return order
        }
        if (ca.size != cb.size) return ca.size.compareTo(cb.size)
        // A tie: accent and case break it, run by run, but a digit run equal by value stays equal ("Lamp 02" and
        // "Lamp 2"), as ICU's numeric collation has it.
        for (i in ca.indices) {
            if (numeric && ca[i][0].isAsciiDigit()) continue
            val order = full.compare(ca[i], cb[i])
            if (order != 0) return order
        }
        return 0
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'

    /** [s] in runs of ASCII digits and runs of anything else. */
    private fun chunks(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            val digit = s[i].isAsciiDigit()
            var j = i + 1
            while (j < s.length && s[j].isAsciiDigit() == digit) j++
            out += s.substring(i, j)
            i = j
        }
        return out
    }

    /** Two digit runs by value: leading zeros aside, the longer is larger, then digit by digit. */
    private fun byValue(x: String, y: String): Int {
        val a = x.trimStart('0')
        val b = y.trimStart('0')
        if (a.length != b.length) return a.length.compareTo(b.length)
        return a.compareTo(b)
    }

    companion object {
        private data class IcuKey(val locale: Locale, val caseInsensitive: Boolean, val numeric: Boolean)

        private const val MAX_CACHED_COLLATORS = 64
        private val icuCache = java.util.concurrent.ConcurrentHashMap<IcuKey, Comparator<Any>>()

        /** How many have been built (tests: a sort builds one, not one per comparison). */
        @Volatile internal var built = 0
            private set

        /** How many frozen ICU collators have been built across cache misses (tests and benchmarks). */
        @Volatile internal var icuBuilt = 0
            private set

        /** How many `java.text.Collator` fallbacks have been built lazily (tests and benchmarks). */
        @Volatile internal var javaCollatorsBuilt = 0
            private set

        private fun cachedIcu(locale: Locale, caseInsensitive: Boolean, numeric: Boolean): Comparator<Any>? {
            val key = IcuKey(locale, caseInsensitive, numeric)
            icuCache[key]?.let { return it }
            val created = dev.glassworks.platform.IcuCollatorCompat.create(locale, caseInsensitive, numeric) ?: return null
            if (icuCache.size >= MAX_CACHED_COLLATORS) icuCache.clear()
            val existing = icuCache.putIfAbsent(key, created)
            if (existing == null) icuBuilt++
            return existing ?: created
        }
    }
}
