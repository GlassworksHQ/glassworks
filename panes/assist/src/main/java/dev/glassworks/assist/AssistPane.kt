/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import android.app.ActivityManager
import android.os.Handler
import android.os.Looper
import dev.glassworks.voice.CustomWords
import dev.glassworks.voice.VoiceConfig
import dev.glassworks.voice.VoiceEvent
import dev.glassworks.voice.WakeWords
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.PanelTimer
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.NumberEntity
import dev.glassworks.esphome.SelectEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.esphome.TextEntity
import dev.glassworks.esphome.TextSensorEntity
import dev.glassworks.esphome.VoiceSubscriptionHandler
import dev.glassworks.voice.VoiceAssistantController
import dev.glassworks.settings.ResetFiles
import dev.glassworks.voice.ShareableVoiceInput
import dev.glassworks.voice.VoiceInput
import dev.glassworks.voice.VoiceReadiness
import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.device.UrlPlayer
import java.io.File
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.reflect.KMutableProperty0

/** The panel's speaker as the assistant sees it: music it pauses while it listens and talks. */
interface SpeakerMedia {
    /** Music is playing now. */
    val playing: Boolean

    /** An announcement holds the speaker. The assistant leaves the music alone then. */
    val announcing: Boolean

    fun pause()
    fun resume()
}

/**
 * The voice assistant as a pane: wake word, the Assist run over the ESPHome API, the voice
 * entities and the wake word, microphone and gain settings. It claims the speaker while it listens
 * and talks ([PanelEvent.SpeakerClaimed]) and reports voice timers as [PanelEvent.TimersChanged] and
 * [PanelEvent.TimerFinished].
 *
 * The core starts it only while voice is on (its switch, [AssistDefinition.switch]), and may stop and start
 * it again while the panel runs. Its entities stay while it is off, because the panel has always shown them.
 *
 * The core keeps the speaker. It hands over [player] (the voice channel, shared with announcements),
 * [speaker] (the music to pause), [resolveUrl] and [wakeChime] (the chime player is shared with timers), which plays
 * the sound it is given, or the built-in chime for null.
 * [createInput] makes the microphone and wake word engine from the config, the stored wake word ids (the first and the
 * second, "" for none) and a callback that stores the ones the user picks. [maxWakeWords] is the frame's. [onVoiceEvent] is how the voice overlay hears about
 * every event. [homeAssistant] is the way to a speaker of Home Assistant's that says the replies ([ReplySpeaker]), and [ownPlayers] what the panel's own
 * players are called there, next to its MAC. [inFront]: the app is on the screen, so that it shows when the panel listens.
 */
