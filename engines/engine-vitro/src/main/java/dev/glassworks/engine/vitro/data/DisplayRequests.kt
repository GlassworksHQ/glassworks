/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The requests for HA's display data (`frontend/get_translations`, `frontend/get_icons`) a client sends for its
 * entities, as HA's frontend loads them ([HaBootstrapMetadata.loadDisplayFor] and its connect).
 *
 * - **Every loaded component's words at connect** ([loadComponentWords]): one `entity_component` request with no
 *   `integration`, as HA's `hassConnected` sends it, so a domain the dashboard doesn't follow (an update's More Info)
 *   has its state words before anything shows it (#1749). On HA 2026.12 that's at most 57 components, 824 keys, about
 *   63 KB in English for an install that loaded them all. While it's out, the per-domain path doesn't ask for words
 *   again: the domains it would have asked wait for its answer. Once it succeeds, both the domains present in the
 *   answer and the components HA already listed as loaded when the request went out ([loadedComponents]) are marked
 *   answered, so loaded domains without `entity_component` keys are not asked a second time, while components not yet
 *   loaded (when panel and HA boot together) keep the fallback until `component_loaded` or a per-domain ask fetches them.
 * - **Per domain and integration** ([load]): the icons (HA loads those lazily, per domain), and the words of an
 *   integration's entities (once the user's language is known) or a domain the connect request didn't cover. Each is
 *   asked once per connection.
 *
 * - **The components HA loads later** ([componentLoaded]): their words again, once HA's burst of `component_loaded`
 *   events pauses, as HA's frontend refetches (`translations-mixin.ts`, 500 ms), but only theirs.
 *
 * Each request is counted on [displayCount] for its connection and settled by [settle], which re-renders once all of
 * them are in; [apply] writes what came, while the client is open, and [wordsIn] tells a More Info sheet waiting for
 * words as each answer of them lands, not when the last display request does.
 */
internal class DisplayRequests(
    private val transport: HaWsTransport,
    private val displayCount: DisplayCount,
    private val apply: (write: () -> Unit) -> Unit,
    private val settle: (gen: Int) -> Unit,
    private val wordsIn: (gen: Int) -> Unit,
    /** `components` array from connection [gen]'s initial `get_config`, or null when unavailable. */
    private val loadedComponents: (gen: Int) -> JSONArray? = { null },
    private val onComponentsSettled: () -> Unit = {},
    /** Each component as it loads, before its burst has settled. */
    private val onComponentLoaded: (component: String) -> Unit = {},
) {
    private val lock = Any()

    /** The connect request out or answered ([seq] names it: a newer one, after a language change, replaces it). */
    private var allWordsSeq = 0
    private var allWordsGen = -1
    private var allWordsIn = true

    /** Domains whose words the per-domain path left to the connect request still out. Guarded by [lock]. */
    private val deferred = LinkedHashSet<String>()
    /** Icon lookups deferred until after first paint (`gen` -> (domains, platforms)). Guarded by [lock]. */
    private var deferredIconsGen = -1
    private val deferredIconDomains = LinkedHashSet<String>()
    private val deferredIconPlatforms = LinkedHashSet<String>()

    /** The connection whose user's language is known ([languageKnown]), and the one the startup wants words on. */
    private var languageGen = -1
    private var wantedGen = -1

    /**
     * The connection whose startup follows its components ([followComponents]): the only one a request for every
     * component's words may go on, or be marked sent on ([loadComponentWords]). Guarded by [lock].
     */
    private var followingGen = -1

    /**
     * Whether connection [gen]'s startup has followed its components: before it has (signing in, or between connections,
     * [gen] not signed in yet), that startup asks for every word it needs itself.
     */
    fun following(gen: Int): Boolean = synchronized(lock) { followingGen == gen }

    /**
     * A language change's clear ([forget], the words in the old language), as one step with reading the connection it's
     * for: under [lock], which [followComponents] takes too, so no connection's startup asks for words in between (a
     * reconnect between reading the generation and the clear forgot the new connection's words, then asked for them
     * on the old one, which sends nothing: #1834 review). The connection to ask for them again on, or null when its
     * startup hasn't followed its components yet and asks for them all itself, after this.
     */
    fun languageChanged(forget: () -> Unit): Int? = synchronized(lock) {
        val gen = transport.generation
        forget()
        gen.takeIf { followingGen == it }
    }

    /**
     * The startup's turn for every component's words ([loadComponentWords]), sent once the user's language is known
     * ([languageKnown]): a request in the device's language would only be asked again in theirs (#1793). A language
     * that hasn't come within [LANGUAGE_WAIT_MS] is the one Vitro has, as when HA refuses the subscription: the words
     * the gate holds back, the integrations' too ([load]), don't wait for an event that never comes (#1826).
     */
    fun loadComponentWordsOnceLanguageKnown() {
        val gen = transport.generation
        val now = synchronized(lock) {
            wantedGen = gen
            languageGen == gen && allWordsGen != gen
        }
        if (now) loadComponentWords(gen) else transport.schedule(LANGUAGE_WAIT_MS) { languageKnown(gen) }
    }

    /**
     * The user's language is known on connection [gen]: its subscription's first event, applied, or the subscription
     * refused (the language Vitro has stays). The startup's request goes out now if it was waiting, unless the language's
     * change has sent one already. A connection that has ended since changes nothing.
     */
    fun languageKnown(gen: Int) {
        val now = synchronized(lock) {
            if (gen != transport.generation) return
            if (languageGen == gen) return
            languageGen = gen
            wantedGen == gen && allWordsGen != gen
        }
        if (now) loadComponentWords(gen)
    }

    /**
     * The entity registry came, or changed, on connection [gen]: the `entity` words of its integrations with a
     * `translation_key` go out now, if every component's have (the user's language is known then), else with them.
     */
    fun registryLoaded(gen: Int) {
        if (synchronized(lock) { allWordsGen == gen }) loadIntegrationWords(gen)
    }

    /**
     * Every integration's `entity` words that an entity in the registry reads by its `translation_key` (#1793), as HA's
     * frontend loads the `entity` category at connect, but only theirs: the unfiltered category runs to megabytes on an
     * install with a few large integrations (HA 2026.12: 2.5 MB for every integration's), where these are what Vitro can
     * show. Each once per connection and language; their icons stay the per-domain path's.
     */
    private fun loadIntegrationWords(gen: Int) {
        // Each integration's words are asked for once per connection and language (`pw:`, which [load] reserves too, as
        // it asks): whichever asks first has them on their way, and the other leaves them be.
        val want = HaDisplay.keyedPlatforms().filter { !HaDisplay.hasPlatformWords(it) }
        val names = displayCount.reserve(gen, want.map { "pw:$it" }).map { it.substring(3) }
        ask(gen, "frontend/get_translations", "entity", names) {
            HaDisplay.applyTranslations(it, false, names)
        }
    }

    /**
     * Every loaded component's `entity_component` words, in one request, on connection [gen]: the one its caller checked
     * (the gate's, under [lock]), or the current one. A connection that has ended since sends nothing: a reconnect
     * between the check and here must not send the new connection's request before its own language is known.
     *
     * Nor one whose startup hasn't followed its components yet ([following]), from another thread (a language change on
     * HaFrontend's): just signed in, the request would go before its `component_loaded` subscription (#1824); not signed
     * in yet, it would be marked sent on it and never go (#1826). Its startup asks for them, in the language then.
     */
    fun loadComponentWords(gen: Int = transport.generation) {
        if (!following(gen)) return
        if (!displayCount.count(gen)) return // counts only on the current connection
        val seq = synchronized(lock) {
            // Checked again under the lock that marks it sent: one that ended after the count settles it and sends nothing.
            if (gen != transport.generation) null else run {
                // A new connection's: what an ended one left waiting was asked for on it, and goes with it. A language
                // change keeps them (they're asked in the new language once this answers).
                if (allWordsGen != gen) deferred.clear()
                // Every loaded component's words, those of the components a burst waits on too ([componentLoaded]).
                loaded.clear()
                allWordsGen = gen
                allWordsIn = false
                ++allWordsSeq
            }
        } ?: return settle(gen)
        val language = HaLocale.current.language
        val msg = JSONObject().put("type", "frontend/get_translations").put("category", "entity_component").put("language", language)
        val sent = transport.request(msg, expectedGen = gen) { res ->
            if (gen != transport.generation) return@request
            // Words in a language the user has left since: that language's request is on its way.
            val result = if (res.optBoolean("success", false) && language == HaLocale.current.language) res.optJSONObject("result") else null
            result?.let { r ->
                // Initial `get_config` was sent before this request on the same ordered socket, so its components are
                // already known here and guaranteed to be a subset of what HA had loaded when answering this request.
                val loaded = topLevelComponents(loadedComponents(gen))
                val covered = if (loaded.isEmpty()) domainsOf(r) else domainsOf(r) + loaded
                apply { HaDisplay.applyTranslations(r, true, covered) }
            }
            // What it lacked (or all deferred domains if HA refused it) is asked for before telling waiting sheets (#1826).
            componentWordsIn(gen, seq)
            if (result != null) wordsIn(gen)
            settle(gen)
        }
        if (sent < 0) {
            componentWordsIn(gen, seq)
            settle(gen) // not sent (the connection is going): nothing else will settle it
        }
        loadIntegrationWords(gen) // with them, in the same language, once the registry says which
    }

    /** The connect request [seq] is answered: the domains left to it that still lack words are asked for one by one. */
    private fun componentWordsIn(gen: Int, seq: Int) {
        val later = synchronized(lock) {
            if (seq != allWordsSeq) return
            allWordsIn = true
            deferred.toList().also { deferred.clear() }
        }
        val words = later.filter { !HaDisplay.hasWords(it) }
        ask(gen, "frontend/get_translations", "entity_component", words) { HaDisplay.applyTranslations(it, true, words) }
    }

    /**
     * Asks for what [entityIds] lack, on connection [gen]: their domains' icons and words, and their integrations'
     * (for the ones with a translation key). Words the connect request is still fetching wait for it. When
     * [deferIcons] is true, `frontend/get_icons` is held until [flushDeferredIcons].
     */
    fun load(gen: Int, entityIds: Collection<String>, deferIcons: Boolean = false) {
        val (domains, platforms) = HaDisplay.missingFor(entityIds)
        // Marked asked only while the batch's connection is current: a stale batch leaves the next connection's set alone.
        val newDomains = displayCount.reserve(gen, domains.map { "d:$it" }).map { it.substring(2) }
        val newPlatforms = displayCount.reserve(gen, platforms.map { "p:$it" }).map { it.substring(2) }
        val words = synchronized(lock) {
            val missing = newDomains.filter { !HaDisplay.hasWords(it) }
            if (allWordsGen == gen && !allWordsIn) {
                deferred += missing
                emptyList()
            } else {
                missing
            }
        }
        if (deferIcons) {
            synchronized(lock) {
                // As above: a stale batch leaves the next connection's queue alone.
                if (gen != transport.generation) return@synchronized
                if (deferredIconsGen != gen) {
                    deferredIconsGen = gen
                    deferredIconDomains.clear()
                    deferredIconPlatforms.clear()
                }
                deferredIconDomains += newDomains
                deferredIconPlatforms += newPlatforms
            }
        } else {
            ask(gen, "frontend/get_icons", "entity_component", newDomains) { HaDisplay.applyIcons(it, true, newDomains) }
            ask(gen, "frontend/get_icons", "entity", newPlatforms) { HaDisplay.applyIcons(it, false, newPlatforms) }
        }
        ask(gen, "frontend/get_translations", "entity_component", words) { HaDisplay.applyTranslations(it, true, words) }
        // An integration's words: not before the user's language is known on this connection (#1826), when the startup
        // asks for every keyed integration's, this one's included ([loadIntegrationWords]); in the device's language
        // they would only be asked again in theirs.
        if (synchronized(lock) { languageGen != gen }) return
        // Not once in (its icons may not be), and not twice on this connection and language (`pw:`, shared with the
        // connect's request, [loadIntegrationWords]): reserved here only for the ones asked now.
        val platformWords = displayCount.reserve(gen, newPlatforms.filter { !HaDisplay.hasPlatformWords(it) }.map { "pw:$it" }).map { it.substring(3) }
        ask(gen, "frontend/get_translations", "entity", platformWords) { HaDisplay.applyTranslations(it, false, platformWords) }
    }

    /** Sends any `frontend/get_icons` lookups that were held until after first paint on the active connection. */
    fun flushDeferredIcons() {
        val gen = transport.generation
        val (doms, plats) = synchronized(lock) {
            if (deferredIconsGen != gen) return
            val d = deferredIconDomains.toList().also { deferredIconDomains.clear() }
            val p = deferredIconPlatforms.toList().also { deferredIconPlatforms.clear() }
            d to p
        }
        ask(gen, "frontend/get_icons", "entity_component", doms) { HaDisplay.applyIcons(it, true, doms) }
        ask(gen, "frontend/get_icons", "entity", plats) { HaDisplay.applyIcons(it, false, plats) }
    }

    private fun ask(gen: Int, type: String, category: String, names: List<String>, write: (JSONObject) -> Unit) {
        if (names.isEmpty()) return
        val msg = JSONObject().put("type", type).put("category", category).put("integration", JSONArray(names))
        val language = HaLocale.current.language
        if (type == "frontend/get_translations") msg.put("language", language)
        // The batch's connection: one that ended since sends nothing, never on the next one's count.
        if (!displayCount.count(gen)) return
        val sent = transport.request(msg, expectedGen = gen) { res ->
            if (gen != transport.generation) return@request
            // Words in a language the user has left since: the request in the new one is on its way.
            if (type == "frontend/get_translations" && language != HaLocale.current.language) { settle(gen); return@request }
            // Refused: nothing more comes this connection, and a More Info sheet doesn't wait for it (#1744).
            if (res.optBoolean("success", false)) res.optJSONObject("result")?.let { r -> apply { write(r) } }
            else apply { HaDisplay.refused(category == "entity_component", type == "frontend/get_icons", names) }
            if (type == "frontend/get_translations") wordsIn(gen)
            settle(gen)
        }
        if (sent < 0) settle(gen) // not sent (the connection is going): nothing else will settle it
    }

    /** Components loaded on connection [loadedGen] whose words wait out the burst ([componentLoaded]). Guarded by [lock]. */
    private val loaded = LinkedHashSet<String>()
    private var loadedGen = -1
    private var loadedEvents = 0

    /**
     * Follows the components HA loads on this connection from now on ([componentLoaded]), as HA's frontend does on every
     * connection: while HA starts, and when an integration is added to a running HA (#1809). Sent before any request for
     * every component's words can go ([loadComponentWords]: the startup's, or a language change's): HA handles a
     * connection's messages in order, so a component it loads after this has an event, and one before is in that answer.
     */
    fun followComponents() {
        val gen = transport.generation
        val msg = JSONObject().put("type", "subscribe_events").put("event_type", "component_loaded")
        transport.subscribe(msg, expectedGen = gen) { ev -> componentLoaded(gen, ev.optJSONObject("data")?.optString("component").orEmpty()) }
        // Once it's queued: a request for every component's words from now on goes after it ([following]).
        synchronized(lock) { followingGen = gen }
    }

    /**
     * HA loaded [component] on connection [gen] (its `component_loaded` event): a panel that connected while HA was
     * starting, or an integration added since, has no words for it yet (the connect request had only what was loaded
     * then). Its `entity_component`
     * words, and its `entity` words for an integration with `translation_key` entities, are asked for once the burst of
     * events pauses for [COMPONENT_LOADED_DEBOUNCE_MS], as HA's frontend does, though HA's asks again for every set-up
     * category whole. A platform's event (`hue.light`, a dot) is skipped: its integration's own brings those words.
     */
    fun componentLoaded(gen: Int, component: String) {
        if (component.isEmpty() || '.' in component) return
        val event = synchronized(lock) {
            if (gen != transport.generation) return
            if (loadedGen != gen) { loaded.clear(); loadedGen = gen }
            loaded += component
            ++loadedEvents
        }
        onComponentLoaded(component)
        // Its `entity` words asked before it loaded had none of its own: the next ask, the registry's or the burst's, is
        // a new one (#1824).
        displayCount.release(gen, "pw:$component")
        transport.schedule(COMPONENT_LOADED_DEBOUNCE_MS) { componentsLoaded(gen, event) }
    }

    /** The burst whose last event was [event] is over: its components' words, in one request of each category. */
    private fun componentsLoaded(gen: Int, event: Int) {
        val names = synchronized(lock) {
            if (event != loadedEvents || gen != transport.generation) return
            if (allWordsGen == gen) loaded.toList().also { loaded.clear() } else emptyList()
        }
        onComponentsSettled()
        if (names.isEmpty()) return
        // Asked again even if Vitro has them: an answer before the component loaded had none of its words.
        ask(gen, "frontend/get_translations", "entity_component", names) { HaDisplay.applyTranslations(it, true, names) }
        // An integration's `entity` words once since it loaded (`pw:`, [loadIntegrationWords]'s too): a registry update
        // that came first, as HA sends them, has had them asked for already (#1824).
        val keyed = displayCount.reserve(gen, HaDisplay.keyedPlatforms().let { k -> names.filter { it in k } }.map { "pw:$it" }).map { it.substring(3) }
        ask(gen, "frontend/get_translations", "entity", keyed) { HaDisplay.applyTranslations(it, false, keyed) }
    }

    /** Top-level component names from `get_config.components` (platform entries like `hue.light` are skipped). */
    private fun topLevelComponents(arr: JSONArray?): Set<String> {
        if (arr == null || arr.length() == 0) return emptySet()
        val out = HashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val c = arr.optString(i)
            if (c.isNotEmpty() && '.' !in c) out += c
        }
        return out
    }

    /** The domains whose `entity_component` words [result] holds (`component.<domain>.entity_component.…`). */
    private fun domainsOf(result: JSONObject): Set<String> {
        val out = HashSet<String>()
        val keys = (result.optJSONObject("resources") ?: return out).keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (!k.startsWith("component.")) continue
            val d = k.substring(10).substringBefore('.')
            if (k.startsWith("component.$d.entity_component.")) out += d
        }
        return out
    }
}

/** HA's frontend's wait after a `component_loaded` event before it asks for the words again (`translations-mixin.ts`). */
internal const val COMPONENT_LOADED_DEBOUNCE_MS = 500L

/**
 * How long a connection's startup waits for the user's language ([DisplayRequests.languageKnown]) before the language
 * Vitro has stays, as when HA refuses the subscription: HA answers it at once, so only a misbehaving HA takes this long.
 */
internal const val LANGUAGE_WAIT_MS = 5_000L
