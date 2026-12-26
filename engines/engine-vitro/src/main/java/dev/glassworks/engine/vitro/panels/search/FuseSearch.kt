/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * Ported from Fuse.js v7.5.0 (http://fusejs.io), Copyright (c) 2026 Kiro Risk (http://kiro.me), under the Apache
 * License 2.0 (LICENSES/Apache-2.0.txt): `src/tools/FuseIndex.ts`, `src/tools/fieldNorm.ts`, `src/helpers/get.ts`,
 * `src/helpers/diacritics.ts`, the bitap search (`src/search/bitap/`), `src/core/queryParser.ts`,
 * `src/core/computeScore.ts` and the object-list and logical paths of `src/core/index.ts`. Only what Home Assistant's frontend uses (its
 * `src/resources/fuseMultiTerm.ts`, 20261125.1, Apache License 2.0) is ported: an index of weighted keys over objects,
 * a fuzzy (bitap) pattern, `$and`/`$or` of `$path`/`$val` leaves, and the options HA sets (below). Extended search,
 * token search, string lists, `includeMatches` and the heap are left out.
 */

package dev.glassworks.engine.vitro.panels.search

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** A key of HA's picker items (`FuseWeightedKey`): a dotted path (`search_labels.entityName`) and its weight. */
data class FuseKey(val name: String, val weight: Double = 1.0) {
    val path: List<String> = name.split('.')
}

/**
 * `Fuse.createIndex(keys, docs)` (`FuseIndex`): each document's value at each key, with its field-length norm
 * (`1 / sqrt(words)`, three decimals). A document is a JSON-like map (strings, numbers, booleans, nested maps, lists).
 */
class FuseIndex(val keys: List<FuseKey>, val docs: List<Map<String, Any?>>) {
    /** One value: its text, its norm, and its position in a list key's value (`i`), or -1. */
    class Value(val v: String, val n: Double, val i: Int = -1)

    /** A document's values by key index: a [Value], a list of them, or absent. */
    class Record(val i: Int, val values: Map<Int, Any>)

    private val normCache = HashMap<Int, Double>()

    val records: List<Record> = docs.mapIndexed { idx, doc -> record(doc, idx) }

    /** `norm(1, 3).get`: words split at ASCII whitespace and NBSP, `round(1000 / words^0.5) / 1000`. */
    fun norm(value: String): Double {
        var words = 0
        var inWord = false
        for (c in value) {
            val code = c.code
            if (!(code in 9..13 || code == 32 || code == 160)) {
                if (!inWord) { words++; inWord = true }
            } else inWord = false
        }
        if (words == 0) words = 1
        return normCache.getOrPut(words) { jsRound(1000.0 / words.toDouble().pow(0.5)) / 1000.0 }
    }

    private fun record(doc: Map<String, Any?>, idx: Int): Record {
        val values = HashMap<Int, Any>()
        keys.forEachIndexed { keyIndex, key ->
            val value = get(doc, key.path) ?: return@forEachIndexed
            if (value is List<*>) {
                val subs = ArrayList<Value>()
                value.forEachIndexed { i, item ->
                    when (item) {
                        null -> Unit
                        is String -> if (!jsBlank(item)) subs += Value(item, norm(item), i)
                        is Indexed -> if (!jsBlank(item.v)) subs += Value(item.v, norm(item.v), item.i)
                    }
                }
                values[keyIndex] = subs
            } else if (value is String && !jsBlank(value)) {
                values[keyIndex] = Value(value, norm(value))
            }
        }
        return Record(idx, values)
    }

    /** A list element `get` found under an array on the way (`{ v, i }`). */
    private class Indexed(val v: String, val i: Int)

