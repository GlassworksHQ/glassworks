/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.text.StaticLayout
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.autofill.AutofillManager
import java.io.File
import java.nio.ByteBuffer

/**
 * What the running Android can do. This is the only place in the app that reads
 * `Build.VERSION.SDK_INT` (`PlatformConfinementTest` fails the build otherwise). Every query names
 * a capability, and says why it has the boundary it has. Callers never see an API level.
 *
 * The queries live in an open class so a test can build one for any level without Robolectric:
 * [Platform] is the one for the device the app runs on.
 *
 * The call a query guards, when it is above Android 10, goes in a nested `private object ApiNN` (as [Api30] here),
 * never inline in the class that asks: Android 10 would verify that whole class again at every start
 * (docs/research/art-start-path.md, StartPathVerifyTest).
 */
open class PlatformApi(
    /** The API level this instance answers for. Use it for logs, not for decisions. */
    val apiLevel: Int,
) {
    /**
     * `ConnectivityManager.registerDefaultNetworkCallback` exists (Android 7). Below it,
     * [registerDefaultNetworkCallback] asks for every network with internet instead.
     */
    val hasDefaultNetworkCallback: Boolean get() = apiLevel >= 24

    /** `LocaleList` and `Configuration.getLocales`/`setLocales` exist (Android 7). Below it, `Configuration.locale`. */
    val hasLocaleList: Boolean get() = apiLevel >= 24

    /** `AccessibilityAction.ACTION_SET_PROGRESS` exists (Android 7): a slider can be set to a value, not only stepped. */
    val hasSetProgressAction: Boolean get() = apiLevel >= 24

    /** `DevicePolicyManager.reboot` exists (Android 7): a device owner can restart the device. */
    val hasDeviceOwnerReboot: Boolean get() = apiLevel >= 24

    /** `Process.getStartElapsedRealtime` exists (Android 7). Below it, `/proc/self/stat` has the start time. */
    val hasProcessStartTime: Boolean get() = apiLevel >= 24

    /**
     * `logcat -v epoch` exists (Android 7). Below it, `logcat` rejects `-v epoch` and exits, so callers must fall
     * back to `-v threadtime`.
     */
    val hasLogcatEpoch: Boolean get() = apiLevel >= 24

    /**
     * The system CA store has ISRG Root X1, Let's Encrypt's root (Android 7.1). Below it, HTTPS to a host on it
     * (raw.githubusercontent.com, GitHub's release assets) fails unless the app adds the root ([HttpsTrust]).
     * Android 7.0's Network Security Config could add it too, but only from XML for the whole app.
     */
    val hasIsrgRootX1: Boolean get() = apiLevel >= 25

    /** Android's TLS provider supports TLS 1.3 from Android 10. */
    val hasTls13: Boolean get() = apiLevel >= 29

    /**
     * The hidden `ActivityManager.getService()` exists (Android 8). Below it, the same service is
     * `ActivityManagerNative.getDefault()`. Only reflection reaches either.
     */
    val hasActivityManagerGetService: Boolean get() = apiLevel >= 26

    /** `NotificationChannel` exists, and a notification must name one (Android 8). */
    val hasNotificationChannels: Boolean get() = apiLevel >= 26

    /**
     * `Context.startForegroundService` exists, and a background app may only start a service this
     * way (Android 8). Below it, `startService` is the call.
     */
    val hasForegroundServiceStart: Boolean get() = apiLevel >= 26

    /**
     * Android enforces per-app "Install unknown apps" (`PackageManager.canRequestPackageInstalls`,
     * Android 8). Below it there is no per-app check, only the device-wide unknown-sources setting.
     */
    val hasPerAppUnknownSources: Boolean get() = apiLevel >= 26

    /**
     * The engine for the JavaScript in dashboard cards runs here (Android 8): its library (engines/engine-vitro-scripts) is built for
     * API 26. Below it those cards stay web cards, and nobody is offered the setting.
     */
    val hasScriptEngine: Boolean get() = apiLevel >= 26

    /** `layoutInDisplayCutoutMode` exists (Android 9). */
    val hasDisplayCutoutMode: Boolean get() = apiLevel >= 28

    /** `PackageInfo.signingInfo` exists (Android 9). Below it, only `signatures` is filled. */
    val hasSigningInfo: Boolean get() = apiLevel >= 28

    /** `PackageInfo.longVersionCode` exists (Android 9). Below it, `versionCode` is an Int. */
    val hasLongVersionCode: Boolean get() = apiLevel >= 28

    /**
     * `Service.startForeground` takes the service types (Android 10). Below it, the call has no
     * types and the manifest's types do not exist.
     */
    val hasForegroundServiceTypes: Boolean get() = apiLevel >= 29

    /**
     * `startForeground` throws a `SecurityException` for a type whose runtime permission is not
     * granted, such as microphone without `RECORD_AUDIO` (Android 14, for apps targeting it). Below
     * it the type is accepted, and only the access itself is refused.
     */
    val foregroundServiceTypesNeedTheirPermission: Boolean get() = apiLevel >= 34

    /** `Settings.Panel` (the Wi-Fi sheet over the app) exists (Android 10). */
    val hasSettingsPanel: Boolean get() = apiLevel >= 29

    /** A drawable's rounded outline can be read back: `Outline.getRadius` (and `GradientDrawable`'s getters) exist (Android 7). */
    val hasGradientDrawableGetters: Boolean get() = apiLevel >= 24

    /**
     * `SSLParameters.setEndpointIdentificationAlgorithm` exists (Android 7): a TLS socket checks the host name in its
     * handshake. Below it, the caller checks the session with HttpsURLConnection's default HostnameVerifier.
     */
    val hasEndpointIdentification: Boolean get() = apiLevel >= 24

    /** `android.icu.text.BreakIterator` exists (Android 7): Unicode line breaking as the platform lays text out. Below it, `java.text.BreakIterator`. */
    val hasIcuBreakIterator: Boolean get() = apiLevel >= 24

    /** `android.icu.text.RuleBasedCollator` with numeric collation (ICU's, as a browser's `Intl.Collator`). */
    val hasIcuCollator: Boolean get() = apiLevel >= 24

    /**
     * A hardware-accelerated canvas draws `Paint.setShadowLayer` around shapes, not only text (Android 9). Below it,
     * a shape's soft shadow has to be drawn some other way.
     */
    val hasHardwareShapeShadows: Boolean get() = apiLevel >= 28

    /** ImageDecoder can stream animated WebP into an AnimatedImageDrawable (Android 9). */
    val hasImageDecoder: Boolean get() = apiLevel >= 28

    /** Worker thread. Check the advertised canvas before allocating frames. The caller handles decode errors. */
    fun decodeAnimatedImage(bytes: ByteArray, maxPixels: Int): Drawable? =
        if (hasImageDecoder) Api28.decodeAnimatedImage(bytes, maxPixels) else null

    /** TextView and StaticLayout can account for fallback fonts when spacing lines (Android 9). */
    val hasFallbackLineSpacing: Boolean get() = apiLevel >= 28

    /** Match TextView's fallback spacing. Earlier releases use the builder's original line metrics. */
    fun withFallbackSpacing(builder: StaticLayout.Builder): StaticLayout.Builder =
        if (hasFallbackLineSpacing) Api28.withFallbackSpacing(builder) else builder

    /**
     * A TextView lays out even its "boring" one-line text with fallback fonts' line heights (`BoringLayout.isBoring`
     * and `make` with `useFallbackLineSpacing`, Android 13): text a view draws itself the same way does too.
     */
    val hasBoringFallbackLineSpacing: Boolean get() = apiLevel >= 33

    /** `Font.Builder` can load a variable font from memory (Android 10). */
    val hasFontBuilder: Boolean get() = apiLevel >= 29

    /** `Paint.getUnderlinePosition` and `getUnderlineThickness` read the font's own underline (Android 10). */
    val hasPaintUnderlineMetrics: Boolean get() = apiLevel >= 29

    /** `TextView.setJustificationMode` (API 26): CSS's `text-align: justify`. */
    val hasTextJustification: Boolean get() = apiLevel >= 26

    /** `Paint.getFontVariationSettings` exists (Android 8). Below it, a paint has no variation settings. */
    val hasPaintFontVariations: Boolean get() = apiLevel >= 26

    /** `Paint.getWordSpacing` exists (Android 10). Below it, a paint's word spacing is always 0. */
    val hasPaintWordSpacing: Boolean get() = apiLevel >= 29

    /**
     * `Canvas.drawDoubleRoundRect` exists (Android 10): a ring between two rounded rects, which Skia draws analytically.
     * Below it, the ring is an even-odd path, which Skia rasterizes into a coverage mask on the RenderThread.
     */
    val hasDoubleRoundRect: Boolean get() = apiLevel >= 29

    /**
     * An app can keep what it draws as a recording of its own (`android.graphics.RenderNode`, Android 10). Below it, a drawable is
     * recorded again whenever its view is.
     */
    val hasRenderNode: Boolean get() = apiLevel >= 29

    /**
     * `SurfaceView` hides its SurfaceControl automatically when an ancestor stops drawing it
     * (`RenderNode.PositionUpdateListener.positionLost`, Android 10). Below Android 10 (verified on API 23, 26, 27, 28
     * emulators; clean from API 29, 30, 34), a `VISIBLE` `SurfaceView` inside a `GONE` cached view stays live in
     * SurfaceFlinger and punches through another view's `SurfaceView` hole (#4799).
     */
    val surfaceViewHidesWithParent: Boolean get() = apiLevel >= 29

    /**
     * A view tree tells when a drawn frame reached the screen (`ViewTreeObserver.registerFrameCommitCallback`,
     * Android 10). Below it, a frame drawn is all a window can know of (Vitro's surface recovery goes by draws there).
     */
    val hasFrameCommitCallbacks: Boolean get() = apiLevel >= 29

    /**
     * A window that loses its drawing surface can crash the app while a `SurfaceView` in it moves (#4949). Only Android 10
     * releases the surface before the workers that move the `SurfaceView` are done with it: 9 has no such loss, and 11
     * keeps the surface.
     */
    val lostSurfaceCrashesSurfaceViews: Boolean get() = apiLevel == 29

    /**
     * A frame HWUI drew into its scratch buffer, because the window's own didn't come, is reported as committed though it
     * never reached the screen (#5481). Vitro's surface recovery looks twice there.
     */
    val scratchFramesReportAsCommitted: Boolean get() = apiLevel == 29

    /**
     * A view can keep Android's Back swipe off a part of itself near the screen's side (`setSystemGestureExclusionRects`,
     * Android 10, which brought the swipe). Below it there's no such swipe.
     */
    val hasGestureExclusion: Boolean get() = apiLevel >= 29

    /**
     * `Typeface.Builder` can open a font file at a variation (`'wght' 500`) (Android 8). Below it, a variable font
     * loads at its default instance only, and other weights are the nearest static face or a synthesized bold.
     */
    val hasTypefaceBuilder: Boolean get() = apiLevel >= 26

    /** A bitmap's pixels lie outside the app's Java heap (API 26); before, they count against its limit. */
    val hasNativeBitmaps: Boolean get() = apiLevel >= 26

    /**
     * A clickable view takes keyboard focus by itself (`View.FOCUSABLE_AUTO`, Android 8), and `View.getFocusable`
     * exists. Below it, a control must be made focusable for keys to reach it.
     */
    val hasFocusableAuto: Boolean get() = apiLevel >= 26

    /** Turns off Android's own fill on a focused [view], which draws its focus itself (Android 8). Older Android has no such fill. */
    fun noFocusHighlight(view: View) { if (hasFocusableAuto) Api26.noFocusHighlight(view) }

    /**
     * Hardware drawing tells each parent which view below it changed (`ViewParent.onDescendantInvalidated`,
     * Android 8). Below it, the change climbs through `invalidateChildInParent` instead.
     */
    val hasDescendantInvalidated: Boolean get() = apiLevel >= 26

    /**
     * A window reports each frame's phases (`Window.addOnFrameMetricsAvailableListener`, Android 7) with the vsync it
     * was meant for (`FrameMetrics.INTENDED_VSYNC_TIMESTAMP`, Android 8), which ties a frame to Clarity's clock. Below
     * it, Clarity's frame split (dev.glassworks.clarity.ClarityFrames) records nothing.
     */
    val hasFrameMetrics: Boolean get() = apiLevel >= 26

    /** `View.setImportantForAutofill` is Android 8's: before, no autofill service reads a view. */
    private val hasAutofill: Boolean get() = apiLevel >= 26

    /**
     * Only Android 11 (API 30) dereferences a null `AutofillManager.mService` on visibility changes
     * (`notifyViewVisibilityChangedInternal` -> `startAutofillIfNeededLocked` -> `ensureServiceClientAddedIfNeededLocked`).
     * Android 10 and earlier lack that branch; Android 12+ checks `mService == null` in `tryAddServiceClientIfNeededLocked` (#4660).
     */
    private val hasNullAutofillVisibilityBug: Boolean get() = apiLevel == 30

    /**
     * Cached result of the Android 11 autofill-service check: `true` if autofill is supported, `false` if cleanly
     * confirmed unsupported, `null` if not yet probed (or if a probe threw/timed out, which is never cached).
     */
    @Volatile
    private var autofillSupported: Boolean? = null

    /**
     * Whether this window should exclude its root from autofill on Android 11 because the system lacks a working
     * autofill service (#4660). Returns `false` immediately with zero IPC on every other Android version.
     *
     * On API 30, `AutofillManager.isAutofillSupported()` returns `false` on its first line when `mService == null`
     * without throwing; `PackageManager.FEATURE_AUTOFILL` is checked as a second reason to say no. Any exception or
     * timeout (including in manager or feature lookups) indicates a transient failure or a live service that timed out,
     * so it returns `false` without caching and leaves password managers enabled. An administrator policy that forbids
     * autofill also answers `false` from `isAutofillSupported()`, which is harmless to guard because autofill is already
     * disabled for that user.
     */
    fun shouldGuardAutofill(context: Context): Boolean {
        if (!hasNullAutofillVisibilityBug) return false
        autofillSupported?.let { return !it }
        val supported = Api26.probeAutofillSupport(context) ?: return false
        autofillSupported = supported
        return !supported
    }

    /** Clears the cached [shouldGuardAutofill] result for unit tests that switch autofill availability in one process. */
    fun resetAutofillSupportForTest() { autofillSupported = null }

    /** No autofill service may read what's typed in [view] (or its children when a [ViewGroup]), or offer to keep it. */
    fun noAutofill(view: View) { if (hasAutofill) Api26.noAutofill(view) }

    /** `View.setImportantForContentCapture` exists (Android 11). */
    val hasContentCaptureImportance: Boolean get() = apiLevel >= 30

    /**
     * Keeps [view] (and its children when a [ViewGroup]) out of Android's Content Capture service on Android 11+,
     * so dashboard cards aren't walked on layout or handed to Android's suggestions (#4869). TalkBack and autofill
     * stay untouched.
     */
    fun noContentCapture(view: View) { if (hasContentCaptureImportance) Api30.noContentCapture(view) }

    /**
     * Keeps a window's root [view] (decor view, popup content, or overlay root) and its descendants out of autofill
     * on Android 11 builds that lack a working autofill service (#4660). Leaves every other device untouched.
     */
    fun guardAutofill(view: View) {
        if (shouldGuardAutofill(view.context)) Api26.noAutofill(view)
    }

    /** Same as [guardAutofill] for a [Window]'s `decorView`. */
    fun guardAutofill(window: Window) {
        if (shouldGuardAutofill(window.context)) Api26.noAutofill(window.decorView)
    }

    /** `View.setAccessibilityPaneTitle`, which TalkBack announces a sheet by, exists (Android 9). */
    val hasAccessibilityPaneTitle: Boolean get() = apiLevel >= 28

    /** [title] is what TalkBack says as [view], a screen or a sheet of its own, appears (Android 9). */
    fun paneTitle(view: View, title: String) { if (hasAccessibilityPaneTitle) Api28.paneTitle(view, title) }

    /** TalkBack can jump to [view] as a heading (Android 9). */
    fun heading(view: View) { if (hasAccessibilityPaneTitle) Api28.heading(view) }

    /**
     * An activity that draws under Android's bars, which stay and are see-through, and around the cutout. What it says
     * keeps clear of them by [safeAreaInsets].
     */
    @Suppress("DEPRECATION") // the flags work on every version this runs on
    fun drawUnderBars(window: Window) {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (hasDisplayCutoutMode) Api28.aroundCutout(window)
        if (apiLevel >= 29) Api29.clearNavigationBar(window)
    }

    /**
     * `AccessibilityNodeInfo.setHintText`, which TalkBack reads after a control's name (what selecting it does), exists
     * (Android 8). Below it a node has no hint.
     */
    val hasAccessibilityHintText: Boolean get() = apiLevel >= 26

    /** [text] is what TalkBack says a control is for, after what's in it (Android 8). */
    fun hintText(info: AccessibilityNodeInfo, text: String) { if (hasAccessibilityHintText) Api26.hintText(info, text) }

    /**
     * `AccessibilityNodeInfo.setStateDescription` exists (Android 11): a slider can tell TalkBack what its value reads
     * as (`2,700 K`). Below it, TalkBack reads a slider's value as a percentage of its range.
     */
    val hasStateDescription: Boolean get() = apiLevel >= 30

    /** `WindowInsetsController` and `setDecorFitsSystemWindows` exist (Android 11). */
    val hasWindowInsetsController: Boolean get() = apiLevel >= 30

    /** Precise location is only asked about together with approximate location: alone, Android may deny it without a question (Android 12). */
    val preciseLocationNeedsApproximate: Boolean get() = apiLevel >= 31

    /** Android takes the second no to a runtime permission for good, without "Don't ask again" (Android 11). */
    val secondNoIsForGood: Boolean get() = apiLevel >= 30

    /** A keyboard can give a field a text with a `TextAttribute`, by calls of its own (Android 13). */
    val hasTextAttributes: Boolean get() = apiLevel >= 33

    /** `InputConnection.replaceText` exists (Android 14). */
    val hasTextReplacement: Boolean get() = apiLevel >= 34

    /** Enter immersive mode on Android 11 and up. False leaves the window to its caller's legacy flags. */
    fun hideSystemBarsWithInsets(window: Window, edgeToEdge: Boolean = true): Boolean {
        if (!hasWindowInsetsController) return false
        Api30.hideSystemBars(window, edgeToEdge)
        return true
    }

    /** Hide system bars on an attached popup root view (Android 11+). False leaves it to legacy flags. */
    fun hideViewSystemBars(view: View): Boolean {
        if (!hasWindowInsetsController) return false
        Api30.hideViewSystemBars(view)
        return true
    }

    /** True when [window] draws behind the soft keyboard and must pad its own content (`onKeyboardCovers`). */
    fun edgeToEdgeBehindKeyboard(window: Window, immersive: Boolean): Boolean =
        immersive || (apiLevel >= 35 && window.context.applicationInfo.targetSdkVersion >= 35 && !window.isFloating)

    /** Android's navigation buttons are dark, for something light under them, or light again (Android 8). */
    @Suppress("DEPRECATION")
    fun darkNavigationButtons(window: Window, dark: Boolean) {
        if (apiLevel < 26) return
        val now = window.decorView.systemUiVisibility
        window.decorView.systemUiVisibility = if (dark) now or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else now and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
    }

    /**
     * What to keep clear of in a window that draws under Android's bars ([drawUnderBars]) and resizes for the keyboard, in
     * px: left, top, right and bottom as [safeAreaInsets], then the keyboard's height above that bottom. Before Android 11
     * nothing names the keyboard: the system window insets hold it or the bar, and Android 10 was seen to leave out the
     * stable ones that tell them apart. No bar is as high as [KEYBOARD_DP], and no keyboard as low.
     */
    @Suppress("DEPRECATION")
    fun barsAndKeyboard(insets: WindowInsets, root: View): IntArray {
        if (hasWindowInsetsController) return safeAreaInsets(insets, root).let { it + (Api30.imeBottom(insets) - it[3]).coerceAtLeast(0) }
        val cut = if (apiLevel >= 28) Api28.cutout(insets) else null
        val left = maxOf(insets.systemWindowInsetLeft, cut?.get(0) ?: 0)
        val top = maxOf(insets.systemWindowInsetTop, cut?.get(1) ?: 0)
        val right = maxOf(insets.systemWindowInsetRight, cut?.get(2) ?: 0)
        val low = insets.systemWindowInsetBottom
        val barBottom = if (low < KEYBOARD_DP * root.resources.displayMetrics.density) low else insets.stableInsetBottom
        val bottom = maxOf(barBottom, cut?.get(3) ?: 0)
        return intArrayOf(left, top, right, bottom, (low - bottom).coerceAtLeast(0))
    }

    /** Bottom space occupied by the soft keyboard in these insets. Older releases need the visible window frame. */
    fun imeBottom(insets: WindowInsets): Int = if (hasWindowInsetsController) Api30.imeBottom(insets) else 0

    /**
     * What a page's `env(safe-area-inset-*)` reads from these insets, in px (left, top, right, bottom): the visible
     * system bars and the display cutout (Android 9), the larger on each side. Never the keyboard: Android 11 reports
     * the bars alone; before it, the bars' share is the smaller of the system window insets (the keyboard taken in
     * when the window resizes for it, 0 where the frame took or hid the bars) and the stable ones (the bars as if
     * shown, consumed or not), and nothing for a bar the window's legacy immersive flags hide ([root]'s, the decor's:
     * the navigation bar's sides, the status bar's top), whose stable inset still counts it.
     */
    fun safeAreaInsets(insets: WindowInsets, root: View? = null): IntArray {
        val bars = if (hasWindowInsetsController) Api30.systemBars(insets) else legacySystemBars(insets, root)
        val cut = if (apiLevel >= 28) Api28.cutout(insets) else null
        return IntArray(4) { maxOf(bars[it], cut?.get(it) ?: 0) }
    }

    @Suppress("DEPRECATION") // The only reports before Android 11 (Api30.systemBars).
    private fun legacySystemBars(i: WindowInsets, root: View?): IntArray {
        val ui = root?.systemUiVisibility ?: 0
        val navigation = ui and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION == 0
        val status = ui and View.SYSTEM_UI_FLAG_FULLSCREEN == 0
        fun side(window: Int, stable: Int, shown: Boolean) = if (shown) minOf(window, stable) else 0
        return intArrayOf(
            side(i.systemWindowInsetLeft, i.stableInsetLeft, navigation), side(i.systemWindowInsetTop, i.stableInsetTop, status),
            side(i.systemWindowInsetRight, i.stableInsetRight, navigation), side(i.systemWindowInsetBottom, i.stableInsetBottom, navigation),
        )
    }

    /** `WindowManager.currentWindowMetrics` exists (Android 11): actual window bounds in multi-window frames. */
    val hasWindowMetrics: Boolean get() = apiLevel >= 30

    /**
     * Android shows its own indicator while an app uses the camera (Android 12): the panel's own camera
     * dot would only repeat it. Below it, nothing says the camera is in use unless the app does.
     */
    val hasSystemCameraIndicator: Boolean get() = apiLevel >= 31

    /**
     * Android's resolver answers mDNS `.local` names (Android 12, its DnsResolver module). Below it, a lookup of
     * `homeassistant.local` fails in every app and in GeckoView, though the name answers on the network (#449).
     */
    val resolvesLocalNames: Boolean get() = apiLevel >= 31

    /**
     * An app may update itself without a tap (Android 12): a PackageInstaller session can ask for
     * `USER_ACTION_NOT_REQUIRED`. Android still asks when the app lacks
     * `UPDATE_PACKAGES_WITHOUT_USER_ACTION` or "Install unknown apps", or when the new APK targets
     * too old an API for the device. Below it the session cannot ask, and Android always asks.
     */
    val canInstallWithoutUserAction: Boolean get() = apiLevel >= 31

    /**
     * The lowest targetSdk the new APK needs for [canInstallWithoutUserAction] to install it with no tap, or null
     * below Android 12. From `SessionParams.setRequireUserAction`'s docs (read 2026-11-16): 29 on Android 12, 30 on
     * 13, 31 on 14, 33 on 15, 34 on 16, 35 on 17. AOSP's code agrees up to 15 (`SILENT_INSTALL_ALLOWED`); its public
     * main branch still says 33 after that, so this follows the stricter docs. Past 17 the docs say only that it goes
     * up: one level a year, as from 15 to 17, is a guess.
     */
    val silentInstallMinTarget: Int? get() = when {
        apiLevel < 31 -> null
        apiLevel < 33 -> 29
        apiLevel == 33 -> 30
        apiLevel == 34 -> 31
        else -> apiLevel - 2
    }

    /**
     * The battery broadcast's `EXTRA_PLUGGED` can say `BatteryManager.BATTERY_PLUGGED_DOCK` (Android 13): the device
     * charges from a dock. Below it no value means a dock, and only `ACTION_DOCK_EVENT` can say so.
     */
    val hasDockPowerSource: Boolean get() = apiLevel >= 33

    /** `ActivityManager.getHistoricalProcessExitReasons` exists (Android 11). Below it, the reason a process ended is not kept. */
    val hasApplicationExitInfo: Boolean get() = apiLevel >= 30

    /** `Settings.Global.BOOT_COUNT` exists (Android 7): one boot told from the next. Below it, [bootCount] is null. */
    val hasBootCount: Boolean get() = apiLevel >= 24

    /**
     * How an ordinary app opens a Wi-Fi hotspot for setup (#197). From Android 8, the public
     * `WifiManager.startLocalOnlyHotspot`. Below it there is none, and the hidden `setWifiApEnabled`
     * (reflection, no hidden-API blocks before Android 9) is the way.
     */
    val hotspotKind: HotspotKind get() = if (apiLevel >= 26) HotspotKind.LOCAL_ONLY else HotspotKind.HIDDEN_AP

    /**
     * The runtime permission a setup hotspot needs, or null for none. From Android 13 (for apps targeting
     * it), `NEARBY_WIFI_DEVICES`. Android 8 to 12 ask for fine location instead. The hidden API below
     * Android 8 needs only install-time permissions.
     */
    val hotspotPermission: String? get() = when {
        apiLevel >= 33 -> Manifest.permission.NEARBY_WIFI_DEVICES
        apiLevel >= 26 -> Manifest.permission.ACCESS_FINE_LOCATION
        else -> null
    }

    /**
     * The runtime permission an app needs to post notifications, or null for none (#1930). From Android 13 (for apps
     * targeting it), `POST_NOTIFICATIONS`: off until the app asks and the person allows it. Below it notifications are
     * on unless the person turns them off.
     */
    val notificationPermission: String? get() = if (apiLevel >= 33) Manifest.permission.POST_NOTIFICATIONS else null

    /**
     * The person (or Android 13's unanswered [notificationPermission]) hasn't turned this app's notifications off
     * (`NotificationManager.areNotificationsEnabled`, Android 7). Below it Android can't say, so true.
     */
    fun notificationsAllowed(context: Context): Boolean = apiLevel < 24 ||
        runCatching { context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != false }.getOrDefault(true)

    /** A local-only hotspot refuses to start while location is off (Android 8 to 12). From 13 the nearby permission replaces it. */
    val hotspotNeedsLocationOn: Boolean get() = apiLevel in 26..32

    /**
     * An app may turn the Wi-Fi radio on (`WifiManager.setWifiEnabled`). From Android 10, for apps targeting it,
     * only the device owner or a system app may; the call returns false.
     */
    val appCanEnableWifi: Boolean get() = apiLevel < 29

    /** A hotspot reservation describes its network as a `SoftApConfiguration` (Android 11). Below it, a `WifiConfiguration`. */
    val hasSoftApConfiguration: Boolean get() = apiLevel >= 30

    /**
     * The flag to add to a `PendingIntent` that the system must be able to fill in (the package
     * installer adds the session result). From Android 12 the mutability must be stated; below it
     * the flag does not exist and every PendingIntent is mutable.
     */
    val mutablePendingIntentFlag: Int get() = if (apiLevel >= 31) PendingIntent.FLAG_MUTABLE else 0

    /**
     * Options for an activity `PendingIntent` that must bring the app back from the background, such
     * as the restart alarm: the app lends it its own right to start activities (the overlay app-op,
     * or being HOME). From Android 15, for apps targeting 35, a PendingIntent no longer gets that by
     * default, and AlarmManager lends none of its own. The option exists from Android 14; below it
     * the default already lends it, so null.
     */
    fun backgroundStartOptions(): Bundle? = if (apiLevel >= 34) Api34.backgroundStartOptions() else null

    /**
     * Calls [callback] as the default network comes, goes and changes. Below Android 7 there is no
     * default-network callback, so it hears every network with internet: callers that only react to
     * "something changed" get the same signal.
     */
    fun registerDefaultNetworkCallback(cm: ConnectivityManager, callback: ConnectivityManager.NetworkCallback) {
        if (hasDefaultNetworkCallback) cm.registerDefaultNetworkCallback(callback)
        else cm.registerNetworkCallback(
            NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback,
        )
    }

    /**
     * Has [socket] check the host name in its TLS handshake, where Android can ([hasEndpointIdentification]); gives
     * whether it does. Below it, nothing changes: the caller checks the session with HttpsURLConnection's default
     * HostnameVerifier after the handshake, as it should in any case.
     */
    fun checkHostInHandshake(socket: javax.net.ssl.SSLSocket): Boolean {
        if (!hasEndpointIdentification) return false
        socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        return true
    }

    /**
     * Registers a receiver for a system broadcast that apps outside this one may also send. From
     * Android 13 the flag is required. Below it, a receiver registered without one is exported.
     */
    fun registerExportedReceiver(context: Context, receiver: BroadcastReceiver, filter: IntentFilter) {
        if (apiLevel >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }

    /**
     * Makes [service] a foreground service with exactly [types] (a subset of its manifest types).
     * Without types, Android 14 starts it with every manifest type and throws when one of them
     * lacks its permission. Below Android 10 the types are dropped.
     */
    fun startForeground(service: Service, id: Int, notification: Notification, types: Int) {
        if (hasForegroundServiceTypes) service.startForeground(id, notification, types)
        else service.startForeground(id, notification)
    }

    /**
     * Why this app's process [processName] last ended: an `ApplicationExitInfo.REASON_*` value. Null
     * when the platform keeps no reasons ([hasApplicationExitInfo]) or has none for that process yet.
     */
    fun lastExitReason(context: Context, processName: String): Int? {
        if (!hasApplicationExitInfo) return null
        return Api30.lastExitReason(context, processName)
    }

    /** How one of this app's processes ended, as Android kept it ([processExit]). */
    class ProcessExit(
        /** An `ApplicationExitInfo.REASON_*` value. */
        val reason: Int,
        /** Android's own words for it (the signal, the ANR's subject), if any. */
        val description: String?,
        /** When it ended, ms since the epoch. */
        val atWallMs: Long,
    )

    /**
     * How this app's process [pid] ended: null when the platform keeps no reasons ([hasApplicationExitInfo]) or has
     * none for that process. Never throws.
     */
    fun processExit(context: Context, pid: Int): ProcessExit? {
        if (!hasApplicationExitInfo) return null
        return runCatching { Api30.processExit(context, pid) }.getOrNull()
    }

    /** Android keeps a native crash's tombstone with its exit record (`ApplicationExitInfo.getTraceInputStream`): Android 12. */
    val hasNativeCrashTombstones: Boolean get() = apiLevel >= 31

    /**
     * The tombstone of process [pid]'s native crash, at most [maxBytes] of it: null when the platform keeps none
     * ([hasNativeCrashTombstones]), the process didn't end in a native crash, or it can't be read. Never throws. A
     * shard crash is traced to the shard whose library it names (#940).
     */
    fun nativeCrashTrace(context: Context, pid: Int, maxBytes: Int): ByteArray? {
        if (!hasNativeCrashTombstones) return null
        return runCatching { Api30.nativeCrashTrace(context, pid, maxBytes) }.getOrNull()
    }

    /** How many times this device has booted ([hasBootCount]); null below Android 7, or where the device doesn't say. */
    fun bootCount(context: Context): Int? =
        if (!hasBootCount) null
        else runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }.getOrNull()

    /**
     * The Wi-Fi link's details: from the network's capabilities from Android 12, where `getConnectionInfo`
     * hides them from an app without the location permission, and from [wifi] below it, or where a
     * device leaves the capabilities without them.
     */
    @Suppress("DEPRECATION")
    fun wifiInfo(capabilities: NetworkCapabilities?, wifi: WifiManager?): WifiInfo? =
        (if (apiLevel >= 31) capabilities?.transportInfo as? WifiInfo else null)
            ?: runCatching { wifi?.connectionInfo }.getOrNull()

    /**
     * When this process started, in ms on the elapsed-realtime clock: from Android 7 Android says; below, the start
     * time in [procSelfStat] (`/proc/self/stat`), as the diagnostics pane reads it (#198). Null when that can't be
     * read: unknown, not a guess.
     */
    fun processStartElapsedMs(
        procSelfStat: () -> String? = { runCatching { java.io.File("/proc/self/stat").readText() }.getOrNull() },
        ticksPerSecond: () -> Long = { Os.sysconf(OsConstants._SC_CLK_TCK) },
    ): Long? =
        if (hasProcessStartTime) Process.getStartElapsedRealtime()
        else procSelfStat()?.let(::procStatStartTicks)?.let { ticks -> ticksPerSecond().takeIf { it > 0 }?.let { ticks * 1000 / it } }

    /** `Context.bindService` takes the thread its callbacks come on (Android 10). Below it they come on the main thread, which may be busy. */
    val hasBindServiceExecutor: Boolean get() = apiLevel >= 29

    /** `Context.bindService`, with [connection] called off the main thread where Android can ([hasBindServiceExecutor]). */
    fun bindService(context: Context, intent: Intent, connection: ServiceConnection, flags: Int): Boolean =
        if (hasBindServiceExecutor) Api29.bindService(context, intent, connection, flags) else context.bindService(intent, connection, flags)

    /** `PowerManager.getCurrentThermalStatus`, Android's own throttling level (Android 10). Below it there is none. */
    val hasThermalStatus: Boolean get() = apiLevel >= 29

    /** Android's thermal status now, a `PowerManager.THERMAL_STATUS_*`; null below Android 10 ([hasThermalStatus]). */
    fun thermalStatus(context: Context): Int? {
        if (!hasThermalStatus) return null
        return context.getSystemService(PowerManager::class.java)?.currentThermalStatus
    }

    /** The home screen is a role from Android 10 (`RoleManager.ROLE_HOME`), which an app asks for with Android's own dialog. */
    val hasHomeRole: Boolean get() = apiLevel >= 29

    /** This app is the home screen: it holds the home role (Android 10+), or Android's HOME intent goes to it (older). */
    fun isHomeApp(context: Context): Boolean = runCatching {
        // The role where Android has it, as askHome asks for it; else the HOME intent, as askHome's settings page sets it.
        val roles = if (hasHomeRole) context.getSystemService(RoleManager::class.java)?.takeIf { it.isRoleAvailable(RoleManager.ROLE_HOME) } else null
        if (roles != null) roles.isRoleHeld(RoleManager.ROLE_HOME)
        else context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName == context.packageName
    }.getOrDefault(false)

    /**
     * Asks Android to make this app the home screen, from [activity]: the home role's dialog on Android 10+ (started for
     * a result, as the role dialog needs), else Android's home settings. False when Android had nothing to open.
     */
    fun askHome(activity: Activity, requestCode: Int): Boolean {
        if (hasHomeRole) runCatching {
            val roles = activity.getSystemService(RoleManager::class.java)
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
                activity.startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), requestCode)
                return true
            }
        }
        return runCatching { activity.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }.isSuccess
    }

    /**
     * Whether the recent apps may show [activity]'s last screen (`Activity.setRecentsScreenshotEnabled`, Android 13): not while
     * something private is on it. Below 13 only `FLAG_SECURE` keeps it out, and that takes every screenshot too: nothing then.
     */
    fun recentsPicture(activity: Activity, allowed: Boolean) {
        if (apiLevel >= 33) Api33.recentsPicture(activity, allowed)
    }

    /** Marks a copied text as private (`ClipDescription.EXTRA_IS_SENSITIVE`): Android 13 then doesn't show it on the screen. None shows one before. */
    fun markPrivate(clip: android.content.ClipData) {
        if (apiLevel >= 33) Api33.markPrivate(clip)
    }

    /** An [Intent] extra, read with the typed getter from Android 13 and the deprecated one below. */
    fun intentExtra(intent: Intent, name: String): Intent? =
        if (apiLevel >= 33) Api33.intentExtra(intent, name)
        else @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>(name)

    /** Device-protected storage context (Android 7+), readable before user unlock during Direct Boot. */
    fun deviceProtectedContext(context: Context): Context =
        if (apiLevel >= 24) context.createDeviceProtectedStorageContext() else context

    /**
     * Where a line of [text] may end, as offsets, its own end the last: by Unicode's rules ([hasIcuBreakIterator]). A
     * device's `java.text` is ICU too; only a JVM test's has rules of its own (it keeps "µS/cm" whole).
     */
    fun lineBreaks(text: String): List<Int> {
        if (hasIcuBreakIterator) Api24.lineBreaks(text)?.let { return it }
        val breaks = java.text.BreakIterator.getLineInstance()
        breaks.setText(text)
        breaks.first()
        return generateSequence { breaks.next().takeIf { it != java.text.BreakIterator.DONE } }.toList()
    }

    // The calls above Android 10, each in a class of its own and reached only behind its query. Android 10's verifier
    // can't find them, and one it can't find in PlatformApi itself would have it verify PlatformApi, Platform and
    // everything that extends them again at every start (docs/research/art-start-path.md, StartPathVerifyTest).
    // Their arguments and results are types Android 10 has.

    private companion object {
        const val KEYBOARD_DP = 100
    }

    private object Api24 {
        fun lineBreaks(text: String): List<Int>? {
            // The SDK check next to the calls, so the legacy NewApi lint sees it.
            if (Build.VERSION.SDK_INT < 24) return null
            val breaks = android.icu.text.BreakIterator.getLineInstance()
            breaks.setText(text)
            breaks.first()
            return generateSequence { breaks.next().takeIf { it != android.icu.text.BreakIterator.DONE } }.toList()
        }
    }

    private object Api26 {
        /** Returns true/false on a clean answer, or null when a lookup or IPC throws/times out (never cached). */
        fun probeAutofillSupport(context: Context): Boolean? {
            if (Build.VERSION.SDK_INT < 26) return true
            return try {
                val manager = context.getSystemService(AutofillManager::class.java) ?: return false
                if (!manager.isAutofillSupported()) return false
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOFILL)
            } catch (_: Exception) {
                null
            }
        }
        fun noAutofill(view: View) {
            if (Build.VERSION.SDK_INT >= 26) {
                view.importantForAutofill = if (view is ViewGroup) View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    else View.IMPORTANT_FOR_AUTOFILL_NO
            }
        }
        fun hintText(info: AccessibilityNodeInfo, text: String) { if (Build.VERSION.SDK_INT >= 26) info.hintText = text }
        fun noFocusHighlight(view: View) { if (Build.VERSION.SDK_INT >= 26) view.defaultFocusHighlightEnabled = false }
    }

    private object Api28 {
        fun decodeAnimatedImage(bytes: ByteArray, maxPixels: Int): Drawable? {
            if (Build.VERSION.SDK_INT < 28) return null
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { _, info, _ ->
                val size = info.size
                require(info.isAnimated && size.width.toLong() * size.height in 1L..maxPixels.toLong())
            }
        }

        fun withFallbackSpacing(builder: StaticLayout.Builder): StaticLayout.Builder =
            if (Build.VERSION.SDK_INT >= 28) builder.setUseLineSpacingFromFallbacks(true) else builder

        fun cutout(insets: WindowInsets): IntArray? {
            if (Build.VERSION.SDK_INT < 28) return null
            val c = insets.displayCutout ?: return null
            return intArrayOf(c.safeInsetLeft, c.safeInsetTop, c.safeInsetRight, c.safeInsetBottom)
        }

        fun paneTitle(view: View, title: String) { if (Build.VERSION.SDK_INT >= 28) view.accessibilityPaneTitle = title }
        fun heading(view: View) { if (Build.VERSION.SDK_INT >= 28) view.isAccessibilityHeading = true }

        fun aroundCutout(window: Window) {
            if (Build.VERSION.SDK_INT < 28) return
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
    }

    private object Api29 {
        fun clearNavigationBar(window: Window) { if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false }

        fun bindService(context: Context, intent: Intent, connection: ServiceConnection, flags: Int): Boolean =
            if (Build.VERSION.SDK_INT >= 29) context.bindService(intent, flags, { it.run() }, connection) else context.bindService(intent, connection, flags)
    }

    private object Api30 {
        fun noContentCapture(view: View) {
            // Keep the SDK check next to the call so legacy NewApi lint can verify the boundary too.
            if (Build.VERSION.SDK_INT >= 30) {
                view.importantForContentCapture = if (view is ViewGroup) View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
                    else View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
            }
        }

        fun imeBottom(insets: WindowInsets): Int =
            if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.ime()).bottom else 0

        fun systemBars(insets: WindowInsets): IntArray {
            if (Build.VERSION.SDK_INT < 30) return IntArray(4)
            val b = insets.getInsets(WindowInsets.Type.systemBars())
            return intArrayOf(b.left, b.top, b.right, b.bottom)
        }

        fun hideSystemBars(window: Window, edgeToEdge: Boolean = true): Boolean {
            // Keep the SDK check next to the calls so legacy NewApi lint can verify the boundary too.
            if (Build.VERSION.SDK_INT < 30) return false
            if (edgeToEdge) window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            return edgeToEdge
        }

        fun hideViewSystemBars(view: View): Boolean {
            if (Build.VERSION.SDK_INT < 30) return false
            view.windowInsetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            return true
        }

        fun lastExitReason(context: Context, processName: String): Int? {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            return am.getHistoricalProcessExitReasons(context.packageName, 0, 0)
                .firstOrNull { it.processName == processName }?.reason
        }

        fun processExit(context: Context, pid: Int): ProcessExit? =
            context.getSystemService(ActivityManager::class.java)
                ?.getHistoricalProcessExitReasons(context.packageName, pid, 1)?.firstOrNull { it.pid == pid }
                ?.let { ProcessExit(it.reason, it.description, it.timestamp) }

        // getTraceInputStream is Android 11's; a native crash's trace (the tombstone) is there from Android 12.
        fun nativeCrashTrace(context: Context, pid: Int, maxBytes: Int): ByteArray? {
            val exit = context.getSystemService(ActivityManager::class.java)
                ?.getHistoricalProcessExitReasons(context.packageName, pid, 1)?.firstOrNull { it.pid == pid }
                ?.takeIf { it.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE } ?: return null
            return exit.traceInputStream?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (out.size() < maxBytes) {
                    val n = input.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }
    }

    private object Api33 {
        fun recentsPicture(activity: Activity, allowed: Boolean) {
            if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(allowed)
        }

        fun markPrivate(clip: android.content.ClipData) {
            if (Build.VERSION.SDK_INT < 33) return
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }

        fun intentExtra(intent: Intent, name: String): Intent? = intent.getParcelableExtra(name, Intent::class.java)
    }

    private object Api34 {
        // MODE_BACKGROUND_ACTIVITY_START_ALLOWED: ALLOW_IF_VISIBLE needs a visible window, and a restart has none
        @Suppress("DEPRECATION")
        fun backgroundStartOptions(): Bundle = ActivityOptions.makeBasic()
            .setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            .toBundle()
    }
}

