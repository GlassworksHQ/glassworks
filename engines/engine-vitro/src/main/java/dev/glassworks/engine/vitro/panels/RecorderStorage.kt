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

/** One page’s in-memory cache. Gecko owns storage. Only the current operation may consume a late answer. */
internal class RecorderStorage(
    private val main: Handler,
    private val trusts: (String) -> Boolean,
    private val running: () -> Boolean = { true },
    private val open: (PageHost) -> Page,
) {
    private val snapshots = mutableMapOf<String, RecorderPreferences>()
    private var waiting: Exchange? = null

    private var live: Frontend? = null
    private var sequence = 0

    /** Only an eligible panel intent may borrow a warm runtime. Never boot Gecko just to read storage. */
    fun mount(origin: String, done: (RecorderPreferences?) -> Unit) {
        cancelMount()
        live?.takeIf { it.origin == origin }?.let {
            it.mount = done
            // Join an in-flight readback without extending either deadline. finish cancels both callbacks.
            if (it.edit != null) main.postDelayed(it.timeout, MOUNT_MS)
            else if (it.leaving == null) it.refresh()
            return
        }
        snapshots[origin]?.let { return done(it) }
        hidden(origin, null, done)
    }

    /** At most one edit at a time. A missing answer may mean the write already ran. Never replay it. */
    fun write(origin: String, edit: RecorderEdit, done: (RecorderPreferences?) -> Unit) {
        if (waiting != null || live?.edit != null || live?.mount != null || live?.leaving != null) return done(null)
        snapshots.remove(origin)
        live?.takeIf { it.origin == origin }?.let {
            it.mount = done
            it.refresh(edit)
            return
        }
        hidden(origin, edit, done)
    }

    private fun hidden(origin: String, edit: RecorderEdit?, done: (RecorderPreferences?) -> Unit) {
        if (!running()) return done(null)
        val read = Exchange(origin, edit, done)
        waiting = read
        main.postDelayed(read.timeout, if (edit == null) MOUNT_MS else WRITE_MS)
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
        live?.takeIf { it.mount == null && it.edit == null }?.refresh()
    }

    fun connect(origin: String, port: PagePort) {
        if (!port.topLevel || port.url?.let { OAuth.origin(it) } != origin) return
        disconnect()
        live = Frontend(origin, port)
        live?.refresh()
    }

    /** The existing storage watcher signals same-document edits. Never use its general copy as panel state. */
    fun changed(port: PagePort) {
        live?.takeIf { it.port === port && it.mount == null && it.edit == null && it.leaving == null }?.refresh()
    }

    fun message(port: PagePort, message: JSONObject) {
        val page = live ?: return
        if (port !== page.port || !port.topLevel || port.url?.let { OAuth.origin(it) } != page.origin) return
        val seq = message.opt("seq") as? Number ?: return
        if (seq.toDouble() == page.request?.toDouble()) page.finish(message.preferences(page.edit))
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
        // An edit includes a readback. Replacing its sequence here would lose the acknowledgement.
        if (page.edit == null) page.refresh()
    }

    private inner class Frontend(val origin: String, val port: PagePort) {
        var request: Int? = null
        var mount: ((RecorderPreferences?) -> Unit)? = null
        var leaving: (() -> Unit)? = null
        val timeout = Runnable { finish(null) }

        var edit: RecorderEdit? = null

        fun refresh(change: RecorderEdit? = null) {
            edit = change
            snapshots.remove(origin)
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, if (change == null) MOUNT_MS else WRITE_MS)
            request = ++sequence
            try {
                port.post(requestMessage(origin, change).put("seq", request))
            } catch (_: Exception) {
                finish(null)
            }
        }

        fun finish(value: RecorderPreferences?) {
            main.removeCallbacks(timeout)
            request = null
            edit = null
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

    private inner class Exchange(val origin: String, val edit: RecorderEdit?, val done: (RecorderPreferences?) -> Unit) {
        var page: Page? = null
        val timeout = Runnable { finish(null) }

        fun start() {
            val host = RecorderStorageHost(origin, trusts, edit, { waiting === this }, ::finish)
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
            // Keep only confirmed state. A failed operation hands control to HA.
            if (value != null) snapshots[origin] = value
            done(value)
        }
    }

    companion object {
        // A warm second origin took 72 ms median. Never wait for a cold Gecko startup.
        const val MOUNT_MS = 250L
        // One warm write took 1,897 ms on the AVD. Give explicit edits headroom on slower panels.
        private const val WRITE_MS = 4000L
    }
}

private fun requestMessage(origin: String, edit: RecorderEdit?): JSONObject = JSONObject().put("origin", origin).apply {
    if (edit == null) put("type", "readRecorder")
    else put("type", "writeRecorder").put("patch", edit.patch)
}

private fun JSONObject.preferences(edit: RecorderEdit?): RecorderPreferences? {
    val json = opt("json") as? String ?: return null
    return runCatching {
        val items = JSONObject(json)
        if (edit != null && (opt("written") != true ||
                edit.patch.keys().asSequence().any { items.opt(it) != edit.patch.opt(it) })) return null
        RecorderPreferences.parse(items)
    }.getOrNull()
}

/** An unattached session on HA's origin, with no app messages or Android permission prompts. */
internal class RecorderStorageHost(
    private val origin: String, private val trusted: (String) -> Boolean,
    private val edit: RecorderEdit? = null, private val current: () -> Boolean = { true },
    private val done: (RecorderPreferences?) -> Unit,
) : PageHost {
    val url = "$origin/static/icons/favicon-16x16.png?glassworks_recorder=1"
    private var reader: PagePort? = null
    override fun allowsLoad(url: String) = url == this.url || url == "about:blank"
    override fun onConnect(port: PagePort) {
        if (!current() || !port.topLevel || port.url != url || reader != null) return
        reader = port
        try {
            port.post(requestMessage(origin, edit).apply { if (edit != null) put("seq", 1) })
        } catch (_: Exception) { done(null) }
    }
    override fun onPortMessage(port: PagePort, message: JSONObject) {
        if (port !== reader || !port.topLevel || port.url != url || message.optString("type") != "recorder") return
        if (edit != null && (message.opt("seq") as? Number)?.toDouble() != 1.0) return
        done(message.preferences(edit))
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
