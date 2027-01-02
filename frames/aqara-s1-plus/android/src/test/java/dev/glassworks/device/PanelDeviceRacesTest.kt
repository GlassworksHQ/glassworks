package dev.glassworks.device

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.wifi.WifiManager
import dev.glassworks.platform.AppBuild
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowPowerManager
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.GlassworksRuntime
import dev.glassworks.s1.KioskApp
import dev.glassworks.KioskPrefs
import dev.glassworks.s1.PanePrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.s1.base.BaseBackend
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.radio.runningRadio
import dev.glassworks.speaker.SendspinPrefs
import dev.glassworks.assist.VoicePrefs
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import javax.net.SocketFactory

/**
 * The guards in [PanelDevice.startInternal], `startServer()`, `readvertise()` and `stop()` against a
 * `stop()` that lands while the device starts. The device runs on a [ManualExecutor] and a
 * [RecordingMdns], so each test chooses the point where `stop()` lands, and then checks that
 * nothing is left running.
 *
 * A test is the esphome-main thread and the service thread in turn: it runs the startup, and
 * `stop()` is called from a hook at the chosen point. Where the hook sits outside the `lifecycle`
 * lock, that is the same as a `stop()` that waited for the step before it. Where the hook sits
 * inside a step (the two marked below), `stop()` runs at the end of that step: a real `stop()`
 * would wait for the lock and run right after it, with the same end state. The lock is reentrant,
 * so there the whole of `stop()` runs while the step holds it. These tests therefore can't show a
 * deadlock between a step and a waiting `stop()`, nor a worker interrupted by `shutdownNow()` in
 * the middle of a step (the fake executor's `shutdownNow()` only sets a flag).
 *
 * Each test names the guard it pins; removing that guard makes it fail. The delayed readvertise's
 * `server === s` is the exception: today the server only goes away in `stop()`, under the same lock
 * that sets `stopped`, so `unlessStopped` already covers it and no test can tell it apart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PanelDeviceRacesTest {

    private lateinit var app: Application
    private lateinit var runtime: GlassworksRuntime
    private val exec = ManualExecutor()
    private val mdns = RecordingMdns()
    private lateinit var device: PanelDevice

    private var logHook: ((String) -> Unit)? = null
    private lateinit var originalSink: EspHomeLog.Sink

    private var screenListeners = 0
    private var authListeners = 0
    private var dashboardListeners = 0

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
        // Panes that start real engines are off, and the wall base takes the backend that only
        // schedules a task on esphome-main (no UART, no Aqara cloud daemon).
        val prefs = KioskPrefs(app)
        val panePrefs = PanePrefs(app)
        panePrefs.paneFile("assist").edit().putBoolean(VoicePrefs.KEY_ENABLED, false).commit()
        panePrefs.paneFile("sendspin").edit().putBoolean(SendspinPrefs.KEY_ENABLED, false).commit()
        panePrefs.wallBase.backend = BaseBackend.LOCALSERVICE.pref
        ShadowPowerManager.clearWakeLocks()
        screenListeners = listenerCount(runtime.screen)
        authListeners = listenerCount(HaAuth)
        dashboardListeners = listenerCount(Dashboards)
        originalSink = EspHomeLog.sink
        EspHomeLog.sink = EspHomeLog.Sink { level, tag, msg, t ->
            logHook?.invoke(msg)
            originalSink.log(level, tag, msg, t)
        }
    }

    @After fun tearDown() {
        EspHomeLog.sink = originalSink
        if (::device.isInitialized) runCatching { device.stop() }
    }

    private fun newDevice(context: Context) =
        PanelDevice(context, runtime, runtime::devicePanes, onApiHello = { _, _ -> }, exec = exec, mdns = mdns, apiPort = 0,
            apiBindAddress = InetAddress.getLoopbackAddress())

    /** start() queues the startup on esphome-main; this runs it, and what it queues. */
    private fun startup() {
        if (!::device.isInitialized) device = newDevice(app)
        device.start()
        exec.runDue()
    }

    // ------------------------------------------------------------------ the baseline

    @Test fun aStartupNothingInterruptsLeavesEverythingRunningAndStopTakesItAllDown() {
        startup()

        val port = mdns.starts.single().port
        assertTrue("mDNS is registered", mdns.registered)
        assertTrue("the server listens", listens(port))
        assertNotNull("the radio pane started", runtime.runningRadio(app).controller)
        assertNotNull("the update manager started", runtime.updates)
        assertTrue("the wake lock is held", ShadowPowerManager.getLatestWakeLock()?.isHeld == true)
        assertEquals("the Wi-Fi lock is held", 1, wifiLocks())
        assertEquals(screenListeners + 1, listenerCount(runtime.screen))
        assertEquals(authListeners + 1, listenerCount(HaAuth))
        assertEquals(dashboardListeners + 1, listenerCount(Dashboards))
        assertEquals("the dashboard check, the state refresh and the diagnostics sample are scheduled", 3, exec.periodic)

        device.stop()

        assertNothingRunning(port)
    }

    // ------------------------------------------------------------------ readvertise()

    /** The key HA provisions (or the panel settings set) changes the TXT records. Runs up to the delayed re-registration. */
    private fun changeTheKey() {
        val prefs = KioskPrefs(app)
        prefs.apiKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
        prefs.apiEncryption = true
        ShadowLooper.idleMainLooper()
        // onPrefChanged -> replaceKey -> onKeyActivated -> readvertise: mDNS goes, and comes back 1.5 s later.
        exec.runDue()
    }

    /** Guard: `readvertise()` re-registers (and only through `server === s`/`unlessStopped`) while the server runs. */
    @Test fun aKeyChangeReadvertisesWhileTheServerRuns() {
        startup()
        val first = mdns.starts.single()
        assertFalse("no key yet", first.encrypted)
        assertTrue("so a key can be provisioned", first.provisionable)

        changeTheKey()

        assertFalse("the old record is withdrawn first", mdns.registered)
        assertTrue("re-registers 1.5 s later", 1500L in exec.pendingDelays())
        exec.advance(1499)
        assertFalse("not before the old record has gone out", mdns.registered)
        exec.advance(1)
        assertTrue("registered again", mdns.registered)
        assertEquals(
            "with the port it has, and the new key in the TXT records",
            listOf(first, RecordingMdns.Start(first.port, encrypted = true, provisionable = false)),
            mdns.starts,
        )
        assertEquals(listOf("start", "stop", "start"), mdns.calls)
    }

    /** Music Assistant was paired with a token the earlier Home Assistant handed it: that goes with the place. */
    @Test fun theMusicAssistantPairedThroughTheEarlierOneGoesToo() {
        fun store() = dev.glassworks.speaker.PrefsSsStore(app)
        store().putRecord(dev.glassworks.sendspin.SsPairingRecord("made-up-server", ByteArray(32) { 7 }, 1L), emptySet())
        assertEquals("paired", 1, store().records().size)
        startup()
        changeTheKey()
        exec.advance(1500)
        KioskPrefs(app).run { haSeen = true; setUrlSetting("http://192.0.2.66:8123", ::endPlace) }
        ShadowLooper.idleMainLooper()
        exec.runDue()
        exec.advance(1500)
        assertFalse("the place ended", KioskPrefs(app).hasPlace)
        assertTrue("no pairing of the earlier one is left", store().records().isEmpty())
    }

    /** The panel's own sign-in goes with the place, and with it the page that has a token of it. */
    @Test fun theSignInEndsWithThePlace() {
        val prefs = KioskPrefs(app)
        val field = HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }
        HaAuth.init(app)
        val before = field.get(HaAuth)
        field.set(HaAuth, prefs)
        try {
            prefs.setUrlSetting("http://192.0.2.10:8123") {}
            prefs.auth = dev.glassworks.auth.StoredAuth("http://192.0.2.10:8123", "http://192.0.2.41:8099/", "made-up-token")
            startup()
            changeTheKey()
            assertTrue(HaAuth.signedIn)
            val number = HaAuth.signInGeneration
            prefs.setUrlSetting("http://192.0.2.10:8123") { prefs.endPlace(it, sameAddress = true) }
            ShadowLooper.idleMainLooper()
            exec.runDue()
            assertFalse(HaAuth.signedIn)
            assertTrue("whoever has a token of it hears", HaAuth.signInGeneration > number)
            assertFalse("nothing is left of it", app.getSharedPreferences("auth", Context.MODE_PRIVATE).contains("refresh_token"))
        } finally {
            runCatching { prefs.auth = null }
            field.set(HaAuth, before)
        }
    }

    /** Manage doesn't come up, so what's left for it waits. The panel's own part is done once, and not again at each start. */
    @Test fun whatThePanelHasDoneIsNotDoneAgainAtTheNextStart() {
        fun store() = dev.glassworks.speaker.PrefsSsStore(app)
        startup()
        changeTheKey()
        KioskPrefs(app).run { setUrlSetting("http://192.0.2.66:8123", ::endPlace) }
        ShadowLooper.idleMainLooper()
        exec.runDue()
        assertTrue("Manage's part waits", KioskPrefs(app).run { placeEnded && placeFollowed })
        store().putRecord(dev.glassworks.sendspin.SsPairingRecord("made-up-new-server", ByteArray(32) { 8 }, 1L), emptySet())
        // Heard again, as at a start: a value that stays the same tells nobody.
        val raw = app.getSharedPreferences("kiosk", Context.MODE_PRIVATE)
        raw.edit().remove(KioskPrefs.KEY_PLACE_ENDED).commit()
        raw.edit().putBoolean(KioskPrefs.KEY_PLACE_ENDED, true).commit()
        ShadowLooper.idleMainLooper()
        exec.runDue()
        exec.advance(1500)
        assertEquals("the new home's pairing stays", 1, store().records().size)
        KioskPrefs(app).run { setUrlSetting("http://192.0.2.10:8123", ::endPlace) }
        assertFalse("and the next move is followed in full", KioskPrefs(app).placeFollowed)
    }

    /** A second move while Manage isn't there: what the second home set up goes too, within seconds. */
    @Test fun aSecondMoveIsFollowedWhileManageIsStillMissing() {
        fun store() = dev.glassworks.speaker.PrefsSsStore(app)
        startup()
        changeTheKey()
        KioskPrefs(app).run { setUrlSetting("http://192.0.2.66:8123", ::endPlace) }
        ShadowLooper.idleMainLooper()
        exec.runDue()
        store().putRecord(dev.glassworks.sendspin.SsPairingRecord("made-up-second-home", ByteArray(32) { 9 }, 1L), emptySet())
        exec.runPeriodic()
        assertEquals("nothing happens to it meanwhile", 1, store().records().size)
        changeTheKey()
        KioskPrefs(app).run { setUrlSetting("http://192.0.2.67:8123", ::endPlace) }
        ShadowLooper.idleMainLooper()
        exec.runDue()
        exec.runPeriodic()
        assertTrue("the second home's pairing", store().records().isEmpty())
        assertFalse(KioskPrefs(app).hasPlace)
    }

    /** Manage hears of each move once, and whether the next one is where the earlier one was. */
    @Test fun manageHearsOfEachMoveOnce() {
        val calls = ArrayList<Pair<Any?, Any?>>()
        val page = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(dev.glassworks.manage.ManagePage::class.java)) { _, m, args ->
            if (m.name == "homeChanged") { calls += args[0] to args[1]; null } else if (m.returnType == java.lang.Boolean.TYPE) false else null
        }
        val field = HaAuth::class.java.getDeclaredField("manage").apply { isAccessible = true }
        val before = field.get(HaAuth)
        try {
            startup()
            field.set(HaAuth, page)
            for ((at, same) in listOf("http://192.0.2.66:8123" to true, "http://192.0.2.67:8123" to false)) {
                calls.clear()
                changeTheKey()
                KioskPrefs(app).run { setUrlSetting(at) { endPlace(it, sameAddress = same) } }
                ShadowLooper.idleMainLooper()
                exec.runDue()
                exec.runPeriodic()
                assertEquals(listOf<Pair<Any?, Any?>>(null to same), calls)
                assertFalse("done", KioskPrefs(app).run { placeEnded || placeEndedHere || placeFollowed })
            }
        } finally { field.set(HaAuth, before) }
    }

    /** Added without a key, as before Home Assistant gave panels one: its connection ends with its place too. */
    @Test fun aConnectionWithoutAKeyEndsWithThePlace() {
        startup()
        val port = mdns.starts.single().port
        SocketFactory.getDefault().createSocket("127.0.0.1", port).use { s ->
            s.soTimeout = 500
            val name = "Home Assistant 2026.12.1".toByteArray()
            val hello = byteArrayOf(10, name.size.toByte()) + name
            s.getOutputStream().run {
                write(byteArrayOf(0, hello.size.toByte(), 1) + hello)
                write(byteArrayOf(0, 0, 20))
                flush()
            }
            var end = System.nanoTime() + 5_000_000_000
            while (!KioskPrefs(app).haSeen && System.nanoTime() < end) Thread.sleep(10)
            assertTrue("added", KioskPrefs(app).haSeen)
            KioskPrefs(app).run { setUrlSetting("http://192.0.2.66:8123", ::endPlace) }
            ShadowLooper.idleMainLooper()
            exec.runDue()
            end = System.nanoTime() + 4_000_000_000
            var closed = false
            val buffer = ByteArray(8192)
            while (!closed && System.nanoTime() < end) {
                closed = try { s.getInputStream().read(buffer) < 0 } catch (_: java.net.SocketTimeoutException) { false } catch (_: java.io.IOException) { true }
            }
            assertTrue("its connection is closed", closed)
        }
    }

    /** Another Home Assistant was chosen: it finds a panel that waits to be added, as a new one does. */
    @Test fun startingAfreshAnnouncesAPanelToAdd() {
        startup()
        changeTheKey()
        exec.advance(1500)
        KioskPrefs(app).run { haSeen = true; setUrlSetting("http://192.0.2.66:8123", ::endPlace) }
        dev.glassworks.setup.SetupSignals.onHaSubscribed()
        ShadowLooper.idleMainLooper()
        exec.runDue()
        exec.advance(1500)
        assertEquals(RecordingMdns.Start(mdns.starts.first().port, encrypted = false, provisionable = true), mdns.starts.last())
        assertFalse("nobody has added it", KioskPrefs(app).haSeen || dev.glassworks.setup.SetupSignals.haSubscribed)
    }

    /** Driven by what Android tells the callback the device left with it. */
    @Test fun aNewAddressReadvertisesAndStopTakesTheNetworkCallbackBack() {
        var ip: String? = null
        val networks = shadowOf(app.getSystemService(ConnectivityManager::class.java))
        val before = networks.networkCallbacks.toSet()
        device = newDevice(app)
        PanelDevice::class.java.getDeclaredField("readIp").apply { isAccessible = true }.set(device, { ip })
        startup()
        val callback = (networks.networkCallbacks - before).single { it.javaClass.name.startsWith(PanelDevice::class.java.name) }
        val network = ShadowNetwork.newInstance(1)
        assertEquals("before Wi-Fi is up", 1, mdns.starts.size)
        assertEquals("no polling timer added for mDNS", 3, exec.periodic)

        fun address(now: String?, starts: Int, tell: () -> Unit) {
            ip = now
            tell()
            exec.runDue()
            exec.advance(1500)
            assertTrue(mdns.registered)
            assertEquals("$now", starts, mdns.starts.size)
        }
        address("192.0.2.10", 2) { callback.onAvailable(network) }
        address("192.0.2.10", 2) { callback.onLinkPropertiesChanged(network, LinkProperties()) }
        address("192.0.2.20", 3) { callback.onLinkPropertiesChanged(network, LinkProperties()) }
        // Another network goes, as Android 6 tells too, and then the panel's own. Back with the same address, it's announced again.
        address("192.0.2.20", 3) { callback.onLost(network); exec.runDue(); callback.onAvailable(network) }
        address("192.0.2.20", 4) { ip = null; callback.onLost(network); exec.runDue(); ip = "192.0.2.20"; callback.onAvailable(network) }

        device.stop()
        assertFalse("taken back", callback in networks.networkCallbacks)
        callback.onAvailable(network) // one that was already on its way
    }

    @Test fun callbacksAfterStopDoNotThrowRejectedExecution() {
        startup()
        val mediaPlayer = PanelDevice::class.java.getDeclaredField("mediaPlayer").apply { isAccessible = true }.get(device) as dev.glassworks.assist.ExoAudioPlayer
        val voicePlayer = PanelDevice::class.java.getDeclaredField("voicePlayer").apply { isAccessible = true }.get(device) as dev.glassworks.assist.ExoAudioPlayer
        @Suppress("UNCHECKED_CAST")
        val screenListener = PanelDevice::class.java.getDeclaredField("screenListener").apply { isAccessible = true }.get(device) as () -> Unit
        @Suppress("UNCHECKED_CAST")
        val authListener = PanelDevice::class.java.getDeclaredField("authListener").apply { isAccessible = true }.get(device) as (Boolean) -> Unit
        @Suppress("UNCHECKED_CAST")
        val dashboardsListener = PanelDevice::class.java.getDeclaredField("dashboardsListener").apply { isAccessible = true }.get(device) as (List<dev.glassworks.dashboard.Dashboard>) -> Unit

        device.stop()

        // None of these may throw RejectedExecutionException once exec is shut down.
        device.cancelVoice()
        mediaPlayer.onStateChanged?.invoke()
        voicePlayer.onStateChanged?.invoke()
        screenListener()
        authListener(false)
        dashboardsListener(emptyList())
    }

    /** The delayed task due before stop() is the normal case: it registers, once. */
    @Test fun theDelayedReadvertiseBeforeStopRegistersMdns() {
        startup()
        changeTheKey()
        val delayed = exec.detach(1500)

        delayed.run()

        assertTrue(mdns.registered)
        assertEquals("the first registration, and this one", 2, mdns.starts.size)
    }

    /** Guard: `unlessStopped` together with `server === s` (removing both makes it fail; see the class comment). */
    @Test fun theDelayedReadvertiseAfterStopRegistersNothing() {
        startup()
        changeTheKey()
        val delayed = exec.detach(1500)
        device.stop()

        delayed.run()

        assertFalse("nothing is advertised on a dead port", mdns.registered)
        assertEquals("only the first registration", 1, mdns.starts.size)
    }

    /**
     * Guard: `unlessStopped` in the delayed task (#80). stop() has withdrawn mDNS but has not yet
     * cleared `server`, so `server === s` is still true; only `stopped` keeps the task out.
     */
    @Test fun theDelayedReadvertiseThatRunsInsideStopRegistersNothing() {
        startup()
        changeTheKey()
        val delayed = exec.detach(1500)
        mdns.onStop = { mdns.onStop = null; delayed.run() }

        device.stop()

        assertFalse("nothing is advertised on a dead port", mdns.registered)
        assertEquals("only the first registration", 1, mdns.starts.size)
    }

    // ------------------------------------------------------------------ stop() between the startup steps

    /** Guard: the first step, `if (!unlessStopped { initEntities(...); acquireLocks() }) return`. */
    @Test fun aStopBeforeTheEntitiesAreBuiltBuildsNothingAndHoldsNothing() {
        logHook = { msg ->
            if (msg.startsWith("ESPHome device 'aqara-s1-plus-")) { logHook = null; device.stop() }
        }

        startup()

        assertTrue("the entities were never built", runCatching { device.entityList() }.isFailure)
        assertNull("no wake lock was even taken", ShadowPowerManager.getLatestWakeLock())
        assertNothingRunning(port = null)
    }

    /**
     * Guard: each pane's `unlessStopped { pane.start() }` and `if (!unlessStopped { updates.start() }) return`.
     * stop() lands after the entities are built and the locks taken, and before the panes start: the hook is the first read of
     * the speaker setting after that step, in applyVolume(), outside the lock.
     */
    @Test fun aStopAfterTheEntitiesAreBuiltTakesTheLocksBackAndStartsNothingMore() {
        var landed = false
        var builtWhenItLanded = false
        var lockHeldWhenItLanded = false
        val hooked = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                ReadHook(super.getSharedPreferences(name, mode)) { key ->
                    val built = runCatching { device.entityList() }.isSuccess
                    if (key == "speaker_muted" && built && !landed) {
                        landed = true
                        builtWhenItLanded = true
                        lockHeldWhenItLanded = ShadowPowerManager.getLatestWakeLock()?.isHeld == true
                        device.stop()
                    }
                }
        }
        device = newDevice(hooked)

        startup()

        assertTrue("stop() landed after the entities were built", landed && builtWhenItLanded)
        assertTrue("and after the locks were taken", lockHeldWhenItLanded)
        assertNothingRunning(port = null)
        assertTrue("no server was started", mdns.starts.isEmpty())
    }

    /**
     * Guard: `unlessStopped { pane.start() }` for each pane. stop() lands right after the wall base
     * pane started (its start schedules the Aqara cloud check on esphome-main: the hook is the end
     * of that call, inside the step). The wall base is the S1 frame's last pane, so the radio pane
     * is the next one, and it must not start.
     */
    @Test fun aStopAfterAPaneStartedStartsNoMorePanes() {
        exec.afterSchedule = { exec.afterSchedule = null; device.stop() }

        startup()

        assertNull("the radio pane, which comes after the wall base, did not start", runtime.runningRadio(app).controller)
        assertNothingRunning(port = null)
        assertTrue("no server was started", mdns.starts.isEmpty())
    }

    /**
     * Guard: the hand-over in `startServer()`, `unlessStopped { server = s; mdns.start(...) }` and
     * `if (!kept) s.stop()`. stop() lands after `s.start()` has bound the port and before the
     * hand-over, so it finds no server to stop: the hand-over must stop it itself.
     */
    @Test fun aStopBetweenTheServerStartAndTheHandOverStopsTheServerAndRegistersNothing() {
        var port = -1
        logHook = { msg ->
            val m = Regex("^API server listening on (\\d+)").find(msg)
            if (m != null && port == -1) {
                port = m.groupValues[1].toInt()
                assertTrue("the server is up when stop() lands", listens(port))
                device.stop()
            }
        }

        startup()

        assertTrue("stop() landed after the port was bound", port > 0)
        assertFalse("mDNS never registered", mdns.registered)
        assertTrue("and was never asked to", mdns.starts.isEmpty())
        assertNothingRunning(port)
    }

    /**
     * Guard: the last step, `unlessStopped { listeners; schedules }`. stop() lands right after the
     * hand-over (the hook is the end of mDNS's start, inside the step): the server and mDNS go with it,
     * and the listeners and the periodic tasks, which come next, must not be added.
     */
    @Test fun aStopRightAfterTheHandOverRegistersNoListenerAndSchedulesNothing() {
        mdns.onStart = { mdns.onStart = null; device.stop() }

        startup()

        assertEquals("the hand-over happened", 1, mdns.starts.size)
        assertNothingRunning(port = mdns.starts.single().port)
    }

    // ------------------------------------------------------------------ what "nothing is running" means

    private fun assertNothingRunning(port: Int?) {
        assertFalse("mDNS has no record", mdns.registered)
        assertNull("the radio pane is stopped", runtime.runningRadio(app).controller)
        assertNull("the update manager is stopped", runtime.updates)
        assertFalse("the wake lock is not held", ShadowPowerManager.getLatestWakeLock()?.isHeld == true)
        assertEquals("the Wi-Fi lock is not held", 0, wifiLocks())
        assertEquals("the screen listener is gone", screenListeners, listenerCount(runtime.screen))
        assertEquals("the sign-in listener is gone", authListeners, listenerCount(HaAuth))
        assertEquals("the dashboards listener is gone", dashboardListeners, listenerCount(Dashboards))
        assertEquals("no periodic task runs", 0, exec.periodic)
        assertEquals("none was scheduled after the shutdown either", 0, exec.rejectedPeriodic)
        if (port != null) assertTrue("nothing listens on the API port", stopsListening(port))
        // The settings listener shares the file of every pane's settings: a change must not reach esphome-main.
        // Robolectric delivers it on this thread, so a listener left registered is refused right here.
        val refused = exec.refusedFrom(Thread.currentThread())
        runCatching { KioskPrefs(app).speakerMuted = true }
        ShadowLooper.idleMainLooper()
        assertEquals("the settings listener is gone", refused, exec.refusedFrom(Thread.currentThread()))
    }

    private fun wifiLocks() = shadowOf(app.getSystemService(Context.WIFI_SERVICE) as WifiManager).activeLockCount

    /** A closed listening socket can take a moment to refuse connections while its accept thread winds down. */
    private fun stopsListening(port: Int): Boolean {
        val end = System.currentTimeMillis() + 3_000
        while (listens(port)) {
            if (System.currentTimeMillis() > end) return false
            Thread.sleep(25)
        }
        return true
    }

    private fun listens(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 500) }
        true
    } catch (_: java.io.IOException) {
        false
    }

    /** The private `listeners` list of one of the app's singletons: the only way to see who is registered. */
    private fun listenerCount(owner: Any): Int {
        val field = owner.javaClass.getDeclaredField("listeners").apply { isAccessible = true }
        return (field.get(owner) as Collection<*>).size
    }

    /** A settings file that reports every read, so a test can act at the moment the device reads a setting. */
    private class ReadHook(private val d: SharedPreferences, private val onRead: (String) -> Unit) : SharedPreferences by d {
        override fun getBoolean(key: String, defValue: Boolean) = d.getBoolean(key, defValue).also { onRead(key) }
        override fun getFloat(key: String, defValue: Float) = d.getFloat(key, defValue).also { onRead(key) }
    }
}
