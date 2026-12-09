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
 *   again: the domains it would have asked wait for its answer, and those it lacked (or all of them, if HA refused it)
 *   are asked for then, one by one.
 * - **Per domain and integration** ([load]): the icons (HA loads those lazily, per domain), and the words of an
 *   integration's entities or a domain the connect request didn't cover. Each is asked once per connection.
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
) {
    private val lock = Any()

    /** The connect request out or answered ([seq] names it: a newer one, after a language change, replaces it). */
    private var allWordsSeq = 0
    private var allWordsGen = -1
    private var allWordsIn = true

    /** Domains whose words the per-domain path left to the connect request still out. Guarded by [lock]. */
    private val deferred = LinkedHashSet<String>()

    /** The connection whose user's language is known ([languageKnown]), and the one the startup wants words on. */
    private var languageGen = -1
    private var wantedGen = -1

    /**
     * The startup's turn for every component's words ([loadComponentWords]), sent once the user's language is known
     * ([languageKnown]): a request in the device's language would only be asked again in theirs (#1793).
     */
    fun loadComponentWordsOnceLanguageKnown() {
        val gen = transport.generation
        val now = synchronized(lock) {
            wantedGen = gen
            languageGen == gen && allWordsGen != gen
        }
        if (now) loadComponentWords(gen)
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
     */
    fun loadComponentWords(gen: Int = transport.generation) {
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
            result?.let { r -> apply { HaDisplay.applyTranslations(r, true, domainsOf(r)) }; wordsIn(gen) }
            componentWordsIn(gen, seq)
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
     * (for the ones with a translation key). Words the connect request is still fetching wait for it.
     */
    fun load(gen: Int, entityIds: Collection<String>) {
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
        ask(gen, "frontend/get_icons", "entity_component", newDomains) { HaDisplay.applyIcons(it, true, newDomains) }
        ask(gen, "frontend/get_translations", "entity_component", words) { HaDisplay.applyTranslations(it, true, words) }
        ask(gen, "frontend/get_icons", "entity", newPlatforms) { HaDisplay.applyIcons(it, false, newPlatforms) }
        // An integration's words: not once in (its icons may not be), and not twice on this connection and language
        // (`pw:`, shared with the connect's request, [loadIntegrationWords]): reserved here only for the ones asked now.
        val platformWords = displayCount.reserve(gen, newPlatforms.filter { !HaDisplay.hasPlatformWords(it) }.map { "pw:$it" }).map { it.substring(3) }
        ask(gen, "frontend/get_translations", "entity", platformWords) { HaDisplay.applyTranslations(it, false, platformWords) }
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

    /** The connection whose `component_loaded` events are followed ([followComponentsWhileStarting]). Guarded by [lock]. */
    private var componentsFollowedGen = -1

    /**
     * A panel that connects while HA is starting ([config]'s `state` isn't `RUNNING`) follows the components HA loads
     * from then on ([componentLoaded]), on that connection. HA's frontend follows them always; once HA runs, a component
     * that loads is a new integration, whose registry entries bring its words.
     */
    fun followComponentsWhileStarting(config: JSONObject) {
        if (config.optString("state", "RUNNING") == "RUNNING") return
        val gen = transport.generation
        synchronized(lock) {
            if (gen != transport.generation || componentsFollowedGen == gen) return
            componentsFollowedGen = gen
        }
        val msg = JSONObject().put("type", "subscribe_events").put("event_type", "component_loaded")
        transport.subscribeWithId(msg, expectedGen = gen, onStarted = { componentsFollowed(gen) }) { _, ev ->
            componentLoaded(gen, ev.optJSONObject("data")?.optString("component").orEmpty())
        }
    }

    /**
     * HA follows `component_loaded` for connection [gen] from now on. A connect request already sent may have missed a
     * component HA loaded before now, which no event will name: it's sent once more, from what HA has loaded by now
     * (#1808 review). One not sent yet has those words when it goes.
     */
    private fun componentsFollowed(gen: Int) {
        if (synchronized(lock) { allWordsGen == gen && gen == transport.generation }) loadComponentWords(gen)
    }

    /**
     * HA loaded [component] on connection [gen] (its `component_loaded` event): a panel that connected while HA was
     * starting has no words for it yet (the connect request had only what was loaded then). Its `entity_component`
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
        transport.schedule(COMPONENT_LOADED_DEBOUNCE_MS) { componentsLoaded(gen, event) }
    }

    /** The burst whose last event was [event] is over: its components' words, in one request of each category. */
    private fun componentsLoaded(gen: Int, event: Int) {
        val names = synchronized(lock) {
            if (event != loadedEvents) return
            // Before this connection's connect request is out (the user's language not known yet), it asks for them with
            // the rest; a connection that has ended since has another's (and [ask] sends nothing on it).
            loaded.toList().also { loaded.clear() }.takeIf { allWordsGen == gen } ?: return
        }
        // Asked again even if Vitro has them: an answer before the component loaded had none of its words.
        ask(gen, "frontend/get_translations", "entity_component", names) { HaDisplay.applyTranslations(it, true, names) }
        val keyed = HaDisplay.keyedPlatforms().let { k -> names.filter { it in k } }
        ask(gen, "frontend/get_translations", "entity", keyed) { HaDisplay.applyTranslations(it, false, keyed) }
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
