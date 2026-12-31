/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.esphome.HomeAssistantAction
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What a kind of speaker may do with the assistant's replies. Any player gets them; what differs is what happens after a question. */
internal enum class SpeakerCan {
    /** Every kind nobody has tested. The microphone never opens by itself after it: the panel waits for a tap or the wake word. */
    PLAY,

    /** The panel also listens by itself, once it knows the speaker is quiet ([SpeakerReply]). Only a tested kind ([TestedSpeakers]). */
    PLAY_AND_LISTEN,
}

/**
 * A media player as Home Assistant describes it. [plays]: it takes media at all. [own]: it is this panel's, so a reply sent there would
 * come back in the middle of its own run. [from] is the integration it comes from, if that makes a difference here. [members] are the players it stands for: a group's, or the one a universal player uses now.
 */
internal class Speaker(
    val entityId: String, val name: String, val area: String, val can: SpeakerCan, val plays: Boolean, val own: Boolean, val members: List<String>,
    val from: String = "",
)

/**
 * The speakers the panel may listen after by itself. A kind is added here only with its numbers in docs/research
 * (docs/research/replies-on-a-speaker.md). All others play the replies too, and never open the microphone.
 *
 * ESPHome's players are two kinds: Glassworks panels, which are known by the model their device gives, and all the others.
 */
internal object TestedSpeakers {
    /** What a `model` ends with for a Glassworks panel ([dev.glassworks.platform.AppBuild.product], as `PanelDevice` sends it). */
    private val PANEL = Regex("""\(Glassworks[^()]*\)$""")

    /** It never shows when an announcement is over: its answer comes first, and its state doesn't change (Home Assistant 2026.12.4). */
    const val SONOS = "sonos"

    /** It plays a chime of 2 s before an announcement, unless it's told not to (Music Assistant 2.11.3). */
    const val MUSIC_ASSISTANT = "music_assistant"

    /** `MediaPlayerEntityFeature.PLAY_MEDIA`. */
    const val PLAYS = 1L shl 9

    /**
     * The question that lists Home Assistant's media players. The panel can't read Home Assistant's registries over ESPHome, but an action's
     * response goes through a template of the device's own (`speakers.jinja`). The action is one that only reads, for a statistic that doesn't exist.
     * Any answer also says that Home Assistant lets this panel run actions.
     */
    val question by lazy {
        val template = checkNotNull(TestedSpeakers::class.java.getResource("/dev/glassworks/assist/speakers.jinja")).readText()
        HomeAssistantAction(
            "recorder.get_statistics",
            mapOf("start_time" to "2020-01-01T00:00:00", "end_time" to "2020-01-02T00:00:00", "statistic_ids" to "glassworks:none", "period" to "month", "types" to "mean"),
            template,
        )
    }

    /**
     * The answer's players, or null if it isn't one. [own] are the names this panel goes by there: its MAC, and its IDs in Music
     * Assistant. Another panel's player in Music Assistant has the same model, so only ESPHome's own player is a tested one.
     */
    fun parse(response: String, own: Set<String>): List<Speaker>? = try {
        val mine = own.map(::bare).filter { it.length >= SHORTEST_ID }
        val list = JSONObject(response).getJSONArray("response")
        (0 until list.length()).mapNotNull { i ->
            val p = list.optJSONArray(i) ?: return@mapNotNull null
            Speaker(
                p.getString(0), p.getString(1), p.getString(2),
                can = if (p.getBoolean(3) && PANEL.containsMatchIn(p.getString(4))) SpeakerCan.PLAY_AND_LISTEN else SpeakerCan.PLAY,
                plays = p.getLong(6) and PLAYS != 0L,
                own = strings(p.getJSONArray(5)).any { id -> bare(id).let { b -> mine.any { it in b } } },
                members = strings(p.getJSONArray(7)),
                from = p.optString(8),
            )
        }
    } catch (_: JSONException) {
        null
    }

    /** Whether a reply on [speaker] would come back to this panel: it is this panel's player, or has it among its members at any depth. */
    fun comesBack(speaker: Speaker, list: List<Speaker>): Boolean {
        val byId = list.associateBy { it.entityId }
        val seen = HashSet<String>()
        fun reaches(s: Speaker): Boolean = s.own || s.members.any { seen.add(it) && byId[it]?.let(::reaches) == true }
        return reaches(speaker)
    }

    /** Each one's name, by name. Two that share a name also say their area, or their entity ID where that doesn't tell them apart. */
    fun named(speakers: List<Speaker>): List<Pair<String, String>> {
        val alike = speakers.groupBy { it.name.lowercase() }
        val order = java.text.Collator.getInstance()
        return speakers.map { s ->
            val others = alike.getValue(s.name.lowercase())
            s.entityId to when {
                others.size == 1 -> s.name
                s.area.isNotEmpty() && others.count { it.area.equals(s.area, ignoreCase = true) } == 1 -> "${s.name} (${s.area})"
                else -> "${s.name} (${s.entityId})"
            }
        }.sortedWith(compareBy<Pair<String, String>, String>(order) { it.second }.thenBy { it.first })
    }

    private fun strings(a: JSONArray) = (0 until a.length()).map { a.optString(it) }

    /** Letters and digits: Music Assistant writes a MAC into its IDs in more than one way. */
    private fun bare(id: String) = id.filter(Char::isLetterOrDigit).lowercase()

    /** A MAC's length. Anything shorter could be part of somebody else's ID. */
    private const val SHORTEST_ID = 12
}
