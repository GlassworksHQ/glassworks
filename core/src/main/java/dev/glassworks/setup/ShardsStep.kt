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
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.settings.settingsText
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LineIcon
import org.json.JSONArray
import org.json.JSONObject

private val T = Catalog("onboarding")

/**
 * Setup's "Add a little extra?" (#1878): the official shards this panel can run and doesn't have, all off to start with,
 * but for those that were asked about with the panes ([PanesQuestion]).
 * Continue downloads the picked ones ([ShardsInSetup]) and goes on as soon as they're in, or after [WAIT_MS] while they
 * still come: a shard never holds setup up. One that couldn't be added is said in one line, and the next Continue goes
 * on, or tries again where it was picked again. One that fails later is told on the dashboard ([ShardsNote]). Never
 * required; [answered] keeps the answer across restarts. Kiln asks the same on its own screen, and answers this.
 *
 * It installs, so it says over the tiles what access a shard has (docs/principles.md, Shards).
 */
class ShardsStep(
    private val shards: ShardsInSetup,
    private val answered: () -> Boolean,
    private val markAnswered: () -> Unit,
) : SetupStep {
    override val id = ID
    override val title: String get() = T("onboarding.extras.title")
    override val reason: String get() = T("onboarding.extras.title")

    override fun done(): Boolean = answered() || shards.left.isEmpty()

    override fun screen(context: Context, host: SetupHost): SetupScreen = Screen(context, host)

    /** The setup screen's card, with a small line over what there is to pick. */
    internal interface Card { fun fine(text: String) }

    private inner class Screen(private val context: Context, private val host: SetupHost) : SetupScreen {
        private val main = Handler(Looper.getMainLooper())
        private var tiles = emptyList<Pair<PanelExtensions.Offer, ChoiceTile>>()
        private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private var adding = false
        private var problem: String? = null
        private val goOn = Runnable { if (adding) next() }

        override fun bind(card: SetupCard, entered: Boolean) {
            if (entered) problem = null
            // What failed after setup had gone on: whoever comes back here reads it here.
            if (!host.preview && !adding && !shards.busy) shards.failures.takeIf { it.isNotEmpty() }?.let { problem = said(it); shards.told(it) }
            fill()
            card.title(T("onboarding.extras.title"))
            val body = T("onboarding.extras.body")
            val trust = settingsText("settings.shards.trust")
            if (card is Card) { card.body(body); card.fine(trust) } else card.body(body + "\n" + trust)
            for ((offer, tile) in tiles) {
                val on = shards.picked(offer.id, host.preview)
                val uses = T("onboarding.extras.uses", "what" to PanelExtensions.usesInWords(offer.uses))
                val by = offer.by.takeIf { offer.id !in ShardsInSetup.AMONG_PANES && it.isNotEmpty() }?.let { T("onboarding.extras.by", "who" to it) }
                tile.say(offer.name, listOfNotNull(line(offer), by, uses).joinToString("\n"), word = if (on) T("onboarding.extras.picked") else T("onboarding.extras.add"))
                tile.on = on
                tile.isEnabled = !adding
            }
            card.content(rows)
            when {
                problem != null -> card.status(problem, SetupCard.Tone.ROSE)
                else -> card.status(null)
            }
            card.primary(if (adding) T("onboarding.extras.adding") else T("onboarding.continue"), enabled = !adding) { apply() }
        }

        private fun fill() {
            if (tiles.map { it.first } == shards.left) return
            rows.removeAllViews()
            tiles = shards.left.mapIndexed { i, offer ->
                offer to ChoiceTile(context, icon(offer.id), wide = true, ChoiceTile.Role.SWITCH).also { t ->
                    t.onTap = { if (!adding) { shards.pick(offer.id, !shards.picked(offer.id, host.preview), host.preview); problem = null; host.redraw() } }
                    rows.addView(t, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = (10 * context.resources.displayMetrics.density).toInt() })
                }
            }
        }

        private fun apply() {
            // A queued second tap sees the selected shards as already tried while the first download still runs.
            if (adding) return
            if (host.preview || shards.nothingToAdd) return next()
            problem = null
            adding = true
            host.redraw() // no way back meanwhile: a button that works hides it (SetupOverlay)
            main.postDelayed(goOn, WAIT_MS)
            shards.add {
                if (!adding) return@add // setup went on without it: the dashboard tells ([ShardsNote])
                if (shards.failures.isEmpty()) return@add next()
                adding = false
                main.removeCallbacks(goOn)
                host.redraw() // says it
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

        internal fun icon(shard: String) = when (shard) { "photos" -> LineIcon.PHOTOS; "intercom" -> LineIcon.CALL; else -> LineIcon.PLATES }

        /** What it does in a few words; one that came later says its own. */
        internal fun line(offer: PanelExtensions.Offer) = when (offer.id) {
            "photos" -> T("onboarding.extras.photos")
            "intercom" -> T("onboarding.extras.intercom")
            else -> offer.description
        }

        /** What to know about the shards that are asked about with the panes ([ShardsInSetup.ours]): they may do what the app may. */
        internal fun ours(offers: List<PanelExtensions.Offer>): String? = when (offers.size) {
            0 -> null
            1 -> T("onboarding.panes.shard", "name" to offers[0].name)
            else -> T("onboarding.panes.shards", "one" to offers.dropLast(1).joinToString { it.name }, "other" to offers.last().name)
        }

        /** Why each didn't come, a line for each reason. */
        fun said(failed: List<ShardsInSetup.Fate>): String = failed.groupBy { it.why.orEmpty() }
            .map { (why, those) -> T("onboarding.extras.failed", "names" to those.joinToString { it.name }, "why" to why) }.joinToString("\n")
    }
}

/**
 * The shards picked in setup and what became of each, so nobody who picked one is left wondering: it came, or it failed
 * and why. Kept on disk ([load], [save]) until it was told, on the step or on the dashboard ([ShardsNote]): the app may
 * restart in between, at setup's own end too. A download that a restart cut off is taken up again, once ([start]).
 *
 * They're downloaded one after the other, so one that fails takes no other with it. A new one starts with the app's next
 * start: setup restarts it once, at its very end ([needsRestart]). Main thread, but for what [install] runs.
 */
class ShardsInSetup(
    private val read: () -> List<PanelExtensions.Offer>,
    private val install: (id: String, done: (String?) -> Unit) -> Unit,
    private val load: () -> String? = { null },
    private val save: (String?) -> Unit = {},
    private val post: (() -> Unit) -> Unit = Handler(Looper.getMainLooper()).let { h -> { block -> h.post(block) } },
    /** Setup's answer about the shards, kept across restarts ([SetupPrefs.extrasAnswered]). */
    private val answered: () -> Boolean = { false },
    private val markAnswered: () -> Unit = {},
) {
    companion object {
        /** The shards of our own that setup asks about among the panes. */
        val AMONG_PANES = setOf("photos", "intercom")
    }

    enum class State { ADDING, AGAIN, CAME, FAILED }

    /** What became of one that was picked. [why] it failed, in the panel's words. */
    class Fate(val id: String, val name: String, val state: State, val why: String? = null)

    /** What the panel could add when setup asked first: it stays as shards are added, so their tiles do. */
    val offers: List<PanelExtensions.Offer> by lazy { runCatching(read).getOrDefault(emptyList()) }

    /** Those that are asked about together with the panes, while nobody has answered for the shards. */
    val ours: List<PanelExtensions.Offer> get() = if (answered() && !withPanes) emptyList() else offers.filter { it.id in AMONG_PANES }

    /** Those the shards' own step still has to ask about. */
    val left: List<PanelExtensions.Offer> get() = if (withPanes) offers.filter { it.id !in AMONG_PANES } else offers

    /** [ours] were answered with the panes, in this process. */
    private var withPanes = false

    /** Continue on "What should it do?" answered for [ours] too. */
    fun askedWithPanes() {
        if (answered() || ours.isEmpty()) return
        withPanes = true
        if (left.isEmpty()) markAnswered()
    }

    private val wanted = LinkedHashSet<String>()

    /** What a preview picked: nothing of it is ever added, nor on when setup asks for real. */
    private val tryOut = HashSet<String>()

    private val tried = HashSet<String>()
    private val waiting = ArrayDeque<String>()
    private val told = ArrayList<() -> Unit>()
    private val fates = LinkedHashMap<String, Fate>()

    /** How many were added. */
    var added = 0
        private set

    /** A download still runs. */
    var busy = false
        private set

    /** A shard was added, and starts with the app. */
    val needsRestart: Boolean get() = ready.isNotEmpty()

    /** Those that couldn't be added, and nobody was told yet. */
    val failures: List<Fate> get() = fates.values.filter { it.state == State.FAILED }

    /** Those that were added since the app started: they run from its next start on. */
    val ready: List<Fate> get() = fates.values.filter { it.state == State.CAME }

    fun picked(id: String, preview: Boolean = false) = id in if (preview) tryOut else wanted

    fun pick(id: String, on: Boolean, preview: Boolean = false) {
        if (preview) { if (on) tryOut += id else tryOut -= id }
        else if (id !in tried) { if (on) wanted += id else wanted -= id }
    }

    fun forgetPreview() = tryOut.clear()

    val nothingToAdd: Boolean get() = wanted.all { it in tried }

    /**
     * The app started: those that were in by then run now. A download that the restart cut off starts again, and one that
     * was cut off twice is said to have failed.
     */
    fun start() {
        val kept = runCatching { parse(load()) }.getOrDefault(emptyList())
        if (kept.isEmpty() || fates.isNotEmpty()) return
        for (f in kept) when {
            f.state == State.FAILED -> fates[f.id] = f
            f.state == State.CAME || offers.none { it.id == f.id } -> {} // it's there, and runs
            f.state == State.AGAIN -> fates[f.id] = Fate(f.id, f.name, State.FAILED, T("onboarding.extras.cut_off"))
            else -> { fates[f.id] = Fate(f.id, f.name, State.AGAIN); wanted += f.id }
        }
        keep()
        if (!nothingToAdd) add {}
    }

    /** Adds the picked ones, then calls [done]: [failures] has those that couldn't be. */
    fun add(done: () -> Unit) {
        for (id in wanted.filter { it !in tried }) {
            waiting += id
            if (fates[id]?.state != State.AGAIN) fates[id] = Fate(id, name(id), State.ADDING)
        }
        keep()
        tried += wanted
        told += done
        if (!busy) { busy = true; next() }
    }

    /** They were told: nothing more to say about them. */
    fun told(those: List<Fate>) { those.forEach { fates -= it.id }; keep() }

    private fun name(id: String) = offers.firstOrNull { it.id == id }?.name ?: id

    private fun next() {
        val id = waiting.removeFirstOrNull()
        if (id == null) {
            busy = false
            told.toList().also { told.clear() }.forEach { it() }
            return
        }
        fun ended(why: String?) = post {
            if (why == null) { added++; fates[id] = Fate(id, name(id), State.CAME) }
            else { wanted -= id; tried -= id; fates[id] = Fate(id, name(id), State.FAILED, why) } // it can be picked again
            keep()
            next()
        }
        runCatching { install(id, ::ended) }.onFailure { ended(it.message ?: it::class.java.simpleName) }
    }

    private fun keep() = save(if (fates.isEmpty()) null else JSONArray(fates.values.map { f ->
        JSONObject().put("id", f.id).put("name", f.name).put("state", f.state.name).put("why", f.why)
    }).toString())

    private fun parse(kept: String?): List<Fate> = JSONArray(kept ?: return emptyList()).let { a ->
        (0 until a.length()).map(a::getJSONObject).map { o ->
            Fate(o.getString("id"), o.getString("name"), State.valueOf(o.getString("state")), o.optString("why").ifEmpty { null })
        }
    }
}
