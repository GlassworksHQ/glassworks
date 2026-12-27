/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Dialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.autofill.AutofillManager
import android.widget.EditText
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.asksForInput
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.platform.OverlayWindow
import dev.glassworks.platform.Platform
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers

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

    // Android 10/11 tries to start autofill as a filled, unfocused field comes back into view.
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

    private fun verifyNullServiceProtectedOnThisSdk(expectVisibilityCrash: Boolean) {
        // Even if the ROM declares FEATURE_AUTOFILL, a null AutofillManager binder service must be detected.
        showWindow(root)
        configureAutofill(activity, supported = false, featureDeclared = true, nullService = true)
        val manager = activity.getSystemService(AutofillManager::class.java)
        // Confirm real AOSP AutofillManager.isAutofillSupported() returns false without throwing when mService is null.
        assertFalse(Shadow.directlyOn<Boolean, AutofillManager>(manager, AutofillManager::class.java, "isAutofillSupported"))
        assertFalse(Platform.supportsAutofill(activity))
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

        // AlertDialog guarded right after show() (before layout), then hidden and shown again.
        val alertField = EditText(activity).apply { setText("Alert value") }
        val alert = AlertDialog.Builder(activity).setView(alertField).show().apply {
            window?.let(Platform::guardAutofill)
        }
        ShadowLooper.idleMainLooper()
        try {
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, alert.window!!.decorView.importantForAutofill)
            assertFalse(alertField.isImportantForAutofill)
            alert.hide()
            alert.show()
            assertFalse(alertField.isImportantForAutofill)
        } finally {
            alert.dismiss()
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

        // Positive control: an unguarded window stays autofill-important, and on Android 11 (which added
        // startAutofillIfNeededLocked to notifyViewVisibilityChangedInternal) hits the null-service NPE (#4660).
        val unguarded = Robolectric.buildActivity(Activity::class.java).setup().get()
        val unguardedRoot = FrameLayout(unguarded).apply {
            isFocusableInTouchMode = true
            unguarded.setContentView(this)
            requestFocus()
        }
        showWindow(unguardedRoot)
        configureAutofill(unguarded, supported = false, featureDeclared = true, nullService = true)
        if (expectVisibilityCrash) {
            val crash = assertThrows(NullPointerException::class.java) {
                toggleHiddenAndShown(unguardedRoot, FrameLayout(unguarded))
            }
            assertTrue(crash.stackTrace.any { it.methodName == "ensureServiceClientAddedIfNeededLocked" })
        } else {
            assertTrue(toggleHiddenAndShown(unguardedRoot, FrameLayout(unguarded)).isImportantForAutofill)
        }
    }

    private fun verifySupportedServiceKeepsAutofillOnThisSdk() {
        configureAutofill(activity, supported = true, featureDeclared = true, nullService = false)
        assertTrue(Platform.supportsAutofill(activity))
        Platform.guardAutofill(activity.window)
        // Result is cached once per process: flipping the shadow without resetting keeps the cached result.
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

        // Feature flag is a second reason to say no even when the service answers true.
        configureAutofill(activity, supported = true, featureDeclared = false, nullService = false)
        assertFalse(Platform.supportsAutofill(activity))
    }

    @Test @Config(sdk = [29])
    fun nullServiceProtectsEveryWindowOnAndroid10() = verifyNullServiceProtectedOnThisSdk(expectVisibilityCrash = false)

    @Test @Config(sdk = [30])
    fun nullServiceProtectsEveryWindowOnAndroid11() = verifyNullServiceProtectedOnThisSdk(expectVisibilityCrash = true)

    @Test @Config(sdk = [29])
    fun supportedServiceKeepsAutofillOnAndroid10() = verifySupportedServiceKeepsAutofillOnThisSdk()

    @Test @Config(sdk = [30])
    fun supportedServiceKeepsAutofillOnAndroid11() = verifySupportedServiceKeepsAutofillOnThisSdk()

    @Test @Config(sdk = [23])
    fun returningToVitroBeforeAndroidHadAutofill() {
        assertFalse(Platform.supportsAutofill(activity))
        Platform.guardAutofill(activity.window)
        toggleHiddenAndShown(root, dashboard())
        toggleHiddenAndShown(root, webCard())
        toggleHiddenAndShown(root, iframe())
        toggleHiddenAndShown(root, FrameLayout(activity), TypingField(activity))
        val alert = AlertDialog.Builder(activity).setView(EditText(activity)).show().apply {
            window?.let(Platform::guardAutofill)
        }
        alert.dismiss()
    }
}