    companion object {
        /** `get(obj, path)`: the value at [path], through lists (each element's, with its index), as a string. */
        fun get(obj: Any?, path: List<String>): Any? {
            val list = ArrayList<Any>()
            var arr = false
            fun deepGet(o: Any?, index: Int, arrayIndex: Int?) {
                if (o == null) return
                if (index >= path.size || path[index].isEmpty()) {
                    list += if (arrayIndex != null) Indexed(jsString(o), arrayIndex) else o
                    return
                }
                val value = (o as? Map<*, *>)?.get(path[index]) ?: return
                if (index == path.size - 1 && (value is String || value is Number || value is Boolean)) {
                    list += if (arrayIndex != null) Indexed(jsString(value), arrayIndex) else jsString(value)
                } else if (value is List<*>) {
                    arr = true
                    value.forEachIndexed { i, item -> deepGet(item, index + 1, i) }
                } else deepGet(value, index + 1, arrayIndex)
            }
            deepGet(obj, 0, null)
            return if (arr) list else list.firstOrNull()
        }

        private fun jsString(v: Any): String = when (v) {
            is Double -> if (v == floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()
            else -> v.toString()
        }
    }
}

/**
 * The options HA's `fuseMultiTerm.ts` sets (`DEFAULT_OPTIONS`): `ignoreDiacritics`, case-insensitive, `threshold` 0.3,
 * `ignoreLocation`, and `minMatchCharLength` (2, or the search's length below that); `shouldSort` and `includeScore`
 * as each call sets them. Fuse's own defaults for the rest: `location` 0, `distance` 100, `findAllMatches` false,
 * field norms on (`fieldNormWeight` 1).
 */
data class FuseOptions(
    val threshold: Double = 0.3,
    val minMatchCharLength: Int = 2,
    val ignoreLocation: Boolean = true,
    val ignoreDiacritics: Boolean = true,
    val isCaseSensitive: Boolean = false,
    val location: Int = 0,
    val distance: Int = 100,
    val shouldSort: Boolean = true,
)

/** One `fuse.search` result: the document's index, and its score (0 best, 1 worst). */
data class FuseResult(val idx: Int, val score: Double)

/** A logical query: `{ $and: [...] }`, `{ $or: [...] }`, or a `{ $path, $val }` leaf. */
sealed class FuseQuery {
    data class And(val children: List<FuseQuery>) : FuseQuery()
    data class Or(val children: List<FuseQuery>) : FuseQuery()
    data class Leaf(val path: String, val value: String) : FuseQuery()
}

object Fuse {
    /** `stripDiacritics`: NFD, combining marks out, and the letters NFD can't decompose mapped. */
    fun stripDiacritics(s: String): String {
        if (s.all { it.code < 128 }) return s
        val decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
        val sb = StringBuilder(decomposed.length)
        for (c in decomposed) {
            if (c.code < 128) {
                sb.append(c)
            } else if (!COMBINING.containsMatchIn(c.toString())) {
                sb.append(NON_DECOMPOSABLE[c] ?: c.toString())
            }
        }
        return sb.toString()
    }

    private val NON_DECOMPOSABLE = mapOf('ł' to "l", 'Ł' to "L", 'đ' to "d", 'Đ' to "D", 'ø' to "o", 'Ø' to "O",
        'ħ' to "h", 'Ħ' to "H", 'ŧ' to "t", 'Ŧ' to "T", 'ı' to "i", 'ß' to "ss")

