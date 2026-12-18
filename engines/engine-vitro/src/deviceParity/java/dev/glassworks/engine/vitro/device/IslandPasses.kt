/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/**
 * The island wait's bookkeeping, pass by pass (DeviceParityRun's `waitForIslands` feeds it each pass's screenshot and
 * page reports). It says how many islands are in and, when the wait ends, what it knew of each page ([facts]): which
 * pages draw nothing ([IslandMiss.WaitFacts.drawsNothing]), which were done, and which ever drew. Pure, so the JVM tests
 * drive it as the wait does.
 */
internal class IslandPasses(
    /** How long a page must be done while its island stays one flat fill to count as drawing nothing (5 s in the run). */
    private val emptyMs: Long,
) {
    /**
     * One island slot in a pass: [page] its first island page id (null for a slot with no page), [undrawn] whether its
     * inside is one flat fill or only partly composited, [partial] the latter, and [done] whether every page of it
     * reported it is done with its card.
     */
    data class Island(val page: String?, val undrawn: Boolean, val partial: Boolean, val done: Boolean)

    /** What one poll of the island pages' reports found ([awaitNext]). */
    enum class Poll {
        /** Read, and no pending page is done yet. */
        PENDING,
        /** Read, and a pending page is done. */
        PROGRESS,
        /** Not read: the control server didn't answer in time. */
        FAILED,
    }

    /**
     * 1620 x 8100 screenshots compete with Gecko for software compositing time (#2560).
     * While page reports block settling, poll them between shots. Resume on progress,
     * leave room for two final passes and keep checking the pixels even on a stalled page.
     */
    fun awaitNext(
        pending: Boolean, deadline: Long, passMs: Long, clock: () -> Long, sleep: (Long) -> Unit,
        poll: () -> Poll,
    ) {
        val until = minOf(clock() + passMs, deadline - 2 * passMs)
        sleep(500)
        while (pending && clock() < until && poll() == Poll.PENDING) {
            val remaining = until - clock()
            if (remaining <= 0) return
            sleep(minOf(500, remaining))
        }
    }

    /** When each page was first done, in the current run of passes it stayed done. */
    private val doneSince = HashMap<String, Long>()

    /** When each page's island first showed more than a flat fill. */
    private val drawnAt = HashMap<String, Long>()

    private var last: List<Island> = emptyList()
    private var lastAt = 0L

    /** The longest an island stood drawn before its page was done (its icons still loading), ms. */
    var drawnBeforeDone = 0L
        private set

    /** Takes one pass at [now] and returns how many of its [islands] are in ([shown]). */
    fun pass(islands: List<Island>, now: Long): Int {
        val doneIds = islands.filter { it.done }.mapNotNull { it.page }.toSet()
        doneSince.keys.retainAll(doneIds)
        for (id in doneIds) doneSince.getOrPut(id) {
            drawnAt[id]?.let { drawnBeforeDone = maxOf(drawnBeforeDone, now - it) }
            now
        }
        for (i in islands) if (!i.undrawn && i.page != null) drawnAt.getOrPut(i.page) { now }
        last = islands
        lastAt = now
        return islands.count { shown(it, now) }
    }

    /**
     * Whether [island] is in at [now]: drawn, or one flat fill (never partly composited) whose page has been done a while
     * and that never drew. One that drew and then went flat lost its surface ([facts]), and is waited for until it draws
     * again: counted in, it was captured blank (#1945: CI's "6 of 12 drawn, 12 of 12 pages done after 15838 ms: in and
     * still", then "one flat fill after it had drawn" at the capture).
     */
    fun shown(island: Island, now: Long): Boolean =
        !island.undrawn || !island.partial && island.page?.let { it !in drawnAt } == true && emptyDone(island.page, now)

    private fun emptyDone(page: String?, now: Long): Boolean = page != null && doneSince[page]?.let { now - it >= emptyMs } == true

    /**
     * What the wait knew of the pages at its last pass. A page draws nothing only when its island was one flat fill
     * (not partly composited) on that pass, had been done for [emptyMs] by then, and never drew in any pass: an island
     * that drew and then went flat lost its surface (a page left inactive, #1486), and is no card that draws nothing.
     * [reported] is whether any island page reported at all.
     */
    fun facts(reported: Boolean): IslandMiss.WaitFacts = IslandMiss.WaitFacts(
        drawsNothing = last.filter { it.undrawn && !it.partial && it.page != null && it.page !in drawnAt && emptyDone(it.page, lastAt) }
            .mapNotNull { it.page }.toSet(),
        done = last.filter { it.done }.mapNotNull { it.page }.toSet(),
        drawn = drawnAt.keys.toSet(),
        reported = reported,
    )
}
