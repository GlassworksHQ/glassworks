package dev.glassworks.voice

/**
 * Which of Home Assistant's two selects has which wake word, as far as its lists tell (#5422). It sends the ids alone, not
 * the selects they are from (esphome/entry_data.py async_assist_satellite_set_wake_word, 2026.12.4): in the order the
 * selects were set, a changed one in place, a cleared one gone. So each list is one pick away from the last, and this keeps
 * every way the selects could stand now, the likeliest first. Usually that is one. It can't be known which select has the
 * word when a list of one comes after an empty one, or after the same word in both.
 *
 * [places] is what the panel stores: the first select's word and the second's, "" for none. **The same word in both** is one
 * word that Home Assistant has in both selects, or in one the panel can't tell.
 *
 * Every sequence of four picks, restarts and changes of Home Assistant was run against its own code:
 * docs/research/two-wake-words.md. Not thread-safe.
 */
internal class SelectPicks(places: List<String>, private val max: Int) {
    /** A select, 0 or 1, and the word it has. */
    private data class Pick(val select: Int, val word: String)

    /** Each a way the selects could stand, its picks in the order Home Assistant lists them. Never empty. */
    private var possible: List<List<Pick>> = emptyList()

    var places: List<String> = emptyList()
        private set

    init { set(places) }

    /**
     * The panel's own words, from its settings or picked on it. Two words may be stored the other way round: the likeliest
     * order was a guess when both selects were empty before, and the settings don't say so.
     */
    fun set(places: List<String>) {
        val first = places.getOrElse(0) { "" }
        val second = places.getOrElse(1) { "" }
        val asStored = listOf(Pick(0, first), Pick(1, second)).filter { it.word.isNotEmpty() }
        possible = withOtherOrder(
            when {
                asStored.size < 2 -> listOf(asStored)
                first == second -> listOf(listOf(Pick(0, first)), listOf(Pick(1, first)), asStored)
                else -> listOf(asStored, listOf(Pick(1, first), Pick(0, second)))
            },
        )
        this.places = listOf(first, second)
    }

    /**
     * Home Assistant's new list. With [max] 1 only one word stays: the first select's. If the panel can't tell which select
     * its word is in, it is the new one that stays: a pick in the first select must always get through.
     */
    fun accept(ids: List<String>) {
        var next = withOtherOrder(possible.flatMap { after(it, ids) }.distinct().ifEmpty { fresh(ids) })
        if (max < 2 && ids.distinct().size > 1) {
            val current = places[0]
            val keep = if (current in ids && places[1].isEmpty()) current else ids.first { it != current }
            next = next.map { way -> way.filter { it.word == keep } }.distinct()
        }
        possible = next
        val words = next.flatMap { way -> way.map { it.word } }.distinct()
        places = when (words.size) {
            0 -> listOf("", "")
            1 -> {
                val selects = next.map { way -> way.map { it.select } }.distinct()
                when {
                    selects == listOf(listOf(0)) -> listOf(words[0], "")
                    selects == listOf(listOf(1)) && max > 1 -> listOf("", words[0])
                    else -> listOf(words[0], words[0])
                }
            }
            else -> List(2) { select -> next[0].firstOrNull { it.select == select }?.word.orEmpty() }
        }
    }

    /** How the selects stand if they stood as [way] and one pick made the list [ids]. */
    private fun after(way: List<Pick>, ids: List<String>): List<List<Pick>> {
        val had = way.map { it.word }
        return when (ids.size) {
            had.size -> {
                val changed = ids.indices.filter { ids[it] != had[it] }
                // The same single word again: nobody picks what a select already shows, so it stood another way ([fresh]).
                if (changed.size == 1 || changed.isEmpty() && ids.size != 1) listOf(way.mapIndexed { i, p -> p.copy(word = ids[i]) }) else emptyList()
            }
            had.size + 1 -> if (ids.dropLast(1) != had) emptyList() else
                (if (way.isEmpty()) listOf(0, 1) else listOf(1 - way[0].select)).map { way + Pick(it, ids.last()) }
            had.size - 1 -> way.indices.map { gone -> way.filterIndexed { i, _ -> i != gone } }.filter { rest -> rest.map { it.word } == ids }
            else -> emptyList()
        }
    }

    /** A list that is more than one pick away, as after another Home Assistant: a word that has a place keeps it. */
    private fun fresh(ids: List<String>): List<List<Pick>> = when (ids.size) {
        0 -> listOf(emptyList())
        1 -> listOf(listOf(Pick(0, ids[0])), listOf(Pick(1, ids[0])))
        else -> listOf(listOf(Pick(0, ids[0]), Pick(1, ids[1])), listOf(Pick(1, ids[0]), Pick(0, ids[1])))
            .sortedByDescending { way -> way.count { places[it.select] == it.word } }
    }

    /** Home Assistant starts its list over in the selects' own order when it restarts, and the panel can't see that. */
    private fun withOtherOrder(ways: List<List<Pick>>) = (ways + ways.filter { it.size == 2 }.map { it.reversed() }).distinct()
}
