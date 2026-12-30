/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.esphome.HomeAssistantAction
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What a kind of speaker may do with the assistant's replies, once somebody has tested one (docs/research/replies-on-a-speaker.md). */
internal enum class SpeakerCan {
    /** It gets the reply. After a question the panel waits for a tap. */
    PLAY,

    /** The panel also listens by itself, once it knows the speaker is quiet ([SpeakerReply]). */
    PLAY_AND_LISTEN,
}

/**
 * A media player as Home Assistant describes it. [can] is null for a kind nobody has tested. [own]: it is this panel's, so a reply
 * sent there would come back in the middle of its own run.
 */
internal class Speaker(val entityId: String, val name: String, val can: SpeakerCan?, val own: Boolean)

/**
 * The speakers that may get replies. A kind is added here only with its numbers in docs/research. Every other one gets none.
 *
 * ESPHome's players are two kinds: Glassworks panels, which are known by the model their device gives, and all the others.
 */
internal object TestedSpeakers {
    /** Another Glassworks panel. */
    private val GLASSWORKS: SpeakerCan? = SpeakerCan.PLAY_AND_LISTEN

    /** Whether any kind is in: without one there is nothing to choose. */
    val any: Boolean get() = GLASSWORKS != null

    /** What a `model` ends with for a Glassworks panel ([dev.glassworks.platform.AppBuild.product], as `PanelDevice` sends it). */
    private val PANEL = Regex("""\(Glassworks[^()]*\)$""")

    /**
     * The question that lists ESPHome's media players. The panel can't read Home Assistant's registries over ESPHome, but an action's
     * response goes through a template of the device's own. The action is one that only reads, for a statistic that doesn't exist.
     * Any answer also says that Home Assistant lets this panel run actions.
     */
    val question = HomeAssistantAction(
        "recorder.get_statistics",
        mapOf("start_time" to "2020-01-01 00:00:00", "end_time" to "2020-01-02 00:00:00", "statistic_ids" to "glassworks:none", "period" to "month", "types" to "mean"),
        "{% set ns = namespace(found=[]) %}" +
            "{% for e in integration_entities('esphome') if e.startswith('media_player.') and states[e] %}" +
            "{% set ns.found = ns.found + [[e, states[e].name, device_attr(e, 'model') or '', device_attr(e, 'connections') | map('last') | list]] %}" +
            "{% endfor %}{{ ns.found }}",
    )

    /** The answer's players, or none if it isn't one. [ownMac] is this panel's. */
    fun parse(response: String, ownMac: String): List<Speaker> = try {
        val list = JSONObject(response).optJSONArray("response") ?: JSONArray()
        (0 until list.length()).mapNotNull { i ->
            val p = list.optJSONArray(i) ?: return@mapNotNull null
            val macs = p.optJSONArray(3) ?: JSONArray()
            Speaker(
                p.getString(0), p.getString(1),
                can = GLASSWORKS.takeIf { PANEL.containsMatchIn(p.getString(2)) },
                own = (0 until macs.length()).any { bare(macs.optString(it)) == bare(ownMac) },
            )
        }
    } catch (_: JSONException) {
        emptyList()
    }

    private fun bare(mac: String) = mac.filter(Char::isLetterOrDigit).lowercase()
}
