/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.PanelExtensions
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "What should it do?" as one question on the panel's own screen: the panes ([PanesStep]) and the shards that belong with
 * them ([ShardsInSetup.ours]) are answered by one Continue. Nobody who sets up a panel can tell one from the other. A shard
 * from anybody else has its own step after this one ([ShardsStep]), and Kiln its own screen for them. The logic only: what it
 * looks like is [SetupOverlay]'s. Main thread, but for the panes' work.
 */
class PanesQuestion(
    private val panes: PanesStep,
    private val shards: ShardsInSetup?,
    /** Runs a block on the main thread. */
    private val post: (() -> Unit) -> Unit,
    /** Runs a block on the main thread, later. */
    private val later: (ms: Long, () -> Unit) -> Unit,
    private val background: (() -> Unit) -> Unit = { Thread(it, "glassworks-setup-panes").apply { isDaemon = true; start() } },
) {
    /** The shards asked about here. */
    val extras: List<PanelExtensions.Offer> get() = shards?.ours.orEmpty()

    /**
     * How it went: [problem] in words, or null when everything is on; [failed] has the panes that didn't start, by their
     * place. [answer]: which of the panes' answers this is ([PanesStep.answers]).
     */
    class Outcome(val problem: String?, val failed: List<Int>, val answer: Int)

    fun picked(offer: PanelExtensions.Offer, preview: Boolean) = shards?.picked(offer.id, preview) == true

    fun pick(offer: PanelExtensions.Offer, on: Boolean, preview: Boolean) { shards?.pick(offer.id, on, preview) }

    /**
     * Turns on what's [wanted] of the panes, touching only those that [changed] (null: all), and adds the shards that were picked, both at once, and calls [done]. A download
     * that takes longer than [ShardsStep.WAIT_MS] goes on by itself, and the dashboard says how it ended ([ShardsNote]).
     */
    fun answer(wanted: BooleanArray, budgetMs: Long, changed: BooleanArray? = null, done: (Outcome) -> Unit) {
        var panesDone: PanesStep.Outcome? = null
        var shardsDone = shards == null || extras.isEmpty() || shards.nothingToAdd
        val told = AtomicBoolean()
        fun end() {
            val o = panesDone ?: return
            if (!shardsDone || !told.compareAndSet(false, true)) return
            val lost = shards?.failures.orEmpty().filter { f -> extras.any { it.id == f.id } }
            if (o.problem == null) shards?.askedWithPanes()
            if (lost.isNotEmpty()) shards?.told(lost) // here, so not on the dashboard again
            done(Outcome(listOfNotNull(o.problem, lost.takeIf { it.isNotEmpty() }?.let(ShardsStep::said)).joinToString("\n").ifEmpty { null }, o.failed, o.answer))
        }
        if (!shardsDone) {
            shards?.add { shardsDone = true; end() }
            later(ShardsStep.WAIT_MS) { shardsDone = true; end() }
        }
        background { val o = panes.attempt(wanted, budgetMs, changed); post { panesDone = o; end() } }
    }
}
