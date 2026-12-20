package dev.glassworks.assist

import dev.glassworks.assist.VoiceTexts.assistText
import dev.glassworks.voice.VoiceReadiness
import dev.glassworks.voice.WakeWord
import dev.glassworks.voice.WakeWords
import dev.glassworks.frame.Capability
import android.content.SharedPreferences
import dev.glassworks.pane.IntentExtra
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.PanelTimer
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed
import dev.glassworks.pane.SettingsSection
import java.util.Locale

/** The voice assistant ([AssistPane]) for the whole process: its on/off and adb extras (frames/aqara-s1-plus/android/README.md). [file] is its settings file. */
class AssistDefinition(file: SharedPreferences) : PaneDefinition {
    override val id = "assist"
    override val requires = setOf(Capability.MICROPHONE, Capability.SPEAKER)
    override val permissions = setOf(android.Manifest.permission.RECORD_AUDIO)

    private val prefs = VoicePrefs(file)

    // PanelDevice starts and stops the assistant live, and gives Home Assistant its voice features again.
    override val switch = PaneSwitch(
        file, VoicePrefs.KEY_ENABLED, default = true,
        title = { assistText("assist.title") }, detail = { assistText("assist.detail") },
        objectId = "voice", entityName = "Voice", icon = "mdi:microphone-message", inSetup = true, voiceAssistant = true,
        offNote = { assistText("assist.off") },
    )

    /**
     * What the assistant listens for and how (#212): the wake word and its threshold, the microphone,
     * what shows on screen, and the satellite and timers Home Assistant sees. Each change applies at once,
     * and Home Assistant's entities follow, as with the adb extras.
     */
    override fun settings(running: Pane?): List<SettingsSection> {
        val p = running as? AssistPane ?: return emptyList()
        fun done(d: (String?) -> Unit) = d(null)
        // Its controls cover the pane's entities; a new one would be listed after them.
        val covers = setOf("mute_microphone", "wake_sound", "voice_overlay", "mic_gain", "wake_word_threshold", "voice_status")
        // Built with the page: a failure the engine retries offers Try again (#458).
        val tryAgain = if (VoiceStatus.retries(p.readiness)) {
            SettingsItem.Action(assistText("assist.model"), { VoiceStatus.retryLine(p.readiness, p.clock()) }, assistText("assist.retry")) { d -> p.retryNow(); d(null) }.keyed("Wake word model")
        } else null
        return listOf(SettingsSection(id, assistText("assist.title"), covers = covers, status = {
            val w = prefs.wakeWord
            val r = p.readiness
            if (VoiceStatus.problem(r)) PaneState(PaneState.Kind.PROBLEM, "${VoiceStatus.display(r)} · Assist")
            else PaneState(PaneState.Kind.RUNNING, if (w.isEmpty()) assistText("assist.noWord") else assistText("assist.word", "word" to (WakeWords.parse(w)?.phrase ?: w)))
        }, items = listOf(
            SettingsItem.Status(
                text = { VoiceStatus.line(p.readiness, prefs.micMuted, prefs.wakeWord, p.clock()) },
                ok = { !prefs.micMuted && prefs.wakeWord.isNotEmpty() && p.readiness.let { it == null || it == VoiceReadiness.Ready } },
                problem = { VoiceStatus.problem(p.readiness) },
            ),
            SettingsItem.Group(assistText("assist.listening"), listOfNotNull(
                tryAgain,
                SettingsItem.Choice(assistText("assist.wakeWord"), { prefs.wakeWord }, { wakeWords(prefs.wakeWord) }) { v, d -> p.useWakeWord(v); done(d) }.keyed("Wake word"),
                SettingsItem.Slider(assistText("assist.threshold"), { prefs.threshold }, 0.1f, 0.99f, 0.01f, { v ->
                    String.format(Locale.ROOT, "%.2f", v) + if (kotlin.math.abs(v - prefs.defaultThreshold) < 0.005f) assistText("assist.default") else ""
                }) { v, d -> prefs.threshold = v; done(d) }.keyed("Threshold"),
            )).keyed("Listening"),
            SettingsItem.Group(assistText("assist.microphone"), listOf(
                SettingsItem.Switch(assistText("assist.mute"), assistText("assist.muteDetail"), { prefs.micMuted }) { v, d -> prefs.micMuted = v; done(d) }.keyed("Mute microphone"),
                SettingsItem.Slider(assistText("assist.gain"), { prefs.micGain }, 0.5f, 4f, 0.1f, { String.format(Locale.ROOT, "%.1f×", it) }) { v, d -> prefs.micGain = v; done(d) }.keyed("Mic gain"),
            )).keyed("Microphone"),
            SettingsItem.Group(assistText("assist.onScreen"), listOf(
                SettingsItem.Switch(assistText("assist.sound"), assistText("assist.soundDetail"), { prefs.wakeSound }) { v, d -> prefs.wakeSound = v; done(d) }.keyed("Wake sound"),
                SettingsItem.Switch(assistText("assist.overlay"), assistText("assist.overlayDetail"), { prefs.overlay }) { v, d -> prefs.overlay = v; done(d) }.keyed("Voice overlay"),
            )).keyed("On screen"),
            SettingsItem.States(dev.glassworks.pane.IN_HOME_ASSISTANT) {
                listOf(
                    SettingsItem.StateRow(assistText("assist.status"), VoiceStatus.display(p.readiness) ?: dev.glassworks.pane.UNKNOWN),
                    SettingsItem.StateRow(assistText("assist.satellite"), VoiceStatus.satellite(p.satellite)),
                    SettingsItem.StateRow(assistText("assist.timers"), timers(p.timers)),
                )
            },
        )))
    }

    companion object {
        /** The line under the heading. */
        fun status(muted: Boolean, wakeWord: String): String = when {
            muted -> assistText("assist.muted")
            wakeWord.isEmpty() -> assistText("assist.noWakeWord")
            else -> assistText("assist.listeningFor", "word" to WakeWords.parse(wakeWord)?.phrase.toString())
        }

        /** The words the panel has, then no wake word; a word only openWakeWord has stays while it is the one in use. */
        fun wakeWords(current: String): List<Pair<String, String>> =
            WakeWords.MICRO.map { it.id to it.phrase } +
                listOfNotNull((WakeWords.parse(current) as? WakeWord.Legacy)?.let { it.id to "${it.phrase} (openWakeWord)" }) +
                ("" to assistText("assist.noSelection"))

        /** `None`, or `2 · Pasta, 6 min left`: how many, and the first one's name and time left. */
        fun timers(list: List<PanelTimer>): String {
            val t = list.firstOrNull() ?: return assistText("assist.none")
            val left = (t.secondsLeft + 59) / 60
            return assistText("assist.timeLeft", "count" to list.size, "timer" to t.name.ifEmpty { assistText("assist.timer") }, "left" to left) + if (t.active) "" else assistText("assist.paused")
        }
    }

    override val extras = listOf(
        // Applied live by PanelDevice (it listens to the prefs).
        // A wake word id (okay_nabu, hey_jarvis_v0.1, ...); an old model file name is migrated.
        IntentExtra.string("wake_model") { prefs.wakeWord = WakeWords.migrate(it) },
        // The active word's threshold; another type than float resets it to the word's default.
        IntentExtra.float("wake_threshold", default = Float.NaN) { prefs.threshold = if (it.isNaN()) prefs.defaultThreshold else it },
        IntentExtra.float("mic_gain", default = 1f) { prefs.micGain = it },
        IntentExtra.bool("mic_muted", default = false) { prefs.micMuted = it },
    )
}
