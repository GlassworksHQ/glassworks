/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.screen.ScreenHistory
import dev.glassworks.screen.ScreenHistory.Did
import dev.glassworks.screen.ScreenReason.Why

/** The Screen page's *Screen history* (#5421): what the screen did lately and why, in the panel's language. */
internal object ScreenDid {
    private val HTML = Fragments("/dev/glassworks/manage/screen-history.html")

    /** [time] writes when each one was. */
    fun group(entries: List<ScreenHistory.Entry>, time: (Long) -> String): String = HTML.fill(
        "group", "title" to manageText("manage.history.title"),
        "note" to if (entries.isEmpty()) manageText("manage.history.empty") else manageText("manage.history.note", "count" to ScreenHistory.KEPT),
        "rows_html" to entries.joinToString("") {
            HTML.fill("row", "quiet_html" to if (it.did == Did.STAYED || it.did == Did.REFUSED) " no" else "", "time" to time(it.at), "text" to line(it))
        },
    )

    fun line(e: ScreenHistory.Entry): String {
        val what = when (e.did) {
            Did.ON -> manageText("manage.history.on")
            Did.BRIGHT -> manageText("manage.history.bright")
            Did.OFF -> manageText("manage.history.off")
            Did.DIMMED -> manageText("manage.history.dimmed")
            Did.BLACK -> manageText("manage.history.black")
            Did.STAYED -> manageText("manage.history.stayed")
            Did.REFUSED -> return when (e.why) {
                Why.NEAR -> manageText("manage.history.refusedNear")
                Why.SHARD -> manageText("manage.history.refusedShard")
                else -> manageText("manage.history.refusedOther")
            }
        }
        val why = (if (e.did == Did.STAYED) stayed(e.why) else null) ?: why(e)
        return manageText("manage.history.line", "what" to what, "why" to why)
    }

    /** What reads differently as something that went on. */
    private fun stayed(why: Why): String? = when (why) {
        Why.NOTIFICATION -> manageText("manage.history.stayedNotification")
        Why.VOICE -> manageText("manage.history.stayedVoice")
        Why.MANAGE -> manageText("manage.history.stayedManage")
        else -> null
    }

    /** No `else`: a new kind doesn't compile without its words. */
    private fun why(e: ScreenHistory.Entry): String = when (e.why) {
        Why.NEAR -> manageText("manage.history.near")
        Why.TOUCH -> manageText("manage.history.touch")
        Why.KEY -> manageText("manage.history.key")
        Why.BUTTON -> manageText("manage.history.button")
        Why.POWER -> manageText("manage.history.power")
        Why.IDLE -> if (e.seconds % 60 == 0) manageText("manage.history.idleMinutes", "count" to e.seconds / 60)
            else manageText("manage.history.idleSeconds", "count" to e.seconds)
        Why.SLEEP_MODE -> manageText("manage.history.sleepMode")
        Why.SETTINGS -> manageText("manage.history.settings")
        Why.HOME_ASSISTANT -> manageText("manage.history.homeAssistant")
        Why.MANAGE -> manageText("manage.history.manage")
        Why.CODE -> manageText("manage.history.code")
        Why.APP -> manageText("manage.history.app")
        Why.NOTIFICATION -> manageText("manage.history.notification")
        Why.TIMER -> manageText("manage.history.timer")
        Why.VOICE -> manageText("manage.history.voice")
        Why.CALL -> manageText("manage.history.call")
        Why.SHARD -> manageText("manage.history.shard")
        Why.SETUP -> manageText("manage.history.setup")
        Why.NOT_READY -> manageText("manage.history.notReady")
        Why.UPDATE -> manageText("manage.history.update")
        Why.TEST -> manageText("manage.history.test")
    }
}
