/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import android.text.StaticLayout
import android.text.TextPaint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The first API level each query is true on. These numbers are written out here on purpose: they
 * are the boundaries the app had before the checks moved, so a changed boundary in [PlatformApi]
 * fails this table.
 */
class PlatformTest {
    private val queries: List<Triple<String, Int, (PlatformApi) -> Boolean>> = listOf(
        Triple("hasDefaultNetworkCallback", 24) { it.hasDefaultNetworkCallback },
        Triple("hasLocaleList", 24) { it.hasLocaleList },
        Triple("hasSetProgressAction", 24) { it.hasSetProgressAction },
        Triple("hasProcessStartTime", 24) { it.hasProcessStartTime },
        Triple("hasLogcatEpoch", 24) { it.hasLogcatEpoch },
        Triple("hasIcuBreakIterator", 24) { it.hasIcuBreakIterator },
        Triple("hasIsrgRootX1", 25) { it.hasIsrgRootX1 },
        Triple("hasTls13", 29) { it.hasTls13 },
        Triple("hasActivityManagerGetService", 26) { it.hasActivityManagerGetService },
        Triple("hasNotificationChannels", 26) { it.hasNotificationChannels },
        Triple("hasForegroundServiceStart", 26) { it.hasForegroundServiceStart },
        Triple("hasPerAppUnknownSources", 26) { it.hasPerAppUnknownSources },
        Triple("hasScriptEngine", 26) { it.hasScriptEngine },
        Triple("hasBindServiceExecutor", 29) { it.hasBindServiceExecutor },
        Triple("hasDisplayCutoutMode", 28) { it.hasDisplayCutoutMode },
        Triple("hasSigningInfo", 28) { it.hasSigningInfo },
        Triple("hasLongVersionCode", 28) { it.hasLongVersionCode },
        Triple("hasForegroundServiceTypes", 29) { it.hasForegroundServiceTypes },
        Triple("hasSettingsPanel", 29) { it.hasSettingsPanel },
        Triple("hasFontBuilder", 29) { it.hasFontBuilder },
        Triple("hasPaintUnderlineMetrics", 29) { it.hasPaintUnderlineMetrics },
        Triple("hasPaintFontVariations", 26) { it.hasPaintFontVariations },
        Triple("hasTextJustification", 26) { it.hasTextJustification },
        Triple("hasPaintWordSpacing", 29) { it.hasPaintWordSpacing },
        Triple("hasDoubleRoundRect", 29) { it.hasDoubleRoundRect },
        Triple("hasFrameCommitCallbacks", 29) { it.hasFrameCommitCallbacks },
        Triple("hasRenderNode", 29) { it.hasRenderNode },
        Triple("surfaceViewHidesWithParent", 29) { it.surfaceViewHidesWithParent },
        Triple("hasGestureExclusion", 29) { it.hasGestureExclusion },
        Triple("hasFallbackLineSpacing", 28) { it.hasFallbackLineSpacing },
        Triple("hasImageDecoder", 28) { it.hasImageDecoder },
        Triple("hasBoringFallbackLineSpacing", 33) { it.hasBoringFallbackLineSpacing },
        Triple("hasTypefaceBuilder", 26) { it.hasTypefaceBuilder },
        Triple("hasFocusableAuto", 26) { it.hasFocusableAuto },
        Triple("hasDescendantInvalidated", 26) { it.hasDescendantInvalidated },
        Triple("hasFrameMetrics", 26) { it.hasFrameMetrics },
        Triple("hasAccessibilityPaneTitle", 28) { it.hasAccessibilityPaneTitle },
        Triple("hasAccessibilityHintText", 26) { it.hasAccessibilityHintText },
        Triple("hasWindowInsetsController", 30) { it.hasWindowInsetsController },
        Triple("hasWindowMetrics", 30) { it.hasWindowMetrics },
        Triple("hasStateDescription", 30) { it.hasStateDescription },
        Triple("hasContentCaptureImportance", 30) { it.hasContentCaptureImportance },
        Triple("hasSystemCameraIndicator", 31) { it.hasSystemCameraIndicator },
        Triple("canInstallWithoutUserAction", 31) { it.canInstallWithoutUserAction },
        Triple("hasApplicationExitInfo", 30) { it.hasApplicationExitInfo },
        Triple("hasBootCount", 24) { it.hasBootCount },
        Triple("foregroundServiceTypesNeedTheirPermission", 34) { it.foregroundServiceTypesNeedTheirPermission },
        Triple("hasSoftApConfiguration", 30) { it.hasSoftApConfiguration },
        Triple("hasDockPowerSource", 33) { it.hasDockPowerSource },
        Triple("secondNoIsForGood", 30) { it.secondNoIsForGood },
        Triple("preciseLocationNeedsApproximate", 31) { it.preciseLocationNeedsApproximate },
    )