    /** The combining marks Fuse 7.5.0 removes after NFD (its `stripDiacritics` class, verbatim). */
    private val COMBINING = Regex(
        "[̀-ͯ҃-҉֑-ׇֽֿׁׂׅׄؐ-ًؚ-ٰٟۖ-ۜ۟-۪ۤۧۨ-ܑۭܰ-݊ަ-ް߫-߽߳ࠖ-࠙ࠛ-ࠣࠥ-ࠧࠩ-࡙࠭-࡛࣓-ࣣ࣡-ःऺ-़ा-ॏ॑-ॗॢॣঁ-ঃ়া-ৄেৈো-্ৗৢৣ৾ਁ-ਃ਼ਾ-ੂੇੈੋ-੍ੑੰੱੵઁ-ઃ઼ા-ૅે-ૉો-્ૢૣૺ-૿ଁ-ଃ଼ା-ୄେୈୋ-୍ୖୗୢୣஂா-ூெ-ைொ-்ௗఀ-ఄా-ౄె-ైొ-్ౕౖౢౣಁ-ಃ಼ಾ-ೄೆ-ೈೊ-್ೕೖೢೣഀ-ഃ഻഼ാ-ൄെ-ൈൊ-്ൗൢൣංඃ්ා-ුූෘ-ෟෲෳัิ-ฺ็-๎ັິ-ູົຼ່-ໍ༹༘༙༵༷༾༿ཱ-྄྆྇ྍ-ྗྙ-ྼ࿆ါ-ှၖ-ၙၞ-ၠၢ-ၤၧ-ၭၱ-ၴႂ-ႍႏႚ-ႝ፝-፟ᜒ-᜔ᜲ-᜴ᝒᝓᝲᝳ឴-៓៝᠋-᠍ᢅᢆᢩᤠ-ᤫᤰ-᤻ᨗ-ᨛᩕ-ᩞ᩠-᩿᩼᪰-᪾ᬀ-ᬄ᬴-᭄᭫-᭳ᮀ-ᮂᮡ-ᮭ᯦-᯳ᰤ-᰷᳐-᳔᳒-᳨᳭ᳲ-᳴᳷-᳹᷀-᷹᷻-᷿⃐-⃰⳯-⵿⳱ⷠ-〪ⷿ-゙゚〯꙯-꙲ꙴ-꙽ꚞꚟ꛰꛱ꠂ꠆ꠋꠣ-ꠧꢀꢁꢴ-ꣅ꣠-꣱ꣿꤦ-꤭ꥇ-꥓ꦀ-ꦃ꦳-꧀ꧥꨩ-ꨶꩃꩌꩍꩻ-ꩽꪰꪲ-ꪴꪷꪸꪾ꪿꫁ꫫ-ꫯꫵ꫶ꯣ-ꯪ꯬꯭ﬞ︀-️︠-︯]"
    )

    /** `BitapSearch`: the pattern, lowered and stripped as the text will be, in chunks of at most 32 characters. */
    class Bitap(pattern: String, private val o: FuseOptions) {
        private val pattern: String
        private val chunks = ArrayList<Triple<String, Map<Char, Int>, Int>>()

        init {
            var p = if (o.isCaseSensitive) pattern else pattern.lowercase(java.util.Locale.ROOT)
            if (o.ignoreDiacritics) p = stripDiacritics(p)
            this.pattern = p
            if (p.isNotEmpty()) {
                val len = p.length
                if (len > 32) {
                    var i = 0
                    val remainder = len % 32
                    val end = len - remainder
                    while (i < end) { chunks += chunk(p.substring(i, i + 32), i); i += 32 }
                    if (remainder != 0) { val start = len - 32; chunks += chunk(p.substring(start), start) }
                } else chunks += chunk(p, 0)
            }
        }

        private fun chunk(p: String, start: Int) = Triple(p, alphabet(p), start)

        /** `searchIn`: whether [text] matches, and its score (0 exact, else the bitap's, averaged over chunks). */
        fun searchIn(input: String): Pair<Boolean, Double> {
            var text = if (o.isCaseSensitive) input else input.lowercase(java.util.Locale.ROOT)
            if (o.ignoreDiacritics) text = stripDiacritics(text)
            if (pattern == text) {
                return if (text.length < o.minMatchCharLength) false to 1.0 else true to 0.0
            }
            var total = 0.0
            var any = false
            for ((p, alphabet, start) in chunks) {
                val (isMatch, score) = search(text, p, alphabet, o.location + start)
                if (isMatch) any = true
                total += score
            }
            return any to (if (any) total / chunks.size else 1.0)
        }

