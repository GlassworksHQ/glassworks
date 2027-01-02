/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.app.Activity
import android.graphics.Bitmap
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaCommandResult
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayerState
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.ShardStatus
import dev.glassworks.shard.testing.FakeShardContext
import dev.glassworks.shard.testing.languageChanged
import dev.glassworks.shard.testing.press
import dev.glassworks.shard.testing.runShard
import dev.glassworks.shard.testing.screenChanged
import dev.glassworks.shard.testing.settingChanged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** The whole shard on a panel in memory: a player starts, the screen comes, and goes again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h480dp-land-hdpi")
class NowPlayingShardTest {
    /** Runs what it's given at once, and counts what's still open. */
    private inner class Worker : AbstractExecutorService() {
        private var down = false
        init { open++ }
        override fun execute(command: Runnable) { if (!down) command.run() }
        override fun shutdown() { if (!down) { down = true; open-- } }
        override fun shutdownNow(): List<Runnable> { shutdown(); return emptyList() }
        override fun isShutdown() = down
        override fun isTerminated() = down
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private var open = 0
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val context = FakeShardContext(activity, "nowplaying")
    private val kitchen = "media_player.kitchen"
    private val lookups = ArrayList<String>()
    private val shard = NowPlayingShard(
        LyricsSource { lookups += it; """{"duration":214,"syncedLyrics":"[00:10.00]Paper lanterns on the line\n[00:20.00]Every window wears a sign"}""" },
        { Worker() as ExecutorService }, { android.os.SystemClock.elapsedRealtime() },
    )

    private fun song(playback: MediaPlayback = MediaPlayback.PLAYING, title: String = "Paper Lanterns", artwork: String? = null) = MediaPlayerState(
        playback, "Kitchen speaker", title, "The Example Trio", "Window Seat", "music", artwork, 214_000, 12_000,
        android.os.SystemClock.elapsedRealtime(), MediaCommand.entries.toSet(), canSeek = true,
    )

    private fun pass(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun play(state: MediaPlayerState = song()) { context.mediaPlayers.set(kitchen, state); pass() }
    private fun texts(v: View? = context.fullScreen.view): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }
    private fun button(name: String, v: View? = context.fullScreen.view): View? = when {
        v?.contentDescription == name -> v
        v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { button(name, v.getChildAt(it)) }
        else -> null
    }

    private fun run(vararg settings: Pair<String, Any>, block: () -> Unit) {
        context.prefs.edit().putString("players", """["$kitchen"]""").apply()
        for ((k, v) in settings) context.prefs.edit().putBoolean(k, v as Boolean).apply()
        context.runShard(shard) { pass(); block() }
        assertEquals("every thread it started has ended", 0, open)
    }

    @Test fun `with no player chosen it asks for one and does nothing`() = context.runShard(shard) {
        pass()
        assertEquals(ShardStatus.State.PROBLEM, context.status.current?.state)
        assertTrue(context.mediaPlayers.all.isEmpty())
        assertEquals(emptySet<PanelEventKind>(), context.panel.listening)
    }

    @Test fun `it opens when music starts, shows the song, and goes when the music stops`() = run {
        play(song(MediaPlayback.IDLE))
        assertFalse(context.fullScreen.isShowing)
        play()
        assertTrue(context.fullScreen.isShowing)
        assertTrue(texts().toString(), texts().containsAll(listOf("Kitchen speaker", "Paper Lanterns", "The Example Trio · Window Seat", "3:34")))
        play(song(title = "Second Song"))
        assertTrue("Second Song" in texts())
        assertEquals("the same screen", 1, context.fullScreen.shown.size)
        play(song(MediaPlayback.IDLE))
        assertTrue(context.fullScreen.isShowing)
        pass(Session.STOPPED_MS)
        assertFalse(context.fullScreen.isShowing)
        assertEquals("its threads went with it", 0, open)
        play()
        assertTrue(context.fullScreen.isShowing)
    }

    /** [end], as Core gives it: Home Assistant lists what the player can do at all, whether it plays or not. */
    private fun ended(end: MediaPlayback, title: String? = null) =
        MediaPlayerState(end, "Kitchen speaker", title, commands = MediaCommand.entries.toSet(), canSeek = true)

    private val controls = listOf("nowplaying.play", "nowplaying.next", "nowplaying.previous")

    @Test fun `when the music stops the last song stays until the screen goes, with its buttons off`() = run {
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        fun artwork() = (context.fullScreen.view as NowPlayingView).artwork
        for (end in listOf(MediaPlayback.IDLE, MediaPlayback.OFF, MediaPlayback.UNAVAILABLE)) {
            context.mediaPlayers.artwork["1"] = png
            play(song(artwork = "1"))
            val before = texts()
            val shown = artwork()
            assertNotNull(shown)
            for (name in listOf("nowplaying.pause", "nowplaying.next", "nowplaying.previous")) assertTrue(name, button(name)!!.isEnabled && button(name)!!.alpha == 1f)
            // It couldn't be loaded again.
            context.mediaPlayers.artwork.clear()
            // And again, as Home Assistant repeats itself.
            repeat(2) {
                play(ended(end))
                assertTrue(context.fullScreen.isShowing)
                assertEquals("$end: the same song, place and length", before, texts())
                assertTrue("$end: its artwork", shown === artwork())
                for (name in controls) {
                    assertFalse("$end: $name is off", button(name)!!.isEnabled)
                    assertTrue("$end: $name looks off", button(name)!!.alpha < 0.5f)
                }
                assertFalse("$end: nor its place", button("nowplaying.position")!!.isEnabled)
            }
        }
        pass(Session.STOPPED_MS)
        assertFalse(context.fullScreen.isShowing)
        play(song(title = "Second Song"))
        assertTrue("Second Song" in texts())
        assertFalse("nothing of the last", "Paper Lanterns" in texts())
        assertTrue(button("nowplaying.next")!!.isEnabled)
    }

    @Test fun `a player that stopped and still names its song has its buttons off too, and a paused one has them on`() = run {
        play()
        play(ended(MediaPlayback.IDLE, "Paper Lanterns"))
        for (name in controls) assertFalse(name, button(name)!!.isEnabled)
        play(ended(MediaPlayback.PAUSED, "Paper Lanterns"))
        for (name in controls) assertTrue(name, button(name)!!.isEnabled)
    }

    @Test fun `something without a name in the middle of the music can be paused, and the song's place stands still`() = run {
        play()
        play(ended(MediaPlayback.PLAYING))
        assertTrue("Paper Lanterns" in texts())
        assertNotNull(button("nowplaying.pause"))
        val before = texts()
        pass(3_000)
        assertEquals(before, texts())
    }

    @Test fun `two players Home Assistant says nothing of, which have the very same state, are still two`() {
        val nothing = MediaPlayerState(MediaPlayback.UNAVAILABLE)
        val office = "media_player.office"
        val (one, two) = listOf(kitchen, office).map { context.mediaPlayers.follow(it) {} }
        val screen = NowPlayingScreen(context, LyricsSource { "" }, { Worker() }, { 0L }, object : NowPlayingScreen.Control {
            override fun hidden(screen: NowPlayingScreen) {}
            override fun dismissed() {}
        })
        context.mediaPlayers.set(kitchen, song())
        screen.show(one)
        val view = screen.create(activity)
        context.mediaPlayers.set(kitchen, nothing)
        screen.show(one)
        assertTrue("its last song", "Paper Lanterns" in texts(view))
        context.mediaPlayers.set(office, nothing)
        screen.show(two)
        assertFalse("not under the other's buttons", "Paper Lanterns" in texts(view))
        context.mediaPlayers.set(office, song(title = "Office Song"))
        screen.show(two)
        assertTrue("Office Song" in texts(view))
        button("nowplaying.pause", view)!!.performClick()
        assertEquals(listOf("PAUSE"), context.mediaPlayers.player(office).sent)
        assertEquals(emptyList<String>(), context.mediaPlayers.player(kitchen).sent)
        screen.onHidden()
        assertEquals(0, open)
    }

    @Test fun `a swipe down closes it, but not along the song's position, or sideways`() = run {
        play()
        activity.setContentView(context.fullScreen.view)
        pass(1_000)
        val view = context.fullScreen.view!!
        fun swipe(x: Float, y: Float, dx: Float, dy: Float) {
            for ((action, part) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_MOVE to .3f, MotionEvent.ACTION_MOVE to .7f, MotionEvent.ACTION_MOVE to 1f, MotionEvent.ACTION_UP to 1f))
                MotionEvent.obtain(0, 0, action, x + dx * part, y + dy * part, 0).let { view.dispatchTouchEvent(it); it.recycle() }
            pass()
        }
        val bar = button("nowplaying.position")!!
        swipe(200f, 100f, 400f, 200f)
        swipe(200f, 100f, 0f, 60f)
        swipe(bar.left + 50f, bar.top + 5f, 0f, 200f)
        assertTrue(context.fullScreen.isShowing)
        // Over a button it's a swipe, not a press.
        val play = button("nowplaying.pause")!!
        val sent = context.mediaPlayers.player(kitchen).sent.size
        swipe(play.left + 20f, play.top + 10f, 0f, 200f)
        assertFalse(context.fullScreen.isShowing)
        assertEquals(sent, context.mediaPlayers.player(kitchen).sent.size)
        play(song(title = "Second Song"))
        assertFalse("closed, as by its button", context.fullScreen.isShowing)
    }

