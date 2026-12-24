/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.assist.VoiceTexts.assistText
import dev.glassworks.voice.CustomWord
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

    private fun done(d: (String?) -> Unit) = d(null)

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
        val covers = setOf("mute_microphone", "wake_sound", "voice_overlay", "mic_gain", "wake_word_threshold", "voice_status", "custom_wake_word_url",
            "timer_sound", "wake_sound_url", "timer_sound_url")
        // Built with the page: a failure the engine retries offers Try again (#458).
        val tryAgain = if (VoiceStatus.retries(p.readiness)) {
            SettingsItem.Action(assistText("assist.model"), { VoiceStatus.retryLine(p.readiness, p.clock()) }, assistText("assist.retry")) { d -> p.retryNow(); d(null) }.keyed("Wake word model")
        } else null
        return listOf(SettingsSection(id, assistText("assist.title"), covers = covers, status = {
            val w = prefs.wakeWord
            val r = p.readiness
            if (VoiceStatus.problem(r)) PaneState(PaneState.Kind.PROBLEM, "${VoiceStatus.display(r)} · Assist")
            else PaneState(PaneState.Kind.RUNNING, if (w.isEmpty()) assistText("assist.noWord") else assistText("assist.word", "word" to (prefs.parsedWord()?.phrase ?: w)))
        }, items = listOf(
            SettingsItem.Status(
                text = { VoiceStatus.line(p.readiness, prefs.micMuted, prefs.wakeWord, p.clock(), prefs.customWord) },
                ok = { !prefs.micMuted && prefs.wakeWord.isNotEmpty() && p.readiness.let { it == null || it == VoiceReadiness.Ready } },
                problem = { VoiceStatus.problem(p.readiness) },
            ),
            SettingsItem.Group(assistText("assist.listening"), listOfNotNull(
                tryAgain,
                SettingsItem.Choice(assistText("assist.wakeWord"), { prefs.wakeWord }, { wakeWords(prefs.wakeWord, prefs.customWord) }) { v, d -> p.useWakeWord(v); done(d) }.keyed("Wake word"),
                SettingsItem.Slider(assistText("assist.threshold"), { prefs.threshold }, 0.1f, 0.99f, 0.01f, { v ->
                    String.format(Locale.ROOT, "%.2f", v) + if (kotlin.math.abs(v - prefs.defaultThreshold) < 0.005f) assistText("assist.default") else ""
                }, detail = assistText("assist.thresholdDetail")) { v, d -> prefs.threshold = v; done(d) }.keyed("Threshold"),
            )).keyed("Listening"),
            customWordGroup(p),
            SettingsItem.Group(assistText("assist.microphone"), listOf(
                SettingsItem.Switch(assistText("assist.mute"), assistText("assist.muteDetail"), { prefs.micMuted }) { v, d -> prefs.micMuted = v; done(d) }.keyed("Mute microphone"),
                SettingsItem.Slider(assistText("assist.gain"), { prefs.micGain }, 0.5f, 4f, 0.1f, { String.format(Locale.ROOT, "%.1f×", it) }, detail = assistText("assist.gainDetail")) { v, d -> prefs.micGain = v; done(d) }.keyed("Mic gain"),
            )).keyed("Microphone"),
            SettingsItem.Group(assistText("assist.heard"), listOf(
                SettingsItem.Switch(assistText("assist.overlay"), assistText("assist.overlayDetail"), { prefs.overlay }) { v, d -> prefs.overlay = v; done(d) }.keyed("Voice overlay"),
            )).keyed("On screen"),
            SettingsItem.Group(assistText("assist.sounds.title"),
                listOf(SettingsItem.Switch(assistText("assist.sound"), assistText("assist.soundDetail"), { prefs.wakeSound }) { v, d -> prefs.wakeSound = v; done(d) }.keyed("wake-sound")) +
                    ownSound(p.wakeSound, assistText("assist.sounds.wakeAddress"), "wake-sound") +
                    SettingsItem.Switch(assistText("assist.sounds.timer"), assistText("assist.sounds.timerDetail"), { prefs.timerSound }) { v, d -> prefs.timerSound = v; done(d) }.keyed("timer-sound") +
                    ownSound(p.timerSound, assistText("assist.sounds.timerAddress"), "timer-sound"),
            ).keyed("sounds"),
            SettingsItem.States(dev.glassworks.pane.IN_HOME_ASSISTANT) {
                listOf(
                    SettingsItem.StateRow(assistText("assist.status"), VoiceStatus.display(p.readiness) ?: dev.glassworks.pane.UNKNOWN),
                    SettingsItem.StateRow(assistText("assist.satellite"), VoiceStatus.satellite(p.satellite)),
                    SettingsItem.StateRow(assistText("assist.timers"), timers(p.timers)),
                )
            },
        )))
    }

    /** A sound file's address and what plays now (#3590). Saving waits for the download, so the page that comes back says how it went. */
    private fun ownSound(sound: CustomSound, title: String, key: String): List<SettingsItem> = listOf(
        SettingsItem.Text(title, assistText("assist.sounds.hint"), SettingsItem.TextKind.ADDRESS, value = { sound.url }) { v, d -> sound.set(v, d) }.keyed("$key-address"),
        SettingsItem.Info(title = { assistText("assist.custom.state") }, detail = sound::line, fixable = { sound.problem != null }).keyed("$key-status"),
    )

    /**
     * The custom wake word (#2528): one microWakeWord manifest address, its download shown as it runs, the word once it is
     * on the panel, and why a try failed. The status line is read again while the page is open; the bar is built only
     * while a download runs, and the Manage page reloads itself then ([SettingsItem.Tiles.live]).
     */
    private fun customWordGroup(p: AssistPane): SettingsItem {
        val words = p.customWords
        val progress = words.progress
        val word = { words.word }
        val problem = { words.problem }
        return SettingsItem.Group(assistText("assist.custom.title"), listOfNotNull(
            SettingsItem.Text(
                assistText("assist.custom.address"), assistText("assist.custom.hint"), SettingsItem.TextKind.ADDRESS,
                value = { words.requestedUrl },
            ) { v, d -> p.addCustomWord(v); done(d) }.keyed("custom-word-address"),
            SettingsItem.Info(
                title = { assistText("assist.custom.state") },
                detail = { CustomWordStatus.line(word(), words.progress, problem()) },
                fixable = { problem() != null },
            ).keyed("custom-word-status"),
            if (progress == null) null else SettingsItem.Tiles(1, live = true) {
                val now = words.progress
                if (now == null) emptyList() else listOf(SettingsItem.Tile(
                    name = assistText("assist.custom.title"), value = now.fraction?.let { (it * 100).toInt().toString() } ?: "…",
                    unit = if (now.fraction != null) "%" else "",
                    detail = CustomWordStatus.progress(now), meter = now.fraction,
                ))
            }.keyed("custom-word-progress"),
            word()?.let { w ->
                SettingsItem.Info(title = { assistText("assist.custom.hash") }, detail = { word()?.model?.sha256 ?: w.model.sha256 }).keyed("custom-word-hash")
            },
            problem()?.let { pr ->
                SettingsItem.Action(assistText("assist.custom.again"), { problem()?.url ?: pr.url }, assistText("assist.retry")) { d -> p.addCustomWord(problem()?.url ?: pr.url); done(d) }
                    .keyed("custom-word-again")
            },
            if (word() == null && problem() == null) null else SettingsItem.Action(
                assistText("assist.custom.removeTitle"), { word()?.model?.phrase.orEmpty() }, assistText("assist.custom.remove"),
                confirm = word()?.let { SettingsItem.Confirm(assistText("assist.custom.removeAsk", "word" to it.model.phrase), assistText("assist.custom.removeDetail"), assistText("assist.custom.remove")) },
            ) { d -> p.removeCustomWord(); done(d) }.keyed("custom-word-remove"),
        )).keyed("custom-word")
    }

    companion object {
        /** The line under the heading. */
        fun status(muted: Boolean, wakeWord: String, custom: CustomWord? = null): String = when {
            muted -> assistText("assist.muted")
            wakeWord.isEmpty() -> assistText("assist.noWakeWord")
            else -> assistText("assist.listeningFor", "word" to WakeWords.parse(wakeWord, custom)?.phrase.toString())
        }

        /**
         * The words the panel has, the custom one after the official ones, then no wake word; a word only openWakeWord has
         * stays while it is the one in use.
         */
        fun wakeWords(current: String, custom: CustomWord? = null): List<Pair<String, String>> =
            WakeWords.MICRO.map { it.id to it.phrase } +
                listOfNotNull(custom?.let { it.model.id to it.model.phrase }) +
                listOfNotNull((WakeWords.parse(current, custom) as? WakeWord.Legacy)?.let { it.id to "${it.phrase} (openWakeWord)" }) +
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
