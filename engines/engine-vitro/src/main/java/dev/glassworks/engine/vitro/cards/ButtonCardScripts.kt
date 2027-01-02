/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock
import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.scripts.CardScriptAnswer
import dev.glassworks.engine.vitro.scripts.CardScriptHost
import dev.glassworks.engine.vitro.scripts.CardScriptUnit
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The JavaScript of one button-card ([ButtonCardPlaces]), run in the script engine's process: what it gives becomes the card's config
 * for its next render, together with the state it was worked out for. The card keeps its last look until then, and nothing waits on the
 * main thread. Main thread, but for what the engine calls.
 */
internal class ButtonCardScripts private constructor(
    private val ctx: VitroCardContext,
    private val config: CardConfig,
    private val places: ButtonCardPlaces,
    private val host: CardScriptHost,
    private val show: Shown,
) {
    /** What the card does with an answer. */
    interface Shown {
        /** Draw [raw], the card's config with its scripts' values in it, for [s]. */
        fun draw(raw: JSONObject, s: EntityState?)

        /** A script threw: button-card shows Home Assistant's error card until one of its states changes. */
        fun failed()

        /** Only a browser can run or show this card ([ScriptCards.giveUp]): its view has to be built again. */
        fun leave()
    }

    private val entityId: String? = (config.raw.opt("entity") as? String)?.ifEmpty { null }?.let(ButtonCardJs::literal)
    private val states: JSONArray? = config.raw.optJSONArray("state")
    private val variables: String = config.raw.optJSONObject("variables")?.toString().orEmpty()
    private val readsUser = places.all.any { USER.containsMatchIn(it.source) } || USER.containsMatchIn(variables)
    private val key = config.raw.toString()
    private val followed = HashSet<String>()

    /** The card follows every state there is. */
    private var all = false

    private var unit: CardScriptUnit? = null
    private var paused = false
    private var tries = 0

    /** What the card shows: the values and the state they were worked out for. */
    private var drawnValues: Map<ButtonCardPlaces.Place, ScriptValue>? = null
    private var drawnFor: EntityState? = null

    /** An answer that waits for states it read which Home Assistant hasn't sent yet. */
    private var held: (() -> Unit)? = null
    private var heldSince = 0L

    /** The states it was worked out without, and how many there were in all. */
    private var heldMissing: Set<String> = emptySet()
    private var heldSeen = 0

    /** How long it had waited when some of those had come; -1: none has. */
    private var lateSince = -1L

    /** How long the card may still wait for states, all waits together. */
    private var mayWait = MISSING_WAIT_MS

    /** What it waited for in vain: once is enough. */
    private val absent = HashSet<String>()
    private var endHold: (() -> Unit)? = null

    /** How the card last looked. Old words beside a new state would be wrong, for seconds if the process has to start. */
    private val look = host.looks[key]?.takeIf { it.state == entityId?.let { id -> ctx.store[id] } }

    /** The card's config before the first answer: as it last looked, else as much as it can say without its scripts. */
    val first: JSONObject = look?.raw ?: places.meanwhile

    /** Whether the card has a look of its own: [first] is one, or an answer came. */
    var drawn = look != null
        private set

    /** The first answer may take seconds: the card shows [first] with its first frame. */
    val slow: Boolean = look == null && !host.quick

    /** An answer is on its way for every change of the card's entity: the card draws that change with it. */
    val running: Boolean get() = unit != null

    /** What a run was asked, kept for its answer. Only on the engine's thread. */
    private var askedFor: EntityState? = null
    private var askedOf = 0
    private var asked: List<ButtonCardPlaces.Place> = emptyList()

    /** The arguments of the last run, and what they were made of: the options used, the user and the language. Only on the engine's thread. */
    private var packed: ByteArray? = null
    private var packedOf: List<ButtonCardPlaces.Place> = emptyList()
    private var packedFor = "" to ""

    /** The last answer that was judged, and what it was worked out for. Only on the engine's thread. */
    private var toldText: String? = null
    private var toldFor: EntityState? = null
    private var toldOf: List<ButtonCardPlaces.Place> = emptyList()

    /** The answers that were judged, counted, and which of them the card shows, or -1: while that's the last one, the same again changes nothing. */
    @Volatile private var told = 0
    @Volatile private var shown = -1

    /** The card was drawn for [s], maybe without a word of its scripts: with an old answer, for a state it may leave again before they run. Main thread. */
    fun drew(s: EntityState?) { if (s != drawnFor) { drawnFor = s; shown = -1 } }

    /** The card came on the page. */
    fun start() {
        if (unit != null) return
        // `user` is there from the start in Home Assistant's page. Here it comes with the connection.
        if (readsUser && ctx.haUser().length() == 0 && tries++ < USER_TRIES) {
            ctx.main.postDelayed(again, USER_WAIT_MS)
            return
        }
        unit = host.unit(SPACE, ::args, ::answered)
        pause(paused)
    }

    private val again = Runnable { start() }

    fun end() {
        tries = 0
        ctx.main.removeCallbacks(again)
        unit?.end()
        unit = null
        letGoOfHeld()
    }

    /** Nobody sees the card. Its first answer comes all the same: the cards below it stand where its texts put them. */
    fun pause(paused: Boolean) {
        this.paused = paused
        if (drawn) unit?.pause(paused)
    }

    private fun args(): ByteArray {
        val s = entityId?.let { ctx.store[it] }
        askedFor = s
        askedOf = ctx.store.count
        asked = places.used(ButtonCardStates.match(states, s))
        val user = ctx.haUser().takeIf { it.length() > 0 }?.let { u -> JSONObject().also { o -> USER_FIELDS.forEach { f -> if (u.has(f)) o.put(f, u.opt(f)) } } }?.toString().orEmpty()
        val language = HaLocale.current.language
        // The same ones nearly always, and then the process has them.
        val last = packed
        if (last != null && asked == packedOf && user == packedFor.first && language == packedFor.second) return last
        return JSONObject()
            .put("entity", entityId).put("language", language).put("variables", variables).put("user", user)
            .put("scripts", JSONArray().also { a -> asked.forEach { p -> a.put(JSONArray().put(shownAs(p)).put(p.source)) } })
            .toString().toByteArray().also { packed = it; packedOf = asked; packedFor = user to language }
    }

    /** How button-card shows what the script at [p] gives (`said` in button-card.js). */
    private fun shownAs(p: ButtonCardPlaces.Place) = when (p.kind) {
        ButtonCardPlaces.Kind.NAME -> "name"
        ButtonCardPlaces.Kind.ICON, ButtonCardPlaces.Kind.COLOR -> "value"
        ButtonCardPlaces.Kind.STATE -> if (config.raw.text("layout")?.endsWith("name_state") == true) "joined" else "text"
        else -> "text"
    }

    private fun answered(answer: CardScriptAnswer) {
        // A state that many cards read changes all the time, and nearly all of them say the same again.
        if (shown == told && answer.text != null && answer.text == toldText && askedFor == toldFor && asked == toldOf && answer.reads.isEmpty() && answer.missing.isEmpty()) return
        val n = told + 1
        told = n
        toldText = answer.text; toldFor = askedFor; toldOf = asked
        // An answer that's too much for what judges it (brackets in brackets, thousands deep) is one only a browser shows.
        val outcome: () -> Unit = runCatching { judged(answer, askedFor, n) }.getOrElse { ::leave }
        val seen = maxOf(askedOf, host.listed)
        ctx.main.post { if (unit != null) take(answer, seen, outcome) }
    }

    /** What the card does with [answer], the [n]th, worked out for [s]. */
    private fun judged(answer: CardScriptAnswer, s: EntityState?, n: Int): () -> Unit {
        val values = answer.text?.let(::values)
        val raw = if (values == null || values === FAILED) null else places.with(values)
        val placed = raw != null && values!!.keys.any { it.kind == ButtonCardPlaces.Kind.COLOR } && ButtonCardCompat.placesGradient(raw)
        return {
            when {
                values == null || placed -> leave()
                raw == null -> { drawn = true; drawnValues = null; show.failed() }
                values == drawnValues && s == drawnFor -> shown = n
                else -> { drawn = true; drawnValues = values; drawnFor = s; host.looks[key] = CardScriptHost.Look(raw, s); show.draw(raw, s); shown = n }
            }
            pause(paused)
        }
    }

    /** Each script's value, [FAILED] when one threw, or null for one Vitro can't show. */
    private fun values(text: String): Map<ButtonCardPlaces.Place, ScriptValue>? {
        if (text.startsWith("{")) return FAILED
        val got = runCatching { JSONArray(text) }.getOrNull() ?: return null
        val out = LinkedHashMap<ButtonCardPlaces.Place, ScriptValue>()
        for ((i, p) in asked.withIndex()) {
            val v = got.optJSONObject(i)
            val said = v?.opt("v") as? String
            if (v?.has("o") == true || said != null && !shows(p, said)) return null
            out[p] = ScriptValue(said, falsy = v == null || v.has("f"), undefined = v == null)
        }
        return out
    }

    /** Whether Vitro shows [value] at [p] as a browser would: what the compatibility check asks of a value in the config. */
    private fun shows(p: ButtonCardPlaces.Place, value: String): Boolean = when {
        // Vitro would read the brackets as a template of the config's.
        ButtonCardJs.bracketed(value) -> false
        value.isEmpty() -> true
        p.kind == ButtonCardPlaces.Kind.ICON -> value.startsWith("mdi:") || value.startsWith("hass:")
        // Vitro would fetch a picture's address, and a script can write a state into it.
        p.kind == ButtonCardPlaces.Kind.COLOR && ADDRESS.containsMatchIn(value) -> false
        p.kind == ButtonCardPlaces.Kind.COLOR ->
            !ButtonCardCss.spills(JSONArray().put(JSONObject().put(p.property, value))) &&
                ButtonCardCss.declarations(JSONArray().put(JSONObject().put(p.property, value)))!!.all { ButtonCardCss.problem(p.part!!, it) == null }
        else -> !ButtonCardCompat.isHtml(value)
    }

    private fun take(answer: CardScriptAnswer, seen: Int, outcome: () -> Unit) {
        // Vitro follows what the dashboard names. What only a script does joins it, as with a web card.
        if (!all) {
            val new = answer.reads.filter(followed::add)
            all = CardScriptAnswer.EVERY in new || followed.size > MOST_FOLLOWED
            if (all) { mayWait += ALL_WAIT_MS; ctx.watchAllEntities() } else if (new.isNotEmpty()) ctx.watchEntities(new)
        }
        // A view beside the page has the states it names and no more, so a count of all would be wrong for good.
        if (all && ctx.scope.beside != null && !allThere()) return leave()
        if (held == null) heldSince = SystemClock.uptimeMillis()
        held = outcome
        heldMissing = answer.missing
        heldSeen = seen
        decide()
    }

    /** Shows the newest answer, or has it wait: for states to come, and then for the answer they make. */
    private fun decide() {
        if (held == null) return
        ctx.main.removeCallbacks(release)
        val waited = SystemClock.uptimeMillis() - heldSince
        val late = heldMissing.any { ctx.store[it] != null } || all && ctx.store.count > heldSeen
        val left = when {
            // What it was worked out without is here now, and the scripts run again for it.
            // A count of some is wrong, however long the right one takes on a slow panel.
            late -> { if (lateSince < 0) lateSince = waited; maxOf(lateSince + AGAIN_MS, if (all) mayWait else 0) - waited }
            settled() -> 0L
            else -> mayWait - waited
        }
        if (!late) lateSince = -1
        if (left <= 0) return release.run()
        if (endHold == null) endHold = ctx.store.subscribeSnapshot { ctx.main.post(settling) }
        ctx.main.postDelayed(release, left)
    }

    private val settling = Runnable { decide() }

    private fun allThere() = ctx.store.answeredAll || ctx.store.settledAll
    private fun settled() = if (all) allThere() else followed.all { it in absent || ctx.store.isSettled(it) }

    private val release = Runnable {
        mayWait -= SystemClock.uptimeMillis() - heldSince
        if (!all) absent += followed.filterNot(ctx.store::isSettled)
        held?.let { letGoOfHeld(); it() }
    }

    private fun letGoOfHeld() {
        held = null
        lateSince = -1
        ctx.main.removeCallbacks(release)
        endHold?.invoke()
        endHold = null
    }

    private fun leave() {
        ScriptCards.giveUp(config)
        end()
        show.leave()
    }

    companion object {
        private const val SPACE = "button-card"
        private val FAILED: Map<ButtonCardPlaces.Place, ScriptValue> = HashMap()
        /** Any way CSS names something to fetch, an escaped one too. */
        private val ADDRESS = Regex("""url|image|src|//|\\|@""", RegexOption.IGNORE_CASE)
        private val USER = Regex("""\buser\b""")
        private val USER_FIELDS = listOf("id", "name", "is_admin", "is_owner")
        private const val USER_WAIT_MS = 200L
        private const val USER_TRIES = 50

        /** How long a card waits for states only its scripts name before it shows what they make without them. */
        private const val MISSING_WAIT_MS = 2_000L

        /** And for all of them, which come in parts: a count of some is wrong. */
        private const val ALL_WAIT_MS = 8_000L

        /** And for the answer that a state which came makes. It takes a few milliseconds, or a new process. */
        private const val AGAIN_MS = 1_000L

        /** More single states than this, and the card follows all. */
        private const val MOST_FOLLOWED = 200

        /** [config]'s scripts, or null when it has none Vitro runs, or gave up on them. */
        fun of(ctx: VitroCardContext, config: CardConfig, show: Shown): ButtonCardScripts? {
            if (!ScriptCards.on || ScriptCards.gaveUp(config)) return null
            val places = ButtonCardPlaces.of(config.raw) ?: return null
            return ButtonCardScripts(ctx, config, places, ctx.session.cardScripts(ctx.context) ?: return null, show)
        }
    }
}