    @Test fun `it says how many players it follows, and which status it's in with automatic opening off`() = run("auto" to false) {
        play(song(MediaPlayback.IDLE))
        assertEquals("OK: nowplaying.readyAsk", context.status.current.toString())
        context.settingChanged(shard, "auto", true)
        pass()
        assertEquals("OK: nowplaying.ready", context.status.current.toString())
        fun notes() = context.settings.current.filterIsInstance<dev.glassworks.shard.Setting.Note>().map { it.text }
        assertFalse(notes().any { "tooMany" in it })
        context.settingChanged(shard, "players", (1..9).map { "media_player.room_$it" })
        pass()
        assertTrue(notes().toString(), notes().any { it == "nowplaying.tooMany(max=8)" })
        assertEquals(8, context.mediaPlayers.followed.size)
    }

    @Test fun `music that stops before the panel's activity is there doesn't keep the next from opening`() = run {
        context.fullScreen.detach()
        play()
        assertTrue(context.fullScreen.isShowing)
        play(song(MediaPlayback.IDLE)); pass(Session.STOPPED_MS)
        assertFalse(context.fullScreen.isShowing)
        context.fullScreen.attach()
        play()
        assertNotNull(context.fullScreen.view)
        // The same with a view that was up before, and a new language in between.
        context.fullScreen.detach()
        context.languageChanged(shard, "de")
        pass()
        context.fullScreen.attach()
        assertTrue("Paper Lanterns" in texts())
        context.fullScreen.detach()
        play(song(MediaPlayback.IDLE)); pass(Session.STOPPED_MS)
        context.fullScreen.attach()
        context.press(shard.entities().single() as ButtonEntity)
        play()
        assertTrue("Paper Lanterns" in texts())
    }

