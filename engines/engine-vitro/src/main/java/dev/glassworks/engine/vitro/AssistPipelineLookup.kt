/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * HA owns the satellite's pipeline selection. Read it only for an explicit pipeline action, like
 * ha-config-voice-assistants-assist-devices.ts. The select can report a name (voice-assistant-setup-
 * step-success.ts), an ID or "preferred". If there is no unambiguous match, let HA open the dialog.
 */
internal class AssistPipelineLookup(private val host: PageHost, private val store: EntityStore) {
    private val main = Handler(Looper.getMainLooper())
    private var complete: ((Boolean) -> Unit)? = null
    private val timeout = Runnable { finish(false) }

    fun matches(client: HaDashboardClient, requested: String, done: (Boolean) -> Unit) {
        complete = done
        // This is only an optimization. A missed socket reply must not strand a shortcut.
        main.postDelayed(timeout, 3000L)
        val reads = listOf("config/device_registry/list", "assist_pipeline/device/list", "assist_pipeline/pipeline/list")
        val replies = mutableMapOf<String, Any>()
        for (type in reads) {
            client.callWs(JSONObject().put("type", type)) { ok, result, _ ->
                main.post {
                    if (complete == null) return@post
                    if (!ok || result == null) return@post finish(false)
                    replies[type] = result
                    if (replies.size == reads.size) {
                        finish(matches(requested, replies[reads[0]] as? JSONArray, replies[reads[1]] as? JSONArray,
                            replies[reads[2]] as? JSONObject))
                    }
                }
            }
        }
    }

    private fun matches(requested: String, devices: JSONArray?, satellites: JSONArray?, config: JSONObject?): Boolean {
        val id = devices.objects().singleOrNull(host::isAssistDevice)?.optString("id")?.takeIf { it.isNotBlank() } ?: return false
        val entity = satellites.objects().singleOrNull { it.optString("device_id") == id }?.optString("pipeline_entity")
            ?: return false
        val selected = store[entity]?.state ?: return false
        val preferred = config?.optString("preferred_pipeline").orEmpty()
        val wanted = if (requested == "preferred") preferred else requested
        if (wanted.isBlank() || wanted == "null" || selected in listOf("unknown", "unavailable")) return false
        if (selected == "preferred") return wanted == preferred
        val choice = config?.optJSONArray("pipelines").objects().singleOrNull {
            it.optString("id") == selected || it.optString("name") == selected
        }
        return choice?.optString("id") == wanted
    }

    private fun JSONArray?.objects() = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun finish(result: Boolean) {
        val callback = complete
        cancel()
        callback?.invoke(result)
    }

    fun cancel() {
        main.removeCallbacks(timeout)
        complete = null
    }
}
