/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.device.UrlPlayer
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantActionResult
import dev.glassworks.esphome.HomeAssistantStateId

// What the tests of a reply on a speaker share: time, Home Assistant, the panel's own player, and players as speakers.jinja lists them.

/** Its own time; what is due runs in [pass]. */
internal class FakeWork : ReplyWork {
    override var now = 1_000L
    private class Task(val at: Long, val order: Int, val block: () -> Unit)
    private val tasks = ArrayList<Task>()
    private var count = 0
    override fun post(block: () -> Unit) { after(0, block) }
    override fun after(ms: Long, block: () -> Unit): () -> Unit {
        if (closed) return {}
        val t = Task(now + ms, count++, block)
        tasks += t
        return { tasks -= t }
    }
    /** What blocks runs only when [run] lets it, as a slow download would. */
    var slow = false
    private val asides = ArrayList<() -> Unit>()
    override fun aside(block: () -> Unit) { if (slow) asides += block else post(block) }
    fun run() { asides.toList().also { asides.clear() }.forEach { it() }; pass() }
    private var closed = false
    override fun close(last: () -> Unit) { pass(); last(); tasks.clear(); closed = true }

    fun pass(ms: Long = 0) {
        val end = now + ms
        while (true) {
            val next = tasks.filter { it.at <= end }.minWithOrNull(compareBy({ it.at }, { it.order })) ?: break
            tasks -= next
            now = maxOf(now, next.at)
            next.block()
        }
        now = end
    }
}

internal class FakeLink : HomeAssistantLink {
    override var listener: HomeAssistantLink.Listener? = null
    var followed: Set<HomeAssistantStateId> = emptySet()
    val calls = ArrayList<HomeAssistantAction>()
    private val answers = ArrayList<(HomeAssistantActionResult) -> Unit>()
    var takes = true
    override fun follow(ids: Set<HomeAssistantStateId>) { followed = ids }
    override fun request(ids: List<HomeAssistantStateId>) = takes
    override fun call(action: HomeAssistantAction, onResult: (HomeAssistantActionResult) -> Unit): Boolean {
        if (takes) { calls += action; answers += onResult }
        return takes
    }
    fun answer(action: String, result: HomeAssistantActionResult) = answers[calls.indexOfLast { it.action == action }](result)
    fun count(action: String) = calls.count { it.action == action }
}

internal class FakePanel : UrlPlayer {
    val played = ArrayList<String>()
    var done: ((Boolean) -> Unit)? = null
    override fun play(urls: List<String>, onDone: (Boolean) -> Unit) { played += urls; done = onDone }
    override fun stop() { done?.also { done = null }?.invoke(false) }
}

internal fun players(vararg p: String) = HomeAssistantActionResult(true, "", """{"response": [${p.joinToString()}]}""")
/** ESPHome's own player of a panel. */
internal fun player(id: String, name: String = "Kitchen", mac: String = "02:00:00:00:00:02", area: String = "") =
    other(id, name, area = area, model = "Wall panel (Glassworks)", ids = listOf(mac), esphome = true)
/** Any other player, such as a Sonos. */
internal fun other(
    id: String, name: String = "Kitchen", area: String = "", model: String = "One", ids: List<String> = listOf("RINCON_1"),
    features: Long = PLAYS or ANNOUNCES, members: List<String> = emptyList(), esphome: Boolean = false, from: String = "",
) = """["$id", "$name", "$area", $esphome, "$model", [${ids.joinToString { "\"$it\"" }}], $features, [${members.joinToString { "\"$it\"" }}], "$from"]"""

internal const val PLAYS = 512L
internal const val ANNOUNCES = 1L shl 20
internal const val OWN = "media_player.own"
internal const val MUSIC_ID = "q83vEjRWeJASNFZ4kBI0VniQEjRWeJASNFZ4kBI0Vng"
internal const val KITCHEN = "media_player.kitchen"
internal const val BEDROOM = "media_player.bedroom"
internal const val URL = "https://ha.example/api/tts_proxy/abc.mp3"
internal const val QUESTION = "recorder.get_statistics"
internal const val PLAY = "media_player.play_media"
internal const val STOP = "media_player.media_stop"
