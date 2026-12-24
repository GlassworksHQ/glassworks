/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.clarity

import org.json.JSONObject

/**
 * Where one view's build went, while Clarity opens it ([VitroClarity]; docs/perf.md, "Why a view opens slowly"): the
 * first pass (the first screen's cards, [dev.glassworks.engine.vitro.ui.VitroView]'s `Vitro first pass`), each chunk
 * after it split into making its cards and placing them (`Vitro chunk`, `Vitro place`), each card type's own build
 * time (a stack's cards count as theirs, not the stack's), and the view's measure and layout passes. Logged once, as a
 * `vitro-build` line, after the view is drawn and settled.
 *
 * VitroView holds one only while Clarity measures a view, and every hook is one null check: nothing is timed, counted
 * or allocated otherwise. Main thread only.
 */
internal class BuildSplit(private val clock: () -> Long = System::nanoTime) {
    var firstPassNs = 0L
    var chunks = 0
    var chunkMakeNs = 0L
    var chunkPlaceNs = 0L
    var measures = 0
    var measureNs = 0L
    var layouts = 0
    var layoutNs = 0L

    /** Card type -> [its own build time ns, cards]. */
    private val cards = HashMap<String, LongArray>()

    /** The cards being built, outermost first: when each started, and its children's time so far. */
    private val startNs = LongArray(MAX_DEPTH)
    private val childNs = LongArray(MAX_DEPTH)
    private var depth = 0

    fun now(): Long = clock()

    /** A card's build starts (VitroView.buildCard); [cardEnd] follows it, also when it throws. */
    fun cardStart() {
        if (depth < MAX_DEPTH) {
            startNs[depth] = clock()
            childNs[depth] = 0
        }
        depth++
    }

    fun cardEnd(type: String) {
        depth--
        if (depth < 0) {
            depth = 0
            return
        }
        if (depth >= MAX_DEPTH) return
        val took = clock() - startNs[depth]
        if (depth > 0) childNs[depth - 1] += took
        val c = cards.getOrPut(type) { LongArray(2) }
        c[0] += took - childNs[depth]
        c[1]++
    }

    /** The `vitro-build` line's fields, card types by their build time, longest first. */
    fun toJson(): JSONObject {
        val byType = JSONObject()
        for ((type, c) in cards.entries.sortedByDescending { it.value[0] }) {
            byType.put(type, JSONObject().put("ms", ms(c[0])).put("n", c[1]))
        }
        return JSONObject().put("first_pass_ms", ms(firstPassNs)).put("chunks", chunks)
            .put("chunk_make_ms", ms(chunkMakeNs)).put("chunk_place_ms", ms(chunkPlaceNs))
            .put("measure", JSONObject().put("passes", measures).put("ms", ms(measureNs)))
            .put("layout", JSONObject().put("passes", layouts).put("ms", ms(layoutNs)))
            .put("cards", byType)
    }

    private companion object {
        /** Stacks inside stacks deeper than this time as their outer card. */
        const val MAX_DEPTH = 32

        fun ms(ns: Long): Double = Math.round(ns / 100_000.0) / 10.0
    }
}
