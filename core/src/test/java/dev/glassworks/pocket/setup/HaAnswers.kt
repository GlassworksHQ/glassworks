/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import dev.glassworks.auth.HaSocket
import org.json.JSONObject

/** One connection to a made-up Home Assistant: answers each request by its type, as Home Assistant does. What isn't in [answers] is refused. */
internal class HaAnswers(private val answers: Map<String, Any?>, private val auth: String = "auth_ok") : HaSocket {
    val asked = ArrayList<JSONObject>()
    private val out = ArrayDeque(listOf("""{"type":"auth_required"}"""))
    var closed = false

    override fun send(text: String) {
        val m = JSONObject(text)
        if (m.optString("type") == "auth") { out += """{"type":"$auth"}"""; return }
        asked += m
        val key = listOfNotNull(m.optString("type"), (m.opt("key") ?: m.opt("url_path"))?.takeIf { it != JSONObject.NULL }).joinToString(" ")
        out += """{"id":7000,"type":"event","event":{}}""" // something else in between
        val a = answers[key]
        out += JSONObject().put("id", m.getInt("id")).put("type", "result").put("success", a != null).put("result", a ?: JSONObject.NULL).toString()
    }

    override fun receive(): String? = out.removeFirstOrNull()
    override fun close() { closed = true }
}
