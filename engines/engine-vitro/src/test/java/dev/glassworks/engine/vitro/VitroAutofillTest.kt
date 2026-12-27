/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Dialog
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.autofill.AutofillManager
import android.widget.EditText
import android.widget.FrameLayout
import dev.glassworks.Licences
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.cards.CalendarMorePopover
import dev.glassworks.engine.vitro.cards.HaDropdownPopup
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.asksForInput
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.platform.OverlayWindow
import dev.glassworks.platform.Platform
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VitroAutofillTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val root = FrameLayout(activity).apply {
        isFocusableInTouchMode = true
        activity.setContentView(this)
        requestFocus()
    }

    @Before
    @After
    fun resetAutofillCache() {
        Platform.resetAutofillSupportForTest()
    }

    private fun dashboard() = VitroView(activity, EntityStore(), Color.BLACK)

    private fun webCard() = WebIslandCardView(
        testContext(activity), LovelaceParser.parseCard(JSONObject("""{"type":"custom:test-card"}""")),
    )

    private fun iframe() = IframeCardView(
        testContext(activity), LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"/sample"}""")),
    )

    private fun layoutRoot(host: ViewGroup = root) {
        val exact = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        host.measure(exact, exact)
        host.layout(0, 0, 400, 400)
    }

    // Android 11 tries to start autofill as a filled, unfocused field comes back into view.
    private fun toggleHiddenAndShown(
        host: ViewGroup,
        layer: ViewGroup,
        field: EditText = EditText(host.context),
        hiddenVisibility: Int = View.INVISIBLE,
    ): EditText {
        layer.visibility = View.VISIBLE
        field.setText("Sample")
        layer.addView(field)
        if (layer.parent == null) host.addView(layer)
        layoutRoot(host)
        assertTrue(field.isLaidOut)
        assertFalse(field.isFocused)
        layer.visibility = hiddenVisibility
        layer.visibility = View.VISIBLE
        assertTrue(field.isShown)
        return field
    }

    private fun configureAutofill(target: Activity, supported: Boolean, featureDeclared: Boolean, nullService: Boolean = !supported) {
        Platform.resetAutofillSupportForTest()
        shadowOf(target.packageManager).setSystemFeature(PackageManager.FEATURE_AUTOFILL, featureDeclared)
        val manager = target.getSystemService(AutofillManager::class.java)
        shadowOf(manager).setAutofillSupported(supported)
        // Robolectric can share a manager with the application. Android uses the activity as its client.
        ReflectionHelpers.setField(manager, "mContext", target)
        ReflectionHelpers.setField(manager, "mServiceClient", null)
        if (nullService) ReflectionHelpers.setField(manager, "mService", null)
    }

    @Test @Config(sdk = [30])
    fun nullServiceProtectsEveryWindowOnAndroid11() {
        // Even if the ROM declares FEATURE_AUTOFILL, a null AutofillManager binder service must be detected.
        showWindow(root)
        configureAutofill(activity, supported = false, featureDeclared = true, nullService = true)
        val manager = activity.getSystemService(AutofillManager::class.java)
        // Confirm real AOSP AutofillManager.isAutofillSupported() returns false without throwing when mService is null.
        assertFalse(Shadow.directlyOn<Boolean, AutofillManager>(manager, AutofillManager::class.java, "isAutofillSupported"))
        assertTrue(Platform.shouldGuardAutofill(activity))
        Platform.guardAutofill(activity.window)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, activity.window.decorView.importantForAutofill)

        // Fallback browser view hidden (GONE) and shown again (VISIBLE), as VitroEngine toggles it.
        val browser = RecordingEngine()
        val settings = EngineSettings(secureHosts = emptyList(), zoom = 1f, remoteDebugging = false, dashboard = FakeHaServer.BASE)
        val engine = VitroEngine(browser, settings = { settings })
        val page = engine.open(activity, RecordingHost(), Color.BLACK)
        try {
            root.addView(page.view)
            page.load("${FakeHaServer.BASE}/auth/authorize")
            val browserView = browser.pages.single().view as ViewGroup
            assertFalse(toggleHiddenAndShown(root, browserView, hiddenVisibility = View.GONE).isImportantForAutofill)
        } finally {
            page.close()
            engine.islandServer.stop()
        }

        // Native dashboard, web island, iframe, and a third-party shard view (raw EditText, not TypingField).
        assertFalse(toggleHiddenAndShown(root, dashboard()).isImportantForAutofill)
        assertFalse(toggleHiddenAndShown(root, webCard()).isImportantForAutofill)
        assertFalse(toggleHiddenAndShown(root, iframe()).isImportantForAutofill)
        val shardView = FrameLayout(activity)
        assertFalse(toggleHiddenAndShown(root, shardView, EditText(activity)).isImportantForAutofill)

        // Separate Dialog window guarded via asksForInput, hidden and shown again.
        val dialog = Dialog(activity)
        val dialogBox = FrameLayout(activity)
        val dialogField = TypingField(activity).apply { setText("Dialog value") }
        dialogBox.addView(dialogField)
        dialog.setContentView(dialogBox)
        dialog.window!!.asksForInput(activity)
        dialog.show()
        ShadowLooper.idleMainLooper()
        try {
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, dialog.window!!.decorView.importantForAutofill)
            assertFalse(dialogField.isImportantForAutofill)
            dialog.hide()
            dialog.show()
            assertFalse(dialogField.isImportantForAutofill)
        } finally {
            dialog.dismiss()
        }

        // Production AlertDialog wiring (Licences.show) guards its decor view.
        Licences.show(activity)
        val licencesDialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(licencesDialog)
        try {
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, licencesDialog.window!!.decorView.importantForAutofill)
        } finally {
            licencesDialog.dismiss()
        }

        // Real popup ordering: HaDropdownPopup and CalendarMorePopover must assign contentView before asksForInput().
        val anchor = View(activity)
        root.addView(anchor, 100, 40)
        layoutRoot(root)
        val theme = ThemeResolver.resolve(ThemeCatalog(), dark = true)
        val dropdown = HaDropdownPopup()
        dropdown.options(anchor, theme, listOf("one" to "One"), null) {}
        ShadowLooper.idleMainLooper()
        try {
            val popup = shadowOf(activity.application).latestPopupWindow
            assertNotNull(popup)
            assertTrue(popup.isShowing)
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, popup.contentView.importantForAutofill)
        } finally {
            dropdown.dismiss()
        }

        val popover = CalendarMorePopover(testContext(activity), 0L, TimeZone.getTimeZone("UTC"), emptyList(), { Color.BLUE }, {})
        popover.show(anchor, Rect(0, 0, 100, 40), 0)
        ShadowLooper.idleMainLooper()
        try {
            val popup = shadowOf(activity.application).latestPopupWindow
            assertNotNull(popup)
            assertTrue(popup.isShowing)
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, popup.contentView.importantForAutofill)
        } finally {
            popover.dismiss()
        }

        // WindowManager overlay root guarded via OverlayWindow.add.
        val overlayRoot = FrameLayout(activity)
        val overlayField = EditText(activity)
        overlayRoot.addView(overlayField)
        val wm = activity.getSystemService(WindowManager::class.java)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            OverlayWindow.type(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            android.graphics.PixelFormat.TRANSLUCENT,
        )
        OverlayWindow.add(wm, overlayRoot, lp)
        try {
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, overlayRoot.importantForAutofill)
            assertFalse(overlayField.isImportantForAutofill)
        } finally {
            wm.removeView(overlayRoot)
        }

        // Positive control: an unguarded window on Android 11 still reaches the AOSP null-service NPE (#4660).
        val unguarded = Robolectric.buildActivity(Activity::class.java).setup().get()
        val unguardedRoot = FrameLayout(unguarded).apply {
            isFocusableInTouchMode = true
            unguarded.setContentView(this)
            requestFocus()
        }
        showWindow(unguardedRoot)
        configureAutofill(unguarded, supported = false, featureDeclared = true, nullService = true)
        val crash = assertThrows(NullPointerException::class.java) {
            toggleHiddenAndShown(unguardedRoot, FrameLayout(unguarded))
        }
        assertTrue(crash.stackTrace.any { it.methodName == "ensureServiceClientAddedIfNeededLocked" })
    }

    @Test @Config(sdk = [30])
    fun supportedServiceAndTransientErrorsKeepAutofillOnAndroid11() {
        configureAutofill(activity, supported = true, featureDeclared = true, nullService = false)
        assertFalse(Platform.shouldGuardAutofill(activity))
        Platform.guardAutofill(activity.window)
        // Clean result is cached once per process: flipping the shadow without resetting keeps the cached result.
        shadowOf(activity.getSystemService(AutofillManager::class.java)).setAutofillSupported(false)
        Platform.guardAutofill(activity.window)
        assertTrue(activity.window.decorView.importantForAutofill != View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS)

        // Web card, iframe, and HA browser sign-in keep autofill when the device supports it.
        val web = webCard()
        val webField = EditText(activity)
        web.addView(webField)
        root.addView(web)
        assertTrue(webField.isImportantForAutofill)

        val frame = iframe()
        val iframeField = EditText(activity)
        frame.addView(iframeField)
        root.addView(frame)
        assertTrue(iframeField.isImportantForAutofill)

        val browser = RecordingEngine()
        val settings = EngineSettings(secureHosts = emptyList(), zoom = 1f, remoteDebugging = false, dashboard = FakeHaServer.BASE)
        val engine = VitroEngine(browser, settings = { settings })
        val page = engine.open(activity, RecordingHost(), Color.BLACK)
        try {
            root.addView(page.view)
            page.load("${FakeHaServer.BASE}/auth/authorize")
            val login = EditText(activity)
            (browser.pages.single().view as ViewGroup).addView(login)
            assertTrue(login.isImportantForAutofill)
        } finally {
            page.close()
            engine.islandServer.stop()
        }

        // Feature flag is a second reason to guard even when the service answers true.
        configureAutofill(activity, supported = true, featureDeclared = false, nullService = false)
        assertTrue(Platform.shouldGuardAutofill(activity))

        // Transient exception/timeout during probe treats autofill as supported and is NOT cached.
        configureAutofill(activity, supported = false, featureDeclared = true, nullService = true)
        val throwingContext = object : ContextWrapper(activity) {
            override fun getSystemService(name: String): Any? {
                if (name == "autofill") throw IllegalStateException("autofill binder timed out")
                return super.getSystemService(name)
            }
        }
        assertFalse("transient exception must treat autofill as supported", Platform.shouldGuardAutofill(throwingContext))
        assertTrue("transient exception must not be cached", Platform.shouldGuardAutofill(activity))
    }

    private fun verifyNoProbeOutsideAndroid11() {
        val noIpcContext = object : ContextWrapper(activity) {
            override fun getSystemService(name: String): Any? {
                if (name == "autofill") throw AssertionError("must not query AutofillManager outside API 30")
                return super.getSystemService(name)
            }
            override fun getSystemServiceName(serviceClass: Class<*>): String? {
                if (serviceClass.simpleName == "AutofillManager") throw AssertionError("must not query AutofillManager outside API 30")
                return super.getSystemServiceName(serviceClass)
            }
            override fun getPackageManager(): PackageManager {
                throw AssertionError("must not query PackageManager outside API 30")
            }
        }
        assertFalse(Platform.shouldGuardAutofill(noIpcContext))
        Platform.guardAutofill(activity.window)
    }

    @Test @Config(sdk = [23])
    fun android6DoesNotProbeAndWorksWithAlertDialogs() {
        verifyNoProbeOutsideAndroid11()
        toggleHiddenAndShown(root, dashboard())
        toggleHiddenAndShown(root, webCard())
        toggleHiddenAndShown(root, iframe())
        toggleHiddenAndShown(root, FrameLayout(activity), TypingField(activity))
        val alert = AlertDialog.Builder(activity).setView(EditText(activity)).show().apply {
            window?.let(Platform::guardAutofill)
        }
        alert.dismiss()
    }

    @Test @Config(sdk = [29])
    fun android10DoesNotProbeAutofill() = verifyNoProbeOutsideAndroid11()

    @Test @Config(sdk = [34])
    fun android14DoesNotProbeAutofill() = verifyNoProbeOutsideAndroid11()
}
