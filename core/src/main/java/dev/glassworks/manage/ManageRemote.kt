/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.HttpRequest
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Remote control: someone signed in to this Manage page with Home Assistant sees the panel's screen and touches it from
 * the browser.
 *
 * It takes allowing once in Security: on the panel, or from here as a live-verified Home Assistant administrator
 * ([allowed]). Then a person starts it, one browser at a time, and the panel says so across its top for as long as it
 * lasts, with a Stop for whoever stands there ([PanelScreen.controlled]). It ends by itself: when the browser goes away
 * ([QUIET_MS]), when nobody has touched anything for a while ([IDLE_MS]), when Security turns it off, or with the
 * browser's sign-in.
 *
 * The Overview's live screen ([Control.watches]) is the same with less: it takes the same yes and the same administrator, the
 * panel says who is watching, with the same Stop, and it ends the same ways. No touch lands, it ends [WATCH_MS] after it was
 * asked for, and whoever takes control ends it.
 *
 * A touch lands on what the picture shows at that spot, as a finger would. The panel's settings menu, its setup and its
 * QR codes take none and are in no picture ([PanelScreen.Shot.Private]): there, being at the panel is the proof.
 */
class ManageRemote(
    private val host: ManageHost,
    private val fleet: ManageFleet,
    /** The Log. */
    private val log: (String) -> Unit,
    private val monoMs: () -> Long,
    /** Runs something after some ms, off the request's thread: the check that a browser is still there. */
    private val later: (Long, () -> Unit) -> Unit = { _, _ -> },
    private val touchMs: Long = TOUCH_MS,
) {
    /**
     * [watches]: only looks. [touchedAt]: the last touch, or when watching was last asked for. [view]: a live view's own number, a
     * new one each time it's asked for, so a late picture or Stop of the one before does nothing to it.
     */
    private class Control(val session: String, val who: String, val watches: Boolean, var seenAt: Long, var touchedAt: Long, var view: Int = 0)

    private var control: Control? = null
    private var views = 0

    private val allowed get() = host.remoteControl.allowed

    fun handle(req: HttpRequest, session: String, who: String): ManageFleet.Answer = when (req.path) {
        PICTURE -> picture(req, session, who)
        START -> if (req.form[WATCH] == "1") watching(session, who) else start(session, who)
        TOUCH -> held(session) { touch(req.form["g"].orEmpty(), req.form[SEEN]?.toLongOrNull()) }
        KEY -> held(session) { key(req.form["k"].orEmpty()) }
        STOP -> { stop(session, req.form[WATCH]); ok() }
        else -> no(404, manageText("manage.error.notFound"))
    }

    /** Ends a control that is over, so the panel's banner doesn't outlive it. */
    @Synchronized
    fun sweep() { live() }

    /** [sweep] every few seconds for as long as [c] lasts: one such round for each control. */
    private fun watch(c: Control) {
        later(CHECK_MS) { synchronized(this) { if (live() === c) watch(c) } }
    }

    /** Whether [session] is in control now. Watching isn't: without Home Assistant's word it ends at once. */
    @Synchronized
    fun holds(session: String) = live()?.let { it.session == session && !it.watches } == true

    /** Ends whichever control is on: the page stops. */
    @Synchronized
    fun close() { control?.let { end(it.session, it.watches) } }

    /** The one in control now, once one that is over has ended. */
    private fun live(): Control? {
        val c = control ?: return null
        val now = monoMs()
        when {
            !allowed -> log("${c.who}'s ${if (c.watches) "live view" else "remote control"} ends: Security turned it off")
            now - c.seenAt > QUIET_MS -> log("${c.who}'s ${if (c.watches) "live view" else "remote control"} ends: the browser went away")
            c.watches && now - c.touchedAt > WATCH_MS -> log("${c.who}'s live view ends: its time is up")
            now - c.touchedAt > IDLE_MS -> log("${c.who}'s remote control ends: nothing was touched for a while")
            else -> return c
        }
        over()
        return null
    }

    /** Nobody controls or watches any more, and the panel no longer says so. */
    private fun over() {
        control = null
        host.screen?.controlled(null) {}
    }

    /**
     * [session]'s control ends: Stop in the browser or at the panel, or the browser signed out. [watches]: only its live view, or
     * only its control, since the Overview and Remote can be open side by side; null for either.
     */
    @Synchronized
    fun end(session: String, watches: Boolean? = null) {
        val c = control?.takeIf { it.session == session && (watches == null || it.watches == watches) } ?: return
        over()
        log("${c.who}'s ${if (c.watches) "live view" else "remote control"} ends")
    }

    /** The browser's Stop: of its control, or, with a number, of that live view and no later one. */
    @Synchronized
    private fun stop(session: String, view: String?) {
        if (view == null) end(session, watches = false)
        else if (control?.let { it.watches && it.view.toString() == view } == true) end(session, watches = true)
    }

    @Synchronized
    private fun start(session: String, who: String): ManageFleet.Answer {
        val screen = host.screen ?: return no(409, manageText("manage.screen.none"))
        if (!allowed) return no(403, manageText("manage.remote.notAllowed"))
        val now = monoMs()
        live()?.let { c ->
            if (c.watches) {
                log("${c.who}'s live view ends: $who takes control")
                return@let over()
            }
            if (c.session == session) { c.seenAt = now; c.touchedAt = now; return ok() }
            return no(409, manageText("manage.remote.taken", "name" to c.who))
        }
        // No banner, no control: the person at the panel must be able to see it and stop it.
        screen.controlled(who) { end(session, watches = false) }?.let { return no(409, it) }
        val c = Control(session, who, watches = false, now, now)
        control = c
        log("$who took remote control of the panel")
        watch(c)
        return ok()
    }

    /** The Overview's live screen begins, or, asked for again, goes on for as long again. Nobody watches somebody else's. */
    @Synchronized
    private fun watching(session: String, who: String): ManageFleet.Answer {
        val screen = host.screen ?: return no(409, manageText("manage.screen.none"))
        if (!allowed) return no(403, manageText("manage.remote.notAllowed"))
        val now = monoMs()
        live()?.let { c ->
            if (c.watches && c.session == session) { c.seenAt = now; c.touchedAt = now; c.view = ++views; return seen(c) }
            return no(409, if (c.watches) manageText("manage.remote.watched", "name" to c.who) else manageText("manage.remote.taken", "name" to c.who))
        }
        // As for control: whoever is at the panel knows, and can stop it.
        screen.watched(who) { end(session, watches = true) }?.let { return no(409, it) }
        val c = Control(session, who, watches = true, now, now, ++views)
        control = c
        log("$who watches the panel's screen")
        watch(c)
        return seen(c)
    }

    private fun picture(req: HttpRequest, session: String, who: String): ManageFleet.Answer {
        val view = req.form[WATCH]
        val watches = view != null
        fun still() = synchronized(this) {
            live()?.takeIf { it.session == session && it.watches == watches && (!watches || it.view.toString() == view) }?.also { it.seenAt = monoMs() }
        } != null
        val mine = still()
        // Pictures asked for as part of controlling or watching the panel, once it has ended: say so rather than go on looking.
        if (!mine && (watches || req.form["live"] == "1")) return ended()
        // Asked again once it's drawn: Stop at the panel, or Security, may have come while it was, and then it doesn't go out.
        if (watches) return fleet.picture(PanelScreen.SMALL, null, awake = true).takeIf { still() } ?: ended()
        // When this one was asked for, by the panel's clock: a touch says which picture it was made on ([touch]).
        val seen = monoMs().toString()
        return fleet.picture(PanelScreen.FULL, if (mine) null else who).let { ManageFleet.Answer(it.status, it.json, it.bytes, it.type, it.headers + (SEEN_HEADER to seen)) }
    }

    private fun held(session: String, act: () -> ManageFleet.Answer): ManageFleet.Answer {
        synchronized(this) {
            val c = live()?.takeIf { it.session == session && !it.watches } ?: return ended()
            c.seenAt = monoMs()
            c.touchedAt = c.seenAt
        }
        return act()
    }

    /**
     * [seen]: the picture it was made on. The page sends none on an old one, but a slow network can hold a touch up on its way,
     * and by then something else may be there.
     */
    private fun touch(g: String, seen: Long?): ManageFleet.Answer {
        val gesture = Gesture.read(g) ?: return no(400, manageText("manage.remote.badTouch"))
        if (seen != null && monoMs() - seen > FRESH_MS + gesture.points.last().atMs) return no(409, remoteSlow())
        return wait { done -> host.screen!!.touch(gesture, done) }
    }

    private fun key(k: String): ManageFleet.Answer {
        val key = PanelScreen.Key.entries.firstOrNull { it.name.equals(k, ignoreCase = true) } ?: return no(400, manageText("manage.remote.badTouch"))
        return wait { done -> host.screen!!.press(key, done) }
    }

    private fun wait(act: (done: (String?) -> Unit) -> Unit): ManageFleet.Answer {
        val done = CountDownLatch(1)
        val why = AtomicReference<String?>()
        act { why.set(it); done.countDown() }
        if (!done.await(touchMs, TimeUnit.MILLISECONDS)) return no(503, manageText("manage.screen.slow"))
        return why.get()?.let { no(409, it) } ?: ok()
    }

    /** A live view began: its number goes with every picture asked for, and with its Stop. */
    private fun seen(c: Control) = ManageFleet.Answer(200, JSONObject().put("ok", true).put(WATCH, c.view.toString()))
    private fun ok() = ManageFleet.Answer(200, JSONObject().put("ok", true))
    private fun no(status: Int, why: String) = ManageFleet.Answer(status, JSONObject().put("problem", why))
    private fun ended() = ManageFleet.Answer(410, JSONObject().put("problem", manageText("manage.remote.ended")).put("ended", true))

    /** A finger's path: where it was (0 to 1 across and down the screen) and when, in ms from the first touch. */
    class Gesture(val points: List<Point>) {
        class Point(val x: Float, val y: Float, val atMs: Long)

        companion object {
            const val MAX_POINTS = 200
            const val MAX_MS = 10_000L

            /** `x,y,ms;x,y,ms;…`, or null when it isn't one: off the screen, out of order, too long. */
            fun read(text: String): Gesture? {
                val parts = text.split(';')
                if (parts.size > MAX_POINTS) return null
                val points = parts.map { p ->
                    val f = p.split(',')
                    if (f.size != 3) return null
                    val x = f[0].toFloatOrNull()?.takeIf { it in 0f..1f } ?: return null
                    val y = f[1].toFloatOrNull()?.takeIf { it in 0f..1f } ?: return null
                    val at = f[2].toLongOrNull()?.takeIf { it in 0..MAX_MS } ?: return null
                    Point(x, y, at)
                }
                if (points.first().atMs != 0L || points.zipWithNext().any { (a, b) -> b.atMs < a.atMs }) return null
                return Gesture(points)
            }
        }
    }

    companion object {
        const val PATH = "/remote"
        const val PREFIX = "$PATH/"
        const val PICTURE = "$PATH/picture"
        const val START = "$PATH/start"
        const val TOUCH = "$PATH/touch"
        const val KEY = "$PATH/key"
        const val STOP = "$PATH/stop"
        val ACTIONS = setOf(PICTURE, START, TOUCH, KEY, STOP)

        /** Past this without a word from the browser, it's gone: the page asks for a picture every couple of seconds. */
        const val QUIET_MS = 20_000L
        private const val CHECK_MS = 5_000L

        /** How long control lasts with nobody touching anything. */
        const val IDLE_MS = 10 * 60_000L

        /** The form field that says it's about watching, and how long that lasts each time it's asked for. */
        const val WATCH = "watch"
        const val WATCH_MS = 2 * 60_000L

        /** The form field and the header that say which picture a touch was made on: when it was asked for. */
        const val SEEN = "seen"
        const val SEEN_HEADER = "X-Glassworks-Seen"

        /** How old that picture may be for a touch to land: what the page allows (remote-core.js' STALE_MS), and the way here. */
        const val FRESH_MS = 10_000L

        /** How long the panel may take over one gesture: the gesture itself, and then some. */
        private const val TOUCH_MS = Gesture.MAX_MS + 5_000L
    }
}

/** Whether the person at the panel lets a browser control it ([ManageRemote]): off until they say so. */
interface RemoteControl {
    val allowed: Boolean

    companion object {
        /** A panel with no such setting: never. */
        val NEVER = object : RemoteControl { override val allowed = false }
    }
}
