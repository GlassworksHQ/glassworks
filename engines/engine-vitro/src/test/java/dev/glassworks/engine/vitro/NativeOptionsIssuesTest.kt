/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.NativeOptions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every fallback in `native-options.json` is tracked. A `gap` or a `why` sends a config to HA's frontend (or an
 * island) without a word to the user, so each one names its `"issue"`: the number of the issue that draws it
 * natively, or `"none"` when there's nothing to build (HA's own behaviour, a config HA rejects or misreads, or a
 * reason that only explains what the spec around it accepts). Before this, the fallbacks lived only in the file and
 * never reached the issue queue.
 */
class NativeOptionsIssuesTest {
    private fun walk(node: Any?, path: String, visit: (JSONObject, String) -> Unit) {
        when (node) {
            is JSONObject -> {
                visit(node, path)
                // Every key, so an option that happens to be named `issue` or `why` is checked too: the reasons
                // themselves are strings and numbers, which visit nothing.
                for (key in node.keys()) walk(node.opt(key), "$path.$key", visit)
            }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), "$path[$i]", visit)
        }
    }

    private fun problems(schema: JSONObject): List<String> {
        val problems = mutableListOf<String>()
        walk(schema, "", visit = { spec, path ->
            val reason = spec.opt("gap") as? String ?: spec.opt("why") as? String
            // In a `keys` map, `issue` can be an option's name: its spec is an object, not a tag.
            val issue = spec.opt("issue")?.takeUnless { it is JSONObject || it is JSONArray }
            val valid = issue == "none" || (issue is Int && issue > 0)
            when {
                reason != null && issue == null -> problems += "$path: a fallback reason with no \"issue\" (an issue number, or \"none\")"
                reason != null && !valid -> problems += "$path: \"issue\" is $issue, not an issue number or \"none\""
                reason == null && issue != null -> problems += "$path: an \"issue\" with no gap or why to track"
            }
        })
        return problems
    }

    @Test
    fun everyFallbackReasonNamesItsIssue() {
        val problems = problems(NativeOptions.schema)
        assertTrue("native-options.json:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun anUntrackedReasonFails() {
        val schema = JSONObject(
            """{"cards": {"a": {"values": [1], "why": "w"}, "b": {"gap": "g", "issue": 0},
               "c": {"values": [1], "issue": 12}, "d": {"gap": "g", "issue": 12}, "e": {"values": [1], "why": "w", "issue": "none"},
               "f": {"keys": {"issue": {"gap": "g"}, "why": {"values": [1]}}}}}""",
        )
        val found = problems(schema)
        assertTrue(found.toString(), found.size == 4)
        assertTrue(found.toString(), found.any { it.startsWith(".cards.a:") })
        assertTrue(found.toString(), found.any { it.startsWith(".cards.b:") })
        assertTrue(found.toString(), found.any { it.startsWith(".cards.c:") })
        assertTrue(found.toString(), found.any { it.startsWith(".cards.f.keys.issue:") })
    }
}
