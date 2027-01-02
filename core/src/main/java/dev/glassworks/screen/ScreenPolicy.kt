/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import dev.glassworks.frame.SleepMode
import dev.glassworks.platform.Platform
import dev.glassworks.platform.WindowBrightness
import dev.glassworks.shards.ShardSentinel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.abs
import kotlin.math.log10

/**
 * When the screen is on and how bright it is, from the frame's [presence] and [light] sources.
 *
 *  - Approaching the panel wakes the screen ([ScreenSettings.approachWakes]), and it stays on while someone is near.
 *    With [ScreenSettings.approachKeepsSaver] they find the screensaver rather than the dashboard.
 *  - After `idleOffSec` with nobody near and no touch, the screen turns off. A screensaver ([onIdle]) counts from the same
 *    last activity and never changes this deadline, so it only shows when its delay is shorter.
 *  - In "dim" (#5399) the same timeout only lowers the light ([dimmed]): whatever would light a screen that is off brings
 *    the normal brightness back, and nothing else does. Its lowest step is a [blackout], on any frame.
 *  - Brightness follows ambient light (log curve), up to `maxBrightness`.
 *  - Nothing here knows the time of day (#473): Home Assistant changes the idle timeout and the
 *    brightness limit at night, with the Panel night mode blueprint.
 *  - [hold] keeps the screen on at full brightness, past the brightness limit and the idle timeout,
 *    while something urgent is on it (a high or critical notification), until [release].
 *  - [stayOn] pauses the idle timeout and changes nothing else: no wake, no brightness. A frame with no
 *    presence sensor keeps the screen on with it until setup is done and the dashboard is up (#449).
 *  - [testHold] keeps the screen on past the idle timeout for a test run, and changes nothing else:
 *    brightness stays as it is. It ends by itself. A [sleep] asked for while it lasts (Home Assistant's away mode
 *    turning the panel off) waits for it to end: an off screen voids a Clarity run.
 *  - A voice run pauses the idle timeout while it runs ([voiceRunning]) and while it shows ([voiceShowing]), so the
 *    screen doesn't go dark in the middle of a long answer; the countdown starts again when the run ends.
 *
 * Turning the screen off uses DevicePolicyManager.lockNow() when [admin] is an active device admin. On a frame whose
 * [sleepMode] is [SleepMode.BACKLIGHT_OFF] it never does: Android's display stays on, and sleep is a [blackout]
 * (brightness 0 and a black screen over the page) that any [wake] ends.
 *
 * A wake that comes without a touch ([wake]: Home Assistant, a timer, voice, Improv, a notification)
 * holds a screen wake lock until the kiosk's own idle timeout puts the screen to sleep (#257). After a
 * lockNow() the window's keep-screen-on flag doesn't keep the screen on, so without the lock Android's
 * own `screen_off_timeout` turned it off again about 20 s after the wake.
 * Otherwise it releases KEEP_SCREEN_ON and lets the system screen_off_timeout expire.
 *
 * One per process (on the app's runtime). Everything runs on the main thread unless a member says otherwise.
 */
