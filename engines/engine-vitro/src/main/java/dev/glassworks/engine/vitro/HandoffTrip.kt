/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.SystemClock
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroView
import java.util.Collections
import java.util.WeakHashMap

/**
 * One trip to HA's frontend and back (#3454): what its page says as it loads, for [curtain], and how long each trip took.
 *
 * The native view stays up until the page can be used, not until it first paints. That paint is often HA's launch
 * screen, which has a "Loading..." of its own. The page's helper (content.js) says:
 *
 * - `launch`: HA's launch screen is up, so HA is on its way and may take its time ([HandoffCurtain.LAUNCH_CAP_MS]);
 * - `ready`: HA drew its panel (`frontend/loaded`), or a page that isn't HA's is loaded;
 * - `startFailed`: HA can't start by itself and says why on its launch screen, which has to be seen.
 *
 * Only the top document of this trip's own page counts. A page left behind (cancelled, or replaced by another) can still
 * say it's ready, and its helper can still connect, after the next one started. Main thread.
 */
internal class HandoffTrip(
    val curtain: HandoffCurtain,
    private val log: (String) -> Unit,
    private val now: () -> Long = SystemClock::uptimeMillis,
) {
    /** This trip's page: where it was sent, and where its load went from there (a redirect). */
    private var url: String? = null
    private var redirected: String? = null
    private var document: PagePort? = null

    /** The documents of the trips before, which may still have something to say. */
    private val left: MutableSet<PagePort> = Collections.newSetFromMap(WeakHashMap())

    private var startedAt = 0L
    private var paintedAt = 0L
    private var readyAt = 0L

    /** HA's page has painted since this trip began: before that a capture of it is an empty page. */
    var painted = false
        private set

    /** The native view, when [nativeShown], covers HA's page at [url] until it's ready; [HandoffCurtain.forward] has the rest. */
    fun begin(
        url: String, title: String?, nativeShown: Boolean, cancel: () -> Unit, beforeFade: () -> Unit, fadeCancelled: () -> Unit, settle: () -> Unit,
    ) {
        leaveDocument()
        this.url = url
        redirected = null
        painted = false
        startedAt = now()
        paintedAt = 0L
        readyAt = 0L
        curtain.forward(nativeShown, title, cancel, beforeFade, fadeCancelled) {
            settle()
            if (nativeShown) log("Hand-off: first paint ${since(paintedAt)}, ready ${since(readyAt)}, revealed ${since(now())}")
        }
    }

    /** Back to the native view; [HandoffCurtain.back] has the rest. */
    fun back(fallbackShown: Boolean, settle: () -> Unit) {
        val cancelled = curtain.covering
        val from = if (cancelled) startedAt else now()
        leaveDocument()
        curtain.back(fallbackShown) {
            settle()
            if (cancelled) log("Hand-off: cancelled after ${now() - from} ms") else if (fallbackShown) log("Return: revealed ${now() - from} ms")
        }
    }

    fun started(url: String) {
        if (url.startsWith("http")) redirected = url
    }

    fun firstPaint() {
        painted = true
        if (paintedAt == 0L) paintedAt = now()
    }

    fun connected(port: PagePort) {
        if (isThisTrips(port)) document = port
    }

    fun says(port: PagePort, type: String) {
        if (document == null) connected(port)
        if (port !== document) return
        when (type) {
            "launch" -> curtain.loading()
            "ready" -> {
                if (readyAt == 0L) readyAt = now()
                curtain.reveal()
            }
            "startFailed" -> curtain.reveal()
        }
    }

    private fun isThisTrips(port: PagePort): Boolean {
        val from = port.url ?: return false
        return port.topLevel && port !in left && listOfNotNull(url, redirected).any { samePage(it, from) }
    }

    private fun leaveDocument() {
        document?.let { left += it }
        document = null
        url = null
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

/** What this visit opens: the entity of a More info dialog, else the view. */
internal fun FrontendVisit.title(native: VitroView): String? {
    val entity = dialog?.substringAfter("more-info-entity-id=", "")?.substringBefore('&')?.let { java.net.URLDecoder.decode(it, "UTF-8") }
    return (entity?.let { native.store[it]?.displayName } ?: view?.title)?.ifBlank { null }
}
