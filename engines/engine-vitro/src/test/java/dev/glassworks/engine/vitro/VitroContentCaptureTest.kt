/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.View
import android.view.autofill.AutofillManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.platform.Platform
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [VitroView] excludes itself and its dashboard cards from Android 11+ Content Capture so system
 * content-capture walks don't inspect every newly laid-out card or feed dashboard contents to
 * Android's suggestions (#4869), while leaving TalkBack and autofill untouched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VitroContentCaptureTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @Before
    @After
    fun resetAutofillCache() {
        Platform.resetAutofillSupportForTest()
    }

    @Test
    @Config(sdk = [30])
    fun vitroViewExcludesDescendantsFromContentCaptureOnAndroid11() {
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_AUTOFILL, true)
        shadowOf(activity.getSystemService(AutofillManager::class.java)).setAutofillSupported(true)

        val root = FrameLayout(activity)
        val vitro = VitroView(activity, EntityStore(), Color.BLACK)
        val cardText = TextView(activity).apply { text = "Living room 21.5 °C" }
        val input = EditText(activity)
        vitro.addView(cardText)
        vitro.addView(input)
        root.addView(vitro)
        activity.setContentView(root)

        assertEquals(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS, vitro.importantForContentCapture)
        assertFalse(vitro.isImportantForContentCapture)
        assertFalse(cardText.isImportantForContentCapture)
        assertFalse(input.isImportantForContentCapture)

        // TalkBack and autofill stay unaffected when autofill is supported.
        assertTrue(cardText.isImportantForAccessibility)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_AUTO, vitro.importantForAutofill)
        assertTrue(input.isImportantForAutofill)
    }

    @Test
    @Config(sdk = [29])
    fun vitroViewConstructsCleanlyBelowAndroid11() {
        val vitro = VitroView(activity, EntityStore(), Color.BLACK)
        val cardText = TextView(activity).apply { text = "Hallway" }
        vitro.addView(cardText)
        assertTrue(cardText.isImportantForAccessibility)
    }
}