    @Test
    fun `the target a silent self-update needs, per Android`() {
        val docs = mapOf(31 to 29, 32 to 29, 33 to 30, 34 to 31, 35 to 33, 36 to 34, 37 to 35)
        for (level in 21..30) assertEquals("API $level", null, PlatformApi(level).silentInstallMinTarget)
        docs.forEach { (level, target) -> assertEquals("API $level", target, PlatformApi(level).silentInstallMinTarget) }
    }

    @Test
    fun `the setup hotspot - hidden API below Android 8, then local-only, and the permission each needs`() {
        for (level in 21..40) {
            assertEquals("kind at API $level", if (level >= 26) HotspotKind.LOCAL_ONLY else HotspotKind.HIDDEN_AP, PlatformApi(level).hotspotKind)
            val permission = when {
                level >= 33 -> android.Manifest.permission.NEARBY_WIFI_DEVICES
                level >= 26 -> android.Manifest.permission.ACCESS_FINE_LOCATION
                else -> null
            }
            assertEquals("permission at API $level", permission, PlatformApi(level).hotspotPermission)
            assertEquals("location on at API $level", level in 26..32, PlatformApi(level).hotspotNeedsLocationOn)
            assertEquals("an app turns Wi-Fi on at API $level", level < 29, PlatformApi(level).appCanEnableWifi)
        }
    }

    /** #1930: from Android 13 notifications are off until the app asks for them, and Samsung's screen wakes need them. */
    @Test
    fun `notifications need a grant from Android 13`() {
        for (level in 21..40) {
            assertEquals("API $level", if (level >= 33) android.Manifest.permission.POST_NOTIFICATIONS else null, PlatformApi(level).notificationPermission)
        }
    }

    @Test
    fun `each query flips at its boundary and nowhere else`() {
        for ((name, firstLevel, query) in queries) {
            for (level in 21..40) {
                assertEquals("$name at API $level", level >= firstLevel, query(PlatformApi(level)))
            }
        }
    }

    @Test
    fun `a PendingIntent is mutable from Android 12 only`() {
        assertEquals(0, PlatformApi(30).mutablePendingIntentFlag)
        assertEquals(PendingIntent.FLAG_MUTABLE, PlatformApi(31).mutablePendingIntentFlag)
        assertEquals(PendingIntent.FLAG_MUTABLE, PlatformApi(33).mutablePendingIntentFlag)
    }

    @Test
    fun `the apiLevel is the one given`() {
        assertEquals(29, PlatformApi(29).apiLevel)
    }
}

/** Which of Android's two `bindService` calls [platform] makes, given the same intent, connection and flags. */
private fun boundWith(platform: PlatformApi): String? {
    val asked = Intent("test.SERVICE")
    val mine = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) = Unit
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }
    var call: String? = null
    val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun bindService(intent: Intent, connection: ServiceConnection, flags: Int) = noted("on the main thread", intent, connection, flags)
        override fun bindService(intent: Intent, flags: Int, executor: Executor, connection: ServiceConnection) = noted("with a thread", intent, connection, flags)
        private fun noted(which: String, intent: Intent, connection: ServiceConnection, flags: Int): Boolean {
            if (intent === asked && connection === mine && flags == Context.BIND_AUTO_CREATE) call = which
            return true
        }
    }
    assertTrue(platform.bindService(context, asked, mine, Context.BIND_AUTO_CREATE))
    return call
}

