/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Home Assistant's frontend strings in the user's language, for one client ([HaFrontend] reads and keeps them):
 * - **Before the first paint**, from the cache, with no request: the device's language first, then the one the user's
 *   profile says. Only a language the cache doesn't have and the app has no words of its own for is asked for then, and of it
 *   just what the first screen shows.
 * - **After it**, all of them. With the release the cache is of, they're taken from there, and HA's start page is looked at
 *   a minute later: a frontend can change without its release changing. That's for a start, whose connection has enough to
 *   carry. Every later connection reads them right away.
 *
 * Any thread; what looks at files runs on [HaFrontend]'s.
 */
internal class FrontendWords(
    private val transport: HaWsTransport,
    /** Whose strings they are: the client. */
    private val requester: Any,
    /** Where Home Assistant's own files are; null when its address isn't one. */
    private val origin: String?,
    private val closed: AtomicBoolean,
    private val deferral: StartupDeferral,
    private val haVersion: () -> String,
    /** The start page read now, as [HaResources] counts them. */
    private val epoch: () -> Long,
    /** The start page's modules as read last, while it isn't read again yet ([HaResources.seedExtraModules]). */
    private val modules: (List<String>) -> Unit,
    /** HA matched the language anew with the languages its frontend has. */
    private val languageChanged: () -> Unit,
    /** The words on screen are others now. */
    private val wordsChanged: () -> Unit,
) {
    /** The language asked for before the first paint: once is enough, what's missing comes after it. */
    @Volatile private var early: String? = null

    /** Asked for before the first paint, and owed after it: a look at the start page, and one that the cache can't stand in for. */
    @Volatile private var owesLook = false
    @Volatile private var owesNow = false

    /** The connection this client started with ([HaWsTransport.generation]); -1 until there is one. */
    private val startGen = AtomicInteger(-1)

    /** This client's reads count from now on, and the device's language is there from the cache, if it's in it. */
    fun claim(onStartPage: (List<String>?, Long) -> Unit) {
        val o = origin ?: return
        HaFrontend.claim(requester, o, onStartPage)
        HaFrontend.ensureCached(requester, o, HaLocale.current.language, done = ::changed)
    }

    /**
     * The strings for the language in use now. [revalidate]: from HA's start page as it is now. [sameRelease]: on the connection
     * this client started with, the cache will do if it's of the release this Home Assistant runs. Not once Home Assistant has
     * started or loaded an integration: the start page also names the modules of web cards ([HaResources]), and those may be new
     * on the same release. [settled] hears whether Home Assistant gave them all; who waits for that waits for no paint.
     */
    fun ensure(revalidate: Boolean = false, sameRelease: Boolean = false, settled: ((Boolean) -> Unit)? = null) {
        val o = origin ?: return settled?.invoke(false) ?: Unit
        val language = HaLocale.current.language
        val gen = transport.generation
        if (live()) startGen.compareAndSet(-1, gen)
        if (settled != null) return read(o, language, revalidate, settled)
        if (revalidate) owesLook = true
        if (revalidate && !sameRelease) owesNow = true
        // A later ask takes this one's place until then: what it asked for stays owed.
        if (deferral.deferStrings { if (live()) ensure(owesLook, sameRelease = !owesNow) }) {
            return HaFrontend.ensureCached(requester, o, language, missing = { readEarly(o, language) }, done = ::changed)
        }
        if (!sameRelease || gen != startGen.get()) return read(o, language, revalidate)
        fun again(known: List<String>) {
            if (!closed.get()) modules(known)
            if (deferral.claimVersionRecheck(gen)) transport.schedule(RECHECK_MS) { if (live() && transport.generation == gen) ensure(revalidate = true) }
        }
        // The cached words are on screen already: only a read from the start page as it is now brings an updated Home Assistant's.
        val updated = { if (live()) read(o, language, revalidate = true) }
        HaFrontend.ensureRelease(requester, o, language, haVersion(), same = ::again, missing = updated, done = ::changed)
    }

    /** The app has English words of its own. */
    private fun readEarly(origin: String, language: String) {
        if (early == language || language.substringBefore('-') == "en") return
        early = language
        read(origin, language, revalidate = true, firstScreenOnly = true)
    }

    private fun read(origin: String, language: String, revalidate: Boolean, settled: ((Boolean) -> Unit)? = null, firstScreenOnly: Boolean = false) =
        HaFrontend.ensure(requester, origin, language, revalidate, epoch(), settled, haVersion().ifEmpty { null }, firstScreenOnly) {
            if (closed.get()) return@ensure
            if (HaLocale.current.language != language) languageChanged()
            wordsChanged()
        }

    private fun changed() { if (!closed.get()) wordsChanged() }

    private fun live() = !closed.get() && transport.isAuthenticated

    private companion object {
        const val RECHECK_MS = 60_000L
    }
}