        /** `search` (bitap/search.ts), without `includeMatches` and `findAllMatches`. */
        private fun search(text: String, pattern: String, alphabet: Map<Char, Int>, location: Int): Pair<Boolean, Double> {
            val patternLen = pattern.length
            val textLen = text.length
            val expectedLocation = max(0, min(location, textLen))
            var currentThreshold = o.threshold
            var bestLocation = expectedLocation
            fun calcScore(errors: Int, currentLocation: Int): Double {
                val accuracy = errors.toDouble() / patternLen
                if (o.ignoreLocation) return accuracy
                val proximity = abs(expectedLocation - currentLocation)
                if (o.distance == 0) return if (proximity != 0) 1.0 else accuracy
                return accuracy + proximity.toDouble() / o.distance
            }
            val computeMatches = o.minMatchCharLength > 1
            val matchMask = if (computeMatches) BooleanArray(textLen) else BooleanArray(0)
            var index = text.indexOf(pattern, bestLocation)
            while (index > -1) {
                val score = calcScore(0, index)
                currentThreshold = min(score, currentThreshold)
                bestLocation = index + patternLen
                if (computeMatches) for (i in 0 until patternLen) matchMask[index + i] = true
                index = text.indexOf(pattern, bestLocation)
            }
            bestLocation = -1
            var lastBitArr = IntArray(0)
            var finalScore = 1.0
            var bestErrors = 0
            var binMax = patternLen + textLen
            val mask = 1 shl (patternLen - 1)
            for (i in 0 until patternLen) {
                var binMin = 0
                var binMid = binMax
                while (binMin < binMid) {
                    if (calcScore(i, expectedLocation + binMid) <= currentThreshold) binMin = binMid else binMax = binMid
                    binMid = floor((binMax - binMin) / 2.0 + binMin).toInt()
                }
                binMax = binMid
                var start = max(1, expectedLocation - binMid + 1)
                val finish = min(expectedLocation + binMid, textLen) + patternLen
                val bitArr = IntArray(finish + 2)
                bitArr[finish + 1] = (1 shl i) - 1
                fun last(k: Int) = if (k in lastBitArr.indices) lastBitArr[k] else 0
                var j = finish
                while (j >= start) {
                    val currentLocation = j - 1
                    val charMatch = if (currentLocation in 0 until textLen) alphabet[text[currentLocation]] ?: 0 else 0
                    bitArr[j] = ((bitArr[j + 1] shl 1) or 1) and charMatch
                    if (i != 0) bitArr[j] = bitArr[j] or (((last(j + 1) or last(j)) shl 1) or 1 or last(j + 1))
                    if (bitArr[j] and mask != 0) {
                        finalScore = calcScore(i, currentLocation)
                        if (finalScore <= currentThreshold) {
                            currentThreshold = finalScore
                            bestLocation = currentLocation
                            bestErrors = i
                            if (bestLocation <= expectedLocation) break
                            start = max(1, 2 * expectedLocation - bestLocation)
                        }
                    }
                    j--
                }
                if (calcScore(i + 1, expectedLocation) > currentThreshold) break
                lastBitArr = bitArr
            }
            if (computeMatches && bestLocation >= 0) {
                val matchEnd = min(textLen - 1, bestLocation + patternLen - 1 + bestErrors)
                for (k in bestLocation..matchEnd) if (alphabet.containsKey(text[k])) matchMask[k] = true
            }
            var isMatch = bestLocation >= 0
            val score = max(0.001, finalScore)
            if (computeMatches && !hasRun(matchMask, o.minMatchCharLength)) isMatch = false
            return isMatch to score
        }

        /** `convertMaskToIndices(...).length > 0`: a run of matched characters at least [minLen] long. */
        private fun hasRun(mask: BooleanArray, minLen: Int): Boolean {
            var start = -1
            for (i in mask.indices) {
                if (mask[i] && start == -1) start = i
                else if (!mask[i] && start != -1) {
                    if (i - start >= minLen) return true
                    start = -1
                }
            }
            return mask.isNotEmpty() && mask[mask.size - 1] && mask.size - start >= minLen
        }

