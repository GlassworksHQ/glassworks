/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The panel's access code: six digits, made the first time they are needed and kept until someone asks for a new
 * set. [CodeActivity] shows it on the panel and the Manage page's sign-in ([AccessLogin]) asks for it, with no
 * overlay permission. Wrong tries are limited for every browser together: [windowFailures] of them within
 * [windowMs] lock entry until the oldest is [windowMs] old. Thread-safe.
 */
class AccessCode(
    private val file: File?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val windowMs: Long = 15 * 60_000L,
    private val windowFailures: Int = 10,
) {
    sealed class Check {
        object Ok : Check()

        /** Wrong: [triesLeft] more wrong codes before entry locks. */
        class Wrong(val triesLeft: Int) : Check()

        /** Too many wrong codes: no entry until [untilMs]. */
        class Locked(val untilMs: Long) : Check()
    }

    private var code: String? = null
    private val failures = ArrayDeque<Long>()

    /** The code, made and saved the first time it is asked for. */
    @Synchronized
    fun current(): String = code ?: readFile() ?: make()

    /** A new code: the old one stops working, and the wrong tries are forgotten. */
    @Synchronized
    fun regenerate(): String {
        failures.clear()
        return make()
    }

    /** When code entry opens again, or null when it is open now. */
    @Synchronized
    fun lockedUntil(): Long? {
        val now = clock()
        while (failures.isNotEmpty() && now - failures.first() >= windowMs) failures.removeFirst()
        return if (failures.size >= windowFailures) failures.first() + windowMs else null
    }

    /** Checks [input] (spaces and other non-digits are ignored). A wrong code counts against the limit. */
    @Synchronized
    fun check(input: String): Check {
        lockedUntil()?.let { return Check.Locked(it) }
        val digits = input.filter { it in '0'..'9' }
        if (digits.length == LENGTH && MessageDigest.isEqual(digits.toByteArray(), current().toByteArray())) return Check.Ok
        failures.addLast(clock())
        lockedUntil()?.let { return Check.Locked(it) }
        return Check.Wrong(windowFailures - failures.size)
    }

    private fun readFile(): String? {
        val f = file ?: return null
        val text = runCatching { if (f.exists()) f.readText().trim() else null }.getOrNull()
        return text?.takeIf { t -> t.length == LENGTH && t.all { it in '0'..'9' } }?.also { code = it }
    }

    private fun make(): String {
        val fresh = random.nextInt(1_000_000).toString().padStart(LENGTH, '0')
        code = fresh
        write(fresh)
        return fresh
    }

    private fun write(value: String) {
        val f = file ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(value)
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }

    companion object {
        const val LENGTH = 6

        @Volatile private var shared: AccessCode? = null

        /** The app's one access code, kept in the app's private `manage` folder. */
        fun forApp(context: Context): AccessCode = shared ?: synchronized(this) {
            shared ?: AccessCode(File(File(context.applicationContext.filesDir, "manage"), "access-code")).also { shared = it }
        }
    }
}
