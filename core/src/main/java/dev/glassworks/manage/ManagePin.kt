/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.settings.PinLock

/**
 * The panel's PIN ([PinLock]) on the Manage page. Signing in with the code the panel shows takes two steps while one is
 * set: the code, then the PIN, from the same browser and within [STEP_MS]. No session exists before the second.
 *
 * Changing the PIN or turning it off needs the current one, except for a Home Assistant administrator: that sign-in is
 * the stronger proof, and the way back when nobody remembers the PIN.
 */
internal class ManagePin(private val lock: PinLock?, private val monoMs: () -> Long) {
    /** The browsers (their pre-sign-in cookie) that gave the right code and owe the PIN, and until when. */
    private val owing = LinkedHashMap<String, Long>()

    val isSet: Boolean get() = lock?.isSet == true
    val id: String? get() = lock?.id
    /** The panel's Home Assistant isn't the one the PIN was set with ([PinLock.trustsHome]). */
    val homeMoved: Boolean get() = lock?.trustsHome() == false
    val waiting: Boolean get() = (lock?.waitMs() ?: 0) > 0

    fun codeGiven(browser: String) = synchronized(owing) {
        while (owing.size >= MAX_OWING) owing.remove(owing.keys.first())
        owing[browser] = monoMs() + STEP_MS
    }

    fun expects(browser: String): Boolean = synchronized(owing) {
        owing.values.removeAll { it <= monoMs() }
        browser in owing
    }

    /** [browser]'s step is over; false when it owed none. */
    fun forget(browser: String): Boolean = synchronized(owing) { owing.remove(browser) != null }

    /** Null when [typed] is the PIN, else why not, in words. */
    fun check(typed: String): String? = when (val c = lock?.check(typed) ?: PinLock.Check.Ok) {
        PinLock.Check.Ok -> null
        is PinLock.Check.Wrong -> manageText("manage.pin.wrong", "count" to c.left)
        is PinLock.Check.Wait -> waitText(c.ms)
    }

    /** The wait after too many wrong tries, in words, or null while there is none. */
    fun waitLine(): String? = lock?.waitMs()?.takeIf { it > 0 }?.let(::waitText)

    /** The dialog's form: a new PIN typed twice, or Turn off. Null when it's done, else why not, in words. */
    fun change(form: Map<String, String>, who: String, homeAssistant: Boolean): String? {
        val lock = lock ?: return manageText("manage.change.gone")
        val off = form["clear"] == "1"
        val new = form["password"].orEmpty()
        // What's wrong with the new one first: it mustn't cost a try.
        if (!off) {
            PinLock.problem(new)?.let { return it }
            if (new != form["again"]) return manageText("manage.pin.mismatch")
        }
        if (!homeAssistant && lock.isSet) check(form["current"].orEmpty())?.let { return it }
        return if (off) lock.clear(who) else lock.set(new, who)
    }

    companion object {
        private const val STEP_MS = 5 * 60_000L
        private const val MAX_OWING = 16

        private val HTML = Fragments("/dev/glassworks/manage/pin.html")

        private fun waitText(ms: Long): String {
            val s = (ms + 999) / 1000
            return if (s < 60) manageText("manage.pin.waitSeconds", "count" to s) else manageText("manage.pin.waitMinutes", "count" to (s + 59) / 60)
        }

        /** The sign-in's PIN step. [hidden]: where to go after, and whether to remember the browser. */
        fun dialog(hidden: Map<String, String>, problem: String?, homeMoved: Boolean = false): String = HTML.fill(
            "dialog", "title" to manageText("manage.pin.enter"), "text" to manageText("manage.pin.text"), "label" to manageText("manage.pin.label"),
            "hidden_html" to hidden.entries.joinToString("") { (k, v) -> HTML.fill("hidden", "name" to k, "value" to v) },
            "problem_html" to problem?.let { HTML.fill("problem", "text" to it) }.orEmpty(),
            "forgot" to if (homeMoved) manageText("manage.pin.forgotMoved") else manageText("manage.pin.forgot"), "cancel" to manageText("manage.cancel"), "action" to manageText("manage.code.signIn"),
        )

        /** The Security page's dialog: the current PIN when it needs it, then the new one twice. */
        fun fields(set: Boolean, askCurrent: Boolean): String = HTML.fill(
            "fields",
            "fields_html" to (if (askCurrent) field("current", manageText("manage.pin.current"), first = true) else "") +
                field("password", if (set) manageText("manage.pin.new") else manageText("manage.pin.label"), first = !askCurrent) +
                field("again", manageText("manage.pin.again"), first = false),
            "note_html" to if (set && !askCurrent) HTML.fill("note", "text" to manageText("manage.pin.admin")) else "",
        )

        private fun field(name: String, label: String, first: Boolean) =
            HTML.fill("field", "name" to name, "label" to label, "focus" to if (first) " autofocus" else "")

        fun off(): String = HTML.fill("off", "label" to manageText("manage.pin.off"))
    }
}
