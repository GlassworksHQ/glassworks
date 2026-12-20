/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.glassworks.glassworks
import dev.glassworks.shard.format.ShardRefusal
import java.io.File

/**
 * A way to install, turn on, turn off and remove shards on a **debug build** from adb (#940), for an author's quick
 * loop (docs/shards-authoring.md, "Try it without Manage"). Owners use the Shards pages on Manage and the panel. It lives in the core's debug source set, so a release build has neither this
 * class nor its manifest entry (ShardDebugHookTest). Only `adb shell` can send to it: its receiver needs the DUMP
 * permission, which apps don't get.
 *
 * ```
 * adb push hello-1.0.0.gwp /data/local/tmp/
 * adb shell run-as <package> sh -c 'mkdir -p files/shard-drop && cp /data/local/tmp/hello-1.0.0.gwp files/shard-drop/'
 * adb shell am broadcast -n <package>/dev.glassworks.shards.ShardDebugReceiver -a dev.glassworks.debug.SHARD \
 *     --es op install --es file hello-1.0.0.gwp
 * adb shell am broadcast -n <package>/dev.glassworks.shards.ShardDebugReceiver -a dev.glassworks.debug.SHARD \
 *     --es op enable --es id hello            # also: disable, remove, list
 * ```
 *
 * `install` reads `files/shard-drop/<file>` and installs it as the store does (verified, off). A change takes effect
 * at the panel's next start (`adb shell am force-stop <package>`, then open it). Each result is logged under
 * `Glassworks.ShardDebug` and returned as the broadcast's result data.
 */
class ShardDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val result = goAsync()
        Thread({
            val said = try {
                run(context.applicationContext, intent)
            } catch (e: ShardRefusal) {
                logResult("refused (${e.kind}): ${e.message}")
            } catch (e: java.io.IOException) {
                logResult("failed: ${e.message}")
            }
            result.resultData = said
            result.finish()
        }, "gw-shard-debug").start()
    }

    private fun run(app: Context, intent: Intent): String {
        val store = ShardHost(app, app.glassworks.build).store
        val id = intent.getStringExtra("id").orEmpty()
        return when (intent.getStringExtra("op")) {
            "install" -> {
                val name = intent.getStringExtra("file").orEmpty()
                val file = File(File(app.filesDir, DROP), name)
                if (name.isEmpty() || name.contains('/') || !file.isFile) return logResult("no file ${file.path}")
                val installed = file.inputStream().use { store.install(it) }
                logResult("installed ${installed.manifest.id} ${installed.manifest.version}, off, key ${installed.publisher.fingerprint}")
            }
            "enable" -> { store.setEnabled(id, true); logResult("$id on from the next start") }
            "disable" -> { store.setEnabled(id, false); logResult("$id off from the next start") }
            "remove" -> logResult(if (store.remove(id)) "$id removed" else "$id not all removed: the next start tries again")
            "list" -> logResult(store.ids().joinToString(prefix = "installed: ") { i ->
                store.installed(i)?.let { "${it.manifest.id} ${it.manifest.version} ${if (it.enabled) "on" else "off"}" } ?: "$i broken"
            })
            else -> logResult("op is install, enable, disable, remove or list")
        }
    }

    /** Logs [said] under [TAG] and returns it, as the broadcast's result: what adb sees. Debug builds only, never UI. */
    private fun logResult(said: String): String {
        Log.i(TAG, said)
        return said
    }

    companion object {
        /** The broadcast's action. */
        const val ACTION = "dev.glassworks.debug.SHARD"

        /** Where `install` reads a package from, in the app's files. */
        const val DROP = "shard-drop"

        private const val TAG = "Glassworks.ShardDebug"
    }
}