class ScreenPolicy(
    private val presence: PresenceSource?,
    private val light: LightSource?,
    /** The app's DeviceAdminReceiver. */
    private val admin: Class<*>,
    private val settings: (Context) -> ScreenSettings,
    /** The logcat tag. The app picks it, so its existing log filters keep working. */
    private val logTag: String,
    /** The wake lock's tag, as `dumpsys power` shows it. */
    private val wakeLockTag: String,
    /** How the frame's screen sleeps ([dev.glassworks.frame.Frame.sleepMode]). */
    private val sleepMode: SleepMode = SleepMode.LOCK,
    private val screenButton: ScreenButtonSource? = null,
) {
    /** What the screen did lately and why, for the Manage page. */
    val history = ScreenHistory()

    internal companion object {
        /** How long Android may take to say that the display went on or off as asked. */
        const val ANSWER_MS = 5_000L
        const val TICK_MS = 1000L

        /** Longer than any screensaver waits. */
        const val DUE_MS = 24 * 60 * 60 * 1000L

        /** How long the dashboard may take to be in front again once someone approaching lit a locked screen. */
        const val ARRIVE_MS = 5_000L
        /**
         * The wake lock's own timeout, a safety net if the tick stops: the tick takes it again every
         * [AWAKE_REFRESH_MS] while the screen should stay on.
         */
        const val AWAKE_MAX_MS = 10 * 60_000L
        const val AWAKE_REFRESH_MS = 60_000L
        /** The longest [testHold]: a runner renews it, so a lost runner can't hold the screen for long. */
        const val TEST_HOLD_MAX_S = 3600
        /** How long a touch on something over the screensaver keeps the screen from sleeping ([keepAwakeQuietly]). */
        const val QUIET_HOLD_MS = 30_000L
        const val TEST_HOLD_EXTRA = "test_hold"
        const val TEST_HOLD_S_EXTRA = "test_hold_s"
        /** A loopback or local network dashboard for the test hold ([testDashboard]); "" ends it. */
        const val TEST_DASHBOARD_EXTRA = "test_dashboard"
        /** The Shelly Wall Display XL's screen key, as [dev.glassworks.pane.PanelSignals.key] names it. */
        const val SCREEN_KEY = "screen"
        const val SCREEN_KEY_PRESS = "press"
        /**
         * How long a voice run may pause the idle timeout with no word from it: a safety net, so a run that never
         * ends (a lost Idle) can't keep the screen on for good. Every voice event renews it.
         */
        const val VOICE_MAX_MS = 10 * 60_000L

        /**
         * The window brightness of a [blackout]: `WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF`. On a device whose
         * lowest brightness is 0 (the lululemon Mirror's) the backlight goes off; elsewhere it is the lowest it goes.
         */
        const val BLACKOUT_BRIGHTNESS = 0f

        /** A least brightness up to here is none: the hair [WindowBrightness.least] adds. */
        private const val ANY_BRIGHTNESS = 0.001f

        /**
         * Auto brightness goes [EASE_SHARE] of what's left every [EASE_MS] until it's there, on its own clock: sensors
         * report as often as they like (an S1's once a second, a Shelly's five times), and most say nothing at all
         * once the light is steady (#4439). About four seconds from a lit room's level to a dark one's.
         */
        const val EASE_MS = 400L
        private const val EASE_SHARE = 0.3f
        /** This close to the target, the next step is the last and goes all the way. */
        private const val EASE_MIN = 0.01f
        /** Once there, a target this close isn't worth leaving for: a flickering reading would keep it moving. */
        private const val EASE_START = 0.033f

        /** The most automatic brightness may reach: [max], or full while something [held] the screen. */
        fun brightnessCap(held: Boolean, max: Float): Float = if (held) 1f else max

        /**
         * The awake floor for automatic and system brightness, alerts, touchless setup and Manage overlays
         * on a [SleepMode.BACKLIGHT_OFF] frame. A manual setting can go lower.
         */
        const val VISIBLE_FLOOR = 0.1f

        /**
         * What the window gets while awake: the policy's [brightness] (0..1, or below 0 for the system value), lifted to
         * [floor] when there is one. The system value ([system], 0..1, null if unreadable) stays the system's own,
         * with no window override, unless it is below the floor. Without a floor, [brightness] as it is.
         *
         * Why: on the lululemon Mirror 0 is the backlight off, and the system value can be 0 (a slider moved all the
         * way down, or left there by something else). Followed as it was, the panel came up awake and dark, and a
         * wake from Home Assistant didn't light it.
         */
        fun awakeBrightness(brightness: Float, system: Float?, floor: Float?): Float = when {
            floor == null -> brightness
            brightness >= 0f -> maxOf(brightness, floor)
            system != null && system < floor -> floor
            else -> brightness
        }
    }

    private lateinit var ctx: Context
    private lateinit var prefs: ScreenSettings
    private lateinit var pm: PowerManager
    private var dpm: DevicePolicyManager? = null
    private lateinit var adminComponent: ComponentName
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var brightnessObserver: ContentObserver? = null

    // --- live state, readable from any thread
    @Volatile var near = false; private set
    @Volatile var proximityRaw = Float.NaN; private set
    @Volatile var lux = Float.NaN; private set
    @Volatile var brightness = -1f; private set
    @Volatile var screenOn = true; private set

    /** Only readings from the current run count. An on-change sensor can stay quiet for hours. Main thread. */
    private var luxAt = -1L
    internal val hasLight: Boolean get() = started && light?.available(ctx) == true
    internal val luxAgeMillis: Long? get() = if (luxAt < 0L) null else SystemClock.elapsedRealtime() - luxAt

    /**
     * Asleep with the display still on ([SleepMode.BACKLIGHT_OFF]): the window at [BLACKOUT_BRIGHTNESS], and the
     * activity draws black over the page ([onBlackout]). [screenOn] is false meanwhile. Main thread.
     */
    var blackout = false; private set

    /** Lit, but down to [ScreenSettings.dimBrightness] with nobody there. [screenOn] stays true. Main thread. */
    var dimmed = false; private set
    /** The level [dim] took: another one saved since doesn't reach a screen that has stopped dimming. */
    private var dimTo = 0f
    /** Only installed for a selected screensaver. Zero ends the current idle period. */
    internal var onIdle: ((Long) -> Unit)? = null
        set(v) {
            field = v
            // The dashboard comes back to the front after the screen it was behind lit up: the screensaver first.
            if (arriving) v?.invoke(SystemClock.elapsedRealtime() - lastActivity)
        }

    /** Whether a screensaver is up now. */
    internal var saverShowing: () -> Boolean = { false }

    /** When someone approaching lit the screen, to find the screensaver there ([ScreenSettings.approachKeepsSaver]); 0 when nobody did. */
    private var arrivedAt = 0L

    /** They did just now: after a lock the dashboard takes a moment to be back in front. */
    internal val arriving: Boolean get() = arrivedAt != 0L && SystemClock.elapsedRealtime() - arrivedAt < ARRIVE_MS

    /** Whether the screensaver came for who is [arriving]. If it didn't, they have the dashboard, as anyone who uses it. */
    private fun endArrival(now: Long) {
        if (arrivedAt == 0L || arriving && (onIdle == null || saverShowing())) return
        arrivedAt = 0L
        darkPage = false
        if (!saverShowing()) lastActivity = now
    }

    /** When someone was last near a screensaver that stays: the idle timeout counts from here, the screensaver doesn't. */
    private var nearAt = 0L
    private var lastActivity = SystemClock.elapsedRealtime()
    /** The idle timeout doesn't turn the screen off before this ([keepAwakeQuietly]). */
    private var quietUntil = 0L
    /**
     * When the screen last began to follow presence. The idle timeout counts from here at the earliest, so a screensaver
     * that has been up a while in "always" doesn't go dark the moment the mode changes (#2929). Main thread.
     */
    private var followingSince = 0L
    private var wasAlways = false

    /**
     * Presence counts as activity only while the screen follows it (#2929): in "always", someone walking past doesn't
     * end or put off the screensaver. Presence is still reported (the binary_sensor).
     */
    private val followsPresence: Boolean get() = prefs.screenMode != "always"

    private var idleHandledFor = Long.MIN_VALUE
    /** Changed on main. Manage can check [held] from its request thread. */
    private val holds = CopyOnWriteArraySet<ScreenReason>()

    /** Why the idle timeout is paused ([stayOn]). Main thread. */
    private val stays = LinkedHashSet<ScreenReason>()
    private val readable = HashSet<ScreenReason>()
    internal val intercom = IntercomScreen(this)

    /** Something holds the screen on ([hold]). */
    val held: Boolean get() = holds.isNotEmpty()

    /** A [testHold] is on. Main thread. */
    var testHeld = false; private set

    /**
     * The dashboard a test shows for its hold instead of the saved one: Clarity's fake Home Assistant, on a
     * loopback address. Clarity used to point the saved dashboard there, which moved the panel's Home Assistant
     * address, and since #496 a moved address asks to sign in again (the Pixel Tablet's run, 2026-11-18). Null
     * without one, and always after the hold ends. It changes no setting and no sign-in; it lives with the hold,
     * in memory and in [TestHoldFile]. Set on the main thread; read on any (Vitro's connection asks before it sends a token).
     */
    @Volatile var testDashboard: String? = null; private set

    /** Called with the new [testDashboard] (null: back to the saved dashboard) when it changes. Main thread. */
    var onTestDashboard: ((String?) -> Unit)? = null
    /** When it ends, on [SystemClock.elapsedRealtime], which counts deep sleep too. */
    private var testHoldUntil = 0L
    /** Keeps the hold through a restart of the app; set once a context is known. */
    private var testHoldFile: TestHoldFile? = null

    /**
     * The hold in the file while Android doesn't say which boot this is (#1609): not applied, as it may be another
     * boot's, and not dropped either. [tick] asks again until it is one or the other ([resumeTestHold]).
     */
    private var keptHold: TestHoldFile.Saved? = null
    /** This boot's count once Android said it: it can't change while the app runs. */
    private var boot = TestHoldFile.NO_BOOT

    private fun testHoldFile(c: Context): TestHoldFile =
        testHoldFile ?: TestHold.file(c).also { testHoldFile = it }

    private fun boot(c: Context): Long {
        if (boot == TestHoldFile.NO_BOOT) boot = TestHold.boot(c)
        return boot
    }

    /** Saves the hold as it is now; one still waiting for its boot ([keptHold]) keeps the boot it was saved in. */
    private fun saveTestHold(c: Context, dashboard: String?) {
        val kept = keptHold?.copy(end = testHoldUntil, dashboard = dashboard)
        keptHold = kept
        if (kept != null) testHoldFile(c).write(kept) else testHoldFile(c).write(testHoldUntil, boot(c), dashboard)
    }

    /** Activity hooks: keep-screen-on flag and window brightness (0..1, or -1 = system). */
    var onKeepScreenOn: ((Boolean) -> Unit)? = null
        set(v) { field = v; v?.invoke(keepOn) }
    var onBrightness: ((Float) -> Unit)? = null
        set(v) { field = v; if (v != null) sendBrightness() }

    /** Called once per idle period before the timeout puts the screen to sleep. Main thread. */
    var onIdleTimeout: (() -> Unit)? = null

    /** A new wake supersedes a temporary one, even on an already lit screen. Main thread. */
    internal var onWake: (() -> Unit)? = null

    /** Activity hook: draw black over everything, and wake on a tap, while true ([blackout]). */
    var onBlackout: ((Boolean) -> Unit)? = null
        set(v) { field = v; v?.invoke(blackout) }

    /**
     * Activity hook: draw black over everything while true. A display that lights up shows the window's last frame until
     * there's a new one, so who walks up to find the screensaver would see the dashboard first. Main thread.
     */
    internal var onDarkPage: ((Boolean) -> Unit)? = null
        set(v) { field = v; v?.invoke(darkPage) }
    private var darkPage = false
        set(v) {
            if (field == v) return
            field = v
            onDarkPage?.invoke(v)
        }

    /** The next to walk up to this display, off by then, is to find the screensaver. A [blackout] has its own black. */
    private val nextFindsSaver: Boolean get() =
        started && sleepMode == SleepMode.LOCK && prefs.approachKeepsSaver && prefs.approachWakes

    /** The screensaver, up from here until the display is off, or the dashboard would be its last frame. Its delay is over. */
    private fun raiseSaver() {
        if (!saverShowing()) onIdle?.invoke(0)
        onIdle?.invoke(DUE_MS)
    }

    /** The display went off, or the activity pauses because it does: before the screensaver leaves with either. */
    internal fun darkenPage() {
        if (started && !pm.isInteractive && nextFindsSaver) darkPage = true
    }

    /** The activity is back in front, its screensaver too if it was due. */
    internal fun pageInFront() {
        if (started && pm.isInteractive) darkPage = false
    }

    private val windowBrightness: Float get() {
        // A device that takes no 0 would ignore it and light the black at the system's own brightness (#3912).
        if (blackout) return if (sleepMode == SleepMode.LOCK && ::ctx.isInitialized && leastBrightness > ANY_BRIGHTNESS) leastBrightness else BLACKOUT_BRIGHTNESS
        val b = when {
            visibleFloor == null -> brightness
            brightness > 0f && !prefs.autoBrightness && !held && readable.isEmpty() -> brightness
            else -> awakeBrightness(brightness, systemBrightness(), visibleFloor)
        }
        // Never brighter than it was: somebody's own setting can be lower.
        val shown = if (dimmed) minOf(maxOf(dimTo, visibleFloor ?: 0f), if (b >= 0f) b else systemBrightness() ?: 1f) else b
        return if (shown >= 0f && ::ctx.isInitialized) maxOf(shown, leastBrightness) else shown
    }

    /** [WindowBrightness.least], read once: a device's own configuration doesn't change while the app runs. */
    private val leastBrightness: Float by lazy {
        WindowBrightness.least(ctx).also { Log.i(logTag, "least window brightness $it") }
    }

    /** [VISIBLE_FLOOR] on a [SleepMode.BACKLIGHT_OFF] frame, where 0 is the backlight off; none elsewhere. */
    internal val visibleFloor: Float? = if (sleepMode == SleepMode.BACKLIGHT_OFF) VISIBLE_FLOOR else null

    /** `Settings.System.SCREEN_BRIGHTNESS` as 0..1, or null before [start] or when it can't be read. */
    private fun systemBrightness(): Float? {
        if (!::ctx.isInitialized) return null
        return runCatching {
            android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrNull()
    }

    /** Android's own adaptive brightness is on (`Settings.System.SCREEN_BRIGHTNESS_MODE` automatic); false if unreadable. */
    private fun systemAdaptiveBrightness(): Boolean = runCatching {
        android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE) ==
            android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }.getOrDefault(false)

    /** The last value [onBrightness] got. */
    private var sentBrightness = Float.NaN

    private fun sendBrightness() {
        val w = windowBrightness
        sentBrightness = w
        onBrightness?.invoke(w)
    }
    /** Fired on any state change (presence/lux/screen); used to push updates to the page. */
    var onStateChanged: (() -> Unit)? = null

    /** Extra state listeners (e.g. the ESPHome API), fired with [onStateChanged]; main thread. */
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun notifyChanged() {
        onStateChanged?.invoke()
        listeners.forEach { it() }
    }

    private var keepOn = true
    /** Keep an explicit off in effect while waiting for lockNow or Android's timeout (#522). */
    private var sleepAsked = false
    /** Keeps the screen on after a [wake], until [sleep] (#257). Main thread. */
    private var awake: PowerManager.WakeLock? = null
    private var awakeSince = 0L

    fun start(context: Context) {
        if (started) return
        started = true
        ctx = context.applicationContext
        prefs = settings(ctx)
        pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        adminComponent = ComponentName(ctx, admin)
        lastActivity = SystemClock.elapsedRealtime()
        screenOn = pm.isInteractive && !blackout
        history.begin(screenOn)
        // A screen someone turned off before the app restarted is still theirs while it stays dark.
        if (prefs.screenOffByRequest) {
            if (pm.isInteractive && !blackout) prefs.screenOffByRequest = false else offByRequest = true
        }
        // Heal a non-finite manual brightness saved by an older build so the slider and window recover.
        if (!prefs.manualBrightness.isFinite()) prefs.manualBrightness = -1f
        watchSystemBrightness()
        // The light sensor reports only on change, so auto brightness off can't wait for a reading.
        updateBrightness()
        // A hook attached before start got the window brightness without the system value (no context yet): on a
        // backlight-off frame following a system value of 0 that was the system's own, i.e. dark. Send it again now.
        if (windowBrightness != sentBrightness) sendBrightness()
        presence?.start(ctx, ::onPresence)
        luxAt = -1L
        light?.start(ctx, ::onLux)
        screenButton?.start {
            // The first press on a dimmed screen only wakes it, as any key's does.
            if (screenOn && !dimmed) {
                intercom.cancelOff()
                requestSleep(ScreenReason.BUTTON)
            } else wake(ScreenReason.BUTTON)
            dev.glassworks.pane.PanelSignals.key(SCREEN_KEY, SCREEN_KEY_PRESS)
        }
        ctx.registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        applyPresenceRange()
        handler.post(tick)
        // A test restarted the app inside its hold: the new process holds the screen from its start,
        // before the kiosk's idle timeout can turn it off.
        resumeTestHold(ctx)
        // A test hold from before start() (the intent that launched the activity) hasn't woken it yet.
        if (testHeld) wake(ScreenReason.TEST_HOLD, dropsWaitingSleep = false)
    }

    /** Undoes [start]: the sensors, the screen broadcasts, the brightness observer and the tick. [start] may run again. */
    fun stop() {
        if (!started) return
        started = false
        intercom.stop()
        arrivedAt = 0L
        darkPage = false
        dimmed = false
        onIdle?.invoke(0)
        handler.removeCallbacks(tick)
        stopEasing()
        presence?.stop(ctx)
        light?.stop(ctx)
        screenButton?.stop()
        // start() may have thrown before it registered the receiver.
        runCatching { ctx.unregisterReceiver(screenReceiver) }
        brightnessObserver?.let { ctx.contentResolver.unregisterContentObserver(it) }
        brightnessObserver = null
        if (testHeld || keptHold != null) endTestHold("stopped")
        letGo()
    }

    /** Passes the saved presence range to the presence source: null, or why it didn't take. */
    fun applyPresenceRange(): String? = if (started) presence?.setRange(ctx, prefs.presenceRangeM) else null

    val isAdmin: Boolean get() = started && dpm?.isAdminActive(adminComponent) == true

    /** Also before [start]: adb's request opens an app that isn't running, and its activity reads it before anything starts. */
    @Suppress("DEPRECATION")
    fun removeAdmin(context: Context) {
        val policy = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return
        val component = ComponentName(context, admin)
        if (policy.isDeviceOwnerApp(context.packageName)) {
            runCatching { policy.clearDeviceOwnerApp(context.packageName) }
                .onFailure { Log.w(logTag, "clearDeviceOwnerApp failed", it) }
        }
        if (policy.isAdminActive(component)) policy.removeActiveAdmin(component)
    }

    /** Touch / page interaction / voice activity. [reason]: what brings a [dimmed] screen back. */
    fun userActivity(reason: ScreenReason = ScreenReason.TOUCH) {
        arrivedAt = 0L
        onIdle?.invoke(0)
        lastActivity = SystemClock.elapsedRealtime()
        if (!keepOn) setKeepOn(true)
        endDim(reason)
    }

    /**
     * A touch on something drawn over the screensaver (a live badge): the screen stays on for at least [QUIET_HOLD_MS]
     * but the idle count isn't reset, because resetting it dismisses the screensaver ([onIdle]).
     */
    fun keepAwakeQuietly() {
        quietUntil = maxOf(quietUntil, SystemClock.elapsedRealtime() + QUIET_HOLD_MS)
        if (!keepOn) setKeepOn(true)
    }

    /**
     * Turns the screen on and keeps it on until the idle timeout counts down from now (#257), also after
     * a lockNow() sleep, when nothing else would keep it on.
     */
    fun wake(reason: ScreenReason) = wake(reason, dropsWaitingSleep = true)

    /**
     * [wake], from the policy itself when [dropsWaitingSleep] is false: a test hold's start or renewal, a [hold], the
     * screen coming back on. Those keep a sleep asked for during the test hold ([sleep]) waiting for its end; a wake
     * someone asks for (Home Assistant, a person approaching) drops it. With [toSaver] the screensaver is due
     * now, and up before the screen is lit.
     */
    private fun wake(reason: ScreenReason, dropsWaitingSleep: Boolean, toSaver: Boolean = false) {
        onWake?.invoke()
        val now = SystemClock.elapsedRealtime()
        arrivedAt = if (toSaver) now else 0L
        if (toSaver) {
            // Due whenever the screen went off: also soon after somebody used it.
            nearAt = now
            lastActivity = now - DUE_MS
            idleHandledFor = Long.MIN_VALUE // the next time it goes off is a new one
        }
        onIdle?.invoke(if (toSaver) DUE_MS else 0)
        // Without its screensaver yet, the activity is still to come back: [pageInFront].
        if (!toSaver || onIdle != null) darkPage = false
        endArrival(now)
        Log.i(logTag, "wake ($reason)")
        offByRequest = false
        if (dropsWaitingSleep) {
            intercom.cancelOff()
            sleepAfterTestHold = null
        }
        if (!toSaver) lastActivity = now
        if (!pm.isInteractive) waking = Asked(reason, now) // on already, it lights nothing
        setKeepOn(true)
        keepAwake()
        endDim(reason)
        if (blackout) endBlackout(reason)
    }

    /** Back from [dimmed], at the brightness the policy says now. */
    private fun endDim(reason: ScreenReason) {
        if (!dimmed) return
        dimmed = false
        history.on(reason)
        if (prefs.autoBrightness && !lux.isNaN()) updateBrightness(immediate = true)
        sendBrightness()
    }

    /** The idle timeout in "dim". Again and again while nobody comes: the level or its lowest step may be picked meanwhile. */
    private fun dim(reason: ScreenReason) {
        if (prefs.dimBrightness <= 0f && visibleFloor == null) {
            Log.i(logTag, "dim (idle) to black")
            onIdle?.invoke(0)
            startBlackout()
            history.black(reason)
            return
        }
        if (!dimmed) Log.i(logTag, "dim (idle)")
        dimmed = true
        dimTo = prefs.dimBrightness
        history.dimmed(reason)
        if (windowBrightness != sentBrightness) sendBrightness()
    }

    /**
     * Another level for [dim] (main thread): a dimmed screen takes it at once. A bright one, one that's off and one that's
     * black only have it saved, so a new level never lights the screen up. [reason]: who set it.
     */
    fun refreshDim(reason: ScreenReason = ScreenReason.SETTINGS) {
        // Not once it's on its way off, or no longer on Dim: that's for the next [tick] to bring back, or Android to turn off.
        if (dimmed && !sleepAsked && keepOn && prefs.screenMode == "dim" && prefs.idleOffSec > 0) dim(reason)
    }

    /** Back from a [blackout]: the page shows again, at the brightness the policy says now. */
    private fun endBlackout(reason: ScreenReason) {
        blackout = false
        screenOn = true
        history.on(reason)
        onBlackout?.invoke(false)
        // The light may have changed while it was dark: go straight to the new target.
        if (prefs.autoBrightness && !lux.isNaN()) updateBrightness(immediate = true)
        sendBrightness()
        notifyChanged()
    }

    /**
     * [SleepMode.BACKLIGHT_OFF]'s sleep, and the lowest step of [dim] on every other frame: Android's display stays on (no
     * lockNow, keep-screen-on stays, the wake lock stays), and only the light goes. The tick keeps the wake lock while it lasts.
     */
    private fun startBlackout() {
        if (blackout) return
        tellStay()
        dimmed = false
        blackout = true
        screenOn = false
        stopEasing() // the wake goes straight to the room's level
        setKeepOn(true)
        sendBrightness()
        onBlackout?.invoke(true)
        notifyChanged()
    }

    private fun keepAwake() {
        @Suppress("DEPRECATION")
        val wl = awake ?: pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE, wakeLockTag
        ).apply { setReferenceCounted(false) }.also { awake = it }
        wl.acquire(AWAKE_MAX_MS)
        awakeSince = SystemClock.elapsedRealtime()
    }

    /** The screen may go off now: the idle timeout said so, or something else turned it off. */
    private fun letGo() {
        awake?.takeIf { it.isHeld }?.release()
    }

    /**
     * Wakes the screen and keeps it on, at full brightness, past the brightness limit and the idle
     * timeout, until [release] with the same [reason]. Several reasons can hold it at once.
     */
    fun hold(reason: ScreenReason) {
        val first = holds.isEmpty()
        holds += reason
        if (started) wake(reason, dropsWaitingSleep = false)
        if (first) refreshBrightness(immediate = true)
    }

    /**
     * Keeps the screen on past the idle timeout for a test run, such as Clarity's (#240), for [seconds]
     * from now, or ends that at once when [seconds] is 0 or less. A new one while it is on moves the end.
     * Brightness stays as it is, so a test measures the panel as it would be. It
     * changes no setting: it lives in memory and in [TestHoldFile], which carries it through a restart
     * of the app (a test restarts it) and not past a reboot. It ends by itself, so a test that crashed
     * can't leave the screen on, and at [stop].
     */
    fun testHold(context: Context, seconds: Int) {
        if (seconds <= 0) {
            keptHold = null
            testHoldFile(context).clear()
            if (testHeld) endTestHold("ended")
            return
        }
        val s = minOf(seconds, TEST_HOLD_MAX_S)
        Log.i(logTag, "test hold ${if (testHeld) "renewed" else "on"} for $s s")
        testHeld = true
        ShardSentinel.events.testHold()
        testHoldUntil = SystemClock.elapsedRealtime() + s * 1000L
        saveTestHold(context, testDashboard ?: keptHold?.dashboard)
        if (started) wake(ScreenReason.TEST_HOLD, dropsWaitingSleep = false)
    }

    /**
     * Shows [url] instead of the saved dashboard for the rest of the test hold ([testDashboard]), or ends that
     * when [url] is blank. Refused, with a log line, for an address off this device or without a hold.
     */
    fun setTestDashboard(context: Context, url: String) {
        val want = url.trim().ifEmpty { null }
        val kept = keptHold
        when {
            // The one a hold still waiting for its boot would bring back.
            want == null && testDashboard == null && kept?.dashboard != null -> {
                keptHold = kept.copy(dashboard = null).also { testHoldFile(context).write(it) }
                Log.i(logTag, "test dashboard off (cleared)")
                return
            }
            // Said again, so a runner that asks twice reads the same answer (perfrun.py testdash).
            want == testDashboard -> {
                if (want != null) Log.i(logTag, "test dashboard on: ${origin(want)} (already)")
                return
            }
            want != null && !TestHoldFile.isTestDashboard(want) -> {
                Log.w(logTag, "test dashboard refused: only http on 127.0.0.1, localhost or a local network address")
                return
            }
            want != null && !testHeld -> {
                Log.w(logTag, "test dashboard refused: no test hold")
                return
            }
        }
        testDashboard = want
        if (testHeld) saveTestHold(context, want)
        Log.i(logTag, if (want != null) "test dashboard on: ${origin(want)}" else "test dashboard off (cleared)")
        onTestDashboard?.invoke(want)
    }

    /**
     * The hold a test left in [TestHoldFile] when it restarted the app. Read at [start], and before an intent's extras
     * apply: the intent that launches the app comes before [start], and must see the hold it changes (a cold launch
     * with `test_dashboard ''` would otherwise clear nothing, and the hold's dashboard would come back at [start]).
     * While Android doesn't say which boot this is, the hold waits ([keptHold]) and [tick] reads it again: a panel must
     * never show a test's dashboard on a guess.
     */
    private fun resumeTestHold(c: Context) {
        val kept = keptHold
        if (testHeld && kept == null) return
        val file = testHoldFile(c)
        val now = SystemClock.elapsedRealtime()
        val saved = file.read(now, boot(c), TEST_HOLD_MAX_S * 1000L, Platform.hasBootCount)
        if (saved == null) {
            keptHold = file.unproven(now, TEST_HOLD_MAX_S * 1000L)
            if (kept == null && keptHold != null) Log.i(logTag, "test hold kept: Android doesn't say which boot this is, asking again")
            if (kept != null && keptHold == null) {
                Log.i(logTag, "test hold dropped: it is over, or another boot's")
                if (testHeld) saveTestHold(c, testDashboard)     // the one a test started meanwhile goes on
            }
            return
        }
        keptHold = null
        val fresh = !testHeld
        testHeld = true
        ShardSentinel.events.testHold()
        testHoldUntil = saved.end
        if (fresh) Log.i(logTag, "test hold resumed for ${(saved.end - now + 999) / 1000} s")
        if (saved.dashboard != testDashboard) {
            testDashboard = saved.dashboard
            saved.dashboard?.let { Log.i(logTag, "test dashboard resumed: ${origin(it)}") }
            if (kept != null) onTestDashboard?.invoke(saved.dashboard)     // the page is up with the saved dashboard by now
        }
        if (kept != null && fresh && started) wake(ScreenReason.TEST_HOLD, dropsWaitingSleep = false)
    }

    /** scheme://host:port, for the log. */
    private fun origin(url: String): String =
        runCatching { java.net.URI(url).let { "${it.scheme}://${it.authority}" } }.getOrDefault("?")

    /**
     * An intent's [TEST_HOLD_EXTRA]: `true` holds for [TEST_HOLD_S_EXTRA] seconds (1800 without it),
     * `false` ends it; then its [TEST_DASHBOARD_EXTRA] ([setTestDashboard]). Removed once applied, so a
     * recreated activity doesn't apply them again.
     */
    fun applyTestHoldExtra(context: Context, intent: Intent) {
        if (intent.hasExtra(TEST_HOLD_EXTRA) || intent.hasExtra(TEST_DASHBOARD_EXTRA)) resumeTestHold(context)
        if (intent.hasExtra(TEST_HOLD_EXTRA)) {
            testHold(context, if (intent.getBooleanExtra(TEST_HOLD_EXTRA, false)) intent.getIntExtra(TEST_HOLD_S_EXTRA, 1800) else 0)
            intent.removeExtra(TEST_HOLD_EXTRA)
        }
        // After the hold, so one intent can start both.
        intent.getStringExtra(TEST_DASHBOARD_EXTRA)?.let {
            intent.removeExtra(TEST_DASHBOARD_EXTRA)
            setTestDashboard(context, it)
        }
    }

    /** The idle timeout counts from now, so the screen doesn't go dark at once. */
    private fun endTestHold(why: String) {
        keptHold = null
        testHoldFile?.clear()
        testHeld = false
        Log.i(logTag, "test hold off ($why)")
        lastActivity = SystemClock.elapsedRealtime()
        if (testDashboard != null) {
            testDashboard = null
            Log.i(logTag, "test dashboard off ($why)")
            onTestDashboard?.invoke(null)
        }
        // The sleep the hold kept off, now: not when the policy stops (the activity goes; the next start decides).
        val pending = sleepAfterTestHold
        sleepAfterTestHold = null
        if (pending != null && why != "stopped") sleep(pending, asked = true)
    }

    /** Lift a dim screen while a message is visible. Only [keepOn] pauses the idle timeout. */
    fun stayReadable(reason: ScreenReason, on: Boolean, keepOn: Boolean = true) {
        stayOn(reason, on && keepOn)
        if (visibleFloor == null) return
        val changed = if (on) readable.add(reason) else readable.remove(reason)
        if (changed && started && windowBrightness != sentBrightness) sendBrightness()
    }

    /**
     * Pauses the idle timeout while [on], for [reason]. Several reasons can pause it at once, and the countdown
     * starts from the moment the last one ends. Unlike [hold] it neither wakes the screen nor lifts the brightness
     * limit: a screen that is off stays off, so a panel whose Home Assistant goes away at night stays dark.
     */
    fun stayOn(reason: ScreenReason, on: Boolean) {
        if (on) {
            if (stays.add(reason)) {
                arrivedAt = 0L
                onIdle?.invoke(0)
                Log.i(logTag, "stay on ($reason)")
            }
        } else if (stays.remove(reason)) {
            Log.i(logTag, "stay on ended ($reason)")
            countFromNow()
        }
    }

    /**
     * Whether the screen is off because someone turned it off (Home Assistant, an intent, the screen key), not the idle
     * timeout: nothing but a [wake] lights it again. Main thread.
     */
    var offByRequest = false
        private set(v) {
            field = v
            // Kept across a restart of the app: a sleep Home Assistant asked for outlives it (#2489).
            if (::prefs.isInitialized) prefs.screenOffByRequest = v
        }

    /** The [wakeFor]s that keep the screen on, by reason: when each ends on its own, on [SystemClock.elapsedRealtime]. */
    private val wakes = HashMap<ScreenReason, Long>()

    /**
     * Wakes the screen for [reason] as a touch would, and no more (a shard, #2489): false, and nothing changes, while it's
     * [offByRequest], since a touch is the person's own choice and this isn't. Then pauses the idle timeout as [stayOn]
     * does until [endWake], a sleep someone asks for, or [maxMs]. Main thread.
     */
    fun wakeFor(reason: ScreenReason, maxMs: Long = AWAKE_MAX_MS): Boolean {
        if (!started) return false
        if (offByRequest) {
            history.refused(reason)
            return false
        }
        wake(reason)
        wakes[reason] = SystemClock.elapsedRealtime() + maxMs
        stayOn(reason, true)
        return true
    }

    /** Ends [reason]'s [wakeFor]: the idle timeout counts from now. Nothing when it has none. Main thread. */
    fun endWake(reason: ScreenReason) {
        if (wakes.remove(reason) != null) stayOn(reason, false)
    }

    private fun endWakes() {
        wakes.keys.toList().forEach(::endWake)
    }

    /** When the voice run last said something ([voiceRunning], [voiceShowing]), on [SystemClock.elapsedRealtime]. */
    private var voiceAt = 0L

    /**
     * A voice run is in progress, from the wake word or push-to-talk through the answer and any follow-up question
     * ([on]), or over ([on] false: idle or an error). Called on every voice event. It pauses the idle timeout as
     * [stayOn] does, and the countdown starts again when the run ends. Waking the screen stays with the caller.
     */
    fun voiceRunning(on: Boolean) = voice(ScreenReason.VOICE_RUN, on)

    /**
     * The voice run said something without changing its state (what was heard, the answer's text): renews a run in
     * progress against [VOICE_MAX_MS], and starts nothing outside one.
     */
    fun voiceRenew() {
        if (ScreenReason.VOICE_RUN in stays || ScreenReason.VOICE_SHOWN in stays) voiceAt = SystemClock.elapsedRealtime()
    }

    /** Keep the screen on through the closing moments of the voice overlay, as in [voiceRunning]. */
    fun voiceShowing(on: Boolean) = voice(ScreenReason.VOICE_SHOWN, on)

    private fun voice(reason: ScreenReason, on: Boolean) {
        if (on) voiceAt = SystemClock.elapsedRealtime()
        stayOn(reason, on)
    }

    /** Lets go of a [hold]. The idle timeout counts from now, so the screen doesn't go dark at once. */
    fun release(reason: ScreenReason) {
        if (!holds.remove(reason)) return
        Log.i(logTag, "release ($reason)")
        countFromNow()
        if (holds.isEmpty()) refreshBrightness(immediate = true)
    }

    /** Remote off waits for the call controls. The physical key goes straight to [requestSleep]. */
    fun sleep(reason: ScreenReason) {
        if (intercom.deferOff(reason)) return
        requestSleep(reason)
    }

    private fun requestSleep(reason: ScreenReason) {
        if (testHeld) {
            // A test run's screen stays on; the panel goes dark as asked once the hold ends (unless a wake comes first).
            sleepAfterTestHold = reason
            Log.i(logTag, "sleep ($reason) after the test hold")
            return
        }
        sleep(reason, asked = true)
    }

    /** A [sleep] asked for during a [testHold], done when the hold ends or expires; a [wake] drops it. */
    private var sleepAfterTestHold: ScreenReason? = null

    /**
     * [asked]: someone turned the screen off (Home Assistant), not the idle timeout. Without device admin, "always" then
     * waits for the system timeout; after an idle sleep it keeps the screen on again if the mode changed to "always".
     */
    private fun sleep(reason: ScreenReason, asked: Boolean) {
        arrivedAt = 0L
        if (nextFindsSaver) raiseSaver() else onIdle?.invoke(0)
        if (asked) {
            offByRequest = true
            endWakes()
        }
        if (sleepMode == SleepMode.BACKLIGHT_OFF) {
            Log.i(logTag, "sleep ($reason) backlight off")
            startBlackout()
            history.off(reason)
            return
        }
        Log.i(logTag, "sleep ($reason) admin=$isAdmin")
        leaving = Asked(reason, SystemClock.elapsedRealtime())
        waking = null
        letGo()
        if (isAdmin) {
            try {
                dpm?.lockNow()
                sleepAsked = asked
                return
            } catch (e: SecurityException) {
                Log.w(logTag, "lockNow failed", e)
            }
        }
        // Fallback: let the system timeout turn the screen off.
        setKeepOn(false)
        sleepAsked = asked
    }

    private inner class Asked(val reason: ScreenReason, private val at: Long) {
        fun recent() = SystemClock.elapsedRealtime() - at < ANSWER_MS
    }

    /** What [wake] and [sleep] last asked Android's display for, until it says so ([screenReceiver]). */
    private var waking: Asked? = null
    private var leaving: Asked? = null

    /** What keeps the screen on past the idle timeout: [from] when nobody was there any more, as of the [tick] at [at]. */
    private class Stay(var by: ScreenReason, val from: Long, var at: Long, var past: Boolean = false)
    private var stay: Stay? = null

    /** Each [tick], before it counts [by] as activity: did the screen stay on only for that? [someone] is there all the same. */
    private fun noteStay(now: Long, by: ScreenReason?, someone: Boolean, timeoutSec: Int) {
        if (by == null || timeoutSec <= 0) return tellStay()
        var k = stay
        // Somebody used the panel, or stood there, since: it would have stayed on until now without this too.
        if (k == null || !k.past && (someone || lastActivity != k.at)) {
            k = Stay(by, if (someone) now else maxOf(lastActivity, nearAt, followingSince), now).also { stay = it }
        }
        k.at = now
        if (!k.past) k.by = by // the one there as the timeout passes
        if (!dimmed && now - k.from >= timeoutSec * 1000L) k.past = true
    }

    /** What kept it on is over: once, and only if the screen would have gone off or dimmed by then. */
    private fun tellStay() {
        stay?.takeIf { it.past }?.let { history.stayed(it.by) }
        stay = null
    }

    /** Something that kept the screen on ended. Another may go on: [stay] doesn't take this for somebody's use. */
    private fun countFromNow() {
        val now = SystemClock.elapsedRealtime()
        stay?.let { if (it.at == lastActivity) it.at = now }
        lastActivity = now
    }

    private fun setKeepOn(v: Boolean) {
        if (v) sleepAsked = false
        if (keepOn == v) return
        keepOn = v
        // It was waiting for Android's timeout, which won't come now. With the display off already, Android has yet to say so.
        if (v && leaving != null && pm.isInteractive) leaving = null
        onKeepScreenOn?.invoke(v)
    }

    private val tick = object : Runnable {
        override fun run() {
            handler.postDelayed(this, TICK_MS)
            // Whatever became of the activity and Android's broadcasts: a lit display isn't left black.
            if (!arriving) pageInFront()
            if (keptHold != null) resumeTestHold(ctx)
            if (testHeld && SystemClock.elapsedRealtime() >= testHoldUntil) endTestHold("expired")
            intercom.tick()
            if (wakes.isNotEmpty()) {
                val t = SystemClock.elapsedRealtime()
                wakes.filterValues { t >= it }.keys.forEach(::endWake)
            }
            if ((ScreenReason.VOICE_RUN in stays || ScreenReason.VOICE_SHOWN in stays) && SystemClock.elapsedRealtime() - voiceAt >= VOICE_MAX_MS) {
                Log.w(logTag, "voice run silent for ${VOICE_MAX_MS / 1000} s: idle timeout back on")
                stayOn(ScreenReason.VOICE_RUN, false)
                stayOn(ScreenReason.VOICE_SHOWN, false)
            }
            val always = prefs.screenMode == "always"
            val dims = prefs.screenMode == "dim"
            if (wasAlways && !always) followingSince = SystemClock.elapsedRealtime()
            wasAlways = always
            if (!screenOn && !blackout) return
            // Android can light the display without going through wake(). In Always mode the window flag
            // alone may still let Android time out. Never race a power-off whose broadcast is pending.
            val needsLock = if (awake?.isHeld == true) {
                SystemClock.elapsedRealtime() - awakeSince >= AWAKE_REFRESH_MS
            } else {
                always && !blackout || dims
            }
            if (needsLock && !sleepAsked && pm.isInteractive) keepAwake()
            if (blackout) {
                // Black at Dim's lowest step, and the screen is to turn off now (Home Assistant at night, say).
                if (sleepMode == SleepMode.LOCK && prefs.screenMode == "presence" && prefs.idleOffSec > 0 && keepOn && pm.isInteractive) {
                    sleep(ScreenReason.MODE, asked = false)
                }
                return
            }
            if (dimmed && (always || prefs.idleOffSec <= 0)) endDim(ScreenReason.MODE)
            if (dims && !sleepAsked) setKeepOn(true)
            if (always) {
                tellStay()
                if (!sleepAsked) setKeepOn(true)
                if (onIdle == null) return
            }
            val now = SystemClock.elapsedRealtime()
            val saverStays = prefs.approachKeepsSaver && (arriving || saverShowing())
            if (near && !always && saverStays) nearAt = now
            // Near while dimmed: who comes near isn't to wake it, or it wouldn't be ([approached]).
            val someone = near && !dimmed && !always && !saverStays
            val by = holds.firstOrNull() ?: stays.firstOrNull() ?: ScreenReason.TEST_HOLD.takeIf { testHeld }
            val timeoutSec = if (always) 0 else prefs.idleOffSec
            noteStay(now, by, someone, timeoutSec)
            if (someone || by != null) lastActivity = now
            val due = timeoutSec > 0 && keepOn && now >= quietUntil && now - maxOf(lastActivity, nearAt, followingSince) >= timeoutSec * 1000L
            if (due) {
                // lockNow can be retried until SCREEN_OFF arrives, including after an explicit off.
                if (idleHandledFor != lastActivity) {
                    idleHandledFor = lastActivity
                    if (!sleepAsked && pm.isInteractive) onIdleTimeout?.invoke()
                }
                if (!dims) sleep(ScreenReason.idle(timeoutSec), asked = false) else if (!sleepAsked) dim(ScreenReason.idle(timeoutSec))
            }
            // Dimmed, the screensaver keeps its own time.
            if (!due || dimmed && dims) {
                when {
                    keepOn && pm.isInteractive -> onIdle?.invoke(now - lastActivity)
                    // Waiting for Android's timeout, unless something came up that wants the panel.
                    pm.isInteractive && nextFindsSaver && holds.isEmpty() && stays.isEmpty() && !testHeld -> raiseSaver()
                    else -> {
                        // Off a moment ago, and the activity hasn't paused yet: the black first.
                        darkenPage()
                        onIdle?.invoke(0)
                    }
                }
                endArrival(now)
            }
        }
    }

    private var systemScreenOff = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val on = i.action == Intent.ACTION_SCREEN_ON
            Log.i(logTag, "screen ${if (on) "ON" else "OFF"}")
            if (!on) {
                systemScreenOff = true
                darkenPage()
                // Late, from the sleep before somebody walked up: they have the screensaver already.
                if (!arriving || !pm.isInteractive) onIdle?.invoke(0)
                screenOn = false
                dimmed = false
                val asked = leaving?.takeIf { !keepOn || it.recent() }
                leaving = null
                if (asked == null) waking = null // whatever woke it before has nothing to do with what lights it next
                tellStay()
                history.off(asked?.reason ?: ScreenReason.POWER)
                if (easing) updateBrightness(immediate = true) // nobody sees the rest of the way
                // Turned off by the power key or anything else: don't hold it against that. Not when a wake
                // already turned it on again (a late broadcast from the sleep before it).
                if (!pm.isInteractive) {
                    arrivedAt = 0L
                    letGo()
                }
                notifyChanged()
                return
            }
            // Android holds a sleep's broadcast back until the wake's before it is through: that one can come with the
            // display off again. Taken for lit, it would drop the black and not wake for who walks up next.
            if (!pm.isInteractive) return
            // A real system SCREEN_OFF followed by SCREEN_ON wakes even out of blackout; a stray
            // SCREEN_ON with no preceding SCREEN_OFF leaves an active blackout intact.
            val wasSystemOff = systemScreenOff
            if (wasSystemOff) intercom.cancelOff()
            systemScreenOff = false
            if (blackout && wasSystemOff) {
                wake(ScreenReason.POWER, dropsWaitingSleep = false)
                return
            }
            screenOn = !blackout
            if (screenOn) history.on(waking?.takeIf { it.recent() }?.reason ?: ScreenReason.POWER)
            waking = null
            if (!arriving) {
                lastActivity = SystemClock.elapsedRealtime()
                pageInFront()
            }
            setKeepOn(true)
            // Android drops the window's brightness while the screen is off, and takes it back only with the window's
            // next layout: on an S1 a still page could stay at the system's setting, bright in a dark room, until the
            // light changed (#3912). Asked again, whatever it is by now, so it never undoes a newer value.
            sendBrightness()
            notifyChanged()
        }
    }

    /**
     * The camera saw someone arrive while the proximity sensor already read near ([PresenceRelay.onArrival], #1922), so
     * [near] didn't change: the same as an approach. A phone's proximity sensor that reads near while the screen is
     * off mustn't keep the camera from waking it. Main thread.
     */
    fun arrived() {
        if (!started) return
        Log.i(logTag, "presence arrived (near already)")
        approached()
    }

    private fun approached() {
        if (dimmed) {
            if (!prefs.approachWakes) return history.refused(ScreenReason.APPROACH)
            Log.i(logTag, "wake (${ScreenReason.APPROACH})")
            endDim(ScreenReason.APPROACH)
        }
        val now = SystemClock.elapsedRealtime()
        val keeps = prefs.approachKeepsSaver
        if (followsPresence) {
            if (keeps && (!screenOn || !keepOn || arriving || saverShowing())) {
                nearAt = now
                // Up early ([raiseSaver]), it stays due: the idle timeout can be shorter than its own delay.
                if (saverShowing() || (!keepOn && nextFindsSaver)) lastActivity = now - DUE_MS
                // It was about to go off with nobody near.
                if (!sleepAsked) setKeepOn(true)
            } else {
                onIdle?.invoke(0)
                lastActivity = now
            }
        }
        // Presence is still reported in "always" (the binary_sensor); only the wake waits for the mode (#601).
        if (screenOn) return
        if (prefs.approachWakes) wake(ScreenReason.APPROACH, dropsWaitingSleep = true, toSaver = keeps)
        else history.refused(ScreenReason.APPROACH)
    }

    private fun onPresence(nowNear: Boolean, raw: Float) {
        proximityRaw = raw
        if (nowNear == near) return
        near = nowNear
        Log.i(logTag, "presence ${if (near) "NEAR" else "far"} (raw=$raw)")
        if (near) approached()
        notifyChanged()
    }

    private fun onLux(value: Float) {
        val prev = lux
        lux = value
        luxAt = if (value.isFinite() && value >= 0f) SystemClock.elapsedRealtime() else -1L
        updateBrightness()
        if (prev.isNaN() || abs(prev - lux) > maxOf(5f, prev * 0.2f)) notifyChanged()
    }

    /**
     * Re-applies the brightness policy after a settings change (main thread). [immediate] jumps to the new target
     * instead of easing toward it (a new Max auto brightness from Home Assistant, #477).
     */
    fun refreshBrightness(immediate: Boolean = false) {
        if (!started) return
        updateBrightness(immediate)
        // Changing modes or holding the screen can change the floor at the same level.
        if (visibleFloor != null && windowBrightness != sentBrightness) sendBrightness()
    }

    /**
     * The system brightness slider (notification shade) only writes Settings.System.SCREEN_BRIGHTNESS;
     * our own brightness is a window override that beats it. This app never writes that setting, so a
     * change there, with Android's adaptive brightness off, is the user moving the slider: switch auto
     * brightness off and follow the system value. Turning auto brightness back on (Home Assistant or app
     * settings) resumes it.
     *
     * With Android's adaptive brightness on (the default on phones), Android writes that setting itself as
     * the room's light changes, and those writes look the same as a slider move: they turned our auto
     * brightness off by itself a little after it was turned on (#1962). They're left alone then.
     */
    private fun watchSystemBrightness() {
        val startedAt = SystemClock.elapsedRealtime()
        val uri = android.provider.Settings.System.getUriFor(android.provider.Settings.System.SCREEN_BRIGHTNESS)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                // Followed or not, a system value below the visible floor changes what the window gets.
                if (visibleFloor != null && windowBrightness != sentBrightness) sendBrightness()
                if (SystemClock.elapsedRealtime() - startedAt < 30_000) return // boot-time writes by the firmware
                if (!prefs.autoBrightness && prefs.manualBrightness <= 0f) return // already following the system
                if (systemAdaptiveBrightness()) return // Android's own writes as the light changes (#1962)
                Log.i(logTag, "system brightness slider moved: following it (auto brightness off)")
                prefs.autoBrightness = false
                prefs.manualBrightness = 0f // <= 0: no window override, i.e. the system value
                refreshBrightness()
                notifyChanged()
            }
        }
        ctx.contentResolver.registerContentObserver(uri, false, observer)
        brightnessObserver = observer
    }

    /** Fixed brightness from Home Assistant or settings: turns auto brightness off (main thread). */
    fun setManualBrightness(b: Float) {
        if (!b.isFinite()) return
        prefs.manualBrightness = b.coerceIn(0.01f, 1f)
        prefs.autoBrightness = false
        refreshBrightness()
    }

    /**
     * Effective awake brightness (0.01..1) for the manual Brightness slider: saved manual level (or [savedManual]
     * before [start]), else the active window brightness, else Android's system brightness (treating 0 as a valid
     * reading rather than falling back to 100%). Only the fallback applies [visibleFloor]. Safe from any thread.
     */
    fun currentBrightness(savedManual: Float = -1f): Float {
        val manual = (if (::prefs.isInitialized) prefs.manualBrightness else savedManual).takeIf { it.isFinite() && it > 0f }
        val sys = systemBrightness()
        val effective = when {
            manual != null -> manual
            brightness >= 0f -> awakeBrightness(brightness, sys, visibleFloor)
            sys != null -> awakeBrightness(-1f, sys, visibleFloor).let { if (it >= 0f) it else sys }
            else -> 1f
        }
        return effective.coerceIn(0.01f, 1f)
    }

    /** On the way to the room's level: [ease] is due. Main thread. */
    private var easing = false
    private val ease = Runnable { updateBrightness(stepping = true) }

    private fun stopEasing() {
        easing = false
        handler.removeCallbacks(ease)
    }

    private fun updateBrightness(immediate: Boolean = false, stepping: Boolean = false) {
        if (!prefs.autoBrightness || lux.isNaN()) {
            stopEasing()
            val manual = if (prefs.autoBrightness) -1f else prefs.manualBrightness.let { if (it.isFinite() && it > 0f) it else -1f }
            if (brightness != manual) {
                brightness = manual
                sendBrightness()
                notifyChanged()
            }
            return
        }
        val max = brightnessCap(held, prefs.maxBrightness)
        val min = minOf(prefs.minBrightness, max)
        // 0 lux -> min, ~1000 lux -> max, logarithmic in between.
        val t = (log10(lux.coerceAtLeast(0f) + 1f) / 3f).coerceIn(0f, 1f)
        val target = min + (max - min) * t
        val left = target - brightness
        val jump = immediate || brightness < 0f || !screenOn || dimmed
        if (!jump && !stepping) {
            if (easing) return // the next step goes toward the new target
            // The darkest and the brightest are always reached, also from close by and bit by bit.
            if (abs(left) <= EASE_START && t > 0f && t < 1f) return
        }
        stopEasing()
        if (left == 0f) return
        // The last step goes all the way: a share of what's left never gets there.
        val arrives = jump || abs(left) * (1f - EASE_SHARE) <= EASE_MIN
        brightness = if (arrives) target else brightness + left * EASE_SHARE
        // Dimmed, the room's light goes on being followed underneath, mostly without the window's changing.
        if (!dimmed || windowBrightness != sentBrightness) sendBrightness()
        if (!arrives) {
            easing = true
            handler.postDelayed(ease, EASE_MS)
        }
    }

    /** The Screen page's "Right now" line for [hardware] ([ScreenHardware.status]). The raw readings go to logcat only. */
    fun status(hardware: ScreenHardware): String {
        Log.i(logTag, "status: presence=${if (near) "near" else "far"} (raw $proximityRaw) lux=$lux brightness=$brightness admin=$isAdmin")
        return hardware.status(near, lux, if (dimmed) windowBrightness else brightness)
    }
}