        private fun alphabet(p: String): Map<Char, Int> {
            val m = HashMap<Char, Int>()
            for (i in p.indices) m[p[i]] = (m[p[i]] ?: 0) or (1 shl (p.length - i - 1))
            return m
        }
    }

    /**
     * `new Fuse(docs, options, index).search(pattern)` for a plain pattern, as HA calls it (no `keys` option: the
     * index's keys with their own weights, not normalized). Each document that matches at any key, with
     * `computeScoreSingle`'s score; sorted by score then index when [FuseOptions.shouldSort].
     */
    fun search(index: FuseIndex, pattern: String, o: FuseOptions): List<FuseResult> {
        if (pattern.isBlank()) return index.records.map { FuseResult(it.i, 1.0) }
        val searcher = Bitap(pattern, o)
        val results = ArrayList<FuseResult>()
        for (record in index.records) {
            var total = 1.0
            var any = false
            index.keys.forEachIndexed { keyIndex, key ->
                for ((matched, score, norm) in matches(record.values[keyIndex], searcher)) {
                    if (!matched) continue
                    any = true
                    total *= (if (score == 0.0 && key.weight != 0.0) Math.ulp(1.0) else score).pow(key.weight * norm)
                }
            }
            if (any) results += FuseResult(record.i, total)
        }
        return if (o.shouldSort) results.sortedWith(compareBy<FuseResult> { it.score }.thenBy { it.idx }) else results
    }

    /**
     * `_searchLogical`: the documents [query] matches, in index order. A leaf's key comes from Fuse's own key store,
     * empty as HA calls it, so its weight is 1; HA sorts none of these (`multiTermSearch`), so only membership counts.
     */
    fun searchLogical(index: FuseIndex, query: FuseQuery, o: FuseOptions): List<FuseResult> {
        val searchers = HashMap<String, Bitap>()
        val keyIndex = index.keys.withIndex().associate { (i, k) -> k.name to i }
        fun evaluate(node: FuseQuery, record: FuseIndex.Record): Boolean = when (node) {
            is FuseQuery.Leaf -> {
                val searcher = searchers.getOrPut(node.value) { Bitap(node.value, o) }
                val k = keyIndex[node.path]
                k != null && matches(record.values[k], searcher).any { it.first }
            }
            is FuseQuery.And -> node.children.all { evaluate(it, record) }
            is FuseQuery.Or -> node.children.any { evaluate(it, record) }
        }
        return index.records.filter { evaluate(query, it) }.map { FuseResult(it.i, 1.0) }
    }

    /** `_findMatches`: each value of a key (one, or a list's), with whether it matched, its score and its norm. */
    private fun matches(value: Any?, searcher: Bitap): List<Triple<Boolean, Double, Double>> = when (value) {
        is FuseIndex.Value -> listOf(searcher.searchIn(value.v).let { (m, s) -> Triple(m, s, value.n) })
        is List<*> -> value.filterIsInstance<FuseIndex.Value>().map { v -> searcher.searchIn(v.v).let { (m, s) -> Triple(m, s, v.n) } }
        else -> emptyList()
    }
}

/**
 * HA's `src/resources/fuseMultiTerm.ts` (frontend 20261125.1, Apache License 2.0) on [Fuse]: `multiTermSortedSearch`
 * and `multiTermSearch`, as its pickers (`ha-picker-combo-box`, `ha-target-picker`) search their items.
 */
object MultiTermSearch {
    private const val DEFAULT_MIN_CHAR_LENGTH = 2

    private fun terms(search: String) = search.lowercase(java.util.Locale.ROOT).split(" ").filter { !jsBlank(it) }

    /** `searchTerm`: the term's own `minMatchCharLength` (2, or its length below that) unless one is given. */
    private fun searchTerm(index: FuseIndex, term: String, shouldSort: Boolean, minMatch: Int? = null): List<FuseResult> =
        Fuse.search(index, term, FuseOptions(minMatchCharLength = minMatch ?: if (term.length < DEFAULT_MIN_CHAR_LENGTH) term.length else DEFAULT_MIN_CHAR_LENGTH,
            shouldSort = shouldSort))