    @Test fun `the buttons ask Home Assistant, and say so when it doesn't allow it`() = run {
        play()
        button("nowplaying.pause")!!.performClick()
        button("nowplaying.next")!!.performClick()
        button("nowplaying.previous")!!.performClick()
        play(song(MediaPlayback.PAUSED))
        button("nowplaying.play")!!.performClick()
        assertEquals(listOf("PAUSE", "NEXT", "PREVIOUS", "PLAY"), context.mediaPlayers.player(kitchen).sent)
        assertFalse(texts().any { "notAllowed" in it })
        context.mediaPlayers.result = MediaCommandResult.NO_ANSWER
        button("nowplaying.play")!!.performClick()
        assertTrue("nowplaying.notAllowed" in texts())
    }

    /** The panel goes black under a finger on the bar: Android ends the touch, and a SeekBar says it stopped as if it had lifted. */
    @Test fun `a touch on the song's place that's cut off moves nothing`() = run {
        play()
        play(song(MediaPlayback.PAUSED))
        activity.setContentView(context.fullScreen.view)
        pass(1_000)
        val bar = button("nowplaying.position") as SeekBar
        val sent = context.mediaPlayers.player(kitchen).sent
        fun touch(action: Int, part: Float) { MotionEvent.obtain(0, 0, action, bar.width * part, bar.height / 2f, 0).let { bar.dispatchTouchEvent(it); it.recycle() }; pass() }
        val real = bar.progress
        assertTrue("0:12" in texts())
        touch(MotionEvent.ACTION_DOWN, .5f)
        touch(MotionEvent.ACTION_MOVE, .8f)
        assertTrue("it follows the finger", bar.progress > 2 * real && "0:12" !in texts())
        touch(MotionEvent.ACTION_CANCEL, .8f)
        assertEquals(emptyList<String>(), sent)
        assertEquals("the song's real place again", real, bar.progress)
        assertTrue(texts().toString(), "0:12" in texts())
        touch(MotionEvent.ACTION_DOWN, .5f)
        touch(MotionEvent.ACTION_UP, .5f)
        assertEquals("a lift moves it: $sent", 1, sent.count { it.startsWith("seek ") })
    }

