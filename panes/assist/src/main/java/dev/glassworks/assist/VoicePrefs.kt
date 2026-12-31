/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.voice.CustomWord
import dev.glassworks.voice.CustomWords
import dev.glassworks.voice.WakeWord
import dev.glassworks.voice.WakeWords
import android.content.SharedPreferences

/**
 * The voice assistant's settings, in the file `PaneContext.prefs("assist")` gives it (`kiosk.xml` on
 * the S1, where they were before panes).
 */
class VoicePrefs(private val sp: SharedPreferences) {

    /** Voice on or off ([AssistDefinition.switch] writes it). */
    val enabled: Boolean get() = sp.getBoolean(KEY_ENABLED, true)

    /**
     * The openWakeWord model file the S1 app 0.4 and earlier saved, e.g. `hey_jarvis_v0.1.tflite`.
     * Only read, to migrate it to [wakeWord]; never written now, so a downgrade keeps its word.
     */
    val legacyWakeModel: String
        get() = sp.getString(KEY_WAKE_MODEL, "hey_jarvis_v0.1.tflite") ?: ""

    /**
     * The wake word id Home Assistant picked ([WakeWords]); "" = no wake word. Until the first pick
     * it is [legacyWakeModel] migrated ([WakeWords.migrate]). Picking another word drops the
     * threshold set for the old one ([wakeCutoff]).
     */
    var wakeWord: String
        get() = sp.getString(KEY_WAKE_WORD, null) ?: WakeWords.migrate(legacyWakeModel)
        set(v) = setWakeWords(v, secondWakeWord)

    /**
     * The id of the second word, with an assistant of its own (#5422); "" = none, as on every panel until somebody picks
     * one in Home Assistant. It uses its model's own threshold.
     */
    val secondWakeWord: String get() = wakeWordPlaces[1].takeIf { it != wakeWord }.orEmpty()

    /**
     * Both as the engine gave them ([setWakeWords]), for the engine and nobody else: the same id twice is one word, and Home
     * Assistant has it in both of its selects or in one the panel can't tell.
     */
    val wakeWordPlaces: List<String> get() = listOf(wakeWord, sp.getString(KEY_WAKE_WORD_2, null).orEmpty())

    /** Both words in one edit, so nobody reads one of them beside the other's old value. */
    fun setWakeWords(first: String, second: String) {
        val id = first.trim()
        val e = sp.edit().putString(KEY_WAKE_WORD, id)
        if (id != wakeWord) e.remove(KEY_WAKE_CUTOFF)
        if (second.isEmpty()) e.remove(KEY_WAKE_WORD_2) else e.putString(KEY_WAKE_WORD_2, second)
        e.apply()
    }

    /** The word added by URL ([CustomWords] keeps its record here), or null. */
    val customWord: CustomWord? get() = CustomWord.fromJson(sp.getString(CustomWords.KEY, null))

    /** The active word as the library knows it: official, the custom one, or an openWakeWord file. Null for none. */
    fun parsedWord(): WakeWord? = WakeWords.parse(wakeWord, customWord)

    /** openWakeWord's score threshold, for a legacy word. */
    var wakeThreshold: Float
        get() = sp.getFloat(KEY_WAKE_THRESHOLD, 0.5f)
        set(v) = sp.edit().putFloat(KEY_WAKE_THRESHOLD, v).apply()

    /** microWakeWord's probability cutoff set for the active word; until then the model's own (a custom word's manifest's). */
    var wakeCutoff: Float
        get() = sp.getFloat(KEY_WAKE_CUTOFF, defaultCutoff())
        set(v) = sp.edit().putFloat(KEY_WAKE_CUTOFF, v).apply()

    /**
     * The `wake_word_threshold` entity: the active word's threshold. For a microWakeWord word it is
     * the probability cutoff for the mean of the model's last outputs ([wakeCutoff]); for a legacy
     * openWakeWord word, openWakeWord's score threshold ([wakeThreshold]).
     */
    var threshold: Float
        get() = if (parsedWord() is WakeWord.Legacy) wakeThreshold else wakeCutoff
        set(v) = if (parsedWord() is WakeWord.Legacy) wakeThreshold = v else wakeCutoff = v

    /** The active word's own threshold: its model's cutoff, or 0.5 for openWakeWord. */
    val defaultThreshold: Float
        get() = if (parsedWord() is WakeWord.Legacy) 0.5f else defaultCutoff()

