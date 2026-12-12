/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.os.Handler
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import org.json.JSONObject

/** One page's in-memory cache. Gecko owns storage. Only the navigation waiting now may consume a late answer. */
internal class RecorderStorage(
    private val main: Handler,
    private val trusts: (String) -> Boolean,
    private val running: () -> Boolean = { true },
    private val open: (PageHost) -> Page,
) {
    private val snapshots = mutableMapOf<String, RecorderPreferences>()
    private var waiting: Read? = null

    private var live: Frontend? = null
    private var sequence = 0

    /** Only an eligible panel intent may borrow a warm runtime. Never boot Gecko just to read storage. */
    fun mount(origin: String, done: (RecorderPreferences?) -> Unit) {
        cancelMount()
        live?.takeIf { it.origin == origin }?.let {
            it.mount = done
            if (it.leaving == null) it.refresh()
            return
        }
        snapshots[origin]?.let { return done(it) }
        if (!running()) return done(null)
        val read = Read(origin, done)
        waiting = read
        main.postDelayed(read.timeout, MOUNT_MS)
        // Queue after the previous session's close. Back can also cancel before Gecko starts.
        main.post { if (waiting === read) read.start() }
    }

    fun cancelMount() {
        live?.mount = null
        val read = waiting ?: return
        waiting = null
        main.removeCallbacks(read.timeout)
        // Never close Gecko in its own message callback.
        read.page?.let { old -> main.post { old.close() } }
    }

    /** A new document loses the old port. A router navigation within HA keeps it. */
    fun frontend(url: String, newDocument: Boolean = false) {
        val origin = OAuth.origin(url)
        if (newDocument || live?.origin != origin) disconnect()
        if (origin == null) return
        if (newDocument || HistoryQuery.isHistory(url) || HistoryQuery.isLogbook(url)) snapshots.remove(origin)
        // HA router churn must not extend the deadline of a navigation already waiting.
        live?.takeIf { it.mount == null }?.refresh()
    }

    fun connect(origin: String, port: PagePort) {
        if (!port.topLevel || port.url?.let { OAuth.origin(it) } != origin) return
        disconnect()
        live = Frontend(origin, port)
        live?.refresh()
    }

    /** The existing storage watcher signals same-document edits. Never use its general copy as panel state. */
    fun changed(port: PagePort) {
        live?.takeIf { it.port === port && it.mount == null && it.leaving == null }?.refresh()
    }

    fun message(port: PagePort, message: JSONObject) {
        val page = live ?: return
        if (port !== page.port || !port.topLevel || port.url?.let { OAuth.origin(it) } != page.origin) return
        val seq = message.opt("seq") as? Number ?: return
        if (seq.toDouble() == page.request?.toDouble()) page.finish(message.preferences())
    }

    fun disconnect() {
        val page = live ?: return
        live = null
        snapshots.remove(page.origin)
        // Losing the port settles the final read just like a timeout, including the deferred restart.
        page.finish(null)
    }

    /** Keep HA alive through the last read, including edits that didn't change the URL. */
    fun leave(restart: () -> Unit) {
        val page = live ?: return restart()
        page.leaving = restart
        page.refresh()
    }

    private inner class Frontend(val origin: String, val port: PagePort) {
        var request: Int? = null
        var mount: ((RecorderPreferences?) -> Unit)? = null
        var leaving: (() -> Unit)? = null
        val timeout = Runnable { finish(null) }

        fun refresh() {
            snapshots.remove(origin)
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, MOUNT_MS)
            request = ++sequence
            try {
                port.post(JSONObject().put("type", "readRecorder").put("origin", origin).put("seq", request))
            } catch (_: Exception) {
                finish(null)
            }
        }

        fun finish(value: RecorderPreferences?) {
            main.removeCallbacks(timeout)
            request = null
            if (value != null) snapshots[origin] = value
            val done = mount
            mount = null
            leaving?.let { restart ->
                live = null
                // Never restart Gecko inside its message callback.
                main.post(restart)
            }
            done?.invoke(value)
        }
    }

    fun close() {
        cancelMount()
        disconnect()
        snapshots.clear()
    }

    private inner class Read(val origin: String, val done: (RecorderPreferences?) -> Unit) {
        var page: Page? = null
        val timeout = Runnable { finish(null) }

        fun start() {
            val host = RecorderStorageHost(origin, trusts, ::finish)
            try {
                val opened = open(host)
                if (waiting !== this) {
                    main.post { opened.close() }
                    return
                }
                page = opened
                opened.load(host.url)
            } catch (_: Exception) {
                finish(null)
            }
        }

        private fun finish(value: RecorderPreferences?) {
            if (waiting !== this) return
            cancelMount()
            // A failed read hands this navigation to HA. Only the next panel intent may retry.
            if (value != null) snapshots[origin] = value
            done(value)
        }
    }

    companion object {
        // A warm second origin took 72 ms median. Never wait for a cold Gecko startup.
        const val MOUNT_MS = 250L
    }
}

private fun JSONObject.preferences(): RecorderPreferences? {
    val json = opt("json") as? String ?: return null
    return runCatching { RecorderPreferences.parse(JSONObject(json)) }.getOrNull()
}

/** An unattached session on HA's origin, with no app messages or Android permission prompts. */
internal class RecorderStorageHost(
    private val origin: String, private val trusted: (String) -> Boolean, private val done: (RecorderPreferences?) -> Unit,
) : PageHost {
    val url = "$origin/static/icons/favicon-16x16.png?glassworks_recorder=1"
    private var reader: PagePort? = null
    override fun allowsLoad(url: String) = url == this.url || url == "about:blank"
    override fun onConnect(port: PagePort) {
        if (!port.topLevel || port.url != url || reader != null) return
        reader = port
        try {
            port.post(JSONObject().put("type", "readRecorder").put("origin", origin))
        } catch (_: Exception) { done(null) }
    }
    override fun onPortMessage(port: PagePort, message: JSONObject) {
        if (port !== reader || !port.topLevel || port.url != url || message.optString("type") != "recorder") return
        done(message.preferences())
    }
    override fun onBlocked(reason: String) = done(null)
    override fun onContentGone(killed: Boolean) = done(null)
    override fun onPageStop(success: Boolean) { if (!success) done(null) }
    override fun onPageStart(url: String) {}
    override fun onFirstPaint() {}
    override fun onLocationChange(url: String?) {}
    override fun redirect(url: String): String? = null
    // Gecko checks saved grants on its first session, which can be this one.
    override fun trusts(url: String) = trusted(url)
    override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
}
