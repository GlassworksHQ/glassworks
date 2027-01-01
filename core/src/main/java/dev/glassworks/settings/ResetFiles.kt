/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.util.AtomicFile
import java.io.File

/**
 * What a person's use of the panel leaves outside the settings files, for the factory reset to take along
 * ([S1Settings.clearSettings]). Who writes one of these asks here where it is, so the two can't drift apart.
 */
object ResetFiles {
    const val POCKET_UPDATE = "pocket_update"

    /** Where the timers are on the screen. */
    const val TIMERS = "timers"

    /** The voice timers that run or are paused, with their names. */
    fun timers(context: Context) = File(context.noBackupFilesDir, "assist-timers")

    /** Their own sounds for the wake word and timers. */
    fun sounds(context: Context) = File(context.filesDir, "sounds")

    /** What the assistant said, until it's played. */
    fun replies(context: Context) = File(context.cacheDir, "assist-replies")

    /** The wake words they added, in the voice engine's [models] folder. */
    fun customWords(models: File) = File(models, "custom")

    /** The page Glassworks Pocket goes on at after an update. */
    fun pocketPage(context: Context) = File(context.filesDir, "pocket-update-page.json")

    /** Until the process ends: the app still runs for a moment after a reset, and mustn't write its timers again. Public for tests. */
    @Volatile var closed = false

    /** Runs [block], which writes [timers], unless the panel was reset. */
    @Synchronized fun write(block: () -> Unit) { if (!closed) block() }

    /** Deletes them. False when one stayed. */
    @Synchronized internal fun clear(context: Context): Boolean {
        closed = true
        val app = context.applicationContext
        val timers = timers(app)
        AtomicFile(timers).delete()
        val models = listOfNotNull(app.getExternalFilesDir("models"), File(app.filesDir, "models"))
        val gone = (models.map(::customWords) + sounds(app) + replies(app) + pocketPage(app)).map { !it.exists() || it.deleteRecursively() }
        val prefs = listOf(TIMERS, POCKET_UPDATE).map { app.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        return !timers.exists() && gone.all { it } && prefs.all { it }
    }
}
