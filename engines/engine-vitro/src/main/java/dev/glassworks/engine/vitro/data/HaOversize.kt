/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.sendspin.WsClient
import org.json.JSONObject

/**
 * A message from Home Assistant over the dashboard socket's limit ([MAX_MESSAGE]): what it becomes instead of a dropped
 * connection.
 *
 * Home Assistant's frontend reads every message whole, in a browser. Here a message is held, parsed and turned into
 * states on a panel with a small Java heap (the lululemon Mirror's app has about 16 MB of it in use), so one message may
 * take at most 4 MiB. The answer that outgrows it on a large home is `subscribe_entities` for every entity: one
 * snapshot of every state, at about 0.15 to 0.45 KB an entity, so from roughly 9,000 entities, or fewer with heavy
 * attributes. Dropping the connection for it made the client reconnect and ask again, forever.
 *
 * So the socket reads past such a message, up to [MAX_SKIP], without holding it, and the connection carries on, keeping
 * its first and last bytes. Home Assistant writes a result, and a `subscribe_entities` snapshot, with its `id` and `type`
 * first (`{"id":12,"type":"event",...}`), and a live event (a state diff, a bus event) with its `type` first and its `id`
 * last (`{"type":"event","event":{...},"id":12}`). Either way they say whose it was, and it is handed on as a stand-in
 * ([standIn]):
 *
 * - a `result`: a failed one, with the error code [CODE], so the request fails as on any error from Home Assistant;
 * - an `event`: one holding only [EVENT_KEY] and the message's size, which [isStandIn] tells apart. An entity
 *   subscription ([HaEntitySync]) gives up on what it asked for, asks for it in smaller parts, or, for a live event,
 *   asks for it again.
 *
 * A message whose first bytes don't say ends the connection, as before.
 */
internal object HaOversize {
    /** The longest message the dashboard socket holds: 4 MiB, as before the stand-ins. */
    const val MAX_MESSAGE = 4L * 1024 * 1024

    /** The longest message it reads past and carries on: a snapshot of several hundred thousand entities. */
    const val MAX_SKIP = 256L * 1024 * 1024

    /** The error code of a stand-in `result`. Home Assistant has no such code. */
    const val CODE = "message_too_large"

    /** The one key of a stand-in event: the message's size in bytes. Home Assistant sends no such key. */
    const val EVENT_KEY = "vitro_message_too_large"

    private val HEAD = Regex("""^\s*\{\s*"id"\s*:\s*(\d+)\s*,\s*"type"\s*:\s*"(result|event)"""")

    /** A live event: `type` first, its `id` the last key ([TAIL_ID]). */
    private val TYPE_FIRST_EVENT = Regex("""^\s*\{\s*"type"\s*:\s*"event"\s*,""")
    private val TAIL_ID = Regex(""",\s*"id"\s*:\s*(\d+)\s*\}\s*$""")

    /** The socket's limits on [ws]: [MAX_MESSAGE], and reading past a longer message up to [MAX_SKIP]. */
    fun limit(ws: WsClient): WsClient = ws.apply {
        maxMessageBytes = MAX_MESSAGE
        skipOversizeUpTo = MAX_SKIP
    }

    /** The message to hand on in place of [e]'s, or null when the connection can't carry on (as before: it drops). */
    fun standIn(e: WsClient.MessageTooLargeException): String? {
        if (!e.resumable) return null
        val head = String(e.prefix, Charsets.UTF_8)
        val m = HEAD.find(head)
        val (id, type) = when {
            m != null -> (m.groupValues[1].toIntOrNull() ?: return null) to m.groupValues[2]
            TYPE_FIRST_EVENT.containsMatchIn(head) ->
                (TAIL_ID.find(String(e.suffix, Charsets.UTF_8))?.groupValues?.get(1)?.toIntOrNull() ?: return null) to "event"
            else -> return null
        }
        val out = JSONObject().put("id", id).put("type", type)
        if (type == "event") return out.put("event", JSONObject().put(EVENT_KEY, e.size)).toString()
        val message = "Home Assistant's answer is ${e.size / 1024} KB, over the ${e.limit / 1024} KB this panel takes in one message"
        return out.put("success", false).put("error", JSONObject().put("code", CODE).put("message", message)).toString()
    }

    /** True when [event] is a stand-in for an event over the limit. */
    fun isStandIn(event: JSONObject): Boolean = event.length() == 1 && event.has(EVENT_KEY)
}
