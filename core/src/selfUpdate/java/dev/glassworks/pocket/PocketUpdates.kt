/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import dev.glassworks.engine.SidebarLive
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.OverlayLook
import dev.glassworks.update.ApkDownload
import dev.glassworks.update.AppVersion
import dev.glassworks.update.GithubHttp
import dev.glassworks.update.InstallAnswers
import dev.glassworks.update.ReleaseLine
import dev.glassworks.update.Releases
import dev.glassworks.update.UpdateChannel
import dev.glassworks.update.UpdateHttp
import dev.glassworks.update.UpdateManager
import dev.glassworks.update.UpdateOffer
import java.io.File
import java.io.IOException

private val T = Catalog("pocket")

/**
 * Glassworks Pocket's updates from GitHub Releases, with the wall panel's rules for what may be installed
 * ([Releases.newest], [ApkDownload]). Different from the panel's [UpdateManager]:
 * - It only looks while the dashboard is in front of someone, once a day, or when they ask. No service, nothing in the
 *   background, no notification.
 * - Nothing is downloaded before a tap, and where that may cost money the size is said first.
 * - There's no update channel to pick: a beta goes on getting betas until a newer stable version is out, and a stable
 *   version gets stable ones. What someone picked while this was a wall panel still counts.
 *
 * Its state belongs to the main thread; GitHub, the files and Android's installer have one of their own ([background]).
 */
