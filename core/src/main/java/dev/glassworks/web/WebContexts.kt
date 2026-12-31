/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import dev.glassworks.KioskPrefs
import java.net.URI
import java.util.UUID

/** A home keeps its cache space. Only its browser and the localStorage mirror change places on sign-out. */
object WebContexts {
    private const val RETIRED = "retired_web_context:"
    private val process = UUID.randomUUID().toString()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    // A panel can borrow a Pocket home and later return it. Whichever file last changed the
    // sign-in owns the newest revision. A home never signed out still uses its original space.
    @Volatile private var opened: Pair<Context, List<SharedPreferences>>? = null

    private fun files(context: Context): List<SharedPreferences> {
        val app = context.applicationContext
        opened?.takeIf { it.first === app }?.let { return it.second }
        return KioskPrefs(app).webContextFiles.also { opened = app to it }
    }

    private fun latest(app: Context, key: String) = files(app).mapNotNull { it.getString(key, null) }
        .maxByOrNull { it.substringBefore(':').toLong() }

    fun current(app: Context, space: String): String =
        latest(app, "web_context:$space")?.substringAfter(':') ?: space

    internal class Rotation(
        private val app: Context,
        private val file: SharedPreferences,
        space: String,
        base: String?,
        alone: Boolean,
    ) {
        private val key = "web_context:$space"
        private val before = file.getString(key, null)
        private val previous = latest(app, key)
        private val old = previous?.substringAfter(':') ?: space
        private val revision = (previous?.substringBefore(':')?.toLong() ?: 0L) + 1
        private val next = UUID.randomUUID().toString()
        private val hosts = if (old.isEmpty() && alone) {
            setOfNotNull("127.0.0.1", base?.let { runCatching { URI(it).host }.getOrNull() })
        } else emptySet()

        fun save(editor: SharedPreferences.Editor) {
            editor.putString(key, "$revision:$next").putString(RETIRED + old, "")
        }

        // A failed disk commit can still have changed Android's in-memory preferences.
        fun rollback(editor: SharedPreferences.Editor) {
            editor.putString(key, before).remove(RETIRED + old)
        }

        fun saved() {
            HaPageStorage.forget(app, old)
            main.post {
                val target = browser?.takeIf { it.first === app }?.second ?: return@post
                // A host clear spans all contexts. Never replay it after a restart or with a
                // different home present, even if its configured address looks unrelated.
                val safe = hosts.takeIf {
                    it.isNotEmpty() && KioskPrefs(app).homesFile.all.all { home -> home.space.isEmpty() }
                }
                dispatch(file, old, target, safe.orEmpty())
            }
        }
    }

    private var browser: Pair<Context, (String, Set<String>) -> Unit>? = null

    /** Called once when Gecko starts, even when no page was open at sign-out. */
    fun attach(app: Context, clear: (String, Set<String>) -> Unit) {
        browser = app to clear
        main.post {
            for (file in files(app)) for (key in file.all.keys) {
                if (!key.startsWith(RETIRED)) continue
                val old = key.removePrefix(RETIRED)
                HaPageStorage.forget(app, old)
                dispatch(file, old, clear, emptySet())
            }
        }
    }

    // Gecko gives no acknowledgement. Dispatch once now and once more in a later process.
    private fun dispatch(file: SharedPreferences, old: String, clear: (String, Set<String>) -> Unit, hosts: Set<String>) {
        val key = RETIRED + old
        val sent = file.getString(key, null) ?: return
        if (sent == process) return
        if (runCatching { clear(old, hosts) }.isFailure) return
        val edit = file.edit()
        if (old.isNotEmpty() && sent.isEmpty()) edit.putString(key, process) else edit.remove(key)
        edit.apply()
    }
}