    @Test fun `closed by its button or Back, it stays away until other music`() = run {
        play()
        button("nowplaying.close")!!.performClick()
        assertFalse(context.fullScreen.isShowing)
        play(song(title = "Second Song"))
        assertFalse(context.fullScreen.isShowing)
        play(song(MediaPlayback.IDLE)); pass(Session.STOPPED_MS); play()
        assertTrue(context.fullScreen.isShowing)
        context.fullScreen.back()
        pass()
        assertFalse(context.fullScreen.isShowing)
        context.press(shard.entities().single() as ButtonEntity)
        pass()
        assertTrue("Home Assistant's button brings it back", context.fullScreen.isShowing)
    }

    @Test fun `with automatic opening off only the button opens it`() = run("auto" to false) {
        play()
        assertFalse(context.fullScreen.isShowing)
        context.press(shard.entities().single() as ButtonEntity)
        pass()
        assertTrue(context.fullScreen.isShowing)
    }

    @Test fun `lyrics are looked up only when turned on, once a song, and go when turned off`() = run {
        play()
        assertEquals(emptyList<String>(), lookups)
        context.settingChanged(shard, "lyrics", true)
        pass()
        assertEquals(1, lookups.size)
        fun lyrics() = button("Paper lanterns on the line")
        activity.setContentView(context.fullScreen.view)
        pass(1_000)
        assertNotNull(lyrics())
        assertEquals(View.VISIBLE, lyrics()!!.visibility)
        pass(8_000)
        assertNotNull("it follows the song", button("Every window wears a sign"))
        play(song(MediaPlayback.PAUSED))
        assertEquals("the same song", 1, lookups.size)
        context.settingChanged(shard, "lyrics", false)
        pass()
        assertNull(lyrics())
    }

    @Test fun `artwork is loaded for the song on screen, and retried once`() = run {
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        play(song(artwork = "1"))
        context.mediaPlayers.artwork["1"] = png
        pass(NowPlayingScreen.RETRY_PICTURE_MS)
        assertTrue(context.fullScreen.isShowing)
        play(song(artwork = "2"))
        assertTrue("a missing picture breaks nothing", context.fullScreen.isShowing)
        assertEquals("nothing left in its folder", emptyList<String>(), context.files.list().orEmpty().filter { it.startsWith("artwork") })
    }

    @Test fun `it keeps the screen on only if asked to, and lets go when the music stops`() {
        run { play(); assertEquals(0, context.panel.wakes) }
    }

    @Test fun `with the screen kept on it asks again before the panel lets go`() = run("wake" to true) {
        play()
        assertEquals(1, context.panel.wakes)
        pass(NowPlayingShard.AWAKE_MS)
        assertEquals(2, context.panel.wakes)
        play(song(MediaPlayback.PAUSED))
        assertFalse("a paused song lets it sleep", context.panel.keepsScreenOn)
        pass(NowPlayingShard.AWAKE_MS)
        assertEquals(2, context.panel.wakes)
    }

    @Test fun `another shard's screen isn't fought over`() = run {
        context.fullScreen.available = false
        play()
        assertFalse(context.fullScreen.isShowing)
        context.fullScreen.available = true
        pass(NowPlayingShard.REFUSED_MS)
        assertTrue(context.fullScreen.isShowing)
    }

    @Test fun `it follows the players chosen now, and nothing that isn't one`() = run {
        play()
        context.settingChanged(shard, "players", listOf("media_player.office", "lock.front_door"))
        pass()
        assertEquals(listOf("media_player.office"), context.mediaPlayers.followed.map { it.entityId })
        assertFalse(context.fullScreen.isShowing)
        context.settingChanged(shard, "players", emptyList<String>())
        pass()
        assertTrue(context.mediaPlayers.followed.isEmpty())
    }

    @Test fun `a new language and a dark screen reach the view`() = run {
        play()
        context.languageChanged(shard, "de")
        pass()
        assertEquals(2, context.fullScreen.shown.size)
        assertTrue(context.fullScreen.isShowing)
        context.screenChanged(shard, false)
        pass(5_000)
        context.screenChanged(shard, true)
        pass()
        assertTrue(context.fullScreen.isShowing)
    }

    @Test fun `every language says everything`() {
        val words = java.io.File("src/main/shard/words").listFiles()!!.associate { it.name to org.json.JSONObject(it.readText()) }
        val en = words.getValue("en.json").keys().asSequence().toSet()
        for ((file, w) in words) assertEquals(file, en, w.keys().asSequence().toSet())
        val used = java.io.File("src/main/kotlin").walk().filter { it.isFile }.flatMap { Regex("\"(nowplaying\\.[A-Za-z]+)\"").findAll(it.readText()).map { m -> m.groupValues[1] } }.toSet()
        assertEquals("no word missing and none left over", en, used)
    }
}
