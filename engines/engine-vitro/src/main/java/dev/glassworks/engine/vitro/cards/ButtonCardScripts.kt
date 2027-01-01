/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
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

    private var unit: CardScriptUnit? = null
    private var paused = false
    private var tries = 0

    /** An answer that waits for states it read which Home Assistant hasn't sent yet. */
    private var held: (() -> Unit)? = null
    private var heldFor: Set<String> = emptySet()

    /** What it waited for in vain: once is enough. */
    private val absent = HashSet<String>()
    private var endHold: (() -> Unit)? = null

    /** The card's config before the first answer: as it last looked, else without its scripts' values. */
    val first: JSONObject = host.looks[key] ?: places.blank

    /** Whether the card has a look of its own: [first] is one, or an answer came. */
    var drawn = key in host.looks
        private set

    /** An answer is on its way for every change of the card's entity: the card draws that change with it. */
    val running: Boolean get() = unit != null

    /** What a run was asked, kept for its answer. Only on the engine's thread. */
    private var askedFor: EntityState? = null
    private var asked: List<ButtonCardPlaces.Place> = emptyList()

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
        asked = places.used(ButtonCardStates.match(states, s))
        return JSONObject()
            .put("entity", entityId).put("language", HaLocale.current.language).put("variables", variables)
            .put("user", ctx.haUser().takeIf { it.length() > 0 }?.let { u -> JSONObject().also { o -> USER_FIELDS.forEach { f -> if (u.has(f)) o.put(f, u.opt(f)) } } }?.toString().orEmpty())
            .put("scripts", JSONArray().also { a -> asked.forEach { p -> a.put(JSONArray().put(if (p.kind == ButtonCardPlaces.Kind.NAME) "name" else "text").put(p.source)) } })
            .toString().toByteArray()
    }

    private fun answered(answer: CardScriptAnswer) {
        val s = askedFor
        val values = answer.text?.let(::values)
        val raw = if (values == null || values === FAILED) null else places.with(values)
        val outcome: () -> Unit = {
            when {
                values == null -> leave()
                raw == null -> { drawn = true; show.failed() }
                else -> { drawn = true; host.looks[key] = raw; show.draw(raw, s) }
            }
            pause(paused)
        }
        ctx.main.post { if (unit != null) take(answer.reads, outcome) }
    }

    /** Each script's value, [FAILED] when one threw, or null for one Vitro can't show. */
    private fun values(text: String): Map<ButtonCardPlaces.Place, ScriptValue>? {
        if (text.startsWith("{")) return FAILED
        val got = JSONArray(text)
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

    private fun take(reads: List<String>, outcome: () -> Unit) {
        // Vitro follows what the dashboard names. What only a script does joins it, as with a web card.
        for (id in reads) if (followed.add(id)) if (id == CardScriptAnswer.EVERY) ctx.watchAllEntities() else ctx.watchEntity(id)
        letGoOfHeld()
        val missing = followed.filterTo(HashSet()) { it != CardScriptAnswer.EVERY && it !in absent && !ctx.store.isSettled(it) }
        if (missing.isEmpty()) return outcome()
        held = outcome
        heldFor = missing
        endHold = ctx.store.subscribeSnapshot { ctx.main.post { if (held != null && heldFor.all(ctx.store::isSettled)) release.run() } }
        ctx.main.postDelayed(release, MISSING_WAIT_MS)
    }

    private val release = Runnable {
        absent += heldFor.filterNot(ctx.store::isSettled)
        held?.let { letGoOfHeld(); it() }
    }

    private fun letGoOfHeld() {
        held = null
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

        /** [config]'s scripts, or null when it has none Vitro runs, or gave up on them. */
        fun of(ctx: VitroCardContext, config: CardConfig, show: Shown): ButtonCardScripts? {
            if (!ScriptCards.on || ScriptCards.gaveUp(config)) return null
            val places = ButtonCardPlaces.of(config.raw) ?: return null
            return ButtonCardScripts(ctx, config, places, ctx.session.cardScripts(ctx.context) ?: return null, show)
        }
    }
}