/** The ways an ordinary app opens a Wi-Fi hotspot ([PlatformApi.hotspotKind]). */
enum class HotspotKind {
    /** `WifiManager.startLocalOnlyHotspot`: Android names the network and picks its key. */
    LOCAL_ONLY,

    /** The hidden `WifiManager.setWifiApEnabled`: the app names the network, and must put back what it changed. */
    HIDDEN_AP,
}

/** The queries for the Android this app runs on. */
object Platform : PlatformApi(Build.VERSION.SDK_INT) {
    /** Build the requested weight when supported. Older Android keeps the file's default face. */
    fun typefaceAtWeight(file: File, weight: Int, italic: Boolean): Typeface? =
        typefaceWithVariations(file, weight, italic, "'wght' $weight")

    /** Build a variable face with explicit [variationSettings] when supported (API 26+). */
    fun typefaceWithVariations(file: File, weight: Int, italic: Boolean, variationSettings: String): Typeface? {
        if (Build.VERSION.SDK_INT < 26) return null
        return Typeface.Builder(file).setFontVariationSettings(variationSettings).setWeight(weight)
            .setItalic(italic).build()
    }

    /**
     * The ABIs this device runs, preferred first (`Build.SUPPORTED_ABIS`). The S1's 32-bit userspace
     * gives `armeabi-v7a, armeabi`; an arm64 device gives `arm64-v8a` first.
     */
    val supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList()

