/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.SystemClock
import android.util.Log
import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.shadows.ShadowLog
import java.lang.reflect.Proxy
import java.util.ArrayDeque

/**
 * Says in a failure what moved Robolectric's clock last, and from which thread. The clock is one for all threads, and each frame
 * a view asks for moves it by 15 ms. So a test that waits a set time can see what comes later, and be red once in many runs
 * with nothing in its message to say why. Also why Home Assistant's connection ended, if it did: its toast moves the clock.
 */
class ClockMoves : TestRule {
    private val moves = ArrayDeque<String>()

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            listen()
            val failure = runCatching { base.evaluate() }.exceptionOrNull() ?: return
            // A skipped test is none.
            if (failure is AssumptionViolatedException) throw failure
            val last = synchronized(moves) { moves.toList() }
            val lost = ShadowLog.getLogs().filter { it.type >= Log.WARN && "disconnected" in it.msg.orEmpty() }.takeLast(5)
                .joinToString("") { "\nWarned: ${it.tag}: ${it.msg}" }
            throw AssertionError("${failure.message}$lost\nThe clock's last ${last.size} moves, to which ms and by whom:\n${last.joinToString("\n")}", failure)
        }
    }

    /** Robolectric keeps its clock's listeners to itself, and forgets them after each test. */
    private fun listen() {
        val listener = Class.forName("org.robolectric.shadows.ShadowPausedSystemClock\$Listener")
        val proxy = Proxy.newProxyInstance(listener.classLoader, arrayOf(listener)) { me, method, args ->
            when (method.name) {
                "onClockAdvanced" -> note(args[0].toString())
                "hashCode" -> System.identityHashCode(me)
                "equals" -> me === args[0]
                else -> "ClockMoves"
            }
        }
        Class.forName("org.robolectric.shadows.ShadowPausedSystemClock")
            .getDeclaredMethod("addListener", listener).apply { isAccessible = true }.invoke(null, proxy)
    }

    private fun note(by: String) {
        val steps = Thread.currentThread().stackTrace
        val ours = steps.filter { it.className.startsWith("dev.glassworks") && it.className.substringBefore('$') != ClockMoves::class.java.name }
            .take(OURS).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        val frame = if (steps.any { it.methodName == "scheduleVsync" }) "a frame" else "a wait"
        synchronized(moves) {
            if (moves.size == KEPT) moves.removeFirst()
            moves.addLast("${SystemClock.uptimeMillis()} $by, $frame, ${Thread.currentThread().name}: $ours")
        }
    }

    private companion object {
        const val KEPT = 40
        const val OURS = 5
    }
}