internal class PocketUpdates(
    version: String,
    private val line: ReleaseLine,
    private val store: PocketUpdateStore,
    private val work: UpdateWork,
    private val background: (() -> Unit) -> Unit,
    /** On the main thread, after so many ms. */
    private val later: (Long, () -> Unit) -> Unit,
) : PocketUpdating, InstallAnswers, SidebarLive {

    sealed class State {
        /** An update is about to be had, or is on its way: the sidebar says so. */
        open val offer: UpdateOffer? get() = null

        /** Nothing newer, as far as anyone looked. [asked]: someone just did. */
        class None(val asked: Boolean = false) : State()
        data object Checking : State()
        class CheckFailed(val network: Boolean) : State()
        class Available(override val offer: UpdateOffer) : State()
        /** The download may cost money: its size comes first. */
        class AsksSize(override val offer: UpdateOffer) : State()
        /** Android doesn't let this app install anything yet. [lost]: it has no screen for that. */
        class AsksPermission(override val offer: UpdateOffer, val lost: Boolean = false) : State()
        class Downloading(override val offer: UpdateOffer, val fraction: Double) : State()
        /** Here and checked. Someone said no to Android's question, or hasn't seen it. */
        class Ready(override val offer: UpdateOffer, val apk: File, val sha256: ByteArray) : State()
        class Installing(override val offer: UpdateOffer) : State()
        class Failed(override val offer: UpdateOffer, val why: Why) : State()
    }

    /** [KEY]: this copy of the app was built and signed by someone else, so Android never takes a release over it. */
    enum class Why { NETWORK, STORAGE, RELEASE, INSTALL, KEY }

    private val current = AppVersion.parse(version)

    var state: State = State.None()
        internal set(v) {
            field = v
            listeners.toList().forEach { it() }
            tellRows()
        }

    /** [PocketUpdating.Front.rows] last heard that there's a row. Nobody hears it behind another app: then as someone is back. */
    private var rowTold = false

    private fun tellRows() {
        val row = state.offer != null
        val f = front ?: return
        if (row == rowTold) return
        rowTold = row
        f.rows()
    }

    private val listeners = LinkedHashSet<() -> Unit>()
    override fun listen(changed: () -> Unit) { listeners += changed }
    override fun unlisten(changed: () -> Unit) { listeners -= changed }

    private var front: PocketUpdating.Front? = null
    private var drawn = false
    private var restored = false

    /** What's being worked on, or what someone did last: what an older task still brings counts for nothing. The update thread asks too. */
    @Volatile private var turn = Any()

    /** Android's session for the APK in [State.Installing]. Answers about any other one are about an earlier try. */
    @Volatile private var session = NO_SESSION
    private var ready: State.Ready? = null
    private var wait: Any? = null

    /** When [State.Installing] began. */
    private var since = 0L

    // ---- in front of someone

    override fun shown() {
        drawn = true
        if (front != null) settle()
    }

    override fun resumed(front: PocketUpdating.Front) {
        this.front = front
        tellRows()
        // Back from Android's settings. Long after they went there, someone may want something else: then it's offered again.
        (state as? State.AsksPermission)?.let { if (work.mayInstall()) { if (stillWanted(it.offer, store.wanted)) begin(it.offer) else cancel() } }
        if (state is State.Installing) awaitAnswer()
        if (drawn) settle()
    }

    override fun paused(front: PocketUpdating.Front) {
        if (this.front !== front) return // another one is in front by now
        this.front = null
        alarm = null
    }

    /** The dashboard is there, in front of someone. What it still loads goes first. */
    private fun settle() {
        if (!restored) {
            restored = true
            later(SETTLE_MS, ::restore)
        } else later(SETTLE_MS, ::lookIfDue)
    }

    private fun stillWanted(offer: UpdateOffer, wanted: Pair<String, Long>?) =
        wanted != null && wanted.first == offer.version.toString() && work.now() - wanted.second in 0..WANTED_MS

    /** What's known from the last time: a version found then, and whether someone was on their way to install it. */
    private fun restore() {
        // Someone was quicker: what an earlier start left may be what they're getting now.
        if (state is State.None) background(::readWhatWasLeft) else lookIfDue()
    }

    private fun readWhatWasLeft() {
        val offer = newest(store.found)
        runCatching { work.tidy(keep = offer != null, store.committed) }.onFailure { Log.w(TAG, "Pocket: an earlier update's files stay", it) }
        val wanted = store.wanted
        if (wanted != null) store.wanted = null
        val goesOn = offer != null && stillWanted(offer, wanted)
        later(0) {
            if (offer != null && state is State.None) {
                state = State.Available(offer)
                if (goesOn && work.mayInstall()) { front?.settings(); begin(offer) }
            }
            lookIfDue()
        }
    }

    // ---- is there a newer one

    private fun channel(): UpdateChannel = work.picked() ?: if (current?.betaNumber != null) UpdateChannel.BETA else UpdateChannel.STABLE

    /** Only ever a newer one than this. A build whose version says nothing gets none. */
    private fun newest(releases: List<dev.glassworks.update.GithubRelease>): UpdateOffer? {
        val pick = Releases.newest(releases, work.abis, line, channel())
        pick.problem?.let { Log.w(TAG, "Pocket: the newest release isn't usable: $it") }
        return pick.offer?.takeIf { it.apk != null && current != null && it.version > current }
    }

    private val resting get() = state is State.None || state is State.CheckFailed || state is State.Available

    /** The next look by itself, while the screen stays on the dashboard: null behind another app. */
    private var alarm: Any? = null

    /** A look by itself is on its way, in [turn]: no second one meanwhile. */
    private var looking: Any? = null

    /** Looks now if it's due, and else as soon as it is, if someone still has the dashboard in front of them then. */
    private fun lookIfDue() {
        if (front == null || looking != null && looking === turn) return
        val mine = Any().also { alarm = it }
        background {
            val wait = dueIn(work.now(), store.checkedAt, store.waitsUntil)
            later(0) {
                if (alarm !== mine) return@later
                // Someone is getting an update: after that.
                if (wait == 0L && resting) look(asked = false)
                else later(if (wait == 0L) RETRY_MS else wait) { if (alarm === mine) lookIfDue() }
            }
        }
    }

    /** Someone asked. */
    fun checkNow() { if (resting) look(asked = true) }

    private fun look(asked: Boolean) {
        val before = state
        if (asked) state = State.Checking
        val mine = Any().also { turn = it }
        looking = if (asked) null else mine
        background {
            val next = runCatching { ask(asked) }.getOrElse { e ->
                if (e !is Exception) throw e // the process is going, not the check
                store.failed(work.now() + RETRY_MS)
                Log.w(TAG, "Pocket: no update check: ${e.javaClass.simpleName}: ${e.message?.take(80)}")
                State.CheckFailed(network = e is IOException && (GithubHttp.isNetworkError(e) || e is javax.net.ssl.SSLException))
            }
            later(0) {
                // Someone went on meanwhile: what they're asked or are getting stays as it is.
                if (turn === mine && (resting || state === State.Checking)) {
                    // Nobody asked: a check that didn't work isn't worth a word.
                    if (next !is State.CheckFailed || asked) state = next else if (state === State.Checking) state = before
                }
                if (looking === mine) looking = null
                lookIfDue() // the next one, in a day
            }
        }
    }

    private fun ask(asked: Boolean): State {
        val channel = channel().id
        // The list that's still the same says nothing new, and what was found in it is kept.
        when (val a = work.releases(store.etag(channel))) {
            is UpdateHttp.Answer.Listed -> {
                val list = Releases.parseList(a.body)
                val offer = newest(list)
                store.checked(work.now(), channel, a.etag, offer?.let { o -> list.firstOrNull { it.tag == o.tag } })
                return if (offer != null) State.Available(offer) else State.None(asked)
            }
            UpdateHttp.Answer.Same -> {
                store.checkedAgain(work.now())
                return newest(store.found)?.let { State.Available(it) } ?: State.None(asked)
            }
            UpdateHttp.Answer.None -> {
                store.checked(work.now(), channel, null, null)
                return State.None(asked)
            }
            is UpdateHttp.Answer.Failed -> {
                store.failed(work.now() + maxOf(RETRY_MS, a.retryAfterMs ?: 0))
                Log.w(TAG, "Pocket: no update check: ${a.reason}")
                return State.CheckFailed(network = false)
            }
        }
    }

    // ---- getting it

    override fun tapped(settings: () -> Unit) {
        when (val s = state) {
            is State.Available -> { begin(s.offer); if (state is State.AsksSize || state is State.AsksPermission) settings() }
            is State.Ready -> go()
            else -> settings()
        }
    }

    /** The card's button. */
    fun go() {
        when (val s = state) {
            is State.None, is State.CheckFailed -> checkNow()
            is State.Available -> begin(s.offer)
            is State.Failed -> if (s.why != Why.KEY) begin(s.offer)
            is State.AsksSize -> download(s.offer)
            is State.AsksPermission -> allow(s.offer)
            is State.Ready -> install(s)
            State.Checking, is State.Downloading, is State.Installing -> Unit
        }
    }

    /** Not now, or not any more. */
    fun cancel() {
        turn = Any() // a download stops at the next bytes
        store.wanted = null
        state = state.offer?.let { State.Available(it) } ?: State.None()
    }

    private fun begin(offer: UpdateOffer) {
        turn = Any() // a check still on its way is about what was there before
        when {
            !work.mayInstall() -> state = State.AsksPermission(offer)
            work.metered() && !work.here(offer) -> { store.wanted = null; state = State.AsksSize(offer) }
            else -> download(offer)
        }
    }

    private fun allow(offer: UpdateOffer) {
        if (work.mayInstall()) return begin(offer)
        store.wanted = offer.version.toString() to work.now()
        if (work.allowScreens().none { front?.start(it) == true }) state = State.AsksPermission(offer, lost = true)
    }

    private fun download(offer: UpdateOffer) {
        store.wanted = null
        val mine = Any().also { turn = it }
        state = State.Downloading(offer, 0.0)
        Log.i(TAG, "Pocket: getting ${offer.version} (${offer.apk?.size} bytes)")
        background {
            var last = 0
            val got = runCatching {
                work.download(offer, object : ApkDownload.Progress {
                    override fun over() = turn !== mine
                    override fun downloaded(fraction: Double) {
                        val percent = (fraction * 100).toInt()
                        if (percent == last) return
                        last = percent
                        later(0) { if (turn === mine) state = State.Downloading(offer, fraction) }
                    }
                    override fun complete() = Unit
                })
            }.getOrElse { e ->
                if (e !is Exception) throw e
                failed(mine, offer, if (full(e)) Why.STORAGE else if (e is IOException) Why.NETWORK else Why.INSTALL, "${e.javaClass.simpleName}: ${e.message?.take(120)}")
                return@background
            }
            when (got) {
                ApkDownload.Result.Stopped -> Unit // [cancel] has said so
                // What was here is no good after all. To download it again may cost money: that's asked as the first time.
                ApkDownload.Result.Unusable -> later(0) { if (turn === mine) begin(offer) }
                is ApkDownload.Result.Refused -> failed(mine, offer, when (got.why) {
                    ApkDownload.Why.STORAGE -> Why.STORAGE
                    ApkDownload.Why.RELEASE -> Why.RELEASE
                    ApkDownload.Why.SHORT -> Why.NETWORK
                    ApkDownload.Why.KEY -> Why.KEY
                }, got.reason)
                is ApkDownload.Result.Ready -> later(0) {
                    if (turn !== mine) return@later
                    val here = State.Ready(offer, got.apk, got.sha256)
                    // Android's question only comes up over an app that's in front.
                    if (front != null) install(here) else state = here
                }
            }
        }
    }

    private fun failed(mine: Any, offer: UpdateOffer, why: Why, reason: String) {
        Log.w(TAG, "Pocket: ${offer.version} not installed: $reason")
        later(0) { if (turn === mine) state = State.Failed(offer, why) }
    }

    // ---- installing it

    private fun install(from: State.Ready) {
        val mine = Any().also { turn = it }
        val offer = from.offer
        if (!work.mayInstall()) { state = State.AsksPermission(offer); return }
        ready = from
        wait = null
        since = work.now()
        session = NO_SESSION
        state = State.Installing(offer)
        val page = front?.page()
        background {
            runCatching {
                work.recheck(from.apk, from.sha256, offer)?.let { return@background failed(mine, offer, Why.RELEASE, it) }
                work.tidy(keep = true, store.committed) // first: an earlier try's session holds a copy as large as this one
                if (!work.fits(from.apk)) return@background failed(mine, offer, Why.STORAGE, "storage-full")
                store.keepPlace(page?.let { (home, url) -> PocketUpdateStore.Place(home, url, offer.version.toString(), work.now()) })
                work.install(from.apk) { store.committed = it; session = it }
                later(0) { if (turn === mine) awaitAnswer() }
            }.onFailure { e ->
                if (e !is Exception) throw e
                failed(mine, offer, if (full(e)) Why.STORAGE else Why.INSTALL, "${e.javaClass.simpleName}: ${e.message?.take(120)}")
            }
        }
    }

    /** Android may never answer, with its question left behind another app: the button comes back then. Each call starts the wait over. */
    private fun awaitAnswer() {
        val mine = Any().also { wait = it }
        fun waits() = wait === mine && state is State.Installing && front != null
        later(ANSWER_MS) {
            if (waits()) background {
                // A slow phone, or a large update. But some makers' installers may never say that they're done.
                val busy = work.now() - since in 0 until GIVES_UP_MS && work.installing(session)
                later(0) { if (waits()) { if (busy) awaitAnswer() else backToReady() } }
            }
        }
    }

    private fun backToReady() {
        val r = ready ?: return
        turn = Any()
        session = NO_SESSION
        store.keepPlace(null)
        state = r
    }

    private fun about(id: Int) = id != NO_SESSION && id == session && state is State.Installing

    override fun onAsks(session: Int, question: Intent?) {
        if (!about(session)) return
        // Behind another app Android wouldn't show it. It's asked again with the next tap.
        if (question == null || front?.start(question) != true) backToReady()
    }

    override fun onNotInstalled(session: Int, declined: Boolean, storage: Boolean, reason: String) {
        if (!about(session)) return
        Log.w(TAG, "Pocket: Android didn't install it: $reason")
        val offer = state.offer ?: return
        when {
            declined -> backToReady()
            !work.mayInstall() -> { turn = Any(); store.keepPlace(null); state = State.AsksPermission(offer) }
            else -> { turn = Any(); store.keepPlace(null); state = State.Failed(offer, if (storage) Why.STORAGE else Why.INSTALL) }
        }
    }

    override fun takePage(id: String?): String? = store.takePlace()
        ?.takeIf { it.home == id && it.version == current?.toString() && work.now() - it.at in 0..PLACE_MS }?.url

    // ---- what it says

    override val news: SidebarLive? get() = takeIf { state.offer != null }
    override val calls get() = state.offer != null
    override fun card(context: Context, look: OverlayLook): View = PocketUpdateCard(context, look, this)

    override val label: String get() = when (val s = state) {
        is State.Downloading -> T("pocket.update.downloading")
        is State.AsksPermission -> T("pocket.update.allow.short")
        is State.Ready -> T("pocket.update.install.short")
        is State.Installing -> T("pocket.update.installing")
        is State.Failed -> if (s.why == Why.KEY) T("pocket.update.title") else T("pocket.update.again")
        else -> if (s.offer == null) "" else T("pocket.update.title")
    }
    override val under: String get() {
        val offer = state.offer ?: return ""
        if (state is State.Downloading) return T("pocket.update.closes") // with or without a question from Android first
        return if (state is State.Available || state is State.AsksSize) about(offer) else T("pocket.version", "version" to offer.version.toString())
    }
    override val percent: Int? get() = (state as? State.Downloading)?.let { (it.fraction * 100).toInt() }

    companion object {
        private const val TAG = UpdateManager.TAG
        private const val NO_SESSION = -1
        const val DAY_MS = 24 * 60 * 60_000L
        const val RETRY_MS = 60 * 60_000L

        /** After the dashboard is there: what it still loads goes first. */
        const val SETTLE_MS = 3_000L
        const val ANSWER_MS = 60_000L

        /** No install takes this long: the button comes back, whatever Android says of it. */
        const val GIVES_UP_MS = 10 * 60_000L

        /** As long, a trip to Android's settings still counts as on the way to the update. */
        const val WANTED_MS = 10 * 60_000L
        private const val PLACE_MS = 60 * 60_000L

        /** Once a day, and after one that didn't work not before [until]. A clock that was set back doesn't stop it. */
        fun due(now: Long, checked: Long, until: Long): Boolean =
            dueIn(now, checked, until) == 0L

        /** In how many ms it's [due]. */
        fun dueIn(now: Long, checked: Long, until: Long): Long = maxOf(
            if (now - checked in 0 until DAY_MS) checked + DAY_MS - now else 0L,
            if (until - now in 1..DAY_MS) until - now else 0L,
        )

        /** The phone ran out of room. */
        private fun full(e: Exception) = generateSequence<Throwable>(e) { it.cause }.take(5)
            .any { it is android.system.ErrnoException && it.errno == android.system.OsConstants.ENOSPC }

        /** Rounded up. [least]: a package is never said to be smaller. */
        fun megabytes(bytes: Long, least: Long = 1): String = T("pocket.update.size", "size" to ((bytes + 999_999) / 1_000_000).coerceAtLeast(least))

        fun about(offer: UpdateOffer): String = T("pocket.update.about", "version" to offer.version.toString(), "size" to megabytes(offer.apk?.size ?: 0))
    }
}
