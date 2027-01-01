/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** The least a space can be: it runs the script it's given, and says what it threw. */
internal val TEST_SPACE = """
    (function (host) {
      'use strict';
      const made = new Map();
      return {
        run(reader, script) {
          if (!made.has(script)) made.set(script, host.script('states', 'hass', "'use strict';" + script));
          try {
            const v = made.get(script)(host.states, host.guard('hass'));
            return typeof v === 'object' ? JSON.stringify(v) : String(v);
          } catch (e) {
            if (host.shared(e)) host.leave('shared');
            return 'threw ' + e.name;
          }
        },
      };
    })
""".toByteArray()

internal fun args(script: String) = JSONArray().put(script).toString().let { it.substring(1, it.length - 1) }.toByteArray()

private val WITHHELD = JSONObject().put("state", JSONArray().put("context")).put("attributes", JSONArray())

/** A home of made-up states. */
internal class TestHome(states: Map<String, String>) : ScriptHome {
    val states: MutableMap<String, String> = java.util.Collections.synchronizedMap(LinkedHashMap(states))
    val asked: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun state(id: String): ByteArray? {
        asked += id
        return states[id]?.let { JSONObject().put("entity_id", id).put("state", it).put("attributes", JSONObject().put("name", "Lämp 💡")).put("withheld", WITHHELD).toString().toByteArray() }
    }

    override fun ids(): List<String> = synchronized(states) { states.keys.toList() }
}