class AssistPane(
    private val ctx: PaneContext,
    private val player: UrlPlayer,
    private val speaker: SpeakerMedia,
    private val resolveUrl: (String) -> String,
    private val wakeChime: (ChimeSound?) -> Unit,
    private val onVoiceEvent: (VoiceEvent) -> Unit,
    private val createInput: (VoiceConfig, List<String>, (List<String>) -> Unit) -> VoiceInput,
    val maxWakeWords: Int = 2,
    homeAssistant: HomeAssistantLink = HomeAssistantLink.None,
    ownPlayers: () -> Set<String> = { emptySet() },
    inFront: () -> Boolean = ::appInFront,
) : Pane, dev.glassworks.pane.VoiceMicrophone, AssistLauncher {
    // A claim can span the owner switching Assist off and on. Keep it across engine instances.
    private var microphoneLent = false

    // Turning Assist off (even off and on again) must not grant a claim while a timed-out
    // capture thread still has its AudioRecord.
    private val draining = mutableListOf<ShareableVoiceInput>()

    @Synchronized override fun yieldMicrophone(): Boolean {
        draining.removeAll { it.microphoneReleased }
        if (draining.isNotEmpty()) return false
        val engine = input
        if (engine != null && (engine !is ShareableVoiceInput || !engine.yieldMicrophone())) return false
        microphoneLent = true
        return true
    }

    @Synchronized override fun resumeMicrophone() {
        microphoneLent = false
        (input as? ShareableVoiceInput)?.resumeMicrophone()
    }

    override val id = "assist"

    /**
     * The frame's: whether a wake word was used for something else, a finished timer it dismissed. Then no run starts and
     * nothing here hears of it ([VoiceAssistantController.wakeWordTaken]). On the microphone's thread.
     */
    @Volatile var wakeWordTaken: () -> Boolean = { false }

    private val prompt = AssistPrompt()

    override fun closeAssistPrompt() = prompt.close()

    override fun openAssist(activity: Activity, startListening: Boolean, typeInstead: () -> Unit): Boolean {
        if (prefs.micMuted || cameraTalk.held) {
            AssistLauncher.showMuted(activity)
            return true
        }
        val current = controller ?: return false
        return prompt.open(activity, startListening, ready = {
            controller === current && current.isSubscribed && !prefs.micMuted && input?.microphoneReady == true
        }, typeInstead = typeInstead) { current.startListening() }
    }

    private val prefs = VoicePrefs(ctx.prefs(id))
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val cameraTalk = CameraTalk(
        muted = { prefs.micMuted },
        pause = { done ->
            closeAssistPrompt()
            when (val current = input) {
                null -> done(VoiceInput.microphoneReleased)
                is VoiceInput.Releasable -> {
                    // Close the wake-word gate before cancel returns the controller to idle.
                    current.muteAndAwaitRelease { released ->
                        main.post { done(released && current === input) }
                    }
                    cancel()
                }
                else -> done(false)
            }
        },
        resume = { input?.setMuted(false) },
    )

    override fun acquireCameraMicrophone(revoked: (() -> Unit)?, ready: (Boolean) -> Unit): () -> Unit =
        cameraTalk.acquire(revoked, ready)

    /** A question waits for a tap ([VoiceEvent.Question]). */
    @Volatile private var asking = false

    private val replyFiles: File by lazy { ResetFiles.replies(ctx.context) }

    /** Where the assistant's replies are said: on the panel, or on a speaker of Home Assistant's. */
    internal val replies = ReplySpeaker(
        homeAssistant, player, prefs, own = { ownPlayers() + ctx.device.macAddress }, load = { ReplyDownload(it, replyFiles) }, changed = { ctx.publishStates() },
        listen = { canListen, ownWords -> controller?.answerByItself(canListen, ownWords) == true },
        byItself = { controller?.listensByItself == true },
        calledOff = { if (asking) release() }, inFront = inFront,
    )

    @Volatile private var input: VoiceInput? = null
    @Volatile private var controller: VoiceAssistantController? = null
    @Volatile private var handler: VoiceSubscriptionHandler? = null
    private val watchdog = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "assist-watchdog").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }
    private var tick: Future<*>? = null
    private val countdowns by lazy {
        AssistTimers(TimerStore(ctx.context), { clock() }, ctx.emit, { prefs.timerSound }) { delay, action ->
            watchdog.schedule({ action() }, delay, TimeUnit.MILLISECONDS)
        }
    }
    @Volatile private var server: ApiServer? = null
    @Volatile private var mediaPausedForVoice = false

    override fun entities(): List<ApiEntity> = listOf(
        SwitchEntity(
            "mute_microphone", "Mute microphone", "mdi:microphone-off", EntityCategory.CONFIG,
            get = { prefs.micMuted }, set = { prefs.micMuted = it },
        ),
        SwitchEntity(
            "wake_sound", "Wake sound", "mdi:bell-ring-outline", EntityCategory.CONFIG,
            disabledByDefault = true, get = { prefs.wakeSound }, set = { prefs.wakeSound = it },
        ),
        SwitchEntity(
            "voice_overlay", "Voice overlay", "mdi:message-badge-outline", EntityCategory.CONFIG,
            disabledByDefault = true, get = { prefs.overlay }, set = { prefs.overlay = it },
        ),
        NumberEntity(
            "mic_gain", "Mic gain", "mdi:microphone-plus", disabledByDefault = true, min = 0.5f, max = 4f, step = 0.1f, unit = "x",
            get = { prefs.micGain }, set = { prefs.micGain = it },
        ),
        // microWakeWord's cutoffs go up to 0.97 (WakeWords.MICRO), openWakeWord's default is 0.5.
        NumberEntity(
            "wake_word_threshold", "Wake word threshold", "mdi:account-voice", disabledByDefault = true, min = 0.1f, max = 0.99f, step = 0.01f,
            get = { prefs.threshold }, set = { prefs.threshold = it },
        ),
        // Whether voice could get ready, and if not why (#458): Ready, Download failed, Microphone unavailable, ...
        TextSensorEntity(
            "voice_status", "Voice status", "mdi:microphone-message", EntityCategory.DIAGNOSTIC,
            get = { VoiceStatus.entity(readiness) },
        ),
        // One microWakeWord manifest address (#2528): setting it downloads the model and offers the word in Home Assistant's
        // wake word select; clearing it removes the word. Its progress and status are on the Manage page. Home Assistant's
        // text entity holds 255 characters at most: a longer address is added on the Manage page, and reads unknown here.
        TextEntity(
            "custom_wake_word_url", name = "Custom wake word URL", icon = "mdi:link-variant", category = EntityCategory.CONFIG,
            disabledByDefault = true, maxLength = 255,
            get = { customWords.requestedUrl.takeIf { it.length <= 255 } },
            set = { addCustomWord(it) },
        ).apply { authOnly = true },
        SwitchEntity(
            "timer_sound", name = "Timer sound", "mdi:timer-alert-outline", EntityCategory.CONFIG,
            disabledByDefault = true, get = { prefs.timerSound }, set = { prefs.timerSound = it },
        ),
        soundUrl("wake_sound_url", name = "Wake sound URL", wakeSound),
        soundUrl("timer_sound_url", name = "Timer sound URL", timerSound),
        // The media player that says the replies, by its entity ID; empty for this panel.
        TextEntity(
            "reply_speaker", name = "Play replies on", icon = "mdi:speaker-wireless", category = EntityCategory.CONFIG,
            disabledByDefault = true, maxLength = 255,
            get = { prefs.replySpeaker },
            set = {
                if (!playRepliesOn(it)) EspHomeLog.w("Play replies on: Home Assistant's value isn't a media player's entity ID, like media_player.kitchen. Nothing changed")
            },
        ).apply { authOnly = true },
        // Only for a speaker nobody has tested. For any other, setting them changes nothing.
        SelectEntity(
            "reply_after_question", name = "After a question", icon = "mdi:comment-question-outline", category = EntityCategory.CONFIG,
            disabledByDefault = true, options = AFTER.map { it.name },
            get = { AFTER.single { it.does == replies.after }.name }, set = { o ->
                if (AFTER.firstOrNull { it.name == o }?.let { afterQuestion(it.does) } != true) {
                    EspHomeLog.w("After a question: the speaker that says the replies doesn't take what Home Assistant set. Nothing changed")
                }
            },
        ),
        NumberEntity(
            "reply_extra_wait", name = "Extra wait after a reply", icon = "mdi:timer-sand", disabledByDefault = true,
            min = 0f, max = AfterQuestion.MAX_WAIT_S, step = 0.1f, unit = "s",
            get = { prefs.replyWait },
            set = { if (!extraWait(it)) EspHomeLog.w("Extra wait after a reply: the panel doesn't listen by itself after a question now. Nothing changed") },
        ),
    )

    /** What the panel does after a question on the picked speaker. False, and nothing changes, where that can't be picked. */
    internal fun afterQuestion(what: AfterQuestion): Boolean {
        if (!replies.takes(what)) return false
        if (what != prefs.replyAfter) prefs.replyAfter = what
        return true
    }

    /** How long the panel waits before it listens by itself. False, and nothing changes, where it doesn't. */
    internal fun extraWait(seconds: Float): Boolean {
        if (replies.after == AfterQuestion.TAP || !replies.takes(replies.after)) return false
        prefs.replyWait = seconds
        return true
    }

    /** Has the media player [entityId] say the replies, or this panel for an empty one. False, and nothing changes, for anything else. */
    fun playRepliesOn(entityId: String): Boolean {
        val id = entityId.trim()
        if (id.isNotEmpty() && !MEDIA_PLAYER.matches(id)) return false
        if (id != prefs.replySpeaker) prefs.replySpeaker = id
        return true
    }

    /** A sound file's address (#3590), as `custom_wake_word_url` is a wake word's: setting it downloads the sound, clearing it brings the chime back. It reads the address of the sound in use. */
    private fun soundUrl(id: String, name: String, sound: CustomSound) = TextEntity(
        id, name = name, icon = "mdi:music-note-outline", category = EntityCategory.CONFIG,
        disabledByDefault = true, maxLength = 255,
        get = { sound.keptUrl.takeIf { it.length <= 255 } },
        set = { sound.set(it) },
    ).apply { authOnly = true }

    /** The person's own sound for the wake word (#3590), or none. */
    val wakeSound: CustomSound by lazy { customSound(prefs::wakeSoundUrl, "wake.wav") }

    /** The person's own sound for a finished timer, or none. Here and not in the timers pane, which has no settings and rides with this one. */
    val timerSound: CustomSound by lazy { customSound(prefs::timerSoundUrl, "timer.wav") }

    private fun customSound(address: KMutableProperty0<String>, name: String) =
        CustomSound(address, File(ResetFiles.sounds(ctx.context), name), changed = { ctx.publishStates() })

    /**
     * The device stops for good: a sound still downloading is dropped, so it can't land under the next device. Not in
     * [stop], which turning voice off calls too: a sound can be added while it is off.
     */
    fun close() {
        watchdog.shutdown()
        if (tick != null) countdowns.awaitWrites()
        replies.close()
        wakeSound.close()
        timerSound.close()
    }

    /**
     * Plays the finished-timer sound on [output], unless it is turned off. [onHeard] runs once it can be heard, if it can
     * ([AudioOutput.heard]). Returns the length in ms of one of the person's own, else 0.
     */
    fun timerChime(output: AudioOutput, onHeard: () -> Unit = {}): Long {
        if (!prefs.timerSound) return 0
        val sound = timerSound.sound
        output.chime(sound, onHeard)
        return sound?.millis ?: 0
    }

    /**
     * The custom wake word: a microWakeWord manifest address added on the Manage page or through Home Assistant's
     * `custom_wake_word_url`. It lives with the pane, so it can be added while voice is off; the engine offers it and loads it
     * through [VoiceConfig.customWords]. Its model is in `custom/` of the models directory, its record in [prefs].
     */
    val customWords: CustomWords by lazy {
        CustomWords(ResetFiles.customWords(VoiceConfig.defaultModelsDir(ctx.context)), ctx.prefs(id)).also { it.onChanged = ::customWordChanged }
    }

    /** Adds the word at [address], or removes it for an empty one. Downloads in the background ([CustomWords.add]). */
    fun addCustomWord(address: String) = customWords.add(address)

    /** Removes the word and its model. */
    fun removeCustomWord() = customWords.remove()

    /**
     * Whether the wake word [id] is the custom word's, added by URL, so it follows that word: not an official word, and not
     * a legacy openWakeWord file of that name on the panel (`<id>.tflite` in the models directory), which is never replaced
     * or removed here (#3217 review). The select offers only the words the panel has, so any other `custom_` id was the
     * URL word's.
     */
    private fun followsCustomWord(id: String): Boolean = id.startsWith(CUSTOM_PREFIX) && WakeWords.MICRO.none { it.id == id } &&
        !File(VoiceConfig.defaultModelsDir(ctx.context), "$id.tflite").isFile

    /**
     * The download moved, or the word changed (any thread). A new word, or one gone, makes Home Assistant read the wake words
     * again, as [useWakeWord] does. The word in use that was replaced or removed follows ([afterCustomWord]); another
     * model under the same id loads at once.
     */
    private fun customWordChanged(wordChanged: Boolean) {
        ctx.publishStates()
        if (!wordChanged) return
        val next = afterCustomWord()
        if (next != null) return pickOnPanel(next.first, next.second)
        if (wakeWords.any(::followsCustomWord)) { input?.retryNow(); input?.threshold = prefs.threshold }
        ctx.entitiesChanged()
    }

    /**
     * The first and second word when one in use was the custom word and that is another one now, or gone; null when they
     * stay. The first goes to the new phrase, and with none left back to [WakeWords.DEFAULT], so the select never holds a
     * word the panel can't offer. The second goes: Home Assistant's second select never takes a word from the
     * panel (esphome/select.py async_satellite_config_updated), so another one here would get the first assistant. The word
     * that stays takes both places, because it may be the second select's: the panel can have two words the other way
     * round ([VoicePrefs.wakeWordPlaces]).
     */
    private fun afterCustomWord(): Pair<String, String>? {
        val now = customWords.word?.model?.id
        val (first, second) = prefs.wakeWord to prefs.secondWakeWord
        val secondGone = followsCustomWord(second) && second != now
        val newFirst = if (followsCustomWord(first) && first != now) now ?: WakeWords.DEFAULT.takeIf { it != second }.orEmpty() else first
        return (newFirst to if (secondGone) newFirst else second).takeIf { it != first to second }
    }

    /** Whether the wake word can listen, and if not why, as the engine last said; null while voice is off. */
    @Volatile var readiness: VoiceReadiness? = null
        private set

    /** Guards [input] against [readiness]: an engine's late report can't bring a stopped pane's state back. */
    private val lifecycle = Any()

    /** After a failed download or engine start: tries again now instead of at the next retry. */
    fun retryNow() {
        input?.retryNow()
    }

    /** The Assist satellite's state in Home Assistant's words (Idle, Listening, Processing, Responding), for the settings page (#212). */
    @Volatile var satellite: String = IDLE
        private set

    /** The timers running or paused now, as last reported. */
    @Volatile var timers: List<PanelTimer> = emptyList()
        private set

    /**
     * A wake word picked on the panel's settings page (#212). Home Assistant reads the satellite's wake
     * words only when it sets the satellite up, which it does on each connect (esphome/manager.py
     * on_disconnect unloads the assist_satellite platform). Its wake word select then keeps its own pick
     * unless that pick reads "no wake word": the old word is no longer active, so the first read turns
     * it to no_wake_word, and only a second read takes the panel's word (esphome/select.py
     * async_satellite_config_updated, read 2026-11-14; the root's panel run saw no_wake_word after one).
     * So Home Assistant is asked to connect again twice: now, and once more after its next read. Only
     * within [REREAD_WINDOW_MS] of the pick: a read much later (HA was down) is HA's own and buys nothing.
     * The trade-off: if HA is down for more than that when the word is picked, its select may read
     * no_wake_word after it comes back, until its next configuration read (any later reconnect) takes the
     * panel's word.
     *
     * False with two words, and nothing changes: Home Assistant's selects wouldn't follow ([pickOnPanel]). The page offers no
     * choice then, but one opened before Home Assistant picked the second word still does.
     */
    fun useWakeWord(id: String): Boolean {
        if (wakeWords[1].isNotEmpty()) return false
        if (id != prefs.wakeWord) pickOnPanel(id, prefs.secondWakeWord.takeIf { it != id }.orEmpty())
        return true
    }

    /**
     * With two words Home Assistant's first select never takes the panel's, only while one is active, so a second read
     * buys nothing. That is why the settings page offers no choice then; a custom word that went away can still end up
     * here. The first word keeps the first assistant: Home Assistant gives it every word its selects don't have.
     */
    private fun pickOnPanel(first: String, second: String) {
        prefs.setWakeWords(first, second)
        synchronized(rereadLock) {
            rereadUntil = clock() + REREAD_WINDOW_MS
            rereads = if (second.isEmpty()) 2 else 0
        }
        ctx.entitiesChanged()
    }

    /** The first word and, where the panel can listen for one, the second; "" for none. */
    val wakeWords: List<String> get() = listOf(prefs.wakeWord, if (maxWakeWords > 1) prefs.secondWakeWord else "")

    /** [wakeWords] for the engine, which also needs to know of one word in both places ([VoicePrefs.wakeWordPlaces]). */
    private val places: List<String> get() = prefs.wakeWordPlaces.takeIf { it[0] == it[1] } ?: wakeWords

    /**
     * The words a Home Assistant the panel was just added to won't show by itself. Its first select takes the panel's word only
     * if that is the only one, and surely the first select's: so all of them, but for that one.
     */
    val wordsToPickAgain: List<String> get() = if (places[1].isEmpty()) emptyList() else places.filter { it.isNotEmpty() }.distinct()

    /** Guards [rereads] and [rereadUntil] together: a late read must not clear a newer pick's count (CodeRabbit on #249). */
    private val rereadLock = Any()

    /**
     * Configuration reads by Home Assistant still to count after a word picked on the panel ([useWakeWord]):
     * any read, the first one after the pick included, whatever started it.
     */
    private var rereads = 0

    /** Until when ([clock]) a read still counts toward the second reconnect. */
    private var rereadUntil = 0L

    /** `SystemClock.elapsedRealtime`; a test moves it. */
    var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /**
     * How long after Home Assistant's read it is asked to connect again: time for it to apply the read.
     * Empirical: 2 s worked in the root's panel run on 2026-11-14, the only evidence; HA applies the read
     * at once in its event loop (esphome/select.py), so it is a margin, not a measured need. Public for tests.
     */
    var rereadDelayMs = 2_000L

    /** After a read: the first of two, within the window, asks for the second ([useWakeWord]). Any thread. */
    private fun configurationRead() {
        val again = synchronized(rereadLock) {
            when {
                rereads == 0 -> false
                // The deadline is read before the clock, so the test's interleave lands between them.
                rereadUntil < clock() -> { rereads = 0; false }
                else -> --rereads == 1
            }
        }
        if (again) {
            val current = controller
            if (current == null) ctx.entitiesChanged()
            else runCatching {
                watchdog.schedule({ if (controller === current) ctx.entitiesChanged() }, rereadDelayMs, TimeUnit.MILLISECONDS)
            }.onFailure { ctx.entitiesChanged() }
        }
    }

    /** Hands Home Assistant's voice requests to the controller. Called again if the server restarts. */
    override fun bind(server: ApiServer) {
        this.server = server
        server.voice = handler
    }

    @Synchronized override fun start() {
        // The panel stopped between the word's record and its selection (#3217): the selection follows the record as
        // [customWordChanged] would have, to the new phrase's id, or to the default when no word is left.
        afterCustomWord()?.let { (first, second) -> prefs.setWakeWords(first, second) }
        wakeSound.load()
        timerSound.load()
        val cfg = VoiceConfig(threshold = prefs.threshold, micGain = prefs.micGain, customWords = customWords, maxActiveWords = maxWakeWords)
        val engine = createInput(cfg, places) { ids -> prefs.setWakeWords(ids[0], ids.getOrElse(1) { "" }) }
        engine.onError = { msg -> dispatch(VoiceEvent.Error(msg, local = true)) }
        engine.onMicLevel = { VoiceLevels.mic = it }
        readiness = engine.readiness
        engine.onReadiness = { r ->
            val current = synchronized(lifecycle) { (input === engine).also { if (it) readiness = r } }
            if (current) ctx.publishStates()
        }
        val c = VoiceAssistantController(
            send = { type, payload -> server?.sendVoice(type, payload) ?: false },
            player = replies,
            wakeWords = engine,
            emit = ::dispatch,
            resolveUrl = resolveUrl,
            maxStreamMs = cfg.maxStreamMs,
            onConfigurationRead = ::configurationRead,
        )
        c.wakeWordTaken = { wakeWordTaken() }
        engine.controller = c
        if (microphoneLent && (engine !is ShareableVoiceInput || !engine.yieldMicrophone())) {
            engine.stop()
            return
        }
        controller = c
        replyFiles.deleteRecursively() // what a crash left
        replies.start()
        val local = countdowns
        ctx.emit(local)
        local.restore()
        // The controller's snapshots lack restored timers and reuse old remaining times. Take each change by id.
        handler = object : VoiceSubscriptionHandler by c {
            override fun onTimer(type: Int, id: String, name: String, totalSeconds: Int, secondsLeft: Int, active: Boolean) {
                if (controller === c) local.onTimer(type, id, name, totalSeconds, secondsLeft, active)
            }
        }
        // Started again while the server runs (voice turned on): bind() has run already.
        server?.voice = handler
        synchronized(cameraTalk) {
            input = engine
            engine.start(muted = prefs.micMuted || cameraTalk.held)
        }
        tick = watchdog.scheduleWithFixedDelay({ c.tick(); local.checkClock() }, 1, 1, TimeUnit.SECONDS)
    }

    @Synchronized override fun stop() {
        cameraTalk.beginStop { main.post(it) }
        val running = controller != null
        // Turned off mid-run: end the run, so its Idle resumes the music and lets go of the speaker. Closed,
        // not only cancelled: a wake word on its way from the microphone can't start a new run.
        controller?.close()
        tick?.cancel(false)
        if (running) countdowns.stop()
        val engine = input
        engine?.stop()
        draining.removeAll { it.microphoneReleased }
        if (engine is ShareableVoiceInput && !engine.microphoneReleased) draining += engine
        synchronized(lifecycle) {
            input = null
            readiness = null
        }
        // The server outlives the pane (voice turned off, or the panel stopping): take the stopped controller back.
        server?.let { if (it.voice === handler) it.voice = null }
        handler = null
        controller = null
        cameraTalk.endStop()
        replies.stopFollowing()
        satellite = IDLE
        // Hide the board while Voice is off. The next start restores the deadlines.
        if (running) ctx.emit(PanelEvent.TimersChanged(emptyList()))
    }

    override fun onEvent(event: PanelEvent) {
        if (event is PanelEvent.TimersChanged) timers = event.timers
        if (event is PanelEvent.TimerFinished && !event.silent) replies.timerRang()
        if (event is TimerBatch && event.finishes.any { !it.silent }) replies.timerRang()
        if (event !is PanelEvent.SettingChanged) return
        if (event.key == VoicePrefs.KEY_REPLY_SPEAKER) return replies.picked()
        if (event.key == VoicePrefs.KEY_REPLY_AFTER || event.key == VoicePrefs.KEY_REPLY_WAIT) return replies.ruleChanged()
        val engine = input ?: return
        when (event.key) {
            VoicePrefs.KEY_MIC_MUTED -> synchronized(cameraTalk) {
                input?.setMuted(prefs.micMuted || cameraTalk.held)
                // The person at the panel wants quiet, and can't be heard answering.
                if (prefs.micMuted && (replies.speaking || asking)) cancel()
            }
            VoicePrefs.KEY_MIC_GAIN -> engine.setGain(prefs.micGain)
            VoicePrefs.KEY_WAKE_THRESHOLD, VoicePrefs.KEY_WAKE_CUTOFF -> engine.threshold = prefs.threshold
            VoicePrefs.KEY_WAKE_WORD, VoicePrefs.KEY_WAKE_WORD_2 -> {
                engine.setWords(places)
                engine.threshold = prefs.threshold
            }
        }
    }

    /** The user tapped the voice overlay: stop streaming and playback. */
    fun cancel() {
        controller?.cancel()
    }

    /** The user tapped the question that waits: listens for the answer. */
    fun answer() {
        controller?.answerQuestion()
    }

    /** Public for tests. */
    fun dispatch(e: VoiceEvent) {
        // Local engine failures (e.g. a background wake-word load) don't end an active run or release the speaker.
        if (e is VoiceEvent.Error && e.local) {
            try { onVoiceEvent(e) } catch (t: Throwable) { EspHomeLog.w("voice listener failed", t) }
            return
        }
        if (e is VoiceEvent.WakeDetected && prefs.wakeSound) wakeChime(wakeSound.sound)
        if (e !is VoiceEvent.Heard && e !is VoiceEvent.Reply) asking = e is VoiceEvent.Question
        replies.event(e)
        // The panel listens by itself in a moment: its music stays quiet until then.
        val soon = e is VoiceEvent.Question && replies.asked()
        satellite = when (e) {
            is VoiceEvent.WakeDetected, is VoiceEvent.Listening -> "Listening"
            is VoiceEvent.Thinking -> "Processing"
            is VoiceEvent.Speaking -> "Responding"
            is VoiceEvent.Idle, is VoiceEvent.Question, is VoiceEvent.Error -> IDLE
            else -> satellite
        }
        // Pause music while the assistant listens and talks, resume afterwards.
        when (e) {
            is VoiceEvent.WakeDetected, is VoiceEvent.Listening, is VoiceEvent.Speaking -> {
                if (speaker.playing && !speaker.announcing) { mediaPausedForVoice = true; speaker.pause() }
                ctx.emit(PanelEvent.SpeakerClaimed(true, OWNER))
            }
            is VoiceEvent.Idle, is VoiceEvent.Question, is VoiceEvent.Error -> if (!soon) release()
            else -> Unit
        }
        try { onVoiceEvent(e) } catch (t: Throwable) { EspHomeLog.w("voice listener failed", t) }
    }

    /** Nothing of the assistant's sounds here now: the music goes on. */
    private fun release() {
        if (mediaPausedForVoice) { mediaPausedForVoice = false; speaker.resume() }
        ctx.emit(PanelEvent.SpeakerClaimed(false, OWNER))
    }

    companion object {
        const val IDLE = "Idle"
        /** Owner name on [PanelEvent.SpeakerClaimed] while Assist listens or speaks. */
        const val OWNER = "assist"

        /** The app's own window is in front. Its service alone, with another app or Android's home screen there, doesn't count. */
        private fun appInFront(): Boolean {
            val me = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
            return me.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }

        /** An option of the select **After a question** as Home Assistant shows it, in English as all it gets (docs/i18n.md). */
        private class Option(val name: String, val does: AfterQuestion)
        private val AFTER = listOf(
            Option(name = "Tap to answer", AfterQuestion.TAP),
            Option(name = "Listen when the speaker is done", AfterQuestion.DONE),
            Option(name = "Listen after the reply's length", AfterQuestion.LENGTH),
        )

        private val MEDIA_PLAYER = Regex("media_player\\.[a-z0-9_]+")

        /** What every custom wake word id starts with ([CustomWords.idFor]). */
        private const val CUSTOM_PREFIX = "custom_"

        /** How long after the panel's pick Home Assistant's reads still count ([useWakeWord]). Public for tests. */
        const val REREAD_WINDOW_MS = 30_000L
    }
}
