/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.edge

/** One of the screen's four edges. */
enum class Side { TOP, BOTTOM, LEFT, RIGHT }

/**
 * Where on the screen's edge a light shines: one [side], from [from] to [to] along it (0 to 1, left to right or top to
 * bottom), or the whole perimeter when [side] is null.
 */
data class Stretch(val side: Side?, val from: Float = 0f, val to: Float = 1f) {
    /** Whether this and [o] share any of the edge. Touching ends don't count: two lights can meet without sharing. */
    fun overlaps(o: Stretch): Boolean {
        if (side == null || o.side == null) return true
        if (side != o.side) return false
        return from < o.to && o.from < to
    }

    companion object {
        val PERIMETER = Stretch(null)

        /** The audio halo's stretch: the middle of the bottom edge, 20 % to 80 % of the width. */
        val HALO = Stretch(Side.BOTTOM, 0.2f, 0.8f)
    }
}

/**
 * How much a light matters (the edge-light rules, rule 1), most first. Spark isn't here: it keeps its own overlay, and
 * [EdgeLights] yields every light to it while it shows.
 */
enum class Rank {
    /** Timer done: the whole perimeter until it's dismissed. */
    TIMER_DONE,

    /** A timer's last 10 s. */
    TIMER_HOT,

    /** A timer counting down, running or paused. */
    TIMER,

    /** The audio halo. */
    HALO,
}

/** A light's claim on the edge: how much it matters and where it shines. */
data class EdgeClaim(val rank: Rank, val stretch: Stretch)

/**
 * The edge-light rules' arbitration, with no Android in it: one light per stretch of edge. Where two claims overlap,
 * the higher rank lights the stretch and the lower one yields completely. Two claims of the same rank on the same
 * stretch (two audio sources, for a moment) go to the newer one. Everything yields to Spark while it shows.
 */
object EdgeClaims {
    /** A claim as [EdgeLights] keeps it: whose it is, and when it was made ([seq] grows with each new claim). */
    data class Entry(val owner: String, val claim: EdgeClaim, val seq: Long)

    /** The owners whose light yields, given every claim and whether Spark shows. */
    fun yielding(claims: Collection<Entry>, spark: Boolean): Set<String> {
        if (spark) return claims.mapTo(HashSet()) { it.owner }
        val out = HashSet<String>()
        for (e in claims) {
            if (claims.any { o -> o !== e && o.owner != e.owner && o.claim.stretch.overlaps(e.claim.stretch) && outranks(o, e) }) out += e.owner
        }
        return out
    }

    /** Whether [a] wins over [b] where they overlap: a higher rank, or the same rank and newer. */
    private fun outranks(a: Entry, b: Entry): Boolean =
        a.claim.rank.ordinal < b.claim.rank.ordinal || (a.claim.rank == b.claim.rank && a.seq > b.seq)
}
