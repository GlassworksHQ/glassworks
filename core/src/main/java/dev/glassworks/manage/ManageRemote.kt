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
 * It takes a yes at the panel. The panel's Security page turns it on: there, or from here with the code the panel shows
 * ([allowed]). Then a person starts it, one browser at a time, and the panel says so across its top for as long as it
 * lasts, with a Stop for whoever stands there ([PanelScreen.controlled]). It ends by itself: when the browser goes away
 * ([QUIET_MS]), when nobody has touched anything for a while ([IDLE_MS]), when Security turns it off, or with the
 * browser's sign-in.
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
    private class Control(val session: String, val who: String, var seenAt: Long, var touchedAt: Long)

    private var control: Control? = null

    private val allowed get() = host.remoteControl.allowed

    fun handle(req: HttpRequest, session: String, who: String): ManageFleet.Answer = when (req.path) {
        PICTURE -> picture(req, session, who)
        START -> start(session, who)
        TOUCH -> held(session) { touch(req.form["g"].orEmpty()) }
        KEY -> held(session) { key(req.form["k"].orEmpty()) }
        STOP -> { end(session); ok() }
        else -> no(404, manageText("manage.error.notFound"))
    }

    /** Ends a control that is over, so the panel's banner doesn't outlive it. */
    @Synchronized
    fun sweep() { live() }

    /** [sweep] every few seconds for as long as [c] lasts: one such round for each control. */
    private fun watch(c: Control) {
        later(CHECK_MS) { synchronized(this) { if (live() === c) watch(c) } }
    }

    /** Whether [session] is in control now. */
    @Synchronized
    fun holds(session: String) = live()?.session == session

    /** Ends whichever control is on: the page stops. */
    @Synchronized
    fun close() { control?.let { end(it.session) } }

    /** The one in control now, once one that is over has ended. */
    private fun live(): Control? {
        val c = control ?: return null
        val now = monoMs()
        when {
            !allowed -> log("${c.who}'s remote control ends: Security turned it off")
            now - c.seenAt > QUIET_MS -> log("${c.who}'s remote control ends: the browser went away")
            now - c.touchedAt > IDLE_MS -> log("${c.who}'s remote control ends: nothing was touched for a while")
            else -> return c
        }
        control = null
        host.screen?.controlled(null) {}
        return null
    }

    /** [session]'s control ends: Stop in the browser or at the panel, or the browser signed out. */
    @Synchronized
    fun end(session: String) {
        val c = control?.takeIf { it.session == session } ?: return
        control = null
        host.screen?.controlled(null) {}
        log("${c.who}'s remote control ends")
    }

    @Synchronized
    private fun start(session: String, who: String): ManageFleet.Answer {
        val screen = host.screen ?: return no(409, manageText("manage.screen.none"))
        if (!allowed) return no(403, manageText("manage.remote.notAllowed"))
        val now = monoMs()
        live()?.let { c ->
            if (c.session == session) { c.seenAt = now; c.touchedAt = now; return ok() }
            return no(409, manageText("manage.remote.taken", "name" to c.who))
        }
        // No banner, no control: the person at the panel must be able to see it and stop it.
        screen.controlled(who) { end(session) }?.let { return no(409, it) }
        val c = Control(session, who, now, now)
        control = c
        log("$who took remote control of the panel")
        watch(c)
        return ok()
    }

    private fun picture(req: HttpRequest, session: String, who: String): ManageFleet.Answer {
        val mine = synchronized(this) { live()?.takeIf { it.session == session }?.also { it.seenAt = monoMs() } } != null
        // Pictures asked for as part of controlling the panel, once it has ended: say so rather than go on looking.
        if (!mine && req.form["live"] == "1") return ended()
        return fleet.picture(PanelScreen.FULL, if (mine) null else who)
    }

    private fun held(session: String, act: () -> ManageFleet.Answer): ManageFleet.Answer {
        synchronized(this) {
            val c = live()?.takeIf { it.session == session } ?: return ended()
            c.seenAt = monoMs()
            c.touchedAt = c.seenAt
        }
        return act()
    }

    private fun touch(g: String): ManageFleet.Answer {
        val gesture = Gesture.read(g) ?: return no(400, manageText("manage.remote.badTouch"))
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
