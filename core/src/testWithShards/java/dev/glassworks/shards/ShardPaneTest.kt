/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import android.view.MotionEvent
import android.view.View
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.i18n.Language
import dev.glassworks.manage.ManagePages
import dev.glassworks.manage.PanelStatus
import dev.glassworks.manage.SettingsRequests
import dev.glassworks.manage.settingsNav
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.screen.ScreenReason
import dev.glassworks.pane.PanelEvent
import dev.glassworks.shard.Claim
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.Screensaver
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A running shard as the device runs it: guarded calls, checked entities, the speaker claim, events mapped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardPaneTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val emitted = ArrayList<PanelEvent>()
    private val startedIds = ArrayList<String>()
    private var rebuilds = 0
    private val sent = ArrayList<Pair<String, String>>()
    private val identity = DeviceIdentity(
        name = "panel", friendlyName = "Panel", macAddress = "02:00:00:00:00:01", esphomeVersion = "2026.10.2",
        compilationTime = "test", manufacturer = "Example", model = "Test", voiceFeatures = 0,
    )
    private val sealer = dev.glassworks.secrets.SecretStore(javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { k -> { k } })
    private val services = ShardServices(
        app, { identity }, publishStates = {}, entitiesChanged = { rebuilds++ },
        sendEvent = { e, t -> sent += e.objectId to t }, emit = { emitted += it }, started = { startedIds += it },
    )

    // Language is the process's: another test may have left a profile language, and setting the same one again fires no
    // change. Back to Android's before each test, and after.
    @Before fun resetFirst() = Language.reset()

    @After fun reset() = Language.reset()

    /** A shard whose every step the test chooses. */
    private open class TestShard : Shard {
        lateinit var ctx: ShardContext
        val events = ArrayList<ShardEvent>()
        var entityList: List<ApiEntity> = emptyList()
        var stopped = 0
        override fun start(context: ShardContext) { ctx = context; entityList = listOf(ButtonEntity(context.objectId("wave"), "Wave") {}) }
        override fun stop() { stopped++ }
        override fun entities() = entityList
        override fun onEvent(event: ShardEvent) { events += event }
    }

    private fun pane(shard: Shard, id: String = "hello", uses: List<String> = emptyList(), panel: ShardServices = services, sealer: dev.glassworks.secrets.SecretStore = this.sealer, assets: dev.glassworks.shard.ShardAssets = ShardAssetFiles.NONE): ShardPane {
        val files = Files.createTempDirectory("shard-data").toFile()
        val words = ShardCatalog(id, mapOf("en" to mapOf("hello.title" to "Hello"), "de" to mapOf("hello.title" to "Hallo")))
        return ShardPane(
            RunningShard(id, shard, javaClass.classLoader!!, null, "Hello", uses, assets), words,
            app.getSharedPreferences("shard_$id", Context.MODE_PRIVATE), File(files, "data"),
            ShardSecrets(id, app.getSharedPreferences(ShardHost.secretsName(id), Context.MODE_PRIVATE), sealer), panel,
        )
    }

    @Test fun `a shard's status line shows while it runs and goes when it stops`() {
        val s = TestShard()
        val p = pane(s)
        p.start()
        s.ctx.status.show("Connected\nto 2 panels", dev.glassworks.shard.ShardStatus.State.OK)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Connected to 2 panels", p.statusLine?.text)
        assertEquals(dev.glassworks.shard.ShardStatus.State.OK, p.statusLine?.state)
        p.stop()
        assertNull(p.statusLine)
    }

    @Test fun `a shard reads its own assets`() {
        val root = Files.createTempDirectory("shard-assets").toFile()
        File(root, "wave.png").writeBytes(byteArrayOf(7))
        val shard = TestShard()
        val p = pane(shard, assets = ShardAssetFiles.Folder(root))
        p.start()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("wave.png"), shard.ctx.assets.list(""))
        assertEquals(listOf<Byte>(7), shard.ctx.assets.open("wave.png").use { it.readBytes().toList() })
        p.stop()
    }

    @Test fun `the full idle delay starts when an interruption ends even before the first view`() {
        val p = pane(object : TestShard() {
            override fun start(context: ShardContext) {
                context.screensaver.register { ctx, _ -> View(ctx) }
            }
        })
        p.start()
        val root = android.widget.FrameLayout(app)
        var covered = true
        var now = 30_000L
        val display = IdleDisplay(root, { p.screensaver }, 120_000, { covered }, { now })
        display.idle(now)
        now += 180_000
        display.idle(now)
        covered = false
        display.idle(now)
        now += 119_999
        display.idle(now)
        assertEquals(0, root.childCount)
        now++
        display.idle(now)
        assertEquals(1, root.childCount)
        display.dismiss()
        p.stop()
    }

    @Test fun `a screen that went dark can come back to the screensaver`() {
        val p = pane(object : TestShard() {
            override fun start(context: ShardContext) {
                context.screensaver.register { ctx, _ -> View(ctx) }
            }
        })
        p.start()
        val root = android.widget.FrameLayout(app)
        var now = 60_000L
        var card = false
        val display = IdleDisplay(root, { p.screensaver }, 60_000, { card }, { now })
        display.idle(60_000)
        assertTrue(display.showing)
        // A card was in front as it went dark, and left in the dark, where nobody counts.
        card = true
        display.idle(61_000)
        display.idle(0)
        card = false
        display.idle(24 * 60 * 60 * 1000L)
        assertTrue("somebody walks up", display.showing)
        display.idle(0)
        assertFalse(display.showing)
        now += 5_000
        display.idle(65_000)
        assertTrue("still due", display.showing)
        display.dismiss()
        display.idle(65_000)
        assertFalse("a touch starts the delay again", display.showing)
        display.idle(0)
        display.idle(24 * 60 * 60 * 1000L)
        assertTrue("dark right after it, and somebody walks up", display.showing)
        p.stop()
    }

    @Test fun `someone who lights a locked screen finds the screensaver, though the window has no focus yet`() {
        val p = pane(object : TestShard() {
            override fun start(context: ShardContext) {
                context.screensaver.register { ctx, _ -> View(ctx) }
            }
        })
        p.start()
        val root = android.widget.FrameLayout(app)
        var focus = false
        var due = true
        var arriving = true
        val covered = { dev.glassworks.PanelCover.covered(screenOn = true, windowFocus = dev.glassworks.PanelCover.focus(focus, due, arriving), panelLayer = false) }
        val display = IdleDisplay(root, { p.screensaver }, 60_000, covered, { 200_000L })
        display.idle(130_000)
        assertTrue("before the focus", display.showing)
        focus = true
        due = false
        arriving = false
        display.onPreDraw()
        display.idle(131_000)
        assertTrue("and after it", display.showing)
        focus = false
        display.onPreDraw()
        assertFalse("a window in front of it", display.showing)
        p.stop()
    }

    @Test fun `the page rests only while the screensaver covers it and is awake before that goes`() {
        val root = android.widget.FrameLayout(app)
        val told = ArrayList<String>()
        var fails = false
        val p = pane(object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.screensaver.register(object : Screensaver {
                    override fun create(context: Context, media: HomeAssistantMedia): View {
                        if (fails) error("no photos")
                        return View(context)
                    }
                    override fun onHidden() { told += "hidden" }
                })
            }
        })
        p.start()
        var covered = true
        var now = 60_000L
        // What the page hears, and whether the screensaver is over it as it does.
        val display = IdleDisplay(root, { p.screensaver }, 60_000, { covered }, { now }) { told += "covered=$it over=${root.childCount}" }
        // A running timer, a call's card or a dialog's window keeps the screensaver away, so the page never rests.
        display.idle(60_000)
        assertTrue(told.toString(), told.isEmpty())
        covered = false
        display.idle(60_000)
        now += 60_000
        display.idle(60_000)
        display.idle(61_000)
        assertEquals("once", listOf("covered=true over=1"), told)
        told.clear()
        display.dismiss()
        assertEquals("awake first, then it goes", listOf("covered=false over=1", "hidden"), told)
        assertEquals(0, root.childCount)
        display.dismiss()
        // Something comes in front, before it draws.
        now += 60_000
        display.idle(60_000)
        told.clear()
        covered = true
        display.onPreDraw()
        assertEquals(listOf("covered=false over=1", "hidden"), told)
        // One that can't be made leaves the page awake.
        covered = false
        display.idle(60_000)
        now += 60_000
        fails = true
        told.clear()
        display.idle(60_000)
        assertEquals(0, root.childCount)
        assertFalse(told.toString(), told.any { "covered=true" in it })
        p.stop()
    }

    @Test fun `a finger that lands on the screensaver never reaches the dashboard under it`() {
        val p = pane(object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.screensaver.register { ctx, _ -> View(ctx) }
            }
        })
        p.start()
        val root = android.widget.FrameLayout(app)
        val host = p.screensaver!!
        host.show(root)
        // Core takes a gesture that starts there. One that began on the dashboard goes on, and a second finger can join it.
        val now = android.os.SystemClock.uptimeMillis()
        assertTrue(root.getChildAt(0).dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 5f, 5f, 0)))
        host.hide()
        p.stop()
    }

    /** TalkBack's double tap is a click on what it stands on, never a touch: without it a panel couldn't be woken with TalkBack. */
    @Test fun `TalkBack closes the screensaver, on the photo and on a view over it`() {
        val p = pane(object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.screensaver.register { ctx, _ -> View(ctx) }
            }
        })
        p.start()
        val root = android.widget.FrameLayout(app)
        val prefs = dev.glassworks.KioskPrefs(app).apply { saverDashboard = "panels" }
        val view = View(app)
        val page = object : dev.glassworks.PanelExtensions.Page {
            override val url: String? = null
            override fun show(url: String) = false
            override fun startVoice() = false
            override fun openBlock(block: dev.glassworks.engine.ViewBlock, done: (View?, dev.glassworks.engine.ViewProblem?) -> Unit): AutoCloseable {
                done(view, null)
                return AutoCloseable {}
            }
        }
        var clock = 60_000L
        var woken = 0
        val display = IdleDisplay(root, { p.screensaver }, 60_000, { false }, { clock }, above = { IdleView(prefs, page).open(it) }, woken = { woken++ })
        for (on in listOf<(View) -> View>({ it }, { view })) {
            display.idle(60_000)
            val layer = root.getChildAt(0)
            assertEquals("Screensaver", layer.contentDescription)
            val click = layer.createAccessibilityNodeInfo().actionList.single { it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK }
            assertEquals("close", click.label)
            assertTrue(on(layer).performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals("gone", 0, root.childCount)
            clock += 60_000
        }
        assertEquals("each counts as someone being there", 2, woken)
        p.stop()
    }

    @Test fun `only the chosen idle view runs and interruptions and stop dispose it once`() {
        var created = 0
        var hidden = 0
        val p = pane(object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.screensaver.register(object : Screensaver {
                    override fun create(context: Context, media: HomeAssistantMedia): View { created++; return View(context) }
                    override fun onHidden() { hidden++ }
                })
            }
        })
        p.start()
        val root = android.widget.FrameLayout(app)
        var enabled = false
        var covered = false
        var clock = 60_000L
        val display = IdleDisplay(root, { p.screensaver.takeIf { enabled } }, 60_000, { covered }, { clock })
        display.idle(clock)
        assertEquals(0, created)
        enabled = true
        display.idle(clock - 1)
        assertEquals(0, created)
        display.idle(clock)
        display.idle(clock)
        assertEquals(1, created)
        assertEquals(1, root.childCount)
        assertTrue(display.showing)
        covered = true
        display.onPreDraw()
        assertEquals(0, root.childCount)
        assertFalse(display.showing)
        assertEquals(1, hidden)
        covered = false
        display.idle(clock)
        assertEquals(1, created)
        clock += 60_000
        display.idle(clock)
        val wakeTouch = WakeTouch()
        val dashboard = mutableListOf<Int>()
        fun tap() {
            for (event in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
                if (!wakeTouch.consume(event, display::dismiss)) dashboard += event
            }
        }
        tap()
        assertEquals(0, root.childCount)
        assertTrue(dashboard.isEmpty())
        tap()
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), dashboard)
        clock += 60_000
        display.idle(clock)
        p.stop()
        assertEquals(0, root.childCount)
        assertEquals(3, hidden)
        display.idle(clock)
        assertEquals(3, created)
    }

    @Test fun `a running shard gets the real panel theme instead of the SDK test fallback`() {
        val shard = TestShard()
        val panel = pane(shard)
        panel.start()
        try {
            assertTrue(shard.ctx.theme is PanelShardTheme)
        } finally {
            panel.stop()
        }
    }

    @Test fun `it starts, its entities join, and the store hears it started`() {
        val s = TestShard()
        val p = pane(s)
        assertEquals("shard_hello", p.id)
        assertEquals(emptyList<ApiEntity>(), p.entities())
        p.start()
        assertEquals(listOf("shard_hello_wave"), p.entities().map { it.objectId })
        assertEquals(listOf("hello"), startedIds)
        assertEquals("Hello", s.ctx.words("hello.title"))
        assertEquals(identity, s.ctx.device)
        assertTrue(s.ctx.files.isDirectory)
        p.stop()
        assertEquals(1, s.stopped)
    }

    @Test fun `a start that throws doesn't count, and the panel carries on`() {
        val p = pane(object : TestShard() { override fun start(context: ShardContext) = throw IllegalStateException("broken") })
        p.start()
        assertEquals(emptyList<String>(), startedIds)
        assertEquals(emptyList<ApiEntity>(), p.entities())
    }

    @Test fun `a start that takes the speaker and then throws lets go of it, and its stop runs`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) {
                ctx = context
                context.speaker.take()
                throw IllegalStateException("half started")
            }
        }
        val p = pane(s)
        p.start()
        assertEquals(1, s.stopped)
        assertFalse(s.ctx.speaker.isHeld)
        assertEquals(listOf(PanelEvent.SpeakerClaimed(true, "shard:hello"), PanelEvent.SpeakerClaimed(false, "shard:hello")), emitted)
        assertEquals(emptyList<ApiEntity>(), p.entities())
        assertEquals(emptyList<String>(), startedIds)
    }

    @Test fun `what the panel said before the start reaches the shard right after it`() {
        val s = TestShard()
        val p = pane(s)
        p.onEvent(PanelEvent.SpeakerClaimed(true, "")) // voice speaking
        p.onEvent(PanelEvent.VolumeGain(1f, level = 0.4f))
        assertEquals("not running yet", emptyList<ShardEvent>(), s.events)
        p.start()
        assertEquals(Claim.Kind.SPEAKER, (s.events[0] as ShardEvent.ClaimHeld).claim)
        assertTrue((s.events[0] as ShardEvent.ClaimHeld).held)
        assertEquals(1f, (s.events[1] as ShardEvent.VolumeGain).gain)
        assertEquals("the master level too (#940: a call's volume)", 0.4f, (s.events[1] as ShardEvent.VolumeGain).level)
    }

    @Test fun `a setting whose entity changes, with the same id, lists the entities again`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.settings.show(listOf(Setting.Switch("chime", "Chime", "", true, SettingEntity.DISABLED_BY_DEFAULT)))
            }
        }
        val p = pane(s)
        p.start()
        s.ctx.settings.show(listOf(Setting.Switch("chime", "Doorbell chime", "", true, SettingEntity.DISABLED_BY_DEFAULT)))
        assertEquals(1, rebuilds)
        assertEquals("Doorbell chime", p.entities().single { it.objectId == "shard_hello_chime" }.name)
        // The same definition again: nothing to tell Home Assistant.
        s.ctx.settings.show(listOf(Setting.Switch("chime", "Doorbell chime", "", true, SettingEntity.DISABLED_BY_DEFAULT)))
        assertEquals(1, rebuilds)
    }

    @Test fun `a throwing callback is logged and skipped`() {
        val p = pane(object : TestShard() {
            override fun onEvent(event: ShardEvent) = throw IllegalStateException("boom")
            override fun stop() = throw IllegalStateException("boom")
        })
        p.start()
        p.onEvent(PanelEvent.VolumeGain(0.5f))
        p.stop()
    }

    @Test fun `entities outside its namespace refuse the shard, alone`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) { ctx = context; entityList = listOf(ButtonEntity("restart", "Restart") {}) }
        }
        val p = pane(s)
        p.start()
        assertNotNull(p.refusal)
        assertEquals(emptyList<ApiEntity>(), p.entities())
        assertEquals("stopped when refused", 1, s.stopped)
    }

    @Test fun `the speaker claim is the panel's, and others' claims reach the shard as ClaimHeld`() {
        val s = TestShard()
        val p = pane(s)
        p.start()
        assertTrue(s.ctx.speaker.take())
        assertTrue(s.ctx.speaker.isHeld)
        assertEquals(PanelEvent.SpeakerClaimed(true, "shard:hello"), emitted.single())
        // Its own claim, coming back through the device, isn't news to it.
        p.onEvent(PanelEvent.SpeakerClaimed(true, "shard:hello"))
        assertEquals(emptyList<ShardEvent>(), s.events)
        p.onEvent(PanelEvent.SpeakerClaimed(true, "")) // voice
        p.onEvent(PanelEvent.SpeakerClaimed(true, "video"))
        p.onEvent(PanelEvent.SpeakerClaimed(false, ""))
        p.onEvent(PanelEvent.SpeakerClaimed(false, "video"))
        assertEquals(listOf(true, false), s.events.map { (it as ShardEvent.ClaimHeld).held })
        assertTrue(s.events.all { (it as ShardEvent.ClaimHeld).claim == Claim.Kind.SPEAKER })
        // Stopping lets go.
        p.stop()
        assertEquals(PanelEvent.SpeakerClaimed(false, "shard:hello"), emitted.last())
    }

    @Test fun `a shard's button is a row the panel and Manage draw, and pressing it reaches the shard`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.settings.show(listOf(dev.glassworks.shard.Setting.Button("call_ab12", "Kitchen", "Found on this network", "Call")))
            }
        }
        val p = pane(s)
        p.start()
        val row = SettingsChange.find(p.section()!!, "call_ab12") as SettingsItem.Action
        assertEquals("Call", row.label)
        assertTrue("Manage runs it only for a Home Assistant sign-in", row.needsHomeAssistant)
        var answer: String? = "not run"
        row.run { answer = it }
        assertNull(answer)
        assertEquals("call_ab12", (s.events.single { it is ShardEvent.ButtonPressed } as ShardEvent.ButtonPressed).key)
    }

    @Test fun `a button's progress and result show on its row, and pressing it again clears them`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.settings.show(listOf(dev.glassworks.shard.Setting.Button("test", "Try it", "Turns the lights on", "Try")))
            }
        }
        val p = pane(s)
        p.start()
        fun row() = SettingsChange.find(p.section()!!, "test") as SettingsItem.Action
        s.ctx.settings.progress("test", 0.25f)
        assertEquals("Working… 25%", row().detail())
        s.ctx.settings.finished("test", "Both lights\nanswered", ok = true)
        assertEquals("Both lights answered", row().detail())
        s.ctx.settings.finished("nothing", "Ignored", ok = true)
        row().run {}
        assertEquals("Turns the lights on", row().detail())
        s.ctx.settings.finished("test", "No answer", ok = false)
        assertEquals("Didn't work: No answer", row().detail())
        p.stop()
        s.ctx.settings.progress("test", null)
        assertNull("a stopped shard has no rows", p.section())
    }

    @Test fun `a ShownWhen's settings count toward the section's keys, and it follows an earlier setting`() {
        val s = TestShard()
        val p = pane(s)
        p.start()
        val on = dev.glassworks.shard.Setting.Switch("on_at_night", "At night", "", false, dev.glassworks.shard.SettingEntity.NONE)
        val from = dev.glassworks.shard.Setting.TimeOfDay("from", "From", "", 0)
        s.ctx.settings.show(listOf(on, dev.glassworks.shard.Setting.ShownWhen("on_at_night", listOf("true"), listOf(from))))
        for (bad in listOf(
            listOf(on, dev.glassworks.shard.Setting.ShownWhen("on_at_night", listOf("true"), listOf(on))),
            listOf(dev.glassworks.shard.Setting.ShownWhen("on_at_night", listOf("true"), listOf(from)), on),
        )) {
            try {
                s.ctx.settings.show(bad)
                org.junit.Assert.fail("shown")
            } catch (expected: IllegalArgumentException) {
            }
        }
        assertEquals(listOf("At night"), p.section()!!.items.map { SettingsChange.titleOf(it) })
        p.stop()
    }

    @Test fun `the shard's peer directory is its own kind on the other panels`() {
        val s = TestShard()
        val asked = ArrayList<String>()
        // One the SDK's empty test-host default could never be: the panel's own directory must reach the shard.
        val theirs = object : dev.glassworks.shard.PeerDirectory {
            override val prefix = "hello-peer/"
            override fun list() = listOf(dev.glassworks.shard.Peer("hello-peer/kitchen"))
        }
        val panel = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, peers = { id -> asked += id; theirs })
        pane(s, panel = panel).start()
        assertEquals(listOf("hello"), asked)
        assertSame("the panel's directory, not ShardContext's default", theirs, s.ctx.peers)
        assertEquals(listOf("hello-peer/kitchen"), s.ctx.peers.list().map { it.value })
    }

    @Test fun `the shard's volume is the panel's, and a step reaches it`() {
        val steps = ArrayList<String>()
        val master = object : dev.glassworks.shard.PanelVolume {
            override val level = 0.6f
            override fun set(level: Float) { steps += "set $level" }
            override fun stepUp() { steps += "up" }
            override fun stepDown() { steps += "down" }
        }
        val s = TestShard()
        pane(s, panel = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, volume = master)).start()
        assertEquals(0.6f, s.ctx.volume.level)
        s.ctx.volume.stepUp()
        s.ctx.volume.stepDown()
        s.ctx.volume.set(0.2f)
        assertEquals(listOf("up", "down", "set 0.2"), steps)
    }

    @Test fun `panel events arrive as the SDK's own`() {
        val s = TestShard()
        val p = pane(s)
        p.start()
        p.onEvent(PanelEvent.VolumeGain(1f, level = 0.25f))
        p.onEvent(PanelEvent.HomeAssistantSubscribed(null, authenticated = true))
        p.onEvent(PanelEvent.TimerFinished("tea")) // not for shards
        assertEquals(1f, (s.events[0] as ShardEvent.VolumeGain).gain)
        assertEquals(0.25f, (s.events[0] as ShardEvent.VolumeGain).level)
        assertTrue((s.events[1] as ShardEvent.HomeAssistantConnected).authenticated)
        assertEquals(2, s.events.size)
        // Language tells its listeners only when it moves from a language it has worked out: as on a panel, where the
        // shell has read it long before.
        assertEquals("en", Language.current)
        Language.setProfile("de")
        assertEquals("de", (s.events.last() as ShardEvent.LanguageChanged).language)
        assertEquals("Hallo", s.ctx.words("hello.title"))
    }

    @Test fun `a CONFIG setting becomes an entity, and Home Assistant's change reaches the shard`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.settings.show(listOf(Setting.Switch("chime", "Chime", "", true, SettingEntity.DISABLED_BY_DEFAULT)))
            }
        }
        val p = pane(s)
        p.start()
        assertEquals(listOf("shard_hello_wave", "shard_hello_chime"), p.entities().map { it.objectId })
        // Changing the section's entities while running rebuilds the device's list.
        s.ctx.settings.show(emptyList())
        assertEquals(listOf("shard_hello_wave"), p.entities().map { it.objectId })
        assertEquals(1, rebuilds)
    }

    @Test fun `undeclared microphone and overlays without an activity are refused`() {
        val s = TestShard()
        val p = pane(s)
        p.start()
        assertFalse(s.ctx.microphone.take())
        var dismissed = false
        val o = s.ctx.overlays.show(View(app), dev.glassworks.shard.OverlayOptions(1_000, onDismissed = { dismissed = true }))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dismissed)
        assertFalse(o.isShowing)
    }

    @Test fun `Manage and the panel share shard keys, values and translated labels`() {
        val s = object : TestShard() {
            fun draw() {
                val none = SettingEntity.NONE
                ctx.settings.show(listOf(
                    Setting.Text("greeting", ctx.words("hello.title"), "", "Welcome", SettingEntity.DISABLED_BY_DEFAULT),
                    Setting.Switch("on", "Chime", "", true, none),
                    Setting.Number("volume", "Volume", "", 0f, 10f, 1f, "", 4f, none),
                    Setting.Choice("tone", "Tone", "", listOf(Setting.Option("low", "Tief"), Setting.Option("high", "Hoch")), "low", SettingEntity.ENABLED),
                    Setting.Note("Status"),
                ))
            }
            override fun start(context: ShardContext) { super.start(context); draw() }
            override fun onEvent(event: ShardEvent) {
                super.onEvent(event)
                if (event is ShardEvent.LanguageChanged) draw()
            }
        }
        Language.setProfile("en")
        val p = pane(s)
        p.start()
        val requests = SettingsRequests { listOfNotNull(p.section()) }
        val first = p.section()!!
        assertEquals("Hello", settingsNav(listOf(first), emptyList()).shards.single().title)
        assertEquals(listOf("greeting", "setting:on", "volume", "tone"), SettingsChange.keyed(first).map { it.key })
        Language.setProfile("de")
        val section = p.section()!!
        val text = SettingsChange.find(section, "greeting") as SettingsItem.Text
        assertEquals("Hallo", text.title)
        val status = PanelStatus("Panel", "Android", "1.2", 0L, null, emptyList(), emptyList(), listOf(section), emptyList())
        val html = ManagePages().section(status, ManagePages.Viewer("Alex", ""), "/shard_hello", section.title, null, section)
        assertTrue(html.contains("<p class=\"nh\">Shards</p>"))
        assertTrue(html.contains("""href="/shard_hello""""))
        assertTrue(html.contains("Hallo"))
        assertTrue(html.contains("/shard_hello?edit=greeting"))
        assertEquals(200, requests.post(p.id, "greeting", "Hey").status)
        assertEquals("Hey", text.value())
        assertEquals(200, requests.post(p.id, "setting:on", "off").status)
        assertEquals(200, requests.post(p.id, "volume", "6").status)
        assertEquals(200, requests.post(p.id, "tone", "high").status)
        assertFalse(s.ctx.prefs.getBoolean("on", true))
        assertEquals(6f, s.ctx.prefs.getFloat("volume", 0f))
        assertEquals("Hoch", SettingsChange.shown(SettingsChange.find(section, "tone") as SettingsItem.Choice))
        assertEquals("high", p.entities().single { it.objectId == "shard_hello_tone" }.shownState())
        text.save("Bye") { assertEquals(null, it) }
        assertEquals("Bye", p.entities().single { it.objectId == "shard_hello_greeting" }.shownState())
        assertEquals(5, s.events.filterIsInstance<ShardEvent.SettingChanged>().size)
        p.stop()
        assertEquals(404, requests.post(p.id, "greeting", "Later").status)
    }

    @Test fun `a sign-in's password goes to the sealed secrets, and Manage, the logs and the prefs never show it`() {
        org.robolectric.shadows.ShadowLog.clear()
        // A value no log, page or file may hold; built from parts so it reads as a fixture, not a credential.
        val password = listOf("fixture", "sign", "in", "7d1f").joinToString("-")
        val s = object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                ctx.settings.show(listOf(Setting.Text("server", "Server", "", "", SettingEntity.NONE), Setting.SignIn("account", "Account")))
            }
        }
        val p = pane(s, id = "intercom")
        p.start()
        val requests = SettingsRequests { listOfNotNull(p.section()) }
        val section = p.section()!!
        val signIn = SettingsChange.find(section, "account") as SettingsItem.SignIn
        assertFalse(signIn.isSet())

        // The panel's sheet and Manage's own page save through SettingsChange.signIn.
        var problem: String? = "not called"
        SettingsChange.signIn(signIn, "door", password) { problem = it }
        assertEquals(null, problem)
        assertTrue(signIn.isSet())
        assertEquals("door", signIn.user())
        assertEquals("door", s.ctx.prefs.getString("account", null))
        assertEquals(password, s.ctx.secrets.get("account"))
        assertTrue(s.events.any { it is ShardEvent.SettingChanged && it.key == "account" })

        // Manage's JSON says set, never the password, and its API can't change it.
        val json = String(requests.get().body)
        assertTrue(json.contains("\"sign-in\""))
        assertFalse(json.contains(password))
        assertEquals(422, requests.post(p.id, "account", "door:other").status)
        assertEquals(password, s.ctx.secrets.get("account"))

        // Manage's page and its edit sheet: the field starts empty.
        val status = PanelStatus("Panel", "Android", "1.2", 0L, null, emptyList(), emptyList(), listOf(section), emptyList())
        val pages = ManagePages()
        val viewer = ManagePages.Viewer("Alex", "")
        val page = pages.section(status, viewer, "/shard_intercom", section.title, null, section)
        val sheet = pages.section(status, viewer, "/shard_intercom", section.title, null, section, dialog = ManagePages.Dialog.Edit("account"))
        assertFalse(page.contains(password))
        assertFalse(sheet.contains(password))
        assertTrue(sheet.contains("""type="password" name="password" value="""""))

        // A new user name alone keeps the password; Clear removes both.
        SettingsChange.signIn(signIn, "door2", "") { problem = it }
        assertEquals(null, problem)
        assertEquals(password, s.ctx.secrets.get("account"))
        SettingsChange.clear(signIn) { problem = it }
        assertEquals(null, problem)
        assertFalse(signIn.isSet())
        assertEquals(null, s.ctx.secrets.get("account"))
        assertEquals(null, s.ctx.prefs.getString("account", null))

        // Never in the shard's prefs, the secrets file in the clear, or a log line.
        SettingsChange.signIn(signIn, "door", password) { problem = it }
        val prefsXml = File(File(app.applicationInfo.dataDir, "shared_prefs"), "shard_intercom.xml").takeIf { it.exists() }?.readText().orEmpty()
        val secretsXml = File(File(app.applicationInfo.dataDir, "shared_prefs"), "${ShardHost.secretsName("intercom")}.xml").readText()
        assertFalse(prefsXml.contains(password))
        assertFalse(secretsXml.contains(password))
        assertFalse(s.ctx.prefs.all.values.any { password in it.toString() })
        assertFalse(org.robolectric.shadows.ShadowLog.getLogs().any { password in it.msg.orEmpty() || password in it.throwable?.toString().orEmpty() })
        // Not an entity either.
        assertFalse(p.entities().any { "account" in it.objectId })
        p.stop()
    }

    @Test fun `a password alone goes to the secrets with no user name, write-only like a sign-in's`() {
        val key = listOf("fixture", "api", "key", "3c9a").joinToString("-")
        val s = object : TestShard() {
            override fun start(context: ShardContext) { super.start(context); ctx.settings.show(listOf(Setting.Password("api_key", "API key"))) }
        }
        val p = pane(s, id = "photos")
        p.start()
        val section = p.section()!!
        val item = SettingsChange.find(section, "api_key") as SettingsItem.SignIn
        assertFalse("no user name to ask", item.askUser)
        assertFalse(item.isSet())
        var problem: String? = "not called"
        SettingsChange.signIn(item, "", "") { problem = it }
        assertEquals("a first save needs the key", SettingsChange.TYPE_PASSWORD, problem)
        // Whatever a surface sends as a user name is dropped; nothing goes to the prefs.
        SettingsChange.signIn(item, "ignored", key) { problem = it }
        assertEquals(null, problem)
        assertTrue(item.isSet())
        assertEquals(key, s.ctx.secrets.get("api_key"))
        assertTrue(s.ctx.prefs.all.isEmpty())
        assertTrue(s.events.any { it is ShardEvent.SettingChanged && it.key == "api_key" })

        // Manage's sheet: a password field, no user name, and the key never on the page.
        val status = PanelStatus("Panel", "Android", "1.2", 0L, null, emptyList(), emptyList(), listOf(section), emptyList())
        val sheet = ManagePages().section(status, ManagePages.Viewer("Alex", ""), "/shard_photos", section.title, null, section,
            dialog = ManagePages.Dialog.Edit("api_key"))
        assertTrue(sheet.contains("""type="password" name="password" value="""""))
        assertFalse(sheet.contains("""name="user""""))
        assertFalse(sheet.contains(key))

        SettingsChange.clear(item) { problem = it }
        assertEquals(null, problem)
        assertFalse(item.isSet())
        assertFalse(p.entities().any { "api_key" in it.objectId })
        p.stop()
    }

    @Test fun `with the key store out, a sign-in saves nothing, not even the user name`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) { super.start(context); ctx.settings.show(listOf(Setting.SignIn("account", "Account"))) }
        }
        val p = pane(s, id = "outage", sealer = dev.glassworks.secrets.SecretStore { null })
        p.start()
        val signIn = SettingsChange.find(p.section()!!, "account") as SettingsItem.SignIn
        var problem: String? = null
        SettingsChange.signIn(signIn, "door", listOf("a", "b").joinToString("")) { problem = it }
        assertEquals(SettingsChange.CANT_NOW, problem)
        assertFalse(signIn.isSet())
        assertEquals(null, s.ctx.prefs.getString("account", null))
        assertFalse(s.events.any { it is ShardEvent.SettingChanged })
        p.stop()
    }

    @Test fun intercomAnsweredAfterRemoteOffKeepsItsControlsUntilDismissal() {
        val settings = dev.glassworks.KioskPrefs(app, sealer).apply { screenMode = "presence"; idleOffSec = 3 }
        val policy = dev.glassworks.screen.ScreenPolicy(null, null, Application::class.java, { settings },
            "test", "test:wake", dev.glassworks.frame.SleepMode.BACKLIGHT_OFF)
        val layer = android.widget.FrameLayout(app)
        val main = shadowOf(Looper.getMainLooper())
        val overlays = ShardOverlays(policy.intercom::show)
        val voice = object : dev.glassworks.pane.VoiceMicrophone {
            override fun yieldMicrophone() = true
            override fun resumeMicrophone() {}
        }
        val panel = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, overlays, ShardMicrophone(voice))
        val shard = TestShard()
        val p = pane(shard, id = "intercom", uses = listOf("microphone"), panel = panel)
        policy.start(app)
        try {
            overlays.attach(layer, { false }, { policy.wake(ScreenReason.SHARD) })
            p.start()
            policy.sleep(ScreenReason.shard("before ring"))
            assertTrue(policy.blackout)
            assertTrue(shard.ctx.microphone.take())
            val options = dev.glassworks.shard.OverlayOptions(urgent = true, wakeScreen = true, ownDismiss = true)
            val ring = shard.ctx.overlays.show(View(app), options)
            assertTrue(policy.screenOn)
            policy.sleep(ScreenReason.HOME_ASSISTANT)
            main.idleFor(java.time.Duration.ofSeconds(4))
            assertTrue(policy.screenOn)
            ring.update(View(app), options) // A remote answer updates the ringing card without a second wake.
            main.idleFor(java.time.Duration.ofSeconds(4))
            assertTrue(ring.isShowing && policy.screenOn)
            ring.dismiss()
            main.idleFor(java.time.Duration.ofSeconds(2))
            assertTrue(policy.blackout)
        } finally {
            p.stop()
            overlays.detach(layer)
            policy.stop()
        }
    }

    @Test fun intercomNeedsTheUrgentCardAndTheClaimFromTheSameStart() {
        val voice = object : dev.glassworks.pane.VoiceMicrophone {
            override fun yieldMicrophone() = true
            override fun resumeMicrophone() {}
        }
        val layer = android.widget.FrameLayout(app)
        val main = shadowOf(Looper.getMainLooper())
        var visible = false
        val overlays = ShardOverlays { visible = it }.apply { attach(layer, { false }, {}) }
        val panel = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, overlays, ShardMicrophone(voice))
        fun start(s: TestShard) = pane(s, id = "intercom", uses = listOf("microphone"), panel = panel).also { it.start() }
        val urgent = dev.glassworks.shard.OverlayOptions(urgent = true, wakeScreen = true, ownDismiss = true)
        val first = TestShard()
        val before = start(first)
        assertTrue(first.ctx.microphone.take())
        assertFalse(visible)
        val old = first.ctx.overlays.show(View(app), urgent)
        assertTrue(visible)
        old.update(View(app), dev.glassworks.shard.OverlayOptions(timeoutMs = 500))
        assertFalse(visible)
        old.update(View(app), urgent)
        assertTrue(visible)
        val next = TestShard()
        val after = start(next)
        val call = next.ctx.overlays.show(View(app), urgent)
        assertFalse("old microphone, new card", visible)
        before.stop()
        assertTrue(next.ctx.microphone.take())
        main.idle()
        assertTrue("late stop cannot end the replacement", visible)
        next.ctx.microphone.release()
        main.idle()
        assertFalse(visible)
        assertTrue(next.ctx.microphone.take())
        main.idle()
        assertTrue(visible)
        call.dismiss()
        assertFalse(visible)
        next.ctx.overlays.show(View(app), urgent)
        assertTrue(visible)
        after.stop()
        main.idle()
        assertFalse(visible)
        overlays.detach(layer)
    }

    @Test fun `a failed start releases both the overlay and the voice claim`() {
        var lent = false
        val voice = object : dev.glassworks.pane.VoiceMicrophone {
            override fun yieldMicrophone(): Boolean { lent = true; return true }
            override fun resumeMicrophone() { lent = false }
        }
        val layer = android.widget.FrameLayout(app)
        var callVisible = false
        val overlays = ShardOverlays { callVisible = it }.apply { attach(layer, { false }, {}) }
        val shard = object : TestShard() {
            override fun start(context: ShardContext) {
                ctx = context
                assertTrue(ctx.microphone.take())
                assertTrue(lent)
                ctx.overlays.show(View(app), dev.glassworks.shard.OverlayOptions(urgent = true))
                assertTrue(callVisible)
                assertEquals(1, layer.childCount)
                error("failed")
            }
        }
        val panel = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, overlays, ShardMicrophone(voice))
        pane(shard, id = "intercom", uses = listOf("microphone"), panel = panel).start()
        assertFalse(callVisible)
        assertFalse(lent)
        assertFalse(shard.ctx.microphone.take())
        assertEquals(0, layer.childCount)
    }

    @Test fun `an open editor cannot save a removed option or a number outside the new range`() {
        val s = TestShard()
        val p = pane(s)
        p.start()
        fun draw(option: String, max: Float) = s.ctx.settings.show(listOf(
            Setting.Number("level", "Level", "", 0f, max, 1f, "", 0f, SettingEntity.NONE),
            Setting.Choice("mode", "Mode", "", listOf(Setting.Option("a", "A"), Setting.Option(option, "B")), "a", SettingEntity.NONE),
        ))
        draw("b", 10f)
        val section = p.section()!!
        draw("c", 5f)
        val errors = mutableListOf<String?>()
        (SettingsChange.find(section, "level") as SettingsItem.Slider).save(8f) { errors += it }
        (SettingsChange.find(section, "mode") as SettingsItem.Choice).save("b") { errors += it }
        assertEquals(listOf(SettingsChange.CANT_NOW, SettingsChange.PICK), errors)
        assertFalse(s.ctx.prefs.contains("level"))
        assertFalse(s.ctx.prefs.contains("mode"))
        assertTrue(s.events.isEmpty())
        p.stop()
    }

    @Test fun `take waits for voice and a timed out handoff leaves no owner`() {
        val stopping = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        var timedOut = true
        var resumed = false
        val voice = object : dev.glassworks.pane.VoiceMicrophone {
            override fun yieldMicrophone(): Boolean {
                if (timedOut) return false
                stopping.countDown()
                return stopped.await(5, TimeUnit.SECONDS)
            }
            override fun resumeMicrophone() { resumed = true }
        }
        val claim = ShardMicrophone(voice).Handle(true)
        assertFalse(claim.take())
        assertFalse(claim.isHeld)
        timedOut = false
        val caller = Executors.newSingleThreadExecutor()
        try {
            val taking = caller.submit<Boolean> { claim.take() }
            assertTrue(stopping.await(5, TimeUnit.SECONDS))
            assertFalse(taking.isDone)
            stopped.countDown()
            assertTrue(taking.get(5, TimeUnit.SECONDS))
            assertTrue(claim.isHeld)
            claim.release()
            assertTrue(resumed)
        } finally {
            stopped.countDown()
            caller.shutdownNow()
        }
    }

    @Test fun `a missing microphone never grants a claim`() {
        val s = TestShard()
        val p = pane(s, uses = listOf("microphone"))
        p.start()
        assertFalse(s.ctx.microphone.take())
        assertFalse(s.ctx.microphone.isHeld)
        p.stop()
    }

    @Test fun `microphone is exclusive and returned after callbacks throw or a shard stops`() {
        val order = mutableListOf<String>()
        val voice = object : dev.glassworks.pane.VoiceMicrophone {
            override fun yieldMicrophone() = true
            override fun resumeMicrophone() { order += "resume" }
        }
        val panel = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, services.overlays, ShardMicrophone(voice))
        val a = object : TestShard() {
            override fun onEvent(event: ShardEvent) = error("broken")
            override fun stop() {
                assertTrue(ctx.microphone.isHeld)
                order += "close recorder"
            }
        }
        val b = TestShard()
        val first = pane(a, uses = listOf("microphone"), panel = panel)
        val second = pane(b, "other", listOf("microphone"), panel)
        first.start()
        second.start()
        assertTrue(a.ctx.microphone.take())
        assertTrue(a.ctx.microphone.take())
        assertFalse(b.ctx.microphone.take())
        first.onEvent(PanelEvent.VolumeGain(1f))
        assertEquals(listOf("close recorder", "resume"), order)
        assertFalse(a.ctx.microphone.isHeld)
        assertTrue(b.ctx.microphone.take())
        second.stop()
        assertFalse(b.ctx.microphone.take())
        assertFalse(a.ctx.microphone.take())
        assertEquals(listOf("close recorder", "resume", "resume"), order)
        first.stop()
    }

    @Test fun `another shard taking the microphone reaches a shard as ClaimHeld, its own claim doesn't`() {
        val voice = object : dev.glassworks.pane.VoiceMicrophone {
            override fun yieldMicrophone() = true
            override fun resumeMicrophone() {}
        }
        val panel = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, services.overlays, ShardMicrophone(voice))
        val a = TestShard()
        val b = TestShard()
        val first = pane(a, uses = listOf("microphone"), panel = panel)
        val second = pane(b, "other", listOf("microphone"), panel)
        first.start()
        second.start()
        // The microphone's events come on the main thread, in order: run what's posted before reading them.
        fun heard(s: TestShard): List<String> {
            shadowOf(Looper.getMainLooper()).idle()
            return s.events.filterIsInstance<ShardEvent.ClaimHeld>().map { "${it.claim} ${it.held}" }
        }
        assertTrue(a.ctx.microphone.take())
        assertEquals(emptyList<String>(), heard(a))
        assertEquals(listOf("MICROPHONE true"), heard(b))
        a.ctx.microphone.release()
        assertEquals(listOf("MICROPHONE true", "MICROPHONE false"), heard(b))
        // A shard that starts while another holds it hears so right after its start.
        assertTrue(b.ctx.microphone.take())
        val c = TestShard()
        val third = pane(c, "third", listOf("microphone"), panel)
        third.start()
        assertEquals(listOf("MICROPHONE true"), heard(c))
        // A stopped shard hears nothing more; stopping the holder lets go, and the others hear it.
        third.stop()
        second.stop()
        assertEquals(listOf("MICROPHONE true"), heard(c))
        assertEquals(listOf("MICROPHONE true", "MICROPHONE false"), heard(a))
        first.stop()
    }

    @Test fun `another shard taking the camera reaches only shards that declare the camera`() {
        val camera = object : dev.glassworks.pane.SharedCamera {
            override val usable = true
            override fun open(fps: Float, sink: dev.glassworks.pane.SharedCamera.Sink): AutoCloseable {
                // Frames flowing: a take needs one.
                Thread { sink.frame(object : dev.glassworks.pane.SharedCamera.Frame {
                    override val width = 2
                    override val height = 2
                    override val rotationDegrees = 0
                    override val timestampNanos = 0L
                    override val y: java.nio.ByteBuffer = java.nio.ByteBuffer.allocate(4)
                    override val yRowStride = 2
                    override val u: java.nio.ByteBuffer = java.nio.ByteBuffer.allocate(1)
                    override val v: java.nio.ByteBuffer = java.nio.ByteBuffer.allocate(1)
                    override val uvRowStride = 1
                    override val uvPixelStride = 1
                }) }.start()
                return AutoCloseable {}
            }
            override fun leaving() = AutoCloseable {}
        }
        val panel = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, services.overlays, camera = ShardCameraClaim { camera })
        val a = TestShard()
        val b = TestShard()
        val c = TestShard()
        val holder = pane(a, uses = listOf("camera"), panel = panel)
        val declares = pane(b, "other", listOf("camera"), panel)
        val doesnt = pane(c, "third", listOf("microphone"), panel)
        holder.start()
        declares.start()
        doesnt.start()
        fun heard(s: TestShard): List<String> {
            shadowOf(Looper.getMainLooper()).idle()
            return s.events.filterIsInstance<ShardEvent.ClaimHeld>().map { "${it.claim} ${it.held}" }
        }
        assertTrue(a.ctx.camera.take())
        a.ctx.camera.release()
        assertEquals(listOf("CAMERA true", "CAMERA false"), heard(b))
        assertEquals("a shard that doesn't declare the camera never hears of it", emptyList<String>(), heard(c))
        holder.stop()
        declares.stop()
        doesnt.stop()
    }

    @Test fun `microphone changes heard out of order, or a listener that throws, can't leave a shard wrong`() {
        val voice = object : dev.glassworks.pane.VoiceMicrophone {
            override fun yieldMicrophone() = true
            override fun resumeMicrophone() {}
        }
        val mic = ShardMicrophone(voice)
        mic.addListener { error("a broken listener") }
        val panel = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, services.overlays, mic)
        val a = TestShard()
        val b = TestShard()
        val first = pane(a, uses = listOf("microphone"), panel = panel)
        val second = pane(b, "other", listOf("microphone"), panel)
        first.start()
        second.start()
        // The broken listener runs first: the claim still changes hands, and the panes still hear it.
        assertTrue(a.ctx.microphone.take())
        assertTrue(a.ctx.microphone.isHeld)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(true), b.events.filterIsInstance<ShardEvent.ClaimHeld>().map { it.held })
        // A late, older notification (the snapshot from before a's take) changes nothing.
        val method = ShardPane::class.java.getDeclaredMethod("microphoneChanged", ShardMicrophone.Holding::class.java)
        method.isAccessible = true
        method.invoke(second, ShardMicrophone.Holding(null, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(true), b.events.filterIsInstance<ShardEvent.ClaimHeld>().map { it.held })
        a.ctx.microphone.release()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(true, false), b.events.filterIsInstance<ShardEvent.ClaimHeld>().map { it.held })
        first.stop()
        second.stop()
    }

    @Test fun `events go only to the shard's own event entities`() {
        val s = object : TestShard() {
            lateinit var ring: EventEntity
            override fun start(context: ShardContext) {
                ctx = context
                ring = EventEntity(context.objectId("ring"), "Ring", eventTypes = listOf("pressed"))
                entityList = listOf(ring)
            }
        }
        val p = pane(s)
        p.start()
        s.ctx.sendEvent(s.ring, "pressed")
        s.ctx.sendEvent(EventEntity("shard_other_ring", "Ring", eventTypes = listOf("pressed")), "pressed")
        assertEquals(listOf("shard_hello_ring" to "pressed"), sent)
    }
}
