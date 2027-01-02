package dev.glassworks.device

import android.app.Application
import android.media.AudioTrack
import dev.glassworks.Glassworks
import dev.glassworks.PanelExtensions
import dev.glassworks.TimerBoard
import dev.glassworks.assist.AudioOutput
import dev.glassworks.assist.Chimes
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.MediaCommand
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.UpdateEntity
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.platform.AppBuild
import dev.glassworks.update.GithubRelease
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.PanePrefs
import dev.glassworks.s1.frame.AqaraS1Plus
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The device runs the panes the app builds from its [DeviceHost], and hands back what they left with it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeviceHostTest {
    private val app = RuntimeEnvironment.getApplication()
    private val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
    private val exec = ManualExecutor()
    private val heard = ArrayList<String>()
    private var host: DeviceHost? = null

    /** A pane with only an id. Anonymous, so PaneCatalogTest's scan of the app's panes skips it. */
    private fun named(id: String): Pane = object : Pane { override val id = id }

    private val device = PanelDevice(
        app, runtime,
        buildPanes = { h ->
            host = h
            h.cancelVoice = { heard += "cancel" }
            h.onStop { heard += "stopped" }
            listOf(named("one"), named("camera"), named("two"))
        },
        onApiHello = { _, _ -> }, exec = exec, mdns = RecordingMdns(), apiPort = 0, apiBindAddress = InetAddress.getLoopbackAddress(),
    )

    @After fun tearDown() { runCatching { device.stop() } }

    /** The real timers and notifications wired to one player, with the last sound still playing. */
    private class Speaker : AudioOutput {
        var rate = 0
        var done: (() -> Unit)? = null
        var heard: (() -> Unit)? = null
        override fun begin(rate: Int, width: Int, channels: Int) { this.rate = rate; heard = null }
        override fun heard(onHeard: () -> Unit) { heard = onHeard }
        override fun write(pcm: ByteArray) {}
        override fun end(onDone: () -> Unit) { done = onDone }
        override fun cancel() { rate = 0; done = null }
    }

    private lateinit var assist: dev.glassworks.assist.AssistPane

    private fun finishedTimer(enabled: Boolean = true, check: (Speaker, () -> Unit) -> Unit) {
        device.initEntities(DeviceIdentity("panel", "Panel", "", "test", "test", "Example", "Panel", 0))
        val speaker = Speaker()
        val panes = runtime.devicePanes(object : DeviceHost by requireNotNull(host) {
            override fun chimes() = speaker
            override fun silenceChimes() = speaker.cancel()
        })
        assist = panes.filterIsInstance<dev.glassworks.assist.AssistPane>().single()
        assertEquals("the frame says how many wake words (#5422)", runtime.frame.maxWakeWords, assist.maxWakeWords)
        val timers = panes.single { it.id == "timers" }
        val notes = panes.single { it.id == "notifications" }
        val notify = notes.entities().single { it.objectId == "notify" } as ApiAction
        PanePrefs(app).voice.timerSound = enabled
        TimerBoard.reset()
        try {
            timers.start()
            notes.start()
            timers.onEvent(PanelEvent.TimerFinished("Pasta"))
            check(speaker) {
                val args = mapOf("message" to "Front door", "title" to "", "data" to """{"priority":"high","sound":"doorbell"}""")
                notify.invoke(ActionCall(notify, args, false))
            }
        } finally {
            timers.stop()
            notes.stop()
            TimerBoard.reset()
        }
    }

    @Test fun expiringAFinishedTimerLeavesTheDoorbellPlaying() = finishedTimer { speaker, doorbell ->
        repeat(2) { exec.advance(3_000) }
        doorbell()
        assertEquals(16_000, speaker.rate)
        assertTrue(TimerBoard.expire(TimerBoard.done.single().at + TimerBoard.DONE_HOLD_MS))
        assertEquals(16_000, speaker.rate)
    }

    @Test fun dismissingASilentTimerLeavesTheDoorbellPlaying() = finishedTimer(false) { speaker, doorbell ->
        assertEquals(0, speaker.rate)
        doorbell()
        TimerBoard.dismissFinished()
        assertEquals(16_000, speaker.rate)
    }

    /** #5333, as the S1's panes are wired. */
    @Test fun theWakeWordDismissesTheTimerOnceAndStopsItsChime() = finishedTimer { speaker, _ ->
        assertEquals(Chimes.RATE, speaker.rate)
        assertTrue(assist.wakeWordTaken())
        assertEquals(0, speaker.rate)
        assertTrue(TimerBoard.done.isEmpty())
        assertEquals("the next one is Assist's", false, assist.wakeWordTaken())
    }

    @Test fun dismissingDuringTheLastTimerChimeStillStopsIt() = finishedTimer { speaker, _ ->
        repeat(2) { exec.advance(3_000) }
        assertEquals(Chimes.RATE, speaker.rate)
        TimerBoard.dismissFinished()
        assertEquals(0, speaker.rate)
    }

    /** #5424: the panel says it rings only when the player says the chime can be heard. */
    @Test fun aChimeADoorbellTakesThePlaceOfIsNotReportedAsHeard() = finishedTimer { speaker, doorbell ->
        assertNotNull("the first chime is asked about", speaker.heard)
        doorbell()
        exec.advance(3_000)
        assertEquals(16_000, speaker.rate)
        assertNull("the refused repeat asks nothing", speaker.heard)
    }

    @Test fun aTimerRepeatWaitsForTheCurrentNotificationToFinish() = finishedTimer { speaker, doorbell ->
        val stale = speaker.done!!
        doorbell()
        val notificationDone = speaker.done!!
        stale()
        exec.advance(3_000)
        assertEquals(16_000, speaker.rate)
        assertSame("the refused repeat leaves the doorbell playing", notificationDone, speaker.done)
        notificationDone()
        exec.advance(3_000)
        assertEquals(Chimes.RATE, speaker.rate)
    }

    @Implements(AudioTrack::class)
    class BrokenPlaybackHead : ShadowAudioTrack() {
        companion object { val reads = AtomicInteger() }

        @Implementation override fun getPlaybackHeadPosition(): Int {
            if (reads.incrementAndGet() == 1) error("playback head unavailable")
            return super.getPlaybackHeadPosition()
        }
    }

    @Test @Config(shadows = [BrokenPlaybackHead::class])
    fun aFailedNotificationDrainLetsTheNextTimerChimeThrough() {
        device.initEntities(DeviceIdentity("panel", "Panel", "", "test", "test", "Example", "Panel", 0))
        val chimes = PanelChimes(requireNotNull(host))
        val completions = AtomicInteger()
        fun play(output: AudioOutput) {
            val done = CountDownLatch(1)
            output.begin(16_000, 2, 1)
            output.write(ByteArray(320))
            output.end { completions.incrementAndGet(); done.countDown() }
            assertTrue("the player finished the sound", done.await(5, TimeUnit.SECONDS))
        }
        BrokenPlaybackHead.reads.set(0)
        play(chimes.notification)
        assertEquals("the first drain failed", 1, BrokenPlaybackHead.reads.get())
        play(chimes.timer)
        assertTrue("the timer reached the player", BrokenPlaybackHead.reads.get() > 1)
        assertEquals("one completion per sound", 2, completions.get())
    }

    @Test fun theDeviceRunsTheAppsPanesInOrderWithoutTheOnesTheFrameCantRun() {
        device.start()
        exec.runDue()
        assertTrue("the S1 has no camera", "camera" in host!!.cantRun)
        assertEquals(listOf("one", "two"), device.paneList().map { it.id })
        assertEquals(listOf("one", "two"), runtime.panes.map { it.id })
    }

    @Test fun overlappingStartsGiveEachExtensionHostItsOwnMicrophone() {
        fun voice() = object : Pane, VoiceMicrophone {
            override val id = "voice"
            override fun yieldMicrophone() = true
            override fun resumeMicrophone() {}
        }
        val first = voice()
        val second = voice()
        val identity = DeviceIdentity(
            name = "panel", friendlyName = "Panel", macAddress = "", esphomeVersion = "test",
            compilationTime = "test", manufacturer = "Example", model = "Panel", voiceFeatures = 0,
        )
        val received = mutableListOf<VoiceMicrophone?>()
        lateinit var replacement: PanelDevice
        val shared = object : Glassworks by runtime {
            override var panes: List<Pane>
                get() = runtime.panes
                set(value) {
                    runtime.panes = value
                    // Pause the first start at publication so the replacement finishes before it resumes.
                    if (value.singleOrNull() === first) replacement.initEntities(identity)
                }
            override val extensions = object : PanelExtensions by requireNotNull(runtime.extensions) {
                override fun panes(context: PaneContext, identity: () -> DeviceIdentity, voice: VoiceMicrophone?, homeAssistant: HomeAssistantLink): List<Pane> {
                    received += voice
                    return emptyList()
                }
            }
        }
        val original = PanelDevice(app, shared, { listOf(first) })
        replacement = PanelDevice(app, shared, { listOf(second) })
        try {
            original.initEntities(identity)
            assertEquals(listOf(second), shared.panes)
            assertEquals(listOf(second, first), received)
        } finally {
            original.stop()
            replacement.stop()
        }
    }

    /** The installed shards' update entities (#4415) are the panel's own, and their link ends with the device. */
    @Test fun theExtensionsUpdatesAreAmongTheEntitiesUntilTheDeviceStops() {
        var stopped = 0
        var given: PanelExtensions.UpdatesLink? = null
        val entity = UpdateEntity("update_shard_chime", "Chime update", get = { null }, onCommand = {})
        val shared = object : Glassworks by runtime {
            override val extensions = object : PanelExtensions by requireNotNull(runtime.extensions) {
                override fun updates(context: android.content.Context, link: PanelExtensions.UpdatesLink) = object : PanelExtensions.Updates {
                    init { given = link }
                    override fun entities() = listOf(entity)
                    override fun listed(releases: List<GithubRelease>) = Unit
                    override fun stop() { stopped++ }
                }
            }
        }
        val own = PanelDevice(app, shared, { emptyList() }, onApiHello = { _, _ -> }, exec = exec, mdns = RecordingMdns(), apiPort = 0,
            apiBindAddress = InetAddress.getLoopbackAddress())
        own.start()
        exec.runDue()
        assertTrue(entity in own.entityList())
        assertEquals("nothing is updating", false, given!!.busy())
        own.stop()
        assertEquals(1, stopped)
    }

    /** Another panel plays its assistant's reply here and has to be able to stop it (#5423). */
    @Test fun homeAssistantsStopEndsAnAnnouncementToo() {
        device.initEntities(DeviceIdentity("panel", "Panel", "", "test", "test", "Example", "Panel", 0))
        val player = device.entityList().single { it.objectId == "speaker" }
        fun send(w: ProtoWriter) = player.command(ProtoMessage(w.toByteArray()))
        // A server that takes the connection and never answers: it stays an announcement until the stop.
        java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { silent ->
            fun announcing(): Boolean { exec.runDue(); return org.robolectric.util.ReflectionHelpers.getField(device, "announcing") }
            send(ProtoWriter().bool(6, true).string(7, "http://127.0.0.1:${silent.localPort}/a.mp3").bool(8, true).bool(9, true))
            assertTrue(announcing())
            send(ProtoWriter().bool(2, true).uint32(3, MediaCommand.STOP))
            val end = System.currentTimeMillis() + 10_000
            while (announcing() && System.currentTimeMillis() < end) Thread.sleep(10)
            assertFalse(announcing())
        }
    }

    @Test fun cancellingVoiceRunsWhatThePanesLeftOnTheDevicesThread() {
        device.start()
        exec.runDue()
        device.cancelVoice()
        assertEquals("not before the device's thread runs it", emptyList<String>(), heard)
        exec.runDue()
        assertEquals(listOf("cancel"), heard)
    }

    @Test fun stoppingTheDeviceRunsWhatThePanesLeftForIt() {
        device.start()
        exec.runDue()
        device.stop()
        assertEquals(listOf("stopped"), heard)
        assertEquals(emptyList<Pane>(), runtime.panes)
    }
}
