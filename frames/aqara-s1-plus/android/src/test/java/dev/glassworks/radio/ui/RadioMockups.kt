package dev.glassworks.radio.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.HelperFacts
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ThreadRouterState
import dev.glassworks.radio.ZigbeeStack
import dev.glassworks.radio.radioDefinition
import dev.glassworks.radio.ui.RadioFollowUp.Action
import dev.glassworks.radio.ui.RadioFollowUp.Request
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.MenuFixture
import dev.glassworks.ui.Mockup
import java.io.File
import java.time.Duration
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * Mock-ups of the radio views: the real KioskSettingsOverlay / SetupOverlay rendered by Robolectric's
 * native graphics at the panel's 960x480 dp, density 1.5 (1440x720 px). Illustrative values only
 * (RFC 5737 addresses, homeassistant.local, a made-up network name). Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*RadioMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadioMockups {
    @get:Rule val light = LightInPlace()

    private val dir = System.getProperty("s1.mockupDir")

    /** Robolectric runs without the app's resources: read Inter from the source tree, as the app does from res/font. */
    @Before fun interFromSources() = Mockup.interFromSources()
    private val ha = "http://homeassistant.local:8123"
    private val ip = "192.0.2.10"

    private fun facts(
        mode: RadioMode, status: String, stack: ZigbeeStack = ZigbeeStack.AQARA, stored: Boolean? = null,
        thread: ThreadRouterState? = null,
    ) = RadioFollowUp.Facts(mode, status, HelperFacts(true, 4), stack, stored, thread, ha, ip)

    private val off = facts(RadioMode.OFF, "ok Off: Aqara radio services stopped, radio idle")
    private val coordinator = facts(
        RadioMode.ZIGBEE_TCP,
        "ok Zigbee coordinator (TCP): listening on :6638 for Home Assistant (192.0.2.20). ZHA: radio type EZSP, serial path socket://$ip:6638",
    )
    private val coordinatorSilabs = coordinator.copy(
        stack = ZigbeeStack.SISDK,
        status = "ok Zigbee coordinator (TCP): listening on :6638 for Home Assistant (192.0.2.20). Silicon Labs zigbeed 8.2.2 (EZSP 18).",
    )
    private val router = facts(RadioMode.ZIGBEE_ROUTER, "ok Zigbee router (repeater): in a network on channel 15")
    private val border = facts(
        RadioMode.THREAD,
        "ok Thread border router: border router on wpan0, backbone wlan0, REST :8081 (leader); REST open to Home Assistant (192.0.2.20)",
        stored = false, // a 0.4.3 helper: no Thread router network stored, so no Leave button
    )
    private val threadState = ThreadRouterState(true, "router", "Example-Net")
    private val threadRouter = facts(
        RadioMode.THREAD_ROUTER, "ok Thread router (repeater): ${threadState.describe()}", stored = true, thread = threadState,
    )

    private fun menu(f: RadioFollowUp.Facts, bottom: Boolean, prepare: (KioskSettingsOverlay) -> View): Pair<Activity, View> {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val o = KioskSettingsOverlay(a)
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        val r = FixedReadout(f, allowedNow = if (f.mode == RadioMode.OFF) null else "192.0.2.20").also { readout = it }
        val radio = radioDefinition(a, r)
        o.show(MenuFixture.model(a, radio, status = "screen on · presence near"))
        o.previewSection("radio")
        idle()
        val target = prepare(o)
        if (a.resources.configuration.screenWidthDp == 500) Mockup.layout(o, 750, 1334) else layout(o)
        o.previewScrollTo(target, alignBottom = bottom)
        return a to o
    }

    /** The last [menu]'s readout: a shot changes the radio's facts through it, as the radio thread would. */
    private var readout: FixedReadout? = null

    /** Taps the shown view with [text] or [description] (a role tile, a dialog's button). */
    private fun press(root: View, text: String? = null, description: String? = null) {
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) }.flatMap(::all) } ?: emptyList())
        val target = all(root).first {
            it.isShown && ((description != null && it.contentDescription == description) ||
                (text != null && (it as? android.widget.TextView)?.text?.toString() == text))
        }
        check(target.performClick()) { "Could not tap ${description ?: text}" }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

    private fun layout(v: View) {
        v.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, W, H)
    }

    private fun save(name: String, v: View) {
        layout(v)
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val out = File(dir!!).apply { mkdirs() }
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shot(name: String, f: RadioFollowUp.Facts, bottom: Boolean = false, prepare: (KioskSettingsOverlay) -> View) {
        val (_, o) = menu(f, bottom, prepare)
        save(name, o)
    }

    /** The Radio page's top (its chips). */
    private fun section(o: KioskSettingsOverlay): View = radio(o).section.tiles
    private fun radio(o: KioskSettingsOverlay) = o.previewNative("radio") as RadioSettingsView
    private fun panel(o: KioskSettingsOverlay): View = radio(o).section.panel

    private val waitingThread = facts(
        RadioMode.THREAD_ROUTER, "ok Thread router (repeater): no dataset yet: waiting for the Thread network's active dataset",
        stored = true, thread = ThreadRouterState(false, null, null),
    )

    @Test @Config(qualifiers = Mockup.PORTRAIT)
    fun portraitFit() = rolesFit()

    @Test @Config(qualifiers = Mockup.LANDSCAPE)
    fun landscapeFit() = rolesFit()

    private fun rolesFit() {
        for ((name, f) in listOf(
            "coordinator" to coordinatorSilabs, "repeater" to router.copy(threadStored = true), "border" to border,
            "waiting" to waitingThread, "joined" to threadRouter,
        )) {
            val (_, o) = menu(f, false) {
                radio(it).section.previewOpen(more = true, dataset = true)
                panel(it)
            }
            Mockup.assertFits("radio-$name", o)
        }
        val (_, dialog) = menu(coordinator, false) {
            radio(it).previewDialog.show(RadioFollowUp.ask(Request.Mode(RadioMode.THREAD_ROUTER), coordinator)!!) {}
            section(it)
        }
        Mockup.assertFits("radio-switch", dialog)
        val (_, error) = menu(coordinator, false) {
            radio(it).section.previewRefused(RadioMode.THREAD_ROUTER, "The radio did not start")
            panel(it)
        }
        Mockup.assertFits("radio-error", error)
    }

    @Test
    fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)

        // The settings menu's Radio section (design B: role tiles + panel)
        shot("01-off", off) { section(it) }
        shot("02-choose-role", coordinator) { o -> radio(o).section.previewSelect(RadioMode.THREAD_ROUTER); section(o) }
        shot("03-zigbee-coordinator-aqara", coordinator) { section(it) }
        shot("04-zigbee-coordinator-silicon-labs", coordinatorSilabs, bottom = true) { panel(it) }
        shot("05-zigbee-router-joined", router) { section(it) }
        shot("06-thread-border-router", border) { section(it) }
        shot("07-thread-router-waiting-for-dataset", waitingThread) { section(it) }
        shot("08-thread-router-advanced-open", waitingThread, bottom = true) { o -> radio(o).section.previewOpen(dataset = true); panel(o) }
        shot("09-thread-router-joined", threadRouter) { section(it) }
        shot("09b-thread-router-leave", threadRouter, bottom = true) { o ->
            // The active card's Leave (the Off block has one too, hidden): a ghost, not rose.
            generateSequence(listOf<View>(o)) { l -> l.flatMap { v -> (v as? android.view.ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) } }.orEmpty() }.ifEmpty { null } }
                .flatten().filterIsInstance<android.widget.TextView>().first { it.text.toString() == "Leave Thread network" && it.isShown }
        }
        shot("10-how-does-this-work-open", coordinator, bottom = true) { o -> radio(o).section.previewOpen(more = true); panel(o) }
        shot("11-confirm-switch", coordinator) { o ->
            radio(o).previewDialog.show(RadioFollowUp.ask(Request.Mode(RadioMode.THREAD_ROUTER), coordinator)!!) {}
            section(o)
        }
        shot("12-confirm-leave-thread", threadRouter) { o ->
            radio(o).previewDialog.show(RadioFollowUp.ask(Request.Act(Action.THREAD_LEAVE), threadRouter)!!) {}
            section(o)
        }
        shot("13-confirm-zigbee-stack", coordinator) { o ->
            radio(o).previewDialog.show(RadioFollowUp.ask(Request.Stack(ZigbeeStack.SISDK), coordinator)!!) {}
            section(o)
        }
        shot("14-applying", facts(RadioMode.THREAD_ROUTER, "applying Thread router (repeater): waiting for otbr-agent")) { section(it) }
        shot("15-refused", coordinator) { o ->
            radio(o).section.previewRefused(
                RadioMode.THREAD_ROUTER,
                "Thread router (repeater) needs the root helper v2 or newer (installed: v1; update the panel's boot image). Still in Zigbee coordinator (TCP).",
            )
            section(o)
        }
        // #2827: a tapped role stays lit behind its question, through the page's refreshes.
        shot("17-asking-keeps-the-tapped-role", coordinator) { o ->
            press(o, description = "Zigbee Repeater")
            radio(o).refresh(); idle()
            section(o)
        }
        // #2823: confirmed, the radio took it, its agent still reports the old mode: the card says it's starting.
        shot("18-confirmed-switch-starting", coordinator) { o ->
            radio(o).section.onRun = { _, done -> done(null) }
            press(o, description = "Zigbee Repeater")
            press(o, text = "Switch")
            readout!!.facts = facts(RadioMode.ZIGBEE_ROUTER, coordinator.status + " (wanted ${RadioMode.ZIGBEE_ROUTER.label})")
            radio(o).refresh(); idle()
            section(o)
        }
        // #2821: the agent waits for a backup before it replaces the firmware: the question opens by itself.
        val backupWait = facts(RadioMode.ZIGBEE_ROUTER, "applying ${RadioMode.ZIGBEE_ROUTER.label}: confirm ZHA/Z2M backup in Settings")
            .copy(switchedFrom = RadioMode.ZIGBEE_TCP)
        shot("19-backup-question", backupWait) { o -> radio(o).refresh(); idle(); section(o) }
        shot("20-backup-waiting-after-back", backupWait) { o ->
            radio(o).refresh(); idle()
            radio(o).previewDialog.dismiss()
            radio(o).refresh(); idle()
            section(o)
        }
        shot("21-backup-after-restart", backupWait.copy(switchedFrom = null)) { section(it) }
        shot("22-confirmed-on-manage", backupWait) { o ->
            radio(o).refresh()
            readout!!.facts = backupWait.copy(status = "applying ${backupWait.mode.label}: uploading router, keep power connected")
            radio(o).refresh(); idle()
            section(o)
        }
        shot("23-switch-error", coordinator) { o ->
            radio(o).section.onRun = { _, done -> done(null) }
            press(o, description = "Zigbee Repeater")
            press(o, text = "Switch")
            readout!!.facts = router.copy(status = "error ${coordinator.mode.label}: UART busy (wanted ${router.mode.label})")
            radio(o).refresh(); idle()
            section(o)
        }
        shot("16-error", facts(RadioMode.THREAD, "error Thread border router: otbr-agent not installed (/data/s1kiosk/radio or bundle)", stored = false)) { section(it) }
    }

    private companion object {
        const val W = 1440
        const val H = 720
    }
}
