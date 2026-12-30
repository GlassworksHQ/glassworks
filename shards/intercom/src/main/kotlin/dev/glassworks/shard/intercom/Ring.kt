/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.SharedPreferences
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Words

/** What a [Ringer] plays, and how loud. */
interface RingSound {
    /** The sound the owner chose, a file's path or a `content:` URI; null for the panel's own ringtone. */
    val chosen: String?

    /** The ring starts, or its volume changed while it rings: Android's ring stream is ready, and this is the gain, 0 to 1. */
    fun begin(): Float

    /** The ring stopped: Android's ring stream goes back to what it was. */
    fun end()
}

/**
 * The ringtone and the ring's volume, from the settings: one of the panel's ringtones or a sound of the owner's
 * ([OwnSound]), at its own level, whatever the panel's master volume is.
 *
 * Android rings on a stream of its own, which nothing in Glassworks moves and which stops well short of full on some
 * panels. So once the owner sets a level, that stream goes to full while it rings ([raised], and back after) and the level
 * is the playback gain, as a call's is ([CallVolume]). Until then the ring is as loud as Android has it, and the setting
 * shows that. Android's Do not disturb refuses the raise, or mutes the ring, either way.
 */
class RingSettings(
    private val prefs: SharedPreferences,
    private val words: () -> Words,
    private val stream: CallStream.Stream,
    private val raised: CallStream,
    val own: OwnSound,
    /** Reads the panel's ringtones: a query, off the main thread. */
    private val readTones: () -> List<Tone>,
) : RingSound {
    /** One of the panel's ringtones. Its title is what's saved: Android can number its sounds anew. */
    class Tone(val title: String, val uri: String)

    @Volatile private var tones: List<Tone> = emptyList()

    /** Reads the panel's ringtones, for [settings] and [chosen]. Blocks. */
    fun load() {
        tones = readTones().filter { it.title.isNotBlank() }.distinctBy { it.title }.sortedBy { it.title.lowercase() }
    }

    /** The level the owner set, 0 to 1, or null until they do. */
    private val level: Float? get() = if (prefs.contains(VOLUME)) (prefs.getFloat(VOLUME, FULL) / FULL).coerceIn(0f, 1f) else null

    private val choice: String get() = prefs.getString(TONE, PANEL) ?: PANEL

    override val chosen: String?
        get() = when (val c = choice) {
            PANEL -> null
            OWN -> own.file?.path
            else -> tones.firstOrNull { TITLE + it.title == c }?.uri
        }

    override fun begin(): Float {
        val l = level ?: return 1f
        // Nothing to hear at 0, so the stream stays: at 0 Android can take a change for a change of Do not disturb.
        if (l > 0f) raised.raise()
        return CallVolume.gain(l)
    }

    override fun end() = raised.restore()

    /** Android's own ring level, in the setting's steps. */
    private fun androidPercent(): Float {
        val max = stream.max
        if (max <= 0) return FULL
        return (Math.round(stream.index * FULL / max / STEP) * STEP).coerceIn(0f, FULL)
    }

    fun settings(): List<Setting> {
        val w = words()
        val now = choice
        val titles = tones.map { it.title }.toMutableList()
        // A ringtone chosen before isn't in the list while it's still being read, or once a system update dropped it.
        if (now.startsWith(TITLE) && titles.none { TITLE + it == now }) titles += now.removePrefix(TITLE)
        val options = listOf(Setting.Option(PANEL, w("intercom.ringtone.panel")), Setting.Option(OWN, w("intercom.ringtone.own"))) +
            titles.map { Setting.Option(TITLE + it, it.replace('_', ' ')) }
        return listOf(
            Setting.Note(w("intercom.ring.note")),
            Setting.Number(VOLUME, w("intercom.ring.volume"), "", 0f, FULL, STEP, "%", androidPercent(), SettingEntity.DISABLED_BY_DEFAULT),
            Setting.Choice(TONE, w("intercom.ringtone.title"), "", options, PANEL, SettingEntity.NONE),
            Setting.ShownWhen(TONE, listOf(OWN), listOf(
                Setting.Text(OwnSound.ADDRESS, w("intercom.ringtone.address"), w("intercom.ringtone.address_detail"), "", SettingEntity.NONE),
                Setting.Note(own.line(w)),
            )),
            Setting.Button(TRY, w("intercom.ring.try"), w("intercom.ring.try_detail"), w("intercom.ring.play")),
        )
    }

    companion object {
        const val VOLUME = "ring_volume"
        const val TONE = "ringtone"
        const val TRY = "ring_try"
        /** [TONE]'s values: the panel's own, the owner's, or [TITLE] and one of the panel's by its title. */
        const val PANEL = "panel"
        const val OWN = "own"
        const val TITLE = "title:"
        private const val FULL = 100f
        private const val STEP = 5f
    }
}
