package dev.glassworks.speaker

import android.app.Application
import dev.glassworks.pane.ChipTone
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.chipTone
import dev.glassworks.pane.chipWord
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.PanePrefs
import dev.glassworks.sendspin.SendspinPlayer.Phase
import dev.glassworks.sendspin.SendspinPlayer.Status

/** The Music page (#212): its words, and its volume. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MusicPageTest {
    @Test fun theVolumeIsSentOffTheCallingThread() {
        // CodeRabbit on #235: the slider wrote to Music Assistant's socket on the main thread.
        val app = RuntimeEnvironment.getApplication()
        val ctx = PaneContext(
            app, PanePrefs(app)::paneFile,
            DeviceIdentity("test", "Test", "02:00:00:00:00:01", "x", "x", "x", "x", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        )
        val pane = SendspinPane(ctx, haBase = { null })
        pane.player.setVolume(40)
        val queued = ArrayList<Runnable>()
        val page = SendspinDefinition(PanePrefs(app).paneFile("sendspin")) { queued += it }.settings(pane).single()
        val volume = page.items.flatMap { (it as? SettingsItem.Group)?.items ?: listOf(it) }.filterIsInstance<SettingsItem.Slider>().single()
        var answered: String? = "not yet"
        volume.save(25f) { answered = it }
        assertEquals("nothing ran on the caller's thread", 40, pane.player.volume)
        assertEquals("not yet", answered)
        queued.single().run()
        assertEquals(25, pane.player.volume)
        assertEquals(null, answered)
    }

    @Test fun volumeChangesLandInTheOrderTheyWereMade() {
        // CodeRabbit on #235: a thread per change could let an earlier volume land last.
        val app = RuntimeEnvironment.getApplication()
        val ctx = PaneContext(
            app, PanePrefs(app)::paneFile,
            DeviceIdentity("test", "Test", "02:00:00:00:00:01", "x", "x", "x", "x", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        )
        val pane = SendspinPane(ctx, haBase = { null })
        // The app's own definition, with the runtime's settings worker.
        val definition = dev.glassworks.s1.KioskApp.runtime(dev.glassworks.s1.frame.AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false)).paneDefinitions(app).single { it.id == "sendspin" }
        val volume = definition.settings(pane).single().items.flatMap { (it as? SettingsItem.Group)?.items ?: listOf(it) }.filterIsInstance<SettingsItem.Slider>().single()
        val answered = java.util.Collections.synchronizedList(ArrayList<Int>())
        val all = java.util.concurrent.CountDownLatch(50)
        repeat(50) { n -> volume.save(n.toFloat()) { answered += n; all.countDown() } }
        assertEquals(true, all.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals((0 until 50).toList(), answered.toList())
        assertEquals(49, pane.player.volume)
    }

    /** As the Overview, the sidebar and Manage read it: on, without a server, it isn't fine yet. */
    @Test fun thePaneHasNoGreenDotWithoutMusicAssistant() {
        val app = RuntimeEnvironment.getApplication()
        val ctx = PaneContext(
            app, PanePrefs(app)::paneFile,
            DeviceIdentity("test", "Test", "02:00:00:00:00:01", "x", "x", "x", "x", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        )
        val pane = SendspinPane(ctx, haBase = { null })
        fun state() = SendspinDefinition(PanePrefs(app).paneFile("sendspin")) { it.run() }.settings(pane).single().status!!()!!
        assertEquals("Not connected to Music Assistant", state().detail)
        assertEquals(ChipTone.QUIET to null, state().chipTone to state().chipWord)
        pane.setSendspin(false)
        assertEquals("nothing to wait for", ChipTone.OK, state().chipTone)
    }

    @Test fun theStatusLine() {
        assertEquals("Connected to Music Assistant · 192.0.2.30",
            SendspinDefinition.status(Status(Phase.PLAYING, serverName = "Music Assistant"), "ws://192.0.2.30:8927/sendspin"))
        assertEquals("Connected to Music Assistant", SendspinDefinition.status(Status(Phase.READY), null))
        assertEquals("Waiting for Living room MA to let the panel in", SendspinDefinition.status(Status(Phase.HELD, serverName = "Living room MA"), null))
        assertEquals("Not connected to Music Assistant", SendspinDefinition.status(Status(Phase.CLOSED), "ws://192.0.2.30:8927/sendspin"))
        // The Overview's card says so too; connected, it names the sources.
        assertEquals("Not connected to Music Assistant", SendspinDefinition.line(true, false, Status(Phase.CLOSED), null))
        assertEquals("Not connected to Music Assistant · AirPlay", SendspinDefinition.line(true, true, Status(Phase.CLOSED), null))
        assertEquals("Sendspin · Music Assistant", SendspinDefinition.line(true, false, Status(Phase.READY), null))
        assertEquals("AirPlay", SendspinDefinition.line(false, true, Status(Phase.CLOSED), null))
    }

    @Test fun theAudioLine() {
        assertEquals("FLAC · 48 kHz · stereo", SendspinDefinition.audio(Status(Phase.PLAYING, codec = "flac")))
        assertEquals("Not playing", SendspinDefinition.audio(Status(Phase.READY, codec = "flac")))
    }

    @Test fun showWhatsPlayingIsOnThePageAndOffByDefault() {
        val app = RuntimeEnvironment.getApplication()
        val ctx = PaneContext(
            app, PanePrefs(app)::paneFile,
            DeviceIdentity("test", "Test", "02:00:00:00:00:01", "x", "x", "x", "x", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        )
        val pane = SendspinPane(ctx, haBase = { null })
        val page = SendspinDefinition(PanePrefs(app).paneFile("sendspin")) { it.run() }.settings(pane).single()
        assertEquals("Home Assistant's switch is this page's", true, "music_card" in page.covers.orEmpty())
        val group = page.items.filterIsInstance<SettingsItem.Group>().single { it.title == SendspinDefinition.ON_THE_SCREEN }
        val card = group.items.filterIsInstance<SettingsItem.Switch>().single()
        assertEquals("Show what's playing", card.title)
        assertEquals(false, card.value())
        var answered: String? = "not yet"
        card.save(true) { answered = it }
        assertEquals(null, answered)
        assertEquals(true, card.value())
        assertEquals(true, PanePrefs(app).sendspin.card)
    }
}