    private fun defaultCutoff(): Float {
        val model = when (val w = parsedWord()) {
            is WakeWord.Micro -> w.model
            is WakeWord.Custom -> w.word.model
            else -> WakeWords.MICRO.first { it.id == WakeWords.DEFAULT }
        }
        return model.cutoff
    }

    /** The media player in Home Assistant that says the assistant's replies ([ReplySpeaker]); "" = this panel. Another one starts afresh. */
    var replySpeaker: String
        get() = sp.getString(KEY_REPLY_SPEAKER, null).orEmpty()
        set(v) = sp.edit().putString(KEY_REPLY_SPEAKER, v).remove(KEY_ANSWERS_FIRST).remove(KEY_REPLY_AFTER).remove(KEY_REPLY_WAIT).apply()

    /** What happens after a question on [replySpeaker]. Another pick starts with its own wait. */
    var replyAfter: AfterQuestion
        get() = AfterQuestion.of(sp.getString(KEY_REPLY_AFTER, null))
        set(v) = sp.edit().putString(KEY_REPLY_AFTER, v.id).remove(KEY_REPLY_WAIT).apply()

    /** How long the panel waits before it listens by itself, in seconds, once [replyAfter] says that the reply is over. */
    var replyWait: Float
        get() = sp.getFloat(KEY_REPLY_WAIT, replyAfter.waitS).coerceIn(0f, AfterQuestion.MAX_WAIT_S)
        set(v) = sp.edit().putFloat(KEY_REPLY_WAIT, v.coerceIn(0f, AfterQuestion.MAX_WAIT_S)).apply()

    /**
     * The speaker known to answer before its sound is over, so a missing answer shows sooner ([SpeakerReply]); "" for none. By
     * its name, as another one may have been picked by the time it answers.
     */
    var answersFirst: String
        get() = sp.getString(KEY_ANSWERS_FIRST, null).orEmpty()
        set(v) = sp.edit().putString(KEY_ANSWERS_FIRST, v).apply()

    /** Play a short chime when the wake word is detected. */
    var wakeSound: Boolean
        get() = sp.getBoolean("wake_sound", true)
        set(v) = sp.edit().putBoolean("wake_sound", v).apply()

    /** Play a chime when a timer finishes. */
    var timerSound: Boolean
        get() = sp.getBoolean("timer_sound", true)
        set(v) = sp.edit().putBoolean("timer_sound", v).apply()

    /** The address of the sound that plays in place of the wake chime ([CustomSound]); "" for the built-in one. */
    var wakeSoundUrl: String
        get() = sp.getString("wake_sound_url", null).orEmpty()
        set(v) = sp.edit().putString("wake_sound_url", v).apply()

    /** The same for the timer chime. */
    var timerSoundUrl: String
        get() = sp.getString("timer_sound_url", null).orEmpty()
        set(v) = sp.edit().putString("timer_sound_url", v).apply()

    /** Show the "Listening… / Thinking…" overlay on screen during voice runs. */
    var overlay: Boolean
        get() = sp.getBoolean("voice_overlay", true)
        set(v) = sp.edit().putBoolean("voice_overlay", v).apply()

    var micGain: Float
        get() = sp.getFloat(KEY_MIC_GAIN, 1.0f)
        set(v) = sp.edit().putFloat(KEY_MIC_GAIN, v).apply()

    /** Mute: the microphone is released entirely (no wake word, no streaming). */
    var micMuted: Boolean
        get() = sp.getBoolean(KEY_MIC_MUTED, false)
        set(v) = sp.edit().putBoolean(KEY_MIC_MUTED, v).apply()

    companion object {
        const val KEY_ENABLED = "voice_enabled"
        const val KEY_WAKE_MODEL = "wake_model"
        const val KEY_WAKE_WORD = "wake_word"
        const val KEY_REPLY_SPEAKER = "reply_speaker"
        const val KEY_REPLY_AFTER = "reply_after_question"
        const val KEY_REPLY_WAIT = "reply_extra_wait"
        private const val KEY_ANSWERS_FIRST = "reply_speaker_answers_first"
        const val KEY_WAKE_WORD_2 = "wake_word_2"
        const val KEY_WAKE_CUTOFF = "wake_cutoff"
        const val KEY_WAKE_THRESHOLD = "wake_threshold"
        const val KEY_MIC_GAIN = "mic_gain"
        const val KEY_MIC_MUTED = AssistLauncher.KEY_MIC_MUTED
    }
}
