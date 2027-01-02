package dev.glassworks.assist

import dev.glassworks.voice.VoiceInput
import dev.glassworks.voice.VoiceConfig
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.copyKey
import dev.glassworks.voice.VoiceEvent
import dev.glassworks.voice.WakeWords
import android.app.Application
import android.provider.Settings
import dev.glassworks.TimerBoard
import dev.glassworks.timers.TimerChimes
import dev.glassworks.timers.TimerTexts
import dev.glassworks.timers.TimersPane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.PanelTimer
import dev.glassworks.platform.AppBuild
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.TimerEventType
import dev.glassworks.esphome.WakeWordInfo
import dev.glassworks.s1.PanePrefs
import dev.glassworks.device.UrlPlayer
import dev.glassworks.voice.VoiceAssistantController
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistPaneTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = PanePrefs(app).voice
    private val events = ArrayList<PanelEvent>()
    private lateinit var session: TimerSession
    private var onPanelEvent: (PanelEvent) -> Unit = {}
    private val heard = ArrayList<VoiceEvent>()
    private var chimes = 0
    private val wakeSounds = ArrayList<ChimeSound?>()
    /** What the core's player was asked to play, its last onDone, and its stops: AssistPane adapts it to the library's UrlPlayer. */
    private val played = ArrayList<List<String>>()
    private var playDone: ((Boolean) -> Unit)? = null
    private var playerStops = 0
    private val speaker = FakeSpeaker()
    private val input = FakeInput()
    private var created: Triple<VoiceConfig, List<String>, (List<String>) -> Unit>? = null

    private fun pane(onVoiceEvent: (VoiceEvent) -> Unit = { heard += it }) = AssistPane(
        ctx = PaneContext(
            app, PanePrefs(app)::paneFile,
            DeviceIdentity(
                name = "test", friendlyName = "Test", macAddress = "02:00:00:00:00:01", esphomeVersion = "x",
                compilationTime = "x", manufacturer = "x", model = "x", voiceFeatures = 0,
            ),
            publishStates = {}, emit = {
                if (it is TimerSession) session = it else events += it
                onPanelEvent(it)
            }, entitiesChanged = { reconnects++ }, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        ),
        player = object : UrlPlayer {
            override fun play(urls: List<String>, onDone: (Boolean) -> Unit) { played += urls; playDone = onDone }
            override fun stop() { playerStops++ }
        },
        speaker = speaker,
        resolveUrl = { it },
        wakeChime = { chimes++; wakeSounds += it },
        onVoiceEvent = onVoiceEvent,
        createInput = { cfg, words, onWords -> created = Triple(cfg, words, onWords); input },
        maxWakeWords = maxWakeWords,
        homeAssistant = link,
    )
    private var maxWakeWords = 2

    /** Whose state the replies follow in Home Assistant. */
    private class Link : dev.glassworks.device.HomeAssistantLink by dev.glassworks.device.HomeAssistantLink.None {
        override var listener: dev.glassworks.device.HomeAssistantLink.Listener? = null
        @Volatile var followed = ""
        override fun follow(ids: Set<dev.glassworks.esphome.HomeAssistantStateId>) { followed = ids.map { it.entityId }.distinct().joinToString() }

        /** The players it lists, as `speakers.jinja` has them; null while it doesn't answer. */
        @Volatile var players: String? = null
        override fun call(action: dev.glassworks.esphome.HomeAssistantAction, onResult: (dev.glassworks.esphome.HomeAssistantActionResult) -> Unit): Boolean {
            players?.let { onResult(dev.glassworks.esphome.HomeAssistantActionResult(true, "", "{\"response\": [$it]}")) }
            return true
        }

        /** Connected, and [id] is there. */
        fun tell(id: String, features: Int) {
            listener!!.available(true)
            listener!!.state(dev.glassworks.esphome.HomeAssistantState(dev.glassworks.esphome.HomeAssistantStateId(id, "supported_features"), "$features"))
            listener!!.state(dev.glassworks.esphome.HomeAssistantState(dev.glassworks.esphome.HomeAssistantStateId(id, null), "idle"))
        }
    }
    private val link = Link()

    private var reconnects = 0
    private val panes = ArrayList<AssistPane>()
    private fun started() = pane().also { panes += it; it.start() }

    @Before fun setUp() {
        prefs.micMuted = false
        prefs.wakeSound = true
        // A restart of the app within one boot. Without a count, TimerStore reads /proc, which only Linux has.
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
    }

    @After fun tearDown() = panes.forEach { it.stop(); it.close() }

    // ---- the settings page (#212)

    @Test
    fun aWakeWordPickedOnThePanelMakesHomeAssistantReadTheConfigAgain() {
        prefs.wakeWord = "hey_jarvis"
        val p = pane()
        p.useWakeWord("okay_nabu")
        assertEquals("okay_nabu", prefs.wakeWord)
        assertEquals("Home Assistant reconnects, so it sets the satellite up and reads the wake words", 1, reconnects)
        p.useWakeWord("okay_nabu")
        assertEquals("the same word: nothing to read again", 1, reconnects)
    }

    /**
     * Home Assistant's wake word select, index 0, as esphome/select.py async_satellite_config_updated
     * updates it from a configuration read (HA core dev, read 2026-11-14): it keeps its own pick unless
     * that reads no_wake_word, and a pick that isn't active becomes no_wake_word.
     */
    private class HaWakeWordSelect(var option: String?) {
        fun configUpdated(cfg: dev.glassworks.esphome.VoiceConfiguration) {
            val words = cfg.available.associate { it.wakeWord to it.id }
            var o = option
            if (cfg.active.size == 1 && (o == null || o == NONE)) o = words.entries.firstOrNull { it.value == cfg.active[0] }?.key
            if (o == null || words[o] == null || words[o] !in cfg.active) o = NONE
            option = o
        }

        companion object { const val NONE = "no_wake_word" }
    }

    @Test
    fun homeAssistantsSelectShowsAWakeWordPickedOnThePanel() {
        // The root's panel run on 6ca175e: after one reconnect HA's select read no_wake_word, not Okay Nabu.
        prefs.wakeWord = "hey_jarvis"
        val p = started()
        p.rereadDelayMs = 0
        val server = dev.glassworks.esphome.ApiServer(0, { identity }, emptyList(), psk = null)
        p.bind(server)
        p.onEvent(PanelEvent.SettingChanged(VoicePrefs.KEY_WAKE_WORD)) // the shell's event for the stored word
        val ha = HaWakeWordSelect(null)
        ha.configUpdated(server.voice!!.configuration())
        assertEquals("Hey Jarvis", ha.option)

        val before = reconnects
        p.useWakeWord("okay_nabu")
        p.onEvent(PanelEvent.SettingChanged(VoicePrefs.KEY_WAKE_WORD))
        // Each reconnect the pane asks for is one configuration read by Home Assistant.
        var handled = before
        val until = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < until) {
            if (reconnects > handled) { handled++; ha.configUpdated(server.voice!!.configuration()) } else Thread.sleep(20)
            if (handled - before >= 2) break
        }
        Thread.sleep(100)
        assertEquals("two reads: the first clears HA's old pick, the second takes the panel's", 2, reconnects - before)
        assertEquals("Okay Nabu", ha.option)
        // Later reads, Home Assistant's own, ask for nothing more.
        ha.configUpdated(server.voice!!.configuration())
        Thread.sleep(100)
        assertEquals(2, reconnects - before)
    }

    @Test
    fun aReadLongAfterThePickBuysNoReconnect() {
        // #235 verifier: HA was down for minutes; its read on coming back is its own, not the pick's.
        prefs.wakeWord = "hey_jarvis"
        val p = started()
        p.rereadDelayMs = 0
        var now = 1_000L
        p.clock = { now }
        val server = dev.glassworks.esphome.ApiServer(0, { identity }, emptyList(), psk = null)
        p.bind(server)
        val before = reconnects
        p.useWakeWord("okay_nabu")
        assertEquals(1, reconnects - before)
        now += AssistPane.REREAD_WINDOW_MS + 1
        server.voice!!.configuration()
        server.voice!!.configuration()
        Thread.sleep(100)
        assertEquals("past the window: no second reconnect", 1, reconnects - before)
    }

    @Test
    fun aLateReadDoesNotClearANewerPick() {
        // CodeRabbit on #249: an expired read could pass its check, then clear the count a newer pick had just set.
        prefs.wakeWord = "hey_jarvis"
        val p = started()
        p.rereadDelayMs = 0
        var now = 1_000L
        var interleave = false
        val picker = arrayOfNulls<Thread>(1)
        p.clock = {
            if (interleave) {
                // Inside the late read: a new pick comes from another thread, as from the settings page.
                interleave = false
                picker[0] = Thread { p.useWakeWord("alexa") }.apply { start(); join(200) }
            }
            now
        }
        val server = dev.glassworks.esphome.ApiServer(0, { identity }, emptyList(), psk = null)
        p.bind(server)
        p.useWakeWord("okay_nabu")
        now += AssistPane.REREAD_WINDOW_MS + 1
        interleave = true
        server.voice!!.configuration() // late: past the first pick's window
        picker[0]!!.join(2_000)
        // A reconnect the late read wrongly asked for lands first (#249 verifier: counted after, it hid the bug).
        Thread.sleep(100)
        val before = reconnects
        server.voice!!.configuration() // the newer pick's first read
        Thread.sleep(100)
        assertEquals("the newer pick still gets its second reconnect", 1, reconnects - before)
    }

    @Test
    fun thePageSeesTheSatellitesStateAndTheTimers() {
        val p = started()
        assertEquals("Idle", p.satellite)
        p.dispatch(VoiceEvent.Listening)
        assertEquals("Listening", p.satellite)
        p.dispatch(VoiceEvent.Speaking)
        assertEquals("Responding", p.satellite)
        p.dispatch(VoiceEvent.Idle)
        assertEquals("Idle", p.satellite)
        val pasta = dev.glassworks.pane.PanelTimer("1", "Pasta", 900, 360, true)
        p.onEvent(PanelEvent.TimersChanged(listOf(pasta)))
        assertEquals(listOf(pasta), p.timers)
        assertEquals("1 · Pasta, 6 min left", AssistDefinition.timers(p.timers))
    }

    // ---- the speaker

    @Test
    fun listeningPausesPlayingMusicAndClaimsTheSpeaker() {
        speaker.playing = true
        pane().dispatch(VoiceEvent.Listening)
        assertEquals(1, speaker.pauses)
        assertEquals(listOf<PanelEvent>(PanelEvent.SpeakerClaimed(true, AssistPane.OWNER)), events)
    }

    @Test
    fun idleAfterAPauseResumesTheMusicAndReleasesTheSpeaker() {
        speaker.playing = true
        val p = pane()
        p.dispatch(VoiceEvent.WakeDetected)
        p.dispatch(VoiceEvent.Speaking)
        p.dispatch(VoiceEvent.Idle)
        assertEquals(1, speaker.pauses)
        assertEquals(1, speaker.resumes)
        assertEquals(PanelEvent.SpeakerClaimed(false, AssistPane.OWNER), events.last())
    }

    /** #5423: nothing runs while a question waits for a tap, so the music goes on meanwhile. */
    @Test
    fun aQuestionThatWaitsLetsTheMusicGoOn() {
        speaker.playing = true
        val p = pane()
        p.dispatch(VoiceEvent.Listening)
        p.dispatch(VoiceEvent.Speaking)
        p.dispatch(VoiceEvent.Question)
        assertEquals(1, speaker.resumes)
        assertEquals(PanelEvent.SpeakerClaimed(false, AssistPane.OWNER), events.last())
        assertEquals("Idle", p.satellite)
        assertEquals(VoiceEvent.Question, heard.last())
    }

    @Test
    fun repliesGoWhereHomeAssistantsTextEntitySays() {
        val p = pane()
        val e = p.entities().single { it.objectId == "reply_speaker" }
        assertEquals("", prefs.replySpeaker)
        p.start()
        /** Sets the text, and tells the pane as the device does. The replies' own thread follows. */
        fun say(id: String, follows: String) {
            e.command(ProtoMessage(ProtoWriter().string(2, id).toByteArray()))
            p.onEvent(PanelEvent.SettingChanged(VoicePrefs.KEY_REPLY_SPEAKER))
            val until = System.currentTimeMillis() + 5_000
            while (link.followed != follows && System.currentTimeMillis() < until) Thread.sleep(5)
            assertEquals(id, follows, link.followed)
        }
        say(" media_player.kitchen ", follows = "media_player.kitchen")
        assertEquals("media_player.kitchen", prefs.replySpeaker)
        say("light.kitchen", follows = "media_player.kitchen") // not a media player: nothing changes
        say("media_player.den", follows = "media_player.den")
        say("", follows = "")
        assertEquals("", prefs.replySpeaker)
        p.stop()
        p.close()
    }

    /** #5544: Home Assistant's select and number. They only count for a speaker that they fit, and go with it. */
    @Test
    fun whatHappensAfterAQuestionIsThePickedSpeakers() {
        val p = started()
        val select = p.entities().single { it.objectId == "reply_after_question" }
        val wait = p.entities().single { it.objectId == "reply_extra_wait" }
        fun pick(option: String) = select.command(ProtoMessage(ProtoWriter().string(2, option).toByteArray()))
        fun wait(seconds: Float) = wait.command(ProtoMessage(ProtoWriter().float(2, seconds).toByteArray()))
        /** Picks the speaker, which the replies' own thread follows, and which Home Assistant knows with [features]. */
        fun speaker(id: String, features: Int) {
            p.playRepliesOn(id)
            p.onEvent(PanelEvent.SettingChanged(VoicePrefs.KEY_REPLY_SPEAKER))
            until("follows $id") { link.followed == id }
            link.tell(id, features)
        }
        /** Nothing can be set, and nothing is kept for later. */
        fun nothingToSet(why: String) {
            for (o in listOf(LENGTH, DONE)) { pick(o); wait(3f) }
            assertEquals(why, TAP, select.shownState())
            assertEquals(why, AfterQuestion.TAP, prefs.replyAfter)
            assertEquals(why, "1.0 s", wait.shownState())
        }
        p.playRepliesOn("")
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val sink = EspHomeLog.sink
        EspHomeLog.sink = EspHomeLog.Sink { _, _, msg, _ -> lines += msg }
        try {
            nothingToSet("this panel")
            p.entities().single { it.objectId == "reply_speaker" }.command(ProtoMessage(ProtoWriter().string(2, "kitchen_speaker").toByteArray()))
        } finally {
            EspHomeLog.sink = sink
        }
        assertEquals("not a media player", "", prefs.replySpeaker)
        for (name in listOf("After a question", "Extra wait after a reply", "Play replies on")) {
            assertTrue("$name: the Log says so: $lines", lines.any { it.startsWith("$name: ") && it.endsWith("Nothing changed") })
        }
        speaker("media_player.den", PLAYS)
        nothingToSet("Home Assistant hasn't said what it is")
        link.players = listOf("tv" to "", "den" to "", "sonos" to "sonos").joinToString { (id, from) ->
            """["media_player.$id", "The $id", "", false, "One", [], ${if (id == "tv") 1 else PLAYS}, [], "$from"]"""
        }
        speaker("media_player.tv", 1)
        until("it can't play") { "Pick another" in repliesLine(p) }
        nothingToSet("a TV that can't play")
        speaker("media_player.sonos", PLAYS)
        until("ready") { "The sonos" in repliesLine(p) }
        pick(DONE)
        wait(3f)
        assertEquals("a Sonos never shows when it's done", AfterQuestion.TAP, prefs.replyAfter)
        assertEquals("1.0 s", wait.shownState())
        pick(LENGTH)
        assertEquals(LENGTH, select.shownState())
        assertEquals("its own wait to start with", "2.0 s", wait.shownState())
        wait(9f)
        assertEquals("the longest", "5.0 s", wait.shownState())
        speaker("media_player.den", PLAYS)
        until("ready") { "The den" in repliesLine(p) }
        assertEquals("another speaker starts with a tap", TAP, select.shownState())
        pick(DONE)
        assertEquals(DONE, select.shownState())
        assertEquals("1.0 s", wait.shownState())
        p.stop()
        p.close()
    }

    /** What the settings page says about the speaker. */
    private fun repliesLine(p: AssistPane): String {
        fun all(items: List<SettingsItem>): List<SettingsItem> = items.flatMap { if (it is SettingsItem.Group) all(it.items) else listOf(it) }
        return all(AssistDefinition(PanePrefs(app).paneFile("assist")).settings(p).single().items)
            .filterIsInstance<SettingsItem.Info>().single { it.copyKey == "replies-status" }.detail()
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done()) { check(System.currentTimeMillis() < end) { "never: $what" }; Thread.sleep(5) }
    }

    @Test
    fun anErrorLetsTheMusicGoOnToo() {
        speaker.playing = true
        val p = pane()
        p.dispatch(VoiceEvent.Listening)
        p.dispatch(VoiceEvent.Error("boom"))
        assertEquals(1, speaker.resumes)
        assertEquals(PanelEvent.SpeakerClaimed(false, AssistPane.OWNER), events.last())
    }

    @Test
    fun musicThatWasNotPlayingIsNotResumed() {
        val p = pane()
        p.dispatch(VoiceEvent.Listening)
        p.dispatch(VoiceEvent.Idle)
        assertEquals(0, speaker.pauses)
        assertEquals(0, speaker.resumes)
    }

    @Test
    fun anAnnouncementKeepsTheSpeakerAndTheMusicAlone() {
        speaker.playing = true
        speaker.announcing = true
        val p = pane()
        p.dispatch(VoiceEvent.Listening)
        p.dispatch(VoiceEvent.Idle)
        assertEquals(0, speaker.pauses)
        assertEquals(
            listOf<PanelEvent>(
                PanelEvent.SpeakerClaimed(true, AssistPane.OWNER),
                PanelEvent.SpeakerClaimed(false, AssistPane.OWNER),
            ),
            events,
        )
    }

    @Test
    fun thinkingAndTextsChangeNothingOnTheSpeaker() {
        speaker.playing = true
        val p = pane()
        p.dispatch(VoiceEvent.Thinking)
        p.dispatch(VoiceEvent.Heard("hello"))
        assertEquals(0, speaker.pauses)
        assertTrue(events.isEmpty())
    }

    @Test
    fun aThrowingOverlayDoesNotStopTheSpeakerFromBeingReleased() {
        val p = pane { throw IllegalStateException("overlay") }
        p.dispatch(VoiceEvent.Thinking)
        p.dispatch(VoiceEvent.Idle)
        assertEquals(listOf<PanelEvent>(PanelEvent.SpeakerClaimed(false, AssistPane.OWNER)), events)
    }

    @Test
    fun everyEventReachesTheVoiceOverlay() {
        val p = pane()
        p.dispatch(VoiceEvent.WakeDetected)
        p.dispatch(VoiceEvent.Heard("hi"))
        assertEquals(listOf(VoiceEvent.WakeDetected, VoiceEvent.Heard("hi")), heard)
    }

    // ---- the wake sound

    @Test
    fun theWakeChimePlaysWhenWakeSoundIsOn() {
        pane().dispatch(VoiceEvent.WakeDetected)
        assertEquals(1, chimes)
    }

    @Test
    fun noWakeChimeWhenWakeSoundIsOffOrOnTheFollowUp() {
        val p = pane()
        prefs.wakeSound = false
        p.dispatch(VoiceEvent.WakeDetected)
        prefs.wakeSound = true
        p.dispatch(VoiceEvent.Listening)
        assertEquals(0, chimes)
    }

    @Test
    fun theTimerChimePlaysUnlessTimerSoundIsOff() {
        val begun = ArrayList<Int>()
        val output = object : AudioOutput {
            override fun begin(rate: Int, width: Int, channels: Int) { begun += rate }
            override fun heard(onHeard: () -> Unit) = onHeard()
            override fun write(pcm: ByteArray) {}
            override fun end(onDone: () -> Unit) {}
            override fun cancel() {}
        }
        val p = pane()
        assertEquals("no sound of its own to wait for", 0L, p.timerChime(output))
        assertEquals("the built-in chime, with no sound added", listOf(Chimes.RATE), begun)
        var heard = 0
        p.timerChime(output) { heard++ }
        assertEquals(1, heard)
        prefs.timerSound = false
        p.timerChime(output) { heard++ }
        prefs.timerSound = true
        assertEquals(2, begun.size)
        assertEquals("nobody hears a sound that is off", 1, heard)
    }

    @Test
    fun aRestartedPanelPlaysTheSoundsItKept() {
        val kept = java.io.File(app.filesDir, "sounds").apply { mkdirs() }
        java.io.File(kept, "wake.wav").writeBytes(ChimeSound(16_000, ByteArray(3_200)).toWav())
        java.io.File(kept, "timer.wav").writeBytes(ChimeSound(22_050, ByteArray(4_410)).toWav())
        prefs.wakeSoundUrl = "http://homeassistant.local/wake.wav"
        prefs.timerSoundUrl = "http://homeassistant.local/timer.wav"
        val p = started()
        // Read in the background.
        val until = System.currentTimeMillis() + 10_000
        while ((p.wakeSound.sound == null || p.timerSound.sound == null) && System.currentTimeMillis() < until) Thread.sleep(10)

        p.dispatch(VoiceEvent.WakeDetected)
        assertEquals(listOf<Int?>(16_000), wakeSounds.map { it?.rate })

        // Clearing one from Home Assistant leaves the other.
        val e = p.entities().associateBy { it.objectId }
        assertEquals("http://homeassistant.local/timer.wav", e.getValue("timer_sound_url").shownState())
        e.getValue("wake_sound_url").command(ProtoMessage(ProtoWriter().string(2, "").toByteArray()))
        assertNull(p.wakeSound.sound)
        assertNotNull(p.timerSound.sound)

        val rates = ArrayList<Int>()
        val length = p.timerChime(object : AudioOutput {
            override fun begin(rate: Int, width: Int, channels: Int) {
                rates += rate
                // The sound changes just as it starts to play.
                e.getValue("timer_sound_url").command(ProtoMessage(ProtoWriter().string(2, "").toByteArray()))
            }
            override fun write(pcm: ByteArray) {}
            override fun end(onDone: () -> Unit) {}
            override fun cancel() {}
        })
        assertNull(p.timerSound.sound)
        assertEquals(listOf(22_050), rates)
        assertEquals("the repeats wait for the sound that played", 100L, length)
    }

    // ---- settings

    @Test
    fun settingsReachTheEngine() {
        val p = started()
        prefs.micMuted = true
        p.onEvent(PanelEvent.SettingChanged("mic_muted"))
        prefs.micGain = 2.5f
        p.onEvent(PanelEvent.SettingChanged("mic_gain"))
        prefs.wakeCutoff = 0.8f
        p.onEvent(PanelEvent.SettingChanged("wake_cutoff"))
        assertEquals(0.8f, input.threshold)
        prefs.wakeWord = "alexa"
        p.onEvent(PanelEvent.SettingChanged("wake_word"))
        assertEquals(listOf(true), input.muted)
        assertEquals(listOf(2.5f), input.gains)
        assertEquals(listOf(listOf("alexa")), input.active)
        assertEquals("a new word starts at its own cutoff", 0.9f, input.threshold)
    }

    @Test
    fun aLegacyWordUsesOpenWakeWordsThreshold() {
        val p = started()
        prefs.wakeThreshold = 0.6f
        prefs.wakeWord = "hey_jarvis_v0.1"
        p.onEvent(PanelEvent.SettingChanged("wake_word"))
        assertEquals(0.6f, input.threshold)
        prefs.wakeThreshold = 0.7f
        p.onEvent(PanelEvent.SettingChanged("wake_threshold"))
        assertEquals(0.7f, input.threshold)
    }

    @Test
    fun clearingTheWakeWordDeactivatesEveryWakeWord() {
        val p = started()
        prefs.wakeWord = ""
        p.onEvent(PanelEvent.SettingChanged("wake_word"))
        assertEquals(listOf(emptyList<String>()), input.active)
    }

    @Test
    fun otherSettingsAndEventsAreIgnored() {
        val p = started()
        p.onEvent(PanelEvent.SettingChanged("zoom"))
        p.onEvent(PanelEvent.SettingChanged(null))
        p.onEvent(PanelEvent.SpeakerClaimed(true))
        assertTrue(input.muted.isEmpty() && input.gains.isEmpty() && input.active.isEmpty())
    }

    // ---- two wake words (#5422)

    @Test
    fun anUpdatedPanelReportsItsOneWordAndStoresNothingNew() {
        prefs.wakeWord = "alexa"
        prefs.wakeCutoff = 0.7f
        val before = app.getSharedPreferences("kiosk", 0).all.toMap()
        val p = started()
        assertEquals(listOf("alexa", ""), created!!.second)
        assertEquals(2, created!!.first.maxActiveWords)
        assertEquals("nothing written, nothing asked of Home Assistant", before to 0, app.getSharedPreferences("kiosk", 0).all.toMap() to reconnects)
        assertEquals("Listening for “Alexa”", AssistDefinition.status(false, p.wakeWords[0], null, p.wakeWords[1]))
    }

    @Test
    fun aSecondWordFromHomeAssistantIsStoredAndTheFirstKeepsItsThreshold() {
        val p = started()
        prefs.wakeCutoff = 0.8f
        created!!.third(listOf("hey_jarvis", "okay_nabu"))
        assertEquals(listOf("hey_jarvis", "okay_nabu"), p.wakeWords)
        assertEquals(0.8f, prefs.threshold)
        p.onEvent(PanelEvent.SettingChanged("wake_word_2"))
        assertEquals(listOf("hey_jarvis", "okay_nabu"), input.active.last())
        p.stop()
        started()
        assertEquals("and it's there after a restart", listOf("hey_jarvis", "okay_nabu"), created!!.second)
        created!!.third(listOf("", "okay_nabu"))
        p.onEvent(PanelEvent.SettingChanged("wake_word"))
        assertEquals(listOf("", "okay_nabu"), p.wakeWords)
        created!!.third(listOf("hey_jarvis", ""))
        assertFalse("none leaves no trace", app.getSharedPreferences("kiosk", 0).contains("wake_word_2"))
    }

    @Test
    fun aPanelThatListensForOneNeverGivesTheEngineTwo() {
        maxWakeWords = 1
        prefs.setWakeWords("hey_jarvis", "okay_nabu") // settings from a panel that can
        val p = started()
        assertEquals(1, created!!.first.maxActiveWords)
        assertEquals(listOf("hey_jarvis", ""), created!!.second)
        p.onEvent(PanelEvent.SettingChanged("wake_word"))
        assertEquals(listOf("hey_jarvis"), input.active.last())
    }

    @Test
    fun oneWordThatMayBeEitherSelectsReachesTheEngineAsItWasStored() {
        for (max in listOf(1, 2)) {
            maxWakeWords = max
            val p = started()
            created!!.third(listOf("alexa", "alexa"))
            assertEquals(listOf("alexa", ""), p.wakeWords)
            p.stop()
            started().stop()
            assertEquals(listOf("alexa", "alexa"), created!!.second)
        }
    }

    // ---- lifecycle

    @Test
    fun startBuildsTheEngineFromTheStoredSettingsAndStartsItMutedOrNot() {
        prefs.micGain = 1.5f
        prefs.wakeWord = "alexa"
        prefs.wakeCutoff = 0.85f
        prefs.micMuted = true
        started()
        val (cfg, word, _) = created!!
        assertEquals(1.5f, cfg.micGain)
        assertEquals(0.85f, cfg.threshold)
        assertEquals(listOf("alexa", ""), word)
        assertEquals(listOf(true), input.starts)
        assertNotNull(input.controller)
    }

    @Test
    fun thePickedWakeWordIsStored() {
        started()
        created!!.third(listOf("okay_nabu", ""))
        assertEquals("okay_nabu", prefs.wakeWord)
    }

    // ---- update from openWakeWord (0.4)

    private fun savedBy04(model: String?, threshold: Float?) {
        val sp = app.getSharedPreferences("kiosk", 0).edit()
        if (model != null) sp.putString("wake_model", model)
        if (threshold != null) sp.putFloat("wake_threshold", threshold)
        sp.apply()
    }

    @Test
    fun theWordSavedBy04MovesToItsMicroWakeWordModelAtItsOwnCutoff() {
        for ((saved, id, cutoff) in listOf(
            Triple("hey_jarvis_v0.1.tflite", "hey_jarvis", 0.97f),
            Triple("alexa_v0.1.tflite", "alexa", 0.9f),
            Triple("hey_mycroft_v0.1.tflite", "hey_mycroft", 0.95f),
        )) {
            app.getSharedPreferences("kiosk", 0).edit().clear().commit()
            savedBy04(saved, 0.6f)
            created = null
            started()
            assertEquals(saved, listOf(id, ""), created!!.second)
            assertEquals("the 0.4 threshold was on openWakeWord's scale", cutoff, created!!.first.threshold)
            assertEquals(saved, saved, app.getSharedPreferences("kiosk", 0).getString("wake_model", null))
        }
    }

    @Test
    fun aNewPanelListensForHeyJarvis() {
        started()
        assertEquals(listOf("hey_jarvis", ""), created!!.second)
        assertEquals(0.97f, created!!.first.threshold)
    }

    @Test
    fun aCustomOpenWakeWordModelSavedBy04StaysOnOpenWakeWord() {
        savedBy04("my_word_v2.tflite", 0.6f)
        started()
        assertEquals(listOf("my_word_v2", ""), created!!.second)
        assertEquals(0.6f, created!!.first.threshold)
    }

    @Test
    fun noWakeWordSavedBy04StaysOff() {
        savedBy04("", null)
        started()
        assertEquals(listOf("", ""), created!!.second)
    }

    @Test
    fun stopStopsTheEngine() {
        started().stop()
        assertEquals(1, input.stops)
    }

    @Test
    fun localEngineErrorsShowAsLocalVoiceErrorsWithoutReleasingActiveRun() {
        val p = started()
        speaker.playing = true
        p.dispatch(VoiceEvent.Listening)
        events.clear()
        heard.clear()
        input.onError!!("no microphone")
        assertEquals(VoiceEvent.Error("no microphone", local = true), heard.single())
        assertTrue("local error does not release speaker", events.isEmpty())
        assertEquals("music stays paused", 0, speaker.resumes)
        assertEquals("satellite stays listening", "Listening", p.satellite)
    }

    /**
     * #210 review: voice turned off in the middle of a run ends the run. Its Idle resumes the music it
     * paused and lets go of the speaker; nothing else would, with the watchdog gone.
     */
    @Test
    fun turnedOffMidRunItResumesTheMusicAndLetsGoOfTheSpeaker() {
        val p = started()
        val server = ApiServer(0, { identity }, emptyList(), null as dev.glassworks.esphome.NoiseKeys?, java.net.InetAddress.getLoopbackAddress())
        p.bind(server)
        server.start()
        try {
            java.net.Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort).use { s ->
                // As Home Assistant: hello, then subscribe to the voice assistant.
                val out = s.getOutputStream()
                out.write(frame(dev.glassworks.esphome.Msg.HELLO_REQUEST, ProtoWriter().string(1, "Home Assistant 2026.11.0").uint32(2, 1).uint32(3, 10).toByteArray()))
                out.write(frame(dev.glassworks.esphome.Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, true).toByteArray()))
                out.flush()
                val c = input.controller!!
                val end = System.currentTimeMillis() + 5_000
                while (!c.isSubscribed && System.currentTimeMillis() < end) Thread.sleep(10)
                assertTrue("Home Assistant subscribed", c.isSubscribed)
                speaker.playing = true
                assertTrue("a run started", c.onWakeWord("hey jarvis"))
                assertEquals(1, speaker.pauses)
                assertEquals(PanelEvent.SpeakerClaimed(true, AssistPane.OWNER), events.last { it is PanelEvent.SpeakerClaimed })

                p.stop() // voice turned off while it listens

                assertEquals("the music plays again", 1, speaker.resumes)
                assertEquals(PanelEvent.SpeakerClaimed(false, AssistPane.OWNER), events.last { it is PanelEvent.SpeakerClaimed })
            }
        } finally {
            server.stop()
        }
    }

    /**
     * #5333: a finished timer shows and the wake word is heard. No chime, no overlay, no music paused, no Listening, nothing
     * sent to Home Assistant; then the next one runs.
     */
    @Test
    fun aWakeWordThatDismissedATimerIsNotHeardAnywhere() {
        val p = started()
        var timer = true
        p.wakeWordTaken = { timer.also { timer = false } }
        val sent = java.util.Collections.synchronizedList(ArrayList<Int>())
        val server = ApiServer(0, { identity }, emptyList(), null as dev.glassworks.esphome.NoiseKeys?, java.net.InetAddress.getLoopbackAddress())
        p.bind(server)
        server.start()
        try {
            java.net.Socket(java.net.InetAddress.getLoopbackAddress(), server.localPort).use { s ->
                val out = s.getOutputStream()
                out.write(frame(dev.glassworks.esphome.Msg.HELLO_REQUEST, ProtoWriter().string(1, "Home Assistant 2026.12.0").uint32(2, 1).uint32(3, 10).toByteArray()))
                out.write(frame(dev.glassworks.esphome.Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, true).toByteArray()))
                out.flush()
                val c = input.controller!!
                val end = System.currentTimeMillis() + 5_000
                while (!c.isSubscribed && System.currentTimeMillis() < end) Thread.sleep(10)
                assertTrue("Home Assistant subscribed", c.isSubscribed)
                speaker.playing = true
                val reader = Thread {
                    val i = s.getInputStream()
                    fun varint(): Int { var r = 0; var n = 0; while (true) { val b = i.read(); if (b < 0) throw java.io.EOFException(); r = r or ((b and 0x7F) shl n); if (b < 0x80) return r; n += 7 } }
                    runCatching { while (i.read() == 0) { val size = varint(); sent += varint(); repeat(size) { i.read() } } }
                }.apply { isDaemon = true; start() }

                assertFalse(c.onWakeWord("hey jarvis"))
                assertEquals(emptyList<VoiceEvent>(), heard)
                assertEquals(emptyList<PanelEvent>(), events)
                assertEquals(0, chimes)
                assertEquals(0, speaker.pauses)
                assertEquals("Idle", p.satellite)

                assertTrue("the next one runs", c.onWakeWord("hey jarvis"))
                assertEquals(1, chimes)
                assertEquals("Listening", p.satellite)
                val until = System.currentTimeMillis() + 5_000
                while (dev.glassworks.esphome.Msg.VOICE_ASSISTANT_REQUEST !in sent && System.currentTimeMillis() < until) Thread.sleep(10)
                assertEquals("one run asked for: $sent", 1, sent.count { it == dev.glassworks.esphome.Msg.VOICE_ASSISTANT_REQUEST })
                s.close()
                reader.join(5_000)
            }
        } finally {
            server.stop()
        }
    }

    private val identity = DeviceIdentity(
        name = "test", friendlyName = "Test", macAddress = "02:00:00:00:00:01", esphomeVersion = "x",
        compilationTime = "x", manufacturer = "x", model = "x", voiceFeatures = 0,
    )

    private fun frame(type: Int, payload: ByteArray): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        fun varint(v: Int) { var x = v; while (x >= 0x80) { o.write((x and 0x7F) or 0x80); x = x ushr 7 }; o.write(x) }
        o.write(0); varint(payload.size); varint(type); o.write(payload)
        return o.toByteArray()
    }

    /** The library's controller plays through the core's player (#152: AssistPane's adapter), and hears its end and its stop. */
    @Test
    fun anAnnouncementPlaysOnTheCoresPlayerAndItsEndAndStopGetThrough() {
        val p = started()
        val server = dev.glassworks.esphome.ApiServer(0, { identity }, emptyList(), psk = null)
        p.bind(server)
        server.voice!!.onAnnounce("http://homeassistant.local:8123/api/tts_proxy/a.mp3", "Dinner is ready", "", false)
        assertEquals(listOf(listOf("http://homeassistant.local:8123/api/tts_proxy/a.mp3")), played)
        assertEquals(VoiceEvent.Speaking, heard.last())
        playDone!!(true)
        assertEquals(VoiceEvent.Idle, heard.last())
        server.voice!!.onAnnounce("http://homeassistant.local:8123/api/tts_proxy/b.mp3", "Again", "", false)
        assertEquals(0, playerStops)
        p.cancel()
        assertEquals(1, playerStops)
    }

    /** The overlay's orb reads VoiceLevels.mic, which the engine now reports through onMicLevel (#152). */
    @Test
    fun theMicrophoneLevelReachesTheOverlay() {
        started()
        input.onMicLevel!!.invoke(0.4f)
        assertEquals(0.4f, VoiceLevels.mic)
        input.onMicLevel!!.invoke(0f)
        assertEquals(0f, VoiceLevels.mic)
    }

    @Test
    fun turnedOffAndOnAgainItTakesTheServerAndClearsTheTimers() {
        val p = started()
        val server = ApiServer(0, { error("unused") }, emptyList(), null as ByteArray?)
        p.bind(server)
        val first = server.voice
        assertNotNull(first)
        p.stop() // voice turned off while the server runs
        assertNull(server.voice)
        assertEquals("the board stops showing timers nobody reports", PanelEvent.TimersChanged(emptyList()), events.last())
        created = null
        events.clear()
        p.start() // and on again: no bind() this time
        assertNotNull("a new engine", created)
        assertNotNull(server.voice)
        assertTrue("a new controller", server.voice !== first)
        p.stop()
        p.stop() // the panel stopping too: nothing more to clear
        assertEquals(listOf(PanelEvent.TimersChanged(emptyList())), events)
    }

    @Test
    fun neverStartedTheEntitiesStayAndNothingRuns() {
        val p = pane().also { panes += it }
        assertNull(created)
        assertEquals(
            listOf("mute_microphone", "wake_sound", "voice_overlay", "mic_gain", "wake_word_threshold", "voice_status", "custom_wake_word_url", "timer_sound", "wake_sound_url", "timer_sound_url", "reply_speaker", "reply_after_question", "reply_extra_wait"),
            p.entities().map { it.objectId },
        )
        prefs.micMuted = true
        p.onEvent(PanelEvent.SettingChanged("mic_muted"))
        p.cancel()
        val server = ApiServer(0, { error("unused") }, emptyList(), null as ByteArray?)
        p.bind(server)
        assertNull(server.voice)
    }

    @Test
    fun theVoiceEntitiesWriteTheSettings() {
        val e = pane().entities().associateBy { it.objectId }
        e.getValue("mute_microphone").command(ProtoMessage(ProtoWriter().bool(2, true).toByteArray()))
        assertTrue(prefs.micMuted)
        e.getValue("wake_sound").command(ProtoMessage(ProtoWriter().bool(2, false).toByteArray()))
        assertFalse(prefs.wakeSound)
        e.getValue("mic_gain").command(ProtoMessage(ProtoWriter().float(2, 3f).toByteArray()))
        assertEquals(3f, prefs.micGain)
        e.getValue("wake_word_threshold").command(ProtoMessage(ProtoWriter().float(2, 0.8f).toByteArray()))
        assertEquals(0.8f, prefs.threshold)
        assertEquals("a microWakeWord word's cutoff, not openWakeWord's threshold", 0.5f, prefs.wakeThreshold)
    }

    @Test
    fun bindForwardsSubscriptionsToTheController() {
        val p = started()
        val server = ApiServer(0, { error("unused") }, emptyList(), null as ByteArray?)
        p.bind(server)
        val voice = checkNotNull(server.voice)
        assertTrue(voice is dev.glassworks.esphome.VoiceSubscriptionHandler)
        voice.onSubscribe(true)
        assertTrue(checkNotNull(input.controller).isSubscribed)
        voice.onSubscribe(false)
        assertFalse(checkNotNull(input.controller).isSubscribed)
    }

    @Test
    fun stopTakesTheControllerBackFromTheServer() {
        val p = started()
        val server = ApiServer(0, { error("unused") }, emptyList(), null as ByteArray?)
        p.bind(server)
        p.stop()
        assertNull(server.voice)
    }

    @Test
    fun stopLeavesAVoiceHandlerItDidNotSet() {
        val p = started()
        val server = ApiServer(0, { error("unused") }, emptyList(), null as ByteArray?)
        p.bind(server)
        val other = started()
        other.bind(server)
        val later = checkNotNull(server.voice)
        p.stop()
        assertSame("the handler bound later stays", later, server.voice)
    }

    // ---- timers

    private fun handler(p: AssistPane) = ApiServer(0, { error("unused") }, emptyList(), null as ByteArray?).let {
        p.bind(it)
        checkNotNull(it.voice)
    }

    private fun TimersPane.call(name: String, id: String) {
        val action = entities().single { it.objectId == name } as ApiAction
        assertNull(action.invoke(ActionCall(action, mapOf("timer_id" to id), false)))
    }

    private var elapsed = 10_000L
    private fun restart(): AssistPane {
        panes.lastOrNull()?.close()
        return pane().also { it.clock = { elapsed }; panes += it; it.start() }
    }
    private val queued = mutableListOf<() -> Unit>()
    private var stops = 0
    private fun withBoard(wake: () -> Unit = {}, test: (TimersPane) -> Unit) {
        TimerBoard.reset()
        val board = TimersPane(
            TimerChimes({ _, _ -> CompletableFuture<Unit>() }, { queued += it; 0 }, { stops++ }),
            ui = { it() }, wakeScreen = wake, screenChanged = {}, screenUsed = {}, screenOn = { true },
        )
        onPanelEvent = board::onEvent
        try {
            test(board)
        } finally {
            onPanelEvent = {}
            board.stop()
            TimerBoard.reset()
        }
    }

    @Test
    fun aStopWhileVoiceIsOffSurvivesTurningItOnAgain() = withBoard { board ->
        val p = restart()
        handler(p).onTimer(TimerEventType.FINISHED, "tea", "Tea", 60, 0, false)
        p.stop()
        TimerBoard.dismissFinished()
        p.start()
        assertEquals(1, queued.size)
        handler(p).onTimer(TimerEventType.FINISHED, "rice", "Rice", 90, 0, false)
        p.stop()
        board.call("dismiss_timer", "rice")
        p.start()
        assertEquals(2, queued.size)
        assertTrue(TimerBoard.done.isEmpty())
        p.stop()
        restart()
        assertEquals(2, queued.size)
    }

    @Test
    fun aSingleChimeCoversOldAndRecentTimersRestoredTogether() {
        val first = restart()
        val ha = handler(first)
        ha.onTimer(TimerEventType.STARTED, "tea", "Tea", 60, 60, true)
        ha.onTimer(TimerEventType.STARTED, "rice", "Rice", 3700, 3700, true)
        first.stop()
        elapsed += 3_710_000
        withBoard { board ->
            val p = restart()
            assertEquals(listOf("tea", "rice"), TimerBoard.done.map { it.id })
            assertEquals(1, queued.size)
            queued.single()()
            board.call("dismiss_timer", "rice")
            assertTrue(TimerBoard.done.single().silenced)
            assertEquals(1, stops)
            p.stop()
        }
        withBoard {
            restart()
            assertTrue(TimerBoard.done.isEmpty())
        }
    }

    @Test
    fun aQueuedChimeSurvivesAnUpdateAndTheFirstHeardChimeRetiresIt() {
        withBoard {
            val p = restart()
            handler(p).onTimer(TimerEventType.FINISHED, "t", "Tea", 60, 0, false)
            assertEquals(1, queued.size)
            p.stop()
        }
        elapsed += 750
        withBoard {
            val p = restart()
            assertEquals(750L, TimerBoard.done.single().missedByMs)
            assertEquals(2, queued.size)
            queued.last()()
            p.stop()
        }
        withBoard {
            restart()
            assertTrue(TimerBoard.done.isEmpty())
            assertEquals(2, queued.size)
        }
    }

    @Test
    fun aLocalFinishThatTimedOutWithoutSoundIsStillMissedAfterRestart() {
        val first = restart()
        handler(first).onTimer(TimerEventType.STARTED, "t", "Tea", 30, 30, true)
        first.stop()
        elapsed += 35_000
        withBoard {
            val p = restart()
            val done = TimerBoard.done.single()
            assertEquals(5_000L, done.missedByMs)
            assertTrue(TimerBoard.expire(done.at + TimerBoard.DONE_HOLD_MS))
            p.stop()
        }
        elapsed += 60_000
        withBoard {
            val p = restart()
            assertEquals(65_000L, TimerBoard.done.single().missedByMs)
            assertEquals(2, queued.size)
            it.call("silence_timer", "t")
            p.stop()
        }
        withBoard {
            restart()
            assertTrue(TimerBoard.done.isEmpty())
            assertEquals(2, queued.size)
        }
    }

    @Test
    fun aLateAudioCallbackCannotAcknowledgeTheNextTimer() {
        withBoard {
            val p = restart()
            val ha = handler(p)
            ha.onTimer(TimerEventType.FINISHED, "t", "Tea", 60, 0, false)
            ha.onTimer(TimerEventType.FINISHED, "r", "Rice", 60, 0, false)
            queued.first()()
            p.stop()
        }
        withBoard {
            restart()
            assertEquals(listOf("r"), TimerBoard.done.map { it.id })
        }
    }

    @Test
    fun withTimerSoundOffTheFinishMustBeShownBeforeItCanBeForgotten() {
        prefs.timerSound = false
        withBoard {
            val p = restart()
            handler(p).onTimer(TimerEventType.FINISHED, "t", "Tea", 60, 0, false)
            assertTrue(queued.isEmpty())
            p.stop()
        }
        withBoard {
            val p = restart()
            assertTrue(TimerBoard.done.single().silenced)
            assertTrue(queued.isEmpty())
            checkNotNull(TimerBoard.onShown)(listOf("t"))
            p.stop()
        }
        withBoard {
            restart()
            assertTrue(TimerBoard.done.isEmpty())
        }
    }

    @Test
    fun aTapDuringRestoreStopsTheChimeEvenBeforeTheTimersPaneStarts() {
        val p = restart()
        handler(p).onTimer(TimerEventType.STARTED, "t", "Tea", 30, 30, true)
        p.stop()
        elapsed += 40_000
        withBoard(wake = { TimerBoard.dismissFinished() }) {
            val second = restart()
            assertEquals(1, queued.size)
            assertEquals(1, stops)
            second.stop()
        }
        withBoard {
            restart()
            assertEquals(1, queued.size)
            assertTrue(TimerBoard.done.isEmpty())
        }
    }

    @Test
    fun stoppedInAnotherRoomWhileCountingOrDuringGrace() = withBoard { board ->
        board.start()
        val p = restart()
        val ha = handler(p)
        for (id in listOf("a", "b", "c", "d")) ha.onTimer(TimerEventType.STARTED, id, "Tea", 30, 30, true)
        board.call("dismiss_timer", "a")
        board.call("silence_timer", "b")
        elapsed += 31_000
        board.call("dismiss_timer", "c")
        board.call("silence_timer", "d")
        p.stop()
        elapsed += 2_000
        val second = handler(restart())
        for (id in listOf("a", "b", "c", "d")) second.onTimer(TimerEventType.FINISHED, id, "Tea", 30, 0, false)
        assertTrue(queued.isEmpty())
        assertEquals(listOf("b", "d"), TimerBoard.done.map { it.id })
        assertTrue(TimerBoard.done.all { it.silenced })
        assertTrue(TimerBoard.timers.isEmpty())
    }

    @Test
    fun homeAssistantFinishingDuringGraceKeepsTheNormalDoneScreen() {
        var elapsed = 10_000L
        var chimes = 0
        val board = TimersPane(
            TimerChimes({ _, _ -> CompletableFuture<Unit>() }, { chimes++; 0 }, {}),
            ui = { it() }, wakeScreen = {}, screenChanged = {}, screenUsed = {}, screenOn = { true },
        )
        TimerBoard.reset()
        try {
            onPanelEvent = board::onEvent
            val ha = handler(started().apply { clock = { elapsed } })
            ha.onTimer(TimerEventType.STARTED, "t1", "Tea", 60, 5, true)
            elapsed += 6_000
            ha.onTimer(TimerEventType.FINISHED, "t1", "Tea", 60, 0, false)
            assertEquals(1, chimes)
            val text = TimerTexts.done(TimerBoard.done, TimerBoard.timers, elapsed)
            assertEquals(TimerTexts.DoneTexts("Timer done", "Tea", "1-minute timer", ""), text)
        } finally {
            onPanelEvent = {}
            board.stop()
            TimerBoard.reset()
        }
    }

    @Test
    fun thePanelRingsOfflineAndIgnoresALateFinishAfterATap() = localAlarm { _, played ->
        TimerBoard.dismissFinished()
        assertEquals(listOf("chime", "stop"), played)
    }

    @Test
    fun theBlueprintCanSilenceAndDismissALocalAlarmByItsHomeAssistantId() = localAlarm { board, played ->
        board.call("silence_timer", "t1")
        assertTrue(TimerBoard.done.single().silenced)
        assertEquals(listOf("chime", "stop"), played)
        board.call("dismiss_timer", "t1")
        assertTrue(TimerBoard.done.isEmpty())
    }

    private fun localAlarm(dismiss: (TimersPane, List<String>) -> Unit) {
        val elapsed = AtomicLong(10_000L)
        val finished = CountDownLatch(1)
        val played = mutableListOf<String>()
        val board = TimersPane(
            TimerChimes({ _, _ -> CompletableFuture<Unit>() }, { played += "chime"; 0 }, { played += "stop" }),
            ui = { it() }, wakeScreen = {}, screenChanged = {}, screenUsed = {}, screenOn = { true },
        )
        TimerBoard.reset()
        board.start()
        try {
            onPanelEvent = {
                board.onEvent(it)
                if (it is PanelEvent.TimersChanged && it.timers.isEmpty()) finished.countDown()
            }
            val ha = handler(started().apply { clock = elapsed::get })
            ha.onSubscribe(true)
            ha.onTimer(TimerEventType.STARTED, "t1", "Tea", 30, 1, true)
            ha.onSubscribe(false)
            elapsed.addAndGet(3_000)
            assertTrue("the scheduled alarm ran offline", finished.await(8, TimeUnit.SECONDS))
            assertEquals("Tea", TimerBoard.done.single().name)
            assertTrue(TimerBoard.timers.isEmpty())
            ha.onSubscribe(true)
            dismiss(board, played)
            ha.onTimer(TimerEventType.FINISHED, "t1", "Tea", 30, 0, false)
            assertEquals(1, played.count { it == "chime" })
            assertTrue(TimerBoard.done.isEmpty())
        } finally {
            onPanelEvent = {}
            board.stop()
            TimerBoard.reset()
        }
    }

    @Test
    fun changingAnotherTimerDoesNotGiveTheFirstOneItsTimeBack() {
        var elapsed = 10_000L
        val p = started().apply { clock = { elapsed } }
        val ha = handler(p)
        ha.onTimer(TimerEventType.STARTED, "t1", "Tea", 30, 30, true)
        elapsed += 19_000
        ha.onTimer(TimerEventType.STARTED, "t2", "Rice", 60, 60, true)
        assertEquals(listOf(11, 60), (events.last() as PanelEvent.TimersChanged).timers.map { it.secondsLeft })
    }

    @Test
    fun anAppRestartRecoversTheMissedTimerOnceAndKeepsTheOtherDeadline() {
        val p = restart()
        val ha = handler(p)
        ha.onTimer(TimerEventType.STARTED, "t1", "Tea", 30, 30, true)
        ha.onTimer(TimerEventType.STARTED, "t2", "Rice", 90, 90, true)
        p.stop()
        events.clear()
        elapsed += 40_000
        val second = restart()
        assertEquals(listOf("Tea"), events.filterIsInstance<PanelEvent.TimerFinished>().map { it.name })
        assertEquals(50, (events.last() as PanelEvent.TimersChanged).timers.single().secondsLeft)
        session.delivered(listOf("t1"))
        handler(second).onTimer(TimerEventType.CANCELLED, "t2", "Rice", 90, 0, false)
        second.stop()
        elapsed += 100_000
        val third = restart()
        handler(third).onTimer(TimerEventType.FINISHED, "t1", "Tea", 30, 0, false)
        assertEquals(1, events.filterIsInstance<PanelEvent.TimerFinished>().size)
    }

    @Test
    fun timerEventsFromHomeAssistantBecomePanelEvents() {
        val c = handler(started().apply { clock = { 10_000L } })
        c.onTimer(TimerEventType.STARTED, "t1", "Pasta", 600, 600, true)
        c.onTimer(TimerEventType.FINISHED, "t1", "Pasta", 600, 0, false)
        assertEquals(
            listOf<PanelEvent>(
                PanelEvent.TimersChanged(listOf(PanelTimer("t1", "Pasta", 600, 600, true, 610_000L))),
                PanelEvent.TimerFinished("Pasta", "t1", totalSeconds = 600),
                PanelEvent.TimersChanged(emptyList()),
            ),
            events,
        )
    }

    private class FakeSpeaker : SpeakerMedia {
        override var playing = false
        override var announcing = false
        var pauses = 0
        var resumes = 0
        override fun pause() { pauses++; playing = false }
        override fun resume() { resumes++; playing = true }
    }

    private class FakeInput : VoiceInput {
        override var controller: VoiceAssistantController? = null
        override var threshold = 0.5f
        override var onError: ((String) -> Unit)? = null
        override var onMicLevel: ((Float) -> Unit)? = null
        val starts = ArrayList<Boolean>()
        var stops = 0
        val muted = ArrayList<Boolean>()
        val gains = ArrayList<Float>()
        val active = ArrayList<List<String>>()
        override fun start(muted: Boolean) { starts += muted }
        override fun stop() { stops++ }
        override fun setMuted(m: Boolean) { muted += m }
        override fun setGain(g: Float) { gains += g }
        @Volatile var activeNow = emptyList<String>()
        override fun available() = WakeWords.MICRO.map { WakeWordInfo(it.id, it.phrase) }
        override fun activeIds() = activeNow
        override fun setActive(ids: List<String>) { active += ids; activeNow = ids }
    }

    private companion object {
        const val PLAYS = 512
        const val TAP = "Tap to answer"
        const val DONE = "Listen when the speaker is done"
        const val LENGTH = "Listen after the reply's length"
    }
}
