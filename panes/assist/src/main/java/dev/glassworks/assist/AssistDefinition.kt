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
import dev.glassworks.i18n.Language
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
        // Its controls cover the pane's entities; a new one would be listed after them.
        val covers = setOf("mute_microphone", "wake_sound", "voice_overlay", "mic_gain", "wake_word_threshold", "voice_status", "custom_wake_word_url",
            "timer_sound", "wake_sound_url", "timer_sound_url", "reply_speaker", "reply_after_question", "reply_extra_wait")
        // Built with the page: a failure the engine retries offers Try again (#458).
        val tryAgain = if (VoiceStatus.retries(p.readiness)) {
            SettingsItem.Action(assistText("assist.model"), { VoiceStatus.retryLine(p.readiness, p.clock()) }, assistText("assist.retry")) { d -> p.retryNow(); d(null) }.keyed("Wake word model")
        } else null
        // Built with the page, too.
        val two = p.wakeWords[1].isNotEmpty()
        fun phrase(id: String) = WakeWords.parse(id, prefs.customWord)?.phrase
        return listOf(SettingsSection(id, assistText("assist.title"), covers = covers, status = {
            val words = phrases(p.wakeWords[0], p.wakeWords[1], prefs.customWord)
            val r = p.readiness
            if (VoiceStatus.problem(r)) PaneState(PaneState.Kind.PROBLEM, "${VoiceStatus.display(r)} · Assist")
            else PaneState(PaneState.Kind.RUNNING, when (words.size) {
                0 -> assistText("assist.noWord")
                1 -> assistText("assist.word", "word" to words[0])
                else -> assistText("assist.wordTwo", "first" to words[0], "second" to words[1])
            })
        }, items = listOfNotNull(
            SettingsItem.Status(
                text = { VoiceStatus.line(p.readiness, prefs.micMuted, p.wakeWords[0], p.clock(), prefs.customWord, p.wakeWords[1]) },
                ok = { !prefs.micMuted && p.wakeWords.any { it.isNotEmpty() } && p.readiness.let { it == null || it == VoiceReadiness.Ready } },
                problem = { VoiceStatus.problem(p.readiness) },
            ),
            SettingsItem.Group(assistText("assist.listening"), listOfNotNull(
                tryAgain,
                // With two, Home Assistant's selects wouldn't follow a pick made here ([AssistPane.useWakeWord]).
                if (two) SettingsItem.Info(title = { assistText("assist.wakeWord") }, detail = { phrase(p.wakeWords[0]) ?: assistText("assist.noSelection") }).keyed("first-wake-word")
                else SettingsItem.Choice(assistText("assist.wakeWord"), { prefs.wakeWord }, { wakeWords(prefs.wakeWord, prefs.customWord) }) { v, d ->
                    d(if (p.useWakeWord(v)) null else assistText("assist.second.picked", "word" to phrase(p.wakeWords[1]).orEmpty()))
                }.keyed("Wake word"),
                // Home Assistant shows its second select on every panel, whatever the panel says it can do (docs/research/two-wake-words.md).
                SettingsItem.Info(title = { assistText("assist.second.title") }, detail = {
                    (if (p.maxWakeWords < 2) assistText("assist.second.one") else secondLine(p.wakeWords[0], p.wakeWords[1], prefs.customWord)) +
                        when (p.wordsToPickAgain.size) {
                            0 -> ""
                            1 -> " " + assistText("assist.second.again", "word" to phrase(p.wordsToPickAgain[0]).orEmpty())
                            else -> " " + assistText("assist.second.againBoth")
                        }
                }).keyed("second-wake-word"),
                SettingsItem.Slider(assistText("assist.threshold"), { prefs.threshold }, 0.1f, 0.99f, 0.01f, { v ->
                    String.format(Locale.ROOT, "%.2f", v) + if (kotlin.math.abs(v - prefs.defaultThreshold) < 0.005f) assistText("assist.default") else ""
                }, detail = assistText("assist.thresholdDetail") + when {
                    !two -> ""
                    p.wakeWords[0].isEmpty() -> " " + assistText("assist.second.thresholdAlone", "word" to phrase(p.wakeWords[1]).orEmpty())
                    else -> " " + assistText("assist.second.threshold", "first" to phrase(p.wakeWords[0]).orEmpty(), "second" to phrase(p.wakeWords[1]).orEmpty())
                }) { v, d -> prefs.threshold = v; done(d) }.keyed("Threshold"),
            )).keyed("Listening"),
            customWordGroup(p),
            SettingsItem.Group(assistText("assist.microphone"), listOf(
                SettingsItem.Switch(assistText("assist.mute"), assistText("assist.muteDetail"), { prefs.micMuted }) { v, d -> prefs.micMuted = v; done(d) }.keyed("Mute microphone"),
                SettingsItem.Slider(assistText("assist.gain"), { prefs.micGain }, 0.5f, 4f, 0.1f, { String.format(Locale.ROOT, "%.1f×", it) }, detail = assistText("assist.gainDetail")) { v, d -> prefs.micGain = v; done(d) }.keyed("Mic gain"),
            )).keyed("Microphone"),
            replies(p),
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

    /**
     * Where the assistant's replies are said ([ReplySpeaker]). The choice is there once Home Assistant has listed a speaker, which
     * it is asked to only when somebody taps Find: a panel that may not run actions gets a repair notice there for asking.
     */
    private fun replies(p: AssistPane): SettingsItem {
        val r = p.replies
        val choice = if (r.speakers.isEmpty() && prefs.replySpeaker.isEmpty()) null else SettingsItem.Choice(
            assistText("assist.replies.on"), { prefs.replySpeaker },
            {
                listOf("" to assistText("assist.replies.panel")) + r.speakers +
                    listOfNotNull(prefs.replySpeaker.takeIf { id -> id.isNotEmpty() && r.speakers.none { it.first == id } }?.let { it to r.name(it) })
            },
            perPanel = true, // the speaker of this panel's room
        ) { v, d -> p.playRepliesOn(v); done(d) }.keyed("reply-speaker")
        return SettingsItem.Group(assistText("assist.replies.title"), listOfNotNull(
            choice,
            SettingsItem.Info(title = { assistText("assist.custom.state") }, detail = { repliesLine(r.status, r.name(prefs.replySpeaker), prefs.replySpeaker, r.listens, r.after != AfterQuestion.TAP) }, fixable = { r.status in TO_FIX }).keyed("replies-status"),
        ) + afterQuestion(p) + listOf(
            SettingsItem.Action(assistText("assist.replies.find"), { assistText("assist.replies.findDetail") }, assistText("assist.replies.search")) { d ->
                r.find { how ->
                    d(when {
                        how != ReplySpeaker.Status.READY -> repliesLine(how, "", "")
                        r.speakers.isEmpty() -> assistText("assist.replies.none")
                        else -> null
                    })
                }
            }.keyed("find-speakers"),
        )).keyed("replies")
    }

    /** What happens after a question on a speaker nobody has tested, and the wait for whoever has the panel listen by itself. */
    private fun afterQuestion(p: AssistPane): List<SettingsItem> {
        val r = p.replies
        if (!r.asksAfter) return emptyList()
        val choice = SettingsItem.Choice(
            assistText("assist.after.title"), { r.after.id },
            {
                AfterQuestion.entries.filter { r.takes(it) }.map {
                    it.id to when (it) {
                        AfterQuestion.TAP -> assistText("assist.after.tap")
                        AfterQuestion.DONE -> assistText("assist.after.done")
                        AfterQuestion.LENGTH -> assistText("assist.after.length")
                    }
                }
            },
            cards = {
                when (AfterQuestion.of(it)) {
                    AfterQuestion.TAP -> if (r.showsEnd) assistText("assist.after.tapLine") else assistText("assist.after.tapLineLength")
                    AfterQuestion.DONE -> assistText("assist.after.doneLine")
                    AfterQuestion.LENGTH -> assistText("assist.after.lengthLine")
                }
            },
            perPanel = true, // it fits this panel's speaker
        ) { v, d -> p.afterQuestion(AfterQuestion.of(v)); done(d) }.keyed("after-question")
        if (r.after == AfterQuestion.TAP) return listOf(choice)
        return listOf(
            choice,
            SettingsItem.Slider(
                assistText("assist.after.wait"), { prefs.replyWait }, 0f, AfterQuestion.MAX_WAIT_S, 0.1f, { assistText("assist.after.seconds", "seconds" to tenths(it)) },
                detail = assistText("assist.after.waitDetail"),
            ) { v, d -> p.extraWait(v); done(d) }.keyed("extra-wait"),
            SettingsItem.Info(title = { assistText("assist.after.last") }, detail = { lastLine(r.last, r.heardItself) }).keyed("last-reply"),
        )
    }

    /** The hint is an example, and would look like an address somebody set. */
    private fun orNotSet(address: String) = address.ifBlank { assistText("assist.notSet") }

    /** A sound file's address and what plays now (#3590). Saving waits for the download, so the page that comes back says how it went. */
    private fun ownSound(sound: CustomSound, title: String, key: String): List<SettingsItem> = listOf(
        SettingsItem.Text(title, assistText("assist.sounds.hint"), SettingsItem.TextKind.ADDRESS, value = { sound.url }, shown = ::orNotSet) { v, d -> sound.set(v, d) }.keyed("$key-address"),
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
                value = { words.requestedUrl }, shown = ::orNotSet,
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
        /** Where replies go now, and why not to the speaker that is picked. */
        internal fun repliesLine(status: ReplySpeaker.Status, name: String, id: String, listens: Boolean = false, chosen: Boolean = false): String = when (status) {
            ReplySpeaker.Status.PANEL -> assistText("assist.replies.onPanel")
            ReplySpeaker.Status.NOT_CONNECTED -> assistText("assist.replies.notConnected")
            ReplySpeaker.Status.ASKING -> assistText("assist.replies.asking")
            ReplySpeaker.Status.NOT_ALLOWED -> assistText("assist.replies.notAllowed")
            ReplySpeaker.Status.NOT_FOUND -> assistText("assist.replies.notFound", "id" to id)
            ReplySpeaker.Status.NOT_LISTED -> assistText("assist.replies.notListed")
            ReplySpeaker.Status.CANNOT_PLAY -> assistText("assist.replies.cannotPlay", "name" to name)
            ReplySpeaker.Status.OWN -> assistText("assist.replies.own")
            ReplySpeaker.Status.UNAVAILABLE -> assistText("assist.replies.unavailable", "name" to name)
            ReplySpeaker.Status.FAILING -> assistText("assist.replies.failing", "name" to name)
            ReplySpeaker.Status.READY -> when {
                listens -> assistText("assist.replies.ready", "name" to name)
                chosen -> assistText("assist.replies.readyListens", "name" to name)
                else -> assistText("assist.replies.readyTap", "name" to name)
            }
        }

        /** How the last reply went, for whoever sets the extra wait. */
        internal fun lastLine(last: LastReply?, heardItself: Boolean): String = when {
            heardItself -> assistText("assist.after.lastHeard")
            last == null -> assistText("assist.after.lastNone")
            last.noEnd -> assistText("assist.after.lastNoEnd")
            last.listenedMs == null -> assistText("assist.after.lastTap", "length" to tenths(last.millis / 1000f))
            else -> assistText("assist.after.lastListened", "length" to tenths(last.millis / 1000f), "after" to tenths(last.listenedMs / 1000f))
        }

        private fun tenths(seconds: Float): String = String.format(Language.locale, "%.1f", seconds)

        /** What somebody can put right, here or in Home Assistant. */
        private val TO_FIX = setOf(ReplySpeaker.Status.NOT_ALLOWED, ReplySpeaker.Status.NOT_LISTED, ReplySpeaker.Status.CANNOT_PLAY)

        /** The line under the heading. */
        fun status(muted: Boolean, wakeWord: String, custom: CustomWord? = null, second: String = ""): String {
            val words = phrases(wakeWord, second, custom)
            return when {
                muted -> AssistLauncher.mutedText
                words.isEmpty() -> assistText("assist.noWakeWord")
                words.size == 1 -> assistText("assist.listeningFor", "word" to words[0])
                else -> assistText("assist.listeningForTwo", "first" to words[0], "second" to words[1])
            }
        }

        /** What the panel listens for, as a person says it: none, one or two. */
        fun phrases(first: String, second: String, custom: CustomWord?): List<String> =
            listOf(first, second).mapNotNull { WakeWords.parse(it, custom)?.phrase }

        /**
         * The official words Home Assistant's Voice Support app has a model to check with (docs/voice-and-timers.md, December
         * 2026). Home Assistant asks for the check only if it has one for every active word (esphome/assist_satellite.py
         * _wake_word_audio_wanted), so one it can't check turns it off for the other too.
         */
        private val CHECKED = setOf("okay_nabu", "hey_jarvis", "hey_mycroft")

        /** The second word and where to pick it, and what it costs the first ([CHECKED]) if it does. */
        fun secondLine(first: String, second: String, custom: CustomWord?): String {
            val word = WakeWords.parse(second, custom)?.phrase ?: return assistText("assist.second.none")
            val unchecked = listOf(first, second).filter { it.isNotEmpty() && it !in CHECKED }
                .singleOrNull()?.takeIf { first.isNotEmpty() }?.let { WakeWords.parse(it, custom)?.phrase }
            return assistText("assist.second.picked", "word" to word) +
                (unchecked?.let { " " + assistText("assist.second.unchecked", "word" to it) } ?: "")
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