/** [Platform] reads the real `Build.VERSION`, and the Intent shim returns the extra. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlatformOnDeviceTest {
    @Test
    fun `a layout includes fallback font spacing on Android 14`() {
        val builder = StaticLayout.Builder.obtain("abc", 0, 3, TextPaint(), 200)
        assertTrue(Platform.withFallbackSpacing(builder).build().isFallbackLineSpacingEnabled)
    }

    @Test
    fun `Platform answers for the running Android`() {
        assertEquals(Build.VERSION.SDK_INT, Platform.apiLevel)
        assertEquals(34, Platform.apiLevel)
        assertEquals(PendingIntent.FLAG_MUTABLE, Platform.mutablePendingIntentFlag)
        assertEquals(Build.SUPPORTED_ABIS.toList(), Platform.supportedAbis)
    }

    /** Unicode's: after a blank, after a slash before a letter, between two ideographs; not at a no-break space. */
    @Test
    fun `lineBreaks are ICU's from Android 7`() {
        assertEquals(listOf(3, 6), Platform.lineBreaks("ab cde"))
        assertEquals(listOf(5, 6), Platform.lineBreaks("5\u00A0m³/h"))
        assertEquals(listOf(1, 2), Platform.lineBreaks("不可"))
        assertEquals(emptyList<Int>(), Platform.lineBreaks(""))
        assertEquals("java.text's below it", listOf(3, 6), PlatformApi(23).lineBreaks("ab cde"))
    }

    @Test
    fun `intentExtra returns the nested Intent`() {
        val inner = Intent("test.INNER")
        val outer = Intent("test.OUTER").putExtra(Intent.EXTRA_INTENT, inner)
        assertEquals("test.INNER", Platform.intentExtra(outer, Intent.EXTRA_INTENT)?.action)
        assertEquals(null, Platform.intentExtra(Intent("test.EMPTY"), Intent.EXTRA_INTENT))
    }

    @Test
    fun `bindService names the thread for its callbacks from Android 10, and only there`() {
        assertEquals("with a thread", boundWith(Platform))
        assertEquals("on the main thread", boundWith(PlatformApi(28)))
    }

    @Test
    fun `noContentCapture excludes a ViewGroup's descendants and a single View on Android 11+`() {
        val app = RuntimeEnvironment.getApplication()
        val group = android.widget.FrameLayout(app)
        val leaf = android.view.View(app)
        Platform.noContentCapture(group)
        Platform.noContentCapture(leaf)
        assertEquals(android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS, group.importantForContentCapture)
        assertEquals(android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO, leaf.importantForContentCapture)
    }

    @Test
    fun `barsAndKeyboard includes display cutouts on Android 9 and 10`() {
        val app = RuntimeEnvironment.getApplication()
        val view = android.view.View(app)
        val cutout = android.view.DisplayCutout(
            android.graphics.Insets.of(80, 0, 0, 0),
            android.graphics.Rect(0, 200, 80, 320),
            null,
            null,
            null,
        )
        val insets = android.view.WindowInsets.Builder().setDisplayCutout(cutout).build()
        val got = PlatformApi(29).barsAndKeyboard(insets, view)
        assertEquals(80, got[0])
        assertEquals(0, got[4])
    }
}

/**
 * The fallbacks on a real Android 6 framework (Robolectric's API 23 jar), where the newer methods don't exist: a
 * call that reached one would throw NoSuchMethodError here (#198, the legacy build).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = Application::class)
class PlatformApi23Test {
    @Test
    fun `an image stays on its first frame without loading ImageDecoder on Android 6`() {
        assertEquals(null, Platform.decodeAnimatedImage(ByteArray(0), 16))
    }

    @Test
    fun `fallback spacing leaves the Android 6 layout builder usable`() {
        val builder = StaticLayout.Builder.obtain("abc", 0, 3, TextPaint(), 200).setMaxLines(1)
        val layout = Platform.withFallbackSpacing(builder).build()
        assertEquals("abc", layout.text.toString())
        assertEquals(1, layout.lineCount)
    }

    @Test
    fun `bindService takes the old call on Android 6`() = assertEquals("on the main thread", boundWith(Platform))

    @Test
    fun `lineBreaks need no android icu on Android 6`() {
        assertEquals(listOf(3, 6), Platform.lineBreaks("ab cde"))
    }

    @Test
    fun `a variable font keeps its default face on Android 6`() {
        assertEquals(null, Platform.typefaceAtWeight(java.io.File("variable.ttf"), 500, false))
    }

    @Test
    fun `the default-network callback falls back to an internet request on Android 6`() {
        assertEquals(23, Platform.apiLevel)
        val app = RuntimeEnvironment.getApplication()
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {}
        Platform.registerDefaultNetworkCallback(cm, cb)
        assertTrue(shadowOf(cm).networkCallbacks.contains(cb))
        cm.unregisterNetworkCallback(cb)
    }

    @Test
    fun `noContentCapture is a no-op on Android 6`() {
        val app = RuntimeEnvironment.getApplication()
        Platform.noContentCapture(android.widget.FrameLayout(app))
        Platform.noContentCapture(android.view.View(app))
    }

    /** #198: Android 6 has no Process.getStartElapsedRealtime; the start comes from /proc/self/stat (ticks since boot). */
    @Test
    fun `the process start comes from proc self stat on Android 6`() {
        val stat = "4242 (sh.edm.s1kiosk (x)) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 4200 20 21"
        assertEquals("4200 ticks at 100 Hz", 42_000L, Platform.processStartElapsedMs({ stat }, { 100L }))
        assertEquals("unknown, not a guess", null, Platform.processStartElapsedMs({ null }, { 100L }))
        assertEquals(null, Platform.processStartElapsedMs({ "4242 (short) S 1 2" }, { 100L }))
        assertEquals("no tick rate", null, Platform.processStartElapsedMs({ stat }, { 0L }))
    }
}