    /**
     * `multiTermSortedSearch`: the documents of [index] every term matches, best first. One term: Fuse's own order.
     * More: each term's matches, their scores combined as a sum of `-ln(score)`, highest first (a stable sort, over
     * the documents in the order a JS object lists their ids, [id]).
     */
    fun sorted(index: FuseIndex, search: String, id: (Int) -> String): List<Int> {
        val terms = terms(search)
        if (terms.isEmpty()) return index.docs.indices.toList()
        if (terms.size == 1) return searchTerm(index, terms[0], shouldSort = true).map { it.idx }
        class Hit(val idx: Int, var hits: Int = 0, var score: Double = 0.0)
        val byId = LinkedHashMap<String, Hit>()
        var termHits = 0
        for (term in terms) {
            val results = searchTerm(index, term, shouldSort = false)
            if (results.isEmpty()) continue
            termHits++
            for (r in results) {
                val hit = byId.getOrPut(id(r.idx)) { Hit(r.idx) }
                hit.hits++
                hit.score += -ln(if (r.score == 0.0) java.lang.Double.MIN_VALUE else r.score)
            }
        }
        if (termHits != terms.size) return emptyList()
        // `Object.values`: integer-like keys first, ascending, then the rest as inserted.
        val ordered = byId.entries.partition { isArrayIndex(it.key) }.let { (ints, rest) ->
            ints.sortedBy { it.key.toLong() } + rest
        }.map { it.value }
        return ordered.filter { it.hits == terms.size }.sortedByDescending { it.score }.map { it.idx }
    }

    /**
     * `multiTermSearch`: the documents of [index] every term matches at some key of [keys] (`$and` of `$or`s), in
     * index order. The `minMatchCharLength` is the shortest term's, at most 2.
     */
    fun unsorted(index: FuseIndex, search: String, keys: List<FuseKey>): List<Int> {
        val terms = terms(search)
        if (terms.isEmpty()) return index.docs.indices.toList()
        val minLength = terms.minOf { it.length }.coerceAtMost(DEFAULT_MIN_CHAR_LENGTH)
        val query = FuseQuery.And(terms.map { t -> FuseQuery.Or(keys.map { k -> FuseQuery.Leaf(k.name, t) }) })
        return Fuse.searchLogical(index, query, FuseOptions(minMatchCharLength = minLength, shouldSort = false)).map { it.idx }
    }

    /** A canonical array index (`"0"`, `"42"`, not `"042"`), which a JS object lists before its other keys. */
    private fun isArrayIndex(s: String): Boolean =
        s.isNotEmpty() && s.all { it in '0'..'9' } && (s == "0" || s[0] != '0') && s.length <= 10 && s.toLong() < 4294967295L
}

/** `Math.round`: halves up, as JS rounds. */
private fun jsRound(x: Double): Double = floor(x + 0.5)

/**
 * Whether [s] is blank as JavaScript's `trim()` sees it (`!s.trim()`, Fuse's `isBlank` and `fuseMultiTerm`'s term
 * filter): only ECMAScript's WhiteSpace and LineTerminator characters, which include U+FEFF and every space separator
 * (Zs), unlike Kotlin's `isBlank`.
 */
internal fun jsBlank(s: String): Boolean = s.all { c ->
    c.code in JS_SPACES || Character.getType(c) == Character.SPACE_SEPARATOR.toInt()
}

/** ECMAScript's WhiteSpace and LineTerminator characters that aren't space separators (Zs): tab, VT, FF, ZWNBSP, LF, CR, LS, PS. */
private val JS_SPACES = setOf(0x09, 0x0B, 0x0C, 0xFEFF, 0x0A, 0x0D, 0x2028, 0x2029)