    /**
     * The ABI this app's process runs as: native code it loads, a shard's among them (#940), must be built for it. Not
     * always [supportedAbis]'s first: a 64-bit device runs an APK with only 32-bit libraries as a 32-bit process.
     */
    val processAbi: String
        get() = (if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS).firstOrNull() ?: supportedAbis.first()

    /** The device's model as its maker names it (`Build.MODEL`): "Pixel Tablet". The S1 says "QUAD-CORE R818 EVB2". */
    val model: String get() = Build.MODEL.orEmpty()

    /** Who made it (`Build.MANUFACTURER`): "Google". The S1 says "Allwinner". */
    val manufacturer: String get() = Build.MANUFACTURER.orEmpty()

    /** The hardware platform (`Build.HARDWARE`, `ro.hardware`): the S1's A133 says "sun50iw10p1". */
    val hardware: String get() = Build.HARDWARE.orEmpty()
}

/**
 * `starttime` from `/proc/<pid>/stat` (field 22): when the process started, in clock ticks since boot. Counted from
 * the last `)`, since the command name in brackets may hold spaces or brackets of its own.
 */
fun procStatStartTicks(procPidStat: String): Long? {
    val f = procPidStat.substringAfterLast(')', "").trim().split(Regex("\\s+"))
    if (f.size < 20) return null
    return f[19].toLongOrNull()
}
