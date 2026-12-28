/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/** The most passes [IslandPasses.awaitNext] backs off to between two full passes while nothing moves (#2560). */
private const val MAX_GAP_PASSES = 4L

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

    /** The gap to the next full pass while page reports hold the wait ([awaitNext]), ms; 0 before the first. */
    private var gapMs = 0L

    /**
     * The pages still pending (not done on the last pass) while a backed-off gap, longer than one pass, ran: an island
     * of theirs may have drawn and gone flat unseen in it, so [facts] never says they draw nothing (Codacy
     * r4980073542). Missed at the capture instead, their screen is drawn once more (#1442), whose wait starts again
     * at one pass's pace.
     */
    private val unseen = HashSet<String>()

    /**
     * Waits for the next full pass. 1620 x 8100 screenshots compete with the island pages for the emulator's CPU
     * (#2560: CI's b496 spent 37.6 s of a 56 s wait on 12 of them, 3 to 5 s each, while its pages hadn't run their
     * island script). While page reports block settling ([pending]), [poll] them between shots, and come back to a
     * pass on any progress; with none, the gap between passes doubles from [passMs] up to four times it, and comes
     * back to [passMs] on progress or once nothing is pending. Every pass taken still reads the pixels: an island
     * that drew and then went flat is seen (#1945). The last two passes before [deadline] are never backed off. A poll
     * the control server doesn't answer ([Poll.FAILED]) is retried: only failures lasting [passMs] fall back to a
     * pass, so a dead server still lands on the pixels.
     */
    fun awaitNext(
        pending: Boolean, deadline: Long, passMs: Long, clock: () -> Long, sleep: (Long) -> Unit,
        poll: () -> Poll,
    ) {
        val gap = if (pending && gapMs > 0) gapMs else passMs
        val until = minOf(clock() + gap, deadline - 2 * passMs)
        if (pending && gap > passMs) last.filter { !it.done }.mapNotNullTo(unseen) { it.page }
        sleep(500)
        var progressed = false
        var failingSince = -1L
        while (pending && clock() < until) {
            when (poll()) {
                Poll.PROGRESS -> { progressed = true; break }
                Poll.PENDING -> failingSince = -1L
                Poll.FAILED -> {
                    val at = clock()
                    if (failingSince < 0) failingSince = at
                    if (at - failingSince >= passMs) break
                }
            }
            val remaining = until - clock()
            if (remaining <= 0) break
            sleep(minOf(500, remaining))
        }
        gapMs = if (!pending || progressed) passMs else minOf(gap * 2, MAX_GAP_PASSES * passMs)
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
     * Nor is a page that was pending through a backed-off gap ([unseen]): a draw in it may have gone unseen. A page
     * already done when such a gap starts isn't recorded: a draw and a surface loss both inside that one gap still
     * read as drawing nothing, and the card is reported unsettled (not judged), never a pass; the window was one pass
     * long before the back-off (CodeRabbit's review 6414368418). [reported] is whether any island page reported at
     * all.
     */
    fun facts(reported: Boolean): IslandMiss.WaitFacts = IslandMiss.WaitFacts(
        drawsNothing = last.filter { it.undrawn && !it.partial && it.page != null && it.page !in drawnAt && it.page !in unseen && emptyDone(it.page, lastAt) }
            .mapNotNull { it.page }.toSet(),
        done = last.filter { it.done }.mapNotNull { it.page }.toSet(),
        drawn = drawnAt.keys.toSet(),
        reported = reported,
    )

    companion object {
        /**
         * Whether the no-report fallback applies: some pages are not [done], no island page has [reported] at all, and
         * [elapsedMs] is past [unreportedMs].
         */
        fun fallback(done: Int, total: Int, reported: Boolean, elapsedMs: Long, unreportedMs: Long): Boolean =
            done != total && !reported && elapsedMs > unreportedMs

        /**
         * Whether the island wait may enter its settle hold: every island slot is [shown] (so no island rect is still
         * flat without its page having been done long enough to draw nothing, #4840), and either every page is [done]
         * or the no-report [fallback] applies.
         */
        fun canFinish(shown: Int, total: Int, done: Int, reported: Boolean, elapsedMs: Long, unreportedMs: Long): Boolean =
            shown == total && (done == total || fallback(done, total, reported, elapsedMs, unreportedMs))
    }
}
