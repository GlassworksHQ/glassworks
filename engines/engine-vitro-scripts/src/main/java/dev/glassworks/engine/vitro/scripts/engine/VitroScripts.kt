/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.scripts.engine

import android.content.Context
import android.os.Build
import dev.glassworks.engine.vitro.scripts.CardScriptAnswer
import dev.glassworks.engine.vitro.scripts.CardScriptRunner
import dev.glassworks.engine.vitro.scripts.CardScriptUnit
import dev.glassworks.engine.vitro.scripts.CardStates
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.scripts.Answer
import dev.glassworks.scripts.Ending
import dev.glassworks.scripts.ScriptConnection
import dev.glassworks.scripts.ScriptHome
import dev.glassworks.scripts.ScriptLink
import dev.glassworks.scripts.ScriptProcess
import java.util.concurrent.atomic.AtomicReference

/**
 * JavaScript from Vitro's cards on [ScriptProcess]. An app that ships this module calls [register] once, before Vitro's dashboards
 * load. That only says it's here: no process, library or class of it is loaded until a card has a script to run, which takes the
 * setting too ([ScriptCards.on]). On Android 6 and 7 it does nothing.
 */
object VitroScripts {
    @JvmStatic
    fun register() {
        if (Build.VERSION.SDK_INT < OLDEST) return
        ScriptCards.provider = ::runner
        ScriptCards.prepare = ::prepare
    }

    /** Android 8: what the library is built for. Before it these cards stay web cards, and nobody is offered the setting. */
    private const val OLDEST = 26

    /** One whose process starts before there's a page to run anything for. The first page takes it. */
    private val early = AtomicReference<Runner?>()

    private fun prepare(context: Context) {
        val runner = Runner(ScriptConnection(context))
        if (early.compareAndSet(null, runner)) runner.process.ready()
    }

    private fun runner(context: Context, states: CardStates): CardScriptRunner = (early.getAndSet(null) ?: Runner(ScriptConnection(context))).also { it.states = states }

    internal class Runner(link: ScriptLink, @Volatile var states: CardStates? = null) : CardScriptRunner {
        internal val process = ScriptProcess(link, object : ScriptHome {
            override fun state(id: String) = states?.state(id)
            override fun ids() = states?.ids().orEmpty()
        })

        override fun space(name: String, source: ByteArray) = process.space(name, source)
        override fun changed(ids: Collection<String>) = process.changed(ids)

        override fun unit(space: String, args: () -> ByteArray, answered: (CardScriptAnswer) -> Unit): CardScriptUnit {
            val unit = process.unit(space, args) { answered(it.told()) }
            return object : CardScriptUnit {
                override fun pause(paused: Boolean) = process.pause(unit, paused)
                override fun end() = process.remove(unit)
            }
        }

        private fun Answer.told() = CardScriptAnswer(text.takeIf { ending == Ending.OK }, reads, missing)
    }
}
