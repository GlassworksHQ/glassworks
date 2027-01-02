/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.SystemClock
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import java.util.Collections
import java.util.WeakHashMap

/**
 * One trip to HA's frontend and back (#3454): what its page says as it loads, for [curtain], and how long each trip took.
 *
 * The native view stays up until the page can be used, not until it first paints. That paint is often HA's launch
 * screen, which has a "Loading..." of its own. The page's helper (content.js) says:
 *
 * - `launch`: HA's launch screen is up, so HA is on its way and may take its time ([HandoffCurtain.LAUNCH_CAP_MS]);
 * - `ready`: HA's launch screen is gone and its panel's cards are painted, or a page that isn't HA's is loaded;
 * - `startFailed`: HA can't start by itself and says why on its launch screen, which has to be seen;
 * - `frontendIdle`: nothing of the user's is open in it, when asked ([askWhenIdle]).
 *
 * Only the top document of this trip's own page counts. A page left behind (cancelled, or replaced by another) can still
 * say it's ready, and its helper can still connect, after the next one started. Main thread.
 */
internal class HandoffTrip(
    val curtain: HandoffCurtain,
    private val log: (String) -> Unit,
    /** HA's page is up, and it said nothing of the user's is open in it ([askWhenIdle]). */
    private val onReady: () -> Unit = {},
    private val onIdle: () -> Unit = {},
    private val now: () -> Long = SystemClock::uptimeMillis,
) {
    /** This trip's page: where it was sent, and where its load went from there (a redirect). */
    private val urls = LinkedHashSet<String>()
    /** This trip's own load began: what a page says of itself before that is the last one's. */
    var began = false
        private set
    private var document: PagePort? = null

    /** Helpers left behind by a previous trip or a reload, which can still send messages. */
    private val left: MutableSet<PagePort> = Collections.newSetFromMap(WeakHashMap())

    private var startedAt = 0L
    private var paintedAt = 0L
    private var readyAt = 0L

    /** HA's page has painted since this trip began: before that a capture of it is an empty page. */
    var painted = false
        private set

    /** The native view, when [nativeShown], covers HA's page at [url] until it's ready; [HandoffCurtain.forward] has the rest. */
    fun begin(
        url: String, title: String?, nativeShown: Boolean, cancel: (() -> Unit)?, beforeFade: () -> Unit, fadeCancelled: () -> Unit, rest: () -> Unit,
        settle: () -> Unit,
    ) {
        leaveTrip()
        urls += url
        painted = false
        startedAt = now()
        paintedAt = 0L
        readyAt = 0L
        curtain.forward(nativeShown, title, cancel, beforeFade, fadeCancelled, rest) {
            settle()
            if (nativeShown) log("Hand-off: first paint ${since(paintedAt)}, ready ${since(readyAt)}, revealed ${since(now())}")
        }
    }

    /** Back to the native view; [HandoffCurtain.back] has the rest. */
    fun back(fallbackShown: Boolean, settle: () -> Unit) {
        val cancelled = curtain.covering
        val from = if (cancelled) startedAt else now()
        leaveTrip()
        curtain.back(fallbackShown) {
            settle()
            if (cancelled) log("Hand-off: cancelled after ${now() - from} ms") else if (fallbackShown) log("Return: revealed ${now() - from} ms")
        }
    }

    fun started(url: String) {
        if (!url.startsWith("http")) return
        began = true
        urls += url
        startsOver()
    }

    /** Another document takes the place of this trip's before it was shown: what that one said doesn't count. */
    private fun startsOver() {
        leaveDocument()
        curtain.startsOver()
        if (curtain.covering) readyAt = 0L
    }

    /** GeckoView says where a server's redirect led only as the page's location. */
    fun moved(url: String) {
        if (began && url.startsWith("http")) urls += url
    }

    /** A load failed: this trip's shows its error. One from before it ended because this one took its place. */
    fun failed() {
        if (began) curtain.reveal()
    }

    /**
     * The engine won't load the page, or not yet, and says why over it: that's to be read now (#3486). A page that was
     * only waiting then opens by itself, in sight.
     */
    fun blocked() = curtain.reveal()

    fun firstPaint() {
        painted = true
        if (paintedAt == 0L) paintedAt = now()
    }

    /**
     * A page's helper connected. GeckoView starts a page before its document is there, and each trip loads in a session of
     * its own ([VitroEngine]'s openInFallback), so one that connects before this trip's page started is an earlier trip's,
     * even at the same address, and stays that once this one starts.
     */
    fun connected(port: PagePort) {
        if (!began) left += port else if (isThisTrips(port)) {
            if (port !== document) startsOver()
            document = port
        }
    }

    /** [settleMs]: how much later its last frame is on the glass, with `ready`. */
    fun says(port: PagePort, type: String, settleMs: Long = 0L) {
        if (document == null) connected(port)
        if (port !== document) return
        when (type) {
            "launch" -> curtain.loading()
            "ready" -> {
                if (readyAt == 0L) readyAt = now()
                curtain.reveal(settleMs)
                onReady()
            }
            "startFailed" -> curtain.reveal()
            "frontendIdle" -> onIdle()
        }
    }

    /** True while this trip has a helper for the current top-level document. */
    val hasDocument: Boolean get() = document != null

    /** Asks HA's page to say (once) when nothing of the user's is open in it: no editor, dialog or text being typed. */
    fun askWhenIdle() {
        document?.post(JSONObject().put("type", "whenIdle"))
    }

    private fun isThisTrips(port: PagePort): Boolean {
        val from = port.url ?: return false
        return port.topLevel && port !in left && urls.any { samePage(it, from) }
    }

    /** [says] can connect a port on its first message. A late message mustn't reconnect the outgoing helper. */
    private fun leaveDocument() {
        document?.let { left += it }
        document = null
    }

    private fun leaveTrip() {
        leaveDocument()
        urls.clear()
        began = false
    }

    private fun since(at: Long) = if (at == 0L) "none" else "${at - startedAt} ms"
}

/**
 * What a page of this Home Assistant is called, for "Opening Energy": its panel's name as HA's sidebar has it. Null for
 * one HA gives no name.
 */
internal fun HaPanels.nameOf(url: String): String? {
    val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty().trim('/').substringBefore('/').ifEmpty { "lovelace" }
    val name = when (path) {
        // Not in the sidebar's list: HA draws these two itself.
        "config", "profile" -> HaText.ui("panel.$path")
        else -> sidebar.firstOrNull { it.path == path }?.label() ?: titles[path]
    }
    // An untranslated panel's title is its key ("lovelace").
    return name?.takeIf { it.isNotBlank() && it != path }
}

/** What this visit opens: what was tapped in the header or sidebar, the entity of a More info dialog, else the view. */
internal fun FrontendVisit.title(native: VitroView): String? {
    action?.opens?.let { return it }
    val entity = dialog?.substringAfter("more-info-entity-id=", "")?.substringBefore('&')?.let { java.net.URLDecoder.decode(it, "UTF-8") }
    return (entity?.let { native.store[it]?.displayName } ?: view?.title)?.ifBlank { null }
}
