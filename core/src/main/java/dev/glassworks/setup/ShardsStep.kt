/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import dev.glassworks.PanelExtensions
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupOp
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LineIcon

private val T = Catalog("onboarding")

/**
 * Setup's "Add a little extra?" (#1878): the official shards this panel can run and doesn't have, all off to start with.
 * Continue downloads the picked ones ([ShardsInSetup]) and goes on as soon as they're in, or after [WAIT_MS] while they
 * still come: a shard never holds setup up. One that couldn't be added is said in one line, and the next Continue goes
 * on, or tries again where it was picked again. Never required; [answered] keeps the answer across restarts. Kiln asks the same on its own screen, and answers this.
 */
class ShardsStep(
    private val shards: ShardsInSetup,
    private val answered: () -> Boolean,
    private val markAnswered: () -> Unit,
) : SetupStep {
    override val id = ID
    override val title: String get() = T("onboarding.extras.title")
    override val reason: String get() = T("onboarding.extras.title")

    override fun done(): Boolean = answered() || shards.offers.isEmpty()

    override val ops = mapOf("answer" to SetupOp { markAnswered(); null })

    override fun screen(context: Context, host: SetupHost): SetupScreen = Screen(context, host)

    private inner class Screen(private val context: Context, private val host: SetupHost) : SetupScreen {
        private val main = Handler(Looper.getMainLooper())
        private var tiles = emptyList<Pair<PanelExtensions.Offer, ChoiceTile>>()
        private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private var adding = false
        private var problem: String? = null
        private val goOn = Runnable { if (adding) next() }

        override fun bind(card: SetupCard, entered: Boolean) {
            if (entered) { adding = false; problem = null; main.removeCallbacks(goOn) }
            fill()
            card.title(T("onboarding.extras.title"))
            card.body(T("onboarding.extras.body"))
            for ((offer, tile) in tiles) {
                val on = shards.picked(offer.id)
                tile.say(offer.name, line(offer), word = if (on) T("onboarding.extras.added") else T("onboarding.extras.add"))
                tile.on = on
                tile.isEnabled = !adding
            }
            card.content(rows)
            when {
                adding -> card.status(T("onboarding.extras.adding"), SetupCard.Tone.MUTED)
                problem != null -> card.status(problem, SetupCard.Tone.ROSE)
                else -> card.status(null)
            }
            card.primary(T("onboarding.continue"), enabled = !adding) { apply() }
        }

        private fun fill() {
            if (tiles.map { it.first } == shards.offers) return
            rows.removeAllViews()
            tiles = shards.offers.mapIndexed { i, offer ->
                offer to ChoiceTile(context, icon(offer.id), wide = true, ChoiceTile.Role.SWITCH).also { t ->
                    t.onTap = { if (!adding) { shards.pick(offer.id, !shards.picked(offer.id)); problem = null; host.redraw() } }
                    rows.addView(t, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = (10 * context.resources.displayMetrics.density).toInt() })
                }
            }
        }

        private fun apply() {
            if (host.preview || shards.nothingToAdd) return next()
            problem = null
            adding = true
            host.redraw()
            main.postDelayed(goOn, WAIT_MS)
            shards.add { failed ->
                if (!adding) { shards.failedLate += failed; return@add } // setup went on without it: the end says so
                if (failed.isEmpty()) return@add next()
                adding = false
                main.removeCallbacks(goOn)
                problem = said(failed)
                host.redraw()
            }
        }

        private fun next() {
            adding = false
            main.removeCallbacks(goOn)
            if (!host.preview) markAnswered()
            host.next()
        }
    }

    companion object {
        /** Not `shards`: that's the setup channel's own key ([SetupChannel.CORE_KEYS]). */
        const val ID = "extras"

        /** How long Continue waits for the downloads before setup goes on without them. */
        const val WAIT_MS = 12_000L

        private fun icon(shard: String) = when (shard) { "photos" -> LineIcon.PHOTOS; "intercom" -> LineIcon.CALL; else -> LineIcon.PLATES }

        /** What it does in a few words; one that came later says its own. */
        private fun line(offer: PanelExtensions.Offer) = when (offer.id) {
            "photos" -> T("onboarding.extras.photos")
            "intercom" -> T("onboarding.extras.intercom")
            else -> offer.description
        }

        /** Why each didn't come, in one line. */
        fun said(failed: Map<String, String>): String = T("onboarding.extras.failed", "names" to failed.keys.joinToString(), "why" to failed.values.first())
    }
}

/**
 * The shards picked in setup and what came of them, once per process. They're downloaded one after the other, so one that
 * fails takes no other with it. A new one starts with the app's next start: setup restarts it once, at its very end
 * ([needsRestart]). Main thread, but for what [install] runs.
 */
class ShardsInSetup(
    private val read: () -> List<PanelExtensions.Offer>,
    private val install: (id: String, done: (String?) -> Unit) -> Unit,
    private val post: (() -> Unit) -> Unit = Handler(Looper.getMainLooper()).let { h -> { block -> h.post(block) } },
) {
    /** What the panel could add when setup asked first: it stays as shards are added, so their tiles do. */
    val offers: List<PanelExtensions.Offer> by lazy { runCatching(read).getOrDefault(emptyList()) }

    private val wanted = LinkedHashSet<String>()
    private val tried = HashSet<String>()
    private val waiting = ArrayDeque<String>()
    private val told = ArrayList<(Map<String, String>) -> Unit>()

    /** Names of the shards that couldn't be added this time, and why. */
    private val failed = LinkedHashMap<String, String>()

    /** Those that failed after setup had gone on: nobody was told yet. */
    val failedLate = LinkedHashMap<String, String>()

    /** How many were added. */
    var added = 0
        private set

    /** A download still runs. */
    var busy = false
        private set

    /** A shard was added, and starts with the app. */
    var needsRestart = false
        private set

    fun picked(id: String) = id in wanted
    fun pick(id: String, on: Boolean) { if (id !in tried) { if (on) wanted += id else wanted -= id } }

    val nothingToAdd: Boolean get() = wanted.all { it in tried }

    /** Adds the picked ones, then tells [done] those that failed: none when all went well. */
    fun add(done: (Map<String, String>) -> Unit) {
        if (!busy) failed.clear()
        waiting += wanted.filter { it !in tried }
        waiting.forEach { failedLate -= name(it) }
        tried += wanted
        told += done
        if (!busy) { busy = true; next() }
    }

    private fun name(id: String) = offers.firstOrNull { it.id == id }?.name ?: id

    private fun next() {
        val id = waiting.removeFirstOrNull()
        if (id == null) {
            busy = false
            val failures = failed.toMap()
            told.toList().also { told.clear() }.forEach { it(failures) }
            return
        }
        fun ended(why: String?) = post {
            if (why == null) { needsRestart = true; added++ }
            else { wanted -= id; tried -= id; failed[name(id)] = why } // it can be picked again
            next()
        }
        runCatching { install(id, ::ended) }.onFailure { ended(it.message ?: it::class.java.simpleName) }
    }
}
