/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.camera

import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.vitro.camera.CameraMicrophone.State
import dev.glassworks.engine.vitro.ui.DashboardCover

/** The page's two-way camera, which hears from [cover] when the page is hidden. */
internal class CameraTalkPage(private val host: PageHost, private val cover: DashboardCover? = null, private val post: (() -> Unit) -> Unit = { it() }) {
    private val webPages = mutableSetOf<Page>()
    private var active = true
    private var resumed = true
    private var screenOn = true
    private var covered = false
    private var current: CameraTalk? = null
    private var afterResume: (() -> Unit)? = null

    init { cover?.onHidden = ::setCovered }

    /** Nobody sees the page: another one is shown, the screen is dark or its saver runs. A camera's sound waits then. */
    val quiet: Boolean get() = !active || !screenOn || covered

    // A web card can request capture on screenOn at finger down. Dark lasts until finger up.
    private val webCovered get() = !active || !screenOn || (cover?.let { it.covered || it.assistCovering } ?: covered)

    /** The dashboard's fallback and web cards follow the same covers, including cards opened under one. */
    fun watch(page: Page): Page {
        webPages += page
        if (webCovered) page.setCovered(true)
        return object : Page by page {
            override fun close() {
                webPages -= page
                page.close()
            }
        }
    }

    private fun followCover() {
        for (page in webPages.toList()) page.setCovered(webCovered)
    }

    /** [quiet] may have changed: the open camera dialog's. */
    var onQuiet: (() -> Unit)? = null

    fun setActive(active: Boolean) {
        this.active = active
        if (!active) hide()
        followCover()
        post { onQuiet?.invoke() }
    }

    /** A cover ends Talk. Only playback can resume when the controls return. */
    fun setCovered(covered: Boolean) {
        this.covered = covered
        if (covered) hide()
        followCover()
        post { onQuiet?.invoke() }
    }

    fun setScreenOn(on: Boolean) {
        screenOn = on
        if (!on) hide()
        followCover()
        post { onQuiet?.invoke() }
    }

    fun hide() {
        afterResume = null
        current?.stop()
    }

    fun setResumed(resumed: Boolean) {
        this.resumed = resumed
        // The system permission prompt itself pauses the activity. Preserve only that pending
        // request. An actual stop, a page switch or dismissal always cancels it too.
        if (!resumed) current?.pause() else {
            val result = afterResume
            afterResume = null
            // ActivityLifecycleCallbacks runs inside super.onResume, before MainActivity sets resumed.
            if (result != null) post(result)
        }
    }

    fun open(origin: String, render: (State, Float) -> Unit): CameraTalk {
        current?.close()
        fun allowed() = !quiet && resumed && host.trusts(origin) && !host.assistMicMuted
        return CameraTalk(
            permission = { answer ->
                if (!allowed()) answer(false)
                else host.onAndroidPermissions(listOf(android.Manifest.permission.RECORD_AUDIO)) { granted ->
                    if (resumed || !granted) answer(granted)
                    else afterResume = { answer(true) }
                }
            },
            acquire = { answer ->
                if (allowed() && !held) acquire(answer)
                else { answer(false); {} }
            },
            watchMute = host::watchAssistMute, render = render, allowed = ::allowed,
        ).also { current = it }
    }

    // Main thread. Even without an Assist pane, a replacement page or dialog must
    // wait for the old recorder's stop callback. Never queue a tap for later.
    internal companion object {
        private var held = false

        /** Tests: forget a grant a test never released (#2984), so the next test's pages can take the microphone. */
        internal fun resetForTests() {
            held = false
        }
    }

    private fun acquire(answer: (Boolean) -> Unit): () -> Unit {
        held = true
        val release = host.acquireCameraMicrophone(answer)
        return {
            try { release() } finally { held = false }
        }
    }

    fun dismiss(talk: CameraTalk) {
        talk.close()
        if (current === talk) {
            current = null
            onQuiet = null
            afterResume = null
        }
    }
}

/** Optional audio return on a More Info player. Main thread. Stop completes after recorder teardown. */
interface CameraMicrophone {
    enum class State { OFF, CONNECTING, ON, DENIED, FAILED }
    fun start(state: (State) -> Unit, level: (Float) -> Unit)
    fun stop(stopped: () -> Unit)
}

internal class CameraTalk(
    private val permission: ((Boolean) -> Unit) -> Unit,
    private val acquire: ((Boolean) -> Unit) -> () -> Unit,
    private val watchMute: (() -> Unit) -> () -> Unit,
    private val render: (CameraMicrophone.State, Float) -> Unit,
    private val allowed: () -> Boolean = { true },
) {
    private var input: CameraMicrophone? = null
    private var request: Request? = null
    private var stopping = false
    private var closed = false
    private var state = State.OFF
    private val unwatch = watchMute(::stop)

    private companion object {
        const val STOP_TIMEOUT_MS = 3_000L
    }

    private class Request(val mic: CameraMicrophone) {
        var release: (() -> Unit)? = null
        var started = false
    }

    fun attach(microphone: CameraMicrophone?) {
        if (closed || input === microphone) return
        stop()
        input = microphone
    }

    fun toggle() {
        if (request != null) return stop()
        if (stopping || closed || state == State.DENIED) return
        val r = Request(input ?: return)
        if (!allowed()) return show(State.FAILED)
        request = r
        show(State.CONNECTING)
        permission { granted ->
            if (request !== r) return@permission
            if (!granted) return@permission finish(State.DENIED)
            // The host may answer inline (no Assist on this frame). Install the release handle first.
            var immediate: Boolean? = null
            val release = acquire { ready ->
                if (r.release == null) immediate = ready else begin(r, ready)
            }
            // The host may synchronously stop this request while acquiring.
            if (request !== r) return@permission release()
            r.release = release
            immediate?.let { begin(r, it) }
        }
    }

    private fun begin(r: Request, ready: Boolean) {
        if (request !== r) return
        if (r.started) {
            if (!ready) stop()
            return
        }
        if (!ready || !allowed()) return finish(State.FAILED)
        r.started = true
        r.mic.start({ next ->
            if (request === r) when (next) {
                State.CONNECTING, State.ON -> show(next)
                else -> finish(next)
            }
        }, { level ->
            if (request === r && state == State.ON) render(state, level)
        })
    }

    private fun show(next: State) {
        state = next
        render(next, 0f)
    }

    private fun finish(next: State) {
        val r = request ?: return
        request = null
        stopping = true
        show(next)
        fun done() {
            val release = r.release
            r.release = null
            try { release?.invoke() } finally { stopping = false }
        }
        if (!r.started) return done()
        // A retired player can lose its acknowledgement. Bound the hold on Assist,
        // and ignore a late reply once this request has returned its grant.
        val main = Handler(Looper.getMainLooper())
        val timeout = Runnable { done() }
        main.postDelayed(timeout, STOP_TIMEOUT_MS)
        r.mic.stop {
            main.removeCallbacks(timeout)
            if (r.release != null) done()
        }
    }

    fun stop() = finish(State.OFF)

    fun pause() {
        if (request?.release != null) stop()
    }

    fun close() {
        if (closed) return
        closed = true
        stop()
        input = null
        unwatch()
    }
}
