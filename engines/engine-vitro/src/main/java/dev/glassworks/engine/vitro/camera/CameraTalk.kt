/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.camera

import dev.glassworks.engine.PageHost
import dev.glassworks.engine.vitro.camera.CameraMicrophone.State

internal class CameraTalkPage(private val host: PageHost, private val post: (() -> Unit) -> Unit = { it() }) {
    private var active = true
    private var resumed = true
    private var current: CameraTalk? = null
    private var afterResume: (() -> Unit)? = null

    fun setActive(active: Boolean) {
        this.active = active
        if (!active) hide()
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
        fun allowed() = active && resumed && host.trusts(origin) && !host.assistMicMuted
        return CameraTalk(
            permission = { answer ->
                if (!allowed()) answer(false)
                else host.onAndroidPermissions(listOf(android.Manifest.permission.RECORD_AUDIO)) { granted ->
                    if (resumed || !granted) answer(granted)
                    else afterResume = { answer(true) }
                }
            },
            acquire = { answer ->
                if (allowed()) host.acquireCameraMicrophone(answer)
                else { answer(false); {} }
            },
            watchMute = host::watchAssistMute, render = render, allowed = ::allowed,
        ).also { current = it }
    }

    fun dismiss(talk: CameraTalk) {
        talk.close()
        if (current === talk) {
            current = null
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
            r.release = acquire { ready ->
                if (r.release == null) immediate = ready else begin(r, ready)
            }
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
            r.release?.invoke()
            r.release = null
            stopping = false
        }
        if (r.started) r.mic.stop(::done) else done()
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
