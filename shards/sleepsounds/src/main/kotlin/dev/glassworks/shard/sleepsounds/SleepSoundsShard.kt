/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.sleepsounds

import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.NumberEntity
import dev.glassworks.esphome.SelectEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.shard.Claim
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.ShardStatus

/**
 * Noise, rain and waves to fall asleep to, made on the panel: nothing to download and no network. Home Assistant gets a
 * switch, the sound, how loud, and for how long. When something else needs the speaker, it goes quiet and comes back.
 *
 * Everything it changes is under [lock], because Home Assistant's commands, the player's end and the panel's events each
 * come on a thread of their own.
 */
class SleepSoundsShard internal constructor(private val open: (Int) -> Speaker) : Shard {
    constructor() : this(::MediaSpeaker)

    private val lock = Any()
    private lateinit var shard: ShardContext
    private lateinit var entities: List<ApiEntity>

    /** The one that's playing, or null: nothing is on, or it waits for the speaker. */
    private var player: Player? = null

    /** Every player that hasn't ended, the ones fading out too. The speaker is let go with the last. */
    private val live = HashSet<Player>()

    /** The owner wants it on. */
    private var on = false

    /** Something else holds the speaker, a call or a conversation. The claim is given all the same, so this is what says no. */
    private var busy = false
    @Volatile private var gain = 1f

    override fun start(context: ShardContext) {
        shard = context
        entities = listOf(
            SwitchEntity(context.objectId("playing"), name = "Sleep sounds", icon = "mdi:weather-night", get = { synchronized(lock) { on } }, set = ::turn),
            SelectEntity(
                context.objectId("sound"), name = "Sleep sound", icon = "mdi:waveform", options = OPTIONS.map { it.name },
                get = { OPTIONS.firstOrNull { it.sound == sound() }?.name },
                set = { name -> OPTIONS.firstOrNull { it.name == name }?.let { change(SOUND, it.sound) } },
            ),
            NumberEntity(
                context.objectId("level"), name = "Sleep sound level", icon = "mdi:volume-medium", category = EntityCategory.NONE, min = 0f, max = 100f, step = 5f, unit = "%",
                get = { level() }, set = { v -> shard.prefs.edit().putFloat(LEVEL, v).apply(); shard.publishStates() },
            ),
            NumberEntity(
                context.objectId("minutes"), name = "Sleep sound time", icon = "mdi:timer-outline", category = EntityCategory.NONE, min = 0f, max = 480f, step = 15f, unit = "min",
                get = { minutes().toFloat() }, set = { v -> shard.prefs.edit().putInt(MINUTES, v.toInt()).apply(); restart() },
            ),
        )
    }

    override fun stop() {
        val all = synchronized(lock) {
            on = false
            silence()
            live.toList()
        }
        for (p in all) p.end(STOP_MS)
        shard.speaker.release()
    }

    override fun entities(): List<ApiEntity> = entities

    override fun onEvent(event: ShardEvent) {
        when (event) {
            is ShardEvent.VolumeGain -> gain = event.gain
            is ShardEvent.ClaimHeld -> if (event.claim == Claim.Kind.SPEAKER) synchronized(lock) {
                if (busy != event.held) {
                    busy = event.held
                    if (on) { silence(); begin() }
                }
            }
            else -> {}
        }
    }

    private fun sound() = shard.prefs.getString(SOUND, null) ?: "pink"
    private fun level() = shard.prefs.getFloat(LEVEL, 40f)
    private fun minutes() = shard.prefs.getInt(MINUTES, 60)

    private fun turn(to: Boolean) {
        synchronized(lock) {
            if (to == on) return
            on = to
            if (to) begin() else silence()
        }
        shard.publishStates()
    }

    private fun change(key: String, value: String) {
        shard.prefs.edit().putString(key, value).apply()
        restart()
    }

    /** Plays again with what was just chosen, if it's playing. */
    private fun restart() {
        synchronized(lock) { if (on) { silence(); begin() } }
        shard.publishStates()
    }

    /** Under [lock]: takes the speaker and plays, or waits for whoever has it. */
    private fun begin() {
        if (busy || !shard.speaker.take()) {
            shard.status.show(shard.words("sleep.status.waiting"), ShardStatus.State.WORKING)
            return
        }
        lateinit var mine: Player
        mine = Player(Sound.of(sound(), Player.RATE), minutes() * 60, { level() / 100f * gain }, open) { end -> finished(mine, end) }
        player = mine
        live += mine
        mine.start()
        shard.status.show(shard.words("sleep.status.playing", "sound" to shard.words("sleep.sound.${sound()}")), ShardStatus.State.OK)
    }

    /** Under [lock]: has the player fade out. The speaker goes with the last one, once it's silent. */
    private fun silence() {
        player?.stop()
        player = null
        shard.status.clear()
    }

    /** [who] fell silent, on its own thread: at the end of its time, when it was stopped, or because Android took its sound away. */
    private fun finished(who: Player, end: Player.End) {
        synchronized(lock) {
            live -= who
            if (live.isEmpty()) shard.speaker.release()
            // It was told to stop: what's on, and what the status says, is about what came after it.
            if (player !== who) return
            player = null
            on = false
            if (end == Player.End.TIME) shard.status.clear() else shard.status.show(shard.words("sleep.status.failed"), ShardStatus.State.PROBLEM)
        }
        shard.publishStates()
    }

    private companion object {
        const val SOUND = "sound"
        const val LEVEL = "level"
        const val MINUTES = "minutes"
        const val STOP_MS = 2_000L

        /** What Home Assistant has for each [sound]. English whatever the panel's language, as the entities' names: automations go by them. */
        class Option(val name: String, val sound: String)
        val OPTIONS = listOf(
            Option(name = "White noise", "white"),
            Option(name = "Pink noise", "pink"),
            Option(name = "Brown noise", "brown"),
            Option(name = "Rain", "rain"),
            Option(name = "Waves", "waves"),
        )
    }
}
