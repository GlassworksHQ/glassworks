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
    private val open: (PageHost) -> Page,
) {
    private val reads = mutableMapOf<String, Read>()
    private var waiting: Read? = null

    /** Start outside the navigation call stack. A second panel on this origin reuses the same four values. */
    fun warm(origin: String) {
        if (origin in reads) return
        val read = Read(origin)
        reads[origin] = read
        main.post { if (reads[origin] === read) read.start() }
    }

    fun mount(origin: String, done: (RecorderPreferences?) -> Unit) {
        cancelMount()
        warm(origin)
        val read = reads.getValue(origin)
        if (read.finished) return done(read.result)
        waiting = read
        read.callback = done
        main.postDelayed(read.expireMount, MOUNT_MS)
    }

    fun cancelMount() {
        val read = waiting ?: return
        waiting = null
        main.removeCallbacks(read.expireMount)
        read.callback = null
    }

    /** HA's own panel can edit the preferences. A subsequent native mount needs a fresh snapshot. */
    fun frontend(url: String) {
        if (HistoryQuery.isHistory(url) || HistoryQuery.isLogbook(url)) {
            val origin = OAuth.origin(url) ?: return
            reads.remove(origin)?.stop()
        }
    }

    fun close() {
        cancelMount()
        reads.values.forEach { it.stop() }
        reads.clear()
    }

    private inner class Read(val origin: String) {
        private var page: Page? = null
        var callback: ((RecorderPreferences?) -> Unit)? = null
        var result: RecorderPreferences? = null
        var finished = false
        val expireMount = Runnable { if (waiting === this) deliver(null) }
        private val expireRead = Runnable { finish(null) }

        fun start() {
            val host = RecorderStorageHost(origin, trusts, ::finish)
            main.postDelayed(expireRead, READ_MS)
            try {
                page = open(host)
                page?.load(host.url)
            } catch (_: Exception) {
                finish(null)
            }
        }

        private fun deliver(value: RecorderPreferences?) {
            val done = callback ?: return
            cancelMount()
            done(value)
        }

        private fun finish(value: RecorderPreferences?) {
            if (finished) return
            result = value
            release()
            deliver(value)
        }

        fun stop() {
            if (waiting === this) cancelMount()
            release()
        }

        private fun release() {
            finished = true
            main.removeCallbacks(expireRead)
            val old = page ?: return
            page = null
            // Never close Gecko in its own message callback.
            main.post { old.close() }
        }
    }

    companion object {
        // A warm second origin took 72 ms median. Allow a few such round trips, never a cold Gecko startup.
        const val MOUNT_MS = 250L
        // Bound the lifetime of the invisible page even if the extension never connects.
        private const val READ_MS = 5_000L
    }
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
        val json = message.opt("json") as? String
        done(json?.let { runCatching { RecorderPreferences.parse(JSONObject(it)) }.getOrNull() })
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
