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
 * shows that. While Android is silenced (its silent or vibrate mode, or Do not disturb) the stream stays, and so does the
 * silence.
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
            // Not read yet, or that failed: read now. Called as a call rings, off the main thread.
            else -> uri(c) ?: load().let { uri(c) }
        }

    private fun uri(choice: String) = tones.firstOrNull { TITLE + it.title == choice }?.uri

    override fun begin(): Float {
        val l = level ?: return 1f
        // Nothing to hear at 0, and an Android ring at 0 is somebody's silence: the stream stays.
        if (l > 0f && stream.index > 0) raised.raise()
        return CallVolume.gain(l)
    }

    override fun end() = raised.restore()

    /**
     * Android's own ring level, in the setting's steps: the setting's default. Read once, as the shard starts: a default
     * that moved would change the setting's entity, and a changed entity makes Home Assistant connect again.
     */
    private val androidPercent: Float = stream.max.let { max ->
        if (max <= 0) FULL else (Math.round(raised.own * FULL / max / STEP) * STEP).coerceIn(0f, FULL)
    }

    /** [trying]: the ring plays now, for the owner to hear, and the button stops it. */
    fun settings(trying: Boolean = false): List<Setting> {
        val w = words()
        val now = choice
        val titles = tones.map { it.title }.toMutableList()
        // A ringtone chosen before isn't in the list while it's still being read, or once a system update dropped it.
        if (now.startsWith(TITLE) && titles.none { TITLE + it == now }) titles += now.removePrefix(TITLE)
        val options = listOf(Setting.Option(PANEL, w("intercom.ringtone.panel")), Setting.Option(OWN, w("intercom.ringtone.own"))) +
            titles.map { Setting.Option(TITLE + it, it.replace('_', ' ')) }
        return listOf(
            Setting.Note(w("intercom.ring.note")),
            Setting.Number(VOLUME, w("intercom.ring.volume"), "", 0f, FULL, STEP, "%", androidPercent, SettingEntity.DISABLED_BY_DEFAULT),
            Setting.Choice(TONE, w("intercom.ringtone.title"), "", options, PANEL, SettingEntity.NONE),
            Setting.ShownWhen(TONE, listOf(OWN), listOf(
                Setting.Text(OwnSound.ADDRESS, w("intercom.ringtone.address"), w("intercom.ringtone.address_detail"), "", SettingEntity.NONE),
                Setting.Note(own.line(w)),
            )),
            Setting.Button(TRY, w("intercom.ring.try"), w("intercom.ring.try_detail"), w(if (trying) "intercom.ring.stop" else "intercom.ring.play")),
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
